package com.openminis.app.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.LinkedList
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume

/**
 * Limits concurrent agent loop sessions to [maxConcurrent].
 * Excess sessions are suspended in a FIFO queue until a slot frees up.
 *
 * Sub agent (helper) child sessions never take a slot here: their loop skips
 * acquireSlot (`helperConfig != null`). They are capped per parent by
 * [com.openminis.app.agent.jobs.AgentJobRegistry.MAX_CONCURRENT_CHILD_JOBS_PER_PARENT]
 * and globally, together with the sessions counted here, by
 * [com.openminis.app.agent.jobs.AgentJobRegistry.MAX_TOTAL_AGENT_LOOPS].
 *
 * Reference counting: two turns of the SAME sessionId share one slot. Each
 * acquire bumps the count and each release drops it; the slot (and the
 * running-set entry) is only given up when the count reaches zero, so the
 * first turn to finish cannot free a slot the second turn still holds.
 * A waiter cancelled while queued removes only itself — never a same-session
 * sibling waiter, and never a running entry it did not take. A waiter that
 * was admitted and then cancelled before it could run hands its reference
 * back, so admission racing cancellation cannot leak a slot.
 */
object SessionConcurrencyManager {
    /** [T-new-limits] Agent loop sessions running at once, global (12). */
    const val MAX_CONCURRENT = 12

    /**
     * [T-loadtest-limits] The cap admission actually uses: [MAX_CONCURRENT],
     * unless a DEV_TOOLS build overrides it for a load test
     * ([debugSetMaxConcurrent], RPC `debug.limits.set`). In memory only, so
     * every process start is back on the default; release builds can never
     * change it.
     */
    @Volatile
    var maxConcurrent: Int = MAX_CONCURRENT
        private set

    /**
     * [T-loadtest-limits] DEV_TOOLS only: set the cap (null = default),
     * clamped to 1..32. Raising it admits queued turns at once. Returns the
     * cap in effect.
     */
    fun debugSetMaxConcurrent(n: Int?): Int {
        if (!com.openminis.app.BuildConfig.DEV_TOOLS) return maxConcurrent
        maxConcurrent = (n ?: MAX_CONCURRENT).coerceIn(1, 32)
        admitWaiters()
        println("[T-loadtest-limits] maxConcurrent=$maxConcurrent")
        return maxConcurrent
    }

    /** [T-STALL-DIAG] Heartbeat cadence while a turn is blocked on a slot. */
    private const val SLOT_WAIT_WARN_MS = 10_000L

    private val _runningSessions = MutableStateFlow<Set<String>>(emptySet())
    val runningSessions: StateFlow<Set<String>> = _runningSessions.asStateFlow()

    private val _suspendedSessions = MutableStateFlow<List<String>>(emptyList())
    val suspendedSessions: StateFlow<List<String>> = _suspendedSessions.asStateFlow()

    /** References held per running sessionId; guarded by `synchronized(this)`. */
    private val refCounts = HashMap<String, Int>()

    private class Waiter(val sessionId: String, val continuation: Continuation<Unit>) {
        /** True once a reference has been taken for this waiter. */
        var admitted: Boolean = false
    }

    private val waitQueue = LinkedList<Waiter>()

    /** Publish the running set from [refCounts]. Caller holds the lock. */
    private fun publishRunningLocked() {
        _runningSessions.value = refCounts.keys.toSet()
    }

    /** Take one reference for [sessionId] if admission allows. Caller holds the lock. */
    private fun tryAdmitLocked(sessionId: String): Boolean {
        val held = refCounts[sessionId] ?: 0
        if (held == 0 && refCounts.size >= maxConcurrent) return false
        refCounts[sessionId] = held + 1
        publishRunningLocked()
        return true
    }

    /**
     * Drop one reference for [sessionId]; true when the slot was actually
     * freed (count reached zero). Caller holds the lock.
     */
    private fun dropRefLocked(sessionId: String): Boolean {
        val held = refCounts[sessionId] ?: return false
        if (held <= 1) {
            refCounts.remove(sessionId)
            publishRunningLocked()
            return true
        }
        refCounts[sessionId] = held - 1
        return false
    }

    /** Admit queued waiters while slots are free (FIFO, one reference each). */
    private fun admitWaiters() {
        while (true) {
            val next = synchronized(this) {
                val head = waitQueue.peekFirst() ?: return
                if (!tryAdmitLocked(head.sessionId)) return
                waitQueue.pollFirst()
                head.admitted = true
                _suspendedSessions.value = _suspendedSessions.value - head.sessionId
                head
            }
            next.continuation.resume(Unit)
        }
    }

