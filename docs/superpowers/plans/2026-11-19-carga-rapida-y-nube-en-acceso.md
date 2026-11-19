# Carga rápida y nube en el acceso: plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** que la portada y el acceso de una institución no paguen la caducidad de 60 s de la caché, y que el landing y las pantallas de acceso muestren la nube centrada cuando algo tarda más de 400 ms.

**Architecture:** la caché incremental de OpenNext pasa de `withRegionalCache` sobre un almacén nulo a un almacén propio sobre la Cache API del centro de datos, que conserva cada entrada 24 h; Next la marca caducada con su `revalidate`, la sirve y la refresca en segundo plano. `NavigationFeedback` gana un indicador «nube» que usan el landing y `AuthLayout`.

**Tech Stack:** Next 16.4, `@opennextjs/cloudflare` 1.20, React 19, Tailwind v4, Vitest.

**Spec:** `docs/superpowers/specs/2026-11-19-carga-rapida-y-nube-en-acceso-diseno.md`

**Ejecución:** en esta sesión, por orden; el dueño dijo «constrúyelo».

## Global Constraints

- Solo frontend. Sin migración. Sin `node:*` en `src` (regla de eslint).
- Copia guardada: 24 h (`86 400` s). El mantenimiento (`/api/public/site/maintenance`) conserva su `revalidate` exacto.
- La nube aparece a los 400 ms (`NAV_DELAYS.bar`), nunca antes. Dentro del sistema no cambia nada.
- `zones.test.ts` y el presupuesto de bundle siguen en verde.

## Review Focus

- Una entrada sin `revalidate` (p. ej. `unstable_cache`) se guarda igualmente 24 h y se devuelve.
- Una clave con segmentos `.` o `..` no se guarda ni se lee (no debe resolver a la URL de otra entrada).
- Un fallo de la Cache API (lectura o escritura) no rompe la petición: se comporta como un fallo de caché.
- Volver atrás con el navegador a una página que quedó con la nube puesta (bfcache) la muestra sin nube.
- «Reducir movimiento»: la nube no se anima.

---

### Task 1: almacén con copia de 24 h

**Files:** Modify `frontend/open-next-cache-store.ts`, `frontend/open-next.config.ts` · Test `frontend/src/lib/cache/colo-cache.test.ts` · Create `frontend/src/lib/cache/colo-cache.ts`

**Interfaces — Produces:**
- `STALE_TTL_SECONDS = 86_400`
- `ttlSeconds(value: unknown): number` — `revalidate` de la entrada si su `data.url` termina en `/api/public/site/maintenance` (60 si falta); si no, `STALE_TTL_SECONDS`.
- `cacheUrl(buildId: string, key: string, cacheType?: string): string | null` — `http://cache.local/<buildId>/<key>.<cacheType ?? 'cache'>` con cada segmento codificado; `null` si algún segmento es `.` o `..`.
- `createColoCache(open: () => Promise<Cache>, buildId: () => string)` → `{ name: 'cf-colo-swr', get(key, cacheType), set(key, value, cacheType), delete(key) }`; `get` devuelve `{ value, lastModified } | null`.

- [ ] Prueba que falla: `set` escribe con `cache-control: max-age=86400`; con la URL de mantenimiento y `revalidate: 60`, `max-age=60`; `get` devuelve lo guardado con su `lastModified`; clave con `..` no escribe; `match` o `put` que lanzan devuelven `null` / no propagan.
- [ ] Implementar `colo-cache.ts`; `open-next-cache-store.ts` exporta `createColoCache(() => caches.open('incremental-cache'), () => process.env.OPEN_NEXT_BUILD_ID ?? 'no-build-id')`; `open-next.config.ts` lo usa directamente como `incrementalCache`.
- [ ] `pnpm vitest run src/lib/cache` en verde; `pnpm cf:build` compila.

### Task 2: nube de carga

**Files:** Create `frontend/src/components/app/cloud-loader.tsx` · Modify `navigation-feedback.tsx`, `auth-navigation.tsx`, `src/styles/tailwind.css`, `src/lib/nav/pending.ts`, `src/components/landing/landing-page.tsx`, `src/components/landing/institution-finder.tsx`, `src/components/auth/provider-buttons.tsx` · Test `navigation-feedback.test.tsx`, `src/lib/nav/pending.test.ts`

**Interfaces — Produces:**
- `CloudLoader({ label }: { label: string })`: velo fijo a pantalla completa, `CloudMark` centrada con `animate-cloud-float motion-reduce:animate-none`, `data-testid="nav-cloud"`, `<span role="status" class="sr-only">`.
- `NavigationFeedback` gana `indicator?: 'bar' | 'cloud'` (por defecto `'bar'`). Con `'cloud'` no pinta la barra: pinta `CloudLoader` a los 400 ms.
- `AuthNavigation` usa `indicator="cloud"`; el landing envuelve su contenido en `AuthNavigation`.
- `leavePage(): void` en `pending.ts`: marca una navegación completa en curso (`beginNavigation`) y la libera en `pageshow` con `persisted` (vuelta por bfcache). La llaman `InstitutionFinder` antes de `location.assign` y los enlaces de Google y Microsoft.

- [ ] Pruebas que fallan: con `indicator="cloud"` no hay `nav-progress` y `nav-cloud` aparece a los 400 ms y no a los 399; sin `indicator` sigue la barra; `leavePage` deja `usePendingNavigation` en verdadero y un `pageshow` con `persisted: true` lo vuelve a falso.
- [ ] Implementar; keyframes `cloud-float` en `tailwind.css` (`--animate-cloud-float`).
- [ ] Vitest del directorio, `zones.test.ts`, eslint y `tsc` en verde.

### Task 3: verificación y cierre

- [ ] `pnpm vitest run`, `pnpm eslint .`, `pnpm tsc --noEmit`, `pnpm build` (presupuesto).
- [ ] Vista previa local: landing y acceso; la nube aparece al forzar una navegación lenta y no en una rápida.
- [ ] ADR-0130, `estado-actual`, `aprendizajes`, `00-index`.
- [ ] La medida de la copia de 24 h solo es real en producción (Cache API del centro de datos): repetir la tabla de la spec tras desplegar.
