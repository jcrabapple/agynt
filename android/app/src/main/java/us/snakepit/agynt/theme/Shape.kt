package us.snakepit.agynt.theme

import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

object AgyntShapes {
    val dock = RoundedCornerShape(28.dp)
    val sheetTop = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val cardExpressive = RoundedCornerShape(24.dp)
    val cardExpressiveTop = cardExpressive.copy(
        bottomStart = CornerSize(0.dp),
        bottomEnd = CornerSize(0.dp),
    )
    val userBubble = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 24.dp, bottomEnd = 8.dp)
    val cardRow = RoundedCornerShape(20.dp)
    val compactRow = RoundedCornerShape(14.dp)
    val compactRowTop = compactRow.copy(
        bottomStart = CornerSize(0.dp),
        bottomEnd = CornerSize(0.dp),
    )
    val compactRowBottom = compactRow.copy(
        topStart = CornerSize(0.dp),
        topEnd = CornerSize(0.dp),
    )
    val iconBox = RoundedCornerShape(12.dp)
    val pill = RoundedCornerShape(999.dp)

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    val materialShapes = Shapes(
        extraSmall = RoundedCornerShape(4.dp),
        small = RoundedCornerShape(8.dp),
        medium = RoundedCornerShape(12.dp),
        large = RoundedCornerShape(16.dp),
        largeIncreased = RoundedCornerShape(20.dp),
        extraLarge = RoundedCornerShape(28.dp),
    )
}
