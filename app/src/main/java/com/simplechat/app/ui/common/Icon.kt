package com.simplechat.app.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

internal val LocalUseSimpleCatIcon = compositionLocalOf { true }

internal const val SimpleCatOutlinePath =
    "M5.9,19.2l-2.8,2.3c-.3.3-.6.3-1,0,0,0-.2-.3-.2-.4V3.1" +
        "c0-.2,0-.4.3-.6.4-.3,1-.3,1.4,0l2.7,2.2.5.3" +
        "c.5.4,1.1.7,1.8.7h6.6c.6,0,1.3-.3,1.8-.7l.5-.3,2.7-2.2" +
        "c.4-.3,1-.3,1.4,0,.2.2.3.3.3.6v14.6c0,.9-.9,1.7-1.9,1.7h-4.6"
internal const val SimpleCatOpenEyesPath = "M8.3,11.1V13.7M15.7,11.1V13.7"

/**
 * 图标集门面。向量定义按组拆到 IconGroup*.kt，保持 `AppIcons.X` 调用面不变。
 * 图标取自 Lucide（ISC）并构建期转写为 Compose ImageVector；统一 24×24 viewport。
 */
object AppIcons {
    val Menu: ImageVector get() = AppIconGroup1.Menu
    val Bubble: ImageVector get() = AppIconGroup1.Bubble
    val Stop: ImageVector get() = AppIconGroup1.Stop
    val PanelLeft: ImageVector get() = AppIconGroup1.PanelLeft
    val PlusCircle: ImageVector get() = AppIconGroup1.PlusCircle
    val BellOff: ImageVector get() = AppIconGroup1.BellOff
    val Share: ImageVector get() = AppIconGroup1.Share
    val Close: ImageVector get() = AppIconGroup1.Close
    val Check: ImageVector get() = AppIconGroup1.Check
    val Search: ImageVector get() = AppIconGroup1.Search
    val Filter: ImageVector get() = AppIconGroup1.Filter
    val Bookmark: ImageVector get() = AppIconGroup1.Bookmark
    val BookmarkCheck: ImageVector get() = AppIconGroup1.BookmarkCheck
    val Star: ImageVector get() = AppIconGroup1.Star
    val StarFilled: ImageVector get() = AppIconGroup1.StarFilled
    val FolderStar: ImageVector get() = AppIconGroup1.FolderStar
    val Folder: ImageVector get() = AppIconGroup1.Folder
    val FolderPlus: ImageVector get() = AppIconGroup1.FolderPlus
    val Clock: ImageVector get() = AppIconGroup1.Clock
    val More: ImageVector get() = AppIconGroup1.More
    val Settings: ImageVector get() = AppIconGroup2.Settings
    val ChevronDown: ImageVector get() = AppIconGroup2.ChevronDown
    val ChevronUp: ImageVector get() = AppIconGroup2.ChevronUp
    val ChevronLeft: ImageVector get() = AppIconGroup2.ChevronLeft
    val ChevronRight: ImageVector get() = AppIconGroup2.ChevronRight
    val ArrowUp: ImageVector get() = AppIconGroup2.ArrowUp
    val ArrowDown: ImageVector get() = AppIconGroup2.ArrowDown
    val Sort: ImageVector get() = AppIconGroup2.Sort
    val Copy: ImageVector get() = AppIconGroup2.Copy
    val ExternalLink: ImageVector get() = AppIconGroup2.ExternalLink
    val Link: ImageVector get() = AppIconGroup2.Link
    val FlipHorizontal: ImageVector get() = AppIconGroup2.FlipHorizontal
    val Refresh: ImageVector get() = AppIconGroup2.Refresh
    val Wallet: ImageVector get() = AppIconGroup2.Wallet
    val Edit: ImageVector get() = AppIconGroup2.Edit
    val Trash: ImageVector get() = AppIconGroup2.Trash
    val Pin: ImageVector get() = AppIconGroup2.Pin
    val PinOff: ImageVector get() = AppIconGroup2.PinOff
    val ListChecks: ImageVector get() = AppIconGroup3.ListChecks
    val EyeOff: ImageVector get() = AppIconGroup3.EyeOff
    val Sparkles: ImageVector get() = AppIconGroup3.Sparkles
    val Image: ImageVector get() = AppIconGroup3.Image
    val ImageEdit: ImageVector get() = AppIconGroup3.ImageEdit
    val Import: ImageVector get() = AppIconGroup3.Import
    val Camera: ImageVector get() = AppIconGroup3.Camera
    val FileText: ImageVector get() = AppIconGroup3.FileText
    val Brain: ImageVector get() = AppIconGroup3.Brain
    val Feather: ImageVector get() = AppIconGroup3.Feather
    val Users: ImageVector get() = AppIconGroup3.Users
    val Circle: ImageVector get() = AppIconGroup3.Circle
    val CircleCheck: ImageVector get() = AppIconGroup3.CircleCheck
    val Contrast: ImageVector get() = AppIconGroup3.Contrast
    val Sun: ImageVector get() = AppIconGroup3.Sun
    val Moon: ImageVector get() = AppIconGroup4.Moon
    val Monitor: ImageVector get() = AppIconGroup4.Monitor
    val Sliders: ImageVector get() = AppIconGroup4.Sliders
    val Download: ImageVector get() = AppIconGroup4.Download
    val Database: ImageVector get() = AppIconGroup4.Database
    val Server: ImageVector get() = AppIconGroup4.Server
    val Palette: ImageVector get() = AppIconGroup4.Palette
    val Globe: ImageVector get() = AppIconGroup4.Globe
    val FontSize: ImageVector get() = AppIconGroup4.FontSize
    val ExpandComposer: ImageVector get() = AppIconGroup4.ExpandComposer
    val CollapseComposer: ImageVector get() = AppIconGroup4.CollapseComposer
    val Collapse: ImageVector get() = AppIconGroup4.Collapse
    val MessageSquare: ImageVector @Composable get() = if (LocalUseSimpleCatIcon.current) SimpleCat else ClassicMessageSquare
    val ClassicMessageSquare: ImageVector get() = AppIconGroup4.ClassicMessageSquare
    val MessageSquarePlus: ImageVector get() = AppIconGroup4.MessageSquarePlus
    val Prompt: ImageVector @Composable get() = MessageSquare
    val SimpleCat: ImageVector get() = AppIconGroup4.SimpleCat
    val Info: ImageVector get() = AppIconGroup4.Info
    val Upload: ImageVector get() = AppIconGroup4.Upload
    val Play: ImageVector get() = AppIconGroup4.Play
    val Volume: ImageVector get() = AppIconGroup5.Volume
    val VolumeOff: ImageVector get() = AppIconGroup5.VolumeOff
    val Mic: ImageVector get() = AppIconGroup5.Mic
    val TextSelect: ImageVector get() = AppIconGroup5.TextSelect
}
