---
tipo: tarea
estado: pendiente
fecha: 2026-10-12
tags: [tarea, despliegue, gamificacion, insignias, produccion]
---

# Desplegar y verificar las insignias del foro (pendiente)

La rama `feature/gamificacion` (base `main` en `a08b850`; spec `bfb8a44`, plan `1436d92`, implementación `8cd7d85..07be572`) tiene el backend y el frontend completos. **Fusionada en `main` (merge `c443589`, 2026-10-12); sin desplegar.** Esta nota es el guion. Contexto: [[0046-insignias-por-eventos-del-foro]] · [[estado-actual]] · [[foro-hoja-de-ruta]] · [[infra-produccion]] · guion anterior [[0004-despliegue-foro-academico]].

- [ ] Desplegar antes la comunidad ([[0003-despliegue-comunidad]], V18) y el foro académico ([[0004-despliegue-foro-academico]], V19): V20 y el frontend de las insignias dependen de ellos.
- [ ] Revisión final de la rama y fusión en `main` (finishing-a-development-branch). Revisar los menores de [[backlog]] → «Gamificación: pendientes y menores diferidos».
- [ ] Respaldo de la base antes de migrar (`pre-v20-<fecha>.dump` en `/root/backups/` del CT 103).
- [ ] V20 es aditiva (dos tablas nuevas, sin tocar las existentes): comprobar tras migrar que `badge_award` y `activity_mark` tienen RLS forzada (consultas en `docs/deploy.md` §17.1).
- [ ] Reconstruir `app` ×2 y `platform-app`, `pnpm build` y redesplegar los dos Workers (`docs/deploy.md` §17.2). Sin ajustes de configuración nuevos.
- [ ] Prueba manual (§17.4): como estudiante, publicar en una actividad y ver el aviso «insignia» en la campana y «Mis insignias» en el perfil; como docente, la columna «Insignias» del informe de participación.
- [ ] Vigilar el bundle tras desplegar (cifras en `docs/deploy.md` §17.3).
- [ ] Informar al usuario de los límites conocidos (`docs/deploy.md` §17.5): evento perdido si la cola se llena o hay apagado (sin reconciliación), vista del docente de hasta 5 000 estudiantes, insignias no restauradas con el respaldo.

Volver a [[backlog]].
