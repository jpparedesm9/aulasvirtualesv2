---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, evaluacion, calificaciones, gradebook]
---

# Moodle 5.0 — Libro de calificaciones (gradebook): modelo y motor

Parte de [[moodle-00-mapa]]. Relacionadas: [[moodle-calificacion-avanzada-reportes]], [[moodle-cuestionario]], [[moodle-tareas]], [[moodle-otras-actividades-evaluativas]], [[moodle-evaluacion-modelo-postgresql]].

El gradebook es un **subsistema desacoplado**: las actividades (quiz, assign, forum...) guardan sus propias notas y las **publican** al libro mediante una API única (`grade_update()`). El libro calcula agregados y totales de forma asíncrona respecto a quien produjo la nota. Código en `lib/gradelib.php` (API pública, 1702 líneas), `lib/grade/*.php` (clases de dominio) y `grade/` (UI, informes, import/export).

## 1. Tablas (definidas en `lib/db/install.xml`)

| Tabla | Rol | Campos relevantes |
|---|---|---|
| `grade_items` | Una **columna** del libro | `courseid`, `categoryid`, `itemtype` (`mod`,`manual`,`category`,`course`; también `blocks` y otros de plugins), `itemmodule` (`quiz`), `iteminstance`, `itemnumber` (distingue varias notas de una misma actividad), `gradetype` (0 none, 1 value, 2 scale, 3 text), `grademax/grademin/gradepass`, `scaleid`, `outcomeid`, `calculation` (fórmula), `multfactor/plusfactor`, `aggregationcoef/aggregationcoef2` (peso / crédito extra), `sortorder`, `display`, `decimals`, `hidden`, `locked`, `locktime`, `needsupdate`, `weightoverride`, `idnumber` |
| `grade_grades` | Una **celda** (ítem x usuario), UNIQUE(`userid`,`itemid`) | `rawgrade` (lo que envió el módulo), `rawgrademax/min/scaleid` (rango vigente al guardar), `finalgrade` (cache calculada), `overridden`, `excluded`, `locked`, `locktime`, `hidden`, `exported`, `feedback(+format)`, `information`, `aggregationstatus` (`unknown/dropped/novalue/used`), `aggregationweight`, `deductedmark` (5.0, penalizaciones) |
| `grade_categories` | Árbol jerárquico de agrupación | `parent`, `depth`, `path` (`/1/2/3`), `fullname`, `aggregation`, `keephigh`, `droplow`, `aggregateonlygraded`, `aggregateoutcomes` |
| `grade_outcomes` / `grade_outcomes_courses` | Resultados de aprendizaje (competencias "ligeras") ligados a una `scale` | `courseid` NULL = global |
| `scale` | Escala cualitativa: `scale` es CSV de textos ordenados ("No cumple,Parcial,Cumple") | `courseid=0` global |
| `grade_letters` | Cortes de letra por contexto (`contextid`, `lowerboundary`, `letter`) | |
| `grade_settings` | Preferencias por curso (nombre/valor) | `grade_get_setting()` |
| `grade_*_history` (`grade_items_history`, `grade_grades_history`, `grade_categories_history`, `grade_outcomes_history`, `scale_history`) | **Tablas espejo** + `action` (1 insert, 2 update, 3 delete), `oldid`, `source`, `loggeduser`, `timemodified` | Alimentan el informe Historial |
| `grade_import_values`, `grade_import_newitem` | Staging temporal de importación (`importcode`, `importer`) | |

> [!note] Item "curso" y "categoría"
> Cada `grade_category` tiene un `grade_item` espejo (`itemtype='category'`, `iteminstance=categoryid`); la raíz usa `itemtype='course'`. Así los totales participan en el libro igual que cualquier columna y se pueden mostrar, ocultar, bloquear o usar en fórmulas.

## 2. ERD

