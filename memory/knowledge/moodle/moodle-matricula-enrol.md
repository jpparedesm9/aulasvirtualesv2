---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, matricula, enrol, cohortes, pagos, acceso]
---

# Moodle 5.0: matrícula (`enrol/*`)

La matrícula responde a **"¿puede este usuario *participar* en este curso?"**, mientras que los roles/capabilities responden "¿qué puede *hacer* en él?" ([[moodle-contextos-roles-capabilities]]). En Moodle ambos mundos están **desacoplados pero se sincronizan**: matricular = (1) crear `user_enrolments` + (2) asignar un rol en el contexto del curso. Ver también [[moodle-usuarios-perfil]], [[moodle-grupos-cohortes-restricciones]] (cohortes y grupos), [[moodle-autenticacion-sesiones]] (login dispara `enrol_check_plugins`), [[moodle-00-mapa]], [[moodle-arquitectura-core]].

## 1. Modelo de datos

```mermaid
erDiagram
    COURSE ||--o{ ENROL : "metodos de matricula"
    ENROL ||--o{ USER_ENROLMENTS : "matriculas"
    USER ||--o{ USER_ENROLMENTS : "participa"
    ROLE ||--o{ ENROL : "rol por defecto roleid"
    ENROL }o--o| COHORT : "customint1 (enrol_cohort)"
    ENROL }o--o| COURSE : "customint1 (enrol_meta)"
    ENROL }o--o| GROUPS : "customint2 (grupo destino)"
    USER_ENROLMENTS }o--|| USER : "modifierid"
    ENROL {
        bigint id PK
        varchar enrol "plugin: manual self cohort"
        int status "0 enabled 1 disabled"
        bigint courseid FK
        bigint sortorder
        varchar name
        bigint enrolperiod "duracion s"
        bigint enrolstartdate
        bigint enrolenddate
        smallint expirynotify
        bigint expirythreshold
        smallint notifyall
        varchar password "clave"
        varchar cost
        varchar currency
        bigint roleid FK
        bigint customint1_8 "semantica por plugin"
        varchar customchar1_3
        text customtext1_4
    }
    USER_ENROLMENTS {
        bigint id PK
        int status "0 active 1 suspended"
        bigint enrolid FK
        bigint userid FK
        bigint timestart
        bigint timeend
        bigint modifierid
        bigint timecreated
        bigint timemodified
    }
```

### `enrol` = instancia de un método de matrícula **en un curso**
- Un curso puede tener N instancias (p.ej. 1 manual + 2 self con claves distintas + 1 cohorte + 1 invitado + 1 de pago).
- `enrol` (char 20) = shortname del plugin (`manual`, `self`, `cohort`, `meta`, `guest`, `paypal`, `fee`, `lti`, `database`, `ldap`, `flatfile`, `category`, `imsenterprise`).
- `status`: `ENROL_INSTANCE_ENABLED=0`, `ENROL_INSTANCE_DISABLED=1` (`lib/enrollib.php`).
- Campos comunes: `enrolperiod` (duración desde la matrícula), `enrolstartdate/enrolenddate` (ventana en que el método **acepta nuevas** matrículas), `expirynotify` (0 no, 1 al matriculador, 2 a todos), `expirythreshold`, `notifyall`, `password` (clave de acceso), `cost`/`currency`, `roleid` (rol que recibe el matriculado).
- **Campos genéricos con significado definido por el plugin** (`customint1..8`, `customchar1..3`, `customdec1..2`, `customtext1..4`) — un anti-patrón consciente: evita una tabla por plugin pero oculta el esquema. Mapeo real (leído del código):

| Plugin | customint1 | customint2 | customint3 | customint4 | customint5 | customint6 | customtext1 |
|---|---|---|---|---|---|---|---|
| `self` | usar clave de grupo (`groupkey`) | días de inactividad antes de desmatricular (`longtimenosee`, seg.) | máx. matriculados | enviar mensaje de bienvenida | id de **cohorte requerida** | permitir nuevas matrículas (`newenrols`) | texto del mensaje de bienvenida |
| `cohort` | `cohort.id` | `groups.id` destino (o `COHORT_CREATE_GROUP`) | | | | | |
| `meta` | `course.id` enlazado | `groups.id` destino (o `ENROL_META_CREATE_GROUP`) | | | | | |
| `manual` | enviar mensaje de bienvenida (`sendcoursewelcomemessage`) | | | | | | mensaje |
| `fee` | `payment_accounts.id` (cuenta de pago); usa `cost`, `currency`, `enrolperiod`, `roleid` | | | | | | |
| `guest` | `password` opcional (clave de invitado) | | | | | | |

