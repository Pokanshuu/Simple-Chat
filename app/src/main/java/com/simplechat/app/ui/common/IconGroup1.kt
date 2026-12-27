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

internal object AppIconGroup1 {

    private fun vector(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply(block).build()

    /** 实心路径。 */
    private fun ImageVector.Builder.solid(block: PathBuilder.() -> Unit) {
        path(fill = SolidColor(Color.Black), pathBuilder = block)
    }

    /** 描边路径（Lucide 风格）。 */
    private fun ImageVector.Builder.stroke(
        width: Float = 2f,
        block: PathBuilder.() -> Unit,
    ) {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = block,
        )
    }

    // ══════════════════════════════════════════════════════
    //  自定义图标
    // ══════════════════════════════════════════════════════

    /** 抽屉按钮：两条横线，对齐 DeepSeek 客户端。 */
    val Menu: ImageVector by lazy {
        appIconVector("Menu") {
            iconStroke {
                moveTo(3f, 7f)
                horizontalLineTo(21f)
                moveTo(3f, 15f)
                horizontalLineTo(21f)
            }
        }
    }

    /** 品牌标识：极简对话气泡。 */
    val Bubble: ImageVector by lazy {
        appIconVector("Bubble") {
            iconSolid {
                moveTo(8f, 3f)
                horizontalLineTo(16f)
                arcToRelative(5f, 5f, 0f, false, true, 5f, 5f)
                verticalLineTo(13f)
                arcToRelative(5f, 5f, 0f, false, true, -5f, 5f)
                horizontalLineTo(12f)
                lineTo(7f, 22f)
                verticalLineTo(18f)
                horizontalLineTo(8f)
                arcToRelative(5f, 5f, 0f, false, true, -5f, -5f)
                verticalLineTo(8f)
                arcToRelative(5f, 5f, 0f, false, true, 5f, -5f)
                close()
            }
        }
    }

    /**
     * 停止生成：实心圆角方块。
     *
     * 圆角取 3.5 / 边长 12 ≈ 29% —— 先前是 1.5 / 10 = 15%，
     * 在 15dp 下几乎就是个直角方块，和周围一圈圆角/胶囊对不上。
     * 边长也从 10 加到 12：这个图标本来就该比箭头略大，才压得住实心底。
     */
    val Stop: ImageVector by lazy {
        appIconVector("Stop") {
            iconSolid {
                moveTo(9.5f, 6f)
                horizontalLineTo(14.5f)
                arcToRelative(3.5f, 3.5f, 0f, false, true, 3.5f, 3.5f)
                verticalLineTo(14.5f)
                arcToRelative(3.5f, 3.5f, 0f, false, true, -3.5f, 3.5f)
                horizontalLineTo(9.5f)
                arcToRelative(3.5f, 3.5f, 0f, false, true, -3.5f, -3.5f)
                verticalLineTo(9.5f)
                arcToRelative(3.5f, 3.5f, 0f, false, true, 3.5f, -3.5f)
                close()
            }
        }
    }

    // ══════════════════════════════════════════════════════
    //  导航与顶栏
    // ══════════════════════════════════════════════════════

    /** 历史对话（Lucide: panel-left） */
    val PanelLeft: ImageVector by lazy {
        appIconVector("PanelLeft") {
            iconStroke {
                moveTo(9f, 3f)
                verticalLineToRelative(18f)
                moveTo(5f, 3f)
                horizontalLineTo(19f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, 2f)
                verticalLineTo(19f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, 2f)
                horizontalLineTo(5f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, -2f)
                verticalLineTo(5f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, -2f)
                close()
            }
        }
    }

    /** 圆圈加号（Lucide: circle-plus）。用于「新建对话」与输入区的附件入口。 */
    val PlusCircle: ImageVector by lazy {
        appIconVector("PlusCircle") {
            iconStroke {
                moveTo(8f, 12f)
                horizontalLineToRelative(8f)
                moveTo(12f, 8f)
                verticalLineToRelative(8f)
                moveTo(2f, 12f)
                arcToRelative(10f, 10f, 0f, true, true, 20f, 0f)
                arcToRelative(10f, 10f, 0f, true, true, -20f, 0f)
                close()
            }
        }
    }

