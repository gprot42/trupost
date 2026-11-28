package io.github.gprot42.trupost.providers.gmail

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.http.DELETE
import retrofit2.http.HTTP
import retrofit2.http.POST

/**
 * The app must never be able to remove mail from Gmail for good. The furthest it goes is Trash, which Gmail keeps
 * for 30 days. These checks fail if someone adds a call or a permission that could delete a message permanently.
 */
class NoPermanentDeleteTest {
    private val methods = GmailApi::class.java.declaredMethods

    @Test
    fun `the only thing the app can delete is a draft`() {
        val deletes = methods.mapNotNull { it.getAnnotation(DELETE::class.java)?.value } +
            methods.mapNotNull { it.getAnnotation(HTTP::class.java)?.takeIf { h -> h.method == "DELETE" }?.path }
        assertEquals(listOf("gmail/v1/users/me/drafts/{id}"), deletes)
    }

    @Test
    fun `no bulk delete or empty-trash call exists`() {
        val posts = methods.mapNotNull { it.getAnnotation(POST::class.java)?.value }
        assertFalse(posts.any { it.contains("batchDelete", ignoreCase = true) })
        assertTrue(posts.none { it.endsWith("/delete") })
    }

    /** Reads the sources, because the permission objects are Android classes that don't exist in a plain unit test. */
    @Test
    fun `the app never asks for the permission that allows permanent deletion`() {
        val sources = File("src/main").walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue("no sources found; is the working directory the module?", sources.isNotEmpty())
        val scope = Regex("\"(https://[^\"]*google[^\"]*/auth/[^\"]+|https://mail\\.google\\.com/?)\"")
        val asked = sources.flatMap { scope.findAll(it.readText()).map { m -> m.groupValues[1] } }
        assertEquals(
            setOf("https://www.googleapis.com/auth/gmail.modify", "https://www.googleapis.com/auth/gmail.settings.basic"),
            asked.toSet(),
        )
    }
}
