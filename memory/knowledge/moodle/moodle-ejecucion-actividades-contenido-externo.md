---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, ejecucion, scorm, h5p, choice, feedback]
---

# Ejecución en vivo: contenido externo y encuestas (SCORM, H5P, Consulta, Feedback)

> [!info] Método
> **OBSERVADO** = ejecutado en la instancia Moodle 5.0.11 (cursos `LIVE_act_scorm`, `LIVE_act_h5p`, `LIVE_act_choicefb`; usuarios `act_*`). **CÓDIGO** = leído, no ejecutado. Scripts: `memory/attachments/moodle-lab/actividades/{70_scorm,71_h5p,60_choice_feedback}.php`, `ui_tour.js`, paquete `act.zip` y `scorm_pkg/`; salidas en `resultados/`. Formato de [[moodle-huella-datos-por-flujo]]. Teoría previa: [[moodle-mod-contenido-interactivo-externo]], [[moodle-file-api-repositorios-contentbank-h5p]], [[moodle-interoperabilidad-lti-oauth-estandares]].

---

## 1. SCORM 1.2

### 1.1 Paquete generado y subida
Se generó un paquete **SCORM 1.2 mínimo** (`scorm_pkg/imsmanifest.xml` + `sco.html`, `act.zip` de 1414 bytes): un `organization`, un `item` con `adlcp:masteryscore=70` y un SCO que localiza `window.API` subiendo por los `parent`, llama `LMSInitialize`, y con dos botones envía `cmi.core.score.raw` (85 o 40), `lesson_location`, `suspend_data`, `session_time` y una `interaction`, y hace `LMSCommit` + `LMSFinish`. Se subió por la API de archivos (`create_file_from_pathname` a la zona *draft* del usuario admin y creación del módulo con `packagefile=<draftitemid>`, equivalente al selector de archivos del formulario).

### 1.2 Huella de la creación (OBSERVADO; 0,05 s CPU, 601 lecturas / 47 escrituras)

| Tabla | Efecto |
|---|---|
| `scorm` | +1: `version=SCORM_1.2` (autodetectado del manifiesto), `reference=act.zip`, `sha1hash`, `revision=1`, `launch=<id del sco>`, `grademethod`, `whatgrade`, `maxattempt`, `completionstatusrequired=6` |
| `scorm_scoes` | +2: fila de **organización** (`parent=/`, `identifier=ORG1`) y fila del **SCO** (`scormtype=sco`, `launch=sco.html`, `parent=ORG1`, `sortorder`) |
| `scorm_scoes_data` | +3 por SCO: `isvisible`, `parameters`, `masteryscore` (datos estáticos del manifiesto) |
| `files` | `mod_scorm/package/act.zip` (original) y `mod_scorm/content/` con el árbol **descomprimido** (`imsmanifest.xml`, `sco.html`) |
| `grade_items` | +1: con `grademethod=GRADESCOES` (1ª prueba) `grademax=1`; con `GRADEHIGHEST` (definitiva) `grademax=100` |

### 1.3 Tracking: vía PHP (lo que hace `datamodel.php`) y vía navegador

**M2 - `scorm_insert_track()` x10 como alumno s1** (0,06 s CPU; 610 / 21):

| Tabla | Filas |
|---|---|
| `scorm_attempt` | +1 (`userid`, `scormid`, `attempt=1`) |
| `scorm_element` | +9 (**diccionario de nombres de elemento** `cmi.core.lesson_status`, `...score.raw`, ...; se crea la fila la primera vez que aparece el elemento en todo el sitio) |
| `scorm_scoes_value` | +9 (`attemptid`, `scoid`, `elementid`, `value`, `timemodified`): una fila por elemento, **upsert por (attemptid, scoid, elementid)** (el `lesson_status` pasó de `incomplete` a `passed` en la misma fila) |
| `grade_grades` | `finalgrade=85` (nota por `grademethod=highest`) |
| `course_modules_completion` | +1 con `completionstate=1` (regla: estado `passed` o `completed` **y** puntuación >= 70) |
| log | `scoreraw_submitted`, `status_submitted`, `course_module_completion_updated`, `user_graded` |

**M3 - intento 2 con 40 puntos y `failed`:** `scorm_attempt` +1 (`attempt=2`); la nota del libro **permanece en 85** (`whatgrade=HIGHESTATTEMPT`). `scorm_grade_user()` = 85.

**U1 - reproductor real en navegador (alumno s2, Playwright; captura `88-estudiante-scorm-reproductor.jpg`):** se abrió `mod/scorm/view.php`, *Enter*, el SCO encontró `API` en el marco padre y se pulsó "Terminar con 85". Solo se produjeron **2 peticiones `POST mod/scorm/datamodel.php`** (cuerpo con `id, a, sesskey, attempt, scoid` y los `cmi__core__*` con `__` en vez de `.`): 1) en `LMSCommit`: `score.raw/max/min`, `lesson_location` y `lesson_status=not attempted`; 2) en `LMSFinish`: `lesson_status=passed` (calculado por el JS de Moodle al superar el `masteryscore`) y `total_time=00:01:30.00`. Resultado en BD: 12 valores en `scorm_scoes_value` (`x.start.time`, score, location, status, `suspend_data`, y la interacción guardada como `cmi.interactions_0.id/type/student_response/result` con **guion bajo** en el índice), `grade_grades.finalgrade=85`. En la tabla de contenido el SCO muestra "Score: 85".

