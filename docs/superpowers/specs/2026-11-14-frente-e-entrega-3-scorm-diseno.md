# Frente E, entrega 3: SCORM 1.2 y 2004 — diseño

**Estado:** **aprobada por el usuario el 2026-11-14** («Aprobado»). Decisión: [[0117-scorm-contenido-en-dominio-aparte-y-nota-calculada]]. La revisión del constructor dejó cuatro preguntas y siete choques con el código:
- el dominio lo eligió el usuario;
- el resto lo resolvió el diseñador por delegación y está marcado «tras la revisión».

**Contexto:**
- Hoja de ruta: ADR-0105 (contenido SCORM en un origen separado; SCORM 2004 sin secuenciación avanzada).
- Entregas anteriores: calificador (ADR-0115) y cuestionarios (ADR-0116, puerto común de actividades `grading`).
- Referencia de Moodle: `memory/knowledge/moodle/moodle-mod-contenido-interactivo-externo.md` §1.
- Patrón de entrega en el borde: `media-worker/README.md` (ADR-0028).

## 1. Intención

La hoja de ruta pide poder afirmar «SCORM 1.2 y 2004»: importar paquetes, registrar avance y enviar la nota al calificador. Es la pieza de interoperabilidad más pedida en capacitación y la que más pesa al compararse con Moodle.

Los clientes llegan con paquetes hechos en Articulate, iSpring o Captivate, a veces con **varios módulos (SCO) en un mismo paquete**.

**Éxito:**
- Un docente sube el `.zip` que exportó de su herramienta o de Moodle.
- El estudiante lo recorre dentro del aula, con un índice si tiene varios módulos.
- Al volver, retoma donde quedó.
- La nota y el completado llegan solos al calificador, a «Mis notas», al avance y a los certificados.
- El docente ve quién terminó, con qué nota y cuánto tiempo dedicó.

## 2. Decisiones del usuario (2026-11-14)

1. **Delegación:** el usuario delega el diseño del frente E, con Moodle como referencia y mejorando donde se pueda; el objetivo es el primer uso real.
2. **Alcance:** paquetes con **varios módulos**, con índice y una nota que los combina (opción B). Si el paquete tiene uno solo, el índice no se muestra.
3. **Enfoque A**, elegido por el diseñador por delegación.

### Enfoques considerados

| Enfoque | A favor | En contra | Elegido |
|---|---|---|---|
| **A. Paquete descomprimido en R2, servido por un Worker en un dominio propio** con enlaces firmados; una página contenedora en ese dominio ofrece la API SCORM (con `scorm-again`) y pasa el avance a la aplicación por `postMessage` | Mismo patrón probado que el vídeo; caché en el borde; el contenido de terceros nunca toca la sesión ni el dominio de la aplicación; sin carga extra en el servidor | Un Worker más que desplegar y un secreto que compartir | **Sí** |
| B. El backend sirve los archivos desde un subdominio | Más simple de razonar | Cada archivo del paquete pasa por la JVM, sin caché en el borde; un aula entera lo nota | No |
| C. Motor comercial (SCORM Cloud de Rustici) | Lo resuelve todo, secuenciación incluida | Cobra por estudiante; los datos salen a un tercero; contradice el argumento de alternativa eficiente | No |

## 3. Objetivos, no objetivos y anti-objetivos

**Objetivos**
- **Actividad `SCORM`** del curso (ítem del material, con publicación, unidad y bloque).
- **Subir el paquete:**
  - un `.zip` de hasta 1 GiB;
  - se valida, se descomprime en R2 y se lee el manifiesto;
  - se reconoce si es 1.2 o 2004 y se arma el árbol de módulos;
  - el estado (procesando, listo, falló) se ve con el motivo.
- **Reemplazar el paquete** por una versión nueva; los intentos ya empezados conservan la suya.
- **Reproductor en el aula:**
  - el paquete corre en un `iframe` del dominio de contenido;
  - índice de módulos con su estado; botón de pantalla completa;
  - retomar donde se quedó (`suspend_data`, `location`).
