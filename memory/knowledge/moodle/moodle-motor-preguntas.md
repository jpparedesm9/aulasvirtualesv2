---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, evaluacion, question-engine, qtype, qbehaviour, qformat]
---

# Moodle 5.0 — Motor de preguntas (question engine), tipos, comportamientos e import/export

Parte de [[moodle-00-mapa]]. Define **cómo se intenta y califica** una pregunta, independiente de la actividad que la aloja ([[moodle-cuestionario]], lesson, etc.). La definición/versionado está en [[moodle-banco-preguntas]]. Modelo propuesto: [[moodle-evaluacion-modelo-postgresql]].

## 1. Arquitectura en capas (`question/engine/`)

```
Actividad (quiz_attempt)            -> posee un question_usage_by_activity (QUBA)
 └─ question_usage_by_activity      -> tabla question_usages (component, contextid, preferredbehaviour)
     └─ question_attempt (por slot) -> tabla question_attempts (questionid, variant, behaviour, maxmark, minfraction/maxfraction, flagged, questionsummary, rightanswer, responsesummary)
         └─ question_attempt_step   -> tabla question_attempt_steps (sequencenumber, state, fraction, timecreated, userid)
             └─ step data           -> question_attempt_step_data (name, value)
```

| Clase (archivo) | Rol |
|---|---|
| `question_engine` (`question/engine/lib.php`) | Fachada estática: `make_questions_usage_by_activity()`, `load_questions_usage_by_activity($qubaid)`, `save_questions_usage_by_activity()`, `make_behaviour()`, `get_archetypal_behaviours()`, `can_questions_finish_during_the_attempt()` |
| `question_usage_by_activity` (`questionusage.php`) | Contenedor: `add_question()`, `start_all_questions()`, `process_all_actions($timestamp,$postdata)`, `process_all_autosaves()`, `finish_all_questions()`, `manual_grade($slot,$comment,$mark)`, `regrade_question()`/`regrade_all_questions()`, `get_total_mark()`, `render_question($slot,$options)` |
| `question_attempt` (`questionattempt.php`) | Una pregunta en un intento: `start()` (1043), `process_action()` (1358), `process_autosave()`, `finish()` (1399), `regrade()` (1422), `manual_grade()` (1513). Delegates en un objeto `question_behaviour` |
| `question_attempt_step` (`questionattemptstep.php`) | Evento inmutable. `question_attempt_pending_step` es el borrador que el comportamiento rellena y que decide `KEEP` o `DISCARD` |
| `question_engine_data_mapper` (`datalib.php`) | Persistencia: `insert_questions_usage_by_activity`, `load_questions_usage_by_activity`, `update_question_attempt_step`, consultas masivas `load_questions_usages_latest_steps`, `load_average_marks`... usando `qubaid_condition` (subconsultas por quiz/usuarios sin cargar objetos) |
| `question_state` (`states.php`) | Máquina de estados |
| `question_display_options` (`lib.php:482+`) | Qué mostrar: `correctness`, `marks` (HIDDEN/MAX_ONLY/MARK_AND_MAX), `markdp`, `feedback`, `generalfeedback`, `rightanswer`, `manualcomment`, `history`, `flags`, `readonly`, `clearwrong` |

> [!tip] El intento es un **event log**
> Cada acción del estudiante (guardar, enviar, terminar, comentario manual) añade un `question_attempt_step`; nunca se actualiza uno anterior (salvo autosave que reutiliza `existingstepid`). La nota y estado actuales son el **último step**. Esto permite regrade, historial de respuestas ("history" en la revisión) y simular de nuevo con otra versión de la pregunta (`validate_can_regrade_with_other_version`).

### Convención de nombres en `question_attempt_step_data.name`

| Prefijo | Significado | Ejemplo |
|---|---|---|
| (ninguno) | Respuesta del tipo de pregunta (qt var) | `answer`, `choice0` |
| `-` | Variable del comportamiento | `-submit`, `-finish`, `-comment`, `-mark`, `-maxmark`, `-commentformat` |
| `_` | Valor derivado/cache del tipo | `_order` (orden barajado de opciones) |
| `-_` | Cache del comportamiento | `-_triesleft` |
| `:_` | Metadatos (primer step) | `:_` + nombre |

Idea valiosa: el estado derivado necesario para reproducir la pregunta (orden barajado, variante) se **materializa en el primer step** (`init_first_step`) y no se recalcula.

## 2. Estados (`question_state`, 16 estados, columna `state` varchar(13))

