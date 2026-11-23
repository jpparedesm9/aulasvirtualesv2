#!/usr/bin/env node
// Falla si el JS que una ruta necesita para quedar usable (gzip real) supera el presupuesto: inicial + chunks `next/dynamic`
// (ADR-0010 enmendado: límite total 300 KB por defecto, BUNDLE_LIMIT_KB; Next 16 + React 19 ≈ 132 KB de suelo).
// Los formularios, el editor de tema y la galería van en `next/dynamic` pero se renderizan en SSR: el navegador debe bajar esos
// chunks para hidratar el contenido principal, así que cuentan igual que el inicial. Se imprime `inicial / lazy / total`.
// Next 16 + Turbopack ya no emite app-build-manifest.json: el JS inicial de una ruta se reconstruye con
//   rootMainFiles (build-manifest.json) + otherChunks de su chunk group + entryJSFiles de su
//   page_client-reference-manifest.js. Los chunks lazy salen del react-loadable-manifest.json de la página
//   (.next/server/app/<ruta>/page/), sin repetir los que ya están en el inicial. Los polyfills (nomodule) se excluyen.
// REGLA: este script solo ve los chunks de `next/dynamic` (react-loadable-manifest); NO ve los de `React.lazy` ni `import()`. Una pieza que
// se monta al cargar la página (barra de estado, botones, interruptores...) es JS usable de la ruta aunque sea `React.lazy`/`import()`
// y cuenta en el presupuesto: no se usa para esconderla de este script. Solo se difiere lo que NO se monta al cargar (diálogos, el panel
// de un bloque que aún no está seleccionado...).
// EXCEPCIÓN (spec de la fase 3, §3A «Presupuesto»): los enlaces directos que el usuario elige y comparte, `?tab=calendar&vista=mes` y
// `?tab=calendar&evento=ID`, montan al cargar piezas con `React.lazy` (la vista de mes ≈ 2,5 KB y el Markdown del detalle ≈ 2,7 KB) y quedan
// FUERA del presupuesto por decisión de la spec. El presupuesto mide la carga por defecto de la ruta (agenda, sin evento abierto).
import { existsSync, readFileSync } from 'node:fs';
import { gzipSync } from 'node:zlib';
import { join } from 'node:path';
import vm from 'node:vm';

