# Integraciones y requisitos técnicos: hoja de ruta

Fecha: 2026-11-10 · Estado: **hoja de ruta aprobada por el usuario (2026-11-10: sin fecha límite)**; el mismo día el usuario añadió los certificados (requisito 7), confirmó que van como frente C y aclaró que los subtítulos ya existen; las decisiones de §7 siguen abiertas · ADR: [[0105-hoja-de-ruta-de-requisitos-tecnicos-y-calificador-primero]]

Este documento no es un diseño que se pueda construir de una vez. Son cinco proyectos independientes. Fija el estado de partida, el orden y qué significa «cumplido» para cada requisito. Cada frente tendrá su propia spec y su propio plan antes de escribir código.

## 1. Los requisitos

Seis tarjetas de una lista externa y una séptima que añadió el usuario:

| # | Tarjeta | Texto que hay que poder sostener |
|---|---|---|
| 1 | SCORM 1.2 y 2004 | Importar paquetes, registrar avance y enviar la nota al calificador. |
| 2 | xAPI y LTI 1.3 | Conectar herramientas externas y registrar actividad fuera del aula. |
| 3 | Inicio de sesión único | Acceso con cuentas institucionales de Google o Microsoft. |
| 4 | Diseño adaptable | Funciona en celular, tableta y computador, con modo de bajo consumo de datos. |
| 5 | Accesibilidad | Pautas WCAG 2.1: contraste, subtítulos, lector de pantalla y teclado. |
| 6 | Administración | Carga masiva de usuarios (CSV), matrícula por paralelo, respaldos y año lectivo. |
| 7 | Certificados | El administrador diseña el formato del certificado y puede indicar que se emita al culminar el curso. |

## 2. Estado de partida (auditado en `main`, `v2.0.0`, 2026-11-10)

| # | Estado | Ya existe | Falta |
|---|---|---|---|
| 1 | Ausente | Puerto de actividades `material/Materials.java` (`createActivityItem`), progreso `item_progress` (V23) con `ProgressRecorder`, Worker de borde `media-worker/`, iframes con `postMessage` filtrado por origen (`frontend/src/lib/progress/use-iframe-progress.ts`) | Importar el zip, reproductor, intentos y nota. No existe calificador |
| 2 | Ausente | JWKS propio (`auth/internal/web/JwksController.java`, `/.well-known/**` público y publicado por Caddy), CSP con orígenes de iframe por variable de entorno (`frontend/src/lib/security/csp.ts`) | Todo: LRS, lanzamiento OIDC de LTI, Deep Linking, devolución de notas |
| 3 | Ausente, con enganche | Interfaz `auth/AuthMethod.java` (solo existe `LocalPasswordAuthMethod`), tabla `tenant_auth_method` sin uso (V2), `password_hash` nullable, `GET /api/public/auth-methods` | Flujo con redirección (hoy `AuthRequest` solo admite usuario y contraseña), configuración por institución, botones en el login |
| 4 | Cerca del 80 % | Aula, ficha del curso, página de la unidad y editores adaptados; menú lateral como hoja en móvil; dos e2e a 375 px; presupuesto de bundle de 300 KB | Modo de bajo consumo (cero código), 26 tablas de administración que en móvil solo se desplazan en horizontal, ningún proyecto móvil en Playwright, vídeo S3 sin calidades |
| 5 | Cerca del 80 % | Radix, axe en Vitest (unos 120 archivos) y en Playwright (47 comprobaciones, etiquetas `wcag2a`, `wcag2aa`, `wcag22aa`), landmarks, `aria-live`, movimiento reducido, **subtítulos y transcripción en los vídeos** (servicio de vídeo propio, el proveedor predeterminado; ADR-0084 y ADR-0092) | Validar el contraste de los temas; reflow a 320 px; enlace de salto en el aula y en `/meet`; CI; declaración de accesibilidad |
| 6 | Cerca del 40 % | Respaldo nativo por institución con interfaz (ADR-0024), `pg_dump` programado (ADR-0096), cohortes y método de matrícula `COHORT`, importación CSV de **matrículas** de cuentas que ya existen (`enrollment/internal/EnrolmentCsv.java`), categorías, fechas del curso | CSV que **cree** usuarios, paralelo, año lectivo; copia de la base fuera del servidor (`BACKUP_REMOTE` vacío) |
| 7 | Ausente | Completado por ítem (`item_progress.completed_at`) y progreso propio por curso (`GET /courses/{id}/progress`); nombre visible fijado por el administrador (ADR-0073, pensado ya para certificados); almacenamiento S3, correo y avisos | El concepto de **curso culminado** no existe (solo ítems), ni plantillas, ni diseñador, ni emisión, ni generación de PDF (no hay librería), ni verificación |