`notstarted`, `unprocessed`, `todo`, `invalid`, `complete`, `needsgrading`, `finished`, `gaveup`, `gradedwrong`, `gradedpartial`, `gradedright`, `manfinished`, `mangaveup`, `mangrwrong`, `mangrpartial`, `mangrright`.

- `todo` (sin respuesta), `invalid` (respuesta presente pero no gradable), `complete` (lista para calificar), `needsgrading` (pendiente de docente), `finished/gaveup` (cerrada sin calificación), `graded*` (calificación automática), `mangr*` (calificación manual sobre ella).
- `graded_state_for_fraction($fraction)` mapea: 1 -> right, >0 -> partial, <=0 -> wrong.
- `fraction` en el step va de `minfraction` a `maxfraction` del `question_attempt` (permite penalización negativa y CBM); la nota = `fraction * maxmark`.

## 3. Comportamientos (`question/behaviour/*`, plugins `qbehaviour_*`)

El comportamiento decide **cuándo se califica y cómo se penaliza**; el tipo de pregunta solo sabe calificar una respuesta (`grade_response`). Archetypal = elegible como "comportamiento preferido" del quiz.

| Comportamiento | Clase | Qué hace |
|---|---|---|
| `deferredfeedback` | `qbehaviour_deferredfeedback` (extiende `question_behaviour_with_save`) | **Respuesta diferida**: guarda (`process_save`), califica solo en `finish` (`process_finish` -> `grade_response`). Predeterminado de exámenes |
| `deferredcbm` | `qbehaviour_deferredcbm` | Diferido con **certeza** (CBM): `adjust_fraction` según `question_cbm` LOW/MED/HIGH, `get_min_fraction()` negativo |
| `immediatefeedback` | `qbehaviour_immediatefeedback` | Botón "Comprobar" califica al instante; permite re-enviar sin penalización |
| `immediatecbm` | extiende immediatefeedback | Con CBM |
| `interactive` | `qbehaviour_interactive` (`question_behaviour_with_multiple_tries`) | **Interactivo con varios intentos**: `_triesleft`, `process_submit` califica; si `gradedright` o `triesleft==1` fija estado/fracción; si no, `todo` y baja tries. Penalización `fraction -= (totaltries-triesleft) * question->penalty` (`adjust_fraction`) y pistas (`question_hints`) |
| `interactivecountback` | extiende interactive | Recalcula con "countback" para tipos que lo soportan (`question_automatically_gradable_with_countback`) |
| `adaptive` | `qbehaviour_adaptive` | Cada envío se califica; `adjusted_fraction = fraction - penalty*prevtries`; la nota es el **máximo histórico** (`max($prevbest, ...)`) |
| `adaptivenopenalty` | extiende adaptive | Igual sin penalización (Modo adaptativo sin penalizaciones) |
| `manualgraded` | `qbehaviour_manualgraded` | Para tipos no automáticos (essay): `needsgrading` hasta `manual_grade` |
| `informationitem` | | Preguntas "descripción", sin nota |
| `missing` | | Fallback si falta el plugin |

Contratos clave (`question/behaviour/behaviourbase.php`): `is_compatible_question()`, `can_finish_during_attempt()`, `process_action(pendingstep)` -> `process_comment | process_finish | process_save | process_submit`, `get_min_fraction/get_max_fraction`, `summarise_action()`, `init_first_step()`, `apply_attempt_state()` (reanudar desde datos), `get_expected_data()` (qué campos POST acepta).

## 4. Tipos de pregunta (`question/type/*`, plugins `qtype_*`)

Lista en 5.0 (carpetas reales): `multichoice`, `truefalse`, `shortanswer`, `numerical`, `essay`, `match`, `ddwtos` (arrastrar palabras), `gapselect`, `ddimageortext`, `ddmarker`, `multianswer` (cloze), `calculated`, `calculatedmulti`, `calculatedsimple`, `ordering` (ya en núcleo), `description` (no califica), `random` y `randomsamatch` (marcadores), `missingtype`.

Dos jerarquías PHP por tipo:

- `qtype_X extends question_type` (`questiontype.php`): **persistencia/edición**: `save_question_options()`, `get_question_options()`, `extra_question_fields()` (tabla/columnas extra), `make_question($questiondata)` -> objeto de dominio, `delete_question()`, `is_usable_by_random()`, `is_manual_graded()`, `get_random_guess_score()`, `can_analyse_responses()`.
- `qtype_X_question extends question_definition...` (`question.php`): **dominio y calificación**: interfaces `question_manually_gradable` / `question_automatically_gradable` (+ `_with_countback`), bases `question_with_responses` -> `question_graded_automatically` -> `question_graded_by_strategy` (usa `question_first_matching_answer_grading_strategy` y `question_response_answer_comparer`). Métodos: `start_attempt(question_attempt_step $step,$variant)`, `apply_attempt_state()`, `get_expected_data()`, `summarise_response()`, `is_complete_response()`, `is_gradable_response()`, `is_same_response()`, `grade_response($response)` -> `[fraction, state]`, `get_correct_response()`, `classify_response()` (análisis estadístico), `check_file_access()`.
- `qtype_X_renderer` (`renderer.php`) + `qbehaviour_*_renderer`: HTML por tipo/comportamiento (formulación, feedback, controles).

Esquema por tipo (tablas `install.xml`):

| Qtype | Tablas propias |
|---|---|
| multichoice | `qtype_multichoice_options` (`single`, `shuffleanswers`, `answernumbering`, feedback combinado correct/partial/incorrect, `shownumcorrect`) + `question_answers` (con `fraction`) |
| truefalse | `question_truefalse(trueanswer,falseanswer ids -> question_answers)` |
| shortanswer | `qtype_shortanswer_options(usecase)` + `question_answers` con comodines `*` |
| numerical | `question_numerical(answer, tolerance)`, `question_numerical_options`, `question_numerical_units(multiplier, unit)` |
| essay | `qtype_essay_options` (`responseformat`, `attachments`, `minwordlimit/maxwordlimit`, `graderinfo`, `responsetemplate`, `filetypeslist`) |
| match | `qtype_match_subquestions(questiontext, answertext)` + options |
| ddwtos / gapselect | opciones + `question_answers` (grupos) |
| ddimageortext / ddmarker | `*_drags`, `*_drops` (`xleft`,`ytop`,`shape`,`coords`) |
| multianswer (cloze) | `question_multianswer(sequence)` y **subpreguntas** como filas `question.parent=padre` |
| calculated* | `question_calculated`, `question_dataset_definitions`, `question_dataset_items`, `question_datasets` (conjuntos de valores = **variantes**, `question_attempts.variant`) |
| ordering | `qtype_ordering_options` (`selecttype`, `gradingtype`, `numberingstyle`...) |

> [!note] Variantes
> `question_attempts.variant` + `question_variant_selection_strategy` (aleatoria, por usuario...) permiten que el mismo `question` genere datos distintos (preguntas calculadas). `get_num_variants()`/`start_question($slot,$variant)`.

## 5. Flujo de render y corrección (resumen ejecutable)

1. Quiz crea `question_usage_by_activity`, `add_question($questiondef,$maxmark)` por slot (`question_bank::load_question($id)` crea el objeto vía `qtype->make_question()`); `start_all_questions()` -> cada `qa->start()` crea el step 0 con `init_first_step` (p.ej. `_order` barajado) y guarda `questionsummary`, `rightanswer`.
2. Render: `$quba->render_question($slot,$options,$number)` -> `qa->render()` -> `behaviour->render()` -> `qtype_renderer->formulation_and_controls()`; el nombre de campo lleva prefijo `q{usageid}:{slot}_` (`get_field_prefix`) y `sequencecheck` (anti-doble envío).
3. POST: `process_all_actions()`: `extract_responses()` -> `qa->process_action($data)` crea `pending_step`, el comportamiento lo clasifica (`todo/invalid/complete`) o califica; `validate_sequence_number()` descarta duplicados.
4. Autosave: `process_all_autosaves()` guarda sin pasar a calificar; `is_autosave_required()`.
5. Cierre: `finish_all_questions()`; manual: `manual_grade($slot,$comment,$mark)` crea un step con `-comment`, `-mark`, `-maxmark`.
6. Total: `get_total_mark()` suma `mark = fraction*maxmark`; el quiz lo copia a `quiz_attempts.sumgrades` ([[moodle-cuestionario]]).
7. Regrade: `regrade_question($slot,$finished,$newmaxmark)` reproduce los steps del intento sobre la definición actual u otra versión (`regrade_question` con `validate_can_regrade_with_other_version`).

## 6. Formatos de import/export (`question/format/*`, plugins `qformat_*`)

Base `qformat_default` (`question/format.php`): `importprocess()`, `readdata()`, `readquestions($lines)`, `exportprocess()`, `writequestion($q)`, `provide_import()/provide_export()`.

