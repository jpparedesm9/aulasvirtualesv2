---
tipo: tarea
estado: pendiente
fecha: 2026-10-12
tags: [tarea, despliegue, foro, comunidad, produccion]
---

# Desplegar y verificar la comunidad del curso (pendiente)

La rama `feature/foro-comunidad` (base `main` en `76a2c8a`) tiene el backend y el frontend completos, **fusionada en `main` (`d8ce499`), sin desplegar**. Esta nota es el guion. Contexto: [[0039-foro-motor-con-espacios]] · [[0040-lectura-por-marca-de-agua]] · [[0041-moderacion-posterior]] · [[estado-actual]] · [[foro-hoja-de-ruta]] · [[infra-produccion]] · guion anterior [[0002-despliegue-correo-y-notificaciones]].

- [ ] Revisión final de la rama y fusión en `main` (finishing-a-development-branch). Decidir antes los puntos de [[backlog]] → «Comunidad del curso: pendientes y decisiones» que se quieran cerrar antes de desplegar (recomendado: bloqueo asesor en el barrido de huérfanos).
- [ ] Respaldo de la base antes de migrar (`pre-v18-<fecha>.dump` en `/root/backups/` del CT 103).
- [ ] Probar **V18** sobre una copia de producción (V17 → V18): comprobar que el *backfill* dio `forum:*` a los roles existentes por arquetipo (alumno `view`/`post`; docente y docente editor además `announce`/`moderate`; administrador todas) y que solo tocó filas de su `tenant_id`.
- [ ] Reconstruir `app` ×2 y `platform-app`, `pnpm build` y redesplegar los dos Workers (`docs/deploy.md` §15.2).
- [ ] Ejecutar `infra/smoke-forum.sh` (solo lectura; con `USER_TOKEN` y `COURSE_ID` comprueba también el espacio y el muro). Nunca se ha corrido contra un despliegue real.
- [ ] Prueba manual: anuncio de docente → aviso en la campana (sondeo de 60 s) y correo si Brevo está configurado; publicar con adjunto; reaccionar; reportar; ocultar y ver el marcador como alumno; fin de curso en solo lectura y reactivación.
- [ ] Vigilar el bundle tras desplegar: ruta más pesada 298 KB de 300 KB (margen 2 KB, `/tenant/admin/site`).
- [ ] Informar al usuario de los límites conocidos (`docs/deploy.md` §15.6): sin cuota de subida, comunidad fuera del respaldo, rechazo de `<letra`, `]:`, `][`, borrado de raíz por su autor.

Volver a [[backlog]].
