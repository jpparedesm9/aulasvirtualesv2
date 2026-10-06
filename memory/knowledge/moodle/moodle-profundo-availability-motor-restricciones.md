---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, availability, restricciones, modinfo]
---

# Moodle 5.0.11 en profundidad: motor de restricción de acceso (`availability`)

> [!info] Alcance
> Profundiza lo ya resumido en [[moodle-grupos-cohortes-restricciones]] (sección 3) y [[moodle-actividades-contrato-core]]. Aquí está el **algoritmo real**: evaluación del árbol, cálculo de "mostrar u ocultar", textos de motivo, cacheo, invalidación, cada condición con sus campos y casos límite. Compañeras: [[moodle-profundo-finalizacion-motor-estados]] y [[moodle-profundo-diseno-equivalente-restricciones-finalizacion]]. Contexto de caché: [[moodle-rendimiento-cache-modinfo-reuso]].

## 1. Panorama de clases (`availability/classes/`)

| Clase | Rol | Notas clave |
|---|---|---|
| `info` (abstracta) | Contenedor de **un** JSON de restricciones + `course` + `visible` | Decodifica perezosamente (`get_availability_tree`), expone `is_available(&$information,$grabthelot,$userid,$modinfo)`, `filter_user_list`, `get_user_list_sql`, `update_after_restore`, `update_dependency_id_across_course`, `convert_legacy_fields` |
| `info_module` | Restricción de una **actividad** (`course_modules.availability`) | Contexto = `context_module`; al filtrar usuarios **intersecta con la restricción de su sección**; capability de bypass `moodle/course:ignoreavailabilityrestrictions` |
| `info_section` | Restricción de una **sección** (`course_sections.availability`) | Contexto = curso; mismo bypass |
| `tree_node` (abstracta) | Nodo del árbol: `check_available`, `is_available_for_all`, `save`, `update_dependency_id`, `include/update_after_restore`, `is_applied_to_user_lists`, `filter_user_list`, `get_user_list_sql` | Por defecto un nodo **NO** participa en filtrado de listas de usuarios |
| `tree` | Nodo interno con operador `& \| !& !\|` y lista de hijos | Raíz lleva `show` o `showc[]` |
| `condition` (abstracta) | Hoja. Contrato: `is_available($not,$info,$grabthelot,$userid)`, `get_description($full,$not,$info)`, `get_debug_string`, `save` | `check_available` envuelve el booleano en un `result(allow,$this)` |
| `result` | Resultado de evaluación: `available` + conjunto `shownodes` (nodos a explicar) | `filter_nodes()` selecciona qué hijos se describen al estudiante |
| `capability_checker` | Cachea usuarios con una capability en un contexto (para el bypass al filtrar listas) | Una consulta por capability |
| `multiple_messages` | Renderable para listas "debe cumplir todo/alguno de" | Plantilla en `availability/templates` |

El subplugin de cada condición vive en `availability/condition/<tipo>/classes/condition.php` (clase `availability_<tipo>\condition`). **En 5.0.11 no hay subplugins `mod/*/availability`** (verificado: ningún `mod/*/availability*` ni `local/*/availability`); las seis condiciones son `date, grade, completion, group, grouping, profile`.

## 2. Estructura JSON y validación

```
raiz := { "op": "&" | "|" | "!&" | "!|",
          "c": [ hoja | subárbol ... ],
          // SOLO en la raíz:
          "showc": [bool ...]   // si op ∈ { &, !| }  -> uno por hijo, misma longitud que c
          "show":  bool }       // si op ∈ { |, !& }  -> uno para todo el árbol
subárbol := { "op": ..., "c": [...] }          // sin show/showc
hoja     := { "type": "<plugin>", ...campos }
```

Reglas del constructor `tree::__construct` (`availability/classes/tree.php:137`):

