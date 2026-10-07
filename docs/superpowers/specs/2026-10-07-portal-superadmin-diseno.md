# Portal superadmin separado — Diseño

Fecha: 2026-10-07 · Estado: aprobado en conversación · Specs previos: `2026-10-06-base-plataforma-multitenant-diseno.md` (backend), `2026-10-06-frontend-base-diseno.md` (frontend) · ADR: [[0021-produccion-ct103-aulasvirtualescloud]], [[0022-portal-superadmin-separado]]

## 1. Objetivo y alcance

Un portal exclusivo para superadmins de plataforma, con su propio frontend (Cloudflare Workers) y su propio backend (segundo proceso), desde el que se configuran las API keys y ajustes de plataforma sin editar el `.env` por SSH. La primera pieza configurable es **Cloudflare R2** (almacenamiento de assets).

**Éxito:** (1) el superadmin cambia las credenciales de R2 desde el navegador y la app pública las usa en menos de ~1 minuto, sin reinicios; (2) `/api/platform/**` y el login de plataforma dejan de estar accesibles desde el host público `api.`; (3) el portal solo es alcanzable tras Cloudflare Access + login de plataforma.

**Entra:**
- Perfil `platform` del backend (segundo proceso, mismo jar, misma BD) en `admin-api.aulasvirtuales.cloud`.
- Frontend con modo de build `APP_MODE=admin` → Worker `aulasvirtuales-admin` en `admin.aulasvirtuales.cloud`.
- Mover al portal la consola de plataforma actual (tenants, temas, design).
- Mecanismo genérico de ajustes (registro de claves tipadas, secretos cifrados, versión, auditoría) y la pantalla **Ajustes → Almacenamiento (R2)** con *Probar conexión* y *Preparar bucket* (CORS).
- Recarga en caliente del almacenamiento en la app pública.
- Despliegue: segundo servicio en el compose, Caddy, DNS, Cloudflare Access, service token.

**No entra (v1):** SMTP / `EmailSender` real, rotación de la clave JWT u otros secretos, 2FA TOTP, múltiples buckets, `STORAGE_ORIGINS` dinámico en la CSP del Worker público (ver §6.6), roles de plataforma distintos de `PLATFORM_ADMIN`, CI/CD.

## 2. Decisiones

| Decisión | Elección | Alternativas descartadas |
|---|---|---|
| Backend del portal | **segundo proceso**, mismo código, perfil `platform`, misma BD | mismo proceso con otro host; servicio independiente |
| Aplicar cambios | **recarga en caliente** (caché ≤30 s + cliente S3 reconstruible) | solo al arrancar; botón que reinicia contenedores |
| Alcance v1 | mover consola actual + Ajustes | solo Ajustes; solo R2 |
| Acceso | **Cloudflare Access + login de plataforma** | solo login; login + TOTP |
| Ajustes v1 | **solo R2 + framework** | + SMTP; + JWT |
| Frontend | **mismo código, segundo build** (`APP_MODE=admin`) | app nueva con paquete compartido |

## 3. Arquitectura

```
Navegador ──Access──▶ admin.aulasvirtuales.cloud (Worker aulasvirtuales-admin, BFF)
                          │  service token de Access + X-Proxy-Token
                          ▼
                      admin-api.aulasvirtuales.cloud ──Access──▶ Caddy ──▶ platform-app (perfil platform)
                                                                              │ escribe platform_setting / platform_audit
                                                                              ▼
Navegador ──▶ aulasvirtuales.cloud / <tenant>.… (Worker público) ──▶ api.… ──▶ Caddy ──▶ app (público)
                                                                              │ lee platform_setting (caché ≤30 s)
                                                                              ▼
                                                                         Postgres 17 (misma BD) · Cloudflare R2
```

### 3.1 Dos procesos, un jar

| | `app` (público) | `platform-app` (nuevo) |
|---|---|---|
| Host por Caddy | `api.<dominio>` | `admin-api.<dominio>` |
| `app.tenancy.platform-hosts` | `aulasvirtuales.cloud,www…` (registro público de instituciones) | `admin.aulasvirtuales.cloud` |
| `/api/platform/**` y login de plataforma | **desactivados** (`app.platform.admin-api-enabled=false`) | activos (`true`) |
| Flyway | sí (único que migra) | no (`spring.flyway.enabled=false`); arranca tras `app` sano |
| Réplicas | 2 | 1 |
| `PROXY_TOKEN` | `PROXY_TOKEN` | `ADMIN_PROXY_TOKEN` (distinto) |

