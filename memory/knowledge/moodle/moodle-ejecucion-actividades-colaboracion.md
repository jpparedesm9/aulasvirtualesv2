---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, ejecucion, colaboracion, forum, wiki, glossary, data]
---

# Ejecución en vivo: actividades de colaboración (Foro, Wiki, Glosario, Base de datos)

> [!info] Método
> **OBSERVADO** = ejecutado en la instancia Moodle 5.0.11 con cursos propios `LIVE_act_forum` y `LIVE_act_collab`, docente `act_teacher` y alumnos `act_s1..s4`, usando la API PHP real de cada módulo (`forum_add_discussion`, `forum_add_new_post`, `mod_wiki_external::new_page/edit_page`, `mod_glossary_external::add_entry`, `mod_data_external::add_entry`) y las CLI oficiales de cron (`admin/cli/scheduled_task.php`, `admin/cli/adhoc_task.php`). **CÓDIGO** = leído, no ejecutado. Formato de [[moodle-huella-datos-por-flujo]]. Scripts: `memory/attachments/moodle-lab/actividades/{20_forum,50_collab}.php`; salidas crudas en `resultados/`. Los conteos globales llevan ruido de otros agentes (se filtra en las tablas).
>
> Teoría previa: [[moodle-mod-forum]], [[moodle-mod-colaboracion-aprendizaje]], [[moodle-eventos-hooks-tareas-cache]].

---

## 1. FORO (forum)

### 1.1 Configuración (OBSERVADO)
Tres foros en `LIVE_act_forum`:

| Foro | `type` | `forcesubscribe` | `trackingtype` | otros |
|---|---|---|---|---|
| FORO_GENERAL | `general` | 2 (suscripción forzada inicial) | 2 (forzado) | `assessed=1` (calificación por *ratings*, media), `scale=5` |
| FORO_QANDA | `qanda` | 0 (opcional) | 1 (opcional) | - |
| FORO_EACHUSER | `eachuser` | 3 (suscripción prohibida) | 1 | `grade_forum=10` (nota del foro completo) |

Huella de crear los 3 foros (0,07 s CPU; 723 lecturas / 72 escrituras): `forum` +3, `course_modules` +3, `context` +3, **`forum_subscriptions` +5** (el foro forzado suscribe a los 5 matriculados en el momento de crear), `grade_items` +2: `FORO_GENERAL rating` (itemnumber 0, grademax 5) y `FORO_EACHUSER whole forum` (itemnumber 1, grademax 10). Es decir, un foro puede tener **dos ítems de calificación independientes**: ratings por mensaje (0) y nota del foro completo (1).

### 1.2 Acciones y huella

| Paso | Acción | Filas / efectos | CPU; consultas r/w |
|---|---|---|---|
| F2 | s1 abre discusión en FORO_GENERAL | `forum_discussions` +1 (`firstpost`, `groupid=-1` = todos los grupos, `timestart/timeend=0`, `pinned=0`), `forum_posts` +1 (`parent=0`, `mailed=0`, `mailnow=0`, `wordcount`, `charcount` precalculados); evento `assessable_uploaded`. **No se creó ninguna adhoc ni `forum_queue`** | 0,03 s; 492 / 4 |
| F3 | s2 responde (`forum_add_new_post`) | `forum_posts` +1 (`parent=<id post inicial>`), `forum_discussions.usermodified/timemodified` actualizados | 0,03 s; 503 / 5 |
| F4 | s2 lee los dos mensajes (`forum_tp_mark_post_read`) | **`forum_read` +2** (`userid`, `forumid`, `discussionid`, `postid`, `firstread`, `lastread`): una fila por mensaje y usuario | 0,02 s; 491 / 2 |
| F5 | Docente puntúa el mensaje de s2 con 4/5 (`core_rating_external::add_rating`) | **`rating` +1** (`component=mod_forum`, `ratingarea=post`, `itemid=<post>`, `scaleid=5`, `rating=4`, `userid`=quien califica, `contextid`), `grade_grades` +… (fila del autor con `rawgrade=4`, `rawgrademax=5` en el ítem "rating"), evento `user_graded` | 0,04 s; 564 / 15 |
| Q1 | Q&A: s1 pregunta (con `mailnow=1`), docente responde | `forum_discussions`/`forum_posts` como arriba; en el post de s1 `mailnow=1` | 0,02 s |
| S1 | s2 se suscribe al foro y a una discusión | `forum_subscriptions` +1 (foro opcional), `forum_discussion_subs` (`preference`=timestamp) ; evento `subscription_created` | 0,02 s |
| D1 | s3 elige digest completo (`forum_set_user_maildigest`) | **`forum_digests` +1** (`userid`, `forum`, `maildigest=1`); `user.maildigest` queda 0 (global) | 0,02 s |

