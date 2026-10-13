---
tipo: tarea
estado: pendiente
fecha: 2026-10-13
tags: [tarea, despliegue, foro, busqueda, ia, embeddings, produccion]
---

# Desplegar y verificar la búsqueda semántica (pendiente)

La rama `feature/busqueda-semantica` (base `main` en `c131727`; spec `ac2453c`, plan `a8e335b`, implementación `fc9226b..5ef3215`) tiene el backend y el frontend completos. **Pendiente de fusión y de despliegue.** Esta nota es el guion. Contexto: [[0048-busqueda-semantica-del-foro-sin-pgvector]] · [[estado-actual]] · [[foro-hoja-de-ruta]] · [[infra-produccion]] · guion anterior [[0006-despliegue-comentarios-video]].

- [ ] **Comprobar el estado de V20 y V21 en producción** (gamificación [[0005-despliegue-gamificacion]], comentarios en vídeo): Flyway aplica en orden; lo que falte se aplicará junto con V22 (seguir también `docs/deploy.md` §17 y §18).
- [ ] Revisión final de la rama y fusión en `main` (finishing-a-development-branch). Revisar [[backlog]] → «Búsqueda semántica: pendientes y menores diferidos».
- [ ] Respaldo de la base antes de migrar (`pre-v22-<fecha>.dump` en `/root/backups/` del CT 103).
- [ ] **Probar V22 sobre una copia de producción** (RLS forzada en `forum_post_embedding`, función `forum_dot`, índices; consultas en `docs/deploy.md` §19.1). V22 es aditiva.
- [ ] Reconstruir `app` ×2 y `platform-app`, `pnpm build` y redesplegar los dos Workers (`docs/deploy.md` §19.2).
- [ ] **Decidir si encender el reindexado:** el coste de IA empieza en el primer tick tras desplegar (un embed por mensaje, 64 por lote, máximo 256 por institución y tick) y el texto de los mensajes viaja al proveedor de IA. Para apagarlo: `app.forum.semantic.enabled=false`.
- [ ] Humo opcional (§19.4): `GET …/forum/search/semantic?q=…` a través del BFF; `NOT_READY` hasta que haya vectores, luego `OK`. Prueba manual: selector «Por significado» en la búsqueda de la comunidad.
- [ ] Vigilar el bundle: búsqueda 236 KB, curso 289 KB, `/tenant/admin/site` 298 KB (límite 300, margen 2 KB).
- [ ] Informar al usuario de los límites conocidos (§19.5): retraso de minutos, tope de 2 000 candidatos, privacidad, tokens de embeddings en 0.

Volver a [[backlog]].
