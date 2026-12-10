package social.hop.ui.components

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import social.hop.ui.theme.HopTheme
import social.hop.util.rememberHaptics
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/*
 * chat lane: Hop's playful kit, for the fun corners (games, nudges, lists, countdowns, doodles).
 * Chunky pressable buttons, a check that pops, a confetti-and-cheer moment, a count that rolls
 * up, a wiggle, and tiny optional sounds. Every bounce and the confetti stop under reduced
 * motion. Other lanes are welcome to use them.
 */

/** The springs: a little overshoot. */
object PlayfulMotion {
    fun <T> bouncy() = spring<T>(dampingRatio = 0.5f, stiffness = Spring.StiffnessMediumLow)
    fun <T> snappy() = spring<T>(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium)
}

enum class PlayfulTone { Accent, Ink, Soft, Danger }

/**
 * A chunky rounded button with a darker bottom edge that presses down when tapped (it moves
 * down 3 dp and the edge goes), with a tick and a tiny tap sound.
 */
@Composable
fun PlayfulButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tone: PlayfulTone = PlayfulTone.Accent,
    enabled: Boolean = true,
    small: Boolean = false,
    leading: String? = null,
) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    val context = LocalContext.current
    val (face, ink) = when {
        !enabled -> c.raised to c.secondary
        tone == PlayfulTone.Accent -> PlayfulColors.accent(c.accent, c.isDark) to c.onAccent
        tone == PlayfulTone.Ink -> c.text to c.background
        tone == PlayfulTone.Danger -> c.danger to Color.White
        else -> c.raised to c.text
    }
    val edge = PlayfulColors.edge(face, c.isDark)
    val edgeDp = if (small) 3.dp else 4.dp
    var pressed by remember { mutableStateOf(false) }
    val press by animateFloatAsState(if (pressed && enabled) 1f else 0f, if (HopTheme.reducedMotion) tween(0) else PlayfulMotion.snappy(), label = "press")
    val shape = RoundedCornerShape(if (small) 14.dp else 16.dp)
    Box(
        modifier
            .heightIn(min = (if (small) 36.dp else 50.dp) + edgeDp)
            .semantics {
                role = Role.Button
                contentDescription = text
                if (enabled) onClick { onClick(); true }
            }
            .pointerInput(enabled, onClick) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onPress = {
                        pressed = true
                        val up = tryAwaitRelease()
                        pressed = false
                        if (up) {
                            haptics.tick()
                            PlayfulSounds.play(context, PlayfulSounds.Sound.Tap)
                            onClick()
                        }
                    },
                )
            },
        // A full-width button (fillMaxWidth on [modifier]) gets a full-width face.
        propagateMinConstraints = true,
    ) {
        // The edge, then the face over it, sinking into it as it's pressed.
        Box(Modifier.matchParentSize().padding(top = edgeDp).clip(shape).background(if (enabled) edge else c.hairline))
        Row(
            Modifier
                .padding(bottom = edgeDp)
                .graphicsLayer { translationY = press * edgeDp.toPx() }
                .clip(shape)
                .background(face)
                .heightIn(min = if (small) 36.dp else 50.dp)
                .padding(horizontal = if (small) 16.dp else 22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
        ) {
            if (leading != null) {
                Text(leading, style = HopTheme.type.body, color = ink)
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text,
                style = (if (small) HopTheme.type.callout else HopTheme.type.body).copy(fontWeight = FontWeight.Bold),
                color = ink,
                textAlign = TextAlign.Center,
            )
        }
    }
}

object PlayfulColors {
    /** The accent, a touch more saturated for the playful surfaces. */
    fun accent(base: Color, dark: Boolean): Color {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(base.toArgbCompat(), hsv)
        hsv[1] = (hsv[1] * 1.08f).coerceAtMost(1f)
        return Color(android.graphics.Color.HSVToColor(hsv))
    }

    /** The darker bottom edge under a face colour. */
    fun edge(face: Color, dark: Boolean): Color = lerp(face, Color.Black, if (dark) 0.45f else 0.22f)

    /** Confetti in the theme's colours. */
    @Composable
    fun confetti(): List<Color> {
        val c = HopTheme.colors
        return listOf(c.accent, c.kind.like, c.kind.reply, c.kind.repost, c.kind.follow, c.kind.mention)
    }

