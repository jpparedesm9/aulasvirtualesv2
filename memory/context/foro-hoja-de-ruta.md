---
tipo: estado
proyecto: "Aulas Virtuales v2"
estado: en-construccion
actualizado: 2026-10-13
tags: [contexto, foro, comunidad, hoja-de-ruta, notificaciones, correo]
---

# Foro y comunidad — hoja de ruta y decisiones vinculantes

Punto de entrada para cualquier agente que retome el trabajo del foro (en local o en la nube). Estado general en [[estado-actual]]; pendientes en [[backlog]] y [[0002-despliegue-correo-y-notificaciones]].

## Origen
El usuario pidió un estudio de factibilidad y creatividad (sin implementar): recoger lo estudiado de Moodle ([[moodle-00-mapa]], [[moodle-sintesis-nueva-plataforma]]) y mejorar la idea de comunidad de skool.com. La propuesta, tras una crítica externa que se incorporó, se descompuso en 4 subproyectos y se construyó primero la infraestructura que el foro necesita.

## Subproyectos (orden acordado)
| # | Subproyecto | Estado |
|---|---|---|
| 0 | Correo con proveedor intercambiable (Brevo; SES u otro a futuro) — [[0035-correo-proveedor-intercambiable]], [[0036-envio-asincrono-acotado-sin-cola-duradera]] | **hecho**, en `main` |
| 1 | Notificaciones (campana + correo inmediato + silenciar) — [[0037-aviso-persistido-correo-derivado]], [[0038-sondeo-en-lugar-de-tiempo-real]] | **hecho**, en `main` (`85f831c`) |
| 2 | Comunidad del curso (publicaciones, comentarios, reacciones) — [[0039-foro-motor-con-espacios]], [[0040-lectura-por-marca-de-agua]], [[0041-moderacion-posterior]] | **hecho**, en `main` (`d8ce499`); pendiente de despliegue ([[0003-despliegue-comunidad]]) |
| 3 | Foro académico (actividad del curso: políticas, plazos, respuesta aceptada, informe y CSV, avisos) — [[0042-motor-del-foro-por-espacio-y-actividad]], [[0043-responde-primero-filtro-de-lectura]], [[0044-informe-de-participacion-y-csv]] | **hecho**, en `main` (merge `19c382d`); pendiente de despliegue ([[0004-despliegue-foro-academico]]) |
| 4a | Gamificación: insignias privadas del foro — [[0046-insignias-por-eventos-del-foro]] | **hecho**, en `main` (merge `c443589`; sin desplegar; guion [[0005-despliegue-gamificacion]]) |
| 4b | Búsqueda semántica sobre `AiGateway.embed` (columna `real[]`, sin pgvector) — [[0048-busqueda-semantica-del-foro-sin-pgvector]] | **hecho en la rama** `feature/busqueda-semantica` (pendiente de fusión y despliegue; guion [[0007-despliegue-busqueda-semantica]]) |
| 4c | Comentarios anclados a un minuto del vídeo — [[0047-comentarios-de-video-sobre-el-motor-del-foro]] | **hecho**, en `main` (merge `4ae063e`; sin desplegar; guion [[0006-despliegue-comentarios-video]]) |

## Qué queda para los subproyectos 3 y 4 (tras la comunidad del curso)
- **3 · Foro académico:** hecho y fusionado en `main` (ver la tabla). Quedó fuera a propósito y sigue abierto: calificación y finalización (la participación por estudiante está lista para engancharlas), grupos, aviso al publicar una actividad, actividades en el respaldo, menciones con `@`, seguir temas, digest, bandeja del docente, editar con historial. Menores y decisiones en [[backlog]] → «Foro académico: pendientes y menores diferidos».
- **4 · IA y diferenciación:** **4a gamificación hecha y fusionada en `main`** (`c443589`) (tres insignias privadas, concedidas por eventos del foro; ver la tabla). **4c comentarios anclados a un minuto del vídeo está hecho y fusionado en `main` (`4ae063e`)** (solo vídeo S3; pendientes en [[backlog]] → «Comentarios en vídeo: pendientes y menores diferidos»). **4b búsqueda semántica está hecha en la rama `feature/busqueda-semantica`** (sin pgvector; pendiente de fusión y despliegue; ver [[0048-busqueda-semantica-del-foro-sin-pgvector]]), con lo que **el subproyecto 4 queda completo** salvo fusión y despliegue de 4b. Pendientes de 4a en [[backlog]] → «Gamificación: pendientes y menores diferidos».
- Antes de ellos: despliegue de las ramas ya fusionadas de comunidad y foro académico ([[0003-despliegue-comunidad]], [[0004-despliegue-foro-academico]]); margen de bundle de **2 KB** en la ruta más pesada (`/tenant/admin/site`, 298 KB).

## Decisiones del usuario (no reabrir sin pedirlo)
- **Correo:** Brevo vía API, con interfaz de proveedor para cambiar a SES. Si un correo falla **simplemente no se envía** (sin cola duradera ni reintentos).
- **Archivos del foro:** todo a **S3**; nada pasa por el backend y **ningún vídeo va a Bunny** ([[0025-archivos-solo-en-s3-videos-bunny]]).
- **Fin del curso:** la comunidad queda en **solo lectura**; un administrador puede **reactivarla**.
- **Mercado inicial:** educación formal (colegios/universidades); academias y cursos profesionales después.
- **Notificaciones v1:** campana + correo inmediato + silenciar. El resumen diario/semanal (digest) queda para después; el modelo de datos ya lo prevé (`email_requested_at`, modos `ALL|IN_APP|NONE`).
- **Publicación:** `Notifications.publish` es síncrona dentro de la transacción del productor (enfoque 1).

## Cómo se engancha el foro a lo ya construido
- Cada módulo productor registra sus tipos con el SPI `NotificationTypes` (código, modo por defecto, obligatorio o no) y publica con `NotificationRequest(type, recipients, actorId, courseId, params, link)`. Textos en `messages*.properties` bajo `notification.<tipo>.*`.
- Tope de 1500 correos inmediatos por publicación; el aviso en la campana no tiene tope.
- Antes del foro conviene resolver los pendientes de [[backlog]] → «Notificaciones: pendientes antes del foro» (índice por tenant, textos de aviso y preferencias de cursos ya no matriculados, respaldo).

## Proceso exigido por el usuario
Siempre con las skills de superpowers: brainstorming → spec (`docs/superpowers/specs/`) → plan (`docs/superpowers/plans/`) → subagent-driven-development (libro mayor en `.superpowers/sdd/<plan>/progress.md`) → revisión final → finishing-a-development-branch. Código de calidad, TDD y las reglas ya implantadas de la plataforma (módulos Modulith, RLS, i18n es/en, presupuesto de bundle de 300 KB por ruta: margen hoy ~2 KB).

Volver a [[00-index]].
