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

internal object AppIconGroup3 {

    /** 多选（Lucide: list-checks） */
    val ListChecks: ImageVector by lazy {
        appIconVector("ListChecks") {
            iconStroke {
                moveTo(13f, 5f)
                horizontalLineToRelative(8f)
                moveTo(13f, 12f)
                horizontalLineToRelative(8f)
                moveTo(13f, 19f)
                horizontalLineToRelative(8f)
                moveTo(3f, 17f)
                lineToRelative(2f, 2f)
                lineToRelative(4f, -4f)
                moveTo(3f, 7f)
                lineToRelative(2f, 2f)
                lineToRelative(4f, -4f)
            }
        }
    }

    /** 不参与上下文（Lucide: eye-off） */
    val EyeOff: ImageVector by lazy {
        appIconVector("EyeOff") {
            iconStroke {
                moveTo(10.733f, 5.076f)
                arcToRelative(10.744f, 10.744f, 0f, false, true, 11.205f, 6.575f)
                arcToRelative(1f, 1f, 0f, false, true, 0f, 0.696f)
                arcToRelative(10.747f, 10.747f, 0f, false, true, -1.444f, 2.49f)
                moveTo(14.084f, 14.158f)
                arcToRelative(3f, 3f, 0f, false, true, -4.242f, -4.242f)
                moveTo(17.479f, 17.499f)
                arcToRelative(10.75f, 10.75f, 0f, false, true, -15.417f, -5.151f)
                arcToRelative(1f, 1f, 0f, false, true, 0f, -0.696f)
                arcToRelative(10.75f, 10.75f, 0f, false, true, 4.446f, -5.143f)
                moveTo(2f, 2f)
                lineToRelative(20f, 20f)
            }
        }
    }

    // ══════════════════════════════════════════════════════
    //  输入区
    // ══════════════════════════════════════════════════════

    /** 深度思考（Lucide: sparkles） */
    val Sparkles: ImageVector by lazy {
        appIconVector("Sparkles") {
            iconStroke {
                moveTo(11.017f, 2.814f)
                arcToRelative(1f, 1f, 0f, false, true, 1.966f, 0f)
                lineToRelative(1.051f, 5.558f)
                arcToRelative(2f, 2f, 0f, false, false, 1.594f, 1.594f)
                lineToRelative(5.558f, 1.051f)
                arcToRelative(1f, 1f, 0f, false, true, 0f, 1.966f)
                lineToRelative(-5.558f, 1.051f)
                arcToRelative(2f, 2f, 0f, false, false, -1.594f, 1.594f)
                lineToRelative(-1.051f, 5.558f)
                arcToRelative(1f, 1f, 0f, false, true, -1.966f, 0f)
                lineToRelative(-1.051f, -5.558f)
                arcToRelative(2f, 2f, 0f, false, false, -1.594f, -1.594f)
                lineToRelative(-5.558f, -1.051f)
                arcToRelative(1f, 1f, 0f, false, true, 0f, -1.966f)
                lineToRelative(5.558f, -1.051f)
                arcToRelative(2f, 2f, 0f, false, false, 1.594f, -1.594f)
                close()
                moveTo(20f, 2f)
                verticalLineToRelative(4f)
                moveTo(22f, 4f)
                horizontalLineToRelative(-4f)
                moveTo(2f, 20f)
                arcToRelative(2f, 2f, 0f, true, true, 4f, 0f)
                arcToRelative(2f, 2f, 0f, true, true, -4f, 0f)
                close()
            }
        }
    }

