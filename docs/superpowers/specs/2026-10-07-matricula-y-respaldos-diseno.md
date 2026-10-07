# Catálogo, matrícula y respaldos nativos — diseño

Fecha: 2026-10-07 · ADR: 0023 (matrícula), 0024 (respaldo nativo), 0025 (archivos solo en S3) · Migración `V9__catalog_enrollment_backup.sql`

Primera fase de dominio sobre la base multi-tenant: cada institución puede organizar cursos, **matricular estudiantes y docentes** y
**respaldar/restaurar toda su plataforma**. Parte de lo aprendido de Moodle (`knowledge/moodle/moodle-matricula-enrol.md`,
`moodle-contextos-roles-capabilities.md`, `moodle-backup-restore-copia-cursos.md`) y corrige sus trampas conocidas.

## 1. Módulos (Spring Modulith)

| Módulo | Responsabilidad | API pública |
|---|---|---|
| `catalog` | Categorías (árbol), cursos, visibilidad | `Courses`, `CourseView`, evento `CourseCreated` |
| `enrollment` | Métodos de matrícula, matrículas, cohortes, importación CSV, autoservicio, reconciliación | `Enrollments` |
| `backup` | Respaldo/restauración de la institución, importación de paquetes, política automática | — (solo API HTTP) |
| `access` (ampliado) | Árbol de contextos con alta/mover/borrar nodos y asignaciones con «dueño» | `Permissions` (nuevos métodos), `ScopeLevels` |
| `shared.backup` | SPI `BackupContributor`/`BackupTable`: cada módulo declara sus tablas | — |

Dependencias: `enrollment → catalog, identity, access`; `catalog → access`; `backup → storage, tenancy, access`. Los demás módulos solo
exponen un `BackupContributor`.

## 2. Contextos y permisos

`scope_node` (ya existente) gana los niveles 40 (categoría) y 50 (curso). Crear un curso crea su nodo hijo del nodo de su categoría (o del
sistema); mover reescribe el `ltree` del subárbol (`PermissionService.moveNode`, rechaza ciclos). Los roles se asignan **en el nodo del
curso**, así que un docente solo gestiona «su» curso aunque la capability se defina en el nodo raíz.

Roles de curso por defecto (arquetipos nuevos `EDITING_TEACHER`, `TEACHER`, `STUDENT`; `DefaultRoles` + backfill SQL en V9):

| Rol | Capabilities |
|---|---|
| `admin` | todas (21) |
| `user` (autenticado) | `course:browse`, `enrol:self` |
| `teacher` (Profesor) | `course:view`, `course:viewhidden`, `course:update`, `enrol:view`, `enrol:manage`, `cohort:view` |
| `assistant` (Profesor sin edición) | `course:view`, `course:viewhidden`, `enrol:view` |
| `student` (Estudiante) | `course:view` |

Capabilities nuevas: `course:{browse,view,viewhidden,create,update,delete}`, `category:manage`, `enrol:{view,manage,config,self}`,
`cohort:{view,manage}`, `backup:manage`. Los cursos o categorías ocultos devuelven 404 a quien no tiene `course:viewhidden`.

## 3. Modelo de matrícula (mejoras sobre Moodle)

- **Método** (`enrol_method`, ≈ `mdl_enrol`): `MANUAL` (uno por curso), `SELF` (autoservicio) y `COHORT`. Columnas tipadas en lugar de
  `customint1..8`: rol, duración (`period_seconds`), ventana de disponibilidad, clave (hash Argon2), cupo, cohorte, acción al vencer
  (`SUSPEND`/`UNENROL`) y acción al salir de la cohorte. Cada curso nace con el manual habilitado y un autoservicio **deshabilitado**.
- **Matrícula** (`enrollment`, ≈ `user_enrolments`): `UNIQUE(method_id, user_id)`, estado `ACTIVE/SUSPENDED`, ventana `starts_at/ends_at`
  (`NULL` = sin límite, no `0`).
- **El acceso lo da el rol**, asignado en el nodo del curso con origen `enrol`/`<id de matrícula>` (como `component/itemid` de Moodle). Por eso
  desmatricular de un método solo retira lo suyo y el usuario conserva el acceso mientras tenga otra matrícula vigente.
- **Estado efectivo derivado y materializado**: `effective` ⇔ matrícula `ACTIVE` ∧ método habilitado ∧ ahora dentro de la ventana. Cada cambio
  recalcula y concede/retira el rol en el acto; una tarea por institución (`EnrollmentScheduler`, 1 min, con *advisory lock*) concede o retira
  cuando una ventana empieza o vence, ejecuta `UNENROL` en las vencidas y, cada 10 ticks, repasa las cohortes. No hay sincronización en el login.
- **Cohortes** (grupos globales de la institución): `cohort`/`cohort_member`. Alta/baja de miembros sincroniza **al instante** los cursos que usan
  esa cohorte. La reactivación de una matrícula suspendida solo ocurre al re-añadir al miembro (el repaso periódico nunca revierte una
  suspensión manual). Las matrículas por cohorte son «protegidas»: no se desmatrícula ni se cambia el rol a mano (409).
