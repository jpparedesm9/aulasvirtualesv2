---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, evaluacion, qbank, qformat, gift, xml]
---

# Moodle 5.0.11 — Plugins del banco de preguntas (`qbank_*`) y formatos de import/export (`qformat_*`)

Profundiza la sección 3 de [[moodle-banco-preguntas]] y la 6 de [[moodle-motor-preguntas]]; los tipos de pregunta están en [[moodle-profundo-tipos-pregunta-comportamientos]]. Rutas relativas a la raíz de Moodle 5.0.11.

> [!info] Hallazgo estructural
> **Ningún plugin `qbank_*` tiene `db/install.xml`** (verificado en las 20 carpetas de `question/bank/`). Todo se apoya en tablas núcleo: `question_bank_entries`, `question_versions`, `question`, `question_categories`, `question_references`, `question_statistics`, `comments`, `tag_instance`, `customfield_*`, `config_plugins` y `user_preferences`. Un plugin de banco es **una vista/acción sobre datos existentes**, no un propietario de datos. Esto es un patrón a copiar: el banco es un *read model* extensible.

## 1. Arquitectura del plugin qbank

Cada plugin declara `classes/plugin_feature.php` extendiendo `core_question\local\bank\plugin_features_base` (`question/classes/local/bank/plugin_features_base.php`). Los 7 puntos de extensión (L51-122):

| Método | Devuelve | Consumido por |
|---|---|---|
| `get_question_columns(view $qbank)` | columnas (`column_base`) de la tabla del banco | `core_question\local\bank\view` |
| `get_question_actions(view $qbank)` | acciones por fila (menú "Editar v") (`question_action_base`) | `edit_menu_column` |
| `get_bulk_actions(view $qbank)` | acciones masivas con selección (`bulk_action_base`) | barra inferior |
| `get_question_filters(?view)` | condiciones de filtro (`condition`) | filtro avanzado y `filtercondition` JSON |
| `get_question_bank_controls(view, context, categoryid)` | controles superiores con prioridad numérica (100, 200, 300, 400) | cabecera |
| `get_navigation_node()` | entrada en la navegación del banco (`navigation_node_base`) | menú |
| `get_column_manager()` | gestor del orden/anchos de columna | `columnsortorder` |

Un **filtro** (`condition`, `question/classes/local/bank/condition.php`) implementa `get_condition_key()`, `build_query_from_filter(array $filter): [where, params]` (estático, usable sin vista), `filter_invalid_values`, `restore_filtercondition` y `get_filter_class()` para la UI (`datafilter`). El mismo JSON `{"filter": {clave: {jointype, values, filteroptions}}}` se usa en la UI y en `question_set_references.filtercondition` (aleatorias), ver [[moodle-banco-preguntas]].

`jointype` (`core\output\datafilter`): `0 = NONE`, `1 = ANY`, `2 = ALL` (`tag_condition::JOINTYPE_DEFAULT = ALL`).

## 2. Catálogo de los 20 plugins

