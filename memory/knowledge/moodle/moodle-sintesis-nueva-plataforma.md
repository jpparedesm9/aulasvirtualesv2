---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, sintesis, arquitectura, diseno]
---

# Síntesis: de Moodle 5 a la nueva plataforma

> [!abstract] Tesis
> Moodle es un monolito PHP de ~1,5 M LOC cuyo valor está en su **modelo de dominio** (curso → sección → actividad, roles por contexto, matrícula, libro de calificaciones como proyección, intentos como log de pasos) y su **extensibilidad por plugins**. Su deuda está en el esquema (sin FK reales, EAV, CSV, epoch `int`), la UI server-rendered y la portabilidad entre 5 motores de BD. Nuestra plataforma debe **copiar el dominio y descartar la deuda**. Índice: [[moodle-00-mapa]].

## 1. Qué replicar (ideas probadas)
| Idea de Moodle | Dónde | Cómo lo hacemos |
|---|---|---|
| Permisos = rol × capability × contexto jerárquico, con `PROHIBIT` > `ALLOW` y `context.path` | [[moodle-contextos-roles-capabilities]] | Tabla `context` con `ltree`/path en PostgreSQL; `PermissionEvaluator` de Spring Security; caché por usuario |
| Matrícula separada del rol; el rol asignado por matrícula lleva `component/itemid` de origen | [[moodle-matricula-enrol]] | `enrollment` + `role_assignment(source_type, source_id)`; estrategias de matrícula como SPI |
| Actividad = fila genérica + tabla/tipo propio | [[moodle-curso-modelo-datos-y-formatos]], [[moodle-actividad-como-plugin]] | `course_module` con PK=FK a tabla por tipo, `jsonb` para config; interfaz `ActivityType` |
| Libro de calificaciones como **proyección** de las actividades (`grade_update`) | [[moodle-libro-calificaciones]], [[moodle-evaluacion-modelo-postgresql]] | Actividades publican eventos de nota; gradebook los consume; guardar nota bruta y penalización separadas |
| Pregunta = identidad + versión inmutable; intento = log de pasos; comportamiento separado del tipo | [[moodle-banco-preguntas]], [[moodle-motor-preguntas]] | `question_entry` + `question_version`; `attempt_step` append-only |
| Restricción de acceso como árbol JSON composable | [[moodle-grupos-cohortes-restricciones]] | `jsonb` + evaluador de condiciones (date, grade, completion, group, profile) |
| Finalización → eventos → competencias/insignias | [[moodle-finalizacion-competencias-insignias]] | Eventos de dominio con outbox transaccional |
| Editor de curso reactivo: acción → servidor → **diff de estado** | [[moodle-curso-modelo-datos-y-formatos]] | Endpoints de comando que devuelven patch; store en Next.js |
| File API por contenido (sha1) + draft area + autorización por plugin | [[moodle-file-api-repositorios-contentbank-h5p]] | Objeto en S3/R2 por hash, URL pre-firmada, política de acceso central |
| Caché de estructura del curso versionada (`cacherev`) | [[moodle-rendimiento-cache-modinfo-reuso]] | Versión por curso en Redis; visibilidad por usuario calculada en memoria |
| Subsistemas con puertos y adaptadores (IA, SMS, pagos, comunicación) | [[moodle-ia-sms-comunicacion-pagos]] | Interfaces Spring + proveedores configurables, auditoría de uso |
| Privacy API por componente (metadata, export, delete) | [[moodle-seguridad-privacidad]] | Interfaz `PrivacyProvider` desde el día 1 |

## 2. Qué evitar (deuda de Moodle)
- **Sin FKs reales** (`$foreign_keys = false`) → usar FKs, `CHECK`, `timestamptz`, `boolean`, `jsonb`. ([[moodle-modelo-datos-catalogo]])
- **EAV y columnas genéricas** (`config`, `enrol.customint1..8`, `scorm_scoes_value`, `data_content`) → `jsonb` con JSON Schema.
- **Orden como CSV** (`course_sections.sequence`) → `position` con unicidad diferida.
- **Cola = tabla `task_adhoc` + cron** → broker (Redis Streams/RabbitMQ) o `SKIP LOCKED` + jobs idempotentes. ([[moodle-eventos-hooks-tareas-cache]])
- **Log estándar como fuente de reportes** (tabla más pesada) → proyecciones propias por evento.
- **Contrato de actividad por convención de nombres** (`mod_xxx_supports`) → SPI tipado y manifiesto.
- **Duplicar curso/actividad vía backup+restore** → clonado de dominio directo; backup sólo para export/import.
- **Autenticación por cookie única en REST v2** → OAuth2/OIDC + JWT desde el inicio.
- **Globales (`$USER`, `$PAGE`)** → inyección de dependencias y contexto de petición explícito.

