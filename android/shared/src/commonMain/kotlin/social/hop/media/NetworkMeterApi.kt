package social.hop.media

import kotlinx.coroutines.flow.StateFlow
import social.hop.platform.PlatformContext

/**
 * Whether the current default network costs money. The core uses it to decide
 * whether friends-of-friends images download on their own.
 */
expect class NetworkMeter(context: PlatformContext) {
    val metered: StateFlow<Boolean>

    /** A new default network, its loss, or it reaching the internet (the reason). */
    val changes: kotlinx.coroutines.flow.SharedFlow<String>

    /** There is a network that reaches the internet and Hop may use it. */
    fun hasValidatedNetwork(): Boolean

    fun start()
}
