// @vitest-environment node
// Lee `src` desde disco (con `css: false` Vitest vacía las hojas), así que solo corre en Node.
/* eslint-disable no-restricted-imports */
import { readdirSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const raiz = fileURLToPath(new URL('..', import.meta.url));
const archivos = readdirSync(raiz, { recursive: true, withFileTypes: true })
  .filter((e) => e.isFile() && /\.(tsx?|css)$/.test(e.name) && !/\.test\.tsx?$/.test(e.name))
  .map((e) => `${e.parentPath}/${e.name}`)
  .filter((f) => !f.includes('__tests__'));

describe('altura de controles', () => {
  it('ningún archivo de src usa h-control-sm sin el prefijo min- (el texto ampliado no se recorta)', () => {
    const infractores = archivos.filter((f) => /(?<!min-)\bh-control-sm\b/.test(readFileSync(f, 'utf8')));
    expect(infractores).toEqual([]);
  });
});
