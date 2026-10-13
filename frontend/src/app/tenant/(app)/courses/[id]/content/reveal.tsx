import type { ReactNode } from 'react';

// Clases literales (Tailwind solo genera lo que ve escrito): un grupo con nombre por ámbito evita que
// pasar el ratón sobre la sección revele los botones de sus filas (`group-hover:` sin nombre casa con CUALQUIER ancestro `.group`).
const SCOPE = {
  section: '[@media(hover:hover)]:[&:not(:focus-within)]:opacity-0 [@media(hover:hover)]:group-hover/section:opacity-100',
  row: '[@media(hover:hover)]:[&:not(:focus-within)]:opacity-0 [@media(hover:hover)]:group-hover/row:opacity-100',
} as const;

/**
 * Subir/Bajar solo con hover o foco dentro en dispositivos con puntero; siempre visibles en táctil.
 * Siguen en el DOM y en el orden de tabulación (WCAG 2.5.7: alternativa de un clic al arrastre).
 * El ancestro debe llevar `group/section` o `group/row`, según `scope`.
 */
export function Reveal({ children, scope }: { children: ReactNode; scope: keyof typeof SCOPE }) {
  return <span className={`inline-flex items-center ${SCOPE[scope]}`}>{children}</span>;
}
