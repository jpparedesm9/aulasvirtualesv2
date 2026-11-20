---
tipo: conocimiento
estado: propuesta
fecha: 2026-10-17
actualizado: 2026-11-19
tags: [conocimiento, rendimiento, frontend, cloudflare, workers, bff, latencia, i18n]
---

# Rendimiento del frontend: diagnóstico y estrategia (2026-10-17)

> [!abstract] Resumen
> El landing (`aulasvirtuales.cloud`) es rápido porque **no llama al backend** en la ruta crítica. Las páginas de institución (`testing.aulasvirtuales.cloud`) son lentas porque cada petición SSR encadena **3 a 6 viajes secuenciales** desde el Worker (colo MIA) al backend en Hetzner (Alemania, ~130 ms por viaje), y además **los chunks de JS y las fuentes se revalidan en cada navegación** (`Cache-Control: max-age=0`). Ninguna de las dos causas es el bundle (está dentro del presupuesto de [[0010-frontend-accesibilidad-presupuesto]]).

## 1. Medidas (desde Ecuador, colo Cloudflare MIA, 2026-10-17)

| Página | TTFB `curl` (8 muestras) | TTFB navegador | DOMContentLoaded | Load |
|---|---|---|---|---|
| `aulasvirtuales.cloud/` (landing) | 0,44–0,52 s | 0,61 s | 1,0 s | 1,7 s |
| `testing…/` (portada pública) | 0,70–1,54 s | 1,32 s | 2,0 s | 2,7 s |
| `testing…/login` | 0,58–0,89 s | 0,41 s (recursos ya en caché) | 0,85 s | 0,95 s |

Referencias de red:
- `api.aulasvirtuales.cloud` es **DNS-only** (resuelve a `188.40.169.110`, sin `cf-ray`): el Worker sale a Internet hacia Hetzner. Readiness desde Ecuador: 0,54 s (3 RTT de ~180 ms: TCP, TLS, petición).
- Un `GET /bff/...` desde el navegador (Ecuador → MIA → Alemania → vuelta) tarda **0,41–0,55 s** incluso con respuesta trivial (404).
- Chunks `/_next/static/chunks/*.js`: `cache-control: public, max-age=0, must-revalidate`, `cf-cache-status: MISS`. Primera carga de la portada: 20 scripts, 269 KB, todos empiezan a 1,32 s y tardan 0,9–1,4 s cada uno. En la segunda navegación cada uno vuelve como 304 (300 bytes) pero cuesta 90–216 ms de ida y vuelta.
- Las tres fuentes precargadas (Geist, Geist Mono, Fraunces, ~120 KB) tienen el mismo `max-age=0`.
- Sin cabecera `cf-placement`: Smart Placement no está activo.

## 2. Causas raíz

### 2.1 Cascada de llamadas al backend por petición SSR

Con `dynamic = 'force-dynamic'` en el layout raíz, toda navegación es SSR y recorre esta cadena **secuencial** (cada flecha ≈ 1 viaje MIA ↔ Alemania, 120–250 ms):

```mermaid
graph TD
    A["app/layout.tsx: getTenant(host)"] --> B["getTheme(host)"]
    B --> C["i18n/request.ts: getMe() (con sesión)"]
    C --> D["TenantFrame: requireSession → getMaintenance ‖ /me (dedup)"]
    D --> E["page.tsx: datos propios (p.ej. /courses/{id})"]
    E --> F["Promise.all de 5 llamadas (access, categories, self-enrol, me/courses, forum/space)"]
```

- Portada pública sin sesión: `getTenant → getTheme → getMaintenance → (site/home ‖ membership)` = **4 saltos** → 0,5–1,0 s por encima del landing. Coincide con la medida.
- Página autenticada (ficha del curso): `tenant → theme → me → curso → 5 en paralelo` = **5 saltos** antes del primer byte, más las ~40 `useApiQuery` del cliente que luego pasan por el BFF a 0,4–0,5 s cada una.
- El landing (`kind = platform`) salta todo esto: `resolveTheme` devuelve al instante, `i18n/request.ts` no llama ni a `getTenant` ni a `getMe`, y `directory`/`plans` van en paralelo con `revalidate: 300`.

### 2.2 La caché de datos (`revalidate: 60`) no existe en producción

`open-next.config.ts` está vacío: sin caché incremental, `fetch` con `next.revalidate` vive **en memoria de cada isolate** (ver nota en `docs/deploy.md` §3 y [[0018-frontend-bff-cloudflare]]). Los isolates de Workers se reciclan continuamente, así que `tenant`, `theme`, `maintenance` y `site/home` se piden al backend casi en cada petición. Efecto colateral ya documentado: el tema tarda hasta 60 s en propagarse y `revalidateTag` es un no-op.

