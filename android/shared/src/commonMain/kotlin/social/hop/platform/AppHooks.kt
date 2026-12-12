package social.hop.platform

import social.hop.data.BirthdayReminder
import social.hop.data.KeyWrap
import social.hop.jam.NowPlayingSource

/*
 * Small platform hooks for shared code: background work, sensors and settings screens that
 * only some platforms have. Android: AppHooks.android.kt; the desktop mostly does nothing.
 */

/** A debug log line. */
expect fun debugLog(tag: String, message: String)

/** An info line in the system log (logcat on Android, stderr on the desktop). */
expect fun infoLog(tag: String, message: String)

/** Buzzes [pattern] (off/on milliseconds) at [amplitudes] (0..255 per segment). */
expect fun vibrate(context: PlatformContext, pattern: LongArray, amplitudes: IntArray)

/** Do Not Disturb is on (no buzz, no sound). */
expect fun doNotDisturb(context: PlatformContext): Boolean

/** What other apps are playing (#116), where the platform lets Hop see it. */
expect fun nowPlayingSource(context: PlatformContext?): NowPlayingSource

/** Opens the system setting that lets Hop see what other apps play. */
expect fun openNowPlayingAccess(context: PlatformContext)

/**
 * Onboarding should offer to turn on "what other apps play" (Continue in Jam). False where the
 * platform has nothing to grant, so that step is skipped rather than shown and never satisfied.
 */
expect fun nowPlayingAccessNeeded(context: PlatformContext): Boolean

/** The system blocks that setting for this install (Android's "restricted setting"). */
expect fun nowPlayingAccessRestricted(context: PlatformContext): Boolean

/** Shows birthday reminders as notifications. */
expect fun showBirthdayNotifications(context: PlatformContext, reminders: List<BirthdayReminder>)

/** Schedules the daily birthday check. */
expect fun scheduleBirthdayReminders(context: PlatformContext)

/** Where view-once keys are wrapped (Android: the Keystore). */
expect fun viewOnceKeyWrap(context: PlatformContext?): KeyWrap

/** The device's main CPU ABI (Android's naming), for picking a release asset. */
expect fun primaryAbi(): String

/** The platform draws blur effects (Android 12+; always on the desktop). */
expect val canBlur: Boolean

/** UI sounds may play (Android: touch sounds on, ringer normal). */
expect fun soundEffectsAllowed(context: PlatformContext): Boolean

/** Plays 16-bit mono [pcm] at [rate] Hz once, without blocking. */
expect fun playPcm(context: PlatformContext, pcm: ShortArray, rate: Int)

/** The system says there is a network at all (airplane mode, no signal: false). */
expect fun hasNetwork(context: PlatformContext): Boolean

/** Opens a view-once item (Android: its own secure screen). */
expect fun openViewOnce(context: PlatformContext, chat: String, id: String, author: String)

/** ARGB to hue, saturation, value (as android.graphics.Color.colorToHSV). */
expect fun colorToHsv(argb: Int): FloatArray

/** Hue, saturation, value to opaque ARGB. */
expect fun hsvToColor(hsv: FloatArray): Int

/** Opens [uri] in whatever app handles it (a browser for web links); false when none can. */
expect fun openUri(context: PlatformContext, uri: String, browsable: Boolean): Boolean

/** Dialog properties for a full-window dialog drawn edge to edge. */
expect fun edgeToEdgeDialog(): androidx.compose.ui.window.DialogProperties

/** [bytes] (a GIF or animated WebP) ready to send as a moving picture, or null to send a still. */
expect fun prepareAnimated(bytes: ByteArray, limit: Int = social.hop.data.model.Limits.IMAGE_MAX_BYTES): social.hop.data.model.ImageInput?

/** A GIF with more than one frame, or an animated WebP. */
expect fun isAnimatedPicture(bytes: ByteArray): Boolean

/** Clears everything Hop keeps on this device and starts again at onboarding (after Delete account / sign out). */
expect fun appDataWiper(context: PlatformContext): social.hop.data.AccountWiper

/** Shares [post] to other apps (Android: the share sheet, pictures included). */
expect suspend fun sharePost(context: PlatformContext, container: social.hop.AppContainer, post: social.hop.data.model.Post)

/** The user turned animations off (Android: Remove animations). */
expect fun animationsOff(context: PlatformContext): Boolean

/** Plays YouTube video [id] full screen from [atSeconds]. */
expect fun openFullscreenVideo(context: PlatformContext, id: String, atSeconds: Int)

/** Android's API level (0 elsewhere): Settings shows rows that need newer Android only there. */
expect val sdkInt: Int

/** Where Hop's node keeps its data on this device (for Settings → Storage). */
expect fun storageDirs(context: PlatformContext): List<java.io.File>

/** Opens the system switch for exact alarms (Android 12+). */
expect fun openExactAlarmSettings(context: PlatformContext)

/** multi-device (#126): starts the app again in a fresh process (a linked device's node, or a new main device). */
expect fun restartApp(context: PlatformContext)

/** multi-device: this device's name as the main device lists it ("Pixel 8", "Naresh's MacBook"). */
expect fun thisDeviceName(): String

/** multi-device: [social.hop.data.DeviceKind] of this device. */
expect val thisDeviceKind: Int
