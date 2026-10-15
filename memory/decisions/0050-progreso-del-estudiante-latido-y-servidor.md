---
tipo: adr
estado: aceptada
fecha: 2026-10-13
tags: [decision, progreso, material, foro, frontend, backend]
---

# ADR-0050 — Progreso del estudiante: el cliente envía latidos y el servidor decide

## Contexto
El material del curso ([[0026-modelo-material-curso]]) no sabía qué había visto cada estudiante. Hacía falta un porcentaje por estudiante y curso (visible en Participantes) sin confiar en lo que el navegador afirme: un cliente que envíe «completado» es trivial de falsificar y un reproductor mal medido no debe poder inflar el avance.

## Decisión
- **Latido y decisión del servidor.** El cliente solo informa de cuánto lleva reproducido (`PUT progress` con la posición y el tiempo transcurrido); el servidor calcula la delta con un tope por latido, aplica la monotonicidad y **decide el completado al 90 %** de la duración. `POST/DELETE complete` (marcado manual, permitido por la spec) acepta cualquier ítem vivo que no sea `PAGE` —incluido `VIDEO`—; los `PAGE` responden 404. **El completado `AUTO` no es a prueba de manipulación:** una `duration` o una holgura falsificadas pueden producirlo, así que una futura función de certificados no debe apoyarse en él. Tope por latido: `min(30, 2·transcurrido + 2)` s (admite hasta 2x de velocidad). La tabla es `item_progress` (migración V23, RLS forzada).
- **Solo aprendices matriculados.** Quien edita el curso o no está matriculado no genera progreso: `GET progress` responde 200 con `tracked=false` (en vez de 403) para no llenar de errores la consola del docente y dejar que el cliente decida si envía latidos. Los ítems despublicados quedan fuera del porcentaje.
- **Puerto `ProgressRecorder`.** El foro completa su ítem al publicar. La dependencia va de `forum` hacia `material` (`forum` importa `material.Materials` y otros; `material` no importa nada de `forum`), así que el puerto `ProgressRecorder` vive en `material`, lo implementa `ProgressService` y lo llama directamente `ForumTopicService`. No se usa ningún listener: uno en `material` habría creado el ciclo `material` ↔ `forum` (verificado por `ModularityTest`).
- **Participantes.** `GET progress/participants?userIds=` (máx. 100 ids de la página visible, requiere `ENROL_VIEW`, solo devuelve estudiantes matriculados); el panel muestra `—` a quien no tiene resultado, sin filtrar por rol en el cliente.
- **Reproductores.** Nativo (S3) con eventos del `<video>`, que además es el único que reanuda en la última posición (desviación documentada de la spec §Frontend «Reanudar»: los embeds de YouTube y Bunny miden pero no reciben posición de inicio); YouTube y Bunny por `postMessage` directo, sin cargar la IFrame API ni `player.js` (sin cambios de CSP). `fetch` con `keepalive` en lugar de `sendBeacon` para llevar las cabeceras de sesión y CSRF del BFF.

**Actualización 2026-10-15:** el cliente acumula **30 s** por latido (antes 15; `ProgressTracker.flushAt`) para reducir a la mitad las peticiones al backend con miles de alumnos simultáneos; el tope del servidor (`min(30, 2·transcurrido + 2)` s) no cambia. Decidido en la spec de entrega de vídeo por el borde (`docs/superpowers/specs/2026-10-14-video-s3-entrega-por-el-borde-diseno.md`).

## Consecuencias
- `item_progress` **no entra en los respaldos de la institución en la v1**; falta el `BackupContributor` (ver [[backlog]] y [[aprendizajes]]).
- Los adaptadores `postMessage` de YouTube y Bunny **no están verificados contra reproductores reales**; se apagan con `IFRAME_ADAPTERS_ENABLED` en `frontend/src/lib/progress/use-iframe-progress.ts`. Pendiente la comprobación manual en la pestaña Red.
- Pendiente de despliegue (V23: respaldo previo, `app` ×2, `platform-app`, Workers), ver [[estado-actual]].
- Relacionado: [[0046-insignias-por-eventos-del-foro]] (otro consumidor de eventos del foro) y [[0042-motor-del-foro-por-espacio-y-actividad]].
