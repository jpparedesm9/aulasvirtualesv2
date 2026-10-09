---
tipo: adr
estado: aceptada
fecha: 2026-10-09
tags: [decision, mantenimiento, seguridad, frontend, backend, auditoria, cache]
---

# ADR-0031: Modo mantenimiento por institución

## Contexto
Una institución necesita poder cerrarse temporalmente (migraciones, vacaciones, cierre de ciclo) con un mensaje propio por idioma, con programación opcional, dejando entrar a sus administradores y con una respuesta HTTP correcta para clientes y rastreadores. El superadministrador también necesita poder imponerlo. Referencia de Moodle: *maintenance mode* (`memory/knowledge/moodle/`). Spec: `docs/superpowers/specs/2026-10-09-portada-editable-y-mantenimiento-diseno.md` §6; hermana de [[0030-portada-por-bloques-json-validado]].

## Decisión
- **Estado**: una institución está en mantenimiento si `platform_hold` **o** (`enabled` y la hora actual cae en `[starts_at, ends_at)` (inicio incluido, fin excluido; límites abiertos si son nulos)). Tabla `site_maintenance` (V14), título y mensaje por idioma.
- **Quién entra: por permiso, no por IP.** Capacidad `tenant:maintenance:bypass` (por defecto el rol administrador; backfill en V14). Las IP cambian y el BFF/Workers ocultan la IP real. Las sesiones de plataforma también pasan. Gestionar el estado exige `tenant:maintenance:manage`.
- **API: 503 + `Retry-After`** mediante un **filtro de servlet posterior a Spring Security** (solo en la app pública): `application/problem+json` con `code=MAINTENANCE`, título y mensaje localizados, y `Retry-After` = segundos hasta `ends_at` (300 si no hay fin). Estado por institución en caché en memoria de 5 s, invalidada al escribir (con varias instancias, tolerancia máxima de 5 s).
- **Exentos siempre**: `/api/public/**`, `/api/auth/**` (login, refresh, logout, `/me`), actuator, `/.well-known/**`, `/internal/**` y webhooks (`/api/webhooks/**`). El login funciona siempre: quien no tenga `bypass` y entra queda en la pantalla de mantenimiento.
- **Pantalla en HTML**: ruta pública propia **`/maintenance`**, fuera de `(app)`, con `noindex` (`generateMetadata`). `requireSession`/`requireCapability` y la portada `/` redirigen a `/maintenance` cuando la institución está en mantenimiento y el usuario no tiene `bypass` (también los visitantes en `/`); `/maintenance` redirige a `/` si no hay mantenimiento o si el usuario tiene `bypass`. `apiFetch` del cliente convierte un 503 `MAINTENANCE` en una única navegación a `/maintenance`. Quien tiene `bypass` ve una franja fija «Modo mantenimiento activo» con enlace a `/admin/maintenance`.
  - **Limitación aceptada: el HTML responde 200 con `noindex`, no un 503 real** (un componente de servidor de Next no fija el estado y se pidió no tocar el proxy). Se desvió del texto del plan («renderiza la pantalla en lugar de la página»), porque un helper de servidor no puede devolver JSX en lugar de la página y layout y página se renderizan en paralelo. Coste: la URL cambia a `/maintenance` durante el mantenimiento y hay una redirección más.