## 3. Descomposición propuesta (bounded contexts)
Monolito modular Spring Boot (Spring Modulith), un esquema PostgreSQL por módulo, eventos internos con outbox:

1. **identity** — usuarios, perfil, campos personalizados, auth (OIDC), MFA, políticas.
2. **access** — contextos, roles, capabilities, evaluación de permisos.
3. **catalog** — categorías, cursos, secciones, plantillas, formatos.
4. **enrollment** — matrículas, cohortes, grupos, agrupamientos, claves.
5. **learning** — actividades (SPI), recursos, restricciones, finalización.
6. **assessment** — banco de preguntas, quiz, tareas, rúbricas, intentos.
7. **gradebook** — ítems, categorías, agregación, recálculo asíncrono.
8. **content** — archivos, H5P/SCORM, content bank.
9. **communication** — foros, mensajes, notificaciones, calendario.
10. **insight** — logs, reportes, analítica, búsqueda.
11. **integration** — LTI 1.3, webhooks, OAuth, pagos, IA, SMS.
12. **platform** — configuración, tareas, caché, i18n, auditoría, privacidad.

Frontend Next.js (Cloudflare Pages): App Router, UI de curso con estado reactivo (patch del servidor), i18n y accesibilidad WCAG desde el inicio. Para la API: REST + OpenAPI (generada) como contrato; no replicar las 755 funciones sino ~10 % de recursos bien diseñados.

## 4. Priorización funcional
Detalle de actividades en [[moodle-priorizacion-actividades]].
- **MVP:** usuarios/auth, roles y contextos, categorías/cursos/secciones, matrícula (manual, self, cohorte), recursos (page, file, url, label), foro básico (anuncios + debate), tarea (entrega de archivo/texto + calificación), cuestionario con tipos básicos, libro de calificaciones simple, finalización básica, calendario, notificaciones, archivos, i18n.
- **v2:** banco de preguntas versionado completo, rúbricas, grupos/agrupamientos y restricciones de acceso, competencias, insignias, reportes, H5P, LTI 1.3 cliente, backup/export, pagos, app móvil/PWA.
- **v3:** workshop, lesson, wiki, glosario, base de datos, SCORM, videoconferencia (BBB u otro), analítica predictiva, IA asistida, búsqueda global avanzada.
- **Omitir:** chat, survey (eliminados en 5.0), MNet, temas hijos múltiples, formatos de curso legados.

## 5. Riesgos y huecos del estudio
- Moodle **no** trae certificados, Stripe, Elasticsearch ni proveedor OAuth2 en core; si el producto los necesita, se diseñan aparte.
- La REST v2 de Moodle es embrionaria; **no** es modelo a imitar, solo el patrón `#[route]` → OpenAPI.
- No se estudió Moodle LMS en producción (carga real), plugins de terceros (Moodle Plugins directory) ni Moodle 5.1+.
- Algunos informes de agentes marcaron datos no verificados (modo "appless", lista exacta de stores eliminados); ver notas individuales.

## Lecciones para la nueva plataforma
- Empezar por **access + catalog + enrollment**: todo lo demás cuelga de ellos.
- Fijar el contrato `ActivityType` y el bus de eventos **antes** de implementar actividades.
- Diseñar el modelo de datos con integridad referencial real y `jsonb` donde Moodle usa EAV.
- Medir desde el inicio: proyecciones de reportes por evento, no sobre el log.
- Mantener cada decisión en [[decisions/README|ADR]]: ver 0001–0005.

## Rutas clave en el código
Ver las notas enlazadas; punto de partida: `lib/accesslib.php`, `lib/enrollib.php`, `course/format/classes/base.php`, `lib/gradelib.php`, `question/engine/`, `lib/classes/router/`, `lib/classes/hook/`, `backup/moodle2/`.
