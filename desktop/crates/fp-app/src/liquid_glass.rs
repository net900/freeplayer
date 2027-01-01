//! Real GPU liquid-glass surfaces for egui_glow.
//!
//! Technique follows the popular "liquid glass" implementations (Apple-style
//! lensing seen in koi-glass / rust-glass / egui-shader-layers). The default
//! look is the **regular (frosted)** material from the MIT-licensed
//! Glass-HQ/liquid-glass project (packages/liquid-glass/src/optics/recipe.ts
//! and render/glass.frag):
//!   - edge bend: innerAmount = -min(side/2, 60), innerHeight = min(side/4, 20),
//!     profile bend(depth) = 1 - sqrt((2 - s) * s)
//!   - frosted backdrop blur + fill blend, saturation 1.3 (dark),
//!     highlight/rim on the top edge, soft drop shadow
//!   1. copy the framebuffer region behind the surface into a texture;
//!   2. blur it (5x5 Gaussian, half resolution);
//!   3. draw the rounded glass shape over it with edge refraction, chromatic
//!      dispersion, saturation/tint, specular rim lights and a soft drop shadow.
//!
//! All GL calls happen inside an `egui_glow::CallbackFn`, which runs in draw
//! order, so the capture contains everything painted before the surface and
//! later egui text/controls land crisply on top. If shader creation fails the
//! helper reports "unavailable" and callers keep the flat glass fallback.

use std::sync::atomic::{AtomicU8, Ordering};
use std::sync::{Arc, Mutex, OnceLock};

use eframe::egui;
use egui_glow::CallbackFn;
use glow::HasContext as _;

static STATE: AtomicU8 = AtomicU8::new(0); // 0 unknown, 1 ready, 2 failed
static RENDERER: OnceLock<Mutex<Option<Renderer>>> = OnceLock::new();

#[derive(Clone, Copy, Debug)]
pub struct GlassSpec {
    pub radius: f32,
    /// Logical-pixel blur radius of the backdrop.
    pub blur: f32,
    /// Edge lens displacement in logical pixels.
    pub refraction: f32,
    /// Chromatic fringe in logical pixels.
    pub dispersion: f32,
    pub saturation: f32,
    /// Straight tint colour (0..1) and mix amount.
    pub tint: [f32; 4],
    pub spec: f32,
    pub rim: f32,
    pub shadow: f32,
    pub border: f32,
    pub opacity: f32,
    pub shadow_pad: f32,
}

impl GlassSpec {
    /// Large search sheet: strong blur, visible refraction rim, dark tint.
    pub fn panel(radius: f32) -> Self {
        Self {
            radius,
            blur: 14.0,
            refraction: 1.0,
            dispersion: 0.0,
            saturation: 1.3,
            tint: [0.035, 0.040, 0.055, 0.40],
            spec: 0.55,
            rim: 0.42,
            shadow: 0.45,
            border: 0.36,
            opacity: 1.0,
            shadow_pad: 30.0,
        }
    }

    /// Input bubble inside the sheet: lighter glass so text stays readable.
    pub fn input() -> Self {
        Self {
            radius: 18.0,
            blur: 9.0,
            refraction: 1.0,
            dispersion: 0.0,
            saturation: 1.25,
            tint: [0.045, 0.050, 0.065, 0.34],
            spec: 0.42,
            rim: 0.30,
            shadow: 0.0,
            border: 0.34,
            opacity: 1.0,
            shadow_pad: 6.0,
        }
    }

    /// Top-bar search pill.
    pub fn pill(radius: f32) -> Self {
        Self {
            radius,
            blur: 9.0,
            refraction: 1.0,
            dispersion: 0.0,
            saturation: 1.3,
            tint: [0.04, 0.045, 0.06, 0.36],
            spec: 0.45,
            rim: 0.32,
            shadow: 0.22,
            border: 0.34,
            opacity: 1.0,
            shadow_pad: 14.0,
        }
    }

    /// Floating navigation rail.
    pub fn rail(radius: f32) -> Self {
        Self {
            radius,
            blur: 12.0,
            refraction: 1.0,
            dispersion: 0.0,
            saturation: 1.3,
            tint: [0.035, 0.04, 0.055, 0.40],
            spec: 0.45,
            rim: 0.34,
            shadow: 0.36,
            border: 0.34,
            opacity: 1.0,
            shadow_pad: 20.0,
        }
    }
}

