import 'dart:io';

/// Dev-only phone-layout preview on a desktop build:
/// `flutter run -d windows --dart-define=FP_MOBILE_UI=true`.
const bool _previewMobile = bool.fromEnvironment('FP_MOBILE_UI');

/// True on the desktop builds this shell grew up on: frameless window,
/// in-process core, native file dialogs.
bool get isDesktopPlatform =>
    !_previewMobile &&
    (Platform.isWindows || Platform.isMacOS || Platform.isLinux);

bool get isMobilePlatform => !isDesktopPlatform;

bool get isAndroidPlatform => Platform.isAndroid;
