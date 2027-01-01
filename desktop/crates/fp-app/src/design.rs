//! Visual language: original layout ported from FreePlayer 0.1.6, then
//! restyled as a minimal WAVE-inspired test skin (near-black canvas, hollow
//! glass panels, pill tabs/buttons and a single ice-blue accent). Used by
//! both home presentations.

use std::sync::Arc;

use egui::epaint::RectShape;
use egui::{
    pos2, vec2, Align2, Color32, CornerRadius, FontData, FontDefinitions, FontFamily, FontId,
    Painter, Rect, Response, Sense, Shape, Stroke, StrokeKind, TextureId, Ui, Vec2,
};

// ------------------------------------------------------------------ palette

// WAVE-inspired test skin: near-black canvas, hollow glass surfaces, mist
// text and a single ice-blue accent. Primary actions are white pills with
// dark ink (see `ink_on`), matching the KUGOU WAVE desktop client.
pub const BG: Color32 = Color32::from_rgb(0x05, 0x05, 0x06);
// Translucent "liquid glass" surfaces: cards/drawers let the blurred cover
// backdrop show through instead of painting an opaque panel.
pub const SURFACE: Color32 = Color32::from_rgba_premultiplied(17, 19, 24, 200);
pub const SURFACE2: Color32 = Color32::from_rgba_premultiplied(28, 31, 39, 190);
pub const BORDER: Color32 = Color32::from_rgba_premultiplied(24, 24, 24, 24);
pub const TEXT: Color32 = Color32::from_rgb(0xF1, 0xF2, 0xF3);
pub const TEXT2: Color32 = Color32::from_rgb(0xAD, 0xB0, 0xB7);
pub const TEXT3: Color32 = Color32::from_rgb(0x6C, 0x70, 0x7A);
pub const ACCENT: Color32 = Color32::from_rgb(0x9E, 0xB6, 0xED);
/// Primary filled surfaces use the mist-white pill; `ink_on` picks the dark
/// ink so contrast stays above 12:1.
pub const ACCENT_FILL: Color32 = Color32::from_rgb(0xF1, 0xF2, 0xF3);
pub const LIKE: Color32 = Color32::from_rgb(0xFF, 0x6B, 0x81);
pub const SUCCESS: Color32 = Color32::from_rgb(0x6F, 0xCF, 0x97);
pub const WARNING: Color32 = Color32::from_rgb(0xE5, 0xB5, 0x67);
pub const TOAST_BG: Color32 = Color32::from_rgba_premultiplied(19, 21, 25, 232);

/// Stacked uppercase wordmark used in the top-left corner (WAVE logo style).
pub fn paint_wordmark(painter: &Painter, left: f32, center_y: f32, color: Color32) {
    let font = display_font(15.0);
    painter.text(
        pos2(left, center_y - 8.0),
        Align2::LEFT_CENTER,
        "FREE",
        font.clone(),
        color,
    );
    painter.text(
        pos2(left, center_y + 8.0),
        Align2::LEFT_CENTER,
        "PLAYER",
        font,
        color,
    );
}

/// Pick legible ink for a filled surface (white pills get near-black text).
pub fn ink_on(fill: Color32) -> Color32 {
    let luminance = (0.2126 * fill.r() as f32
        + 0.7152 * fill.g() as f32
        + 0.0722 * fill.b() as f32)
        / 255.0;
    if luminance > 0.58 {
        BG
    } else {
        Color32::WHITE
    }
}

/// Translucent glass panel used by the floating rail, search sheet and cards.
/// egui has no backdrop blur, so a dark translucent fill + hairline border
/// carries the same layered look over artwork.
/// Liquid-glass specular layer used by every control and panel: a soft top
/// band, a bright top rim and a 1px hairline stroke. egui has no backdrop
/// blur, so the sheen + translucent fill carries the glass read over artwork.
pub fn paint_glass_sheen(painter: &Painter, rect: Rect, radius: f32, p: Palette) {
    let light = p.bg.r() > 128;
    let inner = rect.shrink(1.0);
    if inner.width() <= 2.0 || inner.height() <= 2.0 {
        return;
    }
    let r = radius.round().clamp(0.0, 255.0) as u8;
    let band_h = (inner.height() * 0.46).clamp(1.0, 18.0);
    let band = Rect::from_min_size(inner.min, vec2(inner.width(), band_h));
    let top = if light {
        Color32::from_white_alpha(96)
    } else {
        Color32::from_white_alpha(30)
    };
    painter.rect_filled(
        band,
        CornerRadius {
            nw: r.saturating_sub(1),
            ne: r.saturating_sub(1),
            sw: 0,
            se: 0,
        },
        top,
    );
    let rim_color = if light {
        Color32::from_white_alpha(215)
    } else {
        Color32::from_white_alpha(56)
    };
    let inset = (radius * 0.55)
        .min((inner.width() * 0.5 - 1.0).max(0.0));
    if inset > 0.0 {
        painter.line_segment(
            [
                pos2(inner.left() + inset, inner.top() + 0.5),
                pos2(inner.right() - inset, inner.top() + 0.5),
            ],
            Stroke::new(1.0, rim_color),
        );
    }
}

pub fn paint_glass_panel(painter: &Painter, rect: Rect, radius: f32, p: Palette) {
    let light = p.bg.r() > 128;
    let radius_u8 = radius.round().clamp(0.0, 255.0) as u8;
    let cr = CornerRadius::same(radius_u8);
    let fill = if light {
        Color32::from_rgba_unmultiplied(0xFF, 0xFF, 0xFF, 224)
    } else {
        Color32::from_rgba_unmultiplied(0x0D, 0x0F, 0x14, 176)
    };
    painter.add(Shape::Rect(
        RectShape::filled(
            rect.translate(vec2(0.0, 10.0)),
            cr,
            Color32::from_black_alpha(if light { 18 } else { 56 }),
        )
        .with_blur_width(26.0),
    ));
    painter.add(Shape::rect_filled(rect, cr, fill));
    paint_glass_sheen(painter, rect, radius, p);
    painter.rect_stroke(
        rect,
        cr,
        Stroke::new(1.0, p.border),
        StrokeKind::Inside,
    );
}
#[derive(Clone, Copy, Debug)]
pub struct Palette {
    pub bg: Color32,
    pub surface: Color32,
    pub surface2: Color32,
    pub border: Color32,
    pub text: Color32,
    pub text2: Color32,
    pub text3: Color32,
    pub accent: Color32,
    pub accent_fill: Color32,
}

pub const DARK: Palette = Palette {
    bg: BG,
    surface: SURFACE,
    surface2: SURFACE2,
    border: BORDER,
    text: TEXT,
    text2: TEXT2,
    text3: TEXT3,
    accent: ACCENT,
    accent_fill: ACCENT_FILL,
};

pub const LIGHT: Palette = Palette {
    bg: Color32::from_rgb(0xEE, 0xEF, 0xED),
    surface: Color32::from_rgba_premultiplied(236, 236, 236, 236),
    surface2: Color32::from_rgba_premultiplied(205, 205, 203, 214),
    border: Color32::from_rgba_premultiplied(0, 0, 0, 22),
    text: Color32::from_rgb(0x14, 0x15, 0x1A),
    text2: Color32::from_rgb(0x54, 0x57, 0x5F),
    text3: Color32::from_rgb(0x75, 0x7B, 0x85),
    accent: Color32::from_rgb(0x33, 0x50, 0xC4),
    accent_fill: Color32::from_rgb(0x14, 0x15, 0x1A),
};

pub const SIDEBAR: f32 = 208.0;
pub const SIDEBAR_COMPACT: f32 = 68.0;
pub const COMPACT_WIDTH: f32 = 1100.0;
pub const TITLE_BAR: f32 = 52.0;

// ------------------------------------------------------------------- layout
// One documented scale for every browsing page, so headers, controls and
// panels share the same rhythm instead of one-off values.

/// Browsing-page frame: content starts 24 pt below the title bar with a 32 pt
/// side gutter (identical on search, lists, library, settings and feedback).
pub const PAGE_TOP: f32 = 24.0;
pub const PAGE_SIDE: f32 = 32.0;
pub const PAGE_BOTTOM: f32 = 20.0;
/// Title above the first control: more air above the heading than below it.
pub const PAGE_TITLE: f32 = 26.0;
pub const PAGE_HEADER_GAP: f32 = 20.0;
/// Dense collection pages put their filter tabs closer to the title.
pub const COLLECTION_GAP: f32 = 12.0;
pub const SECTION_TITLE: f32 = 19.0;

/// Control scale: primary and secondary buttons share one height; compact
/// choice chips are one step smaller.
pub const CONTROL_H: f32 = 36.0;
pub const CHOICE_H: f32 = 30.0;
pub const CARD_RADIUS: u8 = 18;

/// Page heading with one measure everywhere (search, library, lists,
/// settings, feedback, and the media/info headings on dark video).
pub fn page_title(text: impl Into<String>, color: Color32) -> egui::RichText {
    egui::RichText::new(text)
        .font(display_font(PAGE_TITLE))
        .color(color)
}

/// Browsing pages collapse the sidebar before the content column gets too
/// narrow for two-line cards and the search field.
pub fn sidebar_width(viewport_width: f32) -> f32 {
    if viewport_width < COMPACT_WIDTH {
        SIDEBAR_COMPACT
    } else {
        SIDEBAR
    }
}

/// The source page in 0.1.6 is drawn as a machine room, not as cards: square
/// steel plates, one lit channel, monospaced labels and a single warm lamp.
pub mod console {
    use egui::{Color32, FontId};

    pub const INK: Color32 = Color32::from_rgb(0x0A, 0x0B, 0x0B);
    pub const RAISED: Color32 = Color32::from_rgb(0x13, 0x15, 0x15);
    pub const BONE: Color32 = Color32::from_rgb(0xE9, 0xE4, 0xD7);
    pub const FOG: Color32 = Color32::from_rgb(0x8E, 0x93, 0x8C);
    pub const FAINT: Color32 = Color32::from_rgb(0x7E, 0x83, 0x7C);
    pub const LINE: Color32 = Color32::from_rgba_unmultiplied_const(0xE9, 0xE4, 0xD7, 0x24);
    pub const SIGNAL: Color32 = Color32::from_rgb(0xFF, 0x4B, 0x2C);

    pub fn mono(size: f32) -> FontId {
        FontId::monospace(size)
    }
}

/// A soft radial lamp used by the machine-room background. egui has no
/// gradient brush, so a triangle fan with vertex alpha is the cheapest way to
/// get the reference's single warm glow.
pub fn paint_lamp(painter: &Painter, center: egui::Pos2, radius: f32) {
    use egui::epaint::Vertex;
    let mut mesh = egui::Mesh::default();
    let center_color = Color32::from_rgba_unmultiplied(0xFF, 0x4B, 0x2C, 0x18);
    let edge_color = Color32::from_rgba_unmultiplied(0xFF, 0x4B, 0x2C, 0x00);
    mesh.vertices.push(Vertex {
        pos: center,
        uv: egui::Pos2::ZERO,
        color: center_color,
    });
    let segments = 48;
    for i in 0..=segments {
        let angle = i as f32 / segments as f32 * std::f32::consts::TAU;
        mesh.vertices.push(Vertex {
            pos: center + vec2(angle.cos(), angle.sin()) * radius,
            uv: egui::Pos2::ZERO,
            color: edge_color,
        });
    }
    for i in 1..=segments {
        mesh.add_triangle(0, i as u32, i as u32 + 1);
    }
    painter.add(Shape::mesh(mesh));
}