/// Adds the liquid-glass surface as a paint callback. Returns `false` when
/// the GL renderer is unavailable so the caller can draw its flat fallback.
pub fn paint(painter: &egui::Painter, rect: egui::Rect, spec: GlassSpec) -> bool {
    if STATE.load(Ordering::Relaxed) == 2 {
        return false;
    }
    if rect.width() < 2.0 || rect.height() < 2.0 {
        return true;
    }
    let pad = spec.shadow_pad.max(0.0);
    let callback_rect = rect.expand(pad);
    let shape_size = [rect.width(), rect.height()];
    painter.add(egui::PaintCallback {
        rect: callback_rect,
        callback: Arc::new(CallbackFn::new(move |info, painter| {
            paint_frame(info, painter, shape_size, spec);
        })),
    });
    true
}

fn paint_frame(
    info: egui::PaintCallbackInfo,
    painter: &egui_glow::Painter,
    shape_size: [f32; 2],
    spec: GlassSpec,
) {
    let gl = painter.gl();
    let slot = RENDERER.get_or_init(|| Mutex::new(None));
    let mut guard = match slot.lock() {
        Ok(guard) => guard,
        Err(poison) => poison.into_inner(),
    };
    if guard.is_none() {
        match unsafe { Renderer::new(gl) } {
            Ok(renderer) => *guard = Some(renderer),
            Err(error) => {
                eprintln!("liquid glass unavailable: {error}");
                STATE.store(2, Ordering::Relaxed);
                return;
            }
        }
    }
    STATE.store(1, Ordering::Relaxed);
    if let Some(renderer) = guard.as_mut() {
        unsafe {
            renderer.draw(gl, info, painter.intermediate_fbo(), shape_size, spec);
        }
    }
}

// ------------------------------------------------------------------ shaders

const VERT_SRC: &str = r#"#version 330 core
layout(location = 0) in vec2 a_pos;
layout(location = 1) in vec2 a_uv;
out vec2 v_uv;
void main() {
    v_uv = a_uv;
    gl_Position = vec4(a_pos, 0.0, 1.0);
}
"#;

const BLUR_FRAG_SRC: &str = r#"#version 330 core
in vec2 v_uv;
out vec4 fragColor;
uniform sampler2D u_tex;
uniform vec2 u_src_scale;
uniform vec2 u_inv_cap;
uniform float u_radius;
void main() {
    vec2 base = vec2(v_uv.x, 1.0 - v_uv.y) * u_src_scale;
    float stepPx = max(u_radius, 0.5) * 0.5;
    vec3 sum = vec3(0.0);
    float wsum = 0.0;
    for (int i = -2; i <= 2; i++) {
        for (int j = -2; j <= 2; j++) {
            vec2 off = vec2(float(i), float(j)) * stepPx * u_inv_cap;
            float w = exp(-float(i * i + j * j) * 0.22);
            sum += texture(u_tex, clamp(base + off, vec2(0.0), vec2(1.0))).rgb * w;
            wsum += w;
        }
    }
    fragColor = vec4(sum / wsum, 1.0);
}
"#;

const GLASS_FRAG_SRC: &str = r#"#version 330 core
in vec2 v_uv;
out vec4 fragColor;
uniform sampler2D u_tex;
uniform vec2 u_tex_scale;
uniform vec2 u_quad_px;
uniform vec2 u_half_px;
uniform float u_radius_px;
uniform float u_pad_px;
uniform float u_dpr;
uniform vec4 u_tint;
uniform vec4 u_params;   // x refraction_px, y dispersion_px, z saturation, w spec
uniform vec4 u_params2;  // x rim, y shadow, z border, w opacity

float sdRoundBox(vec2 p, vec2 b, float r) {
    vec2 q = abs(p) - b + vec2(r);
    return min(max(q.x, q.y), 0.0) + length(max(q, vec2(0.0))) - r;
}