Ambos comparten: BD y rol de runtime, `AUTH_ISSUER`/clave JWT, `SETTINGS_MASTER_KEY`.

- `app.platform.admin-api-enabled` gobierna: la regla `/api/platform/**` de `SecurityConfig`, el registro de los controladores `PlatformTenantController`/`PlatformThemeController`/nuevos de ajustes, y que `POST /api/auth/login` acepte `platform_user` (en `app` solo autentica usuarios de tenant).
- `PlatformBootstrap` (primer admin) solo corre con `admin-api-enabled=true`.
- Un token de acceso de plataforma (`kind=platform`) no sirve en `app`: el filtro de autenticación lo rechaza cuando el flag está apagado.
- `platform-app` expone `GET /actuator/health/*` para el healthcheck de compose.

### 3.2 Frontend: segundo build

- Variable de build `APP_MODE` ∈ {`public` (por defecto), `admin`}; la leen `next.config.ts`, `proxy.ts` y el script de presupuesto de bundle.
- `public`: `proxy.ts` responde 404 a `/platform/console/**` y a `/platform/login`; se conservan `/platform/register`, `/register`, `/login`, rutas de tenant y `/theme.css`.
- `admin`: solo `/platform/login`, `/platform/console/**`, `/theme.css` y `/api/health`; cualquier otra ruta redirige a `/platform/login`; `/` redirige a `/platform/console`. `isPlatformHost` se evalúa contra `ADMIN_HOST`.
- Salida: `wrangler.admin.jsonc` (nombre `aulasvirtuales-admin`, sin rutas wildcard; dominio personalizado `admin.aulasvirtuales.cloud`), `open-next.admin.config.ts` y scripts `cf:build:admin` / `cf:deploy:admin`. Secretos del Worker admin: `API_BASE_URL=https://admin-api.aulasvirtuales.cloud`, `BFF_PROXY_TOKEN`, `CF_ACCESS_CLIENT_ID`, `CF_ACCESS_CLIENT_SECRET`.
- El BFF añade `CF-Access-Client-Id` / `CF-Access-Client-Secret` a las llamadas a la API cuando están definidos (no-op en el Worker público).
- El parche de pnpm de OpenNext (`frontend/patches/`) aplica a ambos builds.

## 4. Backend: ajustes de plataforma

### 4.1 Datos (migración `V8__platform_settings.sql`, tablas globales sin RLS)

```
platform_setting(
  key            text primary key,           -- p. ej. 'storage.r2.secret_key'
  value_plain    text,                       -- valores no secretos
  value_cipher   bytea,                      -- AES-GCM (nonce 12 B || ciphertext+tag); secretos
  version        bigint not null default 1,  -- se incrementa en cada cambio de la fila
  updated_by     uuid references platform_user(id),
  updated_at     timestamptz not null default now(),
  check (value_plain is null or value_cipher is null)
)
platform_setting_version(id smallint primary key check (id = 1), version bigint not null)  -- contador global
platform_audit(
  id uuid primary key, at timestamptz not null default now(),
  actor uuid not null references platform_user(id),
  action text not null,                      -- 'setting.update', 'setting.clear', 'storage.test', 'storage.prepare_bucket'
  key text, detail jsonb                     -- nunca valores; solo claves y resultado
)
```

Permisos del rol de runtime: `SELECT/INSERT/UPDATE/DELETE` en `platform_setting` y `platform_setting_version` (solo `platform-app` escribe), `INSERT/SELECT` en `platform_audit`.

### 4.2 Módulo `platform` (paquete `cloud.aulasvirtuales.lms.platform`)