// Material Icons glyphs from the reference client's tree-shaken subset.
pub mod icon {
    pub const HOME: &str = "\u{f107}";
    pub const SEARCH: &str = "\u{f013d}";
    pub const LEADERBOARD: &str = "\u{f848}";
    pub const FIBER_NEW: &str = "\u{f055}";
    pub const CATEGORY: &str = "\u{ef37}";
    pub const HISTORY: &str = "\u{e314}";
    pub const FAVORITE: &str = "\u{f738}";
    pub const FAVORITE_BORDER: &str = "\u{f737}";
    pub const NOTIFICATIONS: &str = "\u{f0027}";
    pub const DOWNLOAD: &str = "\u{eff2}";
    pub const SETTINGS: &str = "\u{f36e}";
    pub const PERSON: &str = "\u{f006c}";
    pub const REFRESH: &str = "\u{f00e9}";
    pub const PLAY: &str = "\u{f00a0}";
    pub const PAUSE: &str = "\u{f0056}";
    pub const VOLUME: &str = "\u{e6c5}";
    pub const VOLUME_OFF: &str = "\u{e6c4}";
    pub const FULLSCREEN: &str = "\u{e2cb}";
    pub const COMMENT: &str = "\u{e155}";
    pub const CLOSE: &str = "\u{f647}";
    pub const REMOVE: &str = "\u{e516}";
    pub const MAXIMIZE: &str = "\u{e1ae}";
    pub const EXPAND: &str = "\u{e246}";
}

pub fn mix(a: Color32, b: Color32, t: f32) -> Color32 {
    let t = t.clamp(0.0, 1.0);
    let lerp = |x: u8, y: u8| (x as f32 + (y as f32 - x as f32) * t).round() as u8;
    Color32::from_rgba_unmultiplied(
        lerp(a.r(), b.r()),
        lerp(a.g(), b.g()),
        lerp(a.b(), b.b()),
        lerp(a.a(), b.a()),
    )
}

pub fn with_alpha(color: Color32, alpha: f32) -> Color32 {
    Color32::from_rgba_unmultiplied(
        color.r(),
        color.g(),
        color.b(),
        (alpha.clamp(0.0, 1.0) * 255.0) as u8,
    )
}

/// The reference rail's bookmark glyph is not part of the tree-shaken icon
/// subset, so draw it: a ribbon with a notch at the bottom.
pub fn paint_bookmark(painter: &Painter, center: egui::Pos2, color: Color32, filled: bool) {
    let w = 8.5;
    let h = 12.0;
    let points = vec![
        pos2(center.x - w, center.y - h),
        pos2(center.x + w, center.y - h),
        pos2(center.x + w, center.y + h),
        pos2(center.x, center.y + h * 0.45),
        pos2(center.x - w, center.y + h),
    ];
    if filled {
        let mut mesh = egui::Mesh::default();
        for point in points {
            mesh.colored_vertex(point, color);
        }
        mesh.add_triangle(0, 1, 2);
        mesh.add_triangle(0, 2, 3);
        mesh.add_triangle(0, 3, 4);
        painter.add(Shape::mesh(mesh));
    } else {
        let mut outline = points;
        outline.push(pos2(center.x - w, center.y - h));
        painter.add(Shape::line(outline, Stroke::new(1.8, color)));
    }
}

/// Share glyph drawn to match the Material icon weight; the tree-shaken icon
/// subset does not ship a `share` codepoint.
pub fn paint_share(painter: &Painter, center: egui::Pos2, color: Color32, size: f32) {
    let s = size * 0.5;
    let stroke = Stroke::new((size * 0.085).max(1.4), color);
    painter.add(Shape::line(
        vec![
            pos2(center.x - s * 0.72, center.y),
            pos2(center.x - s * 0.72, center.y + s * 0.72),
            pos2(center.x + s * 0.72, center.y + s * 0.72),
            pos2(center.x + s * 0.72, center.y),
        ],
        stroke,
    ));
    painter.add(Shape::line(
        vec![
            pos2(center.x, center.y + s * 0.35),
            pos2(center.x, center.y - s * 0.82),
        ],
        stroke,
    ));
    painter.add(Shape::line(
        vec![
            pos2(center.x - s * 0.42, center.y - s * 0.4),
            pos2(center.x, center.y - s * 0.82),
            pos2(center.x + s * 0.42, center.y - s * 0.4),
        ],
        stroke,
    ));
}

/// Skip / previous transport glyph.
pub fn paint_skip(painter: &Painter, center: egui::Pos2, color: Color32, forward: bool, size: f32) {
    let h = size * 0.34;
    let tri = size * 0.32;
    let bar = (size * 0.09).max(1.8);
    let direction = if forward { 1.0 } else { -1.0 };
    let tip = center.x + direction * (tri + bar * 0.7);
    let base = center.x - direction * (tri * 0.7);
    painter.add(Shape::convex_polygon(
        vec![
            pos2(base, center.y - h),
            pos2(base, center.y + h),
            pos2(tip, center.y),
        ],
        color,
        Stroke::NONE,
    ));
    let bar_x = center.x + direction * (tri + bar * 1.1);
    painter.rect_filled(
        Rect::from_center_size(pos2(bar_x, center.y), vec2(bar, h * 2.0)),
        0.0,
        color,
    );
}

/// Replay / forward 10 seconds glyph, drawn as a circular arrow plus "10".
pub fn paint_seek(painter: &Painter, center: egui::Pos2, color: Color32, forward: bool, size: f32) {
    let radius = size * 0.34;
    let stroke = Stroke::new((size * 0.085).max(1.4), color);
    let start = if forward { -0.72 } else { 0.72 };
    let sweep = if forward { 4.9 } else { -4.9 };
    let mut points = Vec::new();
    let steps = 22;
    for i in 0..=steps {
        let angle = start + sweep * (i as f32 / steps as f32);
        points.push(center + vec2(angle.cos(), angle.sin()) * radius);
    }
    painter.add(Shape::line(points.clone(), stroke));
    let last = *points.last().unwrap();
    let prev = points[points.len() - 2];
    let tangent = (last - prev).normalized();
    let normal = vec2(-tangent.y, tangent.x);
    let head = size * 0.13;
    painter.add(Shape::line(
        vec![
            last - tangent * head + normal * head,
            last,
            last - tangent * head - normal * head,
        ],
        stroke,
    ));
    painter.text(
        center,
        egui::Align2::CENTER_CENTER,
        "10",
        FontId::proportional((size * 0.42).max(7.0)),
        color,
    );
}

pub fn icon_font(size: f32) -> FontId {
    FontId::new(size, FontFamily::Name("icons".into()))
}

// -------------------------------------------------------------------- fonts

fn system_font(path: &str) -> Option<FontData> {
    #[cfg(windows)]
    {
        use std::os::windows::fs::OpenOptionsExt;
        struct FontView {
            map: memmap2::Mmap,
            _file: std::fs::File,
        }
        impl AsRef<[u8]> for FontView {
            fn as_ref(&self) -> &[u8] {
                &self.map
            }
        }
        // Only built-in Windows font paths are used. Keep the handle open for the
        // lifetime of the mapping and deny write/delete sharing (FILE_SHARE_READ).
        if let Ok(file) = std::fs::OpenOptions::new()
            .read(true)
            .share_mode(1)
            .open(path)
        {
            // SAFETY: the handle above prevents concurrent edits to the font file.
            if let Ok(map) = unsafe { memmap2::Mmap::map(&file) } {
                return Some(FontData::from_blob(
                    Arc::new(FontView { map, _file: file }),
                    0,
                ));
            }
        }
    }
    std::fs::read(path).ok().map(FontData::from_owned)
}

pub fn install_fonts(ctx: &egui::Context, family: &str) {
    let mut fonts = FontDefinitions::default();
    let candidates: &[(&str, &str)] = match family {
        "noto" => &[
            ("cjk", r"C:\Windows\Fonts\NotoSansSC-VF.ttf"),
            ("yahei", r"C:\Windows\Fonts\msyh.ttc"),
            ("simhei", r"C:\Windows\Fonts\simhei.ttf"),
        ],
        "simhei" => &[
            ("cjk", r"C:\Windows\Fonts\simhei.ttf"),
            ("yahei", r"C:\Windows\Fonts\msyh.ttc"),
            ("noto", r"C:\Windows\Fonts\NotoSansSC-VF.ttf"),
        ],
        _ => &[
            ("cjk", r"C:\Windows\Fonts\msyh.ttc"),
            ("noto", r"C:\Windows\Fonts\NotoSansSC-VF.ttf"),
            ("simhei", r"C:\Windows\Fonts\simhei.ttf"),
        ],
    };
    let mut loaded = Vec::new();
    for (key, path) in candidates {
        if let Some(font) = system_font(path) {
            fonts.font_data.insert((*key).to_owned(), Arc::new(font));
            loaded.push((*key).to_owned());
        }
    }
    for family in [FontFamily::Proportional, FontFamily::Monospace] {
        let list = fonts.families.entry(family).or_default();
        for (index, key) in loaded.iter().enumerate() {
            list.insert(index.min(list.len()), key.clone());
        }
    }
    if let Some(font) = system_font(r"C:\Windows\Fonts\msyhbd.ttc") {
        fonts.font_data.insert("display".to_owned(), Arc::new(font));
        let mut families = vec!["display".to_owned()];
        families.extend(loaded.iter().cloned());
        fonts
            .families
            .insert(FontFamily::Name("display".into()), families);
    } else {
        let fallback = fonts
            .families
            .get(&FontFamily::Proportional)
            .cloned()
            .unwrap_or_default();
        fonts
            .families
            .insert(FontFamily::Name("display".into()), fallback);
    }
    fonts.font_data.insert(
        "icons".to_owned(),
        Arc::new(FontData::from_static(include_bytes!(
            "../assets/fonts/MaterialIcons-Regular.otf"
        ))),
    );
    fonts
        .families
        .insert(FontFamily::Name("icons".into()), vec!["icons".to_owned()]);
    ctx.set_fonts(fonts);
}

/// Heavy display face (Microsoft YaHei Bold) for page and hero titles.
pub fn display_font(size: f32) -> FontId {
    FontId::new(size, FontFamily::Name("display".into()))
}

// -------------------------------------------------------------------- style

/// Windows "Show animations" (Settings → Accessibility → Visual effects). When
/// disabled, egui transitions collapse to their end state and custom eased
/// transitions use [`motion_time`]/[`eased_progress`] to do the same.
pub fn system_animations_enabled() -> bool {
    #[cfg(windows)]
    {
        use windows::core::BOOL;
        use windows::Win32::UI::WindowsAndMessaging::{
            SystemParametersInfoW, SPI_GETCLIENTAREAANIMATION, SYSTEM_PARAMETERS_INFO_UPDATE_FLAGS,
        };
        let mut enabled = BOOL(1);
        // SAFETY: SPI_GETCLIENTAREAANIMATION writes a BOOL into pvParam and
        // does not retain the pointer.
        let ok = unsafe {
            SystemParametersInfoW(
                SPI_GETCLIENTAREAANIMATION,
                std::mem::size_of::<BOOL>() as u32,
                Some(&mut enabled as *mut BOOL as *mut std::ffi::c_void),
                SYSTEM_PARAMETERS_INFO_UPDATE_FLAGS(0),
            )
        }
        .is_ok();
        if ok {
            enabled.as_bool()
        } else {
            true
        }
    }
    #[cfg(not(windows))]
    {
        true
    }
}