Los porcentajes son una estimación a ojo tras la auditoría, no una medida.

Avisos que salieron de la auditoría:

- `PRODUCT.md:16` ya afirma «paralelos, periodos, importación masiva». En esta versión no existen. Hasta cerrar el frente B, el texto promete de más.
- La skill `aulasvirtuales` describe la v1 (otro repositorio, con `course_groups` y `academic_terms`). No sirve como fuente para la v2.
- **Subtítulos, residuo menor.** Los vídeos que no pasan por el servicio de vídeo no llevan pista: las grabaciones de reuniones (se publican como vídeo S3, `calendar/internal/RecordingPublisher.java`) y los vídeos de una institución que use S3 directo o Bunny. No bloquea la tarjeta 5; queda anotado en el backlog.
- **Completado automático y certificados.** El backlog ya advierte que el completado `AUTO` de un vídeo no es a prueba de manipulación y que no debe usarse para certificados. La regla de culminación del frente C tiene que contar con ello.

## 3. Hallazgo central: el calificador

Tres tarjetas dependen de una pieza que no existe. SCORM «envía la nota al calificador», LTI devuelve notas por AGS y xAPI trae resultados. Hoy la nota solo vive en `assignment_submission.points` (V24) y el evento `assignment/AssignmentGraded.java` se publica sin ningún consumidor.

Por eso el frente E empieza por un **calificador mínimo** y no por SCORM. El diseño de partida ya está escrito: [[0005-evaluacion-proyeccion]] (el libro de calificaciones como proyección de eventos) y el DDL de referencia de `moodle-evaluacion-modelo-postgresql`.

Los certificados tocan esto de lado: la primera versión emite por **culminación**; exigir además una nota mínima queda para cuando exista el calificador.

## 4. Orden

A → B → C → D → E. Sin fecha límite, se ordena por valor frente a riesgo: primero lo que ya casi está, después lo que piden los colegios y no depende de nadie (administración y certificados), luego el acceso y al final los estándares, que son lo más largo y lo que más superficie nueva abre.

La posición de los certificados (frente C, antes del inicio de sesión único) la confirmó el usuario el 2026-11-10.

### Frente A: cerrar lo que casi está (tarjetas 4 y 5, y los respaldos de la 6)

1. **Respaldo fuera del servidor.** Bucket R2 con bloqueo, `BACKUP_REMOTE` activo, restauración completa cronometrada. Tarea del operador ya anotada en el backlog (ADR-0096).
2. **Móvil de verdad.** Proyecto móvil en `frontend/playwright.config.ts`, una prueba a 320 px, y las tablas de administración con una vista de tarjetas por debajo del punto de corte.
3. **Contraste.** El editor de temas calcula el contraste de los pares texto y fondo y no deja guardar por debajo de 4,5:1 (hoy no valida nada, ADR-0020).
4. **Teclado y lector.** Enlace de salto en el aula y en `/meet`, y los pendientes de accesibilidad ya anotados en el backlog (casillas del calendario, `AlertDialog`, tarjeta de unidad, `SortableList`, `h-control-sm` fijo).
5. **Modo de bajo consumo de datos.** Preferencia del usuario más detección de `Save-Data`. Efectos: vídeo sin precarga y con póster, calidad baja donde el proveedor lo permite, miniaturas reducidas, menos sondeo y sin precarga de enlaces.
6. **Evidencia.** Revisión manual con NVDA, VoiceOver y solo teclado; declaración de accesibilidad publicada; axe y el presupuesto de bundle en CI.

