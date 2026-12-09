/**
 * Edge Function: refund-paypal-payment  (verify_jwt = true)
 *
 * Staff (head vet, vet, clinical staff) send back the PayPal booking payment
 * of a cancelled missed-visit booking. The database marks those bookings
 * payment_status = REFUND_REQUESTED (see 20261208100000_appointment_expiry_reschedule.sql);
 * this function is the only thing that moves them to REFUNDED.
 *
 * Request:  { "appointment_id": "<uuid>" }
 * Response: { "status": "REFUNDED", "appointment_id", "amount", "currency", "refund_id" }
 *        or { "status": "PENDING", ... } when PayPal is still processing (tap again later).
 * Errors:   { "error", "code" } with code UNAUTHORIZED | FORBIDDEN | BAD_REQUEST |
 *           NOT_FOUND | NOT_REFUNDABLE | NO_CAPTURE | REFUND_FAILED | SERVER_ERROR
 *
 * Safety:
 *   - Full refund of the captured amount only; the app never sends an amount.
 *   - PayPal-Request-Id = "refund-<appointment id>-<attempt>", so a retry or a
 *     second staff tap returns the same refund instead of paying twice. The
 *     attempt number only moves on after PayPal definitely rejected a refund.
 *   - On failure nothing changes on the booking: it stays REFUND_REQUESTED.
 */

import { handleCors, jsonResponse } from "../_shared/cors.ts";
import { createServiceClient, getUserIdFromReq } from "../_shared/auth.ts";
import { getPayPalRefund, PAYPAL_ENV, PayPalApiError, type PayPalRefund, refundCapture } from "../_shared/paypal.ts";

/** Same roles as Roles.isStaff in the app (plus legacy values). */
const STAFF_ROLES = ["head_vet", "vet", "clinical_staff", "branch_manager", "nurse", "assistant_vet"];

function fail(status: number, code: string, error: string) {
  return jsonResponse(status, { error, code });
}

