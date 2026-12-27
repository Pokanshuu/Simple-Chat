package com.simplechat.app.ui.settings

import android.content.Intent
import java.io.File
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import com.simplechat.app.data.ChatRepository
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.runtime.collectAsState
import com.simplechat.app.ui.common.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlin.reflect.KProperty
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import com.simplechat.app.BuildConfig
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.simplechat.app.ui.common.MenuShape
import com.simplechat.app.ui.common.SegmentedSwitch
import com.simplechat.app.ui.common.BubbleShapeOut
import com.simplechat.app.App
import com.simplechat.app.R
import com.simplechat.app.data.ApiKey
import com.simplechat.app.net.UpdateChecker
import com.simplechat.app.net.UpdateDownloader
import com.simplechat.app.net.UpdateInstaller
import com.simplechat.app.net.DeepSeekBalance
import com.simplechat.app.net.isOfficialDeepSeekEndpoint
import com.simplechat.app.data.AppLanguage
import com.simplechat.app.data.ImportMode
import com.simplechat.app.data.import.DeepSeekShare
import com.simplechat.app.data.Res
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.data.ThinkingAfter
import com.simplechat.app.data.ThinkingDisplaySettings
import com.simplechat.app.data.ThinkingDuring
import com.simplechat.app.data.TokenEstimate
import com.simplechat.app.data.Diagnostics
import com.simplechat.app.data.SettingsStore
import com.simplechat.app.data.normalizeLoadingWord
import com.simplechat.app.data.ApiProfile
import com.simplechat.app.data.BalancedAutoCompactThresholdPercent
import com.simplechat.app.data.DefaultAutoCompactThresholdSentinel
import com.simplechat.app.data.MinAutoCompactThresholdPercent
import com.simplechat.app.data.userMessage
import com.simplechat.app.data.copyExportFile
import com.simplechat.app.data.copyExportFileToDescriptor
import com.simplechat.app.data.destinationSize
import com.simplechat.app.data.stageArchive
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.ModelCapabilityOverride
import com.simplechat.app.net.ReasoningWire
import com.simplechat.app.net.ModelCatalog
import com.simplechat.app.net.DeepSeekTts
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.AppConfirmDialog
import com.simplechat.app.ui.common.GlassDialogCard
import com.simplechat.app.ui.common.rememberDialogMotion
import com.simplechat.app.ui.common.EmptyPlaceholder
import com.simplechat.app.ui.common.AppMenu
import com.simplechat.app.ui.common.AppMenuCheck
import com.simplechat.app.ui.common.AppMenuDivider
import com.simplechat.app.ui.common.AppMenuItem
import com.simplechat.app.ui.chat.Preset
import com.simplechat.app.ui.chat.SpeechVoice
import com.simplechat.app.ui.chat.autoCompactDefaultThresholdPercent
import com.simplechat.app.ui.chat.autoCompactThresholdPercent
import com.simplechat.app.ui.chat.autoCompactThresholdTokensForSetting
import com.simplechat.app.ui.chat.autoCompactThresholdTokensForPercent
import com.simplechat.app.ui.chat.loadSpeechVoices
import com.simplechat.app.ui.chat.rememberSpeechOutput
import com.simplechat.app.ui.common.PageHeaderAction
import com.simplechat.app.ui.common.AppSlider
import com.simplechat.app.ui.common.AppSwitch
import com.simplechat.app.ui.common.CloudSyncEnabled
import com.simplechat.app.ui.common.ContainerShape
import com.simplechat.app.ui.common.IconCircleButton
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.common.FoldAnimMs
import com.simplechat.app.ui.common.MotionDurationMs
import com.simplechat.app.ui.common.MotionEasing
import com.simplechat.app.ui.common.Space
import com.simplechat.app.ui.common.screenTransform
import com.simplechat.app.ui.common.pageUnderlay
import dev.simpleui.android.simpleRowClick
import androidx.compose.ui.draw.clipToBounds
import dev.simpleui.android.CornerGeometry
import dev.simpleui.android.LensScene
import dev.simpleui.android.LocalLiquidSettings
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.SurfaceRole
import dev.simpleui.android.VisualStyle
import dev.simpleui.android.controlPress
import dev.simpleui.android.controlThumb
import dev.simpleui.android.liveWindowBackdrop
import dev.simpleui.android.rememberLiquidControlPress
import dev.simpleui.android.styledClickable
import dev.simpleui.android.styledSelectable
import dev.simpleui.android.SimpleSettingsActionRow
import dev.simpleui.android.SimpleDialogTextAction
import dev.simpleui.android.SimpleSettingsCard
import dev.simpleui.android.SimpleSettingsChoiceRow
import dev.simpleui.android.SimpleSettingsInfoRow
import dev.simpleui.android.SimpleSettingsRowDivider
import dev.simpleui.android.SimpleSettingsSectionLabel
import dev.simpleui.android.SimpleSettingsStyle
import dev.simpleui.android.SimpleSettingsToggleRow
import dev.simpleui.android.SimpleSettingsValueRow
import dev.simpleui.android.styledSurface
import dev.simpleui.android.progressiveGlassEdge
import dev.simpleui.android.LiquidGrid
import androidx.compose.ui.platform.testTag
import dev.simpleui.android.ViewportEdge
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.LocalWallpaper
import com.simplechat.app.ui.theme.rememberWallpaperBitmap
import com.simplechat.app.ui.theme.drawWallpaper
import androidx.compose.ui.draw.drawBehind
import com.simplechat.app.ui.theme.rememberBackdropSource
import com.simplechat.app.ui.theme.recordBackdrop
import com.simplechat.app.ui.theme.rememberLiveBlurAvailable
import com.simplechat.app.ui.theme.AccentColor
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.LocalIsDarkTheme
import com.simplechat.app.ui.theme.ThemeMode
import com.simplechat.app.ui.theme.UiStylePreset
import com.simplechat.app.ui.theme.InputStylePreset
import com.simplechat.app.ui.theme.dialogBackdropScene
import com.simplechat.app.ui.theme.primary
import com.simplechat.app.ui.theme.rememberGlassPlate
import com.simplechat.app.ui.theme.tokens.AppTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull



