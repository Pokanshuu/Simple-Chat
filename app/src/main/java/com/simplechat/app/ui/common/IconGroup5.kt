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

internal object AppIconGroup5 {

    /** 朗读（Lucide: volume-2） */
    val Volume: ImageVector by lazy {
        appIconVector("Volume") {
            iconStroke {
                // 喇叭
                moveTo(11f, 5f)
                lineTo(6f, 9f)
                horizontalLineTo(2f)
                verticalLineTo(15f)
                horizontalLineTo(6f)
                lineTo(11f, 19f)
                close()
                // 两道声波
                moveTo(15.54f, 8.46f)
                arcToRelative(5f, 5f, 0f, false, true, 0f, 7.07f)
                moveTo(19.07f, 4.93f)
                arcToRelative(10f, 10f, 0f, false, true, 0f, 14.14f)
            }
        }
    }

    val VolumeOff: ImageVector by lazy {
        appIconVector("VolumeOff") {
            iconStroke {
                moveTo(11f, 5f); lineTo(6f, 9f); horizontalLineTo(2f)
                verticalLineTo(15f); horizontalLineTo(6f); lineTo(11f, 19f); close()
                moveTo(16f, 9f); lineTo(22f, 15f)
                moveTo(22f, 9f); lineTo(16f, 15f)
            }
        }
    }

    /** 语音输入（Lucide: mic） */
    val Mic: ImageVector by lazy {
        appIconVector("Mic") {
            iconStroke {
                moveTo(12f, 2f)
                arcToRelative(3f, 3f, 0f, false, true, 3f, 3f)
                verticalLineTo(12f)
                arcToRelative(3f, 3f, 0f, false, true, -6f, 0f)
                verticalLineTo(5f)
                arcToRelative(3f, 3f, 0f, false, true, 3f, -3f)
                close()
                moveTo(19f, 10f)
                verticalLineTo(12f)
                arcToRelative(7f, 7f, 0f, false, true, -14f, 0f)
                verticalLineTo(10f)
                moveTo(12f, 19f)
                verticalLineTo(22f)
            }
        }
    }

    /**
     * 选择文本。
     *
     * Lucide 的 `text-select` 是**虚线框 + I 形光标**：虚框表示"进入选择态"，
     * I 字是光标本身。24×24 里虚框贴边、光标居中，缩到 16dp 也认得出。
     */
    val TextSelect: ImageVector by lazy {
        appIconVector("TextSelect") {
            iconStroke {
                // 虚线框的四个角（每段拐一个 3f 圆角，其余边留空 = 虚线感）
                moveTo(9f, 3f); horizontalLineTo(6f)
                arcToRelative(3f, 3f, 0f, false, false, -3f, 3f)
                moveTo(3f, 14f); verticalLineTo(18f)
                arcToRelative(3f, 3f, 0f, false, false, 3f, 3f)
                moveTo(14f, 21f); horizontalLineTo(18f)
                arcToRelative(3f, 3f, 0f, false, false, 3f, -3f)
                moveTo(21f, 10f); verticalLineTo(6f)
                arcToRelative(3f, 3f, 0f, false, false, -3f, -3f)
                horizontalLineTo(15f)
                // 中间的 I 形光标
                moveTo(9f, 8f); horizontalLineTo(15f)
                moveTo(9f, 16f); horizontalLineTo(15f)
                moveTo(12f, 8f); verticalLineTo(16f)
            }
        }
    }

}
