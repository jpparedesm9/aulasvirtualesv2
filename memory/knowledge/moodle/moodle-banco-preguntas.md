---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, evaluacion, banco-preguntas, qbank, versionado]
---

# Moodle 5.0 — Banco de preguntas (`question/`, `mod_qbank`)

Parte de [[moodle-00-mapa]]. Siguiente: [[moodle-motor-preguntas]] (tipos, comportamientos, intentos), [[moodle-cuestionario]] (consumo con `question_references`), [[moodle-evaluacion-modelo-postgresql]].

## 1. Idea central: definición versionada separada de la entrada del banco

Desde 4.0 una "pregunta" lógica ya no es una fila; son tres capas:

```
question_categories  1---N  question_bank_entries  1---N  question_versions  N---1  question
 (carpeta, árbol)          (identidad estable)           (version, status)        (definición inmutable de ESA versión)
```

| Tabla (`lib/db/install.xml` ~1427-1700) | Campos | Función |
|---|---|---|
| `question_categories` | `contextid`, `parent` (0 = categoría `top` oculta), `name`, `info`, `stamp`, `sortorder`, `idnumber` | Árbol de carpetas por contexto. Cada banco tiene una categoría raíz `top` (`question_get_top_category()`, `lib/questionlib.php:1118`) y una "default" (`question_get_default_category`) |
| `question_bank_entries` | `questioncategoryid`, `idnumber` (único por categoría), `ownerid`, **`nextversion`** | **Identidad estable** de la pregunta. `nextversion` (5.0.5, MDL-86798) evita reutilizar números tras borrar versiones; leer con `core_question\versions::get_next_version()` |
| `question_versions` | `questionbankentryid`, `version`, `questionid`, `status` | Une entrada <-> definición. `status` en {`ready`,`draft`,`hidden`} (`question_version_status.php`) |
| `question` | `name`, `questiontext(+format)`, `generalfeedback`, `defaultmark`, `penalty`, `qtype`, `stamp`, `timecreated/modified`, `createdby/modifiedby`, `parent` (subpreguntas: multianswer) | **Una versión** del contenido. Se inserta siempre una fila nueva al editar |
| `question_answers` | `question`, `answer`, `fraction` (-1..1), `feedback` | Opciones/respuestas genéricas usadas por muchos qtypes |
| `question_hints` | `questionid`, `hint`, `shownumcorrect`, `clearwrong`, `options` | Pistas para comportamientos con varios intentos |
| `question_references` | `usingcontextid`, `component`, `questionarea`, `itemid`, `questionbankentryid`, **`version`** (NULL = "siempre la última") | **Uso de UNA pregunta concreta** por una actividad (p.ej. `component='mod_quiz'`, `questionarea='slot'`, `itemid=quiz_slots.id`) |
| `question_set_references` | `usingcontextid`, `component`, `questionarea`, `itemid`, `questionscontextid`, `filtercondition` (JSON) | Uso de **un conjunto** por filtro (preguntas aleatorias) |
| `question_statistics`, `question_response_analysis`, `question_response_count` | cache de análisis (`hashcode`, `facility`, `discriminationindex`, `sd`...) | Estadísticas de ítems del quiz |

Edición (`question_type::save_question`, `question/type/questiontypebase.php:366`):
1. Nueva pregunta o duplicado -> crea `question_bank_entries` nueva; edición -> reutiliza `get_question_bank_entry($oldid)`.
2. **Siempre** inserta fila en `question` con nuevo `stamp = make_unique_id_code()`.
3. Inserta `question_versions` con `version = versions::get_next_version($entryid)` y `status` (por defecto `ready`; hijas heredan versión/estado del padre).
4. `idnumber` se mueve a la entrada; se valida unicidad por categoría (`core_question_find_next_unused_idnumber()` sugiere siguiente).
5. Opciones propias del qtype se guardan por `save_question_options($question)` en sus tablas.

> [!tip] Resolución de versión
> `question_references.version IS NULL` => se usa la **última versión no borrador** (`MAX(CASE WHEN status <> 'draft' THEN version END)` en `mod/quiz/classes/question/bank/qbank_helper.php:135`). Con número fijo, la actividad queda anclada a esa versión aunque se edite el banco. Un intento ya iniciado queda atado al `question.id` concreto de su `question_attempts.questionid`: **los intentos viejos nunca cambian al editar**.

### Estados de versión

| Estado | Visibilidad | Uso en quiz |
|---|---|---|
| `ready` | Usable | Seleccionable y elegible por aleatorias |
| `draft` | Visible solo al editar | Excluida de "última versión" y de aleatorias |
| `hidden` | Retirada ("borrado lógico") | No se ofrece; si está en uso se conserva para intentos |

