---
tipo: index
proyecto: "Aulas Virtuales v2"
actualizado: 2026-10-14
tags: [memoria, indice]
---

# Aulas Virtuales v2 — Memoria del proyecto

> Entorno de educación virtual (aulas virtuales) construido desde cero.

## Mapa
- [[estado-actual]] — dónde estamos hoy
- [[objetivos]] — a dónde vamos
- [[decisions/README|Decisiones (ADR)]]
- [[backlog]] — tareas pendientes
- [[aprendizajes]] — conocimiento acumulado
- [[dashboard.base|Dashboard]] — decisiones y tareas
- Base backend: spec `docs/superpowers/specs/2026-10-06-base-plataforma-multitenant-diseno.md` · plan `docs/superpowers/plans/2026-10-06-base-plataforma-multitenant.md` · ADR [[0013-multitenancy-rls]] [[0014-resolucion-host-dominios]] [[0015-auth-jwt-stateless]] [[0016-temas-tokens]] [[0017-almacenamiento-s3]]
- Producción: [[0021-produccion-ct103-aulasvirtualescloud]] · [[infra-produccion]] (CT 103, DNS, Cloudflare)
- Frontend base: spec `docs/superpowers/specs/2026-10-06-frontend-base-diseno.md` · plan `docs/superpowers/plans/2026-10-06-frontend-base.md` · ADR [[0018-frontend-bff-cloudflare]] [[0020-contraste-texto-estado]] [[0019-tokens-tema-v2]] (presupuesto de bundle: [[0010-frontend-accesibilidad-presupuesto]]) · guía del código: `frontend/README.md` · despliegue: `docs/deploy.md`
- Portal superadmin: spec `docs/superpowers/specs/2026-10-07-portal-superadmin-diseno.md` · plan `docs/superpowers/plans/2026-10-07-portal-superadmin.md` · ADR [[0022-portal-superadmin-separado]] · despliegue: `docs/deploy.md` §6
- Cobros (planes, PayPal, membresías, retiros): spec A `docs/superpowers/specs/2026-10-14-cobros-a-planes-de-plataforma-diseno.md` · plan A `docs/superpowers/plans/2026-10-14-cobros-a-planes-de-plataforma.md` (19 tareas) · ADR [[0060-modelo-de-negocio-dos-modos-de-institucion]] [[0061-paypal-subscriptions-y-webhook]] [[0062-derecho-derivado-tope-de-usuarios-y-puerta-de-ia]] [[0063-ciclo-de-vida-paypal-un-solo-plan-vivo-y-bajas-confirmadas]] · **A implementado** en la rama `feat/cobros-a-planes` (V27; pendiente de revisión, fusión y despliegue `docs/deploy.md` §20; B y C pendientes) · pendientes: [[backlog]]
- ⚠ Catálogo, matrícula y respaldos está en `main` **pendiente de pruebas** (ver [[estado-actual]]).
- Catálogo, matrícula y respaldos: spec `docs/superpowers/specs/2026-10-07-matricula-y-respaldos-diseno.md` · ADR [[0023-matricula-metodos-roles-con-origen]] [[0024-respaldo-nativo-institucion]] [[0025-archivos-solo-en-s3-videos-bunny]] · cobertura frente a Moodle: [[matricula-moodle-vs-plataforma]] · despliegue: `docs/deploy.md` §7
- Material de curso (fase 1): spec `docs/superpowers/specs/2026-10-07-material-de-curso-y-bunny-diseno.md` · plan `docs/superpowers/plans/2026-10-07-material-fase-1-contenido-base.md` · ADR [[0026-modelo-material-curso]] · despliegue: `docs/deploy.md` §8
- Material de curso (fase 2, Bunny Stream): plan `docs/superpowers/plans/2026-10-07-material-fase-2-bunny.md` · ADR [[0027-video-bunny-subida-directa-reproduccion-firmada]] · despliegue: `docs/deploy.md` §9 · humo: `infra/smoke-media.sh`
- Vídeo en S3 por defecto, Bunny solo con permiso (V13): spec `docs/superpowers/specs/2026-10-08-video-s3-por-defecto-diseno.md` · plan `docs/superpowers/plans/2026-10-08-material-video-s3-por-defecto.md` · ADR [[0028-video-s3-por-defecto-bunny-con-permiso]] · despliegue: `docs/deploy.md` §10 · implementado en la rama `claude/sharp-clarke-e8vh63` (pendiente de fusión y despliegue)
- Rendimiento de navegación (sin `loading.tsx`, feedback con retraso y datos en paralelo con `/me`): ADR [[0029-feedback-de-navegacion-sin-loading-tsx]]
- Portada editable y modo mantenimiento (V14, V15): spec `docs/superpowers/specs/2026-10-09-portada-editable-y-mantenimiento-diseno.md` · plan `docs/superpowers/plans/2026-10-09-portada-y-mantenimiento.md` · ADR [[0030-portada-por-bloques-json-validado]] [[0031-modo-mantenimiento-por-institucion]] · despliegue: `docs/deploy.md` §11 · implementado en la rama `claude/sharp-clarke-e8vh63` (pendiente de fusión y despliegue) · **pendiente de cierre en local:** [[0001-cierre-portada-y-mantenimiento]]
- Módulo de IA (V16): spec `docs/superpowers/specs/2026-10-10-modulo-ia-proveedores-y-gateway-diseno.md` · plan `docs/superpowers/plans/2026-10-10-modulo-ia.md` · ADR [[0032-gateway-ia-un-solo-punto-de-entrada]] [[0033-cupo-global-de-concurrencia-en-postgres]] [[0034-cache-de-ia-en-postgres]] · despliegue: `docs/deploy.md` §12 · humo: `infra/smoke-ai.sh` · fusionado en `main` (`c92abce`) y **desplegado en producción el 2026-10-10** (respaldo `pre-v16-2026-10-10-2020.dump`); pendiente del usuario: credenciales y activación de modelos en el portal
- Correo saliente (módulo `mail`, sin migración): spec `docs/superpowers/specs/2026-10-11-correo-brevo-diseno.md` · plan `docs/superpowers/plans/2026-10-11-correo-brevo.md` · ADR [[0035-correo-proveedor-intercambiable]] [[0036-envio-asincrono-acotado-sin-cola-duradera]] [[0051-cloudflare-email-sending-por-defecto]] [[0059-correo-html-con-plantilla-comun]] (plantilla HTML) · despliegue: `docs/deploy.md` §13 · humo: `infra/smoke-mail.sh` · fusionado en `main` (`4ed2912`, 2026-10-11), pendiente de despliegue; proveedor por defecto **Cloudflare Email Sending** (Brevo alternativa, rama `claude/festive-ride-jy2sb9`); pendiente del usuario: configurar Cloudflare en el portal
- Notificaciones (módulo `notification`, V17): spec `docs/superpowers/specs/2026-10-11-notificaciones-diseno.md` · plan `docs/superpowers/plans/2026-10-11-notificaciones.md` · ADR [[0037-aviso-persistido-correo-derivado]] [[0038-sondeo-en-lugar-de-tiempo-real]] · despliegue: `docs/deploy.md` §14 · humo: `infra/smoke-notifications.sh` · fusionado en `main` (`85f831c`, 2026-10-12), pendiente de despliegue · guion: [[0002-despliegue-correo-y-notificaciones]]
- Comunidad del curso (módulo `forum`, V18): spec `docs/superpowers/specs/2026-10-12-comunidad-del-curso-diseno.md` · plan `docs/superpowers/plans/2026-10-12-comunidad-del-curso.md` · ADR [[0039-foro-motor-con-espacios]] [[0040-lectura-por-marca-de-agua]] [[0041-moderacion-posterior]] · despliegue: `docs/deploy.md` §15 · humo: `infra/smoke-forum.sh` · implementado en la rama `feature/foro-comunidad` (pendiente de revisión final, fusión y despliegue) · guion: [[0003-despliegue-comunidad]]
- Foro académico (actividad del curso, V19): spec `docs/superpowers/specs/2026-10-12-foro-academico-diseno.md` (enmiendas en §14) · plan `docs/superpowers/plans/2026-10-12-foro-academico.md` · ADR [[0042-motor-del-foro-por-espacio-y-actividad]] [[0043-responde-primero-filtro-de-lectura]] [[0044-informe-de-participacion-y-csv]] [[0045-invariantes-del-ciclo-de-vida-de-la-actividad]] · despliegue: `docs/deploy.md` §16 · humo: `infra/smoke-forum.sh` · implementado en la rama `feature/foro-academico` (pendiente de revisión final, fusión y despliegue) · guion: [[0004-despliegue-foro-academico]]
- Gamificación (insignias privadas del foro, V20): spec `docs/superpowers/specs/2026-10-12-gamificacion-diseno.md` (enmiendas en §13) · plan `docs/superpowers/plans/2026-10-12-gamificacion.md` · ADR [[0046-insignias-por-eventos-del-foro]] · despliegue: `docs/deploy.md` §17 · implementado en la rama `feature/gamificacion` (pendiente de revisión final, fusión y despliegue) · guion: [[0005-despliegue-gamificacion]]
- Comentarios en vídeo (anclados a un segundo del vídeo S3, V21): spec `docs/superpowers/specs/2026-10-13-comentarios-en-video-diseno.md` (enmiendas en §12) · plan `docs/superpowers/plans/2026-10-13-comentarios-en-video.md` · ADR [[0047-comentarios-de-video-sobre-el-motor-del-foro]] · despliegue: `docs/deploy.md` §18 · implementado en la rama `feature/comentarios-video` (pendiente de revisión final, fusión y despliegue) · guion: [[0006-despliegue-comentarios-video]]
- Búsqueda semántica del foro (por significado, V22): spec `docs/superpowers/specs/2026-10-13-busqueda-semantica-diseno.md` (enmiendas en §12) · plan `docs/superpowers/plans/2026-10-13-busqueda-semantica.md` · ADR [[0048-busqueda-semantica-del-foro-sin-pgvector]] · despliegue: `docs/deploy.md` §19 · implementado en la rama `feature/busqueda-semantica` (pendiente de revisión final, fusión y despliegue) · guion: [[0007-despliegue-busqueda-semantica]]
- Foro y comunidad (4 subproyectos, decisiones del usuario, subproyectos 2, 3, 4a, 4b y 4c hechos y fusionados en `main`; falta desplegar 4b): [[foro-hoja-de-ruta]]
- [[moodle-00-mapa]] — conocimiento de Moodle 5 (96 notas: lectura, pase profundo, validación en vivo, fuentes oficiales y fixtures) · [[moodle-requisitos-verificados-y-cobertura]] · [[moodle-sintesis-nueva-plataforma]]

