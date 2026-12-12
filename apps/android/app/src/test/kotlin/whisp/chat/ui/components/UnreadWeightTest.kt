package whisp.chat.ui.components

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import whisp.chat.ui.theme.WhispContrast

class UnreadWeightTest {
    @Test
    fun darkSurfacesSpendLessAccent() {
        for (count in 1..3) {
            val light = UnreadWeight.of(count, darkSurface = false, WhispContrast.Standard)
            val dark = UnreadWeight.of(count, darkSurface = true, WhispContrast.Standard)
            assertTrue("dark ring $count is thinner", dark.stroke < light.stroke)
            assertTrue("dark halo $count is at most a third of light's", dark.halo <= light.halo / 3f)
            assertTrue("dark unread $count keeps a ring", dark.stroke >= 2.dp)
        }
    }

    @Test
    fun theHaloGrowsWithTheCount() {
        for (dark in listOf(false, true)) {
            val halos = (1..3).map { UnreadWeight.of(it, dark, WhispContrast.Standard).halo }
            assertEquals(halos.sorted(), halos)
            assertTrue(halos.first() < halos.last())
        }
    }

    @Test
    fun increasedContrastThickensTheRing() {
        for (dark in listOf(false, true)) {
            val standard = UnreadWeight.of(1, dark, WhispContrast.Standard).stroke
            assertEquals(standard + 1.dp, UnreadWeight.of(1, dark, WhispContrast.High).stroke)
        }
    }
}
