package social.hop.media

import kotlinx.coroutines.flow.StateFlow
import social.hop.platform.PlatformContext

/**
 * Whether the current default network costs money. The core uses it to decide
 * whether friends-of-friends images download on their own.
 */
expect class NetworkMeter(context: PlatformContext) {
    val metered: StateFlow<Boolean>

    fun start()
}