Borrar (`question_delete_question()`, `lib/questionlib.php:339`) si hay usos solo oculta; si no, elimina versión y (si era la única) la entrada.

## 2. NOVEDAD 5.0: el banco vive en un módulo (`mod_qbank`) — verificado

- Existe la actividad `mod/qbank` (`version.php` component `mod_qbank`, versión 2025041400). Tabla `qbank(id, course, name, intro, type, ...)` con `type` en `question_bank_helper::TYPE_STANDARD|TYPE_SYSTEM|TYPE_PREVIEW` (`question/classes/local/bank/question_bank_helper.php:42-57`). Supports: `FEATURE_PUBLISHES_QUESTIONS`, `FEATURE_USES_QUESTIONS`, `FEATURE_BACKUP_MOODLE2`; no tiene vista de estudiante (`FEATURE_CAN_DISPLAY=false`) ni calificación.
- **Las categorías de preguntas solo existen en contexto CONTEXT_MODULE.** `question_get_top_category()` emite `debugging("Invalid context level... must be CONTEXT_MODULE")` en otro caso. UPGRADING 5.0.2: "questions now exist only at the activity module context level".
- `FEATURE_PUBLISHES_QUESTIONS` lo tiene solo `mod_qbank` (bancos compartidos); `mod_quiz` declara `FEATURE_USES_QUESTIONS` pero no publishes => el quiz posee un **banco privado** (su propio contexto módulo) que no aparece como banco compartido (`get_activity_types_with_private_questions()`).
- Migración (`mod/qbank/db/install.php` encola las tareas adhoc `\mod_qbank\task\transfer_question_categories` y `transfer_questions`): borra categorías sin uso; las de contexto curso -> crea un `mod_qbank` con el nombre del curso y mueve categoría+subcategorías, archivos y tags; las de contexto sistema -> `mod_qbank` en el curso de portada (site course); las de categoría de cursos -> crea un curso por categoría y un qbank dentro. Los bancos `system` (uno por curso, "banco por defecto") y `preview` (uno en site) son únicos por curso (`create_default_open_instance`).
- Efectos: permisos `moodle/question:*` se evalúan **por banco** (`question_edit_contexts` solo mira el contexto dado, no padres, UPGRADING 5.0.2 MDL-85754), se puede compartir un banco entre cursos si el usuario tiene acceso al módulo, y se guardan "bancos recientes" (`get_recently_used_open_banks`, preferencia de usuario `recently_viewed_open_banks`). El web service `core_question_search_shared_banks` busca bancos entre cursos.
- `question_references.usingcontextid` es el contexto de la actividad que usa; `question_set_references.questionscontextid` es el contexto (banco) de origen del filtro.

## 3. Plugins de banco (`question/bank/*`, tipo `qbank_*`)

Cada subplugin extiende `core_question\local\bank\plugin_features_base` y aporta columnas, acciones por fila, acciones masivas y condiciones de filtro. Lista en 5.0:

| Plugin | Aporta |
|---|---|
| `viewquestionname`, `viewquestiontext`, `viewquestiontype`, `viewcreator` | Columnas de la tabla |
| `editquestion` | Crear/editar/duplicar; menú "Crear pregunta" |
| `previewquestion` | Vista previa con comportamiento/opciones elegibles |
| `history` | Historial de versiones (compare/revert por nueva versión), cambiar `status` |
| `usage` | Dónde se usa (consulta `question_references`) |
| `statistics` | Facilidad/discriminación globales |
| `managecategories` | Árbol de categorías; `category_condition` es el filtro de categoría (con subcategorías) |
| `tagquestion` | Tags por pregunta (`tag_instance` con itemtype `question`) |
| `comment` | Comentarios sobre pregunta |
| `customfields` | Campos personalizados (`core_customfield`) |
| `deletequestion`, `bulkmove` | Acciones masivas |
| `importquestions`, `exportquestions`, `exporttoxml` | Import/Export ([[moodle-motor-preguntas]] §6) |
| `columnsortorder` | Orden/anchos de columnas por usuario |

El grid usa `core_question\local\bank\view` + `filter_condition_manager` y condiciones `core_question\local\bank\condition` (`build_query_from_filter`, `get_condition_key`, `filter_invalid_values`, `restore_filtercondition`). El filtro de la UI es el mismo JSON que se persiste en `question_set_references.filtercondition`.

### Forma del `filtercondition` (aleatorias; ejemplo real en `mod/quiz/tests/attempt_test.php:400`)

