/**
 * File: pagoplux/origins.ts
 *
 * Orígenes de la página de pago `/pagar` (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §7): ÚNICO sitio donde se listan.
 * Los usan la CSP del proxy (`src/proxy.ts`, solo en `/pagar`) y el cargador del Paybox (`paybox-loader.ts`, que solo inserta scripts de
 * estos hosts). Provisional: los orígenes exactos que el Paybox usa (estilos, fuentes, iframes, API) se confirman en el sandbox de PagoPlux
 * (spec §10.5); los que falten se añaden en la variable PAGOPLUX_ORIGINS sin tocar el código. Si el Paybox exigiera `'unsafe-eval'`
 * (usa AngularJS) se decide con evidencia, y también solo en `/pagar`.
 */

/**
 * Constant: PAYBOX_SCRIPT_ORIGINS
 *
 * Hosts del script del Paybox: sandbox y producción (los mismos que fija el backend en PayboxDataBuilder).
 */
export const PAYBOX_SCRIPT_ORIGINS = ['https://sandbox-paybox.pagoplux.com', 'https://paybox.pagoplux.com'] as const;

/**
 * Constant: JQUERY_ORIGIN
 *
 * jQuery 3.4.1 (lo exige el Paybox), servido por su CDN oficial con SRI.
 */
export const JQUERY_ORIGIN = 'https://code.jquery.com';

/**
 * Constant: DEFAULT_PAGOPLUX_ORIGINS
 *
 * Lo que la CSP de `/pagar` admite por defecto; PAGOPLUX_ORIGINS añade más.
 */
export const DEFAULT_PAGOPLUX_ORIGINS: readonly string[] = [...PAYBOX_SCRIPT_ORIGINS, JQUERY_ORIGIN];

/**
 * Function: isPaymentPath
 *
 * `/pagar` exacto o `/pagar/…`: nunca `/pagarx`, `/pagar-algo` ni rutas que solo contengan `pagar`.
 */
export function isPaymentPath(pathname: string): boolean {
  return pathname === '/pagar' || pathname.startsWith('/pagar/');
}
