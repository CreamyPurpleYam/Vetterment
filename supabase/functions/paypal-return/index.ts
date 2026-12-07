/**
 * Edge Function: paypal-return  (verify_jwt = false, see supabase/config.toml)
 *
 * PayPal's return_url / cancel_url must be https, so PayPal sends the buyer
 * here and this page hands off to the app:
 *   302 -> vetterment://payment?result=approved|cancelled&token=<PayPal order id>
 *
 * No database work and no secrets: the app captures through
 * capture-paypal-order, which verifies everything with PayPal.
 */

function escapeHtml(value: string): string {
  return value.replace(/[&<>"']/g, (c) => ({
    "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;",
  }[c]!));
}

Deno.serve((req: Request) => {
  const url = new URL(req.url);
  const result = url.searchParams.get("result") === "approved" ? "approved" : "cancelled";
  // PayPal appends ?token=<order id>&PayerID=... ; keep only the order id.
  const token = (url.searchParams.get("token") ?? "").replace(/[^A-Za-z0-9-]/g, "");

  const deepLink = `vetterment://payment?result=${result}&token=${encodeURIComponent(token)}`;
  const safeLink = escapeHtml(deepLink);
  const html = `<!DOCTYPE html>
<html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Return to VETterment</title></head>
<body style="font-family:sans-serif;text-align:center;padding:48px 16px">
<p>${result === "approved" ? "Payment approved." : "Payment cancelled."}</p>
<p><a href="${safeLink}">Return to VETterment</a></p>
</body></html>`;

  return new Response(html, {
    status: 302,
    headers: {
      Location: deepLink,
      "Content-Type": "text/html; charset=utf-8",
      "Cache-Control": "no-store",
    },
  });
});
