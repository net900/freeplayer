import SwiftUI
import UIKit
import ImageIO

extension Color {
    init(hex: UInt32, alpha: Double = 1) {
        let red = Double((hex >> 16) & 0xFF) / 255
        let green = Double((hex >> 8) & 0xFF) / 255
        let blue = Double(hex & 0xFF) / 255
        self.init(.sRGB, red: red, green: green, blue: blue, opacity: alpha)
    }

    init?(hexString: String) {
        var value = hexString.trimmingCharacters(in: .whitespacesAndNewlines)
        if value.hasPrefix("#") { value.removeFirst() }
        guard value.count == 6 || value.count == 8, let number = UInt32(value, radix: 16) else { return nil }
        if value.count == 6 {
            self.init(hex: number)
        } else {
            let red = Double((number >> 24) & 0xFF) / 255
            let green = Double((number >> 16) & 0xFF) / 255
            let blue = Double((number >> 8) & 0xFF) / 255
            let alpha = Double(number & 0xFF) / 255
            self.init(.sRGB, red: red, green: green, blue: blue, opacity: alpha)
        }
    }
}

extension UIColor {
    convenience init(hex: UInt32, alpha: CGFloat = 1) {
        let red = CGFloat((hex >> 16) & 0xFF) / 255
        let green = CGFloat((hex >> 8) & 0xFF) / 255
        let blue = CGFloat(hex & 0xFF) / 255
        self.init(red: red, green: green, blue: blue, alpha: alpha)
    }
}

/// OpenUI Intelligent UI palette, spacing and radii. The app chrome and
/// content surfaces share the same neutral ink washes, soft status accents and
/// compact geometry so every screen reads as one system.
enum FpColor {
    private static func ui(_ pick: @escaping (IntelligentTheme) -> ThemeColor,
                           alpha: Double = 1) -> Color {
        Color(uiColor: UIColor { traits in
            let theme = IntelligentTheme.forScheme(traits.userInterfaceStyle == .dark ? .dark : .light)
            let color = pick(theme)
            return UIColor(red: color.red, green: color.green, blue: color.blue,
                           alpha: color.alpha * CGFloat(alpha))
        })
    }

    private static func composite(_ pickBackground: @escaping (IntelligentTheme) -> ThemeColor,
                                  _ pickOverlay: @escaping (IntelligentTheme) -> ThemeColor) -> Color {
        Color(uiColor: UIColor { traits in
            let theme = IntelligentTheme.forScheme(traits.userInterfaceStyle == .dark ? .dark : .light)
            let background = pickBackground(theme)
            let overlay = pickOverlay(theme)
            let alpha = overlay.alpha
            return UIColor(
                red: overlay.red * alpha + background.red * (1 - alpha),
                green: overlay.green * alpha + background.green * (1 - alpha),
                blue: overlay.blue * alpha + background.blue * (1 - alpha),
                alpha: 1
            )
        })
    }

    // Neutral black/white canvas: pure monochrome accents, cool gray surfaces
    // and no warm sand/gold tint, especially in light mode.
    static let bg = dynamic(dark: 0x08080A, light: 0xF2F3F6)
    static let canvasTop = dynamic(dark: 0x101114, light: 0xFBFBFD)
    static let canvasBottom = dynamic(dark: 0x050506, light: 0xE7E9EE)
    static let glowWarm = dynamic(dark: 0xD9DCE3, light: 0xFFFFFF)
    static let glowCool = dynamic(dark: 0x69707D, light: 0xC9CED8)
    static let surfaceRaised = dynamic(dark: 0x15161A, light: 0xFFFFFF)
    static let surfaceMuted = dynamic(dark: 0x101114, light: 0xF4F5F8)
    static let surfaceStrong = dynamic(dark: 0x1E2025, light: 0xE8EAEF)
    static let surfaceElevated = dynamic(dark: 0x23252B, light: 0xFFFFFF)
    static let text = dynamic(dark: 0xFAFAFA, light: 0x0B0B0D)
    static let text2 = dynamic(dark: 0xB4B7BE, light: 0x5B5F66)
    static let text3 = dynamic(dark: 0x7C8088, light: 0x8A8E95)
    static let accent = dynamic(dark: 0xFFFFFF, light: 0x111111)
    static let accentSoft = dynamic(dark: 0x2A2C31, light: 0xE9EAED)
    static let onAccent = dynamic(dark: 0x000000, light: 0xFFFFFF)
    static let danger = dynamic(dark: 0xF29C9C, light: 0xB23A3A)
    static let success = dynamic(dark: 0x8FE0B1, light: 0x2D7A50)
    static let warning = dynamic(dark: 0xF3CA7E, light: 0x9A6A17)
    static let info = dynamic(dark: 0x91C9F5, light: 0x2D6194)
    static let purple = dynamic(dark: 0xCBAAF0, light: 0x6A3E9E)
    static let pink = dynamic(dark: 0xF3ACC5, light: 0x9E3B65)
    static let divider = dynamic(dark: 0x2B2D33, light: 0xE0E2E6)
    static let borderStrong = dynamic(dark: 0x3F424A, light: 0xC5C8CE)
    static let glass = dynamic(dark: 0x141518, light: 0xFFFFFF)
    static let cinemaBg = Color.black
    static let cinemaPanel = dynamic(dark: 0x14161B, light: 0x14161B)
    static let cinemaText = Color.white
    static let cinemaText2 = Color.white.opacity(0.72)
    static let cinemaAccent = dynamic(dark: 0xFFFFFF, light: 0xFFFFFF)

    static func dynamic(dark: UInt32, light: UInt32, alpha: Double = 1) -> Color {
        Color(uiColor: UIColor { traits in
            UIColor(hex: traits.userInterfaceStyle == .dark ? dark : light, alpha: CGFloat(alpha))
        })
    }
}

/// Flat OpenUI canvas. Only the floating bottom navigation uses frosted glass.
struct FpInkAtmosphere: View {
    var body: some View {
        FpColor.cinemaBg
            .allowsHitTesting(false).accessibilityHidden(true)
    }
}

struct FpLiquidGlassModifier<S: InsettableShape>: ViewModifier {
    let shape: S
    var tint: Color? = nil
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency

