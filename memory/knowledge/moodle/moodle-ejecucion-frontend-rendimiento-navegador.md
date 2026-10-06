---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, ejecucion, ux]
---

# Rendimiento de frontend en navegador real (Moodle 5.0.11)

> [!info] Alcance
> Medición con **Chromium real** (Playwright, CDP) sobre la instancia viva descrita en [[moodle-laboratorio-ejecucion-real]] (nginx + php-fpm, `debug=0`, conexiones PG persistentes: variante "V2" de [[moodle-prueba-carga-capacidad]]). 13 páginas, 5 perfiles de red/CPU, curso 2 con **1 506 matriculados** (datos de la prueba de carga) y sólo 6 actividades. Complementa [[moodle-ux-temas-navegacion]], [[moodle-frontend-i18n-privacidad]] y [[moodle-rendimiento-cache-modinfo-reuso]]. Accesibilidad en [[moodle-ejecucion-accesibilidad-wcag]]; responsive e interacción del editor en [[moodle-ejecucion-responsive-editor-reactivo]].

## Método (observado)

| Elemento | Valor |
|---|---|
| Script | `memory/attachments/moodle-lab/ux/perf.js` (resultados `perf-base.json`, `perf-identity.json`, `perf-nginxgz.json`) |
| Métricas | TTFB, DCL y load (Navigation Timing), FCP y LCP (PerformanceObserver), CLS; peticiones/bytes con eventos CDP `Network.*` (`encodedDataLength` = bytes en red, `dataReceived` = bytes descomprimidos) |
| Caché fría | contexto nuevo (caché HTTP vacía, sesión por `storageState`); **mediana de 3 ejecuciones** |
| Caché caliente | misma página cargada dos veces, se mide la segunda |
| Red móvil | "4G": 9 Mbps ↓/↑, RTT 85 ms (latencia por sentido) + CPU ×4. "Slow 4G": 1,6 Mbps ↓ / 750 kbps ↑, RTT 150 ms + CPU ×4 |
| Sin gzip | cabecera `Accept-Encoding: identity` (no se puede apagar `gzip` de nginx: está a nivel `http` y un segundo `gzip off` duplicaría la directiva) |
| Estado del docente | la edición se guarda en la **sesión del servidor** (`$USER->editing`): "Curso docente (edición)" se midió con `edit=on`; calificador y participantes se midieron después y por tanto **con edición activada** (comparables entre sí, no con la columna sin edición) |
| Máquina | 4 vCPU compartidas con otros 2 agentes; los tiempos absolutos de escritorio (localhost, sin latencia) son optimistas: **vale la relación entre páginas y perfiles** |

> [!warning] Incidencia del laboratorio
> Durante la sesión el login web falló de forma intermitente ("Invalid login", `user_login_failed reason 3` = `AUTH_LOGIN_FAILED`) mientras `login/token.php` y la autenticación por CLI con las mismas credenciales funcionaban. En el código ese motivo se devuelve también cuando `validate_login_token()` no coincide con el token guardado en sesión (`lib/moodlelib.php::authenticate_user_login`, `lib/classes/session/manager.php::validate_login_token`). Coincidió con otros agentes cambiando variantes (`ablation.php`: sesiones Redis/ficheros). Los scripts reintentan el login. Lección: el token de login anti‑CSRF hace que **cualquier fallo de persistencia de sesión se manifieste como "contraseña incorrecta"**; la nueva plataforma debe distinguir causas en el log (no al cliente).

## 1. Resultados: caché fría, sin limitación (ms)