- Estructura inválida (falta `op`, `op` desconocido, falta `showc`/`show`, `showc` no bool, longitudes distintas `c`/`showc`) → `coding_exception`. Es decir: **el JSON se valida estrictamente**.
- Hoja con `type` cuyo plugin no está habilitado o no tiene clase: con `$lax=true` (carga de BD) se **descarta en silencio** (y se elimina también su `showc[index]`); con `$lax=false` (guardado desde formulario, `course/modlib.php:108` y `:658`: `new tree(json_decode(..))`) lanza excepción.
- Si tras guardar el árbol queda **vacío** (`is_empty`), se guarda `NULL` (ahorra BD). Un árbol sin hijos al evaluar = disponible (`check_available` devuelve `result(true)`).
- Habilitación global: `$CFG->enableavailability` (por defecto 1). Si está apagado, `cm_info::obtain_dynamic_data` fija `available=true` sin evaluar (`lib/modinfolib.php:2621`).
- Editor: `availability/classes/frontend.php` (+ AMD/YUI) arma un `<textarea name="availabilityconditionsjson">`; `report_validation_errors` (L169) solo propaga los errores generados por el JS.

> [!warning] Conversión de formularios legados
> `info::convert_legacy_fields` (L469) convierte columnas antiguas (`availablefrom/availableuntil/showavailability/groupmembersonly`) a `{"op":"&","showc":[...],"c":[date/group/grouping]}`: *"desde"* se muestra solo si `showavailability`, *"hasta"* y *grupo* siempre ocultan (`showc=false`). Útil como ejemplo de migración de datos antiguos.

## 3. Evaluación del árbol

### 3.1 Banderas lógicas (`tree::get_logic_flags`, L579)

La negación se **propaga hacia las hojas** aplicando De Morgan, de modo que cada hoja recibe `$not` y decide por sí misma.

| `op` | `negative` | `and` base | `innernot` (con `not` externo = false) | operador efectivo sobre hijos |
|---|---|---|---|---|
| `&` | no | AND | false | AND de hijos |
| `\|` | no | OR | false | OR de hijos |
| `!&` | sí | AND | true | **OR** de hijos negados (= NOT(AND)) |
| `!\|` | sí | OR | true | **AND** de hijos negados (= NOT(OR) = "ninguna de") |

`innernot = negative ? !not : not` y, si `innernot`, `and = !and`. Un `!` anidado dentro de otro `!` se cancela.

### 3.2 `tree::check_available` (L245)

```text
check_available(not, info, grabthelot, userid):
  si no hay hijos: return result(true)
  (innernot, andop) = logic_flags(not)
  allow = andop ? true : false
  totallyhide = !this.show                       # solo la raíz con op | o !& puede tener show=false
  failed = []
  para cada (index, child):
      r = child.check_available(innernot, info, grabthelot, userid)
      si !r.available:
          failed.add(r)
          si showchildren != null Y !showchildren[index]: totallyhide = true   # "false gana"
      si andop Y !r.available:  allow = false     # NO corta: sigue acumulando mensajes
      sino si !andop Y r.available: allow = true; break   # OR corta al primer éxito
  si allow:           return result(true)
  si totallyhide:     return result(false)         # sin nodos -> sin mensaje
  sino:               return result(false, this, failed)   # nodos a explicar = este + los hijos fallidos
```

Propiedades importantes:

- **AND no hace cortocircuito** (evalúa todos los hijos aunque uno ya falló) porque necesita *todos* los motivos de fallo y todos los `showc`. Con 6 condiciones de nota/finalización esto implica 6 evaluaciones por actividad por usuario (mitigadas por cachés, ver §6).
- **OR sí corta** al primer hijo disponible; si ninguno cumple, se explican **todos**.
- `showc` solo se consulta en la raíz (los subárboles no llevan `show`): en hijos anidados el comportamiento "ocultar del todo" lo decide el `showc` del hijo raíz que los contiene (el subárbol completo es un hijo).
- "Falso gana": basta que **un** hijo fallido tenga `showc=false` para ocultar del todo, aunque otros fallidos sean `showc=true`.

### 3.3 Cómo se calcula "show/showc" y la descripción del motivo

