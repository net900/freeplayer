/// Build-time address of the website's recommended source list.
///
/// Override it for a local `update_server`:
/// `flutter run -d windows --dart-define=FP_RECOMMENDED_SOURCES_URL=http://127.0.0.1:8090/api/sources?featured=1`
///
/// The default is the live site, so a plain build shows the same list as the
/// website.
const String recommendedSourcesEndpoint = String.fromEnvironment(
  'FP_RECOMMENDED_SOURCES_URL',
  defaultValue: 'https://freeplayer.8a5.cn/api/sources?featured=1',
);

/// Version reported to the update service; stamped at build time.
const String appVersion = String.fromEnvironment(
  'FP_APP_VERSION',
  defaultValue: '0.1.6',
);

/// The source served by the embedded core. Adding it installs the core.
const String coreSourceId = 'hongguo';

/// `stable` for normal builds, `beta` for test builds.
const String updateChannel = String.fromEnvironment(
  'FP_UPDATE_CHANNEL',
  defaultValue: 'stable',
);

/// Update endpoint served by the website (`update_server`'s
/// `/api/update/check`). Override for a local server:
/// `--dart-define=FP_UPDATE_URL=http://127.0.0.1:8090/api/update/check`
const String updateCheckEndpoint = String.fromEnvironment(
  'FP_UPDATE_URL',
  defaultValue: 'https://freeplayer.8a5.cn/api/update/check',
);

/// Tiny assets attached to every release so the update check never needs the
/// GitHub API: the mirror serves release files, but proxying api.github.com is
/// not reliable for users in mainland China.
const String updateVersionUrl = String.fromEnvironment(
  'FP_UPDATE_VERSION_URL',
  defaultValue:
      'https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/version.txt',
);
const String updateVersionUrlDirect =
    'https://github.com/net900/freeplayer/releases/latest/download/version.txt';
const String updateShaUrl =
    'https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/sha256.txt';
const String updateShaUrlDirect =
    'https://github.com/net900/freeplayer/releases/latest/download/sha256.txt';

/// Release feed used by the update check.
///
/// The public GitHub API is not reachable for many users, so both the check
/// and the download go through the gh-proxy mirror; the direct addresses stay
/// as fallbacks. The client compares the release tag with [appVersion].
const String updateGithubApi = String.fromEnvironment(
  'FP_UPDATE_API',
  defaultValue:
      'https://v4.gh-proxy.org/https://api.github.com/repos/net900/freeplayer/releases/latest',
);

/// Direct GitHub API, tried when the mirror does not answer.
const String updateGithubApiDirect =
    'https://api.github.com/repos/net900/freeplayer/releases/latest';

/// Fixed installer address: `latest/download/...` always resolves to the
/// newest published release, so no per-version URL is baked into the client.
const String updateDownloadUrl = String.fromEnvironment(
  'FP_UPDATE_DOWNLOAD',
  defaultValue:
      'https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Setup.exe',
);

/// Android installer asset: every release uploads the APK under this fixed
/// name so `latest/download/...` never changes.
const String updateApkUrl = String.fromEnvironment(
  'FP_UPDATE_APK',
  defaultValue:
      'https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Android.apk',
);
const String updateApkUrlDirect =
    'https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Android.apk';
const String updateApkShaUrl =
    'https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/apk-sha256.txt';
const String updateApkShaUrlDirect =
    'https://github.com/net900/freeplayer/releases/latest/download/apk-sha256.txt';

/// Direct GitHub download, offered as the mirror.
const String updateDownloadDirect =
    'https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Setup.exe';

/// GitHub release page for the manual download link.
const String updateReleasePage =
    'https://github.com/net900/freeplayer/releases/latest';

/// Where the client learns which source core (DLL) to download. The source
/// gateway announces the version and address; the file itself is fetched and
/// verified by the client. Override when packaging:
/// `--dart-define=FP_CORE_URL=https://example.com/api/core/check`
const String coreCheckEndpoint = String.fromEnvironment(
  'FP_CORE_URL',
  defaultValue: 'https://free-hg.8a5.cn/api/core/check',
);

/// Where Android learns which gateway binary to download. Same manifest shape
/// as the core; the client adds `platform=android-arm64`. Override for a local
/// server: `--dart-define=FP_GATEWAY_URL=http://10.0.2.2:8090/api/core/check`
const String gatewayManifestEndpoint = String.fromEnvironment(
  'FP_GATEWAY_URL',
  defaultValue: 'https://free-hg.8a5.cn/api/core/check',
);

String get updateChannelLabel => updateChannel == 'beta' ? '测试版' : '正式版';

/// Project links shown in 设置 → 关于.
const String projectWebsite = String.fromEnvironment(
  'FP_WEBSITE',
  defaultValue: 'https://freeplayer.8a5.cn',
);

const String projectRepository = 'https://github.com/net900/freeplayer';

/// Where 问题反馈 posts its payload. The endpoint is a small PHP forwarder;
/// it holds the notification key server-side, so the app never ships it.
const String feedbackEndpoint = String.fromEnvironment(
  'FP_FEEDBACK_ENDPOINT',
  defaultValue: 'https://freeplayer.8a5.cn/feedback.php',
);