## Stack
- Backend: Spring Boot 4 (Java 21, Spring Modulith), monolito modular multi-tenant
- Base de datos: PostgreSQL 17 (RLS por tenant, Flyway)
- Archivos: **solo S3** (MinIO/R2/GCS interop); los vídeos irán a bunny.net ([[0025-archivos-solo-en-s3-videos-bunny]]). Respaldos nativos de cada institución en S3 ([[0024-respaldo-nativo-institucion]])
- Frontend: Next.js 16 con BFF (Docker/Caddy, Cloud Run y Cloudflare Workers vía OpenNext), Tailwind v4, next-intl
- Otras tecnologías: se añadirán durante el proyecto (registrar en [[aprendizajes]] y como ADR)
- Foro estilo Skool (diálogo del tema + caja de comentario con íconos): ADR [[0049-foro-modal-de-tema-y-caja-de-comentario-estilo-skool]] · solo frontend, sin migración
- Progreso del estudiante (latido + decisión del servidor, V23): spec `docs/superpowers/specs/2026-10-13-progreso-del-estudiante-design.md` · plan `docs/superpowers/plans/2026-10-13-progreso-del-estudiante.md` · ADR [[0050-progreso-del-estudiante-latido-y-servidor]] · pendiente de despliegue
- Aula del estudiante (ruta `/courses/{id}/learn` a pantalla completa, portada de Contenido): spec `docs/superpowers/specs/2026-10-13-aula-del-estudiante-design.md` · plan `docs/superpowers/plans/2026-10-13-aula-del-estudiante.md` · ADR [[0053-aula-del-estudiante-ruta-propia]] · solo frontend, pendiente de despliegue