### `user_enrolments` = **una matrícula de un usuario a través de una instancia**
- `(enrolid, userid)` lógicamente único (no hay UNIQUE en `install.xml`, el código lo garantiza: `enrol_user` busca antes de insertar).
- `status`: `ENROL_USER_ACTIVE=0`, `ENROL_USER_SUSPENDED=1`.
- `timestart`/`timeend`: ventana de validez; **`timeend=0` significa "sin fin"** en todo el código (`enrol_get_enrolment_end`, `get_enrolled_join`), aunque el DEFAULT del esquema es `2147483647` (`ENROL_MAX_TIMESTAMP`) — inconsistencia histórica.
- Un usuario puede tener **varias** filas en el mismo curso (distintas instancias): "está matriculado" si **alguna** está activa/vigente.

### Estados efectivos
Matrícula **activa** ⇔ `ue.status=0 AND e.status=0 AND ue.timestart < now AND (ue.timeend=0 OR ue.timeend > now)` y plugin habilitado en `$CFG->enrol_plugins_enabled` (default instalación: `manual,guest,self,cohort`). Un plugin deshabilitado deja las matrículas existentes pero **no activas** (`enrol_get_plugins(true)`).

## 2. API de plugin (`enrol_plugin`, `lib/enrollib.php`)

Cada `enrol/<x>/lib.php` define `class enrol_<x>_plugin extends enrol_plugin`. Métodos principales:

| Método | Propósito |
|---|---|
| `enrol_user($instance,$userid,$roleid=null,$timestart=0,$timeend=0,$status=null,$recovergrades=null)` (L2112) | Crea/actualiza `user_enrolments`, dispara `\core\event\user_enrolment_created`, hook `\core_enrol\hook\after_user_enrolled`, y **asigna rol** (`role_assign(..., 'enrol_<plugin>', $instance->id)` si `roles_protected()`, si no manual), recupera calificaciones (`grade_recover_history_grades`), limpia caché `$USER->enrol` |
| `update_user_enrol($instance,$userid,$status,$timestart,$timeend)` (L2214) | Cambia estado/fechas; hook `before_user_enrolment_updated`; `mark_user_dirty`; invalida cache `suspended_userids` |
| `unenrol_user($instance,$userid)` (L2294) | Quita grupos gestionados por el plugin (`groups_members.component='enrol_x'`), `role_unassign_all` de ese plugin, borra `user_enrolments`; **si era la última matrícula del curso**: quita todos los roles del contexto y subcontextos, `groups_delete_group_members`, `grade_user_unenrol` (conserva historial), `user_lastaccess` |
| `roles_protected()` | true ⇒ el plugin "posee" las asignaciones de rol (`component='enrol_x'`) y la UI no las deja tocar |
| `allow_enrol / allow_unenrol / allow_unenrol_user / allow_manage` | ¿el plugin permite que un humano matricule/desmatricule/edite desde la UI de participantes? |
| `can_add_instance($courseid)`, `add_instance($course,$fields)`, `update_instance`, `delete_instance`, `can_delete_instance`, `can_hide_show_instance` | CRUD de instancias; `use_standard_editing_ui()` + `edit_instance_form()`/`edit_instance_validation()` |
| `add_default_instance($course)` | instancias creadas automáticamente al crear el curso (manual, self, guest según config) |
| `get_instance_name($instance)`, `get_info_icons()` | presentación |
| `try_guestaccess($instance)` | acceso de invitado (solo `guest`) → `load_temp_course_role($context,$CFG->guestroleid)` |
| `enrol_page_hook($instance)` | UI de auto-matrícula en la página de inscripción del curso |
| `can_self_enrol($instance)` / `is_self_enrol_available()` | disponibilidad para el usuario actual |
| `sync_user_enrolments($user)` | llamado en cada login por `enrol_check_plugins()` (cache por `enrolments_sync_interval`, def. 1 h) |
| `process_expirations(progress_trace)` (L3006) | tarea periódica: según `expiredaction` (`ENROL_EXT_REMOVED_KEEP/SUSPEND/SUSPENDNOROLES/UNENROL`) actúa sobre `ue.timeend>0 AND timeend<now` |
| `send_expiry_notifications()` (L3130) | avisos antes de caducar (`expirythreshold`) |
| `get_enrol_info($instance)` | datos para web service `core_enrol_get_course_enrolment_methods` |
| `restore_instance / restore_user_enrolment / restore_role_assignment / restore_group_member` | integración con backup/restore |
| `get_user_enrolment_actions()` | iconos editar/desmatricular en la UI de participantes |

