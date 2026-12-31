package com.simplechat.app.ui.chat

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.simplechat.app.R
import com.simplechat.app.data.InterfaceControl
import com.simplechat.app.data.Res
import com.simplechat.app.data.userMessage
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.ui.common.LoadingIndicator
import com.simplechat.app.ui.theme.GlassForeground
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.floatingGlassBackground
import com.simplechat.app.ui.theme.floatingPanelSurface
import com.simplechat.app.ui.theme.sidebarBackground
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * `ChatScreen.kt` 抽出的三组独立功能：导出当前对话（文件名 + 系统 CreateDocument
 * 选择器 + 落盘）、输入栏上方的提示条组、右侧会话索引面板。
 *
 * 三者只依赖显式参数与主题 Local；导出用的 `scope` 由 `ChatScreen` 传入，保持与
 * 原先相同的协程取消范围与"点击时才清提示"的时序。
 */

/** 「导出当前对话」的两个系统文件选择器入口。 */
internal class ChatExportLaunchers(
    val exportJson: () -> Unit,
    val exportMarkdown: () -> Unit,
)

/**
 * 记住导出当前对话所需的两个 ActivityResult 启动器（JSON / Markdown）与导出逻辑。
 *
 * 原 `ChatScreen` 中 `exportTo` / `exportFileName` 两个局部函数与两个 launcher
 * 整块迁移到这里；入口被点击时才 `clearExportHint()` 并拉起系统选择器（与
 * 原调用点一致）。`scope` 必须用调用方的 `rememberCoroutineScope()`。
 */
@Composable
internal fun rememberChatExportLaunchers(
    vm: ChatViewModel,
    chatTransients: ChatTransientController,
    scope: CoroutineScope,
    context: Context,
): ChatExportLaunchers {
    /** 两个导出口共用：拿到目标位置后写文件。 */
    suspend fun exportTo(uri: Uri, markdown: Boolean) {
        val id = vm.currentConversationId
        var saved = false
        var staged: java.io.File? = null
        try {
            if (id == null) { chatTransients.showExportHint(Res.get(R.string.chat_export_empty)); return }
            val file = java.io.File.createTempFile("chat-export-", ".tmp", context.cacheDir)
            staged = file
            withContext(Dispatchers.IO) {
                vm.exportConversationFile(file, id, markdown)
                com.simplechat.app.data.copyExportFile(file, {
                    context.contentResolver.openOutputStream(uri, "wt") ?: error(Res.get(R.string.error_write_failed))
                })
            }
            saved = true
            chatTransients.showExportHint(Res.get(R.string.export_done))
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            chatTransients.showExportHint(Res.get(R.string.export_failed, error.userMessage()))
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                staged?.delete()
                if (!saved) runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri) }
            }
        }
    }

    /** 导出文件名：会话标题去掉文件系统不认的字符。 */
    fun exportFileName(extension: String): String {
        val base = vm.conversationTitle()
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            // 40 个字符足够放下绝大多数标题；截断后把悬空的左括号/空白收掉，
            // 免得出现「…（副本 .md」这种切一半的名字
            .take(40)
            .trim()
            .trimEnd('（', '(', '[', '<', ' ', '·', '-', '_')
            .ifBlank { "conversation" }
        return "$base.$extension"
    }

    val exportJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) scope.launch { exportTo(uri, markdown = false) }
    }

    val exportMarkdownLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/markdown"),
    ) { uri ->
        if (uri != null) scope.launch { exportTo(uri, markdown = true) }
    }
    return ChatExportLaunchers(
        exportJson = {
            chatTransients.clearExportHint()
            exportJsonLauncher.launch(exportFileName("json"))
        },
        exportMarkdown = {
            chatTransients.clearExportHint()
            exportMarkdownLauncher.launch(exportFileName("md"))
        },
    )
}


/**
 * 输入栏上方的提示条组：重试跳过 / 图片跳过 / 全局 banner / 附件报错 / 远端上传中 /
 * 朗读报错。全部来自 [ChatViewModel] 与 `ChatStatusController` 的瞬时状态，按原
 * `ChatScreen` 的顺序渲染（顺序即视觉优先级）。在输入栏的 `Column` 中调用，
 * 直接作为该 Column 的子节点排布（与抽出前一致）。
 */
@Composable
internal fun ChatBanners(vm: ChatViewModel, chatStatus: ChatStatusController) {
    val attachError = chatStatus.attachError
    val fileUploads = chatStatus.fileUploads
    val speechError = chatStatus.speechError

    vm.retrySkipNotice?.let { notice ->
        BannerBar(notice, vm::dismissRetrySkipNotice, vm::muteRetrySkipNotice)
    }
    vm.imageSkipNotice?.let { message ->
        BannerBar(message = message, onDismiss = vm::dismissImageSkipNotice,
            onNeverRemind = vm::neverRemindImageSkip)
    }
    vm.banner?.let { message ->
        BannerBar(message = message, onDismiss = { vm.dismissBanner() })
    }

    attachError?.let { message ->
        BannerBar(message = message, onDismiss = { chatStatus.setAttachError(null) })
    }
    if (fileUploads > 0) Row(verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        LoadingIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Text(stringResource(R.string.service_uploading), modifier = Modifier.padding(start = 8.dp),
            style = MaterialTheme.typography.labelMedium)
    }

    speechError?.let { message ->
        BannerBar(message = message, onDismiss = { chatStatus.setSpeechError(null) })
    }
}

