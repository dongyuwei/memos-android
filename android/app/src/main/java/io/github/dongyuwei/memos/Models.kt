package io.github.dongyuwei.memos

import kotlinx.serialization.Serializable

/** Fields the server returns; unknown fields are ignored on parse. */
@Serializable
data class Memo(
    val name: String = "",
    val content: String = "",
    val visibility: String = "PRIVATE",
    val createTime: String = "",
    val updateTime: String = "",
    val attachments: List<Attachment> = emptyList(),
    /** Since 26.10 a comment is a memo with a parent; empty for a top-level memo. */
    val parent: String = "",
    val commentCount: Int = 0,
) {
    /** "memos/abc" -> "abc". */
    val id: String get() = name.substringAfterLast('/')

    val isComment: Boolean get() = parent.isNotEmpty()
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