    /** 静音（Lucide: bell-off） */
    val BellOff: ImageVector by lazy {
        appIconVector("BellOff") {
            iconStroke {
                moveTo(10.268f, 21f)
                arcToRelative(2f, 2f, 0f, false, false, 3.464f, 0f)
                moveTo(17f, 17f)
                horizontalLineTo(4f)
                arcToRelative(1f, 1f, 0f, false, true, -0.74f, -1.673f)
                curveTo(4.59f, 13.956f, 6f, 12.499f, 6f, 8f)
                arcToRelative(6f, 6f, 0f, false, true, 0.258f, -1.742f)
                moveTo(2f, 2f)
                lineToRelative(20f, 20f)
                moveTo(8.668f, 3.01f)
                arcTo(6f, 6f, 0f, false, true, 18f, 8f)
                curveToRelative(0f, 2.687f, 0.77f, 4.653f, 1.707f, 6.05f)
            }
        }
    }

    // ══════════════════════════════════════════════════════
    //  通用
    // ══════════════════════════════════════════════════════

    /** 分享（Lucide: share-2） */
    val Share: ImageVector by lazy {
        appIconVector("Share") {
            iconStroke {
                moveTo(8.6f, 10.5f); lineTo(15.4f, 6.5f)
                moveTo(8.6f, 13.5f); lineTo(15.4f, 17.5f)
                moveTo(3f, 12f); arcToRelative(3f, 3f, 0f, true, true, 6f, 0f); arcToRelative(3f, 3f, 0f, true, true, -6f, 0f)
                moveTo(15f, 5f); arcToRelative(3f, 3f, 0f, true, true, 6f, 0f); arcToRelative(3f, 3f, 0f, true, true, -6f, 0f)
                moveTo(15f, 19f); arcToRelative(3f, 3f, 0f, true, true, 6f, 0f); arcToRelative(3f, 3f, 0f, true, true, -6f, 0f)
            }
        }
    }

    /** 关闭（Lucide: x） */
    val Close: ImageVector by lazy {
        appIconVector("Close") {
            iconStroke {
                moveTo(18f, 6f)
                lineTo(6f, 18f)
                moveTo(6f, 6f)
                lineToRelative(12f, 12f)
            }
        }
    }

    /** 对勾（Lucide: check） */
    val Check: ImageVector by lazy {
        appIconVector("Check") {
            iconStroke {
                moveTo(20f, 6f)
                lineTo(9f, 17f)
                lineToRelative(-5f, -5f)
            }
        }
    }

    /** 搜索（Lucide: search） */
    val Search: ImageVector by lazy {
        appIconVector("Search") {
            iconStroke {
                moveTo(21f, 21f)
                lineToRelative(-4.34f, -4.34f)
                moveTo(3f, 11f)
                arcToRelative(8f, 8f, 0f, true, true, 16f, 0f)
                arcToRelative(8f, 8f, 0f, true, true, -16f, 0f)
                close()
            }
        }
    }

    /** 筛选 / 排序（Lucide: filter）—— 收藏页顶栏。 */
    val Filter: ImageVector by lazy {
        appIconVector("Filter") {
            iconStroke {
                moveTo(22f, 3f)
                horizontalLineTo(2f)
                lineTo(10f, 12.46f)
                verticalLineTo(19f)
                lineToRelative(4f, 2f)
                verticalLineToRelative(-8.54f)
                lineTo(22f, 3f)
                close()
            }
        }
    }

    /** 收藏（Lucide: bookmark） */
    val Bookmark: ImageVector by lazy {
        appIconVector("Bookmark") {
            iconStroke {
                moveTo(19f, 21f)
                lineToRelative(-7f, -5f)
                lineToRelative(-7f, 5f)
                verticalLineTo(5f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, -2f)
                horizontalLineToRelative(10f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, 2f)
                close()
            }
        }
    }

    /** 已收藏（Lucide: bookmark-check） */
    val BookmarkCheck: ImageVector by lazy {
        appIconVector("BookmarkCheck") {
            iconStroke {
                moveTo(19f, 21f)
                lineToRelative(-7f, -5f)
                lineToRelative(-7f, 5f)
                verticalLineTo(5f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, -2f)
                horizontalLineToRelative(10f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, 2f)
                close()
                moveTo(9f, 10f)
                lineToRelative(2f, 2f)
                lineToRelative(4f, -4f)
            }
        }
    }