- **Seguimiento:** estado de cada módulo (completado, aprobado, reprobado, incompleto), puntaje, tiempo y datos de reanudación, guardados en el servidor; reintento si se corta la red.
- **Nota:**
  - por intento, combinando los módulos según un método configurable;
  - entre intentos, según otro método;
  - reescalada a la nota máxima de la actividad;
  - va al calificador y a los certificados por el puerto `grading`.
- **Configuración:** apertura, cierre, intentos, métodos de nota, nota máxima y criterio de completado.
- **Informe del docente:** por persona y por módulo; CSV; borrar los intentos de una persona.
- **Integración** con el avance del ítem, el calendario (cierre), el respaldo, la cuota y la vuelta atrás.

**No objetivos (E3; van al backlog)**
- Secuenciación y navegación de SCORM 2004 (`imsss`, reglas, «rollup» por reglas, objetivos compartidos entre módulos); declarado en ADR-0105.
- AICC y paquetes externos por URL.
- Informe de interacciones (`cmi.interactions`): se guardan, no se muestran.
- Abrir el paquete en una ventana aparte.
- Paquetes sin conexión.
- Excepciones por estudiante.
- Ocultar la nota hasta el cierre (el paquete ya muestra su nota al estudiante).

**Anti-objetivos**
- Que el JavaScript del paquete corra en el dominio de la aplicación o vea la cookie de sesión.
- Que un enlace de contenido sirva para otro paquete, otra persona o pasado su plazo.
- Que un `.zip` malicioso escriba fuera de su carpeta (rutas `../`), agote el disco o la memoria (bomba de compresión) o deje archivos huérfanos.
- Que un corte de red o cerrar la pestaña pierda el avance ya informado por el paquete.
- Que la nota del calificador y la del informe difieran.
- Que un docente vea intentos de personas fuera de sus paralelos.
- Que se escriba en un curso de un periodo cerrado.

## 4. Conceptos

- **Paquete:** el `.zip` subido y su versión descomprimida en R2, bajo `t/<tenant>/scorm/<packageId>/`. Tiene versión (1.2 o 2004), estado (`PROCESSING`, `READY`, `FAILED` con motivo), tamaño descomprimido y el árbol de módulos. Una actividad tiene un paquete vigente; reemplazarlo crea otro.
- **Módulo (SCO):** un elemento del manifiesto con archivo de inicio (`href` del recurso más `parameters`). Tiene título, posición en el árbol, padre y, si el manifiesto los trae:
  - 1.2: `masteryscore`;
  - 2004: `completionThreshold` y `minNormalizedMeasure` del objetivo principal.

  Los recursos sin SCO (`asset`) se muestran en el índice pero no tienen seguimiento.
- **Intento:** el recorrido de una persona por el paquete vigente cuando lo empezó. Guarda, por módulo, el **registro de seguimiento**:
  - los elementos CMI que informa el paquete;
  - campos normalizados: estado de completado, estado de éxito, puntaje `raw`/`min`/`max`/`scaled`, tiempo total, ubicación y `suspend_data`.
- **Estado de un módulo**, normalizado entre 1.2 y 2004:
  - **completado:** `completed` o `passed` (1.2 `lesson_status`; 2004 `completion_status=completed`);
  - **aprobado/reprobado:** `passed`/`failed` (1.2 `lesson_status`; 2004 `success_status`);
  - **en curso:** `incomplete`/`browsed`/`unknown`;
  - **sin empezar.**

## 5. Nota y completado

**Puntaje de un módulo** (0 a 1):
- `score.scaled` si existe (2004);
- si no, `(raw − min) / (max − min)` con `min` = 0 y `max` = 100 por defecto;
- un `raw` sin rango en 1.2 se toma sobre 100;
- valores fuera de [0, 1] se acotan.

**Nota del intento**, según el método (por defecto **promedio**):
- **Promedio:** media de los puntajes de los módulos que informaron puntaje.
- **Más alta:** el mayor de esos puntajes.
- **Suma:** suma de los puntajes / número de módulos con seguimiento.
- **Módulos completados:** módulos completados / módulos con seguimiento.