### Frente B: administración escolar (tarjeta 6)

1. **Año lectivo.** Entidad por institución (nombre, inicio, fin, estado). Cursos y cohortes se asocian a un año. Los listados muestran el año actual por defecto. Cerrar un año deja sus cursos en solo lectura.
2. **Paralelo.** Ver la decisión abierta de §7.1.
3. **Carga masiva de usuarios por CSV.** Crea las cuentas y, en la misma carga, asigna rol, paralelo y cursos. Con vista previa (`dryRun`) como la importación de matrículas, correo de bienvenida con enlace (ADR-0052) y respeto del tope de usuarios del plan.
4. **Lo que el respaldo no cubre.** `item_progress`, foro e insignias quedan hoy fuera del respaldo de la institución. Para afirmar «respaldos» hay que incluir al menos el progreso y, cuando existan, las notas.

Queda fuera de este frente: clonar o reiniciar un curso para el año siguiente (ADR-0008, propuesta). Es el paso natural después, pero no lo exige la tarjeta.

### Frente C: certificados (tarjeta 7)

1. **Curso culminado.** Regla por curso que decide el servidor: qué ítems cuentan y cuándo el curso está culminado para un estudiante. Publica un evento de culminación. Hoy solo existe el completado por ítem.
2. **Plantilla de certificado.** El administrador de la institución la diseña: fondo, logotipo, firmas y textos con variables (nombre del estudiante, curso, fecha de culminación, horas, institución, año lectivo, código). Con vista previa. Ver la decisión abierta de §7.3.
3. **Asignación por curso.** En cada curso se elige una plantilla y se activa «emitir al culminar».
4. **Emisión.** Automática al culminar, y manual desde la administración. Código único, PDF generado y guardado en S3, aviso y correo al estudiante, «Mis certificados», lista de emitidos con anulación.
5. **Verificación pública.** Página por código y QR en el propio certificado, para que un tercero compruebe que es auténtico.
6. **Respaldo.** Plantillas y certificados emitidos entran en el respaldo de la institución.

Queda para después: condición de nota mínima (necesita el calificador del frente E), Open Badges y firma electrónica con valor legal.

### Frente D: inicio de sesión único (tarjeta 3)

1. Segundo `AuthMethod` de tipo OIDC, con rutas de inicio y de retorno en el BFF (PKCE, `state`, `nonce`). El backend valida el `id_token` y emite el JWT propio de siempre.
2. Configuración por institución en `tenant_auth_method.config`: proveedores activos y dominios de correo permitidos (`hd` en Google, `tid` en Microsoft).
3. Alta automática opcional en el primer acceso, sujeta al tope de usuarios, y vinculación con la cuenta local por correo verificado.
4. Botones en el login, alimentados por `GET /api/public/auth-methods`.

Ver la decisión abierta de §7.2.

### Frente E: estándares (tarjetas 1 y 2)

En este orden, porque cada paso usa el anterior:

1. **Calificador mínimo.** Ítems y notas por curso, como proyección de eventos. Primer consumidor: `AssignmentGraded`. Vista del docente y vista «Mis notas» del estudiante.
2. **SCORM 1.2.** Tipo de ítem nuevo. El zip se descomprime a R2 y se sirve desde un **origen separado** a través de un Worker, nunca desde el origen de la aplicación, porque es JavaScript de terceros. Una página envoltorio en ese origen expone el objeto `API` y habla con el aula por `postMessage`. Intentos, avance y nota al calificador.
3. **SCORM 2004.** El mismo alojamiento con el runtime `API_1484_11`.
4. **LTI 1.3 como plataforma.** Lanzamiento OIDC, Deep Linking y AGS hacia el calificador. NRPS después.
5. **xAPI.** LRS mínimo (recursos de sentencias y de estado). Los verbos `completed`, `passed` y `scored` actualizan el progreso y el calificador cuando el objeto es una actividad del curso. Los paquetes TinCan reutilizan el alojamiento de SCORM.

## 5. Qué significa «cumplido»

