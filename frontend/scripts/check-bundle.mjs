#!/usr/bin/env node
// Falla si el JS inicial (gzip real) de alguna ruta de página supera el presupuesto (ADR-0010 enmendado: 250 KB por defecto;
// gzip real; Next 16 + React 19 ≈ 132 KB de suelo).
// Next 16 + Turbopack ya no emite app-build-manifest.json: el JS inicial de una ruta se reconstruye con
//   rootMainFiles (build-manifest.json) + otherChunks de su chunk group + entryJSFiles de su
//   page_client-reference-manifest.js. Los polyfills (nomodule) no se cargan en navegadores modernos y se excluyen.
import { readFileSync } from 'node:fs';
import { gzipSync } from 'node:zlib';
import { join } from 'node:path';
import vm from 'node:vm';

const LIMIT_KB = Number(process.env.BUNDLE_LIMIT_KB ?? 250);
const root = join(process.cwd(), '.next');
const readJson = (p) => JSON.parse(readFileSync(join(root, p), 'utf8'));

let build, appPaths;
try {
  build = readJson('build-manifest.json');
  appPaths = readJson('app-path-routes-manifest.json');
} catch (err) {
  console.error(`✖ check-bundle: no se pudo leer el manifest de .next (¿se ejecutó \`next build\` antes?): ${err.message}`);
  process.exit(1);
}
const gzipKb = (file) => gzipSync(readFileSync(join(root, file))).length / 1024;

function clientManifest(entry) {
  const dir = entry.slice(0, -'/page'.length); // '/page' -> '', '/a/page' -> '/a'
  const sandbox = { globalThis: { __RSC_MANIFEST: {} } };
  vm.runInNewContext(readFileSync(join(root, 'server', 'app', dir, 'page_client-reference-manifest.js'), 'utf8'), sandbox);
  return sandbox.globalThis.__RSC_MANIFEST[entry] ?? {};
}

const rows = [];
for (const [entry, route] of Object.entries(appPaths)) {
  if (!entry.endsWith('/page')) continue; // solo páginas; los route handlers no sirven JS al cliente
  const files = new Set(build.rootMainFiles);
  for (const f of build.pagesChunkGroupBootstrapParams?.[entry]?.otherChunks ?? []) files.add(f);
  for (const list of Object.values(clientManifest(entry).entryJSFiles ?? {})) for (const f of list) files.add(f);
  const kb = [...files].filter((f) => f.endsWith('.js')).reduce((sum, f) => sum + gzipKb(f), 0);
  rows.push({ route, kb: Math.round(kb) });
}
if (!rows.length) {
  console.error('✖ check-bundle: no se midió ninguna ruta (¿cambió el formato del manifest?)');
  process.exit(1);
}
rows.sort((a, b) => b.kb - a.kb);
for (const r of rows.slice(0, 10)) console.log(`${String(r.kb).padStart(5)} KB  ${r.route}`);
const worst = rows[0] ?? { route: '-', kb: 0 };
if (worst.kb > LIMIT_KB) {
  console.error(`\n✖ Presupuesto superado: ${worst.route} ≈ ${worst.kb} KB gzip (límite ${LIMIT_KB} KB)`);
  process.exit(1);
}
console.log(`\n✔ Presupuesto OK (máximo ${worst.kb} KB en ${worst.route}, límite ${LIMIT_KB} KB)`);
