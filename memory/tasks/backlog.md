---
tipo: backlog
actualizado: 2026-10-09
tags: [tarea, backlog]
---

# Backlog

Cada tarea es una nota `tasks/NNNN-titulo.md` con properties `tipo: tarea`, `estado`, `fecha`, `tags`. Ver la vista en [[dashboard.base|Dashboard]].

## Ejecutar el plan de la base backend
- ✅ Tareas 1–14 de `docs/superpowers/plans/2026-10-06-base-plataforma-multitenant.md` (ejecutadas; ver [[estado-actual]]).

## Ideas iniciales
- Definir alcance del MVP ([[objetivos]]).
- ✅ Crear estructura monorepo (backend Spring Boot, frontend Next.js).

- Revisar y aceptar/rechazar ADR 0001–0005 (ver [[moodle-sintesis-nueva-plataforma]]).
- Definir contrato `ActivityType` y bus de eventos ([[moodle-actividad-como-plugin]]).
- ✅ Diseñar DDL de identity/access/catalog/enrollment (hechos: V9 añade catálogo, matrícula, cohortes y respaldos) a partir de [[moodle-contextos-roles-capabilities]] y [[moodle-matricula-enrol]].
- Convertir las historias de [[moodle-flujos-funcionales-por-rol]] en épicas del MVP.
- Portar los casos dorados verificados a JUnit ([[moodle-validacion-calificaciones-casos-dorados]], [[moodle-validacion-permisos-restricciones-finalizacion]]).
- Montar escenario de carga reproducible (k6/Gatling) con la mezcla de [[moodle-prueba-carga-capacidad]].
- Revisar ADR 0006–0009 y decidir qué trampas de Moodle se copian o se corrigen.
- Integrar `golden/*.json` en la suite JUnit/Vitest ([[moodle-golden-fixtures-guia]]) y decidir el modo por defecto (ADR 0011).
- ✅ Presupuesto de bundle fijado (250 KB gzip real por ruta; gate en `pnpm build`, ADR 0010 enmendado). Pendiente: ejecutar `pnpm build`, tests y E2E con axe en un pipeline de CI.
- Revisión legal de reutilización de ideas/fixtures (ADR 0012).
- Estudios pendientes (ver huecos en [[moodle-requisitos-verificados-y-cobertura]]): carga real de Moodle, plugins de terceros, Moodle 5.1+.

## Antes de desplegar en Cloud Run (hallazgo de la revisión final: resuelto)
- RESUELTO (Task 2 frontend-base): `server.forward-headers-strategy=none` + `TrustedProxyResolver` (token del BFF o `PROXY_TRUSTED_HOPS`) son el único intérprete de `X-Forwarded-*`. Histórico: `ForwardedHeaderFilter` (strategy `framework`) ocultaba `X-Forwarded-For` y exponía en `getRemoteAddr()` un valor controlable por el cliente, anulando el límite de tasa.

