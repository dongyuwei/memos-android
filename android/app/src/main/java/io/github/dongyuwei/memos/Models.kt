package io.github.dongyuwei.memos

import kotlinx.serialization.Serializable

/** Fields 0.29.1 returns; unknown server fields are ignored on parse. */
@Serializable
data class Memo(
    val name: String = "",
    val content: String = "",
    val visibility: String = "PRIVATE",
    val createTime: String = "",
    val updateTime: String = "",
    val attachments: List<Attachment> = emptyList(),
) {
    /** "memos/abc" -> "abc". */
    val id: String get() = name.substringAfterLast('/')
}

/** v0.29 起图片/文件在 attachments 里（不在正文 markdown），下载地址见 Images.kt。 */
@Serializable
data class Attachment(
    val name: String = "", // "attachments/xxx"
    val filename: String = "",
    val type: String = "", // MIME，image/* 才渲染
) {
    /** "attachments/xxx" -> "xxx". */
    val id: String get() = name.substringAfterLast('/')
}

@Serializable
data class ListMemosResponse(
    val memos: List<Memo> = emptyList(),
    val nextPageToken: String = "",
)