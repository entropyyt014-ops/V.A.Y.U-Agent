package com.vayu.agent.tools

import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.FileProvider
import com.vayu.agent.core.Agent
import com.vayu.agent.tools.ToolRouter.Out
import com.vayu.agent.tools.ToolRouter.app
import com.vayu.agent.tools.ToolRouter.findAny
import com.vayu.agent.tools.ToolRouter.findText
import com.vayu.agent.tools.ToolRouter.markAction
import com.vayu.agent.tools.ToolRouter.settleOnPackage
import com.vayu.agent.tools.ToolRouter.settledSnap
import com.vayu.agent.tools.ToolRouter.snap
import com.vayu.agent.tools.ToolRouter.start
import com.vayu.agent.tools.ToolRouter.svc
import com.vayu.agent.tools.ToolRouter.tapTarget
import com.vayu.agent.tools.ToolRouter.work
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Apps as a person manages them: list, what's open, info, force stop, uninstall, clear, install. */
internal object AppTools {

    suspend fun run(a: JSONObject): Out = when (val act = a.optString("action").ifBlank { "list" }) {
        "list" -> list(a)
        "current" -> current()
        "recent" -> recent()
        "info" -> info(a)
        "settings" -> Nav.openLink(JSONObject().put("settings", "app").put("package", pkgOf(a).pkg))
        "force_stop" -> forceStop(a)
        "uninstall" -> uninstall(a)
        "clear_cache" -> clearStorage(a, cache = true)
        "clear_data" -> clearStorage(a, cache = false)
        "install" -> install(a)
        else -> throw ToolError("action \"$act\": use list, current, recent, info, settings, force_stop, uninstall, clear_cache, clear_data or install")
    }

    private fun list(a: JSONObject): Out {
        val q = a.optString("query").ifBlank { a.optString("name") }.lowercase()
        val apps = Apps.list(app).filter { q.isEmpty() || it.label.lowercase().contains(q) || it.pkg.contains(q) }
        if (apps.isEmpty()) return Out("no apps match \"$q\"", true)
        return Out(apps.joinToString("\n") { "${it.label} = ${it.pkg}" })
    }

    /** Launchable app by name, or any installed package by its exact package name. */
    private fun pkgOf(a: JSONObject): App {
        val name = a.optString("name").ifBlank { a.optString("package") }.trim()
        if (name.isEmpty()) throw ToolError("Give the app name (or package).")
        Apps.resolve(app, name)?.let { return it }
        val pm = app.packageManager
        return try {
            val ai = pm.getApplicationInfo(name, 0)
            App(pm.getApplicationLabel(ai).toString(), name)
        } catch (_: PackageManager.NameNotFoundException) {
            val sug = Apps.suggestions(app, name)
            throw ToolError("No app \"$name\" installed." + if (sug.isNotEmpty()) " Close: " + sug.joinToString { "${it.label} = ${it.pkg}" } else "")
        }
    }

    private fun current(): Out {
        val s = snap()
        val pkg = s.info.pkg
        val v = try { app.packageManager.getPackageInfo(pkg, 0).versionName } catch (_: Exception) { null }
        val act = svc().lastActivity?.substringAfterLast('.')
        return Out("${s.info.app} = $pkg" + (v?.let { " · v$it" } ?: "") + (act?.let { " · screen $it" } ?: "") +
            (s.info.title?.let { " · \"$it\"" } ?: ""))
    }

    private fun recent(): Out {
        val s = svc()
        val list = s.recentPackages()
        if (list.isEmpty()) return Out("no app switches seen since VAYU started")
        return Out("most recent first:\n" + list.joinToString("\n") { "${s.appLabel(it)} = $it" })
    }

    private fun info(a: JSONObject): Out {
        val ap = pkgOf(a)
        val pm = app.packageManager
        val pi = pm.getPackageInfo(ap.pkg, 0)
        val ai = pi.applicationInfo!!
        val df = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val system = ai.flags and ApplicationInfo.FLAG_SYSTEM != 0
        return Out(
            "${ap.label} = ${ap.pkg}\nversion ${pi.versionName} (${pi.longVersionCode}) · target SDK ${ai.targetSdkVersion}" +
                "\ninstalled ${df.format(Date(pi.firstInstallTime))} · updated ${df.format(Date(pi.lastUpdateTime))}" +
                "\n${if (system) "system app" else "user app"} · ${if (ai.enabled) "enabled" else "disabled"}" +
                (if (pm.getLaunchIntentForPackage(ap.pkg) == null) " · no launcher icon" else ""),
        )
    }

    private suspend fun openDetails(pkg: String) {
        val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val settingsPkg = i.resolveActivity(app.packageManager)?.packageName ?: "com.android.settings"
        start(i, "open App info")
        settleOnPackage(settingsPkg)
        ToolRouter.waitForAny(listOf("Force stop", "Storage", "Uninstall", "Disable", "Notifications"))
    }

    private suspend fun back() {
        markAction()
        svc().global(GLOBAL_ACTION_BACK)
        svc().settle(300, 2000, since = ToolRouter.actedAt)
    }