### 1.3 Reglas funcionales observadas
- **Q&A:** el docente respondió a la pregunta de s1. `forum_user_can_see_post` devolvió `true` para s1 (autor de la pregunta) y `false` para s2/s3 (que no han contestado). Tras contestar s3, **seguía `false`**; sólo pasó a `true` cuando se retrasó `created` de su respuesta más que `$CFG->maxeditingtime` (1800 s). Regla real (CÓDIGO + comprobado): un participante sólo ve las demás respuestas cuando ha publicado la suya **y** ésta ya no es editable.
- **eachuser:** después de que s1 abrió su discusión, `forum_user_can_post_discussion` = `false` para s1 y `true` para s2 (una discusión por usuario).
- **Seguimiento de lectura:** `user.trackforums` vale 0 por defecto en los usuarios creados; con `trackforums=1` para s3 el conteo de no leídos fue 2 (los dos mensajes) y para s2 (que los leyó) 0. Las funciones de conteo usan `$USER` (sesión), no un parámetro de usuario.
- **Notas en el gradebook:** el ítem "rating" se alimenta sólo al puntuar; el ítem "whole forum" (nota del foro completo, `grade_forum`) se creó pero **no se ejecutó** una calificación docente de foro completo.

### 1.4 Cron: del mensaje al correo (OBSERVADO)
Estado previo a la cron: 6 posts con `mailed=0` (uno con `mailnow=1`, dos envejecidos 4000 s por SQL para superar `maxeditingtime`); en `task_adhoc` **no había ninguna tarea de foro**.

| Paso | Comando | Resultado |
|---|---|---|
| C1a | `php admin/cli/scheduled_task.php --execute='\mod_forum\task\cron_task'` | 0,085 s, 52 consultas, 25,8 MB. Selecciona posts sin enviar (`mailed=0` y (`mailnow=1` o creados hace > `maxeditingtime` y < 2 días)): encontró **11 posts** (incluye posts de otros agentes del mismo servidor, p. ej. usuario 7), calculó destinatarios (suscripción + digest + lectura) y **encoló 6 adhoc**: 5 `\mod_forum\task\send_user_notifications` (una por usuario con `customdata` = lista de ids de post, p. ej. `["18","19"]`) y 1 `\mod_forum\task\send_user_digests` (`customdata={"servermidnight":...}`). Marca los posts con `mailed=1` y registra "Queued 1 digests, and 5 individual tasks for 11 post mails" |
| C1b | `php admin/cli/adhoc_task.php --execute --classname='\mod_forum\task\send_user_notifications'` | 5 tareas ejecutadas en 0,55 s de pared / 0,31 s CPU de usuario; cada una ~48 consultas y 0,04 s. Crea `notifications` +10, `message_popup_notifications` +7, **`user_private_key` +5** (clave por usuario, presumiblemente para el enlace de darse de baja; CÓDIGO no verificado), `forum_queue` +2 (posts que van al digest), eventos `notification_sent` x10. Con `$CFG->noemailever=true` no sale correo (la salida muestra `debugging()` "Not sending email due to noemailever") |
| C1c | `adhoc_task.php --execute --classname='\mod_forum\task\send_user_digests'` | **"Ran 0 adhoc tasks"**: el digest tiene `nextruntime` = próxima medianoche del servidor (`digesttime`), no se ejecuta hasta entonces |
| C2 | adelantar `nextruntime` por SQL y `--execute --id=617` | 0,19 s CPU, 55 consultas: `forum_queue` -2, `notifications` +1 (un único mensaje con los 2 posts), `user_private_key` +1, `forum_read` +2 (el digest marca como leídos) |