    @ViewBuilder
    func body(content: Content) -> some View {
        if reduceTransparency {
            content
                .background {
                    ZStack {
                        shape.fill(FpColor.surfaceRaised)
                        if let tint { shape.fill(tint) }
                    }
                }
                .overlay {
                    shape.strokeBorder(FpColor.divider, lineWidth: 1)
                        .allowsHitTesting(false)
                }
        } else if #available(iOS 26.0, *) {
            content
                .glassEffect(.clear, in: AnyShape(shape))
                .overlay {
                    if let tint {
                        shape.fill(tint).allowsHitTesting(false)
                    }
                }
                .overlay {
                    shape.strokeBorder(Color.white.opacity(0.28), lineWidth: 0.75)
                        .allowsHitTesting(false)
                }
        } else {
            // iOS 17–25 fallback: keep the real backdrop blur but make it
            // noticeably clearer/lighter than the system material, with only
            // a faint sheen and rim. Toasts, prompts and floating controls
            // should let the page/video show through more on pre-iOS 26.
            content
                .background {
                    ZStack {
                        FpLegacyGlassBackdrop()
                            .clipShape(AnyShape(shape))
                            .allowsHitTesting(false)
                        shape.fill(
                            LinearGradient(
                                colors: [
                                    Color.white.opacity(0.09),
                                    Color.white.opacity(0.02),
                                    Color.black.opacity(0.025)
                                ],
                                startPoint: .topLeading, endPoint: .bottomTrailing
                            )
                        )
                        if let tint { shape.fill(tint.opacity(0.38)) }
                    }
                    .compositingGroup()
                    .shadow(color: Color.black.opacity(0.07), radius: 10, x: 0, y: 5)
                }
                .overlay {
                    shape.strokeBorder(
                        LinearGradient(
                            colors: [Color.white.opacity(0.30), Color.white.opacity(0.05)],
                            startPoint: .topLeading, endPoint: .bottomTrailing
                        ),
                        lineWidth: 0.7
                    )
                    .allowsHitTesting(false)
                }
        }
    }
}

/// Native backdrop blur used before iOS 26's glassEffect. Kept as a tiny
/// representable instead of a plastic translucent fill so the capsule still
/// refracts the actual page/video colours behind it.
private struct FpLegacyGlassBackdrop: UIViewRepresentable {
    private let backdropAlpha: CGFloat = 0.52

    func makeUIView(context: Context) -> UIVisualEffectView {
        let view = UIVisualEffectView(effect: UIBlurEffect(style: .systemUltraThinMaterial))
        view.isUserInteractionEnabled = false
        view.backgroundColor = .clear
        view.alpha = backdropAlpha
        return view
    }

    func updateUIView(_ uiView: UIVisualEffectView, context: Context) {
        // UIBlurEffect does not expose its style, so restore the blur whenever
        // the effect view has lost it.
        if !(uiView.effect is UIBlurEffect) {
            uiView.effect = UIBlurEffect(style: .systemUltraThinMaterial)
        }
        if uiView.alpha != backdropAlpha { uiView.alpha = backdropAlpha }
    }
}

