package com.howmuch.app.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AssignmentReturn
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.automirrored.rounded.TrendingDown
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.CardGiftcard
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.Flight
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LocalHospital
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Redeem
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Restaurant
import androidx.compose.material.icons.rounded.Savings
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.ShoppingBag
import androidx.compose.material.icons.rounded.ShoppingBasket
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Work
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.howmuch.app.data.local.entity.CategoryEntity
import com.howmuch.app.domain.model.TransactionType

fun iconForCategoryKey(iconKey: String?, type: TransactionType): ImageVector {
    if (type == TransactionType.TRANSFER) return Icons.Rounded.SwapHoriz
    if (type == TransactionType.REFUND && (iconKey.isNullOrBlank() || iconKey == "help_outline")) {
        return Icons.Rounded.Replay
    }
    return when (iconKey) {
        "restaurant" -> Icons.Rounded.Restaurant
        "directions_car" -> Icons.Rounded.DirectionsCar
        "shopping_bag" -> Icons.Rounded.ShoppingBag
        "shopping_basket" -> Icons.Rounded.ShoppingBasket
        "sports_esports" -> Icons.Rounded.SportsEsports
        "home" -> Icons.Rounded.Home
        "local_hospital" -> Icons.Rounded.LocalHospital
        "card_giftcard" -> Icons.Rounded.CardGiftcard
        "school" -> Icons.Rounded.School
        "phone_android" -> Icons.Rounded.PhoneAndroid
        "flight" -> Icons.Rounded.Flight
        "payments" -> Icons.Rounded.Payments
        "work" -> Icons.Rounded.Work
        "trending_up" -> Icons.AutoMirrored.Rounded.TrendingUp
        "trending_down" -> Icons.AutoMirrored.Rounded.TrendingDown
        "savings" -> Icons.Rounded.Savings
        "redeem" -> Icons.Rounded.Redeem
        "account_balance_wallet" -> Icons.Rounded.AccountBalanceWallet
        "add_circle_outline" -> Icons.Rounded.AddCircleOutline
        "assignment_return" -> Icons.AutoMirrored.Rounded.AssignmentReturn
        "emoji_events" -> Icons.Rounded.EmojiEvents
        "receipt_long" -> Icons.AutoMirrored.Rounded.ReceiptLong
        "more_horiz" -> Icons.Rounded.MoreHoriz
        "help_outline" -> Icons.AutoMirrored.Rounded.HelpOutline
        else -> Icons.Rounded.Category
    }
}

fun parseCategoryColor(hex: String?, fallback: Color): Color {
    if (hex.isNullOrBlank()) return fallback
    return runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(fallback)
}

@Composable
fun CategoryIconWell(
    category: CategoryEntity?,
    type: TransactionType,
    size: Dp = 40.dp,
    modifier: Modifier = Modifier
) {
    val dark = isSystemInDarkTheme()
    val fallback = colorForTransactionType(type)
    val baseColor = when (type) {
        TransactionType.TRANSFER -> colorForTransactionType(TransactionType.TRANSFER)
        TransactionType.REFUND -> colorForTransactionType(TransactionType.REFUND)
        else -> parseCategoryColor(category?.colorHex, fallback)
    }
    val tintColor = if (dark) baseColor.copy(alpha = 0.95f) else baseColor
    val bgColor = baseColor.copy(alpha = if (dark) 0.22f else 0.14f)
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(bgColor),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = iconForCategoryKey(category?.iconKey, type),
            contentDescription = null,
            tint = tintColor,
            modifier = Modifier.size(size * 0.52f)
        )
    }
}
