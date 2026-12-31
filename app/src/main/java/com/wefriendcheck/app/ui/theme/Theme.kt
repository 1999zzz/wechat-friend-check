package com.wefriendcheck.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.wefriendcheck.app.model.FriendStatus

val WeChatEmerald = Color(0xFF07C160)
val WeChatEmeraldDark = Color(0xFF059E4E)
val SlateInk = Color(0xFF1A2220)
val SoftSurface = Color(0xFFF4F7F5)
val CardWhite = Color(0xFFFFFFFF)
val CoralRed = Color(0xFFD93F3C)
val WarmAmber = Color(0xFFD97706)
val DeepBlue = Color(0xFF1D62B8)
val NeutralSlate = Color(0xFF5C6B66)

private val LightColors = lightColorScheme(
    primary = WeChatEmerald,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD5F5E3),
    onPrimaryContainer = Color(0xFF064E29),
    secondary = DeepBlue,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDEAFF),
    onSecondaryContainer = Color(0xFF10386B),
    background = SoftSurface,
    onBackground = SlateInk,
    surface = CardWhite,
    onSurface = SlateInk,
    surfaceVariant = Color(0xFFE7ECE9),
    onSurfaceVariant = Color(0xFF4A5853),
    error = CoralRed,
    onError = Color.White,
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF2ED573),
    onPrimary = Color(0xFF042914),
    primaryContainer = Color(0xFF0A4D27),
    onPrimaryContainer = Color(0xFFCFF7DF),
    secondary = Color(0xFF7CB4FF),
    onSecondary = Color(0xFF09254A),
    background = Color(0xFF111614),
    onBackground = Color(0xFFE8F0EC),
    surface = Color(0xFF18201D),
    onSurface = Color(0xFFE8F0EC),
    surfaceVariant = Color(0xFF24302B),
    onSurfaceVariant = Color(0xFFA7B6B0),
    error = Color(0xFFFF6B68),
    onError = Color(0xFF3E0A09),
)

fun statusColor(status: FriendStatus): Color = when (status) {
    FriendStatus.NORMAL -> WeChatEmeraldDark
    FriendStatus.DELETED -> CoralRed
    FriendStatus.BLOCKED -> Color(0xFFB71C1C)
    FriendStatus.ACCOUNT_ABNORMAL -> WarmAmber
    FriendStatus.UNVERIFIED_OR_CANNOT_RECEIVE -> DeepBlue
    FriendStatus.UNKNOWN -> NeutralSlate
    FriendStatus.RATE_LIMITED -> Color(0xFF9C27B0)
}

@Composable
fun WeFriendCheckTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}
