import type { PaymentPurpose } from '@/lib/pagoplux/types';

/**
 * Memoria del checkout en este navegador (spec §5.2 y §5.5). Solo dos cosas, nunca datos personales ni de la tarjeta:
 * - el último medio usado (`localStorage`, solo la palabra `PAGOPLUX` o `PAYPAL`), para preseleccionarlo;
 * - el propósito y la referencia de la compra que salió hacia PayPal (`sessionStorage`, solo esta pestaña), para ofrecer «Volver al
 *   checkout» si se cancela allí.
 * Un navegador que bloquea el almacenamiento (modo privado, política) simplemente no recuerda nada: ninguna excepción sale de aquí.
 */
export type CheckoutProviderMemory = 'PAGOPLUX' | 'PAYPAL';

const PROVIDER_KEY = 'checkout:provider';
const LAST_KEY = 'checkout:last';
const PURPOSES: readonly PaymentPurpose[] = ['PLAN', 'PACK', 'MEMBERSHIP'];
/** Misma forma que admite `/pagar` en su parámetro `ref`. */
const REF = /^[A-Za-z0-9_.:-]{1,200}$/;

export function lastProvider(): CheckoutProviderMemory | null {
  try {
    const v = window.localStorage.getItem(PROVIDER_KEY);
    return v === 'PAGOPLUX' || v === 'PAYPAL' ? v : null;
  } catch {
    return null;
  }
}

export function rememberProvider(p: CheckoutProviderMemory): void {
  try { window.localStorage.setItem(PROVIDER_KEY, p); } catch { /* almacenamiento bloqueado o lleno */ }
}

export function rememberCheckout(c: { purpose: PaymentPurpose; ref: string }): void {
  try { window.sessionStorage.setItem(LAST_KEY, JSON.stringify({ purpose: c.purpose, ref: c.ref })); } catch { /* almacenamiento bloqueado o lleno */ }
}

/** La compra que salió hacia PayPal desde esta pestaña, o `null` si no hay (o lo guardado no tiene la forma esperada). */
export function lastCheckout(): { purpose: PaymentPurpose; ref: string } | null {
  try {
    const raw = window.sessionStorage.getItem(LAST_KEY);
    if (!raw) return null;
    const v: unknown = JSON.parse(raw);
    if (!v || typeof v !== 'object') return null;
    const { purpose, ref } = v as { purpose?: unknown; ref?: unknown };
    if (!(PURPOSES as readonly unknown[]).includes(purpose) || typeof ref !== 'string' || !REF.test(ref)) return null;
    return { purpose: purpose as PaymentPurpose, ref };
  } catch {
    return null;
  }
}

export function forgetCheckout(): void {
  try { window.sessionStorage.removeItem(LAST_KEY); } catch { /* almacenamiento bloqueado */ }
}