```json
{"filter": {
   "category": {"jointype": 1, "values": [42], "filteroptions": {"includesubcategories": false}},
   "qtagids":  {"jointype": 1, "values": [7, 9]}
 }}
```
`question_reference_manager::convert_legacy_set_reference_filter_condition()` convierte el formato antiguo (`questioncategoryid`, `includingsubcategories`, `tags`).

## 4. Aleatorias

- El qtype `random` es un marcador (`question/type/random`), no persiste contenido; hoy se representa por `question_set_references`.
- `core_question\local\bank\random_question_loader` (`random_question_loader.php`): excluye tipos con `is_usable_by_random()==false`, versiones no `ready`; ordena por **menos veces usada/vista por el usuario** (`$lowestcount`) para evitar repetir entre intentos y elige al azar dentro de ese grupo. Recibe `qubaid_condition` para contar usos previos.
- `mod/quiz/classes/question/bank/qbank_helper.php` une slots + references + set references y calcula `usableversion/anyversion`.

## 5. Permisos (capabilities `lib/db/access.php`)

`moodle/question:add`, `editall`, `editmine`, `viewall`, `viewmine`, `useall`, `usemine`, `moveall`, `movemine`, `tagall`, `tagmine`, `managecategory`, `flag`, `config`. Patrón `*all` / `*mine` según `ownerid`/`createdby`.

## 6. Backup / restore y estabilidad de IDs

- `stamp` (en `question` y `question_categories`) identifica contenido entre sitios: al restaurar se compara `(stamp, version)` para reutilizar en vez de duplicar (UPGRADING 5.0.1: test `repeated_restore_test`).
- 5.0.2: backup incluye solo preguntas usadas o propias; actividades con set references deben llamar `backup_question_set_reference_trait::annotate_set_reference_bank_entries()`.

## Lecciones para la nueva plataforma

- **Replicar** la separación `question_bank_entry` (identidad, `idnumber`, `next_version`) / `question_version` (inmutable, `status`, `version`) / contenido. En PostgreSQL: `question_entries(id, bank_id, category_id, idnumber, next_version, owner_id)`, `question_versions(id, entry_id, version, status, qtype, content jsonb, created_by, created_at)` con `UNIQUE(entry_id, version)`.
- **Replicar** la regla "referencia con versión NULL = última publicada; con número = anclada" en `question_usages_in_activity(component, area, item_id, entry_id, version NULL)` y las aleatorias como `question_set_filter(... filter jsonb)`; mantener índices GIN sobre `jsonb`.
- **Replicar** que los intentos referencian `question_version_id` (inmutable): permite editar el banco sin alterar historiales ni recalificar por accidente.
- **Simplificar**: guardar la definición específica de cada tipo en `content jsonb` validado por JSON Schema/Jackson polimórfico (`@JsonTypeInfo` por `qtype`) en vez de 15+ tablas `qtype_*_options`; conservar `answers` como array con `fraction` y `feedback`.
- **Evitar** `nextversion` frágil: usar secuencia por entrada con `UPDATE ... RETURNING` dentro de la transacción, o `max(version)+1` con `UNIQUE`.
- **Adoptar** el bancos-como-recurso-con-permisos de 5.0: `question_banks(id, course_id NULL, scope, name)` con ACL propia (RBAC sobre el banco) en vez de heredar contexto de curso/sistema; `TYPE_STANDARD` (compartido) vs privado de actividad.
- **Evitar** los plugins por columna/acción como en `question/bank/*`: en Next.js, la tabla del banco es un componente con columnas declarativas y filtros serializables (el mismo JSON viaja a la API y se persiste para aleatorias).
- Para import/export usar los mismos formatos (GIFT/Moodle XML/Aiken) como adaptadores ([[moodle-motor-preguntas]]).

## Rutas clave en el código

- `lib/db/install.xml` (tablas `question*`), `lib/questionlib.php` (`question_get_top_category`, `question_delete_question`, `get_question_bank_entry`, `question_module_uses_questions`).
- `question/classes/versions.php`, `question/classes/question_reference_manager.php`, `question/classes/local/bank/*` (`question_bank_helper`, `random_question_loader`, `question_version_status`, `condition`, `view`).
- `question/type/questiontypebase.php` (`save_question`, `get_question_options`, `make_question`).
- `question/bank/*` (plugins), `question/UPGRADING.md` (cambios 5.0.x).
- `mod/qbank/` (`lib.php`, `db/install.xml`, `db/install.php`, `classes/task/transfer_*`).
- `mod/quiz/classes/question/bank/qbank_helper.php` (resolución de versiones/aleatorias).