| Página | TTFB | FCP=LCP | DCL | load | Peticiones | Transferido KB | Descomprimido KB | AJAX `service.php` |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Login (anónimo) | 20 | 188 | 166 | 486 | 18 | 1 310 | 5 419 | 1 |
| Dashboard alumno | 101 | 292 | 242 | 603 | 28 | 1 338 | 5 621 | 3 |
| Curso (alumno) | 62 | 244 | 226 | 552 | 29 | 1 346 | 5 600 | 2 |
| Quiz: intento | 67 | 244 | 232 | 1070 | 33 | 4 345 | 19 945 | 2 |
| Foro (lista de debates) | 108 | 308 | 283 | 631 | 85 | 2 222 | 8 564 | 3 |
| Dashboard docente | 110 | 316 | 292 | 632 | 30 | 1 337 | 5 696 | 4 |
| Curso docente (sin edición) | 83 | 280 | 256 | 596 | 26 | 1 311 | 5 574 | 3 |
| Curso docente (edición) | 102 | 320 | 304 | 658 | 35 | 1 390 | 5 868 | 4 |
| Calificador (1 506 matriculados) | 163 | 348 | 340 | 684 | 33 | 1 805 | 6 284 | 6 |
| Participantes | 131 | 340 | 316 | 671 | 23 | 1 343 | 5 713 | 4 |
| Admin: plugins | 319 | 716 | 773 | 773 | 108 | 1 451 | 5 991 | 1 |
| Admin: búsqueda | 167 | 340 | 320 | 646 | 17 | 1 326 | 5 630 | 1 |
| Admin: usuarios | 191 | 388 | 405 | 738 | 22 | 1 365 | 5 899 | 1 |

Lectura (observado):

- **FCP = LCP en todas las páginas** (190-430 ms; `admin-plugins` 716 ms): el primer pintado ya contiene el elemento mayor porque la página llega renderizada desde el servidor (PHP + Mustache); no hay *skeleton* ni hidratación visible. Es la gran ventaja de Moodle frente a una SPA.
- **TTFB es el componente variable**: 20 ms (login) → 60-110 ms (dashboard, curso) → 130-210 ms (participantes, calificador, admin) → **320 ms `admin/plugins.php`** (411 imágenes, 6 130 nodos DOM, 108 peticiones).
- **FCP − TTFB ≈ 200 ms constantes**: coste de CSS bloqueante (1 MB descomprimido) y del JS síncrono del `<head>`.
- **CLS bajo** (dashboard 0,049; dashboard docente 0,041; resto < 0,01).
- La **transferencia es casi constante, ~1,3 MB por página** (5,4-5,9 MB descomprimidos) y no depende de la página, sino del *shell* (ver §3). Excepciones: quiz 4,3 MB (§4), foro 2,2 MB (editor TinyMCE), calificador 1,8 MB (JSON de usuarios).

## 2. Red móvil y CPU lenta; caché caliente

| Página | Caché caliente: load (ms) | Peticiones HTTP/ KB red | 4G+CPU×4 frío: FCP | 4G+CPU×4 frío: load | 4G+CPU×4 caliente: FCP | 4G+CPU×4 caliente: load | Slow 4G+CPU×4 frío: FCP | Slow 4G frío: load |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Login (anónimo) | 62 | 17 / 7 | 1044 | 2658 | 292 | 283 | 2544 | 8350 |
| Dashboard alumno | 144 | 22 / 34 | 1056 | 2704 | 392 | 456 | 2588 | 8341 |
| Curso (alumno) | 115 | 21 / 34 | 1040 | 2668 | 316 | 338 | 2596 | 8305 |
| Quiz: intento | 457 | 27 / 33 | 1068 | 6535 | 312 | 1005 | 2548 | 24310 |
| Foro (lista de debates) | 158 | 62 / 48 | 1020 | 2743 | 352 | 608 | 2584 | 8500 |
| Dashboard docente | 185 | 26 / 780 | 1052 | 2718 | 340 | 445 | 2600 | 8454 |
| Curso docente (sin edición) | 124 | 20 / 24 | 1068 | 2707 | 312 | 338 | 2576 | 8396 |
| Curso docente (edición) | 176 | 29 / 61 | 1108 | 2843 | 368 | 570 | 2680 | 8608 |
| Calificador (1 506 matriculados) | 258 | 25 / 485 | 1100 | 2766 | 404 | 506 | 2576 | 8426 |
| Participantes | 238 | 20 / 51 | 1140 | 2865 | 388 | 525 | 2616 | 8416 |
| Admin: plugins | 466 | 107 / 47 | 1748 | 4382 | 640 | 1267 | 2928 | 9692 |
| Admin: búsqueda | 229 | 16 / 35 | 1212 | 2912 | 400 | 438 | 2600 | 8335 |
| Admin: usuarios | 390 | 20 / 56 | 1160 | 2961 | 416 | 804 | 2712 | 8630 |

