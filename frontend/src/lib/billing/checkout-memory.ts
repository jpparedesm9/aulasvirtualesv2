import type { PaymentPurpose } from '@/lib/pagoplux/types';

/**
 * File: billing/checkout-memory.ts
 *
 * Checkout memory in this browser (spec §5.2 and §5.5). Only two things, never personal or card data:
 * - the last method used (`localStorage`, only the word `PAGOPLUX` or `PAYPAL`), to preselect it;
 * - the purpose and reference of the purchase that went out to PayPal (`sessionStorage`, this tab only), to offer «Volver al
 *   checkout» if it is cancelled there.
 * A browser that blocks storage (private mode, policy) simply remembers nothing: no exception leaves here.
 */

/**
 * Type: CheckoutProviderMemory
 *
 * Payment method remembered in `localStorage` (only the word, never personal data).
 */
export type CheckoutProviderMemory = 'PAGOPLUX' | 'PAYPAL';

const PROVIDER_KEY = 'checkout:provider';
const LAST_KEY = 'checkout:last';
const PURPOSES: readonly PaymentPurpose[] = ['PLAN', 'PACK', 'MEMBERSHIP'];
/**
 * Constant: REF
 *
 * Same form that `/pagar` admits in its `ref` parameter.
 */
const REF = /^[A-Za-z0-9_.:-]{1,200}$/;

/**
 * Function: lastProvider
 *
 * Last method used in this browser, or `null` if there is none or storage is blocked.
 */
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

/**
 * Function: lastCheckout
 *
 * The purchase that went out to PayPal from this tab, or `null` if there is none (or what was stored does not have the expected form: known purpose and
 * reference with the form of <REF>).
 */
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
