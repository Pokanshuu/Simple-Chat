package com.simplechat.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsProfileNamesTest {
    @Test fun `free base name is used as is`() {
        assertEquals("新配置", resolveUniqueProfileName("新配置", listOf("DeepSeek 官方", "Fixture tool profile")))
        assertEquals("New profile", resolveUniqueProfileName("New profile", emptyList()))
    }

    @Test fun `duplicate base name gets the first numeric suffix`() {
        assertEquals("新配置 2", resolveUniqueProfileName("新配置", listOf("新配置", "DeepSeek 官方")))
        assertEquals("New profile 2", resolveUniqueProfileName("New profile", listOf("New profile")))
    }

    @Test fun `numbered names advance past the highest taken suffix`() {
        assertEquals(
            "新配置 3",
            resolveUniqueProfileName("新配置", listOf("新配置", "新配置 2", "DeepSeek 官方")),
        )
        assertEquals(
            "New profile 4",
            resolveUniqueProfileName("New profile", listOf("New profile", "New profile 2", "New profile 3")),
        )
    }

    @Test fun `first gap is reused when numbering has holes`() {
        assertEquals("新配置 2", resolveUniqueProfileName("新配置", listOf("新配置", "新配置 3")))
    }

    @Test fun `surrounding whitespace does not hide a collision`() {
        assertEquals("新配置 2", resolveUniqueProfileName("新配置", listOf("  新配置  ")))
        assertEquals("新配置", resolveUniqueProfileName("  新配置  ", listOf("DeepSeek 官方")))
    }

    @Test fun `suffix rule does not collide with a user-chosen name`() {
        // 已有「新配置 2」是另一份用户改名后的配置；再新建两份应得到 新配置 3、新配置 4。
        val taken = mutableListOf("新配置", "新配置 2")
        val second = resolveUniqueProfileName("新配置", taken)
        assertEquals("新配置 3", second)
        taken += second
        assertEquals("新配置 4", resolveUniqueProfileName("新配置", taken))
    }
}
