import 'package:flutter/material.dart';

/// Design tokens are the only source of colors, spacing, radii and type sizes.
/// Business code must not contain hex values or magic numbers (PRD §5.7.2).
@immutable
class AppColors {
  const AppColors({
    required this.bg,
    required this.surface,
    required this.surface2,
    required this.surface3,
    required this.border,
    required this.text,
    required this.text2,
    required this.text3,
    required this.accent,
    required this.accentWeak,
    required this.danger,
    required this.success,
    required this.badgeNew,
    required this.badgeGold,
    required this.badgeInfo,
    required this.badgeHot,
    required this.glass,
    required this.glassBorder,
    required this.glassStrong,
    required this.glassStrongBorder,
    required this.like,
    required this.favorite,
    required this.local,
    required this.onImageAccent,
  });

  final Color bg;
  final Color surface;
  final Color surface2;
  final Color surface3;
  final Color border;
  final Color text;
  final Color text2;
  final Color text3;
  final Color accent;
  final Color accentWeak;
  final Color danger;
  final Color success;

  /// Semantic badge colours. Labels are classified in `AppBadge`; every page
  /// uses the same mapping so 新 is green everywhere and 集数 stays neutral.
  final Color badgeNew;
  final Color badgeGold;
  final Color badgeInfo;
  final Color badgeHot;

  /// Frosted surfaces (Netflix-style panels).
  final Color glass;
  final Color glassBorder;

  /// Opaque-enough glass for chrome that sits directly over video, where the
  /// regular [glass] tint is too transparent to keep 11–15 px text readable.
  final Color glassStrong;
  final Color glassStrongBorder;

  /// Interaction colours shared by the feed, player and detail actions.
  final Color like;
  final Color favorite;
  final Color local;

  /// Accent used for metadata drawn over artwork (feed categories).
  final Color onImageAccent;

  /// Dark glass for chrome that always sits on video, regardless of the app
  /// theme. Exposed as static constants so const widgets can reference them.
  static const Color darkGlassStrong = Color(0xB3000000);
  static const Color darkGlassStrongBorder = Color(0x33FFFFFF);

  static AppColors lerp(AppColors a, AppColors b, double t) {
    return AppColors(
      bg: Color.lerp(a.bg, b.bg, t)!,
      surface: Color.lerp(a.surface, b.surface, t)!,
      surface2: Color.lerp(a.surface2, b.surface2, t)!,
      surface3: Color.lerp(a.surface3, b.surface3, t)!,
      border: Color.lerp(a.border, b.border, t)!,
      text: Color.lerp(a.text, b.text, t)!,
      text2: Color.lerp(a.text2, b.text2, t)!,
      text3: Color.lerp(a.text3, b.text3, t)!,
      accent: Color.lerp(a.accent, b.accent, t)!,
      accentWeak: Color.lerp(a.accentWeak, b.accentWeak, t)!,
      danger: Color.lerp(a.danger, b.danger, t)!,
      success: Color.lerp(a.success, b.success, t)!,
      badgeNew: Color.lerp(a.badgeNew, b.badgeNew, t)!,
      badgeGold: Color.lerp(a.badgeGold, b.badgeGold, t)!,
      badgeInfo: Color.lerp(a.badgeInfo, b.badgeInfo, t)!,
      badgeHot: Color.lerp(a.badgeHot, b.badgeHot, t)!,
      glass: Color.lerp(a.glass, b.glass, t)!,
      glassBorder: Color.lerp(a.glassBorder, b.glassBorder, t)!,
      glassStrong: Color.lerp(a.glassStrong, b.glassStrong, t)!,
      glassStrongBorder:
          Color.lerp(a.glassStrongBorder, b.glassStrongBorder, t)!,
      like: Color.lerp(a.like, b.like, t)!,
      favorite: Color.lerp(a.favorite, b.favorite, t)!,
      local: Color.lerp(a.local, b.local, t)!,
      onImageAccent: Color.lerp(a.onImageAccent, b.onImageAccent, t)!,
    );
  }

