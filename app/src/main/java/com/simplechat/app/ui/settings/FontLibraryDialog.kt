package com.simplechat.app.ui.settings

import android.content.Context
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.simplechat.app.R
import com.simplechat.app.data.FontFiles
import com.simplechat.app.data.FontSlot
import com.simplechat.app.data.ImportedFont
import com.simplechat.app.data.SettingsStore
import com.simplechat.app.ui.common.AppConfirmDialog
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.GlassDialogCard
import com.simplechat.app.ui.common.IconCircleButton
import com.simplechat.app.ui.common.Space
import com.simplechat.app.ui.common.rememberDialogMotion
import com.simplechat.app.ui.theme.forgetFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 已导入字体库弹窗。
 *
 * Liquid：底卡换成共用玻璃（`GlassDialogCard` + 进出场），删除 / 关闭圆钮继续用
 * 共享 `IconCircleButton`（自带 ControlGlass 按压）；删除确认弹窗本来就是
 * `AppConfirmDialog`（Liquid 已玻璃化）。Simple 仍是原来的实色卡片与 Material 按钮。
 */
@Composable
internal fun FontLibraryDialog(fonts: List<ImportedFont>, store: SettingsStore, onRemove: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var remove by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<ImportedFont?>(null) }
    val motion = rememberDialogMotion()
    Dialog(
        onDismissRequest = { motion.run(onDismiss) },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        // 尺寸 / 内边距顺序与改造前一致：外层水平让位 + 最大高度交给 modifier，
        // 圆角与底色交给底卡；滚动与内容内边距仍在底卡之后。
        GlassDialogCard(
            motion = motion,
            modifier = Modifier.fillMaxWidth().padding(horizontal = Space.Screen).heightIn(max = 560.dp),
            contentModifier = Modifier.verticalScroll(rememberScrollState()).padding(Space.Card),
        ) {
            Text(stringResource(R.string.settings_custom_fonts), style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
            if (fonts.isEmpty()) Text(stringResource(R.string.fonts_empty_hint), style = androidx.compose.material3.MaterialTheme.typography.bodyMedium)
            fonts.forEach { font ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${font.displayName}\n${stringResource(R.string.fonts_preview_line)}", Modifier.weight(1f),
                        style = androidx.compose.material3.MaterialTheme.typography.bodyMedium)
                    IconCircleButton(AppIcons.Trash, stringResource(R.string.fonts_remove), { remove = font }, tint = com.simplechat.app.ui.theme.LocalChatColors.current.danger)
                }
            }
            IconCircleButton(AppIcons.Close, stringResource(R.string.action_close), { motion.run(onDismiss) })
        }
    }
    remove?.let { font ->
        AppConfirmDialog(
            title = stringResource(R.string.fonts_remove),
            message = font.displayName,
            confirmText = stringResource(R.string.action_delete),
            onDismiss = { remove = null },
            onConfirm = {
                remove = null
                scope.launch {
                    store.removeImportedFont(font.id)
                    onRemove(font.id)
                    withContext(Dispatchers.IO) { FontFiles.delete(context, font) }
                    forgetFontFamily(context, font)
                }
            },
        )
    }
}