void main() {
    vec2 p = (v_uv - vec2(0.5)) * u_quad_px;
    float sd = sdRoundBox(p, u_half_px, u_radius_px);
    float aa = max(fwidth(sd), 0.75);
    float pad = max(u_pad_px, 1.0);
    float sdSh = sdRoundBox(p - vec2(0.0, pad * 0.22), u_half_px, u_radius_px);
    float shadow = 0.0;
    if (u_params2.y > 0.0) {
        shadow = u_params2.y * (1.0 - smoothstep(-pad * 0.05, pad, sdSh));
    }
    if (sd > aa) {
        if (shadow < 0.002) discard;
        fragColor = vec4(0.0, 0.0, 0.0, shadow);
        return;
    }
    vec2 grad = vec2(
        sdRoundBox(p + vec2(0.75, 0.0), u_half_px, u_radius_px)
            - sdRoundBox(p - vec2(0.75, 0.0), u_half_px, u_radius_px),
        sdRoundBox(p + vec2(0.0, 0.75), u_half_px, u_radius_px)
            - sdRoundBox(p - vec2(0.0, 0.75), u_half_px, u_radius_px)
    );
    vec2 n = normalize(grad + vec2(1e-6));
    float inside = max(-sd, 0.0);
    // Glass-HQ regular recipe: innerHeight = min(side/4, 20),
    // innerAmount = -min(side/2, 60); bend(s) = amount*(1 - sqrt((2-s)*s)).
    float sideHalf = min(u_half_px.x, u_half_px.y);
    float bevel = max(min(sideHalf * 0.5, 20.0 * u_dpr), 2.0);
    float s = clamp(inside / bevel, 0.0, 1.0);
    float prof = 1.0 - sqrt((2.0 - s) * s);
    float edge = prof;
    float pull = min(sideHalf, 60.0 * u_dpr) * u_params.x;

    vec2 base = vec2(v_uv.x, 1.0 - v_uv.y) * u_tex_scale;
    vec2 uv_per_px = u_tex_scale / u_quad_px;
    vec2 offset = -n * (pull * prof);
    vec2 offUv = vec2(offset.x, -offset.y) * uv_per_px;
    vec2 nUv = vec2(n.x, -n.y) * uv_per_px;
    float fringe = u_params.y * prof;

    vec2 suv = clamp(base + offUv, vec2(0.0), vec2(1.0));
    vec3 col;
    if (fringe > 0.25) {
        col = vec3(
            texture(u_tex, clamp(suv + nUv * fringe, vec2(0.0), vec2(1.0))).r,
            texture(u_tex, suv).g,
            texture(u_tex, clamp(suv - nUv * fringe, vec2(0.0), vec2(1.0))).b
        );
    } else {
        col = texture(u_tex, suv).rgb;
    }
    float luma = dot(col, vec3(0.299, 0.587, 0.114));
    col = mix(vec3(luma), col, u_params.z);
    col = mix(col, u_tint.rgb, u_tint.a);

    vec3 n3 = normalize(vec3(n * (edge * 1.5), 1.0));
    vec3 L1 = normalize(vec3(-0.42, -0.62, 0.66));
    vec3 L2 = normalize(vec3(0.46, 0.38, 0.80));
    float spec = pow(max(dot(n3, L1), 0.0), 22.0) * u_params.w
               + pow(max(dot(n3, L2), 0.0), 16.0) * u_params.w * 0.35;
    float sheen = pow(clamp(1.0 - v_uv.y, 0.0, 1.0), 2.6) * 0.07 * u_params.w;
    col += vec3(1.0) * (spec + sheen);

    float border = (1.0 - smoothstep(0.0, 1.25 * u_dpr, inside)) * u_params2.z;
    col = mix(col, vec3(1.0), border * 0.35);
    float rim = smoothstep(1.5 * u_dpr, 0.0, inside) * u_params2.x;
    col += vec3(1.0) * rim * 0.22;
    col = min(col, vec3(1.25));

    float cover = (1.0 - smoothstep(-aa, aa, sd)) * u_params2.w;
    float alpha = cover + shadow * (1.0 - cover);
    fragColor = vec4(col * cover, alpha);
}
"#;

// ----------------------------------------------------------------- renderer

struct Uniforms {
    tex: Option<glow::UniformLocation>,
    src_scale: Option<glow::UniformLocation>,
    inv_cap: Option<glow::UniformLocation>,
    radius: Option<glow::UniformLocation>,
    tex_scale: Option<glow::UniformLocation>,
    quad_px: Option<glow::UniformLocation>,
    half_px: Option<glow::UniformLocation>,
    radius_px: Option<glow::UniformLocation>,
    pad_px: Option<glow::UniformLocation>,
    dpr: Option<glow::UniformLocation>,
    tint: Option<glow::UniformLocation>,
    params: Option<glow::UniformLocation>,
    params2: Option<glow::UniformLocation>,
}

struct Renderer {
    blur_prog: glow::Program,
    glass_prog: glow::Program,
    vao: glow::VertexArray,
    vbo: glow::Buffer,
    capture_tex: glow::Texture,
    blur_tex: glow::Texture,
    blur_fbo: glow::Framebuffer,
    cap: [i32; 2],
    blur_cap: [i32; 2],
    blur_u: Uniforms,
    glass_u: Uniforms,
}

