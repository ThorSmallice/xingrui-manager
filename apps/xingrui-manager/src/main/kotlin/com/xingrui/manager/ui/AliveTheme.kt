package com.xingrui.manager.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlin.math.min

val LocalStoragePermissionsVersion = compositionLocalOf { 0 }

@Immutable
data class AliveColors(
    val background: Color, val card: Color, val control: Color, val stroke: Color,
    val text: Color, val muted: Color, val dim: Color, val blue: Color,
    val green: Color, val amber: Color, val red: Color, val onAccent: Color,
    val selection: Color, val dangerSurface: Color = Color(0xFFB3261E),
)

private val DayColors = AliveColors(
    background = Color.White, card = Color(0xFFF5F6F8), control = Color(0xFFEAECF0), stroke = Color(0xFFDADDE3),
    text = Color(0xFF151619), muted = Color(0xFF555860), dim = Color(0xFF8B8E96), blue = Color(0xFF1263DF),
    green = Color(0xFF006B47), amber = Color(0xFF895000), red = Color(0xFFB3261E), onAccent = Color.White,
    selection = Color(0xFFE5EEFF),
)
private val NightColors = AliveColors(
    background = Color.Black, card = Color(0xFF151517), control = Color(0xFF252528), stroke = Color(0xFF36373D),
    text = Color(0xFFF5F5F7), muted = Color(0xFFB7B9C0), dim = Color(0xFF777A84), blue = Color(0xFF9CC2FF),
    green = Color(0xFF71DEB0), amber = Color(0xFFF5C577), red = Color(0xFFFFB4AB), onAccent = Color(0xFF092149),
    selection = Color(0xFF1C2D48),
)
private val LocalAliveColors = staticCompositionLocalOf { DayColors }
val LocalDarkAppearance = compositionLocalOf { false }

object Alive {
    val colors: AliveColors @Composable get() = LocalAliveColors.current
    val Background: Color @Composable get() = colors.background
    val Card: Color @Composable get() = colors.card
    val Control: Color @Composable get() = colors.control
    val Stroke: Color @Composable get() = colors.stroke
    val Text: Color @Composable get() = colors.text
    val Muted: Color @Composable get() = colors.muted
    val Dim: Color @Composable get() = colors.dim
    val Blue: Color @Composable get() = colors.blue
    val Cyan: Color @Composable get() = colors.blue
    val Green: Color @Composable get() = colors.green
    val Amber: Color @Composable get() = colors.amber
    val Red: Color @Composable get() = colors.red
    val OnAccent: Color @Composable get() = colors.onAccent
    val Selection: Color @Composable get() = colors.selection
}