Un intento **sin ningún puntaje**:
- con el método «Módulos completados», tiene nota;
- con los demás, si todos los módulos están completados o aprobados, **vale la nota máxima** *(decisión del diseñador: muchos paquetes informativos solo marcan «completado»)*;
- si no, no tiene nota.

**Entre intentos:** la más alta (por defecto), promedio, primero o último, sobre los intentos que tienen nota. *(Tras la revisión)* La lógica de `QuizGrades` es interna del módulo `quiz` y Spring Modulith no deja usarla desde otro módulo, así que **pasa al módulo `grading`** como función pura compartida, y `quiz` la usa desde ahí.

**Nota de la actividad:** de 0 a 1000 (por defecto 10), reescalada como en los cuestionarios. **Se calcula al pedirla**; no se guarda por persona.

**Intento terminado:** todos los módulos con seguimiento están completados o aprobados. Un intento terminado da derecho a «Nuevo intento» si quedan intentos (1 por defecto, de 2 a 10, o ilimitados). Si no está terminado, siempre se retoma.

**Criterio de completado del ítem** (por defecto «todos los módulos completados o aprobados»): marca el ítem con `ProgressRecorder.activityParticipated` en el primer intento terminado. Opción alternativa: «al primer módulo empezado».

**Celda en el calificador** (puerto `grading`, tipo `SCORM`):
- `GRADED`: algún intento tiene nota.
- `PENDING`: sin nota y la actividad sigue abierta para la persona.
- `MISSED`: cerrada sin intentos con nota (vale 0; sin fecha de cierre nunca es `MISSED`).
- `SUBMITTED` no existe para SCORM.
- `marksVisible` siempre `true`.
- `openUntil` = cierre futuro, o `null`.
- Los certificados ya tratan cualquier actividad calificable (ADR-0116), pero se revisan por eventos. *(Tras la revisión)* Como la nota se calcula al pedirla, el módulo publica **`ScormGradeChanged(courseId, itemId, userId, at)`** cuando un guardado cambia la nota de la persona: se compara antes y después dentro de la misma transacción. Publica **`ScormAttemptFinished`** cuando un intento queda terminado. `CertificateTriggers` los escucha como a los del cuestionario.

## 6. El reproductor

**Dominio de contenido** *(decisión del usuario, 2026-11-14)*: **`aulas-contenido.kiwikoders.com`**, configurable con `SCORM_CONTENT_BASE_URL`.
- Es un subdominio de un dominio registrable **distinto** de `aulasvirtuales.cloud`, así que el JavaScript de un paquete no puede tocar las cookies ni el almacenamiento de las instituciones.
- No usa un subdominio de `aulasvirtuales.cloud` porque un paquete podría plantar cookies para `.aulasvirtuales.cloud` (las de sesión no llevan `__Host-`) y porque una institución podría reclamar ese nombre.
- **Riesgo que queda:** un paquete puede **fijar** cookies para `.kiwikoders.com`, aunque no **leerlas**. Por eso las demás aplicaciones de `kiwikoders.com` no deben fiarse de cookies de dominio y deben usar cookies de host (sin `Domain=`) o `__Host-`.
- **Requisito:** la zona `kiwikoders.com` tiene que estar en la misma cuenta de Cloudflare que los Workers, para el dominio personalizado y la ruta.

Lo sirve un Worker nuevo, `aulasvirtuales-scorm`, con el bucket R2 por *binding*, como el Worker de vídeo:
- `GET /p/<token>/<ruta>` sirve un archivo del paquete. El **token va en la ruta**, así los enlaces relativos del paquete siguen funcionando.
- El token es `HMAC(clave, "v1\n" + packageId + "\n" + userId + "\n" + origenDelAula + "\n" + exp)` y vale 6 h. Lo firma el backend al abrir el reproductor. **El origen del aula va firmado** *(tras la revisión)*: de él salen la comprobación de `postMessage` y el `frame-ancestors` de cada respuesta, también con los dominios propios de las instituciones.
- **Caché del borde:** la clave de caché **no lleva el token**, porque es por persona; se arma con `packageId` y la ruta. `frame-ancestors` se añade **después** de leer la caché, igual que `media-worker` añade CORS.
- El Worker verifica la firma, que la ruta pertenezca a `t/*/scorm/<packageId>/`, el tipo MIME por extensión, `X-Content-Type-Options: nosniff` y cabeceras de caché; nunca pone cookies.
- **Bloqueado:** listar carpetas y `..`.

