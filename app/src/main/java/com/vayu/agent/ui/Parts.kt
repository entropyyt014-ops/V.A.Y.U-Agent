package com.vayu.agent.ui

import android.provider.Settings
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vayu.agent.R
import kotlinx.coroutines.delay
import kotlin.random.Random

/** Paper, ink and one sunflower. Flat fills and outlines only: nothing here costs a redraw loop. */
object V {
    val Paper = Color(0xFFFAF7F0)
    val Card = Color(0xFFFFFFFF)
    val Ink = Color(0xFF1A1A1A)
    val Muted = Color(0xFF6E6A62)
    val Faint = Color(0xFFB4AEA2)
    val Hair = Color(0xFFE6E1D6)
    val Sun = Color(0xFFFFD84D)
    val SunSoft = Color(0xFFFFF3C4)
    val Ok = Color(0xFF2E8B57)
    val Bad = Color(0xFFD93B3B)
    val Round = RoundedCornerShape(18.dp)
    val Stroke = 2.dp
}

/** White card with the thick ink outline of the doodle style. */
fun Modifier.inked(shape: Shape = V.Round, fill: Color = V.Card, stroke: Dp = V.Stroke): Modifier =
    this.clip(shape).background(fill, shape).border(stroke, V.Ink, shape)

/** System animations off (Developer options or accessibility): keep everything still. */
@Composable
fun motionOn(): Boolean {
    val ctx = LocalContext.current
    return remember {
        Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f
    }
}

/**
 * Aurora, the bot. Two vector layers (body, eyes) the system rasterizes once; blinking and
 * bobbing only move those layers (graphicsLayer), so they never recompose or redraw the art.
 * Blinks are a few frames every few seconds; [bob] runs only while a task is active.
 */
@Composable
fun Aurora(@DrawableRes pose: Int, size: Dp, modifier: Modifier = Modifier, bob: Boolean = false, lookDown: Boolean = false) {
    val motion = motionOn()
    val lid = remember { Animatable(1f) }
    if (motion) LaunchedEffect(Unit) {
        while (true) {
            delay(2600L + Random.nextLong(2800))
            lid.animateTo(0.12f, tween(70))
            lid.animateTo(1f, tween(110))
        }
    }
    val px = with(LocalDensity.current) { size.toPx() }
    val float = if (bob && motion) {
        rememberInfiniteTransition(label = "bob").animateFloat(
            initialValue = 0f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "bob",
        )
    } else null
    Box(
        modifier.size(size).graphicsLayer { translationY = -(float?.value ?: 0f) * px * 0.035f },
    ) {
        Image(painterResource(pose), contentDescription = "Aurora, VAYU's bot", modifier = Modifier.fillMaxSize())
        Image(
            painterResource(R.drawable.aurora_eyes), contentDescription = null,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                transformOrigin = TransformOrigin(0.5f, 52.5f / 120f)
                scaleY = lid.value
                translationY = if (lookDown) px * 0.025f else 0f
            },
        )
    }
}

