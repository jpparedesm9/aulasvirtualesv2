---
tipo: tarea
estado: parcial
fecha: 2026-10-09
tags: [tarea, portada, mantenimiento, despliegue, produccion, v9]
---

# Cierre de la portada editable y el modo mantenimiento (pendiente en local)

La funcionalidad está **implementada, revisada y fusionada en `main`** (2026-10-09). Falta lo que exige acceso a producción, un navegador real o una decisión del propietario. Esta nota es el guion para retomarlo con un agente en la máquina local. Contexto: [[0030-portada-por-bloques-json-validado]] · [[0031-modo-mantenimiento-por-institucion]] · [[estado-actual]] · [[backlog]] · despliegue `docs/deploy.md` §11 · spec `docs/superpowers/specs/2026-10-09-portada-editable-y-mantenimiento-diseno.md` (sección «Enmiendas durante la ejecución») · plan `docs/superpowers/plans/2026-10-09-portada-y-mantenimiento.md`.

## 1. Diagnóstico de V9 en producción (PRIORIDAD ALTA, antes de desplegar nada)
La revisión final encontró en el relleno de V14 una consulta sin filtro por institución: con el rol de migración **superusuario** (`aulas` en el CT 103, ver [[infra-produccion]]) se salta la seguridad por filas y toma el primer rol/nodo de *cualquier* institución. Se corrigió V14 (aún no aplicada). **V9 (`V9__catalog_enrollment_backup.sql`, ~l.213/215), ya aplicada en producción, tiene el mismo patrón y no se tocó.**
- [x] Ejecutar en producción, como propietario y **solo lectura**, las dos consultas de `docs/deploy.md` §11.2 punto 4: (a) filas de `role_capability` cuyo `tenant_id` no coincide con el de su rol; (b) instituciones cuyo rol administrador no tiene las capacidades que V9 debía darle. **Hecho 2026-10-09:** 0 filas cruzadas por rol, 0 por nodo y ninguna capacidad faltante; en producción solo hay una institución (`testing`).
- [x] Si salen filas: decidir con el propietario una **migración correctiva nueva** (V16 o la siguiente libre; nunca editar V9) que repare permisos y borre las filas cruzadas. Hacer antes `pg_dump` y probarla sobre una copia. *No aplica: no salieron filas.*
- [x] Si no salen filas: anotarlo aquí y en [[estado-actual]] y cerrar el punto. **Cerrado.**

## 2. Desplegar (decisión del propietario; no se hizo desde la sesión en la nube)
Pasos completos en `docs/deploy.md` §11. Resumen:
- [x] Respaldo previo (`pg_dump` en `/root/backups/`), igual que en V9/V11/V12. `pre-v13-2026-10-09-1949.dump` en el CT 103.
- [x] Probar **V14 y V15** (y V13) sobre una copia de la base de producción **(hecho: aplicaron sin errores; `aulas_app` con DML sobre `site_home` y `site_maintenance`)**. V14 crea `site_home`, `site_home_revision`, `site_maintenance`, capacidades y el propósito `SITE_IMAGE`; V15 quita la FK de `platform_audit.actor`. Comprobar que `aulas_app` recibe DML por las *default privileges* (cuidado con `rolsuper`, §9.1/§10).
- [x] Orden (**hecho 2026-10-09**: Flyway 12 → 15; Workers `aulasvirtuales-frontend` ad573baf y `aulasvirtuales-admin` c0839efc): backend (`app` ×2, `platform-app`) → Worker `aulasvirtuales-frontend` → Worker `aulasvirtuales-admin` (con `CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83`; wrangler tiene dos cuentas). **Sin variables de entorno nuevas.**
- [ ] **(propietario)** Avisar a las instituciones (hoy solo `testing`): **`/` deja de redirigir a `/login`** y muestra la portada por defecto (héroe con el nombre y «Ingresar»).
- [x] Verificar que la copia de V14 corregida da a *cada* administrador existente las tres capacidades (`tenant:site:manage`, `tenant:maintenance:manage`, `tenant:maintenance:bypass`). **Hecho:** 1 fila de cada una sobre la copia de producción.

