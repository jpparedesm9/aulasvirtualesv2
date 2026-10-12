---
tipo: estado
proyecto: "Aulas Virtuales v2"
estado: en-construccion
actualizado: 2026-10-12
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
| 2 | Comunidad del curso (publicaciones, comentarios, reacciones) — [[0039-foro-motor-con-espacios]], [[0040-lectura-por-marca-de-agua]], [[0041-moderacion-posterior]] | **hecho** en la rama `feature/foro-comunidad` (spec, plan, V18, backend y frontend); pendiente de revisión final, fusión y despliegue ([[0003-despliegue-comunidad]]) |
| 3 | Foro académico (actividad del curso: políticas, plazos, respuesta aceptada, informe y CSV, avisos) — [[0042-motor-del-foro-por-espacio-y-actividad]], [[0043-responde-primero-filtro-de-lectura]], [[0044-informe-de-participacion-y-csv]] | **hecho** en la rama `feature/foro-academico` (spec, plan, V19, backend y frontend); pendiente de revisión final, fusión y despliegue ([[0004-despliegue-foro-academico]]) |
| 4 | IA y diferenciación (apoyada en [[0032-gateway-ia-un-solo-punto-de-entrada]]) | **siguiente**: falta brainstorming → spec → plan |

## Qué queda para los subproyectos 3 y 4 (tras la comunidad del curso)
- **3 · Foro académico:** hecho en rama (ver la tabla). Quedó fuera a propósito y sigue abierto: calificación y finalización (la participación por estudiante está lista para engancharlas), grupos, aviso al publicar una actividad, actividades en el respaldo, menciones con `@`, seguir temas, digest, bandeja del docente, editar con historial. Menores y decisiones en [[backlog]] → «Foro académico: pendientes y menores diferidos».
- **4 · IA y diferenciación:** búsqueda semántica sobre `AiGateway.embed` (pgvector; hoy la búsqueda es `tsvector` en español), gamificación y comentarios anclados a un minuto del vídeo.
- Antes de ellos: revisión final, fusión y despliegue de las ramas de comunidad y foro académico ([[0003-despliegue-comunidad]], [[0004-despliegue-foro-academico]]); margen de bundle de **2 KB** en la ruta más pesada (`/tenant/admin/site`, 298 KB).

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