## Siguiente fase (tras la base backend)
- ✅ Frontend Next.js base: shell multi-tenant por host, login, editor de tema con tokens v2, i18n con next-intl, CSP ([[0016-temas-tokens]], [[0018-frontend-bff-cloudflare]], [[0019-tokens-tema-v2]]).
- Backend: `PATCH /api/auth/me` para que cada usuario edite su propio perfil (hoy el perfil solo se edita con `users:manage`).
- Cloudflare for SaaS para dominios propios de las instituciones cuando el frontend corra en Workers.
- Caché incremental (R2/KV) para OpenNext: hoy `revalidateTag` es no-op y el tema se revalida por isolate (≤ 60 s).
- Subida de archivos grandes con progreso real (XHR en vez de `fetch`).
- Tema: `colorScheme: auto` (seguir `prefers-color-scheme`) además de `light`/`dark`.
- Búsqueda real en la paleta ⌘K (hoy solo filtra navegación).
- BFF: saltos de confianza configurables para `X-Forwarded-For` (hoy toma la última entrada: correcto tras Caddy o Cloud Run directo, no tras el Load Balancer de Google) — `frontend/src/lib/bff/upstream.ts`.
- Frontend: validar `pnpm cf:preview` con `proxy.ts` (middleware Node «experimental» en OpenNext/Cloudflare) antes del primer despliegue en Workers.
- ✅ Dominio: `catalog` (categorías, cursos) y `enrollment` sobre `scope_node` niveles 40/50 ([[0003-permisos-roles-contextos]], [[0023-matricula-metodos-roles-con-origen]]). Secciones del curso: hechas en la fase 1 del material ([[0026-modelo-material-curso]]).
- Auth: segundo `AuthMethod` (OIDC) y MFA (incluye 2FA TOTP para la plataforma); `tenant_auth_method` queda sin uso hasta el segundo `AuthMethod`.
- Operación: Redis para `RateLimitFilter` y caches cuando haya >5 instancias; adaptador SMTP/API real para `EmailSender` (ya fuera de v1 del portal) y envío de correo asíncrono (`@Async`); pin de imágenes Docker.
- Limpieza programada: barrido de assets `PENDING` (> 24 h) y de `refresh_token` expirados.
- Anti-abuso en registro: expiración de dominios `PENDING` (anti-squatting) y verificación de email del admin.
- Frontend/temas: el editor de temas no valida contraste; `text-status-*-fg` ([[0020-contraste-texto-estado]]) lo mitiga pero no lo garantiza para paletas arbitrarias. Valorar aviso de contraste en `/admin/theme` y revisar `fg.subtle`/`status.*` del catálogo.

- Frontend/sesión: `?r=1`/`?b=1` residuales en la URL tras un refresh iniciado por el servidor: si el access caduca con la pestaña abierta y el usuario recarga, el proxy hace logout en vez de refresh (hallazgo de la re-revisión final, baja frecuencia). Mitigación: limpiar `r`/`b` con `history.replaceState` al montar `TenantShell`/`PlatformShell` ([[0018-frontend-bff-cloudflare]]).
- Frontend/E2E: Playwright arranca `pnpm dev` en frío y Turbopack recompila + recarga la página durante axe («Execution context was destroyed»); mitigar calentando rutas antes de la suite (script `e2e:warm`) o `webServer` con `next build && next start`.

## Portal superadmin: pendientes tras el despliegue (2026-10-07)
Contexto: [[0022-portal-superadmin-separado]], [[infra-produccion]].
- **Usuario:** guardar una copia de `SETTINGS_MASTER_KEY` fuera del servidor (PENDIENTE).
- Infra: ampliar el disco del CT 103 (20 GB; dos JVM + Postgres + imágenes) y añadir el CT 103 a los vzdump.
- Seguridad: REVOKE UPDATE/DELETE sobre `platform_audit` para el rol de runtime (parametrizado por rol) en la **siguiente migración libre** (Flyway sin out-of-order: nunca un número menor que la última aplicada; hoy V11 = material y V12 = Bunny); validar el JWT de Access en el origen `admin-api` (hoy solo su presencia); rate limit por usuario en acciones de plataforma.
- Ajustes: UI/comando para rotar `SETTINGS_MASTER_KEY` (re-cifrado); UI/endpoint para quitar un secreto guardado; `SettingsConfig` fail-fast con clave vacía.
- Almacenamiento: `STORAGE_ORIGINS` dinámico en la CSP; reset de `done` en `BucketInitializer` al cambiar de bucket; silenciar su log mientras no haya configuración.
- BFF/frontend: tratar un 302 del upstream como «servicio no disponible» en vez de reenviarlo al navegador; `appMode()` estricto con valores desconocidos; tests de passthrough/CSP del modo admin en `proxy.test.ts`; ofrecer `ADMIN_URL`/enlaces desde el registro público.
- Frontend: acotar la comprobación por prefijo `http://localhost*` de `frontend/src/lib/platform-access.ts` a `http://localhost` exacto o `http://localhost:<puerto>`.
- Backend: deduplicar el flag `@Value("${app.platform.admin-api-enabled:true}")`.