Medidas resumidas: el scheduler de foro cuesta ~0,1 s CPU por pasada para 11 posts; **el coste es lineal en usuarios destinatarios** (una adhoc por usuario). Las adhoc ajenas pendientes (`send_login_notifications` x605) no se tocaron por filtrar por `--classname`.

### 1.5 Hallazgos
- La publicación de un mensaje **no encola nada**: el correo es "pull" por la tarea programada que escanea `forum_posts.mailed`. El retraso mínimo es `maxeditingtime` (30 min) salvo `mailnow`.
- Fan-out: 1 scheduled task -> N adhoc por usuario -> N mensajes (más digest diferido a la hora de digest).
- `forum_read` crece con *mensajes x lectores*; `forum_queue` es una cola temporal de digest (se purga en 7 días, CÓDIGO `cron_task::execute`).
- Capturas: `84-docente-foro-qanda-discusion.jpg`, `85-docente-foro-rating.jpg`.

---

## 2. WIKI

Configuración (OBSERVADO): `wikimode=collaborative`, `firstpagetitle=Portada`, `defaultformat=html`.

| Paso | Acción | Huella (OBSERVADO) |
|---|---|---|
| K1 | Crear wiki | `wiki` +1, `course_modules` +1; **0 subwikis y 0 páginas** (todo es perezoso) |
| K2 | s1 crea la primera página (`mod_wiki_external::new_page`) con `[[Otra página]]` | **`wiki_subwikis` +1** (`groupid=0`, `userid=0`: wiki colaborativo común), `wiki_pages` +1 (`title`, `cachedcontent` con el enlace ya renderizado a `create.php?...action=new`), **`wiki_versions` +2** (versión 0 vacía y versión 1 con el contenido), `wiki_links` +1 (`topageid=0`, `tomissingpage='Otra página'`: enlace a página inexistente), eventos `page_created`+`page_updated`. 0,04 s |
| K3 | s2 edita la misma página (`edit_page`) | `wiki_versions` +1 (versión 2, `userid=s2`; la versión 1 se conserva), `wiki_links` reemplazados (ahora 2: Otra página y Tercera), eventos `page_updated` + `page_locks_deleted`; `wiki_pages.pageviews` no cambia (sólo cuenta la vista de UI). 0,03 s |

Hallazgos: el historial es **una fila de `wiki_versions` por guardado (contenido completo, no diff)**; el contenido renderizado se cachea en `wiki_pages.cachedcontent`; `wiki_locks` (bloqueo de edición por sección) sólo existe mientras alguien edita en UI y se libera al guardar. La API (`edit_page`) no hace control de concurrencia optimista: dos guardados seguidos producen dos versiones y gana el último.

---

## 3. GLOSARIO (glossary)

Configuración: `defaultapproval=0` (las propuestas de alumnos requieren aprobación), `allowduplicatedentries=0`, `usedynalink=1` (autoenlace global), vista `dictionary`, 1 categoría "Conceptos".

| Paso | Acción | Huella (OBSERVADO) |
|---|---|---|
| G1 | Crear glosario + categoría | `glossary` +1, `glossary_categories` +1 (`usedynalink=1`) (el diff global mostró además `grade_items` +1 de la propia creación del curso/ítem del módulo; con `assessed=0` no se esperan notas) |
| G2 | s1 propone "Moodle" con alias "LMS, Aula virtual" y categoría | `glossary_entries` +1 (**`approved=0`**, `concept`, `usedynalink=0`, `casesensitive=0`, `fullmatch=0`: el autoenlace por entrada es 0 aunque el glosario tenga 1), `glossary_alias` +2, `glossary_entries_categories` +1; evento `entry_created` |
| G3 | Docente aprueba (`approved=1` + evento `entry_approved` + reseteo de `concept_cache`) | UPDATE de `glossary_entries.approved/timemodified`; sin filas nuevas |
| G4 | s2 intenta crear el mismo concepto | `moodle_exception`: "This concept already exists. No duplicates allowed in this glossary" (sin escritura) |

