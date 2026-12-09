package com.vayu.agent.tools

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import com.vayu.agent.core.Agent
import com.vayu.agent.core.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/**
 * File transfer through the relay, so big files never pass through the AI's context.
 * send: url -> phone storage (MediaStore, so Gallery and pickers show it at once).
 * get:  phone file -> relay upload -> download url for the AI.
 */
object Files {
    class Result(val text: String, val image: Pair<String, String>? = null)

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .build()

    private val root: String get() = Environment.getExternalStorageDirectory().absolutePath

    fun hasAccess(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ctx.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun needAccess(ctx: Context) {
        if (!hasAccess(ctx)) throw ToolError(
            "VAYU has no file access. Ask the user: VAYU app > Setup > \"Let VAYU move files\" > allow.",
        )
    }

    fun uploadHint(): String = "upload: curl -sT FILE \"${Prefs.relayUrl}/files/${Prefs.deviceKey}?name=NAME\"  (then file action=send url=<returned url>)"

    // ------------------------------------------------------------------ send

    suspend fun send(ctx: Context, a: JSONObject): Result = withContext(Dispatchers.IO) {
        var url = a.optString("url").trim()
        if (url.isEmpty()) throw ToolError("send needs url (or data, which the relay turns into a url)")
        if (url.startsWith("/")) url = Prefs.relayUrl + url
        // A relay file link always goes through this phone's own relay address
        // (the AI may have uploaded via localhost, another host name, http vs https...).
        Uri.parse(url).encodedPath?.takeIf { it.startsWith("/files/${Prefs.deviceKey}/") }?.let { url = Prefs.relayUrl + it }
        val t0 = System.currentTimeMillis()
        val resp = try {
            http.newCall(Request.Builder().url(url).build()).execute()
        } catch (e: Exception) {
            throw ToolError("Download failed: ${e.message}")
        }
        resp.use { r ->
            if (!r.isSuccessful) throw ToolError("Download failed: HTTP ${r.code} for $url")
            val body = r.body ?: throw ToolError("Download failed: empty body")
            val name = safeName(a.optString("name").ifBlank { nameFromUrl(r.header("Content-Disposition"), url) })
            val mime = mimeOf(name) ?: body.contentType()?.let { "${it.type}/${it.subtype}" } ?: "application/octet-stream"
            val total = body.contentLength()
            val (saved, size) = save(ctx, name, mime) { out -> copy(body.byteStream(), out, total, "receiving $name") }
            val secs = (System.currentTimeMillis() - t0) / 1000.0
            Result("✓ saved $saved · ${human(size)} · ${"%.1f".format(secs)}s" +
                if (mime.startsWith("image/") || mime.startsWith("video/")) "\nIt is the newest item in Gallery and in app pickers (Instagram, WhatsApp)." else "")
        }
    }

    /** Writes a new shared file; returns (path shown to the AI, bytes written). */
    private suspend fun save(ctx: Context, name: String, mime: String, write: suspend (OutputStream) -> Long): Pair<String, Long> {
        val dir = when {
            mime.startsWith("video/") -> Environment.DIRECTORY_MOVIES
            mime.startsWith("image/") -> Environment.DIRECTORY_PICTURES
            mime.startsWith("audio/") -> Environment.DIRECTORY_MUSIC
            else -> Environment.DIRECTORY_DOWNLOADS
        } + "/VAYU"
        if (Build.VERSION.SDK_INT >= 29) {
            val coll = when {
                mime.startsWith("video/") -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                mime.startsWith("image/") -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                mime.startsWith("audio/") -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                else -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
            val cr = ctx.contentResolver
            val uri = cr.insert(coll, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }) ?: throw ToolError("Phone storage refused the file.")
            val n = try {
                cr.openOutputStream(uri)!!.use { write(it) }
            } catch (e: Throwable) {
                cr.delete(uri, null, null)
                throw e
            }
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            // MediaStore may rename duplicates ("clip (1).mp4"): report the real name.
            val real = cr.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            } ?: name
            return "$root/$dir/$real" to n
        }
        val folder = File(Environment.getExternalStoragePublicDirectory(dir.substringBefore('/')), "VAYU").apply { mkdirs() }
        var f = File(folder, name)
        var i = 1
        while (f.exists()) f = File(folder, name.substringBeforeLast('.') + " ($i)" + name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }).also { i++ }
        val n = f.outputStream().use { write(it) }
        MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), arrayOf(mime), null)
        return f.absolutePath to n
    }

    // ------------------------------------------------------------------ get

    suspend fun get(ctx: Context, a: JSONObject): Result = withContext(Dispatchers.IO) {
        needAccess(ctx)
        val src = pick(ctx, a)
        val mime = src.mime ?: mimeOf(src.name) ?: "application/octet-stream"
        Agent.touch("sending ${src.name} to the AI")
        val body = object : RequestBody() {
            override fun contentType() = mime.toMediaTypeOrNull()
            override fun contentLength() = src.size
            override fun writeTo(sink: BufferedSink) { src.open().use { sink.writeAll(it.source()) } }
        }
        val url = "${Prefs.relayUrl}/files/${Prefs.deviceKey}?name=${Uri.encode(src.name)}"
        val resp = try {
            http.newCall(Request.Builder().url(url).put(body).build()).execute()
        } catch (e: Exception) {
            throw ToolError("Upload to the relay failed: ${e.message}")
        }
        val json = resp.use { r ->
            val t = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw ToolError("Upload to the relay failed: HTTP ${r.code} $t")
            JSONObject(t)
        }
        val link = json.getString("url")
        val image = if (a.optBoolean("view") && mime.startsWith("image/")) preview(src) else null
        Result(
            "✓ ${src.path} · ${human(src.size)}\nurl (valid ${json.optInt("expires_in_s", 3600) / 60} min): $link\n" +
                "save with: curl -so \"${src.name}\" \"$link\"",
            image,
        )
    }

    private class Source(val path: String, val name: String, val size: Long, val mime: String?, val open: () -> InputStream)

    private fun pick(ctx: Context, a: JSONObject): Source {
        val path = a.optString("path").trim()
        if (path.isNotEmpty()) {
            val f = File(if (path.startsWith("/")) path else "$root/$path")
            if (!f.isFile) throw ToolError("No file at ${f.path}. Use file action=list.")
            return Source(f.path, f.name, f.length(), null) { f.inputStream() }
        }
        val latest = a.optString("latest").ifBlank { throw ToolError("get needs path or latest (photo, video, screenshot, download)") }
        val cr = ctx.contentResolver
        val ext = if (Build.VERSION.SDK_INT >= 29) MediaStore.VOLUME_EXTERNAL_PRIMARY else "external"
        val (coll, where) = when (latest) {
            "photo" -> MediaStore.Images.Media.getContentUri(ext) to "${MediaStore.MediaColumns.DATA} NOT LIKE '%Screenshot%'"
            "screenshot" -> MediaStore.Images.Media.getContentUri(ext) to "${MediaStore.MediaColumns.DATA} LIKE '%Screenshot%'"
            "video" -> MediaStore.Video.Media.getContentUri(ext) to null
            "download" -> MediaStore.Files.getContentUri(ext) to
                "${MediaStore.MediaColumns.DATA} LIKE '$root/Download/%' AND ${MediaStore.MediaColumns.SIZE} > 0"
            else -> throw ToolError("latest must be photo, video, screenshot or download")
        }
        val cols = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.MIME_TYPE,
        )
        cr.query(coll, cols, where, null, "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")?.use { c ->
            while (c.moveToNext()) {
                val uri = ContentUris.withAppendedId(coll, c.getLong(0))
                val data = c.getString(1) ?: continue
                return Source(data, c.getString(2) ?: File(data).name, c.getLong(3), c.getString(4)) {
                    cr.openInputStream(uri) ?: throw ToolError("Cannot open $data")
                }
            }
        }
        throw ToolError("No $latest found on the phone.")
    }

    private fun preview(src: Source): Pair<String, String>? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        src.open().use { BitmapFactory.decodeStream(it, null, o) }
        var sample = 1
        while (o.outWidth / (sample * 2) >= 720) sample *= 2
        val bmp: Bitmap? = src.open().use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        bmp?.let { Img.jpegBase64(it) }
    } catch (_: Exception) { null }

    // ------------------------------------------------------------------ list

    fun list(ctx: Context, a: JSONObject): Result {
        needAccess(ctx)
        val sb = StringBuilder(uploadHint()).append('\n')
        val dir = a.optString("dir").trim()
        if (dir.isNotEmpty()) {
            val d = File(if (dir.startsWith("/")) dir else "$root/$dir")
            val items = d.listFiles()?.sortedByDescending { it.lastModified() }?.take(30)
                ?: throw ToolError("No folder at ${d.path}")
            sb.append("${d.path}/ (${items.size} newest)\n")
            items.forEach { sb.append(if (it.isDirectory) "${it.name}/\n" else "${it.name} · ${human(it.length())} · ${age(it.lastModified())}\n") }
            return Result(sb.toString().trimEnd())
        }
        val coll = MediaStore.Files.getContentUri(if (Build.VERSION.SDK_INT >= 29) MediaStore.VOLUME_EXTERNAL_PRIMARY else "external")
        val cols = arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
        val where = "${MediaStore.MediaColumns.SIZE} > 0 AND ${MediaStore.MediaColumns.MIME_TYPE} IS NOT NULL AND ${MediaStore.MediaColumns.DATA} NOT LIKE '%/.%' AND ${MediaStore.MediaColumns.DATA} NOT LIKE '$root/Android/%'"
        sb.append("newest files:\n")
        ctx.contentResolver.query(coll, cols, where, null, "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")?.use { c ->
            var n = 0
            while (c.moveToNext() && n < 15) {
                val p = c.getString(0) ?: continue
                sb.append("${p.removePrefix("$root/")} · ${human(c.getLong(1))} · ${age(c.getLong(2) * 1000)}\n")
                n++
            }
        }
        return Result(sb.toString().trimEnd())
    }

    // ------------------------------------------------------------------ open / share / delete

    /** Opens a phone file in an app, or hands it to an app's share screen (post to Instagram, send on WhatsApp). */
    suspend fun openOrShare(ctx: Context, a: JSONObject, act: String): ToolRouter.Out {
        needAccess(ctx)
        val src = pick(ctx, a)
        val f = File(src.path)
        if (!f.isFile) throw ToolError("No file at ${src.path}.")
        val mime = src.mime ?: mimeOf(src.name) ?: "*/*"
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
        val appName = a.optString("app").trim()
        val pkg = if (appName.isEmpty()) null else (Apps.resolve(ctx, appName)?.pkg ?: throw ToolError("No app \"$appName\" installed."))
        val intent = if (act == "open") {
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
        } else {
            Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).apply {
                a.optString("text").takeIf { it.isNotBlank() }?.let { putExtra(Intent.EXTRA_TEXT, it) }
            }
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (pkg != null) intent.setPackage(pkg)
        val launch = if (pkg == null && act == "share") Intent.createChooser(intent, "Share").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) else intent
        val before = ToolRouter.tracker.last
        Agent.touch("${if (act == "open") "opening" else "sharing"} ${src.name.take(24)}")
        ToolRouter.start(launch, if (act == "open") "open ${src.name}" else "share ${src.name}")
        val (after, ms) = ToolRouter.settledSnap(500, 7000)
        return ToolRouter.Out("✓ ${if (act == "open") "opened" else "shared"} ${src.name}${if (pkg != null) " → $appName" else ""} · ${ms}ms\n" +
            ToolRouter.diffSince(before, after))
    }

    fun delete(ctx: Context, a: JSONObject): Result {
        needAccess(ctx)
        val path = a.optString("path").trim().ifEmpty { throw ToolError("delete needs path (see file action=list)") }
        val f = File(if (path.startsWith("/")) path else "$root/$path")
        if (!f.isFile) throw ToolError("No file at ${f.path}.")
        val size = f.length()
        // Remove the MediaStore row too, so Gallery and pickers forget it.
        try {
            ctx.contentResolver.delete(MediaStore.Files.getContentUri("external"), "${MediaStore.MediaColumns.DATA}=?", arrayOf(f.absolutePath))
        } catch (_: Exception) { }
        if (f.exists() && !f.delete()) throw ToolError("Android refused to delete ${f.path}.")
        return Result("✓ deleted ${f.path} (${human(size)})")
    }

    // ------------------------------------------------------------------ util

    private suspend fun copy(input: InputStream, out: OutputStream, total: Long, what: String): Long {
        val buf = ByteArray(64 * 1024)
        var n = 0L
        var lastPct = -1
        input.use {
            while (true) {
                currentCoroutineContext().ensureActive() // STOP / kill cancels a transfer
                val r = it.read(buf)
                if (r < 0) break
                out.write(buf, 0, r)
                n += r
                if (total > 0) {
                    val pct = (n * 100 / total).toInt()
                    if (pct / 10 != lastPct / 10) { lastPct = pct; Agent.touch("$what $pct%") }
                }
            }
        }
        return n
    }

    fun safeName(n: String): String =
        n.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[^\\w.\\- ()]+"), "_").trim().take(120)
            .ifEmpty { "file" }.let { if (it == "." || it == "..") "file" else it }

    private fun nameFromUrl(disposition: String?, url: String): String {
        disposition?.let { Regex("filename=\"?([^\";]+)").find(it)?.groupValues?.get(1) }?.let { return it }
        return Uri.decode(Uri.parse(url).lastPathSegment ?: "file")
    }

    fun mimeOf(name: String): String? =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())

    fun human(b: Long): String = when {
        b >= 1L shl 30 -> "%.1f GB".format(b / 1073741824.0)
        b >= 1L shl 20 -> "%.1f MB".format(b / 1048576.0)
        b >= 1L shl 10 -> "${b / 1024} KB"
        else -> "$b B"
    }

    private fun age(ms: Long): String {
        val s = (System.currentTimeMillis() - ms) / 1000
        return when {
            s < 90 -> "just now"
            s < 3600 -> "${s / 60} min ago"
            s < 86400 -> "${s / 3600} h ago"
            else -> "${s / 86400} d ago"
        }
    }
}
