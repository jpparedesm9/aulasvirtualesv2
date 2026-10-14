/** Centavos → moneda USD en el idioma de la persona (siempre dos decimales). */
export function formatUsd(cents: number, locale: string): string {
  return new Intl.NumberFormat(locale, { style: 'currency', currency: 'USD', minimumFractionDigits: 2, maximumFractionDigits: 2 }).format(cents / 100);
}

/** Lo que cuesta al mes un plan anual (para mostrar «equivale a X/mes»). */
export function monthlyEquivalent(annualCents: number): number {
  return Math.round(annualCents / 12);
}
