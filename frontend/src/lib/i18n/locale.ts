export const SUPPORTED_LOCALES = ['es', 'en'] as const;
export type Locale = (typeof SUPPORTED_LOCALES)[number];

export function isLocale(v: unknown): v is Locale {
  return typeof v === 'string' && (SUPPORTED_LOCALES as readonly string[]).includes(v);
}

export function resolveLocale(input: { cookie: string | null | undefined; userLocale: string | null | undefined; tenantDefault: string | null | undefined; supported: readonly string[] }): Locale {
  const allowed = SUPPORTED_LOCALES.filter((l) => input.supported.includes(l));
  for (const candidate of [input.cookie, input.userLocale, input.tenantDefault]) {
    if (isLocale(candidate) && allowed.includes(candidate)) return candidate;
  }
  return allowed[0] ?? 'es';
}
