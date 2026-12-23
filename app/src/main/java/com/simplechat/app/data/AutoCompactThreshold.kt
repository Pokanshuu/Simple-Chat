package com.simplechat.app.data

/**
 * 自动压缩阈值设置：把“默认保留 32k 的动态档位”和“字面百分比”分成两种类型。
 *
 * 旧持久化用 [DefaultAutoCompactThresholdSentinel]（100）当哨兵值，导致 100 既像百分比上界
 * 又不是 100%。新类型保留 [storedValue] 兼容旧 DataStore，但领域/UI 不再把哨兵当百分比算。
 */
sealed interface AutoCompactThreshold {
    /** 旧存储里的兼容表示：100 是默认 32k 哨兵，25..99 是字面百分比。 */
    val storedValue: Int

    data object Default : AutoCompactThreshold {
        override val storedValue: Int get() = DefaultAutoCompactThresholdSentinel
    }

    @JvmInline
    value class Percent private constructor(val value: Int) : AutoCompactThreshold {
        override val storedValue: Int get() = value

        companion object {
            const val MinPercent = 25
            const val MaxPercent = DefaultAutoCompactThresholdSentinel - 1

            fun of(raw: Int): Percent = Percent(raw.coerceIn(MinPercent, MaxPercent))
        }
    }

    companion object {
        /** 读取旧/新持久化值：达到哨兵都按动态默认档处理，其余作为自定义百分比。 */
        fun fromStored(raw: Int): AutoCompactThreshold =
            if (raw >= DefaultAutoCompactThresholdSentinel) Default else Percent.of(raw)
    }
}