- **Una sola regla de clave de caché.** El BFF cachea el estado 60 s con la etiqueta `site:${host}`. `getMaintenance(host)` deriva el idioma **internamente** de `next-intl` (`getLocale()`) y **todos** los llamantes usan la misma llamada y la misma clave. Incidente de la ejecución: las guardas llamaban con la clave K0 (solo host) y `/maintenance` con `Accept-Language` (otra clave); tras el inicio o fin programado las dos cachés discrepaban y se producía un **bucle de redirección** `/` ↔ `/maintenance`. Además el mensaje seguía el `Accept-Language` bruto en vez del idioma del usuario.
- **Retención de plataforma** (`platform_hold` + `platform_hold_message`): la fija el superadministrador desde la ficha de la institución (`GET|PUT /api/platform/tenants/{id}/maintenance`); el administrador de la institución **no puede apagarla** y la interfaz se lo indica. **Precedencia de textos**: mientras dure la retención, si la plataforma dejó mensaje, los visitantes ven el título neutro («Estamos en mantenimiento») y **ese mensaje, que sustituye al de la institución** (la plataforma fija el motivo, spec §5); sin mensaje de plataforma se usan los textos de la institución y, si no hay, los neutros. El fin estimado y `Retry-After` solo salen de la ventana propia de la institución cuando es ella la que la tiene activa y su fin está en el futuro; durante una retención no hay fin estimado y `Retry-After` es 300.
- **Respaldos**: `site_maintenance` (y `site_home_revision`) se **excluyen explícitamente** del respaldo y están declaradas en el test de cobertura de tablas: restaurar una copia no debe dejar la institución en mantenimiento.
- **UX de autobloqueo**: un rol personalizado con `manage` pero sin `bypass` podría activar el mantenimiento y dejarse fuera; la pantalla `/admin/maintenance` avisa y exige una **confirmación** que se reinicia al editar. La hora se muestra y se edita en hora local (la insignia programada usa el reloj del navegador).
- **Consultas del frontend fail-open**: si la consulta del estado falla, se trata como «sin mantenimiento» (la API sigue siendo la autoridad con el 503), para que una caída del servicio de estado no cierre toda la institución.
- **Auditoría** en `platform_audit`: `site.maintenance.update`, `site.maintenance.platform_hold`, y de la portada `site.home.publish` y `site.home.restore`; el detalle lleva `tenant=<id>`.
- **V15 (`V15__platform_audit_tenant_actor.sql`): se elimina la FK `platform_audit.actor → platform_user`** para que las personas de una institución (que son `app_user`) puedan quedar auditadas por `settings.recordAudit`. `recentAudit()` sigue mostrando el correo cuando el actor es de plataforma.

## Consecuencias
- Un cierre se activa en un clic, con programación y mensaje por idioma, y los administradores siguen trabajando; la API se comporta bien con clientes y reintentos (`Retry-After`).
- **Trade-off de V15**: las filas de auditoría de usuarios de institución viven en la tabla de plataforma **sin integridad referencial** y `platform_audit` no tiene `tenant_id` (por eso `tenant=<id>` va en el detalle). La alternativa correcta es una **tabla de auditoría por institución** con RLS; queda en [[backlog]].
- El HTML de mantenimiento no es un 503 real: un rastreador ve 200 con `noindex`. Si el SEO de esa pantalla llegara a importar, el cambio es una ruta del proxy que devuelva 503 (reabrir esta decisión; en el backlog).
- Hasta 5 s (caché del backend) más 60 s (caché del BFF) de retraso en que un **cambio manual** de estado se note en todas las instancias; la retención de plataforma o un curso oculto pueden verse hasta 60 s tarde. Los **límites programados** no tienen ese retraso: `/api/public/site/maintenance` devuelve además la ventana cruda (`window: {hold, enabled, startsAt, endsAt}`, fechas nulas si está apagado) y `getMaintenance` recalcula `active` con el reloj actual en cada petición; `serverApi` convierte un 503 `MAINTENANCE` en `redirect('/maintenance')`.
- El 503 lleva `Cache-Control: no-store` explícito. Contrapartida de la ventana cruda: con `showEndsAt=false` la hora de fin real viaja en `window.endsAt` de `/api/public/site/maintenance` (la interfaz la oculta, pero la API ya no impone esa preferencia), porque el frontend la necesita para recalcular `active` con el reloj actual.
- Una restauración de respaldo pone a `NULL` los autores (`created_by`/`published_by`) de las revisiones y de `site_home`, porque los `app_user` se recrean (limitación conocida).

## Alternativas descartadas
- **Lista de IP permitidas**: frágil con IP dinámicas y con los Workers, que ocultan la IP real; el permiso viaja con la sesión.
- **Mantenimiento a nivel de proxy/Cloudflare**: daría un 503 real en el HTML, pero cada institución tendría que configurarse fuera de la aplicación y el administrador no lo gobernaría desde su panel.
- **Renderizar la pantalla en el sitio (sin redirigir)**: descartado por la limitación de los componentes de servidor (ver arriba).
- **Tabla de auditoría por institución en V15**: más limpia, pero ampliaba el alcance; se acepta el atajo y se deja en el backlog.

Relacionado: [[0030-portada-por-bloques-json-validado]] · [[0022-portal-superadmin-separado]] · [[0024-respaldo-nativo-institucion]] · [[0003-permisos-roles-contextos]] · [[0018-frontend-bff-cloudflare]] · [[decisions/README|ADR]]
