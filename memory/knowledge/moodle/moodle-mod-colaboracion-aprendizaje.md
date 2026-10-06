---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, lesson, wiki, glossary, data, choice, feedback, workshop, actividades]
---

# Actividades de colaboración, aprendizaje guiado y consulta

Parte de [[moodle-00-mapa]]. Foro en [[moodle-mod-forum]]. Recursos estáticos en [[moodle-mod-recursos-contenido]]; SCORM/H5P/BBB/LTI en [[moodle-mod-contenido-interactivo-externo]]. Contrato común (supports, completion, calendario) en [[moodle-actividades-contrato-core]]. Quiz/assign/gradebook los cubre otro equipo.

> [!warning] chat y survey ya NO están en el core 5.0
> `ls mod/` en MOODLE_500_STABLE no contiene `chat` ni `survey`. `UPGRADING.md` del core registra "Remove mod_survey for Moodle 5.0" y "Remove mod_chat from Moodle 5.0" (más limpiezas en adminpresets, analytics, brickfield, tool_mobile y estilos). Pasaron a plugins externos opcionales del directorio de plugins. **Decisión para la nueva plataforma: omitir** `chat` (se cubre con mensajería/foro/BBB) y `survey` (COLLES/ATTLS predefinidos, reemplazado por `feedback`).

Resumen de tablas (conteo real de `db/install.xml`): lesson 8, wiki 7, glossary 6, data 4, choice 3, feedback 8, workshop 5 (+ tablas de subplugins).

---

## 1. Lesson (`mod/lesson`) - lección ramificada

**Propósito:** contenido adaptativo: páginas de contenido y preguntas; la ruta del estudiante cambia según sus respuestas (`jumpto`). Útil para microaprendizaje condicional.

**Tablas:**
| Tabla | Campos clave |
|---|---|
| `lesson` | `practice`, `modattempts`, `usepassword/password`, `dependency`, `conditions`, `grade`, `custom`, `ongoing`, `usemaxgrade`, `maxanswers`, `maxattempts`, `review`, `nextpagedefault`, `feedback`, `minquestions`, `maxpages`, `timelimit`, `retake`, `activitylink`, `progressbar`, `available`, `deadline`, `completionendreached`, `completiontimespent`, `allowofflineattempts` |
| `lesson_pages` | `lessonid`, `prevpageid`, `nextpageid` (**lista doblemente enlazada**), `qtype`, `qoption`, `layout`, `display`, `title`, `contents` |
| `lesson_answers` | `lessonid`, `pageid`, `jumpto`, `grade`, `score`, `flags`, `answer`, `response` (una fila por opción/ruta de la página) |
| `lesson_attempts` | `pageid`, `userid`, `answerid`, `retry`, `correct`, `useranswer`, `timeseen` |
| `lesson_grades` | `userid`, `grade`, `late`, `completed` (por intento `retry`) |
| `lesson_timer` | `starttime`, `lessontime`, `completed`, `timemodifiedoffline` |
| `lesson_branch` | `userid`, `pageid`, `retry`, `flag`, `nextpageid` (historial de navegación en tablas de ramas) |
| `lesson_overrides` | por `groupid`/`userid`: `available, deadline, timelimit, review, maxattempts, retake, password` |

**Tipos de página** (`mod/lesson/pagetypes/*.php`, constantes `LESSON_PAGE_*`): `SHORTANSWER=1`, `TRUEFALSE=2`, `MULTICHOICE=3`, `MATCHING=5`, `NUMERICAL=8`, `ESSAY=10`, `BRANCHTABLE=20`, `ENDOFBRANCH=21`, `CLUSTER=30`, `ENDOFCLUSTER=31`. **Saltos** (`jumpto`) con valores mágicos en `locallib.php`: `LESSON_THISPAGE=0`, `LESSON_UNSEENPAGE=1`, `LESSON_UNANSWEREDPAGE=2`, `LESSON_NEXTPAGE=-1`, `LESSON_EOL=-9`, `LESSON_PREVIOUSPAGE=-40`, `LESSON_UNSEENBRANCHPAGE=-50`, `LESSON_RANDOMPAGE=-60`, `LESSON_RANDOMBRANCH=-70`, `LESSON_CLUSTERJUMP=-80`.