const LIMIT_KB = Number(process.env.BUNDLE_LIMIT_KB ?? 300);
// Excepciones por ruta, cada una con su ADR. El editor de la portada (solo administradores) pinta la vista previa real con el renderizador
// de los cinco estilos de tema, el arte de relleno y los bloques de la portada rica (ADR-0058): 310 KB. Ninguna ruta de visitantes cambia.
// /tenant/courses/[id] (panel de métodos de matrícula con MEMBERSHIP de B + preparación del vídeo en el navegador) y /tenant/design
// (bloque «membership» de la portada) quedaron en 302 y 301 KB al unir las ramas de cobros y de vídeo: 305 hasta recortarlas (backlog).
// La ficha al estilo de Skool (ADR-0070) monta el muro de la comunidad al cargar (pestaña por defecto), con sus diálogos de tema y de nuevo
// tema en `next/dynamic`: 308 KB; el feed al estilo de Skool (ADR-0071: píldora, chips, tarjeta con avatares y miniatura) la deja en 309.
// El calendario de eventos (ADR-0072) suma a la ficha la pestaña Calendario (se monta al cargar con `?tab=calendar`, así que va en
// `next/dynamic` y cuenta) con su detalle, y el widget «Próximos eventos» del rail en el inicial: 319 KB (256 inicial + 64 lazy). El diálogo
// de crear/editar (`zod`, `Composer`, selector de zona, portada; ≈43 KB) solo se monta al pulsar «Nuevo evento» o «Editar»: va con
// `React.lazy` según la REGLA de arriba y no cuenta. Quedó en 325 hasta recortarla; el recorte de la fase 3 del calendario la deja en 313
// (256 inicial + 57 lazy) sin sacar nada de lo que se monta al cargar: el Markdown del foro del detalle de un evento (solo al abrirlo) en su
// propio chunk con `React.lazy` (−2,7 KB), los cuatro diálogos de matrícula (métodos y participantes; solo al pulsar su botón) con
// `React.lazy` (−6,9 KB) y la preparación del MP4 con `import()` al elegir un vídeo (−1,9 KB). 315; las demás rutas no cambian.
// «Transcribir» bajo demanda (ADR transcripción-bajo-demanda): el botón y la insignia «Transcribiendo…» de cada fila del editor y bajo el
// reproductor se montan al cargar (cuentan), con su mutación; el diálogo de «Volver a transcribir» va en `React.lazy` y no cuenta. Medido 318 KB, límite 318 KB, sin margen (antes 315).
// Ruling: ADR-0093 (memory/decisions/0093-aula-comoda-poster-en-endpoint-aparte-y-mini-reproductor-css.md). Miniaturas con póster del servicio de vídeo y avance en el índice del aula (contexto de pósters, barra de avance y «viendo»; aula cómoda): ≈319,0 KB
// medidos (255 inicial + 64 lazy), +0,6 KB sobre 318. Todo se monta al cargar el índice, así que cuenta; sin hueco para diferirlo. Límite 319, sin margen.
// Reuniones en la plataforma en la ficha del curso (spec 2026-11-03-reuniones-realtimekit §7.5, ADR 0095): el diálogo de evento con «Entrar a la reunión», el selector
// de reunión del formulario y el botón «Ver grabaciones» del detalle se montan al cargar (cuentan); la lista de grabaciones, el reproductor y el diálogo de
// publicar van en `React.lazy` y no cuentan. Medido 2026-11-04: 320 KB (256 inicial + 64 lazy), +1 KB sobre 319; límite 321.
// Editor por apartados (spec 2026-11-04-curso-por-unidades §6): los cuatro diálogos de «Agregar» (y el editor Markdown del foro dentro del suyo) solo se montan
// al elegir su opción, así que pasan de `next/dynamic` a `React.lazy` y dejan de contar; las clases de la unidad (lugar, Editar/Borrar) sí cuentan. Medido 313 KB
// (259 inicial + 54 lazy); límite 321 sin cambios.
// Curso por unidades y apartados (ADR-0097, memory/decisions/0097-curso-por-unidades-y-apartados.md), medido 2026-11-05 con la rama completa: la ficha con la
// rejilla de unidades como pestaña por defecto 314 KB (259 inicial + 54 lazy), la página de la unidad /tenant/courses/[id]/units/[sectionId] 262 KB
// (247 + 15) y el aula /tenant/courses/[id]/learn 273 KB (246 + 27). Límite de la ficha 321 sin cambios; las otras dos bajo el límite general de 300.
// Sala de la reunión (RealtimeKit, spec reuniones §7.5): el kit son componentes web (≈585 KB gzip lazy, `next/dynamic` con `ssr: false` desde `meet-room.tsx`) y
// no se puede recortar; la ruta es pantalla completa y se abre aparte. Medido 764 KB (179 inicial + 585 lazy), límite +10 %.
// /tenant/admin/site: al integrar la cancelación de suscripciones con `main` (2026-11-10) pasó de 310,48 a 310,51 KB sin que esa ruta cargue código
// de la cancelación (Turbopack reagrupa los chunks compartidos al haber módulos nuevos en otras rutas); el redondeo la llevó a 311. Límite 311.
// «Mis certificados» (frente C, entrega 2, tarea 11): el ítem nuevo del menú de usuario (compartido por el shell de todas las rutas de la institución, ≈0,3 KB gzip)
// deja la ficha del curso en 322 KB (264 inicial + 58 lazy) sobre los 321 anteriores, sin que la ficha cargue nada de «Mis certificados» (su página es otra ruta). Límite 322.
// «Paquete SCORM» (frente E, entrega 3, tarea 11), medido 2026-11-14: el elemento del menú «Agregar» con su comprobación de disponibilidad (módulo propio, sin el cliente completo),
// el botón «Configurar» de la fila, el icono y los envoltorios `React.lazy` de los dos diálogos se montan al cargar la ficha (cuentan): 323 KB (265 inicial + 58 lazy), +1 KB sobre 322;
// /tenant/design comparte esos chunks y pasa de 305 a 306 KB. El panel SCORM (`next/dynamic`, solo en el aula) y todo lo del personal (`React.lazy`) quedan fuera de la ficha. Límites 323 y 306.
// Recorte (bloque 5 del repaso, 2026-11-16): el editor de contenido (≈30 KB) iba con `next/dynamic` y contaba, pero solo se monta al pulsar
// «Editar contenido» (o con `?edit=1`, enlace del personal): pasa a `React.lazy` según la REGLA. La ficha queda en 294 KB (265 inicial + 29 lazy)
// y vuelve al límite general de 300: se quita su excepción. La carga por defecto es la rejilla de unidades; el muro y el calendario siguen contando.
// Zonas de mensajes (ADR-0128, 2026-11-19): `ZoneMessagesClient` (310 bytes con gzip) entra en el JS inicial de todas las rutas. A cambio el
// documento HTML deja de llevar el catálogo de traducciones entero (≈95 KB con gzip), que este script no mide. /tenant/design estaba en el
// borde del redondeo y pasa de 306 a 307 KB: límite 307. /tenant/admin/site sigue en 311.
// Admin course table (ADR 0145, 2026-11-23): the new /tenant/admin/courses route adds modules, and Turbopack regroups the shared chunks again.
// /tenant/admin/site goes from 311.48 to 311.59 KB (+0.1 KB, no course-table code is loaded by that route); rounding takes it to 312. Limit 312.
const ROUTE_LIMITS_KB = { '/tenant/meet/[eventId]': 840, '/tenant/admin/site': 312, '/tenant/design': 307 };
const limitFor = (route) => (process.env.BUNDLE_LIMIT_KB ? LIMIT_KB : ROUTE_LIMITS_KB[route] ?? LIMIT_KB);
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