- **4G + CPU ×4**: FCP ≈ **1,05 s** y load ≈ **2,7 s** en cualquier página "normal"; ×3,5-5 respecto a escritorio (el cuello pasa a ser **parseo/ejecución de 4,2 MB de JS y 1 MB de CSS**, no el ancho de banda: a 9 Mbps los 1,3 MB cuestan ~1,2 s).
- **Slow 4G + CPU ×4**: FCP 2,5-2,9 s, load **≈ 8,3 s**; el quiz llega a **24,3 s** de load.
- **Caché caliente**: load 60-260 ms (4G+CPU×4: 280-570 ms). El diseño con `revision` en la URL y `Cache-Control: public, max-age=7776000, immutable` (JS AMD, CSS, fuentes; leído y verificado con `curl -I`) funciona: el segundo acceso transfiere sólo HTML + AJAX (24-60 KB). Dos excepciones en caliente: calificador (485 KB, el JSON de usuarios no se cachea) y **dashboard docente (780 KB: se vuelve a descargar el bundle AMD completo, §4)**.
- Tras un despliegue (cambio de `jsrev`/`themerev`) **todos los usuarios vuelven a la fila "frío"**: 1,3 MB por usuario y sesión.

## 3. De qué se compone el peso

| Página | JS (n · KB red · KB desc.) | CSS | Fuentes | Imágenes | XHR/fetch | HTML |
|---|---|---|---|---|---|---|
| Login (anónimo) | 7 · 935 · 4 173 | 2 · 170 · 1 031 | 1 · 155 · 155 | 0 | 7 · 43 · 41 | 1 · 7 · 19 |
| Dashboard alumno | 7 · 935 · 4 173 | 2 · 170 · 1 031 | 1 · 155 · 155 | 5 · 4 · 6 | 10 · 48 · 45 | 1 · 26 · 211 |
| Curso (alumno) | 7 · 935 · 4 173 | 2 · 170 · 1 031 | 1 · 155 · 155 | 5 · 6 · 9 | 10 · 56 · 53 | 1 · 23 · 178 |
| Quiz: intento | 15 · 3 942 · 18 566 | 2 · 170 · 1 031 | 1 · 155 · 155 | 2 · 2 · 3 | 11 · 52 · 49 | 1 · 22 · 141 |
| Foro (lista de debates) | 38 · 1 700 · 6 628 | 7 · 229 · 1 436 | 2 · 180 · 179 | 7 · 5 · 5 | 29 · 70 · 62 | 1 · 37 · 253 |
| Dashboard docente | 9 · 956 · 4 244 | 3 · 171 · 1 036 | 1 · 155 · 155 | 6 · 5 · 9 | 10 · 19 · 16 | 1 · 30 · 237 |
| Curso docente (sin edición) | 7 · 935 · 4 173 | 2 · 170 · 1 031 | 1 · 155 · 155 | 6 · 6 · 9 | 6 · 21 · 19 | 1 · 24 · 186 |
| Curso docente (edición) | 9 · 956 · 4 244 | 3 · 171 · 1 036 | 2 · 180 · 179 | 10 · 11 · 16 | 7 · 28 · 26 | 1 · 43 · 366 |
| Calificador (1 506 matriculados) | 9 · 956 · 4 244 | 3 · 171 · 1 036 | 1 · 155 · 155 | 5 · 4 · 5 | 14 · 482 · 477 | 1 · 37 · 368 |
| Participantes | 9 · 956 · 4 244 | 3 · 171 · 1 036 | 1 · 155 · 155 | 2 · 0 · 0 | 7 · 28 · 26 | 1 · 33 · 253 |
| Admin: plugins | 7 · 935 · 4 173 | 2 · 170 · 1 031 | 1 · 155 · 155 | 92 · 113 · 125 | 5 · 37 · 35 | 1 · 42 · 473 |
| Admin: búsqueda | 7 · 935 · 4 173 | 2 · 170 · 1 031 | 1 · 155 · 155 | 1 · 0 · 0 | 5 · 37 · 35 | 1 · 29 · 236 |
| Admin: usuarios | 9 · 950 · 4 228 | 3 · 172 · 1 039 | 1 · 155 · 155 | 2 · 0 · 0 | 6 · 37 · 36 | 1 · 51 · 442 |

