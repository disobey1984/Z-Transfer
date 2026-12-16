package app.ztransfer.ptp

import java.io.IOException

/**
 * Keeps a transfer going when the Wi-Fi link to the camera breaks: waits a little longer each
 * time, reconnects and runs the step again (downloads then resume where they stopped).
 * Pure Kotlin so it can be tested against the fake camera on the JVM.
 */
object Reconnect {
    /** Pauses before the reconnect attempts (2.5 minutes in total). */
    val DEFAULT_DELAYS_MS = longArrayOf(2000, 3000, 5000, 8000, 12000, 15000, 20000, 25000, 30000, 30000)

    /** Give up when the camera has not come back within this time after a drop. */
    const val DEFAULT_BUDGET_MS = 240_000L

    class Policy(
        val delaysMs: LongArray = DEFAULT_DELAYS_MS,
        val budgetMs: Long = DEFAULT_BUDGET_MS,
    )

    /** Thrown when the link stayed down although every reconnect attempt was used. */
    class GaveUpException(val attempts: Int, cause: IOException) :
        IOException("Connection to the camera lost; $attempts reconnect attempts failed", cause)

    interface Hooks {
        /** True when the failure was caused by a broken link (not e.g. by a camera error code). */
        fun isLinkDown(): Boolean

        /** One reconnect attempt. Returns true when the link is back; IOException = attempt failed. */
        fun reconnect(attempt: Int, total: Int): Boolean

        fun cancelled(): Boolean

        /** Grows while the step makes progress (bytes written); a new drop after progress gets a fresh budget. */
        fun progressMark(): Long = 0L

        fun sleep(ms: Long) = Thread.sleep(ms)

        fun now(): Long = System.currentTimeMillis()
    }

    fun <T> run(hooks: Hooks, policy: Policy = Policy(), block: () -> T): T {
        var attempt = 0
        var since = -1L
        var mark = hooks.progressMark()
        while (true) {
            try {
                return block()
            } catch (e: CancelledException) {
                throw e
            } catch (e: IOException) {
                if (hooks.cancelled()) throw CancelledException()
                if (!hooks.isLinkDown()) throw e
                val m = hooks.progressMark()
                if (m > mark) {
                    // The step got further since the last drop: this is a new interruption.
                    attempt = 0
                    since = -1L
                    mark = m
                }
                if (since < 0) since = hooks.now()
                var last: IOException = e
                var ok = false
                while (!ok) {
                    if (attempt >= policy.delaysMs.size || hooks.now() - since > policy.budgetMs) {
                        throw GaveUpException(attempt, last)
                    }
                    sleepChecked(hooks, policy.delaysMs[attempt])
                    attempt++
                    ok = try {
                        hooks.reconnect(attempt, policy.delaysMs.size)
                    } catch (c: CancelledException) {
                        throw c
                    } catch (x: IOException) {
                        last = x
                        false
                    }
                }
            }
        }
    }

    private fun sleepChecked(h: Hooks, ms: Long) {
        var left = ms
        while (left > 0) {
            if (h.cancelled()) throw CancelledException()
            val step = if (left > 200) 200 else left
            try {
                h.sleep(step)
            } catch (ie: InterruptedException) {
                throw CancelledException()
            }
            left -= step
        }
        if (h.cancelled()) throw CancelledException()
    }
}
