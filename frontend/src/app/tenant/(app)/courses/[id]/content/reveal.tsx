import type { ReactNode } from 'react';

/**
 * Subir/Bajar solo con hover o foco dentro en dispositivos con puntero; siempre visibles en táctil.
 * Siguen en el DOM y en el orden de tabulación (WCAG 2.5.7: alternativa de un clic al arrastre).
 * El ancestro debe llevar la clase `group`.
 */
export function Reveal({ children }: { children: ReactNode }) {
  return (
    <span className="inline-flex items-center [@media(hover:hover)]:[&:not(:focus-within)]:opacity-0 [@media(hover:hover)]:group-hover:opacity-100">
      {children}
    </span>
  );
}