@Composable
fun Header(chip: String, chipColor: Color, onSettings: (() -> Unit)? = null, onBack: (() -> Unit)? = null, title: String = "VAYU") {
    Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) {
            IconTap(R.drawable.ic_back, "Back", onBack)
            Spacer(Modifier.width(6.dp))
        } else {
            Image(painterResource(R.drawable.aurora_logo), contentDescription = null, modifier = Modifier.size(34.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(title, color = V.Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = if (onBack == null) 0.5.sp else 0.sp)
        Spacer(Modifier.weight(1f))
        if (chip.isNotEmpty()) Chip(chip, chipColor)
        if (onSettings != null) {
            Spacer(Modifier.width(6.dp))
            IconTap(R.drawable.ic_settings, "Settings", onSettings)
        }
    }
}

@Composable
fun Chip(text: String, fill: Color) {
    Text(
        text, color = V.Ink, fontSize = 12.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.clip(CircleShape).background(fill).padding(horizontal = 11.dp, vertical = 5.dp),
    )
}

@Composable
fun IconTap(@DrawableRes icon: Int, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(40.dp).clip(CircleShape).clickable(onClickLabel = label, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(painterResource(icon), contentDescription = null, tint = V.Ink, modifier = Modifier.size(22.dp)) }
}

/** Full-width outlined button with a leading icon (the Home quick actions). */
@Composable
fun ActionRow(text: String, @DrawableRes icon: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().height(54.dp).inked(RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = V.Ink, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Text(text, color = V.Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
    }
}

enum class Btn { INK, SUN, OUTLINE, DANGER }

@Composable
fun InkButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: Btn = Btn.OUTLINE,
    @DrawableRes icon: Int? = null,
    height: Dp = 50.dp,
    lead: (@Composable () -> Unit)? = null,
) {
    val shape = RoundedCornerShape(14.dp)
    val (fill, fg) = when (kind) {
        Btn.INK -> V.Ink to Color.White
        Btn.SUN -> V.Sun to V.Ink
        Btn.OUTLINE -> V.Card to V.Ink
        Btn.DANGER -> V.Card to V.Bad
    }
    Row(
        modifier.height(height).clip(shape).background(fill, shape)
            .border(V.Stroke, if (kind == Btn.DANGER) V.Bad else V.Ink, shape)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        lead?.invoke()
        if (icon != null) {
            Icon(painterResource(icon), contentDescription = null, tint = fg, modifier = Modifier.size(19.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, color = fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), color = V.Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.4.sp, modifier = modifier)
}

/** Outlined section card with a title. */
@Composable
fun Section(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().inked().padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(title, color = V.Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        content()
    }
}

/** Single-line ink-outlined text field. [trailing] sits inside the outline on the right. */
@Composable
fun InkField(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    label: String = placeholder,
    big: Boolean = false,
    secret: Boolean = false,
    ime: ImeAction = ImeAction.Done,
    onIme: () -> Unit = {},
    trailing: (@Composable () -> Unit)? = null,
) {
    val style = TextStyle(color = V.Ink, fontSize = if (big) 18.sp else 15.sp)
    Row(
        modifier.fillMaxWidth().height(if (big) 62.dp else 52.dp).inked(RoundedCornerShape(if (big) 18.dp else 14.dp))
            .padding(start = 18.dp, end = if (trailing != null) 8.dp else 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(placeholder, style = style.copy(color = V.Faint), maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicTextField(
                value = value, onValueChange = onChange, singleLine = true, textStyle = style,
                cursorBrush = SolidColor(V.Ink),
                visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(
                    imeAction = ime,
                    keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text,
                ),
                keyboardActions = KeyboardActions(onDone = { onIme() }, onSend = { onIme() }, onGo = { onIme() }),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
            )
        }
        trailing?.invoke()
    }
}

/** The round yellow send button. */
@Composable
fun SendButton(enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).clip(CircleShape).background(if (enabled) V.Sun else V.Hair, CircleShape)
            .border(V.Stroke, V.Ink, CircleShape).clickable(enabled = enabled, onClickLabel = "Send", role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "Send" },
        contentAlignment = Alignment.Center,
    ) { Icon(painterResource(R.drawable.ic_send), contentDescription = null, tint = V.Ink, modifier = Modifier.size(21.dp)) }
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier, color: Color = V.Muted, center: Boolean = false) {
    Text(text, color = color, fontSize = 13.sp, lineHeight = 18.sp, modifier = modifier, textAlign = if (center) TextAlign.Center else null)
}

/** Relative time, short: "now", "2m ago", "3h ago", "Tue". */
fun ago(t: Long, now: Long = System.currentTimeMillis()): String {
    val s = (now - t) / 1000
    return when {
        s < 45 -> "now"
        s < 3600 -> "${(s + 30) / 60}m ago"
        s < 86_400 -> "${s / 3600}h ago"
        s < 7 * 86_400 -> "${s / 86_400}d ago"
        else -> java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault()).format(java.util.Date(t))
    }
}
