---
tipo: adr
estado: aceptada
fecha: 2026-10-09
tags: [decision, frontend, rendimiento, navegacion, ux]
---

# ADR-0029: Feedback de navegación sin `loading.tsx` (retraso por umbrales) y datos en paralelo con `/me`

## Contexto
Al cambiar de pantalla desde el sidebar se notaba lento aunque el backend respondiera en ~100 ms. Se midió (build de producción local, Chromium real, proxy contador entre Next y el backend): el contenido real tardaba 350-870 ms. La causa era el esqueleto de `loading.tsx`: React retrasa ~300 ms (`FALLBACK_THROTTLE_MS`) revelar el contenido tras haber mostrado un fallback, aunque los datos hayan llegado. Además cada página esperaba `/api/auth/me` y solo después pedía sus datos (una ida y vuelta de más; más caro en producción, Worker → Hetzner).

## Decisión
- **Ningún segmento define `loading.tsx`** (guarda automática `src/app/no-segment-loading.test.ts`). Si la página nueva llega rápido se renderiza directa.
- **Feedback con retraso** ([[0010-frontend-accesibilidad-presupuesto]], criterio de Nielsen: <0,1 s instantáneo, hasta ~1 s sin aviso): punto en el ítem del menú a los 150 ms (CSS, `useLinkStatus`), barra superior a los 400 ms (como la de Turbo, 500 ms) y esqueleto sobre la página anterior (sin desmontarla, `aria-busy`) a 1 s. Umbrales en `NAV_DELAYS` (`src/lib/nav/pending.ts`).
- **Datos en paralelo con `/me`:** `requireSession(path, load)` y `requireCapability(path, cap, load)` lanzan `load(token de la cookie)` a la vez que `/me`; el permiso se sigue comprobando con `/me` y, si no hay sesión o falta permiso, la carga adelantada se descarta sin rechazo sin manejar.

## Consecuencias
- Medido con 100 ms de latencia por llamada: 200-290 ms hasta ver el contenido (antes 306-900 ms). Con backend lento: barra a ~400 ms y esqueleto a ~1 s; con backend rápido, ninguno de los dos.
- Una petición de datos se adelanta aunque el usuario no tenga el permiso (el backend lo vuelve a comprobar y la respuesta se descarta).
- Next no expone un estado global de navegación, así que se registra en los dos caminos: todos los enlaces de la app llevan `LinkPendingReporter` (`useLinkStatus` por enlace: menú, migas, tarjetas, tablas, marca, menú de usuario) y la navegación por código (`router.push/replace`) usa `useNavigate()`, cuya transición pertenece a un `NavigateProvider` montado en el shell. Importa que el dueño sea el shell: los diálogos y la paleta de comandos se desmontan al cerrarse justo después de navegar y, si la transición fuera suya, el aviso se perdía (se vio en navegador real aunque la prueba unitaria pasaba).
- Las pantallas de acceso y registro (`AuthLayout`) montan la misma barra, sin esqueleto (`NavigationFeedback skeleton={false}`), y el cierre de sesión navega con `useNavigate()`: el proveedor vive en `TenantShell`/`PlatformShell`.

Relacionado: [[aprendizajes]] · [[estado-actual]]
