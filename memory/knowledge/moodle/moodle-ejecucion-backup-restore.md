---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, ejecucion, backup]
---

# Moodle 5.0.11 en ejecución — Backup y restore medidos de verdad

> [!info] Alcance
> Complementa la lectura de código de [[moodle-backup-restore-copia-cursos]] (no se repite allí lo ya dicho) con **experimentos reales** sobre la instancia del laboratorio ([[moodle-laboratorio-ejecucion-real]]). Copia, reset, papelera y borrado: [[moodle-ejecucion-copia-reset-borrado]]. Reutilización/rendimiento: [[moodle-rendimiento-cache-modinfo-reuso]]; huella de datos por flujo: [[moodle-huella-datos-por-flujo]]; carga y cron: [[moodle-prueba-carga-capacidad]], [[moodle-cron-colas-observado]].
> Convención: **[obs]** = observado en la instancia; **[cód]** = leído en el código. Los scripts están en `memory/attachments/moodle-lab/backup/` (ver `README.md` de esa carpeta).

## 1. Entorno y método

| Dato | Valor [obs] |
|---|---|
| Curso origen | id 2 `DEMO101`: 1 506 matrículas, 1 quiz (10 slots, **2 301 intentos**, 23 002 `question_attempts`, 66 697 `question_attempt_steps`, 45 996 `step_data`), 1 assign (483 notas), 1 foro, 1 page, 2 resources; sin eventos de calendario ni finalización |
| Máquina | 4 vCPU, 16 GB, PHP 8.3.6 CLI, PostgreSQL local (misma máquina), **otros agentes usando la BD en paralelo** → los tiempos de pared incluyen contención (la CPU propia se da aparte) |
| Ajustes backup (BD) | `backup_general_users=1`, `logs=0`, `histories=0` (historial de notas **no** se exporta), `enableasyncbackup=1`, `backup_auto_active=0` |
| Método | `backup_controller`/`restore_controller` invocados desde scripts CLI (`bk_backup.php`, `bk_restore.php`); el restore ejecuta el plan **task a task** para cronometrar y volcar `backup_ids_temp` antes de que el último step lo destruya |
| Cursos creados | `LIVE_bk_full` (45), `LIVE_bk_fullc` (149), `LIVE_bk_copy_nodata` (148); el resto se borró |

> [!warning] El curso 2 no se puede restaurar tal cual (hallazgo 1)
> El *seed* del laboratorio (`mkq.php`) puso las 8 preguntas **directamente bajo la categoría `top`** del quiz (`question_categories.parent=0`) y, además, dos `question_bank_entries` (ids 1 y 2) cuya `questioncategoryid=1` **no existe**. Backup funciona; **restore falla** con `null value in column "questioncategoryid" of relation "mdl_question_bank_entries" violates not-null constraint`. Causa **[cód]** `restore_stepslib.php` ~L5240-5300: `process_question_category()` solo inserta categorías con `parent` no vacío; la `top` la crea el restore del módulo; `process_question()` usa `get_new_parentid('question_category')` → `NULL`. Para seguir se parchó el XML (`bk_patch_qbank.py`: mover las entradas a una categoría hija `Default for …`). Lección: **el motor de restore asume invariantes que la BD no impone** (no hay FKs).

## 2. Backup por CLI (curso 2)

### 2.1 Tiempos, memoria y tamaño [obs]

| Escenario | Plan | `execute_plan` (pared) | CPU usuario+sistema | Mem. pico PHP / RSS | `.mbz` | XML descomprimido | Ficheros |
|---|---|---|---|---|---|---|---|
| Sin datos de usuario (`users=0`) | 0,09 s | **0,42 s** | 0,5 s | 52,5 MB / 90 MB | **23 418 B** | 174 KB (tar) / 464 KB en disco | 86 |
| Con usuarios (1 506 usuarios, 2 301 intentos) | 0,08 s | **106 s** | 31,9 + 15,2 s = 47 s | 66,5 MB / 102 MB | **1 251 967 B** | **53 072 384 B** (50,6 MiB) | 106 |
| Curso 45 (restaurado, con grupos/finalización/eventos), sin usuarios | 0,09 s | 0,33 s | 0,5 s | 44,5 MB / 82 MB | 24 957 B | — | — |
| Curso 45 con usuarios | 0,08 s | 97,6–99 s | 44 s | 66,5 MB / 102 MB | 1 219 846 B | ≈ 53 MB | — |

- **Memoria plana**: el backup es *streaming* (XML escrito a disco por `backup_nested_element`); +14 MB entre sin/con usuarios aunque el XML pase de 0,5 MB a 53 MB.
- La pared (106 s) es ~2,2× la CPU (47 s): el resto es espera de BD (consultas por fila: `set_source_table` por intento/paso, 5 niveles anidados).
- **Compresión extrema**: `.mbz` = 2,4 % del XML (el XML es muy repetitivo). Para transporte el tamaño es irrelevante; el coste es el XML temporal en disco (`moodledata/temp/backup/<id>/`, ~51 MB).
- **Formato real del contenedor [obs]**: el `.mbz` de 5.0.11 es **tar.gz** (no zip): `file` → `gzip compressed data`; contiene `.ARCHIVE_INDEX` (lista `ruta  tipo  tamaño  mtime`) y `moodle_backup.log`.

