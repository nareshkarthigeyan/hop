package social.hop.ui.common

import social.hop.platform.DeviceWords
import kotlinx.coroutines.CancellationException
import social.hop.data.model.HopException

/** Turns failures into one calm sentence for the UI. */
fun Throwable.friendly(): String = when (this) {
    is CancellationException -> "Cancelled."
    // Core messages are lowercase phrases ("you blocked this person"): make them a sentence.
    is HopException.Invalid -> message?.takeIf { it.isNotBlank() }?.sentence() ?: "That didn't work."
    is HopException.NotFound -> "This hasn't reached ${DeviceWords.yourDevice} yet. It will arrive when a friend who has it syncs."
    is HopException.Network -> "Couldn't reach anyone right now. ${DeviceWords.yourDeviceCap} will try again on its own."
    is HopException.Storage -> "${DeviceWords.yourDeviceCap} couldn't save this. Check that there's free space."
    is HopException.Crypto -> "A signature didn't check out, so Hop ignored it."
    is HopException.Unavailable -> message ?: "Hop's core isn't available in this build."
    else -> message?.takeIf { it.isNotBlank() } ?: "Something went wrong."
}

private fun String.sentence(): String {
    val t = trim().replaceFirstChar { it.uppercase() }
    return if (t.last() in ".!?") t else "$t."
}
