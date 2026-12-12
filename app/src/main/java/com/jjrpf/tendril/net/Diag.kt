package com.jjrpf.tendril.net

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What setup and discovery did, step by step, for the diagnostics view (and logcat, tag
 * "Tendril"). Kept in memory only; it holds network names but never passwords.
 */
object Diag {
    private const val MAX = 300
    private val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    fun log(message: String) {
        Log.i("Tendril", message)
        val line = "${time.format(Date())} $message"
        _lines.update { (it + line).takeLast(MAX) }
    }

    fun error(message: String, e: Throwable) = log("$message: ${describe(e)}")

    fun describe(e: Throwable): String {
        val parts = generateSequence(e) { it.cause }.take(4).map { "${it.javaClass.simpleName}: ${it.message}" }
        return parts.joinToString(" <- ")
    }

    fun clear() = _lines.update { emptyList() }
}