### 2.2 Estructura real y tamaños (users=1)

| Fichero [obs] | Bytes | Con `users=0` | Nodos principales |
|---|---:|---:|---|
| `activities/quiz_6/quiz.xml` | **48 050 575** (90,5 %) | 8 526 | 2 301 `<attempt>`, 2 301 `<question_usage>`, 23 002 `<question_attempt>`, **66 697 `<step>`**, 45 996 `<variable>` (step_data), 10 `<question_instance>`+`<question_reference>`, 483 `<grade>` → **≈ 20,9 KB por intento** |
| `users.xml` | 2 582 366 | *no existe* | 1 506 `<user>` (≈ 1,7 KB), 1 817 `<preference>`; **sin contraseña** (0 `<password>`) |
| `gradebook.xml` | 455 040 | 1 964 | 3 `<grade_item>`, 1 categoría, 483 `<grade_grade>` (los de usuarios solo con `users=1`) |
| `activities/assign_1/grades.xml` | 453 876 | 1 283 | 484 `<grade_grade>` (de `grade_items`/`grade_grades` del módulo) |
| `activities/quiz_6/grades.xml` | 450 405 | 1 285 | 484 |
| `course/enrolments.xml` | 400 806 | 3 921 | 3 `<enrol>` (manual, guest, self), 1 506 `<enrolment>` |
| `course/roles.xml` | 394 010 | — | 1 506 `<assignment>` |
| `course/inforef.xml` | 63 849 | — | lista de `userref` (1 506 ids) |
| `activities/*/inforef.xml` | ≈ 20 KB (quiz, assign) | 265 B | `userref`, `grade_itemref`, `question_categoryref` |
| `questions.xml` | 22 625 | 22 625 | 1 categoría, 8 `question_bank_entry`, 8 versions, 16 answers (**no depende de usuarios**) |
| `moodle_backup.xml` | 9 020 | 9 020 | manifiesto + 40 settings (nivel root/section/activity) |
| `files.xml` | 4 489 | 4 489 | 12 `<file>` (incluye entradas `.`); contenido en `files/xx/<sha1>` (4 ficheros reales) |
| `course/course.xml` | 5 062 | 5 062 | 1 curso, plugins de formato |
| `groups.xml`, `completion.xml`, `roles.xml`, `outcomes.xml`, `scales.xml`, `badges.xml`, `grade_history.xml` | < 1,7 KB | = | vacíos (esqueletos) en el curso 2 |
| 6 actividades × 12 ficheros (`module.xml`, `<mod>.xml`, `grades.xml`, `completion.xml`, `calendar.xml`, `comments.xml`, `competencies.xml`, `filters.xml`, `grade_history.xml`, `grading.xml`, `roles.xml`, `xapistate.xml`, `inforef.xml`) | ≈ 0,1–3 KB | = | un fichero por *concern* aunque esté vacío |

**Con `users=0` desaparecen** (diferencia de 106−86 = 20 ficheros): `users.xml`, `*/roles.xml` con asignaciones, las filas de usuario en `grades.xml`/`gradebook.xml`, `completions` por usuario, todos los intentos del quiz, las matrículas por usuario (**se conservan los métodos de matriculación `<enrol>`**), y los `inforef/userref`. **No desaparecen**: grupos y agrupamientos (definición), preguntas, `grade_items`, criterios de finalización, eventos de curso/actividad no-acción.

> [!tip] Convenciones del XML [obs]
> - `$@NULL@$` es el marcador de NULL (`<availability>$@NULL@$</availability>`); las cadenas vacías son `<idnumber></idnumber>`.
> - **Los IDs del XML son los del origen** (`<course id="2" contextid="11">`, `<activity id="1" moduleid="6">`, `<grade_item id="2">`); todo cruce se hace por esos IDs y se remapea al restaurar.
> - Enlaces internos y `availability` se escriben con IDs de origen (`"cm":180`, `"id":614`) y se reescriben en restore (§3.4).
> - Nombres de directorio de actividad: `activities/<modname>_<cmid>/`; secciones: `sections/section_<id>/`.

### 2.3 Fragmentos recortados de los XML clave [obs]

`moodle_backup.xml` (cabecera y manifiesto):
```xml
<moodle_backup><information>
  <name>backup.mbz</name><moodle_version>2025041411</moodle_version>
  <moodle_release>5.0.11 (Build: 20261005)</moodle_release>
  <backup_version>2025041400</backup_version><backup_release>5.0</backup_release>
  <original_wwwroot>http://localhost:8080</original_wwwroot>
  <original_course_id>2</original_course_id><original_course_format>topics</original_course_format>
  <details><detail backup_id="f53bf8c7…"><type>course</type><format>moodle2</format><mode>10</mode><execution>1</execution></detail></details>
  <contents><activities><activity><moduleid>3</moduleid><sectionid>1</sectionid><modulename>resource</modulename>
     <title>Small files</title><directory>activities/resource_3</directory></activity> … </activities>
  <sections>…</sections></contents>
  <settings><setting><level>root</level><name>users</name><value>1</value></setting> … </settings>
```
`course/course.xml` (recorte): `<course id="2" contextid="11"><shortname>DEMO101</shortname><fullname>Curso Demo 101</fullname><summary>…</summary> … <plugin_format_topics_course>…`