pub fn apply_style(ctx: &egui::Context, font_scale: f32, light: bool) {
    apply_style_with_motion(ctx, font_scale, light, system_animations_enabled());
}

pub fn apply_style_with_motion(ctx: &egui::Context, font_scale: f32, light: bool, motion: bool) {
    ctx.set_theme(if light {
        egui::Theme::Light
    } else {
        egui::Theme::Dark
    });
    let p = if light { LIGHT } else { DARK };
    let mut style = (*ctx.global_style()).clone();
    // Reset to egui's base sizes before applying the user's scale so repeated
    // settings changes do not compound.
    style.text_styles = egui::Style::default().text_styles;
    style.animation_time = if motion {
        egui::Style::default().animation_time
    } else {
        0.0
    };
    let scale = font_scale.clamp(0.85, 1.35);
    for font in style.text_styles.values_mut() {
        font.size = (font.size * scale).clamp(8.0, 42.0);
    }
    let mut visuals = if light {
        egui::Visuals::light()
    } else {
        egui::Visuals::dark()
    };
    visuals.panel_fill = p.bg;
    visuals.window_fill = p.surface;
    visuals.faint_bg_color = p.surface;
    visuals.extreme_bg_color = p.surface;
    visuals.override_text_color = Some(p.text);
    visuals.hyperlink_color = p.accent;
    visuals.selection.bg_fill = with_alpha(p.accent, 0.35);
    visuals.selection.stroke = Stroke::new(1.0, p.accent);
    visuals.window_stroke = Stroke::new(1.0, p.border);
    visuals.window_corner_radius = CornerRadius::same(18);
    for widget in [
        &mut visuals.widgets.inactive,
        &mut visuals.widgets.hovered,
        &mut visuals.widgets.active,
        &mut visuals.widgets.open,
    ] {
        widget.corner_radius = CornerRadius::same(14);
    }
    visuals.widgets.noninteractive.bg_fill = p.surface;
    visuals.widgets.noninteractive.bg_stroke = Stroke::new(1.0, p.border);
    visuals.widgets.inactive.bg_fill = p.surface2;
    visuals.widgets.inactive.weak_bg_fill = p.surface2;
    visuals.widgets.inactive.bg_stroke = Stroke::new(1.0, p.border);
    visuals.widgets.inactive.fg_stroke = Stroke::new(1.0, p.text2);
    visuals.widgets.hovered.bg_fill = mix(p.surface2, p.text, 0.08);
    visuals.widgets.hovered.weak_bg_fill = mix(p.surface2, p.text, 0.08);
    visuals.widgets.hovered.bg_stroke = Stroke::new(1.0, mix(p.border, p.text, 0.18));
    visuals.widgets.hovered.fg_stroke = Stroke::new(1.0, p.text);
    visuals.widgets.active.bg_fill = mix(p.surface2, p.text, 0.12);
    visuals.widgets.active.weak_bg_fill = mix(p.surface2, p.text, 0.12);
    visuals.widgets.active.bg_stroke = Stroke::new(1.0, with_alpha(p.accent, 0.75));
    visuals.widgets.active.fg_stroke = Stroke::new(1.0, p.text);
    visuals.widgets.open.bg_fill = visuals.widgets.hovered.bg_fill;
    visuals.widgets.open.weak_bg_fill = visuals.widgets.hovered.weak_bg_fill;
    visuals.widgets.open.bg_stroke = visuals.widgets.hovered.bg_stroke;
    visuals.widgets.open.fg_stroke = Stroke::new(1.0, p.text);
    style.visuals = visuals;
    style.spacing.item_spacing = vec2(8.0, 8.0);
    style.spacing.button_padding = vec2(14.0, 8.0);
    style.spacing.scroll = egui::style::ScrollStyle::floating();
    ctx.set_global_style(style);
}

/// Wall-clock durations collapse to zero when the user or system disabled
/// animations, so one check covers every hand-timed transition.
pub fn motion_time(ctx: &egui::Context, seconds: f32) -> f32 {
    if ctx.global_style().animation_time <= 0.0 {
        0.0
    } else {
        seconds
    }
}

pub fn animate_bool(ctx: &egui::Context, id: egui::Id, on: bool, seconds: f32) -> f32 {
    ctx.animate_bool_with_time_and_easing(
        id,
        on,
        motion_time(ctx, seconds),
        egui::emath::easing::cubic_out,
    )
}

/// Vertical drawer/modal entrance: 0 while closed, 200 ms cubic-out to 1. Call
/// every frame (not only while open) so the remembered value is primed at 0
/// and the next open actually animates from the bottom.
pub fn animate_overlay(ctx: &egui::Context, id: &'static str, open: bool) -> f32 {
    ctx.animate_bool_with_time_and_easing(
        egui::Id::unique(("overlay-anim", id)),
        open,
        motion_time(ctx, 0.2),
        egui::emath::easing::cubic_out,
    )
}

/// Cubic-out progress for an elapsed-time fade, 1.0 when motion is disabled.
pub fn eased_progress(ctx: &egui::Context, elapsed: f32, duration: f32) -> f32 {
    if duration <= 0.0 || ctx.global_style().animation_time <= 0.0 {
        return 1.0;
    }
    let t = (elapsed / duration).clamp(0.0, 1.0);
    1.0 - (1.0 - t).powi(3)
}

// ------------------------------------------------------------------ drawing

pub fn paint_cover(
    painter: &Painter,
    texture: TextureId,
    rect: Rect,
    uv: Rect,
    radius: f32,
    tint: Color32,
) {
    painter.add(Shape::Rect(
        RectShape::filled(rect, CornerRadius::same(radius.round() as u8), tint)
            .with_texture(texture, uv),
    ));
}

/// Small circular activity spinner; egui has no built-in spinner shape we
/// can colour for the dark player overlay.
/// White poster-style primary action used on the full-bleed showcase banner.
pub fn showcase_solid(ui: &mut Ui, label: &str) -> Response {
    let font = FontId::proportional(13.0);
    let galley = ui
        .painter()
        .layout_no_wrap(label.to_string(), font, Color32::BLACK);
    let (rect, response) =
        ui.allocate_exact_size(vec2(galley.size().x + 58.0, 38.0), Sense::click());
    response.widget_info(|| egui::WidgetInfo::labeled(egui::Role::Button, ui.is_enabled(), label));
    let hover = hover_amount(ui, &response);
    let ink = Color32::from_rgb(0x0B, 0x0B, 0x0B);
    ui.painter().rect_filled(
        rect,
        CornerRadius::same(19),
        mix(Color32::WHITE, Color32::from_rgb(0xE4, 0xE4, 0xE4), hover),
    );
    let icon_center = egui::pos2(rect.left() + 20.0, rect.center().y);
    ui.painter().text(
        icon_center,
        Align2::CENTER_CENTER,
        icon::PLAY,
        icon_font(15.0),
        ink,
    );
    ui.painter().galley_with_override_text_color(
        egui::pos2(rect.left() + 32.0, rect.center().y - galley.size().y * 0.5),
        galley,
        ink,
    );
    if response.has_focus() {
        paint_focus_ring(ui.painter(), rect, 2.0);
    }
    response.on_hover_cursor(egui::CursorIcon::PointingHand)
}

/// Hairline ghost action that sits next to `showcase_solid`.
pub fn showcase_ghost(ui: &mut Ui, label: &str) -> Response {
    let font = FontId::proportional(13.0);
    let galley = ui
        .painter()
        .layout_no_wrap(label.to_string(), font, Color32::WHITE);
    let (rect, response) =
        ui.allocate_exact_size(vec2(galley.size().x + 36.0, 38.0), Sense::click());
    response.widget_info(|| egui::WidgetInfo::labeled(egui::Role::Button, ui.is_enabled(), label));
    let hover = hover_amount(ui, &response);
    if hover > 0.01 {
        ui.painter().rect_filled(
            rect,
            CornerRadius::same(19),
            Color32::from_white_alpha((22.0 * hover) as u8),
        );
    }
    ui.painter().rect_stroke(
        rect,
        CornerRadius::same(19),
        egui::Stroke::new(1.0, Color32::from_white_alpha((150.0 + 80.0 * hover) as u8)),
        egui::StrokeKind::Inside,
    );
    ui.painter().galley_with_override_text_color(
        egui::pos2(
            rect.center().x - galley.size().x * 0.5,
            rect.center().y - galley.size().y * 0.5,
        ),
        galley,
        mix(Color32::from_white_alpha(215), Color32::WHITE, hover),
    );
    if response.has_focus() {
        paint_focus_ring(ui.painter(), rect, 2.0);
    }
    response.on_hover_cursor(egui::CursorIcon::PointingHand)
}

pub fn paint_spinner(painter: &Painter, center: egui::Pos2, radius: f32, time: f64) {
    let phase = (time * 7.0) as f32;
    for index in 0..12 {
        let angle = phase + index as f32 * std::f32::consts::TAU / 12.0;
        let position = center + vec2(angle.cos(), angle.sin()) * radius;
        let strength = 1.0 - index as f32 / 12.0;
        painter.circle_filled(
            position,
            (radius * 0.09).max(1.2),
            Color32::from_white_alpha((40.0 + 190.0 * strength) as u8),
        );
    }
}

pub fn paint_focus_ring(painter: &Painter, rect: Rect, radius: f32) {
    paint_focus_ring_colored(painter, rect, radius, with_alpha(ACCENT, 0.9));
}

pub fn paint_focus_ring_colored(painter: &Painter, rect: Rect, radius: f32, color: Color32) {
    painter.add(Shape::rect_stroke(
        rect.expand(2.0),
        CornerRadius::same((radius.max(0.0) + 2.0) as u8),
        Stroke::new(2.0, color),
        StrokeKind::Outside,
    ));
}

pub fn paint_skeleton(painter: &Painter, rect: Rect, radius: f32, time: f64, palette: Palette) {
    let pulse = ((time * 2.2).sin() * 0.5 + 0.5) as f32;
    let color = mix(palette.surface2, palette.surface, 0.2 + 0.45 * pulse);
    painter.add(Shape::rect_filled(
        rect,
        CornerRadius::same(radius.round() as u8),
        color,
    ));
}

pub fn paint_shadow(painter: &Painter, rect: Rect, radius: f32, color: Color32, blur: f32) {
    painter.add(Shape::Rect(
        RectShape::filled(rect, CornerRadius::same(radius.round() as u8), color)
            .with_blur_width(blur.max(0.0)),
    ));
}

pub fn cover_uv(image_size: Vec2, target: Rect) -> Rect {
    if image_size.x <= 0.0 || image_size.y <= 0.0 {
        return Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0));
    }
    let image_aspect = image_size.x / image_size.y;
    let target_aspect = target.width() / target.height().max(1.0);
    if image_aspect > target_aspect {
        let width = target_aspect / image_aspect;
        let x = (1.0 - width) / 2.0;
        Rect::from_min_max(pos2(x, 0.0), pos2(x + width, 1.0))
    } else {
        let height = image_aspect / target_aspect;
        let y = (1.0 - height) / 2.0;
        Rect::from_min_max(pos2(0.0, y), pos2(1.0, y + height))
    }
}

