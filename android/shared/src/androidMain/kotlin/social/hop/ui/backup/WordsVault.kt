package social.hop.ui.backup

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import androidx.credentials.CreatePasswordRequest
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPasswordOption
import androidx.credentials.PasswordCredential
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException

/**
 * Keeping the backup words somewhere other than paper: the system password manager (Google Password Manager,
 * 1Password, Bitwarden, ...) through Credential Manager, or the clipboard.
 *
 * Credential Manager reaches password managers on its own from Android 14. Before that it needs Google Play
 * services, which Hop doesn't ship, so the option only shows on 14 and later.
 */
actual object WordsVault {
    actual enum class Outcome { Saved, Cancelled, Failed }

    private const val LABEL = "Hop backup words"

    actual val available: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    /** The "username" the words are saved under, so the entry is easy to find later. */
    fun entryName(handle: String): String = "Hop backup words (@$handle)"

    /** Saves the words as a password entry. The password manager shows its own confirmation. */
    actual suspend fun save(activity: Activity, handle: String, words: List<String>): Outcome = try {
        CredentialManager.create(activity).createCredential(activity, CreatePasswordRequest(entryName(handle), words.joinToString(" ")))
        Outcome.Saved
    } catch (_: CreateCredentialCancellationException) {
        Outcome.Cancelled
    } catch (_: Exception) {
        Outcome.Failed
    }

    /** Lets the user pick saved words from their password manager; null if they cancel or there are none. */
    actual suspend fun load(activity: Activity): String? = try {
        val result = CredentialManager.create(activity).getCredential(activity, GetCredentialRequest(listOf(GetPasswordOption())))
        (result.credential as? PasswordCredential)?.password
    } catch (_: GetCredentialCancellationException) {
        null
    } catch (_: NoCredentialException) {
        null
    } catch (_: Exception) {
        null
    }

    /**
     * Copies the words, marked sensitive so Android hides them in the clipboard preview, and tries to clear
     * the clipboard after [clearAfterMs] if it still holds them.
     */
    actual fun copy(context: Context, words: List<String>, clearAfterMs: Long) {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        val text = words.joinToString(" ")
        val clip = ClipData.newPlainText(LABEL, text).apply {
            description.extras = PersistableBundle().apply {
                putBoolean(if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true)
            }
        }
        clipboard.setPrimaryClip(clip)
        Handler(Looper.getMainLooper()).postDelayed({
            runCatching {
                // Best effort: Android only lets a focused app look at the clipboard. If ours is still there
                // (same label), clear it; if it can't be checked, leave whatever the user copied since alone.
                if (clipboard.primaryClipDescription?.label == LABEL) {
                    if (Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip() else clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            }
        }, clearAfterMs)
    }
}
