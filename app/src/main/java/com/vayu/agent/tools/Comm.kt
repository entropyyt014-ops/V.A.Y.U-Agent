package com.vayu.agent.tools

import android.Manifest
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import com.vayu.agent.core.Agent
import com.vayu.agent.core.NotifListener
import com.vayu.agent.screen.Element
import com.vayu.agent.tools.ToolRouter.Out
import com.vayu.agent.tools.ToolRouter.Target
import com.vayu.agent.tools.ToolRouter.app
import com.vayu.agent.tools.ToolRouter.diffSince
import com.vayu.agent.tools.ToolRouter.findAny
import com.vayu.agent.tools.ToolRouter.markAction
import com.vayu.agent.tools.ToolRouter.settledSnap
import com.vayu.agent.tools.ToolRouter.snap
import com.vayu.agent.tools.ToolRouter.start
import com.vayu.agent.tools.ToolRouter.startAndSettle
import com.vayu.agent.tools.ToolRouter.svc
import com.vayu.agent.tools.ToolRouter.tapTarget
import com.vayu.agent.tools.ToolRouter.target
import com.vayu.agent.tools.ToolRouter.tracker
import org.json.JSONObject

/** Talking to people: notifications, calls, messages. */
internal object Comm {

    // ---------------------------------------------------------------- notifications

    private val nIds = HashMap<String, Int>()
    private val nKeys = HashMap<Int, String>()
    private var nNext = 1

    private fun nid(key: String) = nIds.getOrPut(key) { (nNext++).also { nKeys[it] = key } }

    suspend fun notifications(a: JSONObject): Out {
        val act = a.optString("action").ifBlank { "list" }
        val nl = NotifListener.instance
        if (nl == null) {
            if (act == "list") {
                // No access: read the shade like a person.
                val before = tracker.last
                markAction()
                svc().global(GLOBAL_ACTION_NOTIFICATIONS)
                val (after, _) = settledSnap(300, 2500)
                return Out("Notification access is off for VAYU, so this is the pulled-down shade (press_key back closes it). " +
                    "For reply/press/dismiss: open_link settings=notification_access and switch VAYU on.\n" + diffSince(before, after))
            }
            throw ToolError("Notification access is off for VAYU. Turn it on: open_link settings=notification_access, then set_value VAYU on (or ask_user).")
        }
        val all = try { nl.activeNotifications?.toList() ?: emptyList() } catch (_: Exception) { emptyList() }
        val mine = all.filter { it.packageName != app.packageName }
        // Group summaries ("3 new messages") repeat their children: keep them only when alone.
        val list = mine.filter { sbn ->
            val summary = sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0
            !summary || mine.none { o -> o !== sbn && o.packageName == sbn.packageName && o.notification.group == sbn.notification.group }
        }.sortedByDescending { it.postTime }
        return when (act) {
            "list" -> {
                val q = a.optString("app").trim().lowercase()
                val shown = list.filter { q.isEmpty() || appLabel(it).lowercase().contains(q) || it.packageName.contains(q) }
                    .take(a.optInt("limit", 15).coerceIn(1, 50))
                if (shown.isEmpty()) Out(if (q.isEmpty()) "no notifications" else "no notifications from \"$q\"")
                else Out("${shown.size} notification(s), newest first:\n" + shown.joinToString("\n") { line(it) })
            }
            "open" -> open(nl, find(list, a))
            "reply" -> reply(find(list, a), a)
            "press" -> press(find(list, a), a)
            "dismiss" -> {
                val sbn = find(list, a)
                nl.cancelNotification(sbn.key)
                Out("✓ dismissed [n${nid(sbn.key)}] ${title(sbn)}")
            }
            "clear_all" -> {
                nl.cancelAllNotifications()
                Out("✓ cleared ${list.count { it.isClearable }} notification(s) (ongoing ones stay)")
            }
            else -> throw ToolError("action must be list, open, reply, press, dismiss or clear_all")
        }
    }

    private fun appLabel(sbn: StatusBarNotification) = try {
        app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
    } catch (_: Exception) { sbn.packageName }

    private fun title(sbn: StatusBarNotification) =
        sbn.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: appLabel(sbn)