Flujo de lectura central (`lib/enrollib.php`):
- `is_enrolled($context,$user,$withcapability,$onlyactive)` (L1385): si es la portada (`SITEID`) todos están "matriculados"; guest nunca; si `$onlyactive` usa `enrol_get_enrolment_end()` (algoritmo de barrido de inicios/fines por orden cronológico → fin real de matrícula, cacheado en `$USER->enrol['enrolled'][$courseid]` hasta ese timestamp); si no, cualquier fila vale (incluso suspendida). Opcionalmente exige capability.
- `get_enrolled_sql()`/`get_enrolled_join()`/`get_enrolled_with_capabilities_join()` (L1536/L1570/L1484): SQL reutilizable "usuarios matriculados (activos) + capability + grupo". **Cuidado**: devuelve duplicados si hay varias matrículas ⇒ `SELECT DISTINCT`.
- `enrol_get_my_courses()` (L598), `enrol_get_users_courses()`: cursos del usuario (usados por Dashboard y "Mis cursos").
- `enrol_get_enrolment_end()` (L1278) y `enrol_check_plugins($user)` (L224, llamado en `session\manager::login_user`).

## 3. Plugins incluidos en 5.0

| Plugin | Uso | Detalles de implementación |
|---|---|---|
| `enrol/manual` | Matrícula por profesor/gestor | `roles_protected()=false` (roles editables); `enrolperiod` por defecto, `expirynotify`, `sync()` para expiraciones; capabilities `enrol/manual:enrol`, `:unenrol`, `:manage`, `:unenrolself`; `enrol_cohort()` helper para matricular cohorte entera (una vez) |
| `enrol/self` | Auto-matrícula, opcionalmente con **clave** (`password`) o **clave de grupo** (`groups.enrolmentkey`, `customint1`), límite de cupos (`customint3`), cohorte requerida (`customint5`), ventana de fechas, desmatrícula por inactividad (`customint2`, lee `user_lastaccess`) | Flujo: `enrol_page_hook` → formulario `enrol/self/classes/form/enrol_form.php` (campo `enrolpassword`; valida contra `instance->password` y, si `customint1`, contra `groups.enrolmentkey` con `enrol_self_check_group_enrolment_key()`) → `enrol_self()` calcula `timeend = now + enrolperiod` y llama `enrol_user($instance,$USER->id,$instance->roleid,$start,$end)`; si la clave coincide con la de un grupo, `groups_add_member`. Capability `enrol/self:enrolself`. Política de contraseñas opcional sobre la clave (`usepasswordpolicy`) |
| `enrol/cohort` | Sincroniza **miembros de una cohorte** con el curso | `customint1=cohort.id`, `customint2=groupid`; `roles_protected()=true`; `enrol_cohort_sync()` en `enrol/cohort/locallib.php` L167: (a) matricula/reactiva a quien está en `cohort_members` y no tiene `ue` (o está suspendido), (b) desmatricula/suspende a quien ya no está (config `unenrolaction`: UNENROL/SUSPEND/SUSPENDNOROLES). Disparado por observer de eventos `cohort_member_added/removed` y por tarea `enrol_cohort_sync` |
| `enrol/meta` | **Cursos enlazados**: matricula a los usuarios de otro curso (`customint1=course.id`) | Observer de `user_enrolment_created/deleted/updated` + `enrol_meta_sync()` (`locallib.php` L261); hereda estado/fechas; opcional grupo destino (`customint2`) |
| `enrol/guest` | Acceso sin matrícula (**no escribe `user_enrolments`**) | `try_guestaccess()` concede rol temporal `$CFG->guestroleid` en `$USER->access['ra']` (`load_temp_course_role()`); opcional clave (`password`), guarda aceptación en `$USER->enrol_guest_passwords` o preferencia `enrol_guest_ws_password_<id>` |
| `enrol/paypal` | Pago vía PayPal (IPN) | `cost`, `currency`, `enrolperiod`, `roleid`; gestionado por `enrol/paypal/ipn.php`; en 5.x el flujo moderno es `enrol_fee` + `payment/gateway/paypal` |
| `enrol/fee` | Pago por la **API de pagos** (`payment/`) | `fee/classes/payment/service_provider.php`: `get_payable()` → `new payable($instance->cost, $instance->currency, $instance->customint1)`; `deliver_order($paymentarea,$instanceid,$paymentid,$userid)` calcula `timeend = timestart + enrolperiod` y llama `enrol_user($instance,$userid,$instance->roleid,$timestart,$timeend)`. Tablas core: `payment_accounts`, `payment_gateways`, `payments(component,paymentarea,itemid,userid,amount,currency,accountid,gateway)` |
| `enrol/lti` | **Herramienta LTI publicada**: otras plataformas (LTI 1.3/2) lanzan un curso/actividad de Moodle y sus usuarios se matriculan automáticamente | Tablas `enrol_lti_tools`, `enrol_lti_users`, `enrol_lti_app_registration`, `enrol_lti_deployment`, `enrol_lti_resource_link`, `enrol_lti_context`, `enrol_lti_user_resource_link`, `enrol_lti_lti2_*` (consumer, nonce, tool_proxy, resource_link, share_key, user_result) y `enrol_lti_tool_consumer_map`; soporta retorno de notas (AGS) y membership service; ver [[moodle-interoperabilidad-lti-oauth-estandares]] |
| `enrol/database` | Sincroniza desde BD externa (tablas de cursos, usuarios y matrículas) | `unenrolaction`, mapeo de roles por `localrolefield`, tarea `enrol/database/classes/task/sync_enrolments.php` |
| `enrol/ldap` | Sincroniza desde grupos/atributos LDAP (contexts, `memberattribute`) y puede crear cursos | roles por contexto LDAP |
| `enrol/flatfile` | CSV leído en cron y borrado: `operation(add\|del), role, user idnumber, course idnumber [, start [, end]]` | p.ej. `add, student, 5, CF101` |
| `enrol/category` | Matricula automáticamente a quienes tienen un **rol en la categoría** (`enrol/category:synchronised`) en todos los cursos de la categoría | observer + tarea de sync |
| `enrol/imsenterprise` | Importación IMS Enterprise XML (cron) | |

