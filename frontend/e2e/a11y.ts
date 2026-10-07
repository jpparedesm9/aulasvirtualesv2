import AxeBuilder from '@axe-core/playwright';
import { expect, type Page } from '@playwright/test';

// Resumen compacto de cada violación (regla, ayuda, nodos con selector y HTML) para que el fallo se lea en la consola.
export async function expectAccessible(page: Page): Promise<void> {
  const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag22aa']).analyze();
  const summary = results.violations.map((v) => ({
    id: v.id,
    impact: v.impact,
    help: v.help,
    url: page.url(),
    nodes: v.nodes.map((n) => ({ target: n.target, html: n.html.slice(0, 200), why: n.failureSummary?.split('\n').slice(0, 3).join(' | ') })),
  }));
  expect(summary, JSON.stringify(summary, null, 2)).toEqual([]);
}