### 2.3 Activos estáticos sin `immutable`

Workers Static Assets sirve por defecto `public, max-age=0, must-revalidate` y el `headers` de `next.config.ts` no se aplica a los activos (el Worker no los ve). Faltan las reglas de `public/_headers`. Es la causa de que **cada navegación completa revalide 20–30 archivos** y de que la primera carga tarde 1,3 s solo en scripts.

### 2.4 Geografía

Usuarios en Ecuador, Worker en MIA, backend en Alemania. El Worker está en el peor sitio posible para una app que encadena llamadas: cerca del usuario pero lejos del backend. Cloudflare resuelve justo esto con **Smart Placement** (mueve el Worker junto al backend cuando hace varias subpeticiones al mismo origen).

### 2.5 Lo que NO es el problema

- Bundle: 256 KB inicial en la ruta más pesada, dentro del presupuesto ([[0010-frontend-accesibilidad-presupuesto]]).
- HTML: 55–65 KB comprimidos en todas las páginas.
- Backend: readiness estable en ~1 RTT; no hay señal de lentitud de Postgres en estas medidas (sí conviene medir con `observability` del Worker, ver fase 1).

## 3. Estrategia, por fases

> [!tip] Orden
> Las fases 1 y 2 son cambios de configuración de minutos y atacan >70 % del problema. La 3 toca código. La 4 es infraestructura y queda como decisión aparte.

### Fase 1 — Configuración de Cloudflare (sin tocar código de la app)

1. **`frontend/public/_headers`** (lo copia `next build` a `.open-next/assets`):
   ```
   /_next/static/*
     Cache-Control: public, max-age=31536000, immutable
   ```
   Efecto: la segunda navegación deja de hacer 20–30 revalidaciones; el edge cachea los chunks (`cf-cache-status: HIT`). Verificar con `curl -D - …/_next/static/chunks/<x>.js`.
2. **Smart Placement** en `wrangler.jsonc` y `wrangler.admin.jsonc`:
   ```jsonc
   "placement": { "mode": "smart" }
   ```
   Efecto esperado: cada salto Worker → backend pasa de ~130 ms a ~5–10 ms; el TTFB de una página de institución baja de 0,8–1,5 s a ~0,4–0,5 s (un solo RTT Ecuador ↔ Alemania). Coste: el landing sube ~100 ms (mismo Worker). Tarda hasta 15 min en activarse y necesita tráfico; verificar con la cabecera `cf-placement: remote-FRA` (o similar). Si no se mueve solo, usar un *placement hint* hacia el host del backend (comprobar la sintaxis vigente en la documentación de Cloudflare).
3. **`observability: { enabled: true }`** en ambos Workers para ver duración, CPU y subpeticiones por ruta antes/después.

### Fase 2 — Caché incremental compartida (R2 + caché regional)

`open-next.config.ts`:
```ts
import { defineCloudflareConfig } from '@opennextjs/cloudflare';
import r2IncrementalCache from '@opennextjs/cloudflare/overrides/incremental-cache/r2-incremental-cache';
import { withRegionalCache } from '@opennextjs/cloudflare/overrides/incremental-cache/regional-cache';

export default defineCloudflareConfig({
  incrementalCache: withRegionalCache(r2IncrementalCache, { mode: 'long-lived' }),
});
```
más el binding `NEXT_INC_CACHE_R2_BUCKET` en los dos `wrangler*.jsonc` (bucket propio, no el de medios). Con esto los `fetch` con `revalidate` de `tenant`, `theme`, `maintenance`, `site/home`, `membership`, `directory` y `plans` se comparten entre isolates y colos, y `revalidateTag` de `/bff/revalidate` empieza a funcionar de verdad (cierra el desfase de 60 s del tema). Requiere pruebas con `pnpm cf:preview` y un ADR que enmiende [[0018-frontend-bff-cloudflare]]. Confirmar en la documentación de OpenNext que el *data cache* de `fetch` usa el `incrementalCache` (la página de caché habla de SSG/ISR y «data cache»; verificar con `cf:preview`).

### Fase 3 — Aplanar la cascada en el código