1. `info::is_available` (L175) llama a `tree.check_available(false,...)`. Si falla y `$this->visible` (la actividad/sección es visible) genera `information = tree.get_result_information(info, result)`; si la actividad está **oculta** (`visible=0`) **no** se calcula texto (L: `if ($this->visible)`).
2. Si `result(false)` vino sin nodos (por `totallyhide`), el texto es cadena vacía ⇒ en `cm_info` `availableinfo=''` ⇒ el alumno no ve nada (`uservisible=false`, `uservisibleoncoursepage=false`).
3. Si hay nodos, `get_full_information_recursive` filtra los hijos con `result.filter_nodes`; si queda **un solo** hijo, se muestra sin envoltorio ("Disponible desde el …") usando `get_standalone_description`; si hay varios, se usa `multiple_messages` ("Debe cumplir **todos/alguno** de los siguientes…"). La vista de **staff** (`get_full_information`) muestra todos los hijos, añade el marcador `hidden_marker` ("No se muestra a los estudiantes") donde `showc=false`/`show=false`.
4. Los textos usan marcadores perezosos (`<AVAILABILITY_CMNAME_n/>`, `<AVAILABILITY_FORMAT_STRING>`, `<AVAILABILITY_CALLBACK type=..>`) que `info::format_info` (L724) resuelve **después** (nombre de actividad con enlace solo si `has_view() && uservisible`). Esto permite cachear el texto sin depender del usuario/idioma.

Ejemplo: `{"op":"|","show":false,"c":[grupo A, completion X]}` y usuario sin ninguno ⇒ `result(false)` sin nodos ⇒ actividad **invisible**. Con `show:true` ⇒ aparece en gris con "Debe pertenecer al grupo A **o** haber completado X".

```mermaid
flowchart TD
  A[cm_info.obtain_dynamic_data<br/>modinfolib.php:2621] --> B{enableavailability?}
  B -- no --> Z[available = true]
  B -- si --> C[info_module.is_available<br/>grabthelot=true]
  C --> D[decode JSON lax -> tree]
  D --> E[tree.check_available not=false]
  E --> F{tree?}
  F -- hoja --> G[condition.is_available not]
  F -- nodo --> H[get_logic_flags -> innernot, andop]
  H --> I[recorre hijos: AND acumula / OR corta]
  G --> R[result available + nodes]
  I --> R
  R --> S{available?}
  S -- si --> T[seccion padre disponible?]
  S -- no --> U{visible y no totallyhide?}
  U -- si --> V[get_result_information -> availableinfo]
  U -- no --> W[availableinfo = vacio]
  T -- no --> X[available=false<br/>info de la seccion se muestra en la seccion]
  T -- si --> Y[available=true]
  V --> Q[update_user_visible]
  W --> Q
  X --> Q
  Y --> Q
  Q --> Q1{bypass ignoreavailabilityrestrictions<br/>o viewhiddenactivities?}
  Q1 --> Q2[uservisible, uservisibleoncoursepage]
```

## 4. Integración con `cm_info` / `section_info` (modinfo)

Código: `lib/modinfolib.php`.

| Propiedad | Cómo se calcula | Línea |
|---|---|---|
| `cm_info::availability` | Texto JSON crudo; **sí viaja en la caché persistente** del curso (`coursemodinfo`) junto con `visible`, `groupmode`... | ~L1073 / L2563 |
| `available` / `availableinfo` | **Dinámico** (no persistido): `obtain_dynamic_data` → `info_module::is_available($availableinfo, true, $userid, $modinfo)`; luego, si `available`, comprueba que la **sección padre** esté disponible (`section_info::get_available`); si no, `available=false` (sin copiar info: la muestra la sección) | L2621-2660 |
| `uservisible` | `update_user_visible` (L2737): `false` si `deletioninprogress`; `false` si `!visible && !viewhiddenactivities`; `false` si `!available && !ignoreavailabilityrestrictions`; `false` y `availableinfo=''` si **no tiene `mod/<x>:view`** | L2737-2778 |
| `uservisibleoncoursepage` | `uservisible && (visibleoncoursepage ‖ capabilities de gestión)`; **excepción:** un ítem no disponible pero con `availableinfo` no vacío y `visibleoncoursepage` se ve en el curso (gris, sin enlace) | L2772-2778 |
| `section_info::get_available` | `info_section::is_available` + `check_delegated_available` (subsección delegada: exige que el `cm` padre y su sección estén disponibles) + hook del formato `section_get_available_hook` (solo puede **empeorar**, no mejorar, la disponibilidad) | L3555-3584 |

Consecuencias de diseño:

