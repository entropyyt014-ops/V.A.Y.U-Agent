package com.vayu.agent.net

import java.net.URI

/** Finds a relay's address in whatever the user copied: a full URL, a URL with a path, or a bare onrender.com host. */
object RelayAddress {
    private val URL = Regex("""https?://[^\s"'<>]+""", RegexOption.IGNORE_CASE)
    private val HOST = Regex("""\b[a-z0-9][a-z0-9-]*\.onrender\.com\b""", RegexOption.IGNORE_CASE)

    /** scheme://host[:port] of the first address in [text], or null. */
    fun find(text: String?): String? {
        if (text.isNullOrBlank()) return null
        URL.find(text)?.value?.let { raw ->
            val u = runCatching { URI(raw.trimEnd('.', ',', ')', ']')) }.getOrNull()
            val host = u?.host?.lowercase()
            if (!host.isNullOrEmpty()) return "${u.scheme.lowercase()}://$host${if (u.port > 0) ":${u.port}" else ""}"
        }
        return HOST.find(text)?.let { "https://${it.value.lowercase()}" }
    }

    /** A Render service address, the kind the Deploy button creates. */
    fun isRender(url: String) = url.startsWith("https://") && url.endsWith(".onrender.com")
}
