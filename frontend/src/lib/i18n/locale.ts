/**
 * File: locale.ts
 *
 * Idiomas de la interfaz y su resolución.
 */

/**
 * Constant: SUPPORTED_LOCALES
 *
 * Idiomas que la aplicación sabe renderizar (`es`, `en`); cada institución habilita un subconjunto.
 */
export const SUPPORTED_LOCALES = ['es', 'en'] as const;
/**
 * Type: Locale
 *
 * Uno de <SUPPORTED_LOCALES>.
 */
export type Locale = (typeof SUPPORTED_LOCALES)[number];
/**
 * Constant: LOCALE_NAMES
 *
 * Nombre de cada idioma en su propio idioma (no se traduce).
 */
export const LOCALE_NAMES: Record<Locale, string> = { es: 'Español', en: 'English' };

/**
 * Function: isLocale
 *
 * Type guard de <Locale>.
 */
export function isLocale(v: unknown): v is Locale {
  return typeof v === 'string' && (SUPPORTED_LOCALES as readonly string[]).includes(v);
}

/**
 * Function: resolveLocale
 *
 * Idioma efectivo: el primero válido y permitido por la institución entre la cookie `av_locale`, el idioma del usuario y el
 * idioma por defecto de la institución; si ninguno vale, el primer idioma soportado y permitido, o `es`.
 *
 * Parameters:
 *
 *    input - `cookie`, `userLocale`, `tenantDefault` y `supported` (idiomas habilitados por la institución).
 *
 * Returns:
 *
 *    El <Locale> elegido.
 */
export function resolveLocale(input: { cookie: string | null | undefined; userLocale: string | null | undefined; tenantDefault: string | null | undefined; supported: readonly string[] }): Locale {
  const allowed = SUPPORTED_LOCALES.filter((l) => input.supported.includes(l));
  for (const candidate of [input.cookie, input.userLocale, input.tenantDefault]) {
    if (isLocale(candidate) && allowed.includes(candidate)) return candidate;
  }
  return allowed[0] ?? 'es';
}
