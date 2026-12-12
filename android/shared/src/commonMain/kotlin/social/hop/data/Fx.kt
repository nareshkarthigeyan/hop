package social.hop.data

import social.hop.platform.PlatformContext
import social.hop.platform.keyValues
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.util.Currency
import java.util.Locale

/**
 * money lane (#95): currencies and conversion. Exact arithmetic only (integers and BigDecimal):
 * stored balances never pass through a float.
 *
 * A rate is "how many [to] for one [from]" (83.48 rupees for one dollar), kept as the decimal
 * text someone saw or typed so a payment record says exactly what it used.
 */
object Fx {
    /** Rates are written with at most this many decimals. */
    const val RATE_DECIMALS = 6
    private val MAX_RATE = BigDecimal("10000000")

    /** "83.48" (also "83,48"): a positive rate, or null. */
    fun parseRate(text: String): BigDecimal? {
        val t = text.trim().replace(',', '.')
        if (!t.matches(Regex("""\d{1,8}(\.\d{1,$RATE_DECIMALS})?|\.\d{1,$RATE_DECIMALS}"""))) return null
        val r = t.toBigDecimal()
        return r.takeIf { it.signum() > 0 && it <= MAX_RATE }
    }

    /** A rate as people read it: up to 4 significant decimals ("83.48", "0.012", "1.0832"). */
    fun showRate(r: BigDecimal): String {
        val scaled = if (r >= BigDecimal.ONE) r.setScale(4, RoundingMode.HALF_UP) else r.round(MathContext(4, RoundingMode.HALF_UP))
        return scaled.stripTrailingZeros().toPlainString()
    }

    /** A rate as written into a record (fixed, at most [RATE_DECIMALS] decimals). */
    fun wireRate(r: BigDecimal): String = r.setScale(RATE_DECIMALS, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

    /**
     * [minor] of [from] in [to] at [rate] (to per one from), rounded half up to [to]'s minor
     * unit. Null when it comes to nothing or is too large.
     */
    fun convert(minor: Long, from: String, to: String, rate: BigDecimal): Long? {
        val major = BigDecimal.valueOf(minor).movePointLeft(Money.digits(from))
        val out = major.multiply(rate).movePointRight(Money.digits(to)).setScale(0, RoundingMode.HALF_UP)
        return runCatching { out.longValueExact() }.getOrNull()?.takeIf { it in 1..Money.MAX_MINOR }
    }

    /** The other way: how much of [paid] buys [minor] of [debt] at [rate] ([debt] per one [paid]). */
    fun cost(minor: Long, debt: String, paid: String, rate: BigDecimal): Long? {
        val major = BigDecimal.valueOf(minor).movePointLeft(Money.digits(debt))
        val out = major.divide(rate, MathContext.DECIMAL128).movePointRight(Money.digits(paid)).setScale(0, RoundingMode.HALF_UP)
        return runCatching { out.longValueExact() }.getOrNull()?.takeIf { it in 1..Money.MAX_MINOR }
    }

    /** The phone's own currency, if it has one we know. */
    fun localeCurrency(locale: Locale = Locale.getDefault()): String? =
        runCatching { Currency.getInstance(locale).currencyCode }.getOrNull()?.takeIf { Money.isCurrency(it) }

    /**
     * The currency a new expense starts in: what this chat uses most, else what I used last,
     * else the phone's own, else rupees.
     */
    fun defaultCurrency(ledger: Ledger?, recent: List<String>, locale: Locale = Locale.getDefault()): String {
        val used = ledger?.let { l -> (l.live.map { it.current.currency } + l.livePayments.map { it.currency }) }.orEmpty()
        used.groupingBy { it }.eachCount().maxWithOrNull(compareBy<Map.Entry<String, Int>> { it.value }.thenByDescending { it.key })?.let { return it.key }
        return recent.firstOrNull() ?: localeCurrency(locale) ?: Money.DEFAULT_CURRENCY
    }

    /** The picker's list: recent first, then every currency, matching [query] by code or name. */
    fun pickList(query: String, recent: List<String>, locale: Locale = Locale.getDefault()): List<String> {
        val all = Currency.getAvailableCurrencies().map { it.currencyCode }.filter { Money.isCurrency(it) }.sorted()
        val q = query.trim()
        fun matches(code: String) = q.isEmpty() || code.contains(q, ignoreCase = true) || name(code, locale).contains(q, ignoreCase = true) ||
            Money.symbol(code).trim() == q
        val head = (recent + Money.COMMON).distinct().filter { Money.isCurrency(it) && matches(it) }
        return head + all.filter { it !in head && matches(it) }
    }

    /** "Indian Rupee". */
    fun name(code: String, locale: Locale = Locale.getDefault()): String =
        runCatching { Currency.getInstance(code).getDisplayName(locale) }.getOrDefault(code)
}

/**
 * Daily reference rates (the ECB's, via Frankfurter): [rates] are units of each currency for one
 * [base]. [date] is the day they're for ("2026-12-10").
 */
data class RateTable(val base: String, val date: String, val rates: Map<String, BigDecimal>, val fetchedAt: Long = 0) {
    /** [to] per one [from], when both are known. */
    fun rate(from: String, to: String): BigDecimal? {
        if (from == to) return BigDecimal.ONE
        val f = if (from == base) BigDecimal.ONE else rates[from] ?: return null
        val t = if (to == base) BigDecimal.ONE else rates[to] ?: return null
        return t.divide(f, MathContext.DECIMAL64)
    }

