package social.hop.sound

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import social.hop.shared.R

/**
 * Hop's own sounds and which ones are chosen. The 8-bit set is the default; the
 * others ship too, and the phone's own ringtone or classic tones stay one tap away.
 * Kept in plain shared preferences: the ringer and the notifier read them synchronously.
 */
object HopSounds {
    enum class Kind(val key: String, val default: String) {
        Ringtone("ringtone", "quest"),
        Ringback("ringback", "8bit"),
        Notification("notification", "chime"),
        CallTones("call_tones", "8bit"),
    }

    /** One choice. [res] null means the phone's own sound ([SYSTEM]) or classic tones ([CLASSIC]). */
    data class Sound(val id: String, val label: String, val res: Int?)

    const val SYSTEM = "system"
    const val CLASSIC = "classic"
    /** A ringtone picked from the phone's list: stored as "uri:<content uri>". */
    const val PICKED = "uri:"

    fun choices(kind: Kind): List<Sound> = when (kind) {
        Kind.Ringtone -> listOf(
            Sound("quest", "Quest · 8-bit", R.raw.ring_quest),
            Sound("tavern", "Tavern · 8-bit", R.raw.ring_tavern),
            Sound("kalimba", "Kalimba", R.raw.ring_kalimba),
            Sound("hop", "Hop", R.raw.ring_hop),
            Sound("keys", "Keys", R.raw.ring_keys),
            Sound("bells", "Bells", R.raw.ring_bells),
            Sound(SYSTEM, "Phone's ringtone", null),
        )
        Kind.Ringback -> listOf(
            Sound("8bit", "Waiting · 8-bit", R.raw.back_8bit),
            Sound("kalimba", "Kalimba", R.raw.back_kalimba),
            Sound("hop", "Hop", R.raw.back_hop),
            Sound("keys", "Keys", R.raw.back_keys),
            Sound("bells", "Bells", R.raw.back_bells),
            Sound(CLASSIC, "Classic tone", null),
        )
        Kind.Notification -> listOf(
            Sound("chime", "Chime · 8-bit", R.raw.notify_chime),
            Sound("item", "Item · 8-bit", R.raw.notify_item),
            Sound("levelup", "Level up · 8-bit", R.raw.notify_levelup),
            Sound("kalimba", "Kalimba", R.raw.notify_kalimba),
            Sound("hop", "Hop", R.raw.notify_hop),
            Sound("keys", "Keys", R.raw.notify_keys),
            Sound("bells", "Bells", R.raw.notify_bells),
            Sound(SYSTEM, "Phone's default", null),
        )
        Kind.CallTones -> listOf(
            Sound("8bit", "8-bit", R.raw.tone_connected),
            Sound(CLASSIC, "Classic tones", null),
        )
    }

    private fun prefs(context: Context): SharedPreferences = context.getSharedPreferences("sounds", Context.MODE_PRIVATE)

    fun chosen(context: Context, kind: Kind): String = prefs(context).getString(kind.key, kind.default) ?: kind.default

    fun choose(context: Context, kind: Kind, id: String) {
        prefs(context).edit().putString(kind.key, id).apply()
        if (kind == Kind.Notification) social.hop.service.HopNotifier.createChannels(context)
    }

    /** The chosen Hop sound, or null for the phone's own / classic / a picked ringtone. */
    fun sound(context: Context, kind: Kind): Sound? {
        val id = chosen(context, kind)
        return choices(kind).firstOrNull { it.id == id && it.res != null }
    }

    /** A ringtone picked from the phone's list, if that's the choice. */
    fun pickedRingtone(context: Context): Uri? =
        chosen(context, Kind.Ringtone).takeIf { it.startsWith(PICKED) }?.removePrefix(PICKED)?.let(Uri::parse)

    fun label(context: Context, kind: Kind, pickedTitle: (Uri) -> String?): String {
        val id = chosen(context, kind)
        if (id.startsWith(PICKED)) return pickedTitle(Uri.parse(id.removePrefix(PICKED))) ?: "Phone ringtone"
        return choices(kind).firstOrNull { it.id == id }?.label ?: choices(kind).first().label
    }

    /**
     * By name (…/raw/notify_chime), not by number: notification channels keep this URI
     * across app updates, and resource numbers can change from one build to the next.
     */
    fun uri(context: Context, res: Int): Uri =
        Uri.parse("android.resource://${context.packageName}/raw/${context.resources.getResourceEntryName(res)}")

    /** A player for [res]: [looping] for ring and ringback, released by the caller (or on completion). */
    fun player(context: Context, res: Int, usage: Int, looping: Boolean, volume: Float = 1f): MediaPlayer? = runCatching {
        MediaPlayer().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            setDataSource(context, uri(context, res))
            isLooping = looping
            setVolume(volume, volume)
            if (!looping) setOnCompletionListener { runCatching { it.release() } }
            prepare()
            start()
        }
    }.getOrNull()
}