/// Top→bottom mask used by the reference slides:
/// 0x8C000000 → 0x14000000 at 22% → 0x66000000 at 55% → 0xF2000000.
pub fn paint_portal_mask(painter: &Painter, rect: Rect) {
    let stops = [
        (0.0, Color32::from_rgba_premultiplied(0, 0, 0, 0x8C)),
        (0.22, Color32::from_rgba_premultiplied(0, 0, 0, 0x14)),
        (0.55, Color32::from_rgba_premultiplied(0, 0, 0, 0x66)),
        (1.0, Color32::from_rgba_premultiplied(0, 0, 0, 0xF2)),
    ];
    let mut mesh = egui::Mesh::default();
    for (index, (t, color)) in stops.iter().enumerate() {
        let y = rect.top() + rect.height() * t;
        mesh.colored_vertex(pos2(rect.left(), y), *color);
        mesh.colored_vertex(pos2(rect.right(), y), *color);
        if index > 0 {
            let base = ((index - 1) * 2) as u32;
            mesh.add_triangle(base, base + 1, base + 2);
            mesh.add_triangle(base + 1, base + 2, base + 3);
        }
    }
    painter.add(Shape::mesh(mesh));
}

pub fn paint_vertical_scrim(painter: &Painter, rect: Rect, top: Color32, bottom: Color32) {
    let mut mesh = egui::Mesh::default();
    mesh.colored_vertex(rect.left_top(), top);
    mesh.colored_vertex(rect.right_top(), top);
    mesh.colored_vertex(rect.right_bottom(), bottom);
    mesh.colored_vertex(rect.left_bottom(), bottom);
    mesh.add_triangle(0, 1, 2);
    mesh.add_triangle(0, 2, 3);
    painter.add(Shape::mesh(mesh));
}

/// Three-stop horizontal wash, used by the detail backdrop.
pub fn paint_horizontal_gradient(
    painter: &Painter,
    rect: Rect,
    left: Color32,
    middle: Color32,
    right: Color32,
) {
    let mid_x = rect.center().x;
    let mut mesh = egui::Mesh::default();
    mesh.colored_vertex(rect.left_top(), left);
    mesh.colored_vertex(pos2(mid_x, rect.top()), middle);
    mesh.colored_vertex(pos2(mid_x, rect.bottom()), middle);
    mesh.colored_vertex(rect.left_bottom(), left);
    mesh.add_triangle(0, 1, 2);
    mesh.add_triangle(0, 2, 3);
    let mut mesh2 = egui::Mesh::default();
    mesh2.colored_vertex(pos2(mid_x, rect.top()), middle);
    mesh2.colored_vertex(rect.right_top(), right);
    mesh2.colored_vertex(rect.right_bottom(), right);
    mesh2.colored_vertex(pos2(mid_x, rect.bottom()), middle);
    mesh2.add_triangle(0, 1, 2);
    mesh2.add_triangle(0, 2, 3);
    painter.add(Shape::mesh(mesh));
    painter.add(Shape::mesh(mesh2));
}

/// Draw the playback texture into `rect`.
///
/// Draws the video texture with explicit UVs, so the player can show only the
/// picture area of a letterboxed output texture.
pub fn paint_video_texture_uv(painter: &Painter, texture: TextureId, rect: Rect, uv: Rect) {
    let mut mesh = egui::Mesh::with_texture(texture);
    let white = Color32::WHITE;
    mesh.vertices.push(egui::epaint::Vertex {
        pos: rect.left_top(),
        uv: pos2(uv.left(), uv.top()),
        color: white,
    });
    mesh.vertices.push(egui::epaint::Vertex {
        pos: rect.right_top(),
        uv: pos2(uv.right(), uv.top()),
        color: white,
    });
    mesh.vertices.push(egui::epaint::Vertex {
        pos: rect.right_bottom(),
        uv: pos2(uv.right(), uv.bottom()),
        color: white,
    });
    mesh.vertices.push(egui::epaint::Vertex {
        pos: rect.left_bottom(),
        uv: pos2(uv.left(), uv.bottom()),
        color: white,
    });
    mesh.add_triangle(0, 1, 2);
    mesh.add_triangle(0, 2, 3);
    painter.add(Shape::mesh(mesh));
}

pub fn paint_horizontal_scrim(painter: &Painter, rect: Rect, from: Color32, to: Color32) {
    let mut mesh = egui::Mesh::default();
    mesh.colored_vertex(rect.left_top(), from);
    mesh.colored_vertex(rect.right_top(), to);
    mesh.colored_vertex(rect.right_bottom(), to);
    mesh.colored_vertex(rect.left_bottom(), from);
    mesh.add_triangle(0, 1, 2);
    mesh.add_triangle(0, 2, 3);
    painter.add(Shape::mesh(mesh));
}

pub fn text_width(ui: &Ui, text: &str, size: f32) -> f32 {
    ui.painter()
        .layout_no_wrap(text.to_owned(), FontId::proportional(size), TEXT)
        .size()
        .x
}

pub fn ellipsize(ui: &Ui, text: &str, size: f32, max_width: f32) -> String {
    ellipsize_font(ui, text, FontId::proportional(size), max_width)
}

/// Like [`ellipsize`], but measures with the exact font the caller will paint
/// (display/bold headings and monospace metadata are wider than proportional).
pub fn ellipsize_font(ui: &Ui, text: &str, font: FontId, max_width: f32) -> String {
    let full = ui
        .painter()
        .layout_no_wrap(text.to_owned(), font.clone(), TEXT);
    if full.size().x <= max_width {
        return text.to_owned();
    }
    // Byte boundaries avoid a Vec<char> copy and one extra String allocation
    // per binary-search probe while keeping exact character-count semantics.
    let mut boundaries: Vec<usize> = text.char_indices().map(|(index, _)| index).collect();
    boundaries.push(text.len());
    let chars = boundaries.len() - 1;
    let mut low = 0usize;
    let mut high = chars;
    while low < high {
        let mid = (low + high).div_ceil(2);
        let end = boundaries[mid];
        let mut candidate = String::with_capacity(end + 3);
        candidate.push_str(&text[..end]);
        candidate.push('…');
        let width = ui
            .painter()
            .layout_no_wrap(candidate, font.clone(), TEXT)
            .size()
            .x;
        if width <= max_width {
            low = mid;
        } else {
            high = mid - 1;
        }
    }
    let end = boundaries[low];
    let mut out = String::with_capacity(end + 3);
    out.push_str(&text[..end]);
    out.push('…');
    out
}

/// Full-window modal scrim that consumes pointer clicks so widgets painted
/// earlier on the page cannot be activated through a modal prompt. It also
/// registers its area as the modal layer, which keeps keyboard focus traversal
/// inside the prompt above it. Show the card itself in a higher `Order`
/// (e.g. `Order::Tooltip`) afterwards. Returns whether the scrim was clicked.
pub fn modal_scrim_clicked(
    ctx: &egui::Context,
    screen: Rect,
    color: Color32,
    salt: &'static str,
) -> bool {
    let area = egui::Area::new(egui::Id::unique(("modal-scrim", salt)))
        .order(egui::Order::Foreground)
        .fixed_pos(screen.min)
        .show(ctx, |ui| {
            let (rect, response) = ui.allocate_exact_size(screen.size(), Sense::CLICK);
            ui.painter().rect_filled(rect, 0.0, color);
            response
        });
    ctx.memory_mut(|memory| memory.set_modal_layer(area.response.layer_id));
    area.inner.clicked()
}

pub fn modal_scrim(ctx: &egui::Context, screen: Rect, color: Color32, salt: &'static str) {
    let _ = modal_scrim_clicked(ctx, screen, color, salt);
}

// ------------------------------------------------------------------ widgets

/// Top tab with the reference underline.
/// WAVE-style pill tab: active is a mist-white pill with dark ink; inactive
/// is a translucent glass chip so it stays readable over any artwork.
pub fn feed_tab(ui: &mut Ui, label: &str, active: bool) -> Response {
    let galley = ui
        .painter()
        .layout_no_wrap(label.to_owned(), FontId::proportional(13.0), TEXT);
    let (rect, response) =
        ui.allocate_exact_size(vec2(galley.size().x + 30.0, 34.0), Sense::click());
    response.widget_info(|| {
        egui::WidgetInfo::selected(egui::Role::Button, ui.is_enabled(), active, label)
    });
    let hover = hover_amount(ui, &response);
    let painter = ui.painter();
    let fill = if active {
        Color32::from_rgb(0xF1, 0xF2, 0xF3)
    } else {
        Color32::from_rgba_unmultiplied(0x0A, 0x0A, 0x0C, (120.0 + 40.0 * hover) as u8)
    };
    painter.add(Shape::rect_filled(rect, CornerRadius::same(17), fill));
    paint_glass_sheen(painter, rect, 17.0, DARK);
    if !active {
        painter.rect_stroke(
            rect,
            CornerRadius::same(17),
            Stroke::new(1.0, Color32::from_rgba_unmultiplied(255, 255, 255, 30)),
            StrokeKind::Inside,
        );
    }
    let color = if active {
        BG
    } else {
        mix(Color32::from_white_alpha(205), Color32::WHITE, hover)
    };
    painter.galley_with_override_text_color(rect.center() - galley.size() / 2.0, galley, color);
    if response.has_focus() {
        paint_focus_ring(painter, rect, 17.0);
    }
    response.on_hover_cursor(egui::CursorIcon::PointingHand)
}

pub fn primary_pill(ui: &mut Ui, label: &str) -> Response {
    let enabled = ui.is_enabled();
    let galley = ui
        .painter()
        .layout_no_wrap(label.to_owned(), display_font(13.5), Color32::WHITE);
    let size = vec2(galley.size().x + 46.0, CONTROL_H);
    let (rect, response) = ui.allocate_exact_size(size, Sense::click());
    response.widget_info(|| egui::WidgetInfo::labeled(egui::Role::Button, enabled, label));
    let hover = if enabled {
        hover_amount(ui, &response)
    } else {
        0.0
    };
    let painter = ui.painter();
    let pressed = enabled && response.is_pointer_button_down_on();
    let fill = if !enabled {
        mix(ACCENT_FILL, Color32::from_rgb(0x3A, 0x3D, 0x44), 0.72)
    } else {
        let fill = mix(ACCENT_FILL, ACCENT, 0.25 * hover);
        if pressed {
            mix(fill, Color32::BLACK, 0.12)
        } else {
            fill
        }
    };
    painter.add(Shape::rect_filled(rect, CornerRadius::same(18), fill));
    paint_glass_sheen(painter, rect, 18.0, DARK);
    let ripple = animate_bool(ui.ctx(), response.id.with("ripple"), pressed, 0.32);
    if pressed && ripple > 0.01 {
        let pos = ui
            .input(|input| input.pointer.interact_pos())
            .unwrap_or(rect.center());
        let center = pos2(
            pos.x.clamp(rect.left(), rect.right()),
            pos.y.clamp(rect.top(), rect.bottom()),
        );
        painter.with_clip_rect(rect).circle_filled(
            center,
            rect.size().max_elem() * 0.85 * ripple,
            Color32::from_black_alpha(((1.0 - ripple) * 26.0) as u8),
        );
    }
    painter.galley_with_override_text_color(
        rect.center() - galley.size() / 2.0,
        galley,
        if enabled {
            ink_on(fill)
        } else {
            Color32::from_white_alpha(150)
        },
    );
    if response.has_focus() {
        paint_focus_ring(painter, rect, 18.0);
    }
    if enabled {
        response.on_hover_cursor(egui::CursorIcon::PointingHand)
    } else {
        response
    }
}