    private fun messages(ex: Bundle): List<String> {
        @Suppress("DEPRECATION")
        val arr = ex.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return emptyList()
        return arr.mapNotNull { p ->
            val b = p as? Bundle ?: return@mapNotNull null
            val t = b.getCharSequence("text")?.toString() ?: return@mapNotNull null
            @Suppress("DEPRECATION")
            val who = b.getCharSequence("sender")?.toString() ?: (b.getParcelable("sender_person") as? Person)?.name?.toString()
            if (who != null) "$who: $t" else t
        }.takeLast(3)
    }

    private fun line(sbn: StatusBarNotification): String {
        val n = sbn.notification
        val ex = n.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString()
        val msgs = messages(ex)
        val body = (if (msgs.isNotEmpty()) msgs.joinToString(" | ") else text ?: "").replace(Regex("\\s+"), " ")
        val acts = n.actions?.map { it.title.toString() + if (it.remoteInputs?.isNotEmpty() == true) "✎" else "" }.orEmpty()
        val watchReply = acts.none { it.endsWith("✎") } && Notification.WearableExtender(n).actions.any { it.remoteInputs?.isNotEmpty() == true }
        return "[n${nid(sbn.key)}] ${appLabel(sbn)} · ${title ?: ""}: ${Element.cut(body, 300)} · ${age(sbn.postTime)}" +
            (if (acts.isNotEmpty()) " · buttons: ${acts.joinToString()}" else "") + (if (watchReply) " · can reply" else "") +
            (if (sbn.isOngoing) " · ongoing" else "")
    }

    private fun age(t: Long): String {
        val s = (System.currentTimeMillis() - t) / 1000
        return when {
            s < 60 -> "now"
            s < 3600 -> "${s / 60}m"
            s < 86400 -> "${s / 3600}h"
            else -> "${s / 86400}d"
        }
    }

    private fun find(list: List<StatusBarNotification>, a: JSONObject): StatusBarNotification {
        val raw = a.opt("id")?.toString()?.trim()?.trim('[', ']')?.removePrefix("n")
        if (raw != null) {
            val key = raw.toIntOrNull()?.let { nKeys[it] } ?: throw ToolError("No notification [n$raw]: call notifications action=list.")
            return list.firstOrNull { it.key == key } ?: throw ToolError("Notification [n$raw] is gone.")
        }
        val q = a.optString("app").ifBlank { a.optString("text") }.trim().lowercase()
        if (q.isEmpty()) throw ToolError("Give id (from action=list), or app / text to pick one.")
        return list.firstOrNull { appLabel(it).lowercase().contains(q) || line(it).lowercase().contains(q) }
            ?: throw ToolError("No notification matches \"$q\".")
    }

    private suspend fun open(nl: NotifListener, sbn: StatusBarNotification): Out {
        val n = sbn.notification
        val pi = n.contentIntent ?: throw ToolError("This notification opens nothing. Buttons: ${n.actions?.joinToString { it.title } ?: "none"}")
        val before = tracker.last
        Agent.touch("opening ${title(sbn).take(24)}")
        markAction()
        try { pi.send() } catch (e: PendingIntent.CanceledException) { throw ToolError("The app withdrew this notification's action.") }
        if (n.flags and Notification.FLAG_AUTO_CANCEL != 0) nl.cancelNotification(sbn.key)
        val (after, ms) = settledSnap(400, 6000)
        return Out("✓ opened [n${nid(sbn.key)}] ${title(sbn)} · ${ms}ms\n" + diffSince(before, after))
    }

    private fun reply(sbn: StatusBarNotification, a: JSONObject): Out {
        val text = a.optString("text").ifEmpty { throw ToolError("reply needs text") }
        // Some apps (AOSP Messaging, older chat apps) put their reply box only in the smartwatch
        // extension; it works the same from the phone.
        val action = (sbn.notification.actions.orEmpty().asList() + Notification.WearableExtender(sbn.notification).actions)
            .firstOrNull { it.remoteInputs?.isNotEmpty() == true }
            ?: throw ToolError("This notification has no reply box. Use action=open and type in the app.")
        val intent = Intent()
        val results = Bundle()
        for (ri in action.remoteInputs) results.putCharSequence(ri.resultKey, text)
        RemoteInput.addResultsToIntent(action.remoteInputs, intent, results)
        Agent.touch("replying to ${title(sbn).take(20)}")
        try { action.actionIntent.send(app, 0, intent) } catch (e: PendingIntent.CanceledException) { throw ToolError("The app withdrew the reply action.") }
        return Out("✓ replied to [n${nid(sbn.key)}] ${title(sbn)}: \"${text.take(60)}\"")
    }

