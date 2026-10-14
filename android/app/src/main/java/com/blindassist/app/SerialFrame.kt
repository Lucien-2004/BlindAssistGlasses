package com.blindassist.app

/** Parses a single diagnostic frame produced by the checked-in ESP32 sketch. */
data class SerialFrame(val width: Int, val height: Int, val bytes: Int,
                       val header: String, val end: String) {
    val hasJpegMarkers: Boolean get() = header == "FF D8" && end == "FF D9"

    companion object {
        fun parse(text: String): SerialFrame {
            // Read only the latest frame, so an incomplete capture cannot borrow older fields.
            val frame = text.substringAfterLast("-------- New Frame --------", text)
            fun field(pattern: String): MatchResult = Regex(pattern, RegexOption.IGNORE_CASE)
                .find(frame) ?: throw IllegalArgumentException("缺少完整的 ESP32 影像診斷欄位")
            val resolution = field("Resolution\\s*:\\s*(\\d+)\\s*x\\s*(\\d+)")
            val size = field("JPEG size\\s*:\\s*(\\d+)\\s+bytes")
            fun marker(name: String): String {
                val m = field("JPEG $name\\s*:\\s*([0-9a-f]{2})\\s+([0-9a-f]{2})(?![0-9a-f])")
                return "${m.groupValues[1]} ${m.groupValues[2]}".uppercase()
            }
            val result = SerialFrame(resolution.groupValues[1].toInt(),
                resolution.groupValues[2].toInt(), size.groupValues[1].toInt(),
                marker("header"), marker("end"))
            require(result.width > 0 && result.height > 0 && result.bytes >= 4) {
                "解析度或 JPEG 大小不合理"
            }
            return result
        }
    }
}