- `SettingKey` (registro): `storage.r2.endpoint`, `storage.r2.region`, `storage.r2.bucket`, `storage.r2.access_key` (secreto), `storage.r2.secret_key` (secreto), `storage.r2.public_base_url`. Cada clave declara tipo (`URL`, `STRING`, `SECRET`), obligatoriedad, validador (URL https; bucket `[a-z0-9-]{3,63}`; región no vacía) y etiqueta/ayuda i18n.
- `SettingsCipher`: AES-256-GCM con `SETTINGS_MASTER_KEY` (32 B en base64). Obligatoria con `admin-api-enabled=true` o si existen secretos en BD; si falta y no hay secretos, `app` arranca con los valores de entorno. Nonce aleatorio por valor; AAD = clave del ajuste (impide mover un secreto entre claves).
- `PlatformSettingService`: `effective(key)` (BD si existe, si no el entorno), `update(Map)`, `clear(key)`. Cada escritura valida, cifra si es secreto, incrementa la versión de la fila y el contador global y escribe auditoría, en una transacción.
- `RuntimeSettings` (en `app`): caché inmutable `Snapshot(globalVersion, Map)` recargada como máximo cada 30 s consultando `platform_setting_version`; recarga completa solo si la versión cambió.
- Lo cargado desde BD **sobrescribe** `app.storage.*` del entorno clave a clave; el entorno es el respaldo (permite arrancar sin portal).

### 4.3 Almacenamiento dinámico (módulo `storage`)

- `S3Config` deja de crear `S3Client`/`S3Presigner` singleton. Pasa a `S3Clients` (holder con `AtomicReference<Clients>`) que se reconstruye cuando cambia la versión global o cualquier clave `storage.*`. El cliente anterior se cierra tras 60 s de gracia para no cortar operaciones en vuelo.
- `StorageProperties` (record estático) se sustituye por `StorageConfig effective()` derivado de `RuntimeSettings` + entorno: endpoint, región, bucket, claves, `pathStyle`, `publicBaseUrl`, `maxUploadBytes`, `conditionalPut`.
- `S3ObjectStorage`, `AssetService` y `BucketInitializer` leen `StorageConfig` en cada operación (no cachean bucket ni endpoint). `BucketInitializer` se vuelve a disparar al cambiar la configuración.
- Para R2: región `auto`, `pathStyle=true`; `conditionalPut` se mantiene (R2 admite `If-None-Match: *`).
- Credenciales ausentes → las subidas responden `503 STORAGE_NOT_CONFIGURED` en lugar del error de cadena de credenciales de AWS.

### 4.4 API del portal (`platform-app`, `hasAuthority('PLATFORM_ADMIN')`)

```
GET  /api/platform/settings                     → claves con metadatos; secretos como {set:true, last4}
PUT  /api/platform/settings/storage             → actualiza storage.r2.* (parcial; secreto omitido = sin cambio)
POST /api/platform/settings/storage/test        → valores propuestos opcionales; round trip PUT/GET/DELETE
POST /api/platform/settings/storage/prepare     → aplica CORS al bucket (orígenes https://<dominio-base> y https://*.<dominio-base>; métodos PUT,GET,HEAD; cabeceras content-type, if-none-match, x-amz-*)
GET  /api/platform/settings/storage/origins     → valor exacto de STORAGE_ORIGINS para el Worker público
GET  /api/platform/audit?limit=                 → últimas entradas
```

- `test` usa los valores propuestos si llegan, si no los efectivos; objeto `_platform_healthcheck/<uuid>`; devuelve `{ok, step, message, elapsedMs}` (pasos `connect`, `put`, `get`, `delete`); los mensajes no incluyen credenciales.
- Mutaciones y pruebas escriben `platform_audit`.
- Rate limit existente por IP, con 10 req/min en `test` y `prepare`.

## 5. Frontend del portal

- Rutas bajo el layout de consola existente: `/platform/console` (resumen), `tenants`, `themes`, `design` (movidas sin cambios funcionales), **`settings/storage`** (nueva) y `audit` (lista simple).
- `settings/storage`: formulario con los 6 campos, secretos enmascarados (`••••1234`) con acción "Reemplazar"; botones **Probar conexión** (pasos y tiempos), **Guardar**, **Preparar bucket**; tarjeta "Configuración del Worker público" con el valor de `STORAGE_ORIGINS` y la instrucción de aplicarlo (copiar al portapapeles).
- i18n es/en; componentes del design system existente; sin dependencias nuevas.
- Presupuesto de bundle ≤300 KB por ruta (ADR-0010) en ambos modos; WCAG 2.2 AA (axe).

## 6. Despliegue y operación