    fun has(code: String) = code == base || code in rates

    /** "10 Dec". */
    fun shortDate(): String = runCatching {
        val d = java.time.LocalDate.parse(date)
        "${d.dayOfMonth} ${d.month.getDisplayName(java.time.format.TextStyle.SHORT, Locale.UK)}"
    }.getOrDefault(date)

    fun encode(): String = JSONObject().put("base", base).put("date", date).put("at", fetchedAt)
        .put("rates", JSONObject().apply { rates.forEach { (k, v) -> put(k, v.toPlainString()) } }).toString()

    companion object {
        /** A Frankfurter answer ({"amount":1,"base":"INR","date":"…","rates":{"USD":0.01198,…}}) or our cache. */
        fun decode(json: String?, fetchedAt: Long? = null): RateTable? {
            val o = runCatching { JSONObject(json ?: return null) }.getOrNull() ?: return null
            val base = o.optString("base").takeIf { Money.isCurrency(it) } ?: return null
            val date = o.optString("date").takeIf { it.matches(Regex("""\d{4}-\d{2}-\d{2}""")) } ?: return null
            val r = o.optJSONObject("rates") ?: return null
            val rates = r.keys().asSequence().mapNotNull { k ->
                val v = runCatching { BigDecimal(r.get(k).toString()) }.getOrNull()
                if (Money.isCurrency(k) && v != null && v.signum() > 0) k to v else null
            }.toMap()
            if (rates.isEmpty()) return null
            return RateTable(base, date, rates, fetchedAt ?: o.optLong("at", 0))
        }
    }
}

/** "$21.40 (₹1,786.50)" for a payment in another currency, else "₹1,786.50". */
fun Payment.amountWords(): String =
    if (crossCurrency) "${Money.format(paid!!, paidCurrency!!)} (${Money.format(amount, currency)})" else Money.format(amount, currency)

/** "at ₹83.48 per $1", for a payment in another currency. */
fun Payment.rateWords(): String? = if (!crossCurrency) null else rate?.let { Fx.parseRate(it) }?.let {
    "at ${Money.symbol(currency).trim()}${Fx.showRate(it)} per ${Money.symbol(paidCurrency!!).trim()}1"
}

/** A total in one currency made from several: "≈ ₹4,210", and which currencies had no rate. */
data class Converted(val total: Long, val currency: String, val missing: Set<String>)

/** Display-only sums across currencies. The stored per-currency balances never change. */
fun RateTable.total(amounts: Map<String, Long>, into: String): Converted {
    var sum = 0L
    val missing = sortedSetOf<String>()
    for ((cur, x) in amounts) {
        if (x == 0L) continue
        if (cur == into) { sum += x; continue }
        val r = rate(cur, into)
        val v = r?.let { Fx.convert(kotlin.math.abs(x), cur, into, it) }
        if (v == null) missing += cur else sum += if (x < 0) -v else v
    }
    return Converted(sum, into, missing)
}

/**
 * The phone's cached rates and whether to fetch them. Only currency codes go out
 * ("from=INR"); nothing about the person or their money.
 */
class FxRates private constructor(context: PlatformContext) {
    private val prefs = context.keyValues("money_fx")
    private val _on = MutableStateFlow(prefs.getBoolean(KEY_ON, true))
    private val _table = MutableStateFlow(RateTable.decode(prefs.getString(KEY_TABLE, null)))
    private val _home = MutableStateFlow(prefs.getString(KEY_HOME, null)?.takeIf { Money.isCurrency(it) } ?: Fx.localeCurrency() ?: Money.DEFAULT_CURRENCY)
    private val _converted = MutableStateFlow(prefs.getBoolean(KEY_CONVERTED, false))
    private val _recent = MutableStateFlow(prefs.getString(KEY_RECENT, "").orEmpty().split(',').filter { Money.isCurrency(it) })