- **El resultado de disponibilidad NO se guarda en BD ni en caché compartida**: se recalcula por (usuario × petición) cuando alguien lee `$cm->uservisible/available`. `get_fast_modinfo($course,$userid)` mantiene hasta `MAX_MODINFO_CACHE_SIZE=10` instancias estáticas por petición (`modinfolib.php:31`), así que listar 50 usuarios en una petición **desaloja** instancias y recalcula.
- Lo que sí se cachea de forma persistente: el JSON estructural (en `coursemodinfo`, invalidado con `rebuild_course_cache`/`cacherev`), las notas del usuario (`availability_grade/scores`, TTL 3600 s), los ítems de nota (`availability_grade/items`), el "previous activity" (`availability_completion/previous_cache`, solo petición) y los datos de finalización (`core/completion`, por `userid_courseid`, TTL 3600 s).
- `grabthelot=true` (siempre desde modinfo): la condición **precarga todo el curso** en una sola consulta (notas de todos los `grade_items` del curso; finalización de todas las actividades vía `get_data($cm,true,$userid)`), en lugar de N consultas.

## 5. Condiciones: campos JSON, semántica y casos límite

> [!note] Convención
> Cada hoja recibe `$not` ya resuelto por el árbol. Una hoja que invierte con `if ($not) $allow = !$allow` lo hace **al final**; las excepciones (bypass de grupos, actividad inexistente) se señalan abajo.

### 5.1 `date` — `availability/condition/date/classes/condition.php`

| Campo | Tipo | Valores |
|---|---|---|
| `d` | string | `">="` (desde, inclusivo) · `"<"` (hasta, exclusivo) |
| `t` | **int** (epoch s) | `is_int` obligatorio |

- `is_available`: `now >= t` / `now < t`; `not` invierte. `is_available_for_all` = igual (no depende del usuario).
- Descripción: si `t` cae en medianoche local (`usergetmidnight(t)==t`) se muestra solo fecha; en "hasta" con fecha-solo se muestra **el día anterior** (porque `<` exclusivo): `show_time(..., $until)` resta 1 día.
- **No participa en `filter_user_list`** (no restringe listados): `is_applied_to_user_lists()=false`.
- Restore: `update_after_restore` suma el `dateoffset` del backup (los cursos copiados desplazan fechas). `update_all_dates($courseid,$shift)` (L245) reescribe fechas de todo el curso y hace `rebuild_course_cache`.
- Tiempo de test inyectable (`set_current_time_for_test`) — patrón útil para tests deterministas.

### 5.2 `grade` — `.../grade/classes/condition.php`

| Campo | Tipo | Significado |
|---|---|---|
| `id` | int | `grade_items.id` (**obligatorio**) |
| `min` | int/float, opcional | nota mínima **en %** (inclusiva: `score >= min`) |
| `max` | int/float, opcional | nota máxima **en %** (**exclusiva**: `score < max`) |

- `score% = (finalgrade - rawgrademin) * 100 / (rawgrademax - rawgrademin)`; sin nota (`finalgrade` NULL) o `rawgrademax == rawgrademin` ⇒ `false` ⇒ condición no cumplida.
- `allow = score!==false && (min null || score>=min) && (max null || score<max)`; después `not` invierte. Por tanto **bajo NOT, un alumno sin nota cumple** ("no tener nota ≥ 50" es verdadero si no hay nota).
- Caso límite clásico: `max=100` **excluye** al que sacó exactamente 100 %.
- Caché por usuario `availability_grade/scores` (clave `userid`, TTL 3600); invalidación **explícita** desde `grade_grade::notify_changed` (`lib/grade/grade_grade.php:1188` → `callbacks::grade_changed($userid)`) y desde `grade_item::notify_changed` (`grade_item.php:2619` → `grade_item_changed($courseid)` borra `items`). Con `grabthelot` hace un `LEFT JOIN grade_items×grade_grades` de todo el curso; sin él, una consulta por ítem.
- Restore: remapea `grade_item` con `backup_ids`; si no existe, pone `id=0` y loguea warning ⇒ condición que **nunca** se cumple.
- `update_dependency_id('grade_items', old, new)` existe para reindexar al duplicar/mover ítems (la función de barrido `info::update_dependency_id_across_course`, L405, está disponible pero en 5.0.11 **ningún código del core la invoca**; solo tests/plugins).

### 5.3 `completion` — `.../completion/classes/condition.php`

