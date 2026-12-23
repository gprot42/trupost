package io.github.gprot42.trupost.core.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SealedDraftTest {
    @Test
    fun `text and formatting come back as they went in`() {
        assertEquals(SealedDraft.Content("Hi\nthere", "<b>Hi</b>"), SealedDraft.split(SealedDraft.join("Hi\nthere", "<b>Hi</b>")))
        assertEquals(SealedDraft.Content("Hi", null), SealedDraft.split(SealedDraft.join("Hi", null)))
    }

    @Test
    fun `a draft from an older version keeps the formatting stored beside it`() =
        assertEquals(SealedDraft.Content("Hi", "<i>Hi</i>"), SealedDraft.split("Hi", storedHtml = "<i>Hi</i>"))
}
