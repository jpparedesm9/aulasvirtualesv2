/** Códigos de idioma de subtítulos → nombres en el idioma activo (`Intl.DisplayNames`); código inválido o sin nombre → el código en mayúsculas. Sin repetidos. */
export function subtitleLanguageNames(codes: readonly string[] | null | undefined, locale: string): string[] {
  let names: Intl.DisplayNames | null = null;
  try { names = new Intl.DisplayNames([locale], { type: 'language' }); } catch { /* sin DisplayNames: se usa el código */ }
  const out = new Set<string>();
  for (const raw of codes ?? []) {
    const code = raw.trim();
    if (!code) continue;
    let name: string | undefined;
    try { name = names?.of(code); } catch { /* código inválido */ }
    out.add(name && name.toLowerCase() !== code.toLowerCase() ? name : code.toUpperCase());
  }
  return [...out];
}
