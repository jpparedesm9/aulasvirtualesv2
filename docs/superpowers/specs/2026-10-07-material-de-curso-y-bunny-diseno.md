# Material de curso, vídeo en Bunny Stream y archivos en S3 — diseño

Fecha: 2026-10-07 · ADR previstos: 0026 (modelo de material), 0027 (vídeo: subida directa a Bunny y reproducción firmada) · Regla vigente: ADR-0025

Segunda fase de dominio sobre el multitenant: los docentes agregan **material** a sus cursos (texto, archivos, enlaces, vídeo) y los estudiantes lo consumen.
Parte del estudio de Moodle (`memory/knowledge/moodle/moodle-mod-recursos-contenido.md`, `moodle-file-api-repositorios-contentbank-h5p.md`,
`moodle-profundo-editores-media.md`) conservando lo que funciona (el contrato único de «ítem de sección», el borrador antes de publicar, la
autorización de descarga centralizada) y corrigiendo lo que no (formulario por tipo, modo edición, subida que bloquea, identidad de archivo por tupla de textos).

## 1. Objetivos, alcance y no objetivos

**Objetivos**
1. Un docente organiza su curso en **secciones** con **ítems** de cuatro tipos: `PAGE` (documento rico), `FILE`, `LINK` y `VIDEO`.
2. **Los vídeos van a Bunny Stream** (costo) y también se pueden **insertar vídeos de YouTube** (sin costo).
3. **Todo lo que no es vídeo va a S3 (R2)**, que ya está configurado.
4. **Ningún byte de archivo o de vídeo pasa por el backend**: el navegador sube directo al proveedor; la plataforma solo guarda identificadores.
5. El **superadministrador configura las credenciales de Bunny** desde su panel (cifradas, con auditoría y prueba de conexión) y fija **cuotas por institución**.
6. Experiencia de uso muy superior a Moodle (sección 6).

**Alcance de esta fase:** estructura del curso (secciones/ítems), subida y reproducción, estados de publicación (borrador / publicado / programado), cuotas y panel de plataforma.

**No objetivos** (decididos con el usuario, 2026-10-07): seguimiento de progreso/finalización, restricciones de acceso por reglas, subtítulos, DRM, descarga de una sección en ZIP, versiones de archivos, subidas multiparte de archivos muy grandes, tareas y cuestionarios.

## 2. Principio rector: los bytes nunca tocan el backend

```
ARCHIVO (PDF, Word, imagen…)                      VÍDEO (Bunny)
Navegador ─ pide permiso ─────▶ Backend           Navegador ─ pide permiso ─────▶ Backend
          ◀ URL prefirmada PUT ─                            ◀ firma TUS + videoId ─
Navegador ═══ PUT directo ═════▶ R2               Navegador ═══ TUS directo ═════▶ Bunny
Navegador ─ «terminé» ─────────▶ Backend          Bunny ─ webhook (aviso) ───────▶ Backend
          Backend: HEAD en R2 (tamaño y tipo)                Backend: GET del vídeo por API (estado real)
```

El backend solo (a) autoriza y aplica cuotas, (b) crea el registro y emite la credencial temporal, (c) verifica el resultado y (d) firma las URL de reproducción.

## 3. Módulos

| Módulo | Responsabilidad | API pública |
|---|---|---|
| `material` (nuevo) | Secciones e ítems, estados y programación, cuotas y uso, autorización de lectura/edición, `BackupContributor` | `Materials`, eventos `ItemPublished`/`ItemDeleted` |
| `media` (nuevo) | Cliente de Bunny (crear, consultar, borrar vídeos y colecciones), firmas TUS y de reproducción, webhook, sondeo de respaldo, análisis de enlaces de YouTube | `Videos` |
| `storage` (ampliado) | `asset` con propósito `COURSE_MATERIAL`, tipos permitidos y límites propios | `Assets` (sin cambios de contrato) |
| `settings` (ampliado) | Claves `media.bunny.*` y cuotas por defecto, registradas en `SettingRegistry` | `PlatformSettings` |

Dependencias: `material → catalog, access, storage, media`; `media → settings`. Cada módulo registra su `BackupContributor`.

## 4. Modelo de datos (migración `V11`; la `V10` queda reservada para el `REVOKE` de `platform_audit`)

Todas las tablas llevan `tenant_id` con RLS forzada, igual que `V9`.

**`course_section`**: `id`, `tenant_id`, `course_id` (FK), `title`, `summary`, `position` (entero, orden dentro del curso), `status` (`DRAFT|PUBLISHED|SCHEDULED`), `publish_at timestamptz NULL`, `created_at`, `updated_at`.