    private suspend fun forceStop(a: JSONObject): Out {
        val ap = pkgOf(a)
        if (ap.pkg == app.packageName) throw ToolError("VAYU cannot force-stop itself (use the kill switch).")
        Agent.touch("force-stopping ${ap.label}")
        openDetails(ap.pkg)
        val btn = findAny(listOf("Force stop", "Force Stop", "Stop"))
            ?: throw ToolError("No Force stop button on ${ap.label}'s App info.\n" + snap().format())
        if (btn.el?.flags?.contains("disabled") == true) {
            back()
            return Out("✓ ${ap.label} was not running (Force stop is greyed out)")
        }
        tapTarget(btn, 0, false, "tapped")
        ToolRouter.waitForAny(listOf("OK", "Cancel"), 5000)
        val ok = findAny(listOf("OK", "Force stop", "Force Stop", "Stop"))
            ?: throw ToolError("Tapped Force stop but no confirm button appeared.\n" + snap().format())
        tapTarget(ok, 0, false, "confirmed")
        val after = findAny(listOf("Force stop", "Force Stop", "Stop"))
        val stopped = after?.el?.flags?.contains("disabled") ?: true
        back()
        return Out(if (stopped) "✓ force-stopped ${ap.label}" else "✓ tapped Force stop for ${ap.label} (button still active: it may have restarted)")
    }

