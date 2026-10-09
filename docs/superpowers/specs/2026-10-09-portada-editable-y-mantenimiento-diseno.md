# Portada editable de la institución y modo mantenimiento — diseño

Fecha: 2026-10-09 · Estado: diseño aprobado en conversación; spec pendiente de revisión · ADR previstos: [[0030-portada-por-bloques-json-validado]], [[0031-modo-mantenimiento-por-institucion]] · Migración `V14__site_home_maintenance.sql` · Plan: `docs/superpowers/plans/2026-10-09-portada-y-mantenimiento.md` (por escribir)

Base de código: `main` en `4bc4908` (última migración: V13). Referencias de Moodle: ajustes de la página principal del sitio y *maintenance mode* (`memory/knowledge/moodle/`).

## 1. Problema y objetivo

Hoy un visitante que entra al dominio de una institución no ve nada suyo: `proxy.ts` marca `/` como ruta protegida y lo redirige a `/login`. La
institución no tiene cara pública, y el administrador no puede cambiar nada de lo que ve el visitante salvo el tema (colores, logo).

**Objetivo 1 — Portada editable.** Que el administrador diseñe la página principal de su institución con un editor visual sin código (en la línea de
Wix, con bloques en lugar de posicionamiento libre), con borrador, vista previa responsive, publicación y vuelta atrás. La portada **reemplaza al login
como puerta de entrada** de los visitantes; el login sigue en `/login`.

**Objetivo 2 — Modo mantenimiento.** Que el administrador ponga la institución en mantenimiento con un mensaje propio (por idioma), con programación
opcional, dejando entrar a los administradores y con respuesta HTTP correcta para clientes y rastreadores. El superadministrador también puede
imponerlo.

**No objetivos** (al backlog): varias páginas editables (Acerca de, Contacto…), editor de menús, HTML/CSS libre, posicionamiento libre por píxeles,
edición colaborativa en tiempo real, A/B testing, analítica de la portada, formulario de contacto con envío de correo.

## 2. Decisiones de producto

| Tema | Decisión | Motivo |
|---|---|---|
| Modelo del editor | **Bloques** ordenados con propiedades en un panel, no lienzo libre | Garantiza móvil, accesibilidad y coherencia con el tema; la edición libre es frágil |
| Contenido | **JSON tipado y validado** en el servidor; sin HTML ni CSS del usuario | Sin XSS, sin romper el contraste ni los presupuestos; todo se ve con los tokens del tema |
| Texto enriquecido | Subconjunto de Markdown (negrita, cursiva, enlaces, listas) con renderizador propio, sin HTML crudo | Simple de editar y de sanear |
| Portada para visitantes | Sí: `/` sin sesión muestra la portada publicada | Es el pedido |
| Usuarios con sesión | `/` muestra el panel actual; si «Mostrar la portada a quien ya ingresó» está activo, la portada va encima del panel | Los docentes y alumnos quieren «mis cursos» al entrar |
| Mantenimiento: quién entra | Por **permiso** (`tenant:maintenance:bypass`), no por IP | Las IP cambian y el BFF/Workers ocultan la IP real |
| Mantenimiento: programación | Inicio y fin opcionales | Paridad con la práctica real (ventanas de mantenimiento) |
| Estado HTTP del HTML en mantenimiento | La página responde 200 con `noindex` (limitación de Next); **la API responde 503 + `Retry-After`** | Next no permite fijar el estado desde un componente de servidor y se pidió no tocar el proxy |

## 3. Modelo de datos (`V14`)

Todas las tablas llevan `tenant_id`, RLS forzada por tenant y entran en `RlsInvariantTest.EXPECTED`.

- **`site_home`** (una fila por institución, PK `tenant_id`):
  `draft jsonb NOT NULL`, `published jsonb NULL`, `draft_version int NOT NULL` (control optimista), `published_version int NOT NULL DEFAULT 0`,
  `published_at`, `published_by`, `show_to_signed_in boolean NOT NULL DEFAULT false`, `updated_at`, `updated_by`.
  Sin fila (o sin publicar): `GET /api/public/site/home` devuelve `content: null` y el **frontend dibuja la portada por defecto** (héroe con el nombre de
  la institución y botón «Ingresar», con los textos de su i18n), de modo que las instituciones existentes funcionan al desplegar sin migrar datos.
