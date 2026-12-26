package cn.whitedragon.kit

import org.junit.Assert.*
import org.junit.Test

class StreamingTextTest {
    @Test fun everySplitIncludingWhitespaceCaseAndEmoji() {
        val raw = "  [ mOoD : Proud ]  我是龙🐲。[mood:shy]你好"
        for (split in 0..raw.length) {
            val result = StringBuilder()
            val emotions = mutableListOf<Mood>()
            val stream = MoodStream({ result.append(it) }, { emotions.add(it) })
            stream.feed(raw.take(split))
            stream.feed(raw.drop(split))
            stream.finish()
            stream.finish()
            assertEquals("我是龙🐲。你好", result.toString())
            assertEquals(listOf(Mood.PROUD, Mood.SHY), emotions)
        }
    }

    @Test fun oneCharacterAtATimeAndLegacyFirstTag() {
        val raw = "[mood:HAPPY][mood:shy]  好[1]呀[mood:neutral]"
        val events = mutableListOf<Mood>()
        val text = StringBuilder()
        val parser = MoodStream({ text.append(it) }, { events.add(it) })
        raw.forEach { parser.feed(it.toString()) }
        parser.finish()
        assertEquals(listOf(Mood.HAPPY, Mood.SHY, Mood.NEUTRAL), events)
        assertEquals("好[1]呀", text.toString())
        assertEquals(ParsedReply("好[1]呀", Mood.HAPPY, true), parseReply(raw))
        assertEquals(ParsedReply("", Mood.NEUTRAL, false), parseReply(null))
    }

    @Test fun errorsAndEndOfStreamAreBounded() {
        for (bad in listOf("[mood:other]", "[mood:]", "[mood=bad]", "[mood: an!]", "[mood:" + "x".repeat(500) + "]")) {
            assertEquals("前后", parseReply("前" + bad + "后").cleanText)
        }
        for (tail in listOf("[mo", "[mood:", "[mood:shy")) {
            assertEquals("保留", parseReply("保留" + tail).cleanText)
        }
        assertEquals("正文[普通]和[moon]加[", parseReply("正文[普通]和[moon]加[").cleanText)
        assertEquals("正文", parseReply("[mood:xx\n正文").cleanText)
        assertEquals("恢复", parseReply("[mood:[mood:proud]恢复").cleanText)
        val large = "[mood:" + "x".repeat(80)
        assertEquals("前后", parseReply("前$large!尾]后").cleanText)
        assertEquals("恢复", parseReply("$large\n恢复").cleanText)
        assertEquals(Mood.ANGRY, parseReply("$large[mood:angry]恢复").mood)
    }

    @Test fun bufferPreservesOrderSurrogatesAndFinalFragment() {
        val parts = mutableListOf<String>()
        val buffer = SentenceBuffer(4) { parts.add(it) }
        val raw = "甲。乙！丙？丁；abc🐉呀\n末句"
        raw.forEach { buffer.append(it.toString()) }
        buffer.flush()
        buffer.flush()
        assertEquals(listOf("甲。", "乙！", "丙？", "丁；", "abc", "🐉呀", "末句"), parts)
        assertTrue(parts.all { it.length <= 4 })
    }
}
