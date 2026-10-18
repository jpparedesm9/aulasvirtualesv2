---
tipo: adr
estado: aceptada
fecha: 2026-10-18
tags: [decision, rendimiento, frontend, nextjs, ssr, cloudflare, workers, placement]
---

# ADR-0083 — Rendimiento del frontend, fase 3: una sola ronda de llamadas por petición SSR y *placement hint* al backend

## Contexto
Tras las fases 1 y 2 ([[0081-rendimiento-fase-1-headers-smart-placement]], [[0082-rendimiento-fase-2-cache-incremental-por-colo]]) los activos van inmutables y las lecturas públicas (tenant, tema, portada, mantenimiento) aciertan en la caché del colo. Lo que seguía costando eran las llamadas con sesión (`cache: 'no-store'`), encadenadas con `await` en serie: cada eslabón es un viaje Worker (MIA) → backend (Alemania) de ~130 ms. Además Smart Placement, activado en la fase 1, seguía en `local-MIA` 24 h después: con tráfico de un solo origen no tiene con qué comparar.

## Decisión

### 1. Una sola ronda al backend por petición
- **`app/layout.tsx`**: `getTenant` y `getTheme` en `Promise.all` (antes en serie), y `getMe()` arranca al principio del layout (React `cache`: `i18n/request.ts`, `TenantFrame` y las páginas esperan la misma promesa). Antes `/me` era el tercer viaje en serie: tenant → tema → `getLocale()` → `/me`.
- **`TenantFrame`**: tenant y tema arrancan antes de esperar a `requireSession` (ya se pedía el mantenimiento así).
- **`loadWithPrimary(primary, rest)`** en `src/lib/auth/server.ts`: lanza a la vez el recurso principal (`null` → `notFound()`) y los que dependen de él; si el principal existe, un fallo de los demás se relanza como antes; si no existe, los 404/403 en cascada se ignoran. Se usa dentro de `requireSession(path, load)`, que ya corría `load` en paralelo con `/me`.
- Páginas aplanadas: ficha del curso (`/courses/[id]`: `/me` → ficha → cinco lecturas, **3 rondas → 1**), aula (`/courses/[id]/learn`: **3 → 1**), cohorte (`/admin/cohorts/[id]`: **3 → 1**) y panel (`/`: los dominios del administrador los pide el navegador en `FirstSteps`, **2 → 1**). El resto de páginas ya hacía una sola ronda con `requireSession(path, load)`.
- El landing: `getPublicDirectory` va dentro de `unstable_cache` (5 min, etiqueta `directory`) para cachear también el «no disponible»: el backend no implementa `/api/public/directory` (404) y Next no cachea respuestas no-ok de `fetch`, así que cada carga del apex volvía a preguntárselo.

### 2. *Placement hint* en vez de Smart Placement
`"placement": { "hostname": "api.aulasvirtuales.cloud" }` en los dos `wrangler*.jsonc` (las opciones son excluyentes). El backend es de una sola sede; Cloudflare mide con `HEAD` contra ese host y ejecuta el Worker cerca de él. Se verifica con la cabecera `cf-placement`.

## Medidas (desde Ecuador, colo MIA)

Workers `aulasvirtuales-frontend` `16c8ce4e` y `aulasvirtuales-admin` `aef71deb`. Humo: 200 en apex, `testing./` y `/login`; 307 en `/courses` y `/courses/no-existe` sin sesión (refresco de sesión, como antes); 302 (Access) en `admin.`; readiness 200. Verificación: eslint y `tsc` limpios, Vitest 302 ficheros / 3546 pruebas, `✔ Presupuesto OK` (sin cambio de rutas).

| Página | Antes (misma tarde, red más ruidosa que el día anterior) | Después |
|---|---|---|
| `aulasvirtuales.cloud/` | 0,63–1,79 s | 0,40–0,76 s (el 404 del directorio ya sale de la caché) |
| `testing.aulasvirtuales.cloud/` | 0,51–1,50 s | 0,41–0,54 s |
| `testing.aulasvirtuales.cloud/login` | 0,44–1,17 s | 0,44–0,89 s |

Sin sesión apenas cambia nada (las páginas públicas ya acertaban en caché); la ganancia de esta fase está en las páginas con sesión, que pasan de 2–3 rondas en serie al backend a 1 (unos 130–260 ms menos por navegación), y no se pudieron medir por falta de un usuario de prueba.

**Placement:** 12 min después del despliegue con el hint, `cf-placement` sigue en `local-MIA` en el público (el portal admin no devuelve la cabecera). `HEAD https://api.aulasvirtuales.cloud/` responde 404 (Caddy) y `/actuator/health/readiness` 200; no se sabe si el hint exige un 2xx en la raíz. Queda en [[backlog]] volver a mirar en 1–2 días.

## Consecuencias
- Un error en una lectura secundaria de una ficha inexistente ya no puede tapar el 404 (antes el 404 de la ficha salía primero; ahora el principal manda).
- `FirstSteps` es un componente cliente: la tarjeta «Primeros pasos» aparece tras hidratar, con una llamada `GET /bff/tenant/domains` solo para administradores.
- El directorio del landing tarda hasta 5 min en aparecer cuando el backend lo implemente (igual que sus datos hoy).
- Con el Worker junto al backend, el viaje navegador → Worker crece (~250 ms Ecuador ↔ Alemania) y cada subpetición baja a unos ms: compensa en páginas con sesión; el landing y las páginas en caché pierden unos 100 ms. Si la cabecera no cambia a `remote-…` en unas horas, revisar con la documentación de Cloudflare (el hint hace `HEAD` contra el host: debe responder).
- Las páginas con sesión no se pudieron medir (sin usuario de prueba): la reducción de rondas sale del código.

Relacionado: [[rendimiento-frontend-diagnostico]] · [[0082-rendimiento-fase-2-cache-incremental-por-colo]] · [[0018-frontend-bff-cloudflare]] · [[decisions/README|ADR]]