@Composable
internal fun MessageTrashPage(
    repository: ChatRepository,
    onMessagesRestored: (String) -> Unit,
    scrolling: ScrollState,
    topInset: Dp,
) {
    val entries by remember(repository) { repository.observeMessageTrash() }.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    val colors = LocalChatColors.current
    var pending by remember { mutableStateOf<List<com.simplechat.app.db.TrashedMessage>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val rows = entries ?: return
    fun change(selection: List<com.simplechat.app.db.TrashedMessage>, restore: Boolean) {
        if (busy) return
        busy = true
        failed = false
        scope.launch {
            try {
                repository.changeMessageTrash(selection, restore)
                if (restore) selection.map { it.conversationId }.distinct().forEach(onMessagesRestored)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }
    if (rows.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(top = topInset)) {
            EmptyPlaceholder(icon = AppIcons.Trash, text = stringResource(R.string.trash_messages_empty))
        }
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(scrolling).padding(top = topInset)) {
        if (failed) Text(stringResource(R.string.trash_message_failed), color = colors.danger)
        SettingsSectionLabel(stringResource(R.string.trash_messages_tab))
        SettingsCard {
            rows.forEachIndexed { index, row ->
                if (index > 0) RowDivider(inset = Space.Screen)
                androidx.compose.runtime.key(row.conversationId, row.operationId, row.groupKey) {
                    RecycleBinRow(
                        title = row.title.ifBlank { stringResource(R.string.history_untitled) },
                        detail = stringResource(R.string.trash_message_versions, row.versions) + " · " + formatTrashDate(row.deletedAt),
                        preview = row.preview.ifBlank { stringResource(R.string.trash_message_preview_empty) },
                        restoreLabel = stringResource(R.string.trash_restore_versions),
                        enabled = !busy,
                        onRestore = { change(listOf(row), true) },
                        onPurge = { pending = listOf(row) },
                    )
                }
            }
        }
        Spacer(Modifier.size(Space.Section))
        SettingsCard {
            SettingsActionRow(label = stringResource(R.string.trash_messages_clear), hint = null, icon = AppIcons.Trash, destructive = true,
                enabled = !busy, onClick = { pending = rows })
        }
        Spacer(Modifier.size(Space.Section))
    }
    pending?.let { selection ->
        AppConfirmDialog(
            title = stringResource(R.string.trash_purge),
            message = stringResource(if (selection.size == 1) R.string.trash_message_purge_confirm else R.string.trash_messages_clear_confirm),
            confirmText = stringResource(R.string.trash_purge),
            destructive = true,
            onDismiss = { pending = null },
            onConfirm = { pending = null; change(selection, false) },
        )
    }
}

@Composable
internal fun TrashPage(
    loadTrash: () -> kotlinx.coroutines.flow.Flow<List<com.simplechat.app.db.ConversationEntity>>,
    onRestore: (List<String>) -> Unit,
    onPurge: (List<String>) -> Unit,
    scrolling: ScrollState,
    topInset: Dp,
) {
    val trash by remember(loadTrash) { loadTrash() }.collectAsState(initial = null)
    var confirmPurge by remember { mutableStateOf<com.simplechat.app.db.ConversationEntity?>(null) }
    var confirmEmptyAll by remember { mutableStateOf(false) }
    val list = trash ?: return

    if (list.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(top = topInset)) {
            EmptyPlaceholder(icon = AppIcons.Trash, text = stringResource(R.string.trash_empty_hint))
        }
        return
    }

    Column(Modifier.fillMaxSize().verticalScroll(scrolling).padding(top = topInset)) {
        SettingsSectionLabel(stringResource(R.string.trash_group_items))
        SettingsCard {
            list.forEachIndexed { index, conversation ->
                if (index > 0) RowDivider(inset = Space.Screen)
                androidx.compose.runtime.key(conversation.id) {
                    val dayMs = 86_400_000L
                    val days = conversation.deletedAt?.let { deletedAt ->
                        val remaining = deletedAt + com.simplechat.app.data.TRASH_RETENTION_DAYS * dayMs - System.currentTimeMillis()
                        ((remaining.coerceAtLeast(0) + dayMs - 1) / dayMs).toInt()
                    }
                    val deleted = stringResource(R.string.trash_deleted_at, formatTrashDate(conversation.deletedAt))
                    RecycleBinRow(
                        title = conversation.title.ifBlank { stringResource(R.string.history_untitled) },
                        detail = if (days == null) deleted else deleted + " · " +
                            androidx.compose.ui.res.pluralStringResource(R.plurals.trash_days_remaining, days, days),
                        warning = days != null && days <= 2,
                        restoreLabel = stringResource(R.string.trash_restore),
                        onRestore = { onRestore(listOf(conversation.id)) },
                        onPurge = { confirmPurge = conversation },
                    )
                }
            }
        }
        Spacer(Modifier.size(Space.Section))

        SettingsCard {
            SettingsActionRow(
                label = stringResource(R.string.trash_empty_all),
                icon = AppIcons.Trash,
                hint = stringResource(R.string.trash_empty_all_hint),
                destructive = true,
                onClick = { confirmEmptyAll = true },
            )
        }
        Spacer(Modifier.size(Space.Section))
    }
    confirmPurge?.let { target ->
        AppConfirmDialog(
            title = stringResource(R.string.trash_purge),
            message = stringResource(R.string.trash_purge_confirm, target.title) + "\n" + stringResource(R.string.trash_conversation_cascade),
            confirmText = stringResource(R.string.trash_purge),
            onDismiss = { confirmPurge = null },
            onConfirm = {
                confirmPurge = null
                onPurge(listOf(target.id))
            },
        )
    }
    if (confirmEmptyAll) {
        AppConfirmDialog(
            title = stringResource(R.string.trash_empty_all),
            message = stringResource(R.string.trash_empty_all_confirm) + "\n" + stringResource(R.string.trash_conversation_cascade),
            confirmText = stringResource(R.string.trash_empty_all),
            onDismiss = { confirmEmptyAll = false },
            onConfirm = {
                confirmEmptyAll = false
                onPurge(list.map { it.id })
            },
        )
    }
}

@Composable
internal fun RecycleBinRow(
    title: String,
    detail: String,
    restoreLabel: String,
    onRestore: () -> Unit,
    onPurge: () -> Unit,
    preview: String? = null,
    enabled: Boolean = true,
    warning: Boolean = false,
) {
    val colors = LocalChatColors.current
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = Space.Row)
            .padding(horizontal = Space.Screen, vertical = Space.RowPadY),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.IconGap),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (preview != null) {
                Text(preview, style = MaterialTheme.typography.bodySmall, color = colors.processText,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Text(detail, style = MaterialTheme.typography.labelSmall,
                color = if (warning) colors.warning else colors.processText)
        }
        Box {
            IconCircleButton(AppIcons.More, stringResource(R.string.trash_row_actions, title),
                onClick = { menuOpen = true }, size = Space.Row, iconSize = Space.Icon, enabled = enabled)
            AppMenu(expanded = menuOpen && enabled, onDismissRequest = { menuOpen = false }) {
                AppMenuItem(restoreLabel, AppIcons.Check) {
                    menuOpen = false
                    onRestore()
                }
                AppMenuDivider()
                AppMenuItem(stringResource(R.string.trash_purge), AppIcons.Trash, destructive = true) {
                    menuOpen = false
                    onPurge()
                }
            }
        }
    }
}