```mermaid
erDiagram
  course ||--o{ grade_categories : tiene
  grade_categories ||--o{ grade_categories : parent
  grade_categories ||--o{ grade_items : categoryid
  grade_items ||--o{ grade_grades : itemid
  user ||--o{ grade_grades : userid
  scale ||--o{ grade_items : scaleid
  grade_outcomes ||--o{ grade_items : outcomeid
  scale ||--o{ grade_outcomes : scaleid
  grade_items ||--o{ grade_items_history : oldid
  grade_grades ||--o{ grade_grades_history : oldid
  grade_categories ||--|| grade_items : "item category/course"
  course_modules ||..o{ grade_items : "itemmodule+iteminstance+itemnumber"
  grade_items {
    int id PK
    string itemtype "mod|manual|category|course"
    string itemmodule
    int iteminstance
    int itemnumber
    int gradetype
    decimal grademax
    text calculation
    int needsupdate
  }
  grade_grades {
    int id PK
    int itemid FK
    int userid FK
    decimal rawgrade
    decimal finalgrade
    int overridden
    int locked
    int hidden
    decimal deductedmark
  }
```

Identidad natural de un ítem de actividad: `(courseid, itemtype='mod', itemmodule, iteminstance, itemnumber)`. `grade_update()` lo usa como clave de upsert.

## 3. Tipos de ítem y de nota

- `GRADE_TYPE_NONE` (0): no calificable; `GRADE_TYPE_VALUE` (1): numérico entre `grademin` y `grademax`; `GRADE_TYPE_SCALE` (2): valor entero = índice en `scale`; `GRADE_TYPE_TEXT` (3): solo feedback (`lib/grade/constants.php`).
- Los helpers `grade_item::is_gradable()` (nuevo en 5.0.3, MDL-85837/86173) devuelven si es VALUE o SCALE.
- Predicados en `grade_item`: `is_manual_item()`, `is_category_item()`, `is_course_item()`, `is_external_item()` (`itemtype='mod'`), `is_outcome_item()`, `is_calculated()`, `is_overridable_item()`, `is_raw_used()`.
- Los ítems **manuales** solo tienen `finalgrade` (sin `rawgrade`); los **mod** tienen `rawgrade` + `finalgrade`; los de **categoría/curso** son derivados.

## 4. Pipeline de una nota: raw -> final -> agregado

1. El módulo llama `grade_update($source,$courseid,$itemtype,$itemmodule,$iteminstance,$itemnumber,$grades,$itemdetails)` (ver §6).
2. `grade_item::update_raw_grade()` guarda `rawgrade` (+ `rawgrademax/min/scaleid`), crea `grade_grades` si no existe, escribe historial, y calcula `finalgrade = adjust_raw_grade(raw,min,max)`: reescala a `grademin/max` del ítem, aplica `multfactor/plusfactor`, `bounded_grade()`.
3. Si el ítem tiene `calculation`, o hay categorías padre, el cambio marca `needsupdate=1` en la cadena hasta el ítem curso (`grade_item::force_regrading()`, `grade_category::force_regrading()`).
4. `grade_regrade_final_grades($courseid)` recalcula todo lo marcado (§5).
5. Lectura: `grade_grades.finalgrade` es **cache**; si `overridden>0` manda el valor puesto a mano en el libro; si `locked>0` no se recalcula.

> [!tip] Estados por celda que el modelo nuevo debe soportar
> `rawgrade` (origen), `finalgrade` (efectiva), `overridden` (timestamp), `excluded` (timestamp, fuera de la agregación), `locked`/`locktime`, `hidden` (0, 1 o timestamp "oculto hasta"), `exported`.

## 5. Recalculo (`grade_regrade_final_grades`, `lib/gradelib.php:1162`)

Algoritmo:

