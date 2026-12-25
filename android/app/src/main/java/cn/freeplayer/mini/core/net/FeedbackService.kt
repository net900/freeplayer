package cn.freeplayer.mini.core.net

import android.util.JsonReader
import android.util.JsonToken
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONObject
import java.io.IOException
import java.io.StringReader
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import kotlin.coroutines.resume

internal const val MAX_FEEDBACK_CHARS = 2_000
internal const val FEEDBACK_PLATFORM = "android"

internal fun feedbackCharCount(value: CharSequence): Int = Character.codePointCount(value, 0, value.length)

internal enum class FeedbackResult { SENT, INVALID_MESSAGE, NOT_CONFIRMED }

/** App feedback is separate from SourceProtocol and never uses the source HTTP client. */
internal class FeedbackService(private val endpoint: HttpUrl = ENDPOINT) {
    suspend fun send(message: String, device: String, version: String): FeedbackResult {
        val text = message.trim()
        if (text.isEmpty() || feedbackCharCount(message) > MAX_FEEDBACK_CHARS) {
            return FeedbackResult.INVALID_MESSAGE
        }
        val json = JSONObject()
            .put("message", text)
            .put("platform", FEEDBACK_PLATFORM)
            .put("device", device)
            .put("version", version)
            .toString().toByteArray(Charsets.UTF_8)
        val payload = object : RequestBody() {
            override fun contentType() = JSON
            override fun contentLength() = json.size.toLong()
            override fun writeTo(sink: BufferedSink) { sink.write(json) }

            // Also prevents implicit POST follow-ups such as 503 + Retry-After: 0.
            override fun isOneShot() = true
        }
        val request = Request.Builder().url(endpoint).post(payload).build()
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resume(FeedbackResult.NOT_CONFIRMED)
                }

                override fun onResponse(call: Call, response: Response) {
                    val confirmed = try {
                        response.use { it.isSuccessful && confirmsReceipt(it) }
                    } catch (_: IOException) {
                        false
                    } catch (_: IllegalStateException) {
                        false
                    }
                    continuation.resume(if (confirmed) FeedbackResult.SENT else FeedbackResult.NOT_CONFIRMED)
                }
            })
        }
    }

    private fun confirmsReceipt(response: Response): Boolean {
        val body = response.body ?: return false
        if (body.contentLength() > MAX_REPLY_BYTES) return false
        val source = body.source()
        if (source.request(MAX_REPLY_BYTES + 1)) return false
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(source.readByteArray())).toString()
        // Android's JsonReader also accepts upper-case literals and unknown string escapes in strict mode.
        val tokens = JSON_TOKEN.matcher(text)
        var offset = 0
        while (offset < text.length) {
            if (!tokens.region(offset, text.length).lookingAt()) return false
            offset = tokens.end()
        }
        return JsonReader(StringReader(text)).use { reader ->
            if (reader.peek() != JsonToken.BEGIN_OBJECT) return false
            reader.beginObject()
            var confirmed = false
            while (reader.hasNext()) {
                if (reader.nextName() == "ok") {
                    if (confirmed || reader.peek() != JsonToken.BOOLEAN || !reader.nextBoolean()) return false
                    confirmed = true
                } else {
                    reader.skipValue()
                }
            }
            reader.endObject()
            confirmed && reader.peek() == JsonToken.END_DOCUMENT
        }
    }

    private companion object {
        val ENDPOINT = "https://freeplayer.8a5.cn/feedback.php".toHttpUrl()
        val JSON = "application/json; charset=utf-8".toMediaType()
        val JSON_TOKEN: Pattern = Pattern.compile(
            """[\x20\t\r\n]++|[{}\[\]:,]|true|false|null|-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?|""" +
                """"(?:[^"\\\x00-\x1f]|\\(?:["\\/bfnrt]|u[0-9a-fA-F]{4}))*+"""",
        )
        const val MAX_REPLY_BYTES = 8_192L
        val client by lazy {
            OkHttpClient.Builder()
                .retryOnConnectionFailure(false)
                .followRedirects(false)
                .followSslRedirects(false)
                .callTimeout(15, TimeUnit.SECONDS)
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .writeTimeout(8, TimeUnit.SECONDS)
                .build()
        }
    }
}
