package io.github.dongyuwei.memos

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 渲染正文的 TextView 吃 int 颜色：算错通道字会整片隐形（真踩过一次）。 */
@RunWith(RobolectricTestRunner::class)
class ThemeTest {
    @Test
    fun argbIntKeepsEveryChannel() {
        assertEquals(0xFF000000.toInt(), Color.Black.argbInt())
        assertEquals(0xFFFFFFFF.toInt(), Color.White.argbInt())
        assertEquals(0xFFFF0000.toInt(), Color.Red.argbInt())
    }
}