`sections/section_2/section.xml`: `<section id="2"><number>1</number><name>$@NULL@$</name><sequence>1,2,4,6</sequence><visible>1</visible><availabilityjson>$@NULL@$</availabilityjson><component>$@NULL@$</component>…`

`activities/quiz_6/module.xml`: `<module id="6" version="2025041401"><modulename>quiz</modulename><sectionid>2</sectionid><sectionnumber>1</sectionnumber><added>1791300780</added><visible>1</visible><completion>0</completion><availability>$@NULL@$</availability>…<tags></tags></module>`

`questions.xml` (jerarquía banco → entrada → versión → pregunta → plugin de tipo):
```xml
<question_categories><question_category id="3"><name>top</name><contextid>31</contextid><contextlevel>70</contextlevel>
 <contextinstanceid>6</contextinstanceid><parent>0</parent>
 <question_bank_entries><question_bank_entry id="3"><questioncategoryid>3</questioncategoryid><ownerid>2</ownerid><nextversion>2</nextversion>
  <question_version><question_versions id="3"><version>1</version><status>ready</status>
   <questions><question id="3"><name>TF 1</name><qtype>truefalse</qtype><defaultmark>1.0000000</defaultmark>…
     <plugin_qtype_truefalse_question><answers><answer id="6"><answertext>True</answertext><fraction>1.0000000</fraction>…
     <truefalse id="2"><trueanswer>6</trueanswer><falseanswer>7</falseanswer>…
     <plugin_qbank_comment_question>…<plugin_qbank_customfields_question>…
```
`activities/quiz_6/quiz.xml` (con usuarios): instancia + slots que apuntan al banco **por `questionbankentryid`** y luego los intentos anidados:
```xml
<activity id="1" moduleid="6" modulename="quiz" contextid="31"><quiz id="1"><name>Cuestionario Demo</name>…<sumgrades>16.00000</sumgrades><grade>10.00000</grade>…
 <question_instances><question_instance id="1"><slot>1</slot><page>1</page><maxmark>1.0000000</maxmark>
   <question_reference id="1"><usingcontextid>31</usingcontextid><component>mod_quiz</component><questionarea>slot</questionarea>
     <questionbankentryid>1</questionbankentryid><version>$@NULL@$</version></question_reference></question_instance>…
 <attempts><attempt id="440"><userid>67</userid><attemptnum>3</attemptnum><uniqueid>440</uniqueid><layout>1,0,2,0,…</layout><state>finished</state>
  <timestart>1791302162</timestart><sumgrades>4.00000</sumgrades>
  <question_usage id="440"><component>mod_quiz</component><preferredbehaviour>deferredfeedback</preferredbehaviour><question_attempts>
   <question_attempt id="4383"><slot>1</slot><behaviour>deferredfeedback</behaviour><questionid>1</questionid>…<responsesummary>True</responsesummary>
    <steps><step id="10964"><sequencenumber>0</sequencenumber><state>todo</state>…<response></response></step>
          <step id="11311"><sequencenumber>1</sequencenumber><state>complete</state>…<response><variable><name>answer</name><value>1</value></variable></response></step>
          <step id="14594"><sequencenumber>2</sequencenumber><state>gradedright</state><fraction>1.0000000</fraction>…
```
`users.xml`: `<user id="2" contextid="5"><username>admin</username><email>…</email><auth>manual</auth><firstname>Admin</firstname>…<timezone>99</timezone>…<custom_fields></custom_fields><tags></tags><preferences><preference id="5"><name>core_message_migrate_data</name><value>1</value></preference>…</preferences><roles><role_overrides></role_overrides><role_assignments></role_assignments></roles></user>` (el usuario trae sus preferencias, campos personalizados y etiquetas; **no hay hash de contraseña**).

`course/enrolments.xml`: `<enrols><enrol id="1"><enrol>manual</enrol><status>0</status>…<roleid>5</roleid><customint1>1</customint1>…<user_enrolments><enrolment id="1"><status>0</status><userid>3</userid><timestart>0</timestart>…` · `course/roles.xml`: `<assignment id="1"><roleid>5</roleid><userid>3</userid><modifierid>2</modifierid><component></component><itemid>0</itemid>…`

`gradebook.xml` / `activities/assign_1/grades.xml`: `<grade_categories><grade_category id="1"><parent>$@NULL@$</parent><depth>1</depth><path>/1/</path><aggregation>13</aggregation>…` y `<grade_items><grade_item id="2"><itemname>Assignment 1</itemname><itemtype>mod</itemtype><itemmodule>assign</itemmodule><iteminstance>1</iteminstance><grademax>100.00000</grademax>…<grade_grades><grade_grade id="3"><userid>7</userid><rawgrade>…<finalgrade>…`

`files.xml`: `<file id="8"><contenthash>1b7a9880…</contenthash><contextid>14</contextid><component>mod_resource</component><filearea>content</filearea><itemid>0</itemid><filepath>/</filepath><filename>resource1.txt</filename><filesize>32</filesize><mimetype>text/plain</mimetype>…<userid>$@NULL@$</userid>…`

