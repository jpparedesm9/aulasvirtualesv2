---
tipo: tarea
estado: pendiente
fecha: 2026-10-13
tags: [tarea, despliegue, foro, video, comentarios, produccion]
---

# Desplegar y verificar los comentarios en vídeo (pendiente)

La rama `feature/comentarios-video` (base `main` en `3ecaee4`; spec `f75c505`, plan `0104055`, implementación `4423ebd..0ef705a`) tiene el backend y el frontend completos. **Fusionada en `main` (merge `4ae063e`, 2026-10-13); sin desplegar.** Esta nota es el guion. Contexto: [[0047-comentarios-de-video-sobre-el-motor-del-foro]] · [[estado-actual]] · [[foro-hoja-de-ruta]] · [[infra-produccion]] · guion anterior [[0005-despliegue-gamificacion]].

- [ ] **Comprobar si V20 ya está en producción** (gamificación, [[0005-despliegue-gamificacion]]): V17 a V19 se desplegaron el 2026-10-12, V20 no está confirmado. Flyway aplica las migraciones en orden: si falta, V20 se aplicará junto con V21 y hay que seguir también `docs/deploy.md` §17.
- [ ] Revisión final de la rama y fusión en `main` (finishing-a-development-branch). Revisar los menores de [[backlog]] → «Comentarios en vídeo: pendientes y menores diferidos».
- [ ] Respaldo de la base antes de migrar (`pre-v21-<fecha>.dump` en `/root/backups/` del CT 103).
- [ ] Probar V21 sobre una copia de producción: RLS forzada en `forum_video`, CHECK de `forum_space.kind` con `VIDEO`, privilegios de `aulas_app` (consultas en `docs/deploy.md` §18.1). V21 es aditiva (DROP/ADD de un CHECK, columna nullable y tabla nueva).
- [ ] Reconstruir `app` ×2 y `platform-app`, `pnpm build` y redesplegar los dos Workers (`docs/deploy.md` §18.2). Sin ajustes de configuración nuevos.
- [ ] Humo opcional (§18.4): `GET /forum/video/by-item/{itemId}` con un ítem de vídeo S3 real a través del BFF (200 con `spaceId`); con Bunny, YouTube u otro tipo, 404. Prueba manual: comentar en un segundo, ver la lista, saltar al minuto, responder como docente y abrir el enlace del aviso.
- [ ] Vigilar el bundle tras desplegar: gate `/tenant/courses/[id]` 289 KB y peor flujo medido en red 284,5 KB (§18.3); el gate no ve los diferidos anidados.
- [ ] Informar al usuario de los límites conocidos (§18.5): solo vídeo S3, duración a veces desconocida, comentarios fuera del respaldo, sin adjuntos ni fijado.

Volver a [[backlog]].
