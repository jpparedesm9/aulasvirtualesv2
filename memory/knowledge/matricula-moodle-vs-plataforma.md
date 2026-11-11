---
tipo: conocimiento
estado: vigente
fecha: 2026-10-07
tags: [moodle, matricula, backup, cobertura, comparativa]
---

# Matrícula y respaldos: Moodle vs. nuestra plataforma

Qué se replicó de Moodle, qué se mejoró y qué falta. Fuentes: [[moodle-matricula-enrol]], [[moodle-contextos-roles-capabilities]], [[moodle-grupos-cohortes-restricciones]], [[moodle-backup-restore-copia-cursos]]. Decisiones: [[0023-matricula-metodos-roles-con-origen]], [[0024-respaldo-nativo-institucion]].

## Matrícula
| Idea de Moodle | Estado | Cómo / mejora |
|---|---|---|
| Matrícula manual (`enrol_manual`) | ✅ | Método `MANUAL`; alta masiva, rol elegible, ventana de fechas, suspender/reactivar |
| Auto-matrícula con clave, cupo y ventana (`enrol_self`) | ✅ | Clave en hash Argon2, límite de intentos, baja voluntaria; deshabilitada por defecto |
| Sincronización con cohortes (`enrol_cohort`) | ✅ | Instantánea al cambiar la cohorte; el repaso periódico no revierte suspensiones manuales |
| Roles protegidos por el método (`roles_protected`) | ✅ | Matrículas por cohorte no editables a mano (409) |
| Roles con dueño (`component/itemid`) | ✅ | `role_assignment.source_type='enrol'`, `source_id=<matrícula>`: solo se limpia lo propio |
| «Solo la última matrícula purga» | ✅ | Consecuencia del dueño por matrícula |
| Fechas de inicio/fin y expiración (`timestart/timeend`, `expiredaction`) | ✅ | `timestamptz NULL`; `SUSPEND`/`UNENROL`; tarea por institución |
| Estado efectivo (`get_enrolled_sql`, `is_enrolled`) | ✅ | Campo `effective` materializado + consulta de desincronizados |
| Importar matrículas (`enrol_flatfile`, subir usuarios) | ✅ mejorado | CSV/JSON con **vista previa** e informe por fila |
| Mis cursos (`enrol_get_my_courses`) | ✅ | `GET /me/courses` (oculta cursos ocultos) |
| Cursos/categorías ocultos | ✅ | 404 sin `course:viewhidden` |
| Sincronización en login (`enrol_check_plugins`) | ❌ a propósito | Reconciliación periódica + eventos, nada en el login |
| Avisos de caducidad (`expirynotify`) | ⏳ | Falta envío de correo asíncrono |
| Grupos y matrícula a grupo | ✅ (rama, sin desplegar) | Paralelo = `course_group` con pertenencia con dueño, modo `NONE`/`VISIBLE`/`SEPARATE` por curso, paralelo de destino en métodos de matrícula y en el CSV; ver [[0106-paralelo-como-grupo-del-curso-periodo-y-permiso-de-calificar]] y [[0108-paralelos-quien-gestiona-que-ve-un-docente-restringido-y-donde-se-cambia-el-modo]] |
| Agrupamientos (`groupings`) y modo de grupos por actividad | ⏳ | Después del frente B; hoy el modo es solo por curso |
| `enrol_meta` (cursos enlazados), `enrol_category` | ⏳ | Mismo SPI de método |
| `enrol_guest` (invitados sin matrícula) | ⏳ | Rol efímero por petición |
| `enrol_fee`/PayPal, `enrol_lti`, `database`/`ldap`/`imsenterprise` | ⏳ | Por plugins de método y eventos de pago |
| Recuperar calificaciones al re-matricular | ⏳ | Cuando exista el libro de calificaciones |
| Varios roles por matrícula | ⏳ | v1: un rol por matrícula |

## Respaldo
| Idea de Moodle | Estado | Cómo / mejora |
|---|---|---|
| Backup/restore completo con manifiesto | ✅ | ZIP + `manifest.json` versionado + NDJSON (no ~30 XML) |
| Cada plugin aporta su backup | ✅ mejorado | `BackupContributor` + test de cobertura de tablas |
| Backups automatizados con retención | ✅ | Política por institución, reclamo atómico, `keepLast` |
| Importar `.mbz` de otra instalación | ✅ | URL prefirmada + validación del manifest |
| Prechecks de compatibilidad por versión | ✅ mejorado | Rechaza solo paquetes de esquema **posterior**; acepta anteriores |
| Restore transaccional con rollback | ✅ mejorado | Moodle no lo tiene; verificación SHA-256 por tabla |
| Respaldo de seguridad antes de restaurar | ✅ | `PRE_RESTORE` automático |
| Datos de actividad del estudiante en el respaldo (avance, entregas y notas) | ✅ | Desde el frente B ([[0106-paralelo-como-grupo-del-curso-periodo-y-permiso-de-calificar]]); el foro y las insignias siguen fuera |
| Backup de curso / actividad, copia, importar de otro curso, reset | ⏳ | [[0008-export-clonado-curso]] |
| Anonimizar al exportar | ⏳ | |
| Cifrado del paquete con clave del cliente | ⏳ | Hoy: bucket privado + URLs de 10 min |
| Streaming a S3 sin fichero temporal / multipart | ⏳ | Necesario para instituciones muy grandes |

Volver a [[00-index]] · [[estado-actual]].