Con el curso enriquecido (`bk_enrich.php`, curso 45):
- `course/calendar.xml` solo trae eventos `course`/`group`: `<event id="93"><name>Evento manual de curso</name><courseid>45</courseid><eventtype>course</eventtype><timestart>1791563747</timestart><timeduration>3600</timeduration>…`
- `activities/quiz_180/calendar.xml` trae **solo el evento `open`** (ver §3.5).
- `activities/page_176/module.xml`: `<availability>{"op":"&amp;","c":[{"type":"completion","cm":180,"e":1},{"type":"date","d":"&gt;=","t":1791218147}],"showc":[true,true]}</availability>`; `sections/section_189/section.xml`: `<availabilityjson>{"op":"&amp;","c":[{"type":"grade","id":614,"min":50}],"showc":[false]}</availabilityjson>`.
- `completion.xml`: `<course_completion><course_completion_criteria id="44"><criteriatype>4</criteriatype><module>page</module><moduleinstance>176</moduleinstance>…<course_completion_crit_completions>` (con usuarios) y `activities/page_176/completion.xml`: `<completions><completion id="169"><userid>2</userid><completionstate>1</completionstate>…`.
- `groups.xml`: `<groups><group id="25"><name>Grupo A</name>…<group_members><group_member id="27"><userid>2</userid>…` (los miembros solo con usuarios; la definición del grupo se exporta siempre).

### 2.4 Lo que NO está en el paquete por defecto [obs/cód]
Logs (`backup_general_logs=0`, `logs.xml` vacío), **historial de calificaciones** (`histories=0`: `grade_grades_history` de 4 030 filas en origen → 0 en el paquete), contraseñas, `user_lastaccess`, `block_recentlyaccesseditems` (854 filas en origen), mensajes y notificaciones, sesiones. Eventos de calendario de tipo **acción** (§3.5). Ver ajustes `backup_general_*` en [[moodle-catalogo-ajustes-admin]].

## 3. Restore medido

### 3.1 Tiempos [obs]

| Restore | Modo | Pared total | CPU usuario | Consultas SQL | Mem. pico | Notas |
|---|---|---:|---:|---:|---|---|
| `c2p_u0` (sin datos, curso 2 parcheado) | curso nuevo | **0,57 s** | 0,4 s | 1 067 | 46 MB | `restore_root_task` 0,13 s |
| `c2p_u1` (con 1 506 usuarios + 2 301 intentos) | curso nuevo | **515 s** (8 m 35 s) | 54,7 s | **403 546** | 56 MB / 109 MB RSS | `restore_quiz_activity_task` **489 s (95 %)**, `restore_course_task` 14,7 s (usuarios/matrículas/roles/grupos), `restore_root_task` 3,4 s, `restore_assign_activity_task` 2,3 s, gradebook 1,35 s |
| `rich2p_u1` (curso 45 + finalización) | curso nuevo | **455 s** | — | 395 379 | 58 MB | quiz 434 s, course_task 11,8 s |
| `c2p_u1` otra vez (curso 153) | curso nuevo | 484 s | — | 399 651 | 56 MB | variación ±6 % por contención |
| `rich2_u0` sin datos | curso nuevo | 0,73 s | — | 1 115 | 46 MB | |
| `rich2_u0` | **existente, añadir** (`EXISTING_ADDING`) | 0,56 s | — | 1 055 | 46 MB | |
| `rich2_u0` | **existente, borrar antes** (`EXISTING_DELETING`) | 1,12 s | — | 1 091 | 50 MB | |

- **El restore NO es streaming de BD**: ~**175 consultas por intento** (≈ 6 por `question_attempt_step`): un `INSERT` por fila + un `SELECT`/`INSERT` en `backup_ids_temp` por cada elemento. Con 66 697 pasos son 400 k consultas → 0,2 s por intento. El tiempo de pared (515 s) es 9,4× la CPU de PHP (55 s): latencia de BD y contención.
- El **tiempo de precheck** (`execute_precheck`) fue 2,4–3,4 s con 1 506 usuarios (empareja usuarios por username/email/id).
- Memoria plana (56–58 MB) igual que el backup.

### 3.2 `backup_ids_temp`: el mapa viejo → nuevo [obs]

> [!note] Es una **tabla temporal de sesión**
> `mdl_backup_ids_temp` y `mdl_backup_files_temp` se crean con `$dbman->create_temp_table()` (**[cód]** `backup_controller_dbops.class.php` L139-182): son `TEMPORARY TABLE` de PostgreSQL, **invisibles desde otra conexión**; `psql` externo da `relation "mdl_backup_ids_temp" does not exist`. Solo se pudo capturar **desde el mismo proceso**, ejecutando los steps manualmente y volcando antes de `restore_drop_and_clean_temp_stuff` (`bk_restore.php`, opción 5.ª). Si el proceso muere se pierde el mapa; el restore **no es reanudable**.

Mapa capturado en el restore con usuarios (`98 884` filas = 66 697 steps + 23 002 question_attempts + …):

