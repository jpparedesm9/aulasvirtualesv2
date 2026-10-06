---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, validacion, permisos, restricciones, finalizacion]
---

# Validación empírica: permisos, restricciones de acceso y finalización

> [!abstract] Resumen
> Se ejecutaron **120 casos** contra una instancia Moodle 5.0.11 real (PostgreSQL, usuarios/cursos propios `LIVE_perm_*` / `perm_*`): los 15 dorados **G01–G15** de [[moodle-profundo-diseno-equivalente-spring-postgresql]], los **TC-01…TC-15** de [[moodle-profundo-diseno-equivalente-restricciones-finalizacion]] y trampas de [[moodle-profundo-availability-motor-restricciones]] / [[moodle-profundo-finalizacion-motor-estados]]. Resultado: **119 OK / 1 DIFF**. La única discrepancia dura es la sensibilidad a mayúsculas de `profile` en SQL (TC-10); hay además 3 matices de redacción corregidos (TC-08, TC-09, TC-15-5).

Convención: **observado en la instancia** = valor medido por el script; **leído en código** = explicación de la columna final (verificada con el código fuente 5.0.11 en `src/moodle`). Script reutilizable: `memory/attachments/moodle-lab/validacion-permisos-restricciones.php`.

## 1. Método

- Todo se construyó por API PHP CLI (`testing_data_generator`, `role_assign`, `assign_capability`, `enrol_plugin::enrol_user/update_user_enrol`, `groups_*`, `grade_item::update_final_grade`, `grade_update`, `completion_info::update_state/set_module_viewed/internal_set_data`, `completion_aggregation`, `aggregate_completions`).
- Permisos: `has_capability($cap,$ctx,$userid)` con `accesslib_clear_all_caches(true)` antes de cada medida; switch role simulado con `role_switch()` sobre `$USER->access['rsw']` tras `\core\session\manager::set_user()`.
- Restricciones: se escribe `course_modules.availability` / `course_sections.availability`, `rebuild_course_cache`, y se mide `get_fast_modinfo($courseid,$userid)->get_cm()` → `uservisible`, `available`, `availableinfo` (formateado con `info::format_info`). Clasificación: **AVAILABLE** (`uservisible`), **LOCKED_VISIBLE** (no visible y `availableinfo` no vacío), **HIDDEN** (no visible y sin info).
- Tiempo controlado con `\availability_date\condition::set_current_time_for_test()`.
- `contextlocking` y `contextlockappliestoadmin` se activaron **solo en memoria** del proceso (`$CFG->…`) para G14; el bloqueo en BD se revirtió al final (`set_locked(false)`).
- Cada ejecución crea cursos nuevos `LIVE_perm_<HHMMSS>_*`; los usuarios `perm_*` se reutilizan (pass `Pass1234!x`).

## 2. Discrepancias y correcciones

| # | Caso | Nota original | Observado | Corrección |
|---|---|---|---|---|
| 1 | TC-10 `contains` en SQL | "sí en el SQL de listados (`LIKE` insensible)" | `filter_user_list` con `city="bogota"` y `contains "Bogota"` ⇒ **no** coincide | ❌ `$DB->sql_like($f,$p,$casesensitive=true,…)`: el tercer parámetro es **true por defecto**; en PostgreSQL emite `LIKE` (sensible). Solo en MySQL con collation `_ci` sería insensible ⇒ la divergencia PHP vs SQL **depende del motor** y, en PostgreSQL, no existe. Corregido también en [[moodle-profundo-availability-motor-restricciones]] §profile |
| 2 | TC-08 "alumno ve la actividad bloqueada vía la sección" | actividad bloqueada visible | cm: `uservisible=false`, `availableinfo` **vacío**; sección: `uservisible=false` con `availableinfo` no vacío | matiz: el alumno ve la **sección** restringida con el motivo, la actividad no se lista (estado HIDDEN a nivel cm) |
| 3 | TC-09 "hasta" a medianoche | "muestra el día anterior" | cierto, pero la zona es la del **usuario que consulta** (`$USER`), no la del evaluado | matiz añadido (observado: medianoche Europe/London ⇒ "until <día-1>") |
| 4 | TC-15 paso 5 (COURSE) | `completed_at = D` | cron ⇒ D ✔; `review()` on-demand ⇒ `now` | matiz: depende del camino (`completion_criteria_course::cron` vs `::review`) |

Todo lo demás coincidió con lo esperado (G01–G15, TC-01…TC-07, TC-11…TC-14, TC-15 pasos 1-4).

## 3. Tabla A: permisos (G01–G15 + extras `x`)

