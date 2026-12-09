package com.vayu.agent.tools

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.util.Base64
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.vayu.agent.screen.Box
import kotlinx.coroutines.tasks.await
import java.io.ByteArrayOutputStream

class ToolError(msg: String) : Exception(msg)

data class App(val label: String, val pkg: String)

object Apps {
    fun list(ctx: Context): List<App> {
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        return pm.queryIntentActivities(intent, 0)
            .map { App(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .filter { it.pkg != ctx.packageName }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
    }

    /** Best match for a spoken/typed app name, or null. */
    fun resolve(ctx: Context, name: String): App? {
        val q = name.trim().lowercase()
        val apps = list(ctx)
        return apps.firstOrNull { it.pkg.equals(q, true) }
            ?: apps.firstOrNull { it.label.equals(q, true) }
            ?: apps.firstOrNull { it.label.lowercase().startsWith(q) }
            ?: apps.firstOrNull { it.label.lowercase().contains(q) }
            ?: apps.firstOrNull { a -> q.split(' ').filter { it.length > 2 }.let { w -> w.isNotEmpty() && w.all { a.label.lowercase().contains(it) } } }
            ?: apps.firstOrNull { it.pkg.lowercase().contains(q.replace(" ", "")) }
    }

    fun suggestions(ctx: Context, name: String): List<App> {
        val q = name.lowercase().take(3)
        return list(ctx).filter { it.label.lowercase().contains(q) || it.pkg.contains(q) }.take(6)
    }
}

object Ocr {
    data class Line(val text: String, val box: Box)

    suspend fun read(bmp: Bitmap): List<Line> {
        val rec = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val r = rec.process(InputImage.fromBitmap(bmp, 0)).await()
            return r.textBlocks.flatMap { b ->
                b.lines.mapNotNull { l ->
                    val bb = l.boundingBox ?: return@mapNotNull null
                    Line(l.text.trim(), Box(bb.left, bb.top, bb.right, bb.bottom))
                }
            }.filter { it.text.isNotEmpty() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ToolError("Text not in the accessibility tree, and OCR is unavailable on this phone (${e.message?.take(60)}).")
        } finally {
            rec.close()
        }
    }
}

object Img {
    /** Downscale and JPEG-encode: a 720px-wide JPEG is ~4x fewer image tokens than full res. */
    fun jpegBase64(src: Bitmap, maxW: Int = 720, quality: Int = 65): Pair<String, String> {
        val scale = minOf(1f, maxW.toFloat() / src.width)
        val bmp = if (scale < 1f) Bitmap.createScaledBitmap(src, (src.width * scale).toInt(), (src.height * scale).toInt(), true) else src
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP) to "${bmp.width}x${bmp.height}"
    }
}