- **`site_home_revision`**: `id`, `tenant_id`, `content jsonb`, `version int`, `created_at`, `created_by`, `note`. Se crea al publicar; se conservan las
  últimas **20** por institución (la poda va en la misma transacción).
- **`site_maintenance`** (PK `tenant_id`): `enabled boolean`, `title jsonb` y `message jsonb` (mapas `{es,en,…}`), `starts_at timestamptz NULL`,
  `ends_at timestamptz NULL`, `show_ends_at boolean`, `platform_hold boolean NOT NULL DEFAULT false`, `platform_hold_message text NULL`,
  `updated_at`, `updated_by`.
- **Capacidades nuevas** (con *backfill* en V14 para el rol administrador de las instituciones existentes, como hicieron V9 y V13):
  `tenant:site:manage`, `tenant:maintenance:manage`, `tenant:maintenance:bypass`. Quién tiene `bypass` por defecto: el rol administrador.
- **Respaldo** (`BackupContributor`): `site_home` se respalda; `site_home_revision` y `site_maintenance` se **excluyen explícitamente** (restaurar una
  copia no debe dejar la institución en mantenimiento) y se declaran en `BackupFlowTest.everyTenantTableIsEitherBackedUpOrExplicitlyExcluded`.
- **Asset**: propósito nuevo `SITE_IMAGE` (público, como el logo). Cuota de tamaño y tipos MIME de imagen validados en el ticket de subida.

## 4. Contenido de la portada

```json
{ "schemaVersion": 1,
  "blocks": [ { "id": "b_8f2…", "type": "hero", "hidden": false, "props": { … } }, … ] }
```

- Texto traducible: `{ "es": "…", "en": "…" }`. El idioma por defecto de la institución es obligatorio; los demás caen a él.
- Límites validados en el servidor: máx. **40 bloques**, 2.000 caracteres por texto, 200 KB por documento, ids únicos, tipos de una lista cerrada.
- URLs: solo `https:` o rutas relativas internas; los enlaces externos llevan `rel="noopener noreferrer"`.
- Imágenes: referencia a `assetId` (`SITE_IMAGE`) con texto alternativo **obligatorio** (o marca explícita «decorativa»).

**Bloques de la primera entrega**

| Tipo | Propiedades principales |
|---|---|
| `hero` | título, subtítulo, imagen de fondo (opcional), alineación, botón principal y secundario (texto + destino) |
| `richText` | texto Markdown, alineación |
| `image` | imagen, alt, pie, ancho (contenido / ancho completo) |
| `features` | 2–4 columnas: icono (catálogo cerrado), título, texto |
| `featuredCourses` | **cursos elegidos a mano** (1–12 `courseIds`); muestra nombre, resumen y portada |
| `announcement` | tono (info/éxito/aviso), texto, enlace opcional |
| `faq` | pares pregunta/respuesta en acordeón accesible |
| `cta` | título, texto, botón |
| `video` | YouTube (nocookie) con título (solo YouTube en esta entrega: no hay propósito de subida para vídeos de la portada) |
| `loginCard` | tarjeta «Ingresar / Crear cuenta» enlazada a `/login` (y registro si la institución lo permite) |
| `footer` | texto, enlaces, contacto |
| `spacer` | alto (S/M/L) |

Hoy el catálogo no tiene «curso público» (solo `visible`, y listar exige `course:browse`). Por eso el administrador **elige los cursos** y publicar la portada
equivale a consentir que se muestren: el endpoint público devuelve solo los cursos elegidos en la portada **publicada** que sigan existiendo y visibles
(nombre, resumen, id); un curso borrado u oculto se omite sin error.

## 5. API