| Plugin | Aporta | Fuente de datos / tablas | Notas de implementación (líneas) |
|---|---|---|---|
| `viewquestionname` | Columna nombre + idnumber + etiquetas; filtros por nombre e idnumber | `question.name`, `question_bank_entries.idnumber`, `tag_instance` | `question_name_idnumber_tags_column.php` (ordenable) |
| `viewquestiontext` | Fila opcional de texto de la pregunta; control de formato de vista (preferencia de usuario); filtro por texto | `question.questiontext` | `plugin_feature.php:40-60`; preferencia con `question_get_display_preference` |
| `viewquestiontype` | Columna icono de tipo; filtro por qtype | `question.qtype` | `type_condition` |
| `viewcreator` | Columnas creador/modificador; filtros fecha de modificación, creado por, modificado por | `question.createdby/modifiedby/timecreated/timemodified` | `plugin_feature.php:32-44` |
| `editquestion` | Crear/editar/duplicar; **columna Estado** (ready/draft/hidden); filtro de estado; chooser de tipo ("Añadir pregunta") | `question_versions.status` | `edit_action`, `copy_action`, `question_status_column`, servicio externo `update_question_version_status` |
| `history` | Historial de versiones por `question_bank_entries`; columna "versión"; acciones de **cambiar estado** y **eliminar versión** | `question_versions` (1 fila por versión) | `question_history_view.php:147-160` consulta la última versión; editar una versión antigua **crea una nueva versión** (`version = nextversion`) |
| `usage` | Columnas "Usos" y "Último uso"; vista detalle de dónde se usa | `quiz_slots`, `question_references`, `question_attempts` | SQL en `helper.php:36-185` (ver 3.1) |
| `statistics` | Columnas facilidad, índice de discriminación, eficiencia discriminativa | `question_statistics` (cacheadas por el informe del quiz) | `columns/*.php`, umbrales 30/50 en `helper.php:32-37` |
| `comment` | Contador de comentarios + modal para comentar | `comments` (`component='qbank_comment'`, `commentarea='question'`, `itemid=question.id`, `contextid=sistema`) | `comment_count_column.php:85-110`; capacidades `moodle/question:commentmine/commentall`; eventos `comment_created/deleted`; observer borra comentarios al borrar pregunta |
| `tagquestion` | Acción "Gestionar etiquetas" (modal) + filtro por etiquetas | `tag_instance` (`component='core_question'`, `itemtype='question'`) | `tag_condition.php:90-135` (ANY/ALL/NONE vía `HAVING COUNT(itemid)=:tagcount`); servicio `qbank_tagquestion_submit_tags_form`; caps `moodle/question:tagmine/tagall` |
| `customfields` | Una columna por cada campo personalizado definido para preguntas | `customfield_category/field/data` (handler `qbank_customfields\customfield\question_handler`, singleton) | `custom_field_column.php`; `question_handler::can_edit/can_view` (L92-131); incluido en backup/restore (`restore_instance_data_from_backup`, L309) |
| `columnsortorder` | Orden, visibilidad y anchos de columnas, **global** (admin) o **por usuario** | `config_plugins` (`enabledcol`, `disabledcol`, `colsize`, `hiddencols`) y `user_preferences` (`qbank_columnsortorder_*`) | `column_manager.php:106-165`; observer reacciona al habilitar/deshabilitar plugins (`plugin_observer.php`) |
| `bulkmove` | Acción masiva "Mover a categoría" | `question_bank_entries.questioncategoryid` | `helper.php:35-51` -> `question_move_questions_to_category()` (`lib/questionlib.php:~515-613`, transacción delegada, mueve **entradas** y archivos; dispara `question_moved`) |
| `deletequestion` | Acción de fila y masiva "Eliminar"; filtro "mostrar ocultas" | `question_versions.status` | `helper.php:106-116` -> `question_delete_question()` (`lib/questionlib.php:339`): **si está en uso solo marca `hidden`; si no, borra la versión y, si era la última, la entrada** |
| `previewquestion` | Vista previa con opciones persistidas por usuario | `question_usages` temporal (`component='core_question_preview'`), `config question_preview` | `preview.php`: acciones `restart`, `fill` (rellenar respuesta correcta), `finish`, `saverestart` (L51-196); `restartversion` = `0` (siempre la última) o id de versión |
| `managecategories` | Árbol de categorías (crear, mover, borrar), filtro de categoría con subcategorías | `question_categories` (`contextid`, `parent`, `sortorder`, `stamp`, `idnumber`) | `question_category_object.php`, `helper.php:64-91` (`question_remove_stale_questions_from_category`); categoría `top` por contexto |
| `importquestions` | Formulario de importación (nav) | -- | `form/question_import_form.php` (ver 4.1) |
| `exportquestions` | Formulario de exportación completa (nav) + `export.php` | -- | dispara `questions_exported`; descarga vía `pluginfile.php/{ctx}/question/export/{cat}/{format}/{withcategories}/{withcontexts}/{file}` (`exportquestions_helper::question_make_export_url`, L50-57) |
| `exporttoxml` | Acción de fila "Exportar como XML" (una pregunta) | -- | `export_xml_action.php:43-47` |

