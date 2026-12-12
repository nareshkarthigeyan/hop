package social.hop.data

import org.json.JSONObject
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatItem
import social.hop.data.model.FeedId

/** How an expense is shared. */
enum class SplitType(val code: String, val label: String, val short: String) {
    EQUAL("eq", "Equally", "Equally"),
    EXACT("ex", "Exact amounts", "Exact"),
    PERCENT("pc", "Percentages", "Percent"),
    SHARES("sh", "Shares", "Shares"),
    ;

    companion object {
        fun of(code: String): SplitType? = entries.firstOrNull { it.code == code }
    }
}

/**
 * Who shares an expense and how. [weights] holds only the people in it (someone left out is
 * simply absent): 1 each for [SplitType.EQUAL], minor units for [SplitType.EXACT], basis points
 * (1/100 of a percent, summing to 10,000) for [SplitType.PERCENT], whole shares for
 * [SplitType.SHARES].
 */
data class Split(val type: SplitType, val weights: Map<FeedId, Long>) {
    /**
     * What each person owes of [amount], in minor units, summing exactly to [amount]. Null when
     * the split doesn't add up. Pure integer arithmetic: the same on every phone.
     */
    fun owed(amount: Long): Map<FeedId, Long>? {
        if (amount !in 1..Money.MAX_MINOR || weights.isEmpty() || weights.size > Splits.PEOPLE_MAX) return null
        if (weights.values.any { it < 0 }) return null
        return when (type) {
            SplitType.EXACT -> weights.takeIf { w -> w.values.fold(0L) { a, b -> a + b } == amount }
            SplitType.EQUAL -> if (weights.values.all { it == 1L }) Splits.allocate(amount, weights) else null
            SplitType.PERCENT -> if (weights.values.sum() == 10_000L) Splits.allocate(amount, weights) else null
            SplitType.SHARES -> if (weights.values.all { it in 1..Splits.SHARES_MAX }) Splits.allocate(amount, weights) else null
        }
    }
}

/** One version of an expense (the first, or an edit). */
data class ExpenseData(
    val amount: Long,
    val currency: String,
    val note: String,
    val payer: FeedId,
    /** When it happened (the person's choice, Unix ms). */
    val date: Long,
    val split: Split,
    /** The adder's UPI ID, if they set one. */
    val upi: String? = null,
) {
    /** Each person's share, or null if this version doesn't add up. */
    val owed: Map<FeedId, Long>? by lazy { split.owed(amount) }
}

/** A version in an expense's history: who changed it, when, and how it read after. */
data class ExpenseVersion(val by: FeedId, val ts: Long, val data: ExpenseData?, val deleted: Boolean = false)

/** An expense card as every phone works it out: its current version and the history. */
data class Expense(
    val id: String,
    val adder: FeedId,
    val ts: Long,
    val current: ExpenseData,
    val history: List<ExpenseVersion>,
    val deleted: Boolean,
) {
    val edited: Boolean get() = history.size > 1
}

/** A settle-up: [from] paid [to] outside Hop (cash, UPI, a bank). */
data class Payment(
    val id: String,
    val adder: FeedId,
    val ts: Long,
    val from: FeedId,
    val to: FeedId,
    val amount: Long,
    val currency: String,
    val note: String = "",
    val deleted: Boolean = false,
    /** Paid in another currency: what changed hands, at [rate] ([currency] per one [paidCurrency]). */
    val paid: Long? = null,
    val paidCurrency: String? = null,
    val rate: String? = null,
) {
    /** Paid in a different currency from the debt it settles. */
    val crossCurrency: Boolean get() = paid != null && paidCurrency != null && paidCurrency != currency
}

/** "[from] pays [to] [amount]". */
data class Transfer(val from: FeedId, val to: FeedId, val amount: Long, val currency: String)

/** Everything money in one chat. */
data class Ledger(val expenses: List<Expense>, val payments: List<Payment>) {
    val live: List<Expense> get() = expenses.filter { !it.deleted }
    val livePayments: List<Payment> get() = payments.filter { !it.deleted }
    val isEmpty: Boolean get() = expenses.isEmpty() && payments.isEmpty()
    val currencies: List<String> by lazy { (live.map { it.current.currency } + livePayments.map { it.currency }).distinct().sorted() }