Nota: `enrol_mnet` ya no existe en 5.0.

### Matrícula, rol y grupo: coherencia
- **Rol**: `instance->roleid` (rol por defecto del método) o el elegido al matricular manualmente. Para plugins con `roles_protected()` el rol se asigna con `component='enrol_<plugin>'`, `itemid=enrol.id` en `role_assignments`, y desaparece con la desmatrícula de ESA instancia.
- **Grupo**: cohort/meta/self pueden añadir al usuario a un grupo con `groups_members.component='enrol_<plugin>'`, `itemid=enrol.id`; `groups_sync_with_enrolment()` (`group/lib.php` L1194) mantiene la consistencia al cambiar `customint2`.
- **Matrículas múltiples**: si el usuario tiene dos instancias activas, desmatricular de una no lo saca del curso; **solo la última** limpia roles, grupos, `user_lastaccess` y avisa a calificaciones (`grade_user_unenrol`).
- Capability para ver participantes: `moodle/course:viewparticipants`; gestionar matrículas: `moodle/course:enrolreview`, `moodle/course:enrolconfig`, `enrol/<x>:*`.

## 4. UI de gestión
- `enrol/instances.php` (métodos de matrícula del curso), `enrol/editinstance.php`, participantes (`user/index.php` + clase `course_enrolment_manager` en `enrol/locallib.php`), `enrol/editenrolment.php`, `enrol/unenroluser.php`, `enrol/otherusers.php` (usuarios con roles pero sin matrícula), `enrol/bulkchange_forms.php`.
- API web: `enrol/externallib.php` (`core_enrol_get_users_courses`, `core_enrol_get_enrolled_users`, `core_enrol_get_course_enrolment_methods`), `enrol/manual/externallib.php` (`enrol_manual_enrol_users`, `enrol_manual_unenrol_users`), `enrol/self/externallib.php` (`enrol_self_enrol_user`), `enrol/guest/externallib.php`, `enrol/cohort/externallib.php`, `enrol/meta/classes/external`.

