package social.hop.media

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import social.hop.platform.PlatformContext

/** A computer is taken to be on an unmetered network. */
actual class NetworkMeter actual constructor(context: PlatformContext) {
    actual val metered: StateFlow<Boolean> = MutableStateFlow(false)

    /** The core watches the computer's network itself (no reports from the app). */
    actual val changes: kotlinx.coroutines.flow.SharedFlow<String> = kotlinx.coroutines.flow.MutableSharedFlow()

    actual fun hasValidatedNetwork(): Boolean = true

    actual fun start() {}
}
