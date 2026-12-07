package com.jcm.vetterment.supabase

import android.util.Log
import io.github.jan.supabase.exceptions.RestException
import io.github.jan.supabase.functions.functions
import io.github.jan.supabase.postgrest.from
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

private const val TAG = "PaymentRepository"
private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

/** Booking fee charged through PayPal (the server config is the source of truth). */
const val BOOKING_FEE_LABEL = "₱1.00"

@Serializable
private data class CreateOrderRequest(val appointment_id: String)

@Serializable
data class CreateOrderResponse(
    val order_id: String,
    val approve_url: String? = null,
    val amount: String,
    val currency: String,
    val hold_expires_at: String? = null,
    /** True when the buyer already approved this order; capture it instead of opening PayPal. */
    val needs_capture: Boolean = false
)

@Serializable
private data class CaptureOrderRequest(val order_id: String)

@Serializable
data class CaptureOrderResponse(
    val status: String,
    val appointment_id: String? = null
)

/** One PayPal order for an appointment (appointment_payments row, read-only to the app). */
@Serializable
data class AppointmentPayment(
    val id: String,
    val appointment_id: String,
    val paypal_order_id: String,
    val paypal_capture_id: String? = null,
    val amount: Double,
    val currency: String = "PHP",
    val status: String,
    val environment: String = "sandbox",
    val failure_reason: String? = null,
    val created_at: String? = null,
    val captured_at: String? = null
)

/**
 * Error from a payment Edge Function. [code] is the server's error code
 * (e.g. HOLD_EXPIRED, SLOT_EXPIRED, NOT_APPROVED, PAYMENT_FAILED, NEEDS_REVIEW).
 */
class PaymentException(val code: String, message: String) : Exception(message)

/**
 * PayPal booking-fee payments through the Supabase Edge Functions.
 * The app never sees PayPal secrets and never marks anything paid itself:
 * capture-paypal-order verifies the payment with PayPal and confirms the booking.
 */
class PaymentRepository private constructor() {

    companion object {
        @Volatile private var INSTANCE: PaymentRepository? = null

        fun getInstance(): PaymentRepository {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: PaymentRepository().also { INSTANCE = it }
            }
        }
    }

    /** Creates (or reuses) the PayPal order for an unpaid booking still on hold. */
    suspend fun createOrder(appointmentId: String): Result<CreateOrderResponse> =
        invokeFunction("create-paypal-order", json.encodeToString(CreateOrderRequest(appointmentId)))

    /** Captures an approved order; on success the booking is PAID and CONFIRMED. */
    suspend fun captureOrder(orderId: String): Result<CaptureOrderResponse> =
        invokeFunction("capture-paypal-order", json.encodeToString(CaptureOrderRequest(orderId)))

    /** Latest PayPal payment row for an appointment, or null. RLS limits owners to their own. */
    suspend fun getLatestPayment(appointmentId: String): AppointmentPayment? = try {
        SupabaseClient.client
            .from("appointment_payments")
            .select {
                filter { eq("appointment_id", appointmentId) }
                order("created_at", io.github.jan.supabase.postgrest.query.Order.DESCENDING)
                limit(1)
            }
            .decodeList<AppointmentPayment>()
            .firstOrNull()
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        Log.e(TAG, "Load payment failed", e)
        null
    }

    /** The payment row for a PayPal order id, or null. */
    suspend fun getPaymentByOrderId(orderId: String): AppointmentPayment? = try {
        SupabaseClient.client
            .from("appointment_payments")
            .select { filter { eq("paypal_order_id", orderId) } }
            .decodeList<AppointmentPayment>()
            .firstOrNull()
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        Log.e(TAG, "Load payment by order failed", e)
        null
    }

    private suspend inline fun <reified T> invokeFunction(name: String, body: String): Result<T> =
        withContext(Dispatchers.IO) {
            try {
                val response = SupabaseClient.client.functions.invoke(name) {
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
                Result.success(json.decodeFromString<T>(response.bodyAsText()))
            } catch (e: RestException) {
                Log.e(TAG, "$name failed: ${e.statusCode}")
                Result.failure(parseError(e.error, e.statusCode))
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e(TAG, "$name exception", e)
                Result.failure(PaymentException("NETWORK", "Couldn’t reach the server. Check your connection and try again."))
            }
        }

    /** Reads { error, code } from the function's JSON error body. */
    private fun parseError(body: String, statusCode: Int): PaymentException {
        val obj = runCatching { json.decodeFromString<JsonObject>(body) }.getOrNull()
        val code = obj?.get("code")?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
        val message = obj?.get("error")?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
        return PaymentException(
            code = code ?: if (statusCode == 401) "UNAUTHORIZED" else "SERVER_ERROR",
            message = message ?: "Something went wrong with the payment. Try again."
        )
    }
}
