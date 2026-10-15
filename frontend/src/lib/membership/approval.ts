/** Destinos válidos para la aprobación de PayPal: https y un host de paypal.com (producción `www.`, sandbox `sandbox.`). */
export function isPayPalApprovalUrl(raw: string): boolean {
  try {
    const u = new URL(raw);
    const host = u.hostname.toLowerCase();
    return u.protocol === 'https:' && !u.username && !u.password && (host === 'paypal.com' || host.endsWith('.paypal.com'));
  } catch {
    return false;
  }
}

/** Navegación completa a PayPal (otro origen), solo a la `approvalUrl` que devolvió el servidor y si pasa la validación. */
export function goToPayPal(url: string): void {
  if (!isPayPalApprovalUrl(url)) throw new Error('approvalUrl');
  window.location.assign(url);
}