| `itemname` | filas | con `newitemid` | distinto del original | Ejemplos (viejo→nuevo) |
|---|---:|---:|---:|---|
| `question_attempt_step` | 66 697 | 66 697 | 66 697 | — |
| `question_attempt` | 23 002 | 23 002 | 23 002 | 23015→69301 |
| `quiz_attempt` | 2 301 | 2 301 | 2 301 | 1→2309, 2→2353 |
| `question_usage` | 2 301 | 2 301 | 2 301 | 2306→6937 |
| `grade_grades` | 1 449 | 1 449 | 1 449 | 2195→5895 |
| `user` | 1 506 | 1 506 | **0** | 2→2, 3→3 (**mismo ID**: restore en el mismo sitio) |
| `userref` | 1 506 | 0 | — | solo marca "usuario referenciado" |
| `course_module` | 6 | 6 | 6 | 1→139, 2→176, 3→137 |
| `grade_item` | 3 | 3 | 3 | 1→613, 2→614, 3→1307 |
| `question` / `question_bank_entry` / `question_versions` | 8 | 8 | 8 | pregunta 3→46; entry 3→50 |
| `question_category` | 2 | 2 | 2 | 3→42, 99→21 (id 99 = categoría añadida por el parche) |
| `course` | 1 | 1 | 1 | 2→45 |
| `course_section`, `quiz`, `assign`, `page`, `forum`, `forum_discussion`, `forum_post`, `question_answer` | 1–16 | = | todos | — |
| `context` | 8 | 8 | 7 | curso, módulos, banco |
| `role` | 2 | 2 | **0** | 3→3, 5→5 (roles de sistema se casan por shortname/archetype) |
| `enrol` | 3 | 2 | 3 | guest→0 (no se re-crea) |
| `fileref`, `roleref`, `grade_itemref`, `question_categoryref` | 2–6 | 0 | — | referencias de `inforef.xml` |

Regla observada: **todo ID de contenido cambia; usuarios y roles de sistema se reutilizan** (en un restore en otro sitio se crearían o emparejarían por `username`/`email`/`idnumber`, ver §3.6). Cada fila del mapa se consulta por (`backupid`,`itemname`,`itemid`) con índice único; **un `itemid` vacío provoca error SQL en PostgreSQL** (§3.7, hallazgo 3).

### 3.3 Qué se re-crea, qué se pierde: conteos antes/después (curso 2 → curso 45, restore con usuarios) [obs]

| Concepto (tabla) | Origen (curso 2) | Restaurado | Observación |
|---|---:|---:|---|
| `course_modules` / `course_sections` / `enrol` | 6 / 2 / 3 | 6 / 2 / 3 | IDs nuevos |
| `quiz_attempts` / `question_usages` / `question_attempts` / `question_attempt_steps` | 2 301 / 2 301 / 23 002 / 66 697 | **igual** | todos los IDs nuevos |
| `quiz_grades`, `grade_grades` (3 ítems) | 483, 1 449 | 483, 1 449 | |
| `user_enrolments`, `role_assignments` | 1 506, 1 506 | 1 506, 1 506 | mismas personas |
| `question_bank_entries` / `question_versions` / `question_references` / `quiz_slots` | 8 / 8 / 10 / 10 | 8 / 8 / 10 / 10 | pero ver "referencias colgantes" abajo |
| `files` (en contextos del curso) | 8 | 6 | los `.` (directorios) se re-crean aparte |
| `grade_grades_history` | **4 030** | **966** | **no se exporta (histories=0)**: el historial empieza de nuevo (las 966 filas son ruido de la propia restauración) |
| `grade_items_history` | 9 | 5 | idem |
| `logstore_standard_log` (courseid) | **63 688** | **3 022** | los logs no viajan; las 3 022 filas son **eventos generados por el restore** (≈ 1 506 `user_enrolment_created` + 1 506 `role_assigned` + 10 propios) |
| `user_lastaccess` | 602 | 0 | |
| `block_recentlyaccesseditems` / `block_recent_activity` | 854 / 6 | 0 / 0 | |
| `grade_settings` | 0 | 1 | se crea al restaurar |
| `question_categories` | 1 (la `top`) | 2 | `top` + `Default for …` por el parche |
| `event` (curso 45 enriquecido: 5) | 5 | **2** | los 3 eventos de *acción* (quiz cierra, assign vence/revisión) **no se restauran**; los re-crea una tarea ad hoc (§3.5) |

**Curso enriquecido (45 → 149), con usuarios** [obs]: `course_completion_criteria` 1/1, `course_completions` 3/3, `course_modules_completion` 13/13, `groups` 2/2, `groupings` 1/1, `groups_members` 11/11, `forum_discussions` 5/5 — la finalización, los grupos y los foros **sí viajan con usuarios**. Con `users=0` (45 → 145): `course_modules_completion` 13→0, `course_completions` 3→0, `groups_members` 13→0, `forum_discussions` 5→0, `grade_grades` 1 452→0, pero `groups` 2/2, `groupings` 1/1, `course_completion_criteria` 1/1 y `grade_items` 3/3.

**`availability` JSON reescrito** [obs] (restore de 45 → 145/149): `{"type":"completion","cm":180,…}` → `"cm":667` (nuevo cmid de la misma actividad), `{"type":"grade","id":614,…}` → `"id":1309` (nuevo `grade_items.id`); la fecha absoluta (`"t":1791218147`) no cambia. Orden de claves distinto (`showc` antes de `c`) porque se re-serializa. **[cód]** `restore_update_availability` (step final) usa `restore_dbops::get_backup_ids_record` para `course_module`, `grade_item`, `group`, `grouping`. Si la condición apunta a un módulo no restaurado se escribe `cm:0` y se avisa: `Restored item (<AVAILABILITY_CMNAME_694/>) has availability condition on module that was not restored`.