/** One scaling layer for the 1280×720 design; color follows an explicit or system mode. */
@Composable
fun ManagerTheme(mode: ThemeMode = ThemeMode.SYSTEM, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val dark = mode.isDark(androidx.compose.foundation.isSystemInDarkTheme())
    val colors = if (dark) NightColors else DayColors
    val scheme = if (dark) darkColorScheme(
        primary = colors.blue, onPrimary = colors.onAccent, primaryContainer = colors.selection, onPrimaryContainer = colors.blue,
        secondary = colors.blue, onSecondary = colors.onAccent, secondaryContainer = colors.selection, onSecondaryContainer = colors.text,
        background = colors.background, onBackground = colors.text, surface = colors.card, onSurface = colors.text,
        surfaceVariant = colors.control, onSurfaceVariant = colors.muted, surfaceContainer = colors.card,
        surfaceContainerHigh = colors.control, surfaceContainerHighest = colors.control, surfaceTint = Color.Transparent,
        outline = colors.muted, outlineVariant = colors.stroke, error = colors.red, onError = Color(0xFF690005),
    ) else lightColorScheme(
        primary = colors.blue, onPrimary = colors.onAccent, primaryContainer = colors.selection, onPrimaryContainer = colors.blue,
        secondary = colors.blue, onSecondary = colors.onAccent, secondaryContainer = colors.selection, onSecondaryContainer = colors.text,
        background = colors.background, onBackground = colors.text, surface = colors.card, onSurface = colors.text,
        surfaceVariant = colors.control, onSurfaceVariant = colors.muted, surfaceContainer = colors.card,
        surfaceContainerHigh = colors.control, surfaceContainerHighest = colors.control, surfaceTint = Color.Transparent,
        outline = colors.muted, outlineVariant = colors.stroke, error = colors.red, onError = Color.White,
    )
    CompositionLocalProvider(LocalAliveColors provides colors, LocalDarkAppearance provides dark) {
        BoxWithConstraints(Modifier.fillMaxSize().background(colors.background)) {
            val scale = min(maxWidth.value / 1280f, maxHeight.value / 720f).coerceAtLeast(.3f)
            val dpr = (density.density / 1.5f).coerceIn(.94f, 1.22f)
            CompositionLocalProvider(LocalDensity provides Density(density.density * scale, density.fontScale * dpr)) {
                MaterialTheme(
                    colorScheme = scheme,
                    shapes = Shapes(
                        extraSmall = RoundedCornerShape(6.dp), small = RoundedCornerShape(8.dp),
                        medium = RoundedCornerShape(10.dp), large = RoundedCornerShape(12.dp), extraLarge = RoundedCornerShape(14.dp),
                    ),
                    typography = Typography(
                        headlineSmall = androidx.compose.ui.text.TextStyle(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold),
                        titleLarge = androidx.compose.ui.text.TextStyle(fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
                        titleMedium = androidx.compose.ui.text.TextStyle(fontSize = 18.sp, lineHeight = 25.sp, fontWeight = FontWeight.Medium),
                        bodyLarge = androidx.compose.ui.text.TextStyle(fontSize = 17.sp, lineHeight = 25.sp),
                        bodyMedium = androidx.compose.ui.text.TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
                        bodySmall = androidx.compose.ui.text.TextStyle(fontSize = 13.sp, lineHeight = 19.sp),
                        labelLarge = androidx.compose.ui.text.TextStyle(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium),
                    ),
                ) {
                    CompositionLocalProvider(LocalContentColor provides colors.text, content = content)
                }
            }
        }
    }
}

@Composable
fun GlassCard(modifier: Modifier = Modifier, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier, shape = RoundedCornerShape(12.dp), color = Alive.Card, contentColor = Alive.Text,
        border = BorderStroke(1.dp, Alive.Stroke)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}

@Composable
fun LineIcon(resource: Int, modifier: Modifier = Modifier, tint: Color = Alive.Muted) {
    Icon(painterResource(resource), contentDescription = null, tint = tint, modifier = modifier.size(22.dp))
}

@Composable
fun ActionButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
                 primary: Boolean = false, enabled: Boolean = true, danger: Boolean = false) {
    val shape = RoundedCornerShape(8.dp)
    val background = when { !enabled -> Alive.Control; primary -> Alive.Blue; else -> Alive.Control }
    val foreground = when { !enabled -> Alive.Dim; danger -> Alive.Red; primary -> Alive.OnAccent; else -> Alive.Text }
    Box(modifier.defaultMinSize(minHeight = 44.dp).clip(shape).background(background)
        .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
        .padding(horizontal = 15.dp, vertical = 11.dp), contentAlignment = Alignment.Center) {
        Text(label, color = foreground, style = MaterialTheme.typography.labelLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun KeyValue(label: String, value: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Alive.Muted, modifier = Modifier.weight(.8f), maxLines = 1)
        Text(value, modifier = Modifier.weight(1.2f), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun StatusNote(text: String, error: Boolean = false) {
    if (text.isNotBlank()) Text(text, style = MaterialTheme.typography.bodySmall,
        color = if (error) Alive.Amber else Alive.Muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
}

@Composable
fun ConfirmDialog(title: String, message: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = { Text(message) },
        confirmButton = { TextButton(onClick = { onDismiss(); onConfirm() }) { Text("确认", color = Alive.Red) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}

/** The revealed action occupies its own width; no red layer shows through the glass row. */
@Composable
fun SwipeDeleteRow(id: String, openId: String?, onOpen: (String?) -> Unit,
                   onDelete: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val dangerSurface = Alive.colors.dangerSurface
    val density = LocalDensity.current
    val actionWidth = 100.dp
    val maxPx = with(density) { actionWidth.toPx() }
    var drag by remember(id, openId) { mutableFloatStateOf(if (id == openId) maxPx else 0f) }
    BoxWithConstraints(modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).pointerInput(id, openId) {
        detectHorizontalDragGestures(onHorizontalDrag = { change, amount ->
            change.consume(); drag = (drag - amount).coerceIn(0f, maxPx)
        }, onDragEnd = { onOpen(if (drag > maxPx / 2) id else null); drag = if (drag > maxPx / 2) maxPx else 0f },
            onDragCancel = { drag = if (id == openId) maxPx else 0f })
    }) {
        val reveal = with(density) { drag.toDp() }
        val rowWidth = maxWidth
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width((rowWidth - reveal).coerceAtLeast(0.dp)).clipToBounds()) {
                Box(Modifier.requiredWidth(rowWidth).offset(x = -reveal)) { content() }
            }
            if (reveal > 0.dp) Box(Modifier.width(reveal).heightIn(min = 64.dp).background(dangerSurface)
                .clickable(onClick = onDelete), contentAlignment = Alignment.Center) { Text("删除", color = Color.White, maxLines = 1) }
        }
    }
}
