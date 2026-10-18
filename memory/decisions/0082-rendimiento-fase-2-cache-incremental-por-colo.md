---
tipo: adr
estado: aceptada
fecha: 2026-10-18
tags: [decision, rendimiento, frontend, cloudflare, workers, cache, opennext, r2]
---

# ADR-0082 — Rendimiento del frontend, fase 2: caché incremental de OpenNext en la Cache API del colo (R2 probado y descartado)

## Contexto
[[0018-frontend-bff-cloudflare]] dejó `open-next.config.ts` vacío: sin caché incremental, los `fetch` con `next: { revalidate }` (tenant, tema, portada, mantenimiento, membresía, directorio, planes) solo podían vivir en la memoria de cada isolate, que Workers recicla continuamente, así que en la práctica cada petición SSR volvía a pedirlos al backend de Alemania (3–6 saltos de ~130 ms, ver [[rendimiento-frontend-diagnostico]]). La fase 1 ([[0081-rendimiento-fase-1-headers-smart-placement]]) dejó los activos estáticos resueltos; esta fase ataca los saltos.

## Decisión
`open-next.config.ts` configura `incrementalCache: withRegionalCache(nullStore, { mode: 'long-lived' })`:
- El envoltorio regional de OpenNext guarda cada entrada en la **Cache API del centro de datos** (`caches.open('incremental-cache')`) con `max-age` igual al `revalidate` de la entrada (60 s; 30 s la membresía; 300 s directorio y planes). Todos los isolates del colo la comparten.
- El almacén de fondo es **nulo** (`frontend/open-next-cache-store.ts`): no hay R2 ni KV detrás. Un fallo de la caché regional va directo al backend, como hasta ahora.
- **Sin `tagCache`**: `revalidateTag` en `POST /bff/revalidate` sigue siendo un no-op (lo era ya); la frescura la marca el `revalidate`, con el mismo tope de 60 s que fijó ADR-0018. **Sin `queue`**: no hay páginas ISR (todo es `force-dynamic`), y la revalidación por tiempo del *data cache* la hace Next dentro de la petición (sirve la entrada caducada y refresca en segundo plano con `pendingRevalidates`).
- Sin bindings nuevos en `wrangler*.jsonc`.

### Por qué no R2 (probado el 2026-10-18)
Se desplegó primero la configuración recomendada por OpenNext, `withRegionalCache(r2IncrementalCache, { mode: 'long-lived' })` con el bucket `aulasvirtuales-next-cache` (ENAM). Con `NEXT_PRIVATE_DEBUG_CACHE` en los registros se vio que R2 leía y escribía bien, pero cada lectura desde MIA costaba 150–200 ms y una petición fría (sin entrada regional) hacía hasta seis lecturas secuenciales de R2 (la misma clave se consulta varias veces por petición: layout, `i18n/request.ts`, layout del tenant, página; el envoltorio regional escribe en la Cache API en `waitUntil`, así que dentro de la misma petición las lecturas siguientes vuelven a R2). Resultado: aciertos de 0,3–0,5 s, pero la ruta fría subía de 0,7 s a 1,5–2,0 s, y con el tráfico actual (un colo, pocas visitas por minuto, `revalidate` de 60 s) la ruta fría es frecuente. Con el almacén nulo la ruta fría vuelve a ser la de antes y los aciertos son los mismos. Si aparece tráfico en varias regiones o se alarga el `revalidate` con un `tagCache` que funcione, volver a `r2IncrementalCache` (y entonces medir el coste de la ruta fría).

## Medidas (desde Ecuador, colo MIA, 8 muestras de TTFB con `curl --compressed`)

| Página | Antes de la fase 2 | R2 + regional (descartado) | Cache API sola (desplegado) |
|---|---|---|---|
| `testing.aulasvirtuales.cloud/` acierto | 0,69–0,85 s (picos de 2–2,5 s) | 0,43–0,52 s | 0,30–0,37 s |
| `testing.aulasvirtuales.cloud/` fría (tras 80 s) | igual que arriba (siempre fría) | 1,5–2,0 s | 0,76–1,13 s la primera petición tras caducar (como antes de la fase 2), 0,34–0,39 s las siguientes |
| `testing.aulasvirtuales.cloud/login` acierto | 0,55–0,61 s | 0,31–0,37 s | 0,31–0,40 s |
| `aulasvirtuales.cloud/` (landing) | 0,43–0,60 s | 0,57–0,65 s (+1 lectura R2 por petición: `directory` responde 404 y Next no cachea respuestas no-ok) | 0,43–0,52 s (como antes) |

Workers desplegados: `aulasvirtuales-frontend` `64f89708` y `aulasvirtuales-admin` `3396400b` (las versiones intermedias con R2 fueron `8b46cc3c`/`68128b9d`, más dos redespliegues del público con `NEXT_PRIVATE_DEBUG_CACHE` para leer los registros). Humo: 200 en apex, `testing./`, `testing./login` y `theme.css`, 302 (Access) en `admin.`, readiness 200.

## Consecuencias
- La caché es por centro de datos: cada colo se calienta solo. Con los usuarios en Ecuador (MIA) basta; con Smart Placement activo la Cache API sería la del colo donde corra el Worker.
- Tras guardar un tema o la portada el cambio tarda hasta 60 s en verse, igual que antes; `/bff/revalidate` sigue sin efecto hasta que se decida un `tagCache` (D1 o Durable Object) y, para purgar la Cache API de todos los colos, `cachePurge` con un token de zona. Queda en [[backlog]] como fase 2b.
- `/api/public/directory` responde 404 en el apex y Next no cachea respuestas no-ok: el landing pide el directorio al backend en cada petición (como antes). Arreglo pendiente en [[backlog]] (que el backend devuelva 200 con lista vacía, o no usar `revalidate` para ese endpoint).
- El bucket `aulasvirtuales-next-cache` de la prueba no se pudo borrar en el momento (no estaba vacío); tiene una regla de ciclo de vida `caducar-todo` que expira todos los objetos en 1 día. **Pendiente:** `wrangler r2 bucket delete aulasvirtuales-next-cache` a partir del 2026-10-20.
- `pnpm typecheck` y `eslint` cubren `open-next.config.ts` y `open-next-cache-store.ts` (el tipo del almacén se deriva de `withRegionalCache` porque `@opennextjs/aws` no es dependencia directa).

Relacionado: [[rendimiento-frontend-diagnostico]] · [[0081-rendimiento-fase-1-headers-smart-placement]] · [[0018-frontend-bff-cloudflare]] · [[decisions/README|ADR]]
