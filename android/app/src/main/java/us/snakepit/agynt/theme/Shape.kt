package us.snakepit.agynt.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

object AgyntShapes {
    val dock = RoundedCornerShape(28.dp)
    val sheetTop = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val cardExpressive = RoundedCornerShape(24.dp)
    val userBubble = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 24.dp, bottomEnd = 8.dp)
    val cardRow = RoundedCornerShape(20.dp)
    val compactRow = RoundedCornerShape(14.dp)
    val iconBox = RoundedCornerShape(12.dp)
    val pill = RoundedCornerShape(999.dp)

    val materialShapes = Shapes(
        extraSmall = iconBox,
        small = compactRow,
        medium = cardRow,
        large = cardExpressive,
        extraLarge = dock,
    )
}
