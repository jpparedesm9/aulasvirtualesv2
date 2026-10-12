---
tipo: tarea
estado: pendiente
fecha: 2026-10-12
tags: [tarea, despliegue, foro, actividad, produccion]
---

# Desplegar y verificar el foro académico (pendiente)

La rama `feature/foro-academico` (base `main` en `d8ce499`, 17 commits de implementación hasta `15adbc3`) tiene el backend y el frontend completos, **fusionada en `main` (merge `19c382d`, 2026-10-12), sin desplegar**. Esta nota es el guion. Contexto: [[0042-motor-del-foro-por-espacio-y-actividad]] · [[0043-responde-primero-filtro-de-lectura]] · [[0044-informe-de-participacion-y-csv]] · [[estado-actual]] · [[foro-hoja-de-ruta]] · [[infra-produccion]] · guion anterior [[0003-despliegue-comunidad]].

- [ ] Desplegar antes la comunidad ([[0003-despliegue-comunidad]], V18): V19 depende de ella. Si la rama de la comunidad ya está en `main`, comprobar que `main` incluye V18.
- [ ] Revisión final de la rama y fusión en `main` (finishing-a-development-branch). Revisar los menores de [[backlog]] → «Foro académico: pendientes y menores diferidos» y decidir cuáles cerrar antes (recomendado: el `PUT` que borra fechas si faltan y `liveForStudents`).
- [ ] Respaldo de la base antes de migrar (`pre-v19-<fecha>.dump` en `/root/backups/` del CT 103).
- [ ] Probar **V19** sobre una copia de producción (V18 → V19): el `DROP/ADD` de `course_item_kind_check` y `course_item_kind_ck` valida contra las filas existentes; el índice parcial `forum_space_wall_uq` existe y no queda `UNIQUE(course_id)`; solo hay espacios `WALL`; `forum_activity` tiene RLS forzada (consultas en `docs/deploy.md` §16.1).
- [ ] Reconstruir `app` ×2 y `platform-app`, `pnpm build` y redesplegar los dos Workers (`docs/deploy.md` §16.2).
- [ ] Ejecutar `infra/smoke-forum.sh` (solo lectura; con `USER_TOKEN`, `COURSE_ID` e `ITEM_ID` comprueba también la actividad). Nunca se ha corrido contra un despliegue real.
- [ ] Prueba manual (§16.5): crear una actividad `RESPOND_FIRST` con fecha límite, probar el filtro como alumno que no participó, el informe y el CSV, la respuesta aceptada y el cierre en solo lectura con su aviso.
- [ ] Vigilar el bundle tras desplegar: ruta más pesada 298 KB de 300 KB (margen 2 KB, `/tenant/admin/site`); la ruta del curso está en 290 KB.
- [ ] Informar al usuario de los límites conocidos (`docs/deploy.md` §16.6): avisos con precisión de 15 min, `reopened_at` no anula `close_at`, respaldo parcial (el ítem `FORUM` vuelve sin su actividad: borrarlo y crear otra), la consigna no se borra, sin calificación.

Volver a [[backlog]].
