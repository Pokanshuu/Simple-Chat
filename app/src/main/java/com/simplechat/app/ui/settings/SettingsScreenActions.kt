package com.simplechat.app.ui.settings

import java.io.File
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.foundation.layout.size
import com.simplechat.app.data.ChatRepository
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.simplechat.app.R
import com.simplechat.app.data.ImportMode
import com.simplechat.app.data.Res
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.data.userMessage
import com.simplechat.app.data.copyExportFile
import com.simplechat.app.data.copyExportFileToDescriptor
import com.simplechat.app.data.destinationSize
import com.simplechat.app.data.stageArchive
import com.simplechat.app.net.DeepSeekTts
import com.simplechat.app.ui.chat.SpeechVoice
import com.simplechat.app.ui.chat.loadSpeechVoices
import com.simplechat.app.ui.chat.rememberSpeechOutput
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.simplechat.app.ui.chat.SpeechOutputController

// 设置页的导出 / 导入动作与朗读状态接线（自 SettingsScreenParts1.kt 拆出）。

internal class SettingsScreenExport(
    private val context: Context,
    private val scope: CoroutineScope,
    private val repository: ChatRepository,
    val backupState: SettingsBackupStateController,
    private val archiveProgress: MutableStateFlow<Float?>,
    val importProgress: MutableStateFlow<Float?>,
) {
    /** 已生成、等待保存对话框确认的导出临时文件。 */
    var pendingArchive: File? = null
    /** 已拷入缓存、等待选择导入模式的备份文件。 */
    var pendingImport: File? = null
    /** DeepSeek 分享下载的临时文件（预览 / 导入期间保留）。 */
    var pendingShare: File? = null

    fun dispose() {
        pendingArchive?.delete(); pendingImport?.delete(); pendingShare?.delete()
    }

    fun savePreparedExport(uri: Uri?) {
        val staged = pendingArchive
        pendingArchive = null
        if (uri == null) {
            staged?.delete()
            archiveProgress.value = null
            backupState.clearMessage()
            return
        }
        scope.launch {
            backupState.startArchiveSave()
            archiveProgress.value = 0f
            var saved = false
            try {
                checkNotNull(staged) { Res.get(R.string.export_failed_short) }
                withContext(Dispatchers.IO) {
                    val resolver = context.contentResolver
                    val expected = staged.length()
                    fun destinationOk(): Boolean {
                        val size = destinationSize(resolver, uri)
                        // -1 = provider 不支持查询，只能信流写入的字节数。
                        return size < 0L || size == expected
                    }
                    copyExportFile(
                        staged,
                        openDestination = {
                            resolver.openOutputStream(uri, "wt")
                                ?: error(Res.get(R.string.error_write_failed))
                        },
                        onProgress = { archiveProgress.value = it },
                    )
                    if (!destinationOk()) {
                        /*
                         * 0 字节目标：容器（鸿蒙 / 卓易通）里的 DocumentsProvider 把流内容丢了。
                         * 换原生 FD 再写一次；仍然对不上就明确报错，别再说"已导出"。
                         */
                        copyExportFileToDescriptor(resolver, uri, staged) { archiveProgress.value = it }
                        if (!destinationOk()) {
                            DocumentsContract.deleteDocument(resolver, uri)
                            error(Res.get(R.string.export_verify_failed))
                        }
                    }
                }
                saved = true
                backupState.setMessage(Res.get(R.string.export_done))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                backupState.setMessage(Res.get(R.string.export_failed, error.userMessage()))
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    staged?.delete()
                    if (!saved) runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
                }
                backupState.finishArchiveSave()
                archiveProgress.value = null
            }
        }
    }

    fun prepareExport(extension: String, launch: (String) -> Unit, prefix: String = "simplechat-", datePattern: String = "yyyyMMdd-HHmm", generate: suspend (File) -> Unit) {
        if (archiveProgress.value != null || importProgress.value != null || backupState.importReading) return
        backupState.beginExportPrepare()
        archiveProgress.value = 0f
        scope.launch {
            var staged: File? = null
            try {
                val target = File.createTempFile("prepared-export-", ".$extension", context.cacheDir)
                staged = target
                withContext(Dispatchers.IO) {
                    generate(target)
                    check(target.length() > 0) { Res.get(R.string.export_failed_short) }
                }
                pendingArchive = target
                val stamp = SimpleDateFormat(datePattern, Locale.US).format(Date())
                launch("$prefix$stamp.$extension")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                pendingArchive = null
                archiveProgress.value = null
                backupState.setMessage(Res.get(R.string.export_failed, error.userMessage()))
            } finally {
                if (pendingArchive !== staged) withContext(NonCancellable + Dispatchers.IO) { staged?.delete() }
            }
        }
    }

    fun startExport(launch: (String) -> Unit) = prepareExport("json", launch) { file ->
        repository.exportBackup(file, onProgress = { archiveProgress.value = it })
    }

    fun startReportExport(launch: (String) -> Unit) = prepareExport("json", launch) { file ->
        val report = repository.lastImportReportFile()
            ?: error(Res.get(R.string.import_report_missing))
        report.inputStream().use { input -> file.outputStream().use { input.copyTo(it) } }
        archiveProgress.value = 1f
    }

    fun startArchiveExport(launch: (String) -> Unit) = prepareExport("zip", launch) { file ->
        stageArchive(file) { repository.exportArchive(it) { p -> archiveProgress.value = p } }
    }

    fun startDeepSeekExport(launch: (String) -> Unit) = prepareExport("zip", launch, prefix = "deepseek_data-", datePattern = "yyyy-MM-dd") { file ->
        repository.exportDeepSeekArchive(file) { p -> archiveProgress.value = p }
        java.util.zip.ZipFile(file).use { zip ->
            check(zip.entries().asSequence().firstOrNull()?.name == "manifest.json")
            check(zip.getEntry("chat_session_index.json") != null && zip.getEntry("user.json") == null)
        }
    }

    /** 把 SAF 选中的备份流式拷进缓存文件，然后请调用方切到导入模式对话框。 */
    fun importFromUri(uri: Uri?, onDialog: (SettingsDialog?) -> Unit) {
        if (uri == null) return
        scope.launch {
            /*
             * **流式**落到缓存文件，不再整包读进内存。
             *
             * 实测一份 228MB 的 DeepSeek 导出包：`readBytes()` 会直接 OOM，
             * 或者卡到用户以为"点了没反应"。这里改成按块拷贝 —— 内存占用是常量，
             * 之后 `ZipFile` 直接按中央目录读这个文件。
             */
            backupState.beginImport()
            var staged: File? = null
            var errorMessage: String? = null
            try {
                val file = withContext(Dispatchers.IO) {
                    val target = File.createTempFile("import-", ".bak", context.cacheDir)
                    staged = target
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        target.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                            }
                        }
                    } ?: error(Res.get(R.string.import_read_failed))
                    check(target.length() > 0L) { Res.get(R.string.import_read_failed) }
                    target
                }
                pendingImport = file
                onDialog(SettingsDialog.ImportMode)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                errorMessage = Res.get(R.string.error_import_failed, error.userMessage())
            } finally {
                if (pendingImport !== staged) withContext(NonCancellable + Dispatchers.IO) { staged?.delete() }
                backupState.finishImport(error = errorMessage)
            }
        }
    }

    /** 统一包一层导入反馈：busy 检查 + 开始/结束 + 失败提示。 */
    fun runShareImport(action: suspend () -> Unit) {
        if (backupState.importReading || importProgress.value != null || archiveProgress.value != null) return
        backupState.beginImport()
        scope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                backupState.setMessage(Res.get(R.string.error_import_failed, error.userMessage()))
            } finally {
                backupState.finishImport()
            }
        }
    }
}

