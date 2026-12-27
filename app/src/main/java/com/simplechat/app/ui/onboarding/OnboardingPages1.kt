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
@Composable
internal fun OnboardingTopBar(step: OnboardingStep, backEnabled: Boolean, onBack: () -> Unit) {
    val colors = LocalChatColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = Space.Gap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            if (step != OnboardingStep.WELCOME) {
                IconCircleButton(
                    icon = AppIcons.ChevronLeft,
                    contentDescription = stringResource(R.string.action_back),
                    onClick = onBack,
                    enabled = backEnabled,
                    size = 48.dp,
                    iconSize = 22.dp,
                )
            }
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            if (step != OnboardingStep.WELCOME) {
                val current = step.ordinal
                val stepCount = OnboardingStep.entries.size - 1  // 不计欢迎页
                val description = stringResource(R.string.onboarding_step, current, stepCount)
                Row(
                    Modifier.semantics(mergeDescendants = true) { contentDescription = description },
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (i in 1..stepCount) {
                        val active = i == current
                        val width by animateDpAsState(if (active) 24.dp else 8.dp, tween(260), label = "step-width")
                        val color by animateColorAsState(
                            if (i <= current) MaterialTheme.colorScheme.primary else colors.outline,
                            tween(260),
                            label = "step-color",
                        )
                        Box(Modifier.width(width).height(6.dp).clip(PillShape).background(color))
                    }
                }
            }
        }
        Spacer(Modifier.size(48.dp))
    }
}

/** 页面主体：可滚动，横向页边距与标题区统一。 */
@Composable
internal fun PageColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Space.Screen)
            .padding(top = Space.Gap, bottom = Space.Section),
        content = content,
    )
}

@Composable
internal fun PageHeader(title: String, description: String? = null) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.semantics { heading() },
    )
    if (description != null) {
        Spacer(Modifier.height(Space.Gap))
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Spacer(Modifier.height(Space.Section))
}

@Composable
internal fun PrimaryAction(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    loading: Boolean = false,
    /** 「跳过」这类非推荐操作：同位置同尺寸，只换成浅色底。 */
    tonal: Boolean = false,
    container: Color = MaterialTheme.colorScheme.primary,
    trailingIcon: ImageVector? = null,
) {
    val colors = LocalChatColors.current
    val background = when {
        tonal -> colors.capsuleSelected
        !enabled && !loading -> colors.fieldBackground
        else -> container
    }
    val content = when {
        tonal -> if (enabled) MaterialTheme.colorScheme.primary else colors.placeholder
        !enabled && !loading -> colors.placeholder
        else -> MaterialTheme.colorScheme.onPrimary
    }
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    val press = rememberLiquidControlPress()
    val scene = LocalBackdropSource.current?.scene
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = ActionHeight)
            .then(
                if (liquid) {
                    // 首启页没有页面级 backdrop：共享 ControlGlass 直接用静息实色 / 淡底，
                    // 按住时由 controlThumb 给形变与面光（无源时仍保留反馈，不会崩）。
                    Modifier
                        .controlPress(press)
                        .then(
                            if (press != null) Modifier.controlThumb(background, scene, press)
                            else Modifier.clip(PillShape).background(background),
                        )
                        .semantics {
                            role = Role.Button
                            if (!enabled) disabled()
                        }
                        .simpleRowClick(content, onClick, enabled)
                } else {
                    Modifier
                        .clip(PillShape)
                        .background(background)
                        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                },
            )
            .padding(horizontal = Space.Section, vertical = Space.Inline),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (loading) {
            LoadingIndicator(Modifier.size(18.dp), color = content, strokeWidth = 2.dp)
            Spacer(Modifier.width(Space.Gap))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.titleSmall,
            color = content,
            textAlign = TextAlign.Center,
        )
        if (trailingIcon != null) {
            Spacer(Modifier.width(Space.Gap))
            Icon(trailingIcon, null, Modifier.size(18.dp), tint = content)
        }
    }
}

@Composable
internal fun SecondaryAction(text: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = LocalChatColors.current
    if (LocalVisualStyle.current == VisualStyle.LIQUID) {
        // Liquid：与通用弹层文字动作同一套（透明 + 按住出现玻璃反馈），文字色不变。
        val ink = if (enabled) MaterialTheme.colorScheme.primary else colors.placeholder
        val press = rememberLiquidControlPress()
        val scene = LocalBackdropSource.current?.scene
        Box(
            modifier = Modifier
                .clip(PillShape)
                .controlPress(press)
                .then(if (press != null) Modifier.controlThumb(Color.Transparent, scene, press) else Modifier)
                .semantics {
                    role = Role.Button
                    if (!enabled) disabled()
                }
                .simpleRowClick(ink, onClick, enabled)
                .heightIn(min = ActionHeight)
                .padding(horizontal = Space.Card, vertical = Space.Inline),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = ink,
                textAlign = TextAlign.Center,
            )
        }
        return
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (enabled) MaterialTheme.colorScheme.primary else colors.placeholder,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .clip(PillShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = ActionHeight)
            .padding(horizontal = Space.Card, vertical = Space.Inline),
    )
}

/** 状态行：预留高度，内容变化时朗读。 */
@Composable
internal fun StatusArea(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = StatusMinHeight)
            .padding(top = Space.Gap)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(Space.Gap),
        content = content,
    )
}

// ══════════════════════════════════════════════════════════
//  各页
// ══════════════════════════════════════════════════════════

