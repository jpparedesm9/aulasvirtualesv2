---
tipo: adr
estado: aceptada
fecha: 2026-10-12
tags: [decision, foro, comunidad, modulo, espacios]
---

# ADR-0039 — Un módulo `forum` con espacios (`forum_space`); hoy solo el muro del curso

## Contexto
La funcionalidad de foros se hace en 4 proyectos ([[foro-hoja-de-ruta]]): la comunidad del curso (2), el foro académico con respuestas aceptadas, plazos y calificación (3) y la IA (4). Hay que decidir dónde vive el código de la comunidad: un módulo propio solo para ella, un módulo genérico de «motor de conversación» aparte, o un módulo `forum` con un concepto que permita varios tipos de conversación.

## Decisión
- Un único módulo Spring Modulith `forum` (API pública vacía; implementación en `internal`). Nadie depende de él; su única salida son los tipos de aviso que registra en el SPI de [[0037-aviso-persistido-correo-derivado]] y un oyente de `CourseDeleted`.
- Toda conversación cuelga de un **espacio** (`forum_space`, `kind text CHECK ('WALL')`, único por curso, creado al primer acceso). Temas, mensajes, reacciones, lecturas, reportes y adjuntos se enlazan al espacio, no al curso. El proyecto 3 añade otros valores de `kind` sin migrar datos de la comunidad.
- Se descarta un módulo «solo comunidad» (el foro académico obligaría a moverlo o duplicarlo) y un módulo de motor genérico separado (abstracción sin segundo consumidor real: se habría diseñado sin conocer el proyecto 3). El motor se generaliza **cuando exista el segundo tipo de espacio**, no antes.
- El acceso se evalúa con la capability `forum:*` en el nodo del curso más matrícula vigente (o `forum:moderate`); un usuario sin acceso recibe 404. Solo lectura = curso terminado (`endAt` pasado) y `reopened_at` ausente; un curso sin fecha de fin, o con `reopened_at`, es escribible ([[0041-moderacion-posterior]]).
- Los servicios se mantienen por debajo de ~400 líneas (`ForumTopicService`, `ForumPostService`, `ModerationService`, controladores por tema) para que el motor se pueda extender.

## Consecuencias
- Una tabla extra y una consulta de más (~6 por comprobación de acceso, anotado como mejora posible) a cambio de no migrar al llegar el foro académico.
- La creación perezosa del espacio con `REQUIRES_NEW` puede esperarse a sí misma por el bloqueo de clave foránea si se llama desde una transacción que acaba de crear o bloquea la fila del curso; documentado en el Javadoc y obligatorio no hacerlo.
- `GET .../forum/space` expone al cliente `writable`, `reopened` y las capabilities (`canPost`, `canAnnounce`, `canModerate`, `canReopen`): el plan no lo preveía y el frontend no podía decidir qué mostrar sin él.
- La comunidad queda fuera del respaldo de la institución ([[0024-respaldo-nativo-institucion]]); es una decisión abierta en [[backlog]].

Spec: `docs/superpowers/specs/2026-10-12-comunidad-del-curso-diseno.md` (D7, §3, §14). Plan: `docs/superpowers/plans/2026-10-12-comunidad-del-curso.md`.
Relacionado: [[0003-permisos-roles-contextos]], [[0013-multitenancy-rls]], [[0025-archivos-solo-en-s3-videos-bunny]], [[0040-lectura-por-marca-de-agua]], [[0041-moderacion-posterior]]
