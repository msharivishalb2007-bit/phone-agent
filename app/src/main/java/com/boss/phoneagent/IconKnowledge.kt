package com.boss.phoneagent

/**
 * Icon knowledge for common apps.
 *
 * Many options have no text - only an icon (Instagram Reels is a
 * play/clapper icon in the bottom nav, heart = like, magnifier =
 * search, gear = settings...). The agent knows:
 *  - contentDescription synonyms for each icon, and
 *  - where it normally sits (bottom-nav position, right-side action
 *    rail, top-right corner, bottom-centre shutter),
 * so it can find the right element even when no text is present.
 * Works for any app: app-specific entries first, generic icons after.
 */
object IconKnowledge {
    enum class Region { BOTTOM_NAV, RIGHT_RAIL, TOP_RIGHT, TOP_LEFT, BOTTOM_CENTER, BOTTOM_RIGHT_FAB, ANY }

    data class IconTarget(
        val appContains: String,          // "" = any app
        val names: List<String>,          // what the user may call it
        val descSynonyms: List<String>,   // contentDescription variants
        val region: Region = Region.ANY,
        val navIndex: Int = -1,           // 0-based bottom-nav position
        val navTotal: Int = 5
    )

    private val targets = listOf(
        // ---- Instagram ----
        IconTarget("instagram", listOf("reels", "reel", "ரீல்ஸ்"),
            listOf("reels", "clips", "reel"), Region.BOTTOM_NAV, 2),
        IconTarget("instagram", listOf("home", "feed"),
            listOf("home", "feed"), Region.BOTTOM_NAV, 0),
        IconTarget("instagram", listOf("search", "explore"),
            listOf("search and explore", "search", "explore"), Region.BOTTOM_NAV, 1),
        IconTarget("instagram", listOf("profile", "my profile"),
            listOf("profile", "account"), Region.BOTTOM_NAV, 4),
        IconTarget("instagram", listOf("create", "new post", "post"),
            listOf("create", "new post", "create new"), Region.BOTTOM_NAV, 3),
        IconTarget("instagram", listOf("messages", "direct", "dm", "inbox"),
            listOf("direct", "messages", "messenger", "inbox"), Region.TOP_RIGHT),
        IconTarget("instagram", listOf("like", "heart"),
            listOf("like", "unlike"), Region.RIGHT_RAIL),
        IconTarget("instagram", listOf("comment", "comments"),
            listOf("comment", "comments"), Region.RIGHT_RAIL),
        IconTarget("instagram", listOf("share", "send"),
            listOf("share", "send", "share reel"), Region.RIGHT_RAIL),
        IconTarget("instagram", listOf("save", "bookmark"),
            listOf("save", "saved", "bookmark"), Region.RIGHT_RAIL),
        // ---- WhatsApp ----
        IconTarget("whatsapp", listOf("chats", "chat", "messages"),
            listOf("chats", "chat"), Region.BOTTOM_NAV, 0, 4),
        IconTarget("whatsapp", listOf("updates", "status"),
            listOf("updates", "status"), Region.BOTTOM_NAV, 1, 4),
        IconTarget("whatsapp", listOf("communities", "community"),
            listOf("communities"), Region.BOTTOM_NAV, 2, 4),
        IconTarget("whatsapp", listOf("calls", "call"),
            listOf("calls", "call"), Region.BOTTOM_NAV, 3, 4),
        IconTarget("whatsapp", listOf("new chat", "compose"),
            listOf("new chat", "compose", "message"), Region.BOTTOM_RIGHT_FAB),
        IconTarget("whatsapp", listOf("send"),
            listOf("send"), Region.BOTTOM_RIGHT_FAB),
        IconTarget("whatsapp", listOf("voice message", "mic", "record voice"),
            listOf("voice message", "record", "microphone"), Region.BOTTOM_RIGHT_FAB),
        IconTarget("whatsapp", listOf("attach", "attachment", "paperclip"),
            listOf("attach", "attachment"), Region.ANY),
        IconTarget("whatsapp", listOf("camera"),
            listOf("camera"), Region.TOP_RIGHT),
        // ---- YouTube ----
        IconTarget("youtube", listOf("home"),
            listOf("home"), Region.BOTTOM_NAV, 0),
        IconTarget("youtube", listOf("shorts", "short"),
            listOf("shorts"), Region.BOTTOM_NAV, 1),
        IconTarget("youtube", listOf("create", "upload"),
            listOf("create", "upload"), Region.BOTTOM_NAV, 2),
        IconTarget("youtube", listOf("subscriptions", "subscribed"),
            listOf("subscriptions"), Region.BOTTOM_NAV, 3),
        IconTarget("youtube", listOf("you", "profile", "library"),
            listOf("you", "profile", "library", "account"), Region.BOTTOM_NAV, 4),
        IconTarget("youtube", listOf("subscribe"),
            listOf("subscribe", "subscribed"), Region.ANY),
        IconTarget("youtube", listOf("like", "thumbs up"),
            listOf("like", "like this video"), Region.ANY),
        IconTarget("youtube", listOf("dislike", "thumbs down"),
            listOf("dislike"), Region.ANY),
        IconTarget("youtube", listOf("search"),
            listOf("search"), Region.TOP_RIGHT),
        // ---- Camera ----
        IconTarget("camera", listOf("video", "video mode"),
            listOf("video", "record video"), Region.BOTTOM_NAV, -1),
        IconTarget("camera", listOf("photo", "photo mode", "picture"),
            listOf("photo", "take photo", "picture"), Region.BOTTOM_NAV, -1),
        IconTarget("camera", listOf("portrait"),
            listOf("portrait"), Region.BOTTOM_NAV, -1),
        IconTarget("camera", listOf("shutter", "record", "capture", "click"),
            listOf("shutter", "record", "capture", "take photo",
                   "start recording", "stop recording"), Region.BOTTOM_CENTER),
        IconTarget("camera", listOf("flip camera", "switch camera", "front camera", "selfie"),
            listOf("switch camera", "flip", "front camera", "rear camera"), Region.ANY),
        IconTarget("camera", listOf("flash"),
            listOf("flash"), Region.TOP_RIGHT),
        IconTarget("camera", listOf("gallery", "photos"),
            listOf("gallery", "photo gallery", "thumbnail"), Region.ANY),
        // ---- Generic icons, any app ----
        IconTarget("", listOf("back"),
            listOf("back", "navigate up", "go back"), Region.TOP_LEFT),
        IconTarget("", listOf("close", "cross", "x"),
            listOf("close", "dismiss", "cancel"), Region.TOP_RIGHT),
        IconTarget("", listOf("menu", "hamburger", "drawer"),
            listOf("menu", "navigation drawer", "open drawer", "more options"), Region.TOP_LEFT),
        IconTarget("", listOf("more options", "three dots", "options"),
            listOf("more options", "more", "options"), Region.TOP_RIGHT),
        IconTarget("", listOf("settings", "gear"),
            listOf("settings"), Region.ANY),
        IconTarget("", listOf("search", "magnifier"),
            listOf("search"), Region.TOP_RIGHT),
        IconTarget("", listOf("notifications", "bell", "notification"),
            listOf("notifications", "notification", "alerts"), Region.TOP_RIGHT),
        IconTarget("", listOf("profile", "account", "avatar"),
            listOf("profile", "account", "my account"), Region.ANY),
        IconTarget("", listOf("home"),
            listOf("home"), Region.BOTTOM_NAV, 0),
        IconTarget("", listOf("like", "heart"),
            listOf("like", "unlike", "favorite", "favourite"), Region.ANY),
        IconTarget("", listOf("comment", "comments"),
            listOf("comment", "comments"), Region.ANY),
        IconTarget("", listOf("share"),
            listOf("share"), Region.ANY),
        IconTarget("", listOf("save", "bookmark"),
            listOf("save", "bookmark", "saved"), Region.ANY),
        IconTarget("", listOf("play"),
            listOf("play"), Region.BOTTOM_CENTER),
        IconTarget("", listOf("pause"),
            listOf("pause"), Region.BOTTOM_CENTER),
        IconTarget("", listOf("download"),
            listOf("download"), Region.ANY),
        IconTarget("", listOf("send"),
            listOf("send"), Region.BOTTOM_RIGHT_FAB),
        IconTarget("", listOf("add", "plus", "create", "new"),
            listOf("add", "create", "new", "plus"), Region.BOTTOM_RIGHT_FAB),
        IconTarget("", listOf("edit", "pencil"),
            listOf("edit"), Region.ANY),
        IconTarget("", listOf("delete", "trash", "remove"),
            listOf("delete", "remove", "trash"), Region.ANY),
        IconTarget("", listOf("call", "phone"),
            listOf("call", "phone call", "voice call"), Region.ANY),
        IconTarget("", listOf("video call"),
            listOf("video call"), Region.ANY)
    )

