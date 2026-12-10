package social.hop.data

import java.util.Currency

/**
 * money lane: app record kinds 60-79 (hop-proto `chat.rs`, "Money lane kinds"). 60-69 are cards
 * (they turn their author's plain-text message into a card), 70-79 records on a card.
 */
object MoneyKind {
    /** Bill splitting (#95): an expense card. */
    const val EXPENSE = 60

    /** Bill splitting (#95): a settle-up payment card. */
    const val PAYMENT = 61

    /** File sharing (#94): a file offer card. */
    const val FILE_OFFER = 62

    /** Check-ins (#110): a check-in card ("got home ✓"). */
    const val CHECK_IN = 63

    /** Step challenges (#112): a challenge card. */
    const val STEP_CHALLENGE = 64

    /** Bill splitting: an edit or delete of an expense or payment, by the person who added it. */
    const val MONEY_EDIT = 70

    /** Bill splitting: my UPI ID (so friends can pay me), on one of my money cards. */
    const val UPI = 71

    /** File sharing: the receiver's answer (accept / decline) and the sender's cancel. */
    const val FILE_ANSWER = 72

    /** Check-ins: "let me know when you get home", watch-me updates. */
    const val CHECK_IN_OP = 73

    /** Step challenges: joining, and my daily totals. */
    const val STEPS = 74
}

/**
 * money lane: amounts. Always integer minor units (paise, cents), never floating point. A
 * currency is an ISO 4217 code; its number of decimals comes from [Currency] (INR 2, JPY 0).
 */
object Money {
    const val DEFAULT_CURRENCY = "INR"

    /** The largest amount accepted (₹1,000 crore in paise): keeps every product in a Long. */
    const val MAX_MINOR = 1_000_000_000_000L

    /** Currencies offered in the picker (any valid code from a peer is still shown). */
    val COMMON = listOf("INR", "USD", "EUR", "GBP", "AED", "SGD", "JPY", "AUD", "CAD")

    fun isCurrency(code: String): Boolean = code.length == 3 && code.all { it in 'A'..'Z' } &&
        runCatching { Currency.getInstance(code) }.isSuccess

    /** Decimals of [currency] (2 when unknown). */
    fun digits(currency: String): Int =
        runCatching { Currency.getInstance(currency).defaultFractionDigits }.getOrNull()?.takeIf { it in 0..3 } ?: 2

    fun symbol(currency: String): String = when (currency) {
        "INR" -> "₹"
        "USD", "AUD", "CAD", "SGD" -> if (currency == "USD") "$" else currency.take(2) + "$"
        "EUR" -> "€"
        "GBP" -> "£"
        "JPY" -> "¥"
        else -> "$currency "
    }

    /**
     * Reads what someone typed ("1,200", "1200.5", "₹ 99.90") as minor units of [currency]. Null
     * when it isn't an amount, has more decimals than the currency, is zero or is too large.
     */
    fun parse(text: String, currency: String): Long? {
        val t = text.trim().removePrefix(symbol(currency).trim()).replace(",", "").replace(" ", "").replace(" ", "")
        if (t.isEmpty() || !t.matches(Regex("""\d{1,13}(\.\d*)?|\.\d+"""))) return null
        val d = digits(currency)
        val whole = t.substringBefore('.').ifEmpty { "0" }
        val frac = if ('.' in t) t.substringAfter('.') else ""
        if (frac.length > d) return null
        val minor = runCatching {
            Math.addExact(Math.multiplyExact(whole.toLong(), pow10(d)), (frac.padEnd(d, '0').ifEmpty { "0" }).toLong())
        }.getOrNull() ?: return null
        return minor.takeIf { it in 1..MAX_MINOR }
    }

    private fun pow10(d: Int): Long = (1..d).fold(1L) { a, _ -> a * 10 }

    /**
     * "₹1,20,000", "₹1,200.50", "$12.30", "¥500". Whole amounts drop ".00" unless [decimals].
     * Negative amounts get a leading minus. Indian grouping for INR.
     */
    fun format(minor: Long, currency: String, decimals: Boolean = false): String {
        val d = digits(currency)
        val neg = minor < 0
        val abs = if (minor == Long.MIN_VALUE) Long.MAX_VALUE else kotlin.math.abs(minor)
        val p = pow10(d)
        val whole = abs / p
        val frac = abs % p
        val grouped = if (currency == "INR") groupIndian(whole) else group3(whole)
        val tail = if (d > 0 && (frac != 0L || decimals)) "." + frac.toString().padStart(d, '0') else ""
        return (if (neg) "−" else "") + symbol(currency) + grouped + tail
    }

    /** The amount as a plain decimal for a field or a UPI link: "1200.50", "500". */
    fun plain(minor: Long, currency: String): String {
        val d = digits(currency)
        if (d == 0) return minor.toString()
        val p = pow10(d)
        return "${minor / p}." + (minor % p).toString().padStart(d, '0')
    }

    private fun group3(n: Long): String = n.toString().reversed().chunked(3).joinToString(",").reversed()

    private fun groupIndian(n: Long): String {
        val s = n.toString()
        if (s.length <= 3) return s
        val last3 = s.takeLast(3)
        val rest = s.dropLast(3).reversed().chunked(2).joinToString(",").reversed()
        return "$rest,$last3"
    }
}
