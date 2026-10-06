---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, priorizacion, roadmap, actividades, mvp]
---

# Priorización de actividades para la nueva plataforma (MVP / v2 / v3 / omitir)

Parte de [[moodle-00-mapa]]. Criterios derivados del análisis de [[moodle-mod-forum]], [[moodle-mod-colaboracion-aprendizaje]], [[moodle-mod-recursos-contenido]], [[moodle-mod-contenido-interactivo-externo]] y del contrato en [[moodle-actividades-contrato-core]]. La arquitectura sobre la que se montan está en [[moodle-actividad-como-plugin]]. Quiz, assign, gradebook y banco de preguntas los prioriza el otro equipo; aquí se asumen como **MVP** de evaluación.

> [!info] Base empírica
> Inventario real de `mod/` (5.0.11): 23 módulos; `chat` y `survey` ya no existen en el core. Complejidad medida con tablas (`db/install.xml`), capabilities (`db/access.php`), eventos (`classes/event`) y callbacks (`lib.php`).

## 1. Criterios de decisión

| Criterio | Pregunta |
|---|---|
| Valor pedagógico/comercial | ¿Lo usa el docente cada semana? ¿Lo exige un cliente corporativo/universitario? |
| Coste de construcción | tablas + capabilities + UI + integraciones |
| Dependencias | ¿requiere gradebook, grupos, notificaciones, ficheros, un servicio externo? |
| Riesgo | seguridad (contenido de terceros), asincronía, estándares |
| Habilita otras | ¿sirve de base de infraestructura (completion, calendario, ratings)? |

## 2. Puntuación

Escala 1-5 (valor alto = 5; coste alto = 5). Prioridad = valor alto y coste bajo primero.

| Actividad | Valor | Coste | Tablas / Caps / Eventos (Moodle) | Decisión |
|---|---|---|---|---|
| page | 5 | 1 | 1 / 3 / 2 | **MVP** |
| resource (archivo) | 5 | 1 | 2 / 3 / 2 | **MVP** |
| url | 4 | 1 | 1 / 3 / 2 | **MVP** |
| label (texto en sección) | 4 | 1 | 1 / 2 / 0 | **MVP** (como bloque de sección) |
| folder | 3 | 1 | 1 / 4 / 4 | **MVP** (subtipo de recurso) |
| book | 4 | 2 | 2 / 4 / 6 | **MVP** (o fusionado con page) |
| forum | 5 | 4 | 10 / 36 / 24 | **MVP recortado** (general + avisos + single) |
| choice | 3 | 1 | 3 / 6 / 8 | **MVP** (plugin de referencia) |
| h5pactivity | 5 | 2 | 3 / 4 / 4 | **MVP-v2** (alto valor/bajo coste con librería JS) |
| quiz / assign (otro equipo) | 5 | 5 | 9 / 18 / 47 ; 7 / 18 / 35 | **MVP** (evaluación) |
| subsection | 3 | 2 | 1 / 1 / 2 | **MVP si árbol de curso**; si no, v2 |
| feedback | 4 | 3 | 8 / 12 / 4 | **v2** |
| bigbluebuttonbn | 4 | 3 | 3 / 14 / 18 | **v2** (MVP-lite: actividad `url` a Meet/Zoom/Jitsi) |
| lti (1.3 launch + AGS) | 4 | 4 | 9 / 8 / 3 | **v2** |
| scorm (1.2/2004 sin secuenciación) | 4 | 4 | 13 / 7 / 11 | **v2** |
| glossary | 3 | 2 | 6 / 16 / 13 | **v2** |
| qbank | 3 | 2 | 1 / 2 / 1 | **v2** (ligado a quiz) |
| wiki | 2 | 4 | 7 / 10 / 16 | **v3** |
| data (base de datos) | 2 | 5 | 4 / 19 / 12 | **v3** (o "formularios dinámicos" genérico) |
| lesson | 2 | 4 | 8 / 7 / 23 | **v3** |
| workshop (peer review) | 2 | 5 | 5+ / 19 / 15 | **v3** |
| imscp | 1 | 2 | 1 / 3 / 2 | **omitir** |
| chat | n/a | n/a | retirado del core en 5.0 | **omitir** |
| survey | n/a | n/a | retirado del core en 5.0 | **omitir** |

## 3. Hoja de ruta

### MVP (primeros 3-4 meses)
Infraestructura transversal (obligatoria antes de cualquier actividad, ver [[moodle-actividades-contrato-core]]):
- `Activity` genérica + `ActivityType` SPI + manifiesto (ver [[moodle-actividad-como-plugin]]).
- Ficheros (`file_asset` + URLs firmadas), HTML sanitizado.
- **Completion** (manual + por vista + por nota) y restricciones de acceso básicas (fecha).
- Eventos de dominio con outbox; log de auditoría.
- Calendario/línea de tiempo (`opens_at/closes_at/completion_expected`).
- Permisos por rol y por actividad; grupos (modo none/separate/visible).

Actividades: `page`, `resource`, `folder`, `url`, `label`, `book`, **`choice`** (referencia), **`forum`** (general/avisos), **H5P** (embed + intentos), y evaluación (quiz/assign del otro equipo). Notificaciones in-app + email.