| Campo | Valores |
|---|---|
| `cm` | int > 0 = id de la actividad objetivo; `-1` (`OPTION_PREVIOUS`) = "la actividad anterior con seguimiento" |
| `e` | `0` `COMPLETION_INCOMPLETE`, `1` `COMPLETE`, `2` `COMPLETE_PASS`, `3` `COMPLETE_FAIL` |

Tabla de verdad real (`is_available`, L135) sobre `completionstate` del usuario en la actividad objetivo:

| `e` pedido | Estados que lo cumplen |
|---|---|
| 1 (completada) | `COMPLETE`, `COMPLETE_PASS` (**no** `COMPLETE_FAIL`) |
| 0 (no completada) | `INCOMPLETE`, `COMPLETE_FAIL` (**un suspenso cuenta como "no completada"**) |
| 2 (aprobada) | solo `COMPLETE_PASS` |
| 3 (suspendida) | solo `COMPLETE_FAIL` |

- Si la actividad objetivo **no existe** o `deletioninprogress` ⇒ `allow=false` **sin aplicar `not`** (un objetivo borrado bloquea incluso bajo NOT).
- `cm=-1` (previa): `load_course_structure` recorre `modinfo->cms` en orden y asigna a cada actividad la **última actividad anterior con `completion != NONE`** (ignora las que se están borrando); para secciones usa la última del tramo previo; maneja secciones delegadas (subsecciones: la previa de la primera actividad interna es la previa de la actividad contenedora). Se cachea por petición (`previous_cache`, claves `mod_{courseid}` / `sec_{courseid}`). Al restaurar, `update_after_restore` **no** toca `-1`.
- Lee finalización con `completion_info::get_data` → pasa por la caché `core/completion` (solo se usa para el usuario actual) → ver [[moodle-profundo-finalizacion-motor-estados]].
- `completion_value_used($course,$cmid)` (L503): barre todas las restricciones del curso para saber si una actividad es **dependencia** de otra; la UI lo usa para avisar "otras actividades dependen de esta finalización" (`course/classes/output/activity_completion.php:73`).
- No participa en listas de usuarios (`is_applied_to_user_lists=false`).

### 5.4 `group` — `.../group/classes/condition.php`

| Campo | Significado |
|---|---|
| `id` (opcional) | `groups.id`; **ausente = pertenecer a cualquier grupo del curso** |

- `is_available`: si el usuario tiene `moodle/site:accessallgroups` ⇒ `allow=true` **incluso con NOT** (el `if ($not)` queda dentro del `if (!has_capability)`); si no: pertenece al grupo (o a alguno) y NOT invierte. Membresía vía `info::get_groups` → `groups_get_user_groups` (caché por usuario en la instancia).
- `update_after_restore`: si el grupo no se restauró y no existe → `groupid=-1` (nunca se cumple); `include_after_restore` descarta la condición completa si el backup **no incluía grupos** (`task->get_setting_value('groups')`) y la condición apuntaba a uno concreto.
- **Aplica a listas de usuarios** (`is_applied_to_user_lists=true`): `filter_user_list` (PHP, sobre array) y `get_user_list_sql` (SQL con `UNION`/`EXISTS`).

### 5.5 `grouping`

| Campo | Significado |
|---|---|
| `id` | `groupings.id` |
| `activity: true` | (alternativa a `id`) usa el agrupamiento configurado en la propia actividad (`course_modules.groupingid`); lanza `coding_exception` si la actividad no tiene agrupamiento |

- Misma regla de bypass `accessallgroups` + NOT. Membresía: `modinfo->get_groups($groupingid)` (grupos del usuario dentro del agrupamiento). Restore igual que `group` (`-1` si falta).
- Aplica a listas de usuarios.

### 5.6 `profile`

| Campo | Valores |
|---|---|
| `op` | `isequalto`, `contains`, `doesnotcontain`, `startswith`, `endswith`, `isempty`, `isnotempty` |
| `sf` ‖ `cf` | **exactamente uno**: campo estándar (`firstname,lastname,email,city,country,idnumber,institution,department,phone1,phone2,address`) o `shortname` de campo personalizado |
| `v` | string; **prohibido** en `isempty/isnotempty`, **obligatorio** en el resto |

