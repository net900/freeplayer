package cn.freeplayer.mini.feature.login

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/** Writes only the QR bitmap. No screenshots, gallery reads, or persistent app copies. */
internal object QrGallery {
    suspend fun save(context: Context, bitmap: Bitmap, isCurrent: () -> Boolean): Boolean = withContext(Dispatchers.IO) {
        val name = "FreePlayer-QR-${UUID.randomUUID()}.png"
        val canPublish = { ensureActive(); isCurrent() }
        if (!canPublish()) return@withContext false
        if (Build.VERSION.SDK_INT >= 29) saveScoped(context, bitmap, name, canPublish)
        else saveLegacy(context, bitmap, name, canPublish)
    }

    private fun values(name: String, bitmap: Bitmap) = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.WIDTH, bitmap.width)
        put(MediaStore.Images.Media.HEIGHT, bitmap.height)
    }

    @RequiresApi(29)
    private fun saveScoped(context: Context, bitmap: Bitmap, name: String, canPublish: () -> Boolean): Boolean {
        val resolver = context.contentResolver
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val pending = values(name, bitmap).apply {
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/FreePlayer")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, pending) ?: return false
        var published = false
        try {
            val written = resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } == true
            if (!written || !canPublish()) return false
            published = resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null) > 0
            return published
        } finally {
            if (!published) runCatching { resolver.delete(uri, null, null) }
        }
    }

    @Suppress("DEPRECATION") // Android 7–9 only, with WRITE_EXTERNAL_STORAGE.
    private fun saveLegacy(context: Context, bitmap: Bitmap, name: String, canPublish: () -> Boolean): Boolean {
        val directory = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "FreePlayer")
        if (!directory.isDirectory && !directory.mkdirs()) return false
        val image = File(directory, name)
        val temp = File.createTempFile(".fp-qr-", ".tmp", directory)
        var published = false
        try {
            val written = temp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (!written || !canPublish()) return false
            if (!temp.renameTo(image)) throw IOException("Unable to publish QR image")
            if (!canPublish()) return false
            published = context.contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                values(name, bitmap).apply { put(MediaStore.Images.Media.DATA, image.absolutePath) },
            ) != null
            return published
        } finally {
            temp.delete()
            if (!published) image.delete()
        }
    }
}
