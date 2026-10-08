---
tipo: adr
estado: aceptada
fecha: 2026-10-08
tags: [decision, video, bunny, seguridad, cuotas, webhook]
---

# ADR-0027: Vídeo en Bunny Stream — subida TUS directa del navegador, estado por API y reproducción firmada

## Contexto
La regla [[0025-archivos-solo-en-s3-videos-bunny]] manda los vídeos a bunny.net y prohíbe que los bytes pasen por la plataforma. El modelo de
material ([[0026-modelo-material-curso]]) ya reservaba `media_video` con estados, tamaño declarado y `publish_when_ready`. Bunny documenta TUS,
la firma de subida, el token del reproductor y un webhook firmado, pero no permite configurar el webhook ni la autenticación por token por API, y
los códigos de estado del webhook no coinciden con los de la API. El spike de la Task 1 (2026-10-08) confirmó que el CORS de `tusupload` está
abierto y que la subida directa funciona (ver [[aprendizajes]]).

## Decisión
- **Subida**: el backend comprueba permiso, que Bunny esté configurado y la cuota; crea el vídeo en Bunny (colección por institución) sin
  transacción; vuelve a comprobar la cuota **bajo un bloqueo asesor por institución** (curso primero, después institución) y registra
  `media_video(CREATED)` + el ítem en borrador; devuelve la firma TUS `SHA256_HEX(libraryId + apiKey + expire + videoId)` de 24 h. Si el registro
  falla, el vídeo remoto va a la cola de borrados. El navegador sube con `tus-js-client` (carga diferida) y puede pedir una firma nueva
  (`…/video-upload/renew`) para reanudar. Crear subidas tiene límite de 30/min por IP.
- **Estado**: el webhook (`POST /api/webhooks/bunny-stream`, público, HMAC-SHA256 del cuerpo exacto con la clave de solo lectura, comparación
  en tiempo constante, cuerpo acotado a 16 KB, 300/min por IP) es solo un aviso: se ignora su `Status` y se relee el vídeo por API (0 → CREATED;
  1, 2, 3, 7, 8 → PROCESSING; 4 → READY; 5, 6 → FAILED), con la fila bloqueada y emitiendo `VideoStatusChanged` solo si cambia. READY es terminal.
  Un sondeo cada 2 min cubre los avisos perdidos. La institución del vídeo se obtiene con `media_video_tenant(text)` `SECURITY DEFINER` **más**
  la política `definer_lookup` (con `FORCE ROW LEVEL SECURITY` y dueño no superusuario, un `SECURITY DEFINER` solo no ve filas); probado con un
  dueño `NOSUPERUSER`.
- **Reproducción**: `GET /api/tenant/items/{id}/playback` firma `https://player.mediadelivery.net/embed/{library}/{video}?token=…&expires=…`
  (`SHA256_HEX(tokenKey + videoId + expires)`, 15 min) solo con acceso efectivo e ítem visible (o `course:update`). El token de Bunny solo se
  valida al cargar el iframe: el cliente fija la URL al montar y no desmonta un reproductor en marcha por caducidad.
- **Cuota de vídeo**: real de los READY + declarado de los pendientes; FAILED no cuenta. Límites de fábrica 50 GiB por institución / 5 GiB por vídeo,
  ajustables por plataforma y por institución.
- **Limpieza**: subidas sin terminar a las 48 h desde su creación (ítem incluido), assets PENDING y material READY huérfano a las 24 h; borrados
  en Bunny por una cola global con reintentos de espera exponencial acotada, que nunca bloquea al docente.
- **Plataforma**: claves `media.bunny.*` (`library_id`, `api_key`, `token_key`, `readonly_key`, `cdn_host`) cifradas, auditadas y en caliente;
  pantalla `/console/settings/bunny` con «Probar conexión», URL del webhook y los dos pasos manuales; `MEDIA_CDN_ORIGINS` para las miniaturas en
  la CSP del Worker.

## Consecuencias
Ningún byte de vídeo toca el backend y la clave API nunca sale del servidor. Costes: dos pasos manuales en Bunny, una variable más en el Worker,
una tabla global (cola) y una política RLS extra que solo cumple el dueño de `media_video`. Límites conocidos (en [[backlog]]): `media_video` no guarda
la biblioteca, así que no se puede cambiar de biblioteca con vídeos; los vídeos de una institución borrada y los posteriores a un respaldo restaurado
quedan en Bunny. Despliegue y comprobaciones: `docs/deploy.md` §9.

Relacionado: [[0025-archivos-solo-en-s3-videos-bunny]] · [[0026-modelo-material-curso]] · [[0013-multitenancy-rls]] · [[0018-frontend-bff-cloudflare]] · [[0022-portal-superadmin-separado]] · [[decisions/README|ADR]]
