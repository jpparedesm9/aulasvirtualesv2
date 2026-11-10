---
tipo: adr
estado: aceptada
fecha: 2026-11-10
tags: [decision, hoja-de-ruta, certificados, scorm, xapi, lti, sso, accesibilidad, adaptable, administracion, calificador]
---

# ADR-0105: Hoja de ruta de los requisitos técnicos y calificador primero

## Contexto
A la plataforma se le pide poder afirmar seis cosas: SCORM 1.2 y 2004, xAPI y LTI 1.3, inicio de sesión único con Google o Microsoft, diseño adaptable con modo de bajo consumo de datos, accesibilidad WCAG 2.1 y administración (carga masiva de usuarios por CSV, matrícula por paralelo, respaldos y año lectivo). El usuario pidió una estrategia que cuente con lo ya hecho, y después añadió una séptima: certificados que el administrador diseña y que se emiten al culminar el curso.

La auditoría de `main` (`v2.0.0`, 2026-11-10) dio este reparto: el diseño adaptable y la accesibilidad están casi cumplidos; la administración está a medias (hay respaldos, cohortes y CSV de matrículas, pero no CSV que cree usuarios, ni paralelo, ni año lectivo); SCORM, xAPI, LTI y el inicio de sesión único no tienen código. El detalle con rutas está en `docs/superpowers/specs/2026-11-10-requisitos-tecnicos-hoja-de-ruta.md`.

Tres de las seis tarjetas dependen de un calificador que no existe: la nota solo vive en `assignment_submission.points` y el evento `AssignmentGraded` se publica sin consumidores. [[0005-evaluacion-proyeccion]] y [[0004-actividades-como-plugins]] siguen en estado de propuesta.

## Decisión
- **Cinco frentes independientes, en este orden: A → B → C → D → E.** El usuario confirmó que no hay fecha límite y que se trabaja como hoja de ruta (2026-11-10). Cada frente tendrá su spec y su plan propios.
  - **A, cerrar lo que casi está:** respaldo fuera del servidor, móvil probado (proyecto móvil en Playwright, 320 px, tablas de administración), validación de contraste en los temas, pendientes de teclado y lector, modo de bajo consumo de datos, revisión manual y declaración de accesibilidad, CI.
  - **B, administración escolar:** año lectivo, paralelo, carga masiva de usuarios por CSV y ampliar lo que cubre el respaldo de la institución.
  - **C, certificados:** curso culminado como regla del servidor, plantilla que diseña el administrador, «emitir al culminar» por curso, PDF con código y verificación pública.
  - **D, inicio de sesión único:** segundo `AuthMethod` (OIDC) para Google y Microsoft, con configuración por institución en `tenant_auth_method`.
  - **E, estándares:** calificador mínimo, SCORM 1.2, SCORM 2004, LTI 1.3 como plataforma y xAPI, en ese orden.
- **Los certificados entran como séptimo requisito** a petición del usuario (2026-11-10), que confirmó su lugar: frente C, antes del inicio de sesión único. La primera versión emite por culminación; la condición de nota mínima espera al calificador.
- **Los subtítulos se dan por cumplidos**: los ofrece el servicio de vídeo propio, que es el proveedor predeterminado ([[0084-proveedor-de-video-propio-video-service]], [[0092-video-service-sdk-0-2-0-subtitulos-y-transcripcion-bajo-demanda]]). Queda un residuo menor en el backlog: las grabaciones de reuniones y los vídeos S3 directos o de Bunny no llevan pista.
- **El calificador va antes que SCORM y LTI.** Es una proyección de eventos como propone [[0005-evaluacion-proyeccion]], con `AssignmentGraded` como primer consumidor. Sin él, «enviar la nota al calificador» no se puede cumplir.
- **El contenido SCORM se sirve desde un origen separado**, nunca desde el origen de la aplicación: es JavaScript de terceros. La API del runtime vive en una página envoltorio de ese origen y habla con el aula por `postMessage`.
- **Límites que se declaran en lugar de construirse:** SCORM 2004 sin secuenciación avanzada; LTI «compatible», no certificado por 1EdTech; LRS de xAPI funcional sin la conformidad completa de ADL y sin cmi5; LTI como herramienta, PWA y modo sin conexión quedan fuera.

### Decisiones abiertas
Se cierran en la spec de su frente. Lo recomendado, aún sin acuerdo del usuario:
1. **Paralelo = cohorte tipada dentro de un año lectivo**, no grupos al estilo de Moodle. La cohorte ya matricula en bloque ([[0023-matricula-metodos-roles-con-origen]]) y ya limita la audiencia de los eventos ([[0079-calendario-fase-3c-audiencia-por-cohorte]]).
2. **Las aplicaciones de Google y Microsoft son de la plataforma**, con una dirección de retorno central; la institución solo declara su dominio de correo.
3. **Certificados:** hasta dónde llega el diseñador (arte subido con datos encima, o armado entero en la plataforma) y qué cuenta como culminado.

## Alternativas descartadas
- **Empezar por SCORM y LTI**, que es lo que más pesa en una comparación con Moodle. Descartado: son lo más largo, dependen del calificador, y mientras tanto quedarían sin cerrar tarjetas que están cerca de cumplirse.
- **Un «mínimo demostrable» de las seis tarjetas a la vez.** Tiene sentido con una licitación y una fecha. Sin fecha, abre seis frentes y no termina ninguno.
- **Servir el paquete SCORM desde el origen de la aplicación**, que es lo que simplifica la API del runtime. Descartado por seguridad: el contenido de terceros podría llamar al BFF con la sesión del estudiante.
- **Grupos y agrupamientos como en Moodle para el paralelo.** No se descarta del todo: queda como alternativa si un mismo curso debe aislar a sus paralelos entre sí.

## Consecuencias
- `PRODUCT.md` ya afirma «paralelos, periodos, importación masiva», que no existen en esta versión. Promete de más hasta cerrar el frente B.
- El frente A incluye tareas del operador que no son código: bucket R2 para `BACKUP_REMOTE` ([[0096-despliegue-por-imagenes-y-respaldos-automaticos]]) y una revisión manual con lector de pantalla.
- El frente C introduce dos cosas que hoy no existen: el concepto de curso culminado (solo hay completado por ítem, y el automático del vídeo no es a prueba de manipulación) y la generación de PDF en el backend.
- El frente E obliga a cerrar [[0005-evaluacion-proyeccion]] y a decidir cuánto de [[0004-actividades-como-plugins]] se adopta: hoy cada tipo de ítem nuevo exige una migración que reescribe el `CHECK` de `course_item.kind`.
- La sala de reuniones (RealtimeKit) es de terceros y no está auditada: irá como excepción en la declaración de accesibilidad.
- Pendientes en [[backlog]]; estado en [[estado-actual]].
