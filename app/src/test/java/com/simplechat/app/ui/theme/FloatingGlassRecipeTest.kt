package com.simplechat.app.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fluent Acrylic 4 元组配方，Round 35 对齐 main：半径按强度在 4..24dp 插值，
 * Haze 关闭额外噪点（noise = 0），深/浅色底色不透明度保持。Round 36 增加底栏
 * 按钮压在底板上时的薄底不透明度规则测试。
 */
class FloatingGlassRecipeTest {

    @Test
    fun `recipe has strength-driven blur tint and zero noise`() {
        val recipe = fluentAcrylicRecipe(dark = false, intensity = 0.7f)
        assertEquals(4, recipe.size)
        assertEquals(18f, recipe[0], 0f)
        assertEquals(0.78f, recipe[1], 0.000001f)
        assertEquals(0f, recipe[2], 0f)
        assertEquals(1.08f, recipe[3], 0f)
        assertTrue(recipe[0] in 4f..24f)
        assertTrue(recipe[1] in 0.6f..0.9f)
        assertTrue(recipe[3] > 1f)
    }

    @Test
    fun `dark uses lower opacity and intensity clamps to 0 to 1`() {
        val dark = fluentAcrylicRecipe(dark = true, intensity = 0.7f)
        assertEquals(0.72f, dark[1], 0f)
        // 强度夹到 1 → 最大 24dp；夹到 0 → 最小 4dp
        assertEquals(24f, fluentAcrylicRecipe(dark = false, intensity = 2f)[0], 0f)
        assertEquals(4f, fluentAcrylicRecipe(dark = false, intensity = -1f)[0], 0f)
        assertEquals(0f, fluentAcrylicRecipe(dark = false, intensity = 2f)[2], 0f)
        assertEquals(0f, fluentAcrylicRecipe(dark = false, intensity = -1f)[2], 0f)
    }

    @Test
    fun `non finite intensity falls back to the default 0_6 strength`() {
        for (strength in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val recipe = fluentAcrylicRecipe(dark = true, intensity = strength)
            assertEquals(0f, recipe[2], 0f)
            assertEquals(0.72f, recipe[1], 0f)
            // 非有限强度按 0.6 处理 → 4 + 0.6 * (24 - 4) = 16dp
            assertEquals(16f, recipe[0], 0f)
            assertEquals(1.08f, recipe[3], 0f)
        }
    }

    @Test
    fun `footer glass tint is complementary to panel opacity and clamped`() {
        // 默认 78% 面板 → 22% 薄底：按钮里还能看到底板的模糊壁纸和模糊文字。
        assertEquals(0.22f, footerGlassTintAlpha(0.78f), 0.000001f)
        assertEquals(0.40f, footerGlassTintAlpha(0.60f), 0.000001f)
        // 面板很透/很实时不把薄底推到会伤可读性或完全消失的范围。
        assertEquals(0.45f, footerGlassTintAlpha(0.20f), 0.000001f)
        assertEquals(0.14f, footerGlassTintAlpha(1f), 0.000001f)
        assertEquals(0.14f, footerGlassTintAlpha(Float.NaN), 0.000001f)
    }
}
