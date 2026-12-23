package io.github.dongyuwei.memos

import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ShareTest {
    @Test
    fun parsesTextSingleUriAndUriList() {
        // 非 SEND action / 空内容都不算分享
        assertNull(sharedContent(Intent(Intent.ACTION_VIEW)))
        assertNull(sharedContent(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "")))
        // 纯文字/链接
        val text = sharedContent(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "https://a.b"))
        assertEquals("https://a.b", text?.text)
        assertEquals(emptyList<Uri>(), text?.uris)
        // 单个图片 uri
        val u1 = Uri.parse("content://media/ext/1")
        val single = sharedContent(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, u1))
        assertEquals("", single?.text)
        assertEquals(listOf(u1), single?.uris)
        // 文字 + 多图（相册多选分享发的是 ArrayList）
        val u2 = Uri.parse("content://media/ext/2")
        val both = sharedContent(
            Intent(Intent.ACTION_SEND)
                .putExtra(Intent.EXTRA_TEXT, "look")
                .putExtra(Intent.EXTRA_STREAM, arrayListOf(u1, u2))
        )
        assertEquals("look", both?.text)
        assertEquals(listOf(u1, u2), both?.uris)
    }
}