fn empty_uniforms() -> Uniforms {
    Uniforms {
        tex: None,
        src_scale: None,
        inv_cap: None,
        radius: None,
        tex_scale: None,
        quad_px: None,
        half_px: None,
        radius_px: None,
        pad_px: None,
        dpr: None,
        tint: None,
        params: None,
        params2: None,
    }
}

unsafe fn compile(gl: &glow::Context, kind: u32, src: &str) -> Result<glow::Shader, String> {
    let shader = gl.create_shader(kind).map_err(|e| e.to_string())?;
    gl.shader_source(shader, src);
    gl.compile_shader(shader);
    if !gl.get_shader_compile_status(shader) {
        let log = gl.get_shader_info_log(shader);
        gl.delete_shader(shader);
        return Err(format!("shader compile: {log}"));
    }
    Ok(shader)
}

unsafe fn link(gl: &glow::Context, vert: &str, frag: &str) -> Result<glow::Program, String> {
    let vs = compile(gl, glow::VERTEX_SHADER, vert)?;
    let fs = match compile(gl, glow::FRAGMENT_SHADER, frag) {
        Ok(fs) => fs,
        Err(error) => {
            gl.delete_shader(vs);
            return Err(error);
        }
    };
    let program = match gl.create_program() {
        Ok(program) => program,
        Err(error) => {
            gl.delete_shader(vs);
            gl.delete_shader(fs);
            return Err(error.to_string());
        }
    };
    gl.attach_shader(program, vs);
    gl.attach_shader(program, fs);
    gl.link_program(program);
    gl.detach_shader(program, vs);
    gl.detach_shader(program, fs);
    gl.delete_shader(vs);
    gl.delete_shader(fs);
    if !gl.get_program_link_status(program) {
        let log = gl.get_program_info_log(program);
        gl.delete_program(program);
        return Err(format!("program link: {log}"));
    }
    Ok(program)
}

impl Renderer {
    unsafe fn new(gl: &glow::Context) -> Result<Self, String> {
        let version = gl.version();
        if version.major < 3 || version.is_embedded {
            return Err(format!(
                "OpenGL 3.3 required (got {}.{}, embedded={})",
                version.major, version.minor, version.is_embedded
            ));
        }
        let blur_prog = link(gl, VERT_SRC, BLUR_FRAG_SRC)?;
        let glass_prog = match link(gl, VERT_SRC, GLASS_FRAG_SRC) {
            Ok(program) => program,
            Err(error) => {
                gl.delete_program(blur_prog);
                return Err(error);
            }
        };
        let vao = gl.create_vertex_array().map_err(|e| e.to_string())?;
        let vbo = gl.create_buffer().map_err(|e| e.to_string())?;
        gl.bind_vertex_array(Some(vao));
        gl.bind_buffer(glow::ARRAY_BUFFER, Some(vbo));
        let vertices: [f32; 16] = [
            -1.0, -1.0, 0.0, 1.0, 1.0, -1.0, 1.0, 1.0, -1.0, 1.0, 0.0, 0.0, 1.0, 1.0, 1.0, 0.0,
        ];
        gl.buffer_data_u8_slice(
            glow::ARRAY_BUFFER,
            std::slice::from_raw_parts(
                vertices.as_ptr() as *const u8,
                std::mem::size_of_val(&vertices),
            ),
            glow::STATIC_DRAW,
        );
        gl.enable_vertex_attrib_array(0);
        gl.vertex_attrib_pointer_f32(0, 2, glow::FLOAT, false, 16, 0);
        gl.enable_vertex_attrib_array(1);
        gl.vertex_attrib_pointer_f32(1, 2, glow::FLOAT, false, 16, 8);
        gl.bind_vertex_array(None);
        gl.bind_buffer(glow::ARRAY_BUFFER, None);

        let capture_tex = gl.create_texture().map_err(|e| e.to_string())?;
        let blur_tex = gl.create_texture().map_err(|e| e.to_string())?;
        let blur_fbo = gl.create_framebuffer().map_err(|e| e.to_string())?;

        let blur_u = Uniforms {
            tex: gl.get_uniform_location(blur_prog, "u_tex"),
            src_scale: gl.get_uniform_location(blur_prog, "u_src_scale"),
            inv_cap: gl.get_uniform_location(blur_prog, "u_inv_cap"),
            radius: gl.get_uniform_location(blur_prog, "u_radius"),
            ..empty_uniforms()
        };
        let glass_u = Uniforms {
            tex: gl.get_uniform_location(glass_prog, "u_tex"),
            tex_scale: gl.get_uniform_location(glass_prog, "u_tex_scale"),
            quad_px: gl.get_uniform_location(glass_prog, "u_quad_px"),
            half_px: gl.get_uniform_location(glass_prog, "u_half_px"),
            radius_px: gl.get_uniform_location(glass_prog, "u_radius_px"),
            pad_px: gl.get_uniform_location(glass_prog, "u_pad_px"),
            dpr: gl.get_uniform_location(glass_prog, "u_dpr"),
            tint: gl.get_uniform_location(glass_prog, "u_tint"),
            params: gl.get_uniform_location(glass_prog, "u_params"),
            params2: gl.get_uniform_location(glass_prog, "u_params2"),
            ..empty_uniforms()
        };

        Ok(Self {
            blur_prog,
            glass_prog,
            vao,
            vbo,
            capture_tex,
            blur_tex,
            blur_fbo,
            cap: [0, 0],
            blur_cap: [0, 0],
            blur_u,
            glass_u,
        })
    }