**Referencias colgantes (hallazgo)** [obs]: los `quiz_slots` 1 y 2 apuntan a `questionbankentryid` 1 y 2 que **no estaban en el paquete**. El restore **no falla ni los remapea**: la copia conserva `question_references.questionbankentryid=1,2` hacia entradas de otro curso/categoría inexistente (`question_bank_entries.questioncategoryid=1`). Es una **fuga entre cursos** (la copia depende de filas del origen) y sin FK nadie la detecta.

**Nombre/fechas del curso nuevo** [obs]: `fullname` + ` copy 1`, `shortname` → `<shortname>_1` (único por sufijo numérico), `timecreated` del backup (no `now`), `startdate` del backup salvo que se cambie; `restore_dbops::create_new_course()` crea primero un curso vacío y el restore sobrescribe sus campos.

**Usuarios** [obs/cód]: `restore_dbops::precheck_included_users` empareja con los de la BD (mismo sitio ⇒ mismo `id`); si faltan y el rol de quien restaura tiene `moodle/restore:createuser` se crean. **Prueba negativa**: borrados `bkusr1/2` con `delete_user()` y restaurado el paquete que los incluía, **no se crearon usuarios nuevos** (2 073 usuarios antes y después): el restore **re-asoció matrículas, notas y finalización a las filas `deleted=1`** (curso con 1 509 matrículas en vez de 1 507; `grade_grades` 1 452 en vez de 1 450). Resucitar datos de usuarios borrados es consistente con "mismo sitio, mismo id" pero contradice la intención del borrado.

### 3.4 Restore en curso existente [obs]

Fuente `rich2_u0` (sin usuarios), 6 actividades:

| Modo | Efecto observado |
|---|---|
| **Añadir** a curso 145 (que ya tenía las 6) | `course_modules` 6 → **12**, `quiz`/`assign`/`page`/`forum` ×2, `question_bank_entries` 8→16, `question_categories` 2→4 (un banco por quiz), `quiz_slots` 10→20, `grade_items` 3→5 (**5 en vez de 6**: el ítem de curso no se duplica), `files` 6→12. Las **secciones se fusionan por número** (siguen siendo 2): los nuevos cmids se añaden al `sequence`. Los **grupos no se duplican** (2 → 2: se casan por nombre) y los métodos de matrícula tampoco (3→3). El `availability` de la *sección* ya existente **no se sobrescribe**; el de la page restaurada sí se remapea a su quiz nuevo (`"cm":673`). Eventos 5→6. |
| **Borrar antes y restaurar** (`EXISTING_DELETING`) en curso 148 | `delete_course_content` vacía el curso y se restaura: cms nuevos (731–736), `grade_items` nuevos (1338–1340), `grade_items_history` +8, `grade_categories_history` +3, y el curso conserva **su** `fullname`/`shortname` (no se sobrescriben). El curso 148 tenía 7 cms (uno era el foro *Announcements* creado por la restauración de la papelera, ver [[moodle-ejecucion-copia-reset-borrado]]); tras el restore quedan 6. |

**[cód]** `restore_controller::execute_plan()` L380-417: en `TARGET_*_DELETING` llama a `restore_dbops::delete_course_content($courseid, $options)` **antes** de ejecutar el plan, **sin transacción**.

### 3.5 Eventos de calendario: eventual consistency [obs/cód]
- **[cód]** `backup_calendarevents_structure_step` (`backup_stepslib.php` ~L1120-1141): eventos de curso = `eventtype IN ('course','group')`; eventos de actividad = `instance=? AND modulename=? AND type <> CALENDAR_EVENT_TYPE_ACTION`. Los eventos de acción (`close` del quiz, `due`/`gradingdue` del assign…) **no se exportan**.
- **[obs]** Tras restaurar el curso 45 (5 eventos) en 145: **2 eventos** (`Evento manual de curso`, `Cuestionario Demo opens`). Los otros 3 los regenera la tarea ad hoc `\core\task\refresh_mod_calendar_events_task` que **el restore encola** (**[cód]** `restore_stepslib.php` L6887, junto a `\core_course\task\regrade_final_grades` L496). Al ejecutar `admin/cli/adhoc_task.php --id=<n>` (0,15 s, 64 consultas) aparecieron `due`, `gradingdue` y `close` → 5 eventos. **Mientras no corra el cron, el calendario del curso restaurado está incompleto.**
- Cada restore deja 2 filas en `task_adhoc` (`regrade_final_grades`, `refresh_mod_calendar_events_task`, `customdata={"courseid":N}`); si el curso se borra antes de correr, quedan **huérfanas** (el regrade avisa `Course with id 34 not found… Skipping regrade` y termina bien).

### 3.6 Fallos y trampas descubiertos en la práctica

