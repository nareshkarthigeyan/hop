package social.hop.data

import social.hop.platform.PlatformContext
import social.hop.platform.keyValues
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * money lane (#95): this phone's own money settings. My UPI ID (shared only on my money cards in
 * chats, never on a profile) and, per chat, whether Splits suggests the fewest payments.
 */
class MoneyPrefs private constructor(context: PlatformContext) {
    private val prefs = context.keyValues("money")
    private val _upi = MutableStateFlow(prefs.getString(KEY_UPI, null)?.takeIf { Splits.isUpi(it) })
    val upi: StateFlow<String?> = _upi.asStateFlow()
    private val _noSimplify = MutableStateFlow(prefs.getStringSet(KEY_NO_SIMPLIFY, emptySet()).orEmpty().toSet())

    /** Chats where I turned "Simplify debts" off (on by default). */
    val noSimplify: StateFlow<Set<String>> = _noSimplify.asStateFlow()

    fun setUpi(value: String?) {
        val v = value?.trim()?.takeIf { it.isNotEmpty() }
        require(v == null || Splits.isUpi(v)) { "not a UPI ID" }
        prefs.edit().apply { if (v == null) remove(KEY_UPI) else putString(KEY_UPI, v) }.apply()
        _upi.value = v
    }

    fun setSimplify(chat: String, on: Boolean) {
        val next = if (on) _noSimplify.value - chat else _noSimplify.value + chat
        prefs.edit().putStringSet(KEY_NO_SIMPLIFY, next).apply()
        _noSimplify.value = next
    }

    companion object {
        private const val KEY_UPI = "upi"
        private const val KEY_NO_SIMPLIFY = "no_simplify"

        @Volatile private var instance: MoneyPrefs? = null

        fun get(context: PlatformContext): MoneyPrefs = instance ?: synchronized(this) {
            instance ?: MoneyPrefs(context).also { instance = it }
        }
    }
}