**Página contenedora:** `GET /player/<token>`, del mismo Worker.
- Es HTML y JS propios, empaquetados con `scorm-again` (MIT).
- Expone `API` (1.2) y `API_1484_11` (2004) en su `window`. Carga el módulo en un `iframe` hijo del mismo dominio, que encuentra la API subiendo por `window.parent`.
- Se comunica con la página del aula por `postMessage`. Solo acepta el origen esperado del aula, que viaja firmado en el token. Así funcionan también los dominios propios de las instituciones.

**Mensajes:**
- *Del aula a la contenedora:* `init` (versión, datos del módulo, estado guardado del intento) y `navigate` (otro módulo).
- *De la contenedora al aula:* `commit` (elementos CMI cambiados con un `seq`), `terminate` y `error`.

La contenedora acumula los cambios y manda `commit` en cada `Commit`/`LMSCommit`, en `Terminate`/`LMSFinish` y, por las dudas, cada 30 s si hubo cambios.

**Página del aula:** `/courses/{id}/scorm/{itemId}`, ruta propia cargada aparte.
- Encabezado con «Volver al aula».
- Índice de módulos (plegable; a 320 px queda arriba, plegado).
- El `iframe` con `sandbox="allow-scripts allow-same-origin allow-forms allow-popups allow-modals"`. El «same-origin» se refiere al dominio de contenido, distinto del de la aplicación.
- Botón de pantalla completa.

Recibe los `commit` y los guarda por el BFF con la sesión, con autoguardado por secuencia como los cuestionarios:
- los cambios en curso también se guardan en `localStorage`, se reenvían con la red y se borran al confirmarse;
- con 409 de secuencia vieja adopta lo del servidor;
- al cerrar la pestaña usa `fetch(..., {keepalive: true})` **solo si el cuerpo no pasa de 60 KiB**, porque los navegadores cortan `keepalive` en 64 KiB. Lo que de verdad protege el avance en ese caso es la copia de `localStorage`, que se reenvía en la siguiente visita *(tras la revisión)*.

Avisa «Este contenido es de un tercero; si algo no se ve bien, prueba en pantalla completa o en una computadora» cuando el ancho es menor que 768 px. Los paquetes rara vez son adaptables y no los podemos corregir.

**CSP:**
- **Aplicación:** `frame-src` añade el dominio de contenido.
- **Respuestas del Worker:** sin CSP restrictiva, porque los paquetes usan `eval`, estilos en línea y Flash viejo, y están aislados por dominio. Lleva `frame-ancestors` limitado a los orígenes del aula, para que nadie más incruste el contenido.

## 7. Subir y procesar el paquete

1. «Agregar → Paquete SCORM» en un bloque de una unidad (por defecto «Recursos de aprendizaje»). Se crea el ítem en borrador y se sube el `.zip` con el ticket de subida existente (propósito nuevo `SCORM_PACKAGE`, solo `.zip`). *(Tras la revisión)* El tope es el **«máximo por archivo» de la institución** (por defecto 200 MiB), acotado por el tope técnico de una subida (`S3_MATERIAL_MAX_UPLOAD_BYTES`, 1 GiB), como el material.
2. Al completar la subida, un **trabajo en segundo plano**, sin bloquear la petición:
   - descarga el `.zip` a un **archivo temporal en disco**. No se lee en flujo: los enlaces simbólicos y la lista real de entradas solo están en el directorio central del `.zip`. Hace falta espacio temporal del tamaño del `.zip`, que se borra siempre al terminar;
   - valida y descomprime cada entrada a `t/<tenant>/scorm/<packageId>/<ruta>`;
   - lee `imsmanifest.xml` (StAX sin DTD ni entidades externas);
   - guarda el árbol y marca `READY`, o `FAILED` con un motivo legible.