/** 设置页朗读相关状态（音色清单、官方 TTS 配置与试听控制器）。 */
internal class SettingsSpeechState(
    val speaker: SpeechOutputController,
    val voices: List<SpeechVoice>?,
    val officialVoices: List<SpeechVoice>,
    val officialConfig: DeepSeekTts.Config?,
)

/**
 * 朗读音色清单、官方 TTS 配置与试听控制器的接线（自 SettingsScreen 原样抽出）。
 *
 * - 清单要**临时起一个 TTS 引擎**才拿得到（见 loadSpeechVoices），所以只在进二级页时读一次；
 * - [SettingsSpeechState.speaker] 只用于「试听」与选完顺手念一句，不参与对话页的朗读。
 */
@Composable
internal fun rememberSettingsSpeechState(
    stored: StoredSettings,
    page: SettingsPage,
    feedback: SettingsFeedbackStateController,
): SettingsSpeechState {
    val context = LocalContext.current
    /*
     * 朗读音色。
     *
     * - 清单要**临时起一个 TTS 引擎**才拿得到（见 loadSpeechVoices），所以只在
     *   进二级页时读一次，读到就缓存到页面关闭；
     * - [speaker] 只用于「试听」与选完顺手念一句，不参与对话页的朗读。
     */
    var speechVoices by remember { mutableStateOf<List<SpeechVoice>?>(null) }

    /*
     * DeepSeek 官方 TTS（/v1/tools/tts，音色 stella / tide）。
     *
     * 只在「服务商 = DeepSeek 官方 + Base URL 指向官方域 + Key 已填」时可用 ——
     * 那个端点是官方域专有的。可用时列在音色页最前面；不可用时整块不出现，
     * 只留一句说明（不支持的 API 不做入口，也不在点了之后才报错）。
     */
    val officialTtsConfig = remember(stored.providerId, stored.apiKey) {
        if (DeepSeekTts.isOfficialTtsVoiceAvailable(stored.providerId, stored.apiKey)) {
            DeepSeekTts.Config(stored.apiKey)
        } else {
            null
        }
    }
    val officialVoices = remember(officialTtsConfig) {
        if (officialTtsConfig == null) {
            emptyList()
        } else {
            DeepSeekTts.Voice.entries.map { voice ->
                SpeechVoice(
                    name = DeepSeekTts.storageNameOf(voice.id),
                    label = Res.get(voice.labelRes),
                    // 官方合成走网络（不是设备引擎），标"需联网"符合用户预期
                    needsNetwork = true,
                )
            }
        }
    }

    val speaker = rememberSpeechOutput(
        stored.ttsVoiceName,
        officialTtsConfig,
        stored.voiceApi,
        stored.apiKey,
        stored.baseUrl,
    )
    /** 朗读相关的报错（引擎缺失 / 合成失败）归 Kotlin `SettingsFeedbackStateController`；显示在音色页说明位置。 */
    LaunchedEffect(speaker.error) {
        speaker.error?.let {
            feedback.showSpeechError(it)
            speaker.consumeError()
        }
    }
    /*
     * 只要有新的播放开始，就把上一次的报错收掉（保底）。
     *
     * 音色行的回调里已经清了，这条兜的是"别处发起的播放"：自动朗读、
     * 从聊天页切回来、或点了「停止」之后再试听。失败路径会重新写一次 error，
     * 所以这里清掉不会把真错误吞掉。
     */
    LaunchedEffect(speaker.speakingId) {
        if (speaker.speakingId != null) feedback.clearSpeechError()
    }
    LaunchedEffect(stored.readAloudEnabled) {
        if (!stored.readAloudEnabled) {
            speaker.stop()
            feedback.clearSpeechError()
        }
    }
    LaunchedEffect(page, stored.readAloudEnabled) {
        if (stored.readAloudEnabled && page == SettingsPage.VOICE && speechVoices == null) {
            feedback.clearSpeechError()
            /*
             * 加超时兜底：个别设备的 TTS 引擎初始化回调可能**永远不来**
             * （引擎被禁用 / 服务被冻结）。不设限的话这一页会永远停在「正在读取…」，
             * 而用户完全不知道该怎么办。超时按"没有可用引擎"处理，至少给一句提示。
             */
            speechVoices = withTimeoutOrNull(TtsVoiceLoadTimeoutMs) {
                loadSpeechVoices(context)
            } ?: emptyList()
        }
    }
    return SettingsSpeechState(speaker, speechVoices, officialVoices, officialTtsConfig)
}
