package do_.linux.lindo.ech

/**
 * JNI surface of LinDo's native-ech gateway (liblindo_ech.so).
 * The package and object names must match the exported Java_do_1_linux_lindo_ech_* symbols.
 */
internal object NativeEchBridge {
    val loaded: Boolean
    val loadError: String

    init {
        var ok = false
        var error = ""
        try {
            runCatching { System.loadLibrary("c++_shared") }
            System.loadLibrary("lindo_ech")
            ok = true
        } catch (t: Throwable) {
            error = t.message ?: t::class.java.simpleName
        }
        loaded = ok
        loadError = error
    }

    const val ROUTE_MODE_ECH_DIRECT = 0

    external fun nativeGenerateCaJson(): String

    external fun nativeStartGatewayWithMode(
        certPem: String,
        keyPem: String,
        netHandle: Long,
        bypassVpn: Boolean,
        routeMode: Int,
        proxyHost: String,
        proxyPort: Int,
    ): Int

    external fun nativeStopGateway()
    external fun nativeUpdateNetwork(netHandle: Long, bypassVpn: Boolean)
    external fun nativeSetBrowserMajorVersion(major: Int)
    external fun nativeCanBindNetwork(netHandle: Long): Boolean
    external fun nativeVerifyLeafDer(leafDer: ByteArray, host: String): Boolean
    external fun nativeRotateStickyIp()
    external fun nativeRotateStickyIpForChallenge()
    external fun nativeGetStatusJson(): String
    external fun nativeAddMitmHost(host: String)
}
