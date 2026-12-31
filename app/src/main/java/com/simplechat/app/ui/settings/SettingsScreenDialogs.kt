package com.simplechat.app.ui.settings

import java.io.File
import androidx.compose.foundation.layout.size
import com.simplechat.app.data.ChatRepository
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.simplechat.app.R
import com.simplechat.app.data.ApiKey
import com.simplechat.app.data.ImportMode
import com.simplechat.app.data.import.DeepSeekShare
import com.simplechat.app.data.Res
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.data.SettingsStore
import com.simplechat.app.data.ApiProfile
import com.simplechat.app.data.userMessage
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.ModelCapabilityOverride
import com.simplechat.app.net.ReasoningWire
import com.simplechat.app.net.ModelCatalog
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.ui.common.AppConfirmDialog
import com.simplechat.app.ui.chat.Preset
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

// 设置页的对话框分支（自 SettingsScreenParts1.kt 拆出；状态与回调仍由 SettingsScreen 持有）。

@Composable
internal fun SettingsDialogs(
    dialogBridge: SettingsDialogDelegate,
    stored: StoredSettings,
    onStoredChange: (StoredSettings) -> Unit,
    presets: List<Preset>,
    provider: ProviderKind,
    profileSettings: StoredSettings,
    store: SettingsStore,
    nav: SettingsNavController,
    scope: CoroutineScope,
    repository: ChatRepository,
    export: SettingsScreenExport,
    keyDialogValue: String,
    onKeyDialogValueChange: (String) -> Unit,
    updateProfile: (suspend () -> Unit) -> Unit,
    editProfile: ((ApiProfile) -> ApiProfile) -> Unit,
    openProfile: (ApiProfile) -> Unit,
) {
    var dialog: SettingsDialog? by dialogBridge
    val context = LocalContext.current
    // 先收进局部变量：dialog 是委托属性，直接 when(dialog) 无法智能转换
    val activeDialog = dialog
    when (activeDialog) {
        SettingsDialog.Provider -> ChoiceDialog(
            title = stringResource(R.string.label_provider),
            options = ProviderKind.entries.map { it to it.displayName },
            selected = provider,
            onDismiss = { dialog = null },
            onSelect = { picked ->
                dialog = null
                editProfile { if (it.providerId == picked.name) it else it.copy(providerId = picked.name, baseUrl = picked.defaultBaseUrl, modelId = picked.defaultModel, modelIds = emptyList(), modelContextWindows = emptyMap(), modelMetadata = emptyMap(), modelOverrides = emptyMap()) }
            },
        )

        // 新建配置已改为「点新建即创建并直达编辑页」（见 SettingsScreenParts1.createProfileAndOpen），
        // 不再经过本对话框；这里仍服务重命名与复制当前配置（复制需要先确认名称）。
        is SettingsDialog.ApiProfileName -> TextInputDialog(
            title = stringResource(if (activeDialog.profile != null) R.string.api_profile_rename
                else if (activeDialog.copyCurrent) R.string.api_profile_copy else R.string.api_profile_new),
            initial = activeDialog.profile?.name ?: if (activeDialog.copyCurrent)
                stored.apiProfiles.firstOrNull { it.id == stored.activeApiProfileId }?.name.orEmpty() +
                    stringResource(R.string.conversation_fork_suffix) else "",
            placeholder = stringResource(R.string.api_profile_name_hint),
            onDismiss = { dialog = null },
            onConfirm = { value ->
                if (value.isNotBlank()) {
                    dialog = null
                    updateProfile {
                        if (activeDialog.profile != null) store.renameApiProfile(activeDialog.profile.id, value)
                        else {
                            store.createApiProfile(value, activeDialog.copyCurrent)
                            val fresh = store.flow.first()
                            onStoredChange(fresh)
                            if (nav.page == SettingsPage.API_PROFILES) fresh.apiProfiles.firstOrNull { it.id == fresh.activeApiProfileId }?.let { openProfile(it) }
                        }
                    }
                }
            },
        )

        is SettingsDialog.DeleteApiProfile -> AppConfirmDialog(
            title = stringResource(R.string.api_profile_delete),
            message = stringResource(R.string.api_profile_delete_body, activeDialog.profile.name),
            confirmText = stringResource(R.string.action_delete),
            destructive = true,
            onDismiss = { dialog = null },
            onConfirm = { dialog = null; updateProfile { store.deleteApiProfile(activeDialog.profile.id) } },
        )

        SettingsDialog.BaseUrl -> TextInputDialog(
            title = "Base URL",
            initial = profileSettings.baseUrl.ifBlank { provider.defaultBaseUrl },
            placeholder = "https://api.deepseek.com",
            onDismiss = { dialog = null },
            onConfirm = { value ->
                dialog = null
                editProfile { if (it.baseUrl == value.trim()) it else it.copy(baseUrl = value.trim(), modelIds = emptyList(), modelContextWindows = emptyMap(), modelMetadata = emptyMap(), modelOverrides = emptyMap()) }
            },
        )

        SettingsDialog.Model -> {
            /*
             * 选项 = **这个端点拉到的模型**（落库的那份）在前，内置能力表补在后。
             *
             * 早先只读 `knownModels(provider)`：自定义服务商的内置目录是空的，
             * 于是「测试连接」显示"可用模型 45 个"、点开「模型」却什么都没有 ——
             * 拉取结果根本没进界面。
             */
            val models = ModelCatalog.pickerModels(provider, profileSettings.modelIds, profileSettings.modelContextWindows,
                profileSettings.modelMetadata, profileSettings.modelOverrides)
            ChoiceDialog(
                title = stringResource(R.string.api_flow_pick_model),
                options = models.map { it to it.displayName },
                selected = models.firstOrNull { it.id == profileSettings.modelId },
                emptyHint = stringResource(R.string.api_flow_model_empty),
                extraAction = stringResource(R.string.api_model_manual) to {
                    dialog = SettingsDialog.ModelManual
                },
                onDismiss = { dialog = null },
                onSelect = { picked ->
                    dialog = null
                    editProfile { it.copy(modelId = picked.id) }
                },
            )
        }

        SettingsDialog.ModelManual -> TextInputDialog(
            title = stringResource(R.string.api_model_manual),
            initial = profileSettings.modelId,
            // 例子用**当前服务商的默认模型**：用户照抄一个多半就是能用的
            placeholder = provider.defaultModel.ifBlank { ProviderKind.DEEPSEEK.defaultModel },
            onDismiss = { dialog = null },
            onConfirm = { value ->
                dialog = null
                val id = value.trim()
                // 空值等于"没选"，不要拿它覆盖已选模型
                if (id.isNotEmpty()) editProfile { it.copy(modelId = id) }
            },
        )

        SettingsDialog.ModelCapabilities -> {
            val automatic = ModelCatalog.find(provider, profileSettings.modelId,
                profileSettings.modelContextWindows, profileSettings.modelMetadata)
            val manual = profileSettings.modelOverrides[profileSettings.modelId] ?: ModelCapabilityOverride()
            val auto = stringResource(R.string.api_model_automatic)
            val fields = listOf(
                ModelCapabilityField.VISION to "${stringResource(R.string.api_model_vision)} · ${capabilityLabel(manual.vision, automatic.supportsVision)}",
                ModelCapabilityField.THINKING to "${stringResource(R.string.api_model_thinking)} · ${capabilityLabel(manual.thinking, automatic.supportsThinking)}",
                ModelCapabilityField.CONTEXT to "${stringResource(R.string.api_model_context)} · " +
                    (manual.contextWindow?.toString() ?: stringResource(R.string.api_model_auto_window, automatic.contextWindow)),
            ) + if (profileSettings.resolvedApiStyle == ApiStyle.OPENAI) {
                listOf(ModelCapabilityField.WIRE to "${stringResource(R.string.api_model_wire)} · ${manual.reasoningWire?.let(::reasoningWireLabel) ?: auto}")
            } else emptyList()
            ChoiceDialog(
                title = stringResource(R.string.api_flow_model_params),
                options = fields,
                selected = null,
                onDismiss = { dialog = null },
                onSelect = { dialog = SettingsDialog.ModelCapability(it) },
            )
        }

        is SettingsDialog.ModelCapability -> {
            val id = profileSettings.modelId
            val title = stringResource(activeDialog.field.label)
            val manual = profileSettings.modelOverrides[id] ?: ModelCapabilityOverride()
            val automatic = ModelCatalog.find(provider, id, profileSettings.modelContextWindows, profileSettings.modelMetadata)
            val auto = stringResource(R.string.api_model_automatic)
            fun save(change: (ModelCapabilityOverride) -> ModelCapabilityOverride) {
                editProfile { profile ->
                    val next = change(profile.modelOverrides[id] ?: ModelCapabilityOverride())
                    val updated = if (next == ModelCapabilityOverride()) profile.modelOverrides - id
                        else profile.modelOverrides + (id to next)
                    profile.copy(modelOverrides = updated)
                }
                dialog = SettingsDialog.ModelCapabilities
            }
            val back = { dialog = SettingsDialog.ModelCapabilities }
            when (activeDialog.field) {
                ModelCapabilityField.CONTEXT -> {
                    val invalid = stringResource(R.string.api_model_invalid_window)
                    TextInputDialog(
                        title = title,
                        initial = manual.contextWindow?.toString().orEmpty(),
                        placeholder = stringResource(R.string.api_model_auto_window, automatic.contextWindow),
                        onDismiss = back,
                        validate = { raw -> if (raw.isBlank() || (raw.trim().toIntOrNull() ?: 0) > 0) null else invalid },
                        onConfirm = { raw -> save { it.copy(contextWindow = raw.trim().toIntOrNull()) } },
                    )
                }
                ModelCapabilityField.WIRE -> ChoiceDialog(
                    title = title,
                    options = listOf(null to auto) + ReasoningWire.entries.map { it to reasoningWireLabel(it) },
                    selected = manual.reasoningWire,
                    onDismiss = back,
                    onSelect = { value -> save { it.copy(reasoningWire = value) } },
                )
                ModelCapabilityField.VISION, ModelCapabilityField.THINKING -> {
                    val vision = activeDialog.field == ModelCapabilityField.VISION
                    ChoiceDialog(
                        title = title,
                        options = listOf(null to auto, true to stringResource(R.string.api_model_enabled),
                            false to stringResource(R.string.api_model_disabled)),
                        selected = if (vision) manual.vision else manual.thinking,
                        onDismiss = back,
                        onSelect = { value -> save { if (vision) it.copy(vision = value) else it.copy(thinking = value) } },
                    )
                }
            }
        }

        SettingsDialog.ApiKey -> TextInputDialog(
            title = "API Key",
            initial = keyDialogValue,
            placeholder = "sk-…",
            secret = true,
            /*
             * 粘进来的东西经常带换行、空格，甚至整段中文占位符。HTTP 头只接受可见 ASCII，
             * 不拦的话错误会以 `Unexpected char 0x4f55 at 8 in Authorization value`
             * 的形式出现在对话里 —— 用户完全看不懂（见 `ApiKey`）。
             */
            validate = { raw ->
                val clean = ApiKey.normalize(raw)
                val illegal = ApiKey.firstIllegalChar(clean)
                if (illegal == null) {
                    null
                } else {
                    Res.get(
                        R.string.api_key_illegal_chars,
                        "0x%04x".format(illegal.code),
                    )
                }
            },
            onDismiss = { dialog = null; onKeyDialogValueChange("") },
            onConfirm = { value ->
                dialog = null
                onKeyDialogValueChange("")
                editProfile { it.copy(apiKeyEncrypted = if (ApiKey.normalize(value).isEmpty()) "" else store.encryptServiceKey(value), modelIds = emptyList(), modelContextWindows = emptyMap(), modelMetadata = emptyMap()) }
            },
        )

        SettingsDialog.ApiStyle -> ChoiceDialog(
            title = stringResource(R.string.api_flow_protocol),
            options = ApiStylePreference.entries.map { it to stringResource(it.labelRes) },
            selected = ApiStylePreference.fromId(profileSettings.apiStyleId),
            onDismiss = { dialog = null },
            onSelect = { picked ->
                dialog = null
                editProfile { if (it.apiStyleId == picked.name) it else it.copy(apiStyleId = picked.name, modelIds = emptyList(), modelContextWindows = emptyMap(), modelMetadata = emptyMap()) }
            },
        )

        SettingsDialog.Location -> TextInputDialog(
            title = stringResource(R.string.settings_location),
            initial = stored.locationRegion,
            // 占位符要给出**可照抄的例子**，而不是复述"这是干什么用的"
            placeholder = stringResource(R.string.settings_location_placeholder),
            onDismiss = { dialog = null },
            onConfirm = { value ->
                dialog = null
                scope.launch { store.setLocationRegion(value) }
            },
        )

        SettingsDialog.DeleteAll -> AppConfirmDialog(
            title = stringResource(R.string.settings_delete_all_title),
            message = stringResource(R.string.settings_delete_all_body),
            confirmText = stringResource(R.string.settings_delete_all_confirm),
            destructive = true,
            onDismiss = { dialog = null },
            onConfirm = {
                dialog = null
                scope.launch {
                    val outcome = runCatching { repository.deleteAllConversations() }
                    export.backupState.setMessage(outcome.fold(
                        onSuccess = { Res.get(R.string.settings_delete_all_done) },
                        onFailure = { Res.get(R.string.error_delete_failed, it.userMessage()) },
                    ))
                }
            },
        )

        SettingsDialog.DeepSeekShareLink -> TextInputDialog(
            title = stringResource(R.string.deepseek_share_import),
            initial = "",
            placeholder = "https://chat.deepseek.com/share/…",
            onDismiss = { dialog = null },
            validate = { link ->
                if (DeepSeekShare.idFromLink(link) == null) Res.get(R.string.deepseek_share_invalid_link) else null
            },
            onConfirm = { link ->
                DeepSeekShare.idFromLink(link)?.let { id ->
                    dialog = null
                    export.runShareImport {
                        val staged = withContext(Dispatchers.IO) {
                            File.createTempFile("deepseek-share-", ".json", context.cacheDir)
                        }
                        export.pendingShare = staged
                        try {
                            DeepSeekShare.download(id, staged) { fraction ->
                                export.importProgress.value = fraction.coerceIn(0f, 1f)
                            }
                            val preview = withContext(Dispatchers.IO) {
                                repository.previewDeepSeekShare(staged, id, Res.get(R.string.deepseek_share_default_title))
                            }
                            dialog = SettingsDialog.DeepSeekSharePreview(staged, preview)
                        } catch (error: Throwable) {
                            export.pendingShare = null
                            staged.delete()
                            throw error
                        } finally {
                            export.importProgress.value = null
                        }
                    }
                }
            },
        )

        is SettingsDialog.DeepSeekSharePreview -> {
            AppConfirmDialog(
                title = stringResource(R.string.deepseek_share_preview),
                message = stringResource(
                    R.string.deepseek_share_preview_body,
                    activeDialog.preview.title,
                    activeDialog.preview.messages,
                    activeDialog.preview.attachments,
                    activeDialog.preview.excerpt,
                ),
                confirmText = stringResource(R.string.deepseek_share_confirm),
                onDismiss = {
                    dialog = null
                    if (export.pendingShare === activeDialog.file) export.pendingShare = null
                    activeDialog.file.delete()
                },
                onConfirm = {
                    dialog = null
                    if (export.pendingShare === activeDialog.file) export.pendingShare = null
                    export.runShareImport {
                        export.importProgress.value = 0f
                        try {
                            export.backupState.setMessage(withContext(Dispatchers.IO) {
                                repository.importDeepSeekShare(
                                    activeDialog.preview.stream,
                                ) { fraction -> export.importProgress.value = fraction.coerceIn(0f, 1f) }
                            })
                        } finally {
                            export.importProgress.value = null
                            withContext(NonCancellable + Dispatchers.IO) { activeDialog.file.delete() }
                        }
                    }
                },
            )
        }

        SettingsDialog.ImportMode -> ChoiceDialog(
            title = stringResource(R.string.import_mode_title),
            options = listOf(
                ImportMode.MERGE to stringResource(R.string.import_mode_merge),
                ImportMode.REPLACE_SAME to stringResource(R.string.import_mode_replace_same),
                ImportMode.RENAME to stringResource(R.string.import_mode_rename),
            ),
            selected = null,
            onDismiss = {
                dialog = null
                export.pendingImport?.delete()
                export.pendingImport = null
            },
            onSelect = { mode ->
                dialog = null
                val file = export.pendingImport
                export.pendingImport = null
                if (file == null) return@ChoiceDialog
                scope.launch {
                    export.backupState.setMessage(Res.get(R.string.import_working))
                    export.importProgress.value = 0f
                    // 认得三种备份：本应用的 JSON / ZIP、Chatbox 的 ZIP / JSON、DeepSeek 导出
                    try {
                        withContext(Dispatchers.IO) {
                            val (_, summary) = repository.importExternal(file, context.cacheDir, mode) { p ->
                                // 回调来自 IO 线程：StateFlow 是线程安全的，界面侧 collectAsState 收。
                                // 0 就先不给 —— 停在 0% 看着像卡死，等真有进展再显示百分比
                                export.importProgress.value = p.coerceIn(0f, 1f)
                            }
                            export.backupState.setMessage(summary)
                        }
                    } catch (error: CancellationException) { throw error }
                    catch (error: Exception) { export.backupState.setMessage(Res.get(R.string.error_import_failed, error.userMessage())) }
                    finally {
                        export.importProgress.value = null
                        withContext(NonCancellable + Dispatchers.IO) { file.delete() }
                    }
                }
            },
        )

        is SettingsDialog.PresetEditor -> PresetEditorDialog(
            initial = activeDialog.preset,
            onDismiss = { dialog = null },
            onConfirm = { name, content ->
                val target = activeDialog.preset
                dialog = null
                scope.launch {
                    repository.upsertPreset(
                        preset = Preset(
                            id = target?.id ?: UUID.randomUUID().toString(),
                            name = name,
                            content = content,
                        ),
                        // 新建排在末尾；编辑保持原有位置
                        order = target?.let { presets.indexOfFirst { p -> p.id == it.id } }
                            ?.takeIf { it >= 0 }
                            ?: presets.size,
                    )
                }
            },
        )

        is SettingsDialog.DeletePreset -> AppConfirmDialog(
            title = stringResource(R.string.preset_delete_title, activeDialog.preset.name),
            message = stringResource(R.string.preset_delete_body),
            confirmText = stringResource(R.string.action_delete),
            destructive = true,
            onDismiss = { dialog = null },
            onConfirm = {
                val id = activeDialog.preset.id
                dialog = null
                scope.launch {
                    repository.deletePreset(id)
                    // 记一张墓碑：内置预设下次启动对账时不再插回来（docs/47）。
                    store.markPresetRemoved(id)
                }
            },
        )

        null -> Unit
    }
}
