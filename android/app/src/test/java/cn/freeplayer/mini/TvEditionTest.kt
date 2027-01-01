package cn.freeplayer.mini

import android.app.Activity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.TvQrInput
import cn.freeplayer.mini.core.ui.TvRemoteInputServer
import cn.freeplayer.mini.core.ui.TvUi
import cn.freeplayer.mini.core.ui.widget.FpIconButton
import cn.freeplayer.mini.core.update.AppUpdater
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.net.Socket
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Covers the TV-edition input plumbing and (in the tv build) the standalone TV shell. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-notouch", shadows = [TvMode::class])
class TvEditionTest {
    @Test
    fun parsesPhoneSubmittedText() {
        assertEquals(
            "https://example.com/source.js?x=1&y=2",
            TvRemoteInputServer.parseSubmittedText("text=https%3A%2F%2Fexample.com%2Fsource.js%3Fx%3D1%26y%3D2", 512),
        )
        assertEquals("中文 搜索", TvRemoteInputServer.parseSubmittedText("text=%E4%B8%AD%E6%96%87+%E6%90%9C%E7%B4%A2", 512))
        assertNull(TvRemoteInputServer.parseSubmittedText("text=+++", 512))
        assertNull(TvRemoteInputServer.parseSubmittedText("other=value", 512))
    }

    private val RN = "\r\n"

    @Test
    fun updaterUsesEditionSpecificApkAsset() {
        val app = ApplicationProvider.getApplicationContext<MiniApp>()
        val updater = AppUpdater(app, OkHttpClient())
        fun invoke(name: String): String {
            val method = AppUpdater::class.java.getDeclaredMethod(name)
            method.isAccessible = true
            return method.invoke(updater) as String
        }
        val expected = if (BuildConfig.TV_EDITION) AppUpdater.TV_APK_NAME else "FreePlayer-Android.apk"
        assertEquals(expected, invoke("apkAssetName"))
        assertTrue(invoke("apkDirectUrl").endsWith("/download/$expected"))
        assertTrue(invoke("apkMirrorUrl").endsWith("/download/$expected"))
    }

    @Test
    fun remoteInputServerAcceptsGetAndOneShotPost() {
        val received = AtomicReference<String?>(null)
        val latch = CountDownLatch(1)
        val server = TvRemoteInputServer("搜索", false, 128) {
            received.set(it)
            latch.countDown()
        }
        Assume.assumeTrue("No LAN address on this test host", server.start())
        try {
            val url = server.url!!
            val uri = URI(url)
            val requestPath = uri.rawPath
            Socket("127.0.0.1", uri.port).use { socket ->
                socket.soTimeout = 4000
                val out = socket.getOutputStream()
                val request = "GET $requestPath HTTP/1.1" + RN + "Host: localhost" + RN + "Connection: close" + RN + RN
                out.write(request.toByteArray(Charsets.UTF_8))
                out.flush()
                val page = socket.getInputStream().readBytes().toString(Charsets.UTF_8)
                assertTrue(page.contains("<form"))
                assertTrue(page.contains("发送到电视"))
            }
            val body = "text=中文 搜索".toByteArray(Charsets.UTF_8)
            Socket("127.0.0.1", uri.port).use { socket ->
                socket.soTimeout = 4000
                val out = socket.getOutputStream()
                val header = "POST $requestPath HTTP/1.1" + RN +
                    "Host: localhost" + RN +
                    "Content-Type: application/x-www-form-urlencoded" + RN +
                    "Content-Length: ${body.size}" + RN +
                    "Connection: close" + RN + RN
                out.write(header.toByteArray(Charsets.UTF_8))
                out.write(body)
                out.flush()
                val response = socket.getInputStream().readBytes().toString(Charsets.UTF_8)
                assertTrue(response.contains("200 OK"))
            }
            assertTrue(latch.await(4, TimeUnit.SECONDS))
            assertEquals("中文 搜索", received.get())
        } finally {
            server.close()
        }
    }

    @Test
    fun tvInputWrapAddsFocusableScanButton() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val input = EditText(activity)
        val wrapped = TvQrInput.wrap(activity, input, "脚本地址", maxLength = 256)
        assertTrue(wrapped is LinearLayout)
        val row = wrapped as LinearLayout
        assertEquals(2, row.childCount)
        assertSame(input, row.getChildAt(0))
        assertTrue(row.getChildAt(1) is FpIconButton)
        assertTrue(row.getChildAt(1).isFocusable)
        assertFalse(input.showSoftInputOnFocus)
        assertTrue(input.isFocusable)
    }

    @Test
    fun tvEditionForcesTenFootShellAndPalette() {
        val app = ApplicationProvider.getApplicationContext<MiniApp>()
        if (!BuildConfig.TV_EDITION) return
        assertTrue(app.container.isTv)
        assertSame(Tokens.tvDark, Tokens.dark)
        assertSame(Tokens.tvDark, Tokens.palette(app))
        assertTrue(TvUi.edition)
    }

    @Test
    fun tvEditionDockIsSlideDownReachable() {
        Assume.assumeTrue(BuildConfig.TV_EDITION)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        val activity = controller.get()
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        val root = content.getChildAt(0) as ViewGroup
        val dock = root.getChildAt(1)
        assertTrue(dock is android.widget.HorizontalScrollView)
        val menu = (dock as android.widget.HorizontalScrollView).getChildAt(0) as ViewGroup
        assertTrue(menu.background != null)
        val focusables = (0 until menu.childCount).map { menu.getChildAt(it) }.filter { it.isFocusable }
        assertTrue(focusables.size >= 3)
        assertTrue(focusables.first().requestFocus())
        controller.pause().stop().destroy()
    }
}