    suspend fun acquireSlot(sessionId: String) {
        // Check-and-take under the lock: two turns starting at once both saw
        // "a slot is free" and both took it, one over the cap.
        val fast = synchronized(this) { tryAdmitLocked(sessionId) }
        if (fast) {
            println(
                "[T-STALL-DIAG] slot ACQUIRED-fast sid=$sessionId " +
                    "running=${_runningSessions.value.size}/$maxConcurrent " +
                    "holders=${_runningSessions.value.joinToString(",")}",
            )
            return
        }

        val holdersAtWait = _runningSessions.value.toList()
        val waitStartMs = android.os.SystemClock.elapsedRealtime()
        println(
            "[T-STALL-DIAG] slot WAIT-BEGIN sid=$sessionId " +
                "running=${holdersAtWait.size}/$maxConcurrent " +
                "holders=${holdersAtWait.joinToString(",")} " +
                "queueDepth=${_suspendedSessions.value.size}",
        )
        val watchdog = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            var waited = 0L
            while (true) {
                kotlinx.coroutines.delay(SLOT_WAIT_WARN_MS)
                waited += SLOT_WAIT_WARN_MS
                println(
                    "[T-STALL-DIAG] slot STILL-WAITING sid=$sessionId waitedMs=$waited " +
                        "holders=${_runningSessions.value.joinToString(",")} " +
                        "queueDepth=${_suspendedSessions.value.size} " +
                        "— if these holders are not live turns, slots have LEAKED",
                )
            }
        }

        var waiter: Waiter? = null
        synchronized(this) { _suspendedSessions.value = _suspendedSessions.value + sessionId }
        try {
            suspendCancellableCoroutine<Unit> { cont ->
                val w = Waiter(sessionId, cont)
                waiter = w
                // Re-check under the lock that guards the queue: a release
                // landing between the fast-path check and this point found
                // no waiter to wake, and the turn then waited with a free
                // slot until some later release.
                val admitted = synchronized(this@SessionConcurrencyManager) {
                    if (tryAdmitLocked(sessionId)) {
                        w.admitted = true
                        _suspendedSessions.value = _suspendedSessions.value - sessionId
                        true
                    } else {
                        waitQueue.add(w)
                        false
                    }
                }
                if (admitted) cont.resume(Unit)
            }
        } catch (e: CancellationException) {
            // Cancelled while queued, or admitted but cancelled before this
            // coroutine ran again. Either way this acquire will never pair
            // with a releaseSlot from the caller, so clean up here: remove
            // only THIS waiter from the queue, and hand back the reference
            // if admission had already taken one.
            val freed = synchronized(this) {
                waiter?.let { waitQueue.remove(it) }
                _suspendedSessions.value = _suspendedSessions.value - sessionId
                if (waiter?.admitted == true) dropRefLocked(sessionId) else false
            }
            if (freed) admitWaiters()
            throw e
        } finally {
            watchdog.cancel()
            println(
                "[T-STALL-DIAG] slot WAIT-END sid=$sessionId " +
                    "waitedMs=${android.os.SystemClock.elapsedRealtime() - waitStartMs}",
            )
        }
    }

    /**
     * [T-STALL-DIAG] Snapshot for the send path to log BEFORE it tries to
     * acquire — so a turn that never reaches "slot acquired" still leaves a
     * record of what the manager looked like at that moment.
     */
    fun diagSnapshot(): String =
        "running=${_runningSessions.value.size}/$maxConcurrent " +
            "holders=${_runningSessions.value.joinToString(",")} " +
            "suspended=${_suspendedSessions.value.joinToString(",")}"

    fun releaseSlot(sessionId: String) {
        val freed = synchronized(this) { dropRefLocked(sessionId) }
        println(
            "[T-STALL-DIAG] slot RELEASED sid=$sessionId freed=$freed " +
                "running=${_runningSessions.value.size}/$maxConcurrent " +
                "holders=${_runningSessions.value.joinToString(",")}",
        )
        // Only a release that actually freed the slot (last reference) may
        // admit a waiter; a same-session sibling still holding its
        // reference keeps the slot.
        if (freed) admitWaiters()
    }

    fun isSuspended(sessionId: String): Boolean = sessionId in _suspendedSessions.value
}
