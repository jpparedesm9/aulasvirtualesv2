#!/usr/bin/env node
// Extrae los 5 temas del catálogo (aulas, aurora, campus, slate, sunset) de la migración V7 a src/lib/theme/fixtures/catalog.json
// (array de { code, tokens }). Uso, desde frontend/:  node scripts/extract-theme-catalog.mjs
// schema.test.ts valida cada uno con themeTokensSchema: un typo en el catálogo rompería todos los tenants que lo usan.
import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const sql = readFileSync(join(process.cwd(), '..', 'backend/src/main/resources/db/migration/V7__theme_tokens_v2.sql'), 'utf8');
const out = [];
// INSERT ... VALUES ('aulas', 'Nombre', 'Descripción', '{json}'::jsonb, 0);
for (const m of sql.matchAll(/VALUES\s*\(\s*'([a-z]+)'\s*,[^{]*?'(\{[\s\S]*?\})'::jsonb/g)) out.push({ code: m[1], tokens: JSON.parse(m[2]) });
// UPDATE theme SET ... tokens = '{json}'::jsonb WHERE code = 'aurora';
for (const m of sql.matchAll(/UPDATE theme SET[^{]*?tokens\s*=\s*'(\{[\s\S]*?\})'::jsonb\s+WHERE code\s*=\s*'([a-z]+)'/g)) out.push({ code: m[2], tokens: JSON.parse(m[1]) });
const codes = out.map((t) => t.code).sort();
if (codes.join() !== 'aulas,aurora,campus,slate,sunset') {
  console.error(`✖ extract-theme-catalog: se esperaban aulas,aurora,campus,slate,sunset y salió ${codes.join(',')}`);
  process.exit(1);
}
out.sort((a, b) => ['aulas', 'aurora', 'campus', 'slate', 'sunset'].indexOf(a.code) - ['aulas', 'aurora', 'campus', 'slate', 'sunset'].indexOf(b.code));
writeFileSync(join(process.cwd(), 'src/lib/theme/fixtures/catalog.json'), JSON.stringify(out, null, 2) + '\n');
console.log(`✔ ${out.length} temas -> src/lib/theme/fixtures/catalog.json`);
