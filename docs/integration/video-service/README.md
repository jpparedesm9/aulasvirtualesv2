# Contrato del servicio de vídeo de Kiwikoders (copia)

Copia verbatim de `docs/integration/` del repositorio `VideoProcessor`, `main` en `eb72845` (2026-10-27), para que la integración `VIDEO_SERVICE` (spec `docs/superpowers/specs/2026-10-27-proveedor-video-service-diseno.md`) no dependa de otro repositorio.

- `videos.md` — contrato completo de la API de proyecto (`/v1`), la entrega, el reproductor, los webhooks (§5) y el análisis (§14); la subida directa está en §17.
- `VerifyWebhook.java` / `VerifyWebhookTest.java` — verificación de la firma de los webhooks (java.base), solo como referencia. El backend usa `Webhooks.verify` y `PlaybackSigner` del SDK `com.kiwikoders.video:video-sdk` (ADR-0091); `VideoServiceSignatures` ya no existe.
- `verify-webhook.ts` — la misma verificación en TypeScript (referencia).
- `webhook-vector.json` (55 vectores) y `playback-vector.json` — vectores de prueba para la firma de webhooks y el token de reproducción (`"v1\n" + videoId + "\n" + exp`).
- `*.example.json` — cuerpos reales de los webhooks `video.upload_*` y `video.analysis_ready` y de la vista `awaiting_upload`.

Si el servicio cambia el contrato, actualizar esta carpeta desde su repositorio y anotar el commit aquí.