    private fun norm(x: String) =
        x.lowercase().replace(Regex("[^\\p{L}\\p{N} ]+"), " ")
            .replace(Regex(" +"), " ").trim()

    private fun cleanQuery(q: String): String {
        var s = " ${norm(q)} "
        listOf("tab", "icon", "option", "button", "go to", "open", "tap",
               "click", "select", "the", "please", "mode")
            .forEach { s = s.replace(" $it ", " ") }
        return s.trim()
    }

    fun isIconQuery(query: String, pkg: String): Boolean {
        val q = cleanQuery(query)
        if (q.isBlank()) return false
        return targets.any { t ->
            (t.appContains.isBlank() || pkg.contains(t.appContains)) &&
            t.names.any { n -> norm(n) == q || q.contains(norm(n)) }
        }
    }

    /**
     * Resolve an icon target on the current screen.
     * 1) contentDescription/text synonym match (strongest)
     * 2) position heuristic: bottom-nav index, right rail, corners,
     *    bottom-centre - only for clickable elements in that region.
     */
    fun resolve(query: String, pkg: String,
                elements: List<AgentAccessibilityService.Element>,
                screenW: Int, screenH: Int): AgentAccessibilityService.Element? {
        val q = cleanQuery(query)
        if (q.isBlank() || elements.isEmpty()) return null
        val matching = targets.filter { t ->
            (t.appContains.isBlank() || pkg.contains(t.appContains)) &&
            t.names.any { n -> norm(n) == q || q == norm(n) ||
                (norm(n).length > 2 && q.contains(norm(n))) }
        }.sortedByDescending { it.appContains.length } // app-specific first
        if (matching.isEmpty()) return null

        val clickables = elements.filter {
            it.clickable || it.label.isNotBlank()
        }
        for (t in matching) {
            // 1) synonym match on desc/text
            val byDesc = clickables.map { el ->
                val sc = t.descSynonyms.maxOfOrNull { syn ->
                    maxOf(score(el.desc, syn), score(el.text, syn))
                } ?: 0
                el to sc
            }.filter { it.second >= 55 }.maxByOrNull { it.second }?.first
            if (byDesc != null) return byDesc

            // 2) position heuristic
            val positioned = when (t.region) {
                Region.BOTTOM_NAV -> {
                    val nav = elements.filter { el ->
                        el.bounds.centerY() > screenH * 0.88 &&
                        el.bounds.width() in 30..(screenW / 2) &&
                        (el.clickable || el.label.isNotBlank())
                    }.sortedBy { it.bounds.centerX() }
                    // Dedupe overlapping (icon + label of same tab).
                    val tabs = mutableListOf<AgentAccessibilityService.Element>()
                    for (el in nav) {
                        if (tabs.none { kotlin.math.abs(it.bounds.centerX() -
                                el.bounds.centerX()) < screenW / 10 }) tabs += el
                    }
                    when {
                        t.navIndex in tabs.indices && tabs.size >= t.navTotal - 1 ->
                            tabs[t.navIndex]
                        t.navIndex == 2 && tabs.size >= 3 -> tabs[tabs.size / 2]
                        else -> null
                    }
                }
                Region.RIGHT_RAIL -> elements.filter {
                    it.clickable && it.bounds.centerX() > screenW * 0.82 &&
                    it.bounds.centerY() > screenH * 0.35
                }.minByOrNull { it.bounds.centerY() }
                Region.TOP_RIGHT -> elements.filter {
                    it.clickable && it.bounds.centerX() > screenW * 0.75 &&
                    it.bounds.centerY() < screenH * 0.15
                }.maxByOrNull { it.bounds.centerX() }
                Region.TOP_LEFT -> elements.filter {
                    it.clickable && it.bounds.centerX() < screenW * 0.25 &&
                    it.bounds.centerY() < screenH * 0.15
                }.minByOrNull { it.bounds.centerX() }
                Region.BOTTOM_CENTER -> elements.filter {
                    it.clickable && it.bounds.centerY() > screenH * 0.72 &&
                    kotlin.math.abs(it.bounds.centerX() - screenW / 2) < screenW / 6
                }.maxByOrNull { it.bounds.width() * it.bounds.height() }
                Region.BOTTOM_RIGHT_FAB -> elements.filter {
                    it.clickable && it.bounds.centerX() > screenW * 0.7 &&
                    it.bounds.centerY() > screenH * 0.65
                }.maxByOrNull { it.bounds.centerY() }
                Region.ANY -> null
            }
            if (positioned != null) return positioned
        }
        return null
    }

    private fun score(label: String, synonym: String): Int {
        val l = norm(label); val s = norm(synonym)
        if (l.isBlank() || s.isBlank()) return 0
        return when {
            l == s -> 100
            l.startsWith(s) -> 75
            l.contains(s) -> 65
            s.contains(l) && l.length > 2 -> 50
            else -> 0
        }
    }
}