pub fn page_rect(body: Rect, max_width: f32) -> Rect {
    content_rect(body, max_width, sidebar_width(body.width()))
}

pub fn local_page_rect(body: Rect) -> Rect {
    content_rect(body, 1180.0, 0.0)
}

fn content_rect(body: Rect, max_width: f32, rail: f32) -> Rect {
    let gap = if body.width() < COMPACT_WIDTH {
        20.0
    } else {
        PAGE_SIDE
    };
    let x = body.left() + rail + gap;
    let available = (body.right() - gap - x).max(0.0);
    let width = available.min(if rail == 0.0 { max_width } else { 1280.0 });
    let left = x + (available - width) * 0.5;
    let top = body.top()
        + if body.height() < 600.0 {
            16.0
        } else {
            PAGE_TOP
        };
    Rect::from_min_size(
        pos2(left, top),
        vec2(
            width.min(max_width),
            (body.bottom() - top - PAGE_BOTTOM).max(0.0),
        ),
    )
}

pub fn nav_bounds(rect: Rect, compact: bool) -> Rect {
    let gap = if compact { 14.0 } else { 16.0 };
    let footer = if compact { 142.0 } else { 106.0 };
    Rect::from_min_max(
        pos2(rect.left() + gap, rect.top() + 16.0),
        pos2(
            rect.right() - gap,
            (rect.bottom() - footer).max(rect.top() + 16.0),
        ),
    )
}

pub fn navigation(ui: &mut Ui, rect: Rect, compact: bool, contents: impl FnOnce(&mut Ui)) {
    let bounds = nav_bounds(rect, compact);
    let mut pane = ui.new_child(
        egui::UiBuilder::new()
            .id_salt("browse-navigation")
            .max_rect(bounds)
            .layout(egui::Layout::top_down(egui::Align::Min)),
    );
    pane.set_clip_rect(ui.clip_rect().intersect(bounds));
    pane.spacing_mut().item_spacing = vec2(0.0, 2.0);
    egui::ScrollArea::vertical()
        .id_salt("navigation-list")
        .auto_shrink([false, false])
        .show(&mut pane, contents);
}

pub fn hover_amount(ui: &Ui, response: &Response) -> f32 {
    ui.ctx().animate_bool_with_time_and_easing(
        response.id.with("hover"),
        response.hovered(),
        0.105_f32.min(ui.style().animation_time),
        egui::emath::easing::cubic_out,
    )
}

pub fn nav_tile(
    ui: &mut Ui,
    glyph: &str,
    label: &str,
    active: bool,
    compact: bool,
    p: Palette,
) -> Response {
    let h = if compact { 40.0 } else { CONTROL_H };
    let (row, response) = ui.allocate_exact_size(vec2(ui.available_width(), h), Sense::click());
    response.widget_info(|| {
        egui::WidgetInfo::selected(egui::Role::Button, ui.is_enabled(), active, label)
    });
    let hover = hover_amount(ui, &response);
    let down = response.is_pointer_button_down_on();
    let painter = ui.painter();
    let rect = row.shrink2(vec2(2.0, 1.0));
    // WAVE rail: a soft glass pill marks the active row, never a hard bar.
    if active || down || hover > 0.001 {
        let alpha = if down {
            0.14
        } else if active {
            0.11
        } else {
            0.06 * hover
        };
        painter.rect_filled(rect, CornerRadius::same(12), with_alpha(p.text, alpha));
        paint_glass_sheen(painter, rect, 12.0, p);
    }
    let color = if active {
        p.text
    } else {
        mix(p.text2, p.text, hover)
    };
    if !glyph.is_empty() {
        let x = if compact {
            rect.center().x
        } else {
            rect.left() + 20.0
        };
        painter.text(
            pos2(x, rect.center().y),
            Align2::CENTER_CENTER,
            glyph,
            icon_font(18.0),
            color,
        );
    }
    if !compact {
        let offset = if glyph.is_empty() { 14.0 } else { 40.0 };
        let font = if active {
            display_font(12.5)
        } else {
            FontId::proportional(12.5)
        };
        painter.text(
            pos2(rect.left() + offset, rect.center().y),
            Align2::LEFT_CENTER,
            label,
            font,
            color,
        );
    }
    if response.has_focus() {
        paint_focus_ring(painter, rect.shrink(3.0), 9.0);
        if response.gained_focus() {
            response.scroll_to_me(None);
        }
    }
    let response = response.on_hover_cursor(egui::CursorIcon::PointingHand);
    if compact {
        response.on_hover_text(label)
    } else {
        response
    }
}

/// Palette-aware pill tab (WAVE segmented look).
pub fn feed_tab_p(ui: &mut Ui, label: &str, active: bool, p: Palette) -> Response {
    let galley = ui
        .painter()
        .layout_no_wrap(label.to_owned(), FontId::proportional(12.5), p.text);
    let (rect, response) =
        ui.allocate_exact_size(vec2(galley.size().x + 28.0, 32.0), Sense::click());
    response.widget_info(|| {
        egui::WidgetInfo::selected(egui::Role::Button, ui.is_enabled(), active, label)
    });
    let hover = hover_amount(ui, &response);
    let painter = ui.painter();
    let fill = if active {
        p.accent_fill
    } else {
        mix(with_alpha(p.text, 0.055), with_alpha(p.text, 0.10), hover)
    };
    painter.rect_filled(rect, CornerRadius::same(16), fill);
    paint_glass_sheen(painter, rect, 16.0, p);
    if !active {
        painter.rect_stroke(
            rect,
            CornerRadius::same(16),
            Stroke::new(1.0, p.border),
            StrokeKind::Inside,
        );
    }
    let ink = if active {
        ink_on(p.accent_fill)
    } else {
        mix(p.text2, p.text, hover)
    };
    painter.galley_with_override_text_color(rect.center() - galley.size() / 2.0, galley, ink);
    if response.has_focus() {
        paint_focus_ring(painter, rect, 16.0);
    }
    response.on_hover_cursor(egui::CursorIcon::PointingHand)
}

/// Reference filter option: plain text, accent + underline when selected.
pub fn filter_text(ui: &mut Ui, label: &str, active: bool, p: Palette) -> Response {
    let galley = ui
        .painter()
        .layout_no_wrap(label.to_owned(), FontId::proportional(13.0), p.text);
    let (rect, response) =
        ui.allocate_exact_size(vec2(galley.size().x + 10.0, 28.0), Sense::click());
    response.widget_info(|| {
        egui::WidgetInfo::selected(egui::Role::Button, ui.is_enabled(), active, label)
    });
    let hover = hover_amount(ui, &response);
    let painter = ui.painter();
    let color = if active {
        p.accent
    } else {
        mix(p.text2, p.text, hover)
    };
    painter.galley_with_override_text_color(
        pos2(rect.left() + 5.0, rect.center().y - galley.size().y / 2.0),
        galley,
        color,
    );
    let on = ui.ctx().animate_bool_with_time_and_easing(
        response.id.with("selected"),
        active,
        0.15_f32.min(ui.style().animation_time),
        egui::emath::easing::cubic_out,
    );
    if on > 0.01 {
        painter.add(Shape::rect_filled(
            Rect::from_center_size(
                pos2(rect.center().x, rect.bottom() - 2.0),
                vec2((rect.width() - 8.0) * on, 1.5),
            ),
            0.0,
            p.accent,
        ));
    }
    if response.has_focus() {
        paint_focus_ring(painter, rect, 4.0);
    }
    response.on_hover_cursor(egui::CursorIcon::PointingHand)
}

pub fn choice_pill(ui: &mut Ui, label: &str, active: bool, p: Palette) -> Response {
    let enabled = ui.is_enabled();
    let galley = ui
        .painter()
        .layout_no_wrap(label.to_owned(), FontId::proportional(12.0), p.text);
    let (rect, response) =
        ui.allocate_exact_size(vec2(galley.size().x + 28.0, CHOICE_H), Sense::click());
    response.widget_info(|| egui::WidgetInfo::selected(egui::Role::Button, enabled, active, label));
    let hover = if enabled {
        hover_amount(ui, &response)
    } else {
        0.0
    };
    let painter = ui.painter();
    let pressed = enabled && response.is_pointer_button_down_on();
    let fill = if active {
        let base = p.accent_fill;
        if pressed {
            mix(base, Color32::BLACK, 0.10)
        } else {
            base
        }
    } else {
        mix(
            with_alpha(p.text, 0.055),
            with_alpha(p.text, 0.11),
            hover.max(if pressed { 0.5 } else { 0.0 }),
        )
    };
    let radius = CornerRadius::same(15);
    painter.rect_filled(rect, radius, fill);
    paint_glass_sheen(painter, rect, 15.0, p);
    if !active {
        painter.rect_stroke(
            rect,
            radius,
            Stroke::new(1.0, mix(p.border, p.text, hover * 0.16)),
            StrokeKind::Inside,
        );
    }
    let ink = if active {
        if enabled {
            ink_on(p.accent_fill)
        } else {
            with_alpha(ink_on(p.accent_fill), 0.5)
        }
    } else if enabled {
        mix(p.text2, p.text, hover)
    } else {
        with_alpha(p.text2, 0.55)
    };
    painter.galley_with_override_text_color(rect.center() - galley.size() / 2.0, galley, ink);
    if enabled && response.has_focus() {
        paint_focus_ring(painter, rect, 15.0);
    }
    if enabled {
        response.on_hover_cursor(egui::CursorIcon::PointingHand)
    } else {
        response
    }
}

pub const PRIMARY_WIDTH: f32 = 84.0;

/// Align the label with the first button, even when the names wrap.
pub fn credit_row(ui: &mut Ui, label: &str, names: &[String], p: Palette) -> Option<String> {
    let mut picked = None;
    ui.horizontal_top(|ui| {
        ui.spacing_mut().item_spacing.x = 8.0;
        let (heading, _) = ui.allocate_exact_size(vec2(32.0, CONTROL_H), Sense::hover());
        ui.painter().text(
            heading.left_center(),
            Align2::LEFT_CENTER,
            label,
            FontId::proportional(12.5),
            p.text3,
        );
        ui.vertical(|ui| {
            ui.spacing_mut().interact_size.y = CONTROL_H;
            ui.horizontal_wrapped(|ui| {
                for name in names {
                    if ghost_pill_p(ui, name, p).clicked() {
                        picked = Some(name.clone());
                    }
                }
            });
        });
    });
    picked
}

pub fn ghost_pill_p(ui: &mut Ui, label: &str, p: Palette) -> Response {
    action_button(ui, label, p, false)
}

