package atrapos.dmach.core

import androidx.compose.material.icons.materialIcon
import androidx.compose.material.icons.materialPath
import androidx.compose.ui.graphics.vector.ImageVector

// Material icon paths from material-icons-extended 1.7.8 (Apache License 2.0).
// Keep the original 24dp geometry without packaging the unused icon collection.
object AppIcons {
    // Close-up of a sharpened pencil meeting the end of its graphite stroke.
    val pencilTip: ImageVector by lazy {
        materialIcon(name = "EditVoice") {
            materialPath {
                moveTo(1f, 20f)
                lineTo(6f, 19.5f)
                lineTo(10.5f, 10.5f)
                lineTo(19f, 2f)
                horizontalLineTo(23f)
                verticalLineTo(8f)
                lineTo(15.5f, 15.5f)
                lineTo(6.5f, 21f)
                horizontalLineTo(1f)
                close()

                // The open wood facet separates the dark lead from the painted barrel.
                moveTo(9.5f, 16.5f)
                lineTo(11f, 17f)
                lineTo(15f, 14.5f)
                lineTo(15.5f, 12.5f)
                lineTo(13.5f, 13f)
                lineTo(14f, 11f)
                lineTo(11.5f, 11.5f)
                close()
            }
        }
    }

    // Speaker with opposing arrows joined to its left and right edges.
    val pan: ImageVector by lazy {
        materialIcon(name = "StereoPan") {
            materialPath {
                moveTo(2f, 12f)
                lineTo(7f, 7f)
                verticalLineTo(11f)
                horizontalLineTo(10f)
                verticalLineTo(13f)
                horizontalLineTo(7f)
                verticalLineTo(17f)
                close()
                moveTo(22f, 12f)
                lineTo(17f, 7f)
                verticalLineTo(11f)
                horizontalLineTo(14f)
                verticalLineTo(13f)
                horizontalLineTo(17f)
                verticalLineTo(17f)
                close()
            }
            materialPath {
                moveTo(8f, 9f)
                horizontalLineTo(10f)
                lineTo(15f, 4f)
                verticalLineTo(20f)
                lineTo(10f, 15f)
                horizontalLineTo(8f)
                close()
            }
        }
    }

    val cut: ImageVector by lazy {
        materialIcon(name = "CutEffects") {
            materialPath {
                // Centered warning triangle with a hollow interior.
                moveTo(12f, 3f)
                lineTo(22f, 21f)
                horizontalLineTo(2f)
                close()
                moveTo(12f, 7f)
                lineTo(5.4f, 19f)
                horizontalLineTo(18.6f)
                close()
            }
        }
    }

    // A tilted eraser with a broad sleeve, outlined rubber tip and erased line.
    val eraser: ImageVector by lazy {
        materialIcon(name = "Eraser") {
            materialPath {
                moveTo(14f, 2f)
                lineTo(22f, 10f)
                lineTo(11f, 21f)
                lineTo(7f, 21f)
                lineTo(2f, 16f)
                close()
                moveTo(5f, 16f)
                lineTo(8f, 19f)
                lineTo(10f, 19f)
                lineTo(19f, 10f)
                lineTo(14f, 5f)
                close()
            }
            materialPath {
                moveTo(14f, 2f)
                lineTo(22f, 10f)
                lineTo(17f, 15f)
                lineTo(9f, 7f)
                close()
                moveTo(15f, 21f)
                lineTo(23f, 21f)
                lineTo(23f, 23f)
                lineTo(15f, 23f)
                close()
            }
        }
    }

    // Five piano keys, with notches for the two-then-one black-key grouping.
    val keyboard: ImageVector by lazy {
        materialIcon(name = "KeyboardSnippet") {
            repeat(5) { key ->
                val x = 2f + key * 4f
                val leftNotch = key in listOf(1, 2, 4)
                val rightNotch = key in listOf(0, 1, 3)
                materialPath {
                    moveTo(x, 19f)
                    lineTo(x, if (leftNotch) 12f else 5f)
                    if (leftNotch) {
                        lineTo(x + 1f, 12f)
                        lineTo(x + 1f, 5f)
                    }
                    lineTo(x + if (rightNotch) 2.5f else 3.5f, 5f)
                    if (rightNotch) {
                        verticalLineTo(12f)
                        horizontalLineTo(x + 3.5f)
                    }
                    verticalLineTo(19f)
                    close()
                }
            }
            this
        }
    }

