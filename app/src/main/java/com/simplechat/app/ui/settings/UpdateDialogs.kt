package com.simplechat.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import com.simplechat.app.ui.common.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.simplechat.app.R
import com.simplechat.app.net.UpdateChecker
import com.simplechat.app.ui.common.DialogTextAction
import com.simplechat.app.ui.common.GlassDialogCard
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.common.neutralPressFeedback
import com.simplechat.app.ui.common.rememberDialogMotion
import com.simplechat.app.ui.theme.LocalChatColors
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.VisualStyle

/**
 * 「发现新版本」对话框。
 *
 * 把**下载源**放在用户手里而不是"自动选一个"：GitHub 直连在部分网络下能拿到
 * JSON 却下不动 APK，而这类公共加速站时好时坏 —— 用户比我们更清楚自己该走哪条。
 * 默认选中直连，失败后可以换个源再点一次（已下载的会校验复用，不会重来）。
 *
 * Liquid：整张底卡走共用玻璃（`GlassDialogCard` + 进出场），下载源选项是带
 * `Role.RadioButton` 的单选行（中性按压 / 选中反馈），动作走共享文字胶囊；
 * Simple 仍是原来的实色卡片、`clickable` 行与 `TextAction` 按钮。
 */
@Composable
internal fun UpdateAvailableDialog(
    release: UpdateChecker.ReleaseInfo,
    currentVersion: String,
    onDismiss: () -> Unit,
    onDownload: (UpdateChecker.Mirror) -> Unit,
    /** 发布页：没有 APK 资产时的兜底出口。 */
    onOpenPage: () -> Unit = {},
    /** 已下载安装包的大小；> 0 时在面板里给一个清理入口（docs/47 §47.9）。 */
    cachedBytes: Long = 0L,
    onClearCache: () -> Unit = {},
) {
    val colors = LocalChatColors.current
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    var mirror by remember { mutableStateOf(UpdateChecker.Mirror.GITHUB) }
    val asset = release.asset
    val sizeText = remember(asset) {
        if (asset == null || asset.size <= 0) "" else formatSize(asset.size)
    }
    val motion = rememberDialogMotion()

    Dialog(onDismissRequest = { motion.run(onDismiss) }) {
        GlassDialogCard(
            motion = motion,
            modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp),
            contentModifier = Modifier.padding(20.dp),
        ) {
            Text(
                text = stringResource(
                    R.string.update_new_title,
                    release.tag.removePrefix("v").removePrefix("V"),
                ),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.size(6.dp))
            Text(
                text = buildString {
                    append(currentVersion)
                    append("  →  ")
                    append(release.tag.removePrefix("v").removePrefix("V"))
                    if (sizeText.isNotEmpty()) {
                        append("   ")
                        append(sizeText)
                    }
                },
                style = MaterialTheme.typography.labelMedium,
                color = colors.placeholder,
            )

            if (release.notes.isNotBlank()) {
                Spacer(Modifier.size(14.dp))
                Text(
                    text = stringResource(R.string.update_notes),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.placeholder,
                )
                Spacer(Modifier.size(6.dp))
                Text(
                    text = plainNotes(release.notes),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.processText,
                )
            }

            Spacer(Modifier.size(16.dp))
            Text(
                text = stringResource(R.string.update_source),
                style = MaterialTheme.typography.labelMedium,
                color = colors.placeholder,
            )
            Spacer(Modifier.size(6.dp))
            val mirrorRows: @Composable () -> Unit = {
                UpdateMirror.values().forEach { option ->
                    val selected = option.mirror == mirror
                    val interaction = remember { MutableInteractionSource() }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(PillShape)
                            .then(
                                if (liquid) {
                                    // Liquid：共享单选语义 + 中性按压 / 选中灰底；
                                    // Simple 仍是原来的裸 clickable 行（无底色）。
                                    Modifier.neutralPressFeedback(interaction, PillShape, selected = selected)
                                        .selectable(
                                            selected = selected,
                                            role = Role.RadioButton,
                                            interactionSource = interaction,
                                            indication = null,
                                        ) { if (!motion.closing) mirror = option.mirror }
                                } else {
                                    Modifier.clickable { mirror = option.mirror }
                                },
                            )
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(option.labelRes),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (selected) MaterialTheme.colorScheme.primary else colors.processText,
                            modifier = Modifier.weight(1f),
                        )
                        if (selected) {
                            Text(
                                text = "✓",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
            if (liquid) Column(Modifier.selectableGroup()) { mirrorRows() } else mirrorRows()

            if (asset == null) {
                Spacer(Modifier.size(12.dp))
                Text(
                    text = stringResource(R.string.update_no_asset),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.danger,
                )
            } else if (asset.sha256 == null) {
                Spacer(Modifier.size(12.dp))
                Text(
                    text = stringResource(R.string.update_no_checksum),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.placeholder,
                )
            }

            Spacer(Modifier.size(16.dp))
            if (cachedBytes > 0L) {
                // 清理入口放在"检查更新"面板里，不再占关于页一行（docs/47 §47.9）
                DialogTextAction(
                    text = stringResource(R.string.update_clear_cached_size, formatSize(cachedBytes)),
                    onClick = { motion.run(onClearCache) },
                )
                Spacer(Modifier.size(8.dp))
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                DialogTextAction(stringResource(R.string.action_cancel), onClick = { motion.run(onDismiss) })
                Spacer(Modifier.size(8.dp))
                if (asset != null) {
                    DialogTextAction(
                        text = stringResource(R.string.update_download_install),
                        primary = true,
                        onClick = {
                            // 退场期间来源仍可能被选中；提交的是按下那一刻的来源。
                            val chosen = mirror
                            motion.run { onDownload(chosen) }
                        },
                    )
                } else {
                    DialogTextAction(
                        text = stringResource(R.string.update_open),
                        primary = true,
                        onClick = { motion.run(onOpenPage) },
                    )
                }
            }
        }
    }
}

/** 「检查更新」面板的状态：检查中 / 已是最新 / 检查失败（有新版本时走 [UpdateAvailableDialog]）。 */
internal sealed interface UpdateCheckState {
    data object Checking : UpdateCheckState
    data object UpToDate : UpdateCheckState
    data class Failed(val reason: String) : UpdateCheckState
}

/**
 * 「检查更新」面板（docs/47 §47.9）。
 *
 * 点「检查更新」先开这个面板，再在面板里出结果：
 * - 检查中给进度条；已是最新 / 检查失败都留在面板里（以前是一行内联文字，
 *   用户点完还得往下找才能确认到底检没检查）；
 * - 面板底部承担「清理已下载安装包」—— 这个动作从关于页那一行搬进来：
 *   它属于更新流程，不该在关于页常驻一行（没有包的时候还占一行「没有已下载的安装包」）。
 *
 * Liquid：底卡玻璃化 + 进出场；检查中不允许关闭（与原来 `onDismiss` 的空操作一致），
 * 结果就在面板里原地切换，所以只在关闭 / 重试 / 清理这类动作上走动效。
 */
@Composable
internal fun UpdateCheckDialog(
    state: UpdateCheckState,
    currentVersion: String,
    cachedBytes: Long,
    onClearCache: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalChatColors.current
    val motion = rememberDialogMotion()
    Dialog(onDismissRequest = { if (state != UpdateCheckState.Checking) motion.run(onDismiss) }) {
        GlassDialogCard(
            motion = motion,
            modifier = Modifier.fillMaxWidth().widthIn(max = 440.dp),
            contentModifier = Modifier.padding(20.dp),
        ) {
            Text(
                text = stringResource(R.string.about_check_update),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.size(12.dp))
            when (state) {
                UpdateCheckState.Checking -> {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.size(8.dp))
                    Text(
                        text = stringResource(R.string.update_checking),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.placeholder,
                    )
                }

                UpdateCheckState.UpToDate -> Text(
                    text = stringResource(R.string.update_up_to_date_version, currentVersion),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.processText,
                )

                is UpdateCheckState.Failed -> Text(
                    text = stringResource(R.string.update_failed) + "：" + state.reason,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.danger,
                )
            }
            if (cachedBytes > 0L && state != UpdateCheckState.Checking) {
                Spacer(Modifier.size(16.dp))
                DialogTextAction(
                    text = stringResource(R.string.update_clear_cached_size, formatSize(cachedBytes)),
                    onClick = { motion.run(onClearCache) },
                )
            }
            Spacer(Modifier.size(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                if (state is UpdateCheckState.Failed) {
                    // 重试后结果在同一张面板里原地刷新：不播退场，直接把状态交回调用方。
                    DialogTextAction(
                        text = stringResource(R.string.action_retry),
                        onClick = { if (!motion.closing) onRetry() },
                    )
                    Spacer(Modifier.size(8.dp))
                }
                DialogTextAction(
                    text = stringResource(R.string.action_close),
                    primary = true,
                    // 检查中关闭与原来一样是空操作；不要先播一段退场再弹回来。
                    onClick = { if (state != UpdateCheckState.Checking) motion.run(onDismiss) },
                )
            }
        }
    }
}

/** 「正在下载更新」：进度 + 取消。[progress] 为负表示总量未知（不确定进度条）。 */
@Composable
internal fun UpdateDownloadingDialog(
    progress: Float,
    onCancel: () -> Unit,
) {
    val colors = LocalChatColors.current
    val indeterminate = progress < 0f
    val motion = rememberDialogMotion()
    Dialog(onDismissRequest = {}) {
        GlassDialogCard(
            motion = motion,
            modifier = Modifier.fillMaxWidth().widthIn(max = 440.dp),
            contentModifier = Modifier.padding(20.dp),
        ) {
            Text(
                text = stringResource(R.string.update_downloading),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.size(14.dp))
            if (indeterminate) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.size(8.dp))
            Text(
                // 总量未知时不要写死 0% —— 看起来像卡死。
                text = if (indeterminate) "…" else "${(progress * 100).toInt()}%",
                style = MaterialTheme.typography.labelMedium,
                color = colors.placeholder,
            )
            Spacer(Modifier.size(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                // 退场播完后才真正取消下载协程；期间重复点被 motion.closing 挡住。
                DialogTextAction(stringResource(R.string.action_cancel), onClick = { motion.run(onCancel) })
            }
        }
    }
}

/** 下载源选项（枚举 + 文案资源），UI 用。 */
internal enum class UpdateMirror(val mirror: UpdateChecker.Mirror, val labelRes: Int) {
    GITHUB(UpdateChecker.Mirror.GITHUB, R.string.update_source_github),
    GH_PROXY(UpdateChecker.Mirror.GH_PROXY, R.string.update_source_gh_proxy),
    GHFAST(UpdateChecker.Mirror.GHFAST, R.string.update_source_ghfast),
}

/**
 * 把 release notes 的 Markdown 压成能直接读的纯文本。
 *
 * 不做完整渲染（那要引一个 Markdown 库，为一个"看一看改了什么"的对话框不值得）：
 * 只去三类噪声 —— 链接语法、标题井号、加粗星号。保留换行和列表符号。
 */
internal fun plainNotes(raw: String): String = raw
    .replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1")
    .replace(Regex("(?m)^#{1,6}\\s*"), "")
    .replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
    .trim()

internal fun formatSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
    bytes >= 1024L -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}
