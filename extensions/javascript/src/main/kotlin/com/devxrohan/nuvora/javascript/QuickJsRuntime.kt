package com.devxrohan.nuvora.javascript

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONTokener

/** Host callback invoked by the QuickJS JNI bridge. */
class JavaScriptHost(private val handle: (String, ByteArray) -> ByteArray) {
    fun dispatch(channel: String, payload: ByteArray): ByteArray = handle(channel, payload)
}

/** Native QuickJS entry point. Each request runs inside its own resource-limited runtime. */
class QuickJsRuntime {
    suspend fun evaluate(program: String, timeoutMillis: Int = 10_000, host: JavaScriptHost? = null): Any? =
        withContext(Dispatchers.IO) {
        val result = nativeEvaluate(program.toByteArray(Charsets.UTF_8), timeoutMillis.coerceIn(1, 60_000), host)
            .toString(Charsets.UTF_8)
        check(result.isNotEmpty()) { "The extension runtime returned an empty reply" }
        if (result[0] == '!') throw IllegalStateException(result.drop(1))
        JSONTokener(result.drop(1)).nextValue()
    }

    private external fun nativeEvaluate(program: ByteArray, timeoutMillis: Int, host: JavaScriptHost?): ByteArray

    private companion object {
        init { System.loadLibrary("nuvora_quickjs") }
    }
}