3. *(Tras la revisión)* **El `.zip` se conserva** como archivo `SCORM_PACKAGE`. Sirve para que un respaldo con archivos lleve el paquete, para reprocesarlo tras arreglar el lector y para reconstruirlo al restaurar.
   - **Cuota:** cuentan el `.zip` y el tamaño descomprimido, aunque ocupe el doble; los archivos descomprimidos se registran como uso de la institución.
   - **Antes de descomprimir** se comprueba que quepa: si el tamaño descomprimido que declara el directorio central supera lo que queda de cuota, falla con el motivo `quota`.
4. **Almacenamiento:** `ObjectStorage` gana **listar por prefijo** y **borrar en lote** (`ListObjectsV2`, `DeleteObjects` de a 1000) para el barrido de hasta 20 000 objetos por paquete.

**Validación:**
- Hasta 20 000 entradas y 2 GiB descomprimidos.
- Relación de compresión de 200:1 como máximo por entrada.
- Nada de rutas absolutas, `..`, enlaces simbólicos ni nombres con caracteres de control.
- Tiene que existir `imsmanifest.xml` en la raíz o en una sola carpeta raíz.
- Al menos un recurso de inicio.
- La versión se reconoce por `schemaversion` y los espacios de nombres; si no se reconoce, se intenta 1.2.

**Motivos de fallo** (es/en): `not-zip`, `too-large`, `too-many-files`, `unsafe-path`, `no-manifest`, `bad-manifest`, `no-launch`, `unsupported` (AICC), `quota`, `storage`.

**Reemplazar:**
- sube un paquete nuevo y, cuando queda `READY`, pasa a ser el vigente;
- los intentos terminados guardan el paquete con el que se hicieron;
- los intentos **en curso** siguen con su paquete hasta terminarlos. *(Decisión del diseñador: Moodle reinicia; aquí no se pierde avance.)*
- un barrido borra de R2 los paquetes que ya no son vigentes ni tienen intentos.

## 8. Informe y gestión del docente

**Pestañas de la actividad** (como el cuestionario):
- **Configuración:** fechas, intentos, métodos de nota, nota máxima, completado.
- **Paquete:** versión, estado, módulos y reemplazar.
- **Resultados:**
  - tabla por persona (paralelo y estado: sin empezar, en curso, terminado; intentos, nota, tiempo total, última actividad);
  - detalle por intento y módulo (estado, puntaje, tiempo);
  - CSV con el formato del calificador;
  - **«Borrar intentos»** de una persona, con confirmación y registro.

**Permisos:** sin capacidades nuevas.
- Configurar, paquete y borrar intentos: `course:update`.
- Informe y CSV: `assignment:grade` limitado a sus paralelos (404 para una persona que no ve).
- Jugar: estudiante matriculado activo.
- El personal juega en **modo vista previa**, sin guardar seguimiento.

## 9. Datos (migración V57, `-- compat: additive`)

Tablas nuevas, todas con `tenant_id`, RLS forzada, en `RlsInvariantTest` y en el respaldo:

| Tabla | Contenido |
|---|---|
| **Actividad** (1:1 con `course_item`) | Paquete vigente, fechas, intentos, método por intento, método entre intentos, nota máxima, criterio de completado |
| **Paquete** | Actividad, versión SCORM, estado, motivo, tamaño, número de archivos, fecha |
| **Módulos** | Paquete, identificador, padre, posición, título, href, parámetros, tipo (`sco`/`asset`), umbrales |
| **Intentos** | Actividad, persona, número, paquete, inicio, última actividad, terminado; un solo intento sin terminar por persona |
| **Seguimiento** (intento × módulo) | Campos normalizados, `cmi` (`jsonb`, hasta 256 KiB, `suspend_data` hasta 64 KiB), `seq`, fechas |

Cambios en lo existente:
- `SCORM` en las restricciones de `course_item.kind` y en `ItemKind` (`isActivity` e `isGradable`);
- `ItemBlock.defaultFor(SCORM) = RESOURCES`;
- propósito `SCORM_PACKAGE` en `asset`.