Públicas (`/api/public/**`, ya `permitAll`, resueltas por host):
- `GET /api/public/site/home` → portada **publicada** (o la por defecto), `show_to_signed_in`, `version`. `Cache-Control` corto; el BFF la cachea 60 s con
  etiqueta `site:${host}` y la invalida al publicar.
  La respuesta incluye `assets` (assetId → URL pública) y `courses` (los destacados resueltos), así la portada se pinta con una sola petición.
- `GET /api/public/site/maintenance` → `{ active, title, message, endsAt|null }` ya resueltos para el idioma pedido (`Accept-Language`). Va en el módulo
  `site`, no en `/api/public/tenant`, para que `tenancy` no dependa de `site`. Sin caché en el backend; el BFF la cachea 60 s con etiqueta `site:${host}` y
  la invalida al guardar.

Administración (`@perm.has('tenant:site:manage')`):
- `GET /api/tenant/site/home` → borrador + estado (`draft_version`, `published_version`, `dirty`).
- `PUT /api/tenant/site/home/draft` con `{ expectedVersion, content }` → `409 VERSION_CONFLICT` si otra sesión guardó antes. Autoguardado desde el editor.
- `POST /api/tenant/site/home/publish` (`{ note? }`) → copia borrador a publicado, crea revisión, poda, invalida cachés, audita `site.home.publish`.
- `GET /api/tenant/site/home/revisions`, `POST …/revisions/{id}/restore` (restaura **al borrador**, no publica), auditado.
- `PUT /api/tenant/site/home/settings` (`showToSignedIn`).
- `POST /api/tenant/site/images` → ticket de subida a S3 (mismo flujo que los assets del tema).

Mantenimiento (`tenant:maintenance:manage`): `GET|PUT /api/tenant/site/maintenance`, auditado `site.maintenance.update`.
Plataforma: `GET|PUT /api/platform/tenants/{id}/maintenance` fija `platform_hold` con un mensaje; mientras esté activo el administrador de la
institución **no puede apagarlo** y la interfaz se lo indica. Auditado `site.maintenance.platform_hold`.

## 6. Modo mantenimiento — comportamiento

Una institución está **en mantenimiento** si `platform_hold` **o** (`enabled` y `now ∈ [starts_at, ends_at]`, con límites abiertos si son nulos).

**Backend.** Un filtro posterior a la autenticación, solo en la app pública:
- Siempre pasan: `/api/public/**`, `/api/auth/**` (login, refresh, logout), `/actuator/**`, webhooks, `/.well-known/**`.
- Pasan los principals con `tenant:maintenance:bypass` y las sesiones de plataforma.
- El resto recibe **`503`** con `application/problem+json` (`type: MAINTENANCE`, título y mensaje localizados) y `Retry-After` = segundos hasta `ends_at`
  (o 300 si no hay fin).
- El estado por tenant se resuelve con una caché en memoria de 5 s invalidada al escribir (varias instancias → tolerancia máxima de 5 s).
- El login funciona siempre para que el administrador pueda entrar; un usuario sin `bypass` que inicia sesión queda en la pantalla de mantenimiento.

**Frontend (sin cambios en el proxy).**
- `requireSession`/`requireCapability` ya cargan `/me`; ahí se añade la comprobación: si la institución está en mantenimiento y el usuario no tiene
  `bypass`, se muestra la pantalla de mantenimiento (título y mensaje en el idioma del usuario, fin estimado si `show_ends_at`, botón «Cerrar sesión»).
- `/` sin sesión durante el mantenimiento muestra la misma pantalla en lugar de la portada; `/login` sigue disponible.
- Quien tiene `bypass` ve una **franja fija** «Modo mantenimiento activo — los usuarios no pueden entrar» con enlace a `/admin/maintenance`.
- Una pestaña abierta cuyo `fetch` recibe `MAINTENANCE` muestra la pantalla sin recargar (el manejador global de errores del cliente).
- `<meta name="robots" content="noindex">` en la pantalla de mantenimiento.

## 7. Interfaz del editor (`/admin/site`)

- Ruta protegida por `tenant:site:manage`; entrada «Página principal» en el menú de administración. El editor se carga como **chunk diferido**
  (presupuesto de 300 KB por ruta).