### 2.1 Observaciones útiles de diseño

- **El "estado" de una versión vive en `question_versions.status`** y lo cambian `editquestion` (servicio AJAX), `history` y `deletequestion`: tres plugins sobre una misma columna, coordinados por `question_version_status` (`ready`, `draft`, `hidden`; `question/classes/local/bank/question_version_status.php:32-42`).
- **Capacidades por pregunta** (`lib/db/access.php:1446-1586`): `managecategory`, `add`, `editmine/editall`, `viewmine/viewall`, `usemine/useall`, `movemine/moveall`, `tagmine/tagall`, `commentmine/commentall`, `config`, `flag`. El sufijo `mine/all` se evalúa con `question_has_capability_on($question, 'edit'|'view'|'use'|'move'|'tag'|'comment')` según `createdby`.
- **Eventos núcleo** del banco (`lib/classes/event/`): `question_created/updated/deleted/moved/viewed`, `question_category_created/updated/deleted/moved/viewed`, `questions_exported`, `questions_imported`. Los plugins `comment`, `tagquestion` y `customfields` escuchan `question_deleted` para limpiar sus datos.
- `columnsortorder` demuestra el patrón "config global con override por usuario": `get_user_preferences("qbank_columnsortorder_{$setting}", $globalvalue)` (L109).

## 3. SQL y costos relevantes

### 3.1 `qbank_usage` (`question/bank/usage/classes/helper.php`)

```sql
-- Usos como slot (get_question_bank_usage_sql, L107-146)
SELECT qz.id AS quizid, qz.name, qz.course
  FROM {quiz_slots} slot
  JOIN {quiz} qz ON qz.id = slot.quizid
  JOIN {question_references} qr ON qr.itemid = slot.id         -- (component=mod_quiz, questionarea=slot)
  JOIN {question_bank_entries} qbe ON qbe.id = qr.questionbankentryid
  JOIN {question_versions} qv ON qv.questionbankentryid = qbe.id
 WHERE qv.questionbankentryid = ?
   AND (qr.version = qv.version OR (qr.version IS NULL AND qv.version = (SELECT MAX(version) ...)))

-- Usos reales por intento (get_question_attempt_usage_sql, L149-176): cuenta quizzes con qa.preview = 0
-- Último uso (get_question_last_used_sql, L178-190): MAX(qa.timemodified) sobre quiz_attempts/question_attempts, preview = 0
```

Costo: la columna "último uso" hace `question_attempts JOIN question_usages JOIN quiz_attempts` **por fila visible**: es lo que más pesa en bancos con miles de preguntas e intentos. **Optimización para la nueva plataforma**: columna denormalizada `question_entry_stats(last_used_at, usage_count)` actualizada por evento `AttemptFinished`.

### 3.2 `qbank_tagquestion` (filtro por etiquetas)

```sql
-- JOINTYPE ALL (L112-135): preguntas que tienen TODAS las etiquetas
SELECT ti.itemid FROM {tag_instance} ti
 WHERE ti.itemtype = 'question' AND ti.component = 'core_question' AND ti.tagid IN (:tags)
 GROUP BY ti.itemid HAVING COUNT(itemid) = :tagcount
-- ANY: sin HAVING;  NONE: "NOT IN (...)"
```

### 3.3 `qbank_statistics`

Sin SQL propio: usa `core_question\statistics\questions\all_calculated_for_qubaid_condition` / `statistics_bulk_loader` para leer `question_statistics` **ya calculadas** por el informe de estadísticas del quiz (`mod/quiz/report/statistics`); si nunca se ejecutó, muestra "N/A". Los métodos antiguos `calculate_average_question_*` están **eliminados** (`final: true`, deprecated 4.3, `helper.php:40-80`). Es una cache **escrita por otro módulo**.