## Catálogo, matrícula y respaldos: pendientes tras la primera entrega (2026-10-07)
**⚠ Fusionado en `main` pendiente de pruebas** (suite con Docker/MinIO, E2E en CI, `V9` sobre copia de producción, respaldo/restauración con S3 real): ver «Estado de verificación» en [[estado-actual]]. No desplegar hasta cerrarlo.
Contexto: [[0023-matricula-metodos-roles-con-origen]], [[0024-respaldo-nativo-institucion]], [[0025-archivos-solo-en-s3-videos-bunny]], [[matricula-moodle-vs-plataforma]].
- ✅ **Frontend** de catálogo, matrícula, cohortes, categorías y respaldos (con detalle del paquete) y E2E de matrícula/cohortes/CSV/autoservicio/móvil (2026-10-07). Pendiente: «Mis cursos» con progreso (cuando haya actividades), selector de usuarios con paginación, E2E del ciclo de respaldos con S3 real, E2E de registro en CI (falla en este sandbox solo por DNS de `*.localhost` en Node).
- **CI:** ejecutar la suite completa con Testcontainers (+ MinIO): en esta sesión no había Docker y solo se corrió contra un Postgres local (los tests que exigen MinIO no se ejecutaron).
- **Matrícula:** grupos/agrupamientos y matrícula a grupo; método `META` (cursos enlazados) y `category`; invitados sin matrícula (rol efímero); varios roles por matrícula; avisos de caducidad por correo (`expirynotify`, requiere envío asíncrono); pagos (`Payable`/`PaymentCompleted`) y entrada LTI; recuperar calificaciones al re-matricular; auditoría de altas/bajas; invalidación selectiva de la caché de permisos (hoy se vacía entera); paginación en BD de participantes (hoy en memoria, válido hasta unos miles); UI de edición de roles/permisos por curso.
- **Catálogo:** ✅ secciones/contenido del curso ([[0026-modelo-material-curso]]); imagen del curso (asset), clonado/export/import/reset **por curso** ([[0008-export-clonado-curso]]), papelera (soft delete) y búsqueda de texto completo.
- **Respaldos:** restaurar en otra institución de la misma BD (remapear UUID); streaming/multipart a S3 sin fichero temporal para instituciones muy grandes (en Cloud Run el temporal consume memoria); cifrado del paquete con clave del cliente; anonimización; notificación al terminar; limpieza programada de respaldos `PRE_RESTORE` antiguos y de objetos huérfanos en S3; reanudación de restauraciones; respaldo de los vídeos de bunny.net cuando exista el módulo.
- **Vídeo:** módulo `media` con bunny.net (referencia en BD, URL firmada de reproducción) — regla en [[0025-archivos-solo-en-s3-videos-bunny]].

