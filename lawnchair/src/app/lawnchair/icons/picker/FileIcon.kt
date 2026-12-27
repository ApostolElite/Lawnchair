package app.lawnchair.icons.picker

import android.content.ContentResolver
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.util.Base64
import androidx.annotation.RequiresApi
import app.lawnchair.icons.ExtendedBitmapDrawable
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Self-contained override, saved and restored together with the existing Room row. */
internal object FileIcon {
    const val PACK = ":file"
    private const val SIZE = 192
    private const val MAX_ENCODED = 256 * 1024

    @RequiresApi(28)
    fun read(resolver: ContentResolver, uri: Uri): Pair<Bitmap, IconPickerItem>? {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
        return try {
            val source = ImageDecoder.createSource(resolver, uri)
            val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val width = info.size.width
                val height = info.size.height
                require(width in 1..16384 && height in 1..16384)
                val side = maxOf(width, height, SIZE)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize(maxOf(1, width * SIZE / side), maxOf(1, height * SIZE / side))
            }
            val output = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) return null
            val data = Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
            if (data.length > MAX_ENCODED) return null
            bitmap to IconPickerItem(PACK, data, "", IconType.Normal)
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            // A document provider can revoke access or supply an invalid image.
            null
        }
    }

    fun drawable(resources: Resources, data: String): Drawable? {
        if (data.length !in 1..MAX_ENCODED) return null
        val bytes = try {
            Base64.decode(data, Base64.NO_WRAP)
        } catch (_: IllegalArgumentException) {
            return null
        }
        // Backups may have been produced outside Lawnchair.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..SIZE || bounds.outHeight !in 1..SIZE || bounds.outMimeType != "image/png") return null
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        return ExtendedBitmapDrawable.wrap(resources, BitmapDrawable(resources, bitmap), true)
    }
}