**`course_item`**: `id`, `tenant_id`, `course_id`, `section_id` (FK), `kind` (`PAGE|FILE|LINK|VIDEO`), `title`, `position`, `status`, `publish_at NULL`, `publish_when_ready boolean` (solo vídeo), `created_by`, fechas. Columnas **tipadas** por caso, en vez de JSON libre:
`page_html text` (HTML ya sanitizado) y `page_doc jsonb` (documento del editor, para reeditar); `asset_id uuid` (FK a `asset`); `link_url text`; `video_id uuid` (FK a `media_video`).
Una restricción `CHECK` exige que cada `kind` tenga **solo** sus columnas rellenas. Índice único `(section_id, position)` diferible para reordenar en una transacción.

**`media_video`**: `id`, `tenant_id`, `provider` (`BUNNY|YOUTUBE`), `external_id` (GUID de Bunny o id de 11 caracteres de YouTube), `title`, `status` (`CREATED|UPLOADING|PROCESSING|READY|FAILED`), `encode_progress`, `duration_seconds`, `size_bytes` (el `storageSize` real devuelto por Bunny), `thumbnail_url`, `declared_size_bytes` (para reservar cuota antes de procesar), `error`, `created_by`, `created_at`, `updated_at`. Único `(provider, external_id)`.

**`tenant_quota`**: `tenant_id` (PK), `video_bytes_limit`, `file_bytes_limit`, `max_video_bytes`, `max_file_bytes` — todos `NULL` = usar el valor por defecto de plataforma.

**Resolver institución desde el webhook.** El webhook llega sin host de institución. Una función SQL `media_video_tenant(external_id text) returns uuid` (`SECURITY DEFINER`, solo lectura, dueña de la migración) devuelve la institución del vídeo y el servicio fija el contexto antes de operar; así no se abre un hueco en la RLS.

**Archivos.** Se reutiliza `asset`. `AssetService.ALLOWED_TYPES` hoy solo admite imágenes y PDF (uso de marca). Se introduce un **propósito** (`BRANDING`, `COURSE_MATERIAL`) con su propia lista de tipos (PDF, Word, Excel, PowerPoint, texto, CSV, ZIP, audio, imágenes) y su propio tope de tamaño. Los tipos activos en un navegador (HTML, SVG) se sirven siempre como descarga (`Content-Disposition: attachment`).

## 5. Bunny Stream: integración verificada en la documentación oficial

**Ajustes de plataforma** (cifrados, con auditoría, recarga en caliente; nuevas claves en `SettingKeys`/`SettingRegistry`, que pasa de `Map.of` a `Map.ofEntries`):

| Clave | Secreta | Uso |
|---|---|---|
| `media.bunny.library_id` | no | Biblioteca de Stream |
| `media.bunny.api_key` | sí | Cabecera `AccessKey` para la API y firma de subida TUS |
| `media.bunny.token_key` | sí | Clave de **autenticación por token** (tarjeta «Token authentication key» en *Security*), distinta de la API key |
| `media.bunny.readonly_key` | sí | Clave de solo lectura: secreto de firma del webhook |
| `media.bunny.cdn_host` | no | Host del CDN para miniaturas |
| `material.default.*` | no | Cuotas y límites por defecto |

**Una biblioteca para toda la plataforma, una colección por institución** (`POST /library/{id}/collections`, guardada al crear la primera subida). Aislamiento real: la propiedad del vídeo se comprueba en nuestra base antes de firmar nada.

**Subida (TUS, directa del navegador).**
1. `POST /api/tenant/courses/{id}/items/video-upload {title, sizeBytes, filename}` → comprueba permiso y cuota, llama a `POST /library/{id}/videos` con `collectionId`, guarda `media_video(CREATED)` y el `course_item` en borrador.
2. Respuesta: `{videoId, libraryId, expire, signature, endpoint}` con `signature = SHA256_HEX(libraryId + apiKey + expire + videoId)`, `expire` = ahora + **24 h** (Bunny no extiende la vigencia al volver a firmar; una subida incompleta se puede reanudar hasta 48 h de inactividad).
3. El navegador usa `tus-js-client` contra `https://video.bunnycdn.com/tusupload` con las cabeceras `AuthorizationSignature`, `AuthorizationExpire`, `VideoId`, `LibraryId` y metadatos `filetype`, `title`, `collection`. Reintentos `[0, 3000, 5000, 10000, 20000, 60000]`.
4. La clave API **nunca** sale del servidor.

**Estado del vídeo.** El webhook de Bunny (`POST /api/webhooks/bunny-stream`) solo es un **aviso**: se valida con **HMAC-SHA256 del cuerpo sin modificar** (cabeceras `X-BunnyStream-Signature`, `-Version: v1`, `-Algorithm: hmac-sha256`; clave: la API key de solo lectura; comparación en tiempo constante), se **ignora el estado del cuerpo** y se hace `GET /library/{id}/videos/{guid}`. Los códigos del webhook y los de la API **no coinciden** (webhook: 3 = terminado; API: 4 = `Finished`, 5 = `Error`, 6 = `UploadFailed`), por eso solo se interpreta el estado de la API:

