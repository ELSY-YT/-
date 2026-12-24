package com.jarvis.app

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A tiny on-device event log for debugging on the real phone: what was heard, how it was routed (rule / model),
 * what each step did, and errors. A ring of the last 200 lines in memory, written to a file off the main thread
 * after each task. Viewable and shareable from Settings → «Журнал». Plain Kotlin: tested on the JVM.
 */
object Trace {
    private const val MAX = 200
    private val buf = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
    @Volatile private var file: File? = null
    @Volatile private var dirty = false

    @Synchronized fun add(kind: String, text: String) {
        buf.addLast(fmt.format(Date()) + " " + kind + " " + text.replace(Regex("\\s+"), " ").take(300))
        while (buf.size > MAX) buf.removeFirst()
        dirty = true
    }

    @Synchronized fun lines(): List<String> = buf.toList()
    @Synchronized fun text(): String = buf.joinToString("\n")
    @Synchronized fun clear() { buf.clear(); dirty = true }

    /** Reads the saved log once at start. */
    @Synchronized fun load(f: File) {
        file = f; buf.clear()
        runCatching { if (f.exists()) f.readLines().filter { it.isNotBlank() }.takeLast(MAX).forEach { buf.addLast(it) } }
    }

    /** Writes the log if it changed; call it off the main thread. */
    fun flush() {
        val f = file ?: return
        val t = synchronized(this) { if (!dirty) return; dirty = false; text() }
        runCatching { f.writeText(t) }
    }
}
