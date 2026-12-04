# Documentos: conexión con la clave y OCR listo para usar (diseño)

Fecha: 2026-12-04. Estado: **borrador, pendiente de aprobación del usuario** (el diseño corto se aprobó en la conversación, con la prueba en el panel).

## 1. Intención

AulasVirtuales necesita convertir documentos con OCR, como TblHome: enviar el archivo, recibir el aviso, bajar texto e imágenes y procesarlos sola. **Lo urgente es la conexión**; el RAG del contenido y otras integraciones vendrán después y se apoyarán en esto. El usuario quiere además **probar desde el panel que el OCR funciona y ver lo que devuelve**.

El servicio es el gateway de VideoProcessor (el mismo de video). Ya tiene todo lo necesario desde el 2026-12-04: clave de documentos que se conecta sola, imágenes por URL firmada y documentos temporales (diseño `ComputeHub/docs/superpowers/specs/2026-12-03-documentos-con-solo-la-clave-design.md`; guía `VideoProcessor/docs/integration/documents.md`). SDK Java `com.kiwikoders.video:video-sdk:0.8.0` en Maven Central.

## 2. Objetivos

1. El administrador de plataforma conecta documentos pegando **solo la clave**.
2. El backend tiene una operación «convierte este archivo» que termina con texto, JSON e imágenes guardados en el almacenamiento de AulasVirtuales y un evento que otro módulo puede escuchar.
3. En la consola de plataforma se sube un archivo de prueba y se ve el retorno completo del OCR.
4. Los documentos son temporales en el servicio: no ocupan disco.

## 3. No objetivos

- Pantallas para docentes o estudiantes, RAG, búsqueda sobre documentos.
- Convertir automáticamente los PDF de los cursos.
- TblHome (diseño propio después).
- Cambiar el gateway, el SDK o ComputeHub.
- Un conversor de Markdown a HTML en el panel.

## 4. Lo que no puede pasar

- Que guardar la clave de documentos rompa la conexión de video (webhook, secretos, reproducción).
- Que un aviso de documentos o de video quede sin atender por compartir receptor.
- Que un secreto, una clave o una URL firmada aparezca en logs, respuestas de la consola (salvo los enlaces de descarga del propio almacenamiento) o `toString()`.
- Que un fallo del servicio de documentos afecte al video o al arranque.

## 5. Enfoques considerados

| Enfoque | Resultado |
|---|---|
| A. Conexión, operación interna de conversión y prueba en la consola | **Elegido por el usuario** |
| B. Solo la clave y la conexión | No permite comprobar el OCR y deja toda la tubería para después |
| C. Convertir ya todos los PDF de los cursos | Gasta GPU sin que nada use el resultado |

## 6. Diseño

### 6.1 Conexión

- Pantalla «Servicio de vídeo» (`settings/video-service`): sección nueva **Documentos** con el campo «Clave de documentos», un interruptor **«Leer páginas escaneadas (OCR)»** (encendido por omisión), estado de la conexión y «Desconectar».
- Ajustes nuevos, cifrados los secretos: `media.documents.api_key`, `media.documents.project_id`, `media.documents.webhook_secret`, `media.documents.secrets_version`, `media.documents.ocr`. La URL del servicio es la misma `media.videoservice.api_base_url` (por omisión `https://video-api.kiwikoders.com`).
- Al guardar: `getIntegration()` con la clave propuesta. Debe traer `documents` en `services`; si no, no se guarda nada y se dice que la clave no es de documentos. Si video está conectado, el `projectId` debe ser el mismo; y al revés, conectar o cambiar la clave de video a otro proyecto distinto del de documentos se rechaza. Motivo: el gateway tiene **un** webhook y **un** secreto por proyecto.
- Después `connectIntegration(urlDelWebhookDeSiempre)`: la **misma** URL que video (`/api/webhooks/video-service`). Se guarda el secreto devuelto. `playback` es nulo para una clave de documentos y no se toca nada de reproducción. Si el gateway rechaza la URL (400), se conecta sin registrarla, como video, y la pantalla lo dice.
- La tarea periódica de secretos refresca también los de documentos.
- **El guardado de video se endurece:** si la clave trae `services` sin `video` (por ejemplo, la de documentos pegada en el campo de video), se rechaza **antes** de `connect`; hoy registraría el webhook y fallaría con un 500 porque `playback` es nulo. El refresco de video también comprueba el nulo. Una respuesta sin `services` (gateway antiguo) se acepta como hoy.
- Documentos tiene su propio camino de conexión y de refresco: funciona aunque video no esté configurado.
- Desconectar documentos borra solo sus ajustes. Desconectar video no desconecta documentos, y viceversa.
- SDK a `0.8.0`.

