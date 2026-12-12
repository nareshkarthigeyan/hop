package social.hop.platform

import social.hop.data.BirthdayReminder
import social.hop.data.KeyWrap
import social.hop.jam.NowPlayingSource
import social.hop.service.MemoryKeyWrap

actual fun debugLog(tag: String, message: String) {
    if (System.getenv("HOP_DEBUG") != null) System.err.println("$tag: $message")
}

actual fun vibrate(context: PlatformContext, pattern: LongArray, amplitudes: IntArray) {}

actual fun doNotDisturb(context: PlatformContext): Boolean = false

actual fun nowPlayingSource(context: PlatformContext?): NowPlayingSource = NowPlayingSource.None

actual fun openNowPlayingAccess(context: PlatformContext) {}

/** Nothing to grant here: the desktop has no now-playing source yet, so onboarding skips the step. */
actual fun nowPlayingAccessNeeded(context: PlatformContext): Boolean = false

actual fun nowPlayingAccessRestricted(context: PlatformContext): Boolean = false

/** Birthday reminders show on Home on the desktop; tray notifications come with phase 2. */
actual fun showBirthdayNotifications(context: PlatformContext, reminders: List<BirthdayReminder>) {}

actual fun scheduleBirthdayReminders(context: PlatformContext) {}

/**
 * View-once keys on the desktop are held in memory only for now (opened items cannot be
 * reopened after a restart, which is the point of view once anyway).
 */
actual fun viewOnceKeyWrap(context: PlatformContext?): KeyWrap = MemoryKeyWrap()

actual fun primaryAbi(): String = if (System.getProperty("os.arch").orEmpty().contains("aarch64")) "arm64-v8a" else "x86_64"

actual val canBlur: Boolean get() = true

/** A computer stays quiet: no tap sounds. */
actual fun soundEffectsAllowed(context: PlatformContext): Boolean = false

actual fun playPcm(context: PlatformContext, pcm: ShortArray, rate: Int) {
    Thread {
        runCatching {
            val format = javax.sound.sampled.AudioFormat(rate.toFloat(), 16, 1, true, false)
            val line = javax.sound.sampled.AudioSystem.getSourceDataLine(format)
            line.open(format)
            line.start()
            val bytes = ByteArray(pcm.size * 2)
            pcm.forEachIndexed { i, v -> bytes[2 * i] = (v.toInt() and 0xff).toByte(); bytes[2 * i + 1] = (v.toInt() shr 8).toByte() }
            line.write(bytes, 0, bytes.size)
            line.drain()
            line.close()
        }
    }.apply { isDaemon = true }.start()
}

actual fun hasNetwork(context: PlatformContext): Boolean = runCatching {
    java.net.NetworkInterface.getNetworkInterfaces().toList().any { it.isUp && !it.isLoopback }
}.getOrDefault(true)

actual fun openViewOnce(context: PlatformContext, chat: String, id: String, author: String) {
    social.hop.platform.DesktopToasts.show("View once photos open on your phone.")
}

actual fun colorToHsv(argb: Int): FloatArray {
    val hsb = java.awt.Color.RGBtoHSB((argb shr 16) and 0xff, (argb shr 8) and 0xff, argb and 0xff, null)
    return floatArrayOf(hsb[0] * 360f, hsb[1], hsb[2])
}

actual fun hsvToColor(hsv: FloatArray): Int = java.awt.Color.HSBtoRGB(hsv[0] / 360f, hsv[1], hsv[2]) or (0xff shl 24)

actual fun openUri(context: PlatformContext, uri: String, browsable: Boolean): Boolean = runCatching {
    java.awt.Desktop.getDesktop().browse(java.net.URI(uri))
    true
}.getOrDefault(false)

actual fun edgeToEdgeDialog(): androidx.compose.ui.window.DialogProperties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)

/** An animated WebP that already fits is sent as it is; anything else goes as a still. */
actual fun prepareAnimated(bytes: ByteArray, limit: Int): social.hop.data.model.ImageInput? = null

/** Sent as stills from the desktop for now (no animated WebP encoder here yet). */
actual fun isAnimatedPicture(bytes: ByteArray): Boolean = false

/**
 * Deletes this computer's Hop data folder and quits; the next start is onboarding. (Carried over
 * from the Tauri desktop app's sign-out, by Swaroop, #18.)
 */
/** Sign out / delete account: marks the data folder for wiping, then restarts; the next start wipes it before the core opens it. */
actual fun appDataWiper(context: PlatformContext): social.hop.data.AccountWiper = social.hop.data.AccountWiper {
    DesktopExit.markSignOut(context.dataDir)
    DesktopExit.restart()
}

/** The post's text and link on the clipboard (no system share sheet that takes pictures on every desktop). */
actual suspend fun sharePost(context: PlatformContext, container: social.hop.AppContainer, post: social.hop.data.model.Post) {
    val code = container.invites.codeOrNull()
    val text = buildString {
        post.text?.takeIf { it.isNotBlank() }?.let { append(it).append("\n\n") }
        append("— ${post.author.name} (@${post.author.handle}) on Hop\n\n")
        append(social.hop.data.InviteCodes.joinLine(code))
    }
    context.copyText(text)
    container.toast("Copied the post. Paste it anywhere.")
}

actual fun animationsOff(context: PlatformContext): Boolean = System.getenv("HOP_REDUCED_MOTION") == "1"

actual fun openFullscreenVideo(context: PlatformContext, id: String, atSeconds: Int) {
    openUri(context, "https://www.youtube.com/watch?v=$id&t=${atSeconds}s", browsable = true)
}

actual val sdkInt: Int get() = 0

actual fun storageDirs(context: PlatformContext): List<java.io.File> = listOf(java.io.File(context.dataDir, "hop"))

actual fun openExactAlarmSettings(context: PlatformContext) {}

actual fun infoLog(tag: String, message: String) {
    System.err.println("$tag: $message")
}

actual fun restartApp(context: PlatformContext) = DesktopExit.restart()

/** The computer's name ("Nareshs-MacBook-Pro" without ".local"), else the system's. */
actual fun thisDeviceName(): String {
    val host = runCatching { java.net.InetAddress.getLocalHost().hostName }.getOrNull()
        ?.removeSuffix(".local")?.removeSuffix(".lan")?.replace('-', ' ')?.takeIf { it.isNotBlank() && it != "localhost" }
    val os = System.getProperty("os.name").orEmpty()
    return host ?: when {
        os.startsWith("Mac") -> "Mac"
        os.startsWith("Windows") -> "Windows PC"
        else -> "Linux computer"
    }
}

actual val thisDeviceKind: Int get() = social.hop.data.DeviceKind.DESKTOP
