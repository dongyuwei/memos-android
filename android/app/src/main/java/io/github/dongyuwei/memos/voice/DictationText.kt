package io.github.dongyuwei.memos.voice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray

/**
 * tinyasr 事件 JSON（tinyasr.h）→ 文本的纯函数，JVM 可单测。
 * 词拼接规则移植自 tinyasr-app 的 VoiceSupport.m：join=true 无缝直连；
 * 中日韩/emoji 等宽字符间、全角标点两侧不加空格；其余 ASCII 词间补一个空格。
 */

/** 一次 push/finish 事件的提取结果：committed（定稿词）与 partial（open+tail 未定稿词）。 */
internal data class EventText(val committed: String, val partial: String)

private val eventJson = Json { ignoreUnknownKeys = true }

internal fun parseEvents(jsonText: String): EventText {
    val arr = runCatching { eventJson.parseToJsonElement(jsonText).jsonArray }.getOrNull()
        ?: return EventText("", "")
    var committed = ""
    var partial = ""
    for (e in arr) {
        val o = e as? JsonObject ?: continue
        when ((o["type"] as? JsonPrimitive)?.content) {
            "commit" -> committed += joinWordObjects(o.wordsField())
            "replace" -> committed = joinWordObjects(o.wordsField()) // tinypar 段落重写（未启用 tinypar 不会出现）
            "partial" -> {
                val open = wordsOf((o["open"] as? JsonArray) ?: JsonArray(emptyList()))
                val tail = wordsOf((o["tail"] as? JsonArray) ?: JsonArray(emptyList()))
                partial = joinWordObjects(open + tail)
            }
        }
    }
    return EventText(committed, partial)
}

private fun JsonObject.wordsField(): List<Pair<String, Boolean>> =
    wordsOf((this["words"] as? JsonArray) ?: JsonArray(emptyList()))

/** word 对象数组 → (text, join) 对。 */
private fun wordsOf(arr: JsonArray): List<Pair<String, Boolean>> =
    arr.mapNotNull { w ->
        val wo = w as? JsonObject ?: return@mapNotNull null
        val text = (wo["text"] as? JsonPrimitive)?.content ?: return@mapNotNull null
        text to ((wo["join"] as? JsonPrimitive)?.booleanOrNull ?: false)
    }

internal fun joinWordObjects(words: List<Pair<String, Boolean>>): String {
    var acc = ""
    for ((text, join) in words) {
        if (text.isEmpty() || text == "\n" || text == "\n\n") continue // 换行由段落模型（未启用）负责
        acc = concatPiece(acc, text, join)
    }
    return acc
}

private fun concatPiece(acc: String, piece: String, join: Boolean): String {
    if (acc.isEmpty() || join) return acc + piece
    if (needsSpace(acc.codePointBefore(acc.length), piece.codePointAt(0))) return "$acc $piece"
    return acc + piece
}

private fun isWideScript(c: Int) = c in 0x2e80..0x9fff || c in 0xf900..0xfaff || c in 0xac00..0xd7a3 ||
    c in 0x20000..0x3134f || c in 0x2f800..0x2fa1f || c in 0x1f300..0x1faff

private fun isFullwidthPunct(c: Int) = c in 0x3000..0x303f || c in 0xff00..0xff65

// 标点贴字：前引号/开括号后不加空格，句读、闭括号等前不加空格（同 tinyasr-app）
private val noSpaceBefore = ".!,?;:%)]}'\"、。，！？；：）】》」』”’…"
private val noSpaceAfter = "([{'\"〈《「『（【｛“‘"

private fun needsSpace(tail: Int, head: Int): Boolean {
    if (tail == ' '.code || head == ' '.code || tail == '\n'.code || head == '\n'.code) return false
    if (noSpaceBefore.indexOf(head.toChar()) >= 0 || noSpaceAfter.indexOf(tail.toChar()) >= 0) return false
    if (isFullwidthPunct(tail) || isFullwidthPunct(head)) return false
    if (isWideScript(tail) && isWideScript(head)) return false
    return true
}

/** 模型语言码 → 目标语言：zh 优先 zh-Hans；en 精确匹配；都不中再前缀匹配，最后兜底第一个。 */
internal fun resolveLangCode(langs: List<String>, want: String): String = when (want) {
    "zh" -> langs.firstOrNull { it.equals("zh-Hans", true) }
        ?: langs.firstOrNull { it.startsWith("zh", true) }
        ?: langs.firstOrNull().orEmpty()
    else -> langs.firstOrNull { it.equals(want, true) }
        ?: langs.firstOrNull { it.startsWith(want, true) }
        ?: langs.firstOrNull().orEmpty()
}

/** 在 text 的选区处插入 insert（有选区则替换），返回新文本与光标位。UI 层包 TextFieldValue。 */
internal fun insertInto(text: String, selStart: Int, selEnd: Int, insert: String): Pair<String, Int> {
    val s = selStart.coerceIn(0, text.length)
    val e = selEnd.coerceIn(s, text.length)
    val newText = text.substring(0, s) + insert + text.substring(e)
    return newText to (s + insert.length)
}

/** 两个已拼好的文本段之间的连接（空格规则同词拼接），供 HUD 双色文本用。 */
internal fun joinPieces(a: String, b: String): String {
    if (a.isEmpty() || b.isEmpty()) return a + b
    return concatPiece(a, b, false).substring(a.length) // 前缀 a 原样，取新增的连接部分（空格或空）
}
