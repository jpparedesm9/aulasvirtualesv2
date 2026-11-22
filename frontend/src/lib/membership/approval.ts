/**
 * File: membership/approval.ts
 *
 * Validation of and navigation to the PayPal approval page of a membership.
 */

/**
 * Function: isPayPalApprovalUrl
 *
 * Valid destinations for the PayPal approval: https and a paypal.com host (production `www.`, sandbox `sandbox.`), without credentials
 * in the URL.
 */
export function isPayPalApprovalUrl(raw: string): boolean {
  try {
    const u = new URL(raw);
    const host = u.hostname.toLowerCase();
    return u.protocol === 'https:' && !u.username && !u.password && (host === 'paypal.com' || host.endsWith('.paypal.com'));
  } catch {
    return false;
  }
}

/**
 * Function: goToPayPal
 *
 * Full navigation to PayPal (another origin), only to the `approvalUrl` the server returned and if it passes the <isPayPalApprovalUrl> validation.
 *
 * Throws:
 *
 *    Error - If the URL is not a valid approval destination.
 */
export function goToPayPal(url: string): void {
  if (!isPayPalApprovalUrl(url)) throw new Error('approvalUrl');
  window.location.assign(url);
}
