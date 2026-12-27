package com.simplechat.app.ui.onboarding

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import com.simplechat.app.ui.common.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.simplechat.app.R
import com.simplechat.app.data.ChatRepository
import com.simplechat.app.data.ImportMode
import com.simplechat.app.data.SettingsStore
import com.simplechat.app.data.ThinkingDisplaySettings
import com.simplechat.app.data.userMessage
import com.simplechat.app.net.ChatApi
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.FieldThickness
import com.simplechat.app.ui.common.GlassActionButton
import com.simplechat.app.ui.common.GlassDialogCard
import com.simplechat.app.ui.common.IconCircleButton
import com.simplechat.app.ui.common.LoadingIndicator
import com.simplechat.app.ui.common.MenuShape
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.common.SoftShape
import com.simplechat.app.ui.common.Space
import dev.simpleui.android.dismissKeyboardOnTouch
import com.simplechat.app.ui.common.neutralPressFeedback
import com.simplechat.app.ui.common.rememberDialogMotion
import dev.simpleui.android.simpleRowClick
import com.simplechat.app.ui.settings.SettingsCard
import com.simplechat.app.ui.settings.SettingsSectionLabel
import com.simplechat.app.ui.settings.SettingsSwitchRow
import com.simplechat.app.ui.settings.ThinkingDisplayControls
import com.simplechat.app.ui.theme.AccentColor
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.LocalIsDarkTheme
import com.simplechat.app.ui.theme.primary
import com.simplechat.app.ui.theme.tokens.AppTheme
import dev.simpleui.android.CornerGeometry
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.VisualStyle
import dev.simpleui.android.controlPress
import dev.simpleui.android.controlThumb
import dev.simpleui.android.rememberLiquidControlPress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 底部主按钮与次级操作的最小触控高度。两者都预留，主按钮在每一页的位置都不变。 */
internal val ActionHeight = 48.dp

/** 状态行（错误 / 验证中 / 导入进度）预留高度，出现或消失时上方控件不跳动。 */
internal val StatusMinHeight = 48.dp