| Estado de la API | `media_video.status` |
|---|---|
| 0 Created | `CREATED` |
| 1 Uploaded, 2 Processing, 3 Transcoding, 7–8 JIT | `PROCESSING` |
| 4 Finished | `READY` (se guardan `length`, `storageSize`, miniatura) |
| 5 Error, 6 UploadFailed | `FAILED` |

El webhook es idempotente (se deduplica por `guid` + estado leído) y responde `200` aun si el vídeo no existe. Una **tarea de respaldo** (cada 2 min, con bloqueo asesor) relee los vídeos en `CREATED/UPLOADING/PROCESSING` con más de 3 min, por si el webhook no llegó. Bunny **no permite configurar el webhook ni la autenticación por token por API**: son dos pasos manuales que el panel explica.

**Reproducción protegida.** `GET /api/tenant/items/{id}/playback` exige sesión, acceso efectivo al curso (o `course:update`) e ítem publicado. Devuelve `https://player.mediadelivery.net/embed/{library}/{video}?token=…&expires=…` con `token = SHA256_HEX(tokenKey + videoId + expires)`, `expires` en segundos, validez **15 min**, `Cache-Control: no-store`. El docente en borrador obtiene su propia URL.

**YouTube.** Se pega un enlace; se aceptan solo `youtube.com`, `www.youtube.com`, `m.youtube.com` y `youtu.be`, extrayendo un id de 11 caracteres `[A-Za-z0-9_-]`. El título se obtiene por oEmbed (host fijo, límite de 3 s, sin redirecciones) y puede editarse. Se reproduce con `youtube-nocookie.com`. No consume cuota.

**Costos.** Bunny cobra el almacenamiento desde 0,01 USD/GB y la entrega desde 0,005 USD/GB; la codificación estándar (H.264 hasta 1080p) es gratuita. Fuente: documentación de precios de Bunny; **confirmar tarifas vigentes antes de presupuestar**.

**Limpieza.** Se borran por API los vídeos de Bunny en `CREATED/UPLOADING` con más de 48 h y los `asset` `PENDING` con más de 24 h; al eliminar un ítem se borra el vídeo en Bunny (`DELETE`) o el objeto en R2. Si Bunny falla al borrar, queda en una cola de reintentos y no bloquea la acción del docente.

## 6. Experiencia de usuario

**Pestaña «Contenido» del curso**, editable en el lugar para quien tiene `course:update`, sin «modo edición». Botón **«Ver como estudiante»** para previsualizar.

| Moodle | Aquí |
|---|---|
| Activar «modo edición» y abrir un formulario por tipo | Edición directa en la página; un solo botón **Agregar** por sección y **arrastrar y soltar** |
| Subir un vídeo bloquea la pantalla | **Bandeja de subidas** flotante: progreso, pausa/reanudar (TUS), reintento, cancelar; sigue al navegar por el curso y avisa al cerrar con subidas activas |
| Sin estado del procesamiento | El ítem aparece de inmediato en borrador con «Subiendo 42 %», «Procesando», «Listo»; casilla **«Publicar cuando esté listo»** |
| Renombrar exige el formulario | Clic sobre el título para renombrar en línea |

**Docente**
- **Clasificación automática**: al soltar varios archivos, los vídeos van a Bunny y los documentos a R2; un enlace pegado de YouTube crea un vídeo y cualquier otro enlace crea un ítem `LINK`; el título se toma del nombre del archivo.
- **Reordenar** arrastrando (secciones e ítems, también entre secciones) y con teclado; **acciones en bloque** (publicar, ocultar, mover, eliminar). **Programar** una fecha de publicación desde un menú.
- **Página rica**: editor con títulos, listas, tablas, imágenes pegadas o arrastradas (a R2), vídeo (YouTube o uno ya subido), enlaces y archivos; **autoguardado de borrador**. El HTML se sanitiza en el servidor con lista blanca (sin `iframe` ni `script`); los reproductores incrustados son **nodos tipados** de dominios permitidos.
- **Cuota visible** (barra de uso) y comprobación **antes** de subir.

**Estudiante**: solo ve lo publicado (y lo programado cuando llega su fecha). Secciones plegables, icono por tipo, duración del vídeo o tamaño del archivo, visor con **anterior/siguiente**, PDF en la página y descarga para el resto, buscador por título, buen funcionamiento en móvil y con teclado.

