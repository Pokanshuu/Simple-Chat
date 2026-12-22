package com.simplechat.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.AppMenu
import com.simplechat.app.ui.common.AppMenuItem
import com.simplechat.app.ui.common.AppSlider
import com.simplechat.app.ui.common.AppSwitch
import com.simplechat.app.ui.common.CapsuleButton
import com.simplechat.app.ui.common.PageHeaderAction
import com.simplechat.app.ui.common.SegmentedSwitch
import com.simplechat.app.ui.markdown.MarkdownText
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.MenuBackdropHost
import com.simplechat.app.ui.theme.SimpleChatTheme
import com.simplechat.app.ui.theme.ThemeMode
import com.simplechat.app.ui.theme.UiStylePreset
import com.simplechat.app.ui.theme.rememberBackdropSource
import com.simplechat.app.ui.theme.rememberLiveBlurAvailable
import com.simplechat.app.ui.theme.recordBackdrop
import dev.simpleui.android.ChatComponentsSample

/** Debug-only entry point for the reusable native Compose sample. */
class SimpleUiGalleryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { GalleryRoot() }
    }
}


@Composable
private fun GalleryRoot() {
    var chat by remember { mutableStateOf(false) }
    var liquid by remember { mutableStateOf(true) }
    var dark by remember { mutableStateOf(false) }
    var level by remember { mutableFloatStateOf(.5f) }
    var enabled by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf("Week") }
    var popup by remember { mutableStateOf(false) }
    if (chat) {
        BackHandler { chat = false }
        ChatComponentsSample()
        return
    }
    SimpleChatTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT,
        uiStyle = if (liquid) UiStylePreset.LIQUID else UiStylePreset.SIMPLE) {
        val wall = rememberBackdropSource(liquid && rememberLiveBlurAvailable())
        MenuBackdropHost {
            Box(Modifier.fillMaxSize()) {
                // The background is a sibling, not a recorder around its lenses.
                Column(Modifier.matchParentSize().recordBackdrop(wall)) {
                    listOf(Color(0xFF354887), Color(0xFF427D73), Color(0xFF895956)).forEach { color ->
                        Box(Modifier.fillMaxWidth().weight(1f).background(color.copy(alpha = if (dark) .42f else .23f)))
                    }
                }
                CompositionLocalProvider(LocalBackdropSource provides wall) {
                    Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp)) {
                        Text("Simple UI · Android")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CapsuleButton(if (liquid) "Liquid" else "Simple", onClick = { liquid = !liquid })
                            CapsuleButton(if (dark) "Dark" else "Light", onClick = { dark = !dark })
                        }
                        GallerySection("PageHeaderAction", "Controls.kt", PageHeaderActionUsage) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                PageHeaderAction(AppIcons.PlusCircle, "Sample pressable button", { enabled = !enabled })
                                CapsuleButton("Chat components", onClick = { chat = true })
                            }
                        }
                        GallerySection("AppSlider", "Controls.kt", AppSliderUsage) {
                            AppSlider(level, { level = it }, intervals = 2, tickLabels = listOf("Low", "Medium", "High"),
                                selectedTick = (level * 2f).toInt())
                        }
                        GallerySection("AppSwitch", "Controls.kt", AppSwitchUsage) {
                            AppSwitch(checked = enabled, onCheckedChange = { enabled = it },
                                modifier = Modifier.semantics { contentDescription = "Sample switch" })
                        }
                        GallerySection("SegmentedSwitch", "SegmentedSwitch.kt", SegmentedSwitchUsage) {
                            SegmentedSwitch(listOf("Day", "Week", "Month"), selected, { selected = it }, { it }, compact = true)
                        }
                        GallerySection("AppMenu", "Controls.kt", AppMenuUsage) {
                            Box {
                                CapsuleButton("Options", onClick = { popup = true })
                                AppMenu(popup, onDismissRequest = { popup = false }) {
                                    listOf("Day", "Week", "Month").forEach { choice ->
                                        AppMenuItem(choice, selected = choice == selected) { selected = choice; popup = false }
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun GallerySection(
    name: String,
    source: String,
    usage: String,
    demo: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("$name · $source")
        demo()
        CodeDisclosure(usage)
    }
}

@Composable
private fun CodeDisclosure(code: String) {
    var expanded by remember { mutableStateOf(false) }
    val markdown = remember(code) { "```kotlin\n$code\n```" }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CapsuleButton(
            text = if (expanded) "Hide code" else "View code",
            onClick = { expanded = !expanded },
            modifier = Modifier.heightIn(min = 48.dp),
            trailingIcon = if (expanded) AppIcons.ChevronUp else AppIcons.ChevronDown,
        )
        if (expanded) {
            MarkdownText(content = markdown, modifier = Modifier.fillMaxWidth())
        }
    }
}

private val PageHeaderActionUsage = """
    var enabled by remember { mutableStateOf(false) }
    PageHeaderAction(
        icon = AppIcons.PlusCircle,
        contentDescription = "Add",
        onClick = { enabled = !enabled },
    )
""".trimIndent()

private val AppSliderUsage = """
    var level by remember { mutableFloatStateOf(.5f) }
    AppSlider(
        value = level,
        onValueChange = { level = it },
        intervals = 2,
        tickLabels = listOf("Low", "Medium", "High"),
        selectedTick = (level * 2f).toInt(),
    )
""".trimIndent()

private val AppSwitchUsage = """
    var enabled by remember { mutableStateOf(false) }
    AppSwitch(
        checked = enabled,
        onCheckedChange = { enabled = it },
    )
""".trimIndent()

private val SegmentedSwitchUsage = """
    var selected by remember { mutableStateOf("Week") }
    SegmentedSwitch(
        options = listOf("Day", "Week", "Month"),
        selected = selected,
        onSelect = { selected = it },
        label = { it },
        compact = true,
    )
""".trimIndent()

private val AppMenuUsage = """
    var open by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf("Week") }
    Box {
        CapsuleButton("Options", onClick = { open = true })
        AppMenu(expanded = open, onDismissRequest = { open = false }) {
            listOf("Day", "Week", "Month").forEach { choice ->
                AppMenuItem(choice, selected = choice == selected) {
                    selected = choice
                    open = false
                }
            }
        }
    }
""".trimIndent()