struct FpCanvas: View {
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        ZStack {
            LinearGradient(
                colors: [FpColor.canvasTop, FpColor.bg, FpColor.canvasBottom],
                startPoint: .top, endPoint: .bottom
            )
            RadialGradient(
                colors: [FpColor.glowWarm.opacity(scheme == .dark ? 0.11 : 0.10), .clear],
                center: .topTrailing, startRadius: 0,
                endRadius: UIScreen.main.bounds.width * 0.95
            )
            RadialGradient(
                colors: [FpColor.glowCool.opacity(scheme == .dark ? 0.08 : 0.07), .clear],
                center: .bottomLeading, startRadius: 0,
                endRadius: UIScreen.main.bounds.width * 0.85
            )
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

struct FpSelectedPillBackground: View {
    var body: some View {
        Capsule().fill(FpColor.accent)
    }
}

extension View {
    /// Only applied to text and symbols, never to the player layer or artwork.
    func fpMediaShadow() -> some View {
        shadow(color: .black.opacity(0.65), radius: 2, x: 0, y: 1)
    }

    /// Transparent liquid glass surface. Uses native glass on iOS 26+,
    /// lighter ultra-thin material below, and an opaque fallback when the
    /// system Reduce Transparency setting is enabled.
    func fpLiquidGlass<S: InsettableShape>(in shape: S, tint: Color? = nil) -> some View {
        modifier(FpLiquidGlassModifier(shape: shape, tint: tint))
    }

    /// Backwards-compatible alias for the floating bottom navigation bar.
    func fpFrostedNavigation<S: InsettableShape>(in shape: S) -> some View {
        fpLiquidGlass(in: shape)
    }

    func fpSelection(_ selected: Bool) -> some View {
        overlay(alignment: .bottom) {
            Capsule().fill(FpColor.accent).frame(width: selected ? 22 : 0, height: 3).padding(.bottom, 4)
        }
        .contentShape(Rectangle())
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}


struct FpSourceButton: View {
    let name: String
    var tint: Color = .white
    let action: () -> Void

    private var displayName: String { name.isEmpty ? "内容源" : name }

    var body: some View {
        Button(action: action) {
            HStack(spacing: 8) {
                Text(displayName).fpFont(.title).lineLimit(1)
                Image(systemName: FpIcons.chevronDown).font(.system(size: 11, weight: .bold))
                    .accessibilityHidden(true)
            }
            .foregroundStyle(tint)
            .frame(minHeight: 44).contentShape(Rectangle())
        }
        .buttonStyle(FpCardButtonStyle())
        .accessibilityLabel("切换内容源，当前为\(displayName)")
    }
}

enum FpSpacing {
    static let x1: CGFloat = 4
    static let x2: CGFloat = 8
    static let x3: CGFloat = 12
    static let x4: CGFloat = 16
    static let x5: CGFloat = 20
    static let x6: CGFloat = 24
    static let x8: CGFloat = 32
    static let x12: CGFloat = 48
}

enum FpTouch {
    static let min: CGFloat = 48
    static let icon: CGFloat = 44
    static let tabHeight: CGFloat = 44
    static let bottomNav: CGFloat = 56
}

extension UiDisplay {
    /// Poster aspect ratio for the active source. Landscape catalog sources
    /// (for example THISAV2 / OnlyAV) must never be cropped into portrait tiles.
    var coverAspectRatio: CGFloat { landscape() ? 16.0 / 9.0 : 3.0 / 4.0 }
}

/// Shared catalog grid: wide two-column cards for landscape sources and
/// comfortable three-column posters for portrait catalogs on phones.
func fpPosterGridColumns(landscape: Bool) -> [GridItem] {
    if landscape {
        return [GridItem(.adaptive(minimum: 156, maximum: 300),
                         spacing: FpSpacing.x3, alignment: .top)]
    }
    return [GridItem(.adaptive(minimum: 104, maximum: 176),
                     spacing: FpSpacing.x2, alignment: .top)]
}

enum FpRadius {
    static let sm: CGFloat = 8
    static let md: CGFloat = 12
    static let lg: CGFloat = 16
    static let xl: CGFloat = 20
    static let sheet: CGFloat = 24
    static let full: CGFloat = 999
}

enum FpMotion {
    static let micro: Double = 0.12
    static let quick: Double = 0.18
    static let sheet: Double = 0.24
    static let page: Double = 0.24
    static let dialog: Double = 0.20
    static let fragment: Double = 0.20
    static let skeleton: Double = 1.2

    static func animation(_ duration: Double, reduceMotion: Bool) -> Animation? {
        reduceMotion ? nil : .timingCurve(0.2, 0.8, 0.2, 1, duration: duration)
    }
}

struct FpTextStyle {
    let size: CGFloat
    let weight: Font.Weight
    let lineSpacing: CGFloat
    let tracking: CGFloat
    let uiStyle: UIFont.TextStyle
    var design: Font.Design = .default

    static let marquee = FpTextStyle(size: 34, weight: .bold, lineSpacing: 2, tracking: -0.6, uiStyle: .largeTitle)
    static let display = FpTextStyle(size: 28, weight: .bold, lineSpacing: 3, tracking: -0.4, uiStyle: .title1)
    static let section = FpTextStyle(size: 20, weight: .bold, lineSpacing: 2, tracking: -0.2, uiStyle: .title2)
    static let title = FpTextStyle(size: 16, weight: .semibold, lineSpacing: 3, tracking: 0, uiStyle: .headline)
    static let body = FpTextStyle(size: 15, weight: .regular, lineSpacing: 4, tracking: 0, uiStyle: .body)
    static let micro = FpTextStyle(size: 12, weight: .medium, lineSpacing: 2, tracking: 0.05, uiStyle: .caption2)
}

private struct FpFontScaleKey: EnvironmentKey {
    static let defaultValue: Double = 1.0
}

private struct FpDisplayKey: EnvironmentKey {
    static let defaultValue = UiDisplay()
}

extension EnvironmentValues {
    var fpFontScale: Double {
        get { self[FpFontScaleKey.self] }
        set { self[FpFontScaleKey.self] = newValue }
    }

    var fpDisplay: UiDisplay {
        get { self[FpDisplayKey.self] }
        set { self[FpDisplayKey.self] = newValue }
    }
}

private struct FpFontModifier: ViewModifier {
    let style: FpTextStyle
    @Environment(\.fpFontScale) private var scale

    func body(content: Content) -> some View {
        let metrics = UIFontMetrics(forTextStyle: style.uiStyle)
        let scaled = metrics.scaledValue(for: style.size)
        let clamped = min(style.size * 1.6, max(style.size * 0.85, scaled * CGFloat(scale)))
        return content
            .font(.system(size: clamped, weight: style.weight, design: style.design))
            .tracking(style.tracking)
            .lineSpacing(style.lineSpacing)
    }
}

extension View {
    func fpFont(_ style: FpTextStyle) -> some View {
        modifier(FpFontModifier(style: style))
    }

    /// Shared field: elevated ink surface, hairline border, comfortable radius.
    func fpInputField(minHeight: CGFloat = 48) -> some View {
        self.padding(.horizontal, FpSpacing.x3)
            .frame(minHeight: minHeight)
            .background(FpColor.surfaceStrong.opacity(0.82),
                        in: RoundedRectangle(cornerRadius: FpRadius.md, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: FpRadius.md, style: .continuous)
                    .strokeBorder(FpColor.divider, lineWidth: 1)
                    .allowsHitTesting(false)
            }
    }

    /// Shared elevated card surface with subtle top sheen and soft depth.
    func fpSurfaceCard(padding: CGFloat = FpSpacing.x4, radius: CGFloat = FpRadius.lg) -> some View {
        self.padding(padding)
            .background {
                ZStack {
                    RoundedRectangle(cornerRadius: radius, style: .continuous)
                        .fill(LinearGradient(colors: [FpColor.surfaceRaised, FpColor.surfaceMuted],
                                             startPoint: .topLeading, endPoint: .bottomTrailing))
                    RoundedRectangle(cornerRadius: radius, style: .continuous)
                        .fill(LinearGradient(colors: [Color.white.opacity(0.05), .clear],
                                             startPoint: .top, endPoint: .center))
                }
            }
            .overlay {
                RoundedRectangle(cornerRadius: radius, style: .continuous)
                    .strokeBorder(FpColor.divider, lineWidth: 1)
                    .allowsHitTesting(false)
            }
            .shadow(color: Color.black.opacity(0.18), radius: 14, x: 0, y: 8)
    }
}

enum FpIcons {
    static let home = "house"
    static let discover = "safari"
    static let library = "person"
    static let search = "magnifyingglass"
    static let heart = "heart"
    static let heartFill = "heart.fill"
    static let bookmark = "bookmark"
    static let bookmarkFill = "bookmark.fill"
    static let comment = "bubble.left"
    static let play = "play"
    static let playFill = "play.fill"
    static let pause = "pause"
    static let previous = "backward.end"
    static let next = "forward.end"
    static let rewind = "gobackward.10"
    static let forward = "goforward.10"
    static let speed = "speedometer"
    static let quality = "4k.tv"
    static let list = "list.bullet"
    static let fullscreen = "arrow.up.left.and.arrow.down.right"
    static let fullscreenExit = "arrow.down.right.and.arrow.up.left"
    static let more = "ellipsis"
    static let settings = "gearshape"
    static let back = "chevron.left"
    static let close = "xmark"
    static let volume = "speaker.wave.2"
    static let danmaku = "text.bubble"
    static let rank = "chart.bar"
    static let rankFill = "chart.bar.fill"
    static let category = "square.grid.2x2"
    static let new = "bolt"
    static let calendar = "calendar"
    static let retry = "arrow.clockwise"
    static let download = "arrow.down"
    static let bell = "bell"
    static let bellFill = "bell.fill"
    static let star = "star"
    static let warning = "exclamationmark.triangle"
    static let empty = "tray"
    static let chevronRight = "chevron.right"
    static let chevronDown = "chevron.down"
    static let check = "checkmark"
    static let checkCircleFill = "checkmark.circle.fill"
    static let square = "square"
    static let checkSquare = "checkmark.square"
    static let plus = "plus"
    static let copy = "doc.on.doc"
    static let importFile = "doc.badge.plus"
    static let filter = "line.3.horizontal.decrease"
    static let info = "info.circle"
    static let series = "rectangle.stack"
    static let network = "network"
    static let localSource = "play.rectangle.on.rectangle"
    static let server = "server.rack"
    static let qr = "qrcode"
    static let unlock = "lock.open"
    static let pip = "pip.enter"
    static let pipExit = "pip.exit"
    static let scope = "scope"
    static let searchShortcut = "arrow.up.left"
    static let sun = "sun.max"
    static let save = "square.and.arrow.down"
    static let circle = "circle"
    static let app = "play.rectangle.fill"
    static let tv = "tv"
    static let wifi = "wifi"
    static let lock = "lock"
    static let external = "arrow.up.right.square"
}

struct FpPrimaryButtonStyle: ButtonStyle {
    var compact = false
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .fpFont(.title)
            .fontWeight(.semibold)
            .foregroundStyle(FpColor.onAccent)
            .padding(.horizontal, compact ? 16 : 20)
            .frame(minHeight: compact ? 42 : 48)
            .background {
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .fill(LinearGradient(colors: [FpColor.accent, FpColor.accent.opacity(0.84)],
                                         startPoint: .topLeading, endPoint: .bottomTrailing))
                    .opacity(!isEnabled ? 0.35 : configuration.isPressed ? 0.78 : 1)
                    .shadow(color: FpColor.accent.opacity(isEnabled ? 0.22 : 0), radius: 10, y: 4)
            }
            .contentShape(Rectangle())
            .scaleEffect(configuration.isPressed && isEnabled && !reduceMotion ? 0.985 : 1)
            .animation(FpMotion.animation(FpMotion.micro, reduceMotion: reduceMotion), value: configuration.isPressed)
    }
}

struct FpSecondaryButtonStyle: ButtonStyle {
    var compact = false
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .fpFont(.title)
            .foregroundStyle(FpColor.text)
            .padding(.horizontal, compact ? 16 : 20)
            .frame(minHeight: compact ? 42 : 48)
            .background(FpColor.surfaceStrong.opacity(configuration.isPressed ? 0.7 : 1),
                        in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .strokeBorder(FpColor.borderStrong.opacity(0.7), lineWidth: 1)
                    .allowsHitTesting(false)
            }
            .contentShape(Rectangle())
            .opacity(!isEnabled ? 0.4 : 1)
            .scaleEffect(configuration.isPressed && isEnabled && !reduceMotion ? 0.985 : 1)
            .animation(FpMotion.animation(FpMotion.micro, reduceMotion: reduceMotion), value: configuration.isPressed)
    }
}

struct FpCardButtonStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .contentShape(Rectangle())
            .opacity(!isEnabled ? 0.4 : configuration.isPressed ? 0.74 : 1)
            .scaleEffect(configuration.isPressed && isEnabled && !reduceMotion ? 0.975 : 1)
            .animation(FpMotion.animation(FpMotion.micro, reduceMotion: reduceMotion), value: configuration.isPressed)
            .hoverEffect(.highlight)
    }
}