Desglose del *shell* común (login, observado con `Content-Encoding`):

| Recurso | Red (KB) | Descomprimido (KB) | Nota |
|---|---:|---:|---|
| `lib/requirejs.php/<rev>/core/first.js` | 766 | 3 675 | **todos** los módulos AMD de core y plugins en un único fichero (`core_requirejs::find_all_amd_modules()`); 71 % del JS y 57 % de la red |
| `theme/styles.php/boost/<rev>/all` | 173 | 1 053 | CSS Bootstrap + Boost + plugins (sin *tree shaking*); bloquea el render |
| `fa-solid-900.woff2` | 159 | 158 | Font Awesome completo (ya comprimido) |
| `yui_combo.php?rollup/3.18.1/yui-moodlesimple-min.js` | 84 | 272 | **YUI 3** todavía cargado en 5.0 (legado) |
| `lib/javascript.php/<rev>/lib/polyfills/polyfill.js` | 61 | 200 | polyfills para navegadores antiguos |
| jQuery 3.7.1 + jQuery UI + `jquery-private` | 31 + ~30 | 88 + ~110 | jQuery sigue siendo dependencia del núcleo |
| HTML | 7-51 | 19-473 | dashboard 216 KB, admin plugins 473 KB descomprimidos |

Otras páginas añaden: foro → TinyMCE (`tinymce.min.js` 160 KB red, tema `silver` 146 KB, `codemirror-lazy.js` 218 KB, `editor` CSS 34 KB) aunque el usuario aún no haya abierto el editor (≈ 0,56 MB en red, 1,9 MB descomprimidos); calificador → `gradereport_grader_get_users_in_report` = **454 KB de JSON sin comprimir** (1 506 usuarios).

## 4. Hallazgo: el bundle AMD se descarga varias veces

`lib/requirejs.php` en modo producción (`rev > 0`) responde **a cualquier módulo no `-lazy` con el combo completo** (leído en `lib/requirejs.php`: "Here we respond to the request by returning ALL amd modules"). El navegador cachea por URL; si RequireJS pide módulos con URL distinta antes de que termine `first.js`, cada URL descarga **otra copia de 3,67 MB (766 KB gzip)**. Observado:

| Caso | Peticiones al combo | Coste |
|---|---:|---|
| Login, dashboard, cursos, admin | 1 | 766 KB |
| **Quiz: intento** (`core/first.js`, `core_form/events.js`, `core/scroll_manager.js`, `core_question/question_engine.js`, `core_form/changechecker.js`) | **5** | **3,8 MB red / 18,4 MB descomprimidos**; load 1,07 s (escritorio), 6,5 s (4G), **24,3 s (Slow 4G)** |
| Dashboard docente, caché caliente (`core/templates.js`) | 1 extra | 766 KB pese a caché caliente |

Con `curl` se verificó que `requirejs.php/<rev>/core_form/events.js`, `core/scroll_manager.js`, `core/ajax.js`... devuelven **el mismo cuerpo de 3 674 864 bytes**. Es la mayor ineficiencia de carga medida.

## 5. Con y sin gzip

Estado inicial (observado con `nginx -T` y cabeceras): `gzip on;` a nivel `http` con **`gzip_types` por defecto** (sólo `text/html`). Aun así JS y CSS llegan con `Content-Encoding: gzip` porque **los comprime PHP** (`min_enable_zlib_compression()` → `zlib.output_compression` en `lib/configonlylib.php`, usado por `javascript.php`, `requirejs.php`, `styles.php`, `yui_combo.php`). No se comprimen: **JSON de `service.php`**, fuentes woff2 (ya comprimidas), imágenes.

**A) Sin ninguna compresión (`Accept-Encoding: identity`)**