### 6.2 Webhook

El receptor actual atiende además `document.ready`, `document.failed` y `document.reprocess_failed`. Verifica la firma con el secreto de video y, si no coincide o no existe, con el de documentos (cubre la instalación con solo documentos y el momento en que una rotación llegó a uno antes que al otro). Un aviso de documentos solo **marca** el trabajo para revisarlo ya y responde 200: no descarga nada dentro de la petición ni cree el estado del cuerpo. Un documento desconocido: 200 y nada. Los avisos de video siguen igual.

### 6.3 La operación de conversión

Vive en el módulo `media` (reutiliza el cliente, los ajustes y el webhook, que son internos de ese módulo).

- API pública del módulo: una operación para pedir la conversión de un archivo (nombre, tipo, contenido, institución opcional, referencia libre del llamante) y consultar o borrar el resultado; eventos `DocumentConverted` y `DocumentConversionFailed` en la raíz del módulo, publicados con `ApplicationEventPublisher` (patrón del proyecto).
- Tabla nueva (Flyway `V65`, `-- compat: additive`): un trabajo por conversión, global (sin RLS) con `tenant_id` **nulo** para las pruebas de plataforma; se añade a las listas de exclusiones de `RlsInvariantTest` y de `BackupFlowTest` (consecuencia: los resultados de futuros trabajos de institución no entran en los respaldos). Guarda estado, id del documento en el servicio, páginas, OCR usado, error, prefijo de almacenamiento, fechas y reintentos. Nunca secretos ni URL firmadas.
- **Envío:** síncrono dentro de la petición que lo pide: crear el documento (`fromUpload`, `externalId` = id del trabajo, `expiresInDays: 7`, salidas json, md e imágenes, `ocr: force` si el OCR está pedido y `off` si no: con `auto` fallaría toda imagen y todo PDF escaneado), subir los bytes a la URL firmada (el SDK no lo hace: lo hace el backend con `upload.headers`) y completar. Si algo falla, el trabajo queda fallido con el motivo.
- **Recogida:** una tarea cada 15 s (en `app`, donde corren las tareas) toma, con arriendo de fila, los trabajos pendientes que toca revisar: consulta el documento; si está listo, descarga `document.json`, `document.md` y las imágenes (`include=images`), los guarda, marca el trabajo listo, publica el evento y **borra el documento en el servicio** (`deleteFiles=true`). Si falló, guarda el código y el mensaje y lo borra. El webhook solo adelanta la revisión: sin webhook todo termina igual. La frecuencia de consulta crece con la edad del trabajo; a las 2 horas sin terminar se da por fallido **y se borra el documento en el servicio**, lo que cancela su trabajo (si no, un trabajo retenido por el tope diario del gateway correría después y gastaría GPU). Lo mismo tras agotar los reintentos.
- Errores transitorios no cuentan; 10 fallos reales dan el trabajo por fallido. Un fallo al borrar el remoto no cambia el resultado: queda el vencimiento a 7 días.
- **Almacenamiento:** el privado de AulasVirtuales, con `ObjectStorage`. Prefijo `platform/prv/documents/<trabajo>/` para pruebas y `t/<tenant>/prv/documents/<trabajo>/` para trabajos de una institución. **El segmento `/prv/` es obligatorio:** en producción el cubo tiene lectura pública y solo la regla del cortafuegos que bloquea `/prv/` protege los objetos (`docs/deploy.md`); una prueba lo fija. Dentro, `document.md`, `document.json` e `images/<sha256>.png`.
- `document.md` y `document.json` se guardan **tal como llegan**: sus rutas de imagen son las del servicio (ya borradas), y se emparejan con las guardadas por el nombre del archivo (`<sha256>.png`). Quien escuche `DocumentConverted` recibe esa correspondencia ya resuelta.
- **Topes:** archivo de entrada, el que acepte quien llama (en la prueba, 10 MB); salida: JSON 32 MiB, Markdown 8 MiB, cada imagen 16 MiB, 500 imágenes y 200 MiB en total. Superado un tope, el trabajo falla con un motivo claro. El cliente actual limita cada respuesta JSON del servicio a 256 KiB, que se queda corto hacia las 300 imágenes: las llamadas de documentos usan su propio límite (4 MiB).

