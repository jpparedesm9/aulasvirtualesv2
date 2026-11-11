---
tipo: adr
estado: aceptada
fecha: 2026-11-11
tags: [decision, frente-b, periodo-academico, solo-lectura, catalogo, matricula, material, tareas, foro, calendario, permisos]
---

# ADR-0109: Periodo académico: solo lectura por módulo y foto fija

## Contexto
La entrega 3 del frente B pone en práctica el periodo académico que decidió [[0106-paralelo-como-grupo-del-curso-periodo-y-permiso-de-calificar]]: una institución crea periodos (año lectivo, semestre o convocatoria), los asigna a cursos y cohortes, y **al cerrar un periodo sus cursos quedan en solo lectura** hasta que alguien lo reabre (spec `docs/superpowers/specs/2026-11-10-frente-b-administracion-escolar-diseno.md`, §5, §7, §8–§11). Plan `docs/superpowers/plans/2026-11-11-frente-b-entrega-3-periodo-academico.md` (16 tareas), ejecutado por subagentes con una revisión por tarea. Sigue a [[0108-paralelos-quien-gestiona-que-ve-un-docente-restringido-y-donde-se-cambia-el-modo]] (entrega 2), cuyos paralelos también se bloquean al cerrar. Cada decisión de ejecución salió como `Ruling:` del registro (`.superpowers/sdd/2026-11-11-frente-b-entrega-3-periodo-academico/progress.md`, no versionado).

## Decisión

### Arquitectura
- **El periodo es una entidad del catálogo** (`academic_period`, V49 `additive`; `course.period_id` y `cohort.period_id` con `ON DELETE SET NULL`; permiso `period:manage`, concedido solo a MANAGER). Solo `CLOSED` cambia algo: un curso de un periodo `PLANNED` o `ACTIVE` se escribe igual que uno sin periodo.
- **La pregunta «¿este curso es de solo lectura?» vive en un solo sitio:** `CourseView.readOnly`, `CourseView.requireWritable()` y `Courses.isReadOnly` / `readOnlyAmong`. Ningún otro módulo lee `academic_period` desde Java (salvo las dos consultas de abajo).
- **No hay un punto de paso único:** cada módulo (catálogo, matrícula, material, tareas, foro, calendario) llama a la pregunta en su puerta de escritura, y cada tarea automática salta los cursos cerrados. Orden en una escritura: **primero el permiso de siempre (403 o 404), después 409 `COURSE_READ_ONLY`**; ninguna prueba de permisos existente cambió de resultado.
- **Las lecturas siguen**, también las que escriben por dentro (crear el muro del foro al abrirlo, marcar un tema leído, registrar avance, unirse a una reunión).

### Las 13 decisiones de planificación (★ = las ve una persona)
1. ★ **Un curso de solo lectura no se saca de su periodo:** editar, mover de categoría, cambiar o quitar el periodo y borrar responden 409 mientras su periodo esté cerrado. La única salida es reabrir (`period:manage`). Es la lectura literal de «no hay excepciones por curso» y evita que quien tiene `course:update` se salte el cierre.
2. ★ **No se asigna un curso a un periodo cerrado** (409 `PERIOD_CLOSED`): reabrir, asignar, cerrar.
3. ★ **Un periodo con cursos no se borra** (409 `PERIOD_IN_USE`): borrar uno cerrado reabriría sus cursos sin que nadie lo decida. Las cohortes que apuntaban a un periodo borrado quedan sin periodo.
4. **Ver la lista de periodos** basta con `course:browse` (todo usuario: la necesita el filtro). El número de cursos de cada periodo solo se devuelve a quien tiene `period:manage`.
5. **Asigna el periodo de un curso** quien tiene `course:update` en él (selector en Ajustes); el de una cohorte, quien tiene `cohort:manage`. El periodo de una cohorte es informativo: no restringe nada.
6. ★ **La lista de cursos por defecto esconde los periodos planificados y los cerrados** (spec §5.3: «periodos activos más cursos sin periodo»). Un curso de un periodo `PLANNED` se encuentra con el filtro y en «Mis cursos».
7. ★ **Responder a la asistencia de un evento y entrar a una reunión siguen permitidos** en un curso cerrado. Crear, editar y borrar eventos del curso se bloquean, y no salen recordatorios.
8. ★ **Fijar y cerrar un tema del foro se bloquean** en un curso cerrado. Ocultar, restituir y resolver denuncias siguen permitidos.
9. ★ **Borrar una cohorte conectada a un curso cerrado se rechaza** (409 `COURSE_READ_ONLY`): daría de baja a sus miembros de ese curso y rompería la foto fija. La salida es reabrir el periodo: quitar el método de matrícula con el periodo cerrado también da 409 (el plan decía «o quitar antes el método», que solo vale antes de cerrar; corregido en la ronda final).
10. **Una grabación que llega con el curso cerrado no se publica sola:** queda lista y alguien la publica a mano si el periodo se reabre.
11. **El foro contesta `COURSE_READ_ONLY`, no `FORUM_READ_ONLY`,** cuando la causa es el periodo, y «Reabrir el foro» no se ofrece ni funciona en un curso cerrado (el cierre manda sobre la reapertura).
12. **`CourseAccess` y `EventView.canEdit` bajan a `false` en un curso cerrado**, y `CourseAccess` añade `readOnly`. Son contratos de interfaz («qué puedes hacer ahora»); las puertas del servidor no dependen de ellos y comprueban el permiso real antes del 409. No se hace lo mismo con `materials.canEdit`, que también decide lecturas (borradores). La decisión se completó en la ejecución con `canViewAsEditor` en `CourseAccess` y en `EventView` (abajo).
13. **No se crea el curso con periodo:** se asigna después, en Ajustes. La carga masiva de la entrega 4 no crea cursos.