pub fn action_button(ui: &mut Ui, label: &str, p: Palette, primary: bool) -> Response {
    let enabled = ui.is_enabled();
    let galley = ui
        .painter()
        .layout_no_wrap(label.to_owned(), FontId::proportional(12.5), p.text);
    let size = vec2(
        (galley.size().x + 32.0).max(if primary { PRIMARY_WIDTH } else { 0.0 }),
        CONTROL_H,
    );
    let (rect, response) = ui.allocate_exact_size(size, Sense::click());
    let hover = if enabled {
        hover_amount(ui, &response)
    } else {
        0.0
    };
    let painter = ui.painter();
    response.widget_info(|| egui::WidgetInfo::labeled(egui::Role::Button, enabled, label));
    let pressed = enabled && response.is_pointer_button_down_on();
    let radius = CornerRadius::same(18);
    let base = if !enabled {
        mix(p.surface, p.surface2, 0.6)
    } else if primary {
        p.accent_fill
    } else {
        with_alpha(p.text, 0.055)
    };
    let fill = if pressed {
        mix(base, p.bg, 0.14)
    } else if primary {
        mix(base, Color32::WHITE, hover * 0.05)
    } else {
        mix(base, with_alpha(p.text, 0.11), hover)
    };
    painter.rect_filled(rect, radius, fill);
    paint_glass_sheen(painter, rect, 18.0, p);
    if !primary {
        painter.rect_stroke(
            rect,
            radius,
            Stroke::new(1.0, mix(p.border, p.text, hover * 0.16)),
            StrokeKind::Inside,
        );
    }
    let ink = if !enabled {
        with_alpha(if primary { ink_on(p.accent_fill) } else { p.text }, 0.45)
    } else if primary {
        ink_on(fill)
    } else {
        p.text
    };
    painter.galley_with_override_text_color(rect.center() - galley.size() / 2.0, galley, ink);
    if enabled && response.has_focus() {
        paint_focus_ring(painter, rect, 18.0);
    }
    if enabled {
        response.on_hover_cursor(egui::CursorIcon::PointingHand)
    } else {
        response
    }
}

/// Inline text action for prose and headers. Unlike the machine-room
/// `console_text_key`, it follows the page typography scale and shows a
/// focus ring and hover underline.
pub fn text_link(ui: &mut Ui, label: &str, p: Palette) -> Response {
    let enabled = ui.is_enabled();
    let galley =
        ui.painter()
            .layout_no_wrap(label.to_owned(), FontId::proportional(12.5), p.accent);
    let (rect, response) = ui.allocate_exact_size(
        vec2(galley.size().x + 8.0, 26.0_f32.max(galley.size().y + 4.0)),
        Sense::click(),
    );
    response.widget_info(|| egui::WidgetInfo::labeled(egui::Role::Link, enabled, label));
    let hover = if enabled {
        hover_amount(ui, &response)
    } else {
        0.0
    };
    let color = if enabled {
        mix(p.accent, p.text, 0.25 * hover)
    } else {
        with_alpha(p.accent, 0.5)
    };
    let pos = pos2(rect.left() + 4.0, rect.center().y - galley.size().y * 0.5);
    ui.painter()
        .galley_with_override_text_color(pos, galley.clone(), color);
    if hover > 0.01 {
        let y = pos.y + galley.size().y - 1.0;
        ui.painter().line_segment(
            [pos2(pos.x, y), pos2(pos.x + galley.size().x * hover, y)],
            Stroke::new(1.0, color),
        );
    }
    if enabled && response.has_focus() {
        paint_focus_ring(ui.painter(), rect, 5.0);
    }
    if enabled {
        response.on_hover_cursor(egui::CursorIcon::PointingHand)
    } else {
        response
    }
}

/// Reserve the clear button's space even before the first keystroke.
pub fn search_field(
    ui: &mut Ui,
    value: &mut String,
    hint: &str,
    width: f32,
    p: Palette,
) -> Response {
    let (rect, _) = ui.allocate_exact_size(vec2(width.max(96.0), CONTROL_H), Sense::hover());
    let painter = ui.painter().clone();
    let pill = CornerRadius::same((CONTROL_H * 0.5) as u8);
    let glass = crate::liquid_glass::paint(
        &painter,
        rect,
        crate::liquid_glass::GlassSpec::input(),
    );
    if !glass {
        painter.rect_filled(rect, pill, with_alpha(p.text, 0.055));
        paint_glass_sheen(&painter, rect, CONTROL_H * 0.5, p);
    }
    painter.text(
        pos2(rect.left() + 18.0, rect.center().y),
        Align2::CENTER_CENTER,
        icon::SEARCH,
        icon_font(16.0),
        p.text3,
    );
    let inner = rect.shrink2(vec2(36.0, 4.0));
    let mut response = ui.place(
        inner,
        egui::TextEdit::singleline(value)
            .hint_text(hint)
            .font(FontId::proportional(14.0))
            .text_color(p.text)
            .frame(egui::Frame::NONE)
            .margin(egui::Margin::ZERO)
            .align(egui::Align2::LEFT_CENTER)
            .desired_width(inner.width()),
    );
    if !value.is_empty() {
        let clear =
            Rect::from_center_size(pos2(rect.right() - 18.0, rect.center().y), vec2(28.0, 28.0));
        let button = ui
            .interact(clear, response.id.with("clear"), Sense::click())
            .on_hover_cursor(egui::CursorIcon::PointingHand)
            .on_hover_text("清除");
        button
            .widget_info(|| egui::WidgetInfo::labeled(egui::Role::Button, ui.is_enabled(), "清除"));
        if button.hovered() || button.has_focus() {
            painter.circle_filled(clear.center(), 12.0, p.surface2);
        }
        if button.has_focus() {
            paint_focus_ring(&painter, clear, 12.0);
        }
        painter.text(
            clear.center(),
            Align2::CENTER_CENTER,
            icon::CLOSE,
            icon_font(14.0),
            p.text2,
        );
        if button.clicked() {
            value.clear();
            response.mark_changed();
            response.request_focus();
        }
    }
    let focused = response.has_focus();
    if !glass || focused {
        let edge = if focused {
            p.accent
        } else if ui.rect_contains_pointer(rect) {
            mix(p.border, p.text, 0.25)
        } else {
            p.border
        };
        painter.rect_stroke(
            rect,
            pill,
            Stroke::new(if focused { 1.5 } else { 1.0 }, edge),
            StrokeKind::Inside,
        );
    }
    response
}

#[cfg(test)]
mod layout_tests {
    use super::*;
    #[test]
    fn rail_and_content_do_not_overlap_at_breakpoints() {
        for (width, height) in [
            (960.0, 540.0),
            (1099.0, 640.0),
            (1100.0, 540.0),
            (1440.0, 900.0),
            (2560.0, 1440.0),
        ] {
            let body = Rect::from_min_max(pos2(0.0, TITLE_BAR), pos2(width, height));
            let compact = width < COMPACT_WIDTH;
            let rail = Rect::from_min_size(body.min, vec2(sidebar_width(width), body.height()));
            let nav = nav_bounds(rail, compact);
            let first_footer_y = height - if compact { 131.0 } else { 94.0 };
            assert!(nav.bottom() < first_footer_y && nav.height() > 250.0);
            let local = local_page_rect(body);
            assert_eq!(local.center().x, body.center().x);
            assert!(local.width() <= 1180.0 && local.left() > body.left());
            let full = page_rect(body, 1280.0);
            for limit in [860.0, 980.0, 1180.0] {
                let page = page_rect(body, limit);
                assert_eq!(page.min, full.min);
                assert!(page.left() > rail.right() && page.right() < width);
                assert!(page.width() <= limit && page.height() > 400.0);
            }
        }
    }

    #[test]
    fn ellipsize_font_fits_the_painted_font_width() {
        let ctx = egui::Context::default();
        install_fonts(&ctx, "yahei");
        let mut out = ctx.run_ui(
            egui::RawInput {
                screen_rect: Some(Rect::from_min_size(egui::Pos2::ZERO, vec2(900.0, 600.0))),
                ..Default::default()
            },
            |ui| {
                let text = "A long mixed title 很长很长的标题 Very Long Title 1234567890";
                for font in [
                    FontId::proportional(16.0),
                    display_font(16.0),
                    FontId::monospace(16.0),
                ] {
                    for limit in [80.0, 160.0, 260.0] {
                        let fitted = ellipsize_font(ui, text, font.clone(), limit);
                        let width = ui
                            .painter()
                            .layout_no_wrap(fitted.clone(), font.clone(), TEXT)
                            .size()
                            .x;
                        assert!(
                            width <= limit + 0.5,
                            "font={font:?} limit={limit} width={width} fitted={fitted}"
                        );
                        assert!(fitted.ends_with('…'));
                    }
                }
                let short = "短标题";
                assert_eq!(ellipsize_font(ui, short, display_font(16.0), 500.0), short);
            },
        );
        out.textures_delta.clear();
    }

    #[test]
    fn modal_scrim_blocks_clicks_on_the_page_under_it() {
        let ctx = egui::Context::default();
        install_fonts(&ctx, "yahei");
        let screen = Rect::from_min_size(egui::Pos2::ZERO, vec2(800.0, 600.0));
        let point = pos2(400.0, 300.0);
        let mut under_clicks = 0;
        let mut card_clicks = 0;
        for step in 0..5 {
            let mut events = Vec::new();
            if step >= 2 {
                events.push(egui::Event::PointerMoved(point));
            }
            if step >= 3 {
                events.push(egui::Event::PointerButton {
                    pos: point,
                    button: egui::PointerButton::Primary,
                    pressed: step == 3,
                    modifiers: egui::Modifiers::NONE,
                });
            }
            let mut out = ctx.run_ui(
                egui::RawInput {
                    screen_rect: Some(screen),
                    events,
                    ..Default::default()
                },
                |ui| {
                    let (_, page) = ui.allocate_exact_size(screen.size(), Sense::click());
                    if page.clicked() {
                        under_clicks += 1;
                    }
                    modal_scrim(ui.ctx(), screen, Color32::from_black_alpha(150), "test");
                    egui::Area::new(egui::Id::unique("test-modal-card"))
                        .order(egui::Order::Tooltip)
                        .fixed_pos(point - vec2(60.0, 20.0))
                        .show(ui.ctx(), |ui| {
                            let (_, button) =
                                ui.allocate_exact_size(vec2(120.0, 40.0), Sense::click());
                            if button.clicked() {
                                card_clicks += 1;
                            }
                        });
                },
            );
            out.textures_delta.clear();
        }
        assert_eq!(under_clicks, 0);
        assert_eq!(card_clicks, 1);
    }

    #[test]
    fn clearing_a_filter_keeps_focus_and_does_not_move_the_action() {
        let ctx = egui::Context::default();
        for light in [false, true] {
            apply_style(&ctx, 1.0, light);
            let palette = if light { LIGHT } else { DARK };
            let mut text = String::from("first");
            let mut button = None;
            let mut clear = egui::Pos2::ZERO;
            for step in 0..5 {
                let events = match step {
                    1 | 2 => vec![
                        egui::Event::PointerMoved(clear),
                        egui::Event::PointerButton {
                            pos: clear,
                            button: egui::PointerButton::Primary,
                            pressed: step == 1,
                            modifiers: egui::Modifiers::NONE,
                        },
                    ],
                    4 => vec![egui::Event::Text("next".to_owned())],
                    _ => Vec::new(),
                };
                let mut output = ctx.run_ui(
                    egui::RawInput {
                        screen_rect: Some(Rect::from_min_size(
                            egui::Pos2::ZERO,
                            vec2(960.0, 540.0),
                        )),
                        events,
                        ..Default::default()
                    },
                    |ui| {
                        ui.horizontal(|ui| {
                            let min = ui.next_widget_position();
                            let field = search_field(ui, &mut text, "Search", 360.0, palette);
                            let action = action_button(ui, "Go", palette, true);
                            clear = pos2(min.x + 342.0, action.rect.center().y);
                            assert!(action.rect.left() >= min.x + 360.0);
                            if let Some(rect) = button {
                                assert_eq!(rect, action.rect);
                            } else {
                                button = Some(action.rect);
                            }
                            if step == 3 {
                                assert!(field.has_focus());
                            }
                        });
                    },
                );
                output.textures_delta.clear();
                if step == 2 {
                    assert!(text.is_empty());
                }
            }
            assert_eq!(text, "next");
        }
    }
}