- **Autoservicio**: clave opcional, cupo, ventana, rol del método, límite de intentos de clave (20 / 10 min por usuario y método), baja voluntaria.
- **Importación masiva**: CSV (`login,role,start,end`; cabecera opcional; `,` o `;`) o JSON, con **vista previa** (`dryRun=true`) e informe por fila.

## 4. API (prefijo `/api/tenant`)

| Recurso | Endpoints |
|---|---|
| Categorías | `GET/POST /categories` · `PATCH/DELETE /categories/{id}` · `POST /categories/{id}/move {parentId}` |
| Cursos | `GET /courses?query&categoryId&includeSubcategories&includeHidden&page&size` · `POST /courses` · `GET/PATCH/DELETE /courses/{id}` · `POST /courses/{id}/move {categoryId}` |
| Métodos | `GET/POST /courses/{id}/enrol-methods` · `PATCH/DELETE /courses/{id}/enrol-methods/{methodId}` |
| Participantes | `GET /courses/{id}/participants?role&status&query` · `GET /courses/{id}/enrollable-users?query` |
| Matrículas | `POST /courses/{id}/enrollments {userIds[],roleCode,startsAt,endsAt,suspended}` · `PATCH/DELETE /courses/{id}/enrollments/{id}` · `POST /courses/{id}/enrollments/import[?dryRun=true]` (`text/csv` o JSON) |
| Autoservicio | `GET/POST/DELETE /courses/{id}/self-enrol` |
| Mis cursos / roles | `GET /me/courses` · `GET /course-roles` |
| Cohortes | `GET/POST /cohorts` · `GET/PATCH/DELETE /cohorts/{id}` · `GET/POST /cohorts/{id}/members` · `DELETE /cohorts/{id}/members/{userId}` |
| Respaldos | `GET/POST /backups` · `GET/DELETE /backups/{id}` · `GET /backups/{id}/download` · `POST /backups/uploads` + `POST /backups/{id}/complete` (importar) · `POST /backups/{id}/restore {confirm: <slug>, safetyBackup}` · `GET/PUT /backups/policy` |

Errores nuevos (RFC 9457): `ENROLMENT_KEY_INVALID` 403, `ENROLMENT_CLOSED`/`ENROLMENT_FULL`/`ENROLMENT_PROTECTED` 409, `BACKUP_INVALID` 422,
`BACKUP_BUSY` 409. Una violación de unicidad que escapa a las comprobaciones se devuelve como 409 (`CONFLICT`), no como 500.

## 5. Respaldo nativo de la institución

Detalle de la decisión en ADR-0024. Resumen operativo:

- **Paquete ZIP** en S3 (`t/<tenant>/prv/backups/<id>.zip`, privado): `manifest.json` (app, `formatVersion`, `schemaVersion` = última migración
  Flyway, tenant, ajustes de la institución, tablas con filas y SHA-256), `data/<tabla>.ndjson` (una fila JSON por línea) y, opcional,
  `files/<assetId>` con el contenido de los archivos.
- **Qué incluye**: usuarios (con hash de clave), métodos de autenticación, árbol de contextos, roles/permisos/asignaciones, archivos (metadatos y,
  opcionalmente, contenido), tema, categorías, cursos, cohortes, métodos y matrículas, y los ajustes de la institución. **Excluye** tokens de
  refresco y de restablecimiento, dominios (configuración DNS/TLS del entorno) y el propio historial de respaldos. Un test impide que una tabla
  con `tenant_id` quede fuera sin declararlo.
- **Respaldo**: instantánea `REPEATABLE READ` de solo lectura; el `ORDER BY` determinista y la RLS acotan al tenant.
- **Restauración** (sustituye los datos de la institución): confirmación escribiendo el slug; respaldo de seguridad previo (`PRE_RESTORE`);
  una sola transacción que borra las tablas registradas y reinserta; verifica filas y SHA-256 de cada tabla (si no coinciden se revierte todo);
  reasigna los ids de `scope_node` y recalcula los `ltree`; fuerza `tenant_id` y reescribe las claves S3 al prefijo del tenant destino; acepta
  paquetes de esquema anterior (columnas ausentes → valor por defecto) y rechaza los de una versión posterior; tope de bytes descomprimidos.
- **Importar un paquete de otra instalación**: URL prefirmada → `complete` valida el manifest antes de permitir restaurarlo.
- **Automático**: política por institución (`enabled`, `intervalHours`, `keepLast`, `includeFiles`); reclamo atómico en SQL (varias instancias) y retención.
- **Límites conocidos** (backlog): restaurar en otra institución de la *misma* base falla de forma atómica (los UUID ya existen) — el caso de
  uso es restaurar en el mismo tenant o en otra instalación; el paquete se arma en un fichero temporal (borrado al terminar) antes de subirlo.

## 6. Qué se tomó de Moodle y qué se mejoró

Ver la tabla de cobertura en `memory/knowledge/matricula-moodle-vs-plataforma.md`.