| Caso | Escenario | Esperado | Observado | Res. | Explicación según código |
|---|---|---|---|---|---|
| G01 | student en c45; foro 212 | true | true | ✅ OK | student ALLOW en /1; `has_capability_in_accessdata` fija el primer permiso visto por rol. |
| G02 | u10 en foro de otro curso (214) | false | false | ✅ OK | `/1/3/45` no es ancestro de 214; solo rol `user`, que no trae `replypost`. |
| G03 | override PREVENT student en 212 | false | false | ✅ OK | primer permiso visto (módulo) = PREVENT queda fijado; el ALLOW de `/1` se ignora. |
| G04 | mismo override, hermano 213 (replypost no aplica al quiz; se mide en el foro 212 vs. cmid del quiz) | true | true | ✅ OK | la cadena de 213 no incluye 212. |
| G05 | override ALLOW course:update en curso 45 (45,212,46) | true; true; false | true; true; false | ✅ OK | el RA student en `/1/3/45` aplica a 45 y 212; en 46 no hay RA. |
| G06 | PROHIBIT en cat A + ALLOW en 212 (u10; u12) | false; true | false; true | ✅ OK | PROHIBIT en categoría ⇒ `return false` aunque el módulo diga ALLOW; u12 no tiene rol student. |
| G07 | u11 ET+student; PREVENT ET en 212 | true | true | ✅ OK | PREVENT de un rol no anula el ALLOW de otro. |
| G08 | u11 ET+student; PROHIBIT student en 45 | false | false | ✅ OK | PROHIBIT de cualquier rol ⇒ false inmediato. |
| G09 | manager en cat A (46 / 50 / accessibleCourses) | true; false; c45,c46 incluidos y c50 excluido | true; false; c45,c46 incluidos y c50 excluido | ✅ OK | RA manager en `/1/3`; `get_user_capability_course` devuelve array **indexado 0..n** de objetos (usar `->id`, no las claves). |
| G10 | u11 ET; (a) sin switch quiz:attempt; (b) switch student en 45: attempt/213, course:update/45, /46 | false; true; false; false | false; true; false; false | ✅ OK | `$USER->access[rsw]` reemplaza roles reales en la rama del contexto de switch (accesslib.php:~4430). · _medida_: rsw presente tras reset_caches=true |
| G11 | siteadmin: has; doanything=false; switch student en 45 -> 45, 46; consultado desde otro usuario | true; false; false; true; true | true; false; false; true; true | ✅ OK | `is_siteadmin` + `doanything` salvo rsw en la rama; otro usuario consultante ⇒ true. |
| G12 | guest: replypost, editownprofile, viewdiscussion | false; false; true | false; false; true | ✅ OK | write ⇒ false antes de roles; `viewdiscussion` pasa vía rol guest. |
| G13 | user sin RAs: editownprofile, replypost; anónimo (0) editownprofile | true; false; false | true; false; false | ✅ OK | rol `user` implícito en `/1`; anónimo + write ⇒ false. |
| G14 | curso 45 bloqueado (contextlocking en memoria): u10 reply; u10 viewdiscussion; u12 reply; admin reply (sin / con lockAppliesToAdmin); managecontextlocks u10 sin cap / con ALLOW override | false; true; false; true; false; false; true | false; true; false; true; false; false; true | ✅ OK | `$context->locked` hereda por padres; solo write; `managecontextlocks` exento; admin exento salvo `contextlockappliestoadmin`. (Se activó `$CFG->contextlocking` **solo en memoria** del proceso CLI; no se tocó la config global.) |
| G15 | matrícula suspendida u10: has replypost; is_enrolled onlyactive; is_enrolled any; enrolledWithCap(active) contiene; (any) contiene; RA intacto | true; false; true; false; true; true | true; false; true; false; true; true | ✅ OK | `update_user_enrol` no toca RA; `is_enrolled(...,onlyactive)` y `get_enrolled_users(...,onlyactive)` filtran por `ue.status`. |
| G16x | extra: manager de categoría NO está matriculado en 45 (is_enrolled) pero has course:view | false; true | false; true | ✅ OK | cap `course:view` heredado de la categoría, pero sin `user_enrolments` ⇒ no matriculado. |
| G17x | extra: u11 ET en 45 consulta course:update en 46 | false | false | ✅ OK | ET solo existe en 45. |
| G18x | extra: ALLOW en curso + PREVENT en módulo (el más cercano gana) | false | false | ✅ OK | precedencia por cercanía: primer permiso visto de abajo arriba por rol. |
| G19x | extra: PREVENT en curso + ALLOW en módulo (el más cercano gana; el ALLOW del módulo reabre) | true | true | ✅ OK | el ALLOW del módulo es el primero visto ⇒ el PREVENT del curso ya no cuenta. |
| G20x | extra: PREVENT en categoría A (sin otro permiso más cercano) anula el ALLOW de /1 | false | false | ✅ OK | PREVENT (no PROHIBIT) en categoría es el primer permiso visto del rol student ⇒ desplaza al ALLOW de `/1`. |
| G21x | extra: override ALLOW del rol implícito "user" en curso 45: u13 (sin RAs, sin matrícula) obtiene replypost en 45 | true; true | true; true | ✅ OK | override sobre el rol implícito `user` aplica a cualquier usuario autenticado, matriculado o no. |
| G22x | extra: cuenta de usuario suspendida (user.suspended=1): has_capability no lo mira | true | true | ✅ OK | `has_capability` no consulta `user.suspended`; el bloqueo ocurre en la autenticación. |

## 4. Tabla B: restricciones de acceso y finalización

