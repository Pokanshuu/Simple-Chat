package com.simplechat.app.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.simplechat.app.ui.common.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.simplechat.app.R
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.AppSwitch
import com.simplechat.app.ui.common.controlPalette
import com.simplechat.app.ui.common.GlassActionButton
import com.simplechat.app.ui.common.GlassDialogCard
import com.simplechat.app.ui.common.IconCircleButton
import com.simplechat.app.ui.common.SelectionCheckIcon
import com.simplechat.app.ui.common.SoftShape
import com.simplechat.app.ui.common.neutralPressFeedback
import com.simplechat.app.ui.common.rememberDialogMotion
import dev.simpleui.android.simpleRowClick
import dev.simpleui.android.SimpleCheckbox
import dev.simpleui.android.SimpleSettingsRowDivider
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.rememberGlassPlate
import dev.simpleui.android.LocalLiquidSettings
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.SurfaceRole
import dev.simpleui.android.VisualStyle
import dev.simpleui.android.controlPress
import dev.simpleui.android.controlThumb
import dev.simpleui.android.liveWindowBackdrop
import dev.simpleui.android.rememberLiquidControlPress
import dev.simpleui.android.restingSurfaceClip
import dev.simpleui.android.styledSurface

@Composable
internal fun ShareCheck(checked: Boolean, enabled: Boolean, modifier: Modifier = Modifier) {
    val primary = MaterialTheme.colorScheme.primary
    val outline = MaterialTheme.colorScheme.outline.copy(alpha = if (enabled) 1f else .35f)
    Box(modifier.size(26.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            if (checked) drawCircle(primary)
            else drawCircle(outline, radius = size.minDimension / 2 - 1.dp.toPx(), style = Stroke(1.5.dp.toPx()))
        }
        if (checked) Icon(AppIcons.Check, null, tint = Color.White, modifier = Modifier.size(18.dp))
    }
}

/** Consume the child's DOWN so links, images and fold controls cannot act in multi-select mode. */
@Composable
internal fun ShareSelectableRow(
    group: MessageShareGroup, selected: Boolean, onToggle: () -> Unit, content: @Composable () -> Unit,
) {
    val toggle by rememberUpdatedState(onToggle)
    val enabled by rememberUpdatedState(group.available)
    val label = stringResource(R.string.share_group_select)
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
        role = Role.Checkbox
        this.selected = selected
        contentDescription = label
        if (!group.available) disabled()
        onClick { if (enabled) toggle(); enabled }
    }.pointerInput(group.id) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            down.consume()
            var dragged = false
            var multiple = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.size > 1) multiple = true
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) dragged = true
                if (change.changedToUpIgnoreConsumed()) {
                    // A consumed drag release cancels LazyColumn's fling. Only intercept taps;
                    // scrolling must receive its original UP to retain release velocity.
                    if (!dragged && !multiple) {
                        change.consume()
                        if (enabled && change.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) toggle()
                    }
                    break
                }
            }
        }
    }, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ShareCheck(selected, group.available, Modifier.padding(top = 8.dp))
        Box(Modifier.weight(1f)) { content() }
    }
}

@Composable
internal fun MessageShareTopBar(
    selection: MessageShareSelection,
    groups: List<MessageShareGroup>,
    onClose: () -> Unit,
    showClose: Boolean = true,
) {
    val available = groups.filter { it.available }
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    val press = rememberLiquidControlPress()
    val scene = LocalBackdropSource.current?.scene
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).clip(CircleShape)
                .then(
                    if (liquid) {
                        Modifier
                            .controlPress(press)
                            .then(if (press != null) Modifier.controlThumb(Color.Transparent, scene, press) else Modifier)
                            .semantics { role = Role.Button }
                            .simpleRowClick(MaterialTheme.colorScheme.onSurface, { selection.toggleAll(groups) })
                    } else {
                        Modifier.clickable { selection.toggleAll(groups) }
                    },
                )
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ShareCheck(available.isNotEmpty() && available.all { it.id in selection.selectedIds }, available.isNotEmpty())
            Text(stringResource(R.string.share_select_all), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        }
        if (showClose) IconCircleButton(AppIcons.Close, stringResource(R.string.share_exit), onClose)
    }
}

