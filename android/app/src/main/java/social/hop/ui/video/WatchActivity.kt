package social.hop.ui.video

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import social.hop.HopApp
import social.hop.MainActivity
import social.hop.links.LinkKind
import social.hop.links.PageMeta
import social.hop.links.YouTube
import social.hop.ui.Routes
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.ui.theme.ThemeMode

/**
 * A YouTube video played in the app, in a screen of its own: the player with all of YouTube's controls
 * under a plain top bar, and the title below. Turn the phone sideways, or tap the player's fullscreen
 * button, and the video fills the screen. Leaving the app, or Mini player, shrinks it to a
 * picture-in-picture window that keeps playing; otherwise playback stops with the screen. The screen
 * stays awake while you watch.
 *
 * The player is a classic WebView in a classic view hierarchy (Compose only draws the bars around
 * it): inside the app's Compose screens its video frames never showed, only the sound played.
 */
class WatchActivity : ComponentActivity() {
    private lateinit var kind: LinkKind.YouTubeVideo
    private lateinit var fullscreen: VideoFullscreen
    private lateinit var topBar: ComposeView
    private lateinit var details: ComposeView
    private lateinit var player: AspectFrameLayout
    private lateinit var root: LinearLayout
    private var web: WebView? = null
    private var inPip = false
    private var paper = 0 // the screen colour while the bars show

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = YouTube.cleanId(intent.getStringExtra(EXTRA_ID))
        if (id == null) {
            finish()
            return
        }
        kind = LinkKind.YouTubeVideo(YouTube.watch(id, intent.getIntExtra(EXTRA_START, 0)), id, intent.getIntExtra(EXTRA_START, 0).coerceAtLeast(0))
        val container = (application as HopApp).container
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        fullscreen = VideoFullscreen(this).also { it.onChange = { applyLayout() } }

        val dark = when (container.feedLocal.state.value.themeMode) {
            ThemeMode.Dark -> true
            ThemeMode.Light -> false
            ThemeMode.System -> (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
        val palette = container.feedLocal.state.value.palette

        topBar = ComposeView(this).apply {
            setContent {
                HopTheme(darkTheme = dark, palette = palette) {
                    CompositionLocalProvider(LocalAppContainer provides container) { HopTopBar(title = "Video", onBack = ::finish, showDivider = false) }
                }
            }
        }
        player = AspectFrameLayout(this)
        val webView = YouTubeWebView.create(this, kind, fullscreen, onBrowse = ::openInBrowser)
        web = webView
        player.addView(webView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        details = ComposeView(this).apply {
            setContent {
                HopTheme(darkTheme = dark, palette = palette) {
                    CompositionLocalProvider(LocalAppContainer provides container) { Details(container.links) }
                }
            }
        }
        paper = if (dark) 0xFF0B0B0C.toInt() else 0xFFFAF8F5.toInt()
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(paper)
            addView(topBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(player, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(details, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        // Keep the bars clear of the status and navigation bars while they show.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars: Insets = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (fullscreen.active) fullscreen.hide() else finish()
            }
        })
        syncPip()
        applyLayout()
    }

    /** The video is the whole screen when sideways, in the small window, or in the player's fullscreen. */
    private fun applyLayout() {
        if (!::root.isInitialized) return
        val sideways = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val immersive = sideways || inPip || fullscreen.active
        topBar.visibility = if (immersive) View.GONE else View.VISIBLE
        details.visibility = if (immersive) View.GONE else View.VISIBLE
        player.fixedRatio = !immersive
        player.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            if (immersive) 0 else ViewGroup.LayoutParams.WRAP_CONTENT,
            if (immersive) 1f else 0f,
        )
        root.setBackgroundColor(if (immersive) 0xFF000000.toInt() else paper)
        if (!fullscreen.active) {
            if (sideways || inPip) Bars.hide(this) else Bars.show(this)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyLayout()
    }

    // ---- picture-in-picture ----

    private fun pipSupported() = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun pipParams(): PictureInPictureParams {
        val b = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9))
        // Android 12+ enters on its own when the user leaves; older versions use onUserLeaveHint.
        if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(true)
        return b.build()
    }

    private fun syncPip() {
        if (pipSupported()) runCatching { setPictureInPictureParams(pipParams()) }
    }

    private fun enterPip() {
        if (pipSupported()) runCatching { enterPictureInPictureMode(pipParams()) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31 && !isFinishing) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        applyLayout()
    }

    // ---- playback follows the screen ----

    override fun onStart() {
        super.onStart()
        web?.onResume()
    }

    override fun onStop() {
        super.onStop()
        // In the background the video stops, unless it is in the small window.
        if (!isInPictureInPictureMode) web?.onPause()
    }

    override fun onDestroy() {
        fullscreen.hide()
        web?.let {
            player.removeView(it)
            YouTubeWebView.release(it)
        }
        web = null
        super.onDestroy()
    }

    // ---- the part under the player ----

    @androidx.compose.runtime.Composable
    private fun Details(links: social.hop.links.LinkPreviews) {
        val c = HopTheme.colors
        val meta by produceState<PageMeta?>(links.cachedMeta(kind.url), kind.url) { value = links.meta(kind) }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Space.page, vertical = Space.l)) {
            Text(
                meta?.title ?: "YouTube video",
                style = HopTheme.type.title,
                color = c.text,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("watch-title"),
            )
            Text(
                meta?.description?.let { "$it · YouTube" } ?: "YouTube",
                style = HopTheme.type.callout,
                color = c.secondary,
                modifier = Modifier.padding(top = 4.dp),
            )
            Spacer(Modifier.height(Space.l))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                if (pipSupported()) {
                    PillButton("Mini player", ::enterPip, small = true, style = ButtonStyle.Outline, modifier = Modifier.testTag("watch-mini"))
                }
                PillButton(
                    "Open in YouTube",
                    { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(kind.watch)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } },
                    small = true, style = ButtonStyle.Outline, leading = HopIcons.External,
                    modifier = Modifier.testTag("open-in-youtube"),
                )
            }
        }
    }

    /** A link inside the player goes to the app's own browser. */
    private fun openInBrowser(url: String) {
        val intent = Intent(this, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_ROUTE, Routes.browser(url))
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        startActivity(intent)
        finish()
    }

    companion object {
        private const val EXTRA_ID = "id"
        private const val EXTRA_START = "start"

        fun intent(context: Context, id: String, start: Int = 0): Intent =
            Intent(context, WatchActivity::class.java).putExtra(EXTRA_ID, id).putExtra(EXTRA_START, start.coerceAtLeast(0))
    }
}

/** A frame that is 16:9 while [fixedRatio], and otherwise takes whatever space it is given. */
class AspectFrameLayout(context: Context) : FrameLayout(context) {
    var fixedRatio: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (!fixedRatio) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val width = MeasureSpec.getSize(widthMeasureSpec)
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(width * 9 / 16, MeasureSpec.EXACTLY),
        )
    }
}
