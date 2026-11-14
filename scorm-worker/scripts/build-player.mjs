// Empaqueta la contenedora (player/main.ts + scorm-again) en un HTML estático con el JS en línea y lo escribe en
// generated/player.html (lo importa el Worker como texto) y en backend/src/main/resources/scorm/player.html (lo sirve la ruta de
// desarrollo). Las dos copias se versionan; `generatedPlayerMatchesTheBackendCopy` comprueba que son iguales y
// `generatedPlayerIsFreshForTheSources` que siguen al día con player/*.ts. Con `--stdout` solo escribe el HTML en la salida estándar.
import { build } from 'esbuild';
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const targets = [resolve(root, 'generated/player.html'), resolve(root, '../backend/src/main/resources/scorm/player.html')];

const result = await build({
  entryPoints: [resolve(root, 'player/main.ts')],
  bundle: true,
  write: false,
  format: 'iife',
  platform: 'browser',
  target: 'es2018',
  minify: true,
  legalComments: 'inline',
  charset: 'utf8',
  logLevel: 'warning',
});
const js = result.outputFiles[0].text.trim();
// esbuild ya escapa `</script` en las cadenas; si apareciera en otro sitio, el HTML se cortaría.
if (/<\/script/i.test(js)) throw new Error('el JS empaquetado contiene </script');

const html = `<!doctype html>
<html lang="es">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="referrer" content="no-referrer">
<title>Contenido</title>
<style>html,body{margin:0;height:100%;overflow:hidden;background:#fff}iframe{display:block;width:100%;height:100%;border:0}</style>
</head>
<body>
<script>${js}</script>
</body>
</html>
`;

if (process.argv.includes('--stdout')) {
  // Sin process.exit: con la salida en una tubería se cortaría antes de vaciarse.
  process.stdout.write(html);
} else {
  for (const target of targets) {
    mkdirSync(dirname(target), { recursive: true });
    writeFileSync(target, html);
    console.log(`${target} (${html.length} bytes)`);
  }
}
