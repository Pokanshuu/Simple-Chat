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

internal object AppIconGroup2 {

    /** 设置（Lucide: settings） */
    val Settings: ImageVector by lazy {
        appIconVector("Settings") {
            iconStroke {
                moveTo(9.671f, 4.136f)
                arcToRelative(2.34f, 2.34f, 0f, false, true, 4.659f, 0f)
                arcToRelative(2.34f, 2.34f, 0f, false, false, 3.319f, 1.915f)
                arcToRelative(2.34f, 2.34f, 0f, false, true, 2.33f, 4.033f)
                arcToRelative(2.34f, 2.34f, 0f, false, false, 0f, 3.831f)
                arcToRelative(2.34f, 2.34f, 0f, false, true, -2.33f, 4.033f)
                arcToRelative(2.34f, 2.34f, 0f, false, false, -3.319f, 1.915f)
                arcToRelative(2.34f, 2.34f, 0f, false, true, -4.659f, 0f)
                arcToRelative(2.34f, 2.34f, 0f, false, false, -3.32f, -1.915f)
                arcToRelative(2.34f, 2.34f, 0f, false, true, -2.33f, -4.033f)
                arcToRelative(2.34f, 2.34f, 0f, false, false, 0f, -3.831f)
                arcTo(2.34f, 2.34f, 0f, false, true, 6.35f, 6.051f)
                arcToRelative(2.34f, 2.34f, 0f, false, false, 3.319f, -1.915f)
                moveTo(9f, 12f)
                arcToRelative(3f, 3f, 0f, true, true, 6f, 0f)
                arcToRelative(3f, 3f, 0f, true, true, -6f, 0f)
                close()
            }
        }
    }

    // ══════════════════════════════════════════════════════
    //  展开 / 折叠 / 导航方向
    // ══════════════════════════════════════════════════════

    /** 展开（Lucide: chevron-down） */
    val ChevronDown: ImageVector by lazy {
        appIconVector("ChevronDown") {
            iconStroke {
                moveTo(6f, 9f)
                lineToRelative(6f, 6f)
                lineToRelative(6f, -6f)
            }
        }
    }

    /** 折叠（Lucide: chevron-up） */
    val ChevronUp: ImageVector by lazy {
        appIconVector("ChevronUp") {
            iconStroke {
                moveTo(18f, 15f)
                lineToRelative(-6f, -6f)
                lineToRelative(-6f, 6f)
            }
        }
    }

    /** 上一个（Lucide: chevron-left） */
    val ChevronLeft: ImageVector by lazy {
        appIconVector("ChevronLeft") {
            iconStroke {
                moveTo(15f, 18f)
                lineToRelative(-6f, -6f)
                lineToRelative(6f, -6f)
            }
        }
    }

    /** 下一个（Lucide: chevron-right） */
    val ChevronRight: ImageVector by lazy {
        appIconVector("ChevronRight") {
            iconStroke {
                moveTo(9f, 18f)
                lineToRelative(6f, -6f)
                lineToRelative(-6f, -6f)
            }
        }
    }

    /** 发送（Lucide: arrow-up） */
    val ArrowUp: ImageVector by lazy {
        appIconVector("ArrowUp") {
            iconStroke {
                moveTo(5f, 12f)
                lineToRelative(7f, -7f)
                lineToRelative(7f, 7f)
                moveTo(12f, 19f)
                verticalLineTo(5f)
            }
        }
    }

    /** 回到底部（Lucide: arrow-down） */
    val ArrowDown: ImageVector by lazy {
        appIconVector("ArrowDown") {
            iconStroke {
                moveTo(12f, 5f)
                verticalLineToRelative(14f)
                moveTo(19f, 12f)
                lineToRelative(-7f, 7f)
                lineToRelative(-7f, -7f)
            }
        }
    }

    /** 排序（Lucide: arrow-up-down） */
    val Sort: ImageVector by lazy {
        appIconVector("Sort") {
            iconStroke {
                moveTo(21f, 16f)
                lineToRelative(-4f, 4f)
                lineToRelative(-4f, -4f)
                moveTo(17f, 20f)
                verticalLineTo(4f)
                moveTo(3f, 8f)
                lineToRelative(4f, -4f)
                lineToRelative(4f, 4f)
                moveTo(7f, 4f)
                verticalLineToRelative(16f)
            }
        }
    }

