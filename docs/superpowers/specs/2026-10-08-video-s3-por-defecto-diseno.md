# Vídeo en S3 por defecto, Bunny Stream solo con permiso — diseño

Fecha: 2026-10-08 · Estado: aprobado en conversación · ADR: [[0028-video-s3-por-defecto-bunny-con-permiso]] (enmienda [[0025-archivos-solo-en-s3-videos-bunny]] y [[0027-video-bunny-subida-directa-reproduccion-firmada]]; modelo de [[0026-modelo-material-curso]]) · Migración `V13__video_s3.sql` · Plan: `docs/superpowers/plans/2026-10-08-material-video-s3-por-defecto.md`

Specs previos: `2026-10-07-material-de-curso-y-bunny-diseno.md` (material y Bunny, fases 1 y 2). Base de código: `main` en `2c401a6` (fase 2 de Bunny desplegada; última migración aplicada en producción: V12).

## 1. Problema y objetivo

Bunny Stream cuesta por almacenamiento y por entrega, y hoy **todo** vídeo subido por un docente va a Bunny (o falla con `MEDIA_NOT_CONFIGURED` si
Bunny no está configurado). Para la mayoría de las instituciones basta un vídeo servido tal cual desde el almacenamiento que ya pagan (R2).

**Objetivo:** que por defecto todo vídeo que suba un docente vaya **directo del navegador a S3/R2** (URL prefirmada, como los archivos) y se
reproduzca con un `<video controls>` nativo con streaming progresivo (peticiones `Range`), y que **Bunny se use solo con permiso explícito del
superadministrador**, institución por institución.

**No objetivos** (van al backlog): transcodificación, HLS y calidades adaptativas; subtítulos; subida multiparte reanudable a S3; migración de
vídeos entre proveedores; miniaturas/pósteres.

## 2. Comportamiento

### 2.1 Destino de un vídeo nuevo (lo decide el backend)

| `tenant_quota.bunny_enabled` | Bunny configurado (biblioteca + clave API) | Destino |
|---|---|---|
| `false` (por defecto) | da igual | **S3** |
| `true` | no | **S3** (la ficha del portal avisa) |
| `true` | sí | **BUNNY** (flujo actual de la fase 2) |

- El docente no elige nada; la interfaz de subida es la misma (diálogo «Archivo» → fila de subida bajo el ítem).
- Apagar el permiso no toca los vídeos existentes: los de Bunny se siguen reproduciendo (firma de 15 min), sondeando y limpiando; los nuevos van
  a S3. Encenderlo no migra los de S3.
- YouTube, enlaces y archivos normales no cambian.

### 2.2 Subida a S3

1. `POST /api/tenant/courses/{courseId}/material/video-uploads` (mismo endpoint) con `{sectionId, title?, filename, sizeBytes, contentType}`.
   La respuesta es una **unión discriminada por `provider`**:
   - `provider: "BUNNY"` — contrato actual (`itemId, videoId, libraryId, endpoint, signature, expire, collectionId`).
   - `provider: "S3"` — `itemId, assetId, uploadUrl, headers, expiresAt` (como los tickets de archivos; PUT prefirmado de 10 min).
   Siempre `Cache-Control: no-store` y el límite de 30/min por IP ya existente.
2. En el camino S3 solo se aceptan `video/mp4` (H.264/AAC) y `video/webm`; cualquier otro tipo (`.mov`, `.mkv`, `.avi`…) se rechaza **antes de
   subir** con `422 VIDEO_FORMAT_UNSUPPORTED` y un mensaje que dice qué hacer (convertir a MP4 o pedir que activen Bunny). El navegador hace la
   misma comprobación antes de pedir el ticket si la cuota indica `videoProvider: "S3"`.
3. El ticket crea, en una transacción con bloqueo curso → institución y la cuota recomprobada: el asset `PENDING` (propósito nuevo
   `COURSE_VIDEO`, privado), el vídeo `media_video(provider='S3', status='CREATED', asset_id, declared_size_bytes)` y el ítem `VIDEO` en
   borrador. (El ítem existe desde el ticket para que la fila de subida tenga dónde mostrarse y la cuota quede reservada, igual que con Bunny.)
