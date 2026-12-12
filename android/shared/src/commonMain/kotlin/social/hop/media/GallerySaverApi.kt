package social.hop.media

import social.hop.platform.PlatformContext

/** Saves a photo where the system keeps pictures (Android: the gallery, in Pictures/Hop). */
expect object GallerySaver {
    val supported: Boolean

    /** Saves [bytes] as `[baseName].<ext>`, the extension taken from the bytes themselves. */
    suspend fun save(context: PlatformContext, bytes: ByteArray, baseName: String): Boolean
}
