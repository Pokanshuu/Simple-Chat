package com.simplechat.app.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Test

/** Round 36：侧栏底板改为静态预模糊，不再为静态壁纸跑整屏实时 Haze。 */
class SidebarStaticBackdropTest {

    @Test
    fun `static sidebar blur follows acrylic strength`() {
        assertEquals(16f, staticSidebarWallpaperBlur(wallpaperBlur = 0f, acrylicStrength = 0f), 0.000001f)
        assertEquals(76f, staticSidebarWallpaperBlur(wallpaperBlur = 0f, acrylicStrength = 1f), 0.000001f)
        assertEquals(46f, staticSidebarWallpaperBlur(wallpaperBlur = 0f, acrylicStrength = 0.5f), 0.000001f)
    }

    @Test
    fun `static sidebar blur never lowers the user's wallpaper blur`() {
        assertEquals(120f, staticSidebarWallpaperBlur(wallpaperBlur = 120f, acrylicStrength = 0.2f), 0.000001f)
        assertEquals(160f, staticSidebarWallpaperBlur(wallpaperBlur = 200f, acrylicStrength = 1f), 0.000001f)
    }

    @Test
    fun `non finite values fall back safely`() {
        assertEquals(16f, staticSidebarWallpaperBlur(Float.NaN, Float.NaN), 0.000001f)
        // 非有限强度按 0 处理（不额外加模糊），不能把滑块异常值当成最大模糊。
        assertEquals(16f, staticSidebarWallpaperBlur(Float.NaN, Float.POSITIVE_INFINITY), 0.000001f)
        assertEquals(16f, staticSidebarWallpaperBlur(Float.NEGATIVE_INFINITY, -3f), 0.000001f)
    }
}
