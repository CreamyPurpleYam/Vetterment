/**
 * Edge Function: capture-paypal-order  (verify_jwt = true)
 *
 * Captures the booking fee after the buyer approved it, verifies the result
 * with PayPal, and only then confirms the appointment.
 *
 * Request:  { "order_id": "<PayPal order id>" }
 * Response: { "status": "PAID", "appointment_id" }
 * Errors:   { "error", "code", "appointment_id"? } with code NOT_FOUND |
 *           NOT_APPROVED | SLOT_EXPIRED | APPOINTMENT_CANCELLED | ALREADY_PAID |
 *           PAYMENT_FAILED | NEEDS_REVIEW | SERVER_ERROR
 *
 * Verification before the booking is confirmed:
 *   order + capture status COMPLETED, amount and currency equal the configured
 *   booking fee, custom_id equals the appointment id.
 * If PayPal captured the money but the database update fails, the payment row
 * is marked NEEDS_REVIEW so staff can sort it out at the clinic.
 */

import { handleCors, jsonResponse } from "../_shared/cors.ts";
import { createServiceClient, getUserIdFromReq } from "../_shared/auth.ts";
import {
  capturePayPalOrder,
  firstCapture,
  getPayPalOrder,
  isBookingFeeAmount,
  PayPalApiError,
  type PayPalOrder,
} from "../_shared/paypal.ts";

const EXPIRED_NOTE = "Payment not completed";

function fail(status: number, code: string, error: string, appointmentId?: string) {
  return jsonResponse(status, { error, code, appointment_id: appointmentId ?? null });
}