    /**
     * Each person's net per currency: what they paid minus what they owe (positive: others owe
     * them). Every currency's balances sum to exactly zero.
     */
    val balances: Map<String, Map<FeedId, Long>> by lazy {
        val out = sortedMapOf<String, java.util.TreeMap<FeedId, Long>>()
        for (e in live) {
            val d = e.current
            val owed = d.owed ?: continue
            val m = out.getOrPut(d.currency) { java.util.TreeMap() }
            m.merge(d.payer, d.amount, Long::plus)
            for ((who, x) in owed) m.merge(who, -x, Long::plus)
        }
        for (p in livePayments) {
            val m = out.getOrPut(p.currency) { java.util.TreeMap() }
            m.merge(p.from, p.amount, Long::plus)
            m.merge(p.to, -p.amount, Long::plus)
        }
        out.mapValues { (_, m) -> m.filterValues { it != 0L } }.filterValues { it.isNotEmpty() }
    }

    /**
     * What [a] and [b] owe each other directly, per currency (positive: [b] owes [a]): shares of
     * expenses one of them paid, less payments between them.
     */
    fun between(a: FeedId, b: FeedId): Map<String, Long> {
        val out = sortedMapOf<String, Long>()
        for (e in live) {
            val d = e.current
            val owed = d.owed ?: continue
            if (d.payer == a) owed[b]?.let { out.merge(d.currency, it, Long::plus) }
            if (d.payer == b) owed[a]?.let { out.merge(d.currency, -it, Long::plus) }
        }
        for (p in livePayments) {
            if (p.from == b && p.to == a) out.merge(p.currency, -p.amount, Long::plus)
            if (p.from == a && p.to == b) out.merge(p.currency, p.amount, Long::plus)
        }
        return out.filterValues { it != 0L }
    }

    /** Everyone who appears in the ledger. */
    val people: Set<FeedId> by lazy {
        buildSet {
            for (e in live) { add(e.current.payer); addAll(e.current.split.weights.keys) }
            for (p in livePayments) { add(p.from); add(p.to) }
        }
    }

    /**
     * Who should pay whom to settle everything: the fewest payments when [simplify] (anyone may
     * pay anyone), otherwise each pair's direct debts.
     */
    fun suggestions(simplify: Boolean): List<Transfer> =
        if (simplify) {
            balances.flatMap { (cur, net) -> Splits.simplify(net, cur) }
        } else {
            val ppl = people.sorted()
            buildList {
                for (i in ppl.indices) for (j in i + 1 until ppl.size) {
                    for ((cur, x) in between(ppl[i], ppl[j])) {
                        if (x > 0) add(Transfer(ppl[j], ppl[i], x, cur)) else if (x < 0) add(Transfer(ppl[i], ppl[j], -x, cur))
                    }
                }
            }
        }
}

/**
 * money lane (#95): bill splitting in chats. An expense is a card ([MoneyKind.EXPENSE]) whose
 * JSON holds the amount (minor units), currency, note, payer, date and split; a settle-up is a
 * [MoneyKind.PAYMENT] card. Edits and deletes are [MoneyKind.MONEY_EDIT] records that only the
 * person who added the card can make, applied in that person's own order (their feed seq), so
 * every phone ends up with the same expense whatever order records arrived in, and the history
 * stays visible. Balances are integer sums of integer shares: they add up to zero exactly.
 */
object Splits {
    const val NOTE_MAX = 80
    const val PEOPLE_MAX = 40
    const val SHARES_MAX = 1_000L
    const val UPI_MAX = 80

    // ---- what goes on the wire ----

    /** The plain text apps without splits show (its first line is the card's title in the inbox). */
    fun fallback(name: String, d: ExpenseData): String =
        "$name added ${Money.format(d.amount, d.currency)} · ${d.note.ifBlank { "an expense" }}\nUpdate Hop to see the split"

    fun paymentFallback(fromName: String, toName: String, amount: Long, currency: String, paid: Long? = null, paidCurrency: String? = null): String =
        "$fromName paid $toName " + (if (paid != null && paidCurrency != null && paidCurrency != currency) "${Money.format(paid, paidCurrency)} (${Money.format(amount, currency)})" else Money.format(amount, currency)) +
            "\nUpdate Hop to see it"

    fun encode(d: ExpenseData, op: String? = null): String = JSONObject().apply {
        if (op != null) put("op", op)
        put("v", 1)
        put("a", d.amount)
        put("c", d.currency)
        put("n", d.note.trim().take(NOTE_MAX))
        put("p", d.payer)
        put("d", d.date)
        put("t", d.split.type.code)
        put("w", JSONObject().apply { d.split.weights.toSortedMap().forEach { (k, v) -> put(k, v) } })
        d.upi?.let { put("u", it) }
    }.toString()

