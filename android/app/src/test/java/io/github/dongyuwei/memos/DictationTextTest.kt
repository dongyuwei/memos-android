package io.github.dongyuwei.memos.voice

import org.junit.Assert.assertEquals
import org.junit.Test

/** 事件 JSON → 文本的纯函数：拼接空格规则移植自 tinyasr-app（VoiceSupport.m）。 */
class DictationTextTest {
    @Test
    fun commitAndPartialEvents() {
        val json = """[
            {"type":"commit","words":[{"text":"你好，","start":0.1,"end":0.4},{"text":"世界","start":0.5,"end":0.8}]},
            {"type":"partial","open":[{"text":"今天"}],"tail":[{"text":"天气"}]}
        ]"""
        val t = parseEvents(json)
        assertEquals("你好，世界", t.committed) // 中文宽字符间不加空格
        assertEquals("今天天气", t.partial)
    }

    @Test
    fun englishWordsGetSpaces() {
        // ASCII 词间补空格；句读 ! 贴前词（同 tinyasr-app 规则）
        val json = """[{"type":"commit","words":[{"text":"Hello"},{"text":"world"},{"text":"!"}]}]"""
        assertEquals("Hello world!", parseEvents(json).committed)
    }

    @Test
    fun punctuationHugsNeighbors() {
        // 句读前不加空格；开括号后、闭括号前也不加
        assertEquals("He said.", joinWordObjects(listOf("He" to false, "said" to false, "." to false)))
        assertEquals("(hi)", joinWordObjects(listOf("(" to false, "hi" to false, ")" to false)))
        assertEquals("你好。", joinWordObjects(listOf("你好" to false, "。" to false)))
    }

    @Test
    fun joinFlagConcatenatesDirectly() {
        assertEquals("webcam", joinWordObjects(listOf("web" to false, "cam" to true)))
    }

    @Test
    fun mixedChineseEnglish() {
        assertEquals("用 Kotlin 写的", joinWordObjects(listOf("用" to false, "Kotlin" to false, "写的" to false)))
    }

    @Test
    fun malformedJsonIsSilent() {
        assertEquals("", parseEvents("not json").committed)
        assertEquals("", parseEvents("").partial)
    }

    @Test
    fun finishCommitAfterLoopCommits() {
        // 收尾时最后一截未定稿的话由 finish 的 commit 事件吐出
        val json = """[{"type":"commit","words":[{"text":"结束"}]}]"""
        assertEquals("结束", parseEvents(json).committed)
    }

    @Test
    fun resolveLangCodePrefersHansAndExact() {
        assertEquals("zh-Hans", resolveLangCode(listOf("zh-Hant", "zh-Hans"), "zh"))
        assertEquals("zh-Hant", resolveLangCode(listOf("zh-Hant"), "zh"))
        assertEquals("en", resolveLangCode(listOf("en", "es", "it", "pt"), "en"))
        assertEquals("es", resolveLangCode(listOf("en", "es"), "es"))
        assertEquals("zh-Hans", resolveLangCode(listOf("zh-Hans"), "zz")) // 模型没有该语言：兜底第一个
        assertEquals("", resolveLangCode(emptyList(), "zh"))
    }

    @Test
    fun insertIntoReplacesSelection() {
        assertEquals("abXdef" to 3, insertInto("abcdef", 2, 3, "X"))
        // 选区塌缩成光标 = 纯插入：插在 b|c 之间
        assertEquals("abXYcdef" to 4, insertInto("abcdef", 2, 2, "XY"))
        assertEquals("XY" to 2, insertInto("ab", 0, 2, "XY")) // 全选后插入 = 整段替换
        // 光标越界钳制（Compose 传来的 selection 理论上合法，防御一下）
        assertEquals("abXY" to 4, insertInto("ab", 5, 9, "XY"))
    }
}