**Respaldo** *(rehecho tras la revisión)*:
- las tablas viajan;
- el `.zip` (`SCORM_PACKAGE`) viaja en un respaldo con archivos, como el resto de archivos y los vídeos;
- la versión descomprimida no viaja. **Al restaurar**, cada paquete con `.zip` vuelve a `PROCESSING` y el trabajo lo descomprime en el prefijo de la institución nueva;
- solo un respaldo **sin** archivos deja la actividad en «Paquete no disponible: vuelve a subirlo».

**Entornos sin el Worker** (desarrollo local, e2e en CI, o un almacenamiento que no es el bucket R2 del Worker) *(tras la revisión)*:
- en el perfil `dev` (y en las pruebas) el backend sirve el contenido por su cuenta en **`/api/dev/scorm/p/<token>/<ruta>`** y `/api/dev/scorm/player/<token>`, leyendo del almacenamiento configurado, con las mismas comprobaciones de firma y ruta;
- esa ruta **no existe fuera de `dev`**;
- en producción, si `SCORM_CONTENT_BASE_URL` no está configurado, «Agregar → Paquete SCORM» no aparece y las actividades existentes muestran «El contenido SCORM no está disponible»;
- la e2e corre contra la ruta de `dev`.

**Vuelta atrás:** como §46. La versión anterior no conoce `SCORM`, así que antes de `rollback.sh` se borran esos ítems con un SQL con guardas.

## 10. Rendimiento

- **Archivos del paquete:** desde la caché del borde; el backend solo firma.
- **Seguimiento:** un `PUT` por `commit`, nunca por cada `SetValue`.
- **Proceso del paquete:** en un hilo de trabajo, en flujo (sin cargar el `.zip` entero en memoria); un trabajo a la vez por réplica.
- **Calificador:** una consulta por lote, como las demás fuentes.

## 11. Pruebas que deben existir

- **Manifiesto:** paquetes de prueba propios, no comerciales, en `backend/src/test/resources/scorm/`:
  - 1.2 de un módulo y de varios con organización anidada;
  - 2004 3.ª y 4.ª edición;
  - `asset` sin seguimiento;
  - `masteryscore`, `completionThreshold`.
- **Validación del `.zip`:** `..`, rutas absolutas, enlaces, bomba de compresión, demasiadas entradas, sin manifiesto, AICC.
- **Normalización y nota:**
  - 1.2 frente a 2004;
  - `raw` sin rango;
  - `scaled`;
  - los cuatro métodos por intento y entre intentos;
  - un intento sin puntaje y completado vale la máxima.
- **Seguimiento:** secuencia vieja → 409; tope de tamaño; persona ajena → 404; periodo cerrado → 409; vista previa no guarda.
- **Reemplazo:** un intento en curso sigue con su paquete; uno nuevo usa el vigente; el barrido no borra paquetes con intentos.
- **Worker:**
  - firma, caducidad, otra persona u otro paquete → 403;
  - ruta fuera de la carpeta → 403/404;
  - tipos MIME;
  - `frame-ancestors`.
- **Contenedora:** con `scorm-again` y un SCO de prueba en el navegador, 1.2 y 2004 envían `commit` y `terminate` por `postMessage`; un mensaje de un origen ajeno se ignora.
- **Calificador y certificados:** columna `SCORM`, estados, aprobación con un paquete.
- **e2e:**
  1. el docente sube un paquete de prueba de dos módulos y publica;
  2. el estudiante juega el primero, sale y retoma;
  3. termina los dos;
  4. la nota aparece en el calificador y en «Mis notas»;
  5. informe y CSV;
  6. 320 px y axe en las pantallas propias (no en el contenido del paquete).

## 12. Lo que queda al constructor

- Nombres de tablas, columnas y endpoints.
- La forma exacta de los mensajes `postMessage`.
- Cómo empaquetar la contenedora (Vite o esbuild dentro del Worker).
- El mapa de tipos MIME.
- Cada cuánto se ejecuta el barrido.
- El diseño visual dentro del sistema de diseño.