@Composable
internal fun MessageDeleteBottomBar(count: Int, onCancel: () -> Unit, onDelete: () -> Unit) {
    val colors = LocalChatColors.current
    if (LocalVisualStyle.current == VisualStyle.LIQUID) {
        // Liquid：与聊天页 / 收藏夹底部面板同族的实时玻璃底栏；两个动作是胶囊，
        // 危险操作静息保持危险色，按住才由 ControlGlass 转成玻璃。取样源是页面
        // 底部那条已有的 backdrop，底栏自己不入源、不产生自采样。
        val parent = LocalBackdropSource.current
        val plate = rememberGlassPlate()
        val scene = parent?.scene
        val fill = colors.card.copy(alpha = LocalLiquidSettings.current.fillPercent * .01f)
        val shape = RoundedCornerShape(SurfaceRole.PANEL.cornerDp.dp)
        CompositionLocalProvider(LocalBackdropSource provides (plate ?: parent)) {
            Column(
                Modifier.fillMaxWidth()
                    .liveWindowBackdrop(scene)
                    .restingSurfaceClip(shape, fill)
                    .styledSurface(fill, SurfaceRole.PANEL, scene, plate?.scene)
                    .navigationBarsPadding()
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // 删除多选勾的是**单条消息**（不是分享那边的"一组问答"），所以这里用"条"。
                Text(stringResource(R.string.share_selected_count_messages, count), style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    GlassActionButton(
                        text = stringResource(R.string.action_cancel),
                        onClick = onCancel,
                        modifier = Modifier.weight(1f),
                        container = null,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        minHeight = 48.dp, horizontalPadding = 16.dp, verticalPadding = 12.dp,
                    )
                    GlassActionButton(
                        text = stringResource(R.string.action_delete),
                        onClick = onDelete,
                        modifier = Modifier.weight(1f),
                        enabled = count > 0,
                        container = colors.danger,
                        contentColor = Color.White,
                        minHeight = 48.dp, horizontalPadding = 16.dp, verticalPadding = 12.dp,
                    )
                }
            }
        }
        return
    }
    Column(Modifier.fillMaxWidth().background(colors.card).navigationBarsPadding().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        // 删除多选勾的是**单条消息**（不是分享那边的"一组问答"），所以这里用"条"。
        Text(stringResource(R.string.share_selected_count_messages, count), style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GlassActionButton(
                text = stringResource(R.string.action_cancel),
                onClick = onCancel,
                modifier = Modifier.weight(1f),
                container = null,
                contentColor = MaterialTheme.colorScheme.onSurface,
                textStyle = MaterialTheme.typography.labelLarge,
                minHeight = 48.dp, horizontalPadding = 18.dp, verticalPadding = 13.dp,
            )
            GlassActionButton(
                text = stringResource(R.string.action_delete),
                onClick = onDelete,
                modifier = Modifier.weight(1f),
                enabled = count > 0,
                container = colors.danger,
                contentColor = Color.White,
                textStyle = MaterialTheme.typography.labelLarge,
                minHeight = 48.dp, horizontalPadding = 18.dp, verticalPadding = 13.dp,
            )
        }
    }
}

