package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.data.AttachmentPreviews.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AttachmentPreviewsTest {
    @Test
    fun `photos and PDFs can be previewed, other files can't`() {
        assertEquals(Kind.IMAGE, AttachmentPreviews.kindOf("image/jpeg", "a.jpg"))
        assertEquals(Kind.IMAGE, AttachmentPreviews.kindOf("IMAGE/PNG; name=a.png", "a.png"))
        assertEquals(Kind.PDF, AttachmentPreviews.kindOf("application/pdf", "invoice"))
        assertEquals(Kind.PDF, AttachmentPreviews.kindOf("application/octet-stream", "Invoice.PDF"))
        assertEquals(Kind.IMAGE, AttachmentPreviews.kindOf("application/octet-stream", "photo.HEIC"))
        assertNull(AttachmentPreviews.kindOf("image/svg+xml", "logo.svg"))
        assertNull(AttachmentPreviews.kindOf("application/zip", "photos.zip"))
        // A name alone doesn't make a file an image when the sender said it is something else.
        assertNull(AttachmentPreviews.kindOf("application/x-msdownload", "photo.jpg"))
    }

    @Test
    fun `large photos are decoded at a fraction of their size`() {
        assertEquals(1, AttachmentPreviews.sampleSize(400, 300))
        assertEquals(1, AttachmentPreviews.sampleSize(900, 600))
        assertEquals(2, AttachmentPreviews.sampleSize(1000, 600))
        assertEquals(8, AttachmentPreviews.sampleSize(4032, 3024))
    }
}