## 4. Formatos de import/export (`question/format/*`, `qformat_*`)

| Formato | Importa | Exporta | Extensión | Tipos soportados | Líneas |
|---|---|---|---|---|---|
| `xml` (Moodle XML) | sí | sí | `.xml` | **todos** (via `try_importing/exporting_using_qtypes` para ddwtos, gapselect, ddimageortext, ddmarker, ordering, ...) | 1709 |
| `gift` | sí | sí | `.txt` | multichoice (simple y con pesos), truefalse, shortanswer, numerical, match, essay, description, + delegación a qtypes con soporte GIFT | 885 |
| `aiken` | sí | sí | `.txt` | solo multichoice simple (hasta 26 opciones) | 206 |
| `blackboard_six` | sí | no | `.zip`/`.dat` | QTI de Blackboard 6+ y *pool* (`formatqti.php`, `formatpool.php`) | 223 |
| `missingword` | sí | no | `.txt` | "palabra faltante": `{=a~b}` -> multichoice | 181 |
| `multianswer` | sí | no | `.txt` | un archivo = **una** pregunta cloze (`qtype_multianswer_extract_question`) | 94 |
| `xhtml` | no | sí | `.html` | exporta a página imprimible | 195 |

### 4.1 Proceso común (`question/format.php`)

```text
importprocess()                                      # L340-552
  readdata(file) -> readquestions(lines) -> [question objects]
  si stoponerror && errores > 0 => abortar
  por cada pregunta:
     qtype == 'category'  => create_category_path($catpath) ; this->category = nueva
     question.category = this->category->id
     idnumber: si vacío o ya existe en esa categoría => se descarta        # L111-119
     INSERT question_bank_entries(questioncategoryid, idnumber, ownerid)    # L133-137
     qtype->save_question_options(question)                                 # L174
     etiquetas: core_tag_tag::set_item_tags('core_question','question', id, context, tags)   # L179-185
  evento questions_imported
```

Opciones del formulario (`importquestions/classes/form/question_import_form.php`): `format`, `category`, `catfromfile` (usar categoría del archivo, default 1), `contextfromfile`, `matchgrades` (`error` por defecto | `nearest`), `stoponerror`, `newfile`. **`matchgrades`**: las fracciones del archivo deben ser de un conjunto "válido" (`question_bank::fraction_options()`: 1, 0.9, 0.8333333, 0.8, 0.75, 0.7, 0.6666667, 0.6, 0.5, 0.4, 0.3333333, 0.3, 0.25, 0.2, 0.1666667, 0.142857, 0.125, 0.11111, 0.1, 0.05 y sus negativos); con `nearest` se redondea a la más cercana, con `error` se rechaza la pregunta.

La exportación (`exportprocess`, L919-1046) escribe categorías como preguntas especiales `qtype='category'` (`$CATEGORY:` en GIFT, `<question type="category">` en XML) si se marca "incluir categorías/contexto", y dispara `questions_exported`.

### 4.2 Gramática de GIFT (`question/format/gift/format.php`)

```text
archivo        := bloque ( LINEA_VACIA bloque )*          # bloques separados por línea en blanco (readquestions de format.php)
bloque         := comentario* [ '$CATEGORY:' ruta | pregunta ]
comentario     := '//' texto            # puede contener  [id:miId]  y  [tag:miEtiqueta]  (L624-665)
pregunta       := [ '::' nombre '::' ] [ '[' formato ']' ] enunciado [ '{' respuestas '}' ] [ enunciado_resto ]
formato        := moodle | html | markdown | plain         # prefijo del texto, p. ej. [html]  (L586-620)
```

**Escapes** (L124-142): `\:` `\#` `\=` `\{` `\}` `\~` `\n` y `\\`; se sustituyen por marcadores `&&058;` etc. antes del análisis y se restauran al final.

