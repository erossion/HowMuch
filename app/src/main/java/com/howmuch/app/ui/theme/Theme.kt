package com.howmuch.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.howmuch.app.domain.model.TransactionType

object HowMuchColors {
    val ExpenseLight = Color(0xFFB9382F)
    val ExpenseDark = Color(0xFFF49891)
    val IncomeLight = Color(0xFF1A7449)
    val IncomeDark = Color(0xFF7ED4A3)
    val TransferLight = Color(0xFF1F5DA0)
    val TransferDark = Color(0xFF8ABAF2)
    val RefundLight = Color(0xFF0E747B)
    val RefundDark = Color(0xFF73D2D8)
    val WarningAmber = Color(0xFFB45A09)
    val WarningAmberDark = Color(0xFFF0B66A)
    val WarningContainerLight = Color(0xFFFDF0DF)
    val WarningContainerDark = Color(0xFF3E2D14)
    val HeroPineStart = Color(0xFF0B5048)
    val HeroPineContainerDark = Color(0xFF134840)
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

@Composable
fun warningColor(): Color = if (isSystemInDarkTheme()) HowMuchColors.WarningAmberDark else HowMuchColors.WarningAmber

@Composable
fun warningContainerColor(): Color =
    if (isSystemInDarkTheme()) HowMuchColors.WarningContainerDark else HowMuchColors.WarningContainerLight

fun tabularNumberStyle(base: TextStyle, bold: Boolean = false): TextStyle = base.copy(
    fontFamily = FontFamily.SansSerif,
    fontFeatureSettings = "tnum",
    fontWeight = if (bold) FontWeight.SemiBold else base.fontWeight
)

fun maskMoney(text: String, hideAmounts: Boolean): String = if (hideAmounts) "••••" else text

private val embeddedMoneyRegex = Regex(
    """(?:[+\-−]?\s*[¥$€£]\s*\d[\d,]*(?:\.\d+)?)|(?:[+\-−]?\b(?:CNY|USD|HKD|EUR|GBP|JPY)\s*\d[\d,]*(?:\.\d+)?)|(?:[+\-−]?\b\d[\d,]*\.\d{1,2}\s*元?)|(?:[+\-−]?\b\d[\d,]*\s*元)""",
    RegexOption.IGNORE_CASE
)

fun maskEmbeddedMoney(text: String, hideAmounts: Boolean): String =
    if (!hideAmounts) text else embeddedMoneyRegex.replace(text, "••••")

fun Modifier.maskedMoneySemantics(hideAmounts: Boolean): Modifier =
    if (hideAmounts) semantics { contentDescription = "金额已隐藏" } else this

val HowMuchTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 34.sp,
        lineHeight = 40.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.5).sp
    ),
    headlineMedium = TextStyle(
        fontSize = 26.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.25).sp
    ),
    headlineSmall = TextStyle(
        fontSize = 21.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Bold
    ),
    titleLarge = TextStyle(
        fontSize = 19.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.SemiBold
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 17.sp
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium
    ),
    labelSmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.Medium
    )
)

private val FallbackLight = lightColorScheme(
    primary = Color(0xFF0F6A5A),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD4EFE6),
    onPrimaryContainer = Color(0xFF07362D),
    secondary = Color(0xFF3E645B),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE0EDE8),
    onSecondaryContainer = Color(0xFF17312B),
    tertiary = Color(0xFF285E73),
    tertiaryContainer = Color(0xFFD4EAF2),
    onTertiaryContainer = Color(0xFF0D303D),
    background = Color(0xFFF5F8F6),
    onBackground = Color(0xFF15201C),
    surface = Color(0xFFF5F8F6),
    onSurface = Color(0xFF15201C),
    surfaceVariant = Color(0xFFE2EBE6),
    onSurfaceVariant = Color(0xFF495952),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFEDF2EF),
    surfaceContainer = Color(0xFFE7EDE9),
    surfaceContainerHigh = Color(0xFFDFE7E2),
    surfaceContainerHighest = Color(0xFFD7E0DA),
    outlineVariant = Color(0xFFC4D1CA),
    error = Color(0xFFB9382F),
    errorContainer = Color(0xFFFCE5E3),
    onErrorContainer = Color(0xFF6B1712)
)

private val FallbackDark = darkColorScheme(
    primary = Color(0xFF84DEC6),
    onPrimary = Color(0xFF06382E),
    primaryContainer = Color(0xFF144D41),
    onPrimaryContainer = Color(0xFFC7F2E5),
    secondary = Color(0xFFA9CEC4),
    onSecondary = Color(0xFF18352E),
    secondaryContainer = Color(0xFF243B35),
    onSecondaryContainer = Color(0xFFD2E8E2),
    tertiary = Color(0xFF9ACDE0),
    tertiaryContainer = Color(0xFF1C4250),
    onTertiaryContainer = Color(0xFFC8EAF7),
    background = Color(0xFF101715),
    onBackground = Color(0xFFE2EBE7),
    surface = Color(0xFF101715),
    onSurface = Color(0xFFE2EBE7),
    surfaceVariant = Color(0xFF394640),
    onSurfaceVariant = Color(0xFFA2B5AC),
    surfaceContainerLowest = Color(0xFF0B110F),
    surfaceContainerLow = Color(0xFF18221F),
    surfaceContainer = Color(0xFF1D2824),
    surfaceContainerHigh = Color(0xFF26332E),
    surfaceContainerHighest = Color(0xFF303E39),
    outlineVariant = Color(0xFF3A4B44),
    error = Color(0xFFF49891),
    errorContainer = Color(0xFF561D19),
    onErrorContainer = Color(0xFFFFDAD6)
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
        typography = HowMuchTypography,
        content = content
    )
}
