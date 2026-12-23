package com.jarvis.app

/** On-device llama.cpp. One model, one generation at a time. */
object LlamaBridge {
    private var inited = false
    private var loadedPath: String? = null
    private var loadedCtx = 0
    private var loadedThreads = 0

    private external fun nativeInit(libDir: String)
    private external fun nativeLoad(path: String, nCtx: Int, nThreads: Int): ByteArray
    private external fun nativeLoaded(): Boolean
    private external fun nativeGenerate(prompt: ByteArray, maxTokens: Int, temp: Float, grammar: String): ByteArray
    private external fun nativeGenerateStream(prompt: ByteArray, maxTokens: Int, temp: Float, grammar: String, sink: Sink): ByteArray
    private external fun nativeStop()
    private external fun nativeUnload()

    @Synchronized
    fun init(nativeLibDir: String) {
        if (inited) return
        System.loadLibrary("jarvis")
        nativeInit(nativeLibDir)
        inited = true
    }

    /** Loads the model if it is not loaded yet or the settings changed. Returns null or an error text. */
    @Synchronized
    fun ensure(path: String, nCtx: Int, nThreads: Int): String? {
        if (nativeLoaded() && loadedPath == path && loadedCtx == nCtx && loadedThreads == nThreads) return null
        val err = String(nativeLoad(path, nCtx, nThreads), Charsets.UTF_8)
        if (err.isNotEmpty()) { loadedPath = null; return err }
        loadedPath = path; loadedCtx = nCtx; loadedThreads = nThreads
        return null
    }

    class Result(val ok: Boolean, val text: String)

    @Synchronized
    fun generate(prompt: String, maxTokens: Int, temp: Float, grammar: String = ""): Result {
        val b = nativeGenerate(prompt.toByteArray(Charsets.UTF_8), maxTokens, temp, grammar)
        if (b.isEmpty()) return Result(false, "Модель не ответила. Повторите.")
        val text = String(b, 1, b.size - 1, Charsets.UTF_8)
        return Result(b[0].toInt() == 1, text)
    }

    /** Called from native code on the generating thread with each new piece (raw UTF-8, may cut a letter in half). */
    fun interface Sink { fun piece(b: ByteArray): Boolean }

    /** Like generate, but onText gets the whole text so far after every token; returning false stops early. */
    @Synchronized
    fun generateStream(prompt: String, maxTokens: Int, temp: Float, onText: (String) -> Boolean): Result {
        val acc = java.io.ByteArrayOutputStream()
        val b = nativeGenerateStream(prompt.toByteArray(Charsets.UTF_8), maxTokens, temp, "", Sink { piece ->
            acc.write(piece)
            val bytes = acc.toByteArray()
            onText(String(bytes, 0, utf8Whole(bytes), Charsets.UTF_8))
        })
        if (b.isEmpty()) return Result(false, "Модель не ответила. Повторите.")
        return Result(b[0].toInt() == 1, String(b, 1, b.size - 1, Charsets.UTF_8))
    }

    /** Length of the bytes that form whole UTF-8 letters (a Russian letter is 2 bytes and a token may end in the middle). */
    fun utf8Whole(b: ByteArray): Int {
        var i = b.size - 1
        var k = 0
        while (i >= 0 && k < 4 && (b[i].toInt() and 0xC0) == 0x80) { i--; k++ }
        if (i < 0) return b.size
        val lead = b[i].toInt() and 0xFF
        val need = when { lead < 0x80 -> 1; lead shr 5 == 0x6 -> 2; lead shr 4 == 0xE -> 3; lead shr 3 == 0x1E -> 4; else -> 1 }
        return if (b.size - i >= need) b.size else i
    }

    fun stop() { if (inited) nativeStop() }

    @Synchronized
    fun unload() { if (inited) { nativeUnload(); loadedPath = null } }

    val isLoaded: Boolean get() = inited && loadedPath != null
}
