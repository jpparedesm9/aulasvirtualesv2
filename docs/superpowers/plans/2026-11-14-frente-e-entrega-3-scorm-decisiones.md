# Frente E, entrega 3 (SCORM): decisiones tomadas durante la ejecución

Plan: `docs/superpowers/plans/2026-11-14-frente-e-entrega-3-scorm.md` · spec: `docs/superpowers/specs/2026-11-14-frente-e-entrega-3-scorm-diseno.md` · ADR-0117.

Ejecución por subagentes (2026-11-14): 14 tareas, cada una con su revisión. Al final, una revisión de toda la rama en dos mitades (backend con infraestructura, y Worker con frontend), una ola de arreglos y una re-revisión. Aquí quedan las decisiones que tomó el coordinador en nombre del usuario, en el orden en que se tomaron, con lo que cuestan si son erróneas. Rango: `27c93d61..a68310c5` (más este documento).

## Antes de la Tarea 1 (pre-flight)

- **R1:** `scorm_sco.href` puede ser NULL en FOLDER y en un ASSET sin inicio; es obligatorio en SCO. Coste: ninguno.
- **R2:** se quitan `?`/`#` antes de comprobar el href contra los archivos del `.zip`; `LaunchPaths.join(href, parameters)` vive en el lector. Coste: ninguno.
- **R3:** `markReady` actualiza o inserta los módulos por `identifier` y conserva sus id, para que el seguimiento restaurado siga enlazado; pone `unzipped_bytes` a cero antes de recontar. Coste: algo más de SQL.
- **R4:** un reemplazo es `is_current=false AND superseded_at IS NULL`; `requeueAll` nunca vuelve vigente un paquete reemplazado. Coste: ninguno.
- **R5:** al subir con el vigente en UNAVAILABLE, PROCESSING o FAILED, el anterior deja de ser vigente en la misma transacción. Coste: ninguno.
- **R6:** variante en lote de `attemptsWithTracks` y campos `lastActivityAt` y `finished` en `AttemptTracks`. Coste: una firma más.
- **R7:** las copias pendientes de `localStorage` se envían antes del lanzamiento, y el `init` usa el `cmi`/`seq` del lanzamiento. Coste: un viaje más al abrir.
- **R8:** el reproductor añade a `lib/scorm/{api,types,hooks}.ts` el lanzamiento, el commit y `LaunchView`. Coste: ninguno.
- **R9:** el humo de la contenedora usa GET y no `-I`. Coste: ninguno.
- **R10:** solo en `/api/dev/scorm/**` (perfiles `dev`/`test`) se quita `X-Frame-Options` y se pone el `frame-ancestors` del origen firmado. Coste: ninguno.
- **R11:** la aplicación valida 256 KiB del JSON compacto; el CHECK de la base es un respaldo de 384 KiB. Coste: el respaldo es más laxo que la regla.
- **R12:** las pruebas del informe incluyen `LaunchControllerTest` y `TrackControllerTest`. Coste: ninguno.
- **R13:** se mantiene el 404 para una persona no visible al borrar intentos, como en el cuestionario. Coste: ninguno.
- **R14:** el predicado `LIVE` pasa a una constante pública de `material` (`LiveSql.LIVE`), compartida por `quiz` y `scorm`. Una prueba compara el `protocol.ts` del Worker con el del frontend. Coste: tocar `QuizGradeQueries`.
- **R15:** contrato de `%XX`. El href se decodifica una vez en UTF-8 estricto, con hexadecimal ASCII estricto (`+` no es espacio y un `%` mal formado no se abre). Después se rechazan `..`, los segmentos vacíos y `\`. El lector y el Worker usan la misma regla. Coste: un archivo con `%` en el nombre se enlaza como `%25`.

## Durante las tareas

- **Tarea 3:** en la ronda de arreglos entran los menores `contains("2004")`, NFC, `printable` en los mensajes y la prueba de `xml:base`. Coste: ninguno.
- **Tarea 4:** en la ronda entran la ficha del reclamo (V57 editada en su sitio), capturar `Throwable` con tope de 3 reclamos, limpiar los temporales viejos y limpiar el prefijo con `assetId` nulo. Coste: ninguno.
- **Tarea 5:** sus cuatro menores pasan a la ola final. El `.zip` huérfano se arregló ahí; los demás quedaron como diferidos. Coste: ninguno.
- **Tarea 6:** nueve resoluciones de ambigüedad:
  - escalas de los umbrales (maestría 0–100; los demás 0–1);
  - valores nulos que no se escriben;
  - modo y crédito (revisión y vista previa sin crédito; vista previa = `browse`);
  - regla de `entry`;
  - formato de `total_time`;
  - `parse` devuelve −1;
  - un vocabulario desconocido da UNKNOWN;
  - orden de `accepted`.
  Coste: ninguno.
- **Tarea 6:** en la ronda entran los menores baratos: escala 7 directa, `Locale.ROOT`, todas las claves gestionadas probadas y sin nulos en `launchCmi`. Coste: ninguno.
- **Tarea 7:** `AttemptTracks` se amplía con campos al final. `AulaOrigin` da `http` solo a `localhost` y `*.localhost`; esto contradecía la restricción global y se corrigió (ver abajo). `contentOrigin` sale de `content-base-url`, la vista previa no crea filas y el estado por módulo sale de `normalize`. Coste: ninguno.
- **Tarea 7:** se acepta la dependencia `scorm → identity` (`UserAccounts`) para el nombre del estudiante. Coste si es errónea: pasar el nombre por `enrollment`.
- **Tarea 7:** los módulos sobrantes de un reproceso se aplazan, porque el mismo `.zip` da los mismos `identifier`. Coste: nodos de más en el índice si cambia el lector.
- **Tarea 7:** `127.0.0.1` va por `http`, como dice la restricción global; la instrucción anterior del coordinador estaba mal. Coste: ninguno.
- **Tarea 7:** guardar se rechaza también con la ventana NOT_OPEN, porque antes de abrir no hay lanzamiento posible. Coste: ninguno.
- **Tarea 7:** en la ronda entran `exp` canónico, reintento con `newAttempt=false`, dos lecturas en vez de tres y la restricción leída desde `PSQLException`. Coste: ninguno.
- **Tarea 8:** el calificador pide una sola consulta por lote con varios ítems. Se añade `attemptsWithTracks(itemIds, userIds)` multi-ítem, que comparte SQL y mapeo. Coste: una firma más.
- **Tarea 9:** `/people` devuelve `{items, nextCursor}` con `limit` de 1 a 100, como el cuestionario. Coste: ninguno.
- **Tarea 10:** resoluciones de la orden:
  - la CSP con `frame-ancestors` se añade después de leer la caché y nunca se guarda;
  - a la caché solo van respuestas 200 completas y sin cookies;
  - el token admite los caracteres `[A-Za-z0-9._-]`;
  - el `seq` del puente parte del recibido y suma 1.
  Coste: ninguno.
- **Tarea 10:** el glob de `wrangler` es `**/generated/*.html` con `fallthrough: false`, porque el de la brief rompía el `dry-run`. Coste: ninguno.
- **Tarea 10:** en la ruta de desarrollo, el cortafuegos de Spring responde 400 a `..`, `//`, `%2F`, `%5C`, `%00` y `%25`; se acepta 400 o 404. Coste: ninguno.
- **Tarea 10:** la ruta de desarrollo no admite `Range`. Coste: un vídeo largo tarda más en la e2e.
- **Tarea 10:** en la ronda entran reconstruir la contenedora antes de desplegar, la excepción del token solo en dev/test con HEAD, cancelar el cuerpo en HEAD y tratar como ausente una clave solo con espacios. Coste: ninguno.
- **Tarea 11:** el estudiante con el paquete no disponible ve «El contenido SCORM no está disponible». El personal ve «Paquete no disponible: vuelve a subirlo». Coste: ninguno.
- **Tarea 11:** `/tenant/design` sube 1 KB, porque comparte trozos con la página del curso. Coste: 1 KB.
- **Tarea 12:** resoluciones de la orden:
  - la copia local guarda también `courseId` e `itemId`;
  - el relevo se desecha después de quitar el iframe;
  - aviso con reintento si el contenido no carga en unos 20 s;
  - con un `BroadcastChannel` por intento, la pestaña vieja pasa a solo lectura.
  Coste: ninguno.
- **Tarea 12:** tras un 409 de secuencia vieja se recarga el módulo con `init`, no con `navigate`, que entraba en bucle. Coste: ninguno.
- **Tarea 12:** el `title` del iframe es el título de la actividad. Coste: ninguno.
- **Tarea 12:** el reproductor va a pantalla completa sin `AppShell`, como `/learn`. Coste: ninguno.
- **Tarea 12:** en la ronda entran validar `contentOrigin`, el comentario sobre la carrera, retirar los oyentes al desmontar y declarar `LaunchMode` una sola vez. Coste: ninguno.
- **Tarea 12:** se usa `history.replaceState` en vez de `router.replace` para quitar `newAttempt` de la URL. Coste: ninguno.

## Revisión final

- **División:** la revisión final se dividió en dos revisores en paralelo, cada uno con los contratos de la otra mitad, porque el diff pesaba 1,5 MB. Coste: un problema entre las dos mitades podría escaparse.
- **Ola de arreglos:** incluyó los 19 hallazgos de `final-fix-findings.md`:
  - el humo de §47 con token vigente;
  - el `.zip` huérfano;
  - el orden de bloqueos;
  - los archivos de R2 sobrantes;
  - los intentos sobre un paquete FAILED;
  - la cuota al completar la subida;
  - el tope del commit;
  - la prueba entre instituciones;
  - `platform-app` sin `SCORM_*`;
  - vaciar al pasar a segundo plano;
  - la copia local de otra instancia;
  - el aula al día tras salir;
  - la sesión caída;
  - las pruebas del Worker en `make check` y antes de desplegar;
  - MIME ampliado y HTML sin `charset` forzado;
  - la subida que no se aborta al cambiar de pestaña;
  - la documentación del cierre de pestaña y del almacenamiento compartido.
  Coste: una ola más grande.
- **Aplazados:** el inicio del SCO que falta dentro de la contenedora y la pantalla completa en iPhone. Coste: una página en blanco rara.
- **Aparcado:** tras un 409, la copia local más nueva de la misma instancia sobrevive y podría reenviarse en la siguiente visita. Solo ocurre si otra pestaña o dispositivo ganó con la misma secuencia y la pestaña se cerró sin otro commit. El arreglo, de una línea, queda en el backlog. Coste: en ese caso raro, el avance perdedor podría pisar al ganador.

## Lo que no se verificó

- No hay prueba determinista del orden de bloqueos al borrar el ítem.
- El humo de §47 con token vigente se simuló contra `handler.ts`, no contra el Worker real.
- Tras la ola final no se corrieron `make check` completo ni la e2e. La e2e completa se corrió en la Tarea 14: 124 de 126, con 2 fallas ajenas que pasan solas.