| Caso | Escenario | Esperado | Observado | Res. | Explicación según código |
|---|---|---|---|---|---|
| TC-01a | AND [date>=T futuro (showc=true), group G (showc=false)]: S fuera de G, now<T | HIDDEN | HIDDEN | ✅ OK | `tree.php`: `showc=false` del hijo fallido ⇒ oculta; los motivos solo incluyen hojas con `showc=true` que fallan. |
| TC-01b | idem: S en G, now<T (estado; el motivo solo debe ser fecha) | LOCKED_VISIBLE | LOCKED_VISIBLE | ✅ OK | `tree.php`: `showc=false` del hijo fallido ⇒ oculta; los motivos solo incluyen hojas con `showc=true` que fallan. · _medida_: info='Available from 7 October 2026, 12:28 AM' |
| TC-01b2 | idem: texto del motivo contiene fecha y NO grupo | date-only | date-only | ✅ OK | `tree.php`: `showc=false` del hijo fallido ⇒ oculta; los motivos solo incluyen hojas con `showc=true` que fallan. |
| TC-01c | idem: S fuera de G, now>=T | HIDDEN | HIDDEN | ✅ OK | `tree.php`: `showc=false` del hijo fallido ⇒ oculta; los motivos solo incluyen hojas con `showc=true` que fallan. |
| TC-01d | idem: S en G, now>=T | AVAILABLE | AVAILABLE | ✅ OK | `tree.php`: `showc=false` del hijo fallido ⇒ oculta; los motivos solo incluyen hojas con `showc=true` que fallan. |
| TC-02a | OR show=true [group G, completion X e=1]; S sin G, X incompleto | LOCKED_VISIBLE | LOCKED_VISIBLE | ✅ OK | OR: `show` global; cumple ⇒ available; no cumple ⇒ muestra descripción "any of" con todos los hijos. · _medida_: info='Not available unless any of: You belong to G1 The activity Page 2 is marked complete' |
| TC-02a2 | idem: el motivo menciona ambos ("alguno de" grupo y finalización) | both | both | ✅ OK | OR: `show` global; cumple ⇒ available; no cumple ⇒ muestra descripción "any of" con todos los hijos. |
| TC-02b | idem: X=COMPLETE | AVAILABLE | AVAILABLE | ✅ OK | OR: `show` global; cumple ⇒ available; no cumple ⇒ muestra descripción "any of" con todos los hijos. |
| TC-02c | OR show=false, sin cumplir ninguna | HIDDEN | HIDDEN | ✅ OK | OR: `show` global; cumple ⇒ available; no cumple ⇒ muestra descripción "any of" con todos los hijos. |
| TC-03a | NOT-OR [group G, city=Bogota]: S en G (city vacía) | LOCKED_VISIBLE | LOCKED_VISIBLE | ✅ OK | `!|` = ninguno; `get_description` con negación propagada ("You do not belong to G1"). · _medida_: info='Not available unless: You do not belong to G1' |
| TC-03b | idem: S ciudad Bogota sin grupo | LOCKED_VISIBLE | LOCKED_VISIBLE | ✅ OK | `!|` = ninguno; `get_description` con negación propagada ("You do not belong to G1"). · _medida_: info='Not available unless: Your City/town is not Bogota' |
| TC-03c | idem: S sin grupo y ciudad Cali | AVAILABLE | AVAILABLE | ✅ OK | `!|` = ninguno; `get_description` con negación propagada ("You do not belong to G1"). |
| TC-03d | texto negado del motivo para S en G ("must not belong to group") | neg | neg | ✅ OK | `!|` = ninguno; `get_description` con negación propagada ("You do not belong to G1"). |
| TC-04a | NOT-OR [group G]; sAll miembro de G con accessallgroups (vía override student) y SIN ignoreavailability: cm->available | true | true | ✅ OK | `group/classes/condition.php`: el bypass `accessallgroups` devuelve true **dentro** de `if(!has_capability)`; el NOT no se aplica al bypass. · _medida_: ignoreavailability=false |
| TC-04b | idem: estado | AVAILABLE | AVAILABLE | ✅ OK | `group/classes/condition.php`: el bypass `accessallgroups` devuelve true **dentro** de `if(!has_capability)`; el NOT no se aplica al bypass. |
| TC-04c | idem: otro alumno en G también tiene accessallgroups por el override (mismo rol) => AVAILABLE | AVAILABLE | AVAILABLE | ✅ OK | `group/classes/condition.php`: el bypass `accessallgroups` devuelve true **dentro** de `if(!has_capability)`; el NOT no se aplica al bypass. |
| TC-04d | sin override: alumno en G bajo NOT | LOCKED_VISIBLE | LOCKED_VISIBLE | ✅ OK | `group/classes/condition.php`: el bypass `accessallgroups` devuelve true **dentro** de `if(!has_capability)`; el NOT no se aplica al bypass. |
| TC-05-1 | grade min=50 max=100 (rango 0-100), nota sin nota: available | false | false | ✅ OK | `grade/classes/condition.php`: `$score >= min` y `$score < max` (max exclusivo); sin nota ⇒ false y bajo NOT ⇒ true. |
| TC-05-1N | idem envuelto en !&, nota sin nota: available | true | true | ✅ OK | `grade/classes/condition.php`: `$score >= min` y `$score < max` (max exclusivo); sin nota ⇒ false y bajo NOT ⇒ true. |
| TC-05-2 | grade min=50 max=100 (rango 0-100), nota 49.99: available | false | false | ✅ OK | `grade/classes/condition.php`: `$score >= min` y `$score < max` (max exclusivo); sin nota ⇒ false y bajo NOT ⇒ true. |
| TC-05-2N | idem envuelto en !&, nota 49.99: available | true | true | ✅ OK | `grade/classes/condition.php`: `$score >= min` y `$score < max` (max exclusivo); sin nota ⇒ false y bajo NOT ⇒ true. |
| TC-05-3 | grade min=50 max=100 (rango 0-100), nota 50: available | true | true | ✅ OK | `grade/classes/condition.php`: `$score >= min` y `$score < max` (max exclusivo); sin nota ⇒ false y bajo NOT ⇒ true. |
| TC-05-3N | idem envuelto en !&, nota 50: available | false | false | ✅ OK | `grade/classes/condition.php`: `$score >= min` y `$score < max` (max exclusivo); sin nota ⇒ false y bajo NOT ⇒ true. |
| TC-05-4 | grade min=50 max=100 (rango 0-100), nota 99.99: available | true | true | ✅ OK | `grade/classes/condition.php`: `$score >= min` y `$score < max` (max exclusivo); sin nota ⇒ false y bajo NOT ⇒ true. |
| TC-05-4N | idem envuelto en !&, nota 99.99: available | false | false | ✅ OK | `grade/classes/condition.php`: `$score >= min` y `$score < max` (max exclusivo); sin nota ⇒ false y bajo NOT ⇒ true. |
| TC-05-5 | grade min=50 max=100 (rango 0-100), nota 100: available | false | false | ✅ OK | `grade/classes/condition.php`: `$score >= min` y `$score < max` (max exclusivo); sin nota ⇒ false y bajo NOT ⇒ true. |
| TC-05-5N | idem envuelto en !&, nota 100: available | true | true | ✅ OK | `grade/classes/condition.php`: `$score >= min` y `$score < max` (max exclusivo); sin nota ⇒ false y bajo NOT ⇒ true. |
| TC-06-s0e1 | completion A estado=0, condición e=1: available | false | false | ✅ OK | `completion/classes/condition.php`: e=1 admite COMPLETE/PASS; e=0 admite INCOMPLETE/FAIL; e=2/3 igualdad exacta. |
| TC-06-s0e0 | completion A estado=0, condición e=0: available | true | true | ✅ OK | `completion/classes/condition.php`: e=1 admite COMPLETE/PASS; e=0 admite INCOMPLETE/FAIL; e=2/3 igualdad exacta. |
| TC-06-s0e2 | completion A estado=0, condición e=2: available | false | false | ✅ OK | `completion/classes/condition.php`: e=1 admite COMPLETE/PASS; e=0 admite INCOMPLETE/FAIL; e=2/3 igualdad exacta. |
| TC-06-s0e3 | completion A estado=0, condición e=3: available | false | false | ✅ OK | `completion/classes/condition.php`: e=1 admite COMPLETE/PASS; e=0 admite INCOMPLETE/FAIL; e=2/3 igualdad exacta. |
| TC-06-s1e1 | completion A estado=1, condición e=1: available | true | true | ✅ OK | `completion/classes/condition.php`: e=1 admite COMPLETE/PASS; e=0 admite INCOMPLETE/FAIL; e=2/3 igualdad exacta. |
| TC-06-s1e0 | completion A estado=1, condición e=0: available | false | false | ✅ OK | `completion/classes/condition.php`: e=1 admite COMPLETE/PASS; e=0 admite INCOMPLETE/FAIL; e=2/3 igualdad exacta. |
| TC-06-s1e2 | completion A estado=1, condición e=2: available | false | false | ✅ OK | `completion/classes/condition.php`: e=1 admite COMPLETE/PASS; e=0 admite INCOMPLETE/FAIL; e=2/3 igualdad exacta. |
| TC-06-s1e3 | completion A estado=1, condición e=3: available | false | false | ✅ OK | `completion/classes/condition.php`: e=1 admite COMPLETE/PASS; e=0 admite INCOMPLETE/FAIL; e=2/3 igualdad exacta. |
| TC-06-s2e1 | completion A estado=2, condición e=1: available | true | true | ✅ OK | `completion/classes/condition.php`: e=1 admite COMPLETE/PASS; e=0 admite INCOMPLETE/FAIL; e=2/3 igualdad exacta. |
| TC-06-s2e0 | completion A estado=2, condición e=0: available | false | false | ✅ OK | `completion/classes/condition.php`: e=1 admite COMPLETE/PASS; e=0 admite INCOMPLETE/FAIL; e=2/3 igualdad exacta. |
| TC-06-s2e2 | completion A estado=2, condición e=2: available | true | true | ✅ OK | `completion/classes/condition.php`: e=1 admite COMPLETE/PASS; e=0 admite INCOMPLETE/FAIL; e=2/3 igualdad exacta. |
| TC-06-s2e3 | completion A estado=2, condición e=3: available | false | false | ✅ OK | `completion/classes/condition.php`: e=1 admite COMPLETE/PASS; e=0 admite INCOMPLETE/FAIL; e=2/3 igualdad exacta. |
| TC-06-s3e1 | completion A estado=3, condición e=1: available | false | false | ✅ OK | `completion/classes/condition.php`: e=1 admite COMPLETE/PASS; e=0 admite INCOMPLETE/FAIL; e=2/3 igualdad exacta. |
| TC-06-s3e0 | completion A estado=3, condición e=0: available | true | true | ✅ OK | `completion/classes/condition.php`: e=1 admite COMPLETE/PASS; e=0 admite INCOMPLETE/FAIL; e=2/3 igualdad exacta. |
| TC-06-s3e2 | completion A estado=3, condición e=2: available | false | false | ✅ OK | `completion/classes/condition.php`: e=1 admite COMPLETE/PASS; e=0 admite INCOMPLETE/FAIL; e=2/3 igualdad exacta. |
| TC-06-s3e3 | completion A estado=3, condición e=3: available | true | true | ✅ OK | `completion/classes/condition.php`: e=1 admite COMPLETE/PASS; e=0 admite INCOMPLETE/FAIL; e=2/3 igualdad exacta. |
| TC-07a | NOT-OR [completion cm borrado e=1]: available (hoja devuelve false sin aplicar NOT) | false | false | ✅ OK | `completion` con cmid inexistente ⇒ false sin aplicar NOT; `cm:-1` = previa con seguimiento (`get_previous_cmid`). · _medida_: cm borrado de BD |
| TC-07b | "previa" (-1): [P sin seguimiento, Q automático, F]; Q INCOMPLETE => F available | false | false | ✅ OK | `completion` con cmid inexistente ⇒ false sin aplicar NOT; `cm:-1` = previa con seguimiento (`get_previous_cmid`). |
| TC-07c | idem Q COMPLETE => F available (la previa es Q, P se salta) | true | true | ✅ OK | `completion` con cmid inexistente ⇒ false sin aplicar NOT; `cm:-1` = previa con seguimiento (`get_previous_cmid`). |
| TC-07d | F es la primera actividad con seguimiento (P sin seguimiento antes) => no hay previa | false | false | ✅ OK | `completion` con cmid inexistente ⇒ false sin aplicar NOT; `cm:-1` = previa con seguimiento (`get_previous_cmid`). |
| TC-08a | sección 1 con date>=T futuro; actividad X sin restricción propia: cm->available (alumno) | false | false | ✅ OK | `modinfolib.php`: sección no disponible ⇒ `cm->available=false` y `availableinfo` vacío (info en la sección); `visible=0` ⇒ sin texto. |
| TC-08b | idem: X.uservisible/availableinfo propio (esperado: no visible y SIN motivo propio) y sección no visible con motivo | uservisible=false\|info=[]\|sec_uservisible=false\|sec_info=true | uservisible=false\|info=[]\|sec_uservisible=false\|sec_info=true | ✅ OK | `modinfolib.php`: sección no disponible ⇒ `cm->available=false` y `availableinfo` vacío (info en la sección); `visible=0` ⇒ sin texto. · _medida_: estado de X medido con st(): HIDDEN (HIDDEN = sin motivo propio; el alumno ve la sección restringida) |
| TC-08b2 | idem: la sección tiene availableinfo con motivo | true | true | ✅ OK | `modinfolib.php`: sección no disponible ⇒ `cm->available=false` y `availableinfo` vacío (info en la sección); `visible=0` ⇒ sin texto. · _medida_: secinfo=Available from 7 October 2026, 12:28 AM |
| TC-08c | docente (bypass) ve X | AVAILABLE | AVAILABLE | ✅ OK | `modinfolib.php`: sección no disponible ⇒ `cm->available=false` y `availableinfo` vacío (info en la sección); `visible=0` ⇒ sin texto. |
| TC-08d | actividad visible=0 + restricción incumplida: estado alumno y sin texto de motivo | HIDDEN\|info=[] | HIDDEN\|info=[] | ✅ OK | `modinfolib.php`: sección no disponible ⇒ `cm->available=false` y `availableinfo` vacío (info en la sección); `visible=0` ⇒ sin texto. |
| TC-09a | date>=T: now==T; date<T: now==T; date>=T: now==T-1; date<T: now==T-1 | true; false; false; true | true; false; false; true | ✅ OK | `date/classes/condition.php`: `>=` inclusivo, `<` exclusivo; descripción de "hasta" resta 1 día a medianoche local del usuario que consulta. |
| TC-09b | date< T a medianoche (zona del usuario que consulta): texto "until" muestra el día anterior | prev | prev | ✅ OK | `date/classes/condition.php`: `>=` inclusivo, `<` exclusivo; descripción de "hasta" resta 1 día a medianoche local del usuario que consulta. |
| TC-09c | date>= T a medianoche: texto "from" muestra el mismo día | same | same | ✅ OK | `date/classes/condition.php`: `>=` inclusivo, `<` exclusivo; descripción de "hasta" resta 1 día a medianoche local del usuario que consulta. |
| TC-10a | profile isempty con city="0" | true | true | ✅ OK | `profile/classes/condition.php`: PHP usa `strpos`/`empty()`; SQL usa `$DB->sql_like(...)` cuyo **tercer parámetro `casesensitive` es `true` por defecto**. |
| TC-10b | profile doesnotcontain v=""  | true | true | ✅ OK | `profile/classes/condition.php`: PHP usa `strpos`/`empty()`; SQL usa `$DB->sql_like(...)` cuyo **tercer parámetro `casesensitive` es `true` por defecto**. |
| TC-10c | profile contains "Bogota" con valor "bogota" (camino PHP) | false | false | ✅ OK | `profile/classes/condition.php`: PHP usa `strpos`/`empty()`; SQL usa `$DB->sql_like(...)` cuyo **tercer parámetro `casesensitive` es `true` por defecto**. |
| TC-10d | idem camino SQL (filter_user_list) con "bogota": la nota original decía LIKE insensible | true (LIKE insensible) | false (sql_like casesensitive=true por defecto) | ❌ DIFF | **DIFF**: en PostgreSQL `sql_like` por defecto es sensible a mayúsculas, así que ambos caminos (PHP y SQL) coinciden en "no". La nota decía "LIKE insensible". En MySQL con collation `_ci` sí sería insensible: la divergencia depende del motor. |
| TC-10e | profile campo personalizado inexistente: normal; bajo NOT | false; true | false; true | ✅ OK | `profile/classes/condition.php`: PHP usa `strpos`/`empty()`; SQL usa `$DB->sql_like(...)` cuyo **tercer parámetro `casesensitive` es `true` por defecto**. |
| TC-10f | profile isempty para invitado: normal; bajo NOT (la nota dice false; bajo NOT => true) | false; true | false; true | ✅ OK | `profile/classes/condition.php`: PHP usa `strpos`/`empty()`; SQL usa `$DB->sql_like(...)` cuyo **tercer parámetro `casesensitive` es `true` por defecto**. |
| TC-11a | lista AND [date>=T futuro, group G] sobre [sin (en G), sout, tch] | perm_sin,perm_tch | perm_sin,perm_tch | ✅ OK | `tree::filter_user_list`: date/grade/completion no restringen listas; OR con un hijo no restrictivo ⇒ todos. |
| TC-11b | lista OR [date>=T futuro, group G] (un hijo no restringe listas => todos) | perm_sin,perm_sout,perm_tch | perm_sin,perm_sout,perm_tch | ✅ OK | `tree::filter_user_list`: date/grade/completion no restringen listas; OR con un hijo no restrictivo ⇒ todos. |
| TC-X1 | docente (ignoreavailability) con switch role a Student: antes del switch / durante el switch (uservisible) | AVAILABLE; false | AVAILABLE; false | ✅ OK | trampa explícita (§8 de availability-motor). · _medida_: info durante switch='Available from 7 October 2026, 12:28 AM' |
| TC-X2 | ciclo A requiere B y B requiere A (escrito directo en BD; Moodle no valida): available A, B | false; false | false; false | ✅ OK | trampa explícita (§8 de availability-motor). |
| TC-X3 | JSON laxo: t float; grade min string; showc no bool | exception; exception; exception | exception; exception; exception | ✅ OK | trampa explícita (§8 de availability-motor). |
| TC-X3b | extra: t como string numérico "123" | exception | exception | ✅ OK | trampa explícita (§8 de availability-motor). |
| TC-X4 | grade con ítem borrado: sin NOT; bajo !& | false; true | false; true | ✅ OK | trampa explícita (§8 de availability-motor). |
| TC-X5 | group con id inexistente: sin NOT; bajo !\| | false; true | false; true | ✅ OK | trampa explícita (§8 de availability-motor). |
| TC-12-1 | B: AND [group G (hide), completion A e=1, date>=T futuro]; S fuera de G | HIDDEN | HIDDEN | ✅ OK | cascada completion→availability; `update_state` con override en INCOMPLETE; no recursivo. |
| TC-12-2 | S en G, A=0, now<T: estado y motivos {finalización A, fecha} | LOCKED_VISIBLE\|both | LOCKED_VISIBLE\|both | ✅ OK | cascada completion→availability; `update_state` con override en INCOMPLETE; no recursivo. · _medida_: info='Not available unless: The activity Page 43 is marked complete It is after 7 October 2026, 12:28 AM' |
| TC-12-3 | S ve A (set_module_viewed) => A=1; B sigue LOCKED con motivo solo fecha | 1\|LOCKED_VISIBLE\|date-only | 1\|LOCKED_VISIBLE\|date-only | ✅ OK | cascada completion→availability; `update_state` con override en INCOMPLETE; no recursivo. · _medida_: info='Available from 7 October 2026, 12:28 AM' |
| TC-12-4 | now>=T => B AVAILABLE | AVAILABLE | AVAILABLE | ✅ OK | cascada completion→availability; `update_state` con override en INCOMPLETE; no recursivo. |
| TC-12-5 | S ve B => B=1; C {completion B e=1}: antes LOCKED, después AVAILABLE | LOCKED_VISIBLE\|1\|AVAILABLE | LOCKED_VISIBLE\|1\|AVAILABLE | ✅ OK | cascada completion→availability; `update_state` con override en INCOMPLETE; no recursivo. |
| TC-12-6 | override docente A=INCOMPLETE: A; B estado; B conserva finalización (no recursiva) | 0\|LOCKED_VISIBLE\|1 | 0\|LOCKED_VISIBLE\|1 | ✅ OK | cascada completion→availability; `update_state` con override en INCOMPLETE; no recursivo. |
| TC-13-a | assign view+grade+passgrade(50): sin vista/nota; vista sin nota; vista + nota 40 (sin intervención manual) | 0; 0; 3 | 0; 0; 3 | ✅ OK | `internal_get_state`: reducción INCOMPLETE > FAIL > PASS > COMPLETE; ítem oculto ⇒ `FAIL_HIDDEN`→INCOMPLETE. · _medida_: tras grade_update 40 estado=3 |
| TC-13-b | nota 60 (recalificación) | 2 | 2 | ✅ OK | `internal_get_state`: reducción INCOMPLETE > FAIL > PASS > COMPLETE; ítem oculto ⇒ `FAIL_HIDDEN`→INCOMPLETE. |
| TC-13-c | nota vuelve a 40 desde PASS (sin estado bloqueado) | 3 | 3 | ✅ OK | `internal_get_state`: reducción INCOMPLETE > FAIL > PASS > COMPLETE; ítem oculto ⇒ `FAIL_HIDDEN`→INCOMPLETE. |
| TC-13-d | ítem de nota OCULTO, require_pass, nota 40 | 0 | 0 | ✅ OK | `internal_get_state`: reducción INCOMPLETE > FAIL > PASS > COMPLETE; ítem oculto ⇒ `FAIL_HIDDEN`→INCOMPLETE. |
| TC-13-e | SIN require_pass, gradepass=50 visible, nota 40 (la nota dice 3=FAIL) | 3 | 3 | ✅ OK | `internal_get_state`: reducción INCOMPLETE > FAIL > PASS > COMPLETE; ítem oculto ⇒ `FAIL_HIDDEN`→INCOMPLETE. |
| TC-13-f | extra: require_view+require_grade, sin gradepass, nota 10 | 1 | 1 | ✅ OK | `internal_get_state`: reducción INCOMPLETE > FAIL > PASS > COMPLETE; ítem oculto ⇒ `FAIL_HIDDEN`→INCOMPLETE. |
| TC-13-g | extra: nota 70 sin vista con require_view => INCOMPLETE (prioridad INCOMPLETE) | 0 | 0 | ✅ OK | `internal_get_state`: reducción INCOMPLETE > FAIL > PASS > COMPLETE; ítem oculto ⇒ `FAIL_HIDDEN`→INCOMPLETE. |
| TC-13-h | extra: tras vista (nota ya 70) => PASS | 2 | 2 | ✅ OK | `internal_get_state`: reducción INCOMPLETE > FAIL > PASS > COMPLETE; ítem oculto ⇒ `FAIL_HIDDEN`→INCOMPLETE. |
| TC-14a | override->COMPLETE (overrideby=admin); llega nota 0 (reqiere pass 50): estado | 1 (overrideby=2) | 1 (overrideby=2) | ✅ OK | `completionlib.php:~591-635`: COMPLETE con `overrideby` se congela; override a INCOMPLETE sigue recalculable; `isbulk` no dispara evento. · _medida_: tras override: estado 1 overrideby=2 |
| TC-14b | override->INCOMPLETE; llega nota válida 60: se recalcula | 0 -> 2 | 0 -> 2 | ✅ OK | `completionlib.php:~591-635`: COMPLETE con `overrideby` se congela; override a INCOMPLETE sigue recalculable; `isbulk` no dispara evento. · _medida_: overrideby tras override incompleto=2 |
| TC-14c | override sin capability moodle/course:overridecompletion (alumno) | exception | exception | ✅ OK | `completionlib.php:~591-635`: COMPLETE con `overrideby` se congela; override a INCOMPLETE sigue recalculable; `isbulk` no dispara evento. · _medida_: core\exception\required_capability_exception error/nopermission |
| TC-14d | extra: modo manual update_state(COMPLETE) como admin para otro usuario sin override | 1 | 1 | ✅ OK | `completionlib.php:~591-635`: COMPLETE con `overrideby` se congela; override a INCOMPLETE sigue recalculable; `isbulk` no dispara evento. |
| TC-14g | automático+vista: override COMPLETE; recálculo normal (UNKNOWN) ignorado; override INCOMPLETE; luego vista recalcula | 1 \| 1 \| 0 \| 1 | 1 \| 1 \| 0 \| 1 | ✅ OK | `completionlib.php:~591-635`: COMPLETE con `overrideby` se congela; override a INCOMPLETE sigue recalculable; `isbulk` no dispara evento. |
| TC-14e | extra: nota completada=1; se borra grade_grades por SQL; update_state(INCOMPLETE hint) (hint==estado final no cortocircuita porque state actual=1): luego UNKNOWN | 1 \| 0 \| 0 | 1 \| 0 \| 0 | ✅ OK | `completionlib.php:~591-635`: COMPLETE con `overrideby` se congela; override a INCOMPLETE sigue recalculable; `isbulk` no dispara evento. |
| TC-14f | isbulkupdate=true no dispara course_module_completion_updated; isbulk=false sí (eventos en logstore para el usuario) | 0; 1 | 0; 1 | ✅ OK | `completionlib.php:~591-635`: COMPLETE con `overrideby` se congela; override a INCOMPLETE sigue recalculable; `isbulk` no dispara evento. · _medida_: logstore estándar habilitado? |
| TC-15-1 | A (sin require_pass) y B (require_pass) con nota 40: estados; criterios ACTIVITY(A), ACTIVITY(B) cumplidos | 3,3\|true,false | 3,3\|true,false | ✅ OK | `aggregate_completions` + `completion_criteria_*`: monotonía por `timecompleted` ya fijado; ver detalle por fila. |
| TC-15-2 | nota de curso 65.00000 (<70): ANY(activity)=true AND grade=false => curso NO completo | null | null | ✅ OK | `aggregate_completions` + `completion_criteria_*`: monotonía por `timecompleted` ya fijado; ver detalle por fila. |
| TC-15-3 | nota de curso 70.00000 => completa; completed_at = max(timecompleted de criterios) | true\|true | true\|true | ✅ OK | `aggregate_completions` + `completion_criteria_*`: monotonía por `timecompleted` ya fijado; ver detalle por fila. · _medida_: timecompleted=1791304105 maxcrit=1791304105 |
| TC-15-3b | evento course_completed emitido una sola vez para (usuario, curso) tras 2 agregaciones | 1 | 1 | ✅ OK | `aggregate_completions` + `completion_criteria_*`: monotonía por `timecompleted` ya fijado; ver detalle por fila. |
| TC-15-4b | tras bajar nota/override y re-agregar: sigue 1 solo evento course_completed | 1 | 1 | ✅ OK | `aggregate_completions` + `completion_criteria_*`: monotonía por `timecompleted` ya fijado; ver detalle por fila. |
| TC-15-4 | nota baja a 50 y A forzado a INCOMPLETE: el curso permanece completado | true | true | ✅ OK | `aggregate_completions` + `completion_criteria_*`: monotonía por `timecompleted` ya fijado; ver detalle por fila. |
| TC-15-5 | criterio COURSE (prerrequisito completado hace 1 día), camino cron: crit.timecompleted = fecha del prerrequisito | true | true | ✅ OK | **OK, con matiz**: el camino cron (`completion_criteria_course::cron`, `mark_complete($record->timecompleted)`) copia la fecha del prerrequisito; el camino `review()` on-demand usa `now` (ver TC-15-5b). · _medida_: crit.timecompleted=1791217705 prereq.timecompleted=1791217705 |
| TC-15-5b | extra: mismo prerrequisito por el camino review() on-demand: timecompleted = now (no la fecha D) | now | now | ✅ OK | `aggregate_completions` + `completion_criteria_*`: monotonía por `timecompleted` ya fijado; ver detalle por fila. · _medida_: crit.timecompleted=1791304105 |