- `is_field_condition_met`: `contains/startswith/endswith/isequalto` son **sensibles a mayúsculas** en PHP (`strpos`, `!==`); `doesnotcontain` con `v` vacío es siempre verdadero; `isempty` usa `empty()` (⇒ `"0"` cuenta como vacío); campo inexistente/invitado ⇒ valor `false` ⇒ condición `false` (bajo NOT se vuelve `true`).
- Valor de custom field ausente ⇒ usa `defaultdata` del campo.
- Para el usuario actual lee de `$USER`/`$USER->profile` (sin consulta); para otros, consulta directa.
- **Aplica a listas de usuarios** y en SQL usa `$DB->sql_like()` cuyo parámetro `$casesensitive` es **true por defecto** ⇒ ❌ corregido (✅ verificado en instancia PostgreSQL, ver [[moodle-validacion-permisos-restricciones-finalizacion]]): en PostgreSQL PHP y SQL coinciden (ambos sensibles); la divergencia aparece solo en motores con collation insensible (MySQL `_ci`) en `contains/startswith/endswith`; igualdad en SQL es `=` (sensible en PostgreSQL). Decidir una semántica única en la nueva plataforma.

## 6. Listados de participantes: `filter_user_list` / `get_user_list_sql`

Usado por listados "quién puede ver esta actividad" (tareas para calificar, suscriptores del foro, destinatarios de feedback/choice, `completion_info::get_user_activities_with_completion`). Referencias: `mod/assign/locallib.php:2424`, `mod/forum/classes/subscriptions.php:491`, `mod/choice/lib.php:520`, `mod/feedback/lib.php:957`.

```text
info_module.filter_user_list(users):
    users1 = info_section(sección del cm).filter_user_list(users)     # primero la sección
    return info.filter_user_list(users1)                              # luego la propia actividad

info.filter_user_list(users):
    si availability == null o !enableavailability: return users
    filtered = tree.filter_user_list(users, not=false, info, checker)
    canviewhidden = checker.get_users_by_capability('moodle/course:ignoreavailabilityrestrictions')
    return { u en users : u en filtered  O  u en canviewhidden }

tree.filter_user_list:
    AND  -> intersección de los hijos que "aplican a listas"; los que no aplican (date, grade, completion) se IGNORAN
    OR   -> unión de hijos; si UN hijo no aplica -> "todos permitidos" (devuelve la lista completa)
```

Implicaciones críticas:

- **Los listados son una aproximación optimista**: solo evalúan condiciones "permanentes" (`group`, `grouping`, `profile`). Un alumno que no cumple `date`/`grade`/`completion` **sigue apareciendo** en listados (p.ej. recibirá notificaciones de un foro que aún no puede abrir). No existe un "filtro exacto" por lista; la verdad exacta es siempre `cm_info::uservisible` por usuario.
- Versión SQL (`get_user_list_sql`): `INTERSECT` para AND, `UNION` para OR; cada hoja se construye sobre `get_enrolled_sql(context, '', 0, onlyactive)` y añade `UNION` con los usuarios con capability de bypass. Más escalable que la versión PHP (no hace consultas por usuario) pero genera subconsultas anidadas costosas con muchas condiciones (INTERSECT por `id`).
- `capability_checker::get_users_by_capability` hace **una** consulta por capability y contexto; en cursos con miles de matriculados con rol "student" no causa problema, pero `accessallgroups` en contextos con permisos por override puede ser costoso.

### Coste en cursos grandes (orden de magnitud)

| Operación | Coste | Mitigación Moodle |
|---|---|---|
| Pintar la página de curso (N actividades con restricciones) | N evaluaciones por usuario; AND sin cortocircuito | `grabthelot` (1 SQL de notas, 1 de finalización por curso), caché `scores`/`completion` |
| Evaluar la misma actividad para M usuarios | M×N evaluaciones; sin caché compartida de resultado | Evitado: no se hace; se usan listas "optimistas" |
| `filter_user_list` PHP | 1-2 consultas por hoja de lista + `array_intersect_key` | Preferir SQL |
| Cambio de nota/finalización de 1 usuario | invalida solo la caché de ese usuario | granular por `userid` |
| Cambio de estructura de curso | `rebuild_course_cache` ⇒ reconstruye `coursemodinfo` (incluye JSON de availability) | `cacherev` |

## 7. Invalidación y ciclo de vida