| # | Situación | Resultado [obs] | Causa [cód] |
|---|---|---|---|
| F1 | Restore del curso 2 original | `questioncategoryid` NULL, **aborta con curso medio creado** | preguntas bajo `top` (§1) |
| F2 | Restore de un paquete cuyo intento tiene `question_attempt_step_data._order=''` (multichoice) | `ERROR: invalid input syntax for type bigint: ""` al consultar `backup_ids_temp WHERE itemid=''` | `restore_qtype_multichoice_plugin::recode_choice_order()` hace `explode(',', $order)` sin filtrar vacíos y pasa `''` a `get_mappingid`; MySQL lo toleraría, **PostgreSQL no**. En el curso 2 los 2 301 `_order` tienen valor (`3,5,4`…, ids de las respuestas de la pregunta 2, que **no se exportó**); el **primer restore** no encuentra mapeo y deja `''` (`implode` de nada) en las 2 301 filas del curso restaurado. Por tanto **backup→restore→backup→restore del mismo curso falla**; el fallo también impide restaurar desde la papelera y copiar. |
| F3 | Fallo a mitad de restore | **No hay rollback**: queda un curso a medias (grade_grades 486, 1 intento…); el directorio temporal (~51 MB de XML) se queda en `moodledata/temp/backup/` | `restore_controller::execute_plan` no abre transacción; solo `Potential coding error - existing temptables found` al cerrar |
| F4 | `restore … deleting` sobre un curso a medias | `Invalid course module ID: 699` | `delete_course_content` borra notas → `grade_grade::notify_changed` → completion → `get_cm()` de un cm que no existe; el guardián es `restore_controller::is_executing()` (`grade_grade.php` L1202) que **solo está activo dentro de `execute_plan`**, no en el prelude |
| F5 | `delete_course` del mismo curso a medias | mismo `invalidcoursemoduleid` | idem; solución de laboratorio: `UPDATE course SET enablecompletion=0` y reintentar (103 s, 856 450 consultas) |
| F6 | Ejecutar los steps a mano sin `restore_controller::$executing++` | los restores con finalización fallaban con F4 | mi script; se corrigió con `ReflectionProperty` |
| F7 | `admin/cli/delete_course.php` sobre un curso restaurado a medias | `Call to undefined function course_get_format()` | no se investigó la causa exacta (ocurrió en `remove_course_contents` tras `Deleted - Groups`, con el curso a medias); con mi `bk_delete_course.php`, que hace `require course/lib.php`, el mismo borrado funcionó |

### 3.7 Integridad tras las pruebas [obs]
- `admin/cli/check_database_schema.php` → **`Database structure is ok.`** (3 s). Solo valida el esquema XMLDB, **no la integridad de datos** (Moodle no declara FKs).
- `admin/cli/fix_orphaned_calendar_events.php` → `26 / 0 (total/wrong)`; `fix_orphaned_question_categories.php` → encontró categorías huérfanas (1, luego 4) y con `--fix` las eliminó mostrando `Deleting question N which is no longer linked to a context` (aviso de debugging). Los huérfanos aparecieron **solo al borrar cursos restaurados a medias**; los borrados normales retiraron sus 2 categorías limpiamente.
- Consultas de huérfanos (`bk_orphans.sql`, 31 comprobaciones): **0** huérfanos en 27 relaciones (quiz→slots→referencias, grades, contexts, files, enrol…), salvo: `question_bank_entries` sin categoría = **2** (los de la fuente), `task_adhoc` con `courseid` inexistente = 2…9, `backup_controllers` de cursos borrados = 142 (el controller **nunca se purga**) y **4 controllers atascados en `status=800`** (restores que fallaron).

## 4. Escalado ×10 (usuarios e intentos) [extrapolación lineal desde las medidas]

Base medida: 1 506 usuarios, 2 301 intentos, 66 697 pasos, 53 MB de XML. ×10 = **15 060 usuarios, 23 010 intentos, 667 000 pasos**.

| Operación | Medida 1× | Extrapolado 10× | Supuesto / riesgo |
|---|---|---|---|
| Backup con usuarios (pared) | 97–106 s (CPU 44–47 s) | **16–18 min** (CPU ~8 min) | lineal en intentos (≈ 45 ms/intento); con BD sin contención podría ser la mitad |
| Memoria backup | 66,5 MB (RSS 102 MB) | **70–190 MB** | +14 MB al añadir usuarios; peor caso 9× esa pendiente |
| XML temporal en disco | 51 MB | **≈ 510 MB** (×2 si se descomprime para restore) | `moodledata/temp/backup` |
| `.mbz` | 1,25 MB | **≈ 12,5 MB** | ratio 2,4 % |
| `quiz.xml` | 48 MB | **≈ 480 MB** en **un solo fichero** | el parser es progresivo (SAX), memoria constante |
| Restore con usuarios (pared) | 455–515 s | **76–86 min** | 175 consultas/intento ⇒ **4,0 M consultas**; `backup_ids_temp` ≈ **989 k filas** temporales; puede ser peor que lineal si el índice de la tabla temporal supera `temp_buffers` |
| Memoria restore | 56–58 MB | ~60–100 MB | los mapas están en BD, no en PHP |
| Huella en BD del curso restaurado | ≈ 12,8 KB por intento (attempts+usages+steps+data) | **≈ 295 MB** (+≈ 11 MB de logs por enrolments/roles) | `question_attempt_steps` 229 B/fila, `question_attempts` 309 B/fila |
| Tiempo con 1 sola actividad grande | 489 s de 515 s en el quiz | el resto del curso es irrelevante | el coste es el **nº de intentos**, no el de actividades ni usuarios (usuarios ≈ 8–10 ms c/u en `restore_course_task`) |

