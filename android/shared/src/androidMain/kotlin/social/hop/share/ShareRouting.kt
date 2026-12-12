package social.hop.share

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import social.hop.AppContainer
import social.hop.ui.GrowthRoutes
import social.hop.ui.Routes

/** Turns a share intent into app state and a route (MainActivity's side of [ShareIntents]). */
object ShareRouting {

    /**
     * Returns the route to open now, or null. Pictures are copied first, so for
     * those [open] is called once the copies are ready.
     */
    fun handle(context: Context, intent: Intent, container: AppContainer, scope: CoroutineScope, open: (String) -> Unit): String? {
        val parsed = ShareIntents.parse(
            action = intent.action,
            type = intent.type,
            text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT),
            subject = intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT),
            streams = streams(intent),
        ) ?: return null
        return when (parsed) {
            is ShareInbound.Invite -> {
                container.pendingInvite.value = parsed.code
                // Before onboarding the onboarding flow picks the code up itself.
                Routes.INVITE
            }
            is ShareInbound.Unsupported -> {
                container.toast(parsed.message)
                null
            }
            is ShareInbound.Content -> {
                val payload = parsed.payload
                if (!payload.hasImages) {
                    container.shareInbox.value = payload
                    remindIfNotSetUp(container, scope)
                    return GrowthRoutes.SHARE
                }
                val app = context.applicationContext
                scope.launch {
                    val staged = withContext(Dispatchers.IO) { ShareFiles.stage(app, payload.images) }
                    if (staged.isEmpty() && payload.text.isEmpty()) {
                        container.toast("Couldn't open what was shared")
                        return@launch
                    }
                    if (staged.size < payload.images.size) container.toast("Some pictures couldn't be opened")
                    container.shareInbox.value = payload.copy(images = staged)
                    remindIfNotSetUp(container, scope)
                    open(GrowthRoutes.SHARE)
                }
                null
            }
        }
    }

    private fun streams(intent: Intent): List<String> {
        val out = ArrayList<Uri>()
        if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { out += it }
        } else {
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { out += it }
        }
        // Some apps only attach the items as ClipData.
        if (out.isEmpty()) {
            intent.clipData?.let { clip -> for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { out += it } }
        }
        return out.map { it.toString() }
    }

    /** Shares wait for onboarding (the deep link opens once the app is ready); say so. */
    private fun remindIfNotSetUp(container: AppContainer, scope: CoroutineScope) {
        scope.launch {
            if (container.prefs.current().onboardingDone) return@launch
            // Let the root snackbar host start collecting on a cold start.
            delay(1_500)
            container.toast("Finish setting up Hop and what you shared will be waiting.")
        }
    }
}