## Material de curso, fase 1: menores diferidos (2026-10-08)
Contexto: [[0026-modelo-material-curso]]. Detalle completo en `.superpowers/sdd/2026-10-07-material-fase-1-contenido-base/progress.md` («minor (deferred)»).
- **Limpieza (fase 2):** barrido de assets `PENDING` de más de 24 h y de `COURSE_MATERIAL` `READY` sin `course_item` (subida completada cuya creación de ítem falló): hoy cuentan en la cuota hasta entonces.
- **Backend/cuotas:** `PUT` de cuota de plataforma/institución es reemplazo total (ausente = `null` borra el override; documentarlo en el DTO); sin validación cruzada `maxFileBytes` vs `fileBytesLimit`; carrera `findById`/`save` con dos `PUT` simultáneos; auditoría fuera de la transacción de escritura.
- **Backend/publicación:** `ItemPublished` se re-emite en ciclos publicado→borrador→publicado y aunque la sección siga oculta (los consumidores deben ser idempotentes y comprobar visibilidad); con consumidores síncronos, pasar a `AFTER_COMMIT`; sin reloj inyectable; `MaterialScheduler` sin prueba propia.
- **Backend/seguridad menor:** `LinkPolicy` y `MediaService.abbreviate` pueden reflejar userinfo o caracteres de control en `detail`/logs; `OEmbedYouTubeTitles` lee en `commonPool` sin cerrar el `HttpClient`.
- **Backend/pruebas:** casos negativos entre instituciones y de docente de otro curso en ítems; bordes de cuota (uso + tamaño == límite, límite 0); `ApplicationYmlBindingTest` depende de que `S3_MATERIAL_MAX_UPLOAD_BYTES` no esté definida en CI; respaldo/restauración sin verificar bytes ni `position`/estado tras restaurar.
- **Frontend/accesibilidad:** `h-control-sm` fijo no sigue texto ampliado (WCAG 1.4.4); `SortableList`: foco tras guardado muy lento, `aria-disabled:pointer-events-none` pierde el clic y el `title`; `InlineEditableText`: Enter de IME en Safari (`keyCode` 229) y borrador viejo si el padre cambia `value`; secciones como landmark `region` en listas largas; `aria-live` de `add-link-dialog` montado con el contenido.
- **Frontend/material:** cola de movimientos de `hooks.ts` (posición tomada tras `await`; contador de módulo sin reinicio ni timeout); el visor muestra «Contenido» con matrícula suspendida y `loadError`; alternar la vista previa desmonta el editor (¿subida en curso?); `parseMb` sin tope; el portal muestra el override, no el valor vigente; `frame-src` y `media-src` comparten orígenes (separar si la fase 2 lo necesita).
- **E2E/diseño:** paso manual pendiente de la tarea 25 (ver `/design` y un curso con `prefers-reduced-motion`); el dev server frío de Playwright puede entrar en bucle de recarga en el login (README del frontend).
- **Revisión final de rama (2026-10-08):** job de programados con un lock asesor por curso en una sola transacción (podría agotar `max_locks_per_transaction` tras una parada larga: una transacción por curso o lotes); índices en `course_item.created_by` y `media_video.created_by`; unicidad global `media_video_bunny_uq` al clonar instituciones (fase 2); `InlineEditableText` dentro de `<h3>` (nombre accesible y HTML no conforme); constante `ICON` repetida en 4 archivos y ruta `file?disposition=` duplicada; campos sin uso en `lib/api/types.ts` (`AssetView.purpose`, `ownerUserId`, `Problem.limitBytes`); pestañas con scroll oculto no descubribles con ratón; PDF en iframe no se ve en Chrome Android (mostrar `noPreview` en `pointer:coarse`); mensajes `VALIDATION` ambiguos (propiedad `field` en el problema).


## Vídeo (tras la fase 2 del material, 2026-10-08)
- Restaurar un respaldo propio borra las filas `media_video` creadas después del respaldo **sin encolar su borrado en Bunny** (quedan vídeos huérfanos que cuestan); y una institución borrada (`ON DELETE CASCADE`) deja sus vídeos remotos. Borrarlos en Bunny en ambos casos.
- **Decisiones pendientes:** columna `library_id` en `media_video` (V13) para poder cambiar de biblioteca (hoy el portal lo impide con vídeos en otra biblioteca; `signUpload`/`renew` toman la colección sin filtrar por biblioteca); `spring.servlet.multipart` global antes del webhook público (M-2: `resolve-lazily` y límites menores); lotes y tope en la limpieza (hoy una transacción por institución, un solo hilo con `lockCourse` bloqueante); filas `READY` fantasma tras restaurar un respaldo (M-5: el vídeo ya no existe en Bunny pero READY es terminal y un 404 no lo degrada; decidir si un 404 en READY pasa a FAILED o se avisa al docente). Hecho en la ola final del Plan 2: antirrebote del webhook (READY o releído < 10 s), limpieza que relee en Bunny y `DELETE` condicional, 409 al renovar desde la hora 47, fase de vídeos saltada sin Bunny, borrado con la biblioteca de `media_collection`, corte por tamaño real (`over-quota`) y mensajes de cuota de vídeo propios.
- Reproductor: `<BunnyPlayer key={item.id}>` y prueba con dos vídeos Bunny consecutivos (hoy depende del `key` del `article`); `VideoPreviewDialog` siempre montado; pruebas de Escape/403/alumno sin «Ver vídeo»; matrícula suspendida en `playback` sin prueba.
- Cola de borrados y sondeo: huérfanos si falla a mitad `ensureCollection` (HTTP dentro de transacción); carrera de `BunnyHttpClient` al agotar `get()` justo al llegar la respuesta; `RejectedExecutionException` tras `@PreDestroy`; `BunnySignatures` sin `requireNonNull`; `REVOKE EXECUTE` de `media_video_tenant` a `PUBLIC` (rol configurable) y `search_path` solo `pg_catalog`.
- Seguridad/CSP: `MEDIA_CDN_ORIGINS` y `STORAGE_ORIGINS` dinámicos en la CSP del Worker, sin redesplegar; `STORAGE_ORIGINS` sin el filtro estricto de orígenes que ya tiene `MEDIA_CDN_ORIGINS` (cuidado: la regex rechaza `_`); pruebas del filtro con comodín/IPv6/userinfo/mayúsculas; rate limit de `video-uploads` por IP consume cupo antes de autenticar (colegios tras NAT).
- Frontend: eliminar una sección con subida activa no cancela la tarea TUS; texto específico para el 409 de «publicar cuando esté listo»; deuda del redondeo MiB en `quota-defaults-form` (reenviar el byte original si el campo no cambió); foco al primer error de validación; `CopyField` sin pista de copia manual ni aviso de «no usar con secretos»; `progress-bar` sin `motion-reduce` (preexistente); mejoras de movimiento (curva más fuerte que `--ease-out`, salida más rápida que la entrada, escalonar filas de subida).
- Paso manual pendiente: revisar `/design` y un curso con subida con `prefers-reduced-motion` en un navegador real; ejecutar `infra/smoke-media.sh` con la biblioteca real en el despliegue.
- Reanudar subidas tras recargar la página (huellas de `tus-js-client`) con la bandeja de subidas de la fase 3.