## 3. Humo posterior al despliegue
- [x] Como visitante, `/` de una institución de prueba muestra la portada por defecto; `/login` sigue funcionando. **Hecho en producción (`testing`):** héroe con «Ingresar», `/login` 200, `/maintenance` redirige a `/` con el modo apagado, `/admin/site` pide sesión.
- [ ] **(propietario, requiere sesión de administrador)** Como administrador: `/admin/site` → aplicar plantilla, editar, ver «Guardado», **Publicar**; el visitante ve el cambio (≤ 60 s de caché del BFF, o inmediato tras publicar por la invalidación).
- [ ] **(propietario)** Subir una imagen (R2: objetos `SITE_IMAGE` públicos bajo `t/<tenant>/pub/…`; mismas necesidades de URL pública y CORS que los activos de marca) y verla en el editor y en la página pública.
- [ ] **(propietario)** Modo mantenimiento en una institución de prueba: pantalla `/maintenance` para visitantes y alumnos, API 503 con `Retry-After`, el administrador sigue entrando y ve la franja; apagarlo.
- [ ] **(propietario)** Retención de plataforma desde la consola: la institución no puede levantarla; los visitantes ven el mensaje de la plataforma.

## 4. Verificación que no se pudo hacer en la nube
- [ ] **(propietario)** **Mirar el editor en un navegador real** (escritorio y móvil): arrastre de bloques, vista previa escalada (texto pequeño en la columna estrecha), anillo de foco a escala pequeña, hoja inferior móvil que puede tapar los últimos bloques, lectores de pantalla.
- [x] Comprobar en **Cloudflare Workers** si la caché de datos del BFF **(respuesta: `open-next.config.ts` no define caché incremental, así que `revalidate: 60` vive en la memoria de cada isolate y `revalidateTag` es no-op; los cambios publicados pueden tardar hasta 60 s en verse. Para invalidar de verdad haría falta una caché incremental en R2/KV: queda en el backlog)**: (`revalidate: 60`, etiquetas `site:`/`tenant:`/`theme:`) existe y se invalida con `revalidateTag`; si no, cada página hace una llamada extra de mantenimiento (barata) y los cambios tardan hasta 60 s.
- [x] Repetir las compuertas completas sobre `main` ya fusionado **(hecho 2026-10-09 en HEAD 86be383: backend 891, Vitest 1893, bundle máx. 291 KB, `/tenant/admin/site` 287 KB, fixtures 77 idénticos, E2E 26 passed)** (en la nube solo se repitió lo enfocado tras el último commit de documentación): backend `./mvnw verify` (891 tests la última vez), frontend `eslint`, `tsc`, `vitest` (1893), `next build && node scripts/check-bundle.mjs` (máx. 291 KB; `/tenant/admin/site` 287 KB; límite 300), `npm run check:fixtures`, E2E completo (26). Guía de arranque del entorno E2E en `frontend/README.md` (sección «E2E»); necesita Node ≥ 24 para `pnpm` (en la nube se usó Node 22 con `npx`).

## 5. Deudas conocidas (todas en [[backlog]], sección «Deudas menores de portada y mantenimiento»)
No bloquean. Las de más valor, en orden sugerido:
1. Límite de peticiones por IP en `/api/public/site/*` (la spec §8 lo pedía; no se implementó: consultas baratas + caché del BFF; cuidado con falsos positivos tras el BFF/Worker).
2. Tabla de auditoría por institución en vez de usar `platform_audit` (compromiso de V15).
3. `expectedVersion` en publicar, descartar y restaurar; auditoría dentro de la transacción del servicio.
4. Contar `SITE_IMAGE` en cuotas de almacenamiento y barrer activos huérfanos.
5. Página de alta de usuarios por institución y enlace «Crear cuenta» en el bloque de ingreso.
6. 503 real para el HTML de mantenimiento (hoy 200 con `noindex`).
7. Más páginas editables (Acerca de, Contacto) y editor de menús.

## Prompt de arranque para el agente local
> Lee `CLAUDE.md`, `memory/00-index.md`, `memory/context/estado-actual.md` y esta nota (`memory/tasks/0001-cierre-portada-y-mantenimiento.md`). La portada editable y el modo mantenimiento están en `main`. Empieza por el punto 1 (diagnóstico de V9 en producción, solo lectura) y no despliegues nada sin que el propietario lo confirme. Al terminar cada punto marca la casilla, actualiza `estado-actual.md` y `backlog.md`, y crea un ADR si tomas una decisión (próximo número: 0032).