**Capabilities:** `addinstance`, `view`, `edit`, `manage`, `grade`, `viewreports`, `manageoverrides`.
**Eventos (23):** `lesson_started/ended/restarted/resumed`, `page_created/updated/deleted/moved`, `question_viewed/answered`, `content_page_viewed`, `essay_assessed`, `highscore_added`, overrides de usuario/grupo...
**Finalización:** `completionendreached`, `completiontimespent` (clase `mod_lesson\completion\custom_completion`) + nota. **Calendario:** `available` y `deadline` -> eventos open/close (`mod_lesson_core_calendar_provide_event_action`, `..._event_timestart_updated`).
**Complejidad:** el grafo de navegación vive en datos (enlaces prev/next + `jumpto` negativos) y se recorre en `lesson.php`/`locallib.php` (clases `lesson`, `lesson_page`); las ramas y clusters crean estado de sesión en `lesson_branch`; reintentos con `retry`; calificación con tres variantes (`custom`, `usemaxgrade`, `ongoing`).
**Prioridad:** **v3** (nicho; si se necesita adaptatividad, mejor un motor de "rutas de aprendizaje" genérico).

## 2. Wiki (`mod/wiki`)

**Propósito:** documento colaborativo; construcción de conocimiento en grupo con historial.
**Modos (`wiki.wikimode`):** `collaborative` o `individual` (cada usuario su wiki). Con grupos, cada grupo tiene su "subwiki". Formato por defecto (`defaultformat`, `forceformat`): HTML, Creole, NWiki (`mod/wiki/parser/markups/{html,creole,nwiki}.php`).
**Tablas:**
- `wiki` (`firstpagetitle`, `wikimode`, `defaultformat`, `forceformat`, `editbegin`, `editend`)
- `wiki_subwikis` (`wikiid`, `groupid`, `userid`) **= el wiki real por grupo/usuario**
- `wiki_pages` (`subwikiid`, `title`, `cachedcontent`, `timerendered`, `pageviews`, `readonly`)
- `wiki_versions` (`pageid`, `content`, `contentformat`, `version`, `userid`) **historial completo**
- `wiki_synonyms`, `wiki_links` (`frompageid`, `topageid`, `tomissingpage`) = grafo para `[[enlaces]]` y páginas huérfanas
- `wiki_locks` (`pageid`, `sectionname`, `userid`, `lockedat`) = **bloqueo pesimista** por página/sección durante la edición
**Capabilities (10):** `viewpage`, `editpage`, `createpage`, `viewcomment`, `editcomment`, `managecomment`, `managefiles`, `overridelock`, `managewiki`, `addinstance`. Soporta comentarios (`FEATURE_COMMENT`), no ratings ni nota.
**Complejidad:** parsers de markup propios, bloqueos de edición, comparación de versiones (`diff/`), edición por secciones, mapa de páginas, enlaces rotos, y la resolución de subwiki por grupo/usuario (`wiki_get_subwiki_by_group` en `lib.php`).
**Prioridad:** **v2/v3**. Si se implementa: un único formato (Markdown/HTML sanitizado), versionado por `page_revision`, edición optimista (ETag/`version`) en vez de bloqueos.

## 3. Glossary (`mod/glossary`)

**Propósito:** diccionario del curso (docente curado o co-creado); con autolinking de conceptos (`usedynalink`) en otros textos mediante el filtro `filter_glossary`.
**Tablas:** `glossary` (`displayformat`, `mainglossary`, `globalglossary`, `allowduplicatedentries`, `defaultapproval`, `entbypage`, `assessed/scale`, `allowcomments`, `completionentries`), `glossary_entries` (`concept`, `definition`, `userid`, `approved`, `teacherentry`, `usedynalink`, `casesensitive`, `fullmatch`, `sourceglossaryid`), `glossary_alias`, `glossary_categories`, `glossary_entries_categories`, `glossary_formats`.
**Características:** glosario principal (importa entradas aprobadas de secundarios) vs. secundario; aprobación de entradas (`mod/glossary:approve`, `defaultapproval`); formatos de visualización en `mod/glossary/formats/` (`continuous`, `dictionary`, `encyclopedia`, `entrylist`, `faq`, `fullwithauthor`, `fullwithoutauthor`); import/export XML; ratings (`FEATURE_RATE`), comentarios; categorías; vista alfabética/por fecha/por autor (`GLOSSARY_*_VIEW`). Sin soporte de grupos. 18 capabilities.
**Finalización:** `completionentries` (nº de entradas). **Complejidad:** concordancia de enlaces dinámicos (`classes/local/concept_cache.php`), aprobación, import/export.
**Prioridad:** **v2** (simple en datos; el autolinking es lo costoso -> omitir en MVP del glosario).

