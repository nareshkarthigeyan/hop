package social.hop.util

import androidx.compose.runtime.Composable

/** Small, purposeful haptics (Android: the closest platform constant; desktop: none). */
expect class Haptics {
    /** Toggles: like, repost, follow. */
    fun tick()
    /** A post or message left the phone. */
    fun send()
    /** Selection changes: tabs, segmented controls. */
    fun select()
    /** Pull-to-refresh threshold reached. */
    fun threshold()
    fun reject()
    fun longPress()
}

@Composable
expect fun rememberHaptics(): Haptics
