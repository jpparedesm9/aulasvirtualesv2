// @vitest-environment node
// Con `css: false` Vitest vacía las hojas importadas (también con `?raw`), así que se lee el archivo de disco; solo corre en Node.
/* eslint-disable no-restricted-imports */
import { readFileSync } from 'node:fs';

describe('focus-ring', () => {
  it('focus-ring usa un contorno sólido con border.focus', () => {
    const css = readFileSync(new URL('./tailwind.css', import.meta.url), 'utf8');
    const rule = /@utility focus-ring \{([^}]*)\}/.exec(css)![1]!;
    expect(rule).toMatch(/outline:\s*2px solid var\(--border-focus\)/);
    expect(rule).toMatch(/outline-offset:\s*2px/);
    expect(rule).not.toMatch(/outline:\s*none/);
  });

  // Una barra de acciones fija abajo (`data-sticky-actions`) tapa al control que recibe el foco al tabular (WCAG 2.2 · 2.4.11): el navegador desplaza hasta el borde.
  it('con una barra de acciones fija abajo, el desplazamiento por foco deja sitio bajo ella', () => {
    const css = readFileSync(new URL('./tailwind.css', import.meta.url), 'utf8');
    expect(css).toMatch(/html:has\(\[data-sticky-actions\]\)\s*\{\s*scroll-padding-bottom:\s*[\d.]+rem/);
  });

  // La barra superior es fija (`sticky top-0`): al tabular hacia arriba el navegador alinea el control con el borde y la barra lo tapa (WCAG 2.2 · 2.4.11).
  it('el desplazamiento por foco deja sitio bajo la barra superior fija', () => {
    const css = readFileSync(new URL('./tailwind.css', import.meta.url), 'utf8');
    // Solo donde hay barra superior de la aplicación: en la portada del apex, la de cada institución y el login se sumaría a los `scroll-mt-*` de las secciones.
    expect(css).toMatch(/^html:has\(\[data-app-topbar\]\)\s*\{[^}]*scroll-padding-top:\s*var\(--topbar-height\)/m);
    expect(css).not.toMatch(/^html\s*\{[^}]*scroll-padding-top/m);
  });
});