    private fun press(sbn: StatusBarNotification, a: JSONObject): Out {
        val b = a.optString("button").trim().ifEmpty { throw ToolError("press needs button (its text)") }
        val action = sbn.notification.actions?.firstOrNull { it.title.toString().equals(b, true) }
            ?: sbn.notification.actions?.firstOrNull { it.title.toString().contains(b, true) }
            ?: throw ToolError("No \"$b\" button. Buttons: ${sbn.notification.actions?.joinToString { it.title } ?: "none"}")
        if (action.remoteInputs?.isNotEmpty() == true) return reply(sbn, a)
        markAction()
        try { action.actionIntent.send() } catch (e: PendingIntent.CanceledException) { throw ToolError("The app withdrew that button.") }
        return Out("✓ pressed \"${action.title}\" on [n${nid(sbn.key)}] ${title(sbn)}")
    }

    // ---------------------------------------------------------------- calls

    private fun granted(p: String) = app.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    /** A phone number as given, or a contact's number when [to] is a name. */
    private fun number(to: String): String {
        val digits = to.filter { it.isDigit() || it == '+' }
        if (digits.count { it.isDigit() } >= 3 && to.none { it.isLetter() }) return digits
        if (!granted(Manifest.permission.READ_CONTACTS)) {
            throw ToolError("\"$to\" is a name: give a phone number, or let VAYU read contacts (VAYU app > Setup > Calls & contacts).")
        }
        val uri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, Uri.encode(to))
        app.contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0).filter { it.isDigit() || it == '+' }
        }
        throw ToolError("No contact named \"$to\".")
    }

    suspend fun call(a: JSONObject): Out {
        when (a.optString("action").ifBlank { "dial" }.lowercase()) {
            "end", "hang_up", "hangup" -> return endOrAnswer(end = true)
            "answer", "accept", "pick_up" -> return endOrAnswer(end = false)
        }
        val to = a.optString("number").ifBlank { a.optString("to") }.trim().ifEmpty { throw ToolError("Give number (or to = contact name).") }
        val num = number(to)
        val before = tracker.last
        Agent.touch("calling $to")
        if (granted(Manifest.permission.CALL_PHONE)) {
            startAndSettle(Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(num))), "place calls")
        } else {
            val (dialer, _) = startAndSettle(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(num))), "dial numbers")
            // The dialer shows the number: press its call button.
            val btn = dialer.elements.firstOrNull { e ->
                e.actionable && e.role != "input" && e.label.lowercase().let { l ->
                    l == "call" || l == "dial" || l == "voice call" || l.startsWith("call ") || l == "dial button"
                }
            }?.let { target(it.id) } ?: findAny(listOf("Call", "Dial"))
                ?: throw ToolError("The dialer opened with $num but has no call button I can see.\n" + snap().format())
            tapTarget(btn, 0, false, "pressed call")
        }
        val (after, ms) = settledSnap(500, 6000)
        return Out("✓ calling $num · ${ms}ms\n" + diffSince(before, after))
    }

    private suspend fun endOrAnswer(end: Boolean): Out {
        val verb = if (end) "end" else "answer"
        if (granted(Manifest.permission.ANSWER_PHONE_CALLS)) {
            val tm = app.getSystemService(TelecomManager::class.java)
            @Suppress("DEPRECATION")
            val ok = try { if (end) tm.endCall() else { tm.acceptRingingCall(); true } } catch (_: SecurityException) { false }
            if (ok) return Out(if (end) "✓ call ended" else "✓ call answered")
        }
        // The in-call screen's button, else the call notification's button.
        val words = if (end) listOf("End call", "Hang up", "End", "Decline", "Reject") else listOf("Answer", "Accept", "Pick up")
        findAny(words)?.let { return tapTarget(it, 0, false, if (end) "ended call" else "answered") }
        val nl = NotifListener.instance
        if (nl != null) {
            for (sbn in nl.activeNotifications.orEmpty()) {
                val act = sbn.notification.actions?.firstOrNull { a -> words.any { a.title.toString().equals(it, true) } } ?: continue
                act.actionIntent.send()
                return Out(if (end) "✓ call ended (notification button)" else "✓ call answered (notification button)")
            }
        }
        throw ToolError("No call to $verb (no button on screen or in notifications).")
    }

    // ---------------------------------------------------------------- messages

    suspend fun message(a: JSONObject): Out {
        val appName = a.optString("app").trim().lowercase().ifEmpty { "sms" }
        val to = a.optString("to").trim()
        val text = a.optString("text")
        var send = a.optBoolean("send", true)
        val before = tracker.last
        Agent.touch("messaging ${to.ifEmpty { appName }}")
        val intent: Intent = when (appName) {
            "sms", "messages", "text", "mms" -> {
                if (to.isEmpty()) throw ToolError("sms needs to (a number or contact name)")
                Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(number(to)))).putExtra("sms_body", text)
            }
            "whatsapp", "whatsapp business", "wa" -> {
                val pkg = if (appName == "whatsapp business") "com.whatsapp.w4b" else "com.whatsapp"
                if (to.isEmpty()) {
                    send = false
                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).setPackage(pkg)
                } else {
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?phone=" + number(to).trimStart('+') + "&text=" + Uri.encode(text))).setPackage(pkg)
                }
            }
            "email", "mail", "gmail" -> Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + to))
                .putExtra(Intent.EXTRA_SUBJECT, a.optString("subject")).putExtra(Intent.EXTRA_TEXT, text)
                .apply { if (appName == "gmail") setPackage("com.google.android.gm") }
            "telegram" -> if (to.startsWith("@")) {
                Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/" + to.removePrefix("@"))).setPackage("org.telegram.messenger")
            } else {
                send = false
                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).setPackage("org.telegram.messenger")
            }
            else -> {
                // Any other app: its share screen with the text (Instagram chats, X, Messenger...).
                val ap = Apps.resolve(app, appName) ?: throw ToolError("No app \"$appName\" installed.")
                send = false
                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).setPackage(ap.pkg)
            }
        }
        val (after, _) = startAndSettle(intent, "send messages with $appName")
        if (!send) return Out("✓ opened $appName with the text: pick the chat and send (tap Send)\n" + diffSince(before, after))
        // Apps that ignore prefilled text: type it into the empty message box.
        val boxes = after.elements.filter { it.role == "input" }
        val already = boxes.any { it.value?.contains(text.take(20)) == true }
        if (text.isNotEmpty() && !already) {
            val box = boxes.lastOrNull { it.value == "\"\"" && !it.label.lowercase().let { l -> l == "to" || "recipient" in l || "search" in l || "subject" in l } }
            if (box != null) Type.typeText(JSONObject().put("id", box.id).put("text", text))
        }
        // A cold messaging app can take longer than the launch wait on a slow phone: give its Send button 8 s more.
        val btn = findSend() ?: (if (ToolRouter.waitForAny(listOf("Send"), 8000)) findSend() else null) ?: throw ToolError("Opened $appName but found no Send button.\n" + (tracker.last ?: snap()).format())
        tapTarget(btn, 0, false, "pressed send")
        val end = tracker.last ?: snap()
        return Out("✓ sent via $appName to ${to.ifEmpty { "the open chat" }}: \"${text.take(50)}\"\n" + diffSince(before, end))
    }

    private fun findSend(): Target? {
        val s = snap()
        val e = s.elements.firstOrNull { it.actionable && it.role != "input" && it.label.lowercase().let { l ->
            l == "send" || l.startsWith("send ") || l == "send message" || l == "send sms" || l.endsWith(" send")
        } } ?: s.elements.firstOrNull { it.actionable && it.role != "input" && it.resId?.contains("send", true) == true }
        return e?.let { target(it.id) }
    }
}