/// Version-row button: tactile press without moving the surrounding header.
struct FpHiddenVersionButtonStyle: ButtonStyle {
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .opacity(!isEnabled ? 0.4 : configuration.isPressed ? 0.72 : 1)
            .scaleEffect(configuration.isPressed && isEnabled && !reduceMotion ? 0.985 : 1, anchor: .leading)
            .animation(FpMotion.animation(FpMotion.micro, reduceMotion: reduceMotion), value: configuration.isPressed)
    }
}

struct FpGhostButtonStyle: ButtonStyle {
    var destructive = false
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .fpFont(.title)
            .foregroundStyle(destructive ? FpColor.danger : FpColor.text)
            .padding(.horizontal, FpSpacing.x2)
            .frame(minHeight: 44).contentShape(Rectangle())
            .opacity(!isEnabled ? 0.4 : configuration.isPressed ? 0.55 : 1)
            .animation(FpMotion.animation(FpMotion.micro, reduceMotion: reduceMotion), value: configuration.isPressed)
    }
}

struct FpMarkedIcon: View {
    let name: String
    let selected: Bool

    var body: some View {
        Image(systemName: name)
            .overlay(alignment: .topTrailing) {
                if selected {
                    Image(systemName: FpIcons.check).font(.system(size: 10, weight: .bold))
                        .offset(x: 9, y: -4).accessibilityHidden(true)
                }
            }
    }
}

struct FpIconButton: View {
    let icon: String
    var label: String
    var size: CGFloat = 44
    var tint: Color = FpColor.text
    var selected = false
    var action: () -> Void

    var body: some View {
        Button(action: action) {
            FpMarkedIcon(name: icon, selected: selected)
                .font(.system(size: 18, weight: .medium))
                .foregroundStyle(selected ? FpColor.accent : tint)
                .frame(width: max(44, size), height: max(44, size))
                .contentShape(Rectangle())
        }
        .buttonStyle(FpCardButtonStyle())
        .accessibilityLabel(label)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

struct FpBadge: View {
    let text: String
    var color: Color = FpColor.text2

    var body: some View {
        Text(text)
            .fpFont(.micro)
            .fontWeight(.semibold)
            .foregroundStyle(color)
            .padding(.horizontal, 10)
            .frame(minHeight: 25)
            .background(color.opacity(0.14), in: Capsule())
            .overlay { Capsule().strokeBorder(color.opacity(0.24), lineWidth: 1).allowsHitTesting(false) }
    }
}

struct FpChip: View {
    let text: String
    var selected = false
    var icon: String? = nil
    var action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 5) {
                if let icon {
                    Image(systemName: icon).font(.system(size: 13, weight: .semibold))
                }
                Text(text).fpFont(.body).fontWeight(selected ? .semibold : .regular)
            }
            .foregroundStyle(selected ? FpColor.accent : FpColor.text2)
            .padding(.horizontal, 14)
            .frame(minWidth: 44, minHeight: 40)
            .background(Color.clear)
            .overlay {
                Capsule().strokeBorder(selected ? FpColor.accent.opacity(0.55) : FpColor.divider,
                                       lineWidth: selected ? 1.2 : 1)
                    .allowsHitTesting(false)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(FpCardButtonStyle())
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

struct FpTabRow: View {
    let titles: [String]
    @Binding var selected: Int
    var scrollable = true
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    ForEach(Array(titles.enumerated()), id: \.offset) { index, title in
                        Button { selected = index } label: {
                            VStack(spacing: 4) {
                                Text(title).fpFont(.body)
                                    .fontWeight(index == selected ? .semibold : .regular)
                                    .foregroundStyle(index == selected ? FpColor.accent : FpColor.text2)
                                Capsule()
                                    .fill(index == selected ? FpColor.accent : Color.clear)
                                    .frame(width: 18, height: 2.5)
                            }
                            .padding(.horizontal, 10)
                            .frame(minWidth: 44, minHeight: 44)
                            .contentShape(Rectangle())
                        }.buttonStyle(FpCardButtonStyle())
                        .accessibilityAddTraits(index == selected ? .isSelected : [])
                        .id(index)
                    }
                }
                .padding(.horizontal, FpSpacing.x4)
                .padding(.vertical, 3)
                .animation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion), value: selected)
            }
            .scrollDisabled(!scrollable)
            .onAppear { if scrollable { proxy.scrollTo(selected, anchor: .center) } }
            .onChange(of: selected) { index in
                guard scrollable else { return }
                withAnimation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion)) {
                    proxy.scrollTo(index, anchor: .center)
                }
            }
        }
    }
}

struct FpSegmented<T: Hashable>: View {
    let items: [(value: T, label: String)]
    @Binding var selection: T

