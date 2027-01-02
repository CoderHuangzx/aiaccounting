package com.aiaccounting.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.aiaccounting.ui.theme.BrandBlue
import com.aiaccounting.ui.theme.IncomeGreen
import com.aiaccounting.ui.theme.TextSub

internal enum class SettingIcon(val color: Color) {
    AUTO(BrandBlue), CATEGORY(Color(0xFF7650DC)), IMPORT(IncomeGreen), EXPORT(Color(0xFF087CA8)), LOG(TextSub),
}

@Composable
internal fun SettingsIcon(icon: SettingIcon) {
    val color = icon.color
    Canvas(
        Modifier.size(40.dp).background(color.copy(alpha = 0.10f), RoundedCornerShape(13.dp)).padding(9.dp),
    ) {
        val unit = size.minDimension / 24f
        val stroke = Stroke(width = unit * 1.9f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun line(x1: Int, y1: Int, x2: Int, y2: Int) {
            drawLine(color, Offset(x1 * unit, y1 * unit), Offset(x2 * unit, y2 * unit), stroke.width, StrokeCap.Round)
        }
        when (icon) {
            SettingIcon.AUTO -> drawPath(Path().apply {
                moveTo(14 * unit, 2 * unit)
                lineTo(4 * unit, 14 * unit)
                lineTo(11 * unit, 14 * unit)
                lineTo(10 * unit, 22 * unit)
                lineTo(20 * unit, 10 * unit)
                lineTo(13 * unit, 10 * unit)
                close()
            }, color, style = stroke)
            SettingIcon.CATEGORY -> repeat(4) { index ->
                drawRoundRect(
                    color, Offset((3 + index % 2 * 11) * unit, (3 + index / 2 * 11) * unit),
                    Size(7 * unit, 7 * unit), CornerRadius(2 * unit), style = stroke,
                )
            }
            SettingIcon.IMPORT, SettingIcon.EXPORT -> {
                val up = icon == SettingIcon.EXPORT
                val tip = if (up) 3 else 15
                line(12, 3, 12, 15)
                line(7, if (up) 8 else 10, 12, tip)
                line(17, if (up) 8 else 10, 12, tip)
                line(3, 16, 3, 21)
                line(3, 21, 21, 21)
                line(21, 21, 21, 16)
            }
            SettingIcon.LOG -> {
                drawCircle(color, 9 * unit, style = stroke)
                line(12, 7, 12, 12)
                line(12, 12, 16, 14)
            }
        }
    }
}
