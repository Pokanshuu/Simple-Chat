package com.simplechat.app.ui.history

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM guards for the drawer footer surface colour (issues 2/3).
 *
 * The three footer buttons (settings + favorites pill, new-chat circle) and the
 * multi-select action card all read [drawerFooterTint]:
 * - light mode keeps `colors.card` byte-for-byte (white card, dark icon);
 * - dark mode lifts `colors.card` by a small mix of white so the buttons read
 *   one step brighter than the drawer behind them, while `onSurface` text and
 *   icons stay comfortably readable.
 */
class DrawerFooterTintTest {
    // Palette values from ui/theme/Color.kt (CardLight / CardDark / TextPrimaryDark).
    private val cardLight = Color(0xFFFFFFFF)
    private val cardDark = Color(0xFF1A1A1C)
    private val textDark = Color(0xFFE8E8EA)

    private fun contrast(fg: Color, bg: Color): Float {
        val a = fg.alpha
        val composed = Color(
            red = fg.red * a + bg.red * (1 - a),
            green = fg.green * a + bg.green * (1 - a),
            blue = fg.blue * a + bg.blue * (1 - a),
        )
        val l1 = composed.luminance()
        val l2 = bg.luminance()
        return (maxOf(l1, l2) + 0.05f) / (minOf(l1, l2) + 0.05f)
    }

    @Test
    fun lightModeKeepsCardExactly() {
        // Light mode: card is already white; the tint must not shift at all.
        assertEquals(cardLight, drawerFooterTint(cardLight, dark = false))
        assertEquals(Color(0xFF123456), drawerFooterTint(Color(0xFF123456), dark = false))
    }

    @Test
    fun darkModeLiftsCardByMixingAStockWhiteAmount() {
        // The lift is bounded to the 5-8% band chosen for "略微提亮".
        assertTrue(DrawerFooterDarkLift in 0.05f..0.08f)

        val lifted = drawerFooterTint(cardDark, dark = true)
        assertEquals(lerp(cardDark, Color.White, DrawerFooterDarkLift), lifted)
        assertNotEquals(cardDark, lifted)

        // Every sRGB channel moves towards white, and only a little: the result
        // stays a dark surface (well below mid-grey), not a washed-out card.
        assertTrue(lifted.red > cardDark.red && lifted.red < 0.30f)
        assertTrue(lifted.green > cardDark.green && lifted.green < 0.30f)
        assertTrue(lifted.blue > cardDark.blue && lifted.blue < 0.30f)
        assertEquals(1f, lifted.alpha, 0f)

        // The luminance gain is small but positive: "略微提高亮度".
        val delta = lifted.luminance() - cardDark.luminance()
        assertTrue("luminance delta should be slight, was $delta", delta in 0.002f..0.03f)
    }

    @Test
    fun darkModeLiftKeepsOnSurfaceTextHighlyReadable() {
        val lifted = drawerFooterTint(cardDark, dark = true)
        val onCard = contrast(textDark, cardDark)
        val onLifted = contrast(textDark, lifted)

        // The lift gives up a little contrast, but the foreground still clears
        // WCAG AAA (7:1) with room to spare; the icon/tint is Material onSurface.
        assertTrue("onLifted=$onLifted", onLifted < onCard)
        assertTrue("onLifted=$onLifted", onLifted >= 7f)
        // And the button must still be clearly darker than its light text.
        assertTrue(lifted.luminance() < textDark.luminance())
    }

    @Test
    fun liftingWhiteOrTranslucentCardIsWellBehaved() {
        // A custom theme with a white card cannot be lifted further; it stays white.
        assertEquals(Color.White, drawerFooterTint(Color.White, dark = true))

        // A translucent custom card keeps its translucency (slightly raised), so
        // the shadow's opacity = footerTint.alpha stays in the 0..1 range.
        val translucent = Color(0xCC1A1A1C)
        val lifted = drawerFooterTint(translucent, dark = true)
        assertTrue(lifted.alpha > translucent.alpha)
        assertTrue(lifted.alpha <= 1f)
    }
}