## 4. Database (`mod_data`, "Base de datos")

**Propósito:** colecciones estructuradas generadas por los usuarios (portafolio de recursos, catálogo, repositorio de proyectos): el docente define los **campos y plantillas**; los alumnos aportan registros.
**Tablas:**
- `data` (config + **plantillas HTML en columnas**: `singletemplate`, `listtemplate`, `listtemplateheader/footer`, `addtemplate`, `rsstemplate`, `asearchtemplate`, `csstemplate`, `jstemplate`; `approval`, `requiredentries`, `requiredentriestoview`, `maxentries`, `timeavailablefrom/to`, `timeviewfrom/to`, `assessed`, `scale`, `defaultsort`, `config`, `completionentries`)
- `data_fields` (`type`, `name`, `description`, `required`, `param1..param10` = **config polimórfica del campo**)
- `data_records` (`userid`, `groupid`, `dataid`, `approved`)
- `data_content` (`fieldid`, `recordid`, `content`, `content1..content4`) = **EAV** (una fila por campo y registro)
**Tipos de campo** (subplugin `datafield`, `mod/data/field/`): `checkbox, date, file, latlong, menu, multimenu, number, picture, radiobutton, text, textarea, url`. **Presets** (subplugin `datapreset`, `mod/data/preset/`): `imagegallery, journal, proposals, resources` + presets de usuario exportables (`mod/data:manageuserpresets`, `viewalluserpresets`). `db/subplugins.json` declara ambos.
**Capabilities (19):** `viewentry`, `writeentry`, `manageentries`, `approve`, `comment`, `rate`, `managetemplates`, `exportentry`, `exportownentry`, `exportallentries`, `exportuserinfo`, `viewallratings`... Soporta grupos, ratings, comentarios, calificación, finalización (`completionentries`).
**Complejidad:** EAV + plantillas con marcadores (`[[campo]]`, `##edit##`, `##more##`), búsqueda avanzada sobre `data_content`, editor de plantillas, import/export de presets, `mod_data\manager` y `mod_data\template`. La búsqueda sobre EAV produce SQL con un JOIN por campo.
**Prioridad:** **v3** o plataforma de "formularios dinámicos" genérica. Mejor mapeo moderno: `jsonb` en PostgreSQL (`record.data jsonb` + esquema del campo en `field_definition`), con índices GIN.

## 5. Choice ("Consulta", `mod/choice`)

**Propósito:** votación/encuesta de una pregunta con N opciones (agenda, preferencias, comprobación rápida).
**Tablas:** `choice` (`publish` anónimo/nombres, `showresults` 0 no / 1 tras responder / 2 tras cierre / 3 siempre, `display` horizontal/vertical, `allowupdate`, `allowmultiple`, `limitanswers`, `timeopen`, `timeclose`, `showpreview`, `showunanswered`, `includeinactive`, `showavailable`, `completionsubmit`), `choice_options` (`text`, `maxanswers` = cupo por opción), `choice_answers` (`optionid`, `userid`).
**Constantes:** `CHOICE_PUBLISH_ANONYMOUS/NAMES`, `CHOICE_SHOWRESULTS_*`, `CHOICE_EVENT_TYPE_OPEN/CLOSE`. **Capabilities (6):** `choose`, `readresponses`, `deleteresponses`, `downloadresponses`, `view`, `addinstance`. Grupos sí; sin nota. **Finalización:** `completionsubmit`. Calendario completo (open/close). Complejidad baja (cupos concurrentes: usar `SELECT ... FOR UPDATE` o restricción para `limitanswers`).
**Prioridad:** **MVP-/v2** (barata; sirve de "actividad de referencia" para el framework de plugins).