## 5. Hallazgos importantes

1. **`sql_like` es sensible a mayúsculas por defecto** (`casesensitive=true`); la nota original asumía lo contrario. En PostgreSQL PHP y SQL de `availability_profile` coinciden. Decisión recomendada: evaluador único y comparación explícita (normalizada) en ambos caminos.
2. **Los 15 casos dorados de permisos G01–G15 se confirmaron tal cual**, incluidos PROHIBIT/PREVENT por cercanía y por rol, switch role (descarta roles reales en la rama), siteadmin con `doanything=false`, guest, usuario implícito, bloqueo de contexto y matrícula suspendida (conserva RA; `is_enrolled(onlyactive)=false`).
3. **Precedencia por cercanía por rol, no global** (G18x/G19x): un PREVENT lejano no anula un ALLOW cercano y viceversa; solo PROHIBIT es "duro". Un PREVENT en categoría (G20x) desplaza al ALLOW de la definición del rol en `/1`.
4. **Bypass `accessallgroups` bajo NOT** (TC-04), **max exclusivo** (TC-05), **objeto borrado bajo NOT** (completion ⇒ false; grade y group ⇒ true, TC-07/X4/X5), **ciclos sin detección** (TC-X2: ambos quedan inaccesibles), **JSON estricto** (TC-X3: `t` float/string, `min` string, `showc` no bool lanzan excepción) y **switch role del docente evalúa restricciones como alumno** (TC-X1): todos reproducidos.
5. **Finalización**: reducción INCOMPLETE > FAIL > PASS > COMPLETE (TC-13), ítem oculto + `require_pass` ⇒ INCOMPLETE, override COMPLETE congelado pero override INCOMPLETE recalculable por vista/nota (TC-14, 14g), `isbulk=true` no emite `course_module_completion_updated` (TC-14f), curso completado es monótono y emite `course_completed` una sola vez (TC-15). El override docente exige `moodle/course:overridecompletion` (excepción para el alumno).
6. Detalles de API útiles: `get_user_capability_course` devuelve un array **indexado 0..n** (no por id de curso); `availableinfo` puede ser un objeto `core_availability_multiple_messages` ⇒ hay que renderizar con `info::format_info`; `$ADMIN` es un global de Moodle (árbol de admin), no usarlo como variable propia.