## 5. Consultas SQL (PostgreSQL, prefijo `mdl_`)

```sql
-- Participantes ACTIVOS de un curso con su(s) rol(es) (equivale a get_enrolled_sql(onlyactive) + roles)
SELECT DISTINCT u.id, u.firstname, u.lastname, r.shortname AS rol
FROM mdl_user u
JOIN mdl_user_enrolments ue ON ue.userid = u.id
JOIN mdl_enrol e            ON e.id = ue.enrolid AND e.courseid = :courseid
JOIN mdl_context ctx        ON ctx.contextlevel = 50 AND ctx.instanceid = e.courseid
LEFT JOIN mdl_role_assignments ra ON ra.userid = u.id AND ra.contextid = ctx.id
LEFT JOIN mdl_role r        ON r.id = ra.roleid
WHERE u.deleted = 0
  AND ue.status = 0 AND e.status = 0
  AND ue.timestart <= extract(epoch FROM now())
  AND (ue.timeend = 0 OR ue.timeend > extract(epoch FROM now()));

-- Matrículas por método en un curso
SELECT e.enrol, e.name, count(ue.id) FROM mdl_enrol e
LEFT JOIN mdl_user_enrolments ue ON ue.enrolid=e.id
WHERE e.courseid=:courseid GROUP BY e.id;

-- Cohorte → curso: quién debería estar matriculado y no lo está (lógica de enrol_cohort_sync)
SELECT cm.userid, e.id AS enrolid
FROM mdl_cohort_members cm
JOIN mdl_enrol e ON e.customint1 = cm.cohortid AND e.enrol='cohort' AND e.status=0
JOIN mdl_user u ON u.id=cm.userid AND u.deleted=0
LEFT JOIN mdl_user_enrolments ue ON ue.enrolid=e.id AND ue.userid=cm.userid
WHERE ue.id IS NULL OR ue.status=1;

-- Matrículas vencidas pendientes de procesar (process_expirations)
SELECT ue.id, ue.userid, e.courseid, to_timestamp(ue.timeend)
FROM mdl_user_enrolments ue JOIN mdl_enrol e ON e.id=ue.enrolid
WHERE ue.timeend > 0 AND ue.timeend < extract(epoch FROM now());

-- Autoinscripción: cupos usados
SELECT e.id, e.customint3 AS cupo, count(ue.id) AS usados
FROM mdl_enrol e LEFT JOIN mdl_user_enrolments ue ON ue.enrolid=e.id
WHERE e.enrol='self' GROUP BY e.id HAVING e.customint3 > 0;
```

## 6. Eventos y observadores relevantes
`\core\event\user_enrolment_created|updated|deleted`, `\core\event\role_assigned|role_unassigned`, `\core\event\cohort_member_added|removed` — consumidos por `enrol_meta`, `enrol_cohort`, completion (`completion_completion` guarda `timeenrolled`), competencias y calendario. Hooks 5.x: `\core_enrol\hook\after_user_enrolled`, `before_user_enrolment_updated`, `before_user_enrolment_removed`.

## Lecciones para la nueva plataforma

