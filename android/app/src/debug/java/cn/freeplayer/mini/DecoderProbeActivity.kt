@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package cn.freeplayer.mini

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.widget.TextView
import androidx.media3.common.MimeTypes
import androidx.media3.decoder.ffmpeg.FfmpegLibrary

/** Debug-only smoke probe for the bundled FFmpeg software decoder. */
class DecoderProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val abi = android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
        val dir = java.io.File(filesDir, "decoder").apply { mkdirs() }
        val dst = java.io.File(dir, "libffmpegJNI_dl.so")
        val copy = runCatching {
            java.util.zip.ZipFile(applicationInfo.sourceDir).use { zip ->
                val entry = zip.getEntry("lib/$abi/libffmpegJNI.so")
                    ?: error("missing lib/$abi/libffmpegJNI.so")
                zip.getInputStream(entry).use { input ->
                    dst.outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
        val appDataLoad = runCatching { System.load(dst.absolutePath) }
        Log.i("FP_PROBE", "appDataCopy=${copy.isSuccess} appDataLoad=${appDataLoad.isSuccess} err=${appDataLoad.exceptionOrNull()?.message}")
        val available = FfmpegLibrary.isAvailable()
        val h264 = FfmpegLibrary.supportsFormat(MimeTypes.VIDEO_H264)
        val version = FfmpegLibrary.getVersion()
        val text = "ffmpeg=$available h264=$h264 version=$version"
        Log.i("FP_PROBE", text)
        if (intent.getBooleanExtra("download", false)) {
            Thread {
                val manager = (application as MiniApp).container.decoder
                val result = kotlinx.coroutines.runBlocking { manager.download() }
                val loaded = result.isSuccess && manager.loadInstalled()
                Log.i(
                    "FP_PROBE",
                    "download=${result.isSuccess} loaded=$loaded file=${manager.installedFile} " +
                        "err=${result.exceptionOrNull()?.message}",
                )
            }.start()
        }
        setContentView(TextView(this).apply {
            this.text = text
            textSize = 22f
            setPadding(48, 160, 48, 48)
        })
    }
}