| Página | Red sin gzip (KB) | Red actual (KB) | load 4G+CPU×4 sin gzip | load 4G+CPU×4 actual | FCP 4G sin gzip | FCP 4G actual |
|---|---:|---:|---:|---:|---:|---:|
| Login (anónimo) | 5 432 | 1 310 | 6435 | 2658 | 2104 | 1044 |
| Dashboard alumno | 5 641 | 1 338 | 6670 | 2704 | 2264 | 1056 |
| Curso (alumno) | 5 615 | 1 346 | 6556 | 2668 | 2220 | 1040 |
| Quiz: intento | 19 979 | 4 345 | 21009 | 6535 | 2164 | 1068 |
| Foro (lista de debates) | 8 606 | 2 222 | 6770 | 2743 | 2308 | 1020 |
| Dashboard docente | 5 743 | 1 337 | 6693 | 2718 | 2304 | 1052 |
| Curso docente (sin edición) | 5 623 | 1 311 | 6599 | 2707 | 2192 | 1068 |
| Curso docente (edición) | 5 927 | 1 390 | 6917 | 2843 | 2428 | 1108 |
| Calificador (1 506 matriculados) | 6 338 | 1 805 | 6800 | 2766 | 2380 | 1100 |
| Participantes | 5 763 | 1 343 | 6686 | 2865 | 2244 | 1140 |
| Admin: plugins | 6 045 | 1 451 | 8437 | 4382 | 3192 | 1748 |
| Admin: búsqueda | 5 643 | 1 326 | 6721 | 2912 | 2372 | 1212 |
| Admin: usuarios | 5 913 | 1 365 | 7073 | 2961 | 2516 | 1160 |

Sin compresión la red pasa de 1,3 a 5,4-5,9 MB (×4,2), el FCP en 4G de 1,05 a 2,2 s y el load de 2,7 a 6,4-7,1 s (quiz: 6,5 → 21 s). En escritorio local casi no se nota (localhost), de ahí que "funcionara" en pruebas.

**B) nginx con `gzip_types` ampliado** (fichero temporal `/etc/nginx/conf.d/gzip.conf`: `gzip_types application/json application/javascript text/css text/javascript image/svg+xml; gzip_comp_level 5; gzip_min_length 512; gzip_vary on;`, **revertido y recargado al terminar**; `conf.d/` vuelve a contener sólo `moodle.conf`)

| Página | XHR KB actual | XHR KB con `gzip_types` | Red total actual | Red total con `gzip_types` | load frío actual | load frío con `gzip_types` |
|---|---:|---:|---:|---:|---:|---:|
| Login (anónimo) | 43 | 10 | 1 310 | 1 276 | 486 | 524 |
| Dashboard alumno | 48 | 12 | 1 338 | 1 299 | 603 | 612 |
| Curso (alumno) | 56 | 13 | 1 346 | 1 297 | 552 | 599 |
| Quiz: intento | 52 | 13 | 4 345 | 4 301 | 1070 | 1101 |
| Foro (lista de debates) | 70 | 22 | 2 222 | 2 168 | 631 | 624 |
| Dashboard docente | 19 | 8 | 1 337 | 1 320 | 632 | 658 |
| Curso docente (sin edición) | 21 | 6 | 1 311 | 1 291 | 596 | 606 |
| Curso docente (edición) | 28 | 7 | 1 390 | 1 359 | 658 | 622 |
| Calificador (1 506 matriculados) | 482 | 31 | 1 805 | 1 345 | 684 | 371 |
| Participantes | 28 | 7 | 1 343 | 1 316 | 671 | 666 |
| Admin: plugins | 37 | 8 | 1 451 | 1 413 | 773 | 673 |
| Admin: búsqueda | 37 | 8 | 1 326 | 1 292 | 646 | 691 |
| Admin: usuarios | 37 | 8 | 1 365 | 1 326 | 738 | 754 |

Ganancia pequeña por página (30-45 KB de JSON) salvo el **calificador: 482 → 31 KB y load 684 → 371 ms (-46 %)**. JS/CSS no mejoran (ya iban comprimidos por PHP; nginx no recomprime respuestas con `Content-Encoding`). Estimación con `gzip -6/-9/xz` sobre `first.js` (3 675 KB): gzip6 764 KB (lo servido), gzip9 761 KB, xz 583 KB → **Brotli ≈ 15-25 % menos que gzip** (no se pudo medir: sin `ngx_brotli` ni CLI brotli en el entorno).

## 6. Peticiones AJAX reales (`lib/ajax/service.php`)

Extraídas del cuerpo `POST` (`methodname`) en carga fría y caliente:

| Página | Llamadas `lib/ajax/service.php` (métodos `core_*`/otros) observadas |
|---|---|
| Login (anónimo) | `media_videojs_get_language` |
| Dashboard alumno | `block_recentlyaccesseditems_get_recent_items`, `core_calendar_get_action_events_by_timesort`, `core_message_get_unsent_message`, `media_videojs_get_language` |
| Curso (alumno) | `core_courseformat_get_state`, `core_message_get_unsent_message`, `media_videojs_get_language` |
| Quiz: intento | `core_courseformat_get_state`, `core_message_get_unsent_message`, `media_videojs_get_language` |
| Foro (lista de debates) | `core_courseformat_get_state`, `core_message_get_unsent_message`, `tiny_autosave_resume_session`, `media_videojs_get_language` |
| Dashboard docente | `media_videojs_get_language`, `block_recentlyaccesseditems_get_recent_items`, `core_calendar_get_action_events_by_timesort`, `core_message_get_unsent_message` |
| Curso docente (sin edición) | `media_videojs_get_language`, `core_courseformat_get_state`, `core_message_get_unsent_message` |
| Curso docente (edición) | `media_videojs_get_language`, `core_courseformat_get_state`, `core_message_get_unsent_message`, `core_courseformat_file_handlers` |
| Calificador (1 506 matriculados) | `media_videojs_get_language`, `core_courseformat_get_state`, `core_message_get_unsent_message`, `gradereport_grader_get_users_in_report`, `core_courseformat_file_handlers`, `core_grades_get_gradeitems` |
| Participantes | `core_courseformat_get_state`, `media_videojs_get_language`, `core_message_get_unsent_message`, `core_courseformat_file_handlers` |
| Admin: plugins | `core_message_get_unsent_message`, `media_videojs_get_language` |
| Admin: búsqueda | `core_message_get_unsent_message`, `media_videojs_get_language` |
| Admin: usuarios | `core_message_get_unsent_message`, `media_videojs_get_language` |

- Moodle 5.0 dispara **1-6 llamadas al cargar** (muy pocas; el grueso es HTML renderizado en servidor). En caliente algunas cambian o desaparecen (hipótesis, no verificada en el código: caché de cadenas/estado en el cliente).
- **Ruido en todas las páginas**: `core_message_get_unsent_message` (mensaje sin enviar del *drawer* de mensajería) y `media_videojs_get_language` (carga el idioma del reproductor aunque la página no tenga vídeo).
- `core_courseformat_get_state` reconstruye el estado completo del curso para el **editor reactivo** incluso para alumnos y en el quiz (el índice del curso lateral lo usa). 3,9 KB en este curso (6 actividades); crece linealmente (ver [[moodle-ejecucion-responsive-editor-reactivo]]).
- El dashboard 5.0 **no** lanza `core_course_get_enrolled_courses_by_timeline_classification` (ya no trae "Course overview" por defecto): sólo `block_recentlyaccesseditems_get_recent_items` y `core_calendar_get_action_events_by_timesort` (bloques Timeline/Calendar/Recientes).
- El calificador pide `gradereport_grader_get_users_in_report` (**453 KB** para 1 506 usuarios, sin paginación en el cliente) y `core_grades_get_gradeitems`.
- Las llamadas van **de una en una** (un `POST` por método): `service.php` admite lotes pero el *shell* no los agrupa.

## 7. Diagnóstico: qué pesa

| # | Causa | Evidencia | Impacto |
|---|---|---|---|
| 1 | Un único bundle AMD con **todos los plugins** (3,67 MB) | `first.js` 766 KB red, 71 % del JS | Mayor coste de arranque en móvil (hipótesis: el FCP sube de 0,29 a 1,05 s sólo al aplicar CPU ×4 + 4G; no se separó parseo de red) |
| 2 | El combo se sirve a **cualquier URL de módulo** y se duplica | Quiz: 5 copias, 24 s en Slow 4G | Caso peor: páginas con módulos pedidos antes de que acabe `first.js` |
| 3 | CSS monolítico de 1 MB bloqueante | 173 KB red, 1 053 KB desc. | Retrasa el primer pintado en todos los perfiles |
| 4 | YUI 3 + jQuery + polyfills aún en el *shell* | ~600 KB desc. | Deuda del legado |
| 5 | JSON no comprimido y sin paginar en servidor | Calificador 454 KB | Lineal con nº de usuarios |
| 6 | Editor TinyMCE precargado en el foro | ~0,56 MB red / 1,9 MB desc. | Se paga aunque no se escriba |
| 7 | Páginas admin con cientos de imágenes/nodos | 411 `img`, 108 peticiones, 6 130 nodos | TTFB 320 ms, DCL 770 ms |
| 8 | Caché frío tras cada despliegue (`rev` global) | 1,3 MB/usuario | Picos tras actualizar |