**Detección del tipo por el contenido de `{...}`** (L296-352): sin llaves -> `description`; llaves vacías -> `essay`; empieza por `#` -> `numerical`; contiene `~` -> `multichoice`; contiene `=` y `->` -> `match`; resto: `T/TRUE/F/FALSE` -> `truefalse`, si no `shortanswer`.

| Tipo | Sintaxis de respuesta | Regla |
|---|---|---|
| multichoice (1 correcta) | `{ =correcta ~mala#feedback ~%50%parcial }` | `=` = 100%; sin `=` => **múltiple** (`single=0`); mínimo 2 opciones |
| multichoice con pesos | `{ ~%75%A ~%-100%B ~%25%C }` | `%-?[0-9]{1,2}\.?[0-9]*%` (L174) |
| truefalse | `{TRUE#fb si falso#fb si verdadero}` o `{F}` | `split_truefalse_comment`: `#fb_incorrecto#fb_correcto`; **penalty=1** |
| shortanswer | `{ =casa =%50%hogar }` | `=` por respuesta; peso opcional; varias respuestas válidas |
| numerical | `{#42:0.5}`, `{#1..2}`, `{# =%100%42:0.5 =%50%42:2 }`, `~#fb_otro` | `resp:margen`; rango `min..max` (`ans=(max+min)/2`, `tol=max-ans`, L190-200); `*` = cualquier valor; el margen es **absoluto (nominal)** |
| match | `{ =pregunta1 -> resp1 =pregunta2 -> resp2 }` | mínimo 2 parejas; distractores con `-> resp` sin pregunta |
| essay | `{}` | sin respuestas |
| description | sin `{}` | solo texto |
| feedback | `#feedback` tras la respuesta; **`####feedback general`** al final del bloque (separador `####`, L270-275) | |
| texto con hueco | `Texto {=a ~b} resto` | se sustituye por `_____` si la llave no cierra el texto (L246) |
| categoría | `$CATEGORY: curso/Banco/Tema` | cambia la categoría destino para lo siguiente |

Ejemplo real de exportación (`writequestion`, L701-850):

```gift
// question: 12  name: Capital
// [id:capital-co] [tag:geografia]
::Capital:: ¿Cuál es la capital de Colombia? {
	=Bogotá#Correcto
	~Medellín#No
	~%50%Cali#Parcial
####La capital es Bogotá D.C.
}
```

Limitaciones: GIFT **no exporta** ni hace ida y vuelta de `multianswer`, `calculated*`, ddwtos/ddmarker/ddimageortext sin plugin (`try_exporting_using_qtypes` solo para qtypes que lo implementan); no guarda penalty, `defaultmark` ni estado.

### 4.3 Estructura de Moodle XML (`question/format/xml/format.php`)

```xml
<?xml version="1.0" encoding="UTF-8"?>
<quiz>
  <!-- question: 7  -->
  <question type="category">
    <category><text>$course$/top/Banco/Tema 1</text></category>
    <info format="html"><text>...</text></info>
    <idnumber></idnumber>
  </question>

  <question type="multichoice">                       <!-- type = qtype exacto -->
    <name><text>Capital</text></name>
    <questiontext format="html"><text><![CDATA[<p>¿Capital de Colombia?</p>]]></text>
       <file name="img.png" path="/" encoding="base64">...</file>   <!-- ficheros embebidos -->
    </questiontext>
    <generalfeedback format="html"><text></text></generalfeedback>
    <defaultgrade>1.0000000</defaultgrade>           <!-- NO se escribe para multianswer -->
    <penalty>0.3333333</penalty>
    <hidden>0</hidden>                               <!-- siempre 0: el estado draft/hidden NO se exporta (L1222) -->
    <idnumber>capital-co</idnumber>
    <single>true</single>
    <shuffleanswers>true</shuffleanswers>
    <answernumbering>abc</answernumbering>
    <showstandardinstruction>1</showstandardinstruction>
    <correctfeedback format="html"><text></text></correctfeedback>
    <partiallycorrectfeedback .../><incorrectfeedback ...>
    <shownumcorrect/>                                <!-- solo si el qtype lo usa -->
    <answer fraction="100" format="html"><text>Bogotá</text>
       <feedback format="html"><text>Correcto</text></feedback>
    </answer>
    <hint format="html"><text>...</text><shownumcorrect/><clearwrong/></hint>
    <tags><tag><text>geografia</text></tag></tags>
  </question>
</quiz>
```

