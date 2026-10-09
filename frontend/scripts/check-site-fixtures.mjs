// Comprueba que los fixtures del contrato de la portada son idénticos en backend y frontend (comparación byte a byte, recursiva).
import { existsSync, readdirSync, readFileSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
const a = join(root, 'backend/src/test/resources/site');
const b = join(root, 'frontend/src/lib/site/fixtures');

function files(dir, base = dir) {
  return readdirSync(dir).flatMap((name) => {
    const p = join(dir, name);
    return statSync(p).isDirectory() ? files(p, base) : [relative(base, p)];
  });
}

for (const dir of [a, b]) {
  if (!existsSync(dir) || !statSync(dir).isDirectory()) {
    console.error(`No existe el directorio de fixtures: ${relative(root, dir)}`);
    process.exit(1);
  }
}
const left = new Set(files(a));
const right = new Set(files(b));
for (const [dir, set] of [[a, left], [b, right]]) {
  if (set.size === 0) {
    console.error(`El directorio de fixtures está vacío: ${relative(root, dir)}`);
    process.exit(1);
  }
}
const problems = [];
for (const f of left) if (!right.has(f)) problems.push(`solo en backend: ${f}`);
for (const f of right) if (!left.has(f)) problems.push(`solo en frontend: ${f}`);
for (const f of left) if (right.has(f) && !readFileSync(join(a, f)).equals(readFileSync(join(b, f)))) problems.push(`distinto: ${f}`);

if (problems.length > 0) {
  console.error(`Los fixtures de la portada han divergido:\n${problems.map((p) => `  - ${p}`).join('\n')}`);
  process.exit(1);
}
console.log(`Fixtures de la portada idénticos (${left.size} ficheros).`);