- Si `grade_item::fetch_course_item($courseid)->needsupdate == 0` -> no hace nada (flag barata en la raíz).
- Llama `pre_regrade_final_grades()` en las categorías de más profundas a menos (`krsort` por `depth`).
- Marca `needsupdate=1` en ítems de categoría, curso y calculados; calcula `depends_on()` por ítem (`grade_item::depends_on`).
- Itera hasta que todos estén "finales": un ítem solo se recalcula cuando **todas sus dependencias** ya son finales (orden topológico implícito). Dependencias circulares -> error acumulado.
- Despacho en `grade_item::regrade_final_grades()` (`lib/grade/grade_item.php:812`): locked -> omitir; `is_calculated()` -> `compute()` (fórmula); categoría/curso -> `grade_category::generate_grades()`; manual -> nada; normal -> reconvierte `raw` en `final` salvo celdas `locked`/`overridden`.
- Dispara el evento `\core\event\user_graded` por cada final que cambia (`grade_floats_different`).
- **5.0 novedad (MDL-81714)**: parámetro `bool $async`; el regrado completo de curso se encola como tarea adhoc `\core_course\task\regrade_final_grades` (con `stored_progress`) para no bloquear la UI. Hay modo incremental por `userid` + `$updated_item` (fast path) que se aborta si el ítem curso ya tenía `needsupdate`.

## 6. API de módulos (el "contrato" actividad -> libro)

```php
// lib/gradelib.php:64
grade_update('mod/quiz', $courseid, 'mod', 'quiz', $quiz->id, 0,
             $grades,   // [userid => ['userid'=>..,'rawgrade'=>..,'feedback'=>..,'datesubmitted'=>..,'dategraded'=>..]]
             $itemdetails); // itemname, idnumber, gradetype, grademax, grademin, scaleid, hidden, deleted, reset
```

- Retorna `GRADE_UPDATE_OK/FAILED/MULTIPLE/ITEM_LOCKED`.
- Solo se pueden cambiar vía API: `itemname, idnumber, gradetype, grademax, grademin, scaleid, multfactor, plusfactor, deleted, hidden`. `reset` borra todas las notas (incluso bloqueadas). `rawgrade=null` significa "sin calificar".
- Cada módulo implementa por convención: `mod_grade_item_update($instance,$grades=null)`, `mod_update_grades($instance,$userid=0,$nullifnone=true)` (re-publica desde las tablas propias), `mod_grade_item_delete($instance)`, `mod_get_user_grades()`. Ver `quiz_grade_item_update` (`mod/quiz/lib.php:670`), `assign_grade_item_update` (`mod/assign/lib.php:1026`), `forum_grade_item_update` (`mod/forum/lib.php:805`, `itemnumber` 0 = rating, 1 = nota del foro), `workshop` (itemnumber 0 envío, 1 evaluación).
- `grade_grab_course_grades()`/`grade_update_mod_grades()` reconstruyen el libro llamando a esos `*_update_grades`: **las tablas propias del módulo son la fuente de verdad, el libro es una proyección**.
- Visibilidad: el quiz traduce sus opciones de revisión a `hidden` (1, 0 o `timeclose` = "oculto hasta") dentro de `quiz_grade_item_update`.
- Feature flags en `mod_supports()`: `FEATURE_GRADE_HAS_GRADE`, `FEATURE_GRADE_OUTCOMES`, `FEATURE_ADVANCED_GRADING`, `FEATURE_CONTROLS_GRADE_VISIBILITY`, `FEATURE_GRADE_HAS_PENALTY` (5.0).

### Componente gradeitem (4.x/5.0, grading desde la UI unificada)

`grade/classes/component_gradeitem.php` + `component_gradeitems.php` definen un contrato para que el panel de calificación moderno (assign, forum) lea/escriba notas: `is_grading_enabled()`, `user_can_grade()`, `get_grade_for_user()`, `store_grade()`, `get_advanced_grading_instance()`, `check_grade_validity()`, `is_using_scale()`, `is_using_advanced_grading()`. Mapeos itemnumber en `grade/classes/local/gradeitem/itemnumber_mapping.php`, `advancedgrading_mapping.php`, `fieldname_mapping.php`.

## 7. Agregación por categoría (`grade_category`, constantes en `lib/grade/constants.php`)