## 6. Feedback (encuestas, `mod/feedback`)

**Propósito:** cuestionarios de satisfacción/diagnóstico (anónimos o no), con análisis agregado y export; plantillas reutilizables; también a nivel sitio (frontpage) mapeado a varios cursos (`feedback_sitecourse_map`).
**Tablas:** `feedback` (`anonymous` [`FEEDBACK_ANONYMOUS_YES=1/NO=2`], `email_notification`, `multiple_submit`, `autonumbering`, `site_after_submit`, `page_after_submit`, `publish_stats`, `timeopen/close`, `completionsubmit`), `feedback_item` (`typ`, `name`, `label`, `presentation`, `position`, `required`, `dependitem`, `dependvalue`, `options`), `feedback_template`, `feedback_completed` / `feedback_completedtmp` (envío completo vs. en curso), `feedback_value` / `feedback_valuetmp` (respuestas), `feedback_sitecourse_map`.
**Tipos de ítem** (`mod/feedback/item/`): `captcha, info, label, multichoice, multichoicerated, numeric, textarea, textfield` (la clase base `feedback_item_class`). `dependitem`/`dependvalue` = **lógica condicional**. Paginación por "salto de página" (`pagebreak`). Anonimato garantizado con `random_response`/`anonymous_response` y mínimo `FEEDBACK_MIN_ANONYMOUS_COUNT_IN_GROUP=2`.
**Capabilities (12):** `complete`, `viewreports`, `viewanalysepage`, `edititems`, `createprivatetemplate`, `createpublictemplate`, `deletetemplate`, `deletesubmissions`, `mapcourse`, `receivemail`, `view`, `addinstance`. Informe `Overview` de actividad (`classes/courseformat/overview.php`, novedad 5.0).
**Prioridad:** **v2** (alto valor para encuestas de calidad/evaluación docente). Mapeo: `survey_definition(jsonb items)` + `survey_response(jsonb answers, user_id nullable)`.

## 7. Workshop (taller con evaluación entre pares)

**Propósito:** envío de trabajos y **evaluación por pares** con calificación doble (nota del trabajo + nota de la evaluación del evaluador).
**Fases (`workshop::PHASE_*`, `locallib.php` L49-53):** `SETUP=10` -> `SUBMISSION=20` -> `ASSESSMENT=30` -> `EVALUATION=40` -> `CLOSED=50`. Cambio automático al cierre (`phaseswitchassessment`, tarea `mod_workshop\task\cron_task`). Ejemplos de práctica (`EXAMPLES_VOLUNTARY/BEFORE_SUBMISSION/BEFORE_ASSESSMENT`).
**Tablas:** `workshop` (`phase`, `strategy`, `evaluation`, `useexamples`, `usepeerassessment`, `useselfassessment`, `grade`, `gradinggrade`, `submissiontypetext/file`, `nattachments`, `latesubmissions`, `submissionstart/end`, `assessmentstart/end`, `overallfeedbackmode`, `conclusion`), `workshop_submissions` (`authorid`, `example`, `grade`, `gradeover`, `published`, `late`, `feedbackauthor`), `workshop_assessments` (`submissionid`, `reviewerid`, `weight`, `grade`, `gradinggrade`, `gradinggradeover`), `workshop_grades` (`assessmentid`, `strategy`, `dimensionid`, `grade`, `peercomment`), `workshop_aggregations` (`userid`, `gradinggrade`).
**Subplugins** (`db/subplugins.json`): `workshopform` (estrategias de calificación: `accumulative`, `comments`, `numerrors`, `rubric`, cada una con sus tablas `workshopform_*`), `workshopallocation` (asignación de revisores: `manual`, `random`, `scheduled`) y `workshopeval` (evaluación de la calidad de las evaluaciones: `best`, compara cada evaluador con el consenso). Soporte de plagio, grupos.
**Capabilities (19):** `submit`, `peerassess`, `allocate`, `switchphase`, `editdimensions`, `manageexamples`, `viewallassessments`, `viewallsubmissions`, `overridegrades`, `ignoredeadlines`, `publishsubmissions`, `exportsubmissions`, etc. Calendario: eventos `opensubmission/closesubmission/openassessment/closeassessment`.
**Complejidad:** la más alta de este grupo: máquina de estados de fases, asignación de pares, 3 niveles de plug-in, algoritmo de "mejor evaluación" y 2 notas al gradebook.
**Prioridad:** **v3** (valiosa pedagógicamente, pero costosa). Reutilizable como "peer review" sobre `assignment` en lugar de módulo propio.