### 1.4 Hallazgos
- El **tracking SCORM es un EAV normalizado** (`scorm_attempt` -> `scorm_scoes_value` -> `scorm_element`), no el antiguo `scorm_scoes_track` plano. Todo valor es texto; la semántica (estado, nota) la calcula `scorm_grade_user`/`scorm_update_grades` en servidor.
- El modo de calificación determina el propio ítem del libro: `GRADESCOES` cuenta SCOs completados (grademax = nº de SCOs), `GRADEHIGHEST/AVERAGE/SUM` usan la puntuación.
- La API JS corre en el navegador y sólo sincroniza en `Commit`/`Finish` (2 POST en toda la sesión): un cierre brusco pierde datos. El estado "passed" lo deriva el JS del `masteryscore` antes de enviar.
- `sco.html` extraído en `mod_scorm/content`: servir contenido de terceros desde el mismo origen (riesgo XSS) -> en la nueva plataforma usar dominio sandbox separado.

---

## 2. H5P

### 2.1 Qué se pudo hacer sin red (OBSERVADO)
No hay Hub ni red, pero el árbol de código incluye paquetes H5P reales de prueba (`h5p/tests/fixtures/multiple-choice-2-6.h5p`, 736 KB, con todas las librerías empaquetadas). Se creó `h5pactivity` con ese paquete (0,07 s CPU; 586 / 33): `h5pactivity` +1 (`enabletracking=1`, `grademethod=1` mejor intento, `displayoptions=15`, `grade=100`), `files` +4 (`mod_h5pactivity/package/...h5p`), `grade_items` +1 (grademax 100). **Tras la creación `h5p` y `h5p_libraries` seguían en 0 filas**: el paquete se **despliega de forma perezosa en la primera visualización**.

**Primera visualización por el admin (navegador, captura `89-admin-h5p-contenido.jpg`)** disparó la instalación completa, sin red: `h5p_libraries` +12 (H5P.MultiChoice 1.14 `runnable=1` y 11 dependencias: Question, JoubelUI, FontIcons, Transition, EmbeddedJS, Tether, FontAwesome, Drop, H5PEditor.*), `h5p_library_dependencies` +14, `h5p` +1 (contenido: `jsoncontent`, `mainlibraryid`, `pathnamehash`), `h5p_contents_libraries` +12, `h5p_libraries_cachedassets` +9, **`files` +179** (librerías descomprimidas en el *file storage* y ensamblado de CSS/JS en caché). El docente/admin ve "You are in preview mode" (sus visitas no registran intento).

### 2.2 Tracking xAPI (OBSERVADO, vía PHP)
Como alumno s1 se envió con `core_xapi\external\post_statement::execute('mod_h5pactivity', json)` 2 sentencias `completed` (contenido compuesto 2/2 + sub-contenido `?subContentId=111-222-333` 1/1), con actor `account{homePage, name=<userid>}` y `object.id` = IRI generado por `\core_xapi\iri::generate($contextid,'activity')` (un id numérico fue rechazado: "Activity id ... is not a valid IRI"). Huella (0,04 s CPU; 555 / 15):

| Tabla | Efecto |
|---|---|
| `h5pactivity_attempts` | +1: `attempt=1`, `rawscore=2`, `maxscore=2`, `scaled=1`, `duration=25`, `completion=1`, `success=1` |
| `h5pactivity_attempts_results` | +2: una por sentencia, `subcontent=''` / `111-222-333`, `interactiontype` (`compound`, `choice`) |
| `grade_grades` | `finalgrade=100` (mejor intento) |
| log | `mod_h5pactivity\event\statement_received` x2, `user_graded` |

### 2.3 Qué NO se ejecutó
- No se interactuó con el contenido H5P en el navegador como alumno (el JS de H5P envía las sentencias xAPI al servicio `core_xapi_statement_post`); se simuló el mismo POST por API.
- Hub (catálogo de tipos de contenido), edición de contenido H5P y el Content Bank requieren red/UI adicional: sin ejecutar.

### 2.4 Hallazgos
- H5P es en Moodle un **sistema aparte** (`h5p*` tablas, librerías con versión mayor/menor, dependencias y activos cacheados) que se instala al primer uso; el coste del primer render es alto (12 librerías, 179 ficheros).
- El seguimiento es el estándar **xAPI** con validación de actor = usuario de sesión; `h5pactivity` calcula nota/intentos desde `attempts`/`results`.

---

## 3. CONSULTA (choice)

Configuración: 3 opciones (Rojo, Verde, Azul), `limitanswers=1` con `maxanswers=1` por opción, `publish=1` (nombres visibles), `allowupdate=1`, finalización al elegir.