## Lecciones para la nueva plataforma

- Convertir las tablas de este documento en **tests de contrato** (JUnit/Testcontainers): son verdad observada, no solo lectura de código.
- Implementar el evaluador de capabilities como **primer permiso visto por rol, de la hoja a la raíz**; PROHIBIT corta; unión de roles con PROHIBIT dominante; `user`/`guest` como roles implícitos; `rsw` como sustitución de roles en una rama.
- Separar **autorización (has)** de **acceso al curso (matrícula activa)**: G15 es un caso de prueba obligatorio.
- Un solo evaluador de restricciones (puro, con `Result{available, shown[], hidden}`) y comparaciones de texto **explícitas** (decidir insensibilidad a mayúsculas/acentos; no heredarla del motor SQL).
- Reproducir trampas: `max` exclusivo, NOT con bypass, objeto borrado, ciclos (en la nueva plataforma: validar y rechazar con 422).
- Estado de finalización: `overridden_by` congela solo el COMPLETE; el curso completado no se reabre salvo reset administrativo; `isbulk` no debe emitir eventos de dominio (recalcular por job).
- Separar en la API `uservisible`, `available` y `availableinfo`, y una sección restringida debe resumir el motivo para sus actividades.

## Rutas clave en el código

- Permisos: `lib/accesslib.php` (`has_capability`, `has_capability_in_accessdata` ~L450-700, `role_switch` L4412, bloqueo de contexto L487-500, `get_user_capability_course` L4379).
- Availability: `availability/classes/{info.php,info_module.php,tree.php}`, `availability/condition/{date,grade,completion,group,grouping,profile}/classes/condition.php` (`profile`: L283-330 PHP y L548-600 SQL; `date`: `set_current_time_for_test` L191).
- Modinfo: `lib/modinfolib.php` (`cm_info::obtain_dynamic_data` ~L2635).
- Finalización: `lib/completionlib.php` (`update_state` L574, `internal_get_state` L684, `aggregate_completions` L1753), `completion/classes/api.php` (`mark_course_completions_activity_criteria` L133), `completion/criteria/completion_criteria_{activity,grade,course}.php`, `completion/completion_criteria_completion.php` (`mark_complete` L109).
- Script: `memory/attachments/moodle-lab/validacion-permisos-restricciones.php` (se ejecuta con `php -d max_input_vars=6000 validacion-permisos-restricciones.php [A|B|all]`).
