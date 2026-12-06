package com.jcm.vetterment.features.pet_owner

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.jcm.vetterment.navigation.PetOwnerRoutes
import com.jcm.vetterment.supabase.GetAppointmentData
import com.jcm.vetterment.supabase.PaymentRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Screen shown when returning from PayPal approval/cancel.
 * Displays the outcome of a PayPal capture.
 */
@Composable
fun PaymentProcessingScreen(
    orderId: String,
    isCancel: Boolean,
    navController: NavController
) {
    var isProcessing by remember { mutableStateOf(!isCancel) }
    BackHandler(enabled = isProcessing) {}
    var message by remember { mutableStateOf("") }
    var paymentCaptured by remember { mutableStateOf(false) }
    val paymentRepo = remember { PaymentRepository.getInstance() }
    val coroutineScope = rememberCoroutineScope()

    // Verify the payment capture with the server.
    fun capturePayment() {
        coroutineScope.launch(Dispatchers.IO) {
            try {
                val captureResult = paymentRepo.captureOrder(orderId)
                if (captureResult.isSuccess) {
                    val capture = captureResult.getOrNull()
                    if (capture?.captured == true) {
                        message = "Payment confirmed. Check your appointments to see whether the booking was saved."
                        paymentCaptured = true
                    } else {
                        message = "Couldn’t confirm your payment. Check your payment activity before trying again."
                    }
                } else {
                    captureResult.exceptionOrNull()?.printStackTrace()
                    message = "Couldn’t confirm your payment. Check your payment activity before trying again."
                }
            } catch (e: Exception) {
                e.printStackTrace()
                message = "Couldn’t confirm your payment. Check your payment activity before trying again."
            } finally {
                isProcessing = false
            }
        }
    }

    // If cancel, show immediately; if processing, capture order
    LaunchedEffect(Unit) {
        if (isCancel) {
            isProcessing = false
            message = "Checkout was cancelled."
        } else if (orderId.isNotBlank()) {
            capturePayment()
        } else {
            isProcessing = false
            message = "Couldn’t confirm your payment. Check your payment activity before trying again."
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (isProcessing) {
            CircularProgressIndicator(modifier = Modifier.size(48.dp), strokeWidth = 4.dp)
            Text("Processing payment...", style = MaterialTheme.typography.bodyLarge)
            Text("Please wait while we verify your payment.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            if (paymentCaptured) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = "Success",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(64.dp)
                )
                Text("Payment Verified", style = MaterialTheme.typography.headlineSmall)
                Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                Button(onClick = { navController.popBackStack(PetOwnerRoutes.Appointments, inclusive = false) }) {
                    Text("View Appointments")
                }
            } else if (isCancel || message.contains("cancelled", ignoreCase = true)) {
                Icon(
                    imageVector = Icons.Filled.HourglassTop,
                    contentDescription = "Cancelled",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(64.dp)
                )
                Text("Payment Cancelled", style = MaterialTheme.typography.headlineSmall)
                Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                Button(onClick = { navController.popBackStack(PetOwnerRoutes.BookAppointment, inclusive = false) }) {
                    Text("Try Again")
                }
                OutlinedButton(onClick = { navController.popBackStack(PetOwnerRoutes.Appointments, inclusive = false) }) {
                    Text("View Appointments")
                }
            } else {
                Icon(
                    imageVector = Icons.Filled.Error,
                    contentDescription = "Error",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(64.dp)
                )
                Text("Payment not confirmed", style = MaterialTheme.typography.headlineSmall)
                Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                Button(onClick = { navController.popBackStack(PetOwnerRoutes.BookAppointment, inclusive = false) }) {
                    Text("Try Again")
                }
                OutlinedButton(onClick = { navController.popBackStack(PetOwnerRoutes.Appointments, inclusive = false) }) {
                    Text("View Appointments")
                }
            }
        }
    }
}

/**
 * Helper to build the payment return URL for PayPal
 * baseUrl should be the deep link scheme + host, e.g., "vetterment://payment-return"
 * The function appends the orderId as a query parameter.
 */
fun buildPaymentReturnUrl(baseUrl: String, orderId: String, isCancel: Boolean = false): String {
    val path = if (isCancel) "payment-cancel" else "payment-return"
    return "$baseUrl$path?orderId=$orderId"
}