    val casino: ImageVector by lazy {
        materialIcon(name = "Filled.Casino") {
            materialPath {
                moveTo(19.0f, 3.0f)
                lineTo(5.0f, 3.0f)
                curveToRelative(-1.1f, 0.0f, -2.0f, 0.9f, -2.0f, 2.0f)
                verticalLineToRelative(14.0f)
                curveToRelative(0.0f, 1.1f, 0.9f, 2.0f, 2.0f, 2.0f)
                horizontalLineToRelative(14.0f)
                curveToRelative(1.1f, 0.0f, 2.0f, -0.9f, 2.0f, -2.0f)
                lineTo(21.0f, 5.0f)
                curveToRelative(0.0f, -1.1f, -0.9f, -2.0f, -2.0f, -2.0f)
                close()
                moveTo(7.5f, 18.0f)
                curveToRelative(-0.83f, 0.0f, -1.5f, -0.67f, -1.5f, -1.5f)
                reflectiveCurveTo(6.67f, 15.0f, 7.5f, 15.0f)
                reflectiveCurveToRelative(1.5f, 0.67f, 1.5f, 1.5f)
                reflectiveCurveTo(8.33f, 18.0f, 7.5f, 18.0f)
                close()
                moveTo(7.5f, 9.0f)
                curveTo(6.67f, 9.0f, 6.0f, 8.33f, 6.0f, 7.5f)
                reflectiveCurveTo(6.67f, 6.0f, 7.5f, 6.0f)
                reflectiveCurveTo(9.0f, 6.67f, 9.0f, 7.5f)
                reflectiveCurveTo(8.33f, 9.0f, 7.5f, 9.0f)
                close()
                moveTo(12.0f, 13.5f)
                curveToRelative(-0.83f, 0.0f, -1.5f, -0.67f, -1.5f, -1.5f)
                reflectiveCurveToRelative(0.67f, -1.5f, 1.5f, -1.5f)
                reflectiveCurveToRelative(1.5f, 0.67f, 1.5f, 1.5f)
                reflectiveCurveToRelative(-0.67f, 1.5f, -1.5f, 1.5f)
                close()
                moveTo(16.5f, 18.0f)
                curveToRelative(-0.83f, 0.0f, -1.5f, -0.67f, -1.5f, -1.5f)
                reflectiveCurveToRelative(0.67f, -1.5f, 1.5f, -1.5f)
                reflectiveCurveToRelative(1.5f, 0.67f, 1.5f, 1.5f)
                reflectiveCurveToRelative(-0.67f, 1.5f, -1.5f, 1.5f)
                close()
                moveTo(16.5f, 9.0f)
                curveToRelative(-0.83f, 0.0f, -1.5f, -0.67f, -1.5f, -1.5f)
                reflectiveCurveTo(15.67f, 6.0f, 16.5f, 6.0f)
                reflectiveCurveToRelative(1.5f, 0.67f, 1.5f, 1.5f)
                reflectiveCurveTo(17.33f, 9.0f, 16.5f, 9.0f)
                close()
            }
        }
    }

    val chevronLeft: ImageVector by lazy {
        materialIcon(name = "Filled.ChevronLeft") {
            materialPath {
                moveTo(15.41f, 7.41f)
                lineTo(14.0f, 6.0f)
                lineToRelative(-6.0f, 6.0f)
                lineToRelative(6.0f, 6.0f)
                lineToRelative(1.41f, -1.41f)
                lineTo(10.83f, 12.0f)
                close()
            }
        }
    }

    val chevronRight: ImageVector by lazy {
        materialIcon(name = "Filled.ChevronRight") {
            materialPath {
                moveTo(10.0f, 6.0f)
                lineTo(8.59f, 7.41f)
                lineTo(13.17f, 12.0f)
                lineToRelative(-4.58f, 4.59f)
                lineTo(10.0f, 18.0f)
                lineToRelative(6.0f, -6.0f)
                close()
            }
        }
    }

    val remove: ImageVector by lazy {
        materialIcon(name = "Filled.Remove") {
            materialPath {
                moveTo(19.0f, 13.0f)
                horizontalLineTo(5.0f)
                verticalLineToRelative(-2.0f)
                horizontalLineToRelative(14.0f)
                verticalLineToRelative(2.0f)
                close()
            }
        }
    }

    val fileDownload: ImageVector by lazy {
        materialIcon(name = "Filled.FileDownload") {
            materialPath {
                moveTo(19.0f, 9.0f)
                horizontalLineToRelative(-4.0f)
                verticalLineTo(3.0f)
                horizontalLineTo(9.0f)
                verticalLineToRelative(6.0f)
                horizontalLineTo(5.0f)
                lineToRelative(7.0f, 7.0f)
                lineToRelative(7.0f, -7.0f)
                close()
                moveTo(5.0f, 18.0f)
                verticalLineToRelative(2.0f)
                horizontalLineToRelative(14.0f)
                verticalLineToRelative(-2.0f)
                horizontalLineTo(5.0f)
                close()
            }
        }
    }
}
