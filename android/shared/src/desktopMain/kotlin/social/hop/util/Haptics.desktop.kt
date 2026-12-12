package social.hop.util

import androidx.compose.runtime.Composable

/** Computers have no haptics. */
actual class Haptics {
    actual fun tick() {}
    actual fun send() {}
    actual fun select() {}
    actual fun threshold() {}
    actual fun reject() {}
    actual fun longPress() {}
}

private val none = Haptics()

@Composable
actual fun rememberHaptics(): Haptics = none