1. **Infra** (`infra/docker-compose.api.yml`): servicio `platform-app` (misma imagen, `SPRING_PROFILES_ACTIVE=prod,platform`, `ADMIN_PROXY_TOKEN`, `SETTINGS_MASTER_KEY`, `depends_on: app healthy`, `MaxRAMPercentage` bajo); `Caddyfile.api` añade el bloque `admin-api.{$APP_BASE_DOMAIN}` hacia `platform-app` con el mismo filtrado de `/internal`.
2. **DNS** (Cloudflare, nube naranja): `admin-api` → A `188.40.169.110`; `admin` lo crea el dominio personalizado del Worker.
3. **Access:** dos aplicaciones (`admin.` y `admin-api.`) en el team `kiwikoders`, política ALLOW por correo del equipo; un service token (política *Service Auth*) para `admin-api.`, usado solo por el Worker admin.
4. **Workers:** crear `aulasvirtuales-admin`. El Worker público (`*.aulasvirtuales.cloud/*`) no captura `admin.` porque el dominio personalizado tiene prioridad; se añade además la ruta sin Worker `admin-api.`.
5. **Orden de corte:** (a) desplegar `platform-app` y el portal con ajustes; (b) verificar login, ajustes y tenants/temas en el portal; (c) cargar R2 en el portal y verificar la recarga en `app`; (d) solo entonces poner `admin-api-enabled=false` en `app`, desplegar el Worker público con `APP_MODE=public` y comprobar que `/api/platform/**` en `api.` no responde.
6. **Limitación `STORAGE_ORIGINS`:** la CSP del Worker público la fija una variable del Worker; tras configurar R2 hay que fijar `STORAGE_ORIGINS` (endpoint de R2 y dominio público) una vez en `wrangler.jsonc`. El portal muestra el valor. Dinamizarlo queda fuera de v1.
7. **Memoria:** ADR 0022, `infra-produccion.md`, `estado-actual.md`, aprendizajes.

## 7. Seguridad

- Dos barreras en el portal: Access (red) y login de plataforma (JWT RS256, rate limit existente).
- Secretos: nunca salen de la API (solo `set`/`last4`); cifrados en reposo; la clave maestra solo en el `.env` (600) del servidor; no aparecen en logs ni auditoría.
- `app` pública no expone ninguna ruta de plataforma ni acepta tokens `kind=platform`.
- Tokens de proxy separados (`PROXY_TOKEN` ≠ `ADMIN_PROXY_TOKEN`): comprometer el Worker público no autoriza hosts de plataforma.
- Rotación de la clave maestra: comando de operación documentado (re-cifrado de `platform_setting`); sin UI en v1.

## 8. Pruebas

- **Backend** (Testcontainers Postgres 17 + MinIO como sustituto de R2): `SettingsCipher` (round trip; AAD distinto falla; clave errónea falla); `PlatformSettingService` (validación, versión, actualización parcial, auditoría sin valores); `RuntimeSettings` (caché 30 s, invalidación por versión, BD sobrescribe entorno); `S3Clients` (reconstrucción al cambiar la versión, cierre diferido); endpoints (`test` éxito y fallo por paso, `prepare` CORS, secretos enmascarados, 403 sin `PLATFORM_ADMIN`); `app` con `admin-api-enabled=false` (404 en `/api/platform/**`, login de plataforma rechazado, token `kind=platform` rechazado); `platform-app` sin Flyway.
- **Frontend:** Vitest + axe para `settings/storage` y `audit`; pruebas de `proxy.ts` por modo (`public` bloquea la consola, `admin` bloquea las rutas de tenant); E2E Playwright del portal en modo admin (login, guardar ajustes, probar conexión contra MinIO).
- **Smoke de despliegue** (`infra/smoke.sh`): `admin-api.` sin Access queda bloqueado; `/api/platform/tenants` en `api.` no responde; salud de ambos procesos.

## 9. Riesgos y mitigaciones

| Riesgo | Mitigación |
|---|---|
| Cortar `/api/platform/**` antes de que el portal funcione deja sin consola | Orden de corte §6.5; el flag se apaga al final |
| Clave maestra perdida → secretos irrecuperables | Respaldo del `.env`; los valores de R2 se pueden volver a introducir (el entorno es respaldo) |
| La recarga deja operaciones S3 en vuelo sin cliente | Cierre diferido de 60 s del cliente anterior |
| Disco del CT (20 GB) con dos procesos Java | `platform-app` con 1 réplica y `MaxRAMPercentage` bajo; ampliar disco antes de datos reales (backlog) |
| Access mal configurado deja el portal solo con login | El smoke de despliegue lo comprueba; documentado en la guía |