- **Separar "método de acceso" de "participación"**: tablas `enrolment_method(id, course_id, type, status, role_id, config jsonb, start_at, end_at, password_hash, max_enrolled, sort_order)` y `enrollment(id, method_id, user_id, status, starts_at, ends_at, created_by)` con `UNIQUE(method_id, user_id)`. Reemplazar los `customint1..8` de Moodle por `config jsonb` validado por tipo (Java: `sealed interface EnrolmentMethodConfig`), conservando la idea de plugins por `type`.
- **Estrategia `EnrolmentMethod` (Spring)**: interfaz con `canSelfEnrol`, `enrol`, `unenrol`, `sync`, `onExpire`, `rolesProtected` e implementaciones `Manual`, `SelfKey`, `Cohort`, `Meta/LinkedCourse`, `Guest`, `Paid`, `Lti`, `External(SIS/CSV/LDAP)`. Registrar con `@Component` y descubrir por `type`; el login no debería disparar sincronizaciones largas (Moodle lo hace con `enrol_check_plugins` y una caché de 1 h) → usar jobs programados + eventos.
- **Coherencia rol↔matrícula↔grupo con "dueño"**: replicar `component/itemid` (aquí `source_type/source_id`) en `role_assignment` y `group_member` para saber qué método creó cada asignación y limpiar solo lo propio al desmatricular. Regla clave a copiar: **solo al quitar la última matrícula** se purgan roles, grupos y estado de curso.
- **Estado efectivo derivado y reutilizable**: definir una vista/consulta única `active_enrollment` (status + ventana de fechas + método habilitado) como lo hace `get_enrolled_join`; evitar reimplementar el WHERE en cada módulo. Usar `timestamptz` y `ends_at NULL` = sin fin (no `0`/`2147483647`).
- **Acciones de expiración configurables**: enum `KEEP/SUSPEND/SUSPEND_NO_ROLES/UNENROLL` por método (`ENROL_EXT_REMOVED_*`), y avisos previos (`expirynotify/expirythreshold`) en un `@Scheduled`/Quartz job; conservar historial de calificaciones al desmatricular y recuperarlo al re-matricular (`recovergrades`).
- **Pagos desacoplados** (`payments` + `payment_accounts` + `payment_gateways` y callback `deliver_order`): modelar `Payable` y `PaymentCompleted` como evento de dominio; el módulo de matrícula solo implementa `deliver_order`. Idempotencia por `(component, paymentarea, itemid, userid)` para webhooks duplicados (IPN/Stripe).
- **Invitados sin matrícula**: otorgar rol efímero evaluado en tiempo de petición (como `load_temp_course_role`) en vez de crear filas; útil para cursos abiertos/MOOC. Con clave opcional.
- **Cohortes como fuente de verdad institucional** (cohorte = grupo global de usuarios, ver [[moodle-grupos-cohortes-restricciones]]): matricular por cohorte con sincronización idempotente (observer + reconciliación periódica) es la forma más escalable de integrar con SIS/ERP académico (periodo/programa → cohorte → cursos).
- **LTI de entrada** (`enrol_lti`) merece diseño temprano si se quiere que la plataforma sea herramienta de otros LMS: tablas de registro de plataforma/despliegue/contexto/resource-link y mapeo a matrículas.

## Rutas clave en el código

| Tema | Ruta |
|---|---|
| API central | `lib/enrollib.php` (`enrol_plugin` desde ~L1900; `is_enrolled` L1385; `enrol_get_enrolment_end` L1278; `enrol_check_plugins` L224; `get_enrolled_sql` L1536; `enrol_get_my_courses` L598; constantes L31-94) |
| Esquema `enrol`, `user_enrolments`, `cohort*`, `payments*` | `lib/db/install.xml` |
| Plugins | `enrol/{manual,self,cohort,meta,guest,paypal,fee,lti,database,ldap,flatfile,category,imsenterprise}/lib.php` |
| Sync de cohorte | `enrol/cohort/locallib.php` (`enrol_cohort_sync`, L167), `enrol/cohort/classes/task/enrol_cohort_sync.php` |
| Sync meta | `enrol/meta/locallib.php` (`enrol_meta_sync`, L261), `enrol/meta/classes/observer.php` |
| Pago | `enrol/fee/classes/payment/service_provider.php`, `payment/`, `payment/gateway/paypal` |
| LTI | `enrol/lti/`, `enrol/lti/db/install.xml` |
| UI | `enrol/instances.php`, `enrol/editinstance.php`, `enrol/editenrolment.php`, `enrol/unenroluser.php`, `user/index.php` |
| Web services | `enrol/externallib.php`, `enrol/*/externallib.php` |
| Capabilities | `enrol/*/db/access.php` (`enrol/manual:enrol`, `enrol/self:enrolself`, `enrol/self:holdkey`, `enrol/fee:manage`, ...) |
| Sesión/login | `lib/classes/session/manager.php::login_user` (llama `enrol_check_plugins`) |
