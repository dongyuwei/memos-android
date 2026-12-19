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
) {
    /** "memos/abc" -> "abc". */
    val id: String get() = name.substringAfterLast('/')
}

@Serializable
data class ListMemosResponse(
    val memos: List<Memo> = emptyList(),
    val nextPageToken: String = "",
)