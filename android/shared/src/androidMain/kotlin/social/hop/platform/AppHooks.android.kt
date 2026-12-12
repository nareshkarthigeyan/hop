package social.hop.platform

import android.app.NotificationManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import social.hop.data.BirthdayReminder
import social.hop.data.KeyWrap
import social.hop.jam.AndroidNowPlaying
import social.hop.jam.NowPlayingSource
import social.hop.service.BirthdayNotifications
import social.hop.service.BirthdayWorker
import social.hop.service.KeystoreKeyWrap
import social.hop.service.MemoryKeyWrap

actual fun infoLog(tag: String, message: String) {
    runCatching { android.util.Log.i(tag, message) }
}

actual fun debugLog(tag: String, message: String) {
    runCatching { android.util.Log.d(tag, message) }
}

actual fun vibrate(context: PlatformContext, pattern: LongArray, amplitudes: IntArray) {
    runCatching {
        val v = if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(android.content.Context.VIBRATOR_SERVICE) as? Vibrator
        } ?: return
        if (!v.hasVibrator()) return
        v.vibrate(VibrationEffect.createWaveform(pattern, amplitudes, -1))
    }
}

actual fun doNotDisturb(context: PlatformContext): Boolean = runCatching {
    val nm = context.getSystemService(NotificationManager::class.java)
    nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL &&
        nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
}.getOrDefault(false)

actual fun nowPlayingSource(context: PlatformContext?): NowPlayingSource =
    context?.let { AndroidNowPlaying(it.applicationContext) } ?: NowPlayingSource.None

actual fun openNowPlayingAccess(context: PlatformContext) = AndroidNowPlaying.openAccessSettings(context)

actual fun nowPlayingAccessNeeded(context: PlatformContext): Boolean = !nowPlayingSource(context).hasAccess()

actual fun nowPlayingAccessRestricted(context: PlatformContext): Boolean {
    if (Build.VERSION.SDK_INT < social.hop.ui.onboarding.RestrictedSettings.SINCE_SDK) return false
    val installer = runCatching {
        context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
    }.getOrNull()
    return social.hop.ui.onboarding.RestrictedSettings.likely(Build.VERSION.SDK_INT, installer)
}

actual fun showBirthdayNotifications(context: PlatformContext, reminders: List<BirthdayReminder>) =
    BirthdayNotifications.show(context, reminders)

actual fun scheduleBirthdayReminders(context: PlatformContext) = BirthdayWorker.schedule(context)

actual fun viewOnceKeyWrap(context: PlatformContext?): KeyWrap = if (context != null) KeystoreKeyWrap() else MemoryKeyWrap()

actual fun primaryAbi(): String = runCatching { Build.SUPPORTED_ABIS?.firstOrNull() }.getOrNull().orEmpty()

actual val canBlur: Boolean get() = Build.VERSION.SDK_INT >= 31

actual fun soundEffectsAllowed(context: PlatformContext): Boolean {
    val am = context.getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return false
    if (am.ringerMode != android.media.AudioManager.RINGER_MODE_NORMAL) return false
    return runCatching { android.provider.Settings.System.getInt(context.contentResolver, android.provider.Settings.System.SOUND_EFFECTS_ENABLED, 1) == 1 }.getOrDefault(false)
}

actual fun playPcm(context: PlatformContext, pcm: ShortArray, rate: Int) {
    runCatching {
        val track = android.media.AudioTrack.Builder()
            .setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(android.media.AudioFormat.Builder().setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(android.media.AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build()
        track.write(pcm, 0, pcm.size)
        track.setNotificationMarkerPosition(pcm.size - 1)
        track.setPlaybackPositionUpdateListener(object : android.media.AudioTrack.OnPlaybackPositionUpdateListener {
            override fun onMarkerReached(t: android.media.AudioTrack) { runCatching { t.release() } }
            override fun onPeriodicNotification(t: android.media.AudioTrack) {}
        })
        track.play()
    }
}

actual fun hasNetwork(context: PlatformContext): Boolean = social.hop.service.SyncController.hasNetwork(context)

actual fun openViewOnce(context: PlatformContext, chat: String, id: String, author: String) {
    context.startActivity(social.hop.ui.messages.ViewOnceActivity.intent(context, chat, id, author))
}

actual fun colorToHsv(argb: Int): FloatArray = FloatArray(3).also { android.graphics.Color.colorToHSV(argb, it) }

actual fun hsvToColor(hsv: FloatArray): Int = android.graphics.Color.HSVToColor(hsv)

actual fun openUri(context: PlatformContext, uri: String, browsable: Boolean): Boolean = try {
    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(uri))
    if (browsable) intent.addCategory(android.content.Intent.CATEGORY_BROWSABLE)
    context.startActivity(intent)
    true
} catch (_: android.content.ActivityNotFoundException) {
    false
}

actual fun edgeToEdgeDialog(): androidx.compose.ui.window.DialogProperties =
    androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)

actual fun prepareAnimated(bytes: ByteArray, limit: Int): social.hop.data.model.ImageInput? = social.hop.media.AnimatedImage.prepare(bytes, limit)

actual fun isAnimatedPicture(bytes: ByteArray): Boolean = social.hop.media.AnimatedImage.isAnimated(bytes)

actual fun appDataWiper(context: PlatformContext): social.hop.data.AccountWiper = social.hop.data.AppDataWiper(context)

actual suspend fun sharePost(context: PlatformContext, container: social.hop.AppContainer, post: social.hop.data.model.Post) =
    social.hop.share.PostShare.toApps(context, container, post)

actual fun animationsOff(context: PlatformContext): Boolean = runCatching {
    android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
}.getOrDefault(false)

actual fun openFullscreenVideo(context: PlatformContext, id: String, atSeconds: Int) {
    context.startActivity(social.hop.ui.video.WatchActivity.intent(context, id, atSeconds))
}

actual val sdkInt: Int get() = Build.VERSION.SDK_INT

actual fun storageDirs(context: PlatformContext): List<java.io.File> =
    listOfNotNull(java.io.File(context.filesDir, "hop"), context.getDatabasePath("x").parentFile)

actual fun openExactAlarmSettings(context: PlatformContext) {
    runCatching {
        context.startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.net.Uri.parse("package:" + context.packageName)))
    }
}

actual fun restartApp(context: PlatformContext) {
    val app = context.applicationContext
    runCatching { app.stopService(android.content.Intent(app, social.hop.service.HopService::class.java)) }
    val launch = app.packageManager.getLaunchIntentForPackage(app.packageName)
        ?.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
    if (launch != null) app.startActivity(launch)
    Runtime.getRuntime().exit(0)
}

actual fun thisDeviceName(): String = android.os.Build.MODEL ?: "Android"

actual val thisDeviceKind: Int get() = social.hop.data.DeviceKind.PHONE