1. `app/layout.tsx`: `Promise.all([getTenant, getTheme])` y lanzar `getMe()` en paralelo (hoy tenant → theme → me son tres `await` seguidos).
2. `i18n/request.ts` se ejecuta en `getLocale()` después de `resolveTheme`; mover la resolución de tenant/me a un helper con `cache` que arranque al principio del layout y que `request.ts` reutilice.
3. `(home)/dashboard.tsx`: `domains` se pide después de `/me`; lanzarlo en paralelo (con `catch` si no hay permiso) o moverlo a cliente.
4. Páginas que hacen `await` de un recurso antes del `Promise.all` (ficha del curso: `course` antes de las 5 llamadas): pedir todo a la vez y manejar el 404 después.
5. Cliente: revisar las ~40 `useApiQuery` en busca de cascadas (`useMe` → consulta dependiente) y subir `staleTime` donde el dato cambia poco; sembrar `initialData` desde el servidor donde la página ya trae el dato.
6. Streaming: la política sin `loading.tsx` (`no-segment-loading.test.ts`) se mantiene, pero se puede envolver en `<Suspense>` el contenido bajo el shell del tenant para que el shell pinte mientras llegan los datos de la página (el layout raíz sigue necesitando tenant y tema para `<html>`).

### Fase 4 — Infraestructura (decisión aparte)

- Mover el backend a una región americana (Hetzner Ashburn o Cloud Run `us-east`/`southamerica-east`): recorta ~100 ms de **cada** salto y del propio RTT del usuario. Es el cambio de mayor impacto absoluto, pero implica migración de Postgres y R2, y choca con el plan del CT 103 ([[0021-produccion-ct103-aulasvirtualescloud]], [[infra-produccion]]).
- Alternativa menor: poner `api.aulasvirtuales.cloud` detrás de Cloudflare (orange cloud) para que el Worker use la red de Cloudflare hasta Alemania; beneficio incierto frente a Smart Placement, medir antes.

## 4. Cómo medir el antes y el después

```bash
for i in 1 2 3 4 5 6 7 8; do curl -sS -o /dev/null --compressed -w "%{time_starttransfer} " https://testing.aulasvirtuales.cloud/; done; echo
```
- `curl -D -` sobre un chunk: esperar `immutable` y `cf-cache-status: HIT`.
- Cabecera `cf-placement` en cualquier respuesta del Worker.
- En el navegador: `performance.getEntriesByType('navigation')[0].responseStart` y el número de 304 en `/_next/static`.
- Pendiente: medir con **sesión** (ficha del curso, `/courses`, panel) en `testing`; hoy no hay usuario de prueba y las cifras autenticadas son estimación a partir del código.

## 5. Revisión del 2026-11-19 (solo lectura, medidas en producción desde Ecuador)

> [!abstract] Resumen
> Las fases 1 a 3 siguen vigentes ([[0081-rendimiento-fase-1-headers-smart-placement]], [[0082-rendimiento-fase-2-cache-incremental-por-colo]], [[0083-rendimiento-fase-3-cascada-ssr-y-placement-hint]]). Quedan dos costes grandes: **el catálogo de traducciones entero viaja en cada documento HTML** (hallazgo nuevo) y **cada llamada al backend cuesta 230–460 ms** por la distancia Ecuador ↔ Alemania (fase 4, sin empezar). No se cambió código.

| Medida | Valor |
|---|---|
| TTFB `aulasvirtuales.cloud/` (caché caliente) | 0,19–0,25 s (una muestra fría: 3,86 s) |
| TTFB `testing…/` (caché caliente) | 0,20–0,29 s (fría: 1,07 s) |
| TTFB `testing…/login` | 0,35–0,42 s |
| `/bff/auth/session` (solo Worker, sin backend) | 0,06–0,09 s |
| `/bff/public/auth-methods` (Worker → backend) | 0,23–0,46 s |
| `api.…/actuator/health/readiness` directo | TCP 0,18–0,26 s; total 0,6–0,8 s |
| `cf-placement` | `local-GYE` (el *placement hint* no actúa; el Worker ya corre en Guayaquil) |
| Chunks `/_next/static` | `immutable`, `cf-cache-status: HIT` |

### 5.1 El catálogo de traducciones va entero en cada HTML

> [!success] Resuelto y desplegado en producción el 2026-11-19 (`main` `0493882e`)
> Zonas de mensajes: [[0128-mensajes-de-traduccion-por-zona]]. HTML con gzip: landing del apex 115 → 34 KB, `/login` de institución 97 → 9 KB, portada de institución 101 → 15 KB.