## Vídeo en S3 por defecto: fuera de alcance (2026-10-08)
Plan `docs/superpowers/plans/2026-10-08-material-video-s3-por-defecto.md` · [[0028-video-s3-por-defecto-bunny-con-permiso]]. Quedan fuera a propósito:
- **Transcodificación, HLS y calidades adaptativas** para los vídeos de S3 (hoy se sirven tal cual; quien las necesite, Bunny con permiso).
- **Subtítulos** (pistas `<track>` en el reproductor nativo y en Bunny).
- **Subida multiparte reanudable a S3** (hoy un único PUT de hasta 1 GiB; pausar/reanudar solo con Bunny/TUS).
- **Migración de vídeos entre proveedores** (S3 → Bunny al activar el permiso, Bunny → S3 al quitarlo).
- **Miniaturas y pósteres** de los vídeos S3 (atributo `poster`, generación de fotogramas).
- Objetos huérfanos en R2 si se borra un ítem mientras otra pestaña aún sube su vídeo (barrido de objetos sin fila).

Menores detectados al ejecutar el plan (2026-10-09): **todos resueltos el mismo día** (ver [[aprendizajes]]). Queda fuera de alcance: subir subtítulos (la pista `<track>` ya está soportada en `NativeVideo`, falta el flujo de subida y el almacenamiento) y medir el rendimiento de navegación en producción real.

## Portada editable y mantenimiento: siguientes pasos (2026-10-09)
Contexto: [[0030-portada-por-bloques-json-validado]], [[0031-modo-mantenimiento-por-institucion]]. Fuera de alcance a propósito:
- **Varias páginas editables** (Acerca de, Contacto…) y **editor de menús**.
- **503 real para el HTML de mantenimiento** (ruta del proxy o a nivel de ruta) en lugar de 200 con `noindex`  (el `Cache-Control: no-store` del 503 de la API ya está hecho).
- **Página de registro propia de cada institución** y enlace «Crear cuenta» en `loginCard` (hoy solo «Ingresar»; `registrationOpen` se acepta y no se usa).
- **Bloque de formulario de contacto** (envío de correo, depende del SMTP real).
- **Edición colaborativa** de la portada y **analítica** de la portada.
- **Tabla de auditoría por institución** (con RLS) en lugar de `platform_audit` sin FK (trade-off de V15).
- **Vídeo de la portada desde S3** (hoy solo YouTube): exigiría propósito de subida propio y decidir cómo cuenta en la cuota de vídeo.

