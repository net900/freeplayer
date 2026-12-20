package cn.freeplayer.mini.core.source

/**
 * Android gateway target selected from the process primary ABI. The publisher
 * serves `android-arm64` and `android-armeabi-v7a`; both binaries are Bionic
 * dynamic PIE files and must be mapped by the matching system linker, never
 * exec'd directly (W^X private storage).
 */
internal data class GatewayTarget(
    val platform: String,
    val linker: String,
)

internal fun gatewayTarget(
    primaryAbi: String,
    hasLinker64: Boolean,
    hasLinker: Boolean,
): GatewayTarget? = when (primaryAbi) {
    "arm64-v8a" -> if (hasLinker64) {
        GatewayTarget("android-arm64", "/system/bin/linker64")
    } else {
        null
    }
    "armeabi-v7a" -> if (hasLinker) {
        GatewayTarget("android-armeabi-v7a", "/system/bin/linker")
    } else {
        null
    }
    else -> null
}