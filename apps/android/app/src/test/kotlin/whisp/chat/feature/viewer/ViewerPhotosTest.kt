package whisp.chat.feature.viewer

import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ViewerPhotosTest {
    private val decoded = mutableListOf<String>()

    private fun kotlinx.coroutines.test.TestScope.photos() = ViewerPhotos(this) { path ->
        decoded += path
        ViewerPhoto.Unreadable
    }

    @Test
    fun `a photo still on screen is kept when the queue moves past it`() = runTest {
        // The outgoing photo burns on screen after its plaintext was released: decoding
        // it again would find no file, so dropping it would blank the burn.
        val photos = photos()
        photos.prepare("/d1.jpg")
        photos.hold("/d1.jpg")
        advanceUntilIdle()

        photos.retain(setOf("/d2.jpg"))
        photos["/d1.jpg"]
        advanceUntilIdle()

        assertEquals(listOf("/d1.jpg"), decoded)
    }

    @Test
    fun `a photo is dropped once it leaves the screen and nothing retains it`() = runTest {
        val photos = photos()
        photos.prepare("/d1.jpg")
        photos.hold("/d1.jpg")
        advanceUntilIdle()
        photos.retain(emptySet())

        photos.release("/d1.jpg")
        photos["/d1.jpg"]
        advanceUntilIdle()

        assertEquals(listOf("/d1.jpg", "/d1.jpg"), decoded)
    }

    @Test
    fun `a photo retained for later survives leaving the screen`() = runTest {
        val photos = photos()
        photos.hold("/d1.jpg")
        photos["/d1.jpg"]
        advanceUntilIdle()
        photos.retain(setOf("/d1.jpg"))

        photos.release("/d1.jpg")
        photos["/d1.jpg"]
        advanceUntilIdle()

        assertEquals(listOf("/d1.jpg"), decoded)
    }
}