---

## Tabla comparativa rápida

| Actividad | Tablas | Subplugins | Grupos | Nota | Finalización específica | Evento calendario | Prioridad |
|---|---|---|---|---|---|---|---|
| lesson | 8 | pagetypes (código) | sí | sí | endreached, timespent | open/close | v3 |
| wiki | 7 | parser markups, editors | sí | no | solo vista | no | v3 |
| glossary | 6 | formats | no | sí (ratings) | entries | no | v2 |
| data | 4 | datafield, datapreset | sí | sí (ratings) | entries | open/close | v3 |
| choice | 3 | no | sí | no | submit | open/close | v2 |
| feedback | 8 | item types | sí | no | submit | open/close | v2 |
| workshop | 5+ | form, allocation, eval | sí | sí (2 notas) | solo vista | 4 eventos | v3 |
| chat / survey | n/a (retirados en 5.0) | - | - | - | - | - | omitir |

## Lecciones para la nueva plataforma

- Elegir "actividades de consulta" simples (choice, feedback) como **primeros plugins** de referencia del framework, ver [[moodle-actividad-como-plugin]]: tienen ciclo `open/close`, finalización por envío y reportes, o sea ejercitan todo el contrato.
- Reemplazar el EAV de `data_content` y `feedback_value` por `jsonb` + validación con JSON Schema; mantener una tabla `activity_response` genérica (user_id nullable para anonimato) para feedback/choice/data.
- Para wiki, evitar el bloqueo pesimista `wiki_locks`: usar versionado optimista (`version` en la fila + 409 en conflicto) y un editor Markdown/TipTap en Next.js.
- Modelar la navegación condicional de `lesson` como un **grafo** (nodos/aristas con reglas) en lugar de enteros mágicos negativos; si no es MVP, omitirlo.
- Workshop: si se implementa, representar las fases como una máquina de estados explícita (Spring State Machine o enum + `PhaseTransitionService`) y `strategy`/`allocation`/`eval` como interfaces Strategy.
- Aplicar `timeopen/timeclose` como un componente común `AvailabilityWindow` reutilizado por todas las actividades (Moodle lo repite en cada tabla con nombres distintos: `timeopen`, `available`, `timeavailablefrom`, `submissionstart`...).
- No portar `chat` ni `survey`: Moodle los retiró; cubrir el caso con mensajería y feedback.
- Guardar siempre los cupos (`maxanswers`) con restricción transaccional para evitar sobreventa bajo concurrencia.

## Rutas clave en el código

- `mod/lesson/{db/install.xml,locallib.php,lib.php,pagetypes/,classes/completion/custom_completion.php,classes/dates.php}`
- `mod/wiki/{db/install.xml,lib.php,locallib.php,pagelib.php,parser/markups/,editors/,diff/}`
- `mod/glossary/{db/install.xml,lib.php,locallib.php,formats/,classes/local/concept_cache.php}`
- `mod/data/{db/install.xml,db/subplugins.json,field/,preset/,classes/manager.php,classes/template.php}`
- `mod/choice/{db/install.xml,lib.php}`; `mod/feedback/{db/install.xml,item/,lib.php,classes/courseformat/overview.php}`
- `mod/workshop/{db/install.xml,db/subplugins.json,locallib.php,form/,allocation/,eval/best/,classes/task/cron_task.php}`
- `UPGRADING.md` (raíz): líneas sobre "Remove mod_chat / mod_survey"