/**
 * 「思考档位 / 智能搜索」工具面板页：把 [ChatViewModel] 当前设置与能力直接映射到
 * `ThinkingPanelContent`（原 `ChatScreen` 的 `InputPanelState.THINKING` 分支）。
 *
 * `onConfigureApi` 在打开 API 配置前由调用方负责补上"收面板"（原分支里的
 * `composerUi.closePanel()` 副作用留在调用点，保持与抽出前相同的执行顺序）。
 *
 * 快照损坏时面板顶部额外出现「工具契约」状态与「重建工具契约」出口（G12）；legacy
 * 与合法快照不显示。是否显示/可点由纯状态 [agentContractRepair] 决定，与重建动作同源。
 */
@Composable
internal fun ChatThinkingPanelPage(vm: ChatViewModel, onConfigureApi: () -> Unit) {
    val repair = vm.agentContractRepair
    ThinkingPanelContent(
        settings = vm.settings,
        onSettingsChange = { vm.updateSettings(it) },
        models = vm.models,
        onRefreshModels = { vm.refreshModels() },
        refreshing = vm.refreshingModels,
        hint = vm.modelHint,
        showWebSearch = vm.supportsWebSearch,
        webSearchEnabled = vm.effectiveWebSearch,
        automaticWebSearch = vm.automaticWebSearch,
        onConfigureApi = onConfigureApi,
        onToggleWebSearch = { vm.toggleWebSearch() },
        supportsExplicitThinkingOff = vm.apiStyle == ApiStyle.ANTHROPIC &&
            com.simplechat.app.net.claudeAdaptiveModel(vm.settings.model.id)?.canDisableThinking != false,
        contractInvalid = repair.visible,
        contractRebuildEnabled = repair.rebuildEnabled,
        onRebuildContract = { vm.rebuildAgentSession() },
    )
}

/**
 * 「上下文统计 / 压缩」工具面板页：把 [ChatViewModel] 的统计、用量与压缩状态映射到
 * `ContextPanelContent`（原 `ChatScreen` 的 `InputPanelState.STATS` 分支）。
 */
@Composable
internal fun ChatContextStatsPanelPage(vm: ChatViewModel) {
    ContextPanelContent(
        stats = vm.contextStats,
        usage = vm.lastUsage,
        showUsageCost = com.simplechat.app.net.isOfficialDeepSeekEndpoint(vm.attachmentSettings.baseUrl),
        compaction = vm.activeCompaction,
        compacting = vm.compacting,
        compactionStatus = vm.compactionStatus,
        onCompact = { vm.compactContext() },
        onCompactWithDetail = { vm.compactContext(it) },
        onCancelCompact = { vm.cancelCompaction() },
        onClearCompaction = { vm.clearCompaction() },
        onUpdateSummary = { vm.updateCompactionSummary(it) },
    )
}


/**
 * 右侧会话索引面板（`RevealScaffold` 的 `end` 槽位）。
 *
 * 面板自身始终按全尺寸绘制「页面底色 + 玻璃」的直边底板，不含圆角/投影：
 * - 手机窄屏 END：RevealScaffold 把面板放在前景对话页下面，圆角属于前景；
 * - 平板/宽屏 END（覆盖层）：RevealScaffold 在面板外层统一加 28dp 内侧圆角、
 *   单层 12dp 投影与 1dp rim，并让聊天页保持不动（见 RevealScaffold 的 endOverlay）。
 *
 * 点索引项先收起面板（`onClose`），再按行 key 定位；落点不在底部时经
 * `onScrolledAwayFromBottom` 停止自动跟底。`scope` 必须用调用方的
 * `rememberCoroutineScope()`：搜索/索引点击后的协程取消范围与抽出前一致。
 */
@Composable
internal fun ChatMessageIndexPanel(
    entries: List<MessageIndexEntry>,
    listState: LazyListState,
    messageRows: List<MessageListEntry>,
    onClose: () -> Unit,
    onScrolledAwayFromBottom: () -> Unit,
    scope: CoroutineScope,
) {
    val colors = LocalChatColors.current
    val surface = floatingPanelSurface(InterfaceControl.MESSAGE_INDEX)
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.matchParentSize().drawBehind {
            drawRect(colors.pageBackground)
        })
        // 面板自身画全高直边底板（手机窄屏时圆角只属于前景对话页；“侧栏带圆角、
        // 对话页是直角”的观感由 RevealScaffold 的裁剪决定）；平板覆盖层模式下，
        // 圆角/投影由 RevealScaffold 包在整块面板外层的 layer 统一处理，这里保持
        // 全尺寸直边即可，不重复切角。
        Box(Modifier.matchParentSize().floatingGlassBackground(colors.sidebarBackground, InterfaceControl.MESSAGE_INDEX, surface, source = null)
            .statusBarsPadding().navigationBarsPadding()) {
            GlassForeground(InterfaceControl.MESSAGE_INDEX, surface) {
                MessageIndexContent(entries, listState, messageRows) { entry ->
                    onClose()
                    scope.launch {
                        val rowIndex = messageRows.indexOfFirst { it.key == entry.id }
                        if (rowIndex < 0) return@launch
                        listState.scrollToItem(rowIndex, 0)
                        if (!listState.isAtBottom()) onScrolledAwayFromBottom()
                    }
                }
            }
        }
    }
}
