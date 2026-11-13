package com.blindassist.app.speech

sealed interface Command {
    /** @param nearest the user asked for the closest one ("附近的便利商店"). */
    data class Navigate(val destination: String, val nearest: Boolean) : Command
    data object StopNavigation : Command
    data object DescribeScene : Command
    data object Repeat : Command
    data object Help : Command
    data class Unknown(val text: String) : Command
}

/** Maps a recognised Mandarin (or simple English navigation) sentence to a command. */
object CommandParser {
    private val STOP = listOf("停止導航", "取消導航", "結束導航", "不用導航", "停止导航", "取消导航")
    private val DESCRIBE = listOf("前面有什麼", "前方有什麼", "看到什麼", "周圍有什麼", "前面有什么", "前方有什么", "描述")
    private val REPEAT = listOf("再說一次", "重複", "剛剛說什麼", "再说一次")
    private val HELP = listOf("怎麼用", "說明", "幫助", "可以做什麼", "怎么用")

    // Longest phrases first so "帶我去" wins over "去".
    private val NAV_PREFIXES = listOf(
        "幫我導航到", "幫我導航去", "導航到", "導航去", "帶我去", "帶我到", "我要去", "我想去",
        "前往", "导航到", "带我去", "回到", "回去", "去", "到",
    )
    // English navigation, matched on the original text with its spaces.
    private val EN_NAVIGATE = Regex(
        "^(?:please\\s+)?(?:navigate to|take me to|bring me to|guide me to|i want to go to|i'd like to go to|" +
            "show me the way to|directions to|go to)\\s+(.+)$",
        RegexOption.IGNORE_CASE,
    )
    private val EN_HOME = Regex("^(?:please\\s+)?(?:take me|bring me|go|guide me)\\s+home\\b.*$", RegexOption.IGNORE_CASE)
    private val EN_NEAREST = Regex("^(?:the\\s+|a\\s+)?(?:nearest|closest|nearby)\\s+", RegexOption.IGNORE_CASE)
    private val EN_THE = Regex("^the\\s+", RegexOption.IGNORE_CASE)
    private val EN_TRIM = Regex("^[\\s,.!?]+|(?:[\\s,.!?]+|\\s+please)+$", RegexOption.IGNORE_CASE)
    private val GO_HOME_LEADS = setOf("", "我要", "我想", "帶我", "带我", "送我", "我要先", "我想要")
    private val NEAREST_WORDS = listOf("附近的", "最近的", "附近", "最近")
    private val TRIM = Regex("^[\\s，。,.!！?？請请]+|[\\s，。,.!！?？吧好了嗎吗]+$")

    fun parse(raw: String): Command {
        parseEnglishNavigation(raw.trim())?.let { return it }
        val text = raw.replace(" ", "").trim()
        if (text.isEmpty()) return Command.Unknown(raw)
        if (STOP.any { it in text }) return Command.StopNavigation
        if (DESCRIBE.any { it in text }) return Command.DescribeScene
        if (REPEAT.any { it in text }) return Command.Repeat
        if (HELP.any { it in text }) return Command.Help
        // 「回家」「帶我回家」「我想回家」: the saved place the family calls 家.
        text.replace(TRIM, "").let { t ->
            if (t.endsWith("回家") && t.removeSuffix("回家") in GO_HOME_LEADS) return Command.Navigate("家", nearest = false)
        }

        for (prefix in NAV_PREFIXES) {
            val idx = text.indexOf(prefix)
            // Bare "去"/"到" only count at the start of the sentence, to avoid matching inside place names.
            if (idx < 0 || (prefix.length == 1 && idx > 1)) continue
            var dest = text.substring(idx + prefix.length).replace(TRIM, "")
            val nearest = NEAREST_WORDS.any { dest.startsWith(it) }
            NEAREST_WORDS.firstOrNull { dest.startsWith(it) }?.let { dest = dest.removePrefix(it) }
            dest = dest.replace(TRIM, "")
            if (dest.isNotEmpty()) return Command.Navigate(dest, nearest)
        }
        return Command.Unknown(raw)
    }

    /**
     * The answer to 「你想去哪裡？」 when it is not a command: the place itself (「便利商店」).
     * A leading 「在」 is dropped, as the recogniser often hears 「去」 that way. Null when nothing
     * is left or it is too long to be a place name.
     */
    fun bareDestination(raw: String): String? {
        var t = raw.replace(" ", "").replace(TRIM, "")
        if (t.length > 1 && t.startsWith("在")) t = t.removePrefix("在")
        NEAREST_WORDS.firstOrNull { t.startsWith(it) }?.let { t = t.removePrefix(it) }
        t = t.replace(TRIM, "")
        // Chinese only: an English sentence that is not a command ("what is this") is not a place.
        val hasHan = t.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }
        return t.takeIf { hasHan && it.length <= 20 }
    }

    /** "take me to the library", "navigate to the nearest pharmacy", "go home". */
    private fun parseEnglishNavigation(text: String): Command? {
        if (EN_HOME.matches(text)) return Command.Navigate("home", nearest = false)
        val m = EN_NAVIGATE.matchEntire(text) ?: return null
        var dest = m.groupValues[1].replace(EN_TRIM, "")
        val nearest = EN_NEAREST.containsMatchIn(dest)
        // "the library" → "library", so it can match a saved place called Library.
        dest = dest.replace(EN_NEAREST, "").replace(EN_TRIM, "").replace(EN_THE, "")
        return if (dest.isEmpty()) null else Command.Navigate(dest, nearest)
    }
}