    private fun Color.toArgbCompat(): Int = android.graphics.Color.argb((alpha * 255).toInt(), (red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt())
}

/**
 * A round check that pops in with an overshoot when [checked] turns on (and a tick). Tap it to
 * toggle when [onToggle] is given.
 */
@Composable
fun PopCheck(checked: Boolean, modifier: Modifier = Modifier, size: Dp = 24.dp, onToggle: (() -> Unit)? = null, contentDescription: String? = null) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val scale = remember { Animatable(1f) }
    val draw = remember { Animatable(if (checked) 1f else 0f) }
    var first by remember { mutableStateOf(true) }
    LaunchedEffect(checked) {
        if (first) { first = false; return@LaunchedEffect }
        if (checked && !reduced) {
            launch { scale.snapTo(0.6f); scale.animateTo(1f, spring(dampingRatio = 0.35f, stiffness = Spring.StiffnessMedium)) }
            draw.snapTo(0f)
            draw.animateTo(1f, tween(220))
        } else {
            draw.snapTo(if (checked) 1f else 0f)
        }
    }
    val fill by animateFloatAsState(if (checked) 1f else 0f, tween(if (reduced) 0 else 140), label = "fill")
    val haptics = rememberHaptics()
    val green = PlayfulColors.accent(c.kind.repost, c.isDark)
    Canvas(
        modifier
            .size(size)
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .then(
                if (onToggle != null) {
                    Modifier
                        .clip(CircleShape)
                        .pointerInput(onToggle) { detectTapGestures { if (!checked) haptics.tick(); onToggle() } }
                        .semantics {
                            role = Role.Checkbox
                            this.contentDescription = contentDescription ?: if (checked) "Done" else "Not done"
                        }
                } else {
                    Modifier
                },
            ),
    ) {
        val r = this.size.minDimension / 2
        drawCircle(lerp(Color.Transparent, green, fill), r)
        if (fill < 1f) drawCircle(lerp(c.tertiary, green, fill), r - 1.dp.toPx(), style = Stroke(2.dp.toPx()))
        if (draw.value > 0f) {
            // The tick, drawn on.
            val a = Offset(r * 0.55f, r * 1.02f)
            val b = Offset(r * 0.88f, r * 1.34f)
            val e = Offset(r * 1.48f, r * 0.68f)
            val t = draw.value
            val w = r * 0.22f
            val first = (t / 0.4f).coerceAtMost(1f)
            drawLine(Color.White, a, a + (b - a) * first, w, StrokeCap.Round)
            if (t > 0.4f) drawLine(Color.White, b, b + (e - b) * ((t - 0.4f) / 0.6f), w, StrokeCap.Round)
        }
    }
}

/** A number that rolls up (or down) to [value] with a little bump when it changes. */
@Composable
fun CountUp(value: Int, modifier: Modifier = Modifier, style: androidx.compose.ui.text.TextStyle = HopTheme.type.title, color: Color = HopTheme.colors.text, prefix: String = "", suffix: String = "") {
    val reduced = HopTheme.reducedMotion
    val shown by animateIntAsState(value, if (reduced) tween(0) else tween(500), label = "count")
    val bump = remember { Animatable(1f) }
    var last by remember { mutableStateOf(value) }
    LaunchedEffect(value) {
        if (value != last && !reduced) {
            bump.snapTo(1.25f)
            bump.animateTo(1f, spring(dampingRatio = 0.4f, stiffness = Spring.StiffnessMedium))
        }
        last = value
    }
    Text("$prefix$shown$suffix", modifier.graphicsLayer { scaleX = bump.value; scaleY = bump.value }, style = style, color = color)
}

/** A 🔥 streak with a counter that bumps when it grows. */
@Composable
fun StreakFlame(days: Int, modifier: Modifier = Modifier) {
    if (days < 1) return
    Row(modifier.testTag("streak"), verticalAlignment = Alignment.CenterVertically) {
        Text("🔥", style = HopTheme.type.callout)
        Spacer(Modifier.width(2.dp))
        CountUp(days, style = HopTheme.type.callout.copy(fontWeight = FontWeight.Bold), color = HopTheme.colors.accentText)
    }
}

/** A little side-to-side wiggle, repeated every few seconds while [active] (a "your turn" nudge). */
fun Modifier.wiggle(active: Boolean): Modifier = this.composed { composedWiggleImpl(active) }

@Composable
private fun Modifier.composedWiggleImpl(active: Boolean): Modifier {
    val reduced = HopTheme.reducedMotion
    val angle = remember { Animatable(0f) }
    LaunchedEffect(active, reduced) {
        if (!active || reduced) { angle.snapTo(0f); return@LaunchedEffect }
        delay(600)
        while (true) {
            for (a in floatArrayOf(-2.5f, 2.5f, -1.5f, 1.5f, 0f)) angle.animateTo(a, tween(70))
            delay(3_500)
        }
    }
    return this.graphicsLayer { rotationZ = angle.value }
}

