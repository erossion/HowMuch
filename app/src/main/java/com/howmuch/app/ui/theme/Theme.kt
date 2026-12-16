package com.howmuch.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.howmuch.app.domain.model.TransactionType

object HowMuchColors {
    val ExpenseLight = Color(0xFFD32F2F)
    val ExpenseDark = Color(0xFFFF8A80)
    val IncomeLight = Color(0xFF2E7D32)
    val IncomeDark = Color(0xFF81C784)
    val TransferLight = Color(0xFF1565C0)
    val TransferDark = Color(0xFF82B1FF)
    val RefundLight = Color(0xFF00838F)
    val RefundDark = Color(0xFF4DD0E1)
    val WarningAmber = Color(0xFFEF6C00)
}

@Composable
fun colorForTransactionType(type: TransactionType): Color {
    val dark = isSystemInDarkTheme()
    return when (type) {
        TransactionType.EXPENSE -> if (dark) HowMuchColors.ExpenseDark else HowMuchColors.ExpenseLight
        TransactionType.INCOME -> if (dark) HowMuchColors.IncomeDark else HowMuchColors.IncomeLight
        TransactionType.TRANSFER -> if (dark) HowMuchColors.TransferDark else HowMuchColors.TransferLight
        TransactionType.REFUND -> if (dark) HowMuchColors.RefundDark else HowMuchColors.RefundLight
    }
}

fun tabularNumberStyle(base: TextStyle, bold: Boolean = false): TextStyle = base.copy(
    fontFamily = FontFamily.SansSerif,
    fontFeatureSettings = "tnum",
    fontWeight = if (bold) FontWeight.SemiBold else base.fontWeight
)

private val FallbackLight = lightColorScheme(
    primary = Color(0xFF1B5E20),
    secondary = Color(0xFF00695C),
    tertiary = Color(0xFF1565C0)
)

private val FallbackDark = darkColorScheme(
    primary = Color(0xFF81C784),
    secondary = Color(0xFF80CBC4),
    tertiary = Color(0xFF82B1FF)
)

@Composable
fun HowMuchTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> FallbackDark
        else -> FallbackLight
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
