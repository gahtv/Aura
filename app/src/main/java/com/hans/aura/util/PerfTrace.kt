package com.hans.aura.util

import androidx.tracing.Trace
import java.util.concurrent.atomic.AtomicInteger

/** Async trace sections read by the :baselineprofile Macrobenchmarks. No-ops unless tracing. */
object PerfTrace {
    const val PLAY_START = "Aura.playStart"

    fun screenLoad(kind: String) = "Aura.screenLoad:$kind"

    private val cookies = AtomicInteger()

    /** A section that ends at most once. */
    class Section internal constructor(private val name: String, private val cookie: Int) {
        private val open = java.util.concurrent.atomic.AtomicBoolean(true)

        fun end() {
            if (open.compareAndSet(true, false)) Trace.endAsyncSection(name, cookie)
        }
    }

    fun begin(name: String): Section {
        val cookie = cookies.incrementAndGet()
        Trace.beginAsyncSection(name, cookie)
        return Section(name, cookie)
    }

    // Main-thread only; navigation actions and screen content both run there.
    private var pendingScreenLoad: Section? = null

    /** From the navigation action that opens a detail screen. */
    fun beginScreenLoad(kind: String) {
        pendingScreenLoad?.end()
        pendingScreenLoad = begin(screenLoad(kind))
    }

    /** On the first frame after that screen has content (or an error). */
    fun endScreenLoad() {
        pendingScreenLoad?.end()
        pendingScreenLoad = null
    }
}
