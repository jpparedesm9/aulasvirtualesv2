---
tipo: adr
estado: aceptada
fecha: 2026-11-03
tags: [decision, calendario, reuniones, realtimekit, cloudflare, grabaciones, r2, video]
---

# ADR-0095: Reuniones en la plataforma con RealtimeKit, grabadas como MP4 directo a R2

## Contexto
El calendario ([[0072-calendario-de-eventos-fase-1]] a [[0080-calendario-fase-3d-suscripcion]]) solo admite eventos ONLINE con un enlace externo. Se quiere que la plataforma aloje la reunión (estilo Google Meet) y que toda sesión quede grabada para publicarla como contenido del curso. El usuario pidió grabar «directamente a S3» y, si se podía, «en HLS para ahorrar la conversión» del servicio de vídeo ([[0084-proveedor-de-video-propio-video-service]]).

Hechos verificados el 2026-11-03 en la documentación de Cloudflare RealtimeKit: la grabación compuesta es **MP4 H.264+AAC 720p** (o WebM); no hay grabación HLS a bucket (la «interactiva» ID3 produce un `.tar`); `storage_config` admite R2/S3/Azure/DO/GCS por reunión o por app; `record_on_start` graba desde el primer participante y para a los 60 s sin nadie (varias grabaciones por evento); webhook `recording.statusUpdate` firmado RSA-SHA256 (`rtk-signature`); la transcripción propia no tiene español. Y en nuestro código: VideoProcessor **rechaza entrada HLS** y siempre transcodifica; el proveedor `S3` de `media_video` reproduce MP4 nativo al instante por el Worker `media.aulasvirtuales.cloud` ([[0065-video-s3-entrega-por-el-borde]]).

Spec: `docs/superpowers/specs/2026-11-03-reuniones-realtimekit-diseno.md` (aprobada). Plan: `docs/superpowers/plans/2026-11-03-reuniones-realtimekit.md` (16 tareas, pendiente de ejecutar).

## Decisión
1. **Sin conversión:** la grabación MP4 de RealtimeKit se registra como `asset COURSE_VIDEO` y, al publicarla, como `media_video` proveedor `S3`. El ahorro no viene de HLS sino de **no transcodificar** salvo que el docente pida subtítulos y búsqueda (seguimiento: enviar al servicio de vídeo con `source: {profile, key}` sin re-subir).
2. **Bandeja R2 separada** (`aulasvirtuales-rtk-inbox`) con credencial limitada a ese bucket para RealtimeKit; el backend hace `CopyObject` a la clave canónica `t/<tenant>/prv/<año>/<assetId>` del bucket principal (o streaming si R2 no copia entre buckets) y borra la bandeja. Respaldo: descarga de la URL de RealtimeKit (7 días) solo si la bandeja falló.
3. **Dueño de la grabación:** el evento hasta publicarla; el vídeo del curso después (`asset_id ON DELETE CASCADE` en `event_recording`; se publica una sola vez; borrar desde el evento solo si no está publicada).
4. **Reunión perezosa** (se crea en la primera entrada, un `meeting_id` por ocurrencia), **ventana** 15 min antes → fin + 2 h, token por entrada que caduca al cerrar la ventana; cambiar hora o duración descarta la reunión creada.
5. **Quién entra = quién ve el evento**; anfitrión = quien lo edita. Sin invitados externos ni sala de espera.
6. **Interruptor por institución** `tenant_quota.meetings_enabled` (apagado por defecto) como puerta del cobro futuro.
7. **Todo en el módulo `calendar`**; `storage` gana importaciones de objeto; `material` gana `publishRecording` y el interruptor (Modulith). `media` y el Worker de media no cambian.
8. `Permissions-Policy` se relaja (cámara, micrófono, pantalla) **solo** en `/meet/*`.

## Consecuencias
- Coste por uso de RealtimeKit (0,002 $/min participante y 0,010 $/min grabación tras la cuota gratis); por eso el interruptor por institución.
- Riesgo documentado: la guía dice `storage_config.type: "cloudflare"` para R2 y la referencia OpenAPI no lo lista. La tarea 0 del plan lo verifica en staging; este ADR se completa con el resultado (tipo que funcionó, copia entre buckets sí/no, nombres de presets).
- Una grabación que empezó en una reunión descartada (editar la hora con gente dentro) y de la que no llegó ningún webhook se pierde del evento (queda 7 días en RealtimeKit). Aceptado.
- Las grabaciones no publicadas no cuentan en la cuota de vídeo; no hay retención automática (en [[backlog]]).
- El kit de UI se muestra en su idioma por defecto si no admite español. Estado en [[estado-actual]].