| Paso | Huella (OBSERVADO) |
|---|---|
| H1 crear | `choice` +1, `choice_options` +3 (`text`, `maxanswers`) |
| H2 s1 vota "Rojo" (`submit_choice_response`) | `choice_answers` +1 (`choiceid`, `userid`, `optionid`, `timemodified`), `course_modules_completion` +1 (`state=1`), eventos `answer_created` + `course_module_completion_updated`. 0,07 s CPU |
| H3 s2 intenta "Rojo" (cupo 1 lleno) | `moodle_exception`: "One or more of the options you have selected have already been filled"; **cero escrituras** |
| H4 s1 cambia a "Verde" | eventos `answer_deleted` + `answer_created`: la fila anterior se **borra** y se inserta otra (el id pasó de 1 a 2): sin historial de cambios de voto |

Captura de resultados del docente: `92-docente-choice-resultados.jpg`. Hallazgo: el control de cupo es **comprobación de aplicación** (contar respuestas por opción) sin restricción en BD; en alta concurrencia dos alumnos pueden exceder el cupo (CÓDIGO: lectura-luego-inserción sin bloqueo; no se probó concurrencia).

---

## 4. FEEDBACK (encuesta)

Configuración: anónimo (`anonymous=1`), `multiple_submit=0`, 3 ítems creados con el generador (`multichoice`, `numeric`, `textfield`), estadísticas públicas.

| Paso | Huella (OBSERVADO) |
|---|---|
| Q1 crear | `feedback` +1, `feedback_item` +3 (`typ`, `position`, `required`, `presentation` con formato interno propio, p. ej. `r>>>>>a\|b\|c`) |
| Q2 s1 contesta (`launch_feedback` + `process_page`) | `feedback_completed` +1, `feedback_value` +3 (una por ítem: `item`, `value`; el valor del multichoice es el **índice** elegido, 1), `course_modules_completion` +1, eventos `response_submitted` + completion. Se usa tabla temporal `feedback_completedtmp` durante el flujo multipágina (vacía al terminar). 0,05 s CPU; 539 / 12 |
| Q3 s1 repite | `moodle_exception` "You have already submitted this feedback." sin escrituras |

> [!warning] "Anónimo" no es anónimo en BD
> `feedback_completed` quedó con **`userid=<id real del alumno>` y `anonymous_response=1`** (OBSERVADO; CÓDIGO `classes/completion.php` ~L455-461: `$record->userid = $this->userid; $record->anonymous_response = $this->feedback->anonymous`). El anonimato es sólo de **presentación** (los informes ocultan el nombre si `anonymous_response=1`); cualquiera con acceso a BD (o a un backup con datos de usuario) puede reidentificar. Captura de análisis: `93-docente-feedback-analisis.jpg`.

---

## Lecciones para la nueva plataforma
1. **SCORM/xAPI**: tabla de intentos + valores clave/valor por (intento, SCO, elemento) con diccionario de elementos es un buen modelo; derivar estado/nota en servidor (no confiar en el JS) y soportar `Commit` periódico y `sendBeacon` al cerrar. Servir paquetes desde un origen aislado.
2. Considerar **xAPI como bus único** de tracking (H5P, SCORM 2004, vídeo) con un endpoint de sentencias validado (actor = sesión) y proyección a tablas de intentos/resultados.
3. H5P: desplegar librerías **una vez por sitio** (almacenamiento de objetos + versión), con instalación en tiempo de despliegue (no en la primera visita de un usuario) y con coste conocido.
4. Encuestas anónimas: si se promete anonimato, **no guardar el userid** (guardar sólo un token de "ya respondió" separado de la respuesta) o cifrarlo; no basta una marca de presentación.
5. Cupos (choice/limits): garantizarlos con restricción transaccional (`SELECT ... FOR UPDATE`, contador o constraint) y no sólo en código; decidir si el cambio de voto conserva historial.
6. Dejar el modo de calificación (`grademethod`/`whatgrade`) como estrategia explícita porque cambia incluso el máximo del ítem del libro.

## Rutas clave en el código
- `mod/scorm/datamodel.php`, `mod/scorm/locallib.php` (`scorm_insert_track`, `scorm_grade_user`, `scorm_get_last_attempt`), `mod/scorm/lib.php`, `mod/scorm/datamodels/scorm_12lib.js.php`, `mod/scorm/classes/` (parseo de manifiesto en `locallib.php::scorm_parse`).
- `mod/h5pactivity/classes/xapi/handler.php`, `mod/h5pactivity/classes/local/{attempt,manager}.php`, `lib/xapi/classes/external/post_statement.php`, `lib/xapi/classes/iri.php`, `h5p/classes/{helper,player,core,framework}.php`.
- `mod/choice/lib.php` (`choice_user_submit_response`), `mod/choice/classes/external.php`.
- `mod/feedback/classes/completion.php` (`save_response`), `mod/feedback/classes/external.php` (`launch_feedback`, `process_page`), `mod/feedback/item/*`.
- Scripts: `memory/attachments/moodle-lab/actividades/{70_scorm,71_h5p,60_choice_feedback}.php`, `ui_tour.js`.