4. El navegador hace el `PUT` con progreso (`putWithProgress`) y llama a **`POST /api/tenant/items/{itemId}/video-upload/complete`**: el backend hace
   `HEAD` del objeto fuera de transacción y exige que exista, que su tamaño real sea el declarado (y ≤ tope técnico) y que su `Content-Type`
   real sea el declarado (para vídeo, un `Content-Type` ausente también se rechaza); si no, borra el objeto y responde `422 ASSET_INVALID`.
   Si encaja, en una transacción curso → institución marca el asset `READY`, el vídeo `READY` al instante (sin webhook, sondeo ni codificación)
   con `size_bytes` real, recomprueba la cuota (si ya no cabe, borra ítem, vídeo y objeto y responde `409 QUOTA_EXCEEDED`, como `createFile`) y
   devuelve el ítem. «Publicar cuando esté listo» funciona igual (se emite `VideoStatusChanged(READY)`).
5. Lo abandonado (pestaña cerrada, PUT cancelado, completar nunca llamado): el vídeo `S3` sigue `CREATED`; pasadas **24 h** la limpieza horaria
   existente borra el ítem, el vídeo, el asset `PENDING` y el objeto (tras el commit). La pausa/reanudación es solo de Bunny (TUS); en S3 la fila no
   ofrece «Pausar» y «Reintentar» crea un ítem nuevo y borra el viejo.
6. **Tope técnico:** 1 GiB por vídeo en S3 (`S3_MATERIAL_MAX_UPLOAD_BYTES`, por defecto `1073741824`, ya es el tope por PUT del material; el
   propósito `COURSE_VIDEO` usa el mismo). Un vídeo mayor o una conexión mala es el caso de Bunny (TUS reanudable).

### 2.3 Reproducción

`GET /api/tenant/items/{itemId}/playback` (misma regla de visibilidad que hoy: estudiantes solo ítems vivos de secciones vivas de cursos
visibles, quien edita ve borradores; 404/403 como ahora; `no-store`) devuelve ahora `{type, embedUrl, url, expiresAt}`:

- `type: "iframe"` — Bunny (firma de 15 min) y YouTube (sin caducidad): `embedUrl` como hasta ahora, `url` nulo.
- `type: "file"` — S3: `url` es un **GET prefirmado de 1 hora** con `Content-Disposition: inline` (el tipo de vídeo pasa a la lista de tipos
  seguros en línea) y el `Content-Type` guardado del objeto; R2/S3 sirven `Range` de forma nativa. `embedUrl` nulo. Si el vídeo no está `READY`,
  `409 VIDEO_NOT_READY`.

Frontend: el visor y la vista previa del docente ramifican por `type`; el reproductor nativo (`<video controls preload="metadata" playsInline>`)
pide otra URL si la actual falla (`onError`) y reanuda en el mismo segundo, como el audio/PDF del visor (guarda: como mucho una vez cada 30 s y
3 veces; si vuelve a fallar con una URL recién pedida, muestra «Tu navegador no puede reproducir este vídeo… conviértelo a MP4 (H.264 y AAC)»).
La CSP ya permite `media-src` de `STORAGE_ORIGINS` (verificado en `frontend/src/lib/security/csp.ts` y `csp.test.ts`).

### 2.4 Cuota

- **Una sola cuota de vídeo** para S3 y Bunny: uso = Σ `READY` (tamaño real) + Σ Bunny pendientes (declarado) + Σ S3 `CREATED` creados en las
  últimas 24 h (declarado). `FAILED` no cuenta.
- La cuota de archivos queda **solo para documentos**: los vídeos S3 son assets `COURSE_VIDEO`, que no cuentan en `readyBytes`/`pendingBytes` de
  `COURSE_MATERIAL` ni los toca el barrido de huérfanos de material.
- Valores de fábrica nuevos: **20 GiB por institución y 1 GiB por vídeo** (antes 50 GiB / 5 GiB). Prioridad sin cambios: institución >
  plataforma > fábrica.
- El máximo por vídeo efectivo que ve el docente es `min(máximo configurado, 1 GiB)` si el destino es S3; con Bunny es el configurado (el
  superadmin lo sube por institución en «Cuotas de material»). El corte anti-coste de Bunny («3 × lo declarado + 100 MiB o 3 × el máximo por
  vídeo») sigue aplicándose solo a Bunny, con el máximo sin acotar.
- Comprobación al pedir el ticket y otra vez al completar, siempre con `lockCourse` → `lockInstitution`.

### 2.5 Borrado, limpieza y respaldos