    unsafe fn ensure_capacity(&mut self, gl: &glow::Context, w: i32, h: i32) -> Result<(), ()> {
        if w <= self.cap[0] && h <= self.cap[1] {
            return Ok(());
        }
        let align = |v: i32| ((v + 127) / 128 * 128).max(128);
        let cap_w = align(w.max(self.cap[0]));
        let cap_h = align(h.max(self.cap[1]));
        let blur_w = (cap_w / 2).max(64);
        let blur_h = (cap_h / 2).max(64);
        let make = |tex: glow::Texture, tw: i32, th: i32| {
            gl.bind_texture(glow::TEXTURE_2D, Some(tex));
            for (name, value) in [
                (glow::TEXTURE_MIN_FILTER, glow::LINEAR as i32),
                (glow::TEXTURE_MAG_FILTER, glow::LINEAR as i32),
                (glow::TEXTURE_WRAP_S, glow::CLAMP_TO_EDGE as i32),
                (glow::TEXTURE_WRAP_T, glow::CLAMP_TO_EDGE as i32),
            ] {
                gl.tex_parameter_i32(glow::TEXTURE_2D, name, value);
            }
            gl.tex_image_2d(
                glow::TEXTURE_2D,
                0,
                glow::RGBA8 as i32,
                tw,
                th,
                0,
                glow::RGBA,
                glow::UNSIGNED_BYTE,
                glow::PixelUnpackData::Slice(None),
            );
        };
        make(self.capture_tex, cap_w, cap_h);
        make(self.blur_tex, blur_w, blur_h);
        gl.bind_framebuffer(glow::FRAMEBUFFER, Some(self.blur_fbo));
        gl.framebuffer_texture_2d(
            glow::FRAMEBUFFER,
            glow::COLOR_ATTACHMENT0,
            glow::TEXTURE_2D,
            Some(self.blur_tex),
            0,
        );
        gl.draw_buffers(&[glow::COLOR_ATTACHMENT0]);
        gl.read_buffer(glow::COLOR_ATTACHMENT0);
        let status = gl.check_framebuffer_status(glow::FRAMEBUFFER);
        gl.bind_framebuffer(glow::FRAMEBUFFER, None);
        if status != glow::FRAMEBUFFER_COMPLETE {
            eprintln!("liquid glass blur FBO incomplete: 0x{status:x}");
            self.cap = [0, 0];
            return Err(());
        }
        self.cap = [cap_w, cap_h];
        self.blur_cap = [blur_w, blur_h];
        Ok(())
    }

