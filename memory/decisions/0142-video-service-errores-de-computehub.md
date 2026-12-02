---
tipo: adr
estado: aceptada
fecha: 2026-12-01
tags: [decision, video, media, video-service, computehub, errores, sdk]
---

# ADR-0142: Los bloqueos de ComputeHub en el servicio de vídeo tienen nombre propio

## Contexto
VideoProcessor pasa a estar gobernado por ComputeHub (consola, claves, saldo y tope). Para AulasVirtuales nada cambia hasta que su proyecto se enlace (`:link`) en el hub de producción, que aún no existe: la clave, la URL base y el SDK siguen iguales. Una vez enlazado, el gateway puede responder tres cosas nuevas:

- `402 TENANT_SUSPENDED`: proyecto suspendido; solo corta el **trabajo nuevo** (crear subidas, pedir análisis).
- `429 BUDGET_EXCEEDED`: tope del mes del hub alcanzado; mismo alcance y mismo código que el presupuesto local del gateway.
- `403 SERVICE_DISABLED`: servicio `video` apagado en el hub; cierra **toda** la API, lecturas incluidas (la entrega sigue).

Antes de este cambio esas respuestas daban `502 MEDIA_PROVIDER_ERROR` al docente, y con el servicio apagado la ingesta del conocimiento contaba un fallo por pasada hasta dejar el análisis en `ingest_failed`.

## Decisión
1. **`HubBlocks`** (`media.internal.videoservice`) reconoce el par exacto estado + código; ningún otro `402`, `403` o `429` cuenta.
2. **Errores para el usuario:** `VIDEO_SERVICE_SUSPENDED` y `VIDEO_SERVICE_DISABLED` (`503`), `VIDEO_SERVICE_BUDGET_EXCEEDED` (`429`), con mensajes en español e inglés. Los aplica `MediaService.providerError`, por donde pasan crear y renovar la subida y pedir análisis. Pedir un análisis con `429 BUDGET_EXCEEDED` sigue dando `VIDEO_ANALYSIS_BUDGET_EXCEEDED` (su rama va antes). El diálogo de subida del frontend traduce por código (`uploadErrorText`), así que los tres códigos tienen también su texto en `frontend/messages/{es,en}.json` (claves `videoServiceSuspended`, `videoServiceDisabled`, `videoServiceBudget`); el botón de pedir análisis ya muestra el `detail` del backend.
3. **La ingesta espera:** suspendido o apagado no gastan el presupuesto de fallos de `VideoKnowledgeIngest` (como un fallo pasajero); al levantarse el bloqueo retoma sola.
4. **«Probar conexión»** nombra los bloqueos y `403 KEY_SERVICE_MISMATCH` (clave del hub sin alcance `video`) en vez de «rechazó la clave». «Sincronizar orígenes ahora» da `503 VIDEO_SERVICE_DISABLED` con el servicio apagado.
5. **Se mantiene el SDK** ([[0091-video-service-cliente-es-el-sdk-oficial]]); no se pasa a REST. ComputeHub no cambia la API de datos: el SDK sigue hablando con la misma API pública del gateway, y volver a REST rehacería las firmas de reproducción y webhook, la política anti-SSRF de descargas y la clasificación de errores. Lo incómodo del SDK es su distribución (jar en `backend/libs-repo`), pendiente en [[backlog]].

## Consecuencias
- Sin migraciones ni variables nuevas; el SDK y el `pom.xml` no cambian.
- «Probar conexión» no detecta un proyecto suspendido: su paso `auth` es una lectura y las lecturas no se cortan.
- El sondeo, los borrados y la sincronización de orígenes ya repetían en la pasada siguiente; no cambian.
- Plan: `docs/superpowers/plans/2026-12-01-video-service-errores-del-hub.md`. Relacionadas: [[0084-proveedor-de-video-propio-video-service]], [[0094-video-sdk-0-3-limites-ayudas-y-descargas-en-el-sdk]].