### v2 (meses 5-9)
`feedback`/encuestas, aula virtual (BBB/Jitsi/Zoom con webhooks y grabaciones), **LTI 1.3** (launch + AGS), **SCORM** (1.2 + 2004 básico), `glossary`, `qbank` compartido, foro ampliado (q&a, ratings, digest, export CSV, informe de participación), subsecciones/árbol, plantillas de curso (export/import por actividad).

### v3 (9+ meses, bajo demanda)
`wiki`, `data` (formularios dinámicos), `lesson` (rutas adaptativas), `workshop` (peer review), NRPS/Deep Linking de LTI, secuenciación SCORM 2004, SCORM AICC, respuestas privadas/inbound email en foro.

### Omitir
`imscp` (sin tracking; cubierto por SCORM/ZIP-HTML), `chat` y `survey` (retirados por Moodle en 5.0; `UPGRADING.md`), foros de tipo `social`.

## 4. Matriz de dependencias

| Capacidad transversal | Requerida por |
|---|---|
| Completion engine | forum, choice, feedback, scorm, lesson, bbb, glossary, data, quiz, assign |
| Gradebook / grade items | forum (ratings+nota), quiz, assign, h5p, scorm, lti AGS, glossary/data (ratings), lesson, workshop |
| Grupos | forum, choice, feedback, data, wiki, lesson, scorm, bbb, workshop |
| Ratings (API común) | forum, glossary, data |
| Comentarios (API común) | wiki, glossary, data |
| Calendario | choice, forum, feedback, lesson, scorm, data, quiz, assign, workshop |
| Ficheros | page, resource, folder, book, forum, scorm, h5p, wiki, data |
| Servicios externos | bbb, lti, h5p (librería), scorm (runtime) |
| Búsqueda | forum, glossary, wiki, book, data |

**Ratings y comentarios**: en Moodle son APIs core compartidas (`rating/`, `comment/`, tablas `rating` y `comments` con `component`/`ratingarea`/`itemid`). En la nueva plataforma crear **dos servicios transversales** (`RatingService`, `CommentService`) con referencia `(target_type, target_id)` antes de construir forum/glossary/data.

## 5. Riesgos y mitigaciones

| Riesgo | Origen en Moodle | Mitigación |
|---|---|---|
| Explosión del foro | 36 capabilities, 10 tablas, 3 tareas | Entregar por capas: lectura/post -> suscripción -> no leídos -> moderación |
| Contenido de terceros (XSS/ejecución) | SCORM/H5P/LTI iframes | Origen separado, CSP, `sandbox`, validación de ZIP |
| Lanzamiento LTI inseguro | OIDC/JWT/JWKS | Librería certificada; pruebas con IMS reference tool |
| Dependencia de BBB | `shared_secret`, webhooks, grabaciones asíncronas | Cola de reintentos, reconciliación `@Scheduled`, feature flag |
| Esquema EAV (`data_content`, `feedback_value`) | EAV | `jsonb` + JSON Schema |
| Cuotas concurrentes (choice `maxanswers`) | Condiciones de carrera | Restricción transaccional / `SELECT FOR UPDATE` |
| Informe de foro dependiente del log | `forum_report_summary_counts` | Proyección propia basada en eventos |

## Lecciones para la nueva plataforma

- Empezar por **recursos + choice + foro recortado + H5P + quiz/assign**: cubre el 80 % del uso diario con pocas tablas propias frente a las 106 tablas de los 23 módulos (suma de `db/install.xml`).
- No arrancar ninguna actividad antes de tener completion, calendario, permisos y eventos; esas cuatro cosas se repiten en las 23 actividades de Moodle y definen el contrato.
- Dejar SCORM y LTI a v2 pero **diseñar desde el MVP** `activity_attempt` y `ExternalLauncher` para no romper el esquema cuando lleguen.
- Mantener `feedback`+`choice` como un único tipo "consulta/encuesta" con `jsonb`; ahorra 11 tablas de Moodle (choice 3 + feedback 8).
- Tratar `wiki`, `data`, `lesson`, `workshop` como candidatos a **productos de pago/premium o plugins de terceros** por su bajo uso relativo y alto coste.
- Medir uso real con telemetría (eventos `activity.viewed`) desde el primer cliente para revalidar esta priorización antes de iniciar v3.
- Documentar cada decisión relevante como ADR en `decisions/` (por ejemplo "SCORM en v2", "feedback+choice unificados", "omitir chat").
- Si hay demanda inmediata de videoconferencia, usar el atajo `url` (enlace a sala) en el MVP y posponer la integración API de BBB a v2.

## Rutas clave en el código

- `mod/` (listado de 23 módulos; ausentes `chat`, `survey`), `UPGRADING.md` (líneas de retiro de chat/survey)
- `mod/*/db/install.xml`, `mod/*/db/access.php`, `mod/*/classes/event/` (fuente de los conteos de la tabla de puntuación)
- `rating/`, `comment/` (APIs transversales), `lib/db/install.xml` (tablas `rating`, `comments`, `event`, `course_modules*`)
- `mod/forum/lib.php`, `mod/scorm/locallib.php`, `mod/lti/locallib.php`, `mod/bigbluebuttonbn/classes/local/proxy/` (componentes de mayor riesgo)