| Formato | Clase | Notas |
|---|---|---|
| `xml` | `qformat_xml` | **Moodle XML**: único fiel; cubre todos los tipos nativos, tags, `idnumber`, feedback, archivos embebidos en base64 |
| `gift` | `qformat_gift` | Texto plano: `::Título:: Enunciado { =correcta ~incorrecta #feedback }`, numéricas `{#3.14:0.01}` |
| `aiken` | `qformat_aiken` | Solo opción única `A) ...` + `ANSWER: B` |
| `missingword` | `qformat_missingword` | Legacy |
| `blackboard_six` | `qformat_blackboard_six_file` | Paquetes Blackboard |
| `multianswer` | `qformat_multianswer` | Cloze desde texto |
| `xhtml` | `qformat_xhtml` | Solo export de lectura |

Las UIs están en `question/bank/importquestions`, `exportquestions`, `exporttoxml`.

## 7. Estadísticas (`question/classes/statistics/`, `mod/quiz/report/statistics`)

Tablas `question_statistics` (facilidad `facility`, `sd`, `discriminationindex`, `discriminativeefficiency`, `effectiveweight`, `randomguessscore`, `negcovar`), `question_response_analysis` y `question_response_count` (respuestas clasificadas por `whichtries`, `variant`, `subqid`). `classify_response()` por tipo alimenta el análisis de distractores.

## Lecciones para la nueva plataforma

- **Replicar** la estructura *usage -> question_attempt -> step -> step_data* como **event sourcing ligero**: `question_attempt_steps` append-only con `state`, `fraction`, `created_at`, `user_id` y `data jsonb` (en vez de EAV `step_data`). Mantener el prefijo semántico (respuesta del tipo vs. vars del comportamiento vs. caché) como claves separadas `{"response":{}, "behaviour":{}, "cache":{}}`.
- **Replicar** la separación `QuestionType` (qué es la pregunta y cómo se califica una respuesta) vs `Behaviour` (cuándo y con qué penalización). En Spring: `interface QuestionType { Grade grade(Question q, Response r); ... }` + `interface AttemptBehaviour { Step process(Attempt a, Action act); }` registrados como beans; empezar con `deferredfeedback` (examen), `interactive` (práctica con pistas/penalización) y `manualgraded`.
- **Replicar** que el primer step congela el estado derivado (orden barajado, variante) para que revisión y regrade sean deterministas; guardar `question_version_id`, `maxmark`, `variant` en el `question_attempt`.
- **Replicar** `question_display_options` como `ReviewOptions` calculadas por el servidor según fase del intento (durante/inmediato/después/cerrado) y rol; **nunca** enviar al cliente datos de corrección que no deba ver (en Moodle se filtra en servidor al renderizar).
- **Evitar**: 20+ tablas `qtype_*_options` con feedback combinado repetido; EAV `step_data`; clases PHP con renderers HTML. En su lugar: `content jsonb` por versión con schema por `qtype` y renderizado en React (componentes `QuestionMultiChoice`, `QuestionEssay`, ...).
- **Mapeo front**: autosave periódico (PUT `/attempts/{id}/autosave`) con `sequencecheck` (número de secuencia) para idempotencia; el cliente envía solo la respuesta, el servidor decide el estado.
- **Import/Export**: implementar al menos Moodle XML (lectura) y GIFT/Aiken como `QuestionFormatImporter` (strategy), pues hay mucho contenido existente; guardar `idnumber`/`stamp` para reimportaciones idempotentes.
- Dejar listo `classify_response` (clasificación de respuestas) en la interfaz para analíticas de ítems desde el inicio.

## Rutas clave en el código

- `question/engine/lib.php`, `questionusage.php`, `questionattempt.php`, `questionattemptstep.php`, `states.php`, `datalib.php`, `bank.php`.
- `question/behaviour/behaviourbase.php`, `behaviourtypebase.php`, `rendererbase.php`; `question/behaviour/{deferredfeedback,interactive,adaptive,immediatefeedback,deferredcbm,manualgraded,...}/behaviour.php`.
- `question/type/questiontypebase.php`, `questionbase.php` (interfaces y bases de calificación), `question/type/*/{questiontype,question,renderer}.php`, `*/db/install.xml`.
- `question/format.php`, `question/format/{xml,gift,aiken,...}/format.php`.
- `question/classes/statistics/`, `question/engine/upgrade.txt`, `question/UPGRADING.md`.
- `lib/questionlib.php`, `lib/db/install.xml` (`question_usages`, `question_attempts`, `question_attempt_steps`, `question_attempt_step_data`).
