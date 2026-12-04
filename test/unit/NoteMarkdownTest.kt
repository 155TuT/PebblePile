package com.pebblepile.android

import androidx.compose.ui.text.LinkAnnotation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteMarkdownTest {
    @Test fun formatsNotesAndPreservesLiteralCodeAndLineBreaks() {
        val markdown = "# 交接\n\n3. **归还**书\n4. 带钥匙\n\n> 换乘\n下一站\n\n```text\n**原样**\n```"
        val rendered = noteMarkdown(markdown)
        assertEquals("交接\n\n3. 归还书\n4. 带钥匙\n\n│ 换乘\n下一站\n\n**原样**", rendered.text)
        assertTrue(rendered.spanStyles.size >= 3)
    }

    @Test fun onlyExplicitWebLinksAreInteractive() {
        val markdown = "[项目](https://example.org/notes) [本机](file:///private/a) ![照片](https://example.org/photo.png)\n\n<script>alert(1)</script>"
        val rendered = noteMarkdown(markdown)
        assertEquals("项目 本机 照片\n\n<script>alert(1)</script>", rendered.text)
        val links = rendered.getLinkAnnotations(0, rendered.length)
        assertEquals(listOf("https://example.org/notes"), links.map { (it.item as LinkAnnotation.Url).url })
    }

    @Test fun deepNestingFallsBackToTheCompleteSource() {
        val markdown = "> ".repeat(100) + "原话"
        assertEquals(markdown, noteMarkdown(markdown).text)
    }
}