    // ══════════════════════════════════════════════════════
    //  消息操作
    // ══════════════════════════════════════════════════════

    /** 复制（Lucide: copy） */
    val Copy: ImageVector by lazy {
        appIconVector("Copy") {
            iconStroke {
                moveTo(4f, 16f)
                curveToRelative(-1.1f, 0f, -2f, -0.9f, -2f, -2f)
                verticalLineTo(4f)
                curveToRelative(0f, -1.1f, 0.9f, -2f, 2f, -2f)
                horizontalLineToRelative(10f)
                curveToRelative(1.1f, 0f, 2f, 0.9f, 2f, 2f)
                moveTo(10f, 8f)
                horizontalLineTo(20f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, 2f)
                verticalLineTo(20f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, 2f)
                horizontalLineTo(10f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, -2f)
                verticalLineTo(10f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, -2f)
                close()
            }
        }
    }

    /** 重新生成（Lucide: refresh-cw） */
    val ExternalLink: ImageVector by lazy {
        appIconVector("ExternalLink") {
            iconStroke {
                moveTo(15f, 3f)
                horizontalLineTo(21f)
                verticalLineTo(9f)
                moveTo(10f, 14f)
                lineTo(21f, 3f)
                moveTo(18f, 13f)
                verticalLineTo(19f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, 2f)
                horizontalLineTo(5f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, -2f)
                verticalLineTo(8f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, -2f)
                horizontalLineTo(11f)
            }
        }
    }

    /** Link (Lucide: link). */
    val Link: ImageVector by lazy {
        appIconVector("Link") {
            iconStroke {
                moveTo(10f, 13f)
                arcToRelative(5f, 5f, 0f, false, false, 7.54f, 0.54f)
                lineToRelative(3f, -3f)
                arcToRelative(5f, 5f, 0f, false, false, -7.07f, -7.07f)
                lineToRelative(-1.72f, 1.71f)
                moveTo(14f, 11f)
                arcToRelative(5f, 5f, 0f, false, false, -7.54f, -0.54f)
                lineToRelative(-3f, 3f)
                arcToRelative(5f, 5f, 0f, false, false, 7.07f, 7.07f)
                lineToRelative(1.71f, -1.71f)
            }
        }
    }

    val FlipHorizontal: ImageVector by lazy {
        appIconVector("FlipHorizontal") {
            iconStroke {
                moveTo(12f, 3f)
                lineTo(12f, 21f)
                moveTo(8f, 6f)
                lineTo(8f, 18f)
                lineTo(3f, 18f)
                close()
                moveTo(16f, 6f)
                lineTo(16f, 18f)
                lineTo(21f, 18f)
                close()
            }
        }
    }

    val Refresh: ImageVector by lazy {
        appIconVector("Refresh") {
            iconStroke {
                moveTo(3f, 12f)
                arcToRelative(9f, 9f, 0f, false, true, 9f, -9f)
                arcToRelative(9.75f, 9.75f, 0f, false, true, 6.74f, 2.74f)
                lineTo(21f, 8f)
                moveTo(21f, 3f)
                verticalLineToRelative(5f)
                horizontalLineToRelative(-5f)
                moveTo(21f, 12f)
                arcToRelative(9f, 9f, 0f, false, true, -9f, 9f)
                arcToRelative(9.75f, 9.75f, 0f, false, true, -6.74f, -2.74f)
                lineTo(3f, 16f)
                moveTo(8f, 16f)
                horizontalLineTo(3f)
                verticalLineToRelative(5f)
            }
        }
    }

    /** 余额（Lucide: credit-card） */
    val Wallet: ImageVector by lazy {
        appIconVector("Wallet") {
            iconStroke {
                moveTo(6f, 5f)
                horizontalLineTo(18f)
                arcToRelative(4f, 4f, 0f, false, true, 4f, 4f)
                verticalLineTo(15f)
                arcToRelative(4f, 4f, 0f, false, true, -4f, 4f)
                horizontalLineTo(6f)
                arcToRelative(4f, 4f, 0f, false, true, -4f, -4f)
                verticalLineTo(9f)
                arcToRelative(4f, 4f, 0f, false, true, 4f, -4f)
                close()
                moveTo(2f, 10f)
                horizontalLineTo(22f)
            }
        }
    }