| Const | Valor | Método | Notas |
|---|---|---|---|
| `GRADE_AGGREGATE_MEAN` | 0 | Media de notas | Peso igual; |
| `GRADE_AGGREGATE_MEDIAN` | 2 | Mediana | |
| `GRADE_AGGREGATE_MIN` / `MAX` | 4 / 6 | Mínima / máxima | |
| `GRADE_AGGREGATE_MODE` | 8 | Moda | |
| `GRADE_AGGREGATE_WEIGHTED_MEAN` | 10 | Media ponderada (peso manual `aggregationcoef`) | |
| `GRADE_AGGREGATE_WEIGHTED_MEAN2` | 11 | Media ponderada simple (usa grademax como peso) | |
| `GRADE_AGGREGATE_EXTRACREDIT_MEAN` | 12 | Media con crédito extra | |
| `GRADE_AGGREGATE_SUM` | 13 | **Natural** (suma de puntos; default moderno) | Ajusta `grademax` de la categoría = suma de máximos (`auto_update_max()`) |

Opciones por categoría: `droplow` (descartar N peores), `keephigh` (conservar N mejores), `aggregateonlygraded` (ignorar vacíos), `aggregateoutcomes`. Implementación: `aggregate_grades()` -> `aggregate_values_and_adjust_bounds()` -> `aggregate_values()` (`lib/grade/grade_category.php:605,1028,1504`); `apply_limit_rules()` aplica drop/keep; `set_usedinaggregation()` persiste `aggregationstatus` y `aggregationweight` por celda (para mostrar "peso aportado" y "descartada"). Los pesos de cada ítem viven en el ítem (`aggregationcoef`, `aggregationcoef2`, `weightoverride`), no en la categoría.

## 8. Cálculos con fórmula

- `grade_items.calculation` guarda texto tipo `=sin(square([[gi20]])) + [[gi30]]`; internamente se normaliza a ids `##gi{id}##` (`normalize_formula`/`denormalize_formula`, usa `idnumber` en la UI: `[[idnumber]]`).
- Motor: `calc_formula` (`lib/mathslib.php`) sobre `lib/evalmath/evalmath.class.php`. Funciones: `sqrt abs ln log exp floor ceil sin/cos/...`, `average`, `max`, `min`, `sum`, `round`, `if`(`ifthenelse`), `and/or`, `rand_int`, etc.
- `grade_item::compute()` agrupa `grade_grades` por usuario, evalúa la fórmula con `finalgrade` de los ítems usados; null cuenta como 0 ("estilo spreadsheet") salvo que **todas** las entradas sean null; `validate_formula()` detecta referencias a ítems inexistentes (`[[` residual -> ítem faltante).
- Riesgo: la UI de fórmulas depende de ids/idnumber; renombrar o borrar un ítem rompe cálculos silenciosamente.

## 9. Visualización, bloqueo, ocultación, overrides

- `display` (ítem y preferencia de curso): `GRADE_DISPLAY_TYPE_REAL` 1, `PERCENTAGE` 2, `LETTER` 3, y combinaciones `REAL_PERCENTAGE` 12, `REAL_LETTER` 13, `PERCENTAGE_REAL` 21, `PERCENTAGE_LETTER` 23, `LETTER_REAL` 31, `LETTER_PERCENTAGE` 32; 0 = heredar. Formateo en `grade_format_gradevalue*()`. `decimals` por ítem/curso. Letras: `grade_get_letters($context)` busca en contexto módulo->curso->categoría->sistema.
- `hidden`: 0, 1 o timestamp (oculto hasta). Totales con ocultos: `GRADE_REPORT_HIDE_TOTAL_IF_CONTAINS_HIDDEN` / `SHOW_TOTAL_IF_CONTAINS_HIDDEN` / `SHOW_REAL_TOTAL_IF_CONTAINS_HIDDEN`.
- `locked` (timestamp) y `locktime` (bloqueo automático futuro; `check_locktime()` al final del regrade). Un ítem bloqueado ignora actualizaciones de módulo (`GRADE_UPDATE_ITEM_LOCKED`).
- `overridden`: la nota editada en el libro no se pisa con regrade, pero `rawgrade` sigue actualizándose. `excluded`: se omite de agregados.
- `gradepass` alimenta finalización por aprobado (completion) y colores.
- `grade_get_date_for_user_grade()` (`lib/gradelib.php:1692`) resuelve la fecha mostrada.