`app/layout.tsx` pasa `messages={await getMessages()}` a `<Providers>` e `i18n/request.ts` carga `messages/<locale>.json` completo. Medido en `testing…/login`: HTML de **343 KB sin comprimir y 97 KB con gzip**, de los que **329 KB son el payload RSC con el catálogo**. `es.json` pesa 320 KB (95 KB con gzip), 56 espacios de nombres: `admin` 15 %, `quiz` 9,6 %, `gradebook` 6,6 %, `platformBilling` 5,8 %, `landing` 5,1 %. Un visitante del landing o de `/login` descarga y analiza las cadenas de la consola de plataforma, del libro de notas y de los cuestionarios. En octubre el HTML medía 55–65 KB: crece con cada función. Además el Worker serializa el catálogo en cada SSR.

Arreglo: enviar al cliente solo los espacios de nombres de cada zona (`pick` de los mensajes en un `NextIntlClientProvider` por grupo de rutas: landing, público de institución, aplicación, administración, consola). 336 componentes de cliente usan `useTranslations`, así que hace falta un mapa zona → espacios de nombres y una prueba que falle si un componente usa uno que su zona no envía. Estimado: landing y `/login` de ~100 KB a 10–20 KB con gzip.

### 5.2 Cada salto al backend cuesta 230–460 ms

Con el Worker en GYE y el backend en Alemania, una respuesta que no toca el backend tarda 60–90 ms y una que sí lo toca 230–460 ms. Es el piso de cada `useApiQuery`, de cada mutación y de cada SSR con sesión (`/me` no se cachea). Mover el Worker (hint) ya no arregla nada: con una sola ronda por petición el salto largo se paga igual. Solo la fase 4 lo baja: backend en el este de EE. UU. (RTT estimado desde Ecuador 60–80 ms, sin medir).

### 5.3 Menores

- `getAuthMethods` usa `cache: 'no-store'`: `/login` paga un salto al backend en cada carga (0,35–0,42 s frente a 0,20–0,29 s de la portada). Con `revalidate: 60` quedaría como la portada.
- Ruta fría (caché del colo caducada a los 60 s): 1,07 s en `testing…/` y una muestra de 3,86 s en el apex. La fase 2b (`tagCache` + `cachePurge`) permitiría alargar `revalidate` de tenant, tema y portada.
- `experimental.staleTimes.dynamic` no está definido: volver a una página ya visitada repite el SSR. Valorar 30 s (riesgo: `initialData` viejo).
- El cliente ya está cuidado: `staleTime` 30 s por defecto, `initialData` en 75 sitios, 129 cargas diferidas, sondeo de avisos cada 60 s en pausa con la pestaña oculta.

## 6. ¿Vale la pena el streaming? Medida de rondas con sesión (2026-11-19, local)

> [!abstract] Resumen
> **El streaming con `<Suspense>` (fase 3, punto 6) no ganaría nada hoy.** En las páginas de una ronda, el shell necesita `/me` y los datos llegan a la vez que `/me`: no hay nada que adelantar. En las de dos o tres rondas, la causa es una espera en serie que se quita **aplanando** (el patrón `requireSession(path, load)` que ya existe), y eso entrega el contenido en la primera ronda sin el retraso de ~300 ms de un *fallback* ([[0029-feedback-de-navegacion-sin-loading-tsx]]). No se cambió código.

**Método.** `next build` + `next start` (puerto 3100), backend y Postgres aislados en Docker (`docker compose -p avperf`, puertos 18080 y 55432), datos del seed y un proxy Node entre ambos que **retrasa 300 ms cada llamada** (lo que cuesta un salto en producción, §5.2) y registra cuándo empieza y termina cada una. Con `curl` y la cookie de sesión se cuenta el SSR; con el navegador (Performance API), las consultas del cliente tras hidratar. Segunda pasada de cada página (caché de tenant, tema y mantenimiento caliente).

### 6.1 SSR: rondas en serie al backend antes del primer byte

Layout y página **sí corren en paralelo** (`/courses`: `/me` y las cuatro lecturas salen en el mismo milisegundo). Una ronda ≈ 330–360 ms; cada ronda de más suma ~320 ms.