Cabecera común (L1257-1285): `name`, `questiontext`, `generalfeedback`, `defaultgrade`, `penalty`, `hidden`, `idnumber`. Elementos propios por tipo (L1286-1600):

| `type` | Elementos específicos |
|---|---|
| `truefalse` | dos `<answer>` con texto literal `true`/`false` |
| `multichoice` | `single`, `shuffleanswers`, `answernumbering`, `showstandardinstruction`, feedbacks combinados, `answer*` |
| `shortanswer` | `usecase`, `answer*` |
| `numerical` | `answer*` con `<tolerance>`, `<units><unit><multiplier/><unit_name/></unit></units>`, `unitgradingtype`, `unitpenalty`, `showunits`, `unitsleft`, `<instructions>` |
| `match` | `shuffleanswers`, feedbacks, `<subquestion format><text/><answer><text/></answer></subquestion>*` |
| `essay` | `responseformat`, `responserequired`, `responsefieldlines`, `minwordlimit`, `maxwordlimit`, `attachments`, `attachmentsrequired`, `maxbytes`, `filetypeslist`, `<graderinfo>`, `<responsetemplate>` |
| `multianswer` (cloze) | el texto con `{1:MC:...}` **ya expandido** en `<questiontext>` (las subpreguntas se re-incrustan, L~1395) |
| `calculated*` | `answer*` con `tolerance`, `tolerancetype`, `correctanswerformat`, `correctanswerlength`; `<dataset_definitions><dataset_definition><status/><name/><type/><distribution/><minimum/><maximum/><decimals/><itemcount/><dataset_items><dataset_item><number/><value/>...` |
| otros (ddwtos, gapselect, ordering, dd*) | delegan en `qtype->export_to_xml()/import_from_xml()` |

**Importación** (`import_question`, L1036-1075): despacha por `@type`; acepta `matching` y `match`, `cloze` y `multianswer`; tipos desconocidos -> `try_importing_using_qtypes` o error `xmltypeunsupported`. `import_headers` (L220-293) lee nombre, textos con ficheros, `defaultgrade`, `penalty`, `hidden`, `idnumber`, `tags`.

### 4.4 Aiken (`question/format/aiken/format.php`)

```text
¿Capital de Colombia?
A) Medellín
B) Bogotá
C) Cali
ANSWER: B
```

Reglas (L45-137): línea de pregunta = cualquier línea que no encaje con opciones ni `ANSWER:`; opciones `^[A-Z][).][ \t]?`; `ANSWER:` toma **solo el primer carácter** de la letra; mínimo 2 opciones; todo se convierte a multichoice simple (`single=1`) con `FORMAT_HTML` y `htmlspecialchars`. Exporta solo multichoice simple con <= 26 opciones, texto plano.

## Lecciones para la nueva plataforma

