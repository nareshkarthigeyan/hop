package social.hop

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import social.hop.data.InviteCodes
import social.hop.ui.HopRoot
import social.hop.ui.Routes

class MainActivity : ComponentActivity() {

    private var deepLink by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) deepLink = routeFrom(intent)
        val container = (application as HopApp).container
        handleCall(intent)
        debugHooks(intent)
        social.hop.jam.JamNotifications.handle(intent, container) // jam
        social.hop.jam.JamPlayback.handle(intent, container)
        social.hop.data.DeviceLifecycle.observe(this, container) // multi-device (#126): session timers
        // jam: the player is held back while this activity can't be seen, unless it plays in the background.
        lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onStart(owner: androidx.lifecycle.LifecycleOwner) = social.hop.jam.JamPlayback.setVisible(true)
            override fun onStop(owner: androidx.lifecycle.LifecycleOwner) = social.hop.jam.JamPlayback.setVisible(false)
        })
        // An incoming call shows over the lock screen and wakes the display.
        lifecycleScope.launch {
            container.calls.state.map { it != null && !it.ended }.distinctUntilChanged().collect { inCall ->
                showOverLockScreen(inCall)
            }
        }
        // calls: picture-in-picture follows the call; the window closes when the call is over.
        lifecycleScope.launch {
            container.calls.state.collect { call ->
                if (call == null && android.os.Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode && !social.hop.jam.JamPip.active.value) moveTaskToBack(true)
            }
        }
        // calls and jam: a live call owns picture-in-picture; otherwise a playing Jam does.
        lifecycleScope.launch {
            combine(container.calls.state, container.jam.jam, container.jam.mode) { call, jam, mode -> Triple(call, jam, mode) }.collect { (call, jam, mode) ->
                if (call != null && !call.ended) {
                    social.hop.jam.JamPip.invalidate()
                    social.hop.call.CallPip.sync(this@MainActivity, call)
                } else {
                    social.hop.call.CallPip.invalidate()
                    social.hop.jam.JamPip.sync(this@MainActivity, jam, mode)
                    // Switched to audio mode in the window: close it (the Jam plays on behind
                    // the notification, or pauses here in the Play build).
                    if (mode == social.hop.jam.JamMode.Music && android.os.Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode && social.hop.jam.JamPip.active.value) {
                        moveTaskToBack(true)
                    }
                }
            }
        }
        setContent {
            HopRoot(container, deepLink, onDeepLinkHandled = { deepLink = null })
        }
    }

    // calls: picture-in-picture for video calls; jam: for a playing Jam
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val container = (application as HopApp).container
        val call = container.calls.state.value
        if (social.hop.call.CallPip.wanted(call)) {
            social.hop.call.CallPip.onUserLeaveHint(this, call)
        } else if (call == null || call.ended) {
            social.hop.jam.JamPip.onUserLeaveHint(this, container.jam.jam.value, container.jam.mode.value)
        }
    }

    // calls, jam
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        val container = (application as HopApp).container
        val call = container.calls.state.value
        val forCall = call != null && !call.ended
        social.hop.jam.JamPip.onModeChanged(isInPictureInPictureMode && !forCall)
        social.hop.call.CallPip.onModeChanged(isInPictureInPictureMode && forCall, container.calls)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleCall(intent)
        debugHooks(intent)
        social.hop.jam.JamNotifications.handle(intent, (application as HopApp).container) // jam
        social.hop.jam.JamPlayback.handle(intent, (application as HopApp).container)
        routeFrom(intent)?.let { deepLink = it }
    }

    /**
     * Debug builds only, for checks on an emulator:
     * `adb shell am start -n social.hop/.MainActivity --ez debug_restart_network true`
     * restarts the network layer in-process, as the watchdog does when the node is stuck.
     */
    private fun debugHooks(intent: Intent?) {
        if (!HopBuild.debug || intent?.getBooleanExtra(DEBUG_RESTART_NETWORK, false) != true) return
        intent.removeExtra(DEBUG_RESTART_NETWORK)
        val container = (application as HopApp).container
        lifecycleScope.launch {
            runCatching { container.backend.restartNetwork() }
                .onSuccess { container.toast("Network restarted") }
                .onFailure { container.toast("Network restart failed: ${it.message}") }
        }
    }

    private fun handleCall(intent: Intent?) {
        val what = intent?.getStringExtra(EXTRA_CALL) ?: return
        val calls = (application as HopApp).container.calls
        calls.minimized.value = false
        if (what == CALL_ANSWER) calls.answerRequested.value = true
    }

    private fun routeFrom(intent: Intent?): String? {
        if (intent == null) return null
        if (intent.hasExtra(EXTRA_CALL)) return null
        intent.getStringExtra(EXTRA_ROUTE)?.let { route ->
            // chat: a reminder opens its chat at the message.
            val jumpChat = intent.getStringExtra(social.hop.service.Reminders.EXTRA_JUMP_CHAT)
            val jumpMessage = intent.getStringExtra(social.hop.service.Reminders.EXTRA_JUMP_MESSAGE)
            if (jumpChat != null && jumpMessage != null) social.hop.ui.messages.ChatJump.request(jumpChat, jumpMessage)
            return route
        }
        val container = (application as HopApp).container
        // growth: text, links and pictures shared into Hop (an invite in the text still opens the invite screen).
        if (intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE) {
            return social.hop.share.ShareRouting.handle(this, intent, container, lifecycleScope) { deepLink = it }
        }
        // profile (#105): a profile link opens the profile (it offers Add friend when we aren't friends).
        if (intent.action == Intent.ACTION_VIEW) {
            social.hop.data.HandleLinks.parse(intent.dataString)?.let { return social.hop.ui.Routes.profile(it.feed) }
            // profile (#68): a group link opens the join screen.
            social.hop.data.GroupLinks.parse(intent.dataString)?.let { return social.hop.ui.Routes.joinGroup(it) }
            // #130: a Jam link opens the join screen (it adds the sharer as a friend first when we aren't).
            social.hop.data.JamInviteLinks.parse(intent.dataString)?.let { return social.hop.ui.Routes.joinJam(it) }
        }
        val invite = when {
            intent.action == Intent.ACTION_VIEW && intent.data?.scheme == "hop" -> intent.dataString
            // The web invite link (…github.io/hop/i/#hop1…) when Android offers Hop to open it.
            intent.action == Intent.ACTION_VIEW && InviteCodes.isWebLink(intent.dataString) -> intent.dataString
            intent.action == Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            else -> return null
        }
        val code = InviteCodes.find(invite)
        if (code == null) {
            container.toast("There's no Hop invite in that. Invites start with hop1.")
            return null
        }
        container.pendingInvite.value = code
        // Before onboarding the onboarding flow picks the code up itself.
        return Routes.INVITE
    }

    private fun showOverLockScreen(on: Boolean) {
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(on)
            setTurnScreenOn(on)
        } else {
            @Suppress("DEPRECATION")
            val flags = android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            if (on) window.addFlags(flags) else window.clearFlags(flags)
        }
    }

    companion object {
        /** A navigation route to open once the app is ready (notifications; screenshot tooling in debug). */
        const val EXTRA_ROUTE = "route"
        /** Opened from a call notification: show the call, or answer it. */
        const val EXTRA_CALL = "call"
        /** Debug builds: restart the network layer (see [debugHooks]). */
        const val DEBUG_RESTART_NETWORK = "debug_restart_network"
        const val CALL_SHOW = "show"
        const val CALL_ANSWER = "answer"
    }

}