@Composable
internal fun MessageShareBottomBar(
    count: Int, busy: Boolean, hint: String?, onImage: () -> Unit, onMarkdown: () -> Unit,
    onCopy: () -> Unit, onShare: () -> Unit, modifier: Modifier = Modifier,
) {
    val colors = LocalChatColors.current
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    val body: @Composable ColumnScope.() -> Unit = {
        Text(stringResource(R.string.share_selected_count, count), style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            ShareAction(AppIcons.Image, stringResource(R.string.share_image), count > 0 && !busy, onImage)
            ShareAction(AppIcons.Download, stringResource(R.string.share_markdown), count > 0 && !busy, onMarkdown)
            ShareAction(AppIcons.Copy, stringResource(R.string.share_copy_text), count > 0 && !busy, onCopy)
            ShareAction(AppIcons.More, stringResource(R.string.share_more), count > 0 && !busy, onShare)
        }
        if (busy) { Spacer(Modifier.height(12.dp)); LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (hint != null) {
            Spacer(Modifier.height(10.dp))
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (!liquid) {
        Column(modifier.fillMaxWidth().background(colors.card)
            .navigationBarsPadding().padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally, content = body)
        return
    }
    // Liquid：玻璃底 + ControlGlass 动作。背景源来自调用页（聊天页底部的 backdrop），
    // 内部动作通过同一块 plate 取材质，按下形变不会把文字 / 子控件录进源里。
    val parent = LocalBackdropSource.current
    val plate = rememberGlassPlate()
    val scene = parent?.scene
    val fill = colors.card.copy(alpha = LocalLiquidSettings.current.fillPercent * .01f)
    val shape = RoundedCornerShape(SurfaceRole.PANEL.cornerDp.dp)
    CompositionLocalProvider(LocalBackdropSource provides (plate ?: parent)) {
        Column(
            modifier.fillMaxWidth()
                .liveWindowBackdrop(scene)
                .restingSurfaceClip(shape, fill)
                .styledSurface(fill, SurfaceRole.PANEL, scene, plate?.scene)
                .navigationBarsPadding().padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally, content = body,
        )
    }
}

@Composable
internal fun MessageShareImageOptions(
    mode: ShareImageMode,
    onModeChange: (ShareImageMode) -> Unit,
    hideBranding: Boolean,
    onHideBrandingChange: (Boolean) -> Unit,
    usePersonalizedStyle: Boolean,
    onUsePersonalizedStyleChange: (Boolean) -> Unit,
    personalizedHint: String? = null,
    wallpaperHint: String? = null,
    onDismiss: () -> Unit,
    onGenerate: (hideReasoning: Boolean) -> Unit,
) {
    val colors = LocalChatColors.current
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    // Reasoning requires an explicit opt-in each time the options open.
    var hideReasoning by remember { mutableStateOf(true) }
    val motion = rememberDialogMotion()
    Dialog(
        onDismissRequest = { motion.run(onDismiss) },
        properties = if (liquid) DialogProperties(decorFitsSystemWindows = false) else DialogProperties(),
    ) {
        // Liquid 走共用玻璃底卡 + 进出场；Simple 仍是原来的实色卡片与 Material 控件。
        GlassDialogCard(
            motion = motion,
            modifier = Modifier.fillMaxWidth(),
            contentModifier = Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
        ) {
            Text(stringResource(R.string.share_image_layout), style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(14.dp))
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ShareImageMode.entries.forEach { option ->
                    val selected = mode == option
                    val long = option == ShareImageMode.LONG
                    val interaction = remember { MutableInteractionSource() }
                    val rowModifier = Modifier.fillMaxWidth().clip(SoftShape)
                        .then(
                            if (liquid) {
                                Modifier.neutralPressFeedback(interaction, SoftShape, selected = selected)
                                    .selectable(
                                        selected, role = Role.RadioButton,
                                        interactionSource = interaction, indication = null,
                                        onClick = { if (!motion.closing) onModeChange(option) },
                                    )
                            } else {
                                Modifier.background(if (selected) colors.capsuleSelected else Color.Transparent)
                                    .selectable(selected, role = Role.RadioButton, onClick = { onModeChange(option) })
                            },
                        )
                        .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 10.dp)
                    Row(
                        rowModifier,
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // 两风格统一共享选择图标（仍是单选语义，由整行 selectable 承担）。
                        SelectionCheckIcon(selected = selected)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(stringResource(if (long) R.string.share_image_long else R.string.share_image_pages),
                                style = MaterialTheme.typography.titleSmall,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                            Text(stringResource(if (long) R.string.share_image_long_hint else R.string.share_image_pages_hint),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            SimpleSettingsRowDivider(
                color = colors.divider,
                inset = 0.dp,
                modifier = Modifier.padding(vertical = 8.dp),
            )
            ShareImageCheckbox(stringResource(R.string.share_image_use_personalized), usePersonalizedStyle) {
                if (!motion.closing) onUsePersonalizedStyleChange(it)
            }
            personalizedHint?.let {
                Text(
                    it,
                    modifier = Modifier.padding(horizontal = 34.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            wallpaperHint?.let {
                Text(
                    it,
                    modifier = Modifier.padding(horizontal = 34.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.warning,
                )
            }
            ShareImageCheckbox(stringResource(R.string.share_image_hide_branding), hideBranding) {
                if (!motion.closing) onHideBrandingChange(it)
            }
            ShareImageCheckbox(stringResource(R.string.share_image_hide_reasoning), hideReasoning) { hideReasoning = it }
            Spacer(Modifier.height(14.dp))
            // 生成 = 主色胶囊，按住转玻璃；取消 = 透明文字胶囊，按住才出现玻璃反馈。
            // Simple 与 Liquid 共用共享 SimpleGlassActionButton（App 仅给主题色/动效槽）。
            GlassActionButton(
                text = stringResource(R.string.share_image_generate),
                onClick = {
                    // 退场期间仍能改勾选；提交的是按下那一刻的推理开关。
                    val hide = hideReasoning
                    motion.run { onGenerate(hide) }
                },
                modifier = Modifier.fillMaxWidth(),
                container = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                textStyle = MaterialTheme.typography.titleSmall,
                minHeight = 48.dp, horizontalPadding = 18.dp, verticalPadding = 13.dp,
            )
            Spacer(Modifier.height(4.dp))
            GlassActionButton(
                text = stringResource(R.string.action_cancel),
                onClick = { motion.run(onDismiss) },
                modifier = Modifier.fillMaxWidth(),
                container = null,
                contentColor = MaterialTheme.colorScheme.onSurface,
                textStyle = MaterialTheme.typography.titleSmall,
                minHeight = 48.dp, horizontalPadding = 18.dp, verticalPadding = 13.dp,
            )
        }
    }
}

@Composable
private fun ShareImageCheckbox(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    if (LocalVisualStyle.current == VisualStyle.LIQUID) {
        // Liquid：全应用唯一的共享开关 AppSwitch + 整行可点（与设置开关行同一语义），
        // 行本身给中性按压反馈；Simple 仍是原来的 Material Checkbox。
        val interaction = remember { MutableInteractionSource() }
        Row(
            Modifier.fillMaxWidth().clip(SoftShape)
                .neutralPressFeedback(interaction, SoftShape)
                .toggleable(value = checked, role = Role.Switch, interactionSource = interaction, indication = null, onValueChange = onCheckedChange)
                .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AppSwitch(checked = checked, onCheckedChange = onCheckedChange)
            Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface)
        }
        return
    }
    Row(
        Modifier.fillMaxWidth().clip(SoftShape)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange)
            .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SimpleCheckbox(
            checked = checked,
            onCheckedChange = null,
            palette = controlPalette(),
            checkColor = MaterialTheme.colorScheme.onPrimary,
        )
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun RowScope.ShareAction(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = LocalChatColors.current
    if (LocalVisualStyle.current != VisualStyle.LIQUID) {
        Column(Modifier.weight(1f).clickable(enabled = enabled, onClick = onClick).padding(vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(52.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) .15f else .05f), CircleShape),
                contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 1f else .3f), modifier = Modifier.size(24.dp))
            }
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else .4f))
        }
        return
    }
    // Liquid：整格是一个 ControlGlass 按压面 —— 静息只留图标的选中淡底，按住时
    // 整格出现玻璃形变与面光（不是给每个图标再叠一颗常驻玻璃）。取样源是底栏的 plate。
    val press = rememberLiquidControlPress()
    val scene = LocalBackdropSource.current?.scene
    val ink = if (enabled) MaterialTheme.colorScheme.primary else colors.placeholder
    val labelInk = if (enabled) MaterialTheme.colorScheme.onSurface else colors.placeholder
    Column(
        Modifier.weight(1f)
            .controlPress(press)
            .then(if (press != null) Modifier.controlThumb(Color.Transparent, scene, press) else Modifier)
            .semantics {
                role = Role.Button
                if (!enabled) disabled()
            }
            .simpleRowClick(labelInk, onClick, enabled)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(52.dp).background(if (enabled) colors.capsuleSelected else colors.fieldBackground, CircleShape),
            contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = ink, modifier = Modifier.size(24.dp))
        }
        Text(label, style = MaterialTheme.typography.labelSmall, color = labelInk)
    }
}
