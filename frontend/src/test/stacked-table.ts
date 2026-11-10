import { within } from '@testing-library/react';

/**
 * Contrato de una tabla apilada: cada celda con `data-label` repite el texto de una cabecera de su misma tabla y alguna celda
 * identifica la fila con `data-primary`. Exige además que haya al menos una celda con etiqueta (que la prueba no sea vacía).
 */
export function expectStackedLabels(scope: HTMLElement = document.body): void {
  const cabeceras = within(scope).getAllByRole('columnheader').map((h) => h.textContent);
  const celdas = within(scope).getAllByRole('cell');
  const etiquetadas = celdas.filter((c) => c.getAttribute('data-label') !== null);
  expect(etiquetadas.length).toBeGreaterThan(0);
  for (const celda of etiquetadas) expect(cabeceras).toContain(celda.getAttribute('data-label'));
  expect(celdas.some((c) => c.hasAttribute('data-primary'))).toBe(true);
}
