package social.hop.ui.jam

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.OrientationEventListener
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import social.hop.data.model.Jam
import social.hop.data.model.JamCommand
import social.hop.jam.JamClock
import social.hop.jam.JamManager
import social.hop.jam.JamPlayback
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.theme.HopTheme

/** The expand button in the corner of the Jam's video: into full screen. */
@Composable
internal fun FullscreenButton(onClick: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .align(Alignment.BottomEnd)
                .padding(8.dp)
                .size(36.dp)
                .clip(CircleShape)
                .background(HopTheme.colors.stage.copy(alpha = 0.5f))
                .clickable(onClickLabel = "Full screen", onClick = onClick)
                .testTag("jam-fullscreen-open"),
            contentAlignment = Alignment.Center,
        ) { Icon(HopIcons.Fullscreen, "Full screen", Modifier.size(20.dp), tint = HopTheme.colors.onStage) }
    }
}

/** Full screen in the app: [JamFullscreen] with the clock running. */
@Composable
internal fun JamFullscreenHost(m: JamManager, j: Jam, player: JamPlayer?) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(j.playing) {
        while (true) {
            now = System.currentTimeMillis()
            delay(if (j.playing) 250 else 1_000)
        }
    }
    JamFullscreen(m, j, player, now)
}

/**
 * Full screen: the video alone on black, letterboxed, sideways with the system bars hidden
 * ([JamFullscreenRotation] turns the phone, JamOverlay hides the bars). A tap shows a few
 * controls over it (what's playing, play/pause, the seek bar, and the way out); they fade
 * away by themselves while it plays. Back, the exit button or turning the phone upright again
 * leave it. It is the same player, moved ([JamSlot.Full]): the video goes on without a stutter.
 * [autoHide] off holds the controls up (screenshots).
 */
@Composable
internal fun JamFullscreen(m: JamManager, j: Jam, player: JamPlayer?, now: Long, autoHide: Boolean = true) {
    val track = j.currentTrack
    var shown by remember { mutableStateOf(true) }
    // Each touch restarts the count.
    var touched by remember { mutableIntStateOf(0) }
    LaunchedEffect(shown, touched, j.playing, autoHide) {
        if (autoHide && shown && j.playing) {
            delay(CONTROLS_MS)
            shown = false
        }
    }
    val latest by rememberUpdatedState(j)
    Box(
        Modifier
            .fillMaxSize()
            .background(HopTheme.colors.stage)
            .pointerInput(Unit) { detectTapGestures { } } // nothing under it takes a touch
            .testTag("jam-fullscreen"),
    ) {
        JamVideoArea(
            player,
            JamSlot.Full,
            active = true,
            modifier = Modifier.fillMaxSize().testTag("jam-fullscreen-video"),
            videoId = track?.videoId,
            playing = j.playing,
            loaderAt = Alignment.TopEnd,
            overlay = {
                FullscreenControls(
                    m,
                    latest,
                    player,
                    now,
                    shown = shown,
                    onToggle = { shown = !shown; touched++ },
                    onTouch = { touched++ },
                )
            },
        )
    }
    BackHandler { m.fullscreen.value = false }
}

/** How long the full-screen controls stay up untouched while it plays. */
private const val CONTROLS_MS = 3_500L

@Composable
private fun FullscreenControls(
    m: JamManager,
    j: Jam,
    player: JamPlayer?,
    now: Long,
    shown: Boolean,
    onToggle: () -> Unit,
    onTouch: () -> Unit,
) {
    val track = j.currentTrack
    val may = j.canControl
    val dur = track?.durationMs?.takeIf { it > 0 } ?: ((player?.state?.duration ?: 0f) * 1000).toLong()
    val pos = JamClock.expected(j.positionMs, j.atMs, j.playing, now, dur)
    val faint = HopTheme.colors.onStage.copy(alpha = 0.7f)
    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onToggle() } }) {
        AnimatedVisibility(
            shown,
            enter = fadeIn(tween(if (HopTheme.reducedMotion) 0 else 160)),
            exit = fadeOut(tween(if (HopTheme.reducedMotion) 0 else 240)),
        ) {
            Box(Modifier.fillMaxSize().testTag("jam-fullscreen-controls")) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(110.dp)
                        .align(Alignment.TopCenter)
                        .background(Brush.verticalGradient(listOf(HopTheme.colors.stage.copy(alpha = 0.65f), Color.Transparent))),
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(120.dp)
                        .align(Alignment.BottomCenter)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, HopTheme.colors.stage.copy(alpha = 0.7f)))),
                )
                // What's playing.
                Column(
                    Modifier
                        .align(Alignment.TopStart)
                        .fillMaxWidth()
                        .padding(start = EDGE, end = EDGE + 56.dp, top = 16.dp, bottom = 16.dp),
                ) {
                    Text(
                        track?.title ?: "Nothing playing",
                        style = HopTheme.type.title,
                        color = HopTheme.colors.onStage,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("jam-fullscreen-title"),
                    )
                    val sub = listOfNotNull(track?.artist?.takeIf { it.isNotBlank() }, j.title).joinToString(" · ")
                    Text(sub, style = HopTheme.type.caption, color = faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!may) {
                        Text(
                            social.hop.data.model.JamControl.hint(j),
                            style = HopTheme.type.caption,
                            color = faint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp).testTag("jam-no-control"),
                        )
                    }
                }
                // Play / pause, in the middle.
                val held by JamPlayback.held.collectAsStateWithLifecycle()
                val playHere = j.playing && held
                val playsHere = j.playing && !held
                val playable = j.queue.isNotEmpty() && (may || playHere)
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(HopTheme.colors.stage.copy(alpha = if (playable) 0.45f else 0.25f))
                        .clickable(enabled = playable) {
                            onTouch()
                            if (playHere) JamPlayback.playHere() else m.command(if (j.playing) JamCommand.Pause else JamCommand.Play)
                        }
                        .semantics { if (!playable) disabled() }
                        .testTag("jam-fullscreen-play"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (playsHere) HopIcons.Pause else HopIcons.Play,
                        if (playsHere) "Pause" else "Play",
                        Modifier.size(30.dp),
                        tint = if (playable) HopTheme.colors.onStage else HopTheme.colors.onStage.copy(alpha = 0.4f),
                    )
                }
                // The timeline and the way out.
                Row(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(start = EDGE, end = EDGE - 12.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(jamClock(pos), style = HopTheme.type.caption, color = faint, maxLines = 1)
                    Box(Modifier.weight(1f)) {
                        SeekBar(pos, dur, enabled = track != null && may, ink = HopTheme.colors.onStage, track = HopTheme.colors.onStage.copy(alpha = 0.25f)) {
                            onTouch()
                            m.command(JamCommand.Seek(it))
                        }
                    }
                    Text(if (dur > 0) "-" + jamClock((dur - pos).coerceAtLeast(0)) else "", style = HopTheme.type.caption, color = faint, maxLines = 1)
                    HopIconButton(
                        HopIcons.FullscreenExit,
                        "Exit full screen",
                        { m.fullscreen.value = false },
                        tint = HopTheme.colors.onStage,
                        modifier = Modifier.testTag("jam-fullscreen-exit"),
                    )
                }
            }
        }
    }
}

