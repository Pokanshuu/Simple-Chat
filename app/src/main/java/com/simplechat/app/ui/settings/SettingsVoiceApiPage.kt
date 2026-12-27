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
internal fun VoiceApiPage(
    stored: StoredSettings,
    store: SettingsStore,
) {
    val config = stored.voiceApi
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableIntStateOf(0) }

    fun save(updated: com.simplechat.app.data.VoiceApiConfig) {
        scope.launch { runCatching { store.setVoiceApi(updated) } }
    }

    SettingsCard {
        SettingsSwitchRow(
            label = stringResource(R.string.tts_third_party_enable),
            checked = config.enabled,
            onCheckedChange = { save(config.copy(enabled = it)) },
        )
    }
    if (!config.enabled) return

    SettingsSectionLabel(stringResource(R.string.service_connection))
    SettingsCard {
        val preset = com.simplechat.app.data.VoiceApiConfig.qwenDashScopePreset()
        val presetApplied = config.baseUrl == preset.baseUrl && config.adapter == preset.adapter && config.model == preset.model
        if (!presetApplied) {
            SettingsActionRow(
                label = stringResource(R.string.tts_third_party_preset_qwen),
                hint = stringResource(R.string.tts_third_party_preset_qwen_hint),
                onClick = {
                    save(config.copy(baseUrl = preset.baseUrl, adapter = preset.adapter, model = preset.model,
                        customVoices = config.customVoices + preset.customVoices.filterNot { it in config.allVoices },
                        voiceLabels = preset.voiceLabels + config.voiceLabels))
                },
            )
            RowDivider(inset = Space.Screen)
        }
        /*
         * 协议放最前面：它决定端点路径、请求体结构和内置音色表。
         * 以前只能靠「填入千问预设」间接切换，配别的服务商时根本改不了。
         */
        SettingsNavRow(
            icon = null,
            label = stringResource(R.string.tts_third_party_adapter),
            value = com.simplechat.app.data.VoiceCatalog.adapterLabel(config.adapter),
            onClick = { dialog = 5 },
        )
        RowDivider(inset = Space.Screen)
        SettingsNavRow(
            icon = null,
            label = "Base URL",
            value = config.baseUrl.ifBlank { stringResource(R.string.value_follow_system) },
            onClick = { dialog = 1 },
        )
        RowDivider(inset = Space.Screen)
        SettingsNavRow(
            icon = null,
            label = stringResource(R.string.tts_third_party_model),
            value = config.model,
            onClick = { dialog = 2 },
        )
    }

    SettingsSectionLabel(stringResource(R.string.settings_group_auth))
    SettingsCard {
        SettingsSwitchRow(
            label = stringResource(R.string.tts_third_party_reuse_key),
            checked = config.reuseChatKey,
            onCheckedChange = { save(config.copy(reuseChatKey = it)) },
        )
        if (!config.reuseChatKey) {
            RowDivider(inset = Space.Screen)
            SettingsActionRow(
                label = stringResource(R.string.tts_third_party_key),
                hint = if (config.apiKeyEncrypted.isBlank()) {
                    stringResource(R.string.service_key_missing)
                } else {
                    stringResource(R.string.api_profile_key_saved)
                },
                onClick = { dialog = 3 },
            )
        }
    }

    SettingsSectionLabel(stringResource(R.string.tts_third_party_voices))

    SettingsCard {
        /*
         * 内置清单：点一下就按当前协议把音色全加进来。
         *
         * 这是「不用记 id」的主路径 —— 大多数人不需要知道 Cherry 是谁，
         * 只需要有人把可选的东西摆出来。
         */
        val missing = com.simplechat.app.data.VoiceCatalog.builtIn(config.adapter).count { it.id !in config.allVoices }
        if (missing > 0) {
            SettingsActionRow(
                label = stringResource(R.string.tts_third_party_built_in, missing),
                hint = stringResource(R.string.tts_third_party_built_in_hint),
                onClick = { save(com.simplechat.app.data.VoiceApiConfig.withBuiltInVoices(config)) },
            )
            RowDivider(inset = Space.Screen)
        }
        SettingsActionRow(
            label = stringResource(R.string.tts_third_party_add_voice),
            hint = stringResource(R.string.tts_third_party_voice_custom_hint),
            onClick = { dialog = 4 },
        )
        if (config.allVoices.isNotEmpty()) {
            config.allVoices.forEach { voiceId ->
                RowDivider(inset = Space.Screen)
                val label = config.labelOf(voiceId)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = Space.Row)
                        .padding(horizontal = Space.Screen, vertical = Space.RowPadY),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        /*
                         * 别名和 id 不同时把 id 放在下面一行：排查时能对上服务端文档，
                         * 平时又不占视觉。同一个串就不重复显示了。
                         */
                        if (label != voiceId) {
                            Text(
                                text = voiceId,
                                style = MaterialTheme.typography.labelSmall,
                                color = LocalChatColors.current.placeholder,
                            )
                        }
                    }
                    SimpleDialogTextAction(
                        text = stringResource(R.string.fonts_remove),
                        ink = LocalChatColors.current.danger,
                        onClick = {
                            save(
                                config.copy(
                                    customVoices = config.customVoices - voiceId,
                                    voices = config.voices - voiceId,
                                    voiceLabels = config.voiceLabels - voiceId,
                                ),
                            )
                        },
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }

    Text(
        text = stringResource(R.string.tts_third_party_note),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.settingsSectionGrid(),
    )

    when (dialog) {
        1 -> TextInputDialog(
            title = "Base URL",
            initial = config.baseUrl,
            placeholder = "https://api.example.com",
            onDismiss = { dialog = 0 },
            onConfirm = { value ->
                dialog = 0
                save(config.copy(baseUrl = value.trim()))
            },
        )
        2 -> TextInputDialog(
            title = stringResource(R.string.tts_third_party_model),
            initial = config.model,
            placeholder = "tts-1",
            onDismiss = { dialog = 0 },
            onConfirm = { value ->
                dialog = 0
                save(config.copy(model = value.trim().ifBlank { "tts-1" }))
            },
        )
        3 -> TextInputDialog(
            title = stringResource(R.string.tts_third_party_key),
            initial = "",
            placeholder = "sk-…",
            onDismiss = { dialog = 0 },
            onConfirm = { value ->
                dialog = 0
                val trimmed = value.trim()
                if (trimmed.isNotEmpty()) {
                    val encrypted = runCatching { store.encryptServiceKey(trimmed) }.getOrNull()
                    if (encrypted != null) save(config.copy(apiKeyEncrypted = encrypted))
                }
            },
        )
        4 -> VoiceEntryDialog(
            title = stringResource(R.string.tts_third_party_add_voice),
            onDismiss = { dialog = 0 },
            onConfirm = { voiceId, displayName ->
                dialog = 0
                val id = voiceId.trim()
                val name = displayName.trim()
                if (id.isNotEmpty()) {
                    save(
                        config.copy(
                            customVoices = (config.customVoices + id).distinct(),
                            // 手填的 id 一定是"用户自己加的"，从服务端缓存里摘掉，
                            // 免得下次刷新清单时又被当成"服务端给的"删不掉
                            voices = config.voices - id,
                            voiceLabels = if (name.isEmpty()) {
                                config.voiceLabels - id
                            } else {
                                config.voiceLabels + (id to name)
                            },
                        ),
                    )
                }
            },
        )
        5 -> ChoiceDialog(
            title = stringResource(R.string.tts_third_party_adapter),
            options = listOf(
                com.simplechat.app.data.VoiceApiConfig.AdapterDashScope to
                    com.simplechat.app.data.VoiceCatalog.adapterLabel(
                        com.simplechat.app.data.VoiceApiConfig.AdapterDashScope,
                    ),
                com.simplechat.app.data.VoiceApiConfig.AdapterOpenAi to
                    com.simplechat.app.data.VoiceCatalog.adapterLabel(
                        com.simplechat.app.data.VoiceApiConfig.AdapterOpenAi,
                    ),
            ),
            // 原本这里的私有 ChoiceDialog 重载已合并到泛型版：没有预选项，
            // 选中标记全灭（和旧版观感一致），单选语义由 Role.RadioButton 提供。
            selected = null,
            onDismiss = { dialog = 0 },
            onSelect = { adapter ->
                dialog = 0
                save(config.copy(adapter = adapter))
            },
        )
    }
}
// ══════════════════════════════════════════════════════════
//  回收站
// ══════════════════════════════════════════════════════════

/**
 * 回收站：被删除的会话保留 15 天，可恢复或彻底删除。
 *
 * 设计参照本机 `dsh-session-delete` 插件：删除不是 `rm`，而是打标记移入回收站；
 * 恢复只是清掉标记，消息与附件原样回来。超过 [TRASH_RETENTION_DAYS] 天由启动时的
 * 自动清理真删（见 `ChatRepository.purgeExpiredTrash`）。
 */