  AppColors copyWith({Color? accent, Color? accentWeak}) {
    return AppColors(
      bg: bg,
      surface: surface,
      surface2: surface2,
      surface3: surface3,
      border: border,
      text: text,
      text2: text2,
      text3: text3,
      accent: accent ?? this.accent,
      accentWeak: accentWeak ?? this.accentWeak,
      danger: danger,
      success: success,
      badgeNew: badgeNew,
      badgeGold: badgeGold,
      badgeInfo: badgeInfo,
      badgeHot: badgeHot,
      glass: glass,
      glassBorder: glassBorder,
      glassStrong: glassStrong,
      glassStrongBorder: glassStrongBorder,
      like: like,
      favorite: favorite,
      local: local,
      onImageAccent: onImageAccent,
    );
  }

  static const AppColors dark = AppColors(
    // Silver Screen / 午夜场: graphite room, porcelain text, one vermilion
    // accent used only for action and selection. No large red fields; the
    // brass is reserved for ratings and editorial marks. Keep in sync with
    // CinemaColors.dark.
    bg: Color(0xFF0C0D0F),
    surface: Color(0xFF131519),
    surface2: Color(0xFF1A1D22),
    surface3: Color(0xFF23272E),
    border: Color(0xFF2A2E36),
    text: Color(0xFFF3F1EC),
    text2: Color(0xFFA6A29A),
    // 4.5:1 on the graphite background at the 11 px badge size.
    text3: Color(0xFF82807A),
    accent: Color(0xFFE2543C),
    accentWeak: Color(0x26E2543C),
    danger: Color(0xFFF0614F),
    success: Color(0xFF45BE86),
    badgeNew: Color(0xFF45BE86),
    badgeGold: Color(0xFFC8A468),
    badgeInfo: Color(0xFF9C8DF2),
    badgeHot: Color(0xFFEE7A4E),
    glass: Color(0x80131519),
    glassBorder: Color(0x1FFFFFFF),
    glassStrong: darkGlassStrong,
    glassStrongBorder: darkGlassStrongBorder,
    like: Color(0xFFFF6376),
    favorite: Color(0xFFC8A468),
    local: Color(0xFF52D3A2),
    onImageAccent: Color(0xFFFFD8A8),
  );

  static const AppColors light = AppColors(
    // 日场: neutral paper (never cream), ink text, the same vermilion held a
    // little deeper so body-sized red passes on white.
    bg: Color(0xFFF4F4F2),
    surface: Color(0xFFFFFFFF),
    surface2: Color(0xFFECECEA),
    surface3: Color(0xFFE3E3E0),
    border: Color(0xFFDCDCD8),
    text: Color(0xFF15161A),
    text2: Color(0xFF54565C),
    text3: Color(0xFF7A7C82),
    accent: Color(0xFFC33A26),
    accentWeak: Color(0x1AC33A26),
    danger: Color(0xFFB3261E),
    success: Color(0xFF0F7B4C),
    badgeNew: Color(0xFF0F7B4C),
    badgeGold: Color(0xFF8A6420),
    badgeInfo: Color(0xFF5B4BC4),
    badgeHot: Color(0xFFC2410C),
    glass: Color(0xCCFFFFFF),
    glassBorder: Color(0x1A15161A),
    glassStrong: Color(0xF2FFFFFF),
    glassStrongBorder: Color(0x1F000000),
    like: Color(0xFFC8323C),
    favorite: Color(0xFF8A6420),
    local: Color(0xFF0F7B4C),
    onImageAccent: Color(0xFFFFD8A8),
  );
}

abstract final class AppSpacing {
  static const double x1 = 4;
  static const double x2 = 8;
  static const double x3 = 12;
  static const double x4 = 16;
  static const double x6 = 24;
  static const double x8 = 32;
  static const double x12 = 48;
}

abstract final class AppRadius {
  static const double sm = 6;
  static const double md = 10;
  static const double lg = 14;
  static const double xl = 20;
  static const double pill = 999;
}

abstract final class AppFontSize {
  static const double xxs = 11;
  static const double xs = 12;
  static const double body = 13.5;
  static const double bodyLg = 15;
  static const double title = 17;
  static const double h1 = 21;
  static const double h3 = 22;
  static const double h2 = 24;
  static const double display = 28;
}

abstract final class AppLineHeight {
  static const double body = 1.6;
  static const double title = 1.25;
}

