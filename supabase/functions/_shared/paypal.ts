/**
 * PayPal REST client for the booking-fee Edge Functions.
 *
 * Config (Supabase secrets, never in the Android app):
 *   PAYPAL_ENV            'sandbox' (default) or 'live'
 *   PAYPAL_CLIENT_ID      REST app client id for that environment
 *   PAYPAL_CLIENT_SECRET  REST app secret for that environment
 *   BOOKING_FEE_AMOUNT    booking fee charged through PayPal, default '1.00'
 * Currency is always PHP.
 */

export type PayPalEnvironment = "sandbox" | "live";

export const PAYPAL_ENV: PayPalEnvironment =
  Deno.env.get("PAYPAL_ENV")?.trim().toLowerCase() === "live" ? "live" : "sandbox";

const PAYPAL_API_BASE = PAYPAL_ENV === "live"
  ? "https://api-m.paypal.com"
  : "https://api-m.sandbox.paypal.com";

export const BOOKING_FEE_CURRENCY = "PHP";

/** Booking fee as a PayPal amount string with two decimals, e.g. "1.00". */
export const BOOKING_FEE_AMOUNT: string = (() => {
  const raw = Deno.env.get("BOOKING_FEE_AMOUNT")?.trim() || "1.00";
  const value = Number(raw);
  if (!Number.isFinite(value) || value <= 0) {
    throw new Error(`Invalid BOOKING_FEE_AMOUNT: ${raw}`);
  }
  return value.toFixed(2);
})();

/** True when a PayPal amount equals the configured booking fee. */
export function isBookingFeeAmount(amount: { currency_code?: string; value?: string } | undefined): boolean {
  return amount?.currency_code === BOOKING_FEE_CURRENCY &&
    Number(amount?.value).toFixed(2) === BOOKING_FEE_AMOUNT;
}

/** Error carrying PayPal's HTTP status and first issue code (e.g. ORDER_ALREADY_CAPTURED). */
export class PayPalApiError extends Error {
  constructor(
    message: string,
    readonly httpStatus: number,
    readonly issue: string | null,
  ) {
    super(message);
  }
}

let cachedToken: { token: string; expiresAt: number } | null = null;

/** OAuth client-credentials token, cached until a minute before expiry. */
export async function getAccessToken(): Promise<string> {
  const now = Date.now();
  if (cachedToken && cachedToken.expiresAt > now + 60_000) {
    return cachedToken.token;
  }

  const clientId = Deno.env.get("PAYPAL_CLIENT_ID");
  const clientSecret = Deno.env.get("PAYPAL_CLIENT_SECRET");
  if (!clientId || !clientSecret) {
    throw new Error("PayPal credentials not configured");
  }

  const resp = await fetch(`${PAYPAL_API_BASE}/v1/oauth2/token`, {
    method: "POST",
    headers: {
      "Content-Type": "application/x-www-form-urlencoded",
      Authorization: "Basic " + btoa(`${clientId}:${clientSecret}`),
    },
    body: "grant_type=client_credentials",
  });

  if (!resp.ok) {
    throw new Error(`PayPal token error ${resp.status}`);
  }

  const data = await resp.json() as { access_token: string; expires_in: number };
  cachedToken = { token: data.access_token, expiresAt: now + data.expires_in * 1000 };
  return data.access_token;
}

interface PayPalAmount {
  currency_code: string;
  value: string;
}

interface PayPalCapture {
  id: string;
  status: string;
  amount: PayPalAmount;
  custom_id?: string;
}

export interface PayPalOrder {
  id: string;
  status: "CREATED" | "SAVED" | "APPROVED" | "VOIDED" | "COMPLETED" | "PAYER_ACTION_REQUIRED";
  intent?: string;
  payer?: { email_address?: string };
  purchase_units: Array<{
    amount?: PayPalAmount;
    custom_id?: string;
    payments?: { captures?: PayPalCapture[] };
  }>;
  links?: Array<{ rel: string; href: string; method: string }>;
}