### 6.4 Prueba en la consola de plataforma

Página nueva **«Probar OCR»** junto a «Servicio de vídeo» (solo `PLATFORM_ADMIN`).

- Subir un archivo (PDF, Office o imagen) de hasta 10 MB, con el interruptor de OCR para esa prueba (por omisión, el del ajuste).
- Lista de pruebas: archivo, fecha, estado, páginas, tiempo; se actualiza sola mientras haya alguna en curso.
- Detalle de una prueba lista: **texto** (el Markdown tal cual, sin interpretar, los primeros 200 KB), **imágenes** en miniatura, **JSON** plegado (primeros 200 KB), avisos del servicio, y descarga de `document.md` y `document.json` completos. De una fallida, el código y el motivo.
- «Borrar» elimina la prueba y sus archivos. Las pruebas de más de 7 días se borran solas.
- Sin clave de documentos, la página dice qué falta y enlaza a la pantalla de conexión.
- Textos en es y en.

Estas rutas viven en `/api/platform/**` (las sirve `platform-app`); las tareas y el webhook, en `app`. Comparten base de datos y almacenamiento, así que la prueba funciona aunque las atiendan instancias distintas.

## 7. Qué hace falta fuera del código

En ComputeHub, el proyecto de AulasVirtuales: activar **Documentos**, precios `document-mb` y `ocr-mb`, saldo y tope, y crear una **clave de documentos** (la pega el usuario; nunca pasa por el chat). La primera prueba real gasta GPU. Los archivos intermedios se escriben en el perfil de almacenamiento del proyecto (hoy el bucket OVH `aulas-virtuales`) y se borran al recoger el resultado.

## 8. Pruebas

- Conexión: clave sin `documents`, proyecto distinto en los dos sentidos, URL rechazada, solo documentos, rotación, desconexiones cruzadas; video sigue igual.
- Webhook: eventos de documentos firmados con cada secreto, firma mala 401, documento desconocido, avisos de video intactos.
- Conversión (con `FakeVideoService` ampliado con las rutas `/v1/documents`): camino feliz, fallo del servicio, sin webhook, dos instancias a la vez, topes superados, fallo al borrar el remoto, ningún secreto ni URL firmada en la base ni en logs.
- Consola: sin clave, subida, estados, detalle, borrado.
- La clave de documentos en el campo de video se rechaza sin tocar el webhook; las claves de objeto llevan `/prv/`; más de 300 imágenes se recogen.
- `ModularityTest`, `RlsInvariantTest`, `BackupFlowTest` y `MigrationHeaderTest` en verde.

## 9. Entrega

Rama propia, versión de AulasVirtuales por etiqueta `vX.Y.Z` con aprobación del usuario y aprobación en el host. Probar en local contra el gateway falso; la prueba real, en producción desde «Probar OCR» (aprobación aparte por el gasto).

## 10. Decisiones mías (corrígelas si no)

1. La misma URL de webhook y el mismo proyecto para video y documentos.
2. Envío síncrono y recogida por tarea; el webhook solo adelanta.
3. El panel muestra el Markdown sin interpretar (no hay en el proyecto un conversor con tablas e imágenes, y así se ve exactamente lo que llega).
4. Prueba limitada a 10 MB (el tope de subida actual del backend).
5. Las pruebas y sus archivos se borran a los 7 días.
6. Tabla global con `tenant_id` opcional; el aislamiento de futuros trabajos de institución lo garantiza el módulo, no RLS.

## 11. Queda para quien construya

Nombres de clases y rutas REST, forma exacta de la tabla, reparto del arriendo y la cadencia de consulta, y el mensaje propio para un archivo de más de 10 MB (hoy el exceso responde con el código de la importación de preguntas).
