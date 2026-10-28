# Diseño: SDK de vídeo 0.2.0, subtítulos visibles y transcripción bajo demanda

Fecha: 2026-10-28. Autoridad: briefs de VideoProcessor
`docs/integration/briefs/2026-10-28-aulasvirtuales-miniaturas-subtitulos-sdk-0.2.0.md` (A, B, C) y
`2026-10-27-aulasvirtuales-transcripcion-bajo-demanda.md` (spec detallada de C: contratos, errores, UI, i18n).
Este documento solo fija lo que los briefs dejan abierto. Rama: `feat/video-subtitulos-sdk-0.2.0`.

## Intención

El servicio de vídeo ya sirve miniaturas de la barra y subtítulos es/en dentro del iframe que AV incrusta. AV no
necesita tocar nada para que los estudiantes los vean. Lo que sí hace falta: (A) subir el SDK a 0.2.0 sin romper el
build, (C) que un editor pueda pedir o repetir la transcripción para que los vídeos viejos obtengan subtítulos,
(B) mostrar al editor qué subtítulos tiene cada vídeo.

## Alcance

- **A.** `video-sdk` 0.1.1 → 0.2.0 en `backend/libs-repo` (jar y pom desde `~/.m2`), borrar 0.1.1, `pom.xml` versión y
  comentario «etiqueta sdk-java-0.2.0, commit 1b33439». Solo se adaptan los tests que construyen `Video` y
  `AnalysisSummary` a mano (`null, List.of()` y `null` al final).
- **C.** Se implementa tal cual el brief de transcripción bajo demanda (backend `requestAnalysis`, endpoint
  `POST /items/{itemId}/knowledge/request`, `VideoInfo.analysisStatus`, `TranscribeButton`, i18n, tests, e2e).
- **B.** `RemoteView`/`VideoView`/`VideoInfo` ganan `subtitleLanguages: List<String>` y `storyboard: boolean`; el detalle
  del contenido muestra «Subtítulos: Español, English».

## Decisiones propias (rulings de diseño)

1. **B persiste.** AV ya guarda el resumen remoto en `media_video` (estado, análisis). Por tanto B añade una migración
   Flyway aditiva `V38` con `subtitle_languages text` (códigos separados por coma, `''` por defecto) y
   `storyboard boolean not null default false` en `media_video`, rellenadas en `applyServiceRemote` junto al resto.
   Sin backfill: se llenan cuando AV relee el vídeo (webhooks `video.ready` y `video.analysis_ready`, sondeo).
2. **Solo códigos conocidos.** El backend guarda los códigos tal cual llegan, ordenados como llegan; el frontend los
   traduce con `Intl.DisplayNames` en la locale activa y, si el código no es válido, muestra el código en mayúsculas.
   No se inventan idiomas.
3. **Qué ve quién.** La línea de subtítulos sale solo para editores en el detalle (mismo gate que el botón de
   transcripción); los estudiantes ya tienen el menú en el iframe.
4. **Nunca URL.** `Analysis.subtitles()` (URL prefirmadas) no se lee en AV. Solo `Video.subtitles()` (idioma y tipo).
   `SubtitleTrackUrl.toString()` no se usa ni se registra.
5. **Orden.** A, luego C (4 tareas del brief), luego B, luego memoria. C antes que B porque B reutiliza `VideoInfo`.

## No-objetivos

Publicar el SDK, `<track>` en el frontend, tocar `PlaybackSigner` o el controlador de webhooks, botón de reprocesar,
backfill por script, mostrar miniaturas en UI de AV.

## Hecho cuando

`./mvnw -pl backend test` y `pnpm test && pnpm typecheck && pnpm lint && pnpm build` en verde; Docker del backend
construye con solo `libs-repo`; ADR, `estado-actual` y aprendizajes actualizados; sin push ni despliegue.