    /** "Exchange rates" in Settings (on by default). */
    val on: StateFlow<Boolean> = _on.asStateFlow()
    val table: StateFlow<RateTable?> = _table.asStateFlow()
    /** The currency "Show everything in" uses. */
    val home: StateFlow<String> = _home.asStateFlow()
    val converted: StateFlow<Boolean> = _converted.asStateFlow()
    /** Currencies I picked, newest first. */
    val recent: StateFlow<List<String>> = _recent.asStateFlow()

    fun setOn(v: Boolean) { prefs.edit().putBoolean(KEY_ON, v).apply(); _on.value = v }
    fun setHome(code: String) { if (Money.isCurrency(code)) { prefs.edit().putString(KEY_HOME, code).apply(); _home.value = code } }
    fun setConverted(v: Boolean) { prefs.edit().putBoolean(KEY_CONVERTED, v).apply(); _converted.value = v }

    fun used(code: String) {
        if (!Money.isCurrency(code)) return
        val next = (listOf(code) + _recent.value.filter { it != code }).take(8)
        prefs.edit().putString(KEY_RECENT, next.joinToString(",")).apply()
        _recent.value = next
    }

    /** The table to use, when rates are on. */
    fun usable(): RateTable? = _table.value.takeIf { _on.value }

    /**
     * Fetches today's rates when on and the cache is older than [MAX_AGE_MS] (or for another
     * base). Works offline from the cache; failures are quiet.
     */
    suspend fun refresh(now: Long = System.currentTimeMillis()) {
        if (!_on.value) return
        val base = _home.value
        val t = _table.value
        if (t != null && t.base == base && now - t.fetchedAt < MAX_AGE_MS) return
        val fresh = withContext(Dispatchers.IO) {
            runCatching {
                val c = java.net.URL("$ENDPOINT?from=$base").openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 8_000
                c.readTimeout = 8_000
                c.instanceFollowRedirects = true
                c.setRequestProperty("Accept", "application/json")
                c.setRequestProperty("User-Agent", "Hop")
                try {
                    if (c.responseCode != 200) null else c.inputStream.use { s -> s.readBytes().decodeToString().take(64_000) }
                } finally { c.disconnect() }
            }.getOrNull()
        }?.let { RateTable.decode(it, now) } ?: return
        cache(fresh)
    }

    /** Keeps [t] as the rates to use (a fetch, or a screenshot's fixed table). */
    fun cache(t: RateTable) {
        prefs.edit().putString(KEY_TABLE, t.encode()).apply()
        _table.value = t
    }

    companion object {
        const val ENDPOINT = "https://api.frankfurter.app/latest"
        const val MAX_AGE_MS = 6 * 3_600_000L
        private const val KEY_ON = "on"
        private const val KEY_TABLE = "table"
        private const val KEY_HOME = "home"
        private const val KEY_CONVERTED = "converted"
        private const val KEY_RECENT = "recent"

        @Volatile private var instance: FxRates? = null

        fun get(context: PlatformContext): FxRates = instance ?: synchronized(this) {
            instance ?: FxRates(context).also { instance = it }
        }
    }
}