    /** 编辑（Lucide: pencil） */
    val Edit: ImageVector by lazy {
        appIconVector("Edit") {
            iconStroke {
                moveTo(21.174f, 6.812f)
                arcToRelative(1f, 1f, 0f, false, false, -3.986f, -3.987f)
                lineTo(3.842f, 16.174f)
                arcToRelative(2f, 2f, 0f, false, false, -0.5f, 0.83f)
                lineToRelative(-1.321f, 4.352f)
                arcToRelative(0.5f, 0.5f, 0f, false, false, 0.623f, 0.622f)
                lineToRelative(4.353f, -1.32f)
                arcToRelative(2f, 2f, 0f, false, false, 0.83f, -0.497f)
                close()
                moveTo(15f, 5f)
                lineToRelative(4f, 4f)
            }
        }
    }

    /** 删除（Lucide: trash） */
    val Trash: ImageVector by lazy {
        appIconVector("Trash") {
            iconStroke {
                moveTo(10f, 11f)
                verticalLineToRelative(6f)
                moveTo(14f, 11f)
                verticalLineToRelative(6f)
                moveTo(19f, 6f)
                verticalLineToRelative(14f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, 2f)
                horizontalLineTo(7f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, -2f)
                verticalLineTo(6f)
                moveTo(3f, 6f)
                horizontalLineToRelative(18f)
                moveTo(8f, 6f)
                verticalLineTo(4f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, -2f)
                horizontalLineToRelative(4f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, 2f)
                verticalLineToRelative(2f)
            }
        }
    }

    /** 置顶（Lucide: pin） */
    val Pin: ImageVector by lazy {
        appIconVector("Pin") {
            iconStroke {
                moveTo(12f, 17f)
                verticalLineToRelative(5f)
                moveTo(9f, 10.76f)
                arcToRelative(2f, 2f, 0f, false, true, -1.11f, 1.79f)
                lineToRelative(-1.78f, 0.9f)
                arcTo(2f, 2f, 0f, false, false, 5f, 15.24f)
                verticalLineTo(16f)
                arcToRelative(1f, 1f, 0f, false, false, 1f, 1f)
                horizontalLineToRelative(12f)
                arcToRelative(1f, 1f, 0f, false, false, 1f, -1f)
                verticalLineToRelative(-0.76f)
                arcToRelative(2f, 2f, 0f, false, false, -1.11f, -1.79f)
                lineToRelative(-1.78f, -0.9f)
                arcTo(2f, 2f, 0f, false, true, 15f, 10.76f)
                verticalLineTo(7f)
                arcToRelative(1f, 1f, 0f, false, true, 1f, -1f)
                arcToRelative(2f, 2f, 0f, false, false, 0f, -4f)
                horizontalLineTo(8f)
                arcToRelative(2f, 2f, 0f, false, false, 0f, 4f)
                arcToRelative(1f, 1f, 0f, false, true, 1f, 1f)
                close()
            }
        }
    }

    /** 取消置顶（Lucide: pin-off） */
    val PinOff: ImageVector by lazy {
        appIconVector("PinOff") {
            iconStroke {
                moveTo(12f, 17f)
                verticalLineToRelative(5f)
                moveTo(15f, 9.34f)
                verticalLineTo(7f)
                arcToRelative(1f, 1f, 0f, false, true, 1f, -1f)
                arcToRelative(2f, 2f, 0f, false, false, 0f, -4f)
                horizontalLineTo(7.89f)
                moveTo(2f, 2f)
                lineToRelative(20f, 20f)
                moveTo(9f, 9f)
                verticalLineToRelative(1.76f)
                arcToRelative(2f, 2f, 0f, false, true, -1.11f, 1.79f)
                lineToRelative(-1.78f, 0.9f)
                arcTo(2f, 2f, 0f, false, false, 5f, 15.24f)
                verticalLineTo(16f)
                arcToRelative(1f, 1f, 0f, false, false, 1f, 1f)
                horizontalLineToRelative(11f)
            }
        }
    }

}