    fun edit(d: ExpenseData): String = encode(d, "edit")
    fun delete(): String = JSONObject().put("op", "del").toString()

    /**
     * A payment. [amount] in [currency] is what it settles (and what balances use, on every
     * phone, old ones included). Paid in another currency: [paid] of [paidCurrency] at [rate]
     * ([currency] per one [paidCurrency]), kept so everyone sees exactly what was used.
     */
    fun payment(
        from: FeedId,
        to: FeedId,
        amount: Long,
        currency: String,
        note: String = "",
        upi: String? = null,
        paid: Long? = null,
        paidCurrency: String? = null,
        rate: String? = null,
    ): String = JSONObject()
        .put("v", 1).put("f", from).put("t", to).put("a", amount).put("c", currency).put("n", note.trim().take(NOTE_MAX))
        .apply { upi?.let { put("u", it) } }
        .apply { if (paid != null && paidCurrency != null && paidCurrency != currency && rate != null) put("pa", paid).put("pc", paidCurrency).put("r", rate) }
        .toString()

    fun upiRecord(upi: String): String = JSONObject().put("u", upi.trim()).toString()

    /** Does a whole encoded expense fit in one record? */
    fun fits(json: String): Boolean = json.toByteArray().size <= social.hop.data.model.ChatAppKind.MAX_DATA

    // ---- reading it back ----

    private fun clean(s: String?, max: Int): String = s.orEmpty().replace(Regex("\\s+"), " ").trim().take(max)

    fun isUpi(s: String): Boolean = s.length <= UPI_MAX && s.matches(Regex("""[A-Za-z0-9.\-_]{2,256}@[A-Za-z][A-Za-z0-9]{1,63}"""))

    /** An expense version from its JSON, or null when it doesn't read or doesn't add up. */
    fun decode(json: String): ExpenseData? {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        if (o.optInt("v", 1) != 1) return null
        val amount = o.optLong("a", -1)
        val cur = o.optString("c", Money.DEFAULT_CURRENCY)
        if (!Money.isCurrency(cur)) return null
        val type = SplitType.of(o.optString("t")) ?: return null
        val payer = o.optString("p").takeIf { it.isNotEmpty() } ?: return null
        val w = o.optJSONObject("w") ?: return null
        val weights = java.util.TreeMap<FeedId, Long>()
        for (k in w.keys()) {
            val v = w.opt(k)
            if (v !is Number || v is Double || v is Float) return null
            weights[k] = v.toLong()
        }
        val upi = o.optString("u").takeIf { isUpi(it) }
        val d = ExpenseData(amount, cur, clean(o.optString("n"), NOTE_MAX), payer, o.optLong("d", 0), Split(type, weights), upi)
        return d.takeIf { it.owed != null }
    }

    /** The expense on a card (null when it isn't one, or it doesn't read). */
    fun expense(item: ChatItem): Expense? {
        if (item.appCard != MoneyKind.EXPENSE || item.removed) return null
        val adder = item.author.feed
        val first = item.apps.filter { it.kind == MoneyKind.EXPENSE && it.author == adder }.minByOrNull { it.seq } ?: return null
        val d0 = decode(first.data) ?: return null
        val history = mutableListOf(ExpenseVersion(adder, first.ts, d0))
        var cur = d0
        var deleted = false
        for (r in edits(item.apps, adder)) {
            val o = runCatching { JSONObject(r.data) }.getOrNull() ?: continue
            when (o.optString("op")) {
                "edit" -> decode(r.data)?.let { cur = it; history += ExpenseVersion(adder, r.ts, it) }
                "del" -> { deleted = true; history += ExpenseVersion(adder, r.ts, null, deleted = true) }
            }
            if (deleted) break
        }
        return Expense(item.id, adder, item.ts, cur, history, deleted)
    }