@OptIn(ExperimentalAnimationApi::class)
@Composable
fun OnboardingScreen(settingsStore: SettingsStore, chatApi: ChatApi, repository: ChatRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // 向导业务状态（step / apiKey / 模型 / 主题 / imported / 导入弹窗与方式 /
    // Round-8 跨对话记忆与思考展示）由 Rust 的 OnboardingState 拥有，这里只读
    // 快照、只派发事件；getter 读取 mutableStateOf 快照，重组会自动订阅。
    // busy / error 也归 Rust `chat_ui::onboarding_feedback`（第 30 个注册表）所有；
    // pendingFile / progressFlow 仍是 Kotlin 的临时文件资产与 I/O 进度。
    val onboarding = remember { OnboardingController() }
    DisposableEffect(onboarding) { onDispose { onboarding.close() } }
    val feedback = remember { OnboardingFeedbackController() }
    DisposableEffect(feedback) { onDispose { feedback.close() } }
    val step = onboarding.step
    val apiKey = onboarding.apiKey
    val selectedModel = onboarding.selectedModel
    val selectedTheme = onboarding.selectedTheme
    val crossChatMemory = onboarding.crossChatMemory
    val thinkingDisplay = onboarding.thinkingDisplay
    val progressFlow = remember { MutableStateFlow<Float?>(null) }
    val progress by progressFlow.collectAsState()
    val busy = feedback.busy
    val error = feedback.error
    val imported = onboarding.imported
    var pendingFile by remember { mutableStateOf<File?>(null) }
    val showImportModes = onboarding.showImportModes
    val selectedImportMode = onboarding.selectedImportMode
    val dark = LocalIsDarkTheme.current

    suspend fun finish() {
        // 与旧代码逐行等价：每次写入读取 controller 当前值（旧实现读 var），
        // provider / 密钥 / 主题 / 跨对话记忆 / 思考展示的写入顺序不变，最后才
        // setOnboardingComplete() —— RootScreen 观察 settingsStore.flow 后切到
        // 聊天页，这就是旧实现的 onDone 时机。
        if (onboarding.apiKey.isNotBlank()) {
            settingsStore.setProvider(ProviderKind.DEEPSEEK.name, ProviderKind.DEEPSEEK.defaultBaseUrl, onboarding.selectedModel)
            settingsStore.setApiKey(onboarding.apiKey)
        }
        settingsStore.setAccentColor(onboarding.selectedTheme.name)
        settingsStore.setCrossChatMemory(onboarding.crossChatMemory)
        settingsStore.setThinkingDisplay(onboarding.thinkingDisplay)
        settingsStore.setOnboardingComplete()
    }

    fun next() {
        onboarding.next()
    }

    /** next() 的逆过程：跳过 Key 时没有经过模型页，返回也不经过。 */
    fun previous() {
        feedback.clearError()
        onboarding.previous()
    }

    fun verifyKey() {
        if (feedback.busy) return
        // 像旧代码读取 MutableState 一样在调用瞬间取 controller 当前值，而不是
        // 上一次组合捕获的 val（输入法与「验证」可能在同一帧内完成）。
        val key = onboarding.apiKey
        if (!key.startsWith("sk-") || key.length < 12 || key.any { it.code !in 0x21..0x7e }) {
            feedback.failLocal(context.getString(R.string.onboarding_key_invalid))
        } else scope.launch {
            feedback.begin()
            val result = chatApi.fetchModels(ProviderKind.DEEPSEEK.defaultBaseUrl, key.trim())
            feedback.finish(error = if (result.isSuccess) null else context.getString(R.string.onboarding_key_rejected))
            if (result.isSuccess) next()
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            feedback.begin()
            var staged: File? = null
            try {
                val file = withContext(Dispatchers.IO) {
                    File.createTempFile("onboarding-import-", ".zip", context.cacheDir).also { target ->
                        staged = target
                        context.contentResolver.openInputStream(uri)?.use { input -> target.outputStream().use { output -> input.copyTo(output) } }
                            ?: error(context.getString(R.string.import_read_failed))
                    }
                }
                pendingFile = file
                onboarding.setShowImportModes(true)
            } catch (e: Exception) {
                feedback.finish(error = context.getString(R.string.error_import_failed, e.userMessage()))
                staged?.delete()
            }
        }
    }

    fun startImport(mode: ImportMode) {
        onboarding.setShowImportModes(false)
        scope.launch {
            val file = pendingFile
            pendingFile = null
            if (file == null) { feedback.cancel(); return@launch }
            progressFlow.value = 0f
            var errorMessage: String? = null
            try {
                withContext(Dispatchers.IO) {
                    repository.importExternal(file, context.cacheDir, mode) { progressFlow.value = it }
                }
                onboarding.setImported(true)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { errorMessage = context.getString(R.string.error_import_failed, e.userMessage()) }
            finally {
                file.delete()
                feedback.finish(error = errorMessage)
                // 仅界面状态：清掉进度，下一次选文件时先显示「读取中」而不是上次的百分比
                progressFlow.value = null
            }
        }
    }

    fun cancelImportMode() {
        onboarding.setShowImportModes(false)
        pendingFile?.delete()
        pendingFile = null
        feedback.cancel()
    }

    // 返回键必须有人接（§15.7），否则直接落到 Activity.finish()
    BackHandler(enabled = step != OnboardingStep.WELCOME && !busy) { previous() }

    if (showImportModes) {
        ImportModeDialog(
            selected = selectedImportMode,
            onSelect = { onboarding.setImportMode(it) },
            // 读 controller 的当前值（而不是上一次组合捕获的 val），与旧
            // `startImport(selectedImportMode)` 在点击瞬间读取 MutableState 等价。
            onConfirm = { startImport(onboarding.selectedImportMode) },
            onDismiss = { cancelImportMode() },
        )
    }

    // Flat page background comes from foundation Box + theme tokens; only the
    // Material3 text content colour needs the explicit CompositionLocal.
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            Column(
                Modifier
                    .fillMaxSize()
                    .systemBarsPadding()
                    .imePadding()
                    .dismissKeyboardOnTouch(),
            ) {
            OnboardingTopBar(
                step = step,
                backEnabled = !busy,
                onBack = { previous() },
            )

            AnimatedContent(
                targetState = step,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.TopStart,
                transitionSpec = {
                    val direction = if (targetState.ordinal >= initialState.ordinal) 1 else -1
                    slideInHorizontally(tween(260)) { it * direction } togetherWith
                        slideOutHorizontally(tween(260)) { -it * direction }
                },
                label = "onboarding-slide",
            ) { page ->
                when (page) {
                    OnboardingStep.WELCOME -> WelcomePage()
                    OnboardingStep.KEY -> KeyPage(
                        apiKey = apiKey,
                        onKeyChange = { onboarding.setApiKey(it); feedback.clearError() },
                        errorText = error,
                        verifying = busy,
                        onDone = { verifyKey() },
                        onGetKey = {
                            runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("https://platform.deepseek.com"))) }
                        },
                    )
                    OnboardingStep.MODEL -> ModelPage(selected = selectedModel, onSelect = { onboarding.setModel(it) })
                    OnboardingStep.BACKUP -> BackupPage(
                        busy = busy,
                        reading = busy && progress == null && pendingFile == null,
                        progress = if (busy) progress else null,
                        imported = imported,
                        error = error,
                        onPick = { importLauncher.launch(arrayOf("*/*")) },
                    )
                    OnboardingStep.THEME -> ThemePage(selected = selectedTheme, onSelect = { onboarding.setTheme(it) })
                    OnboardingStep.FEATURES -> MoreFeaturesPage(
                        crossChatMemory = crossChatMemory,
                        onSetCrossChatMemory = { onboarding.setCrossChatMemory(it) },
                        thinkingDisplay = thinkingDisplay,
                        onSetThinkingDisplay = { onboarding.setThinkingDisplay(it) },
                    )
                }
            }

            // ── 底部操作区：每一页同一个位置、同一套尺寸 ──
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(start = Space.Screen, end = Space.Screen, top = Space.Gap, bottom = Space.Gap),
            ) {
                when (step) {
                    OnboardingStep.WELCOME -> PrimaryAction(
                        text = stringResource(R.string.onboarding_begin),
                        trailingIcon = AppIcons.ChevronRight,
                        onClick = { next() },
                    )
                    OnboardingStep.KEY -> PrimaryAction(
                        text = stringResource(if (busy) R.string.onboarding_verifying else R.string.onboarding_verify),
                        loading = busy,
                        enabled = !busy,
                        onClick = { verifyKey() },
                    )
                    OnboardingStep.MODEL -> PrimaryAction(
                        text = stringResource(R.string.onboarding_next),
                        onClick = { next() },
                    )
                    OnboardingStep.BACKUP -> PrimaryAction(
                        text = stringResource(if (imported) R.string.onboarding_next else R.string.onboarding_skip),
                        tonal = !imported,
                        enabled = !busy,
                        onClick = { feedback.clearError(); next() },
                    )
                    OnboardingStep.THEME -> PrimaryAction(
                        text = stringResource(R.string.onboarding_next),
                        container = selectedTheme.primary(dark),
                        onClick = { next() },
                    )
                    OnboardingStep.FEATURES -> PrimaryAction(
                        text = stringResource(R.string.onboarding_start),
                        container = selectedTheme.primary(dark),
                        enabled = !busy,
                        onClick = {
                            if (!feedback.busy) {
                                feedback.begin()
                                scope.launch {
                                    try { finish() } finally { feedback.finish() }
                                }
                            }
                        },
                    )
                }
                Box(Modifier.fillMaxWidth().heightIn(min = ActionHeight), contentAlignment = Alignment.Center) {
                    if (step == OnboardingStep.KEY) {
                        SecondaryAction(
                            text = stringResource(R.string.onboarding_later),
                            enabled = !busy,
                            onClick = { feedback.clearError(); onboarding.skipKey() },
                        )
                    }
                }
            }
        }
        }
    }
}

// ══════════════════════════════════════════════════════════
//  框架：顶栏、页头、底部按钮
// ══════════════════════════════════════════════════════════