### Foto fija de la matrícula y por qué dos consultas filtran en SQL
- Mientras el periodo está cerrado, en sus cursos: el repaso no cambia `effective` ni da de baja matrículas vencidas; entrar o salir de una cohorte no crea ni quita matrículas, ni mueve de paralelo; la sincronización de cohortes y de membresía de la institución los salta (también `suspendFormerMembers`); la reconciliación de paralelos de destino los salta. **Al reabrir, el siguiente `reconcile(true)` aplica todo lo pendiente.**
- **Por qué SQL en `findOutOfSync` y `findExpiredToUnenrol`** (`EnrollmentRepository`, la excepción declarada a «nadie lee `academic_period` fuera del catálogo»): se leen por tandas de 200 con `LIMIT`. Filtrar en Java después de leer dejaría la tanda llena de filas de cursos cerrados y las de cursos abiertos no se procesarían nunca. Las dos consultas añaden `AND NOT EXISTS (SELECT 1 FROM course c JOIN academic_period p ON p.id = c.period_id WHERE c.id = e.course_id AND p.status = 'CLOSED')`. Lo fija `ReadOnlyCourseJobsTest.closedCoursesDoNotStarveTheBatch` (201 filas pendientes en un curso cerrado y una en uno abierto).
- Si un periodo se cierra a mitad de una pasada, una tanda ya leída puede escribir una vez en sus cursos (ventana de milisegundos; aceptado en la revisión de la Tarea 7).

