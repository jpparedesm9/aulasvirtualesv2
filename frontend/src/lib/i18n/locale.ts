/**
 * File: locale.ts
 *
 * Interface languages and their resolution.
 */

/**
 * Constant: SUPPORTED_LOCALES
 *
 * Languages the application knows how to render (`es`, `en`); each institution enables a subset.
 */
export const SUPPORTED_LOCALES = ['es', 'en'] as const;
/**
 * Type: Locale
 *
 * One of <SUPPORTED_LOCALES>.
 */
export type Locale = (typeof SUPPORTED_LOCALES)[number];
/**
 * Constant: LOCALE_NAMES
 *
 * Name of each language in its own language (not translated).
 */
export const LOCALE_NAMES: Record<Locale, string> = { es: 'Español', en: 'English' };

/**
 * Function: isLocale
 *
 * Type guard for <Locale>.
 */
export function isLocale(v: unknown): v is Locale {
  return typeof v === 'string' && (SUPPORTED_LOCALES as readonly string[]).includes(v);
}

/**
 * Function: resolveLocale
 *
 * Effective language: the first one that is valid and allowed by the institution among the `av_locale` cookie, the user's language and the
 * institution's default language; if none qualifies, the first supported and allowed language, or `es`.
 *
 * Parameters:
 *
 *    input - `cookie`, `userLocale`, `tenantDefault` and `supported` (languages enabled by the institution).
 *
 * Returns:
 *
 *    The chosen <Locale>.
 */
export function resolveLocale(input: { cookie: string | null | undefined; userLocale: string | null | undefined; tenantDefault: string | null | undefined; supported: readonly string[] }): Locale {
  const allowed = SUPPORTED_LOCALES.filter((l) => input.supported.includes(l));
  for (const candidate of [input.cookie, input.userLocale, input.tenantDefault]) {
    if (isLocale(candidate) && allowed.includes(candidate)) return candidate;
  }
  return allowed[0] ?? 'es';
}