    /** The payment on a card. Only someone in it ([from] or [to]) can record it. */
    fun payment(item: ChatItem): Payment? {
        if (item.appCard != MoneyKind.PAYMENT || item.removed) return null
        val adder = item.author.feed
        val first = item.apps.filter { it.kind == MoneyKind.PAYMENT && it.author == adder }.minByOrNull { it.seq } ?: return null
        val o = runCatching { JSONObject(first.data) }.getOrNull() ?: return null
        val from = o.optString("f")
        val to = o.optString("t")
        val amount = o.optLong("a", -1)
        val cur = o.optString("c", Money.DEFAULT_CURRENCY)
        if (from.isEmpty() || to.isEmpty() || from == to || adder !in setOf(from, to)) return null
        if (amount !in 1..Money.MAX_MINOR || !Money.isCurrency(cur)) return null
        val deleted = edits(item.apps, adder).any { runCatching { JSONObject(it.data).optString("op") }.getOrNull() == "del" }
        val pc = o.optString("pc").takeIf { Money.isCurrency(it) && it != cur }
        val pa = o.optLong("pa", -1).takeIf { pc != null && it in 1..Money.MAX_MINOR }
        val r = o.optString("r").takeIf { pa != null && Fx.parseRate(it) != null }
        val cross = pc != null && pa != null && r != null
        return Payment(
            item.id, adder, item.ts, from, to, amount, cur, clean(o.optString("n"), NOTE_MAX), deleted,
            paid = if (cross) pa else null, paidCurrency = if (cross) pc else null, rate = if (cross) r else null,
        )
    }

    /** The adder's edits, in the order they made them. */
    private fun edits(apps: List<ChatApp>, adder: FeedId): List<ChatApp> =
        apps.filter { it.kind == MoneyKind.MONEY_EDIT && it.author == adder }.sortedBy { it.seq }

    /** Every expense and payment in a chat's items, oldest first. */
    fun ledger(items: List<ChatItem>): Ledger {
        val sorted = items.sortedWith(compareBy<ChatItem>({ it.ts }, { it.id }))
        return Ledger(sorted.mapNotNull { expense(it) }, sorted.mapNotNull { payment(it) })
    }

    /** Is this item a money card (an expense or a payment)? */
    fun isMoneyCard(item: ChatItem): Boolean = item.appCard == MoneyKind.EXPENSE || item.appCard == MoneyKind.PAYMENT

    /** [feed]'s UPI ID in this chat: the newest they shared on a card or with a UPI record ("" clears it). */
    fun upiOf(items: List<ChatItem>, feed: FeedId): String? {
        var best: Pair<Pair<Long, Long>, String>? = null
        for (i in items) {
            if (i.removed) continue
            for (r in i.apps) {
                if (r.author != feed) continue
                val u = when (r.kind) {
                    MoneyKind.EXPENSE, MoneyKind.PAYMENT, MoneyKind.UPI ->
                        runCatching { JSONObject(r.data) }.getOrNull()?.let { o -> if (o.has("u")) o.optString("u") else null }
                    else -> null
                } ?: continue
                val key = r.ts to r.seq
                if (best == null || compareValuesBy(key, best.first, { it.first }, { it.second }) > 0) best = key to u
            }
        }
        return best?.second?.takeIf { isUpi(it) }
    }

    // ---- the maths ----

    /**
     * Splits [amount] by [weights] in whole minor units: each gets the floor of their exact
     * share, and the leftover units go one each to the largest remainders (ties: lowest feed id).
     * Deterministic, and the parts always sum to [amount].
     */
    fun allocate(amount: Long, weights: Map<FeedId, Long>): Map<FeedId, Long>? {
        val total = weights.values.fold(0L) { a, b -> runCatching { Math.addExact(a, b) }.getOrElse { return null } }
        if (total <= 0) return null
        val keys = weights.keys.sorted()
        val base = HashMap<FeedId, Long>()
        val rem = HashMap<FeedId, Long>()
        for (k in keys) {
            val w = weights.getValue(k)
            val (q, r) = mulDiv(amount, w, total) ?: return null
            base[k] = q
            rem[k] = r
        }
        var left = amount - base.values.sum()
        for (k in keys.sortedWith(compareByDescending<FeedId> { rem.getValue(it) }.thenBy { it })) {
            if (left <= 0) break
            if (weights.getValue(k) == 0L) continue
            base[k] = base.getValue(k) + 1
            left--
        }
        return java.util.TreeMap(base)
    }

    /** (a·b / c, a·b mod c) without overflow for a ≤ 10^12, b ≤ c ≤ 10^9-ish; null if it would. */
    private fun mulDiv(a: Long, b: Long, c: Long): Pair<Long, Long>? {
        val p = java.math.BigInteger.valueOf(a).multiply(java.math.BigInteger.valueOf(b))
        val qr = p.divideAndRemainder(java.math.BigInteger.valueOf(c))
        return if (qr[0].bitLength() < 63) qr[0].toLong() to qr[1].toLong() else null
    }

