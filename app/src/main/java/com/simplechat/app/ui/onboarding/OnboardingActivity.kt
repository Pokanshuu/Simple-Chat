package com.simplechat.app.ui.onboarding

import java.io.File

/**
 * 引导页异步活动。一次只允许一个 owner，requestId 来自 OperationGate；
 * 结果/进度/错误只有在仍是当前 owner 时才能写回。
 */
internal sealed interface OnboardingActivity {
    data object Idle : OnboardingActivity
    data class VerifyingKey(val requestId: Long) : OnboardingActivity
    data class ReadingImport(val requestId: Long) : OnboardingActivity
    data class ChoosingImport(val requestId: Long, val file: File) : OnboardingActivity
    data class Importing(val requestId: Long, val progress: Float) : OnboardingActivity
    data class Finishing(val requestId: Long) : OnboardingActivity
}

internal fun OnboardingActivity.isBusy(): Boolean = this !is OnboardingActivity.Idle