### Decisiones de la ejecución que cambian el comportamiento
- **`CourseAccess.canViewAsEditor` (Ruling 9).** La decisión 12 rebajó `canUpdate`, pero la interfaz lo usaba también para decidir lecturas: un editor no matriculado (p. ej. el administrador) perdía «Unidades» y «Calendario» de un curso cerrado y `learn`/`units` lo redirigían; uno matriculado veía la vista de estudiante y perdía los borradores. Rompía «las lecturas siguen funcionando». `CourseAccess` gana `canViewAsEditor` (= tiene `course:update` en el curso, sin mirar el periodo; ni lo rebaja el cierre ni da permiso de escritura) y la interfaz lo usa en los sitios de lectura (pestañas del curso, `learn`, `units`, el raíl del curso); los controles de escritura siguen en `canUpdate`. Sin periodo cerrado coincide con `canUpdate`. Dos decisiones de lectura quedaron en `canUpdate` a propósito: `classroomRedirect` y el rastro «Aula» de las actividades. «Nueva clase» de la vista de editor de una unidad pasó a exigir `canUpdate` (es una escritura): desaparece en un curso cerrado. Alternativa descartada: no rebajar `canUpdate`, que obligaba a revisar todos los controles de escritura.
- **`EventView.canViewAsEditor` (ronda final).** La revisión final encontró el mismo fallo en los eventos: `EventView.canEdit` (rebajado) decidía dos lecturas, «Ver asistentes» y «Ver grabaciones» (lista y reproducción), que el servidor sigue permitiendo con el permiso real. `EventView` gana `canViewAsEditor` (= el `canEdit` real del evento, sin mirar el periodo) y la interfaz lo usa para esas dos lecturas; en el panel de grabaciones «Publicar» y «Eliminar» no se ofrecen con el curso cerrado. El enlace al informe de participación de una actividad del foro pasó también a `canViewAsEditor` (o moderar el foro): un rol propio con `course:update` y sin `forum:moderate` lo perdía.
- **La página pública de la membresía no anuncia cursos cerrados (ronda final):** `MembershipJoinService.publicView` filtra `CourseView.readOnly`, como la sincronización de membresía, que no matricula en ellos a un miembro nuevo.
- **`readOnlyAmong` corta antes (ronda final):** sin ningún periodo `CLOSED` en la institución responde vacío tras una consulta a `academic_period`, sin cargar los cursos (lo llaman el calendario en cada vista, la publicación programada y los recordatorios).
- **Material programado (Ruling 3, límite declarado — decisión pendiente del usuario).** La regla de lectura `Publication.live` trata lo `SCHEDULED` vencido como publicado, así que el material programado cuya fecha llega con el periodo cerrado **se ve**; el repaso no lo materializa (sigue `SCHEDULED`, sin aviso `ItemPublished`). **Contradice la letra de la spec** (§5.2: «no se publica material programado»): se aceptó en la ejecución por coste (unas 19 lecturas de material tendrían que conocer el estado de solo lectura; la fecha la fijó un docente antes del cierre), pero es una decisión de producto que el usuario tiene que confirmar. Arreglo si no la acepta: que `Publication.live` consulte `readOnly` del curso.
- **Lo que no se re-aplica al reabrir:** una grabación que llega con el curso cerrado queda lista (decisión 10) y un vídeo con «publicar cuando esté listo» que quedó listo durante el cierre sigue en borrador con la marca: `publishWaitingItems` solo corre al cambiar de estado el vídeo y ningún repaso lo recoge. Los dos se publican a mano.
- **Limpieza de subidas abandonadas (Ruling 4).** `cleanup` de material sigue borrando, también en cursos cerrados, los borradores de subidas de vídeo nunca completadas (completar da 409): es basura invisible para estudiantes y libera cuota; saltarla dejaría cuota reservada mientras el periodo siga cerrado.
- **Aviso de cierre de una actividad (Ruling 5).** El aviso de «actividad cerrada» cuyo `close_at` cae con el curso cerrado se reclama en silencio (como `claimSilentlyIfNotLive` para actividades no publicadas); el recordatorio se sigue saltando sin reclamar (su ventana es acotada). Saltarlo sin reclamar acumulaba candidatos sin cota inferior (una transacción y una consulta por fila cada 15 min) y, al reabrir meses después, salía un aviso viejo.
- **Orden 404 → 409 en una serie de eventos con alcance ALL (Ruling 6):** el 404 de `requireEditsSeries` (paralelo no visible) va antes del 409, como pide la restricción global.
- **Vaciar una sola fecha de un periodo (Ruling 7)** se hace con dos `PATCH` seguidos (`{clearDates:true}` y la fecha que queda), sin cambiar el backend; si el segundo falla, el formulario muestra el error y el periodo queda sin fechas. Alternativa: `clearStartsOn`/`clearEndsOn` en el backend.
- **Mensajes de la interfaz (Ruling 10):** los mapas de errores del calendario traducen `COURSE_READ_ONLY`, y borrar una cohorte conectada a un curso cerrado (decisión 9) muestra su propio mensaje, no el genérico.
- El panel de comentarios de vídeo muestra el aviso del periodo (no «porque el curso terminó») leyendo `SpaceInfo.courseReadOnly`.

## Alternativas descartadas
- **Un punto de paso único** que bloquee toda escritura de un curso cerrado: la spec (§5.2) lo descarta («no hay un único punto de paso»): cada módulo consulta la pregunta en su propia puerta de escritura, y las lecturas que escriben por dentro (muro del foro, leído, avance) siguen. Cada puerta lleva su prueba.
- **Filtrar en Java los repasos por tandas:** atasca la tanda (ver arriba).
- **Dejar `canUpdate` sin rebajar:** obligaba a revisar todos los controles de escritura de la interfaz; se rebajó y se añadió `canViewAsEditor` para las lecturas.
- **Excepciones por curso** (sacar un curso de un periodo cerrado, asignarlo a uno cerrado): la spec no las admite.

## Consecuencias
- Toda escritura nueva sobre un curso debe llamar a `requireWritable()` después de su permiso, y toda tarea automática nueva debe saltar los cursos cerrados (por SQL si lee por tandas con `LIMIT`). No hay red de seguridad común.
- Toda decisión de lectura nueva en la interfaz debe usar `canViewAsEditor` (de `CourseAccess` o de `EventView`), no `canUpdate` ni `EventView.canEdit`.
- Los pesos de `frontend/scripts/check-bundle.mjs` se comparan redondeados a KB enteros (`Math.round(total) > límite`): el techo efectivo es el límite más 0,49 KB. Al cerrar la entrega, `/tenant/courses/[id]` y `/tenant/design` quedan a menos de 1 KB de ese techo (cifras en `docs/deploy.md` §40).
- Un backend anterior no conoce el cierre: tras una vuelta atrás, los cursos de periodos cerrados vuelven a ser editables hasta que regrese la versión nueva (`docs/deploy.md` §40).
- Límites conocidos y menores diferidos en `docs/deploy.md` §40 y en [[backlog]]; lo aprendido en [[aprendizajes]]; estado en [[estado-actual]].