    var body: some View {
        HStack(spacing: 2) {
            ForEach(Array(items.enumerated()), id: \.offset) { _, item in
                let active = selection == item.value
                Button {
                    selection = item.value
                } label: {
                    VStack(spacing: 3) {
                        Text(item.label)
                            .fpFont(.body).fontWeight(active ? .semibold : .regular)
                            .foregroundStyle(active ? FpColor.accent : FpColor.text2)
                        Capsule()
                            .fill(active ? FpColor.accent : Color.clear)
                            .frame(width: 20, height: 2)
                    }
                    .frame(maxWidth: .infinity, minHeight: 40)
                        .contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .accessibilityAddTraits(active ? .isSelected : [])
            }
        }
        .padding(4)
        .background(FpColor.surfaceMuted, in: RoundedRectangle(cornerRadius: FpRadius.lg, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: FpRadius.lg, style: .continuous)
                .strokeBorder(FpColor.divider, lineWidth: 1).allowsHitTesting(false)
        }
    }
}

struct FpToggle: View {
    let title: String
    @Binding var isOn: Bool

    var body: some View {
        Toggle(title, isOn: $isOn).labelsHidden().tint(FpColor.accent)
            .frame(minHeight: 44).accessibilityLabel(title)
    }
}

struct FpSettingRow<Content: View>: View {
    let title: String
    var subtitle: String = ""
    @ViewBuilder var content: Content

    var body: some View {
        HStack(alignment: .center, spacing: FpSpacing.x3) {
            VStack(alignment: .leading, spacing: 3) {
                Text(title).fpFont(.title)
                    .foregroundStyle(FpColor.text)
                    .fixedSize(horizontal: false, vertical: true)
                if !subtitle.isEmpty {
                    Text(subtitle).fpFont(.body).foregroundStyle(FpColor.text2)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            Spacer(minLength: FpSpacing.x2)
            content
        }
        .padding(.vertical, 12)
        .frame(minHeight: 54)
    }
}

struct FpStateView: View {
    var icon = FpIcons.empty
    let title: String
    var message = ""
    var actionTitle = ""
    var action: (() -> Void)? = nil
    var secondaryTitle = ""
    var secondaryAction: (() -> Void)? = nil
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        VStack(spacing: 14) {
            Image(systemName: icon)
                .font(.system(size: 28, weight: .medium))
                .foregroundStyle(FpColor.accent)
                .frame(width: 64, height: 64)
                .background(FpColor.accentSoft.opacity(0.8), in: Circle())
                .overlay {
                    Circle().strokeBorder(FpColor.accent.opacity(0.24), lineWidth: 1).allowsHitTesting(false)
                }
                .accessibilityHidden(true)
            Text(title)
                .fpFont(.section)
                .foregroundStyle(FpColor.text)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
            if !message.isEmpty {
                Text(message)
                    .fpFont(.body)
                    .foregroundStyle(FpColor.text2)
                    .multilineTextAlignment(.center)
                    .lineLimit(typeSize.isAccessibilitySize ? nil : 4)
                    .fixedSize(horizontal: false, vertical: true)
            }
            if let action, !actionTitle.isEmpty {
                Button(action: action) { Text(actionTitle) }
                    .buttonStyle(FpPrimaryButtonStyle(compact: true))
                    .padding(.top, 4)
            }
            if let secondaryAction, !secondaryTitle.isEmpty {
                Button(action: secondaryAction) { Text(secondaryTitle) }
                    .buttonStyle(FpGhostButtonStyle())
            }
        }
        .padding(32)
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .contain)
    }
}

struct FpSkeleton: View {
    var height: CGFloat = 16
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var pulse = false

    var body: some View {
        RoundedRectangle(cornerRadius: min(FpRadius.md, height / 2), style: .continuous)
            .fill(FpColor.surfaceStrong)
            .frame(height: height)
            .opacity(reduceMotion ? 1 : (pulse ? 0.55 : 1))
            .onAppear {
                guard !reduceMotion else { return }
                withAnimation(FpMotion.animation(FpMotion.skeleton, reduceMotion: reduceMotion)?.repeatForever(autoreverses: true)) {
                    pulse = true
                }
            }
            .accessibilityHidden(true)
    }
}

/// Skeleton matching FpPosterCard's real cover aspect and text block.
struct FpPosterSkeleton: View {
    var ratio: CGFloat = 3.0 / 4.0
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var pulse = false

    var body: some View {
        VStack(alignment: .leading, spacing: 7) {
            Color.clear
                .aspectRatio(ratio, contentMode: .fit)
                .overlay {
                    RoundedRectangle(cornerRadius: FpRadius.lg, style: .continuous)
                        .fill(FpColor.surfaceStrong)
                }
            RoundedRectangle(cornerRadius: 4, style: .continuous)
                .fill(FpColor.surfaceStrong)
                .frame(height: 13)
            RoundedRectangle(cornerRadius: 4, style: .continuous)
                .fill(FpColor.surfaceStrong.opacity(0.72))
                .frame(height: 10)
                .padding(.trailing, 28)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .opacity(reduceMotion ? 1 : (pulse ? 0.55 : 1))
        .onAppear {
            guard !reduceMotion else { return }
            withAnimation(FpMotion.animation(FpMotion.skeleton, reduceMotion: reduceMotion)?.repeatForever(autoreverses: true)) {
                pulse = true
            }
        }
        .accessibilityHidden(true)
    }
}

struct FpInlineError: View {
    let message: String
    let retry: () -> Void

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: FpSpacing.x2) {
            Image(systemName: FpIcons.warning)
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(FpColor.danger)
                .accessibilityHidden(true)
            Text(message).fpFont(.body).foregroundStyle(FpColor.danger)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: FpSpacing.x2)
            Button("重试", action: retry).buttonStyle(FpGhostButtonStyle())
        }
        .padding(.horizontal, FpSpacing.x4)
    }
}

struct FpOfflineBar: View {
    var body: some View {
        HStack(spacing: FpSpacing.x1) {
            Image(systemName: FpIcons.wifi).font(.system(size: 12)).accessibilityHidden(true)
            Text("当前离线，展示本地内容").fpFont(.micro).lineLimit(1)
        }
        .foregroundStyle(FpColor.text)
        .padding(.horizontal, FpSpacing.x4)
        .frame(minHeight: 34)
        .fpLiquidGlass(in: Capsule(), tint: Color.black.opacity(0.10))
        .frame(maxWidth: .infinity)
        .padding(.vertical, 4)
        .accessibilityElement(children: .combine)
        .accessibilityLabel("当前离线，展示本地内容")
    }
}

struct FpLoadingView: View {
    var text = "加载中…"

    var body: some View {
        HStack(spacing: FpSpacing.x2) {
            ProgressView().tint(FpColor.accent)
            Text(text).fpFont(.body).foregroundStyle(FpColor.text2)
        }
        .padding(FpSpacing.x3)
        .accessibilityElement(children: .combine)
        .accessibilityLabel(text)
    }
}