Hallazgo: la unicidad de concepto es una **regla de aplicación** (no hay índice único); los alias son filas aparte y el autoenlace usa `concept_cache` (caché por glosario, invalidada al aprobar). Captura: `90-docente-glosario-pendiente.jpg`.

---

## 4. BASE DE DATOS (data)

Configuración: `approval=1`, 2 campos (`text` "Título" obligatorio, `number` "Cantidad"), creados con `data_field_*` (evento `field_created` x2).

| Paso | Acción | Huella (OBSERVADO) |
|---|---|---|
| B1 | Crear actividad y campos | `data` +1, `data_fields` +2 (`type` = subplugin, `param1..param10` genéricos: el significado depende del tipo) |
| B2 | s1 añade registro (`mod_data_external::add_entry`) | `data_records` +1 (`approved=0` por `approval=1`), **`data_content` +2** (una fila por campo: `content`, `content1..4` según tipo), `course_modules_completion` +1 si hay regla de entradas; evento `record_created`. 0,04 s; 524 / 6 |
| B3 | Docente aprueba | UPDATE `data_records.approved=1` (en la UI es `view.php?approve=`) |

Hallazgos: patrón **EAV por campo** (`data_content`), el contenido de entradas ajenas está oculto hasta aprobar; la API exige el valor **JSON-codificado** y el parámetro `subfield` (omitirlo dio "You did not fill out any fields!" porque el campo nunca se asociaba). Captura: `91-docente-bd-registros.jpg`.

---

## Lecciones para la nueva plataforma
1. Mensajería de foro: modelar **evento de dominio -> cola de entrega** (outbox) con *delay* configurable en lugar de escanear por flag `mailed`; conservar la ventana de edición (30 min) como `deliver_after`. Un trabajo por usuario permite reintentos aislados.
2. Dos conceptos de calificación en el foro (ratings por mensaje y nota de foro completo) deben ser **dos fuentes de calificación** distintas con su propio ítem de libro.
3. `forum_read` (usuario x mensaje) explota en volumen: usar *marca de agua* (último leído por discusión) + excepciones, o `read_state` por discusión.
4. Visibilidad Q&A como **regla de política** (`puede ver respuestas ajenas si ya respondió y su respuesta está bloqueada`) testeable de forma aislada; igual `eachuser` (límite por usuario).
5. Wiki: guardar versiones como contenido completo + `cached_html`; definir control de concurrencia (versión esperada) en la API, que Moodle no ofrece.
6. Glosario/BD: restricciones de unicidad con índice (no sólo en código); BD con campos tipados por esquema JSONB en vez de EAV `param1..10`.
7. El estado "pendiente de aprobación" (`approved=0`) es común a glosario, BD y foro moderado: un mecanismo transversal de moderación.

## Rutas clave en el código
- `mod/forum/lib.php` (`forum_add_discussion`, `forum_add_new_post`, `forum_tp_mark_post_read`, `forum_user_can_see_post`, `forum_user_can_post_discussion`, `forum_set_user_maildigest`), `mod/forum/classes/task/{cron_task,send_user_notifications,send_user_digests}.php`, `mod/forum/classes/subscriptions.php`, `rating/classes/external.php`, `rating/lib.php`.
- `mod/wiki/classes/external.php` (`new_page`, `edit_page`), `mod/wiki/locallib.php` (`wiki_save_page`, `wiki_create_page`).
- `mod/glossary/classes/external.php` (`add_entry`), `mod/glossary/classes/local/concept_cache.php`.
- `mod/data/classes/external.php` (`add_entry`), `mod/data/lib.php` (`data_process_submission`, `data_add_record`).
- Scripts: `memory/attachments/moodle-lab/actividades/{20_forum,50_collab}.php`.