    /** 添加图片（Lucide: image） */
    val Image: ImageVector by lazy {
        appIconVector("Image") {
            iconStroke {
                moveTo(21f, 15f)
                lineToRelative(-3.086f, -3.086f)
                arcToRelative(2f, 2f, 0f, false, false, -2.828f, 0f)
                lineTo(6f, 21f)
                moveTo(7f, 9f)
                arcToRelative(2f, 2f, 0f, true, true, 4f, 0f)
                arcToRelative(2f, 2f, 0f, true, true, -4f, 0f)
                close()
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

    val ImageEdit: ImageVector by lazy {
        appIconVector("ImageEdit") {
            iconStroke {
                moveTo(13f, 21f); horizontalLineTo(5f); arcToRelative(2f, 2f, 0f, false, true, -2f, -2f)
                verticalLineTo(5f); arcToRelative(2f, 2f, 0f, false, true, 2f, -2f); horizontalLineTo(19f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, 2f); verticalLineTo(8f)
                moveTo(3f, 17f); lineTo(8f, 12f); lineTo(11f, 15f)
                moveTo(8.5f, 7.5f); lineTo(8.5f, 8f)
                moveTo(14f, 17f); lineTo(19f, 12f); lineTo(22f, 15f)
                lineTo(17f, 20f); lineTo(13f, 21f); close()
            }
        }
    }

    val Import: ImageVector by lazy {
        appIconVector("Import") {
            iconStroke {
                moveTo(4f, 15f); verticalLineTo(20f); horizontalLineTo(20f); verticalLineTo(15f)
                moveTo(12f, 3f); verticalLineTo(15f)
                moveTo(7f, 10f); lineTo(12f, 15f); lineTo(17f, 10f)
            }
        }
    }

    /** 拍照（Lucide: camera） */
    val Camera: ImageVector by lazy {
        appIconVector("Camera") {
            iconStroke {
                // 机身 + 顶部取景凸起
                moveTo(14.5f, 4f)
                horizontalLineToRelative(-5f)
                lineTo(7f, 7f)
                horizontalLineTo(4f)
                arcToRelative(2f, 2f, 0f, false, false, -2f, 2f)
                verticalLineToRelative(9f)
                arcToRelative(2f, 2f, 0f, false, false, 2f, 2f)
                horizontalLineToRelative(16f)
                arcToRelative(2f, 2f, 0f, false, false, 2f, -2f)
                verticalLineTo(9f)
                arcToRelative(2f, 2f, 0f, false, false, -2f, -2f)
                horizontalLineToRelative(-3f)
                lineToRelative(-2.5f, -3f)
                close()
                // 镜头。整圆用两段半弧画 —— 与 Circle 那枚同一套写法
                moveTo(15f, 13f)
                arcToRelative(3f, 3f, 0f, true, true, -6f, 0f)
                arcToRelative(3f, 3f, 0f, true, true, 6f, 0f)
                close()
            }
        }
    }

    /** 纯文本文件附件（Lucide: file-text） */
    val FileText: ImageVector by lazy {
        appIconVector("FileText") {
            iconStroke {
                // 折角纸张
                moveTo(15f, 2f)
                horizontalLineTo(6f)
                arcToRelative(2f, 2f, 0f, false, false, -2f, 2f)
                verticalLineToRelative(16f)
                arcToRelative(2f, 2f, 0f, false, false, 2f, 2f)
                horizontalLineToRelative(12f)
                arcToRelative(2f, 2f, 0f, false, false, 2f, -2f)
                verticalLineTo(7f)
                close()
                // 折角
                moveTo(14f, 2f)
                verticalLineToRelative(4f)
                arcToRelative(2f, 2f, 0f, false, false, 2f, 2f)
                horizontalLineToRelative(4f)
                // 三条文字线
                moveTo(10f, 9f)
                horizontalLineTo(8f)
                moveTo(16f, 13f)
                horizontalLineTo(8f)
                moveTo(16f, 17f)
                horizontalLineTo(8f)
            }
        }
    }

    /** 思考过程（Lucide: brain） */
    val Brain: ImageVector by lazy {
        appIconVector("Brain") {
            iconStroke {
                moveTo(12f, 18f)
                verticalLineTo(5f)
                moveTo(15f, 13f)
                arcToRelative(4.17f, 4.17f, 0f, false, true, -3f, -4f)
                arcToRelative(4.17f, 4.17f, 0f, false, true, -3f, 4f)
                moveTo(17.598f, 6.5f)
                arcTo(3f, 3f, 0f, true, false, 12f, 5f)
                arcToRelative(3f, 3f, 0f, true, false, -5.598f, 1.5f)
                moveTo(17.997f, 5.125f)
                arcToRelative(4f, 4f, 0f, false, true, 2.526f, 5.77f)
                moveTo(18f, 18f)
                arcToRelative(4f, 4f, 0f, false, false, 2f, -7.464f)
                moveTo(19.967f, 17.483f)
                arcTo(4f, 4f, 0f, true, true, 12f, 18f)
                arcToRelative(4f, 4f, 0f, true, true, -7.967f, -0.517f)
                moveTo(6f, 18f)
                arcToRelative(4f, 4f, 0f, false, true, -2f, -7.464f)
                moveTo(6.003f, 5.125f)
                arcToRelative(4f, 4f, 0f, false, false, -2.526f, 5.77f)
            }
        }
    }

    // ══════════════════════════════════════════════════════
    //  模式
    // ══════════════════════════════════════════════════════

    /** 创作模式（Lucide: feather） */
    val Feather: ImageVector by lazy {
        appIconVector("Feather") {
            iconStroke {
                moveTo(14.086f, 18.412f)
                arcTo(2f, 2f, 0f, false, true, 12.67f, 19f)
                horizontalLineTo(5f)
                verticalLineToRelative(-7.672f)
                arcToRelative(2f, 2f, 0f, false, true, 0.586f, -1.414f)
                lineTo(11.75f, 3.75f)
                arcToRelative(6f, 6f, 0f, true, true, 8.49f, 8.49f)
                close()
                moveTo(16f, 8f)
                lineTo(2f, 22f)
                moveTo(17.488f, 15f)
                horizontalLineTo(9f)
            }
        }
    }

    /** 扮演模式（Lucide: users） */
    val Users: ImageVector by lazy {
        appIconVector("Users") {
            iconStroke {
                moveTo(16f, 21f)
                verticalLineToRelative(-2f)
                arcToRelative(4f, 4f, 0f, false, false, -4f, -4f)
                horizontalLineTo(6f)
                arcToRelative(4f, 4f, 0f, false, false, -4f, 4f)
                verticalLineToRelative(2f)
                moveTo(16f, 3.128f)
                arcToRelative(4f, 4f, 0f, false, true, 0f, 7.744f)
                moveTo(22f, 21f)
                verticalLineToRelative(-2f)
                arcToRelative(4f, 4f, 0f, false, false, -3f, -3.87f)
                moveTo(5f, 7f)
                arcToRelative(4f, 4f, 0f, true, true, 8f, 0f)
                arcToRelative(4f, 4f, 0f, true, true, -8f, 0f)
                close()
            }
        }
    }

    // ══════════════════════════════════════════════════════
    //  选择控件
    // ══════════════════════════════════════════════════════

    /** 未选中（Lucide: circle） */
    val Circle: ImageVector by lazy {
        appIconVector("Circle") {
            iconStroke {
                moveTo(2f, 12f)
                arcToRelative(10f, 10f, 0f, true, true, 20f, 0f)
                arcToRelative(10f, 10f, 0f, true, true, -20f, 0f)
                close()
            }
        }
    }

    /** 已选中（Lucide: circle-check） */
    val CircleCheck: ImageVector by lazy {
        appIconVector("CircleCheck") {
            iconStroke {
                moveTo(16f, 9f)
                lineToRelative(-5.5f, 5.5f)
                lineTo(8f, 12f)
                moveTo(2f, 12f)
                arcToRelative(10f, 10f, 0f, true, true, 20f, 0f)
                arcToRelative(10f, 10f, 0f, true, true, -20f, 0f)
                close()
            }
        }
    }

    // ══════════════════════════════════════════════════════
    //  设置
    // ══════════════════════════════════════════════════════

    /**
     * 外观（Lucide: contrast）
     *
     * 与 Lucide 原图有一处不同：**右半边是填实的**。那边把内层半圆只画了轮廓
     * （r=6，还缩在圆内），21dp 上一个半圆轮廓读不出"一半深一半浅"。
     * 这里填成同半径（r=10，直边正好落在竖直直径上）—— 浅色下就是那个
     * 「半边黑、半边白」的观感。
     */
    val Contrast: ImageVector by lazy {
        appIconVector("Contrast") {
            iconStroke {
                moveTo(2f, 12f)
                arcToRelative(10f, 10f, 0f, true, true, 20f, 0f)
                arcToRelative(10f, 10f, 0f, true, true, -20f, 0f)
                close()
            }
            iconSolid {
                // 右半边：12 点顺时针走到 6 点，再闭合回 12 点
                moveTo(12f, 2f)
                arcToRelative(10f, 10f, 0f, false, true, 0f, 20f)
                close()
            }
        }
    }

    /** 浅色（Lucide: sun） */
    val Sun: ImageVector by lazy {
        appIconVector("Sun") {
            iconStroke {
                moveTo(12f, 2f)
                verticalLineToRelative(2f)
                moveTo(12f, 20f)
                verticalLineToRelative(2f)
                moveTo(4.93f, 4.93f)
                lineToRelative(1.41f, 1.41f)
                moveTo(17.66f, 17.66f)
                lineToRelative(1.41f, 1.41f)
                moveTo(2f, 12f)
                horizontalLineToRelative(2f)
                moveTo(20f, 12f)
                horizontalLineToRelative(2f)
                moveTo(6.34f, 17.66f)
                lineToRelative(-1.41f, 1.41f)
                moveTo(19.07f, 4.93f)
                lineToRelative(-1.41f, 1.41f)
                moveTo(8f, 12f)
                arcToRelative(4f, 4f, 0f, true, true, 8f, 0f)
                arcToRelative(4f, 4f, 0f, true, true, -8f, 0f)
                close()
            }
        }
    }

}