/** Room for the camera cutout and rounded corners, sideways. */
private val EDGE = 40.dp

/**
 * Full screen and the phone's turn. Turning the phone sideways while the video can be watched
 * ([eligible]) goes full screen; full screen holds the screen sideways (either way round), and
 * turning the phone upright again leaves it. Leaving with the button or Back while the phone is
 * still sideways keeps the screen upright until the phone is, so it doesn't spring straight
 * back. Tablets and other big screens don't go full screen on their own.
 */
@Composable
internal fun JamFullscreenRotation(m: JamManager, eligible: Boolean, pip: Boolean) {
    val view = LocalView.current
    val activity = remember(view) { view.context.findActivity() } ?: return
    val fullscreen by m.fullscreen.collectAsStateWithLifecycle()
    val config = LocalConfiguration.current
    val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
    val phone = config.smallestScreenWidthDp < 600
    val st = remember { RotationState(activity.requestedOrientation) }

    LaunchedEffect(eligible) { if (!eligible && m.fullscreen.value) m.fullscreen.value = false }
    // Turned sideways (a change, not a screen that is wide anyway) while watching: full screen.
    LaunchedEffect(landscape) {
        val was = st.wasLandscape
        st.wasLandscape = landscape
        if (landscape && was == false && phone && eligible && !pip && !st.holdUpright) m.fullscreen.value = true
    }
    DisposableEffect(fullscreen) {
        // This effect's own value (the delegate would read the newest one in onDispose).
        val on = fullscreen
        if (on) {
            st.holdUpright = false
            if (activity.requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE &&
                activity.requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            ) st.saved = activity.requestedOrientation
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        onDispose {
            if (on) {
                if (st.sideways && autoRotate(activity)) {
                    // Still held sideways: upright until the phone is.
                    st.holdUpright = true
                    activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                } else {
                    activity.requestedOrientation = st.saved
                }
            }
        }
    }
    val hold = st.holdUpright
    DisposableEffect(fullscreen, hold) {
        if (!fullscreen && !hold) return@DisposableEffect onDispose {}
        st.seenSideways = landscape && !hold
        val listener = object : OrientationEventListener(activity) {
            override fun onOrientationChanged(deg: Int) {
                if (deg == ORIENTATION_UNKNOWN) return
                val upright = deg <= 25 || deg >= 335
                st.sideways = deg in 60..120 || deg in 240..300
                if (st.sideways) st.seenSideways = true
                if (!upright) return
                if (m.fullscreen.value && st.seenSideways) {
                    // Turned back upright: out of full screen (the screen follows the phone again).
                    st.sideways = false
                    m.fullscreen.value = false
                } else if (st.holdUpright && !m.fullscreen.value) {
                    st.holdUpright = false
                    activity.requestedOrientation = st.saved
                }
            }
        }
        if (listener.canDetectOrientation()) listener.enable()
        onDispose { listener.disable() }
    }
    // Gone (the Jam ended, the activity went): the screen turns freely again.
    DisposableEffect(Unit) {
        onDispose {
            if (m.fullscreen.value || st.holdUpright) activity.requestedOrientation = st.saved
        }
    }
}

private class RotationState(var saved: Int) {
    var wasLandscape: Boolean? = null
    var sideways = false
    var seenSideways = false
    /** Upright until the phone is (after leaving full screen with it still sideways). */
    var holdUpright by mutableStateOf(false)
}

/** Auto-rotate is on in the system settings. */
private fun autoRotate(activity: android.app.Activity): Boolean =
    android.provider.Settings.System.getInt(activity.contentResolver, android.provider.Settings.System.ACCELEROMETER_ROTATION, 0) == 1