Deno.serve(async (req: Request) => {
  const corsResp = handleCors(req);
  if (corsResp) return corsResp;
  if (req.method !== "POST") return fail(405, "METHOD_NOT_ALLOWED", "Method not allowed");

  let userId: string;
  try {
    ({ userId } = await getUserIdFromReq(req));
  } catch {
    return fail(401, "UNAUTHORIZED", "Sign in again to send the refund.");
  }

  let appointmentId: string | undefined;
  try {
    appointmentId = (await req.json())?.appointment_id;
  } catch {
    // handled below
  }
  if (!appointmentId || typeof appointmentId !== "string") {
    return fail(400, "BAD_REQUEST", "Missing appointment_id");
  }

  const svc = createServiceClient();

  try {
    // 1. Caller must be clinic staff (role from profiles, like the app).
    const { data: profile, error: profileError } = await svc
      .from("profiles")
      .select("role")
      .eq("id", userId)
      .maybeSingle();
    if (profileError) throw profileError;
    if (!profile || !STAFF_ROLES.includes(profile.role)) {
      return fail(403, "FORBIDDEN", "Only clinic staff can send refunds.");
    }

    // 2. Booking must be waiting for a refund.
    const { data: appt, error: apptError } = await svc
      .from("appointments")
      .select("id, status, payment_status")
      .eq("id", appointmentId)
      .maybeSingle();
    if (apptError) throw apptError;
    if (!appt) return fail(404, "NOT_FOUND", "Booking not found.");
    if (appt.payment_status === "REFUNDED") {
      return fail(409, "NOT_REFUNDABLE", "This payment was already refunded.");
    }
    if (appt.payment_status !== "REFUND_REQUESTED" || appt.status !== "CANCELLED") {
      return fail(409, "NOT_REFUNDABLE", "This booking is not waiting for a refund.");
    }

    // 3. The captured PayPal payment.
    const { data: payment, error: paymentError } = await svc
      .from("appointment_payments")
      .select("id, paypal_capture_id, amount, currency, refund_status, paypal_refund_id, refund_attempts")
      .eq("environment", PAYPAL_ENV)
      .eq("appointment_id", appointmentId)
      .eq("status", "CAPTURED")
      .maybeSingle();
    if (paymentError) throw paymentError;
    if (!payment || !payment.paypal_capture_id) {
      return fail(409, "NO_CAPTURE", "This booking has no captured payment in the active PayPal environment.");
    }

    async function markPayment(fields: Record<string, unknown>) {
      const { error } = await svc.from("appointment_payments").update(fields).eq("id", payment!.id);
      if (error) console.error("Failed to update appointment_payments:", error);
      return error;
    }

    // 4. Ask PayPal (or check a refund it reported as PENDING earlier).
    let refund: PayPalRefund;
    try {
      if (payment.refund_status === "PENDING" && payment.paypal_refund_id) {
        refund = await getPayPalRefund(payment.paypal_refund_id);
      } else {
        refund = await refundCapture(
          payment.paypal_capture_id,
          `refund-${appointmentId}-${payment.refund_attempts ?? 0}`,
        );
      }
    } catch (e) {
      if (e instanceof PayPalApiError && e.issue === "CAPTURE_FULLY_REFUNDED") {
        // Already refunded (e.g. from the PayPal dashboard): record it.
        refund = { id: payment.paypal_refund_id ?? "", status: "COMPLETED" };
      } else {
        const definite = e instanceof PayPalApiError && e.httpStatus >= 400 && e.httpStatus < 500;
        const reason = e instanceof PayPalApiError ? (e.issue ?? `HTTP ${e.httpStatus}`) : "PayPal unreachable";
        console.error("PayPal refund failed:", e);
        await markPayment({
          refund_status: "FAILED",
          refund_failure_reason: reason,
          ...(definite ? { refund_attempts: (payment.refund_attempts ?? 0) + 1 } : {}),
        });
        return fail(502, "REFUND_FAILED", `PayPal didn't accept the refund (${reason}). Nothing was sent; try again or refund at the clinic.`);
      }
    }

    const amount = refund.amount?.value ?? Number(payment.amount).toFixed(2);
    const currency = refund.amount?.currency_code ?? payment.currency ?? "PHP";

    if (refund.status === "PENDING") {
      await markPayment({ refund_status: "PENDING", paypal_refund_id: refund.id || null, refund_failure_reason: null });
      return jsonResponse(202, { status: "PENDING", appointment_id: appointmentId, amount, currency, refund_id: refund.id });
    }

    if (refund.status !== "COMPLETED") {
      await markPayment({
        refund_status: "FAILED",
        paypal_refund_id: refund.id || null,
        refund_failure_reason: `Refund ${refund.status}${refund.status_details?.reason ? `: ${refund.status_details.reason}` : ""}`,
        refund_attempts: (payment.refund_attempts ?? 0) + 1,
      });
      return fail(502, "REFUND_FAILED", `PayPal reported the refund as ${refund.status}. Try again or refund at the clinic.`);
    }

    // 5. Money is back with the owner: record it.
    const now = new Date().toISOString();
    const payErr = await markPayment({
      refund_status: "COMPLETED",
      paypal_refund_id: refund.id || payment.paypal_refund_id || null,
      refund_amount: Number(amount),
      refunded_at: now,
      refunded_by: userId,
      refund_failure_reason: null,
    });
    const { error: apptUpdateError } = await svc
      .from("appointments")
      .update({ payment_status: "REFUNDED" })
      .eq("id", appointmentId)
      .eq("payment_status", "REFUND_REQUESTED");
    if (payErr || apptUpdateError) {
      console.error("Refunded at PayPal but DB update failed:", payErr ?? apptUpdateError);
      return fail(500, "SERVER_ERROR",
        "PayPal sent the refund but the booking wasn't updated. Tap Refund again to record it (it won't pay twice).");
    }

    return jsonResponse(200, { status: "REFUNDED", appointment_id: appointmentId, amount, currency, refund_id: refund.id });
  } catch (e) {
    console.error("refund-paypal-payment failed:", e);
    return fail(500, "SERVER_ERROR", "Couldn't send the refund. Try again.");
  }
});