| Rondas | Páginas | Causa |
|---|---|---|
| 1 | `/courses`, ficha del curso, aula (`/learn`), `/calendar`, `/notifications`, `/profile` y sus pestañas de notas y certificados, `/design`, `/admin/users`, `categories`, `cohorts`, `periods`, `certificates`, `domains`, `backups` | Ya aplanadas, o el SSR solo pide `/me` |
| 2 | Panel `/` con sesión (`/me` → `me/courses`) | `Dashboard` espera a `/me` antes de pedir |
| 2 | `/admin/settings`, `theme`, `site`, `roles`, `billing`, `income`, `membership`, `grading`, `maintenance`, `sign-in`, `withdrawals` y `/profile/membership` | `await getTranslations()` **antes** de `requireCapability(…, load)`: `i18n/request.ts` espera a `/me` y la carga adelantada arranca tarde (causa leída en `/admin/settings`; en las demás, inferida por el mismo patrón de rondas) |
| 2 | Docente: `/courses/{id}/grades`, `groups`, `questions`, `certificates`, `community/moderation` | `requireSession(path)` sin `load` y después las lecturas (leído en `groups`; inferido en el resto) |
| 3 | Estudiante: `/courses/{id}/grades` (`/me` → `access` + ficha → `gradebook/me`) | Dos esperas en serie |

Sin medir (necesitan datos que el seed no trae): unidad, tarea, intento de cuestionario, SCORM, temas del foro, `/admin/users/{id}`, `/admin/cohorts/{id}`, `/meet`, `/pagar`.

### 6.2 Cliente: una ronda más después de hidratar

| Página | Consultas tras hidratar |
|---|---|
| Ficha del curso | `material`, `progress`, `calendar/upcoming`, `groups/mine`, `calendar` a la vez; después `certificate/me` (otra ronda) |
| Aula | `material` y `progress` a la vez; después `progress/complete` y otra vez `progress` |
| `/notifications` | `notifications?limit=20` y `unread-count` **dos veces** |
| `/profile` | `gamification/me/badges`, `auth/me/identities` |
| `/profile/grades` | `me/grades` |

El contenido principal de la ficha y del aula llega en esa segunda ronda (un salto más, y en producción además la descarga y la hidratación del JS). Pedir esos datos en el servidor, a la vez que `/me`, y sembrarlos como `initialData` los pondría en el primer HTML.

### 6.3 Conclusión y límites

- **Aplanar gana donde el streaming no:** 18 páginas medidas tienen rondas de más; aplanarlas quita una (230–460 ms en producción), y dos en las notas del estudiante.
- **El streaming solo serviría** si alguna lectura tardara en el backend bastante más que `/me`. En local todas tardan 10–100 ms; **en producción no está medido** (sin `pg_stat_statements` ni usuario de prueba). Si aparece una lectura lenta (libro de notas de un curso grande, material de un curso largo), ahí sí cabe un `<Suspense>` acotado a ese bloque.
- Las cifras son de rondas, no de producción: el retraso es fijo y el seed es mínimo.

### 6.4 Después de aplanar (2026-11-19, mismo método)

Decisión y lista completa en [[0133-la-guardia-primero-sin-rondas-en-serie]]. Código en el árbol de trabajo de `claude/site-speed-streaming-e6598f`, sin confirmar ni desplegar.

| Página | Usuario | Antes | Después |
|---|---|---|---|
| Panel `/` | estudiante, docente, administrador | 2 rondas, ≈ 650 ms | 1 ronda, 335–348 ms |
| `/admin/settings`, `theme`, `site`, `roles`, `billing`, `income`, `membership`, `grading`, `maintenance`, `sign-in`, `withdrawals` | administrador | 2 rondas, ≈ 640–670 ms | 1 ronda, 322–343 ms |
| `/profile/membership` | estudiante | 2 rondas | 1 ronda, 343 ms |
| `/courses/{id}/grades` | docente | 2 rondas | 1 ronda, 345 ms |
| `/courses/{id}/groups`, `questions`, `certificates`, `community/moderation` | docente | 2 rondas | 1 ronda, 330–347 ms |
| `/courses/{id}/community/search` | estudiante, docente | sin medir | 1 ronda, 345–347 ms |
| `/courses/{id}/grades` | estudiante | 3 rondas, ≈ 970–1005 ms | 2 rondas, 663 ms |

- Todas respondieron 200 (y `groups` 404 para el estudiante, como antes).
- **Aplanadas sin medir** (el seed no las alcanza o son de la consola): `admin/users/[id]`, `assignments/[itemId]`, el intento de cuestionario, `community/[topicId]`, las tres de `community/activities` y `console/tenants`.
- La ronda que le queda al estudiante en sus notas es `gradebook/me`, que hoy solo se pide cuando el acceso dice que no califica.

Relacionado: [[0018-frontend-bff-cloudflare]] · [[0010-frontend-accesibilidad-presupuesto]] · [[infra-produccion]] · [[estado-actual]]