Lo que funciona bien: HTML renderizado en servidor (FCP temprano), `immutable` + revisión, CLS bajo, pocas llamadas AJAX.

## Lecciones para la nueva plataforma

- **Presupuesto de rendimiento explícito** (p. ej. ≤ 300 KB JS gz y ≤ 60 KB CSS gz en la ruta crítica; LCP < 2,5 s en "4G + CPU ×4" medido en CI con Playwright/Lighthouse). Moodle: 935 KB JS + 173 KB CSS y 2,7 s de load en ese perfil.
- Next.js: **división de código por ruta** (App Router) y *React Server Components*/SSR para conservar el FCP temprano de Moodle sin el bundle monolítico; los módulos de cada actividad (quiz, foro) se cargan **sólo en su ruta**.
- **Una URL = un módulo**: nunca servir el mismo bundle bajo URLs distintas (cache-bust y duplicados, §4). Nombres con *hash* de contenido (`/_next/static/chunks/<hash>.js`) en lugar de una `revision` global que invalida todo en cada despliegue.
- Compresión en el borde: **Brotli** para estáticos precomprimidos y gzip/Brotli para **JSON de la API** (`application/json`); en Moodle el JSON de 454 KB viajaba sin comprimir.
- Listados grandes (calificador, participantes) con **paginación/virtualización en servidor** (`GET /courses/{id}/gradebook?cursor=`); no entregar todos los usuarios de un curso de 1 500 en una llamada.
- Editor de texto enriquecido (TipTap/Lexical) **cargado bajo demanda** al enfocar el campo, no al renderizar la página.
- Agrupar las llamadas iniciales en una (BFF `/api/page-state`) o precargarlas en el SSR; evitar peticiones "de cortesía" (`get_unsent_message`, idioma del reproductor).
- Cabeceras: `Cache-Control: public, max-age=31536000, immutable` para estáticos con hash; `no-store` sólo en HTML autenticado; `103 Early Hints`/`preload` para CSS y fuentes críticas; `font-display: swap` y subconjunto de iconos (SVG sprite/Lucide en vez de Font Awesome completo, 159 KB).
- Medir **por sesión real** (Web Vitals: LCP, INP, CLS) y alertar si el p75 móvil supera el presupuesto.

## Rutas clave en el código

- `lib/requirejs.php` (combo completo para cualquier módulo no `-lazy`; `$lazysuffix = "-lazy.js"`; caché en `$CFG->localcachedir/requirejs/<sha1(rev)>`), `lib/classes/requirejs.php` (`find_all_amd_modules`, `find_one_amd_module`).
- `lib/configonlylib.php::min_enable_zlib_compression()`, `lib/jslib.php::js_send_cached`, `lib/csslib.php::css_send_cached_css` (compresión y `Cache-Control: immutable` por PHP).
- `theme/styles.php`, `theme/yui_combo.php`, `theme/font.php`, `lib/javascript.php` (rutas de estáticos con `slasharguments`).
- `lib/ajax/service.php`, `lib/ajax/service-nologin.php` (endpoint AJAX único; cuerpo = array de `{index, methodname, args}`).
- `course/format/classes/external/get_state.php` y `course/format/classes/output/local/state/` (`core_courseformat_get_state`), `grade/report/grader/classes/external/get_users_in_report.php`, `lib/editor/tiny/loader.php`.
- `lib/amd/src/ajax.js`, `lib/amd/src/first.js`, `theme/boost/amd/src/drawers.js` (carga y *drawers*).
- Datos y scripts: `memory/attachments/moodle-lab/ux/perf.js`, `perf-*.json`, `perf-*.log`.