- Disposición: **paleta** de bloques (izquierda), **lienzo** con vista previa real (centro), **propiedades** del bloque seleccionado (derecha); en móvil el
  panel de propiedades es un cajón inferior.
- El lienzo renderiza los bloques con el **mismo `SiteRenderer`** que usa la portada pública y el tema de la institución, así que la vista previa es
  exacta. Selector de ancho: escritorio / tableta / móvil.
- Acciones: agregar (desde la paleta o el botón «+» entre bloques), seleccionar, **reordenar arrastrando o con teclado** (mismo patrón accesible que el
  reordenado del material), duplicar, ocultar, eliminar con deshacer.
- Pestañas de idioma para los textos traducibles; indicador de idiomas incompletos.
- Autoguardado del borrador (1,5 s tras el último cambio) con indicador «Guardado» y manejo de conflicto de versión (ofrece recargar o sobrescribir).
- **Plantillas de arranque**: «Institución educativa», «Academia de cursos» y «Mínima» (se aplican al borrador con confirmación si ya hay contenido).
- **Publicar** (con nota opcional) y **Descartar cambios**; historial con vista previa y «Restaurar al borrador».
- Subida de imágenes con progreso, reutilizando el flujo de assets; formatos JPEG/PNG/WebP/AVIF, máx. 5 MB.
- Accesibilidad: todos los controles con etiqueta, foco gestionado al agregar/mover, anuncios `aria-live`, `motion-reduce`, pruebas con axe.

Pantalla `/admin/maintenance`: interruptor, título y mensaje por idioma (Markdown limitado), programación (inicio/fin), «Mostrar hora de fin»,
**vista previa** de la pantalla, y aviso si hay `platform_hold`.

Consola de plataforma: interruptor y mensaje en la ficha de la institución, junto al de Bunny.

## 8. Seguridad

- Sin HTML/CSS de usuario; todo texto se renderiza escapado y el Markdown pasa por el renderizador propio (sin HTML crudo, esquemas de URL de lista blanca).
- El esquema se valida **en el servidor** al guardar el borrador y al publicar; el frontend valida con el mismo esquema (zod) solo para ayuda.
- CSP existente: imágenes desde `STORAGE_ORIGINS`, vídeos de YouTube vía `youtube-nocookie`; no se abren orígenes nuevos.
- Los endpoints públicos no exponen datos privados (solo contenido publicado y cursos públicos). Límites de peticiones por IP en los públicos.
- Auditoría de publicar, restaurar, cambiar el mantenimiento y la retención de la plataforma.

## 9. Pruebas

- **Backend** (TDD, flujo): validación del esquema (tipos, límites, URLs, ids); borrador/publicar/revisión/poda; conflicto de versión; portada por defecto;
  RLS (`RlsInvariantTest`), respaldo (`BackupFlowTest`); mantenimiento: estados por ventana, 503 con `Retry-After`, rutas exentas, `bypass`, retención de
  plataforma que el admin no puede quitar, invalidación de caché, auditoría; capabilities y *backfill*.
- **Frontend** (Vitest + axe): `SiteRenderer` por bloque, editor (agregar/mover con teclado/duplicar/ocultar/deshacer, autoguardado y conflicto, plantillas,
  idiomas), pantalla de mantenimiento, franja de administrador, `requireSession` con mantenimiento, ausencia de `loading.tsx`, paridad de mensajes es/en.
- **E2E (Playwright + axe)**: el administrador edita, publica y un visitante ve la portada; el administrador activa el mantenimiento: el visitante ve la pantalla,
  la API responde 503, el administrador sigue entrando y ve la franja; plataforma impone la retención. Presupuesto de bundle ≤ 300 KB por ruta.

## 10. Despliegue

Migración `V14` aditiva (tablas nuevas + *backfill* de capacidades); `docs/deploy.md` §11 con el paso de probarla sobre una copia, el redespliegue de los
dos Workers y la comprobación del cambio de comportamiento: **desde ese momento `/` de cada institución deja de redirigir a `/login` y muestra la portada
por defecto**. Sin variables de entorno nuevas. No se despliega a producción desde esta sesión.