    private suspend fun uninstall(a: JSONObject): Out {
        val ap = pkgOf(a)
        val pm = app.packageManager
        if (ap.pkg == app.packageName) throw ToolError("VAYU will not uninstall itself.")
        val ai = pm.getApplicationInfo(ap.pkg, 0)
        if (ai.flags and ApplicationInfo.FLAG_SYSTEM != 0 && ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP == 0) {
            throw ToolError("${ap.label} is a system app: it cannot be uninstalled. apps action=settings shows Disable if the phone allows it.")
        }
        Agent.touch("uninstalling ${ap.label}")
        ToolRouter.startAndSettle(Intent(Intent.ACTION_DELETE, Uri.parse("package:${ap.pkg}")), "uninstall ${ap.label}")
        val ok = findAny(listOf("OK", "Uninstall", "UNINSTALL", "Delete"))
            ?: throw ToolError("The uninstall dialog did not show an OK button.\n" + snap().format())
        tapTarget(ok, 0, false, "confirmed")
        val t0 = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - t0 < 20_000) {
            if (!installed(ap.pkg)) return Out("✓ uninstalled ${ap.label} (${ap.pkg})")
            delay(400)
        }
        throw ToolError("${ap.label} is still installed after 20 s.\n" + snap().format())
    }

    private fun installed(pkg: String) = try { app.packageManager.getPackageInfo(pkg, 0); true } catch (_: PackageManager.NameNotFoundException) { false }

    private suspend fun clearStorage(a: JSONObject, cache: Boolean): Out {
        val ap = pkgOf(a)
        if (ap.pkg == app.packageName && !cache) throw ToolError("VAYU will not wipe its own data (it would forget its relay link).")
        Agent.touch("${if (cache) "clearing cache of" else "clearing data of"} ${ap.label}")
        openDetails(ap.pkg)
        val storage = findText("Storage", exact = false, ocr = false)?.takeIf { it.el?.actionable == true }
            ?: throw ToolError("No Storage entry on ${ap.label}'s App info.\n" + snap().format())
        tapTarget(storage, 0, false, "opened")
        val words = if (cache) listOf("Clear cache", "Clear Cache") else listOf("Clear storage", "Clear data", "Clear Storage", "Clear Data")
        ToolRouter.waitForAny(words)
        val btn = findAny(words) ?: throw ToolError("No ${words.first()} button.\n" + snap().format())
        if (btn.el?.flags?.contains("disabled") == true) {
            back(); back()
            return Out("✓ ${ap.label}: nothing to clear (${words.first()} is greyed out)")
        }
        tapTarget(btn, 0, false, "tapped")
        if (!cache) {
            findAny(listOf("OK", "Delete", "Clear", "Clear storage", "Clear data"))?.let { tapTarget(it, 0, false, "confirmed") }
        }
        val summary = snap().elements.filter { it.label.contains("cache", true) || it.label.contains("data", true) || it.label.contains("storage", true) }
            .take(4).joinToString(" · ") { (it.label + (it.value?.let { v -> " $v" } ?: "")).take(40) }
        back(); back()
        return Out("✓ ${if (cache) "cache" else "data"} cleared for ${ap.label}" + if (summary.isNotEmpty()) "\nnow: $summary" else "")
    }

    // ---------------------------------------------------------------- install

    private suspend fun install(a: JSONObject): Out {
        var path = a.optString("path").trim()
        if (path.isEmpty() && a.optString("url").isNotBlank()) {
            val r = Files.send(app, JSONObject().put("url", a.getString("url")).put("name", a.optString("name").ifBlank { "app.apk" }))
            path = Regex("saved (\\S.*?) ·").find(r.text)?.groupValues?.get(1) ?: throw ToolError("Downloaded, but could not find the file.\n${r.text}")
        }
        if (path.isEmpty()) path = newestApk() ?: throw ToolError("Give path or url of the APK (file action=send puts files in Download/VAYU).")
        val f = File(if (path.startsWith("/")) path else "${android.os.Environment.getExternalStorageDirectory()}/$path")
        if (!f.isFile) throw ToolError("No APK at ${f.path}.")
        val pm = app.packageManager
        val info = pm.getPackageArchiveInfo(f.path, 0) ?: throw ToolError("${f.name} is not a valid APK.")
        val target = info.packageName
        val self = target == app.packageName
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", f)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val wasVersion = try { pm.getPackageInfo(target, 0).longVersionCode } catch (_: Exception) { -1L }
        if (!pm.canRequestPackageInstalls()) return allowInstalls()
        Agent.touch("installing ${f.name}")
        ToolRouter.startAndSettle(intent, "install APKs")
        val t0 = SystemClock.uptimeMillis()
        var grantedSource = false
        while (SystemClock.uptimeMillis() - t0 < 90_000) {
            val s = snap()
            val text = s.elements.joinToString(" ") { it.label }.lowercase()
            when {
                // First install from VAYU: Android asks to allow "Install unknown apps" for VAYU.
                !grantedSource && (text.contains("unknown apps") || text.contains("not allowed to install")) -> {
                    findAny(listOf("Settings", "SETTINGS"))?.let { tapTarget(it, 0, false, "opened") }
                    settledSnap(400, 4000)
                    val sw = snap().elements.firstOrNull { (it.value == "on" || it.value == "off") && (it.label.contains("allow", true) || it.label.contains("source", true)) }
                    if (sw != null && sw.value == "off") tapTarget(ToolRouter.target(sw.id), 0, false, "allowed")
                    grantedSource = true
                    back()
                    settledSnap(500, 4000)
                }
                findAny(listOf("Install", "INSTALL", "Update", "UPDATE", "Install anyway")) != null -> {
                    val btn = findAny(listOf("Install", "INSTALL", "Update", "UPDATE", "Install anyway"))!!
                    if (self) {
                        // Installing VAYU replaces this very process: answer first, then press Install.
                        work.launch { delay(1500); svc().tapAt(btn.x, btn.y) }
                        return Out("✓ installing the VAYU update now. The phone disconnects for ~20-40 s while it restarts; then call get_screen.")
                    }
                    tapTarget(btn, 0, false, "tapped")
                }
                text.contains("not installed") || text.contains("failed") -> throw ToolError("Install failed.\n" + s.format())
                text.contains("app installed") || findAny(listOf("Open", "OPEN")) != null && findAny(listOf("Done", "DONE")) != null -> {
                    findAny(listOf("Done", "DONE"))?.let { tapTarget(it, 0, false, "tapped") }
                    val now = try { pm.getPackageInfo(target, 0).longVersionCode } catch (_: Exception) { -1L }
                    val label = try { pm.getApplicationLabel(pm.getApplicationInfo(target, 0)).toString() } catch (_: Exception) { target }
                    return Out("✓ installed $label ($target)" + if (wasVersion >= 0) " · updated from version code $wasVersion to $now" else "")
                }
                else -> svc().settle(500, 2500)
            }
            if (installed(target) && (wasVersion < 0 || (try { pm.getPackageInfo(target, 0).longVersionCode } catch (_: Exception) { wasVersion }) != wasVersion) &&
                findAny(listOf("Install", "INSTALL", "Update", "UPDATE")) == null) {
                findAny(listOf("Done", "DONE"))?.let { tapTarget(it, 0, false, "tapped") }
                return Out("✓ installed $target")
            }
        }
        throw ToolError("Install did not finish within 90 s.\n" + snap().format())
    }

    /**
     * "Install unknown apps" is off for VAYU. Android 11 kills the app the moment it is switched on, which
     * would cut this call: answer first, then switch it on. VAYU is back online ~10-30 s later.
     */
    private suspend fun allowInstalls(): Out {
        Agent.touch("allowing installs")
        ToolRouter.startAndSettle(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")), "Install unknown apps")
        val sw = snap().elements.firstOrNull { (it.value == "on" || it.value == "off") && (it.label.contains("allow", true) || it.label.contains("source", true)) }
            ?: throw ToolError("VAYU may not install apps yet, and the switch was not found. Turn on Settings › Apps › Special access › Install unknown apps › VAYU, then call install again.\n" + snap().format())
        val t = ToolRouter.target(sw.id)
        work.launch { delay(1500); svc().tapAt(t.x, t.y) }
        return Out("VAYU is switching on \"Install unknown apps\" for itself. Android restarts VAYU when that happens: the phone is offline for ~10-30 s. Then call apps action=install again with the same path.")
    }

    private fun newestApk(): String? {
        val root = android.os.Environment.getExternalStorageDirectory()
        return listOf(File(root, "Download/VAYU"), File(root, "Download"))
            .flatMap { d -> d.listFiles()?.filter { it.isFile && it.name.endsWith(".apk", true) } ?: emptyList() }
            .maxByOrNull { it.lastModified() }?.path
    }
}