## 10. Historial y trazabilidad

Cada insert/update/delete en `grade_items`, `grade_grades`, `grade_categories`, `grade_outcomes`, `scale` escribe una fila espejo con `action`, `source` (p. ej. `mod/quiz`, `system`, `gradepenalty`, `import`), `loggeduser`. `grade_recover_history_grades()` restaura notas tras re-matrícula. Informe: [[moodle-calificacion-avanzada-reportes]].

## Lecciones para la nueva plataforma

- **Replicar** la separación "módulo = fuente de verdad, libro = proyección". Definir un puerto interno `GradePublisher.publish(courseId, itemKey, grades[], itemDetails)` con clave natural `(courseId, sourceType, sourceId, itemNumber)`; implementarlo como servicio Spring invocado por eventos de dominio (`QuizAttemptGraded`, `SubmissionGraded`) vía outbox o `@TransactionalEventListener`.
- **Replicar** `raw_grade` vs `final_grade` vs flags `overridden/excluded/locked/hidden` en `grade_grades` (tabla `grade_entries`) y `aggregation_status/aggregation_weight` para transparencia al estudiante.
- **Evitar** el recalculo "todo el curso con flag `needsupdate` en la raíz". Mejor: recalcular por (curso, usuario) de forma incremental en un job asíncrono (cola, p. ej. Spring `@Async` + tabla `regrade_queue` o Kafka/Postgres `LISTEN/NOTIFY`), con orden topológico del árbol de categorías precalculado (columna `path` ltree).
- **Evitar** fórmulas guardadas como texto con ids embebidos; si hacen falta, usar un DSL seguro (SpEL restringido o expresiones tipo CEL) con validación de dependencias y detección de ciclos al guardar.
- **Mapeo PostgreSQL**: `grade_categories.path` como `ltree`, `numeric(12,5)` para notas, `timestamptz` en vez de enteros "0 = no, timestamp = sí" (usar `overridden_at`, `locked_at`, `hidden_until`, `excluded_at` nullables). Tablas de historial como append-only (ver [[moodle-evaluacion-modelo-postgresql]]).
- **Next.js**: la vista "grader" (matriz usuarios x ítems) requiere paginación y edición en línea con actualización optimista; exponer un endpoint de agregados por categoría para no recalcular en el cliente.
- Incluir desde el día 1 el enum de agregación (`MEAN, WEIGHTED_MEAN, SUM_NATURAL, MEDIAN, MIN, MAX, MODE, EXTRA_CREDIT`) con strategy pattern, y `droplow/keephigh`.
- Soportar `scale` y `grade_letters` como entidades de primera clase con alcance (sistema/curso/categoría) en lugar de CSV de textos.

## Rutas clave en el código

- `lib/gradelib.php` — `grade_update`, `grade_regrade_final_grades`, `grade_get_grades`, `grade_format_gradevalue`.
- `lib/grade/grade_item.php`, `grade_grade.php`, `grade_category.php`, `grade_outcome.php`, `grade_scale.php`, `grade_object.php`, `constants.php`.
- `lib/mathslib.php`, `lib/evalmath/evalmath.class.php` — motor de fórmulas.
- `lib/db/install.xml` (líneas ~1939-2530) — esquema `grade_*`, `scale`.
- `grade/classes/component_gradeitem.php`, `grade/classes/local/gradeitem/*`.
- `grade/edit/tree/` — UI de categorías/ítems/cálculo; `grade/edit/{letter,scale,outcome,settings}`.
- `grade/UPGRADING.md` — novedades 5.0 (async regrade, `is_gradable`).
- `mod/*/lib.php` — `*_grade_item_update` por actividad.
