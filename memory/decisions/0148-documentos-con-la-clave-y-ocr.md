---
tipo: adr
estado: aceptada
fecha: 2026-12-04
tags: [decision, documentos, ocr, video-service, media, almacenamiento, plataforma]
---

# ADR-0148: Documentos se conecta con solo la clave; conversión y prueba de OCR en el módulo media

## Contexto
El gateway de VideoProcessor (el mismo de vídeo) convierte documentos a texto, JSON e imágenes, con OCR. El usuario pidió conectarlo ya, dejar la conversión lista (el RAG vendrá después) y poder ver desde la consola lo que devuelve. Diseño aprobado el 2026-12-04: `docs/superpowers/specs/2026-12-04-documentos-conexion-y-ocr-diseno.md`.

## Decisión
1. **Misma URL de webhook y mismo proyecto** que vídeo (el gateway tiene un webhook y un secreto por proyecto). Claves de proyectos distintos se rechazan en los dos sentidos; una clave `documents` pegada en el campo de vídeo se rechaza antes de `connect`.
2. Ajustes propios `media.documents.*` (más `registered_webhook_url`, para decir en pantalla si el webhook quedó registrado). Documentos nunca escribe `media.videoservice.*`; comparte solo la URL del servicio.
3. **Envío síncrono** en la petición y **recogida por tarea** cada 15 s en `app`; el webhook solo adelanta la revisión. Nunca `ocr: auto`.
4. Tabla global `media_document_job` (V65, sin RLS, fuera de los respaldos); el módulo filtra por `tenant_id`.
5. **Arriendo de fila con `lease_token`**: toda escritura final lo exige. Mientras está arrendado, `next_check_at` queda nulo para no pisar un aviso que llegue a mitad.
6. Salidas en el almacenamiento privado, siempre bajo `/prv/`; el nombre de cada imagen se valida antes de usarlo en una clave. El documento se borra del servicio al recogerlo, al fallar y a las 2 h.
7. «Probar OCR» (`/console/settings/ocr-test`): archivo de hasta 10 MB, Markdown y JSON como texto sin interpretar (primeros 200 KB), borrado automático a los 7 días; exceso de tamaño = `413 DOCUMENT_FILE_TOO_LARGE`.
8. Los eventos `DocumentConverted` / `DocumentConversionFailed` se publican tras confirmar la fila, dentro de una transacción propia, para que también los reciban oyentes transaccionales. Un fallo durante el envío no publica evento: quien lo pidió recibe la vista `FAILED`.

## Consecuencias
- Los resultados de futuros trabajos de institución **no entran en los respaldos** y su aislamiento depende del módulo, no de RLS.
- Antes de usar en producción: activar Documentos en ComputeHub, precio, saldo y clave (la pega el usuario). La primera prueba real gasta GPU y se aprueba aparte.
- Relacionadas: [[0146-video-service-errores-de-computehub]], [[0147-video-sdk-desde-maven-central]] (el SDK sube a 0.8.0).