Deno.serve(async (req: Request) => {
  const corsResp = handleCors(req);
  if (corsResp) return corsResp;
  if (req.method !== "POST") return fail(405, "METHOD_NOT_ALLOWED", "Method not allowed");

  let userId: string;
  try {
    ({ userId } = await getUserIdFromReq(req));
  } catch {
    return fail(401, "UNAUTHORIZED", "Sign in again to finish the payment.");
  }

  let orderId: string | undefined;
  try {
    orderId = (await req.json())?.order_id;
  } catch {
    // handled below
  }
  if (!orderId || typeof orderId !== "string") {
    return fail(400, "BAD_REQUEST", "Missing order_id");
  }

  const svc = createServiceClient();

  async function markPayment(fields: Record<string, unknown>) {
    const { error } = await svc.from("appointment_payments").update(fields).eq("paypal_order_id", orderId);
    if (error) console.error("Failed to update appointment_payments:", error);
  }

  try {
    // 1. Our record of the order, owned by the caller.
    const { data: payment, error: paymentError } = await svc
      .from("appointment_payments")
      .select("appointment_id, owner_id, status")
      .eq("paypal_order_id", orderId)
      .maybeSingle();
    if (paymentError) throw paymentError;
    if (!payment || payment.owner_id !== userId) {
      return fail(404, "NOT_FOUND", "Payment not found.");
    }
    const appointmentId: string = payment.appointment_id;

    const loadAppointment = async () => {
      const { data, error } = await svc
        .from("appointments")
        .select("id, status, payment_status, notes")
        .eq("id", appointmentId)
        .single();
      if (error) throw error;
      return data;
    };

    let appt = await loadAppointment();

    // Already done (retry or second tap).
    if (payment.status === "CAPTURED" && appt.payment_status === "PAID") {
      return jsonResponse(200, { status: "PAID", appointment_id: appointmentId });
    }
    if (payment.status === "NEEDS_REVIEW") {
      return fail(409, "NEEDS_REVIEW", "Your payment is being reviewed by the clinic.", appointmentId);
    }
    if (appt.payment_status === "PAID") {
      // Paid through another order; don't take money twice.
      return fail(409, "ALREADY_PAID", "This booking is already paid.", appointmentId);
    }
    if (appt.payment_status !== "UNPAID") {
      return fail(409, "NOT_REQUIRED", "This booking does not need an online payment.", appointmentId);
    }

    // 2. Buyer must have approved the order, and it must be for this booking.
    let order: PayPalOrder = await getPayPalOrder(orderId);
    const unit = order.purchase_units?.[0];
    if (unit?.custom_id !== appointmentId || !isBookingFeeAmount(unit?.amount)) {
      await markPayment({ status: "FAILED", failure_reason: "Order does not match this booking" });
      return fail(409, "PAYMENT_FAILED", "This payment doesn't match the booking.", appointmentId);
    }
    if (order.status !== "APPROVED" && order.status !== "COMPLETED") {
      return fail(409, "NOT_APPROVED", "The payment wasn't approved in PayPal.", appointmentId);
    }

    // 3. Hold expired while the buyer was in PayPal: revive the booking if the
    //    day still has room (the daily-limit trigger re-checks). If the owner
    //    cancelled it themselves, don't charge.
    if (appt.status === "CANCELLED") {
      if (appt.notes !== EXPIRED_NOTE) {
        await markPayment({ status: "FAILED", failure_reason: "Appointment was cancelled" });
        return fail(409, "APPOINTMENT_CANCELLED", "This booking was cancelled.", appointmentId);
      }
      if (order.status !== "COMPLETED") {
        const { error: reviveError } = await svc
          .from("appointments")
          .update({
            status: "PENDING",
            notes: null,
            payment_hold_expires_at: new Date(Date.now() + 10 * 60_000).toISOString(),
          })
          .eq("id", appointmentId)
          .eq("status", "CANCELLED");
        if (reviveError) {
          if ((reviveError.message ?? "").includes("DAILY_LIMIT_REACHED")) {
            await markPayment({ status: "FAILED", failure_reason: "SLOT_EXPIRED" });
            return fail(409, "SLOT_EXPIRED",
              "Your payment window ended and the day is now full. You were not charged.", appointmentId);
          }
          throw reviveError;
        }
        appt = await loadAppointment();
      }
    } else if (appt.status !== "PENDING") {
      await markPayment({ status: "FAILED", failure_reason: `Appointment status ${appt.status}` });
      return fail(409, "PAYMENT_FAILED", "This booking can't be paid now.", appointmentId);
    }

    // 4. Capture (idempotent per order). Already captured -> read the order.
    if (order.status !== "COMPLETED") {
      try {
        order = await capturePayPalOrder(orderId, `capture-${orderId}`);
      } catch (e) {
        if (e instanceof PayPalApiError && e.issue === "ORDER_ALREADY_CAPTURED") {
          order = await getPayPalOrder(orderId);
        } else {
          const reason = e instanceof PayPalApiError ? (e.issue ?? `HTTP ${e.httpStatus}`) : "Capture error";
          console.error("PayPal capture failed:", e);
          await markPayment({ status: "FAILED", failure_reason: reason });
          return fail(402, "PAYMENT_FAILED", "PayPal couldn't complete the payment. Try again.", appointmentId);
        }
      }
    }

    // 5. Verify the captured money before confirming anything.
    const capture = firstCapture(order);
    const captured = order.status === "COMPLETED" && capture?.status === "COMPLETED";
    const matches = captured &&
      isBookingFeeAmount(capture?.amount) &&
      (capture?.custom_id ?? order.purchase_units?.[0]?.custom_id) === appointmentId;

    if (!captured) {
      await markPayment({ status: "FAILED", failure_reason: `Capture status ${capture?.status ?? order.status}` });
      return fail(402, "PAYMENT_FAILED", "PayPal didn't complete the payment.", appointmentId);
    }
    if (!matches) {
      await markPayment({
        status: "NEEDS_REVIEW",
        paypal_capture_id: capture?.id ?? null,
        failure_reason: "Captured amount or booking does not match",
      });
      return fail(409, "NEEDS_REVIEW", "Your payment needs a check by the clinic.", appointmentId);
    }

    // 6. Persist: payment CAPTURED, booking PAID + CONFIRMED.
    const now = new Date().toISOString();
    const { error: payUpdateError } = await svc
      .from("appointment_payments")
      .update({
        status: "CAPTURED",
        paypal_capture_id: capture!.id,
        payer_email: order.payer?.email_address ?? null,
        captured_at: now,
        failure_reason: null,
      })
      .eq("paypal_order_id", orderId);

    const { data: confirmed, error: apptUpdateError } = payUpdateError ? { data: null, error: payUpdateError } : await svc
      .from("appointments")
      .update({ payment_status: "PAID", status: "CONFIRMED", payment_hold_expires_at: null })
      .eq("id", appointmentId)
      .select("id");

    if (payUpdateError || apptUpdateError || !confirmed?.length) {
      console.error("Captured but DB update failed:", payUpdateError ?? apptUpdateError);
      await markPayment({
        status: "NEEDS_REVIEW",
        paypal_capture_id: capture!.id,
        captured_at: now,
        failure_reason: "Captured at PayPal but booking update failed",
      });
      return fail(500, "NEEDS_REVIEW",
        "PayPal took the payment but we couldn't confirm the booking. The clinic will check it.", appointmentId);
    }

    return jsonResponse(200, { status: "PAID", appointment_id: appointmentId });
  } catch (e) {
    console.error("capture-paypal-order failed:", e);
    return fail(500, "SERVER_ERROR", "Couldn't finish the payment. Try again.");
  }
});
