package de.mm20.launcher2.ui.starship.paloma

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** A time-bounded grant letting one external agent drive the phone over MCP. */
data class PalomaAgentLease(
    val id: String,
    val tokenHash: ByteArray,
    val expiresAtMs: Long,
    /** True when the lease may also be used from the WireGuard (lean-mesh) listener. */
    val remote: Boolean,
    val label: String,
    /** "biometric" or "local-secret" — how the lease was approved. */
    val approvedVia: String,
)

/**
 * In-memory lease store. Only SHA-256 hashes of bearer tokens are kept, and leases are
 * deliberately NOT persisted: a Monolith restart revokes every lease.
 */
object PalomaAgentLeases {
    const val MIN_TTL_SEC = 30L
    const val MAX_TTL_SEC = 3600L
    const val DEFAULT_TTL_SEC = 600L

    private val random = SecureRandom()
    private val leases = LinkedHashMap<String, PalomaAgentLease>()
    private val lock = Any()

    @Volatile
    var clock: () -> Long = { System.currentTimeMillis() }

    /** Invoked (outside the lock) whenever the set of live leases changes. */
    @Volatile
    var onChanged: (() -> Unit)? = null

    fun clampTtl(ttlSec: Long): Long = ttlSec.coerceIn(MIN_TTL_SEC, MAX_TTL_SEC)

    private fun hash(token: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))

    /** Mints a lease. The raw token is returned exactly once to the caller. */
    fun mint(ttlSec: Long, remote: Boolean, label: String, approvedVia: String): Pair<PalomaAgentLease, String> {
        val raw = ByteArray(32).also { random.nextBytes(it) }
        val token = "plm_" + Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        val idBytes = ByteArray(6).also { random.nextBytes(it) }
        val lease = PalomaAgentLease(
            id = Base64.getUrlEncoder().withoutPadding().encodeToString(idBytes),
            tokenHash = hash(token),
            expiresAtMs = clock() + clampTtl(ttlSec) * 1000L,
            remote = remote,
            label = label.take(40).ifBlank { "external agent" },
            approvedVia = approvedVia,
        )
        synchronized(lock) { leases[lease.id] = lease }
        onChanged?.invoke()
        return lease to token
    }

    /** Returns the live lease matching [token], or null if unknown/expired/revoked. */
    fun validate(token: String?): PalomaAgentLease? {
        if (token.isNullOrBlank()) return null
        val h = hash(token)
        val now = clock()
        synchronized(lock) {
            var match: PalomaAgentLease? = null
            // Compare against every lease (no early exit) so timing doesn't leak which matched.
            for (l in leases.values) {
                if (MessageDigest.isEqual(l.tokenHash, h) && l.expiresAtMs > now) match = l
            }
            return match
        }
    }

    /** Drops expired leases; returns true if any were removed. */
    fun purgeExpired(): Boolean {
        val now = clock()
        val removed = synchronized(lock) { leases.values.removeAll { it.expiresAtMs <= now } }
        if (removed) onChanged?.invoke()
        return removed
    }

    /** Kill switch: invalidates every lease immediately. */
    fun revokeAll() {
        val had = synchronized(lock) {
            val h = leases.isNotEmpty()
            leases.clear()
            h
        }
        if (had) onChanged?.invoke()
    }

    fun active(): List<PalomaAgentLease> {
        val now = clock()
        return synchronized(lock) { leases.values.filter { it.expiresAtMs > now } }
    }

    fun hasRemote(): Boolean = active().any { it.remote }
}
