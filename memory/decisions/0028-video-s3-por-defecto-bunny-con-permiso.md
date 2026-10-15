---
tipo: adr
estado: aceptada
fecha: 2026-10-08
tags: [decision, video, s3, bunny, cuotas, costes, portal-superadmin]
---

# ADR-0028: Vídeo en S3 por defecto; Bunny Stream solo con permiso del superadministrador

## Contexto
La regla [[0025-archivos-solo-en-s3-videos-bunny]] mandaba **todos** los vídeos a bunny.net, y la fase 2 ([[0027-video-bunny-subida-directa-reproduccion-firmada]])
lo implementó: subida TUS directa, codificación, reproducción firmada de 15 min y una cuota de vídeo propia. Bunny cobra por almacenamiento y por
entrega, y sin Bunny configurado un docente no puede subir ningún vídeo (`MEDIA_NOT_CONFIGURED`). La mayoría de las instituciones solo necesita
reproducir clases grabadas en MP4, y el almacenamiento S3 (R2) ya está pagado y configurado. El modelo de material ([[0026-modelo-material-curso]])
ya separa el ítem `VIDEO` del registro `media_video`, que admite varios proveedores.

## Decisión
- **Por defecto, todo vídeo nuevo va directo del navegador a S3/R2** con una URL prefirmada (como los archivos; ningún byte pasa por el backend)
  y se reproduce con un `<video controls>` nativo con streaming progresivo (`Range`), sin transcodificación, sin HLS y sin calidades adaptativas.
  Solo se aceptan `video/mp4` (H.264/AAC) y `video/webm`; otros formatos se rechazan antes de subir con un mensaje que dice qué hacer. Tope técnico
  de 1 GiB por vídeo (el mismo tope por PUT que el material).
- **Bunny solo con permiso explícito:** interruptor por institución `tenant_quota.bunny_enabled` (falso por defecto) que solo cambia el
  superadministrador desde la ficha de la institución, con endpoint propio y auditado. El backend decide el destino: BUNNY solo si el permiso está
  activo **y** Bunny está configurado (biblioteca + clave API); en cualquier otro caso, S3. El docente no elige nada.
- **Modelo (V13):** `media_video.provider` admite `S3` con `asset_id` (FK a `asset`, `ON DELETE NO ACTION`, único, obligatorio si y solo si el
  proveedor es S3); propósito de asset nuevo `COURSE_VIDEO`; `tenant_quota.bunny_enabled`.
- **Flujo S3:** el ticket crea asset `PENDING`, vídeo `CREATED` e ítem en borrador (cuota reservada bajo bloqueo curso → institución); el navegador
  sube con `PUT` y llama a «completar», que comprueba el objeto real (`HEAD`: existencia, tamaño y `Content-Type`), lo marca `READY` al instante y
  recomprueba la cuota. Lo no completado se limpia a las 24 h. La reproducción usa un GET prefirmado de **1 hora**, `inline`, con la misma regla
  de visibilidad que Bunny.
- **Una sola cuota de vídeo** (S3 + Bunny) y valores de fábrica nuevos: **20 GiB por institución y 1 GiB por vídeo** (antes 50 GiB / 5 GiB). La
  cuota de archivos queda solo para documentos. El corte anti-coste de Bunny («3 × lo declarado») sigue solo en Bunny.
- Esta decisión **enmienda** el punto 2 de [[0025-archivos-solo-en-s3-videos-bunny]] (los vídeos ya no van siempre a Bunny) y el alcance de
  [[0027-video-bunny-subida-directa-reproduccion-firmada]] (Bunny pasa a ser opcional por institución; su diseño interno no cambia).

## Consecuencias
- Coste de vídeo controlado: Bunny solo se paga donde el superadministrador lo activa. Los vídeos S3 se ven sin espera de codificación.
- Sin calidades adaptativas: un vídeo pesado o una conexión lenta del estudiante dan peor experiencia que Bunny; un MP4 con un códec que el
  navegador no soporta (HEVC, ProRes…) se acepta y no se reproduce (el visor y el diálogo explican cómo convertirlo).
- La subida a S3 no es reanudable (un solo PUT): hasta 1 GiB es razonable; más grande o con mala conexión, Bunny.
- Apagar el permiso no rompe nada: los vídeos de Bunny existentes siguen funcionando; encenderlo no migra los de S3.
- Las instituciones sin cuota propia bajan a 20 GiB / 1 GiB de vídeo; las que usen Bunny con vídeos mayores necesitan un máximo por vídeo propio.
- Los respaldos con archivos incluyen ahora los bytes de los vídeos S3 (son assets).
- Despliegue y comprobaciones: `docs/deploy.md` §10. Plan: `docs/superpowers/plans/2026-10-08-material-video-s3-por-defecto.md`; spec:
  `docs/superpowers/specs/2026-10-08-video-s3-por-defecto-diseno.md`.

**Actualización 2026-10-15:** la entrega pasa por el borde de Cloudflare cuando está configurado ([[0065-video-s3-entrega-por-el-borde]]) y el navegador prepara el MP4 antes de subirlo ([[0066-video-s3-preparacion-en-el-navegador]]): un MP4 HEVC ya no se acepta y el `moov` se reordena.

## Alternativas descartadas
- **Transcodificar con ffmpeg** (en el backend o en un trabajador): resolvería códecs y calidades, pero rompe la regla de que los bytes no pasan
  por la plataforma, exige CPU y disco temporal en el CT 103 y una cola de trabajos; es justo lo que Bunny ya vende.
- **Selector por subida** (el docente elige S3 o Bunny en el diálogo): traslada una decisión de coste al docente, que no la paga ni la conoce, y
  complica la interfaz; el permiso por institución deja el coste en manos de quien lo asume.
- **Cuota separada por proveedor** (una para S3 y otra para Bunny): dos números que el docente no distingue y que el superadministrador tendría
  que repartir; una sola cuota de vídeo es más simple y el coste de Bunny ya lo acota el permiso.

## Implementación (2026-10-09)
Ejecutada según el plan en la rama `claude/sharp-clarke-e8vh63` (15 commits + cierre). Sin cambios de diseño; ajustes menores: el DTO de `video-uploads` acepta `VIDEO/MP4` en mayúsculas (se normaliza), y las constantes de reintento de `NativeVideo` no se exportan. Cifras y lecciones en [[aprendizajes]] y [[estado-actual]]; pendiente de fusión y despliegue (`docs/deploy.md` §10).

Relacionado: [[0025-archivos-solo-en-s3-videos-bunny]] · [[0026-modelo-material-curso]] · [[0027-video-bunny-subida-directa-reproduccion-firmada]] · [[0017-almacenamiento-s3]] · [[0022-portal-superadmin-separado]] · [[decisions/README|ADR]]
