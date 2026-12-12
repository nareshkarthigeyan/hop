package social.hop.ui.call

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import social.hop.call.CallManager
import social.hop.call.CallUi
import social.hop.call.Leg
import social.hop.data.model.CallState
import social.hop.data.model.Group
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.HopIcons
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/** Starts a group call after asking for the microphone (and camera for video). */
@Composable
actual fun rememberGroupCallStarter(): (Group, Boolean) -> Unit {
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<Pair<Group, Boolean>?>(null) }
    fun place(g: Group, video: Boolean) {
        scope.launch { container.calls.placeGroup(g, video).onFailure { e -> container.toast(e.message ?: "Couldn't start the call") } }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val (g, video) = pending ?: return@rememberLauncherForActivityResult
        pending = null
        val media = decideAfterPrompt(context, video, result)
        if (!media.canCall) container.toast(media.note?.text ?: "Hop needs the microphone for calls.")
        else place(g, media.video)
    }
    return remember(launcher) {
        { g: Group, video: Boolean ->
            val needed = callPermissions(video).filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
            if (needed.isEmpty()) place(g, video) else {
                pending = g to video
                launcher.launch(needed.toTypedArray())
            }
        }
    }
}

/** A group call: a tile for everyone, and you. */
@Composable
internal fun GroupCall(calls: CallManager, call: CallUi, accept: (Boolean) -> Unit, onCamera: () -> Unit, note: social.hop.call.CallNote?) {
    val now = rememberNow(call.state == CallState.Active)
    val ringing = call.state == CallState.Incoming
    // While it rings, show who is calling; once in, show everyone still in the call.
    val legs = if (call.ended) call.legs.take(3) else call.liveLegs.take(3)
    Box(Modifier.fillMaxSize().background(HopTheme.colors.stage).testTag("group-call")) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            TopRow(onMinimize = { calls.minimized.value = true }, tint = HopTheme.colors.onStage, hidden = call.ended)
            Text(
                call.groupName ?: "Group call",
                style = HopTheme.type.title,
                color = HopTheme.colors.onStage,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(horizontal = Space.xl),
            )
            Text(
                callStatus(call, now),
                style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"),
                color = HopTheme.colors.onStage.copy(alpha = 0.85f),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().testTag("call-status"),
            )
            Spacer(Modifier.height(Space.m))
            val tiles = legs.size + if (ringing || call.ended) 0 else 1
            Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                TileGrid(tiles) { i ->
                    if (i < legs.size) RemoteTile(calls, legs[i], showName = true) else SelfTile(calls, call)
                }
            }
            Spacer(Modifier.height(Space.m))
            if (note != null && !call.ended) PermissionNote(note, dark = true)
            if (ringing) IncomingControls(call, calls::decline, accept, dark = true)
            else if (!call.ended) ActiveControls(calls, call, onCamera, dark = true)
            else Spacer(Modifier.height(132.dp))
            Spacer(Modifier.height(Space.xl))
        }
    }
}

/** Lays [count] tiles out in rows of two. */
@Composable
private fun TileGrid(count: Int, tile: @Composable (Int) -> Unit) {
    val rows = (0 until count).chunked(2)
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEach { row ->
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { i -> Box(Modifier.weight(1f).fillMaxSize()) { tile(i) } }
            }
        }
    }
}

/** A tile before its video arrives: the stage, a touch lifted. */
private val TileColor: Color @androidx.compose.runtime.Composable get() = androidx.compose.ui.graphics.lerp(HopTheme.colors.stage, HopTheme.colors.onStage, 0.06f)

@Composable
private fun RemoteTile(calls: CallManager, leg: Leg, showName: Boolean) {
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).background(TileColor).testTag("tile-${leg.peer.feed}")) {
        val live = leg.state == CallState.Active && leg.remoteCameraOn
        if (live) {
            RemoteSurface(calls, leg)
        } else {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Avatar(leg.peer, 72.dp)
            }
        }
        TileLabel(
            name = leg.peer.name.substringBefore(' ').takeIf { showName } ?: "",
            status = when (leg.state) {
                CallState.Active -> null
                CallState.Connecting -> "Connecting…"
                CallState.Ringing -> "Ringing…"
                CallState.Outgoing -> "Calling…"
                else -> null
            },
            muted = leg.remoteMuted,
            modifier = Modifier.align(Alignment.BottomStart),
        )
    }
}

@Composable
private fun SelfTile(calls: CallManager, call: CallUi) {
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).background(TileColor).testTag("tile-self")) {
        if (call.cameraOn) {
            LocalPreview(calls, Modifier.fillMaxSize())
        } else {
            Icon(HopIcons.VideoOff, null, Modifier.align(Alignment.Center).size(34.dp), tint = HopTheme.colors.onStage.copy(alpha = 0.45f))
        }
        TileLabel(name = "You", status = null, muted = call.muted, modifier = Modifier.align(Alignment.BottomStart))
    }
}

@Composable
private fun TileLabel(name: String, status: String?, muted: Boolean, modifier: Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, HopTheme.colors.stage.copy(alpha = 0.55f))))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (muted) {
            Icon(HopIcons.MicOff, null, Modifier.size(14.dp), tint = HopTheme.colors.onStage)
            Spacer(Modifier.size(5.dp))
        }
        Text(
            listOfNotNull(name.ifEmpty { null }, status).joinToString(" · "),
            style = HopTheme.type.caption,
            color = HopTheme.colors.onStage,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** One person's picture, filling their tile. */
@Composable
internal fun RemoteSurface(calls: CallManager, leg: Leg) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val (vw, vh) = leg.remoteSize ?: (social.hop.call.VideoSpec.WIDTH to social.hop.call.VideoSpec.HEIGHT)
        val scale = maxOf(constraints.maxWidth / vw.toFloat(), constraints.maxHeight / vh.toFloat())
        val density = LocalDensity.current
        val w = with(density) { (vw * scale).toDp() }
        val h = with(density) { (vh * scale).toDp() }
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        var surface: Surface? = null
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                            surface = Surface(st).also { calls.setRemoteSurface(leg.callId, it) }
                        }
                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {}
                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            surface?.let { calls.clearRemoteSurface(leg.callId, it) }
                            surface?.release()
                            surface = null
                            return true
                        }
                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                    }
                }
            },
            modifier = Modifier.size(w, h),
        )
    }
}
