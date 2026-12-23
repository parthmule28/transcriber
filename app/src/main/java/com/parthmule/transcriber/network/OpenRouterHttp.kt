package com.parthmule.transcriber.network

import android.util.Log
import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Sends requests and turns failures into [OpenRouterException]s that never carry response text. */
internal class OpenRouterHttp(private val httpClient: OkHttpClient) {
    private val json = Json { ignoreUnknownKeys = true }

    /** Returns the body and the generation ID of a successful response. */
    suspend fun execute(request: Request): Pair<String, String?> =
        suspendCancellableCoroutine { continuation ->
            val call = httpClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }

            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isCancelled) return
                    runCatching { Log.w(TAG, "http io failure io=${e.javaClass.simpleName}") }
                    val mapped = if (e is SocketTimeoutException) {
                        OpenRouterException.Timeout(statusCode = null)
                    } else {
                        OpenRouterException.NetworkFailure()
                    }
                    continuation.resumeWithException(mapped)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { res ->
                        val bodyText = try {
                            res.body?.string().orEmpty()
                        } catch (_: IOException) {
                            continuation.resumeWithException(OpenRouterException.NetworkFailure())
                            return
                        }

                        if (!res.isSuccessful) {
                            val retryAfter = res.header("Retry-After")?.trim()?.toDoubleOrNull()
                                ?.takeIf { it.isFinite() && it >= 0.0 }
                            continuation.resumeWithException(
                                mapHttpError(res.code, bodyText, retryAfter),
                            )
                            return
                        }

                        continuation.resume(bodyText to res.header("X-Generation-Id"))
                    }
                }
            })
        }

    private fun mapHttpError(
        statusCode: Int,
        bodyText: String,
        retryAfter: Double?,
    ): OpenRouterException {
        val isInFlightBudget = statusCode == 402 && isInFlightBudgetError(bodyText, retryAfter)
        if (isInFlightBudget) {
            return OpenRouterException.InFlightBudget(retryAfterSeconds = retryAfter)
        }

        return when (statusCode) {
            400 -> OpenRouterException.InvalidRequest(statusCode)
            401 -> OpenRouterException.InvalidKey()
            402 -> OpenRouterException.InsufficientCredits()
            403 -> OpenRouterException.Forbidden()
            408 -> OpenRouterException.Timeout(statusCode)
            429 -> OpenRouterException.RateLimited(retryAfterSeconds = retryAfter)
            in 500..599 -> OpenRouterException.ProviderFailure(statusCode)
            else -> OpenRouterException.ProviderFailure(statusCode)
        }
    }

    private fun isInFlightBudgetError(bodyText: String, retryAfter: Double?): Boolean {
        if (retryAfter != null) return true
        val errorObj = try {
            val root = json.parseToJsonElement(bodyText) as? JsonObject
            root?.get("error") as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return false

        val metadata = errorObj["metadata"] as? JsonObject
        val limitSource = metadata?.stringOrNull("limit_source")
        if (limitSource in IN_FLIGHT_LIMIT_SOURCES) return true

        val loweredMessage = errorObj.stringOrNull("message")?.lowercase().orEmpty()
        return "in-flight" in loweredMessage || "in_flight" in loweredMessage
    }

    fun parseObject(bodyText: String): JsonObject {
        return try {
            json.parseToJsonElement(bodyText).jsonObject
        } catch (_: Exception) {
            throw OpenRouterException.ProviderFailure(200)
        }
    }

    private companion object {
        const val TAG = "OpenRouterClient"

        val IN_FLIGHT_LIMIT_SOURCES = setOf(
            "openrouter_in_flight_budget",
            "in_flight_budget_exhausted",
        )
    }
}

internal fun JsonObject.stringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

internal fun JsonObject.doubleOrNull(key: String): Double? =
    (this[key] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }

internal fun JsonObject.booleanOrNull(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.booleanOrNull