pub const WIN_W: f32 = 46.;
pub struct TitleTools {
    pub source: Rect,
    pub account: Option<Rect>,
    pub theme: Rect,
}
pub fn title_tools(bar: Rect, source: f32, account: Option<f32>) -> TitleTools {
    let mut x = bar.right() - 3. * WIN_W;
    let mut take = |w: f32| {
        x -= w;
        Rect::from_min_size(pos2(x, bar.top()), vec2(w, bar.height()))
    };
    let theme = take(40.);
    let account = account.map(|w| take((w + 40.).clamp(68., 136.)));
    let source = take((source + 44.).clamp(84., 188.));
    TitleTools {
        source,
        account,
        theme,
    }
}
pub fn title_action(ui: &Ui, r: Rect, id: &'static str, name: &str, p: Palette) -> Response {
    let b = ui
        .interact(r, egui::Id::unique(id), Sense::click())
        .on_hover_text(name)
        .on_hover_cursor(egui::CursorIcon::PointingHand);
    b.widget_info(|| egui::WidgetInfo::labeled(egui::Role::Button, ui.is_enabled(), name));
    let inset = r.shrink2(vec2(2., 4.));
    let a = hover_amount(ui, &b);
    if a > 0.001 || b.is_pointer_button_down_on() {
        ui.painter().rect_filled(
            inset,
            6.,
            with_alpha(
                p.text,
                if b.is_pointer_button_down_on() {
                    0.16
                } else {
                    0.09 * a
                },
            ),
        );
    }
    if b.has_focus() {
        paint_focus_ring(ui.painter(), inset.shrink(2.), 4.);
    }
    b
}
pub fn theme_mark(p: &Painter, c: egui::Pos2, light: bool, color: Color32) {
    let stroke = Stroke::new(1.5, color);
    if light {
        let mut pts = Vec::with_capacity(32);
        for i in 0..=18 {
            pts.push(c + Vec2::angled(-1.32 - 3.64 * i as f32 / 18.) * 7.2);
        }
        for i in 1..14 {
            pts.push(c + vec2(5., 0.) + Vec2::angled(2.00 + 2.28 * i as f32 / 14.) * 7.6);
        }
        p.add(Shape::closed_line(pts, stroke));
    } else {
        p.circle_stroke(c, 4., stroke);
        for i in 0..8 {
            let v = Vec2::angled(i as f32 * std::f32::consts::FRAC_PI_4);
            p.line_segment([c + v * 6.2, c + v * 8.3], stroke);
        }
    }
}
#[test]
fn title_targets_leave_drag_space() {
    for width in [960., 1100., 1920.] {
        for account in [None, Some(24.), Some(900.)] {
            let bar = Rect::from_min_size(pos2(9., 7.), vec2(width, TITLE_BAR));
            let t = title_tools(bar, 900., account);
            assert_eq!(t.theme.right(), bar.right() - 3. * WIN_W);
            assert!(t.source.left() - bar.left() > 400.);
            assert_eq!(t.source.right(), t.account.unwrap_or(t.theme).left());
            if let Some(a) = t.account {
                assert_eq!(a.right(), t.theme.left());
            }
        }
    }
}

