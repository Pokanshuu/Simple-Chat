package com.simplechat.app.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P3-1c：chat-ui::liquid 的 Fluent Acrylic 4 元组配方（blur/opacity/noise/saturation）回迁。
 */
class FloatingGlassRecipeTest {

    @Test
    fun `recipe has blur tint noise and saturation`() {
        val recipe = fluentAcrylicRecipe(dark = false, intensity = 0.7f)
        assertEquals(4, recipe.size)
        assertEquals(18f, recipe[0], 0f)
        assertEquals(0.78f, recipe[1], 0.000001f)
        assertEquals(0.035f + 0.7f * 0.015f, recipe[2], 0.000001f)
        assertEquals(1.08f, recipe[3], 0f)
        assertTrue(recipe[0] in 10f..24f)
        assertTrue(recipe[1] in 0.6f..0.9f)
        assertTrue(recipe[2] > 0f && recipe[3] > 1f)
    }

    @Test
    fun `dark uses lower opacity and intensity clamps to 0 to 1`() {
        val dark = fluentAcrylicRecipe(dark = true, intensity = 0.7f)
        assertEquals(0.72f, dark[1], 0f)
        // 强度夹到 1
        assertEquals(0.05f, fluentAcrylicRecipe(dark = false, intensity = 2f)[2], 0.000001f)
        // 强度夹到 0
        assertEquals(0.035f, fluentAcrylicRecipe(dark = false, intensity = -1f)[2], 0.000001f)
    }

    @Test
    fun `non finite intensity falls back to the default 0_6 strength`() {
        val expectedNoise = 0.035f + 0.6f * 0.015f
        for (strength in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val recipe = fluentAcrylicRecipe(dark = true, intensity = strength)
            assertEquals(expectedNoise, recipe[2], 0.000001f)
            assertEquals(0.72f, recipe[1], 0f)
            assertEquals(18f, recipe[0], 0f)
            assertEquals(1.08f, recipe[3], 0f)
        }
    }
}