/** What [Celebrate] is for. */
enum class Moment { Win, Loss, Draw }

/**
 * The big moment, over everything: on a win, confetti in the theme's colours, two round friends
 * cheering and a big "You won!"; on a loss a gentle "GG!"; on a draw a friendly shrug. Tap to
 * dismiss; it goes by itself after a few seconds. [action] adds a button (like "Rematch?").
 */
@Composable
fun Celebrate(
    moment: Moment,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = when (moment) { Moment.Win -> "You won!"; Moment.Loss -> "GG!"; Moment.Draw -> "A draw!" },
    subtitle: String? = when (moment) { Moment.Win -> "Nice one!"; Moment.Loss -> "So close! Rematch?"; Moment.Draw -> "Evenly matched" },
    action: Pair<String, () -> Unit>? = null,
) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val context = LocalContext.current
    val haptics = rememberHaptics()
    val colors = PlayfulColors.confetti()
    val t = remember { Animatable(0f) }
    val pop = remember { Animatable(if (reduced) 1f else 0.4f) }
    LaunchedEffect(moment) {
        PlayfulSounds.play(context, if (moment == Moment.Win) PlayfulSounds.Sound.Win else PlayfulSounds.Sound.Success)
        if (moment == Moment.Win) haptics.threshold() else haptics.tick()
        launch { pop.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMediumLow)) }
        if (!reduced && moment == Moment.Win) t.animateTo(1f, tween(2_600)) else delay(400)
        delay(if (action != null) 6_000 else 1_800)
        onDone()
    }
    val pieces = remember { List(70) { i -> Confetto(i) } }
    Box(
        modifier
            .fillMaxSize()
            .background(c.scrim.copy(alpha = 0.35f))
            .pointerInput(Unit) { detectTapGestures { onDone() } }
            .testTag("celebrate"),
        contentAlignment = Alignment.Center,
    ) {
        if (moment == Moment.Win && !reduced) {
            Canvas(Modifier.fillMaxSize()) {
                val p = t.value
                for (k in pieces) {
                    val life = ((p - k.delay) / (1f - k.delay)).coerceIn(0f, 1f)
                    if (life <= 0f || life >= 1f) continue
                    val x = size.width * (0.5f + k.vx * life)
                    val y = size.height * (0.42f + k.vy * life + 1.1f * life * life)
                    rotate(k.spin * life * 720f, Offset(x, y)) {
                        drawRect(colors[k.color % colors.size].copy(alpha = 1f - life * life), Offset(x - 5f, y - 9f), Size(10f, 18f))
                    }
                }
            }
        }
        Column(
            Modifier
                .graphicsLayer { scaleX = pop.value; scaleY = pop.value }
                .clip(RoundedCornerShape(28.dp))
                .background(c.surface)
                .padding(horizontal = 32.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CheeringFriends(cheering = moment == Moment.Win, size = 96.dp)
            Spacer(Modifier.height(12.dp))
            Text(title, style = HopTheme.type.display.copy(fontWeight = FontWeight.Black), color = c.text, modifier = Modifier.testTag("celebrate-title"))
            if (subtitle != null) {
                Spacer(Modifier.height(4.dp))
                Text(subtitle, style = HopTheme.type.body, color = c.secondary)
            }
            if (action != null) {
                Spacer(Modifier.height(16.dp))
                PlayfulButton(action.first, { action.second(); onDone() }, Modifier.testTag("celebrate-action"))
            }
        }
    }
}

private class Confetto(i: Int) {
    private val r = java.util.Random(i * 7919L + 17)
    val vx = (r.nextFloat() - 0.5f) * 1.4f
    val vy = -0.35f - r.nextFloat() * 0.45f
    val spin = r.nextFloat() * 2f - 1f
    val delay = r.nextFloat() * 0.25f
    val color = r.nextInt(6)
}

/**
 * Hop's two round friends (the Jam mark's heads, no earbuds). [cheering] makes them hop with
 * their arms up; [sad] droops the smiles.
 */
