# Diseño: aula cómoda para ver vídeo (mini reproductor flotante y miniaturas reales)

Fecha: 2026-10-29. Origen: queja del usuario al ver vídeos en el aula (`classroom-view.tsx`): al bajar a leer «Sobre este vídeo» se pierde el vídeo, y el índice de la derecha muestra un icono vacío en lugar de una miniatura. Elegidas las propuestas A (mini reproductor flotante) y C (miniaturas con avance) del boceto; la B (lectura lateral) queda fuera de este plan.

## Intención

Poder leer el resumen, los capítulos o la transcripción sin dejar de ver el vídeo, y reconocer cada lección por una imagen de su vídeo en el índice.

## Alcance

- **A. Mini reproductor flotante.** Cuando el reproductor sale de pantalla por arriba y el vídeo ya ha empezado, se acopla en una esquina y sigue reproduciendo. «Volver al vídeo» lo devuelve a su sitio; «Cerrar» lo pausa y lo oculta hasta que vuelva a entrar en pantalla. Aplica al servicio de vídeo (iframe) y a S3 (`<video>` nativo); Bunny y YouTube no tienen control ni señal de reproducción y quedan fuera.
- **C. Miniaturas en el índice.** Para los vídeos del servicio, cada fila muestra el póster del vídeo (`poster.jpg` de la entrega), más una barra fina de avance y la marca «viendo» en la lección actual. Si el póster no carga, se mantiene el icono de hoy.

## Decisiones

1. **El póster no viaja en el material del curso.** El token que firma AV (`PlaybackSigner`) autoriza *todos* los recursos del vídeo, incluido el original, no solo el póster. Meterlo en el payload que ven todos los del curso daría capacidad de reproducción a quien solo ve el índice. Por eso va en un endpoint aparte, `GET /courses/{courseId}/material/video-posters`, con la misma autorización que el material (404 curso oculto; solo ítems que el llamador puede ver), `Cache-Control: no-store`.
2. **URL estable por hora.** El backend firma con caducidad redondeada: `exp = inicio de la próxima hora + poster-validity` (`app.media.videoservice.poster-validity`, por defecto `PT3H`, rango admitido [`PT1H`, `PT23H`]; además la caducidad se acota siempre a 24 h menos un minuto desde el instante de la firma, porque el servicio rechaza más de 24 h). Dentro de una hora la URL es idéntica y el navegador reutiliza la imagen (`immutable` en la entrega); cada URL vale entre 3 y 4 h. Sin llamada al servicio de vídeo: es una firma local.
3. **Solo `VIDEO_SERVICE` en `READY`.** Otros proveedores siguen usando `thumbnailUrl`; los vídeos sin póster o mientras procesan, el icono.
4. **CSP.** El póster se carga desde el origen de entrega: se añade `VIDEO_SERVICE_ORIGINS` a `img-src` (hoy solo `connect-src` y `frame-src`). No hay variable nueva: ya está rellena en los dos Workers.
5. **El reproductor no se desmonta.** El acople es solo cambio de CSS (`position: fixed`) sobre el mismo elemento; mover el iframe en el DOM lo recargaría y perdería la reproducción.
6. **Cuándo se acopla.** Solo si el vídeo ha empezado (se recibió algún `timeupdate`) y el marcador del reproductor está fuera de pantalla *por arriba*. Respeta `prefers-reduced-motion`. En pantallas pequeñas se coloca por encima de la barra inferior del índice.
7. **Presupuesto de bundle.** `/tenant/courses/[id]` está en 318/318 KB. El código nuevo debe ser mínimo; si desborda, se aplaza a carga diferida lo que se pueda antes de tocar el límite, y cualquier subida se registra con `Ruling:`.

## No-objetivos

Lectura lateral (B), miniaturas para Bunny/YouTube/S3, generar o guardar miniaturas propias, resaltar el capítulo activo, tokens de alcance limitado al póster (requiere el servicio de vídeo; se anota para su brief).

## Hecho cuando

Con la clase en marcha, al bajar a «Sobre este vídeo» el vídeo se acopla sin cortarse y vuelve con un clic; el índice muestra el póster de cada vídeo del servicio con barra de avance; `./mvnw test` en `backend/` y `pnpm test && pnpm typecheck && pnpm lint && pnpm build` en `frontend/` en verde; ADR y `estado-actual` actualizados. Sin push ni despliegue sin pedirlo.