async function paypalRequest<T = PayPalOrder>(
  path: string,
  init: { method: string; body?: unknown; requestId?: string },
): Promise<T> {
  const token = await getAccessToken();
  const headers: Record<string, string> = {
    "Content-Type": "application/json",
    Authorization: `Bearer ${token}`,
    Prefer: "return=representation",
  };
  if (init.requestId) headers["PayPal-Request-Id"] = init.requestId;

  const resp = await fetch(`${PAYPAL_API_BASE}${path}`, {
    method: init.method,
    headers,
    body: init.body === undefined ? undefined : JSON.stringify(init.body),
  });

  if (!resp.ok) {
    const text = await resp.text();
    let issue: string | null = null;
    try {
      const err = JSON.parse(text);
      issue = err?.details?.[0]?.issue ?? err?.name ?? null;
    } catch {
      // not JSON
    }
    throw new PayPalApiError(`PayPal ${init.method} ${path} failed ${resp.status}`, resp.status, issue);
  }
  return await resp.json() as T;
}

/**
 * Creates a CAPTURE order for the booking fee.
 * [requestId] makes the call idempotent: PayPal returns the same order on retry.
 */
export function createBookingFeeOrder(params: {
  appointmentId: string;
  requestId: string;
  returnUrl: string;
  cancelUrl: string;
}): Promise<PayPalOrder> {
  return paypalRequest("/v2/checkout/orders", {
    method: "POST",
    requestId: params.requestId,
    body: {
      intent: "CAPTURE",
      purchase_units: [{
        reference_id: params.appointmentId,
        custom_id: params.appointmentId,
        description: "VETterment booking fee",
        amount: { currency_code: BOOKING_FEE_CURRENCY, value: BOOKING_FEE_AMOUNT },
      }],
      payment_source: {
        paypal: {
          experience_context: {
            brand_name: "VETterment",
            shipping_preference: "NO_SHIPPING",
            user_action: "PAY_NOW",
            return_url: params.returnUrl,
            cancel_url: params.cancelUrl,
          },
        },
      },
    },
  });
}

export function getPayPalOrder(orderId: string): Promise<PayPalOrder> {
  return paypalRequest(`/v2/checkout/orders/${encodeURIComponent(orderId)}`, { method: "GET" });
}

/** Captures an approved order. Same [requestId] on retry returns the same result. */
export function capturePayPalOrder(orderId: string, requestId: string): Promise<PayPalOrder> {
  return paypalRequest(`/v2/checkout/orders/${encodeURIComponent(orderId)}/capture`, {
    method: "POST",
    requestId,
    body: {},
  });
}

/** Buyer approval link from an order ("payer-action" for payment_source orders). */
export function getApprovalUrl(order: PayPalOrder): string | null {
  const link = order.links?.find((l) => l.rel === "payer-action" || l.rel === "approve");
  return link?.href ?? null;
}

/** The first capture of an order, if any. */
export function firstCapture(order: PayPalOrder): PayPalCapture | null {
  return order.purchase_units?.[0]?.payments?.captures?.[0] ?? null;
}

export interface PayPalRefund {
  id: string;
  status: "CANCELLED" | "FAILED" | "PENDING" | "COMPLETED";
  amount?: PayPalAmount;
  status_details?: { reason?: string };
}

/**
 * Refunds a captured payment in full. The same [requestId] on retry returns
 * the same refund instead of sending the money twice.
 */
export function refundCapture(captureId: string, requestId: string): Promise<PayPalRefund> {
  return paypalRequest<PayPalRefund>(`/v2/payments/captures/${encodeURIComponent(captureId)}/refund`, {
    method: "POST",
    requestId,
    body: {},
  });
}

/** Current state of a refund (for one PayPal reported as PENDING). */
export function getPayPalRefund(refundId: string): Promise<PayPalRefund> {
  return paypalRequest<PayPalRefund>(`/v2/payments/refunds/${encodeURIComponent(refundId)}`, { method: "GET" });
}