**Conclusión operativa**: un curso con 15 k usuarios y 23 k intentos tarda **más de una hora en restaurarse** y ~17 min en respaldarse, con un solo hilo, sin progreso fiable (la barra `backup_controllers.progress` se queda en 0,857 durante ~7 min). Restore y copia con datos de usuario **no escalan**; en la nueva plataforma deben ser trabajos en segundo plano con `INSERT … SELECT` (§Lecciones).

## Lecciones para la nueva plataforma

1. **Separar "plantilla de curso" de "histórico de intentos"**: el 90 % del paquete y el 95 % del tiempo de restore son intentos de quiz. Exportar/clonar estructura con `INSERT … SELECT` + mapa de IDs en una transacción (segundos), y tratar los intentos como *archivo* (exportación en JSON Lines/Parquet, restauración opcional y por lotes con `COPY`).
2. **El mapa viejo→nuevo no debe vivir solo en una tabla temporal de sesión**: el restore de Moodle no es reanudable ni auditable (la tabla desaparece con la conexión). Persistir `import_job_id_map(job_id, entity, old_id, new_id)` o usar UUID estables en el paquete (`externalId`) para que el import sea idempotente y se pueda reintentar.
3. **Transaccionalidad**: Moodle deja cursos a medias, directorios temporales de 50 MB y controllers en `800` para siempre. Importar dentro de una transacción (o con un curso en estado `IMPORTING` oculto que se purga si falla) y limpiar temporales en `finally`. Estado del job explícito (`QUEUED/RUNNING/FAILED/DONE`) con *heartbeat* y *dead-letter*.
4. **Integridad con FKs reales**: aquí vimos entradas de banco sin categoría, referencias a preguntas de otro curso que sobreviven a la copia, controllers de cursos borrados, tareas ad hoc de cursos borrados y categorías huérfanas. Con PostgreSQL usar `FOREIGN KEY … ON DELETE` y `CHECK`, y validar el paquete **antes** de escribir (referencias de slots → preguntas del paquete; si faltan, error claro, no copia silenciosa).
5. **Validar entradas**: el bug `_order=''` es un fallo de tipo (cadena vacía a `bigint`); en Java, `List<Long>` parseada con `split` + `filter(not blank)`. Pruebas de ida-y-vuelta (`export → import → export` debe ser idéntico) en CI: Moodle no las tiene y se cae en el segundo ciclo.
6. **Efectos secundarios explícitos**: Moodle regenera 3 eventos de calendario, notas y finalización *después* del restore con tareas ad hoc (consistencia eventual), genera ~2 eventos de log por matrícula (3 022 filas) y puede **resucitar usuarios borrados**. Definir qué se copia (`calendar action events`: derivarlos de las fechas de la actividad, no almacenarlos), y que el import **no emita eventos de dominio por fila** (usar un evento `CourseImported` único).
7. **Historial y logs fuera del paquete por defecto** (`histories=0`, `logs=0` es buena decisión), pero documentarlo: copiar un curso reinicia el historial de calificaciones.
8. **Formato del paquete**: tar.gz con ~100 XML y un `quiz.xml` de 480 MB a 10× es hostil; JSON versionado con *un fichero por entidad grande* y particionado de intentos (`attempts-0001.jsonl.gz`) permite streaming, paralelismo y reanudación. Mantener el manifiesto con `sourceSchemaVersion`.
9. **Observabilidad**: la barra de progreso de Moodle (0,857 durante 7 min) no es fiable; reportar progreso por *entidad procesada* (p. ej. intentos importados / total) con estimación de tiempo.

## Rutas clave en el código

- `backup/controller/restore_controller.class.php` L380 (`execute_plan`, prelude `delete_course_content`, `is_executing`), `backup/util/plan/base_plan.class.php` (`execute`)
- `backup/util/dbops/backup_controller_dbops.class.php` L139-182 (tablas temporales `backup_ids_temp`/`backup_files_temp`), `restore_controller_dbops.class.php` L111-130
- `backup/moodle2/restore_stepslib.php`: `restore_create_categories_and_questions` (~L5130-5310), `restore_drop_and_clean_temp_stuff` (L65), `restore_activity_grades_structure_step` (L4184), calendario L3073 y L6887, `restore_update_availability`
- `backup/moodle2/backup_stepslib.php` L1110-1143 (`backup_calendarevents_structure_step`), L1630 (`password` de usuario), `backup_final_task` (users.xml, files.xml, moodle_backup.xml)
- `question/type/multichoice/backup/moodle2/restore_qtype_multichoice_plugin.class.php` L96-104 (`recode_choice_order`)
- `lib/grade/grade_grade.php` L1202 (`restore_controller::is_executing()`), `lib/pagelib.php` L938
- `lib/classes/task/refresh_mod_calendar_events_task.php`, `lib/classes/task/regrade_final_grades` (`core_course\task`), `admin/cli/adhoc_task.php`
- `admin/cli/check_database_schema.php`, `fix_orphaned_calendar_events.php`, `fix_orphaned_question_categories.php`
- Scripts del laboratorio: `memory/attachments/moodle-lab/backup/` — `bk_backup.php`, `bk_restore.php`, `bk_patch_qbank.py`, `bk_enrich.php`, `bk_users.php`, `bk_snapshot.sh`, `bk_diff.sh`, `bk_course_counts.php`, `bk_orphans.sql`
