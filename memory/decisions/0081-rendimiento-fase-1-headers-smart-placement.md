---
tipo: adr
estado: aceptada
fecha: 2026-10-17
tags: [decision, rendimiento, frontend, cloudflare, workers, cache, smart-placement]
---

# ADR-0081 — Rendimiento del frontend, fase 1: `_headers` inmutables, Smart Placement y observability

## Contexto
El diagnóstico de [[rendimiento-frontend-diagnostico]] (2026-10-17) explica por qué las páginas de institución (`testing.aulasvirtuales.cloud`) van lentas frente al landing del apex: cada petición SSR encadena de 3 a 6 subpeticiones secuenciales desde el Worker (colo MIA, cerca de los usuarios en Ecuador) al backend en Hetzner Alemania (~130 ms por viaje), la caché de datos `revalidate: 60` vive solo en la memoria de cada isolate ([[0018-frontend-bff-cloudflare]]) y los activos con hash de `/_next/static` se sirven con `Cache-Control: public, max-age=0, must-revalidate` (valor por defecto de Workers Static Assets), de modo que cada navegación revalida 20–30 archivos.

Esta fase 1 recoge solo los cambios **de configuración de Cloudflare**, sin tocar código de la app. Las fases 2 (caché incremental en R2) y 3 (aplanar la cascada en el código) quedan en la nota de diagnóstico.

## Decisión
1. **`frontend/public/_headers`** con `/_next/static/*` → `Cache-Control: public, max-age=31536000, immutable`. `next build` lo copia a `.open-next/assets/_headers` y Workers Static Assets lo aplica a los activos antes de invocar al Worker (el `headers` de `next.config.ts` no llega a los activos). Solo afecta a archivos con hash en el nombre: cada build cambia el nombre, así que nunca se sirve un chunk viejo.
2. **Smart Placement** (`"placement": { "mode": "smart" }`) en los dos Workers (`wrangler.jsonc` y `wrangler.admin.jsonc`): Cloudflare mide las subpeticiones y ejecuta el Worker cerca del backend cuando eso acorta la petición. Los activos estáticos se siguen sirviendo desde el colo más cercano al usuario. Coste aceptado: el landing del apex (mismo Worker, sin subpeticiones) puede subir ~100 ms.
3. **Observability** (`"observability": { "enabled": true }`) en ambos Workers, para ver duración, CPU y subpeticiones por ruta en el panel y poder comparar antes y después de cada fase.

## Medidas

Antes (2026-10-17, desde Ecuador, 8 muestras de TTFB con `curl --compressed`):

| Página | TTFB antes |
|---|---|
| `aulasvirtuales.cloud/` | 0,44–2,0 s (bimodal: 0,44–0,49 o 1,5–2,0) |
| `testing.aulasvirtuales.cloud/` | 0,69–0,96 s |
| `testing.aulasvirtuales.cloud/login` | 0,61–0,70 s |

Chunk de `/_next/static/chunks/`: `cache-control: public, max-age=0, must-revalidate`; sin cabecera `cf-placement`.

## Resultado (2026-10-17, tras el despliegue)

Workers `aulasvirtuales-frontend` versión `037eb4d8` y `aulasvirtuales-admin` versión `473e4932`. Humo: 200 en apex y `testing./login`, 302 (Access) en `admin.`, readiness 200.

| Comprobación | Antes | Después |
|---|---|---|
| `cache-control` de un chunk de `/_next/static/chunks/` | `public, max-age=0, must-revalidate` | `public, max-age=31536000, immutable` (también en el 304 y en las fuentes `.woff2`) |
| `cf-cache-status` | MISS/HIT | HIT |
| Segunda navegación en el navegador (`/` → `/login`) | 20 revalidaciones 304 de 90–216 ms | 19 de 19 recursos estáticos con `deliveryType: cache`, 0 bytes, ≤ 8 ms |
| `cf-placement` | sin cabecera | `local-MIA` en todas las rutas tras 15 min y 375 peticiones desde Ecuador |
| TTFB `testing./` (8 muestras) | 0,69–0,96 s | 0,67–0,77 s (sin cambio: el SSR sigue en MIA) |
| TTFB `testing./login` | 0,61–0,70 s | 0,54–0,63 s |
| TTFB apex | 0,44–2,0 s | 0,43–0,51 s (la cola de 1,5–2 s no apareció; muestra pequeña) |

**`_headers`: objetivo cumplido.** **Smart Placement: aún no actúa.** Cloudflare decide con tráfico de varias ubicaciones y solo entre colos donde el Worker ya corrió; con un único origen de tráfico (Ecuador → MIA) no se ha movido. Siguiente paso si en 1–2 días sigue `local-MIA`: sustituir `mode: smart` por un *placement hint* de capa 7 hacia el backend, que es de una sola sede (las opciones son excluyentes):
```jsonc
"placement": { "hostname": "api.aulasvirtuales.cloud" }
```
(Cloudflare hace comprobaciones `HEAD` contra ese host; `host` de capa 4 está marcado experimental y `region` solo admite `aws`/`gcp`/`azure`.) O bien pasar directamente a la fase 2 (caché incremental R2), que reduce los saltos en vez de acortarlos.

## Consecuencias
- Un cambio en `public/_headers` exige redesplegar los Workers (va en el bundle de activos).
- Smart Placement tarda hasta 15 minutos en decidir y necesita tráfico desde varias ubicaciones; solo considera colos donde el Worker ya se ejecutó. Si no se mueve, la alternativa es un *placement hint* hacia el host del backend (sintaxis en la documentación de Cloudflare en ese momento).
- Observability tiene cuota gratuita en el plan Workers Paid; vigilar el consumo si el tráfico crece.
- La caché de datos sigue siendo por isolate hasta la fase 2.

Relacionado: [[rendimiento-frontend-diagnostico]] · [[0018-frontend-bff-cloudflare]] · [[infra-produccion]] · [[decisions/README|ADR]]
