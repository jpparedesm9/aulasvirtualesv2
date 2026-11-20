---
tipo: adr
estado: aceptada
fecha: 2026-11-19
tags: [decision, frontend, rendimiento, ssr, streaming]
---

# ADR-0133: La guardia va primero (sin rondas en serie al backend) y, por ahora, sin streaming

## Contexto
Quedaba pendiente el punto 6 de la fase 3 de [[rendimiento-frontend-diagnostico]]: envolver en `<Suspense>` el contenido bajo el shell de la institución. Antes de diseñarlo se midió en local (build de producción, proxy con 300 ms de retraso por llamada al backend, sesión de estudiante, docente y administrador; §6 de esa nota):

- La mayoría de las páginas ya salía en **una ronda**: layout y página se renderizan en paralelo, el shell y los datos esperan lo mismo y un `<Suspense>` no adelantaría nada.
- Las que hacían dos o tres rondas las hacían por una **espera en serie**, no por falta de streaming:
  1. `await getTranslations()` o `getLocale()` antes de la guardia. En una institución `i18n/request.ts` espera a `/me` (lee la zona horaria del perfil), así que la carga adelantada de [[0029-feedback-de-navegacion-sin-loading-tsx]] salía cuando `/me` ya había vuelto.
  2. `requireSession(path)` sin `load`, y las lecturas después, con su `access`.

Cada ronda de más cuesta 230–460 ms en producción (§5.2 de la misma nota).

## Decisión
- **No se añade streaming** bajo el shell. Sigue vigente [[0029-feedback-de-navegacion-sin-loading-tsx]] (ningún `loading.tsx`).
- **La guardia va primero y lleva la carga.** En una página o componente de servidor:
  - nada que espere a `/me` (`getTranslations`, `getLocale`, `getFormatter`, `getMessages`, `getNow`, `getTimeZone`, `getMe`) se espera antes de la guardia que lanza la carga;
  - una guardia sin `load` no entrega su `access` para leer después.
  Una lectura que de verdad depende de otra se encadena dentro de `load`, o después con el `access` de una guardia que ya llevó carga.
- **Guarda automática:** `frontend/src/app/no-serial-rounds.test.ts` recorre con el AST de TypeScript los `.tsx` de `src/app` y `src/components` y falla con archivo y línea. La primera regla no mira `app/platform`: en la consola la configuración de i18n no pide `/me` y el orden da igual.
- **Aplanados 27 archivos:** el panel (`Dashboard`); `admin/settings`, `theme`, `site`, `roles`, `billing`, `income`, `membership`, `grading`, `maintenance`, `sign-in`, `withdrawals`, `users/[id]`; `profile/membership`; del curso, `grades`, `groups`, `questions`, `certificates`, `assignments/[itemId]`, `quizzes/[itemId]/attempt/[attemptId]` y, de la comunidad, `moderation`, `search`, `[topicId]`, `activities/[itemId]`, `activities/[itemId]/[topicId]` y `activities/[itemId]/participation`; y `platform/console/tenants`.
- **«Mis notas» del estudiante se queda en dos rondas** (eran tres). Bajarla a una exige pedir `gradebook/me` a la vez que el acceso, también para quien califica (un 403 de más por visita de un docente), y la prueba de la página afirma que a ese usuario no se le pide. No se cambió ese comportamiento sin decisión del dueño.

## Consecuencias
- **Medido después** (mismo método): panel, las 11 de administración, `/profile/membership`, y `grades` (docente), `groups`, `questions`, `certificates`, `community/moderation` y `community/search` salen en **una ronda** (TTFB ≈ 320–350 ms con 300 ms de retraso; antes ≈ 640–670). `grades` del estudiante, **dos** (≈ 660 ms; antes ≈ 970–1005).
- **No medido:** producción (la ganancia de 230–460 ms por ronda es una estimación por rondas), ni `users/[id]`, `assignments/[itemId]`, las tres de `activities`, `community/[topicId]`, el intento de cuestionario y `console/tenants`: se aplanaron por el mismo patrón y las cubren sus pruebas unitarias y la guarda, no una medida.
- **Sin cambio de comportamiento:** los mismos 404, 403 y redirecciones. Como en [[0029-feedback-de-navegacion-sin-loading-tsx]], una lectura se adelanta aunque `/me` acabe mandando a otra página, y entonces se descarta.
- **Pruebas:** el doble de `requireSession` en las pruebas de página tiene que ejecutar `load` y devolver `data`, como la guardia real.
- **Límites de la guarda:** es sintáctica. No ve dos lecturas en serie dentro de un mismo `load`, ni una espera a `/me` escondida en una función propia, ni lo que hagan los componentes hijos. Tampoco vigila la consola de plataforma en la primera regla: si `i18n/request.ts` pasara a pedir `/me` allí, habría que quitar esa excepción.
- **Si vuelve la idea del streaming:** solo tiene sentido un `<Suspense>` acotado a un bloque cuya lectura tarde en el backend bastante más que `/me`; hoy no hay ninguna medida que lo señale (sin `pg_stat_statements` ni usuario de prueba en producción).

Relacionado: [[rendimiento-frontend-diagnostico]] · [[0083-rendimiento-fase-3-cascada-ssr-y-placement-hint]] · [[aprendizajes]] · [[estado-actual]]
