import { within } from '@testing-library/react';

/**
 * Contrato de una tabla apilada: cada celda con `data-label` repite el texto de una cabecera de SU tabla, alguna celda (`cell` o `rowheader`)
 * identifica la fila con `data-primary` y toda fila con celdas `data-detail` incluye su `data-toggle`. Exige además que haya al menos una
 * celda etiquetada (que la prueba no sea vacía).
 */
export function expectStackedLabels(scope: HTMLElement = document.body): void {
  const celdas = [...within(scope).getAllByRole('cell'), ...within(scope).queryAllByRole('rowheader')];
  const etiquetadas = celdas.filter((c) => c.getAttribute('data-label') !== null);
  expect(etiquetadas.length).toBeGreaterThan(0);
  for (const celda of etiquetadas) {
    const tabla = celda.closest('table') as HTMLElement;
    const cabeceras = within(tabla).getAllByRole('columnheader').map((h) => h.textContent);
    expect(cabeceras).toContain(celda.getAttribute('data-label'));
  }
  expect(celdas.some((c) => c.hasAttribute('data-primary'))).toBe(true);
  for (const fila of scope.querySelectorAll('tr')) {
    if (fila.querySelector('[data-detail]')) expect(fila.querySelector('[data-toggle]')).not.toBeNull();
  }
}
