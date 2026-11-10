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
});