@Composable
fun CheeringFriends(cheering: Boolean, size: Dp, modifier: Modifier = Modifier, sad: Boolean = false) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val hop = remember { Animatable(0f) }
    LaunchedEffect(cheering, reduced) {
        if (!cheering || reduced) { hop.snapTo(0f); return@LaunchedEffect }
        repeat(4) {
            hop.animateTo(1f, tween(170))
            hop.animateTo(0f, spring(dampingRatio = 0.4f, stiffness = Spring.StiffnessMedium))
        }
    }
    val left = c.text
    val right = if (c.isDark) c.secondary else c.text.copy(alpha = 0.55f)
    Canvas(modifier.size(size).semantics { contentDescription = if (cheering) "Two friends cheering" else "Two friends" }) {
        val s = this.size.minDimension
        val r = s * 0.2f
        val y0 = s * 0.64f
        val heads = listOf(Triple(s * 0.31f, left, 1f), Triple(s * 0.69f, right, -1f))
        heads.forEachIndexed { i, (x, col, toward) ->
            val y = y0 - hop.value * s * 0.12f * (if (i == 0) 1f else 0.7f)
            if (cheering) {
                // Little arms up.
                val w = s * 0.05f
                drawLine(col, Offset(x - r * 0.8f, y - r * 0.3f), Offset(x - r * 1.25f, y - r * 1.35f), w, StrokeCap.Round)
                drawLine(col, Offset(x + r * 0.8f, y - r * 0.3f), Offset(x + r * 1.25f, y - r * 1.35f), w, StrokeCap.Round)
            }
            drawCircle(col, r, Offset(x, y))
            val fx = x + toward * r * 0.15f
            val eye = s * 0.026f
            drawCircle(c.background, eye, Offset(fx - r * 0.3f, y - r * 0.15f))
            drawCircle(c.background, eye, Offset(fx + r * 0.3f, y - r * 0.15f))
            val smile = if (cheering) 0.42f else 0.3f
            drawArc(
                c.background, if (sad) 200f else 20f, 140f, false,
                topLeft = Offset(fx - r * 0.28f, y + (if (sad) r * 0.2f else -r * 0.05f)),
                size = Size(r * 0.56f, r * smile),
                style = Stroke(s * 0.025f, cap = StrokeCap.Round),
            )
        }
        // Hop's dot between them, bouncing highest.
        drawCircle(c.accent, s * 0.065f, Offset(s * 0.5f, s * 0.2f - hop.value * s * 0.1f))
        if (cheering) {
            // A few sparkles.
            for (k in 0 until 6) {
                val a = (k / 6f) * 2 * PI + hop.value
                val d = s * (0.38f + 0.04f * hop.value)
                drawCircle(c.accent.copy(alpha = 0.7f), s * 0.014f, Offset(s * 0.5f + (cos(a) * d).toFloat(), s * 0.42f + (sin(a) * d * 0.7f).toFloat()))
            }
        }
    }
}

/**
 * Tiny UI sounds, made on the fly (no files): a tap, a success chime and a win jingle. They play
 * only when the phone's touch sounds are on and it isn't on silent or vibrate.
 */
object PlayfulSounds {
    enum class Sound { Tap, Success, Win }

    private const val RATE = 22_050
    private val cache = HashMap<Sound, ShortArray>()

    fun allowed(context: Context): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        if (am.ringerMode != AudioManager.RINGER_MODE_NORMAL) return false
        return runCatching { Settings.System.getInt(context.contentResolver, Settings.System.SOUND_EFFECTS_ENABLED, 1) == 1 }.getOrDefault(false)
    }

    fun play(context: Context, sound: Sound) {
        if (!allowed(context)) return
        val pcm = synchronized(cache) { cache.getOrPut(sound) { synth(sound) } }
        runCatching {
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.size * 2)
                .build()
            track.write(pcm, 0, pcm.size)
            track.setNotificationMarkerPosition(pcm.size - 1)
            track.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
                override fun onMarkerReached(t: AudioTrack) { runCatching { t.release() } }
                override fun onPeriodicNotification(t: AudioTrack) {}
            })
            track.play()
        }
    }

    /** The notes (Hz, ms) of each sound. */
    internal fun notes(sound: Sound): List<Pair<Double, Int>> = when (sound) {
        Sound.Tap -> listOf(1_400.0 to 22)
        Sound.Success -> listOf(880.0 to 70, 1_318.5 to 110)
        Sound.Win -> listOf(784.0 to 80, 988.0 to 80, 1_175.0 to 80, 1_568.0 to 200)
    }

    internal fun synth(sound: Sound): ShortArray {
        val out = ArrayList<Short>()
        val vol = if (sound == Sound.Tap) 0.18 else 0.22
        for ((hz, ms) in notes(sound)) {
            val n = RATE * ms / 1000
            for (i in 0 until n) {
                val env = minOf(1.0, i / (RATE * 0.004)) * (1.0 - i.toDouble() / n).let { it * it }
                val v = sin(2 * PI * hz * i / RATE) * env * vol
                out += (v * Short.MAX_VALUE).toInt().toShort()
            }
        }
        return out.toShortArray()
    }
}