- **Banco como read model con "columnas" pluggables**: definir la lista de `QuestionBankColumn`, `RowAction`, `BulkAction`, `Filter` como contratos Java registrados por bean; el front (Next.js) solo recibe metadatos (clave, título, ordenable, ancho) y renderiza. Moodle prueba que 20 funciones del banco caben en 7 puntos de extensión.
- **Filtros como JSON declarativo y serializable**: copiar `{filter:{clave:{jointype,values,options}}}` y usarlo tanto en la UI del banco como en las **reglas de preguntas aleatorias** del cuestionario (una sola implementación de `buildQuery(filter)` -> `Specification` JPA). Incluye `ANY/ALL/NONE`.
- **Versionado y estado**: `status ∈ {ready, draft, hidden}` por versión; "eliminar" = ocultar si hay usos (`question_delete_question`); editar una versión antigua crea la siguiente. Añadir contador `nextversion` en la entrada para no reutilizar números.
- **Estadísticas por pregunta como columnas materializadas** (`question_item_stats` con `facility`, `discrimination`, `efficiency`, `lastUsed`, `usageCount`) actualizadas por evento de fin de intento o job nocturno; evitar el `JOIN` de 4 tablas por fila de `qbank_usage`.
- **Comentarios y etiquetas** con tablas genéricas `comment(component,area,item_id)` y `tag_instance(component,item_type,item_id)` (polimórficas) en vez de tablas por plugin; permisos `mine/all` por `createdBy`.
- **Preferencias de columnas**: tabla `user_preference(key,value)` + config global con override; estructura barata y suficiente.
- **Import/Export**: implementar `QuestionFormat` (strategy) con `canImport/canExport`, `readQuestions`, `writeQuestion`. Orden de prioridad: **Moodle XML (import)** para migrar contenido existente, **GIFT** (docentes lo escriben a mano) y **Aiken** (trivial); XML export en v2. Reglas a replicar: categoría por bloque `$CATEGORY`, `idnumber` único por categoría (se descarta duplicado), `matchgrades error|nearest`, `stoponerror`, ficheros embebidos base64, etiquetas, y registro de importación (`questions_imported`).
- **Deuda a evitar**: el XML **pierde el estado** de la versión (`<hidden>` siempre 0) y GIFT pierde penalty/defaultmark; en la nueva plataforma definir un formato JSON propio sin pérdidas (export/import completo) y dejar XML/GIFT solo para interoperar.
- **Seguridad**: validar el tamaño y la extensión de ficheros embebidos y limitar `CDATA`/HTML con sanitizador (OWASP Java HTML Sanitizer) en la importación.

## Rutas clave en el código

- `question/classes/local/bank/plugin_features_base.php` (L51-122), `condition.php`, `filter_condition_manager.php`, `view.php`, `question_version_status.php` (L32-42), `random_question_loader.php`.
- `question/bank/{viewquestionname,viewquestiontext,viewquestiontype,viewcreator,editquestion,history,usage,statistics,comment,tagquestion,customfields,columnsortorder,bulkmove,deletequestion,previewquestion,managecategories,importquestions,exportquestions,exporttoxml}/classes/plugin_feature.php`.
- `question/bank/usage/classes/helper.php` (L36-190), `question/bank/tagquestion/classes/tag_condition.php` (L90-135), `question/bank/statistics/classes/helper.php`, `question/bank/columnsortorder/classes/column_manager.php` (L106-370), `question/bank/comment/lib.php`, `question/bank/customfields/classes/customfield/question_handler.php`, `question/bank/previewquestion/preview.php` (L51-290), `question/bank/importquestions/classes/form/question_import_form.php`, `question/bank/exportquestions/export.php`.
- `lib/questionlib.php` (`question_delete_question` L339, `question_move_questions_to_category` ~L515-613), `lib/db/access.php` (L1446-1586 capacidades de pregunta).
- `question/format.php` (L340-552 importprocess, L919-1046 exportprocess), `question/format/gift/format.php` (L88-142 helpers, L173-570 readquestion, L624-665 id/tags, L701-885 writequestion), `question/format/xml/format.php` (L220-293 headers, L448-980 import por tipo, L1036-1075 import_question, L1215-1606 writequestion), `question/format/aiken/format.php`, `question/format/blackboard_six/format.php`, `question/format/missingword/format.php`, `question/format/multianswer/format.php`, `question/format/xhtml/format.php`.
- `question/type/multianswer/questiontype.php` (L322-379 gramática cloze).
