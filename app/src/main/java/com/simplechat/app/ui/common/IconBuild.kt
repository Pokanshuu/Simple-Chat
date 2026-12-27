package com.simplechat.app.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Shared builders for the app icon set (split out of Icon.kt to keep files small). */
internal fun appIconVector(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply(block).build()

internal fun ImageVector.Builder.iconSolid(block: PathBuilder.() -> Unit) {
    path(fill = SolidColor(Color.Black), pathBuilder = block)
}

internal fun ImageVector.Builder.iconStroke(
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

internal fun PathBuilder.starPath() {
    moveTo(12f, 2f)
    lineTo(15.09f, 8.26f)
    lineTo(22f, 9.27f)
    lineTo(17f, 14.14f)
    lineTo(18.18f, 21f)
    lineTo(12f, 17.77f)
    lineTo(5.82f, 21f)
    lineTo(7f, 14.14f)
    lineTo(2f, 9.27f)
    lineTo(8.91f, 8.26f)
    close()
}
internal fun PathBuilder.folderPath() {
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
internal fun PathBuilder.smallStarPath() {
    moveTo(12f, 9.6f)
    lineTo(13.45f, 12f)
    lineTo(15.9f, 12.35f)
    lineTo(14.05f, 14.15f)
    lineTo(14.5f, 16.6f)
    lineTo(12f, 15.25f)
    lineTo(9.5f, 16.6f)
    lineTo(9.95f, 14.15f)
    lineTo(8.1f, 12.35f)
    lineTo(10.55f, 12f)
    close()
}
internal fun PathBuilder.hueDot(x: Float, y: Float) {
    moveTo(x - 0.5f, y)
    arcToRelative(0.5f, 0.5f, 0f, true, true, 1f, 0f)
    arcToRelative(0.5f, 0.5f, 0f, true, true, -1f, 0f)
    close()
}