## 11. Riesgos y puntos abiertos

- **Estado 200 del HTML en mantenimiento**: aceptado y documentado; si el SEO de la pantalla de mantenimiento llegara a importar, el cambio es una ruta de
  proxy que devuelva 503 (reabrir esta decisión).
- **La ruta `/` vive hoy dentro de `(app)`**, cuyo layout exige sesión: el plan la saca a su propio grupo de rutas y extrae el marco del tenant para
  compartirlo.
- **Rendimiento de `/`**: la portada pública se sirve con caché de 60 s y datos en paralelo, siguiendo [[0029-feedback-de-navegacion-sin-loading-tsx]].
- **Tamaño del editor**: si supera el presupuesto, dividir propiedades de cada bloque en chunks por tipo.

## 12. Enmiendas durante la ejecución

Desviaciones respecto de lo escrito arriba, decididas durante la ejecución del plan (detalle y coste de cada una en el libro de ejecución y en los ADR
[[0030-portada-por-bloques-json-validado]] y [[0031-modo-mantenimiento-por-institucion]]):

- **Vídeo solo YouTube (§4):** no existe propósito de subida para vídeos de la portada y los vídeos en S3 esquivarían la cuota de vídeo de los cursos; el
  validador rechaza `kind: file`.
- **`loginCard` sin «Crear cuenta» (§4):** las instituciones no tienen ruta de registro propio (`/register` solo existe en el host de plataforma); la tarjeta
  muestra «Ingresar» → `/login` y `registrationOpen` se acepta sin usarse.
- **Sin «+» dentro del lienzo (§7):** la paleta inserta tras el bloque seleccionado.
- **Estado de mantenimiento en `/api/public/site/maintenance` (§5):** en el módulo `site`, no en `/api/public/tenant`.
- **Portada por defecto dibujada por el frontend (§3):** sin fila o sin publicar, `content` es `null` y el frontend pinta el héroe por defecto.
- **Cursos destacados por id (§4):** el administrador elige los cursos (1–12 `courseIds`); el endpoint público devuelve los de la portada publicada que sigan existiendo y visibles.
- **Ruta pública `/maintenance` en lugar de renderizar en el sitio (§6):** un helper de servidor no puede devolver JSX en lugar de la página, así que las guardas
  redirigen a `/maintenance` (fuera de `(app)`, `noindex`, HTML 200) y `apiFetch` navega allí ante un 503 `MAINTENANCE`; `/maintenance` redirige a `/` si no hay
  mantenimiento o el usuario tiene `bypass`.
- **Protección blanda de `/` en el proxy (§6, §11):** `/` deja de ser ruta protegida; sin access válido, con la cookie `av_kind=USER` y sin ser prefetch se
  refresca la sesión (`/bff/auth/refresh?next=/`); sin `av_kind` (o con sesión de plataforma) es la portada pública. El §6 decía «sin cambios en el proxy».
- **URLs de imagen `http` en bucle local (§8):** el renderizador acepta `http` solo para URLs de asset de `localhost`, `127.0.0.1`, `[::1]` y `*.localhost`
  (almacenamiento de desarrollo y E2E); el resto sigue siendo `https`.
- **La vista de administración devuelve `assets` (§5):** `GET /api/tenant/site/home` incluye el mapa assetId → URL pública y «completar» una imagen devuelve su `url`,
  para que el editor muestre las imágenes del borrador tras recargar.
- **V15 (§3):** `V15__platform_audit_tenant_actor.sql` elimina la FK de `platform_audit.actor` para auditar a personas de una institución (la alternativa, una tabla
  de auditoría por institución, queda en el backlog).
- **Clave única de caché y deshacer por ráfagas (§6, §7):** una sola clave de caché del estado de mantenimiento (el idioma sale de `next-intl`) y el deshacer del
  editor agrupa ediciones de la misma clave en 1 s.
- **Plan dividido:** las tareas 15 y 16 se ejecutaron como 15a/15b (más una tarea previa de backend, 15b-0, para el mapa `assets`) y 16a/16b (autoguardado y
  publicación; historial y plantillas).