abstract final class AppDuration {
  static const Duration micro = Duration(milliseconds: 120);
  static const Duration page = Duration(milliseconds: 180);
  static const Duration overlay = Duration(milliseconds: 240);
  static const Curve ease = Cubic(0.2, 0.8, 0.2, 1);
}

abstract final class AppSizes {
  static const double titleBar = 36;
  static const double topBar = 56;
  static const double sidebar = 232;
  static const double sidebarCollapsed = 68;
  static const double contentPadX = 26;
  static const double contentPadY = 30;
  static const double focusRing = 2;
  static const double skeletonMinDelayMs = 300;
  static const double minTouchDesktop = 32;
  static const double compactWidth = 1100;
  static const double drawerWidth = 820;
  static const double posterAspect = 3 / 4;
  static const double playerAspect = 16 / 9;

  /// Browsing pages centre their content past this width instead of letting
  /// rows run edge to edge on 2K/4K monitors.
  static const double maxContentWidth = 1280;
  static const double settingsContentWidth = 980;
}

/// Standard shadow values from PRD §5.7.2.
abstract final class AppShadows {
  static const List<BoxShadow> light = [
    BoxShadow(color: Color(0x1F14181D), blurRadius: 28, offset: Offset(0, 8)),
  ];
  static const List<BoxShadow> dark = [
    BoxShadow(color: Color(0x73000000), blurRadius: 28, offset: Offset(0, 8)),
  ];
}

/// The cinematic layer used by every page except the short-drama home feed.
///
/// Home stays the pure screen: full-bleed video over ink. Everything else is a
/// room lit by the current work's artwork — one blurred atmosphere, smoked
/// glass surfaces, warm porcelain text, one ember accent, one muted gold for
/// ratings/editorial marks.
@immutable
class CinemaColors {
  const CinemaColors({
    required this.ink,
    required this.ink2,
    required this.stage,
    required this.glass,
    required this.glassStrong,
    required this.line,
    required this.text,
    required this.text2,
    required this.text3,
    required this.ember,
    required this.gold,
    required this.scrim,
  });

  /// Deepest surface, used behind the atmosphere.
  final Color ink;

  /// Stage/drawer surface just above ink.
  final Color ink2;

  /// Large content stage (flat tint; no BackdropFilter).
  final Color stage;

  /// Small floating surface.
  final Color glass;

  /// Chrome over video or a busy backdrop.
  final Color glassStrong;

  /// 1px hairline on glass.
  final Color line;

  final Color text;
  final Color text2;
  final Color text3;

  /// The single action/attention accent.
  final Color ember;

  /// Editorial mark: ratings, curated badges. Never a second CTA colour.
  final Color gold;

  /// Dark wash for text over artwork.
  final Color scrim;

  static const CinemaColors dark = CinemaColors(
    ink: Color(0xFF0C0D0F),
    ink2: Color(0xFF131519),
    stage: Color(0xCC121419),
    glass: Color(0xB3131519),
    glassStrong: Color(0xE60E1013),
    line: Color(0x1FFFFFFF),
    text: Color(0xFFF3F1EC),
    text2: Color(0xFFA6A29A),
    text3: Color(0xFF787671),
    ember: Color(0xFFE2543C),
    gold: Color(0xFFC8A468),
    scrim: Color(0xCC000000),
  );

  static const CinemaColors light = CinemaColors(
    ink: Color(0xFFF4F4F2),
    ink2: Color(0xFFECECEA),
    stage: Color(0xD9FFFFFF),
    glass: Color(0xCCFFFFFF),
    glassStrong: Color(0xF2FFFFFF),
    line: Color(0x1F15161A),
    text: Color(0xFF15161A),
    text2: Color(0xFF54565C),
    text3: Color(0xFF7A7C82),
    ember: Color(0xFFC33A26),
    gold: Color(0xFF8A6420),
    scrim: Color(0x66000000),
  );

  static CinemaColors of(BuildContext context) =>
      Theme.of(context).brightness == Brightness.dark ? dark : light;

  static bool isDark(BuildContext context) =>
      Theme.of(context).brightness == Brightness.dark;
}

abstract final class CinemaLayout {
  static const double stageRadius = 24;
  static const double cardRadius = 14;
  static const double contentMax = 1440;
  static const double mobileNav = 56;
  static const double pagePad = 36;
  static const double pagePadMobile = 20;
}