/** 删除时间 → `MM-dd HH:mm`（跨年才带年份）。 */
internal fun formatTrashDate(millis: Long?): String {
    if (millis == null) return "—"
    return runCatching {
        val calendar = java.util.Calendar.getInstance().apply { timeInMillis = millis }
        val now = java.util.Calendar.getInstance()
        val sameYear = calendar.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR)
        String.format(
            if (sameYear) "%02d-%02d %02d:%02d" else "%04d-%02d-%02d %02d:%02d",
            *(
                if (sameYear) {
                    arrayOf(
                        calendar.get(java.util.Calendar.MONTH) + 1,
                        calendar.get(java.util.Calendar.DAY_OF_MONTH),
                        calendar.get(java.util.Calendar.HOUR_OF_DAY),
                        calendar.get(java.util.Calendar.MINUTE),
                    )
                } else {
                    arrayOf(
                        calendar.get(java.util.Calendar.YEAR),
                        calendar.get(java.util.Calendar.MONTH) + 1,
                        calendar.get(java.util.Calendar.DAY_OF_MONTH),
                        calendar.get(java.util.Calendar.HOUR_OF_DAY),
                        calendar.get(java.util.Calendar.MINUTE),
                    )
                }
            ),
        )
    }.getOrDefault("—")
}