/// Keep the subtitle and action rail clear of the seek target at all window sizes.
pub fn seek_target(body: Rect, local: bool) -> Rect {
    let h = if local { 26. } else { 24. };
    Rect::from_center_size(
        pos2(body.center().x, body.bottom() - 78.),
        vec2((body.width() - 136.).max(80.), h),
    )
}
pub fn caption_bottom(body: Rect) -> f32 {
    seek_target(body, true).top() - 16.
}
pub fn rail_start(body: Rect) -> f32 {
    (body.center().y + 45.).min(seek_target(body, true).top() - 204.)
}
#[cfg(test)]
mod player_layout_checks {
    use super::*;
    #[test]
    fn two_line_subtitles_and_rail_clear_seek_target() {
        for (w, h) in [(960., 540.), (1100., 619.), (1440., 810.), (1920., 1080.)] {
            let body = Rect::from_min_max(pos2(0., TITLE_BAR), pos2(w, h));
            let track = seek_target(body, true);
            let captions = Rect::from_min_size(
                pos2(body.center().x - 380., caption_bottom(body) - 86.),
                vec2(760., 86.),
            );
            assert!(!captions.intersects(track));
            assert!(captions.top() > body.top() + 75.);
            assert!(rail_start(body) + 2. * 76. + 30. < track.top());
            assert!(rail_start(body) - 30. > body.top() + 70.);
            assert!(track.bottom() < body.bottom() - 52.);
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum ShelfTool {
    Refresh,
    Select,
    Done,
}

/// Unframed at rest. The full square remains a mouse and keyboard target.
pub fn shelf_tool(ui: &mut Ui, tool: ShelfTool, p: Palette, busy: bool) -> Response {
    let (label, icon) = match tool {
        ShelfTool::Refresh => ("刷新", 0),
        ShelfTool::Select => ("批量选择", 1),
        ShelfTool::Done => ("退出批量选择", 2),
    };
    let (rect, response) = ui.allocate_exact_size(
        vec2(CONTROL_H, CONTROL_H),
        if busy { Sense::hover() } else { Sense::click() },
    );
    response.widget_info(|| egui::WidgetInfo::labeled(egui::Role::Button, !busy, label));
    let painter = ui.painter();
    let center = rect.center();
    let hot = hover_amount(ui, &response);
    if !busy && (hot > 0.001 || response.is_pointer_button_down_on()) {
        painter.rect_filled(
            rect.shrink(2.),
            7.,
            with_alpha(
                p.text,
                if response.is_pointer_button_down_on() {
                    0.13
                } else {
                    0.075 * hot
                },
            ),
        );
    }
    let ink = if response.has_focus() || tool == ShelfTool::Done {
        p.accent
    } else {
        mix(p.text2, p.text, hot)
    };
    let pen = Stroke::new(1.65, ink);
    match icon {
        0 => {
            let angle = if busy {
                ui.ctx()
                    .request_repaint_after(std::time::Duration::from_millis(33));
                (ui.input(|i| i.time) * 5.) as f32
            } else {
                0.
            };
            let end = angle + 5.70;
            let pts = (0..=28)
                .map(|i| center + Vec2::angled(angle + 0.28 + i as f32 * (5.70 - 0.28) / 28.) * 7.)
                .collect();
            painter.add(Shape::line(pts, pen));
            let tip = center + Vec2::angled(end) * 7.;
            painter.add(Shape::line(
                vec![
                    tip - Vec2::angled(angle) * 4.7,
                    tip,
                    tip - Vec2::angled(angle + std::f32::consts::FRAC_PI_2) * 4.7,
                ],
                pen,
            ));
        }
        1 => {
            for y in [-5., 5.] {
                let c = center + vec2(0., y);
                painter.add(Shape::line(
                    vec![c + vec2(-9., 0.), c + vec2(-6.5, 2.5), c + vec2(-2.5, -2.5)],
                    pen,
                ));
                painter.line_segment([c + vec2(1., 0.), c + vec2(9., 0.)], pen);
            }
        }
        _ => {
            for y in [-5.5, 5.5] {
                let v = vec2(5.5, y);
                painter.line_segment([center - v, center + v], pen);
            }
        }
    }
    if response.has_focus() {
        paint_focus_ring(painter, rect.shrink(4.), 6.);
    }
    response
        .on_hover_text(if busy { "正在刷新" } else { label })
        .on_hover_cursor(if busy {
            egui::CursorIcon::Progress
        } else {
            egui::CursorIcon::PointingHand
        })
}

#[test]
fn shelf_tool_clicks_are_separate_and_busy_refresh_is_inert() {
    for palette in [DARK, LIGHT] {
        for busy in [false, true] {
            let ctx = egui::Context::default();
            let mut hits = [0, 0];
            let mut target = egui::Pos2::ZERO;
            for step in 0..5 {
                let events = if step == 0 {
                    vec![]
                } else {
                    vec![
                        egui::Event::PointerMoved(target),
                        egui::Event::PointerButton {
                            pos: target,
                            button: egui::PointerButton::Primary,
                            pressed: step % 2 == 1,
                            modifiers: egui::Modifiers::NONE,
                        },
                    ]
                };
                let mut out = ctx.run_ui(
                    egui::RawInput {
                        events,
                        ..Default::default()
                    },
                    |ui| {
                        ui.horizontal(|ui| {
                            let a = shelf_tool(ui, ShelfTool::Select, palette, false);
                            let b = shelf_tool(ui, ShelfTool::Refresh, palette, busy);
                            assert!(a.rect.right() <= b.rect.left());
                            assert_eq!(a.rect.height(), b.rect.height());
                            hits[0] += usize::from(a.clicked());
                            hits[1] += usize::from(b.clicked());
                            target = if step < 2 {
                                a.rect.center()
                            } else {
                                b.rect.center()
                            };
                        });
                    },
                );
                out.textures_delta.clear();
            }
            assert_eq!(hits, [1, usize::from(!busy)]);
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DetailAction {
    None,
    Retry,
    Cancel,
}

/// A nonmodal status strip. Leave the page and its navigation usable.
pub fn detail_status(ui: &Ui, loading: bool, p: Palette) -> DetailAction {
    let body = ui.max_rect();
    let mut action = DetailAction::None;
    let at = pos2(body.center().x, body.top() + TITLE_BAR + 12.);
    egui::Area::new(egui::Id::unique("detail-status"))
        .order(egui::Order::Foreground)
        .movable(false)
        .pivot(Align2::CENTER_TOP)
        .fixed_pos(at)
        .show(ui.ctx(), |ui| {
            egui::Frame::new()
                .fill(p.surface)
                .stroke(Stroke::new(1., p.border))
                .corner_radius(10.)
                .inner_margin(egui::Margin::symmetric(12, 6))
                .show(ui, |ui| {
                    ui.horizontal(|ui| {
                        if loading {
                            ui.add(egui::Spinner::new().size(16.).color(p.accent));
                        }
                        ui.label(
                            egui::RichText::new(if loading {
                                "正在加载详情…"
                            } else {
                                "详情加载失败"
                            })
                            .size(13.)
                            .color(p.text),
                        );
                        if !loading
                            && ui
                                .add(
                                    egui::Button::new(egui::RichText::new("重试").color(p.accent))
                                        .frame(false),
                                )
                                .clicked()
                        {
                            action = DetailAction::Retry;
                        }
                        if ui
                            .add(
                                egui::Button::new(
                                    egui::RichText::new(if loading { "取消" } else { "关闭" })
                                        .color(p.text2),
                                )
                                .frame(false),
                            )
                            .clicked()
                        {
                            action = DetailAction::Cancel;
                        }
                    });
                });
        });
    action
}

#[test]
fn detail_status_actions_are_reachable_and_never_click_through() {
    for (width, height, palette) in [(960., 540., LIGHT), (1440., 810., DARK)] {
        for (loading, target, want) in [
            (true, "取消", DetailAction::Cancel),
            (false, "重试", DetailAction::Retry),
            (false, "关闭", DetailAction::Cancel),
        ] {
            let ctx = egui::Context::default();
            install_fonts(&ctx, "yahei");
            let screen = Rect::from_min_size(egui::Pos2::ZERO, vec2(width, height));
            let mut pos = egui::Pos2::ZERO;
            let mut actions = Vec::new();
            for step in 0..5 {
                let mut events = Vec::new();
                if step >= 2 {
                    events.push(egui::Event::PointerMoved(pos));
                }
                if step >= 3 {
                    events.push(egui::Event::PointerButton {
                        pos,
                        button: egui::PointerButton::Primary,
                        pressed: step == 3,
                        modifiers: egui::Modifiers::NONE,
                    });
                }
                let mut out = ctx.run_ui(
                    egui::RawInput {
                        screen_rect: Some(screen),
                        events,
                        time: Some(step as f64 * 0.2),
                        ..Default::default()
                    },
                    |ui| {
                        let under =
                            ui.interact(screen, egui::Id::unique("below-status"), Sense::click());
                        let action = detail_status(ui, loading, palette);
                        assert!(!under.clicked());
                        if action != DetailAction::None {
                            actions.push(action);
                        }
                    },
                );
                out.textures_delta.clear();
                if step == 1 {
                    let rect = out
                        .shapes
                        .iter()
                        .find_map(|item| match &item.shape {
                            Shape::Text(t) if t.galley.text() == target => {
                                Some(Rect::from_min_size(t.pos, t.galley.size()))
                            }
                            _ => None,
                        })
                        .expect("missing action");
                    assert!(screen.contains_rect(rect) && rect.top() >= TITLE_BAR);
                    pos = rect.center();
                }
            }
            assert_eq!(actions, vec![want], "{width} / {target}");
        }
    }
}

/// In selection mode, the cover, title and indicator share one hit target.
pub fn history_choice(
    ui: &Ui,
    row: &Response,
    key: &str,
    selected: &mut std::collections::HashSet<String>,
    p: Palette,
) -> bool {
    let changed = row.clicked();
    if changed && !selected.remove(key) {
        selected.insert(key.to_owned());
    }
    let on = selected.contains(key);
    row.widget_info(|| {
        egui::WidgetInfo::selected(egui::Role::CheckBox, ui.is_enabled(), on, "选择观看记录")
    });
    let c = row.rect.right_center() - vec2(26., 0.);
    let paint = ui.painter();
    if on {
        paint.rect_filled(row.rect.shrink(1.), 8., with_alpha(p.accent, 0.08));
        paint.circle_filled(c, 10., p.accent);
        paint.add(Shape::line(
            vec![c + vec2(-4., 0.), c + vec2(-1., 3.), c + vec2(5., -3.)],
            Stroke::new(1.8, Color32::WHITE),
        ));
    } else {
        paint.circle_stroke(c, 9., Stroke::new(1.5, p.text3));
    }
    changed
}

#[test]
fn history_batch_cover_text_and_indicator_toggle_the_same_record() {
    let ctx = egui::Context::default();
    let mut selected = std::collections::HashSet::new();
    let mut clicks = 0;
    for x in [32., 210., 574., 210.] {
        for step in 0..3 {
            let pos = pos2(x, 48.);
            let mut events = vec![egui::Event::PointerMoved(pos)];
            if step > 0 {
                events.push(egui::Event::PointerButton {
                    pos,
                    button: egui::PointerButton::Primary,
                    pressed: step == 1,
                    modifiers: egui::Modifiers::NONE,
                });
            }
            let mut out = ctx.run_ui(
                egui::RawInput {
                    events,
                    ..Default::default()
                },
                |ui| {
                    let (_, response) = ui.allocate_exact_size(vec2(600., 112.), Sense::click());
                    if history_choice(ui, &response, "series-a", &mut selected, DARK) {
                        clicks += 1;
                    }
                },
            );
            out.textures_delta.clear();
        }
        assert_eq!(selected.contains("series-a"), clicks % 2 == 1);
    }
    assert_eq!(clicks, 4);
    assert!(selected.is_empty());
}

pub fn back_button(ui: &Ui, bar: Rect, palette: Palette) -> Response {
    let hit = Rect::from_min_size(bar.min, vec2(86., TITLE_BAR));
    let response = title_action(ui, hit, "title-back", "返回", palette);
    let center = pos2(hit.left() + 24., bar.center().y);
    let hover = hover_amount(ui, &response);
    ui.painter().circle_filled(
        center,
        18.0,
        with_alpha(palette.text, 0.06 + 0.05 * hover),
    );
    ui.painter().circle_stroke(
        center,
        18.0,
        Stroke::new(1.0, palette.border),
    );
    ui.painter().add(Shape::line(
        vec![
            center + vec2(3., -5.),
            center + vec2(-2., 0.),
            center + vec2(3., 5.),
        ],
        Stroke::new(1.7, palette.text),
    ));
    response
}
#[test]
fn title_back_mouse_target_is_stable_at_every_window_size() {
    for (w, h, p) in [
        (960., 540., LIGHT),
        (1100., 620., DARK),
        (1440., 810., LIGHT),
        (1920., 1080., DARK),
    ] {
        let ctx = egui::Context::default();
        let mut hits = 0;
        for step in 0..5 {
            let pos = pos2(if step < 3 { 36. } else { 120. }, 18.);
            let mut events = vec![egui::Event::PointerMoved(pos)];
            if step != 0 {
                events.push(egui::Event::PointerButton {
                    pos,
                    button: egui::PointerButton::Primary,
                    pressed: step % 2 == 1,
                    modifiers: egui::Modifiers::NONE,
                });
            }
            let mut out = ctx.run_ui(
                egui::RawInput {
                    screen_rect: Some(Rect::from_min_size(pos2(0., 0.), vec2(w, h))),
                    events,
                    ..Default::default()
                },
                |ui| {
                    let bar = Rect::from_min_size(ui.max_rect().min, vec2(w, TITLE_BAR));
                    let button = back_button(ui, bar, p);
                    assert_eq!(
                        button.rect,
                        Rect::from_min_size(pos2(0., 0.), vec2(86., TITLE_BAR))
                    );
                    hits += usize::from(button.clicked());
                },
            );
            out.textures_delta.clear();
        }
        assert_eq!(hits, 1);
    }
}

#[cfg(test)]
mod design_token_tests {
    use super::*;

    fn luminance(color: Color32) -> f32 {
        let channel = |value: u8| {
            let c = value as f32 / 255.0;
            if c <= 0.04045 {
                c / 12.92
            } else {
                ((c + 0.055) / 1.055).powf(2.4)
            }
        };
        0.2126 * channel(color.r()) + 0.7152 * channel(color.g()) + 0.0722 * channel(color.b())
    }

    fn contrast(a: Color32, b: Color32) -> f32 {
        let (la, lb) = (luminance(a), luminance(b));
        (la.max(lb) + 0.05) / (la.min(lb) + 0.05)
    }

    #[test]
    fn filled_accent_buttons_keep_white_text_above_aa() {
        for palette in [DARK, LIGHT] {
            let ratio = contrast(palette.accent_fill, ink_on(palette.accent_fill));
            assert!(ratio >= 4.5, "accent_fill contrast {ratio:.2}");
            for literal in [palette.text, palette.text2] {
                let surface_ratio = contrast(literal, palette.surface);
                assert!(
                    surface_ratio >= 4.5,
                    "text contrast {surface_ratio:.2} on {palette:?}"
                );
            }
        }
    }

    #[test]
    fn reduced_motion_collapses_style_and_timed_transitions() {
        let ctx = egui::Context::default();
        apply_style_with_motion(&ctx, 1.0, false, false);
        assert_eq!(ctx.global_style().animation_time, 0.0);
        assert_eq!(eased_progress(&ctx, 0.01, 0.4), 1.0);
        let mut values = Vec::new();
        for (step, time) in [(false, 0.0), (true, 0.016), (true, 0.3)] {
            let mut out = ctx.run_ui(
                egui::RawInput {
                    time: Some(time),
                    ..Default::default()
                },
                |ui| values.push(animate_overlay(ui.ctx(), "reduced-drawer", step)),
            );
            out.textures_delta.clear();
        }
        assert_eq!(values, vec![0.0, 1.0, 1.0]);

        apply_style_with_motion(&ctx, 1.0, false, true);
        assert!(ctx.global_style().animation_time > 0.0);
        assert!(eased_progress(&ctx, 0.01, 0.4) < 1.0);
    }

    #[test]
    fn drawer_overlay_animates_only_after_it_is_primed_closed() {
        let ctx = egui::Context::default();
        apply_style_with_motion(&ctx, 1.0, false, true);
        let mut values = Vec::new();
        for frame in 0..=20 {
            let mut out = ctx.run_ui(
                egui::RawInput {
                    time: Some(frame as f64 / 60.0),
                    ..Default::default()
                },
                |ui| values.push(animate_overlay(ui.ctx(), "motion-drawer", frame > 0)),
            );
            out.textures_delta.clear();
        }
        assert_eq!(values[0], 0.0);
        assert!(values[1] > 0.0 && values[1] < 1.0, "{values:?}");
        assert!(values[1] <= values[2] && values[2] < 1.0, "{values:?}");
        assert_eq!(*values.last().unwrap(), 1.0);
    }

    #[test]
    fn modal_scrim_reports_backdrop_clicks_and_traps_page_interaction() {
        let ctx = egui::Context::default();
        let screen = Rect::from_min_size(pos2(0.0, 0.0), vec2(800.0, 600.0));
        let point = screen.center();
        let mut backdrop_clicks = 0;
        let mut page_clicks = 0;
        let mut page_blocked = false;
        for step in 0..5 {
            let mut events = Vec::new();
            if step >= 2 {
                events.push(egui::Event::PointerMoved(point));
            }
            if step >= 3 {
                events.push(egui::Event::PointerButton {
                    pos: point,
                    button: egui::PointerButton::Primary,
                    pressed: step == 3,
                    modifiers: egui::Modifiers::NONE,
                });
            }
            let mut out = ctx.run_ui(
                egui::RawInput {
                    screen_rect: Some(screen),
                    events,
                    ..Default::default()
                },
                |ui| {
                    let (_, page) = ui.allocate_exact_size(screen.size(), Sense::click());
                    page_clicks += usize::from(page.clicked());
                    let blocked = !ui.memory(|memory| memory.allows_interaction(ui.layer_id()));
                    page_blocked |= blocked;
                    if modal_scrim_clicked(
                        ui.ctx(),
                        screen,
                        Color32::from_black_alpha(120),
                        "click",
                    ) {
                        backdrop_clicks += 1;
                    }
                },
            );
            out.textures_delta.clear();
        }
        assert_eq!(backdrop_clicks, 1);
        assert_eq!(page_clicks, 0);
        assert!(page_blocked);
    }
}