/**
 * Chunks cargados por `next/dynamic` en esa página (react-loadable-manifest.json por página; puede no existir). Turbopack puede dejar en
 * ese manifiesto entradas cuyo archivo no emitió (visto 2026-11-16 al pasar el editor de contenido de la ficha a `React.lazy`: tres ids
 * huérfanos que ningún chunk del navegador pide). Un archivo que no existe no se descarga: pesa 0 y se avisa, sin abortar la medición.
 */
function loadableFiles(entry) {
  const dir = entry.slice(0, -'/page'.length);
  let m;
  try {
    m = JSON.parse(readFileSync(join(root, 'server', 'app', dir, 'page', 'react-loadable-manifest.json'), 'utf8'));
  } catch {
    return [];
  }
  const files = Object.values(m).flatMap((v) => v.files ?? []);
  const missing = files.filter((f) => !existsSync(join(root, f)));
  if (missing.length) console.warn(`⚠ check-bundle: ${entry} lista en react-loadable-manifest chunks que no existen (no se descargan, cuentan 0): ${missing.join(', ')}`);
  return files.filter((f) => existsSync(join(root, f)));
}

const sumKb = (files) => [...files].filter((f) => f.endsWith('.js')).reduce((sum, f) => sum + gzipKb(f), 0);

const rows = [];
for (const [entry, route] of Object.entries(appPaths)) {
  if (!entry.endsWith('/page')) continue; // solo páginas; los route handlers no sirven JS al cliente
  const files = new Set(build.rootMainFiles);
  for (const f of build.pagesChunkGroupBootstrapParams?.[entry]?.otherChunks ?? []) files.add(f);
  for (const list of Object.values(clientManifest(entry).entryJSFiles ?? {})) for (const f of list) files.add(f);
  const lazy = new Set(loadableFiles(entry).filter((f) => !files.has(f)));
  const initial = sumKb(files);
  const lazyKb = sumKb(lazy);
  rows.push({ route, initial: Math.round(initial), lazy: Math.round(lazyKb), kb: Math.round(initial + lazyKb) });
}
if (!rows.length) {
  console.error('✖ check-bundle: no se midió ninguna ruta (¿cambió el formato del manifest?)');
  process.exit(1);
}
rows.sort((a, b) => b.kb - a.kb);
console.log('total KB = inicial + lazy (gzip)');
for (const r of rows.slice(0, 10)) console.log(`${String(r.kb).padStart(5)} KB  (${r.initial} inicial / ${r.lazy} lazy)  ${r.route}`);
const over = rows.filter((r) => r.kb > limitFor(r.route));
if (over.length) {
  for (const r of over) console.error(`\n✖ Presupuesto superado: ${r.route} ≈ ${r.kb} KB gzip (${r.initial} inicial + ${r.lazy} lazy; límite ${limitFor(r.route)} KB)`);
  process.exit(1);
}
const worst = rows.find((r) => !(r.route in ROUTE_LIMITS_KB)) ?? rows[0] ?? { route: '-', kb: 0 };
const margins = Object.keys(ROUTE_LIMITS_KB).flatMap((route) => rows.filter((r) => r.route === route).map((r) => `${route} ${r.kb}/${limitFor(route)} KB`));
console.log(`\n✔ Presupuesto OK (máximo ${worst.kb} KB en ${worst.route}: ${worst.initial} inicial + ${worst.lazy} lazy; límite ${LIMIT_KB} KB${margins.length ? `; excepciones: ${margins.join(', ')}` : ''})`);
