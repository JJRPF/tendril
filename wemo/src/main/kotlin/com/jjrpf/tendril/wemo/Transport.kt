package com.jjrpf.tendril.wemo

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class HttpResult(val code: Int, val body: String)

/** The HTTP the protocol needs. The app gives it one bound to the plug's network while setting up. */
interface HttpTransport {
    suspend fun get(url: String, timeoutMs: Long): HttpResult

    suspend fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Long): HttpResult
}

class OkHttpTransport(private val client: OkHttpClient = defaultClient()) : HttpTransport {
    override suspend fun get(url: String, timeoutMs: Long): HttpResult =
        execute(Request.Builder().url(url).get().build(), timeoutMs)

    override suspend fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Long): HttpResult {
        val builder = Request.Builder().url(url).post(body.toRequestBody(XML))
        headers.forEach { (k, v) -> builder.header(k, v) }
        return execute(builder.build(), timeoutMs)
    }

    private suspend fun execute(request: Request, timeoutMs: Long): HttpResult = withContext(Dispatchers.IO) {
        val call = client.newBuilder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs + 2_000, TimeUnit.MILLISECONDS)
            .build()
            .newCall(request)
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use { HttpResult(it.code, it.body?.string().orEmpty()) }
                    } catch (e: IOException) {
                        cont.resumeWithException(e)
                        return
                    }
                    cont.resume(result)
                }
            })
        }
    }

    companion object {
        private val XML = "text/xml".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            // Wemo firmware handles one connection at a time badly: don't keep any open.
            .connectionPool(okhttp3.ConnectionPool(0, 1, TimeUnit.SECONDS))
            .retryOnConnectionFailure(true)
            .build()
    }
}
