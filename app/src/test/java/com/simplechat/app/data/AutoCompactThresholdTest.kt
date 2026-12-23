package com.simplechat.app.data

import com.simplechat.app.ui.chat.autoCompactThresholdPercent
import com.simplechat.app.ui.chat.autoCompactThresholdTokensForSetting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class AutoCompactThresholdTest {
    @Test
    fun `legacy stored values migrate to explicit default or percent`() {
        assertSame(AutoCompactThreshold.Default, AutoCompactThreshold.fromStored(100))
        assertSame(AutoCompactThreshold.Default, AutoCompactThreshold.fromStored(120))
        assertEquals(25, (AutoCompactThreshold.fromStored(25) as AutoCompactThreshold.Percent).value)
        assertEquals(99, (AutoCompactThreshold.fromStored(99) as AutoCompactThreshold.Percent).value)
        assertEquals(25, (AutoCompactThreshold.fromStored(3) as AutoCompactThreshold.Percent).value)
        assertEquals(25, AutoCompactThreshold.Percent.of(-1).value)
        assertEquals(99, AutoCompactThreshold.Percent.of(150).value)
    }

    @Test
    fun `typed default and literal percent match legacy conversions`() {
        val window = 1_000_000
        assertEquals(autoCompactThresholdPercent(window, 100), autoCompactThresholdPercent(window, AutoCompactThreshold.Default))
        assertEquals(autoCompactThresholdPercent(window, 50), autoCompactThresholdPercent(window, AutoCompactThreshold.Percent.of(50)))
        assertEquals(
            autoCompactThresholdTokensForSetting(window, 100),
            autoCompactThresholdTokensForSetting(window, AutoCompactThreshold.Default),
        )
        assertEquals(500_000, autoCompactThresholdTokensForSetting(window, AutoCompactThreshold.Percent.of(50)))
        assertEquals(100, AutoCompactThreshold.Default.storedValue)
        assertEquals(77, AutoCompactThreshold.Percent.of(77).storedValue)
    }
}