| # | Se puede afirmar cuando |
|---|---|
| 1 | Un docente sube un paquete 1.2 y otro 2004 de una herramienta de autor conocida, un estudiante lo completa en el aula, el avance queda registrado y la nota aparece en el calificador |
| 2 | Un administrador registra una herramienta LTI 1.3, un docente la añade a un curso, el estudiante entra sin volver a identificarse y la nota vuelve al calificador; y una herramienta externa envía sentencias xAPI que se ven en el progreso del estudiante |
| 3 | Una institución activa Google o Microsoft, limita el acceso a su dominio y sus usuarios entran con un clic desde el login |
| 4 | Los recorridos de estudiante, docente y administrador pasan en un proyecto móvil de Playwright y a 320 px sin desbordamiento horizontal; el modo de bajo consumo existe, se activa solo con `Save-Data` y su efecto se puede medir en bytes |
| 5 | Ningún recorrido principal tiene fallos de axe en nivel AA, los vídeos llevan subtítulos, los temas no se pueden guardar con contraste insuficiente y hay una declaración de accesibilidad publicada con las excepciones conocidas |
| 6 | Un administrador crea un año lectivo, sube un CSV que crea usuarios y los deja en su paralelo y sus cursos, y restaura un respaldo; la copia de la base sale del servidor cada día |
| 7 | Un administrador diseña una plantilla, la asigna a un curso con «emitir al culminar», un estudiante culmina el curso y recibe el PDF con sus datos, y un tercero lo verifica con el código o el QR |

## 6. Límites que se declaran

- **SCORM 2004:** el runtime sí, la secuenciación y navegación avanzadas no. Es el mismo alcance que la memoria del proyecto anota para Moodle (`moodle-priorizacion-actividades`: «1.2/2004 sin secuenciación»).
- **LTI:** «compatible con LTI 1.3», no «certificado». La certificación de 1EdTech exige una membresía de pago y queda fuera.
- **xAPI:** LRS funcional, sin la conformidad completa de ADL. cmi5 queda fuera.
- **LTI como herramienta** (que otro LMS lance nuestros cursos): fuera. La tarjeta pide conectar herramientas externas, no ser una.
- **WCAG:** la sala de reuniones es un componente de terceros (RealtimeKit) sin auditar; irá como excepción en la declaración hasta revisarla.
- **PWA y modo sin conexión:** fuera. La tarjeta pide bajo consumo, no uso sin red.
- **Certificados:** documento verificable por código, sin firma electrónica con valor legal ni Open Badges.

## 7. Decisiones abiertas

Se cierran en la spec de cada frente. Lo que sigue es la recomendación, no un acuerdo.

1. **Qué es un paralelo.** Recomendación: una **cohorte tipada** dentro de un año lectivo, no grupos al estilo de Moodle. La cohorte ya matricula en bloque (`EnrolMethod.Type.COHORT`) y ya limita la audiencia de los eventos (ADR-0079). Solo faltaría filtrar por paralelo en participantes, entregas y calificador. La alternativa (grupos dentro de un curso, con visibilidad separada) es bastante más trabajo y solo hace falta si un mismo curso debe aislar a sus paralelos entre sí.
2. **De quién son las aplicaciones de Google y Microsoft.** Recomendación: de la **plataforma**, con una dirección de retorno central. Las direcciones de retorno de Google son exactas, sin comodines por subdominio, y así la institución solo declara su dominio de correo. La alternativa (cada institución trae sus credenciales) queda como opción posterior para quien la exija.
3. **Hasta dónde llega el diseñador de certificados.** Dos caminos: el administrador sube su arte ya hecho como fondo y coloca los datos encima, o arma el certificado entero dentro de la plataforma. Sin recomendación todavía: depende de cómo trabajan hoy las instituciones su diploma. También por decidir: qué cuenta como culminado (todos los ítems, solo los marcados como obligatorios, o actividades y evaluaciones) dado que el completado automático del vídeo no es fiable.

## 8. Siguiente paso

Spec y plan del frente A. Sus seis puntos son independientes entre sí; el primero (respaldo remoto) es del operador y no necesita código.