| Evento | Qué se invalida | Dónde |
|---|---|---|
| Editar actividad/sección (cambia `availability`) | `rebuild_course_cache` (parcial) ⇒ nuevo `cacherev` ⇒ caché `core/completion` del usuario también se descarta (`cacherev` distinto) | `course/modlib.php` L639-663; `course/editsection.php:143` |
| Cambia una nota (`grade_grade`) | `availability_grade/scores[userid]` | `grade_grade.php:1188` |
| Cambia un ítem de nota | `availability_grade/items[courseid]` | `grade_item.php:2619` |
| Cambia estado de finalización de un usuario | `core/completion` (propia clave) + `get_fast_modinfo($courseid,0,true)` (resetea instancia estática) | `completionlib.php:606-614`, `:1271-1295` |
| Se desmatricula/entra en grupo | **nada explícito**: la condición `group` lee la membresía al evaluar (se calcula por petición) | — |
| Se borra un grupo/agrupamiento/ítem/actividad referenciado | **no se limpia el JSON**: la hoja queda "huérfana" y se muestra como *"[Falta]"* / nunca se cumple (completion con cm borrado: `allow=false`) | `get_description` → `missing` |
| Backup/restore | `restore_update_availability` (`backup/moodle2/restore_stepslib.php:868`) llama `info::update_after_restore`: remapea ids, aplica `dateoffset`, descarta hojas cuyo recurso no se restauró (`include_after_restore=false`) y pone `NULL` si el árbol queda vacío | `tree.php:675` |
| Duplicar curso/actividad | restaura backup en memoria: mismo mecanismo | — |

`update_dependency_id($table,$old,$new)` (en `tree`, `condition`, y sobreescrito por `grade`, `completion`, `group`, `grouping`) es el mecanismo para **reapuntar dependencias** al cambiar un id; la función de barrido del curso (`info::update_dependency_id_across_course`) abre transacción, recorre `get_cms()` + secciones, y hace `get_fast_modinfo(..,0,true)` si hubo cambios.

## 8. Casos límite y trampas (resumen)

1. **`show=false` en OR/!&** oculta la actividad para todos los que no cumplan ninguna; **sin pistas**.
2. **Bypass `ignoreavailabilityrestrictions`** (manager, creator, editingteacher, teacher) ⇒ ven todo; el estudiante en "Vista de estudiante" (switch role) **sí** evalúa.
3. **Actividad oculta** (`visible=0`) con restricciones: no se genera texto de motivo.
4. **Secciones**: una sección no disponible hace no disponibles a todas sus actividades, y la info la muestra la sección (no se duplica en cada actividad).
5. **NOT + objeto inexistente**: completion → siempre falso; grade (ítem borrado) → sin nota ⇒ bajo NOT es verdadero; group/grouping (`-1`) ⇒ bajo NOT verdadero (excepto bypass).
6. **Ciclos**: Moodle **no detecta ciclos** (A requiere B y B requiere A): el editor lo permite; ambas quedan inaccesibles. Hay que validar el grafo de dependencias en la nueva plataforma.
7. **Profile en invitado / sin sesión** ⇒ `false`.
8. **PHP vs SQL** en `profile` (mayúsculas) y `date/grade/completion` ignoradas en listas.
9. **JSON con tipos laxos**: `t` debe ser `int` (un float lanza excepción); `min/max` `int|float`; `showc` solo `bool`.
10. **Rendimiento**: AND sin cortocircuito + `get_description` con consultas (`groups`, `groupings`, `grade_items`) por hoja fallida; se mitigan con estáticos (`$groupnames`, `items` cache).

## Lecciones para la nueva plataforma