    unsafe fn draw(
        &mut self,
        gl: &glow::Context,
        info: egui::PaintCallbackInfo,
        target: Option<glow::Framebuffer>,
        shape_size: [f32; 2],
        spec: GlassSpec,
    ) {
        let vp = info.viewport_in_pixels();
        let w = vp.width_px.max(1);
        let h = vp.height_px.max(1);
        if w < 2 || h < 2 {
            return;
        }
        if self.ensure_capacity(gl, w, h).is_err() {
            return;
        }
        let ppp = info.pixels_per_point.max(0.1);
        let scissor_on = gl.is_enabled(glow::SCISSOR_TEST);
        let mut scissor_box = [0i32; 4];
        gl.get_parameter_i32_slice(glow::SCISSOR_BOX, &mut scissor_box);

        // 1) Capture everything already painted behind this surface.
        gl.bind_framebuffer(glow::FRAMEBUFFER, target);
        gl.bind_texture(glow::TEXTURE_2D, Some(self.capture_tex));
        gl.copy_tex_sub_image_2d(
            glow::TEXTURE_2D,
            0,
            0,
            0,
            vp.left_px,
            vp.from_bottom_px,
            w,
            h,
        );

        // 2) Blur into the half-resolution blur texture.
        let bw = (w + 1) / 2;
        let bh = (h + 1) / 2;
        gl.bind_framebuffer(glow::DRAW_FRAMEBUFFER, Some(self.blur_fbo));
        gl.viewport(0, 0, bw, bh);
        gl.disable(glow::SCISSOR_TEST);
        gl.disable(glow::BLEND);
        gl.use_program(Some(self.blur_prog));
        gl.active_texture(glow::TEXTURE0);
        gl.bind_texture(glow::TEXTURE_2D, Some(self.capture_tex));
        gl.uniform_1_i32(self.blur_u.tex.as_ref(), 0);
        gl.uniform_2_f32(
            self.blur_u.src_scale.as_ref(),
            w as f32 / self.cap[0] as f32,
            h as f32 / self.cap[1] as f32,
        );
        gl.uniform_2_f32(
            self.blur_u.inv_cap.as_ref(),
            1.0 / self.cap[0] as f32,
            1.0 / self.cap[1] as f32,
        );
        gl.uniform_1_f32(self.blur_u.radius.as_ref(), (spec.blur * ppp).max(0.5));
        gl.bind_vertex_array(Some(self.vao));
        gl.draw_arrays(glow::TRIANGLE_STRIP, 0, 4);

        // 3) Draw the lensed glass shape back into the target framebuffer.
        gl.bind_framebuffer(glow::FRAMEBUFFER, target);
        gl.viewport(vp.left_px, vp.from_bottom_px, vp.width_px, vp.height_px);
        if scissor_on {
            gl.enable(glow::SCISSOR_TEST);
            gl.scissor(scissor_box[0], scissor_box[1], scissor_box[2], scissor_box[3]);
        } else {
            gl.disable(glow::SCISSOR_TEST);
        }
        gl.enable(glow::BLEND);
        gl.blend_equation_separate(glow::FUNC_ADD, glow::FUNC_ADD);
        gl.blend_func_separate(
            glow::ONE,
            glow::ONE_MINUS_SRC_ALPHA,
            glow::ONE_MINUS_DST_ALPHA,
            glow::ONE,
        );
        gl.use_program(Some(self.glass_prog));
        gl.active_texture(glow::TEXTURE0);
        gl.bind_texture(glow::TEXTURE_2D, Some(self.blur_tex));
        gl.uniform_1_i32(self.glass_u.tex.as_ref(), 0);
        gl.uniform_2_f32(
            self.glass_u.tex_scale.as_ref(),
            bw as f32 / self.blur_cap[0] as f32,
            bh as f32 / self.blur_cap[1] as f32,
        );
        gl.uniform_2_f32(self.glass_u.quad_px.as_ref(), w as f32, h as f32);
        gl.uniform_2_f32(
            self.glass_u.half_px.as_ref(),
            shape_size[0] * ppp * 0.5,
            shape_size[1] * ppp * 0.5,
        );
        gl.uniform_1_f32(self.glass_u.radius_px.as_ref(), spec.radius * ppp);
        gl.uniform_1_f32(self.glass_u.pad_px.as_ref(), spec.shadow_pad * ppp);
        gl.uniform_1_f32(self.glass_u.dpr.as_ref(), ppp);
        gl.uniform_4_f32(
            self.glass_u.tint.as_ref(),
            spec.tint[0],
            spec.tint[1],
            spec.tint[2],
            spec.tint[3],
        );
        gl.uniform_4_f32(
            self.glass_u.params.as_ref(),
            spec.refraction * ppp,
            spec.dispersion * ppp,
            spec.saturation,
            spec.spec,
        );
        gl.uniform_4_f32(
            self.glass_u.params2.as_ref(),
            spec.rim,
            spec.shadow,
            spec.border,
            spec.opacity,
        );
        gl.draw_arrays(glow::TRIANGLE_STRIP, 0, 4);
        gl.bind_vertex_array(None);
        gl.bind_texture(glow::TEXTURE_2D, None);
    }
}
