/**
 * File: pagoplux/origins.ts
 *
 * Origins of the `/pagar` payment page (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §7): the ONLY place they are listed.
 * They are used by the proxy's CSP (`src/proxy.ts`, only on `/pagar`) and the Paybox loader (`paybox-loader.ts`, which only inserts scripts from
 * these hosts). Provisional: the exact origins the Paybox uses (styles, fonts, iframes, API) are confirmed in PagoPlux's sandbox
 * (spec §10.5); any missing ones are added in the PAGOPLUX_ORIGINS variable without touching the code. If the Paybox were to require `'unsafe-eval'`
 * (it uses AngularJS) it is decided with evidence, and also only on `/pagar`.
 */

/**
 * Constant: PAYBOX_SCRIPT_ORIGINS
 *
 * Hosts of the Paybox script: sandbox and production (the same ones the backend sets in PayboxDataBuilder).
 */
export const PAYBOX_SCRIPT_ORIGINS = ['https://sandbox-paybox.pagoplux.com', 'https://paybox.pagoplux.com'] as const;

/**
 * Constant: JQUERY_ORIGIN
 *
 * jQuery 3.4.1 (required by the Paybox), served by its official CDN with SRI.
 */
export const JQUERY_ORIGIN = 'https://code.jquery.com';

/**
 * Constant: DEFAULT_PAGOPLUX_ORIGINS
 *
 * What the `/pagar` CSP admits by default; PAGOPLUX_ORIGINS adds more.
 */
export const DEFAULT_PAGOPLUX_ORIGINS: readonly string[] = [...PAYBOX_SCRIPT_ORIGINS, JQUERY_ORIGIN];

/**
 * Function: isPaymentPath
 *
 * Exactly `/pagar` or `/pagar/…`: never `/pagarx`, `/pagar-algo` or paths that merely contain `pagar`.
 */
export function isPaymentPath(pathname: string): boolean {
  return pathname === '/pagar' || pathname.startsWith('/pagar/');
}