/// Decode at display size off the main actor. Buckets avoid repeated requests as layout settles.
enum FpArtwork {
    static func clear() { cache.removeAllObjects() }

    private static let cache: NSCache<NSString, UIImage> = {
        let cache = NSCache<NSString, UIImage>()
        cache.totalCostLimit = 24 * 1024 * 1024
        return cache
    }()

    // Artwork survives launches in the bounded shared URLCache even when a CDN
    // omits long cache headers; in-flight requests for the same bucket are
    // shared so grids/feed cards do not download the same cover twice.
    private actor Inflight {
        private var tasks: [String: Task<UIImage?, Never>] = [:]

        func image(key: String, url: URL, pixels: Int) async -> UIImage? {
            if let existing = tasks[key] { return await existing.value }
            let task = Task.detached(priority: .utility) {
                await FpArtwork.fetch(url: url, key: key, pixels: pixels)
            }
            tasks[key] = task
            let value = await task.value
            tasks.removeValue(forKey: key)
            return value
        }
    }

    private static let inflight = Inflight()

    /// Only fetch HTTP(S) artwork without embedded credentials or excessive length.
    static func validURL(_ path: String) -> URL? {
        guard !path.isEmpty, path.utf8.count <= 8192, let url = URL(string: path),
              let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https",
              let host = url.host, !host.isEmpty, url.user == nil, url.password == nil,
              !HostPolicy.isPrivate(host) else { return nil }
        return url
    }

    static func load(_ path: String, pixels: Int) async -> UIImage? {
        guard pixels > 0, let url = validURL(path) else { return nil }
        let key = "\(pixels):\(path)"
        if let image = cache.object(forKey: key as NSString) { return image }
        let image = await inflight.image(key: key, url: url, pixels: pixels)
        guard !Task.isCancelled else { return nil }
        return image
    }

    fileprivate static func fetch(url: URL, key: String, pixels: Int) async -> UIImage? {
        let maxBytes = 12 * 1024 * 1024
        let mediaHeaders = MediaRequestPolicy.shared.headers(for: url)
        guard let result = try? await BoundedHTTPFetcher.shared.fetch(
            url, limit: maxBytes, timeout: 20, headers: mediaHeaders
        ) else { return nil }
        let (rawData, http) = result
        guard (200...299).contains(http.statusCode), !rawData.isEmpty else { return nil }
        let data = SourceImageDecryptPolicy.shared.decryptIfNeeded(rawData, host: url.host ?? "")
        guard let source = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: pixels
        ]
        guard let thumb = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else {
            return nil
        }
        let image = UIImage(cgImage: thumb)
        cache.setObject(image, forKey: key as NSString, cost: thumb.bytesPerRow * thumb.height)
        return image
    }
}

struct FpRemoteImage: View {
    let url: String
    var ratio: CGFloat = 3.0 / 4.0
    var fallbackTitle: String = ""

    var body: some View {
        Color.clear.aspectRatio(ratio, contentMode: .fit)
            .overlay(FpFillImage(url: url, fallbackTitle: fallbackTitle))
            .clipped()
    }
}

struct FpFillImage: View {
    let url: String
    var fallbackTitle: String = ""
    var onInvalidBanner: (() -> Void)? = nil
    var contentMode: ContentMode = .fill
    // A hero may zoom slightly to fill its stage, never enough to turn landscape art into a crop of its center.
    var maximumCropScale: CGFloat? = nil
    @Environment(\.displayScale) private var scale
    @State private var thumbnail: UIImage?
    @State private var loadedURL = ""

    var body: some View {
        GeometryReader { geo in
            let side = max(geo.size.width, geo.size.height)
            let pixels = min(1536, Int(ceil(side * scale / 128)) * 128)
            ZStack {
                if let thumbnail {
                    if let maximumCropScale {
                        let x = geo.size.width / thumbnail.size.width
                        let y = geo.size.height / thumbnail.size.height
                        let zoom = min(max(x, y), min(x, y) * maximumCropScale)
                        Image(uiImage: thumbnail).resizable()
                            .frame(width: thumbnail.size.width * zoom, height: thumbnail.size.height * zoom)
                    } else {
                        Image(uiImage: thumbnail).resizable().aspectRatio(contentMode: contentMode)
                    }
                } else if onInvalidBanner == nil {
                    FpColor.surfaceRaised
                    if let first = fallbackTitle.first {
                        Text(String(first)).fpFont(.display).foregroundStyle(FpColor.text3)
                    }
                }
            }
            .frame(width: geo.size.width, height: geo.size.height)
            .clipped()
            .task(id: "\(pixels):\(url)") {
                if loadedURL != url {
                    thumbnail = nil
                    loadedURL = url
                }
                var result = await FpArtwork.load(url, pixels: pixels)
                guard !Task.isCancelled, pixels > 0 else { return }
                if result == nil {
                    // One short retry for transient CDN failures before giving
                    // up; never permanently reject valid banners on a blip.
                    try? await Task.sleep(nanoseconds: 600_000_000)
                    guard !Task.isCancelled else { return }
                    result = await FpArtwork.load(url, pixels: pixels)
                }
                guard !Task.isCancelled else { return }
                if let onInvalidBanner {
                    guard let result else { return }
                    guard result.size.width > result.size.height else {
                        onInvalidBanner()
                        return
                    }
                }
                if let result { thumbnail = result }
            }
        }
        .accessibilityHidden(true)
    }
}

struct FpPosterCard: View {
    let item: Item
    var subtitle: String = ""
    var width: CGFloat? = 116
    var showBadge = true
    var previewEnabled = false
    var previewMuted = false
    var action: () -> Void
    @Environment(\.fpDisplay) private var display
    @ObservedObject private var previewCenter = FpCardPreviewCenter.shared

    private var landscape: Bool { display.landscape() }
    private var previewing: Bool { previewEnabled && previewCenter.activeItemId == item.id }

    private func handleTap() {
        guard previewEnabled, !item.previewURL.isEmpty else {
            action()
            return
        }
        if previewCenter.activeItemId == item.id {
            previewCenter.stop()
            action()
        } else {
            previewCenter.start(itemId: item.id, urlString: item.previewURL,
                                muted: previewMuted, onFailure: action)
        }
    }