- Borrar un ítem de vídeo S3 borra la fila `media_video` y después el asset (fila ya, objeto de R2 tras el commit).
- La limpieza de huérfanos (`COURSE_MATERIAL` `READY` sin ítem a las 24 h) no toca los assets `COURSE_VIDEO`; el barrido de `PENDING` a las 24 h
  excluye `COURSE_VIDEO` (lo cubre la fase de vídeos S3 abandonados, que borra primero el vídeo para no violar la FK).
- Respaldos: `asset` (orden 30) se restaura antes que `media_video` (orden 40), así que `asset_id` es coherente; si se incluyen archivos, los
  bytes de los vídeos S3 entran en el paquete (cuentan para `maxArchiveBytes`). `tenant_quota` (y con ella `bunny_enabled`) sigue fuera.

### 2.6 Portal superadmin

Tarjeta nueva «Vídeo en Bunny Stream» en la ficha de la institución (`/console/tenants/[id]`): explicación, interruptor, aviso si Bunny no está
configurado, destino efectivo de los vídeos nuevos y una nota sobre el máximo por vídeo. Endpoint propio (no mezclado con el `PUT` de cuotas, que
reemplaza los cuatro campos):

- `GET /api/platform/tenants/{tenantId}/video-provider` → `{tenantId, bunnyEnabled, bunnyConfigured, videoProvider}`.
- `PUT /api/platform/tenants/{tenantId}/video-provider` con `{bunnyEnabled}` → mismo cuerpo; auditado como `material.video_provider.update`
  (`platformAudit.actions.materialVideoProviderUpdate`). Protegido como el resto de `/api/platform/**` (`PLATFORM_ADMIN`, solo en
  `platform-app`).

## 3. Modelo (V13)

- `media_video.provider` admite `S3`; columna `asset_id uuid REFERENCES asset(id) ON DELETE NO ACTION`; `CHECK ((provider = 'S3') = (asset_id IS
  NOT NULL))`; índice único parcial `media_video_asset_uq (asset_id) WHERE asset_id IS NOT NULL`; índice de abandonados
  `media_video_s3_pending_idx (created_at) WHERE provider = 'S3' AND status = 'CREATED'`. `external_id` de un vídeo S3 = el id del asset (texto).
  `media_video_bunny_uq` (parcial `BUNNY`) y `media_video_youtube_id_ck` no cambian.
- `asset.purpose` admite `COURSE_VIDEO` (privado, tipos `video/mp4` y `video/webm`, mismo tope por PUT que el material).
- `tenant_quota.bunny_enabled boolean NOT NULL DEFAULT false` (sin tabla nueva: `tenant_quota` ya tiene RLS forzada, es configuración de
  plataforma por institución y no entra en los respaldos; `RlsInvariantTest.EXPECTED` no cambia).
- El ítem sigue siendo `kind = 'VIDEO'` con su `video_id`.

## 4. Seguridad

- Ningún byte pasa por el backend; el PUT lleva firmados `Content-Type` y `Content-Length` (y `If-None-Match: *` si está activo).
- El asset `COURSE_VIDEO` nunca se firma ni se completa por la API genérica `/api/tenant/assets/**` (que solo admite `BRANDING`) y no puede
  adjuntarse como ítem `FILE`.
- El tipo y el tamaño se comprueban dos veces (ticket y `HEAD` real); el códec no se puede comprobar en el servidor: el diálogo y el visor dicen qué
  hacer si un MP4 no se reproduce.
- La URL de reproducción dura 1 h, solo se emite con la misma regla de visibilidad que Bunny y nunca se cachea (`no-store`, `gcTime: 0`).

## 5. Pruebas exigidas

Backend: destino con/sin permiso y Bunny sin configurar; rechazo de formatos; comprobación del objeto al completar (ausente, tamaño distinto,
`Content-Type` distinto); cuota combinada y valores de fábrica nuevos; visibilidad del playback S3; borrado y limpieza (incluido que el barrido de
huérfanos no toca vídeos); respaldo con `asset_id`; V13 sobre una base con datos de V12; `RlsInvariantTest`, `ModularityTest`, `MessageBundlesTest`.
Frontend: diálogo con ambos destinos, reproductor nativo con renovación, tarjeta del portal, registro/axe. E2E: subir un vídeo pequeño generado en
el test al MinIO local y reproducirlo como estudiante; `material-video.spec.ts` (Bunny simulado) sigue verde con el permiso activado.
