import AxeBuilder from '@axe-core/playwright';
import { expect, type Page } from '@playwright/test';

// Resumen compacto de cada violación (regla, ayuda, nodos con selector y HTML) para que el fallo se lea en la consola.
export async function expectAccessible(page: Page): Promise<void> {
  const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa']).analyze();
  const summary = results.violations.map((v) => ({
    id: v.id,
    impact: v.impact,
    help: v.help,
    url: page.url(),
    nodes: v.nodes.map((n) => ({ target: n.target, html: n.html.slice(0, 200), why: n.failureSummary?.split('\n').slice(0, 3).join(' | ') })),
  }));
  expect(summary, JSON.stringify(summary, null, 2)).toEqual([]);
}

/** WCAG 1.4.10 (reflow): a 320 px de ancho la página no se desplaza en horizontal. No admite ninguna tolerancia: un píxel de más ya es desplazamiento. */
export async function expectNoHorizontalOverflow(page: Page): Promise<void> {
  const { scrollWidth, clientWidth } = await page.evaluate(() => ({ scrollWidth: document.documentElement.scrollWidth, clientWidth: document.documentElement.clientWidth }));
  expect(scrollWidth, `desbordamiento horizontal en ${page.url()} (scrollWidth ${scrollWidth} > clientWidth ${clientWidth})`).toBeLessThanOrEqual(clientWidth);
}
