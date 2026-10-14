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

/** Maps a recognised Mandarin sentence to a command. */
object CommandParser {
    private val STOP = listOf("停止導航", "取消導航", "結束導航", "不用導航", "停止导航", "取消导航")
    private val DESCRIBE = listOf("前面有什麼", "前方有什麼", "看到什麼", "周圍有什麼", "前面有什么", "前方有什么", "描述")
    private val REPEAT = listOf("再說一次", "重複", "剛剛說什麼", "再说一次")
    private val HELP = listOf("怎麼用", "說明", "幫助", "可以做什麼", "怎么用")

    // Longest phrases first so "帶我去" wins over "去".
    private val NAV_PREFIXES = listOf(
        "幫我導航到", "幫我導航去", "導航到", "導航去", "帶我去", "帶我到", "我要去", "我想去",
        "前往", "导航到", "带我去", "去", "到",
    )
    private val NEAREST_WORDS = listOf("附近的", "最近的", "附近", "最近")
    private val TRIM = Regex("^[\\s，。,.!！?？請请]+|[\\s，。,.!！?？吧好了嗎吗]+$")

    fun parse(raw: String): Command {
        val text = raw.replace(" ", "").trim()
        if (text.isEmpty()) return Command.Unknown(raw)
        if (STOP.any { it in text }) return Command.StopNavigation
        if (DESCRIBE.any { it in text }) return Command.DescribeScene
        if (REPEAT.any { it in text }) return Command.Repeat
        if (HELP.any { it in text }) return Command.Help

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
}
