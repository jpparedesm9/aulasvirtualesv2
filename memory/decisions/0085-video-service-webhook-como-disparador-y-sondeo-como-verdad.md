---
tipo: adr
estado: aceptada
fecha: 2026-10-27
tags: [decision, video, media, video-service, webhooks, sondeo]
---

# ADR-0085: El webhook de VIDEO_SERVICE solo dispara; la verdad es `GET /v1/videos/:id`

## Contexto
Los webhooks del servicio de vídeo llegan desordenados o repetidos (p. ej. `video.ready` antes de `video.upload_completed`). Aplicar el `status` del cuerpo permitiría retroceder `READY` a `PROCESSING`. Parte de [[0084-proveedor-de-video-propio-video-service]].

## Decisión
- `POST /api/webhooks/video-service` valida HMAC sobre **bytes crudos** (`ts.body`, ±300 s, `MessageDigest.isEqual`, cuerpo ≤ 64 KB), responde `401` vacío si falla y `200` siempre después.
- El webhook **nunca aplica el `status` del cuerpo**: solo encola una relectura de `GET /v1/videos/:id`; el mismo camino lo recorre el sondeo cada 2 min.
- `READY` es terminal en `media_video`; `VideoStatusChanged` se publica solo cuando cambia `status`.

## Consecuencias
- Un webhook perdido se recupera con el sondeo; uno falsificado con firma válida y caducidad no puede alterar estados.
- Las llamadas HTTP al servicio van fuera de toda transacción. Ver [[0008-despliegue-proveedor-video-service]].