    var body: some View {
        Button(action: handleTap) {
            VStack(alignment: .leading, spacing: 7) {
                FpRemoteImage(url: item.cover,
                              ratio: landscape ? 16.0 / 9.0 : 3.0 / 4.0,
                              fallbackTitle: item.title)
                    .overlay {
                        if previewing {
                            PlayerLayerView(player: previewCenter.player, gravity: .resizeAspectFill)
                                .allowsHitTesting(false)
                        }
                    }
                    .overlay(alignment: .topLeading) {
                        if showBadge, display.showBadges, !badgeText.isEmpty {
                            Text(badgeText)
                                .fpFont(.micro)
                                .foregroundStyle(badgeForeground)
                                .padding(.horizontal, 8)
                                .frame(minHeight: 23)
                                .background(badgeBackground, in: Capsule())
                                .lineLimit(1)
                                .padding(7)
                        }
                    }
                    .overlay(alignment: .bottomTrailing) {
                        if display.showDuration, item.durationSec > 0 {
                            Text(fpDuration(Int64(item.durationSec) * 1000))
                                .fpFont(.micro).monospacedDigit()
                                .foregroundStyle(.white)
                                .padding(.horizontal, 6)
                                .frame(minHeight: 22)
                                .background(Color.black.opacity(0.62), in: Capsule())
                                .padding(7)
                        }
                    }
                    .overlay {
                        LinearGradient(stops: [
                            .init(color: .clear, location: 0.55),
                            .init(color: Color.black.opacity(0.34), location: 1)
                        ], startPoint: .top, endPoint: .bottom)
                    }
                    .overlay(alignment: .center) {
                        if previewing && previewCenter.loading {
                            HStack(spacing: 5) {
                                ProgressView().tint(.white).scaleEffect(0.8)
                                Text("预览加载中…").fpFont(.micro).foregroundStyle(.white)
                            }
                            .padding(.horizontal, 9)
                            .frame(minHeight: 28)
                            .background(Color.black.opacity(0.58), in: Capsule())
                            .allowsHitTesting(false)
                        }
                    }
                    .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .overlay {
                        RoundedRectangle(cornerRadius: 14, style: .continuous)
                            .strokeBorder(Color.white.opacity(0.08), lineWidth: 1)
                            .allowsHitTesting(false)
                    }
                    .shadow(color: Color.black.opacity(0.22), radius: 10, x: 0, y: 5)
                Text(item.title)
                    .fpFont(.body).fontWeight(.semibold)
                    .foregroundStyle(FpColor.text)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)
                    .frame(maxWidth: .infinity, alignment: .leading)
                let sub = subtitleText
                if !sub.isEmpty {
                    Text(sub)
                        .fpFont(.micro)
                        .foregroundStyle(FpColor.text3)
                        .lineLimit(1)
                }
            }
            .frame(width: width)
        }
        .buttonStyle(FpCardButtonStyle())
        .accessibilityLabel(accessibleLabel)
        .accessibilityHint(previewEnabled && !item.previewURL.isEmpty ? "轻点预览，再点打开详情" : "")
        .accessibilityAction(named: Text("打开详情")) {
            previewCenter.stopIfActive(item.id)
            action()
        }
        .onDisappear { previewCenter.stopIfActive(item.id) }
    }

    private var subtitleText: String {
        subtitle.isEmpty ? item.displaySubtitle : subtitle
    }

    private var accessibleLabel: String {
        [item.title, subtitleText, badgeText].filter { !$0.isEmpty }.joined(separator: "，")
    }

    private var badgeText: String {
        if let badge = item.badges.first, !badge.isEmpty { return badge }
        if item.episodeCount > 0 { return "全 \(item.episodeCount) 集" }
        return item.scoreText.isEmpty ? "" : item.scoreText
    }

    private var badgeBackground: Color {
        if let style = display.badgeStyles[badgeText], let color = Color(hexString: style.bg) {
            return color
        }
        return Color.black.opacity(0.68)
    }

    private var badgeForeground: Color {
        if let style = display.badgeStyles[badgeText], let color = Color(hexString: style.fg) {
            return color
        }
        return .white
    }
}

struct FpActionRailButton: View {
    let icon: String
    var label: String
    var count: String = ""
    var active = false
    var action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(spacing: 3) {
                FpMarkedIcon(name: icon, selected: active)
                    .font(.system(size: 26, weight: .regular))
                    .foregroundStyle(active ? FpColor.cinemaAccent : .white)
                    .frame(width: 44, height: 36)
                if !count.isEmpty {
                    Text(count)
                        .fpFont(.micro)
                        .foregroundStyle(.white.opacity(0.9))

                }
            }
            .frame(minWidth: 48, minHeight: 48)
        }
        .buttonStyle(FpCardButtonStyle())
        .accessibilityLabel(label)
        .accessibilityValue(count)
        .accessibilityAddTraits(active ? .isSelected : [])
    }
}

/// The only fade is a functional contrast mask over moving media. It disappears with its controls.
struct FpMediaScrim: View {
    var body: some View {
        LinearGradient(stops: [
            .init(color: .black.opacity(0.36), location: 0),
            .init(color: .clear, location: 0.24),
            .init(color: .clear, location: 0.62),
            .init(color: .black.opacity(0.48), location: 1)
        ], startPoint: .top, endPoint: .bottom)
        .allowsHitTesting(false).accessibilityHidden(true)
    }
}

struct FpProgressLine: View {
    let progress: Double
    var tint: Color = .white
    var thickness: CGFloat = 1
    var body: some View {
        GeometryReader { geo in
            tint.opacity(0.24)
                .overlay(alignment: .leading) {
                    tint.frame(width: geo.size.width * CGFloat(min(1, max(0, progress))))
                }
        }
        .frame(height: thickness).allowsHitTesting(false).accessibilityHidden(true)
    }
}

struct FpSeekBar: View {
    var progress: Double
    var buffered: Double = 0
    var accent: Color = FpColor.accent
    var onScrub: ((Double) -> Void)? = nil
    var onCommit: ((Double) -> Void)? = nil

    var onCancel: (() -> Void)? = nil

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @GestureState private var dragging = false
    @State private var dragValue: Double = 0

    var body: some View {
        GeometryReader { geo in
            let value = dragging ? dragValue : min(1, max(0, progress))
            let width = geo.size.width
            let thickness: CGFloat = dragging ? 5 : 3
            let thumb: CGFloat = dragging ? 15 : 9
            ZStack(alignment: .leading) {
                Capsule().fill(Color.white.opacity(0.24)).frame(height: thickness)
                Capsule().fill(Color.white.opacity(0.45))
                    .frame(width: width * CGFloat(min(1, max(0, buffered))), height: thickness)
                Capsule().fill(accent)
                    .frame(width: width * CGFloat(value), height: thickness)
                Circle().fill(dragging ? Color.white : accent)
                    .frame(width: thumb, height: thumb)
                    .offset(x: max(0, min(width - thumb, width * CGFloat(value) - thumb / 2)))
            }
            .animation(FpMotion.animation(FpMotion.micro, reduceMotion: reduceMotion), value: dragging)
            .frame(maxHeight: .infinity, alignment: .center)
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .updating($dragging) { _, active, _ in active = true }
                    .onChanged { gesture in
                        dragValue = Double(min(1, max(0, gesture.location.x / max(1, width))))
                        onScrub?(dragValue)
                    }
                    .onEnded { gesture in
                        let final = Double(min(1, max(0, gesture.location.x / max(1, width))))
                        onCommit?(final)
                    }
            )
        }
        .frame(height: 44)
        .onChange(of: dragging) { active in if !active { onCancel?() } }
        .accessibilityElement()
        .accessibilityLabel("播放进度")
        .accessibilityHint("上下轻扫调整播放进度")
        .accessibilityAdjustableAction { direction in
            onCommit?(min(1, max(0, progress + (direction == .increment ? 0.05 : -0.05))))
        }
        .accessibilityValue("\(Int(min(1, max(0, progress)) * 100))%")
    }
}

