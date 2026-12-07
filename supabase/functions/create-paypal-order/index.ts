/**
 * Edge Function: create-paypal-order  (verify_jwt = true)
 *
 * Starts the PayPal booking-fee payment for a pet owner's PENDING/UNPAID
 * appointment that is still inside its 15-minute hold.
 *
 * Request:  { "appointment_id": "<uuid>" }
 * Response: { "order_id", "approve_url", "amount", "currency", "hold_expires_at",
 *             "needs_capture" }   needs_capture = true when the buyer already
 *                                 approved this order; the app should capture.
 * Errors:   { "error", "code" } with code NOT_FOUND | ALREADY_PAID |
 *           NOT_REQUIRED | HOLD_EXPIRED | NOT_PAYABLE | PAYPAL_ERROR | SERVER_ERROR
 *
 * The PayPal secrets stay here; the app only receives the approval link.
 * Return/cancel URLs point at the paypal-return function (PayPal requires
 * https), which redirects back into the app via vetterment://payment.
 */

import { handleCors, jsonResponse } from "../_shared/cors.ts";
import { createServiceClient, getUserIdFromReq } from "../_shared/auth.ts";
import {
  BOOKING_FEE_AMOUNT,
  BOOKING_FEE_CURRENCY,
  createBookingFeeOrder,
  getApprovalUrl,
  getPayPalOrder,
  PAYPAL_ENV,
} from "../_shared/paypal.ts";

function fail(status: number, code: string, error: string) {
  return jsonResponse(status, { error, code });
}

function returnUrl(result: "approved" | "cancelled"): string {
  const base = (Deno.env.get("SUPABASE_URL") ?? "").replace(/\/+$/, "");
  return `${base}/functions/v1/paypal-return?result=${result}`;
}

Deno.serve(async (req: Request) => {
  const corsResp = handleCors(req);
  if (corsResp) return corsResp;
  if (req.method !== "POST") return fail(405, "METHOD_NOT_ALLOWED", "Method not allowed");

  // 1. Caller
  let userId: string;
  try {
    ({ userId } = await getUserIdFromReq(req));
  } catch {
    return fail(401, "UNAUTHORIZED", "Sign in again to pay.");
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

  try {
    const svc = createServiceClient();

    // 2. Release expired holds so the checks below see the real state.
    await svc.rpc("release_expired_payment_holds", { p_date: null });

    // 3. The appointment must be the caller's unpaid booking, still on hold.
    const { data: appt, error: apptError } = await svc
      .from("appointments")
      .select("id, owner_id, status, payment_status, payment_hold_expires_at")
      .eq("id", appointmentId)
      .maybeSingle();
    if (apptError) throw apptError;
    if (!appt || appt.owner_id !== userId) {
      return fail(404, "NOT_FOUND", "Appointment not found.");
    }
    if (appt.payment_status === "PAID") {
      return fail(409, "ALREADY_PAID", "This booking is already paid.");
    }
    if (appt.payment_status !== "UNPAID") {
      return fail(409, "NOT_REQUIRED", "This booking does not need an online payment.");
    }
    const holdExpired = !appt.payment_hold_expires_at ||
      new Date(appt.payment_hold_expires_at).getTime() <= Date.now();
    if (appt.status === "CANCELLED" || holdExpired) {
      return fail(409, "HOLD_EXPIRED", "The 15-minute payment window has ended. Please book again.");
    }
    if (appt.status !== "PENDING") {
      return fail(409, "NOT_PAYABLE", "This booking can't be paid online.");
    }

    // 4. Reuse an open order for this booking instead of creating a second one.
    const { data: existing, error: existingError } = await svc
      .from("appointment_payments")
      .select("paypal_order_id, status")
      .eq("appointment_id", appointmentId)
      .order("created_at", { ascending: false });
    if (existingError) throw existingError;

    const open = existing?.find((p) => p.status === "CREATED");
    if (open) {
      try {
        const order = await getPayPalOrder(open.paypal_order_id);
        const approveUrl = getApprovalUrl(order);
        if (order.status === "APPROVED" || order.status === "COMPLETED") {
          return jsonResponse(200, {
            order_id: order.id,
            approve_url: null,
            amount: BOOKING_FEE_AMOUNT,
            currency: BOOKING_FEE_CURRENCY,
            hold_expires_at: appt.payment_hold_expires_at,
            needs_capture: true,
          });
        }
        if (approveUrl && (order.status === "CREATED" || order.status === "PAYER_ACTION_REQUIRED")) {
          return jsonResponse(200, {
            order_id: order.id,
            approve_url: approveUrl,
            amount: BOOKING_FEE_AMOUNT,
            currency: BOOKING_FEE_CURRENCY,
            hold_expires_at: appt.payment_hold_expires_at,
            needs_capture: false,
          });
        }
      } catch (e) {
        console.warn("Could not reuse open PayPal order, creating a new one:", e);
      }
    }

    // 5. New order. The request id is stable per attempt number, so a retry
    //    after a failed DB insert gets the same PayPal order back.
    const attemptNo = (existing?.length ?? 0) + 1;
    const order = await createBookingFeeOrder({
      appointmentId,
      requestId: `booking-${appointmentId}-${attemptNo}`,
      returnUrl: returnUrl("approved"),
      cancelUrl: returnUrl("cancelled"),
    });
    const approveUrl = getApprovalUrl(order);
    if (!approveUrl) {
      return fail(502, "PAYPAL_ERROR", "PayPal did not return an approval link.");
    }

    // 6. Record it (server-only table).
    const { error: insertError } = await svc
      .from("appointment_payments")
      .upsert({
        appointment_id: appointmentId,
        owner_id: userId,
        paypal_order_id: order.id,
        amount: BOOKING_FEE_AMOUNT,
        currency: BOOKING_FEE_CURRENCY,
        status: "CREATED",
        environment: PAYPAL_ENV,
      }, { onConflict: "paypal_order_id", ignoreDuplicates: true });
    if (insertError) throw insertError;

    return jsonResponse(200, {
      order_id: order.id,
      approve_url: approveUrl,
      amount: BOOKING_FEE_AMOUNT,
      currency: BOOKING_FEE_CURRENCY,
      hold_expires_at: appt.payment_hold_expires_at,
      needs_capture: false,
    });
  } catch (e) {
    console.error("create-paypal-order failed:", e);
    return fail(500, "SERVER_ERROR", "Couldn't start the PayPal payment. Try again.");
  }
});