**Panel de plataforma** (portal superadmin, sigue el patrón de `/platform/console/settings/storage`):
- Pantalla **«Bunny Stream»**: los cinco ajustes con secretos enmascarados (últimos 4), botón **Probar conexión** (una consulta de colecciones con la clave real valida biblioteca y API key), la **URL del webhook** para copiar y la lista de los dos pasos manuales en Bunny. La clave de token no se puede validar de forma remota; se explica cómo comprobarla con la primera reproducción.
- **Cuotas por defecto** y, en la ficha de cada institución, **sus cuotas** con el uso actual.
- Sin Bunny configurado, los docentes siguen usando archivos, enlaces y YouTube y ven un aviso claro al intentar subir un vídeo.

## 7. Cuotas

Uso = suma de `media_video.size_bytes` (`BUNNY`, real tras codificar) más `declared_size_bytes` de los pendientes, y suma de `asset.size` de `COURSE_MATERIAL` en estado `READY`. Al pedir una subida se rechaza con `QUOTA_EXCEEDED` (409, con lo que queda disponible) si `uso + tamaño declarado > límite`, o `UPLOAD_TOO_LARGE` si supera el máximo por vídeo o archivo. Avisos en la interfaz al 80 % y al 100 %.

## 8. Permisos

Editar: `course:update` en el nodo del curso. Ver: acceso efectivo al curso (`course:view`) y estado publicado. Cuotas y claves: solo `PLATFORM_ADMIN`. Los nombres de capability no cambian; el rol Profesor ya tiene `course:update`.

## 9. Seguridad

- CSP del frontend: `frame-src` + `player.mediadelivery.net` y `www.youtube-nocookie.com`; `connect-src` + `video.bunnycdn.com`; `img-src` + host del CDN y `i.ytimg.com`.
- Claves cifradas en `platform_setting`; la API solo devuelve los últimos 4; nunca en logs. Webhook y claves nunca en el navegador.
- Identificadores de vídeo opacos (GUID) y propiedad verificada por institución y por usuario antes de firmar.
- Subida de archivos: lista blanca de tipos más verificación `HEAD` del tamaño al confirmar; el objeto se borra si no coincide.
- Respaldo: las tablas nuevas entran en el respaldo nativo (su prueba de cobertura obliga a declararlas). **Los bytes de los vídeos de Bunny no se respaldan**; solo las referencias.

## 10. Pruebas

- **Backend**: vectores de las dos firmas (TUS y reproducción) calculados de forma independiente; cliente de Bunny contra un servidor simulado (nunca llamadas reales); HMAC del webhook con cuerpo exacto; mapeo de estados; cuotas; aislamiento entre instituciones de las tablas nuevas; `CHECK` por tipo de ítem; tareas de limpieza y de sondeo. Sin MinIO: almacenamiento en memoria.
- **Frontend**: Vitest con axe para bandeja de subidas, lista de secciones (incluido reordenar con teclado) y editor; E2E de Playwright con Bunny simulado a nivel de red; presupuesto de bundle verificado (`tus-js-client` y el editor se cargan bajo demanda).
- **Antes de publicar**: prueba manual con la biblioteca real y un script de humo (`infra/smoke-media.sh`).

## 11. Entrega por fases (cada una desplegable)

1. **Contenido base**: `V11` (secciones, ítems, `media_video` para YouTube), archivos a R2 con propósito `COURSE_MATERIAL`, enlaces, YouTube, estados y programación, cuota de archivos, pestaña Contenido y visor del estudiante.
2. **Bunny completo**: ajustes y pantalla del superadministrador, cliente, subida TUS directa, webhook y sondeo, reproducción firmada, cuota de vídeo y limpieza. La subida ya incluye una barra de progreso con reintento por ítem (la bandeja flotante completa llega en la Fase 3). **Primera tarea: spike real contra Bunny para comprobar que el navegador puede subir a `video.bunnycdn.com/tusupload` desde los dominios de las instituciones** (la documentación no menciona CORS).
3. **Experiencia avanzada**: Página rica con autoguardado, arrastrar varios archivos, bandeja de subidas completa, acciones en bloque y buscador.

## 12. Riesgos y puntos abiertos

| Riesgo | Mitigación |
|---|---|
| CORS de `video.bunnycdn.com` para TUS desde dominios dinámicos (no documentado) | Spike en la primera tarea de la Fase 2 antes de construir el resto |
| Estados distintos entre webhook y API | Se usa solo el de la API (sección 5) |
| Bunny no configura webhook ni token por API | Pasos manuales guiados en el panel; prueba de conexión y de la primera reproducción |
| Tarifas y límites de Bunny | Confirmar en la página vigente antes de fijar cuotas por defecto |
| Hoy `AssetService` solo admite imágenes y PDF | Propósito `COURSE_MATERIAL` con lista y límites propios (sección 4) |
| Subida de archivos muy grandes por un único PUT | Tope configurable por defecto (por ejemplo 200 MB); multiparte queda como mejora futura |