extension FpTopBar where Actions == EmptyView {
    init(title: String, subtitle: String = "", onBack: (() -> Void)? = nil) {
        self.init(title: title, subtitle: subtitle, onBack: onBack, actions: { EmptyView() })
    }
}

struct FpTopBar<Actions: View>: View {
    let title: String
    var subtitle: String = ""
    var onBack: (() -> Void)? = nil
    @ViewBuilder var actions: Actions

    var body: some View {
        HStack(spacing: FpSpacing.x2) {
            if let onBack {
                Button(action: onBack) {
                    Image(systemName: FpIcons.back)
                        .font(.system(size: 19, weight: .semibold))
                        .foregroundStyle(FpColor.text)
                        .frame(width: 40, height: 40)
                        .background(FpColor.surfaceMuted.opacity(0.7), in: Circle())
                        .overlay {
                            Circle().strokeBorder(FpColor.divider, lineWidth: 1).allowsHitTesting(false)
                        }
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .accessibilityLabel("返回")
            }
            VStack(alignment: .leading, spacing: 3) {
                Text(title).fpFont(onBack == nil ? .display : .section)
                    .foregroundStyle(FpColor.text).lineLimit(1)
                    .accessibilityAddTraits(title.isEmpty ? [] : .isHeader)
                if !subtitle.isEmpty {
                    Text(subtitle)
                        .fpFont(.micro)
                        .tracking(0.4)
                        .foregroundStyle(FpColor.text3)
                        .lineLimit(1)
                }
            }
            Spacer()
            actions
        }
        .padding(.horizontal, 18)
        .frame(minHeight: 60)
    }
}

struct FpToastView: View {
    let message: String

    var body: some View {
        HStack(spacing: FpSpacing.x2) {
            Text(message)
                .fpFont(.body)
                .foregroundStyle(FpColor.text)
                .lineLimit(3)
                .multilineTextAlignment(.leading)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(.horizontal, FpSpacing.x4)
        .padding(.vertical, 11)
        .fpLiquidGlass(in: Capsule())
        .accessibilityElement(children: .combine)
    }
}

@MainActor
final class ToastCenter: ObservableObject {
    @Published private(set) var message: String = ""
    private var task: Task<Void, Never>?

    func show(_ text: String) {
        guard !text.isEmpty else { return }
        message = text
        UIAccessibility.post(notification: .announcement, argument: text)
        task?.cancel()
        task = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 2_000_000_000)
            guard !Task.isCancelled else { return }
            await MainActor.run { self?.message = "" }
        }
    }
}

struct FpToastOverlay: View {
    @ObservedObject var center: ToastCenter
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        VStack {
            Spacer()
            if !center.message.isEmpty {
                FpToastView(message: center.message)
                    .padding(.horizontal, FpSpacing.x4)
                    .padding(.bottom, FpTouch.bottomNav + FpSpacing.x8)
                    .transition(.opacity)
            }
        }
        .animation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion), value: center.message)
        .allowsHitTesting(false)
    }
}

struct FpSectionHeader: View {
    let title: String
    var actionTitle: String = ""
    var action: (() -> Void)? = nil

    var body: some View {
        HStack(alignment: .center, spacing: FpSpacing.x2) {
            RoundedRectangle(cornerRadius: 2, style: .continuous)
                .fill(LinearGradient(colors: [FpColor.accent, FpColor.accent.opacity(0.35)],
                                     startPoint: .top, endPoint: .bottom))
                .frame(width: 3.5, height: 18)
                .accessibilityHidden(true)
            Text(title).fpFont(.section).foregroundStyle(FpColor.text).accessibilityAddTraits(.isHeader)
            Spacer()
            if let action, !actionTitle.isEmpty {
                Button(action: action) {
                    HStack(spacing: 3) {
                        Text(actionTitle).fpFont(.micro).fontWeight(.medium)
                        Image(systemName: FpIcons.chevronRight).font(.system(size: 10, weight: .semibold))
                            .accessibilityHidden(true)
                    }
                    .foregroundStyle(FpColor.text2)
                    .padding(.horizontal, 10)
                    .frame(minHeight: 32)
                    .background(FpColor.surfaceMuted.opacity(0.85), in: Capsule())
                    .contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .frame(minHeight: 44)
            }
        }
        .padding(.horizontal, FpSpacing.x4)
    }
}

struct FpSheetHeader: View {
    let title: String
    var subtitle: String = ""
    var onClose: (() -> Void)? = nil

    var body: some View {
        VStack(spacing: 10) {
            Capsule()
                .fill(FpColor.text3.opacity(0.35))
                .frame(width: 36, height: 4)
                .accessibilityHidden(true)
            HStack(alignment: .center) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(title).fpFont(.section).foregroundStyle(FpColor.text).lineLimit(2)
                        .accessibilityAddTraits(.isHeader)
                    if !subtitle.isEmpty {
                        Text(subtitle).fpFont(.micro).fontWeight(.regular).foregroundStyle(FpColor.text3)
                            .lineLimit(2)
                    }
                }
                Spacer()
                if let onClose {
                    Button(action: onClose) {
                        Image(systemName: FpIcons.close)
                            .font(.system(size: 15, weight: .semibold))
                            .foregroundStyle(FpColor.text2)
                            .frame(width: 38, height: 38)
                            .background(FpColor.surfaceMuted.opacity(0.8), in: Circle())
                            .overlay {
                                Circle().strokeBorder(FpColor.divider, lineWidth: 1).allowsHitTesting(false)
                            }
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(FpCardButtonStyle())
                    .accessibilityLabel("关闭")
                }
            }
            .padding(.horizontal, 18)
        }
        .padding(.top, 8)
        .padding(.bottom, 4)
    }
}

/// Row-style button: press feedback without moving the whole row.
struct FpButtonRowStyle: ButtonStyle {
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed && isEnabled && !reduceMotion ? 0.99 : 1)
            .opacity(!isEnabled ? 0.4 : configuration.isPressed ? 0.78 : 1)
            .animation(FpMotion.animation(FpMotion.micro, reduceMotion: reduceMotion), value: configuration.isPressed)
            .hoverEffect(.highlight)
    }
}