    /**
     * The fewest payments that settle [net] (one currency; sums to zero). For up to
     * [EXACT_MAX] people with a balance this is exact: it finds the most groups of people whose
     * balances cancel out, and each group of k settles in k-1 payments. Larger groups fall back to
     * matching the biggest debtor with the biggest creditor. Ties break on feed id, so every phone
     * suggests the same payments.
     */
    fun simplify(net: Map<FeedId, Long>, currency: String): List<Transfer> {
        val people = net.filterValues { it != 0L }.keys.sorted()
        if (people.isEmpty()) return emptyList()
        if (net.values.sum() != 0L) return emptyList()
        if (people.size > EXACT_MAX) return greedy(people, net, currency)
        val n = people.size
        val bal = LongArray(n) { net.getValue(people[it]) }
        val full = (1 shl n) - 1
        val sum = LongArray(1 shl n)
        for (m in 1..full) {
            val low = Integer.numberOfTrailingZeros(m)
            sum[m] = sum[m and (m - 1)] + bal[low]
        }
        // dp[m]: the most zero-sum groups the people in m can be split into, counting a last
        // group that doesn't sum to zero as nothing.
        val dp = IntArray(1 shl n)
        for (m in 1..full) {
            var best = 0
            var bits = m
            while (bits != 0) {
                val i = Integer.numberOfTrailingZeros(bits)
                bits = bits and (bits - 1)
                best = maxOf(best, dp[m and (1 shl i).inv()])
            }
            dp[m] = best + if (sum[m] == 0L) 1 else 0
        }
        // Peel off zero-sum groups: the smallest group (containing the lowest person left) that
        // keeps the best count for the rest.
        val out = ArrayList<Transfer>()
        var rest = full
        while (rest != 0) {
            val low = rest and -rest
            var group = rest
            val others = rest and low.inv()
            var sub = others
            var bestSub = -1
            var bestSize = Int.MAX_VALUE
            while (true) {
                val g = sub or low
                if (sum[g] == 0L && (g == rest || (sum[rest and g.inv()] == 0L && dp[rest and g.inv()] == dp[rest] - 1))) {
                    val size = Integer.bitCount(g)
                    if (size < bestSize || (size == bestSize && g < bestSub)) { bestSize = size; bestSub = g }
                }
                if (sub == 0) break
                sub = (sub - 1) and others
            }
            if (bestSub > 0) group = bestSub
            val members = (0 until n).filter { group and (1 shl it) != 0 }.map { people[it] }
            out += greedy(members, net, currency)
            rest = rest and group.inv()
        }
        return out
    }

    /** People with a balance above which [simplify] matches greedily. */
    const val EXACT_MAX = 14

    /** Biggest debtor pays biggest creditor until everyone's even (at most n-1 payments). */
    private fun greedy(people: List<FeedId>, net: Map<FeedId, Long>, currency: String): List<Transfer> {
        val bal = java.util.TreeMap<FeedId, Long>()
        for (p in people) bal[p] = net.getValue(p)
        val out = ArrayList<Transfer>()
        while (true) {
            val debtor = bal.entries.filter { it.value < 0 }.minWithOrNull(compareBy<Map.Entry<FeedId, Long>>({ it.value }, { it.key })) ?: break
            val creditor = bal.entries.filter { it.value > 0 }.minWithOrNull(compareBy<Map.Entry<FeedId, Long>>({ -it.value }, { it.key })) ?: break
            val x = minOf(-debtor.value, creditor.value)
            out += Transfer(debtor.key, creditor.key, x, currency)
            bal[debtor.key] = debtor.value + x
            bal[creditor.key] = creditor.value - x
        }
        return out
    }

    /** "Maya changed Dinner: ₹1,200 → ₹1,350, paid by you → Maya". Null when nothing visible changed. */
    fun describeChange(before: ExpenseData, after: ExpenseData, name: (FeedId) -> String): String? {
        val parts = buildList {
            if (before.amount != after.amount || before.currency != after.currency) {
                add("${Money.format(before.amount, before.currency)} → ${Money.format(after.amount, after.currency)}")
            }
            if (before.note != after.note) add("“${before.note}” → “${after.note}”")
            if (before.payer != after.payer) add("paid by ${name(before.payer)} → ${name(after.payer)}")
            if (before.split != after.split) add("the split")
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(", ")
    }

    /** What I owe (negative) or am owed (positive) on one expense. */
    fun myShare(d: ExpenseData, me: FeedId): Long {
        val owed = d.owed ?: return 0
        return (if (d.payer == me) d.amount else 0) - (owed[me] ?: 0)
    }
}