- **Modelar el árbol como `jsonb` con esquema versionado y validado al guardar**, pero **normalizar las dependencias** en una tabla (`availability_dependency(source_node_id, kind, ref_id)`) para: (a) detectar ciclos al guardar, (b) saber qué reevaluar cuando cambia un grupo/nota/finalización/fecha, (c) avisar "esta actividad es dependencia de otras" (equivale a `completion_value_used`).
- **Separar siempre dos preguntas**: "¿puede acceder ahora?" (exacta, por usuario) y "¿a quién se le muestra en listados?" (aproximada). Moodle las mezcla en `info` y produce discrepancias; en SQL de PostgreSQL se puede ofrecer **ambas exactas** con una tabla materializada `content_item_access(content_item_id, user_id, available, reason_nodes, evaluated_at)` o con vistas parametrizadas.
- **Evaluación como función pura** `evaluate(tree, EvalContext{user, now, grades, completions, groups, profile})` que devuelva `Result{available, shownNodes[], hidden}` — igual que `result`/`shownodes`. Mantener explícitamente: negación propagada (De Morgan), AND sin cortocircuito para acumular motivos, OR con cortocircuito, regla "falso gana" de `showc`.
- **Mensajes de motivo con marcadores** (`{cm:317}`, `{group:12}`) resueltos en el cliente/BFF con i18n: reproduce el truco `<AVAILABILITY_*>`.
- **Decidir semántica única** en: `max` de nota (inclusivo/exclusivo), mayúsculas en `profile`, bypass `accessallgroups` bajo NOT, completion-objetivo-borrado bajo NOT, y que `COMPLETE_FAIL` cuente como "no completada".
- **Cachés**: no cachear "resultado final"; cachear *entradas* por usuario (notas, finalizaciones, grupos) y recalcular el árbol (barato). Invalidación por evento de dominio (`GradeChanged(userId)`, `CompletionChanged(userId, cmId)`, `GroupMembershipChanged`), no por TTL.
- **Fechas**: dependen del tiempo, no de eventos ⇒ programar jobs (`next_transition_at`) para refrescar vistas materializadas y notificaciones cuando se cruza `t`.
- **Referencias huérfanas**: al borrar un grupo/ítem/actividad, o bloquear el borrado si hay dependencias, o marcar la hoja como `broken` y notificar al docente (Moodle solo muestra "[Falta]").
- Ver diseño completo en [[moodle-profundo-diseno-equivalente-restricciones-finalizacion]].

## Rutas clave en el código

| Tema | Ruta:línea |
|---|---|
| Constructor/validación del árbol | `availability/classes/tree.php:137` |
| Evaluación `check_available` | `availability/classes/tree.php:245` |
| Listas de usuarios (PHP / SQL) | `availability/classes/tree.php:314`, `:360` |
| Flags lógicos (De Morgan) | `availability/classes/tree.php:579` |
| Restore / dependencias | `availability/classes/tree.php:675`, `:694`; `availability/classes/info.php:320`, `:405` |
| `info::is_available` | `availability/classes/info.php:175` |
| `info::filter_user_list` / `get_user_list_sql` | `availability/classes/info.php:634`, `:690` |
| Formato de mensajes diferidos | `availability/classes/info.php:724` |
| Legacy → JSON | `availability/classes/info.php:469` |
| `info_module::filter_user_list` (intersecta sección) / `is_user_visible` | `availability/classes/info_module.php:96`, `:166` |
| `result::filter_nodes` | `availability/classes/result.php:86` |
| `cm_info::obtain_dynamic_data` / `update_user_visible` | `lib/modinfolib.php:2621`, `:2737` |
| `section_info::get_available` | `lib/modinfolib.php:3555` |
| Tamaño de caché de modinfo por petición | `lib/modinfolib.php:31` |
| Condición `date` | `availability/condition/date/classes/condition.php:94`, `:245` |
| Condición `grade` + caché | `availability/condition/grade/classes/condition.php:110`, `:228`; `.../grade/classes/callbacks.php`; `.../grade/db/caches.php` |
| Condición `completion` | `availability/condition/completion/classes/condition.php:135`, `:242`, `:262`, `:469`, `:503` |
| Condición `group` | `availability/condition/group/classes/condition.php:68`, `:192`, `:256` |
| Condición `grouping` | `availability/condition/grouping/classes/condition.php:81`, `:224`, `:283` |
| Condición `profile` | `availability/condition/profile/classes/condition.php:178`, `:272`, `:478`, `:606` |
| Invalidación por notas | `lib/grade/grade_grade.php:1188`; `lib/grade/grade_item.php:2619` |
| Guardado y validación de formularios | `course/modlib.php:95-113`, `:639-663`; `course/editsection.php:143` |
| Restore | `backup/moodle2/restore_stepslib.php:868` |
| Columnas BD | `lib/db/install.xml` (`course_modules.availability` ~L344, `course_sections.availability` ~L388) |
