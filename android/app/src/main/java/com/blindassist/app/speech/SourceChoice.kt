package com.blindassist.app.speech

/** The spoken answer to 「要用眼鏡還是手機鏡頭？」: true = glasses, false = phone camera, null = not understood. */
object SourceChoice {
    private val glasses = listOf("眼鏡", "眼睛", "wifi", "wi-fi", "glasses", "glass")
    private val phone = listOf("手機", "鏡頭", "相機", "phone", "camera")

    fun parse(text: String): Boolean? {
        val t = text.lowercase().replace(" ", "")
        val g = glasses.any { t.contains(it) }
        val p = phone.any { t.contains(it) }
        return when {
            g && !p -> true
            p && !g -> false
            // 「眼鏡的鏡頭」 mentions both: the glasses win when 眼鏡 is said.
            g && p -> t.contains("眼鏡") || t.contains("glasses")
            else -> null
        }
    }
}