## Deudas menores de portada y mantenimiento (2026-10-09)
Salen de los «minors deferred» del libro de ejecución (`.superpowers/sdd/2026-10-09-portada-y-mantenimiento/progress.md`, no versionado). Una línea cada una.
- **Backend / publicación:** restaurar una revisión no invalida la caché como sí hace publicar; `POST …/restore` sin `expectedVersion`; la auditoría se escribe después de la transacción del servicio (si el insert falla queda publicada sin auditoría y un 500).
- **Backend / assets:** `HomeService.resolveAssets` llama a `assets.publicUrl` por id aunque `AssetView.url` ya viene resuelta (usar `a.url()`); faltan pruebas negativas de `assetId` `PENDING`, de otro propósito o UUID inválido, y de la ruta solo-publicada; `AssetRef` muerto en `SiteBlockTypes`/`SiteContentValidator`; `contentType` con `@Size` redundante y prueba de «101 caracteres» que usa 107; faltan límites positivos de JPEG/WebP/AVIF y 5 MB.
- **Backend / Markdown y URLs:** `SiteUrlPolicy.isSafeUrl` con `regionMatches(ignoreCase)` acepta `httpſ://` (comparar en minúsculas ASCII); `scanReferenceDefinitions` y `scanAutolinks` quedaron redundantes; `unsafeMarkdownLinks` mezcla marcadores y URLs; la prosa «[nota]: x» o «a<b» es inválida por el fail-closed.
- **Backend / mantenimiento:** el filtro llama a `render()` en toda petición autenticada aunque no esté activo; el prefijo `/actuator` va sin barra; la prueba `order > -100` es frágil; la seguridad ante trucos de ruta descansa en `StrictHttpFirewall` sin prueba explícita; condición de carrera de la caché local acotada por el TTL de 5 s; `publicState` en un host sin institución lanza `TENANT_REQUIRED`.
- **Backend / pruebas y respaldo:** prueba de persistencia solo comprueba aislamiento de lectura; escenario «sin fila de portada» de la restauración mal etiquetado (el GET la recrea); la restauración deja a `NULL` los autores de revisiones y de `site_home`; la prueba de conflicto es solo secuencial.
- **Frontend / esquema y Markdown:** `localized()` debería usar `Object.hasOwn`; `![alt](url)` se renderiza como `!` + enlace (seguro); el *cast* del esquema oculta deriva de tipos; `safeAssetUrl` duplica el final del análisis de autoridad de `isSafeUrl` y sus pruebas no cubren todas las formas hostiles.
- **Frontend / bloques:** el aviso de la guarda que marcaría `@max-md:` es latente; la prioridad de imagen va por id de bloque; `wrapTitle` añade `mt-0.5` también al panel; `courses-view.tsx` aún importa el shim `./cover`; el bloque `image` desplaza el diseño al cargar (el modelo no guarda dimensiones).
- **Frontend / editor (estado):** `mergePatch`/`clean` no saltan `__proto__`/`constructor`/`prototype` (los parches vienen de nuestra interfaz); `atIndex`/`toIndex` NaN sin normalizar; `replace()` no limita a `MAX_BLOCKS`; `newBlock` no protege `ctx.text` en blanco ni valida el tipo de la semilla; la regla de «el espacio inicial se traga en idiomas no predeterminados» es por diseño.
- **Frontend / editor (lienzo y marco):** el anillo de foco escalado se queda fino a escala pequeña (~1 px a 0,47: `calc(2px/var(--scale))` o una capa sin escalar); la hoja inferior móvil puede tapar los últimos bloques (falta *padding* inferior) y su orden de teclado va al final del `body`; la altura del escenario queda 2 px corta; posible parpadeo al redimensionar con la barra de desplazamiento; el título de la hoja se repite como descripción.
- **Frontend / editor (listas y propiedades):** `ListEditor` con foco `pending` obsoleto que puede robar el foco en la pulsación siguiente al intercambiar dos elementos iguales (limpiar `pending` en cada render); un movimiento sin efecto aún se anuncia; el participio femenino de `list.moved` con nombres masculinos; faltan pruebas de `at` ausente o NaN; `useSiteCoursesById` re-parpadea «Cargando…» con ids 404 y un 500 hunde todos (usar `allSettled`/consultas por id); el *spinner* de las piezas diferidas parpadea en cargas rápidas y pierde el foco tras «Reintentar»; línea muerta `if (false)` en `properties/test-upload.ts`; importaciones duplicadas en `client.ts`; las consultas por id ignoran `AbortSignal`; el listado de cursos exige `course:browse` y `viewhidden` (los administradores ya lo tienen); subidas abortadas dejan assets `SITE_IMAGE` huérfanos (documentar/barrer).
- **Frontend / autoguardado:** el cableado de «abandonar/quedarse» solo se prueba a nivel de hook; el reinicio de la izquierda también salta cuando solo cambia `valid`; la guarda de salida sigue activa con `!valid` aunque el contenido coincida con el guardado; la cuota de `keepalive` de 64 KiB es compartida (margen de 60.000 bytes); la pestaña cerrada depende de `beforeunload`; `popstate`/Atrás y `router.push` desde botones no están protegidos; la prueba de `dismissed` es solo de regresión; el cliente puede quedar con `dirty` verdadero tras volver a lo publicado si el servidor dijo `dirty`.
- **Frontend / historial y plantillas:** la guarda de las flechas de Radix pasa sin la guarda en jsdom; el borrado de marcadores quita prefijos numéricos como «2024. » del nombre en el cuerpo Markdown; faltan vistas previas de plantillas.
- **Frontend / portada pública:** `validateForRead` puede analizar N veces al fallar y `keysOf` recorre sin límite de profundidad (lo captura `loadHome`); la prueba «sin bucle» no reproduce el `Set-Cookie`; la de limpieza no asevera `Secure`/`HttpOnly`/`SameSite`; el comportamiento «con sesión + ajuste activo + nada publicado = solo panel» es una lectura deliberada a confirmar con producto.
- **Frontend / mantenimiento:** las pruebas del «caché modelado» y de `getMaintenance.length` son vacuas (valen las aserciones por llamante); el eco de i18n es débil; `next-intl` sin `timeZone` configurada; el indicador de reinicio puede asignar la navegación dos veces (inofensivo); la insignia usa el reloj del navegador; `fin > inicio` se compara a precisión de minuto; `datetime-local` solo probado en jsdom; el aviso de autobloqueo salta también con el estado ya activo o con retención + activado (lado seguro); la PUT de la prueba de retención descarta el estado (añadir `< 500` y que el mensaje de plataforma no sea visible); el escenario E2E del aviso de autobloqueo no se ejecutó.
- **Operación / caché:** la retención de plataforma y los cursos ocultos pueden verse hasta 60 s tarde por la caché del BFF.
- **PRIORIDAD ALTA, comprobar en producción: defecto de backfill en V9.** `V9__catalog_enrollment_backup.sql` (~l. 213 y 215) tiene el mismo patrón sin filtrar por institución que corrigió V14. Ejecutar el SQL de diagnóstico de `docs/deploy.md` §11 y decidir una migración correctiva.
- **Seguridad / abuso:** sin límite de tasa por IP en `/api/public/site/*` (hueco de la spec §8, aceptado: consultas baratas y caché de 60 s del BFF; riesgo de falsos positivos tras la IP del BFF/Worker).
- **Backend / publicación:** publicar y descartar sin `expectedVersion` (dos pestañas del editor pueden publicar o descartar el borrador guardado por la otra).
- **Backend / portada admin:** `GET /api/tenant/site/home` toma un bloqueo de escritura (`HomeService.current` → `row()` con insertIfAbsent + `PESSIMISTIC_WRITE`).
- **Backend / cuotas:** `SITE_IMAGE` no cuenta contra las cuotas de almacenamiento; añadir el barrido de assets huérfanos.
- **Operación / caché:** los cambios en el host de plataforma (retención de plataforma) no invalidan la etiqueta `site:` del host de la institución en el BFF (retraso de 60 s).
- **Backend / V15:** efectos laterales: los usuarios de plataforma con filas de auditoría pueden borrarse sin protección de FK; las publicaciones de las instituciones pueden sacar entradas de plataforma de la vista de 200 filas de auditoría de la consola.
- **Caché del BFF en Workers (2026-10-09):** `open-next.config.ts` no define caché incremental; `revalidate: 60` vive en la memoria de cada isolate y `revalidateTag` es no-op (los cambios de portada pueden tardar hasta 60 s en verse). Para invalidación real habría que configurar una caché incremental de OpenNext en R2 o KV.

Volver a [[00-index]] · [[estado-actual]]