    /** 收藏（Lucide: star）。 */
    val Star: ImageVector by lazy {
        appIconVector("Star") {
            iconStroke { starPath() }
        }
    }

    /** 已收藏：实心五角星。 */
    val StarFilled: ImageVector by lazy {
        appIconVector("StarFilled") {
            iconSolid { starPath() }
        }
    }

    /** 收藏夹：文件夹 + 星标（替换旧的 folder 图标）。 */
    val FolderStar: ImageVector by lazy {
        appIconVector("FolderStar") {
            iconStroke {
                folderPath()
                smallStarPath()
            }
        }
    }

    /** 收藏夹（Lucide: folder） */
    val Folder: ImageVector by lazy {
        appIconVector("Folder") {
            iconStroke {
                moveTo(20f, 20f)
                arcToRelative(2f, 2f, 0f, false, false, 2f, -2f)
                verticalLineTo(8f)
                arcToRelative(2f, 2f, 0f, false, false, -2f, -2f)
                horizontalLineToRelative(-7.9f)
                arcToRelative(2f, 2f, 0f, false, true, -1.69f, -0.9f)
                lineToRelative(-0.81f, -1.2f)
                arcToRelative(2f, 2f, 0f, false, false, -1.67f, -0.9f)
                horizontalLineTo(4f)
                arcToRelative(2f, 2f, 0f, false, false, -2f, 2f)
                verticalLineToRelative(13f)
                arcToRelative(2f, 2f, 0f, false, false, 2f, 2f)
                close()
            }
        }
    }

    /** 新建收藏夹（Lucide: folder-plus） */
    val FolderPlus: ImageVector by lazy {
        appIconVector("FolderPlus") {
            iconStroke {
                moveTo(20f, 20f)
                arcToRelative(2f, 2f, 0f, false, false, 2f, -2f)
                verticalLineTo(8f)
                arcToRelative(2f, 2f, 0f, false, false, -2f, -2f)
                horizontalLineToRelative(-7.9f)
                arcToRelative(2f, 2f, 0f, false, true, -1.69f, -0.9f)
                lineToRelative(-0.81f, -1.2f)
                arcToRelative(2f, 2f, 0f, false, false, -1.67f, -0.9f)
                horizontalLineTo(4f)
                arcToRelative(2f, 2f, 0f, false, false, -2f, 2f)
                verticalLineToRelative(13f)
                arcToRelative(2f, 2f, 0f, false, false, 2f, 2f)
                close()
                moveTo(12f, 10f)
                verticalLineToRelative(6f)
                moveTo(9f, 13f)
                horizontalLineToRelative(6f)
            }
        }
    }

    /** 时间（Lucide: clock）—— 时间感知设置入口。 */
    val Clock: ImageVector by lazy {
        appIconVector("Clock") {
            iconStroke {
                moveTo(22f, 12f)
                arcToRelative(10f, 10f, 0f, true, true, -20f, 0f)
                arcToRelative(10f, 10f, 0f, true, true, 20f, 0f)
                close()
                moveTo(12f, 6f)
                verticalLineTo(12f)
                lineTo(16f, 14f)
            }
        }
    }

    /** 更多（Lucide: ellipsis） */
    val More: ImageVector by lazy {
        appIconVector("More") {
            iconStroke {
                moveTo(11f, 12f)
                arcToRelative(1f, 1f, 0f, true, true, 2f, 0f)
                arcToRelative(1f, 1f, 0f, true, true, -2f, 0f)
                close()
                moveTo(18f, 12f)
                arcToRelative(1f, 1f, 0f, true, true, 2f, 0f)
                arcToRelative(1f, 1f, 0f, true, true, -2f, 0f)
                close()
                moveTo(4f, 12f)
                arcToRelative(1f, 1f, 0f, true, true, 2f, 0f)
                arcToRelative(1f, 1f, 0f, true, true, -2f, 0f)
                close()
            }
        }
    }

}
