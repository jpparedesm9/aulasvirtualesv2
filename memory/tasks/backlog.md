---
tipo: backlog
actualizado: 2026-12-11
tags: [tarea, backlog, app-movil, pagoplux, cobros, frente-e, calificador, cuestionarios, scorm, frente-d, sso]
---

# Backlog

Cada tarea es una nota `tasks/NNNN-titulo.md` con properties `tipo: tarea`, `estado`, `fecha`, `tags`. Ver la vista en [[dashboard.base|Dashboard]].

## App móvil (2026-12-11) — ver [[0153-app-movil-flutter-una-app-muchas-instituciones]]
- [ ] **Sesión perdida si no llega la respuesta de un refresco:** el backend rota el token y nunca vuelve a entregar el par; la persona tiene que ingresar de nuevo. Arreglarlo (re-entregar el par dentro de la gracia) cambia la detección de robo de `TokenService` y necesita diseño propio. Aceptado para la etapa 1.
- [ ] **Siguientes etapas:** cursos, aula, calendario, avisos, *push*, modo sin conexión; publicar en App Store y Google Play.

## App móvil: antes de distribuirla a nadie (2026-12-11) — ver [[0153-app-movil-flutter-una-app-muchas-instituciones]]
- [ ] **App Links (Android) y Universal Links (iOS)** para el regreso del ingreso con Google/Microsoft: requisito para publicar la app. Cierran el riesgo de que otra app reclame `aulasvirtuales://`.
- [ ] **Firma real de publicación en Android:** hoy la compilación *release* se firma con las claves de depuración (`mobile/android/app/build.gradle.kts`).
- [ ] **Texto del permiso de cámara de iOS también en inglés** (`InfoPlist.strings`); hoy solo está en español en `Info.plist`.
- [ ] **Android:** declarar `<uses-feature android:name="android.hardware.camera.autofocus" android:required="false"/>` para no excluir teléfonos sin enfoque automático.
- [ ] **Limitar el escáner a códigos QR.**
- [ ] **Reintentar la cámara** después de que la persona concede el permiso.
- [ ] **Aviso propio para un certificado TLS inválido:** hoy se muestra como «sin conexión».
- [ ] **La etiqueta del usuario se corta** con el tamaño de letra más grande de iOS.
- [ ] **Sin probar nunca:** cuentas reales de Google y Microsoft, el ingreso con ellas de ida y vuelta en Android, el escaneo de un QR real y teléfonos físicos.

## Tras la tabla de cursos (2026-11-23) — ver [[0145-gestion-de-cursos-en-tabla]]
- [x] **Navegador contra una pila real de `/admin/courses`** (hecho el 2026-11-23, ver [[estado-actual]]; quedan sin probar con datos reales los filtros «Visibles», categoría y período) (tabla, búsqueda, cada filtro de estado, editar, eliminar, curso `readOnly`, móvil, y `/courses` en tarjetas): pendiente de la comprobación del controlador; ver [[estado-actual]].
- [ ] **Accesibilidad:** al cancelar el diálogo de borrado el foco cae en `<body>` (WCAG 2.4.3); devolverlo al botón que lo abrió. Primer seguimiento de accesibilidad de la tabla.
- [ ] **Filtros de la tabla en la URL** (parámetros de búsqueda) para que sobrevivan a «Abrir» + «Atrás»; hoy viven en el estado del componente y se reinician.
- [ ] **Duplicar, archivar, filtrar por docente, acciones masivas y estados borrador/archivado** de curso: requieren backend nuevo (no construido).
- [ ] El selector de categoría del panel puede mostrar un valor que no está en sus opciones para quien no tiene `category:manage` (categorías ocultas).
- [ ] Búsqueda sin *debounce* en la tabla de cursos (una petición por pulsación).
- [ ] Un error al pedir la página > 0 de la tabla no ofrece reintento.
- [ ] Los gestores acotados a una categoría no pueden abrir `/admin/courses` (el menú y la ruta piden las capacidades de la raíz); valorar mostrarles su subárbol.
- [ ] Tras borrar la única fila de la página N, `placeholderData` enseña la página N hasta que carga la N-1; y si el PATCH funciona pero el movimiento de categoría falla, el mensaje es genérico.
- [ ] `frontend/scripts/check-bundle.mjs` conserva comentarios en español (norma: comentarios en inglés); traducirlos en una pasada aparte.
- [x] **La imagen Docker del frontend no compilaba** (rompía `make up`): `pnpm build` comprobaba los tipos de `src/lib/theme/contrast.test.ts`, que importa `backend/src/test/resources/theming/contrast-cases.json`, fuera del contexto de Docker. Resuelto el 2026-12-11: `frontend/.dockerignore` deja `*.test.ts` y `*.test.tsx` fuera de la imagen; `pnpm typecheck` los sigue comprobando. La imagen compila y `/api/health` responde 200; `make up` completo no se probó.

## Tras `v2.13.0` (2026-11-19) — ver [[estado-actual]] y [[0129-contrapresion-del-pool-mis-cursos-y-topes-de-memoria]]
- [ ] **El 503 `SERVICE_BUSY` no cubre los filtros.** Con el pool agotado o la base reiniciándose, una petición que resuelve la institución con la caché fría falla en `TenantContextFilter` (antes de Spring MVC) y sale como 500 con traza `ERROR` de Tomcat. Visto una vez durante el despliegue. Arreglo: capturar ahí las mismas tres excepciones y escribir el problema con `ProblemAdvice.write`.
- [ ] **Fijar `APP_PAGOPLUX_HASH_PEPPER`** en `/opt/aulasvirtuales-env/.env` (dueño; `docs/deploy.md` §54.1) antes de activar PagoPlux. No se generó en el despliegue.
- [ ] **`make e2e-mobile` no se ejecutó antes de etiquetar `v2.13.0`** (puerto 3000 ocupado por un contenedor ajeno). Correrla con el puerto libre; cubre el reflow a 320 px y axe sobre la landing rediseñada.
- [ ] `TenantSuspensionCancelsBillingTest.sixHundredMembershipsAreAllCancelledAtPayPalInTwoTicks` es intermitente en la suite completa (599 en vez de 600 tras `suspend()`; pasa sola 3 de 3). Sospecha: un tick del reintento de bajas corre entre la suspensión y la aserción.
- [ ] Revisar con sesión en producción: «Inicio», «Cursos», un curso y administración (las zonas de traducción y `v2.13.0` se verificaron con sesión solo en local).
- [ ] Un cambio en la definición de `postgres` en `compose.prod.yml` hace que `deploy.sh` recree la base en el paso de escalado (unos segundos sin base, además del canario). Avisarlo en el runbook de la versión que lo lleve.

## Integración de PagoPlux (2026-11-18)
- [ ] [[0009-integracion-pagoplux]] — investigación hecha ([[pagoplux-estudio-de-integracion]]); sin código. Falta: enviar modalidad («Ambas») y formulario sandbox, pedir la API REST, revisión legal y tributaria, decidir IVA y establecimiento, y aceptar [[0125-pagoplux-procesador-principal-junto-a-paypal]].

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

## Navegación del curso: pendientes (2026-11-05, [[0098-navegacion-del-curso-catalogo-unico-y-cambio-de-unidad]])
- Actualizar `document.title` al cambiar de unidad con `pushState`.
- E2E `courses-flows` (matrícula, autoservicio, cohortes): buscan la pestaña «Métodos de matrícula», que hoy está en el menú «Gestionar»; adaptarlos.
- Revisar la navegación como estudiante en `demo.localhost` (solo se revisó como docente) y en móvil.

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
**Saldadas el 2026-10-09 (cierre de etapa):** `expectedVersion` opcional en publicar/descartar/restaurar (409 `VERSION_CONFLICT`, cableado en el editor); auditoría dentro de la transacción (y `site.home.discard` ahora se audita); `resolveAssets` con `AssetView.url()`, `AssetRef` muerto fuera, pruebas negativas de assets; `isSafeUrl` con esquema en minúsculas ASCII (`httpſ://`); filtro de mantenimiento barato cuando no está activo, `/actuator` con barra, trucos de ruta con prueba, `publicState` sin institución inactivo, orden de filtros probado; `GET /site/home` sin bloqueo de escritura; límite de tasa por IP en `/api/public/site/*` (`app.rate-limit.public-site-per-minute`, 300/min); concurrencia real en pruebas; editor (`Object.hasOwn`, claves peligrosas, NaN, `MAX_BLOCKS`, foco de `ListEditor`, `useSiteCoursesById` con `useQueries`, guarda de salida y reinicio de autoguardado); portada pública (`keysOf` con profundidad, `safeAssetUrl` reutiliza el análisis de `isSafeUrl`, destapó `http://-a.localhost`); mantenimiento (`timeZone: UTC`, fin>inicio al segundo); limpieza del shim `./cover`. El barrido de `SITE_IMAGE` PENDING ya existía (`Assets.deleteStalePending`, corte 24 h).

**Siguen abiertas:**
- **Assets/cuotas:** `SITE_IMAGE` READY nunca referenciados (barrido con diseño) y contarlos en las cuotas de almacenamiento.
- **Markdown:** `scanReferenceDefinitions`/`scanAutolinks` redundantes y `unsafeMarkdownLinks` mezcla marcadores y URLs (superficie de seguridad: tocar solo con pruebas hostiles); la prosa «[nota]: x» o «a<b» es inválida por el fail-closed.
- **Pruebas/respaldo:** la restauración deja a `NULL` los autores de revisiones y de `site_home`.
- **Frontend editor:** *spinner* de piezas diferidas parpadea y pierde foco tras «Reintentar»; participio femenino de `list.moved`; orden de teclado y altura del escenario; `popstate`/`router.push` sin guarda; `keepalive` 64 KiB compartido; vistas previas de plantillas; prefijos numéricos en marcadores; `![alt](url)` se muestra como `!` + enlace.
- **Frontend bloques:** `@max-md:` latente, prioridad de imagen por id, `wrapTitle mt-0.5`, el bloque `image` desplaza el diseño (sin dimensiones en el modelo).
- **Producto:** «con sesión + ajuste activo + nada publicado = solo panel» a confirmar.
- **Operación/caché:** retención de plataforma y cursos ocultos hasta 60 s tarde en el BFF; los cambios del host de plataforma no invalidan la etiqueta `site:` de la institución; Workers sin caché incremental de OpenNext (`revalidateTag` no-op; hace falta R2/KV).
- **Backend / V15:** usuarios de plataforma con filas de auditoría borrables sin FK; las publicaciones de instituciones pueden sacar entradas de plataforma de la vista de 200 filas.
- **Verificación:** E2E Playwright de mantenimiento/portada sin ejecutar tras estos cambios (necesita backend con credenciales de plataforma).
- ~~V9 backfill~~: diagnosticado en producción (0/0, una institución); sin migración correctiva.



## Módulo de IA — siguientes fases (2026-10-10, [[0032-gateway-ia-un-solo-punto-de-entrada]])
- Streaming de respuestas del gateway.
- pgvector + pipeline RAG sobre `AiGateway.embed` (y qué pasa con el índice al cambiar de modelo de embeddings).
- Override de asignaciones por institución (hoy `ai_assignment` es global, sin `tenant_id`).
- Presupuestos y topes de consumo por institución.
- Pantallas de Profesores y Estudiantes que consuman el gateway.
- Redis si se superan ~5 instancias (hoy el cupo vive en Postgres: [[0033-cupo-global-de-concurrencia-en-postgres]]).
- Confirmar los precios de Bedrock (la semilla los marca «por confirmar»).
- Tablero de uso por institución con nombre (hoy muestra `tenantId`).
- Facturar los tokens de embeddings (hoy se registran en 0).
- Fusionar turnos consecutivos del mismo rol en Converse de Bedrock.
- Liveness del oyente `LISTEN` (detectar y reabrir una conexión muerta).
- Pruebas con modelos reales de Bedrock y DeepInfra antes de activar en producción (`infra/smoke-ai.sh` solo comprueba el portal).
- Breaker: pasar a una lista explícita de 4xx «de petición» (400/413/422); hoy la exclusión genérica también deja fuera 408/424/402/404 (fallos de modelo o cuenta) y el respaldo solo entra tras el plazo del cliente.
- Un vector con dimensiones distintas al catálogo se trata como transitorio (un reintento pagado); tratarlo como no transitorio. El TTL del primario (`plazo × 2`) es holgado: una réplica caída puede dejar cupo ocupado hasta ~6 h con lotes Titan largos.
- Despliegue del módulo de IA: V16 sobre copia de producción, reconstruir `app` ×2 y `platform-app`, Workers del portal, `infra/smoke-ai.sh`, y recién entonces credenciales + Probar en `/console/settings/ai`.

## Notificaciones: pendientes antes del foro (2026-10-12)
Contexto: [[0037-aviso-persistido-correo-derivado]], [[0038-sondeo-en-lugar-de-tiempo-real]], [[foro-hoja-de-ruta]]. Despliegue: [[0002-despliegue-correo-y-notificaciones]].
- ✅ «Marcar todas» se habilita con el contador de no leídos (no solo con lo cargado) y `useUnreadCount` descarta respuestas antiguas (gana la última petición).
- Índice `(tenant_id, created_at)` en `notification` (hoy `notification_created_idx` es solo `created_at`): crearlo en una migración cuando el foro produzca volumen; la retención corre por institución con RLS.
- Preferencias por curso: la pantalla solo lista cursos con matrícula; una excepción de un curso ya no matriculado queda en BD sin mostrarse (inofensiva; limpiar al desmatricular o con la retención).
- Preferencias y avisos **no entran en el respaldo** de la institución (`BackupFlowTest.excluded`): decidir si deben entrar al restaurar.
- El idioma de los textos del aviso sigue al claim del token hasta el siguiente refresh (R8).
- Digest (resumen) de correo: el modelo lo prevé; no implementado.
- Correo: Brevo es el único proveedor real; añadir SES cuando se pida (SPI `EmailProvider`).

## Comunidad del curso: pendientes y decisiones (2026-10-12)
Contexto: [[0039-foro-motor-con-espacios]], [[0040-lectura-por-marca-de-agua]], [[0041-moderacion-posterior]], [[foro-hoja-de-ruta]]. Despliegue: [[0003-despliegue-comunidad]]. Rama `feature/foro-comunidad`.

**Decisiones de producto (llevar al usuario):**
- Cuota o límite de subida por usuario o institución para los adjuntos del foro (`QuotaService` solo cuenta `COURSE_MATERIAL`; con `forum:post` se pueden pedir tickets de 10 MiB sin tope; los huérfanos `READY` se barren a las 24 h).
- Borrar la raíz de un tema: hoy su autor se lleva las respuestas, reacciones y adjuntos de otros, y los avisos de respuesta enlazan a un 404 (mandado por la spec). Decidir si el autor solo puede «retirar» el tema y solo un moderador borrarlo.
- `SafeUrlPolicy` rechaza `<letra`, `]:` y `][` (p. ej. `List<String>`, `if x<y`): problema real en cursos de programación. Decidir si se relaja para bloques de código o se admite código con otra sintaxis. Las URL sueltas no se convierten en enlaces (el texto queda plano).
- La comunidad queda **fuera del respaldo** de la institución (`BackupFlowTest.excluded`): decidir qué debe restaurarse.

**Fuera de alcance a propósito (futuro):** menciones con `@`, seguir temas, digest por correo, IA, bandeja del docente, editar con historial, tiempo real, comunidad a nivel de institución. Reabrir al empezar los proyectos 3 y 4.

**Recomendado antes o poco después de fusionar:**
- `ORPHAN_ASSET_AGE` (24 h) del barrido de huérfanos no es configurable. (Hecho: el barrido toma el bloqueo asesor `forum-attachment:<id>` de `AttachmentStore.lockAsset` y vuelve a comprobar antes de borrar.)
- «Reportar» aún se ofrece en el propio mensaje cuando ya no se puede editar (`canEdit` falso); un reporte propio o de un mensaje oculto es ruido en la cola. (Hecho: ya no se ofrece en solo lectura ni sin `forum:post`.) Un reporte sobre un mensaje eliminado queda pendiente en la cola.
- Una reacción puede dejar una fila huérfana si compite con la lápida (filtrar por `NOT deleted` o bloquear el tema).
- Responder a un mensaje en lápida está permitido y avisa al autor borrado; la lápida aún expone al autor.

**Endurecimiento de contenido:**
- Caracteres de control de formato (Cf: bidi, ancho cero) y separadores Zl/Zp (U+2028) pasan el validador (solo se rechazan los Cc); la longitud se cuenta en unidades UTF-16 (5001 emoji se rechazan con límite 5000) y un sustituto suelto se acepta (posible 500 en BD). Pruebas que faltan: `\r` suelto, cita con enlace `javascript:`, DEL/U+0085.

**Rendimiento e índices:**
- Índice `(tenant_id, created_at)` de `notification` sigue pendiente (ver «Notificaciones: pendientes antes del foro»); ahora hay productores.
- `SpaceStore.ensure` (`REQUIRES_NEW`) retiene 2 conexiones en el primer acceso y se hacen ~6 consultas por `requireView` (valorar caché de capabilities por petición).
- Adjuntos ordenados por `asset_id` (sin columna de posición); un `cursor=` en blanco da 422 mientras una categoría en blanco se ignora.

**Frontend (no bloqueante):**
- Gestión del foco tras borrar, editar, responder y en «Nuevo tema»; la pestaña de categoría no está en la URL; `useReact` cancela con prefijo y puede cortar un `fetchNextPage` en vuelo.
- Borrar la raíz puede mostrar un instante el esqueleto y un 404 antes de redirigir (navegar primero o no usar `removeQueries` con prefijo); respuestas publicadas mientras hay páginas sin cargar no se ven; reintentar tras un error de refresco llama a `fetchNextPage` si hay página siguiente.
- En búsqueda y moderación un fallo en segundo plano deja la lista desactualizada sin aviso; el estado de error del espacio muestra el mismo mensaje de «sin acceso»; un reporte revertido reaparece arriba.
- Subidas: tras abandonar durante `completeAttachment` puede quedar un ticket más; si el usuario sale mientras se crea el tema (no cancelable), se crea igualmente. Los rechazos de validación del servidor llegan como «Revisa los datos del mensaje.»; el cliente ya explica antes de enviar el HTML crudo, las imágenes en el texto y los enlaces no admitidos (`lib/community/validate.ts`), el resto (p. ej. caracteres de control) no.
- **Bundle:** `/tenant/admin/site` está a 298 KB (límite 300 KB, margen **2 KB**, anterior a esta rama). Cualquier cambio en esa ruta o en el shell exige aligerar antes.

**Pruebas que faltan:** límite 55→50 de `limit` en el muro, 409 de solo lectura al crear/responder, 403 sin `forum:post`, 404 entre cursos para ocultar/fijar/resolver, límite exacto de la ventana de edición, reaccionar sobre una lápida, `viewerWithoutPostCapabilityGets403`, subida por encima del tope no por defecto, retry tras fallo de envío en el formulario, aserciones vacuas en `ForumSearchFlowTest` (cursor del muro con 2 temas) y en `reports-view.test`. El extractor del bloque `DO $$` de `V18MigrationTest` busca por texto (frágil si V18 añade otro).

## Foro académico: pendientes y menores diferidos (2026-10-12)
Contexto: [[0042-motor-del-foro-por-espacio-y-actividad]], [[0043-responde-primero-filtro-de-lectura]], [[0044-informe-de-participacion-y-csv]], [[foro-hoja-de-ruta]]. Despliegue: [[0004-despliegue-foro-academico]]. Rama `feature/foro-academico`. Lista tomada del libro mayor de la ejecución; ninguno bloquea la fusión.

**Backend**
- `ActivityViews` (estado `UPCOMING`) reimplementa parte de la visibilidad de material (ignora la sección; usa `ForumClock` frente a `Instant.now()` en `MaterialService.activityItem`): añadir `liveForStudents` a `ActivityItemView` calculado por `material`.
- Consulta de limpieza de espacios huérfanos con un brazo muerto `a.item_id = :item` (la FK en cascada de V19 lo cubre); alternativa: FK `NO ACTION DEFERRABLE INITIALLY DEFERRED` para que el oyente resuelva el espacio exacto.
- `PUT /forum/activities/{spaceId}` mezcla campos parciales con fechas reemplazadas (`{"prompt":"x"}` borra ambas fechas): exigir fechas o hacerlo un parche real.
- Crear una actividad con un rol personalizado con `course:update` y sin permisos de foro puede fallar tarde con 404; el título del tema semilla queda desfasado tras renombrar el ítem por las rutas de material.
- `ActivityViews.state` duplica la comparación de cierre; consulta extra de `forum_activity` en `ForumViews.posts`; `Instant.now()` en la ventana de edición frente a `ForumClock`; firma `isLate(Instant, Instant)`.
- `SingleDebate` y `RespondFirst` tienen cuerpos idénticos; se pasa un `ActivityRow` nulo a `checkCreateTopic` en el muro (frágil); la prueba de concurrencia de `ONE_PER_STUDENT` es probabilística.
- `AttachmentStore.assetIdsOfCourse` une por curso sin filtro de tipo (incluye adjuntos de actividades; correcto para purgar un curso).
- Mutaciones por id del almacén sin guarda de espacio (invariante: el servicio valida por espacio antes); `SpaceStore.find` público devuelve un `Row` de paquete; `MaterialController.createItem` duplica la rama PAGE para FORUM; `error.forum.policy` cubre dos situaciones (separar claves si la interfaz lo pide).
- `activityItem` hace `findById` y búsqueda de sección por llamada (camino caliente si se llama por petición).
- Rendimiento de `RespondFirstFilter.seeingOthers`: una consulta de permisos por estudiante en un anuncio (agrupar). Informe: orden por columna O(roster); rama muerta «Usuario eliminado»; el flag `effective` depende del reconciliador; un salto de línea inicial no se prefija en el CSV.
- Aceptar frente a borrar a la vez por el autor: carrera cosmética enmascarada en las vistas.
- Avisos: editar `due_at` no reinicia `reminder_sent_at` (decisión registrada en [[0042-motor-del-foro-por-espacio-y-actividad]]); la prueba del correo solo comprueba el tamaño, no la dirección.
- La raíz del tema semilla (la consigna) se puede **editar** como mensaje por su autor (el docente): el cuerpo diverge de `forum_activity.prompt`, que es lo que muestra el encabezado y lo que compara el `PUT` de la actividad. Decidir si se bloquea (`canEdit` falso como `canDelete`) o si editarla actualiza la actividad. Ocultarla sigue permitido (el encabezado muestra la consigna de `forum_activity`).
- (Hecho en la ola de invariantes, [[0045-invariantes-del-ciclo-de-vida-de-la-actividad]]: consigna no borrable, marcas de aviso para fechas pasadas, respuestas aceptadas condicionadas a la opción, estado `CLOSED` sin escritura, sobrecargas de `ForumNotifier` y `SpaceStore.ensure`/`setReopened(courseId)` retiradas, pruebas de lápida aceptada y de tema oculto en `ONE_PER_STUDENT`.)
- `canEdit`/`canDelete` cuentan respuestas ocultas (solo un ex moderador degradado lo ve); `myReplies` cuenta respuestas propias en temas luego ocultos; un viewer restringido que pierde la participación no puede quitar su reacción.

**Pruebas que faltan**
- La cláusula `materials.canEdit` del informe con un rol personalizado; aserción del rol del forastero en `MaterialActivityItemTest` (fijar `ErrorCode.FORBIDDEN`); `spaceInfoCarriesKindAndSpaceId` solo comprueba el id del muro; `spaceId` no UUID (400), resolver un reporte de otro espacio y aviso de anuncio en una actividad; `studentCannotCreate` acepta 403 o 404; tautología `studentSeesForumItemOnlyWhenPublished`; BFF sin prueba para `.csv`.
- Renombrar `acceptedAppearsFirstInTopicView` y `acceptedAnswerShownFirstWithBadge` (la aceptada no se reordena: solo lleva insignia); línea larga en `PostStore:97`; parámetros sin uso en `ForumActivityFixture`.

**Frontend**
- Diálogo de actividad: sin foco en el primer campo inválido, el rótulo «Consigna» sin `htmlFor`, Esc cierra con la petición pendiente; `useSpace(courseId, initialData?, spaceId?)` con firma torpe; `toLocalInput` descarta segundos; la política no se bloquea cuando ya hay mensajes (el servidor devuelve 409 y se muestra); línea en blanco suelta en `hooks.ts`; `wallPageUnchanged` es superficial.
- Si la descarga del CSV falla (403/422) se guarda JSON como `.csv` (mitigado).

**Decisiones de producto (llevar al usuario):** calificación y finalización de la actividad (cuando existan el libro de calificaciones y la finalización); aviso al publicar una actividad; grupos; si las actividades deben entrar en el respaldo de la institución (hoy el respaldo trae el ítem `FORUM` pero no `forum_activity`/`forum_space`: tras restaurar el ítem queda huérfano, `by-item` da 404 y no se puede recrear la actividad sobre él; la salida es borrar el ítem y crear otra; ver `docs/deploy.md` §16.6); las ya listadas para la comunidad siguen vigentes.
- **Bundle:** `/tenant/admin/site` sigue a 298 KB (margen 2 KB, anterior a esta rama).

## Gamificación: pendientes y menores diferidos (2026-10-12)

Rama `feature/gamificacion` ([[0046-insignias-por-eventos-del-foro]], guion [[0005-despliegue-gamificacion]]). Menores que las revisiones por tarea dejaron diferidos a propósito.

**Decisiones abiertas / mejoras**
- **Reconciliación periódica:** un trabajo que recalcule insignias desde el foro, porque un evento perdido (cola de 1000 llena, apagado con tareas pendientes, concesión que falla) no se recupera.
- **Umbral de «A tiempo» configurable:** hoy es la constante `BadgeAwarding.ON_TIME_TARGET = 5` (y su gemela `BadgeService.ON_TIME_TARGET`).
- **Insignias manuales del docente:** hoy el catálogo es fijo (3) y solo se concede por eventos.
- **Vista del docente con más de 5 000 estudiantes:** el tope trunca en silencio; decidir paginación o un aviso.
- **Insignias en el respaldo:** hoy `badge_award`/`activity_mark` están excluidas y no se restauran (decisión de producto, igual que las tablas del foro).
- **Interfaz pública `Badges`:** se creará cuando otro módulo necesite leer insignias.
- Docentes no ven el avance de un estudiante concreto, solo qué insignias tiene.

**Backend**
- Menores de la Tarea 1: la prueba de inserción entre instituciones solo afirma `DataAccessException` (afirmar «row-level security»); falta una prueba explícita de escritura con el rol de la aplicación; el borrado en cascada de la institución no se prueba directamente.
- Menores de la Tarea 2: la prueba usa el disparador de BD `forum_gamif_events_due` (se repara solo en `@BeforeEach`).
- Un aviso que falla revierte también la marca de actividad: el progreso de «A tiempo» de esa actividad se pierde hasta que la persona participe de nuevo (decisión registrada en el ADR; valorar guardar la marca fuera de la transacción del aviso).
- El nombre de la insignia queda fijado en el idioma del destinatario al conceder; `first_post_at` es la hora de concesión, no la del mensaje; la constante `BADGE_EARNED` está duplicada en el soporte de pruebas; una prueba importa `notification.internal`.
- `BadgeDispatcher`: `shutdownNow` no decrementa `pending` (solo afecta a `awaitIdle` de las pruebas); captura `RuntimeException` redundante en `run`.
- Otras clases de prueba que publican estos eventos no esperan a la cola: una concesión tardía podría hacer inestable una prueba que cuente filas globales.

**Frontend**
- Un código de insignia desconocido pinta la clave i18n cruda: proteger con `t.has` en el perfil y definir la política de códigos desconocidos (comentario en la vista).
- `Skeleton` con `aria-hidden` como propiedad muerta en `lazy-forms`; sin prueba del estado de carga de «Mis insignias»; sin prueba de `ON_TIME_5` bloqueada con `progress` nulo.
- Informe de participación: el «—» lleva `aria-label` en un `span` (preferir texto solo para lector de pantalla); la propiedad `badges` es un arreglo nuevo por fila; comentario de la política de códigos desconocidos.
- **Bundle:** `/tenant/admin/site` sigue a 298 KB (margen 2 KB, anterior a esta rama).

## Comentarios en vídeo: pendientes y menores diferidos (2026-10-13)

Rama `feature/comentarios-video` ([[0047-comentarios-de-video-sobre-el-motor-del-foro]], guion [[0006-despliegue-comentarios-video]]). Menores que las revisiones por tarea dejaron diferidos a propósito y decisiones que quedaron abiertas.

**Decisiones abiertas / mejoras**
- **Vídeos de Bunny y de YouTube:** exigen `player.js` / la IFrame API para leer y mover el segundo; un adaptador de control por proveedor detrás de `NativeVideoControl` y relajar la comprobación de proveedor de `by-item`.
- **Comentarios de rango** («del minuto 2 al 3»).
- **Interruptor «cerrar comentarios» por vídeo.**
- **Búsqueda dentro de los comentarios** (hoy no hay; la semántica es el subproyecto 4b de [[foro-hoja-de-ruta]]).
- **Volver a comprobar S3/`READY` al crear un comentario** (defensa en profundidad en `declaredDuration`/`videoVisible`; hoy solo se comprueba la duración declarada).
- **Mensaje específico del 422 por encima de la duración real** (hoy el frontend muestra un mensaje genérico).
- **Comentarios en el respaldo:** hoy `forum_video` está excluida de `BackupFlowTest` y no se restauran (decisión de producto, igual que el resto del foro).
- **Duración nula de algunos vídeos S3:** resuelto para los vídeos nuevos el 2026-10-15 ([[0066-video-s3-preparacion-en-el-navegador]]); los antiguos siguen sin duración hasta resubirse.

**Backend**
- Tarea 1: la prueba del índice afirma el texto de `pg_indexes.indexdef` (sensible a la versión de Postgres); el nombre de `deletingTheItemDeletes…` promete más de lo que hace (borra el espacio a mano).
- Tarea 2: sin caso `PAGE` en `returnsEmptyForNonVideoItems` (aún no se pueden crear páginas); comprobación `ItemKind.VIDEO` redundante con `videoId != null`; lambda de bloque sobrante en `activityItem`; aserción débil del título.
- Tarea 3: `ActivityItemCleanup` con javadoc torpe; la prueba de concurrencia no fuerza la rama del conflicto (iterar o usar una barrera).
- Tarea 4: un comentario oculto sigue exponiendo `videoSecond` mientras el título se anula (el frontend pinta el minuto desde `videoSecond`); los errores de forma se comprueban antes que el acceso (422 frente a 404 para un no matriculado); fijar comprueba el espacio antes que el tema (409 frente a 404); una consulta `videoItem` extra por comentario; orden de imports en `ForumViews`.

**Frontend**
- Tarea 5: al reanudar tras caducar la URL con `currentTime === 0` ya no se llama a `play()` si ya se aplicó `initialTime` (casi inalcanzable; respetar `r.play`); alternar la vista previa reabre el ítem enlazado; el mismo ítem con otro `t` no vuelve a saltar (a propósito; el panel salta con `controlRef`).
- Tarea 6: el `MutationObserver` que espera al editor sigue hasta desmontar si el editor nunca aparece (inofensivo); parpadeo al borrar el comentario raíz de un hilo abierto; `aria-controls` en «Responder».
- **Bundle:** el gate (289 KB en `/tenant/courses/[id]`) no cuenta los `next/dynamic` anidados; si se añade algo bajo el visor, medir con traza de red (peor flujo hoy 284,5 KB). Siguiente corte posible: el chunk del hilo (PostItem con reacciones y `ReportDialog`) o mover el panel a su propia ruta. `/tenant/admin/site` sigue a 298 KB (margen 2 KB).

## Búsqueda semántica: pendientes y menores diferidos (2026-10-13)

Rama `feature/busqueda-semantica` ([[0048-busqueda-semantica-del-foro-sin-pgvector]], guion [[0007-despliegue-busqueda-semantica]]). Menores que las revisiones por tarea dejaron diferidos a propósito y decisiones que quedaron abiertas.

- ~~**Embeds por lote sin `"truncate":"END"` (módulo `ai`, `BedrockClient`)**~~ **Resuelto (2026-10-13, rama `fix/bedrock-embed-truncate`, fusionada en `main`):** las peticiones de embed por lote de `BedrockClient` (modelos con formato por lotes) ahora envían `"truncate":"END"`; los modelos de embedding de un texto por petición no lo admiten y no cambian. Prueba `BedrockClientTest.cohereEmbeddingsAreOneBatchAndAskTheProviderToTruncateLongTexts`.
- **Retirar `forum_dot`:** sin uso en producción (solo pruebas); reescribirla o quitarla en una migración posterior.
- **Hash guardado en `forum_post`:** hoy el SQL calcula el hash de cada mensaje visible de la institución en cada pasada (≈25 ms por 5 000 mensajes).
- **Mapa de apartados en memoria:** tope compartido de 10 000 entre instituciones; el aplazamiento es por réplica y se pierde al reiniciar; un fallo posterior a un éxito puede apartar 6 h a unos pocos mensajes; los strikes no se reinician para mensajes no intentados.
- **Cupo por persona:** ventana fija de un minuto por réplica.
- **Alcance:** `max-candidates` = 2000; para espacios más grandes, `pgvector` o `STORAGE MAIN` con cálculo en Java.
- **Facturación:** los tokens de embeddings se registran como 0.
- **Extracto:** la expresión de etiquetas quita «a < b y c > d» a medias y es cuadrática en el peor caso (n <= 1000).
- **`hasVectors` ignora la visibilidad; la espera de 3 s no acota al proveedor (hasta 60 s).**
- **Pruebas:** la prueba del plan de `EXPLAIN` no cubre planes con *bitmap*; `forum_dot` sin prueba de elementos nulos ni como rol de la aplicación; las pruebas de CHECK solo comprueban `DataIntegrityViolationException`; la prueba del índice compara texto.
- **Frontend:** `history.replaceState` frente a `useSearchParams` de Next no se verificó en un navegador real (solo con un simulacro). Sin pantalla de búsqueda semántica en actividades ni vídeos.

## Despliegue de V20–V22 y tareas programadas: pendientes (2026-10-13)
Contexto: [[estado-actual]] (despliegue a producción del 2026-10-13) · guiones [[0005-despliegue-gamificacion]], [[0006-despliegue-comentarios-video]] y [[0007-despliegue-busqueda-semantica]] · `docs/deploy.md` §17–§19.

- [ ] **Pruebas manuales en producción con usuarios reales** (§17.4 insignias, §18.4 comentarios de vídeo, §19.4 búsqueda por significado). El humo sin sesión (401 por el BFF) ya pasó; falta el flujo con sesión.
- [ ] **Embeddings activos:** comprobar en `/console/settings/ai` que hay un modelo de embeddings activo y asignado; sin él el indexado semántico no hace nada y la búsqueda responde `NOT_READY` o `UNAVAILABLE`. Tras configurarlo, vigilar el consumo del primer tick (los tokens de embeddings se registran como 0).
- [ ] **Borrar la base de pruebas `aulas_v22test`** del CT 103 (`DROP DATABASE aulas_v22test`).
- [ ] **Cerrar las listas de pasos** de [[0005-despliegue-gamificacion]], [[0006-despliegue-comentarios-video]] y [[0007-despliegue-busqueda-semantica]] (siguen sin marcar aunque el despliegue se hizo).
- [ ] **Decidir el retraso del indexado semántico:** hoy el tick es de 2 min (`app.forum.semantic.tick`); el mensaje nuevo tarda entre 0 y ~2 min en ser buscable por significado. Medirlo en producción antes de bajarlo (p. ej. `PT30S`).
- [ ] **Tareas programadas sin coordinación entre réplicas** (auditadas el 2026-11-16, las 28: 25 ya se protegían con candados consultivos, `SKIP LOCKED` o reclamos por `UPDATE`; arreglados los tres riesgos —minutos de reunión medidos dos veces con un reclamo por fila, y embeddings del foro y de los fragmentos de vídeo pagados dos veces con `shared.db.SessionTryLock`—; queda el historial/panel y la hora del día): todas usan `@Scheduled` de Spring (`SchedulingConfig`), se ejecutan en cada réplica de `app` y no hay bloqueo distribuido, historial ni panel. Evaluar **ShedLock** (bloqueo en Postgres sobre los `@Scheduled` existentes) antes que Quartz o JobRunr, y decidir si hace falta programar por hora del día (hoy solo `fixedDelay`).
- [ ] **Documentar el procedimiento de despliegue en `docs/deploy.md`:** Node 24 para `pnpm build`, `CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83` para `wrangler`, `COPYFILE_DISABLE=1` en el `tar` desde macOS y el humo por `https://<tenant>.aulasvirtuales.cloud/bff/tenant/...` (lecciones en [[aprendizajes]]).

## Progreso del estudiante: pendientes y menores diferidos (2026-10-13)

Rama `feat/progreso-estudiante` ([[0050-progreso-del-estudiante-latido-y-servidor]]). Menores que la revisión final dejó diferidos a propósito.

- [x] **`BackupContributor` de `item_progress`:** hecho en el frente B, entrega 1 (2026-11-10): el avance entra en el respaldo y vuelve al restaurar.
- [ ] **Verificación manual de los `postMessage` de YouTube y Bunny** contra reproductores reales. Hipótesis a comprobar: en YouTube el `listening` quizá deba reenviarse hasta `onReady`; `onStateChange` quizá exija un `addEventListener` explícito; `infoDelivery` solo envía los campos que cambian, así que un mensaje con solo `duration` lo descarta el parser y los ítems de YouTube (`durationSeconds` nulo) podrían no recibir nunca la duración; Bunny debería suscribirse también en el evento `ready` del reproductor.
- [ ] **Reanudar en YouTube y Bunny:** hoy solo el nativo recibe posición de inicio (desviación de la spec §Frontend «Reanudar»).
- [ ] **Elegibilidad:** `Enrollments.isStudent` frente a `learner()` (que usa `isEnrolled` para cualquier rol) y `activityParticipated` sin comprobación de elegibilidad.
- [ ] **Latidos:** limitación por usuario (throttle) y holgura no acumulativa; el completado `AUTO` no es a prueba de manipulación (no usarlo para certificados).
- [ ] **Porcentaje:** redondeo con suelo (hoy `Math.round`) para no mostrar 100 % con ítems pendientes.
- [ ] **Participantes:** `requireView` encima de `ENROL_VIEW` desajusta el permiso del endpoint.
- [ ] **`liveItems`:** proyección en lugar de cargar `CourseItem` completos.
- [ ] **Acoplamiento:** la escritura de progreso comparte la transacción del foro (un fallo del progreso revierte la publicación); valorar `AFTER_COMMIT` o aislarla.
- [ ] **`ProgressService.percent` y similares:** unificar el cálculo de conteos entre el curso, las secciones y Participantes.

## Correo de cuentas y autenticación: pendientes (2026-10-13, [[0052-bienvenida-con-enlace-y-aviso-de-cambio]])

- [ ] **Superadmin sin «olvidé mi contraseña»:** el portal de plataforma solo permite cambiarla con sesión; si se olvida, hay que reponerla por la variable de arranque `PLATFORM_ADMIN_PASSWORD` o en la base. Valorar un flujo de recuperación propio del portal.
- [ ] **Bienvenida en la importación masiva:** hoy solo el alta individual envía bienvenida (la importación CSV matricula cuentas existentes).
- [ ] **Página «Nueva contraseña» desde la bienvenida:** reutiliza la de recuperación; podría titularse «Crea tu contraseña» con un parámetro.
- [ ] **Correo en HTML con la marca de la institución** (hoy texto plano).

## Aula del estudiante: pendientes y menores diferidos (2026-10-13)
- [ ] **Miniaturas reales para S3:** hoy los archivos y el vídeo propio muestran un marcador; generar o servir miniaturas ([[0053-aula-del-estudiante-ruta-propia]]).
- [ ] **Pestañas Resumen/Comentarios** en el aula: diferidas, los comentarios viven dentro de `VideoPlayer`.
- [x] **E (editor del docente):** implementado en la rama `feat/editor-docente`, sin fusionar ([[0054-editor-docente-compacto]]).
- [ ] **Clave i18n sin uso** del visor antiguo retirado: solo `material.backToList`; limpiarla de los diccionarios (`viewerNav`/`viewerPosition` los usa `ClassroomView`; `search`/`searchEmpty` los usa de nuevo `CourseHome`).
- [ ] **Estados error/loading de `CourseHome` sin test.**
- [ ] **Skeleton eterno del editor** si `router.replace` no completa.
- [ ] **`viewport-fit=cover`** para respetar el safe-area en móviles con muesca.
- [ ] **`preview` solo como banner:** la vista previa del docente no cambia más comportamiento que el aviso.

## Editor del docente: pendientes (2026-10-13, [[0054-editor-docente-compacto]])
- [ ] **Arrastrar un ítem a una sección plegada:** hoy no es posible; usar «Mover a…» o desplegar la sección.
- [ ] **`QuotaBar` `statusText`:** con `hideStatus` se ignora; si ya nadie lo necesita, hacerlo opcional.
- [x] **`KindIcon` de `item-meta.tsx`:** era código muerto; retirado.
- [ ] **E2E del editor sin ejecutar:** `material-flows.spec.ts` se ajustó al resumen plegable de cuotas pero no se corrió Playwright.

## Tareas: pendientes (2026-10-13, [[0056-tareas-actividad-assignment]])
- [ ] **Intentos, reabrir y prórrogas:** v1 es un único intento reemplazable hasta calificar.
- [ ] **Grupos:** entregas por equipo.
- [ ] **Flujo de calificación y calificación ciega:** borrador/publicada, anonimato del estudiante al calificar.
- [ ] **Rúbricas.**
- [ ] **Descarga ZIP y exportación CSV** de las entregas.
- [ ] **Penalización por tardía.**
- [ ] **Libro de calificaciones:** sembrarlo desde `assignment_submission` (nota, `max_points`, `graded_at`).
- [ ] **Capacidad `assignment:grade`:** hoy se califica con `course:update`.
- [ ] **Publicar `assignment.submitted` a los docentes:** el aviso se quitó de los tipos registrados (nunca se publicaba) y los textos se borraron; al implementarlo, registrar tipo y mensajes de nuevo.
- [ ] **Cuota o límite de entregas por institución** (hoy solo el tope por archivo).
- [ ] **Barrido S3 de objetos sin fila:** los objetos de entregas de una restauración o de una subida abortada sin fila `asset` no los recoge ningún trabajo.
- [ ] **Test del scheduler apagado** (`app.assignment.…enabled=false`).
- [ ] **Chip «N por calificar»** en la fila del ítem del editor del docente.
- [ ] **Descarga por el estudiante de sus propios archivos** (hoy solo el docente tiene URL de descarga).
- [ ] **`POST progress/complete` manual** de ASSIGNMENT y FORUM (hoy el completado lo decide el servidor al entregar/publicar).
- [ ] **Notificaciones con puntos formateados por locale** (hoy se formatean con el locale del texto del aviso).
- [ ] **`FORUM_ATTACHMENT` en los respaldos:** las filas y objetos de adjuntos del foro se respaldan aunque sus tablas no; aplicar el mismo `BackupTable.withRowFilter` o respaldar las tablas del foro.
- [x] (hecho el 2026-11-16, `5bfe6633`: el editor de contenido pasa a `React.lazy`; la ficha queda en 294 KB y sin excepción) **Margen del bundle:** `/tenant/courses/[id]` está en 296/300 KB. Opción `React.lazy` para los diálogos (tarea, material); OJO: `check-bundle.mjs` no cuenta `React.lazy`, así que «ganaría» margen en el script sin bajar la carga real; decidir con [[0010-frontend-accesibilidad-presupuesto]] si se ajusta el script.

## Cobros A: pendientes y diferidos (2026-10-14, [[0062-derecho-derivado-tope-de-usuarios-y-puerta-de-ia]], [[0063-ciclo-de-vida-paypal-un-solo-plan-vivo-y-bajas-confirmadas]])
Fuente: libro de la ejecución (`.superpowers/sdd/2026-10-14-cobros-a-planes-de-plataforma/progress.md`, líneas `minor (deferred)`). Producto primero, luego por área.

### Producto y siguientes subproyectos
- [ ] **Reembolso y aviso de suscripciones retiradas aprobadas tarde:** una suscripción de PayPal retirada o varada que el usuario aprueba después conserva su primer cobro, sin reembolso ni aviso.
- [ ] **Camino «mantener el plan actual» tras cancelar un cambio programado:** hoy la institución cae a `FREE` al fin del periodo salvo que vuelva a suscribirse; ofrecer un checkout del plan actual con inicio al fin del periodo o quitar la marca.
- [ ] **Límites por IP son por réplica:** `RateLimitFilter` (webhook 60/min, checkout) cuenta en memoria; con 2 réplicas el efectivo es el doble. El de institución (10/h) sí es de BD.
- [ ] **`/me` con degradación a `null` si `billing` falla:** hoy una excepción de cálculo del derecho da 500 en `/api/auth/me`; degradar a `entitlement: null` y `WARN`.
- [ ] **Invalidar la etiqueta de caché `plans`:** la landing tarda hasta 5 min en reflejar un cambio de precio; sin invalidador (caché incremental pendiente, ver «Siguiente fase»).
- [ ] **B:** membresías de la institución (los miembros pagan a la comunidad), alta pública estilo Skool y libro mayor.
- [ ] **C:** retiros del saldo, panel de pagos y comisión del 10 % parametrizable.
- [ ] Fuera de A por decisión: cupones de porcentaje, reembolsos desde el portal por API de PayPal (hoy solo marcado manual), prorrateo, facturas y métricas de ingresos.

### Núcleo de `billing` (suscripciones, derecho, catálogo)
- [ ] `EntitlementService`: invalidar tras el commit (`@TransactionalEventListener` AFTER_COMMIT con `fallbackExecution`); documentar el retraso entre réplicas (30 s); `WARN` al arrancar con `enforce-plan=false`; desempate `created_at DESC` y filtrar antes del `LIMIT` en `currentOf`; prueba de «no impuesto» solo cubre `FREE`.
- [ ] `UserSlotGuard`: `compute()` hace un recuento previo sin caché (añadir `maxUsersFor`); el bloqueo se mantiene durante el hash de la contraseña (mover el guard después); `Entitlement.usedUsers` hasta 30 s viejo tras crear o suspender.
- [ ] `PayPalClient`: `/test` servido de la caché de token (forzar renovación) y sin reintento ante 401; hash de credenciales de 32 bits; id en blanco de `createWebhook` borra `paypal.webhook_id`; sin cabecera `PayPal-Request-Id`; reutiliza webhook solo por URL exacta; registrar la clase de la excepción en `verifyWebhookSignature`.
- [ ] Catálogo: nombre de plan en blanco da 500 en vez de 422; `maxUsers` ignorado en `COMMUNITY`; precio 0 en `TIERED` falla en PayPal; código duplicado en carrera da 500; auditoría fuera de la transacción y sin valores anteriores; descuento viejo en otras réplicas (TTL); cambiar `productId`/modo/`clientId` no invalida ids (cubierto por el reinicio de entorno del `PUT`); hasta 3 conexiones por creación en frío.
- [ ] Ciclo de vida: la verificación del inquilino tras `byId` es en Java; una `PENDING` abandonada de cambio se ve como `scheduled` hasta 24 h; reutilizar `PENDING` no revalida `replaces`/`start_time`; `current_period_start` no avanza; `isUpgrade` con `maxUsers=null`; cancelación con fallo remoto parcial; activaciones concurrentes de dos `PENDING` pueden cancelarse mutuamente en PayPal (renovación perdida, no doble cobro).
- [ ] Cupones: orden 409/422 es un oráculo leve; reemplazar un cupón vigente sin aviso (anual → mensual); `plan.active` no se comprueba al crear/canjear; alta con carrera da 500 (solo superadmin); el checkout no toma el bloqueo de la institución; límite de 5/10 min en memoria por réplica; una `PENDING` de PayPal cuenta como de pago abierta (409).

### Webhook
- [ ] Decodificación UTF-8 estricta antes de validar e incrustar y comprobación de que la cabecera termina en `}`.
- [ ] Importes: casos límite lanzan `ArithmeticException` (500 y reintento infinito), no se comprueba la moneda, se acepta total cero.
- [ ] ~~Un `PAYMENT.FAILED` tardío puede marcar `PAST_DUE` una suscripción ya pagada~~ (hecho el 2026-11-16: si PayPal tiene una venta `COMPLETED` posterior a `billing_info.last_failed_payment.time`, no se marca; planes y membresías); reembolso: el respaldo `resource.id` es incorrecto para `REFUNDED`, `REVERSED` sin `sale_id` verificado, reembolso parcial marca todo el pago; sin aviso al cancelarse la suscripción dentro de PayPal.
- [ ] `config.current()` fuera del `try` da 500 con cuerpo; `markProcessed` puede escribir `error` en una fila ya procesada; la fecha del aviso de pago usa `now()`.
- [ ] Pruebas: ids `WH-n` fijos sin limpieza, falta «venta tras 500» (1 pago, 1 aviso), falta `REVERSED`; mover la limpieza de ids de plan a `BillingTestSupport`.

### Repaso (`BillingReconciler`)
- [ ] `markExpiring` no revalida la ventana de 7 días bajo el bloqueo; `keepOpenFlagged` no revalida `isDue`; el sistema y el administrador marcan igual `cancel_at_period_end` (indistinguible).
- [ ] Rotación de 200 por pasada imperfecta: `PAST_DUE`/`APPROVAL_PENDING` no suben `updated_at` y filas rechazadas de forma persistente pueden dejar sin turno a otras.
- [ ] `cancelStrict` tolera 404 (puede enmascarar un entorno equivocado: registrar `WARN`); la conexión del candado de sesión queda ociosa durante el barrido; documentar PgBouncer.
- [ ] Pruebas: un fallo no aborta el barrido, ruta de fallo de `unlock`, gracia con `PAST_DUE` de PayPal (hoy solo `MANUAL`); `PlatformPayPalController`: el reinicio de entorno y `settings.update` no son atómicos (ventana en la que un checkout recrea el producto con el modo anterior); sin prueba de `PUT` por no administrador.

### Portal (backend y pantallas)
- [ ] Las instituciones suspendidas no salen en la lista de suscripciones (`t.status='ACTIVE'`); conceder o revocar fallidos no dejan auditoría; auditoría suelta en pruebas; faltan pruebas de 502, concesión sobre `CANCELLED` de PayPal y búsqueda con `%`/`_`; `portalView` duplica `TenantBillingController.view`; listado con N+1 sobre `Entitlements.current` (caché 30 s).
- [ ] Pagos: la búsqueda por slug usa tamaño 50 (puede no traer el exacto; usar 200 o paginar); filtro solo de instituciones activas; temporizadores de debounce pueden pisar el estado/fecha; el texto de búsqueda se desincroniza de la URL; los filtros de fecha repintan por tecla.
- [ ] Planes y cupones: 409 del plan y 422/409 del cupón muestran texto crudo del backend; actualizar un plan no invalida la lista de suscripciones; el texto de «revocar» omite planes `MANUAL` programados; la lógica de servidor (`resolveTenantId`) sin pruebas; tablas sin `aria-labelledby`; el esquema de `maxUsers` de `FREE` contradice al backend (obligatorio).
- [ ] Ajustes de PayPal: valores de «Probar» sin recortar (`getValues` evita el trim de zod); `router.refresh()` casi muerto; ids escritos se descartan en silencio al cambiar de entorno; limpiar Client ID dispara el aviso de reinicio (comprobar backend); pista del secreto repetida; faltan pruebas de 422 remapeado, `clientId` en el cuerpo, fallo del `PUT` con diálogo abierto y mensaje «necesita guardar».
- [ ] Tipos duplicados entre `lib/api/types.ts` y `lib/billing/types.ts` (`PlatformSubscriptionView` debería extender `SubscriptionView` + nota); `formatUsd` sin guarda de no finitos; `['me']` literal duplicado (exportar `meKey`); pruebas de hooks sin checkout/`afterReturn`/`redeem`/errores.

### «Plan y pagos» de la institución, tope y aviso de IA
- [ ] Guardia de redirección de PayPal: solo esquema `https` (añadir lista `*.paypal.com`) y sin prueba de rechazo; el sondeo aborta con un solo error transitorio; id desaparecido muestra «No se completó el pago»; «Plan activado» da falso positivo al llegar con `?paypal=return` con plan ya activo; el temporizador no se limpia (`AbortController`).
- [ ] `periodLabel.toLowerCase` frágil por locale; margen mágico `mt-[1.75rem]`; usa `planCode` en lugar del nombre; alerta de error del checkout puede quedar fuera de pantalla; el plan marcado para terminar no tiene «deshacer»; semántica de «Cancelar plan» con `COUPON`/`MANUAL`.
- [ ] Tope: `planLimit` sin plural y guarda solo `typeof number`; sin prueba de refresco de `['me']` tras crear; `NOT_IN_PLAN` en caché (`staleTime` 5 min) persiste tras subir de plan; aviso hasta 30 s tarde; `NEAR_PCT` duplica `warningAt` de `QuotaBar`.
- [ ] `SemanticSearchService`: Javadoc sin el paso del plan; el planificador calcula el derecho en frío por institución en cada vuelta; faltan pruebas de que no se llama a `embed` con `NOT_IN_PLAN`, de 404 a no-visores y de excepción por institución en el planificador; `AiGateTest` posterior a la subida con aserción débil.

### Landing
- [ ] La respuesta `a6` puede afirmar de más si solo llegan planes gratuitos o solo de pago (y el «desde» incluye `COMMUNITY`); la tarjeta de ventas frente a un `COMMUNITY` activo; `CONTACT_EMAIL` nulo mantiene dormido el `mailto`; sin pruebas del `mailto`, de `a6Contact` ni de descuento fuera de rango.
- [ ] Pulido: etiqueta del interruptor concatenada, U+2212, introducción armada con 3 claves, la landing en inglés muestra nombres de plan en español, `segAcademiasNote`, fila huérfana de la rejilla, tarjetas sin lista semántica.

### Cobros: residuos de la re-revisión final (Menores)
- [ ] Una PENDING cerrada localmente mientras PayPal la tiene en APPROVAL_PENDING (abandono de 24 h, `activateFirstTime`, `cancel`) queda CANCELLED sin baja en PayPal y `openPayPal` ya no la lee: si la aprueban tarde, solo el webhook la da de baja (`retireStranded`) y si esa baja falla no hay reintento. Endurecer: que el repaso relea las PAYPAL canceladas de los últimos N días o que el retorno envíe `subscription_id`.
- [ ] El retorno de la UI hace POST `/return` de la `pending` más nueva; con dos checkouts abiertos y aprobando el más viejo espera 30 s y avisa de recargar hasta el repaso de 6 h. Cerrar con `subscription_id` del retorno de PayPal.
- [ ] `expireNow`: un «activado» duplicado si una bajada aprobada tras vencer el periodo viejo conserva la fila vieja marcada y luego vence; y el «activado» de una continuación nunca sale si `revokeManual` ocurre antes de que empiece.
- [ ] `CouponService.redeem` devuelve COUPON_NOT_APPLICABLE hasta ~30 h mientras una institución FREE tiene un checkout abierto y la UI no ofrece cerrarlo (cancelar es solo API); el detalle del portal (`PlatformBillingController`) ya no muestra los checkouts abiertos (exponer `pending`).

### Operaciones y documentación
- [ ] `docs/deploy.md` §20: añadir consulta a `platform_audit`; cabecera `--max-time` y `need_code` en el humo; el humo del token puede dar OK con token vencido si falta `ADMIN_API`.
- [x] (hecho en cobros B: el humo prueba `public/plans` y `tenant/billing` por `TENANT=https://<slug>…/bff/...` y deja el webhook contra `api.`; ver [[0067-membresia-de-institucion-matricula-por-membresia-y-libro-mayor]] y `docs/deploy.md` §20.6/§24.6) `infra/smoke-billing.sh` falla contra `https://api.…` (404 de tenant en `public/plans` y `tenant/billing`): ese host no resuelve institución. Hacer que pruebe `public/plans` y `tenant/billing` por el BFF de una institución (`https://<slug>.aulasvirtuales.cloud/bff/...`) y deje solo el webhook contra `api.`.
- [ ] Cloudflare WAF debe permitir `POST /api/webhooks/paypal`; el webhook nunca pasa por el Worker/BFF y no se registra en `admin-api`.
- [ ] Metadatos de `V27`: `contactUrl` admite credenciales en la URL; tono formal frente a tú en el paquete de mensajes; la FK adicional `coupon_redemption → subscription CASCADE`, `payment → subscription SET NULL` y el índice `tenant_subscription_open_idx` van más allá de la spec §4 (confirmar en la revisión final).
- [ ] Proceso: el rojo de las pruebas de planes y suscripciones se mostró moviendo la vista aparte; en la siguiente ola ejecutar el rojo real.

### Cobros B: pendientes y diferidos
Origen: ejecución del plan `docs/superpowers/plans/2026-10-14-cobros-b-membresias-de-institucion.md` (menores diferidos de la revisión por tarea y rulings P2b–P10). Decisión: [[0067-membresia-de-institucion-matricula-por-membresia-y-libro-mayor]].

**Producto y alcance diferido**
- [ ] Reembolsos parciales múltiples (R10): un segundo reembolso parcial del mismo pago no genera asiento (queda nota en `paypal_event`); permitir varios asientos por pago o un `ADJUSTMENT` guiado.
- [ ] Evento de visibilidad de categoría (R7): hoy solo el repaso periódico (~10 min) recoge un cambio de visibilidad de categoría; publicar un evento como el de curso.
- [ ] Niveles de membresía y plan anual (supuestos 2 y 6 de la spec): hoy una sola membresía mensual por institución.
- [ ] Cupones y prueba gratuita de membresía (supuesto 5).
- [ ] Alta manual `MANUAL` (R13): el `CHECK` lo admite y nada lo crea; definir quién concede y cómo se revoca.
- [ ] Aviso al miembro de cada cobro (recibo por correo en cada `PAYMENT.SALE.COMPLETED`).
- [x] Subproyecto C (retiros, V31): implementado en la rama `feat/cobros-b-membresias`; pendientes en «Cobros C: pendientes y diferidos» más abajo. [[0068-retiros-con-comision-aprobacion-manual-y-datos-bancarios-cifrados]].

**Libro mayor e ingresos (membership)**
- [ ] Ningún `CHECK` liga el signo de `ledger_entry.amount_cents` con su `kind`; `LedgerService.recordSale/recordReversal` aceptan tenant y pago sin verificar que coinciden y aceptan importe 0.
- [ ] `billing_payment.member_subscription_id` no tiene índice (añadirlo si se consulta por él).
- [ ] `months <= 0` y el tamaño de página sin guarda en `LedgerService`/`MemberSubscriptionStore` (solo el controlador acota); el resultado de `insertIfAbsent` se ignora; falta prueba de venta del mes anterior.
- [ ] `MembershipOfferStore.get` se llama a sí mismo y salta el proxy de caché (inofensivo).
- [ ] Ingresos: `recordAdjustment` no aparece nunca en la serie mensual (documentarlo y probarlo); `payments()` hace `subs.byId` por fila (agrupar); `ORDER BY paid_at DESC` pone los NULL primero. (Hecho en la ola final F5: prueba de regresión entre instituciones para income/members/payments.)

**Webhook y reembolsos (billing, A)**
- [ ] `PaymentStore.page(...)` sin filtrar solo lo usan las pruebas: borrarlo o filtrar por `kind`.
- [ ] Una venta de plataforma con importe desbordado responde 200 con nota y no tiene prueba.
- [ ] `SubscriptionStore.openPayPal` de A usa el mismo orden `cancel_at_period_end DESC, updated_at ASC LIMIT` (posible inanición de suscripciones de plataforma más allá del límite); aplicar la rotación por `swept_at` o equivalente.
- [ ] `processedElsewhere` sin índice en `paypal_event (event_type, resource_id)`.

**Ciclo de vida y barrido (membership)**
- [ ] `grantFree` captura cualquier `DataIntegrityViolationException` (debería mirar el nombre `member_sub_one_open`); la moneda de las ventas nunca se lee (plan solo en USD).
- [ ] Cobertura fina: `grantFree`, barrido de `keepOpenFlagged` y publicación de `MembershipChanged`. (Hecho en F5: `confirmFree` y cancelar una FREE.)
- [x] (hecho en F5: recuento global de filas barribles) La prueba de justicia del barrido calcula las vueltas con sus 12 filas, pero el barrido es global y la BD de pruebas compartida: calcular con un recuento global o más margen.
- [ ] P7: `PAST_DUE` vuelve a `ACTIVE` durante los reintentos de PayPal sin venta registrada (como en A): el estado y el aviso pueden oscilar; el fin del periodo puede tomar el `next_billing_time` de un reintento.
- [ ] P8: ventana de carrera de la aprobación tardía (`apply` comprueba la fila terminal antes del candado; `abandonPending` confirma en medio); cura en el primer `PAYMENT.SALE.COMPLETED`, a costa de a lo sumo un ciclo de cobro antes de cancelar.
- [ ] Avisos: la prueba de «nunca lanza» solo cubre bienvenida y reembolso; sin aserción de que `member-joined` y `member-left` no son obligatorios.

**Alta pública y cuentas**
- [ ] P9: reanudar un alta gratuita reenvía el correo sin enfriamiento (solo el límite de 5/min por IP), la reanudación filtra una señal de tiempo del hash y `grantFree` no va bajo `lockJoins`: bajo impacto, un buzón puede recibir correos molestos rotando IP.
- [ ] `PasswordResetService`: extraer `claim()` (búsqueda y consumo del token duplicados); `Courses.visibleCourses` sin prueba de orden ni de ancestro oculto; el mapeo público debe ser siempre `PublicCourse(id, fullName, summary)`, nunca `CourseView`.
- [ ] Javadoc de `publicView` contradice el código (una venta cerrada devuelve precio, título y beneficios).
- [ ] Pruebas que faltan: `confirm` de una SUSPENDED, 403 del principal de plataforma en `/me`, `/join` y `/me/cancel`, `PLAN_LIMIT_REACHED` → `MEMBERSHIP_CLOSED` y que un `attachPayPal` fallido no deja cuenta; un GET duplicado en una prueba.

**Menores aparcados de la revisión final de la rama**
- [ ] Capacidad del barrido: 200 filas por vuelta de 6 h compartidas por todas las instituciones (~800/día); atender primero las filas que vencen antes de la rotación o acortar el intervalo.
- [ ] Una `PAYMENT.SALE.COMPLETED` perdida o fuera de orden nunca se recupera: conciliar con `/v1/billing/subscriptions/{id}/transactions`.
- [ ] Un reembolso parcial marca el pago entero `REFUNDED` (el asiento sí lleva el importe parcial).
- [ ] Crear un curso matricula a todos los miembros en el hilo de la petición: pasarlo a asíncrono.
- [x] (hecho el 2026-11-16: solo cuentan los rechazados, 4xx; los avisos verificados no gastan cupo) Límite del webhook: 60/min por IP (PayPal envía en ráfagas desde pocas IP).
- [ ] La página de retorno pide «Iniciar sesión» también a quien ya tiene sesión (alta con sesión).
- [ ] Tarea 15: `/profile/membership` responde 403 a un principal de plataforma (debería ocultarse o explicar).
- [ ] Un profesor que se une a la membresía recibe una matrícula de estudiante en los cursos que imparte.
- [ ] Lista de minucias de la Tarea 10 (panel de ingresos y miembros) sin resolver.
- [ ] `Cache-Control: public` en GET públicos que dependen del host (patrón existente, también en la oferta pública): un caché compartido debe variar por `Host`.

**Candado de sesión (SessionAdvisoryLock)**
- [ ] Si `pg_try_advisory_lock` tiene éxito y leer el resultado lanza, el candado puede quedar en la conexión del pool (marcar `locked` justo tras el `execute` o abortar la conexión).
- [ ] El titular del candado usa 2 conexiones del pool de 8; el texto del error de espera dice `BILLING_STATE`; la prueba de 6 hilos duplica la de 4.

**Matrícula por membresía (enrollment)**
- [ ] El vencimiento abre una transacción con candado por cada método `MEMBERSHIP` (N cursos → N transacciones; una consulta bastaría).
- [ ] La ruta `afterCommit` retiene 2 conexiones por petición (4 sincronías simultáneas de una institución pueden llenar el pool de 8): considerar `lock_timeout` o lotes más chicos.
- [ ] `EnrollmentJobs` suelta el candado de intento antes de reparar (dos instancias pueden reparar a la vez; es idempotente).
- [ ] `suspendFormerMembers` no relee a los usuarios de la foto (falla seguro); `isActiveMember` es O(miembros × cursos) por lote (una consulta «activos entre el lote»); `enrolPass/suspendPass/repair(Set)` son públicos solo para pruebas.
- [ ] Pruebas que faltan: que el estudiante deje de ver el curso oculto, que el repaso recoja un cambio de visibilidad de categoría y un evento que corre contra el repaso; la segunda prueba de carrera ejercita una relectura preexistente.
- [ ] P10: un curso que el admin oculta conserva la matrícula `MEMBERSHIP` del miembro (juzgado defendible: no ve el curso, como cohorte, y conserva el progreso).

**Frontend: administración, ingresos y «Mi membresía»**
- [ ] `centsToInput` trata mal negativos y no enteros (el backend exige ≥ 0).
- [ ] Un mes negativo se ve como cero en las barras (falta marca o valor visible); las etiquetas del gráfico miden ~8–9 px en 320 px de ancho.
- [ ] `/profile/membership` usa `serverApi`, que lanza con 403 para el principal de plataforma (usar `serverApiOrNull` con el aviso «no ofrecida» u ocultar el enlace); el aviso tras salir de inmediato aún dice «Renovación cancelada»; un 409 por estado viejo da un aviso genérico; `periodEnded` usa el reloj del cliente.
- [ ] Ajustes de retención: sin prueba explícita de `holdDays` fuera de rango (31).

**Frontend: alta pública (`/unirse`)**
- [ ] `ReturnView` dispara un `afterReturn` extra tras desmontar (comprobar `mounted` tras el sueño y limpiar el temporizador); el sondeo de 2 s frente al límite de 30/min de `/return` (subir a 3 s).
- [ ] `approval.ts` debería exigir `port === ''` y probar puerto, punto final y mayúsculas; el texto de error de `goToPayPal` es engañoso.
- [ ] `SignedInJoin`: mapeo de errores (`PAYPAL_ERROR`, `RATE_LIMITED`) y «Ver mi membresía» en cualquier error; `ConfirmView` sin reintento en el estado de error; `aria-live` en un `<p>` ya presente al montar; el correo sin `maxLength(254)`.
- [ ] Pruebas que faltan: `MEMBERSHIP_CLOSED`, `RATE_LIMITED`, red, `goToPayPal` que lanza y los estados de error.

**Frontend: sitio público**
- [ ] `getPublicMembership` se pide en cada portada pública aunque no haya bloque `membership` ni `loginCard` (caché de 30 s): condicionarlo al contenido.
- [ ] `/tenant/admin/site` tiene 3 KB de margen (307/310 KB): el próximo bloque del editor debe mover más a `lazyPiece` o subir la excepción a propósito; la prueba de precio de `membership.test` depende del formato `es` de `formatUsd`.

### Cobros C: pendientes y diferidos
Origen: ejecución del plan `docs/superpowers/plans/2026-10-14-cobros-c-retiros.md` (menores diferidos de la revisión por tarea y rulings Q1–Q12). Decisiones: [[0068-retiros-con-comision-aprobacion-manual-y-datos-bancarios-cifrados]] y [[0069-secretbox-cifrado-de-datos-de-otros-modulos]].

**Producto y alcance diferido**
- [ ] Payouts de PayPal automáticos sobre la misma máquina de estados (hoy el superadmin paga a mano y marca pagada).
- [ ] KYC / verificación de titularidad del destino (hoy solo el criterio manual del superadmin).
- [ ] Impuestos y retenciones sobre retiros y comisión.
- [ ] Varios métodos de pago guardados por institución (hoy un destino por solicitud, sin perfil permanente).
- [ ] Exportar a CSV «Pagos» y el libro mayor de una institución.
- [ ] Revisión legal de la custodia y transferencia de fondos de terceros (fuera del código; spec C §8).
- [ ] Q12: añadir `planCode` y `refundedAt` a la fila unificada de «Pagos» (el superadmin perdió la columna de código de plan y la fecha del reembolso de A).
- [ ] Evento de institución suspendida (`tenant-suspended`): C no lo escucha; decidir qué pasa con una solicitud `REQUESTED`/`APPROVED` de una institución suspendida (bloquear aprobar/pagar o devolver el saldo).
- [ ] C7: los reembolsos parciales extra de B (ADJUSTMENT manual) no salen como `REFUND` en «Pagos» y los totales los subestiman; registrarlos con tipo propio.
- [ ] C9: las ventas y reembolsos de B no toman el bloqueo `withdrawal:tenant:`; un reembolso simultáneo a una solicitud puede dejar el saldo negativo (aceptado en spec §2): valorar tomarlo en el reembolso.

**Auditoría y datos sensibles**
- [ ] Q9: la auditoría de transición (`platform_audit`) de aprobar, rechazar y pagar se escribe en el controlador después del commit; moverla dentro de la transacción bloqueada del servicio (`platformSettings.recordAudit`) para que sea atómica.
- [ ] Rotación de `SETTINGS_MASTER_KEY` (no existe): cambiarla deja ilegibles los destinos guardados; diseñar re-cifrado versionado de `destination_enc`.
- [ ] El detalle descifrado se carga en el servidor (`page.tsx`): queda en el HTML/RSC, la caché del enrutador y bfcache; «atrás» puede mostrarlo sin una nueva lectura auditada. Valorar cargarlo desde el cliente tras una acción explícita o marcar la página `no-store`.
- [ ] `clean()` del controlador no rechaza caracteres bidireccionales/de ancho cero (FORMAT); `@Size` va antes del recorte; el detalle lee el retiro 3 veces; sin prueba de fallo de la auditoría.
- [ ] Los datos copiados al portapapeles del detalle permanecen en él.

**Backend (libro mayor, pagos y retiros)**
- [ ] `LedgerService.recordAdjustment` de B usa `Instant.now()` de la JVM para `available_at` (misma clase de desajuste de reloj que se corrigió en C): un ajuste positivo puede verse «pendiente» un instante; usar la época o `now()` de la base.
- [ ] `ORDER BY moved_at DESC, id` de «Pagos» necesita desempate por `type` (un pago de plan reembolsado produce dos filas con el mismo `id`).
- [ ] Pruebas de aislamiento entre instituciones para `payments` y `ledger` (lo contrario hoy solo está probado en ingresos de B); falta prueba de página 2, orden y filtro `to`; página y totales se leen en transacciones separadas.
- [ ] `WithdrawalStore.page`: `(long) page * size` sin guarda de desbordamiento; el portal sin filtro (`page(null, null)`) sin prueba; `counts()` asertado como `>= 1`.
- [ ] La detección de clave duplicada compara el nombre de la restricción por texto del mensaje (preferir `SQLState 23505` y el nombre de la restricción); `CHECK` de que `APPROVED`/`REJECTED` llevan `decided_by` y `PAID` lleva `paid_by`.
- [ ] `Destinations`: la pista muestra el local completo de 1–2 caracteres y 4 dígitos; `accountType` sin pasar a mayúsculas; solo se valida el formato del país; `WithdrawalSettings.parseInt` sin valor por defecto y el valor por defecto duplicado en `BillingSettings`.
- [ ] El texto de error de `SettingsCipher` dice «setting» también para `SecretBox`; el bloque de relleno de V31 sin prueba (igual que V27/V30); faltan `CHECK` de método y de acción del evento en pruebas.
- [ ] `Long amountCents` acepta `5000.9` y `"5000"` por coerción de Jackson (desactivar `ACCEPT_FLOAT_AS_INT` en ese DTO si se quiere); sin prueba de 400/415 por enum o tipo de contenido inválidos.
- [ ] La validación 422 del cuerpo corre antes de `@PreAuthorize` (pequeño oráculo, aceptado en el brief).
- [ ] La prueba de bloqueo sondea con una conexión por vuelta (añadir `Thread.sleep(20)`); `retryAfterSeconds` con aserción débil; `WITHDRAWAL_UNAVAILABLE` sin prueba; `INSUFFICIENT` mezcla `max(0, available)` en el mensaje y el valor negativo en la propiedad.
- [ ] `ofWithdrawal` del libro mayor expone `availableAt` de 1970 (época de los débitos): ninguna lista de la UI debe mostrarlo.
- [ ] `awaitWaiters` de las pruebas sin filtrar por base de datos ni pids; referencias de pago fijas en pruebas bajo un único global (añadir sufijo UUID).

**Pruebas inestables**
- [ ] Q10: `BillingReconcilerTest` falla de forma intermitente («esperado EXPIRED pero ACTIVE tras el tick»; una vez en una suite de 2260 pruebas; pasa sola y al repetir). Causa desconocida: la hipótesis del `@Scheduled` es errónea (`app.scheduling.enabled=false` en pruebas); probable candado de sesión `billing:reconcile` retenido por otro proceso sobre la BD de pruebas compartida, de modo que `tick()` vuelve sin hacer nada. Arreglo previsto: que `tick()` devuelva si corrió y reintentar en el ayudante de la prueba; confirmar la causa en el próximo fallo con el log.
- [ ] `MailDispatcherTest` figura como posible intermitente en la suite completa (visto en rondas anteriores): confirmar y estabilizar si reaparece.

**Frontend: «Retiros» de la institución**
- [ ] El historial en la página N>0 con error oculta la paginación (renderizarla si `page>0` o con `keepPreviousData`); el campo de correo de PayPal usa `autoComplete="email"` pisando `off` del formulario.
- [ ] Códigos de error desconocidos muestran el detalle crudo del servidor y los errores `destination.<campo>` no se mapean a campos; la vista previa dice «Recibirás» aunque el porcentaje se congela en el servidor (aproximado); sin prueba de que la caché de mutación queda vacía tras un 422; separador de miles en el mensaje; el historial no se recarga con un 409 al cancelar.
- [ ] Presupuesto de bundle justo: `/admin/withdrawals` entró con 287/300 KB; el siguiente cambio debe mover más a `dynamic()`.
- [ ] Confirmar que el backend envía `minCents`/`availableCents` en las propiedades del problema (la UI las usa).
- [ ] La prueba «rechaza mínimo bajo un dólar» de «Planes» no asegura que no hubo escritura; sin prueba de limpiar `contactEmail` ni de comisión > 50; `math.ts` con negativos no es idéntico al backend (inalcanzable).

**Frontend: portal «Retiros», «Pagos» y «Libro mayor»**
- [ ] La línea de tiempo del detalle se sintetiza y puede perder un evento de un admin concurrente; refrescar el libro mayor descarga la vista entera solo para leer `pendingCents`; faltan pruebas de `prefetch={false}` y del intervalo del contador; aserción débil del almacenamiento.
- [ ] Los asientos `REVERSAL` llegan como tipo `REFUND` con estado `REVERSAL` y la UI no los distingue; la búsqueda de institución por slug usa `subscriptions?query=&size=50` con coincidencia exacta (solo activas y puede fallar pasados 50 resultados).
- [ ] «Pagos» con página > 0 sin filas lee «Aún no hay pagos» (el libro mayor ya lo resuelve); la aserción de «lista releída» en la prueba de reembolso es débil.

**Humo y operación**
- [ ] `API` con barra final produce `//bff` y un 403 por `Origin` (igual que `smoke-membership.sh`); recomprobar los nombres de pantalla de `docs/deploy.md` §25.5 tras las tareas 10–11.
- [ ] Humo local de Task 14 (solicitar, aprobar y pagar en el navegador, `/console/audit`) no ejecutado en esta verificación: ver [[estado-actual]].
## Gateway de IA multiproveedor: pendientes tras la entrega (2026-10-14)
Contexto en [[0064-gateway-ia-multiproveedor-cadena-y-desborde]].
- [ ] **Tope por institución** (equidad): una sola institución puede ocupar todo el cupo de un modelo; idea: máx. 25 % del cupo por institución.
- [ ] Balanceo ponderado (pesos) solo si se pide; hoy el desborde por cupo basta.
- [ ] Retirar o reutilizar `ai.queue.fallback_wait_ms` (ajuste muerto para el chat; toca vista de ajustes, pruebas y frontend).
- [ ] `AiCatalog`: leer asignación y cadena en una sola instantánea (un JOIN o transacción de solo lectura REPEATABLE READ); hoy dos sentencias con caché de 30 s. Además, asignar frente a borrar un modelo a la vez puede filtrar `DataIntegrityViolationException`.
- [ ] `status()` ignora el estado del breaker; falta prueba con cadena vacía o miembro inactivo; el controlador reconstruye la clave del breaker a mano en lugar de `AiModelSpec.key()`.
- [ ] Breaker en media apertura: la prueba puede gastarse cuando `acquire` devuelve BUSY (comprobar la pista antes de `breaker.allows`); `AiLeaseListener.wake` puede gastar una señal en un esperador que ya se fue.
- [ ] Pruebas: `maxWait=ZERO` con error y ocupado mezclados (sintetiza BUSY) sin test; los tests de la pasada de espera usan sleeps reales (riesgo de flakiness); `retryIsSkippedWhenTheFirstFailureOpensTheBreaker` ya no prueba lo que dice su nombre; falta test de BD para el sembrado inactivo y el CHECK ANTHROPIC+EMBEDDING.
- [ ] Editor de cadena en el portal: restaurar el foco del teclado cuando un botón de mover/quitar queda deshabilitado (ADR-0010); `chainModels` descarta ids desconocidos mientras `chain` los sigue enviando; `fieldErrorsOf` con `in KEY_OF` debe usar `Object.hasOwn`; faltan tests de la insignia `circuitOpen` y del porcentaje de `spilloverCalls`.
- [ ] Auditoría: dos cambios de URL en un mismo PUT escriben dos filas `ai.settings.update` con `host=` sin prefijo de proveedor; la pista «us.» de `AiModelProbe` es de Bedrock y sale también con errores de Claude.
- [ ] Anthropic, casos límite de `AnthropicClient`: contenido vacío de usuario/asistente se envía tal cual (400), mensajes solo de sistema dejan `messages` vacío (400), `extraParams` puede inyectar `stream:true`, `listModels` solo lee la primera página; faltan tests de cuerpo enorme, `embedding(ANTHROPIC)` y errores de `listModels`.
- [ ] Prueba manual con Claude real (la hace el humano; clave solo en el portal).

## Vídeo S3 por el borde: fuera de alcance y pendientes (2026-10-15)
Contexto: [[0065-video-s3-entrega-por-el-borde]] · plan `docs/superpowers/plans/2026-10-14-video-s3-entrega-por-el-borde.md` · despliegue `docs/deploy.md` §22.
- [ ] Desplegar: Worker (`secret put` + `pnpm deploy`), `.env` del CT 103, `app` ×2 y los dos Workers del frontend (§22).
- [ ] Guarda `s3.<dominio>/*` en el Worker (404 a `/prv/`) si algún día la regla WAF desapareciera; hoy la regla cubre el agujero.
- [ ] Panel de métricas de reproducción (hoy registro y contadores por proceso); muestreo del informe si estorba.
- [ ] TTL del token ligado a la duración del vídeo (hoy 1 h fija; el reproductor renueva y reanuda).
- [ ] Lectura adelantada de un trozo en el Worker si la latencia entre trozos se nota en vídeos de alto bitrate.
- [ ] Medir en producción real el `startupMs` antes/después para una institución con vídeos S3.
- [ ] **Menores diferidos de la revisión de la preparación del vídeo (2026-10-15):** acotar el bucle `stco`/`co64` de `faststart` por el final de la caja; la sonda «no soportado» bloquea también un WebM que el Safari del docente no decodifica (texto pensado para MP4); con dos avisos solo se muestra el primero; tono del toast por comparación de cadenas; el `moov` se lee dos veces; `readBoxes` lee 16 bytes por caja (lento con miles de `moof`/`mdat`): ventanas de 64 KiB; probar a mano con un MP4 de OBS (clásico e híbrido) y uno HEVC de iPhone antes del despliegue.
- [ ] **Preparación del vídeo, fuera de alcance (2026-10-15, [[0066-video-s3-preparacion-en-el-navegador]]):** pósteres y miniaturas (captura en canvas al preparar; permitiría `preload="none"`); subtítulos (`<track>` ya soportado en `NativeVideo`); reinspección o resubida guiada de los vídeos S3 ya subidos (sin duración, `moov` donde esté); conversión `stco`→`co64` si el tope por vídeo supera los 4 GiB; WebM: leer la duración de la cabecera EBML cuando la sonda falle; recordar el aviso de bitrate por ítem (hoy solo el toast).
- [ ] **Menores diferidos de la revisión final (2026-10-15):** `Vary: Origin` siempre (hoy solo con origen permitido) y `Access-Control-Expose-Headers` para `<track>`; `strip()` de `signingKey` en `EdgeDeliveryProperties`; `useRef(new PlaybackMeter())` → inicialización perezosa; el `try` del 502 en `metadata()` del Worker debe cubrir solo `bucket.head`; constante compartida del «salto > 2,5 s» entre `PlaybackMeter` y `ProgressTracker`; `S3VideoEdgePlaybackFlowTest` con contexto propio (+10 conexiones); sin límite de tasa en `playback/report`.
- [ ] **Fallos preexistentes de la suite del backend en `origin/main` (`4481cee`), verificados en este sandbox:** `SubscriptionFlowTest.reconcilingTwiceChangesNothingTheSecondTime` compara un `Instant` con nanosegundos contra el que vuelve de Postgres en microsegundos (truncar a micros al comparar o al guardar); ~~`V18MigrationTest.{assetPurposeAcceptsForumAttachment,deletingCourseCascadesEverything}` y `V19MigrationTest.{deletingItemCascadesToActivityAndSpace,deletingSpaceCascadesToActivity}` cuentan filas globales~~ **resuelto el 2026-10-15:** los `count(*)` con la conexión de Flyway filtran por `tenant_id` (también los dos latentes de `AssignmentMigrationTest`); la suite completa dio 2406 pruebas sin fallos.

Volver a [[00-index]] · [[estado-actual]]
- [ ] Recortar el bundle de `/tenant/courses/[id]` (302 KB) y `/tenant/design` (301 KB) por debajo de 300 KB y quitar sus excepciones de 305 KB en `frontend/scripts/check-bundle.mjs` (el panel de métodos con MEMBERSHIP y la preparación del vídeo en el navegador, y el bloque «membership» de la portada, son candidatos a `next/dynamic`).

## Pendientes tras el despliegue de IA + cobros B y C + Worker de media (2026-10-15)
Producción en `main` (Flyway 31). Lo desplegado y verificado está en [[estado-actual]]; esto es solo lo que queda.

### Manual del dueño (nada de esto lo puede hacer un agente)
- [ ] **IA con Claude:** pegar la clave de Anthropic en el portal (Inteligencia artificial → Proveedores), «Probar» los 3 modelos Claude (inactivos), completar precios, activarlos y añadirlos a una cadena. La prueba con la API real nunca se ha hecho (`docs/deploy.md` §21).
- [ ] **PayPal sandbox:** credenciales y webhook en `/console/settings/paypal`; probar A (§20.5), B (§24.4) y C (§25.5). Para probar retiros sin esperar, bajar `billing.hold_days` a 0 en el portal.
- [ ] **Antes de dinero real:** revisión legal de los retiros (custodia de saldo de terceros, pago manual) y registrar webhook y credenciales **live** (distintos de sandbox).
- [ ] **Primera semana:** vigilancia con las consultas de §20.6, §24.5 y §25.6 (suscripciones `PAST_DUE`, saldos negativos, webhooks sin procesar, log del repaso de cobros cada 6 h).
- [ ] Borrar respaldos `/root/backups/pre-v27-20261014-2008.dump` y `pre-v28-20261015-1153.dump` pasados unos días estables (el segundo es el punto de retorno del despliegue).

### Verificación pendiente
- [ ] **Caché por trozos del Worker de media:** comparar operaciones de clase B en el panel de R2 tras varias reproducciones de la misma clase (la entrega por el borde y `delivery=edge` ya están verificadas; `startupMs=0` fue una sola muestra).
- [ ] **Rollback de IA:** además del SQL inverso hay que borrar las filas de `ai_call` con proveedor `ANTHROPIC`; la nota de rollback de §21 aún no lo dice.

### Técnicos
- [ ] Recortar el bundle de `/tenant/courses/[id]` (302 KB) y `/tenant/design` (301 KB) y quitar sus excepciones de 305 KB en `frontend/scripts/check-bundle.mjs`.
- [ ] Tests intermitentes: `BillingReconcilerTest` (causa desconocida) y `MailDispatcherTest.closeWaits…`; los 2 fallos de `forum.V18MigrationTest` ya están resueltos (ver arriba). Nuevos el 2026-10-15 en la suite completa (pasan aislados, sin cambios en `membership`): `LedgerServiceTest.amountsAreLong…` y `.refundsAreNegative…` y `MemberLifecycleTest.aRefundAddsANegativeEntry…` con saldo 0 en vez del esperado; sospecha, orden de pruebas y un ajuste de plataforma compartido (`billing.hold_days`, que `theHoldComesFromTheSetting` pone a 0) o la caché de ajustes.
- [ ] Commits de B y C con la línea «Claude Opus 5.5» en lugar de «Claude Sonnet 5.5» (cosmético; no reescribir historia en `main`).
- [ ] Detalle de retiros descifrado cargado en servidor (residuo de caché del router/bfcache), auditoría Q9 tras el commit, Q12 «Pagos» unificado sin `planCode`/`refundedAt`, capacidad del barrido (200 filas/6 h), SALE perdida o desordenada sin reconciliar, reembolso parcial marca todo el pago `REFUNDED`, latencia de hasta 6 h al cancelar por institución suspendida, `client_ip_hash` es dato personal seudónimo.


## Ficha del curso estilo Skool: siguientes propuestas (2026-10-15, [[0070-ficha-del-curso-estilo-skool-comunidad-como-portada]])
- [x] Feed: píldora «Escribe algo…» con avatar que abre «Nuevo tema» (al pulsar, no al enfocar); chips de categoría en vez de `Tabs`; fijados con borde cálido; tarjeta de tema con «Nuevo comentario hace X», avatares de quienes comentan y miniatura del primer adjunto (`participants` y `thumbnail` en `TopicSummary`) — hecho el 2026-10-15 en la rama `claude/modest-vaughan-f920ce`, [[0071-feed-de-la-comunidad-estilo-skool-pildora-chips-y-tarjeta]]; pendiente de fusión y despliegue.
- [ ] Participantes visibles para el estudiante (lista de solo lectura con avatar y rol): hoy `canViewEnrolments` guarda la pestaña y el endpoint.
- [ ] «Comienza aquí»: lista de 3 pasos (ver la bienvenida, presentarte en Presentaciones, completar el perfil), descartable, estado por usuario y curso (backend pequeño).
- [ ] Clasificación a 30 días por puntos del foro (temas, comentarios, reacciones recibidas) sobre los eventos que ya alimentan las insignias ([[0046-insignias-por-eventos-del-foro]]); widget bajo la tarjeta del curso.
- [ ] Contadores en la tarjeta del curso (miembros, activos esta semana, docentes) cuando exista endpoint; nada de «en línea» ([[0038-sondeo-en-lugar-de-tiempo-real]]).
- [ ] Ocultar la barra lateral al estudiante dentro del curso (como ya hace `/learn`) o `topbar` por defecto para instituciones pequeñas.
- [x] (hecho el 2026-11-16: 294 KB, ver arriba) Recortar `/tenant/courses/[id]` por debajo de 300 KB (319 hoy; excepción 325, subida por el calendario en [[0072-calendario-de-eventos-fase-1]]): candidatos, el panel de métodos con MEMBERSHIP y la preparación del vídeo (ya en backlog), y el chunk del muro con sus diálogos.

## Calendario de eventos: pendientes tras la fase 1 (2026-10-15, [[0072-calendario-de-eventos-fase-1]])
Fase 1 fusionada y desplegada (`docs/deploy.md` §26). Estado en [[estado-actual]].

### Tras el despliegue (fusionado y desplegado el 2026-10-15)
- [ ] Humo autenticado de `docs/deploy.md` §26.4, puntos 2–5, en el tenant `testing` (crear evento, verlo como alumno, `.ics`, aviso en la campana, respaldo con `stats.event` ≥ 1) y vigilancia de §26.5 la primera semana.
- [ ] Revisión a ojo contra el backend real (o el simulado de [[0070-ficha-del-curso-estilo-skool-comunidad-como-portada]]): pestaña, widget, diálogo y `/calendar` a 800 y 1440 px con un usuario en `America/Guayaquil`, otro en `UTC` (aviso solo si tiene `users:manage`) y otro con la zona vacía; zona obsoleta en navegación suave tras login/logout sin `router.refresh`.
- [x] Desplegar según §26 (hecho: respaldo `pre-v32-20261015-2156.dump`, ensayo sobre copia y Flyway 32 en producción; el relleno de `event:manage` dio 2 de 2 roles `MANAGER`).

### Backend
- [ ] Quitar una portada guardada (hoy `PATCH` trata `null` como «sin cambio») y barrido de portadas `EVENT_COVER` huérfanas, que cuentan en la cuota (misma deuda que `SITE_IMAGE`); portada no ligada a su autor ni curso. Ojo: la portada sustituida o la de un evento borrado **sigue accesible en su URL `pub/`** indefinidamente y sigue contando en la cuota.
- [ ] N+1 de audiencia (`isHiddenFor` por matriculado al avisar) y de entregas (lectura por curso en `DeadlineSource`): consultas en lote. `range` sigue construyendo `view()` por evento (≈7 consultas: curso, `canEdit`, `isHiddenFor`, matrícula, autor, portada, permisos): memoizar por curso y cargar autores con `findAllById` (`upcoming` ya recorta antes de construir las vistas).
- [ ] Título «Mañana: {0}» falso para recordatorios de eventos del mismo día (creados a menos de 24 h); cadenas en español en el bundle inglés de los avisos.
- [ ] Editores sin matrícula no ven los eventos de curso en `/calendar`.
- [ ] `PATCH` revalida la ventana con `startsAt` sin cambio; campos incoherentes se descartan sin 422; `canEdit` repetido en `view()`; código de `ADDRESS_MAX`. (Hecho en la ola final: solo zonas IANA y el título rechaza también `\r`.)
- [ ] Carrera: el `UPDATE` de `markReminded` no recomprueba `starts_at`; la rama sin transacción del notificador no tiene `try/catch`; `actorId` nulo en `event.created`; segunda conexión del pool en el `afterCommit` (`REQUIRES_NEW`).
- [ ] Expresión del enlace del evento duplicada en `EventController` y `EventNotifier`; `produces=text/calendar` da 406 con `Accept: application/json`.
- [ ] Recheck de cuota solo al pedir el ticket de portada; el tope por archivo de `EVENT_COVER` es el del material (`max_file_bytes`); claves de error de respaldo engañosas (duración y zona inválidas, inalcanzables desde los `Select`).
- [ ] Aserciones de `AssetTypePolicyTest` para `EVENT_COVER`.
- [x] Autoservicio de zona e idioma: hecho el 2026-10-15 en la rama `feat/zona-horaria-autoservicio` ([[0073-autoservicio-de-idioma-y-zona-horaria]]); fusionado en `main` (`cc5611fd`) y desplegado el mismo día (Workers `66c62e8a` y `3005bd9c`); falta probar el formulario con un alumno real en `testing`.
- [x] Tras [[0073-autoservicio-de-idioma-y-zona-horaria]]: idioma validado contra los de la institución, errores de zona e idioma en su campo, sugerencias y «Usar la de este dispositivo» también en el formulario del administrador, y los hallazgos de la revisión independiente (hidratación, cookie de idioma, UTC elegido como `Etc/UTC`) — hecho y desplegado el 2026-10-15 (`main` `9d64a6dc`).
- [ ] El alta de usuarios (`create` y la membresía pública) no valida el idioma contra los habilitados por la institución.

### Frontend
- [x] Diferir el diálogo «Nuevo evento»/«Editar» con `React.lazy` (no se monta al cargar): `/tenant/courses/[id]` bajó de 362 a 319 KB; excepción 325.
- [x] Recortar `/tenant/courses/[id]` (319 KB; excepción 325): hecho en la fase 3A ([[0075-calendario-fase-3a-vista-de-mes-y-recorte]]): 323 → 312 KB y excepción 315 (313 KB con la vista de mes y el recortador), difiriendo `ForumMarkdown` del detalle, los diálogos de matrícula y la preparación del MP4. Queda el panel de métodos con MEMBERSHIP si hace falta más margen para 3B.
- [ ] Validar el borrador del evento sin `zod` (≈34 KB que se descargan al abrir el diálogo; ya no cuentan en la ruta).
- [ ] `zonedLocalToIso` acepta minutos 60–99 (validar o exigir ida y vuelta); zona inválida lanza `RangeError` en vez de `null` (ya no llega: la zona del usuario sale de `getTimeZone()` y la del evento es IANA); horas inexistentes del hueco DST no uniformes; `isValidZone` admite offsets y alias.
- [ ] Los inputs de fecha de `lib/utils/datetime.ts` (tareas, horario, matrícula, fechas del curso) convierten con la zona del **navegador**, no con la del perfil: quien tenga una zona distinta en el perfil teclea una hora y ve otra en las listas.
- [ ] Sin `placeholderData` en `useCalendarRange` (parpadeo del esqueleto); esqueleto sin `role="status"`; salto de maquetación al aparecer el widget (sin esqueleto); la caja de día se lee «nov3» con lector de pantalla.
- [ ] `?evento=` suelto sin `tab=calendar` queda en la URL; vacío de «Entregas» con el texto de eventos; `useDeleteEvent` instanciado por tarjeta; `size-4` frente a `size-icon-sm`; llamada extra a `/me` en rutas sin `getMe`.

### Pruebas
- [ ] Backend: `V32MigrationTest` sin filas (CHECKs y RLS sin prueba directa); `between` con lista de cursos (cubierto de forma indirecta); bordes de solapamiento y de la ventana del recordatorio; validación de `CalendarProperties`; reglas sin prueba (`clearReminder`, cambio de tipo, curso inexistente 404, curso oculto, docente frente a evento de institución); 422 sin asertar `$.code`; rollback y ventana del notificador; `contains` → `containsExactly`; `UTC` de cuentas de plataforma en `/me`; portada de otro tenant, `complete` con otro propósito, cambio de tipo en edición, descripción sola; plegado multibyte del `.ics`.
- [ ] Frontend: cableado layout → `Providers` de la zona; TZ de las pruebas sin fijar (con `Asia/Tokyo` la prueba de agrupación sería real); `setInterval` de «Unirse»; `AlertDialogContent` y `onError` del borrado; prueba negativa del widget dependiente de tiempos; tapa de 3 del widget; Feb 30, hueco DST, `IN_PERSON` en enlaces y claves de hooks en `lib/calendar`.
- [ ] `event-dialog.test.tsx` y `calendar-tab.test.tsx` necesitan `testTimeout` de 20 s: acortar con `paste` en vez de `type` si la suite vuelve a acercarse.

### Docs
- [x] `docs/deploy.md` §26 (hecho en la ola final): decir que con los valores por defecto no se toca compose ni `.env`; quitar el nombre de la rama; indicar el rol dueño para las consultas de 26.5. Las variables `CALENDAR_*` no están en `docker-compose.api.yml` ni en `.env.example` (son opcionales).

### Fases siguientes
- [x] **Fase 2:** recurrencia (y editar «solo esta ocurrencia»): implementada en la rama `feat/calendario-fase-2-recurrencia` (V33), fusionada y desplegada el 2026-10-16; ver [[0074-calendario-fase-2-eventos-que-se-repiten]] y la sección «Calendario fase 2» más abajo.
- [x] **Fase 3 (cerrada con 3D; las cuatro partes fusionadas y desplegadas el 2026-10-16)** (spec `docs/superpowers/specs/2026-10-16-calendario-fase-3-diseno.md`): [x] vista de mes y [x] portada con recorte (3A, rama `feat/calendario-fase-3`, fusionada a `main` y desplegada en producción el 2026-10-16 (Workers frontend `e1036eee`, admin `c7834dea`); [[0075-calendario-fase-3a-vista-de-mes-y-recorte]]); [x] RSVP/asistencia (3B, V34, rama `feat/calendario-fase-3b`, fusionada y desplegada el 2026-10-16; [[0076-calendario-fase-3b-asistencia]], `docs/deploy.md` §29; menores en la sección «Calendario fase 3B»), [x] audiencia por cohorte (3C, V35, rama `feat/calendario-fase-3c`, fusionada y desplegada el 2026-10-16; [[0079-calendario-fase-3c-audiencia-por-cohorte]], `docs/deploy.md` §31; menores en la sección «Calendario fase 3C»), [x] feed de suscripción `.ics` (3D, V36, rama `feat/calendario-fase-3d`, fusionada y desplegada el 2026-10-16, Workers `0e44626c` y `b5301cab`; [[0080-calendario-fase-3d-suscripcion]], `docs/deploy.md` §32; R3 y menores en la sección «Calendario fase 3D»).

## Calendario fase 2: pendientes y menores diferidos (2026-10-15, [[0074-calendario-fase-2-eventos-que-se-repiten]])
- [ ] **Tras el despliegue (2026-10-16, `main` `ca83ccad`, Flyway 33):** humo autenticado de `docs/deploy.md` §27.3 en `testing` (serie semanal de 3, verla como alumno con un solo aviso, borrar una, mover la hora de toda la serie, `.ics?scope=ALL`, limpiar) y vigilancia de §27.5 la primera semana. Borrar `/root/backups/pre-v33-20261016-0835.dump` pasados unos días estables.
- [ ] **Antes de fusionar o justo después (re-revisión de la ola final, 2026-10-16):** mover «Todos» a un día ANTERIOR a una hora más tardía que la ocurrencia conservada de ese día da un 409 espurio («Ese día ya lo ocupa…»): el borrado de F5 empieza en `min(e.startsAt, next.startsAt)` y deja la fila de ese mismo día. Arreglo: borrar desde `min(e.startsAt, inicio del día local del ancla en la zona de la serie)` (o por `series_date >= primer día regenerado`) y una prueba con hora distinta. Rechazo seguro, sin pérdida de datos.
- [ ] La base del reescalado de «tras N veces» es el día actual de la fila editada y no su `series_date` (desprendida movida de día: el total pasa de 6 a 5; editar «Todos» desde una ocurrencia anterior a `start_date` borra filas conservadas sin descontarlas); precarga del frontend distinta del resultado del backend en movimientos hacia atrás sin regla nueva; el aviso de regeneración compara con la zona del evento y no con la de la serie; el mensaje de `CONFLICT` también sale en la carrera de dos conversiones.
Fase 2 fusionada y desplegada el 2026-10-16 (`docs/deploy.md` §27). Salen de las revisiones por tarea; el resto de pendientes de la fase 1 sigue en la sección anterior. Estado en [[estado-actual]].

### Antes de fusionar y desplegar
- [ ] Respaldo previo, ensayo de V33 sobre copia y humo autenticado de `docs/deploy.md` §27.1 y §27.3 en el tenant `testing`; vigilancia de §27.5 la primera semana.
- [ ] Ver el diálogo «Repetir», la elección de alcance y la tarjeta con un backend real a 800 y 1440 px, con un usuario cuya zona difiera de la del evento.
- [ ] **Presupuesto de bundle:** `/tenant/courses/[id]` en 323 KB frente a 325 (2 KB de margen). Recortar antes de tocar esa ruta (ver el pendiente de recorte de la sección de la fase 1).

### Backend: migración y generador
- [ ] `V33MigrationTest` solo comprueba `DataIntegrityViolationException`, no qué `CHECK` salta (`event_series_weekdays_ck`, `event_series_end_ck`, `event_series_pair_ck`); faltan bordes (`weekdays` 0 y 128, `interval_n` 0 y 5, `timezone` vacía o de más de 64) y el aislamiento RLS con `aulas_app`.
- [ ] `event.series_id` puede apuntar a una serie de otro tenant: solo lo impide la RLS; la capa de servicio debe cargar siempre la serie bajo el mismo tenant.
- [ ] `OccurrenceGeneratorTest`: faltan semanal multi-día con intervalo > 1 a mitad de semana, mensual con intervalo > 1 cruzando año, `until` exacto a 366 días aceptado y una serie de hora de pared en Madrid; `limits()` agrupa 12 aserciones.
- [ ] `OccurrenceGenerator.at()` no documenta el solape de horario (elige el desplazamiento anterior); `parseDays` distingue mayúsculas; el RED de `OccurrenceGeneratorTest` fallaba solo por compilación del `ErrorCode` nuevo (proceso: escribir antes la prueba de comportamiento).
- [ ] `SeriesStoreTest` solo prueba la ida y vuelta de `WEEKLY` con `count` (falta `DAILY` y `MONTHLY` con `weekdays` nulos, y `until`); local `keep` vestigial; el mapeo de `excluded_dates` no protege un elemento nulo (inalcanzable hoy).

### Backend: crear, editar y borrar
- [ ] Faltan pruebas de ocurrencia tardía fuera de la ventana, `freq` nula, `interval` ausente y formato `yyyy-mm-dd` de `until`; `YEARLY` y `XX` solo asertan el estado.
- [ ] La ruta del evento suelto no bloquea ni relee: una carrera con una conversión a serie da 500 por `event_series_pair_ck`.
- [ ] `Scope.parse(null)` da 422 para llamadas Java directas; `copyEdited` copia el lugar en bloque; `EventService` crece a unas 285 líneas (valorar extraer un colaborador de edición de series).
- [ ] Faltan aserciones de `sequence` y `clearReminder`, del código `EVENT_SCOPE_INVALID` con `scope=SOME`, de `series_date` intacto con `THIS` y del 200 del `PATCH` preparatorio; la prueba de concurrencia no cubre el bloqueo explícito.
- [ ] El 409 de «el día ancla nuevo lo ocupa una ocurrencia que se queda» sigue siendo `CONFLICT` genérico (el diálogo ya lo explica con `calendar.errors.CONFLICT`, que también saldría en la carrera de dos conversiones a serie): un código propio lo distinguiría.
- [ ] Una desprendida movida a otro día que vuelve a la serie con «Todos» conserva su `series_date` original: un cambio de hora posterior de toda la serie la devuelve a su día de la regla (decisión de la ola final, ver el ADR).
- [ ] El diálogo con «Todos» que mueve una serie semanal hacia atrás envía la regla con las veces que quedaban desde el día original; el backend solo reescala cuando no llega regla nueva. `remainingCount` tampoco descuenta los días excluidos.
- [ ] `.ics` de la serie: `endAt` usa `lastOfSeries` por `starts_at` y no el mayor `series_date` (raro: una desprendida pasada movida antes); doble `require` fuera de transacción; `writeAll` sin precondición documentada de lista no vacía.
- [ ] Con `scope=ALL` sobre una ocurrencia pasada solo se borran las futuras: la interfaz debe decirlo.
- [ ] Borrar un evento pasado ya no avisa `event.cancelled` (decisión de T6, ver el ADR): confirmar con el usuario si quiere el aviso.

### Frontend
- [ ] `countOccurrences` se exporta sin guardia de `interval` ≤ 0 (bucle infinito si se llama directo); el clamp de `interval` es silencioso; una fecha inválida cae en un jueves de 1970.
- [ ] Pruebas de `lib/calendar/recurrence`: semanal y mensual con intervalo > 1, `sameRecurrence` no semanal, idioma `en` y la zona de la prueba de zona sin fijar.
- [ ] Diálogo: sin prueba de cambio solo de hora (sin aviso); «Repetir» deshabilitado con «Solo este evento» sin explicar por qué; radios de fin con nombres «El» y «Tras»; clave `recurrence.times` sin uso; `draftFrom` duplicado al montar.
- [ ] `AlertDialog` compartido pinta ahora la descripción en un `div` (`asChild`): seguro para los unos 27 usos, pero un lector de pantalla lee las radios dos veces (están en `aria-describedby`); el alcance se reinicia en el clic y no en `onOpenChange`.
- [ ] Faltan pruebas de zona del evento distinta de la del visitante y del resumen de la serie en el detalle.

## Calendario fase 3A: pendientes y menores diferidos (2026-10-16, [[0075-calendario-fase-3a-vista-de-mes-y-recorte]])
Fase 3A fusionada a `main` y desplegada en producción el 2026-10-16 (Workers frontend `e1036eee`, admin `c7834dea`) (`docs/deploy.md` §28). Salen de las revisiones por tarea del registro de la ejecución; la revisión final de la rama ya se hizo y su ola de correcciones está aplicada (fusionada y desplegada). Estado en [[estado-actual]].

### Antes de fusionar y desplegar
- [ ] Humo de `docs/deploy.md` §28.3 en `testing` (vista de mes con `?vista=mes`, navegación, teclado, recorte de una portada) y ver la cuadrícula y el recortador con un backend real a 800 y 1440 px y en móvil.
- [ ] **Presupuesto de bundle:** `/tenant/courses/[id]` en 313 KB frente a 315 (2 KB de margen): 3B gastará ese margen con los botones de asistencia; recortar (panel de métodos con MEMBERSHIP) antes de subir la excepción.

### Tarea 1: recorte de la ruta
- [ ] Un fallo al cargar el chunk de preparación del MP4 salta la comprobación de códec (el vídeo se sube tal cual).
- [ ] El comentario de `dialog-loading.tsx` aún habla solo de `next/dynamic`.
- [ ] Un `import()` rechazado de los diálogos de matrícula queda cacheado hasta recargar la página (igual que antes).

### Tarea 2: cuadrícula y teclado (`month.ts`)
- [ ] Faltan pruebas de un mes de 5 filas, del bisiesto en RePág/AvPág, de RePág cruzando año, de Inicio/Fin en los extremos y cruzando mes, de `byDay` estable y vacío.
- [ ] `Date.parse` que da `NaN` no se filtra.

### Tarea 3: vista de mes (`MonthView`)
- [ ] El id fijo `month-day-heading`: usar `useId`.
- [ ] Un cambio de mes externo no limpia el día seleccionado.
- [ ] La bandera `moveDomFocus` puede quedar colgada.
- [ ] El foco de la cuadrícula se pierde al volver al estado de carga.
- [ ] Los títulos son `h3`; el del mes podría ser `h2`.
- [ ] `onClick` duplicado (`selectDay`).
- [ ] Faltan pruebas de los puntos `aria-hidden`, de los días atenuados, de Inicio/Fin/RePág dentro de la vista y la zona (TZ) sin fijar.

### Tarea 4: conmutador y URL
- [ ] `replaceState(null)` en lugar de `window.history.state` (como `course-view`).
- [ ] Cambiar de pestaña deja `vista=mes` en la URL.
- [ ] Sin pruebas del error y el reintento en Mes ni del `popstate` a nivel de `CalendarTab`.
- [ ] Recargar vuelve al mes actual: el mes visible no va en la URL.

### Tarea 5: recorte de portada
- [ ] Un arrastre lento se atasca en imágenes pequeñas porque el centro se redondea en cada movimiento.
- [ ] El paso de teclado es de 10 px de la fuente, sin acelerador.
- [ ] El `FileReader` de la codificación no se aborta al desmontar.
- [ ] Pruebas: el zoom se prueba con `change` y no con teclas, el mock del PUT usa `image/png` y no hay caso con alfa.

## Calendario fase 3B: pendientes y menores diferidos (2026-10-16, [[0076-calendario-fase-3b-asistencia]])
Fase 3B fusionada y desplegada el 2026-10-16 (`docs/deploy.md` §29; humo con sesión pendiente). Salen de las revisiones por tarea del registro de la ejecución (`.superpowers/sdd/2026-10-16-calendario-fase-3b-asistencia/progress.md`). Estado en [[estado-actual]].

### Antes de 3C
- [x] Antes de 3C (hecho en la Tarea 1 de 3C, `6e8bc163`: `Courses.isHidden` y `isHiddenFor` por usuario solo con el curso oculto): coste por usuario de `EventAudience.recipients` en `/attendees` de un curso oculto (Minor 3 de la revisión final): con la audiencia por cohorte, medirlo y, si hace falta, resolverlo en lote.

### Antes de fusionar y desplegar
- [x] Revisión final de la rama, fusión a `main` y despliegue (backend con Flyway 33 → 34 y luego Workers), con el humo de `docs/deploy.md` §29.3 en `testing` y un backend real.
- [ ] **Presupuesto de bundle:** `/tenant/courses/[id]` en 314 KB frente a 315 (1 KB de margen); cualquier cosa nueva montada al cargar la ruta obliga a recortar antes de subir la excepción.

### Tarea 1: V34 y respaldo
- [ ] La prueba de restauración solo compara `status` (no `user_id` ni `responded_at`).
- [ ] `V34MigrationTest` no prueba el aislamiento entre instituciones con un rol no dueño (`RlsInvariantTest` cubre la política).
- [ ] El `created_by` aleatorio de las pruebas depende de que `event.created_by` no tenga FK.

### Tarea 2: `AttendanceStore` y `EventView.attendance`
- [x] `canRespond` sin prueba para evento terminado, de institución o curso oculto en esa tarea (el fin lo cubrió la Tarea 3; institución y curso oculto, la ola de la revisión final en `AttendanceFlowTest`).
- [ ] `upsert` en bucle en vez de `batchUpdate`.
- [ ] El parámetro `attendance` sombrea el campo en el `EventService.view` privado.
- [ ] `view(e)` individual añade una consulta de agregado más `isHiddenFor`/`isEnrolled`.

### Tarea 3: servicio y API
- [ ] `clock.now()` se lee hasta tres veces por petición: `respond` puede dar 200 sin escribir si el evento termina entre `requireOpen` y `targets`.
- [x] `EventStore.seriesFrom` duplica `futureOfSeries` (borrado; `AttendanceService.targets` usa `futureOfSeries`).
- [ ] Un evento borrado entre la comprobación y la escritura da 409 (FK → `CONFLICT`); documentado en el ADR, sin prueba.
- [ ] Huecos de prueba: nombre no vacío, orden alfabético, `Cache-Control` de `/attendees` y 404 en `DELETE` para un evento ajeno.
- [ ] `attendees` de una institución carga todos los ids activos para contar `noResponse`.

### Tarea 4: botones en la tarjeta y el detalle
- [x] `disabled` durante la petición pierde el foco del botón (ahora `aria-disabled` y se ignoran los clics mientras está pendiente).
- [x] «También para las siguientes» sigue marcado tras responder: el siguiente clic repite `ALL`, también al retirar (se desmarca tras una respuesta con éxito).
- [ ] Los totales no llevan `aria-live`.
- [ ] Sin prueba del toast genérico, del estado pendiente ni de pulsar `NOT_GOING`.
- [x] Plural redundante en el `totals` de es (`# no` en ambas ramas).
- [ ] `useRespond` tipado `unknown`.
- [ ] El montaje de los botones en el detalle no tiene prueba propia.

### Tarea 5: lista de asistentes
- [ ] El botón «Ver asistentes» sin `aria-controls` ni `id` del panel.
- [ ] `showAttendees` no está ligado a `event.id` (teórico).
- [ ] Sin error boundary en el chunk diferido (igual que `LazyEventDialog` y `LazyMonthView`).
- [ ] El panel sin prueba del esqueleto ni de `noResponse = 0`.

## Calendario fase 3C: pendientes y menores diferidos (2026-10-16, [[0079-calendario-fase-3c-audiencia-por-cohorte]])
Fase 3C fusionada y desplegada el 2026-10-16 (`docs/deploy.md` §31; humo con sesión pendiente). Salen de las revisiones por tarea del registro de la ejecución (`.superpowers/sdd/2026-10-16-calendario-fase-3c-cohorte/progress.md`). Estado en [[estado-actual]].

### Antes de fusionar y desplegar
- [ ] Revisión final de la rama, fusión a `main` y despliegue (backend con Flyway 34 → 35 y luego Workers), con el humo de `docs/deploy.md` §31.3 en `testing` y un backend real.
- [ ] **Presupuesto de bundle:** `/tenant/courses/[id]` en 314 KB frente a 315 (1 KB de margen); cualquier cosa nueva montada al cargar la ruta obliga a recortar antes de subir la excepción.

### Tarea 1: arreglo previo de `EventAudience`
- [ ] El nombre `isHiddenIsStructuralAndIgnoresPermissions` no contrasta con `isHiddenFor` de un administrador con `viewhidden`.
- [ ] `Courses.isHidden` da `false` para un curso inexistente (cambia un `NOT_FOUND` por una lista vacía; inocuo).

### Tarea 2: V35 e interfaz `Cohorts`
- [ ] El mapeador de `CohortRef` está repetido cuatro veces en `CohortQueries` y `names()` crea `CohortRef` intermedios.
- [ ] Nombres de `java.util` calificados en `CohortQueriesTest`.
- [ ] `V35MigrationTest` no prueba la RLS con el rol de la app (`CohortQueriesTest` cubre `cohort`).

### Tarea 3: escritura de la cohorte
- [ ] Con «Todos», la ocurrencia editada recibe la cohorte nueva aunque sea pasada (mandado por el plan; documentado en el ADR).
- [ ] Faltan pruebas de `convertToSeries` con `audience` y de `$.events[*].cohort` en el rango.
- [ ] El comentario «(R3)» en `EventService` (~línea 160) y su condición son difíciles de leer.
- [ ] **Elegibilidad con una lista `IN` grande:** un curso con decenas de miles de matrículas chocaría con el límite de parámetros de PostgreSQL (ruling previo, aplazado).

### Tarea 4: predicado único de audiencia
- [x] **La asistencia `scope=ALL` no filtra los destinos por audiencia**: hecho en la ola de la revisión final, `AttendanceService.targets` filtra con `includes` (memorizado por (curso, cohorte)); prueba `attendanceAllSkipsOccurrencesOfAnotherCohort`.
- [x] `seriesForIcs` filtrado sin prueba: hecho, `seriesIcsCostDoesNotGrowWithOccurrences`.
- [x] El filtrado de listas hace consultas por evento: hecho en la ola de la revisión final, `EventAccess.visibleTo(viewer)` memoriza `canSee` por (curso, cohorte) en las listas y en `seriesForIcs`; prueba `visibilityFilterCostDoesNotGrowWithEvents`.
- [ ] La prueba del aviso `CREATED` no demuestra que el editor se excluye por cohorte (es el actor).
- [ ] El `Viewer` se calcula dos veces en algunas rutas de un solo evento.
- [ ] La aserción del espía depende del nombre del método `views`.

### Tarea 5: tipos, cliente y etiqueta
- [ ] Ternaria anidada en `EventOrigin` (`event-card.tsx`, ~línea 44).
- [ ] La etiqueta de cohorte no lleva `title` ni se trunca (igual que `courseName`).
- [ ] Sin prueba de la etiqueta en el detalle ni del hook `useEligibleCohorts` (ya sin el parámetro `enabled`, borrado en la ola de la revisión final).

### Tarea 6: selector «Para» en el diálogo
- [ ] La prueba «sin cohortes elegibles no hay Para» puede pasar antes de que llegue la respuesta.
- [ ] Sin prueba del 403 en `/calendar/cohorts` (evento con y sin cohorte).
- [ ] «Para» aparece al cargar la lista (salto de diseño).
- [ ] El marcador «—» no está en i18n.

### Revisión final de la rama (ola única, 2026-10-16)
- [x] Memo de `canSee` por (curso, cohorte) en listas y `.ics` (Important 1); asistencia `ALL` filtra destinos (Minor 1); texto genérico de `EVENT_SCOPE_INVALID` (Minor 2); código muerto `EventAccess.canSee(Row)` y parámetro `enabled` de `useEligibleCohorts` (Minor 4); §31.3 paso 4 de `docs/deploy.md` sin condicional.
- [ ] **Javadoc de `regenerate` (Minor 3, NO hecho en la ola aunque se marcó):** `EventService.java:211` dice que un ancla que sigue en el pasado conserva su cohorte; solo es así cuando el PATCH no trae `audience` (con `audience`, `updateSeries` ya la puso en `next`, como dicen R2 y el ADR-0079).
- [ ] **Retirar con `scope=ALL` filtra por audiencia:** las respuestas guardadas en ocurrencias que pasaron a otra cohorte ya no se retiran desde una ocurrencia de la cohorte vieja y siguen contando en los totales (aceptado en la revisión final; sin prueba ni nota en el ADR).
- [ ] **Elegibilidad con una lista `IN` grande (Minor 5):** lo natural sería un `JOIN` `withMembersEnrolledIn(courseId)` en `Cohorts` en vez de pasar todos los matriculados; solo importa en cursos con decenas de miles de matrículas.
- [ ] **Javadoc del contribuidor de respaldo y ida y vuelta (Minor 6):** el contribuidor de respaldo de eventos no menciona `cohort_id` y falta una prueba de respaldo y restauración de un evento con cohorte.
- [ ] **Pulido del frontend (Minor 7):** marcador «—» sin i18n, salto de diseño al aparecer «Para» y etiqueta de cohorte sin truncar.
- [ ] La vista de cada evento llama `access.canEdit` por evento en `EventService.views` (un `Materials.canEdit` por evento para un docente): memorizable por curso en el mismo `views`; previo a 3C.

## Calendario fase 3D: pendientes y menores diferidos (2026-10-16, [[0080-calendario-fase-3d-suscripcion]])

### Antes de fusionar y desplegar
- [x] Revisión final de la rama `feat/calendario-fase-3d`, fusión (`4611329c`) y despliegue según `docs/deploy.md` §32 (respaldo `pre-v36-20261016-2023`, ensayo de V36 en `aulas_v36test`, Flyway 36, Workers `0e44626c` y `b5301cab`), 2026-10-16.
- [ ] Humo con sesión de `docs/deploy.md` §32.3 (crear, `curl`, cohorte, Google Calendar, rotar, desactivar): pendiente de un usuario de prueba.
- [ ] Mirar a ojo en el navegador la maquetación y el foco de vuelta del diálogo «Suscribirse»: ni la revisión de la tarea 5 ni la final de la rama lo vieron en pantalla.
- [ ] **Idea del usuario (2026-10-16, no pedida aún):** en el detalle de un evento, un botón para copiar el enlace de la reunión en línea.

### R3: gobierno y detección del enlace (decisión del controlador, fuera de la spec)
- [ ] **Interruptor por institución** para permitir o prohibir los feeds de suscripción (hoy cualquier usuario `USER` puede crear el suyo).
- [ ] **Aviso por correo** al usuario cuando su enlace se genera, rota o desactiva (hoy solo queda `last_used_at`).

### Backend
- [ ] `touch` tras construir el cuerpo puede convertir un feed válido en 500 si falla: envolverlo y registrar sin el token.
- [ ] Las lecturas del feed van en tres transacciones de solo lectura, no en una.
- [ ] `link(Row)` está triplicado (`EventController`, `EventNotifier`, `FeedService`) y `IcsWriter.writeFeed` duplica la estructura de `writeAll`: extraer lo común.
- [ ] `FeedService` denso en pocas líneas (legibilidad).
- [ ] `hash(null)` lanza `NPE`: quien llama debe comprobar `FeedTokens.wellFormed` antes (la ruta pública lo hace); considerar que `hash` lo rechace con claridad.
- [ ] `FeedStore.replace` acepta cualquier `userId` (la RLS lo acota): quien llama debe pasar solo el usuario autenticado.
- [ ] Índice `calendar_feed_tenant_idx` extra (sirve a la cascada de `tenant`) y `UNIQUE` en línea de `user_id` junto a la clave primaria (PostgreSQL lo descarta al crear la tabla, así que no hay índice duplicado; quitarlo del SQL es solo limpieza): pulido.
- [ ] **Vigilar los `429` del feed tras desplegar** (el usuario aceptó 60/min el 2026-10-16: actuar solo si alguien reporta que su calendario externo no se actualiza; R9; `docs/deploy.md` §32.3): el límite es de 60/min por IP con un solo contador para todos los tokens, y los rastreadores compartidos de Google y Microsoft (misma IP) o la NAT de una escuela grande podrían topar con él. Seguimiento posible: un tope por IP más generoso más un tope por token.

### Frontend
- [ ] Sin guarda de `..` / `.` en `file` de la ruta de Next (el BFF tiene `isAllowedPath`); solo alcanzaría rutas públicas del backend. Además la query entrante se reenvía sin necesidad y `if-none-match` se reenvía sin devolver `ETag`.
- [ ] **Cerrar el diálogo durante crear o rotar pierde el enlace nuevo** (en rotar, el viejo ya está revocado): candidato a la ola final.
- [ ] El fallo del portapapeles es silencioso (sin pista de copia manual).
- [ ] El `aria-label` del campo del enlace repite el título del diálogo: falta una clave «Enlace de suscripción».
- [ ] `status.isError` sin reintento y cast `createdAt as string`.

### Pruebas
- [ ] El ayudante `token(url)` de `CalendarFeedFlowTest` corta por longitud sin comprobar el prefijo.
- [ ] Frontera exacta de 1 h de `touch` sin probar; «una sola fila» inferido y no contado; `OLD`/`NEW` como campos en estilo constante en `FeedStoreTest`.
- [ ] La prueba de la ruta de Next no fija el `Accept` forzado, ni los `204`/`304`, ni la ausencia de cabeceras; la de 502 solo vigila `console.error`. La de «olvida el enlace» no comprueba `MutationCache` con un cliente compartido.

## Rendimiento del frontend (2026-10-18)
- Fase 2b: `tagCache` (D1 o Durable Object) y `cachePurge` (token de zona) en `open-next.config.ts` para que `POST /bff/revalidate` purgue de verdad y se pueda alargar `revalidate` de tenant/tema/portada; al hacerlo, reconsiderar R2 como almacén de fondo midiendo la ruta fría ([[0082-rendimiento-fase-2-cache-incremental-por-colo]]).
- Borrar el bucket R2 `aulasvirtuales-next-cache` a partir del 2026-10-20 (`wrangler r2 bucket delete`), cuando la regla `caducar-todo` haya vaciado los objetos.
- Comprobar en 1–2 días que `cf-placement` ya es `remote-…` con el *placement hint* `hostname: api.aulasvirtuales.cloud` ([[0083-rendimiento-fase-3-cascada-ssr-y-placement-hint]]); si sigue `local-MIA`, revisar la documentación de Cloudflare (el hint hace `HEAD` contra el host) o quitar el hint.
- Fase 4 de [[rendimiento-frontend-diagnostico]] (región del backend) y cascadas de `useApiQuery` en el cliente: sin empezar.
- **Streaming con `<Suspense>` (fase 3, punto 6): medido el 2026-11-19, no conviene** ([[rendimiento-frontend-diagnostico]] §6, [[0133-la-guardia-primero-sin-rondas-en-serie]]). En su lugar:
  - [x] Aplanar las páginas de 2 rondas (2026-11-19, en el árbol de trabajo, **sin confirmar ni desplegar**): 27 archivos, las 18 medidas y 9 más con el mismo patrón. Medido después: 1 ronda; las notas del estudiante, 2.
  - [x] Guarda `frontend/src/app/no-serial-rounds.test.ts` (2026-11-19): falla si se espera algo que depende de `/me` antes de la guardia con carga, o si una guardia sin `load` entrega su `access`.
  - [x] Confirmar y desplegar lo anterior: `v2.15.1`, solo Workers (2026-11-19).
  - [ ] Medir en producción el antes y el después de una página de administración (con un usuario de prueba; hoy solo hay la estimación por rondas).
  - [ ] «Mis notas» del estudiante en una ronda: pedir `gradebook/me` a la vez que el acceso. Cuesta un 403 de más por visita de quien califica y hay que cambiar la prueba que afirma que no se pide. Decisión del dueño.
  - [ ] Ficha del curso y aula: pedir `material`, `progress`, `calendar/upcoming` y `groups/mine` en el servidor y sembrarlos como `initialData`; `certificate/me` sale una ronda después de las demás.
  - [ ] `/notifications` pide `unread-count` dos veces al cargar.
  - [ ] Medir las páginas que el seed no cubre (unidad, tarea, intento de cuestionario, SCORM, foro, `/admin/users/{id}`, `/admin/cohorts/{id}`; varias ya están aplanadas por patrón, sin medida) y los tiempos reales del backend en producción antes de descartar del todo un `<Suspense>` acotado.

## Proveedor de vídeo propio `VIDEO_SERVICE` (2026-10-27, implementado en `feat/video-service-provider`, pendiente de despliegue)
Spec `docs/superpowers/specs/2026-10-27-proveedor-video-service-diseno.md` §13 · [[0084-proveedor-de-video-propio-video-service]] · guion [[0008-despliegue-proveedor-video-service]].
- Subir el tope de `allowedOrigins` del servicio (50) o `PUT` incremental (cambio en `VideoProcessor`); hasta entonces AV envía los 50 primeros y audita `videoservice.origins.overflow`.
- Póster firmado en la lista de ítems (`poster.jpg` con token corto o endpoint de AV); hoy `thumbnail_url` nulo para `VIDEO_SERVICE`.
- Subtítulos: WebVTT desde `transcript.json` y que el embed del servicio los acepte, o `<vp-player>` en la página de AV con `tracks`.
- Tutor de IA con contexto del vídeo: consumir `Materials.videoKnowledge/searchVideoChunks` desde el módulo `ai`.
- Migración de vídeos S3/Bunny existentes al servicio (`source: {profile, key}` del mismo bucket, sin volver a subir).
- Edición del conocimiento por el docente (ocultar capítulos, corregir títulos) y visibilidad por ítem; reanálisis desde la consola de la institución con control de coste.
- Subida multiparte reanudable cuando el servicio la ofrezca.

### Seguimientos tras implementar (2026-10-27)
- ~~Publicar el SDK `video-sdk` en GitHub Packages o Maven Central y quitar `backend/libs-repo` (más su `COPY` en el `Dockerfile` y el repositorio `file://` del `pom.xml`) · [[0091-video-service-cliente-es-el-sdk-oficial]]. Fusionar `feat/video-service-sdk`.~~ **Hecho el 2026-12-02:** [[0147-video-sdk-desde-maven-central]]
Ver [[0085-video-service-webhook-como-disparador-y-sondeo-como-verdad]] … [[0090-video-service-barrido-de-abandonados-ampliado]] y [[aprendizajes]].
- ✅ (ola de correcciones final) `docs/deploy.md` §33 documenta el cerrojo de sesión `media-knowledge:<tenant>`; un `chunks.jsonl` con contenido y 0 líneas válidas cuenta como fallo y conserva el `arev` anterior; los fallos pasajeros (red, plazo, 5xx, 429) ya no cuentan para `INGEST_FAILED` (ruling R14); descarga de artefactos con política anti-SSRF; `pollDelay`/`originsSyncDelay` muertos fuera de `VideoServiceProperties`; la consola lee los dominios propios una vez por GET.
- Ingesta: el sufijo del id de trozo no se valida. ~~Un JSON de análisis mal formado o un id `vid_` inválido salen como fallo de red (status 0) y se tratan como pasajeros~~ — **resuelto** en `feat/video-service-sdk`: el JSON mal formado es `INVALID_RESPONSE` (definitivo) y un id inválido recibe 404 → vacío; ver [[0091-video-service-cliente-es-el-sdk-oficial]].
- Riesgo residual SSRF (DNS rebinding): `ArtifactUrlPolicy` de AV ya no existe; la política anti-SSRF de las descargas es la `ArtifactPolicy` del SDK (0.3.1), que conserva la misma ventana residual de DNS rebinding entre la validación y la conexión, cubierta por la comprobación del certificado https. Ver [[0094-video-sdk-0-3-limites-ayudas-y-descargas-en-el-sdk]].
- `VideoKnowledgeReady` se publica fuera de la transacción: un consumidor no debe usar `@TransactionalEventListener` sin `fallbackExecution`.
- Barrido de abandonados: `UPLOAD_SIZE_MISMATCH` y `UPLOAD_INVALID` no entran en `SERVICE_ABANDONED_ERRORS`; `Videos.lockAbandoned` documentado solo para Bunny; `upload_expires_at` no se refresca desde el `GET`.
- Orígenes: `cors=skipped` mezcla tres resultados; el estado de sincronización es en memoria por proceso; `corsRuleJson` con más de 100 orígenes muestra la lista concreta mientras el CORS real usa `*`.
- `project_id`: el escaneo `hasVideoServiceVideos` es por institución y tiene una carrera mínima entre comprobar y guardar.
- Webhook/fake: el fake no emite `video.upload_failed` ante un tamaño distinto; `postWebhookRaw` de 3 argumentos no envía `X-Video-Event`.
- Pruebas que faltan: reproducción `VIDEO_SERVICE` con configuración ausente o barra final en `delivery`; `complete` con 410/409/404/429; renovación 404; `VideoStatusChanged` una sola vez; 404 de markdown en curso oculto; sin robo de foco en el panel de conocimiento; estado `origins.failed` en la tarjeta de la consola.
- Frontend: guarda de renovación en curso para `tokenexpired` solapados; sin interfaz de reintento tras renovar mal; `playerOrigin` sin comprobación de deriva; `onError` sin uso en `VideoPlayer`; la fila de capítulos hace memo fallido con hijos fragmento (acotado por nº de capítulos); conceptos en la pestaña Resumen (el spec los quería aparte); el panel se activa por `hasKnowledge` y no solo por `READY`; texto genérico para `VIDEO_UPLOAD_EXPIRED/NOT_PENDING`; sondeo de `CREATED` ruidoso; cancelar durante la ventana de reintento del 409 sin prueba.
- Spec §7: el texto dice «allow por defecto» para el iframe, el código lo mantiene; corregir el texto. `VIDEO_SERVICE_ORIGINS` va a `frame-src` y `connect-src` (R10) aunque el §7.7 solo pedía el bucket en `connect-src`.
- e2e `video-service`: sobrescribe los ajustes reales del servicio en la base de desarrollo (usar una base desechable; falta la línea en el README). Specs antiguos de e2e con la pestaña «Comunidad»/«Aula» están obsoletos desde antes de la rama.
- Pendiente del límite de tasa: `HEAD` esquiva el limitador en rutas `@GetMapping` (corregido en la búsqueda de vídeos; sigue en `/api/public/site/*` y `/api/public/membership`).
- Corrección: un reescrito de CORS fallido SÍ se reintenta en la siguiente sincronización (`lastCorsCustom` solo se fija si sale bien); la nota anterior era errónea.
- Menores diferidos que siguen abiertos tras la revisión final: los de las líneas anteriores (barrido de abandonados, `cors=skipped`, estado en memoria, carrera de `project_id`, fake de webhooks, pruebas que faltan, frontend, texto del spec §7, e2e, `HEAD` en el limitador).
- Del §13 del spec, ya anotados arriba: migrar vídeos S3/Bunny existentes, subtítulos en el embed, póster firmado, contexto del tutor de IA, editor del conocimiento, subida multiparte, tope de 50 orígenes.

## Subtítulos y transcripción bajo demanda: pendientes (2026-10-28)
- Ejecutar y actualizar el e2e de `material-video-service` (no se ha corrido en la rama `feat/video-subtitulos-sdk-0.2.0`).
- ~~Publicar el SDK 0.2.0 en GitHub Packages o Maven Central y quitar `backend/libs-repo` (ya anotado tras [[0091-video-service-cliente-es-el-sdk-oficial]]).~~ **Hecho el 2026-12-02:** [[0147-video-sdk-desde-maven-central]]
- Refrescar `analysis_status` local ante `409 ANALYSIS_EXISTS` en la petición de transcripción.
- La vista de alumno (docente en vista de estudiante) no autoactualiza «Transcrito».
- Presupuesto de bundle: `/tenant/courses/[id]` a 318/318 KB, sin margen; y aviso de Next 16.4.0 sin resolver.
- Menores aparcados que siguen abiertos: 404 de no miembro sin prueba en `POST /items/{itemId}/knowledge/request`. (Resueltos en la pasada final: texto de registro, aserción de auditoría y prueba de `reanalyze`.)
- «Volver a transcribir» no muestra progreso mientras `hasKnowledge` sigue en `true` (el vídeo conserva el conocimiento del `arev` anterior) y `videoKnowledgeKey` no se invalida tras la ingesta del segundo análisis (`a2`): el panel puede enseñar el texto viejo hasta que caduca la caché de 5 min.
- `subtitleLanguages` y `storyboard` solo se refrescan cuando AV vuelve a leer el vídeo del servicio (no hay relleno de vídeos anteriores ni aviso del servicio): ver [[0092-video-service-sdk-0-2-0-subtitulos-y-transcripcion-bajo-demanda]].
- Ver [[0092-video-service-sdk-0-2-0-subtitulos-y-transcripcion-bajo-demanda]].
- Aula cómoda ([[0093-aula-comoda-poster-en-endpoint-aparte-y-mini-reproductor-css]]): lectura lateral (opción B del diseño), tokens de alcance solo-póster (pedirlos al servicio de vídeo), resaltar el capítulo activo, y comprobar en navegador real el mini reproductor (escritorio y móvil) y las miniaturas.
- Presupuesto de bundle: `/tenant/courses/[id]` en 319/319 KB, sin margen (la excepción subió de 318 a 319).

## SDK 0.3.1: pendientes (2026-10-30)
- Distinguir en «Transcribir» el techo de la plataforma del del proyecto con `budgetScope()`/`budgetWindow()` (hoy el `429 BUDGET_EXCEEDED` da un único mensaje; exige código y texto nuevos). Ver [[0094-video-sdk-0-3-limites-ayudas-y-descargas-en-el-sdk]].
- Probar contra el servicio real las descargas de artefactos y el tamaño de un análisis frente al tope de 256 KB.
- ~~Publicar la SDK 0.3.1 (hoy solo en `backend/libs-repo`, tag `sdk-java-0.3.1`).~~ **Hecho el 2026-12-02:** [[0147-video-sdk-desde-maven-central]]
- `VideoServiceTransport.headStatus` usa `request-timeout` directamente (no pasa por el SDK).
- A mencionar a VideoProcessor: `RESOLVER_THREADS` del SDK es un pool de plataforma en caché (sin tope), así que una resolución DNS colgada puede acumular hilos del SO. Y `VideoServiceTransport.headStatus` sigue usando `request-timeout` a través del cliente del JDK.

## Reuniones RealtimeKit: seguimientos (2026-11-03, [[0095-reuniones-realtimekit-grabadas-a-r2]])
- [ ] **«Subtítulos y búsqueda» sobre una grabación publicada:** `createVideo` al servicio de vídeo con `source: {profile, key}` (el bucket principal ya es origen registrado) y pasar el `media_video` a `VIDEO_SERVICE` al estar listo. Siguiente proyecto tras el plan.
- [ ] Cobro por minutos de reunión y grabación (RealtimeKit factura por participante-minuto y minuto grabado); hoy solo el interruptor `meetings_enabled`.
- [ ] Retención automática de grabaciones no publicadas y su tamaño en la consola.
- [ ] Idioma del kit de UI (si Cloudflare lo expone) y tema con los colores de la institución.
- [ ] Invitados externos por enlace, sala de espera, grabación manual; asistencia automática desde `meeting.participantJoined`.
- [x] **Next.js 16.4.0 con avisos de seguridad (2026-11-04):** decidido por el usuario; actualizado a 16.4.5 (rama `chore/nextjs-16.4.5-seguridad`). Cubría GHSA-2464-fhr4-w9xw y GHSA-673q-mjm6-r5xr (RCE, críticas) y GHSA-p3m5-59mp-jv5r (DoS, alta). Fusionado en `main` (`cc0f7e97`) y desplegado el 2026-11-04: Workers `aulasvirtuales-frontend` (`042d7f3c`) y `aulasvirtuales-admin` (`7a7eb8b6`).
- [x] **Auditoría de dependencias del frontend (2026-11-04):** `pnpm audit` pasó de 15 moderadas y 11 altas a 0 en la rama `chore/dependencias-seguridad-frontend` (fusionado en `main` `00d34ab9` y desplegado el 2026-11-04: Workers `aulasvirtuales-frontend` `f32dbc58` y `aulasvirtuales-admin` `eeff3de1`; versiones anteriores `042d7f3c` y `7a7eb8b6` por si hay que volver atrás con `wrangler rollback`): `zod` 4.6.7, `@opennextjs/cloudflare` 1.20.16 (sin el parche local), `wrangler` 4.157.0 y `overrides` de pnpm para `uuid`, `undici`, `body-parser`, `qs`, `glob` y `minimatch`.
- [ ] **Verificar la sala en staging** (tarea 0 del plan, `docs/deploy.md` §34.5): tipo de `storage_config`, JSON real del webhook, `realtimekit_bucket_config`, `CopyObject` entre buckets, orígenes del kit y `style-src`, clave pública del webhook, idioma, presets, nombres de campo de `createMeeting`/`addParticipant` y rutas `data.id`/`data.token`, la sonda `GET …/presets` y el evento `roomLeft`/`LeaveRoomState` del kit (10 puntos en §34.5).

## Reuniones RealtimeKit: menores diferidos de la revisión (2026-11-04)
Salidos de la revisión por tareas ([[0095-reuniones-realtimekit-grabadas-a-r2]]); se omiten los puramente cosméticos.
- **T1:** `event_recording` fuera de los respaldos: un `BackupContributor` si se quiere restaurarlas.
- **T2:** el cliente no recorta `maxSeconds` (lo hace el servicio de reuniones); `FakeRealtimeKit` no valida ids de reunión; sin tests de ruta/`persist_chat`/picture; `close()` del cliente HTTP espera las peticiones en vuelo.
- **T3:** el `PUT …/tenants/{id}/meetings` acepta `{}` sin `@Valid/@NotNull` (falla cerrado: apaga); carrera de primera creación de `tenant_quota`; sin test de coexistencia con `video_provider`.
- **T4:** `clearMeeting` corre en cada ocurrencia que cambia aunque no haya proveedor; sin tests de `scope=ALL` moviendo hora, `regenerate`/`convertToSeries` con proveedor ni de `THIS` que separa una ocurrencia con proveedor; `copyEdited` con `""` en un evento sin proveedor podría copiar kind/URL/address a las ocurrencias; `Materials.meetingsEnabled()` añade una lectura de cuota por página de calendario.
- **T5:** ante una caída de RealtimeKit cada primera entrada concurrente hace su propia llamada fallida (acotado; un circuit breaker queda para el futuro); sin prueba de mutación de `meetingIsCreatedOnce` quitando `FOR UPDATE`; sin test del NOT_FOUND por borrado entre lectura y bloqueo.
- **T6:** `meeting.started` tardío tras `meeting.ended` deja el evento «en curso» hasta el barrido (aceptado); sin test de entrega duplicada concurrente ni de cuerpo chunked; sin cota máxima de la clave obsoleta del verificador durante una caída persistente del endpoint de claves.
- **T7:** el `ScheduledThreadPoolExecutor` del vigilante sin `setRemoveOnCancelPolicy(true)` (tarea cancelada en cola hasta 30 min); `fromBucket` propaga `S3Exception` cruda ante 403 en el HEAD del origen; sin filtrado SSRF de hosts (solo recibe URLs de la API autenticada); R2 real (`CopyObject` entre buckets, multipart) solo con mocks.
- **T8:** duplicados de encolado sin set de en-vuelo; notificación de «grabación lista» en transacción aparte (at-most-once ante caída entre `READY` y el aviso); sin tests de `error` malformado, cola llena ni aislamiento por fila.
- **T9:** `regenerate` (editar la serie) borra ocurrencias futuras que pueden estar ya grabadas sin limpiar sus assets, y las cascadas por borrado de curso/tenant tampoco; `publishRecording` confía en el `size` del llamador (no lo compara con el asset); `delete` de una grabación comprueba el estado sobre la fila leída antes (carrera teórica con un reintento de `FAILED`); sin test de docente de OTRO curso, de borrado `THIS`, ni de asset de propósito/tenant erróneo; Javadoc de `RecordingPublisher.publish` desactualizado.
- **T10:** `webhookUrl` lee un `@Value` propio en vez de `RealtimeKitProperties`; `webhookUrlEndsWithPath` con dominio fijo (frágil si `APP_BASE_DOMAIN` está en el entorno); sin test de que `/test` audita `calendar.realtimekit.test` ni de la auditoría al borrar un campo.
- **T11:** faltan tests de borrador obsoleto (PLATFORM→IN_PERSON en el mismo diálogo), de IN_PERSON→PLATFORM, de serie `scope=ALL`, de doble clic en confirmar y del borde inclusivo de `closesAt`; `meetingsEnabled` con defecto `false` en EventCard/MonthView/EventDetailDialog/OwnerActions (un llamador que lo olvide oculta la opción en silencio) y `?? false` mientras carga un rango nuevo; revisar visualmente el campo URL a ancho completo.
- **T12:** `realtimeSource` acepta `https://*.com` (comodín de TLD; solo env del operador): exigir ≥ 2 etiquetas tras `*.`; el test «no pide el token dos veces» no usa `<StrictMode>`; `HTTPS://` en mayúsculas pasa la regex pero no genera gemelo `wss`; la pantalla de carga de la sala sin `<h1>`/`<title>`; `backHref` sin `encodeURIComponent` del `courseId`; la sala no se ha abierto en un navegador.
- **T13:** `expiresAt` del playback ignorado (tras 1 h el seek falla hasta reabrir); dos grabaciones del mismo día con el mismo nombre accesible; sin tests de doble clic en Publicar, parada del sondeo al colapsar ni 403 en la lista.
- **Oleada de arreglos finales (2026-11-04) — diferidos explícitos de la revisión final:**
  - **Límite de tasa en `meeting/join`:** NO por IP: una clase de un colegio comparte IP por NAT y 30 alumnos entrando en un minuto no deben bloquearse; si se hace, por usuario (cada llamada ya está acotada a 15 s y exige sesión y evento visible).
  - **Tombstone/ventana contra `UPLOADED` tardíos de grabaciones ya borradas:** un webhook retrasado (o la retención de 7 días de RealtimeKit) puede reinsertar la fila de una grabación que el docente borró; ignorar los `UPLOADED` de ids borrados durante un plazo.
  - **Enmascarar `toString` de los DTO de ajustes preexistentes** (`StorageUpdate`, `VideoServiceUpdate`, `BunnyUpdate`): imprimen secretos si Spring MVC los loguea a DEBUG/TRACE (`RealtimeKitUpdate` y `MeetingJoin` ya lo hacen).
  - **Sondeo y estado de las grabaciones:** el panel «Grabaciones» sondea cada 30 s mientras haya filas en curso y un sondeo fallido conserva la lista con un aviso; el barrido del backend cierra lo que el webhook no cerró a los 30–45 min y un intento de importación fallido se reintenta en ≈5–20 min (solo una caída del importador tarda ≈50–65 min). Si se quiere tiempo real, un SSE/evento en vez de sondeo.
- **T14:** «Probar» envía `getValues()` sin pasar por zod/trim; carrera: el resultado de un test antiguo tras editar; el titular `testOk` «Todo en orden» sobrestima (las claves de la bandeja tecleadas no se ejercitan); el `detail` 422 del servidor va en español en la UI inglesa; sin test de las dos ramas `.catch(()=>null)` de `page.tsx` ni de los 8 mapeos de `field`.

## Despliegue, respaldos y entorno de desarrollo: menores diferidos (2026-11-04)
Salidos de la revisión por tareas de [[0096-despliegue-por-imagenes-y-respaldos-automaticos]] (plan `docs/superpowers/plans/2026-11-04-docker-dev-despliegue-y-respaldos.md`, Tareas 1-9); una línea por tarea, sin los puramente cosméticos. Estado de la implementación en [[estado-actual]]. **Los de la Tarea 9 conviene triarlos antes de fusionar a `main`.**
- **T1 (`backup.sh`):** el manifest se escribe con sustituciones de comando dentro del heredoc, que ocultan un fallo de `sha256`/`bytes` (calcular antes en variables); un `.<sello>-<etiqueta>.dump.tmp` en claro sobrevive a un SIGKILL o reinicio (barrerlo al arrancar); sin candado entre el `pre-deploy` y el timer de 6 h (la rotación podría borrar el dump recién hecho; `mkdir`/`flock`); la rotación excluye solo `-pre-deploy-` (una etiqueta exactamente `pre-deploy` rotaría); `for f in $SECRETS_FILES` con globs o vacío; los secretos toman la fecha de otra llamada a `date`; `flyway_version` nulo pasa en silencio; `ping_hc` registra la URL completa; `in-docker.sh` sin fijar la versión de alpine y con `postgresql17-client` sin uso.
- **T2 (`restore.sh`/`restore-check.sh`):** `restore-check` oculta la causa real en `latest_dump`; si falla el borrado de la base de comprobación no falla la comprobación; el `/tmp` de un dump remoto puede exceder un tmpfs pequeño; quedan `/tmp/av-restore-*` tras un SIGKILL; una suma `sha256` vacía se salta (`restore-lib.sh:91`); conversión a entero de `flyway_max`; rama «sin `aulas` previa» sin test; `read -r` y espacios; el mensaje de `swap_recover` tras `COMMIT` pero antes de `SWAP_IN_PROGRESS=0` es engañoso; el fallo «no hay `aulas` previa» imprime un renombrado que no puede funcionar; la aserción «falló en el intercambio» es débil por sí sola. Un SIGKILL a mitad del cambio puede dejar `ALLOW_CONNECTIONS=false` en `aulas` (documentado en `infra/bin/README.md`).
- **T3 (`status.sh`/cron):** algunos errores de cron esquivan el log (el `>>` va solo en el último comando); la limpieza de imágenes carga el entorno de respaldos sin necesitarlo y cuenta etiquetas, no imágenes; sin `flock -n` en las líneas de cron entre respaldo, `restore-check` y `pre-deploy`; la línea `apt` del README omite `python3`/`cron`; el ejemplo `SECRETS_FILES` nombra `/opt/aulasvirtuales-env/deploy_key`, que puede no existir (verificar el comportamiento de `backup.sh` con una ruta ausente); el archivo de log nace 644 (usar `install -m 600`); no se comprueban los permisos del archivo de entorno ni de la clave de verificación; `RECLAIM_LIMIT_GB` por defecto no probado, ceros a la izquierda en aritmética octal, análisis «todo o nada» de las filas recuperables, sin `timeout` en `docker system df`, y «Reclaimable» cuenta el volumen de la BD si la pila está parada.
- **T5 (`seed.sh`):** la idempotencia de eventos real es de ~87 días (se crea a +7 d con ventana de 80 d); un fallo de análisis en `seed.sh:150` se trata como «ausente»; el Python se arma empalmando variables de shell; **sin guarda contra un `API_BASE` no local** (registraría `demo` con una contraseña conocida en un host real: rechazar no-localhost sin `--force`, y que `--help` muestre el aviso); `TENANT_HOST` falla con `127.0.0.1`/`[::1]`; `--check` cuenta solo los 100 primeros cursos y no verifica el estudiante 2.
- **T6 (`Makefile`):** un `YES=1` exportado desactiva en silencio las confirmaciones de `reset` y `deploy-workers`; `WORKERS=` acepta solo `media` exacto (un error de escritura despliega solo el frontend: añadir `$(error)`); `FRONTEND_ARGS` va entre comillas simples dentro de `sh -c`; la receta de `deploy-workers` es difícil de leer (comentar el equivalente manual); las variables de puerto y los volúmenes de caché solo figuran en la cabecera, no en `make help`; el aviso de `seed` fija `demo.localhost`.
- **T7 (`MigrationHeaderTest`):** el patrón `^V(\d+)__.*` ignora versiones como `V41_1__x.sql` (ninguna existe; usar `^V(\d+)(?:_\d+)*__.*`, como ya hace `migrations.sh`); un BOM UTF-8 antes de la cabecera se marca aunque Flyway lo tolera (falla seguro); sin pruebas de CRLF, primera línea en blanco, archivo vacío ni nombres que no coinciden; el escaneo usa `classpath:` y no `classpath*:`.
- **T8 (`compose.prod.yml`/docs):** el comentario de cabecera dice que `--scale` con `deploy.replicas` «deja estados inconsistentes» (inexacto: `--scale` manda; el motivo real es mantener una sola fuente de verdad) (el resto de menores de esta tarea se corrigieron en la Tarea 10).
- **T9 (`deploy.sh`/`rollback.sh`):** el respaldo corre **después** del checkout (compose nuevo con `.env` viejo; seguro, pero la red de seguridad sale de una etiqueta sin comprobar y el manifest registra el `git describe` de la etiqueta nueva: hacerlo antes); el humo por Caddy va por el DNS público (falso negativo por *hairpin*: `curl --resolve api.<dominio>:443:127.0.0.1`); `umask 077` se hereda en `git checkout -f` (archivos del árbol 600 rompen el script de inicio de Postgres: `(umask 022; git …)`); `.previous` se escribe antes de confirmar el despliegue (uno abortado pierde el destino de rollback; escribirlo en `activate_version`); `scale_up` hace `up -d --scale app=N` sobre **todos** los servicios (recrearía `postgres` si cambió su definición: nombrar servicios); la guía de restauración del rollback solo vale para un paso atrás y no avisa de que restaurar descarta las escrituras posteriores al dump; `rollback.sh` no recrea Caddy ni actualiza `.caddyfile.sha256`, no hace `git fetch` y hace `git checkout` antes de `set_env_var` (si falla la escritura el árbol queda en el destino); sin pista de rollback si INT/HUP/`errexit` ocurren tras el punto de no retorno (por eso se usa `tmux`); `$pending` sin comillas en `printf`; `PREVIOUS`/`CURRENT` leídos del `.env` sin pasar por `valid_tag`; el aviso de bloqueo obsoleto podría comprobar el pid con `kill -0`; el temporal `.env.XXXXXX` (0600, copia de los secretos) puede sobrevivir a un INT/TERM entre `mktemp` y `mv`, y `mv` cambia propietario/grupo del `.env`; la comprobación de anidadas por árbol de etiqueta es más estricta que la posterior al checkout.

### Acciones pendientes del operador (plan, Tarea 11; nada se ha ejecutado en el servidor)
Procedimiento: `docs/deploy.md` §6.12. Resultados: `memory/knowledge/infra-produccion.md` («Registro»).
- [x] **Clave privada `age` del usuario** — hecho el 2026-11-15: clave nueva creada con `age-keygen` en su Mac y guardada en su gestor de contraseñas (la anterior se había perdido). Su pública es la `AGE_RECIPIENT` del servidor desde ese día.
- [ ] **Usuario:** copiar `SETTINGS_MASTER_KEY` al gestor de contraseñas (también viaja dentro del tar de secretos en R2, cifrado a su clave).
- [x] **CT 103 en el `vzdump`** del host: comprobado el 2026-11-15 (último, 2026-11-14 02:27, 4,29 GB, `keep-last=4`).
- [ ] Ampliar el disco del CT 103 (20 GB, 43 % usado el 2026-11-15): no urgente.
- **Revisión final (a corregir pronto):** candado de ejecución entre el respaldo programado y el `pre-deploy` (`flock` en cron o en `backup.sh`); tomar el respaldo ANTES del `checkout` (hoy usa el compose nuevo con el `.env` viejo y el manifest anota la etiqueta nueva); los volcados `pre-deploy-*` no rotan en local (conservar los 3 últimos); `rollback.sh` muere en vez de rechazar con guía de `restore.sh` cuando hay migraciones no enteras, y no recrea Caddy ni actualiza `.caddyfile.sha256`; `scale_up` toca todos los servicios (nombrar `app platform-app`); en disco lleno el volcado truncado puede pasar la comprobación del índice (`pg_restore --list`): comprobar espacio libre y avisar si el tamaño cae < 50 % del anterior; el humo de Caddy por DNS público (`curl --resolve`); la guía tras `restore.sh` (`deploy.sh <app_version>` reconstruye y falla con `latest`/`unknown`: usar `up -d --no-build`); `seed.sh` sin guarda contra `API_BASE` no local; `Makefile` con `WORKERS` mal escrito despliega solo el frontend; cabecera de `compose.prod.yml` aún dice `--env-file infra/.env`; log de cron 0644; `ping_hc` registra la URL completa; `MigrationHeaders.java` ignora `V41_1` mientras `migrations.sh` lo trata como `breaking`; falta `.github/PULL_REQUEST_TEMPLATE.md` con «`make check` en verde»; `pg_dumpall --globals-only` no implementado (los roles los recrea `infra/postgres/init-prod/01-app-role.sh`).
- `docs/deploy.md` y los runbooks usan `docker exec infra-app-1 …`: tras cada despliegue las réplicas se llaman `infra-app-N` con N variable (hoy `app-2` y `app-3`); usar `docker compose … exec app` o `docker ps --filter name=infra-app`.
- [x] Bucket R2 `aulasvirtuales-backups` — hecho el 2026-11-15: Bucket Lock de 35 días, ciclo de vida (prefijo `20` a 60 días, `secrets-` a 180) y token `Object Read & Write` limitado a ese bucket, cargado con `/root/av-r2-keys.sh` en el CT 103.
- [ ] Crear el bucket R2 de desarrollo `aulasvirtuales-dev` con CORS y ciclo de vida de 30 días, y repartir sus credenciales fuera del repositorio.
- [ ] Alta en Healthchecks.io (`jparedes@kiwikoders.com`; segundo contacto abierto) con tres chequeos (respaldo 6 h, `restore-check` 7 d, `status` 1 d), más la comprobación externa de `api.`, `testing.` y `admin.`.
- [ ] **Transición a «puller» (primero; orden exacto en `docs/deploy.md` §6.12):** directorio `/opt/aulasvirtuales-env` y deploy key `/opt/aulasvirtuales-env/deploy_key`, copiar el `.env` allí (con `APP_VERSION`), sustituir `/opt/aulasvirtuales` por el clon (`core.sshCommand` con la deploy key), conservar `/opt/aulasvirtuales.viejo` hasta el primer despliegue, `FLYWAY_VERSION_OVERRIDE=0` solo si no existe la tabla de Flyway, primer despliegue con una etiqueta **sin migración** (`--dry-run` antes), `status.sh` limpio y humo de `docs/deploy.md` §6.7.
- [x] **Respaldo remoto** — hecho el 2026-11-15 13:56 UTC: `BACKUP_REMOTE=r2:aulasvirtuales-backups`; `backup.sh manual` subió dump (8,5 MB), manifiesto y `secrets-20261115.tar.age`; descifrados en el Mac del usuario con su clave (`PGDMP`; tar con `.env` y `deploy_key`); `restore-check.sh` correcto (Flyway 57, conteos iguales). El cron de cada 6 h ya sube a R2.
- [x] Anotar tamaño de la BD y duración del volcado para confirmar las 6 h (2026-11-15: dump 8,5 MB cifrado, volcado en 2 s; con estos datos 6 h sobra).
- [ ] **Restauración completa cronometrada** (CT desechable o local) y anotar el RTO real; repetirla cada trimestre.
- [ ] Prueba de alerta (parar un servicio 2 minutos), primer `make deploy-workers` real (no se ha ejecutado nunca) y las pruebas E2E que suben archivos contra el bucket de desarrollo.
- [ ] Al terminar, cerrar los pendientes antiguos: «ampliar disco», «CT 103 a `vzdump`» y «copia de `SETTINGS_MASTER_KEY`» ([[infra-produccion]]).

## Curso por unidades: no objetivos y menores (2026-11-05)
Decisión en [[0097-curso-por-unidades-y-apartados]]; spec `docs/superpowers/specs/2026-11-04-curso-por-unidades-diseno.md` §2. Estado en [[estado-actual]].

**No objetivos de la entrega (spec §2)**
- [x] Cuestionarios con intentos y tiempo («2 intentos permitidos», «40 min»): hechos en la rama con el frente E, entrega 2 (2026-11-13, [[0116-cuestionarios-foto-por-intento-y-puerto-comun-de-actividades]], `docs/deploy.md` §46); sin desplegar.
- [ ] Metadatos del proyecto interdisciplinario («Integra: Matemática, Ciencias…», rúbrica): no hay modelo de rúbricas ni de asignaturas integradas.
- [ ] Entradas «Calificaciones» y «Mensajes»: no existen el libro de calificaciones ni la mensajería («Mis logros» ya vive en el perfil).
- [ ] Bloqueo secuencial («no abres la 3 sin terminar la 2»): no hay acceso condicional; hoy «Bloqueada» = programada.
- [ ] Fecha de cierre editable de la unidad («Cierra el 21 nov»): hoy se deriva de las entregas de sus tareas y actividades.
- [ ] Progreso en las tarjetas de «Mis cursos» del catálogo (una lectura más por curso).
- [ ] Numeración sin huecos: hoy «Unidad n» = posición del servidor + 1, así que un borrador intermedio deja «Unidad 1» y «Unidad 3» al estudiante (decisión §11.2).

**Menores diferidos de las revisiones**
- [ ] Pruebas HTTP de las altas de actividad del foro y de tarea con `block` (hoy solo a nivel de la SPI `Materials.create`).
- [ ] El relleno de V40 (`FORUM`/`ASSIGNMENT` → `ACTIVITIES`) no tiene prueba propia: Flyway lo aplica antes de las pruebas.
- [ ] `EventStore.Row` tiene 24 componentes posicionales: refactor pendiente.
- [ ] Sin prueba de cambiar la unidad de un evento con alcance `THIS` (lo permite la decisión de la tarea 3).
- [ ] Se pierde el foco al alternar «Editar contenido» / «Ver unidades» en la pestaña Unidades.
- [ ] El nombre accesible del enlace de la tarjeta de unidad es todo el texto concatenado; mejor `aria-labelledby` (antetítulo + título).
- [ ] `?edit=1` y `?unit=` se quedan en la dirección (al cambiar de pestaña o al remontar, el editor vuelve a abrirse o a revelar la unidad).
- [ ] La prop `now?` de `UnitView` («solo pruebas») no se usa en las pruebas: quitarla o usarla.
- [ ] El diálogo de evento de un curso pide el material del editor (y lo sondea mientras haya vídeos pendientes) también desde la pestaña Calendario.
- [ ] El submenú «Apartado» usa `menuitemcheckbox` para una elección de una entre cinco: el patrón de radio (`DropdownMenuRadioGroup`) encaja mejor.
- [ ] Falta una prueba de soltar un ítem en otra unidad (el código calcula contra la sección destino).
- [ ] Ruido de `canvas getContext` de jsdom en las pruebas con axe (`block-list`, `content-editor`).
- [ ] Correr con S3 de desarrollo el E2E «the teacher builds the content…» de `frontend/e2e/material-flows.spec.ts` (ya pasado al nuevo flujo; sin S3 se omite y solo se validó sin la subida del PDF).

## Pruebas (2026-11-06)
- `SubscriptionFlowTest.reconcilingTwiceChangesNothingTheSecondTime`: compara `effectiveFrom` en memoria (nanosegundos en JVM/Linux) con el leído de Postgres (microsegundos); falla en Linux aunque el código sea correcto. Truncar a `ChronoUnit.MICROS` en la aserción o en `Sub`.
- `PlanCatalogTest.concurrentPlanCreationsCreateExactlyOnePayPalProduct`: intermitente (`planCount` 3 en vez de 4 bajo carga de la suite completa). Revisar la carrera en `FakePayPal`/`PlanCatalogService.paypalPlanId`.
- Cupones por correo ([[0102-cupones-de-invitacion-por-correo]]): probar en un navegador el flujo completo correo → `/register?cupon=` → plan activo, y el correo real por Cloudflare/Brevo (humo de `docs/deploy.md` §35).


## Cobros: dinero correcto (2026-11-10)
- [ ] Verificar en el sandbox de PayPal la forma real de `PAYMENT.SALE.REVERSED` (hoy la referencia de una reversión es el id del evento; una reentrega con id nuevo debitaría otra vez, acotada por el tope de reembolso) y que `next_billing_time` sea igual a `start_time` en una suscripción aprobada con inicio futuro ([[0104-venta-neta-comision-al-vender-y-credito-de-subida]]).
- [x] Si PayPal omite `next_billing_time`, el fin de periodo caía a inicio + periodo y una subida posterior acreditaría de más: resuelto, con inicio futuro el periodo termina en el propio inicio sin mirar PayPal ([[0104-venta-neta-comision-al-vender-y-credito-de-subida]]).
- [ ] El saldo del libro mayor en el detalle de la institución del portal solo se ve tras hacer un ajuste: falta un GET de lectura.
- [ ] Índice en `billing_payment(subscription_id, paid_at)`.
- [ ] Las auditorías de aprobar, rechazar y pagar un retiro se escriben después del commit (ya era un pendiente; el ajuste manual sí es atómico).
- [ ] Fontanería dormida de la comisión de retiro (siempre 0): `WithdrawalSettings.commissionPct`, `expectedCommissionPct` y `WITHDRAWAL_TERMS_CHANGED`, `WithdrawalMath.split` y la copia sin uso (`withdrawals.formDescription`, `preview`): quitarlos.
- [ ] Un reembolso parcial no se ve por pago en «Ingresos» de la institución.
- [ ] Defensa en profundidad: filtrar también por `tenant_id` las lecturas por id de pago (`sumOfPayment`, `hasReference`, `charges`, `refundedCents`, `latestOfSubscription`).
- [ ] El ajuste manual del libro mayor desde el portal no lleva clave de idempotencia: un doble envío asienta dos veces.
- [ ] La tabla «Pagos» del portal muestra «—» en la comisión de cada fila de membresía (los totales sí la cuentan).
- [ ] La tarifa estimada del procesador (`billing.processor_fee_bp`, `billing.processor_fee_fixed_cents`) no es editable en el portal: añadirla a `BillingSettingsUpdate` y al formulario de ajustes de cobros (hoy rigen 540 y 30, o una escritura directa en `platform_setting`; `docs/deploy.md` §37).
- [ ] Proyectos siguientes acordados con el dueño, sin diseño aún: (2) cancelación de suscripciones, (3) curso de pago único, (4) alta pública y pulido de flujos.
- [ ] `MailDispatcherTest.closeWaitsNoLongerThanShutdownWait` es inestable (intermitente) y ya lo era en `main`: no lo causa el trabajo de cobros. En `main` (f2ebe0a3) falló 1 de 4 ejecuciones; en la rama pasó 3 de 3 y el módulo `mail` no tiene cambios. Causa probable: el ayudante `warnings()` recorre `ListAppender.list` de logback mientras otro hilo aún registra (`ConcurrentModificationException`). Arreglo sugerido: copiar la lista bajo sincronización o esperar al hilo del despachador antes de leerla.

## Cobros: cancelación de suscripciones (2026-11-10, [[0107-baja-con-intencion-primero-y-sucesora]])
Rama `feat/cobros-cancelacion`, integrada con `main` (`97f5a8ed`) por un commit de fusión en la rama; sin empujar ni desplegar (migración V45, próxima etiqueta `v2.2.0`). Salen del registro de la ejecución (`.superpowers/sdd/2026-11-10-cobros-cancelacion-de-suscripciones/progress.md`, ignorado por git): los menores que las revisiones por tarea dejaron aplazados, agrupados por tarea, y lo que falta verificar.

### Lo primero
- [x] (hecho el 2026-11-15, [[0121-relleno-de-ventas-perdidas-de-paypal-en-el-repaso]]: el repaso recupera las ventas de PayPal antes de decidir el vencimiento; falta comprobar en sandbox que el id de la transacción es el de la venta) **Una sucesora ya empezada y una renovación legítima previa a la baja dependen solo del webhook de venta (no hay relleno).** Si ese webhook se pierde tras los reintentos de PayPal, la sucesora no recibe su periodo y la fila cancelada vencida no se reabre: un miembro o una institución que pagó se queda sin acceso (con gracia 0, desde el primer minuto). Hace falta un relleno que lea las ventas en PayPal (o el estado y `last_payment`) desde el repaso. Une los puntos de las tareas 4 y 9.

### Pendiente antes de desplegar
- [ ] **Sandbox de PayPal** (todo se probó con `FakePayPal`): reembolso de una venta de suscripción v1 con `PayPal-Request-Id` (`/v1/payments` está marcado obsoleto, pero los ids de venta vienen de v1); cancelación de suscripción; suscripción creada con `start_time` futuro y qué `start_time` y `next_billing_time` devuelve; forma y momento de `PAYMENT.SALE.REFUNDED`; que el webhook registrado incluya `PAYMENT.SALE.REFUNDED` (`docs/deploy.md` §38).
- [ ] Humo con sesión en un navegador (cancelar, mantener, cancelar con reembolso, suspender con aviso, «Bajas pendientes»): no se hizo ninguno.
- [ ] Poner la etiqueta `v2.2.0` (sube la `Y`; `v2.1.0` ya la usó `main`) y fechar su entrada en `CHANGELOG.md`; hoy está en «Sin publicar», junto con el respaldo ampliado del frente B.
- [ ] Límite conocido (revisado el 2026-11-16: la cola es en memoria, `app.mail.send.queue-capacity`; evitar la pérdida exige una cola persistente en BD con migración, aplazado mientras no haya instituciones de ese tamaño): la cola de correo masivo guarda 2000 mensajes; suspender una institución con más de unos 2000 miembros de pago podría perder correos (los avisos en la aplicación se conservan).

### Tarea 1 (V45, antes V44, y datos de la baja)
- [ ] Mapeo de la baja duplicado en los dos stores; ramas nulas muertas en `cancelParams`.
- [ ] `UPDATE` sin efecto en `MembershipSchemaTest` (~línea 746).
- [ ] Sin prueba de `Payment.lateCharge` a través de `page` y `ofTenant`.

### Tarea 2 (pasarela de PayPal)
- [ ] `refundSale` lanza `NullPointerException` con `requestId` nulo y no comprueba los 78 caracteres.
- [ ] `NullPointerException` usada como control de flujo al leer el total.

### Tarea 3 (baja de la membresía)
- [ ] Una fila PAYPAL sin id de PayPal ahora vence en el acto al cancelar (cambio de regla no anunciado; probablemente inalcanzable).
- [ ] `activate()` confirma una baja reintentada pero no vence una fila sin periodo restante (lo hace el barrido en 6 h; sin efecto en el acceso).
- [ ] El aviso a la institución muestra el código del motivo sin traducir.
- [ ] El aviso «el miembro canceló» muestra una fecha pasada en una baja con periodo de gracia.

### Tarea 4 (cobro tardío)
- [ ] Una renovación legítima cuyo webhook llega después de que el barrido venció la fila asienta la venta pero no da acceso (el caso del plan y el de la reapertura de la membresía se cerraron en las tareas 7 y 9; revisar el resto). Si el webhook no llega nunca, ver «Lo primero».
- [ ] Guarda `charges` nula con carrera (TOCTOU).
- [ ] `cancelStrict`: un 422 seguido de un 5xx relanza el 422 y no cuenta como caída.
- [ ] Comentarios confusos en `FakePayPal` (`refundState`, `refusedCancellations`).
- [x] (resuelto el 2026-11-16: los webhooks aceptados ya no cuentan, así que la suite no lo agota) `RateLimitFilter` fijo en 60 webhooks por minuto hace frágil la suite: hacerlo configurable en pruebas.
- [ ] `lateChargesToRefund` sin índice parcial.
- [ ] Línea en blanco que falta en `BillingReconcilerTest`.
- [ ] El log engaña cuando `markRefunded` lanza.
- [ ] Un reembolso `pending` se da por bueno de inmediato (límite conocido, Ruling 4): si luego falla, el libro queda debitado hasta un ajuste manual.
- [ ] `MemberSubscriptionService` ronda las 800 líneas (hoy cerca de 1000): extraer las ayudas de mantener y de sucesora.

### Tarea 5 (cancelar y reembolsar por la institución)
- [ ] Doble clic con reembolso escribe dos filas de auditoría `DONE` y envía dos avisos.
- [ ] La comprobación de saldo se hace fuera del bloqueo de asiento (documentado en el ADR).
- [ ] El aviso sin reembolso dice «Importe reembolsado: USD 0.00».
- [ ] Falta la prueba de regresión de un `userId` de otra institución (404).
- [ ] `LastSale.lateCharge` es siempre falso.
- [ ] El `refundedCents` del webhook cuenta el pago entero si falta el importe (preexistente; sobrestima reembolsos).
- [ ] No hay manejador para una reversión cancelada ni para una disputa ganada (preexistente).
- [ ] Con la marca puesta se omite la comprobación de saldo aunque el primer intento fuera rechazado en el acto: el reintento puede reembolsar con saldo insuficiente.
- [ ] El resultado de `markAdminRefundRequested` se ignora, y si esa escritura lanza el administrador ve un 500 con la baja ya confirmada.
- [ ] Primer intento fallido, reembolso parcial manual y reintento del administrador: reembolsa el resto (el miembro queda reembolsado entero y el libro, topado).

### Tarea 6 (suspender un usuario)
- [ ] `accountSuspended` se consulta por fila y por barrido: agrupar.
- [ ] Sin prueba con dos filas abiertas ni del barrido con periodo vencido.
- [ ] La llamada a PayPal es síncrona dentro del `PATCH` de suspender (latencia).

### Tarea 7 (baja del plan)
- [ ] La prueba del tic rápido tiene una sola fila: no ejercita el corte a los 5 ni el salto de un 4xx.
- [ ] `remoteEnded` avisa «plan cancelado» con origen PAYPAL y puede competir con `tryCancel` durante un cambio de plan.
- [ ] Mientras la baja de la fila antigua esté pendiente se permite un cambio de plan (lo cubre financieramente el reembolso del cobro tardío).
- [ ] Un plan en `PAST_DUE` con baja pendiente conserva la gracia (la membresía no).
- [ ] La reapertura no comprueba si una fila de plan más nueva ya tomó el relevo: puede haber dos filas `ACTIVE` (el derecho sigue siendo uno por `currentOf`).
- [ ] Cancelar solo retirando un checkout `PENDING` ahora registra también baja `SELF` y aviso sobre una fila marcada antes del proyecto.
- [ ] `SubscriptionService` ronda las 880 líneas.

### Tarea 8 (suspender una institución)
- [ ] La prueba de 600 filas no envía avisos reales.
- [ ] El aviso de suspensión de institución tiene un parámetro `{1}` (fecha) sin usar.
- [ ] La marca masiva no toma el bloqueo por fila (se compensa con `update()` que respeta `cancel_at_period_end`).

### Tarea 9 (mantener con sucesora)
- [ ] **Doble cobro posible:** si PayPal cobró la renovación de la cancelada antes de `next_billing_time` y el miembro mantiene antes de que llegue ese webhook, paga dos veces. Requiere comprobar si PayPal cobra antes de la fecha.
- [ ] Doble clic en «mantener» puede retirar la primera sucesora antes de que PayPal la creara.
- [ ] `ended()` duplica la lógica de `inForce`.
- [x] Una sucesora ya empezada depende solo del webhook de venta: ver «Lo primero» (hecho, [[0121-relleno-de-ventas-perdidas-de-paypal-en-el-repaso]]).
- [ ] Prueba trivial y mal nombrada `anUnchargedSuccessorReconciledByTheSweep…`.
- [ ] `lastMembershipSale` ignora el estado del pago: una primera venta reembolsada cuenta como cobrada.
- [ ] Misma observación de reapertura sin guarda de «fila más nueva» (ver Tarea 7).

### Tarea 10 (interfaz de la institución)
- [ ] El resumen de motivos de 30 días cuenta solo la página cargada y sigue el filtro de estado (hace falta un endpoint de agregado).
- [ ] La fila sucesora se detecta por heurística en la misma página (`MemberRow` no trae `succeedsId`).
- [ ] El 409 de «mantener» muestra un error genérico.
- [ ] Un error de red tras un éxito en el servidor deja abierto el diálogo de suspender.

### Tarea 11 (portal y plan)
- [ ] El resaltado de retraso usa `>= 24` horas redondeadas hacia abajo.
- [ ] La consulta de bajas pendientes usa `JOIN tenant` interno.

### Revisión final de la rama
- [ ] Las bajas con origen de suspensión (`USER_SUSPENDED`, `TENANT_SUSPENDED`) no guardan quién suspendió (`cancel_actor` nulo) ni escriben fila de auditoría.
- [ ] El diálogo de suspender a un miembro ofrece el reembolso solo si la vista previa es cancelable: no a un miembro que ya canceló y conserva el acceso.
- [ ] Un checkout `PENDING` aprobado después de suspender su institución cobra una vez antes de que el repaso lo marque (ese cobro no es tardío: no había baja pedida).

### Cancelación de suscripciones: menores de la re-revisión final (2026-11-10)

- Tras un fallo de PayPal durante un cambio de plan, el plan reemplazado queda con una baja de origen `PLATFORM`; si la institución cancela después, en esa fila no se guarda su motivo ni sale el aviso «plan cancelado» (el cobro sí se corta y, si llega tarde, se reembolsa).
- El barrido de instituciones suspendidas llama a `cancelForSuspension` una vez por cada fila abierta de la institución: llamadas de más a PayPal, sin efecto en dinero.
- `checkout` puede reutilizar un checkout `PENDING` ya marcado para cancelar; el tic lo retira a los 10 minutos y un cobro se reembolsa como tardío.
- La caché de 60 s de `TenantResolver` solo se invalida en el nodo local: un barrido en otra réplica podría cancelar el plan de una institución recién reactivada.
- `SubscriptionStore.openPayPal` ordena por `cancel_at_period_end DESC` con `LIMIT 200`: con muchas filas marcadas, las no marcadas de instituciones suspendidas pueden esperar varios barridos.

## Requisitos técnicos: hoja de ruta (2026-11-10)
Contexto: [[0105-hoja-de-ruta-de-requisitos-tecnicos-y-calificador-primero]] · `docs/superpowers/specs/2026-11-10-requisitos-tecnicos-hoja-de-ruta.md`. Orden acordado con el usuario: A → B → C → D → E. Cada frente necesita spec y plan antes del código.
- [ ] **Frente A (en curso):** spec aprobada (2026-11-10) `docs/superpowers/specs/2026-11-10-frente-a-adaptable-accesibilidad-diseno.md`; preguntas resueltas (declaración en cada institución, decidido por el usuario; el resto con valores por defecto); plan `docs/superpowers/plans/2026-11-10-frente-a-adaptable-accesibilidad.md` (16 tareas); **ejecutado en la rama (tareas 1–15, ver la sección «Frente A: … pendientes tras la Tarea 15»)**; la 16 y la pasada con lector siguen pendientes. Respaldo remoto (`BACKUP_REMOTE`, del operador), proyecto móvil en Playwright y 320 px, tablas de administración en móvil, validación de contraste en el editor de temas, enlace de salto en el aula y `/meet`, modo de bajo consumo de datos, revisión manual con lector de pantalla, declaración de accesibilidad, CI con axe y presupuesto de bundle.
- [ ] **Frente B:** año lectivo, paralelo, carga masiva de usuarios por CSV (crea cuentas, asigna rol, paralelo y cursos), respaldo de la institución con `item_progress`.
- [ ] **Frente C, certificados** (spec aprobada el 2026-11-11, [[0111-certificados-dos-tipos-plantillas-listas-y-foto-al-emitir]]; plan de la entrega 1 en `docs/superpowers/plans/2026-11-11-frente-c-entrega-1-criterios-certificado.md`): curso culminado como regla del servidor (el completado `AUTO` del vídeo no es fiable), plantilla que diseña el administrador con variables, «emitir al culminar» por curso, PDF con código en S3, aviso y correo, «Mis certificados», anulación, verificación pública por código y QR, respaldo. Después: nota mínima (con el calificador), Open Badges.
- [ ] **Frente C, entrega 1: menores diferidos de la revisión por tareas** (la entrega está implementada en la rama; la revisión final decide cuáles se corrigen antes de fusionar). Ver `docs/deploy.md` §42 «Límites conocidos» y [[estado-actual]].
  - [ ] Pruebas: `existingTenantsGetTheCapabilitiesByArchetype` provisiona una institución nueva y no ejercita el bloque `DO` de V51 (falta una prueba como `AcademicPeriodMigrationTest`); `DELETE FROM tenant` de esa prueba sin `finally`; `CourseCompletionTest` con aserciones de relleno y sin el caso de dos secciones con `position` invertida; sin prueba de 409 antes de 422, de visto bueno con `readOnly`, ni de que la columna no pida `/me` a no miembros (un editor no estudiante sí lo pide: una petición, 404 sin reintento); la prueba de lote no recorre el camino restringido; `returnedSubmissionIsUngraded` anula la nota por SQL.
  - [ ] Usuarios y CSV: javadoc de `CatalogController` dice 400 (ahora 422); el `@Size` de `PatchUser.nationalId` da el mensaje genérico y mide sin recortar; `NATIONAL_ID_MAX` duplicado; `differs()` no incluye la cédula (una segunda fila con otra cédula se ignora sin nota); constructor de 4 argumentos de `NewUserWithoutPassword` solo para pruebas; sin e2e del alias `documento` ni de 403 antes de validar horas.
  - [ ] Rendimiento y legibilidad: `CourseCompletionQueries` carga todos los ítems y filtra en memoria; `CROSS JOIN unnest` ítems×usuarios en lotes grandes; `IN (:users)` frente a `ANY(uuid[])`; acumuladores en arrays paralelos poco legibles; ~~`/me` carga todos los estudiantes~~ (hecho en la ronda final: `isStudentAnyState`); vistos buenos leídos dos veces por petición; `enrolmentStatus` como `String` mágico.
  - [ ] Asistencia: javadoc de `EventAudience` dice «el ÚNICO sitio» (apuntar a `LiveAttendanceQueries`); sin red de seguridad si se pierde el webhook de inicio (podría fijarse `meeting_held_at` en el primer `recordJoin`); una reentrada a una reunión anterior al despliegue no se liga al evento; la audiencia usa la pertenencia actual (cambiar de paralelo borra sesiones pasadas del A).
  - [ ] Visibilidad: `EXPIRED` también para matrícula futura o método desactivado, sin prueba (separarlo con un cuarto valor si el administrador lo pide); el hueco de «personal» en `visiblePeople` (pasa a obligatorio de la entrega 2, ver abajo); javadoc de `studentEnrolmentStates` dice «dos consultas» (son hasta tres); falta probar el filtro `state` con los dos tipos activos.
  - [ ] Configuración: booleanos primitivos en `SettingsInput` (con Jackson 3 un booleano ausente o nulo puede dar 400 en vez de 422, sin prueba); dos contextos Spring más en la suite.
  - [ ] Frontend: nota mínima vacía se guarda como 0 y los decimales van al servidor (400 genérico); `aria-label` sobre un `<span>` genérico para `NOT_ENABLED`; ~~`useEndorse` invalida solo en `onSuccess`~~ y ~~`useMyCertificate` reintenta~~ (hechos en la ronda final: `onSettled` y `retry: false`); CSV con códigos crudos en participación y aprobación; `NOT_REACHED` con nota nula mostraría «0 % … mínimo de 0 %»; `parseHours` acepta `1e1`/`0x10`; estilo en `studentSeesWhatIsMissing`.
  - [ ] Decisión de producto abierta: si la cédula necesita una capacidad de lectura propia (hoy la ve quien tiene `users:view`). (El respaldo de `event_meeting_join` ya está decidido: obligatorio de la entrega 2, abajo.)
- [x] **Frente C, entrega 2 — obligatorios antes del despliegue conjunto** (hechos en la entrega 2, 2026-11-12; runbook `docs/deploy.md` §43; rulings 13 y 14 del registro de la entrega 1). Queda abierto lo marcado:
  - [x] **Respaldo y asistencia (Ruling 13):** `event_meeting_join` (filas con `event_id`) viaja en el respaldo del calendario.
  - [x] **Docente restringido y personal (Ruling 14):** `CourseGroups.visibleStudents` sin excepción de personal en lista, visto bueno y emisión.
  - [ ] **Lista sin paginar (menor 3):** `requiredLiveItems` ya no carga entidades completas, pero la lista de participantes sigue sin paginar y el frontend pinta todas las filas (decisión 12 del plan; declarado en §43). Medir con miles de estudiantes y paginar; «Emitir a todos» envía las filas en pantalla.
  - [x] **Presupuesto de `/tenant/courses/[id]`:** subido a 322 KB con comentario en `scripts/check-bundle.mjs` (Ruling 10); margen cero: el próximo cambio del shell compartido debe recortar antes.
  - [x] **§4.6:** cola persistida `certificate_check` alimentada solo por actos de la persona (eventos síncronos), eventos aparte para los actos del personal y trabajo cada 30 s.
  - [x] **También en la entrega 2:** bloqueo de retirar el visto bueno tras emitir (`CERTIFICATE_ENDORSEMENT_LOCKED`), lo emitido y lo revocado viajan en `IssuedRef` (no se amplió `Outcome`), cédula enmascarada en la verificación pública y emisión solo a estudiantes visibles (Ruling 14).
  - [x] **Recuadro en un curso solo de aprobación** (de la re-revisión de la entrega 1): hecho en la Tarea 10 (`757b375c`): ya no dice «Ya cumples…» junto a «Te falta completar» con una tarea cerrada sin entrega.
  - [x] **`moveItem` y el certificado:** hecho en la Tarea 10 (`757b375c`): `moveItem` también invalida `['certificates', curso]`, como marcar, publicar/despublicar y borrar.
- [x] **e2e de vídeo desactualizadas (ajenas al frente C):** `material-video-s3.spec.ts`, `material-video.spec.ts` y `material-video-service.spec.ts` esperaban «Agregar a «Unidad 1»» en la portada del curso; actualizadas en la ronda final de la entrega 2 (Ruling 13): «Editar contenido» → «Agregar a «Recursos de aprendizaje» de «Unidad 1»», y la estudiante entra en la unidad desde la rejilla, como en `material-flows.spec.ts`.
- [ ] **Frente C, entrega 2: menores diferidos de las tareas y de la revisión final** (ver `.superpowers/sdd/2026-11-12-frente-c-entrega-2-emision-certificados/progress.md`, líneas «minor (deferred)», y los «Límites conocidos» de `docs/deploy.md` §43): imágenes JPEG truncadas, estilo «Banda» con 3 firmas descentrado, `X-Robots-Tag: noindex` en el JSON y el PDF públicos, zona horaria por institución, CSV de «Emitidos» con «sí/no» en español fijo, pruebas de curso borrado y de carrera de dos emisiones a mano.
- [ ] **Pruebas intermitentes y colgadas (ajenas al frente C):** `MembershipKeepTest.aLegitimateRenewalArrivingAfterTheSweepExpiredTheCancelledRowReopensIt` falla a veces en la suite completa (3669 pruebas, 1 fallo; 23/23 en verde al repetir la clase sola); ~~`PayPalClient.send` usa `HttpClient.send` sin tiempo límite~~ (hecho el 2026-11-15: el `timeout` de la petición solo cubría hasta las cabeceras; ahora hay plazo total, `PayPalClientDeadlineTest`): una corrida completa se colgó 50 min en una prueba de membresías (`TenantMembershipController.joinSignedIn`) contra el PayPal falso. Poner un timeout al cliente y averiguar qué prueba lo provoca.
- [x] **Frente D: inicio de sesión con Google y Microsoft** (hecho en la rama el 2026-11-12, doce tareas revisadas; [[0114-inicio-de-sesion-con-google-y-microsoft-abierto-por-defecto]], runbook `docs/deploy.md` §44, V54). Se hizo como servicio aparte que reutiliza `TokenService` (no un segundo `AuthMethod`; `AuthMethodRegistry` sigue siendo de contraseña).
  - [ ] **Antes de desplegar (dueño de la plataforma):** registrar la aplicación de Google (verificación de marca) y la de Microsoft (secreto de 24 meses con su vencimiento anotado, claim `xms_edov`, **verificación de publicador**, programa de socios) y guardar las credenciales en `/console/settings/sso`; guía en §44.1. Hacer la prueba real de §44 con cuentas Gmail, de organización y personal de Microsoft. **Avance 2026-11-16 (agente en el Chrome del dueño):**
    - **Google:** proyecto `aulas-virtuales-514902` («Aulas Virtuales», sin organización, cuenta Gmail personal del dueño); marca con página principal, `/privacidad`, `/terminos` y dominio autorizado `aulasvirtuales.cloud`; permisos `openid`, `email`, `profile`; **en producción**. Sin logo a propósito: subirlo obliga a verificar la marca (pedirla con los textos legales definitivos y desplegados). Falta: crear el cliente web (preparado, con regreso `https://aulasvirtuales.cloud/sso/callback/google`) y copiar el secreto, que se ve una sola vez.
    - **Microsoft:** app «Aulas Virtuales», id de cliente `cf618c3c-41af-4da0-a27c-d58492ec6903`, en el «Default Directory» de la cuenta Hotmail personal del dueño; cuentas de cualquier directorio más personales; regreso Web `https://aulasvirtuales.cloud/sso/callback/microsoft`; claim `xms_edov` en el token de id; Graph delegados `openid`, `email`, `profile` (y `User.Read` por defecto); marca con los enlaces legales. Falta: secreto de 24 meses (anotar vencimiento en la consola). **Entra avisa: «End users cannot grant consent to newly registered multitenant apps without verified publishers»:** hasta la verificación de publicador (cuenta de empresa en el Programa de socios de Microsoft y un dominio de editor verificado, hoy `johnjp20hotmail.onmicrosoft.com`), las cuentas de organización no podrán consentir; las personales sí. Valorar registrar la app en un directorio de empresa con dominio propio.
    - Credenciales pegadas en `/console/settings/sso` (dueño). En `testing` se activaron Google y Microsoft en `/admin/sign-in` con «Nadie nuevo: solo cuentas existentes» (la opción por defecto dejaba registrarse a cualquiera). **Google: ingreso real de punta a punta correcto (2026-11-16).** **Microsoft con cuenta personal (Hotmail): RESUELTO 2026-11-16 — el Client ID guardado era el valor del secreto; corregido al GUID, secreto rotado, ingreso correcto.** Antes: `unauthorized_client: The client does not exist or is not enabled for consumers` en `login.live.com`, minutos después de crear la app; el manifiesto está bien (`signInAudience` `AzureADandPersonalMicrosoftAccount`, `requestedAccessTokenVersion` 2). Causa probable: propagación de una app nueva al lado de cuentas personales. Reintentar pasada una hora; si sigue, revisar. Falta también probar una cuenta de organización (esperable: pide administrador por falta de publicador verificado).
  - [ ] **Revisión del dueño de los borradores de `/privacidad` y `/terminos`** (no es asesoría legal): completar el correo de contacto (`[correo de contacto]`), confirmar los proveedores de IA nombrados (Bedrock, DeepInfra, Anthropic), el texto de cookies y retención, y lo de pagos/PayPal y las grabaciones y asistencia de RealtimeKit. Google y Microsoft los leen al verificar la marca. **Contraste con el código hecho el 2026-11-16:** corregido lo verificable (alojamiento en Hetzner, Alemania, y transferencias a otros países; respaldos cifrados cada pocas horas que se borran a los 60 días; datos de IA guardados; verificación pública de certificados con la cédula enmascarada; cuestionarios y SCORM; PayPal recibe los datos de pago; en términos, planes prepagados con renovación automática, baja al final del periodo, reembolso del cobro tardío y comisión y retención de las membresías). **Queda para el dueño:** el correo de contacto; quién opera la plataforma (razón social, RUC, país); ley aplicable y jurisdicción (en Ecuador, LOPDP); menores de edad (colegios: consentimiento de padres por medio de la institución); delegado o contacto de protección de datos; la retención de los paquetes de respaldo de cada institución (hasta 100 copias sin cifrar, decisión abierta); y quitar el «Borrador».
  - [ ] **Cambiar el correo de una cuenta debe borrar sus vínculos** (spec §7): hoy no existe ningún camino de cambio de correo (`AppUser.setEmail` sin llamadores), así que la regla no tiene dónde engancharse. Quien añada el cambio de correo en `identity` debe llamar al borrado de `user_external_identity` en la misma transacción (y añadir la prueba «cambio de correo que borra vínculos» de spec §14).
  - [x] (hecho el 2026-11-16: el tope cuenta solo los intentos fallidos, 4xx; los correctos no gastan cupo) **El límite de 20 intentos por IP y minuto del ingreso con contraseña perjudica a las aulas** (35 personas detrás de la IP de un colegio entran a la vez): subirlo, hacerlo por (IP, usuario) o por huella del navegador. El ingreso con proveedor ya usa 60 por IP.
  - [ ] **Menores diferidos de las tareas 1–11 del frente D** (ver `.superpowers/sdd/2026-11-12-frente-d-inicio-de-sesion-google-microsoft/progress.md`, líneas «minor (deferred)» y «Minors»): `ExternalIdentityRepository.deleteByUserId` sin uso ni prueba; pruebas que faltan de `next` con `|` o de más de 1024 caracteres; `isProvider` con `in` (claves de prototipo); `DELETE` 404 que deja el diálogo abierto; fallo de descubrimiento como 422 en vez de 502/503; subdominios de dominios públicos (`mail.gmail.com`) en la lista de dominios; `normalizeHost` casi copia de `HostNormalizer`; el enforcer `requireUpperBoundDeps` para la versión de Nimbus. Y observar que `av_sso` queda hasta caducar tras un error del proveedor (se sobrescribe en el siguiente intento).
  - [ ] **Siembra de cookie de `av_sso` sin `__Host-`** (Ruling 10, razón corregida por Ruling 17): los hermanos de un dominio propio son de la institución y `s3.aulasvirtuales.cloud` sirve archivos subidos, así que un hermano con scripts puede fijar `av_sso` con `Path=/bff/sso/finish` (login CSRF). Riesgo igual al de `av_at`/`av_kind`; revisarlo junto con ellos (cookie `__Host-` con `Path=/` y otro esquema de atadura) o si las instituciones llegan a tener HTML/JS propio.
  - [ ] **El inicio sin sesión escribe una fila `sso_flow`** (revisión final M5): `GET /bff/sso/start/*` la crea sin autenticación. Acotado por 60/min por IP, vida de 10 min y purga cada 5 min: una red de bots grande solo haría crecer la tabla un rato. Aceptable; vigilar el tamaño de `sso_flow` si aparece abuso.
  - [ ] **Un regreso central puede tardar ~30 s** (revisión final M6): descubrimiento, tokens y JWKS tienen 10 s cada uno (`OidcClient.doExchange`, conforme a spec §10 «10 s por llamada»), y `postAuth` del BFF no tiene tiempo límite. Valorar un presupuesto total por regreso y un tiempo límite en el BFF.
  - [ ] **Lista de comprobación de la subida de Spring Boot:** la versión explícita de `nimbus-jose-jwt` 10.9.1 (`backend/pom.xml`) podría **bajar** la que pida el servidor de recursos de Spring Security tras la subida; revisarla (o cambiarla por la regla `requireUpperBoundDeps` del enforcer). Revisar también que la caché de JWKS de Nimbus siga sin descargar dentro de un `synchronized` (en 10.9.1 usa `ReentrantLock`; ver [[aprendizajes]]).
- [ ] **Frente E:** ~~calificador mínimo (cerrar [[0005-evaluacion-proyeccion]])~~ (entrega 1 hecha en la rama, 2026-11-13: [[0115-calificador-totales-calculados-dos-metodos-y-foto-al-cerrar]], `docs/deploy.md` §45; ver «Frente E: calificador» abajo), ~~E2 cuestionarios~~ (desplegada en `v2.6.0`, 2026-11-14: [[0116-cuestionarios-foto-por-intento-y-puerto-comun-de-actividades]], §46), ~~E3 SCORM 1.2 y 2004~~ (**desplegada en `v2.7.0`, 2026-11-14: [[0117-scorm-contenido-en-dominio-aparte-y-nota-calculada]], spec `docs/superpowers/specs/2026-11-14-frente-e-entrega-3-scorm-diseno.md`, plan `docs/superpowers/plans/2026-11-14-frente-e-entrega-3-scorm.md`, 14 tareas, V57, `docs/deploy.md` §47; contenido en `aulas-contenido.kiwikoders.com`; ver «Frente E, entrega 3: SCORM» abajo)**, E4 LTI 1.3 como plataforma con AGS (**aplazado y a discutir**, 2026-11-14: [[0118-lti-aplazado-hasta-definir-las-herramientas]]; falta definir qué herramientas), E5 LRS mínimo de xAPI (**aplazado y a discutir**, 2026-11-14: [[0119-xapi-aplazado-hasta-definir-quien-envia-sentencias]]; falta definir qué herramientas enviarían sentencias). Con E4 y E5 aplazados, el frente E queda cerrado en las entregas 1 a 3 y la tarjeta 2 («xAPI y LTI 1.3») sin cumplir. Todas escriben sus notas en el calificador por el puerto común de actividades (`grading`).
- [ ] **Decidir con el usuario:** paralelo como cohorte tipada (recomendado) o grupos dentro del curso; ~~aplicaciones de Google y Microsoft de la plataforma o credenciales de cada institución~~ (decidido el 2026-11-12: de la plataforma); certificados: si el administrador sube su arte y coloca los datos encima o arma el certificado entero en la plataforma, y qué cuenta como culminado.
- [ ] **Pedir al servicio de vídeo un tope de calidad** en la página embebida (p. ej. un parámetro de altura máxima): hoy solo acepta `start`, `autoplay` y `progress`. Permitiría que el modo de bajo consumo fuerce la calidad baja.
- [ ] **Subtítulos, residuo menor** (el usuario los da por cumplidos, 2026-11-10: los ofrece el servicio de vídeo): las grabaciones de reuniones se publican como vídeo S3 sin pista y los vídeos S3 directos o de Bunny tampoco la llevan. `NativeVideo` ya acepta `tracks` y nadie se los pasa.
- [ ] `PRODUCT.md:16` afirma «paralelos, periodos, importación masiva», que no existen en esta versión: corregir el texto o esperar al frente B.
- [ ] Comprobar dos notas que la auditoría señaló como desfasadas: [[estado-actual]] (sección de despliegue y respaldos) y [[0096-despliegue-por-imagenes-y-respaldos-automaticos]] dicen «sin fusionar a `main`», pero `infra/bin/*.sh` ya está en `main` y se usa en los despliegues. No verificado a mano.

## Frente B: administración académica (spec aprobada el 2026-11-10)
- [x] **Entrega 1, respaldo ampliado (implementada en la rama el 2026-11-10, sin desplegar):** `item_progress`, `assignment_submission` y `assignment_submission_file` en el respaldo de la institución; quitar el filtro que excluye los archivos de entregas. Plan: `docs/superpowers/plans/2026-11-10-frente-b-entrega-1-respaldo-ampliado.md` (4 tareas, sin migración), ejecutado.
- [x] **Entrega 2, paralelos (implementada y revisada; fusionada en `main` local el 2026-11-11 por avance directo; sin empujar ni desplegar):** V46–V48 `additive`, `course_group`, modo por curso, visibilidad por asignación, `assignment:grade`, paralelo de destino en métodos y CSV, audiencia de eventos por paralelo; ver [[0108-paralelos-quien-gestiona-que-ve-un-docente-restringido-y-donde-se-cambia-el-modo]] y `docs/deploy.md` §39. Plan `docs/superpowers/plans/2026-11-10-frente-b-entrega-2-paralelos.md`.
- [ ] **Entrega 2: avisar de «Profesor sin edición»** (y roles personalizados de arquetipo TEACHER: ganan calificar, pierden entregar; un rol personalizado con `course:update` y otro arquetipo solo pierde calificar) antes de desplegar, y revisar los roles personalizados de cada institución.
- [ ] **Entrega 2, menores diferidos — regla de visibilidad:** `listMethods` expone el `groupId` de destino a quien tiene `enrol:view`; las rutas de paralelos no miran si el curso está oculto (`isHiddenFor`); `CourseGroupService.list` tampoco; `enrolledWhoSeeGroup` no incluye a personal matriculado con rol de estudiante (ve el evento, no recibe aviso ni sale en la asistencia); la cola de moderación del foro (`/reports`) muestra nombres de otros paralelos a un docente restringido (contenido compartido del foro; decisión de producto).
- [ ] **Entrega 2, menores diferidos — pantalla de paralelos:** el N de «y N más» sobrecuenta si la misma persona desborda dos roles; si falla la petición de un rol docente sus docentes faltan del aviso sin nota; «Modo guardado» nunca se limpia; sin prueba propia del recuento al día en el diálogo de borrado; `useSetGroupMode` invalida dos veces la clave de paralelos y la prueba de mutaciones no comprueba que no invalide de más; foco tras borrar un paralelo en navegador real (Radix lo restaura con `setTimeout`); `PATCH` de paralelo exige `group:manage` pero luego `counts` exige `enrol:view` (rol personalizado: cambio aplicado + 403); `PATCH` no vacía la descripción con null; `ModeBody.mode` sin `@NotNull` (da 422 igualmente); una carrera de nombres duplicados da 409 `CONFLICT` genérico.
- [ ] **Entrega 2, menores diferidos — matrícula y CSV:** la base no impone «un paralelo por estudiante» (dos altas concurrentes pueden duplicar); `IN` con todos los usuarios de un método enorme y `saveAndFlush` por persona en lotes de 500; reconciliar por fila en la importación CSV (3–4 consultas extra por alta, ~6 con paralelo); `clearGroup` en un método MANUAL ya no da 422; reconciliaciones concurrentes de la misma persona sin examinar; `wouldBeProtected` puede discrepar de la escritura en un caso estrecho (docente con pertenencia manual en B y ENROL en X al que una fila CSV pasa a estudiante con grupo B: la vista previa dice UPDATED y la carga da ERROR con la matrícula ya cambiada; no reproducido); `id_number` gana en silencio a un nombre igual.
- [ ] **Entrega 2, menores diferidos — calendario y filtros:** comprobación `groups.of` redundante en `EventGroups`; el filtro de paralelo no vuelve a «todos» si el elegido desaparece (sigue pidiendo `group=<uuid>` → lista vacía); «Sin paralelo» se ofrece también a un docente restringido (tabla vacía sin explicación); la tabla parpadea a esqueleto al cambiar de filtro; etiqueta «Paralelo» en singular para un docente en varios; `groups/mine` da 404 a un matriculado no vigente (2 peticiones, sin tormenta); el filtro de paralelo en participantes sin etiqueta visible (`aria-label`, como sus vecinos).
- [ ] **Entrega 2, menores diferidos — pruebas:** sin aserción 403 del assistant en subida de adjuntos ni en `limits`; `AssignmentGradeMigrationTest` no compara con `DefaultRoles` ni ejecuta el INSERT de capability; faltan lote con varios ids, ids repetidos, 501 ids, id de otra institución y caminos selfUnenrol/baja por cohorte/vencimiento; sin 404 con id de otra institución en el `PUT` de modo ni de que `group:access_all` a nivel de categoría alcance al curso; sin prueba de «404 antes del bloqueo»; ningún caso en modo VISIBLE en listas de participación/avance/insignias; sin prueba de recipients con curso oculto + paralelo; la prueba «matricular sin elegir paralelo» no espera al selector, la cláusula `!refused` de «Aplicar» ya no se ejercita; faltan editar cohorte→paralelo y paralelo→cohorte, y guardar sin tocar la audiencia un evento cuyo paralelo no ve quien edita; `groups.errors.FORBIDDEN` ya se redactó en neutro en la Tarea 11 (hecho); revisar si `groups.errors.generic` sigue sin uso.
- [x] **Revisión final de la rama (2026-11-11), corregido en la misma ronda:** un docente restringido ya no matricula, edita matrículas, da de baja, importa ni busca a quién matricular (C-1); restaurar un paquete anterior devuelve los permisos por defecto de cada arquetipo con un aviso (I-1); la lista de asistencia de un evento de todo el curso se recorta para un restringido (I-2); quien deja de ser docente conserva un paralelo (M-1); fijar el destino de un método exige la guarda de paralelos (M-3); pruebas de V47 (M-5), del viaje de ida y vuelta con paralelos (M-6) y de «salió de su paralelo pero sigue matriculada → 404». Ver [[0108-paralelos-quien-gestiona-que-ve-un-docente-restringido-y-donde-se-cambia-el-modo]].
- [x] **Re-revisión final (2026-11-11), corregido:** una docente restringida se auto-matriculaba por un método con paralelo de destino y pasaba a ver y calificar ese paralelo (N-1); ahora 403 (`EnrollmentService.selfEnrol`, `RestrictedTeacherEnrolmentFlowTest`).
- [ ] **Entrega 2, menores de la re-revisión final:** (M-b) un rol personalizado con `enrol:config` y restringido puede borrar un método de cohorte o crear uno con rol docente: exigir «no restringido» en todas las escrituras de métodos (`EnrollmentService` 124–178); (M-a) la concesión al restaurar un respaldo anterior da todos los permisos por defecto del arquetipo, no solo los posteriores al paquete (documentado en `docs/deploy.md` §39): acotarla por versión del paquete si llega un editor de roles; (M-c) en un curso con paralelos las acciones de matrícula aparecen tras dos peticiones y, si `groups/access` falla (rol personalizado con `enrol:manage` sin `enrol:view`), quedan ocultas (`participants-panel.tsx`); (M-d) sin prueba que fije que matricular a varios sin paralelo es todo o nada.
- [ ] **Entrega 2, menor de la revisión final:** dos altas simultáneas del mismo estudiante en paralelos distintos pueden dejarlo en dos (`place` lee «sin pertenencia» en ambas): tomar `pg_advisory_xact_lock(hashtextextended('course-group:' || courseId, 0))` al principio de `place`, `clearMemberships` y `reconcile`, como `MembershipEnrollmentSync.batch`.
- [ ] **Entrega 2, menor de la revisión final:** la columna `paralelo` del CSV se ignora en silencio en un curso sin paralelos (`import-dialog.tsx`; la vista previa dice «Creada»): enviarla y dejar que el servidor responda `group-not-found`, o avisar.
- [ ] **Entrega 2, menor de la revisión final:** pertenencias manuales fantasma tras volver a un backend anterior: una pertenencia `MANUAL` de alguien dado de baja mientras tanto no se limpia y sale en `GET …/groups/{g}/members` (las listas no la muestran: exigen matrícula vigente).
- [ ] **Entrega 2, menor de la revisión final:** `CourseGroups.canSeeStudent` es API pública sin llamadores fuera de las pruebas: quitarla o usarla.
- [ ] **Entrega 2, menor de la revisión final:** el aviso de docentes sin paralelo de la pantalla de paralelos (`groups-view.tsx`) también nombra a docentes suspendidos, que no ven nada.
- [ ] **Entrega 2, menor de la revisión final:** en modo «Separados», avisar en la pantalla de paralelos de los estudiantes sin paralelo (ningún docente asignado los ve; quien llega por la membresía de la institución llega siempre sin paralelo).
- [ ] **e2e `frontend/e2e/mobile-reflow.spec.ts`:** ahora espera datos reales en la pantalla de paralelos antes de medir reflow y axe, pero otras rutas cargadas en el cliente de su lista solo esperan a `main` + hidratación y pueden estar midiendo esqueletos: pestaña Participantes del curso, Métodos de matrícula, Calendario (agenda y mes), Comunidad, el panel de entregas y la tarea del aula. Usar para ellas el gancho «Listo» por ruta.
- [ ] **Dos pruebas intermitentes del backend bajo carga (ajenas a paralelos; para quien tenga esos módulos):** `MailDispatcherTest.closeWaitsNoLongerThanShutdownWait` (ConcurrentModification en el ayudante de la prueba) y `TenantSuspensionCancelsBillingTest.sixHundredMembershipsAreAllCancelledAtPayPalInTwoTicks` (600 esperado, 599). Verdes 3/3 aisladas; fallan cuando la suite corre a la vez que otras cargas.
- [x] **Entrega 3, periodo académico (implementada y revisada; fusionada en `main` local el 2026-11-11 por avance directo; sin empujar ni desplegar):** V49 `academic_period` `additive`, `period:manage` (MANAGER), solo lectura al cerrar con una puerta por módulo, tareas automáticas que saltan cursos cerrados, `/admin/periods`, filtro de la lista, «Anteriores»; ver [[0109-periodo-academico-solo-lectura-por-modulo-y-foto-fija]] y `docs/deploy.md` §40. Plan `docs/superpowers/plans/2026-11-11-frente-b-entrega-3-periodo-academico.md`.
- [ ] **Entrega 3: decidir fusión, subida y despliegue** (arrastra §39 y, si sigue sin salir, §38) y **avisar a las instituciones** de las decisiones ★ (un curso cerrado no se saca de su periodo ni se borra; no se asigna a un periodo cerrado; un periodo con cursos no se borra; la lista por defecto esconde planificados y cerrados; no se borra una cohorte conectada a un curso cerrado; fijar y cerrar temas se bloquean; asistencia y reuniones siguen).
- [ ] **Entrega 3, límites a decidir (Rulings del registro):** **decisión del usuario:** material programado cuya fecha llega con el periodo cerrado se ve aunque sigue `SCHEDULED` (Ruling 3; contradice la letra de la spec §5.2, «no se publica material programado»; arreglo: que `Publication.live` consulte `readOnly` del curso); la limpieza borra borradores de subidas de vídeo abandonadas también en cursos cerrados (Ruling 4; arreglo: saltar cursos cerrados en `removeStaleS3Uploads`/`removeAbandonedVideos`); el aviso de cierre de una actividad que cerró con el curso cerrado no sale al reabrir (Ruling 5); vaciar una sola fecha de un periodo son dos `PATCH` no atómicos (Ruling 7; alternativa: `clearStartsOn`/`clearEndsOn`).
- [ ] **Entrega 3, menores diferidos — periodos y catálogo (backend):** setters de `AcademicPeriod` sin validar (valida el servicio); `DELETE FROM tenant` de `aNewTenantAdminHasPeriodManage` fuera de `finally`; la prueba de migración no cubre el índice único de nombre ni el CHECK de estado; `courseCount` hace una consulta por periodo (N+1); `toLowerCase()` sin `Locale.ROOT` al ordenar; dos altas simultáneas con el mismo nombre dan 500 en vez de 409 `PERIOD_NAME_TAKEN` (capturar `DataIntegrityViolationException`); `Periods.find/require/names` sin prueba propia; sin prueba de «403 antes que 404» con id inexistente; `Courses.isReadOnly(UUID)` sin prueba directa (`readOnlyAmong` ya la tiene: `ReadOnlyAmongTest`, que fija también que sin periodos cerrados no carga los cursos); sobrecargas `isReadOnly(Course)`/`isReadOnly(UUID)` algo ambiguas; `period` de la lista distingue mayúsculas («ALL» → 422) y valida el UUID por excepción; un periodo inexistente devuelve lista vacía (no 404).
- [ ] **Entrega 3, menores diferidos — matrícula y cohortes:** la regresión de cohortes lee `$[0].periodId` suponiendo una sola cohorte; la prueba de 403 cubre tres puertas con un estudiante; sin 403 para borrar cohorte sin `cohort:manage`; `reopeningAppliesWhatWasPending` no comprueba que lo pendiente sigue pendiente antes de reabrir; sin prueba de atasco para `findExpiredToUnenrol`; la regresión de los repasos corre en una institución con un periodo; `reconcileTargets(courseId)` hace `isReadOnly` por curso en `syncAllCohortMethods` (N consultas pequeñas por pasada); ventana de milisegundos si el periodo se cierra a mitad de una pasada.
- [ ] **Entrega 3, menores diferidos — material, tareas, foro y calendario:** javadoc de `Materials.publishRecordingAsSystem`/`createActivityItem`/`renameActivityItem` sin `COURSE_READ_ONLY`; en `createActivityItem`, `renameActivityItem` y `moveItem` el 404 de sección o ítem ajeno sale después del 409; ninguna prueba fija «sin llamada de red antes del 409»; un reintento de `publishRecordingAsSystem` tras cerrar da 409 aunque el ítem exista; `requireEdit(...).course().requireWritable()` encadenado en una línea; crear una tarea con `sectionId` inexistente en un curso cerrado da 409 en vez de 404; la prueba no distingue si el 409 de crear tarea viene de tareas o de material; en el foro, editar mensaje, aceptar respuesta y denunciar dan el 409 antes del 403/404 del objeto; sin prueba de aceptar/quitar respuesta ni de completar adjunto en curso cerrado; falta un comentario en `requireView` sobre por qué `requireReopen` vuelve a mirar el permiso; `SpaceInfo` en su propio archivo; `complete` de la portada del evento sin puerta (solo cierra un ticket ya concedido); sin prueba del orden 404→409 en serie ALL; import de `MockMvcTester` fuera de orden y nombres calificados en `RecordingImportJobTest`; la prueba de la grabación que queda lista (Ruling 1) pasa en rojo.
- [ ] **Entrega 3, menores diferidos — interfaz:** el número de cursos de la confirmación de cierre sale de la fila en caché; sin prueba de guardar los Ajustes sin tocar el selector en un curso con periodo cerrado; el diálogo de cohorte traduce un `PERIOD_CLOSED` que su endpoint nunca da; los Ajustes comparan con el periodo de la prop (un segundo guardado antes del refresco podría reenviarlo); espera por `setTimeout(20)` en una prueba; «Anteriores» del inicio limitado a 6 sin «ver todos» cuando hay cursos actuales; ternario anidado en `courses-view`; dos cuerpos de tarjeta iguales en el inicio; las pruebas nuevas del foro (wall, topic-view, activity-view) no pasan axe; un enlace `/courses/{id}?item=…` no salta al ítem para un editor no matriculado de un curso cerrado (resolver `linkedItem` en la rama `!canEdit && viewAsEditor` de `ContentTab`); pesos sin margen: `check-bundle.mjs` compara redondeado a KB enteros, así que el techo efectivo es el límite + 0,49 KB y quedan ≈0,65 KB en `/tenant/courses/[id]` (320,84) y ≈0,47 KB en `/tenant/design` (305,02) (cifras de la ronda final en `docs/deploy.md` §40); `periods.spec.ts` lee `content[0].user.id` sin comprobar que la lista trae algo; una variable local innecesaria en `CourseListByPeriodFlowTest` (T4).
- [x] **Entrega 3, ronda final de arreglos (2026-11-11):** `EventView.canViewAsEditor` para la lista de asistentes y las grabaciones de un curso cerrado (sin «Publicar» ni «Eliminar» en el panel); el informe de participación de una actividad sigue a `canViewAsEditor`; la página pública de la membresía no anuncia cursos cerrados; `readOnlyAmong` no carga cursos sin periodos cerrados; nombre del periodo limitado a 120 en el formulario; mensaje imposible al borrar una cohorte conectada («Reabre el periodo para poder eliminarla»); `expectNoA11yViolations` del selector de periodo, «Anteriores» y el panel de inicio; §40 completado (respaldos en los dos sentidos tras volver atrás, lo que no se re-aplica al reabrir, `selfUnenrol` 409 antes de 404, márgenes reales de peso, «Nueva clase», sin rótulos «Ruling N», Ruling 3 como decisión del usuario). Cerrados sin cambios: el hueco de la T4 («hasta la T14 la interfaz oculta planificados y cerrados», resuelto por la T14) y «Cancelar» del diálogo de periodo (`Button` es `type="button"` por defecto).
- [ ] **Entrega 3, diferidos de la revisión final:** «Gestionar → Métodos» desaparece en un curso cerrado aunque la lista de métodos es una lectura (`course-view.tsx`, `showPeople && !readOnly && 'methods'`; mostrarla con `canConfigure={false}` si `MethodsPanel` lo admite; la T15 lo ocultó porque el plan lo pedía); sin índice en `cohort.period_id` (el `ON DELETE SET NULL` de borrar un periodo recorre `cohort`; pide migración); las páginas de unidad (`units/[sectionId]`) y del aula no muestran `ReadOnlyNotice` (un docente ve desaparecer «Editar unidad» sin explicación); en inglés «Previous» sirve para la paginación y para la sección «Anteriores» («Past courses» se leería mejor). Re-revisión de la ronda final: `RecordingRow` (`recordings-panel.tsx`) pinta un contenedor de acciones vacío en una grabación fallida de un curso de solo lectura; `docs/deploy.md` §40 dice «305,02 pasa el de 305 sin estar por encima» (corregir a «pasa porque el script redondea: el techo real es 305,49»); la viñeta «Foto fija» de §40 dice «aplica todo lo pendiente» (la siguiente lo matiza: los vídeos y grabaciones no se publican solos).
- [x] **Entrega 4, carga masiva de usuarios por CSV (implementada y revisada en la rama `claude/platform-requirements-strategy-5d89e4` el 2026-11-11; sin fusionar, empujar ni desplegar):** V50 `additive` (`user_import_job`, `user_import_row`, `welcome_queue`, fuera del respaldo), módulo `userimport`, alta sin contraseña, vista previa y trabajo en segundo plano con un solo validador, informe por fila, cola persistida de bienvenidas (50 por institución y minuto), «Nunca han entrado» y «Enviar bienvenida» en la lista; `sendBulk` lanza `MailRejectedException`; `PRODUCT.md` corregido. Ver [[0110-carga-masiva-de-usuarios-trabajo-por-tandas-y-cola-de-bienvenidas]] y `docs/deploy.md` §41. Plan `docs/superpowers/plans/2026-11-11-frente-b-entrega-4-carga-masiva-usuarios.md`.
- [x] **Entrega 4: antes de fusionar, Ruling 10 (revisión final):** `UserCsv.scan` llama a `cur.toString().isBlank()` en cada comilla dentro de una celda sin comillas: una línea hostil de ~2 MB (`a"a"a"…`) es cuadrática dentro de la línea. Arreglo: indicador `curBlank` y prueba de rendimiento. **Hecho en la ronda final (2026-11-11):** `curBlank`, 0,1 s con la línea hostil; además, tope de 1000 caracteres por celda (`cell-too-long`) y de 254 para el correo antes de la expresión regular (que retrocedía de forma cuadrática: ~30 min con 2 MB).
- [x] **Entrega 4, ronda final de la revisión de la rama (2026-11-11):** el trabajo procesa a las personas por su primera fila de todas (mismos usuarios derivados que la vista previa); un lanzador suspendido detiene el trabajo (`launcher-gone`); un rechazo del carril masivo termina la pasada de bienvenidas; el diálogo muestra la última carga terminada con su informe; índices de V50 (modificada en sitio); orden SQL del operador para un trabajo atascado en `RUNNING` (`docs/deploy.md` §41).
- [x] **Entrega 4: fusión, subida y despliegue** — hecho el 2026-11-12 UTC como `v2.2.0` (con §38–§40; Flyway V44 → V50). Ver «Despliegue `v2.2.0`» en [[estado-actual]].
- [x] **CT 103: liberar disco de Docker** — hecho el 2026-11-12 00:11 UTC (a petición del usuario): `docker image prune`, borradas `aulasvirtuales/backend` `v1.2.0`, `v1.1.5`, `v1.1.4` y `docker builder prune` (5,1 GB); disco del CT del 54 % al 26 %, `status.sh` «correcto». Era: `status.sh` avisa de ~10,4 GB recuperables (límite 5 GB) tras `v2.2.0` (caché de compilación e imágenes viejas): `docker builder prune` y `docker image prune` conservando las tres últimas imágenes del backend (las usa `rollback.sh`). Mientras tanto Healthchecks avisa cada día.
- [ ] **Entrega 4: avisar a las instituciones** de las decisiones ★ (`docs/deploy.md` §41: `rol` exige `roles:manage`; en una cuenta existente no cambia nada salvo cohorte, cursos y paralelo; matrícula manual previa intacta; cohorte ambigua es error; separador por la cabecera; usuario en minúsculas; cohorte y matrícula de una fila juntas; permisos vivos de quien lanza; cupos al lanzar; 50 bienvenidas por minuto; cuentas sin contraseña hasta usar el enlace).
- [ ] **Entrega 4, límites declarados (Rulings):** una matrícula manual previa no cambia su `rol_curso` y el informe no lo anota (Ruling 4; detectarlo exige otra lectura pública de matrícula); quien tiene `cohort:manage` pierde la cohorte de una fila cuya matrícula se rechaza (Ruling 6); ~~un lanzador suspendido sigue actuando~~ (corregido en la ronda final: detiene el trabajo); una celda legítima entrecomillada de más de 50 líneas o 64 KB es error de esa línea (Ruling 8); «entregada» = admitida por el despachador en memoria: un reinicio pierde las que aún estaban en su cola y la cola persistida las da por entregadas; una celda de una columna conocida de más de 1000 caracteres es error de su fila; la regla de correo del CSV y la `@Email` del alta a mano no aceptan exactamente las mismas direcciones (inocuo con el tope de 254).
- [ ] **Entrega 4, menores diferidos — correo y cola de bienvenidas:** un intento fallido ya generó el enlace e invalida el que la persona tenía (generar el token tras comprobar que el correo está configurado); intervalos de limpieza fijos en el planificador (`PT24H`, `PT10M`); el tope por pasada es por réplica (50·N/min con N réplicas); un correo de aviso descartado deja dos `WARN` (despachador y servicio de avisos); la prueba de inundación depende de la capacidad exacta del carril de prueba; ~~sin índice en `welcome_queue(job_id)`~~ (hecho en la ronda final, con `welcome_queue(user_id)` y `user_import_job(created_by)`).
- [ ] **Entrega 4, menores diferidos — lectura, validación y vista previa:** medir una vista previa de 5000 personas nuevas (~15 000 consultas cortas en una transacción de lectura, síncrona); `rol` admite roles de arquetipo de curso a nivel de institución (como `PUT /users/{id}/roles`; avisar en la plantilla); `assignments` cuenta dos veces una fila repetida; la vista previa muestra el usuario de cualquier cuenta existente a quien tiene `users:manage` aunque no tenga `users:view`; sin prueba de «cuenta existente con su propio usuario»; `thePreviewWritesNothing` no cuenta la tabla de tokens; sin prueba del peor caso ≈50× con líneas anchas (la cota se razona).
- [ ] **Entrega 4, menores diferidos — trabajo e informe:** si la re-validación de `missingReference` lanza, se pierde el registro del fallo en esa pasada y la pasada se corta (se recupera en la siguiente; calcular el motivo en su propia transacción de lectura con captura; si se repite siempre, la orden SQL del operador de §41); sin prueba HTTP de que `GET /user-imports/{id}` y `/report` de otra institución dan 404 (la RLS y la prueba del esquema lo cubren); la prueba del informe no cubre `"`, tabulador ni retorno de carro dentro de una celda; si la cuenta desaparece entre pasos, el motivo vuelve a ser `course-not-found`/`cohort-not-found`.
- [ ] **Entrega 4, menores diferidos — puertas de otros módulos:** `freeSeats` hace dos consultas de recuento (`compute` + `countActiveUsers`); sin prueba de «imposición desactivada → vacío» ni de llamada dentro de una transacción de escritura; plan `TINY5C` con `ON CONFLICT DO NOTHING` en la prueba; `GroupLookup` repite el literal `"group-not-found"` de `EnrollmentService.GROUP_NOT_FOUND`; `requireCourseRole`/`ensureManualMethod` se llaman dos veces en una matrícula nueva; sin prueba de «matrícula en A, luego `enrol` sin paralelo → sigue en A»; prueba de catálogo dentro de `RosterTest`; `Pattern` calificado en `UserAccountService` y regex de correo quizá duplicada con el DTO web; la prueba «sin bienvenida» no descarta un envío asíncrono (no hay evento).
- [ ] **Entrega 4, menores diferidos — pruebas de la migración y errores:** `errorCodesHaveStatusAndMessagesInBothLanguages` solo comprueba el estado HTTP; sin pruebas de los `CHECK` ni de las FK hacia `app_user` (`created_by` `SET NULL`, `user_id` `CASCADE`); `ErrorCode.valueOf("…")` con nombre calificado en la prueba.
- [ ] **Entrega 4, menores diferidos — interfaz:** `bff()` de `lib/user-import/api.ts` reintenta ante cualquier 401 (`apiFetch` solo ante `TOKEN_INVALID`/`UNAUTHORIZED`) y no redirige a `/maintenance` en un 503 (comentarlo); «Se muestran X de Y filas» desaparece cuando ya se ven todas; sin prueba de que cerrar el diálogo detiene el sondeo; «Seleccionar todos» sin estado indeterminado y con cuentas no activas (el servidor las cuenta como saltadas); tras «Enviar bienvenida» el foco cae al `body`; la selección puede llevar ids que ya no están en la página tras un refresco (intersecar con los visibles); `role="status"` del recuento no se anuncia; prueba de «al unísono» débil y sin prueba de limpiar la selección al cambiar de página o filtro; el aviso va en tono «éxito» aunque `queued` sea 0.
- [x] **Usuarios largos en la lista de usuarios a 320 px:** la celda «Usuario» de `/admin/users` (`users-table.tsx`, `font-mono text-xs`) no parte el texto; con usuarios derivados del correo (hasta 64 caracteres) la tabla apilada puede desplazarse en horizontal. **Hecho en la ronda final (Ruling 12):** `[overflow-wrap:anywhere]` en las celdas de usuario y correo de la lista y de la vista previa (que cambia `break-all`, que partía cada palabra en pantallas anchas); la suite de 320 px siembra un usuario de 64 caracteres y un correo largo.
- [ ] **Usuario largo en la ficha de un usuario (`/admin/users/[id]`):** no se revisó en la ronda final; comprobar a 320 px con un usuario de 64 caracteres.
- [ ] **Avisos (toasts) con prefijo en inglés para el lector de pantalla:** la región `role="status"` del aviso anuncia «Notification …» también con la interfaz en español (etiqueta por defecto del primitivo de avisos; visto en la e2e de la carga masiva, anterior a la entrega 4). Traducir la etiqueta.
- [x] **Respaldo programado con archivos que supera el tope de 2 GB:** hoy termina `FAILED` entero y sin aviso (los archivos de entregas cuentan desde la entrega 1 y no los limita la cuota). Hacer que caiga a «solo datos» con aviso al administrador; mientras tanto, la consulta previa al despliegue de `docs/deploy.md` §7. **Hecho (2026-11-14, sin desplegar):** cae a «solo datos» `COMPLETED` con `stats.filesSkipped` y aviso `backup.files-skipped` a quien tenga `backup:manage`; el manual sigue fallando ([[0120-respaldo-programado-cae-a-solo-datos-si-los-archivos-no-caben]]).
- [ ] **Menores de la revisión de la entrega 1:** texto de ayuda «incluye los archivos de los estudiantes» en la casilla del respaldo automático (`policy-card.tsx`); prueba de la vista del estudiante tras restaurar sin archivos; `BackupTable.withRowFilter` quedó sin uso; el avance restaurado marca completado un ítem de foro cuya actividad no se restaura; una tabla de entregas con textos de 200 000 caracteres puede pedir cientos de MB al restaurar.
- [ ] **Endurecer la restauración ante paquetes falsificados:** las claves foráneas no pasan por RLS, así que un paquete manipulado puede referenciar filas de otra institución (ya ocurría con matrículas y asistencia; ahora también con entregas). Exige conocer UUID ajenos y tener `backup:manage`.
- [ ] **Privacidad de los paquetes:** desde la entrega 1 contienen trabajos y notas de estudiantes, sin cifrar en el bucket y con hasta 100 copias retenidas; los datos de un estudiante borrado sobreviven en paquetes antiguos. Decidir retención y cifrado.
- [ ] **Después del frente B:** foro por paralelo (segunda entrega acordada con el usuario); término configurable por institución («paralelo», «grupo», «sección»); agrupamientos y modo de paralelos por actividad; registro de auditoría por institución (hoy no existe).

## Frente A: adaptable y accesibilidad — pendientes tras la Tarea 15 (2026-11-10)
- [ ] **Pasada con VoiceOver (usuario):** seguir `docs/accesibilidad/revision-manual.md` («Cómo hacer la pasada con VoiceOver»); al terminar, `'VoiceOver'` en `STATEMENT.screenReaders` (`frontend/src/lib/accessibility/statement.ts`). **NVDA: no realizada**, sin máquina con Windows. Los puntos «cambios de estado se anuncian» y «esquema de encabezados» solo los juzga un lector.
- [ ] Marca del modo de ahorro de datos en la portada pública y en el inicio de la institución (no hay `AppShell`; la marca existe en el shell de la aplicación y en la cabecera del aula): añadir `DataSaverBadge` donde haya cabecera propia, comprobando que cabe a 320 px.
- [x] **`feat/cobros-cancelacion` debe renumerar `V44__cancelacion.sql` a V45** y rebasarse sobre `main`: producción ya tiene `V44__theme_catalog_contrast.sql` (`v2.1.0`, 2026-11-10). **Resuelto (2026-11-10):** `main` (`97f5a8ed`) se integró en la rama con un commit de fusión (sin rebase, para conservar los commits revisados); la migración es ahora `V45__cancelacion.sql` y su ADR [[0107-baja-con-intencion-primero-y-sucesora]].
- [ ] **Humo con sesión real de `v2.1.0` en producción:** modo de ahorro de datos (menú de usuario y `/profile`), tablas apiladas en un teléfono, editor de temas con la razón de contraste, y la declaración tras fijar el contacto.
- [ ] **Correo de contacto de accesibilidad (operador; `v2.1.0` YA desplegada el 2026-11-10):** fijar `accessibility.contact_email` en la consola de plataforma; sin él `/accesibilidad` da 404 y el pie del login no muestra enlace. Desplegar también aplica V44.
- [x] **Tarea 16 del plan (operador):** respaldo remoto — hecho el 2026-11-15 (R2 `aulasvirtuales-backups`, ver «Acciones pendientes del operador»). Quedan Healthchecks.io y la restauración cronometrada.
- [ ] **Cifra real del ahorro de bytes del modo de ahorro de datos:** sin medir; en `pnpm dev` el JS propio (≈ 4,2 MB) la oculta y YouTube está simulado. Medir con `next start` y una red real, con y sin el modo, en una pantalla con vídeo y miniaturas. No afirmar ningún porcentaje antes.
- [ ] Comprobar si `/calendar` (vista personal) debe listar los eventos de los cursos que administra un administrador no matriculado: mostró «No hay eventos próximos» mientras la pestaña de calendario del curso listaba tres.
- [ ] Revisar con datos reales y en un teléfono las tablas apiladas de `/admin/income` y de créditos de `/admin/billing` (una institución nueva no tiene cobros).
- [ ] Comprobar que el foco vuelve al disparador del menú cuando una opción de un menú desplegable abre un diálogo (el caso no se probó; `useFocusReturn` restaura solo si quien abrió sigue en la página).
- [ ] Recorrido de teclado con el modo de ahorro de datos activado (click-to-load) y de las pantallas que necesitan S3 o la consola de plataforma: no cubiertos.
- [ ] Primer Tab de las pantallas de tarea del aula no pasa por el enlace «Saltar» ni por las cabeceras (parece que el foco inicial ya está en el contenido); no se investigó a fondo.
- [ ] Menores diferidos de las tareas 1–14 que solo se ven en un navegador: la pasada manual de la Tarea 5 (primer hijo de `collapsible-section`, lista de `Tabs`, fila de búsqueda de la paleta, orden de `-outline-offset-2` frente a `focus-ring` en el CSS generado) no mostró recortes en las pantallas recorridas; el resto de menores sigue en el registro de la ejecución del plan (`.superpowers/sdd/2026-11-10-frente-a-adaptable-accesibilidad/progress.md`, fuera del repositorio).
- [ ] Tras confirmar un borrado que elimina la fila que abrió el diálogo, el foco cae en `<body>` (ya pasaba antes de `useFocusReturn`): llevarlo a la fila siguiente o al encabezado de la lista.
- [ ] **Mensaje de contraste en la frontera (revisión final, menor):** un color entre 4,495 y 4,5 (p. ej. `#007eb7` sobre blanco) se rechaza bien, pero el 422 y el texto en vivo del editor dicen «4,5 a 1 (mínimo 4,5 a 1)». Mostrar la razón truncada (`floor`, 4,49) cuando el par falla, en `ThemeContrastValidator.message()` y `token-fields.tsx`.
- [ ] **Marca compacta del modo de ahorro (revisión final, menor):** bajo `sm` es un punto sin rótulo visible; añadir `title` al `Badge` en `components/app/data-saver.tsx`.
- [ ] **Tras fijar el contacto de accesibilidad:** comprobar en el Worker que `AbortSignal.timeout` existe (lo usa `lib/accessibility/contact.ts`; sin verificar en un Worker desplegado) y que `Save-Data` llega a Next a través de Cloudflare.
- [ ] **Menores de código diferidos por las revisiones (frente A):** `aria-describedby` de `TableRowToggle` apunta a nada si el llamador pone su propio `id` o no hay celda principal; `mailto:` sin codificar en `/accesibilidad` (hoy lo protege la regex del backend); `PlatformAccessibilityController` inyecta otro controlador; el contacto es un ajuste global que la e2e pone y quita por prueba (carrera con trabajadores en paralelo); `common.showMore` duplica `videoKnowledge.showMore`; pruebas que solo afirman clases; el guion del recorrido de teclado no quedó en el repositorio (repetir la pasada exige reescribirlo); las anclas de `SiteRenderer` en la portada con sesión caerían a 140 px por hash.

## Frente E: calificador — siguientes y menores diferidos (2026-11-13, [[0115-calificador-totales-calculados-dos-metodos-y-foto-al-cerrar]])
Entrega 1 hecha en la rama (V55, `docs/deploy.md` §45); no fusionada ni desplegada. Spec `docs/superpowers/specs/2026-11-12-frente-e-calificador-diseno.md` §13.
- [x] **E2 cuestionarios:** **desplegado en `v2.6.0` (2026-11-14)**; hecho en la rama (2026-11-13, quince tareas revisadas; V56 `additive`, `docs/deploy.md` §46), [[0116-cuestionarios-foto-por-intento-y-puerto-comun-de-actividades]], plan `docs/superpowers/plans/2026-11-13-frente-e-entrega-2-cuestionarios.md`. El puerto común `grading` reemplaza la idea de `GradeSources`. Falta: revisión final de la rama, humos con sesión de §46 y avisar a las instituciones de las decisiones ★ cuando se despliegue.
- [ ] **Cuestionarios: diferidos que vale la pena seguir** (registro `docs/superpowers/plans/2026-11-13-frente-e-entrega-2-cuestionarios-decisiones.md`, líneas «minor (deferred)»; la revisión final decide):
  - [x] **Privacidad: borrar las entradas `quiz:*` de `localStorage` al cerrar sesión.** Hecho en la ronda final (2026-11-13): se borran al cerrar sesión, al abrir un intento que ya no está en curso y a las 24 h. Queda: una sesión que solo caduca sin abrir otro intento las deja hasta entonces.
  - [x] (hecho el 2026-11-16, `e413688c`: el 409 lleva `attemptId` y el aviso ofrece «Abrir mi intento» para enviarlo) **La vista previa del personal da 409 si tiene un intento real abierto sin hora límite** y nadie puede cerrarlo desde la pantalla (quien rindió como estudiante y luego pasó a docente).
  - [x] (hecho 2026-11-16, `0c331f7f`: la estructura trae `kind` y el panel y el historial de la celda dicen «Cuestionario»/«Paquete SCORM»; el chip del mes y «Próximos eventos» dicen «Cierre», como la tarjeta) **Rótulos de los cuestionarios:** el panel de estructura del calificador dice «Tarea» y el chip del calendario «Entrega».
  - [x] hecho 2026-11-16: el recordatorio de 24 h también llega a quien tiene un cierre propio, a la hora de su excepción (marca `quiz_override.reminder_sent_at`, reclamada con `UPDATE … WHERE reminder_sent_at IS NULL`; se rearma al mover el cierre; el aviso general ya no iba a quien cierra fuera de la ventana, `3f75a780`) (V58, aditiva). **El recordatorio de 24 h ignora los cierres por excepción** (mira el cierre general).
  - [x] (hecho 2026-11-16, `3f75a780`: solo cuentan excepciones e intentos de estudiantes con matrícula vigente; la exonerada oculta cuenta como exonerada; cada paso de la pasada aislado; tope de 500 vencidos por minuto) Una excepción de alguien ya no matriculado bloquea el cierre del bloque; una celda exonerada con la nota oculta cuenta como pendiente; la tarea periódica salta el resto del minuto si una consulta falla y el lote de vencidos no tiene tope.
  - [x] (hecho 2026-11-16, `8d8185d6`: recalificar escribe `question_version`; el motivo ya era determinista, `typeChanged` gana, y queda probado en los dos órdenes; paginar en memoria, aceptado sin cambio: el orden por nombre visible y el filtro por paralelo vienen de otros módulos y paginar en SQL exigiría leer sus tablas) Informe de resultados paginado en memoria; `question_version` queda vieja tras recalificar; el motivo de incompatibilidad depende del orden.
  - [x] (hecho 2026-11-16, `373d31fd`: imágenes por carpeta y nombre; énfasis anidado o pegado sin asteriscos literales; `[markdown]` al subconjunto de la plataforma y `plain_text` con sus líneas; el tope de 32, aceptado sin cambio: 32 elementos ya superan los 20 pares + 10 distractores del validador y la pregunta sale omitida en el informe, ahora con prueba) Importación: imágenes emparejadas solo por nombre de archivo; el tope de 32 subpreguntas puede descartar un par sin aviso; marcadores de negrita/cursiva literales; `[markdown]` y `plain_text` tal cual.
  - [ ] Accesibilidad del banco (Tarea 11, menores 1–12): el error de verdadero o falso no está unido a su grupo; foco tras borrar; regiones `aria-live` que se montan con su texto; plurales en `importDialog.done` («1 categorías nuevas»); `skip.other` con el código crudo.
  - [x] (hecho 2026-11-16, `a061c8db`: `expect.poll` sobre `--accent`; sin correr la e2e) E2E: `admin-flows` «theme change is applied as CSS variables» falla bajo carga (lee `--accent` antes de que cargue `/theme.css`); usar `expect.poll`.
- [ ] **Después de E2** (spec E2 §13):
  - generación de preguntas con IA desde el material del docente;
  - banco de preguntas de la institución; exportar a Moodle XML;
  - modo práctica y refuerzo condicionado;
  - tipos calculada, «cloze», arrastrar y con unidades; ensayo con adjuntos;
  - LaTeX y un editor de texto con formato (tablas);
  - excepciones por paralelo; retroalimentación global por rango;
  - navegador seguro y restricción por IP;
  - estadísticas avanzadas;
  - aviso al docente de ensayos por calificar;
  - ordenar arrastrando.
- [ ] **Examen supletorio/remedial:** reglas de reemplazo de la nota final (fuera de E1 a propósito).
- [ ] **Importar el libro desde una copia de seguridad de Moodle** (estructura, ítems y notas).
- [ ] **Exportar XLSX nativo y libretas en PDF por estudiante** (hoy CSV con BOM, que Excel abre).
- [ ] **Métodos de cálculo adicionales si un cliente los pide:** mediana, media simple, «descartar las más bajas», crédito extra (hoy solo «Suma de puntos» y «Porcentajes»).
- [ ] **Antes de desplegar:** correr la consulta de §45 en producción (cursos con aprobación y tareas no obligatorias sin fecha) y avisar a esas instituciones; humos con sesión de §45.
- [x] **Menores diferidos de las tareas 1–13** (detalle en `.superpowers/sdd/2026-11-12-frente-e-entrega-1-calificador/progress.md`, líneas «minor (deferred)»; la revisión final decide cuáles se corrigen): Cerrados el 2026-11-16 (`3ed1b394`, `5bf5662d`, `381d36a5`, `abf813f3`):
  - [x] Datos: `course_id` de ítems y celdas no ligado por restricción al curso de su categoría o ítem; mínima y equivalencias guardadas como `double` en `tenant.settings`; la mínima propia de un curso no se recomprueba si la institución cambia de escala. — `course_id`: aceptado sin cambio: ligarlo exige una FK compuesta (migración) y el código siempre lo toma del curso que se carga, no del cliente; dobles en `tenant.settings`: aceptado sin cambio: son valores con 2 decimales ≤ 100 que se releen con `setScale(2, HALF_UP)`, sin pérdida; la mínima propia tras cambiar la escala: ya resuelto, `SettingsService.combine` la ignora y rige la de la institución (prueba `aCoursePassingGradeAboveTheEffectiveScaleFallsBackToTheInstitutions`, §45 «Límites»).
  - [x] Cálculo: tolerancia 1e-5 en las pruebas de Moodle (comparar exacto); `CellValue` acepta puntos negativos; un porcentaje bajo un padre «Suma de puntos» se ignora en silencio; un ítem como raíz no se rechaza; `Node` sin pruebas de validación. — hecho 2026-11-16 (`3ed1b394`): `CellValue` rechaza puntos negativos; un peso bajo «Suma de puntos» y un ítem como raíz lanzan en vez de ignorarse; `NodeTest`; los casos de Moodle con resultado decimal finito (78 %, 66,25 %, 47,5 %, pesos 12,5/25/62,5) se comparan exactos; los periódicos (38/60) conservan 1e-5 porque Moodle solo da 6 decimales.
  - [x] Concurrencia y pruebas: prueba determinista del bloqueo del esquema; «plantilla aplicada una sola vez» sin prueba concurrente; interbloqueo raro entre mover en la estructura y un borrado masivo de material; `waitingOnACellInsert` mira esperas de toda la base; sin prueba de subida troceada sin `Content-Length`. — hecho 2026-11-16 (`5bf5662d`): prueba determinista del bloqueo de la fila de la institución al guardar el esquema (espera vista en `pg_blocking_pids`, la otra sección sobrevive); `waitingOnACellInsert` mira solo esta base y a quien bloquea la transacción ganadora; subida troceada sin `Content-Length` probada (`GradebookCsvControllerTest`: se leen `MAX_BYTES + 1`). Aceptados sin cambio: «plantilla una sola vez», la garantiza el `INSERT … ON CONFLICT DO NOTHING` sobre el índice único de la raíz (solo siembra quien la insertó); el interbloqueo mover/borrado masivo, Postgres lo detecta y aborta una (se repite) y evitarlo pide un orden de bloqueo común entre material y libro.
  - [x] Rendimiento: sin prueba que cuente consultas de la cuadrícula y `/me/grades`; `Instant.now()` directo en `GradebookReader`; «Emitir a todos» y la regeneración en bloque leen el libro por persona. — consultas: ya hecho (`GradebookQueryCountTest`, cuadrícula y `/me/grades`). Aceptados sin cambio: `Instant.now()` (no hay un `Clock` compartido fuera del calendario; el puerto `official` ya recibe `now`); «Emitir a todos» y la regeneración por persona: trabajos de fondo donde domina el PDF de cada emisión, cada una en su transacción.
  - [x] Producto: activar la aprobación aún exige una tarea obligatoria (`CERTIFICATE_NO_GRADED_ITEMS`); el historial de un ítem borrado no se abre (`?ref=` 404); aviso espurio `ambiguous_column` con un ítem llamado «Nombre»; un ítem exonerado en un bloque abierto dice «Aún no cuenta» en «Mis notas». — hecho 2026-11-16 (`381d36a5`): la aprobación se activa si el libro tiene algo que entra en la nota (actividad o ítem con puntos, obligatorio o no; `CourseGradebook.hasGradedItems`, campo `gradedItems`), como dice la spec §10; el historial de un ítem borrado (404) dice que ya no está en el libro; sin `ambiguous_column` por «Nombre» si el archivo trae otras columnas de ítem; un exonerado dice «No cuenta: exonerado».
  - [x] Frontend: diálogos de la cuadrícula y de la estructura no diferidos por separado; controles de la cabecera fuera del «roving tabindex»; la pestaña elegida no va en la URL; `GRADEBOOK_OVERRIDE_FORBIDDEN` sin aviso si falla la relectura; editor de plantilla sin tope de 20 hermanos y `too_many` sin texto; nombres repetidos «Quitar sin nombre»; `/profile/grades` importa todo `my-grades-view`; la cabecera del curso depende de `/api/tenant/course-roles` (un `isStudent` en `/access` sería más firme). — hecho 2026-11-16 (`abf813f3`, `381d36a5`): diálogos de la cuadrícula y de la estructura con `lazy` (se bajan al abrirlos); pestaña en `?tab=structure`; aviso de `GRADEBOOK_OVERRIDE_FORBIDDEN` aunque falle la relectura; plantilla con tope de 20 por nivel (botones deshabilitados, `too_many` con texto); los nodos sin nombre se nombran por su posición («sin nombre (n.º 1.2)»); `GradeFacts` en `components/gradebook`. Aceptados sin cambio: los controles de la cabecera fuera del «roving tabindex» (son enlaces y botones normales antes del cuerpo; meterlos en las flechas con celdas de dos controles y cabecera de dos filas es un rediseño del teclado); `/course-roles` en la cabecera (va en la misma tanda paralela de lecturas, y `isStudent` en `/access` haría depender `catalog` de `enrollment`, que ya depende de `catalog`).
- [x] **De la e2e de la Tarea 14:** `components/ui/table.tsx` envuelve la tabla en un contenedor con desplazamiento que no es `relative`, como la cuadrícula antes de `46be53bc`: un `sr-only` dentro de una tabla ancha puede ensanchar la página a 320 px (hoy ninguna pantalla medida lo hace). Y con la barra superior fija, tras desplazarse, axe marca `target-size` en el menú del nodo raíz de la estructura (queda medio tapado): la e2e mide desde arriba; valorar `scroll-margin-top` o un margen bajo la barra. — hecho 2026-11-16 (`abf813f3`): `table.tsx` envuelve con `relative` (con prueba). `target-size`: aceptado sin cambio: `html:has([data-app-topbar]) { scroll-padding-top }` ya deja bajo la barra lo que se enfoca o se desplaza a la vista; el aviso solo sale cuando la e2e deja la ventana desplazada a mano.

## Frente E, entrega 3: SCORM — no objetivos y límites (2026-11-14, [[0117-scorm-contenido-en-dominio-aparte-y-nota-calculada]])
Implementada y revisada en la rama (V57, `docs/deploy.md` §47); no fusionada ni desplegada. Menores con detalle en `.superpowers/sdd/2026-11-14-frente-e-entrega-3-scorm/progress.md` (líneas «minor (deferred)»); la revisión final decide cuáles se corrigen.
- [ ] **Antes de desplegar (§47):** confirmar que la zona `kiwikoders.com` está en la cuenta de los Workers; no crear registros A/AAAA/CNAME para `aulas-contenido` (el despliegue crea el registro «Worker»); generar la clave y cargarla en el `.env` y con `wrangler secret put`; humos con sesión de §47 (ninguno hecho en producción); avisar a las instituciones de las decisiones ★.
- [ ] **No objetivos de E3 (spec §3):**
  - secuenciación y navegación de SCORM 2004 (`imsss`, reglas, «rollup» por reglas, objetivos compartidos; hoy `adl.nav.request` se ignora y se navega con el índice), ya declarado en [[0105-hoja-de-ruta-de-requisitos-tecnicos-y-calificador-primero]];
  - AICC y paquetes externos por URL;
  - informe de interacciones (`cmi.interactions` se guardan, no se muestran);
  - abrir el paquete en una ventana aparte;
  - paquetes sin conexión;
  - excepciones por estudiante;
  - ocultar la nota hasta el cierre.
- [ ] **Avisos:** recordatorio de cierre de una actividad SCORM y aviso al calificar (decisión de planificación 12: E3 no tiene `notification`).
- [ ] **Límites que notan las personas (§47 «Límites conocidos»):**
  - el token vale 6 h: una sesión más larga deja de cargar archivos y hay que pulsar «Reintentar»;
  - extracción secuencial (un paquete a la vez por réplica, también entre instituciones); la cuota descomprimida se comprueba pero no se reserva (dos réplicas pueden pasarse un paquete cada una); una entrada enorme no renueva el reclamo; un reintento del SDK con un flujo no rebobinable falla con «storage»;
  - un archivo con `%` en el nombre se enlaza como `%25`; un `identifierref` roto sale como carpeta; un ZIP64 con bytes delante da «no es un .zip válido»; `__MACOSX` dentro de la carpeta envoltorio;
  - un vídeo dentro del paquete no usa la caché del borde en los saltos (`Range`);
  - avisos «avanzó en otra ventana» de más por envíos repetidos del mismo `seq`; sin conexión, dos sesiones del mismo módulo se funden y se pierde el tiempo de la primera;
  - guardar o borrar intentos no invalida el calificador abierto; doble sondeo de 3 s (panel y pestaña); cambiar de pestaña cancela un reemplazo a medio subir sin aviso; la comprobación de tamaño se salta si la cuota no cargó;
  - el informe recalcula el curso entero por página; borrar y guardar a la vez puede publicar un evento de nota de más o de menos.
- [x] **Menores técnicos diferidos** (cerrado 2026-11-16, uno por uno):
  - la contenedora envía también `adl.*`: aceptado sin cambio: el backend las filtra (`LmsElements.accepted`) y filtrarlas también en la contenedora duplicaría la lista de 1.2 y 2004; sigue en los límites de §47;
  - `HEAD` en `/player` daba 405 en el Worker: hecho 2026-11-16: 200 sin cuerpo con las mismas cabeceras, como el espejo de desarrollo (prueba `headOnThePlayerHasTheHeadersWithoutTheBody`);
  - N+1 en `ScormDeadlineSource.upcoming`: aceptado sin cambio: es el mismo patrón que tareas, foros y cuestionarios y solo recorre las actividades que cierran en el rango pedido; quitarlo pide una lectura por lotes en `material` para las cuatro fuentes;
  - intervalos `[from,to)` y `(after,upTo]` mezclables: aceptado sin cambio: son dos consultas de consumidores distintos (calendario y foto al cerrar del calificador), cada una coherente con las de tareas y cuestionarios;
  - `claim(id)` sin tope: aceptado sin cambio: solo lo usan las pruebas (`PackageProcessor.process(UUID)`); la producción reclama con `claimNext`, que sí lo tiene;
  - el `catch` «muerto» de `ScormJobs`: aceptado sin cambio: no está muerto, `store.find` antes del `try` de `process` y `fail` dentro de sus `catch` pueden lanzar (base caída) y ese `catch` mantiene viva la pasada;
  - `Normalized.sessionSeconds` sin uso: hecho 2026-11-16: quitado (la sesión la toma `TrackService` del guardado, antes de normalizar);
  - prueba propia de `Budget`: hecho 2026-11-16: `PackageBudgetTest` (suma, `too-large`, `quota`, el tope del paquete gana, cuota cero);
  - nada liga `scorm_attempt.package_id` con el ítem: hecho 2026-11-16 en código (sin migración): `insert` y `movePackage` solo escriben con un paquete de la misma actividad (si no, `IllegalStateException`) y el guardado da 404 si el paquete del intento es de otro ítem (pruebas `anAttemptNeverTakesAPackageOfAnotherActivity` y `anAttemptPointingAtAPackageOfAnotherActivityIs404`); la restricción en la base (FK compuesta) pediría migración;
  - GCS no admite `DeleteObjects`: aceptado sin cambio: el almacén de producción es R2; con GCS el borrado en lote falla y el barrido lo reintenta (se queda el coste de almacenamiento, ver §47 y la opción (b) de almacén);
  - módulos sobrantes en el índice tras un reproceso con otro lector: aceptado sin cambio: solo pasa al restaurar con una versión del lector que lea otros `identifier`; marcarlos exige una columna (migración) y borrarlos perdería el seguimiento de quien los hizo; siguen abribles y cuentan en la nota, como antes del reproceso;
  - guardar no comprueba que el ítem siga vivo: hecho 2026-11-16: `TrackService.commit` pide `Materials.liveActivityItem` como el lanzamiento (ítem oculto o borrado → 404; prueba `anItemNoLongerLiveRejectsCommits`);
  - claves i18n sin uso: hecho 2026-11-16: fuera `scorm.add.blockLabel/blockHelp` y `scorm.panel.unavailable`; `scorm.panel.loadError` sí se usa (`StaffScormPanel`) y queda;
  - `deadlineChipQuiz` reutilizada para SCORM: hecho 2026-11-16: renombrada a `deadlineChipClose` («Cierre»), la que comparten cuestionario y SCORM;
  - ternarias por `kind` en el calificador y comentarios «tarea o cuestionario»: hecho 2026-11-16: `lib/gradebook/activity-kind.tsx` (`activityLabelKey`, `ActivityKindIcon`, `activityHref`) en la cuadrícula, «Mis notas», la estructura y el historial de la celda; comentarios al día (también `grading/package-info.java` y `GradebookActivityCleanup`).
- [x] **Tras la revisión final (2026-11-14)** (cerrado 2026-11-16, uno por uno):
  - tras un 409 de secuencia vieja la copia local más nueva sobrevivía: hecho 2026-11-16: el borrado se acota por el máximo entre `body.seq` y la secuencia pendiente (prueba `aStaleRejectionDeletesTheCopyOfWhatArrivedDuringTheSend`);
  - archivo de inicio que falta → página en blanco: hecho 2026-11-16: la contenedora sondea con `HEAD` el inicio de cada módulo y, con 404, manda `error`/`missing`; el aula dice «Falta el archivo de inicio de este módulo.» (pruebas en `bridge.test.ts` y `player-view.test.tsx`);
  - en iPhone el aviso de pantalla pequeña sugería «Pantalla completa»: hecho 2026-11-16: sin API de pantalla completa sugiere girar el teléfono o usar una computadora;
  - un 403 por pérdida de matrícula salía como «sesión terminada» y reintentaba: hecho 2026-11-16: estado `forbidden`, aviso propio («Ya no tienes acceso a esta actividad…») y sin reintento; la copia queda y en la próxima visita, con otro 403, se descarta;
  - `make check` no instalaba las dependencias de `scorm-worker`: hecho 2026-11-16: `pnpm install --frozen-lockfile` antes de `pnpm test && pnpm typecheck`;
  - sin prueba determinista del orden de bloqueos al borrar el ítem: aceptado sin cambio: el orden (actividad → paquetes → assets) está en `ScormItemCleanup` y lo recorren las pruebas de borrado; una prueba determinista exige dos hilos y sondear `pg_locks`, desproporcionado para un camino que ya no cambia;
  - el humo de §47 con token vigente solo se simuló contra `handler.ts`: aceptado como comprobación manual: necesita el Worker desplegado y un lanzamiento real; queda en «Humos con sesión» (§47).
- [x] **E2E (ajenas a SCORM, pasan solas)** (hecho 2026-11-16, sin correr la e2e): la ruta de 320 px «aula: vídeo» pasa axe con `{exclude: ['iframe']}` (el reproductor de YouTube); `site-home` «an image uploaded through the editor…» aparta el puntero y espera a que no quede ningún aviso antes de axe. Confirmar en la próxima corrida completa.


## Repaso de producción: humos con sesión pendientes (2026-11-15, revisar al final del orden recomendado)

Bloque 2 del orden recomendado (ver [[estado-actual]]). El humo **sin sesión** pasó el 2026-11-15: portada, `/privacidad`, `/terminos`, login de `testing`, redirección de `admin.`, `ready` de la API, `/sso/callback/google` → 404 en el subdominio de la institución y certificado inexistente → 404 (PDF y verificación).

- [ ] **Humos con sesión de `docs/deploy.md` §38–§47** (unos 70 puntos), en el tenant `testing`. Hacen falta inicios de sesión que solo hace el usuario: administrador, profesor, «Profesor sin edición», dos estudiantes y portal de plataforma. Orden propuesto como admin: §43 plantillas y vista previa del PDF, §40 periodos, §45 esquema de calificación, §47 SCORM con `dos-modulos-2004.zip`, §46 importación GIFT; luego la parte del estudiante. No disparar correos a las cuentas Gmail reales sin preguntar. Correo, SSO y PayPal van con los bloques 3 y 4.
- [ ] **Límite de verificación de certificados por réplica:** `app.*.certificate-verify-per-minute: 30` lo cuenta `RateLimitFilter` en memoria de cada réplica; con 2 réplicas el efectivo es ~60/min (medido: 42 respuestas 404 seguidas antes del primer 429, luego alternan 404/429 según la réplica). Decidir: corregir el texto de §43/§45 de `docs/deploy.md` («30/min por IP») o compartir el contador (BD o Redis), igual que el resto de límites por IP (ver «Límites por IP son por réplica» en Cobros A).

## Cobros: refuerzo del aviso de PayPal (2026-11-15, [[0121-relleno-de-ventas-perdidas-de-paypal-en-el-repaso]])

Bloque 3 del orden recomendado. Hecho en la rama: plazo total en `PayPalClient.send` y relleno de ventas perdidas en el repaso. Sin subir ni desplegar.

- [ ] **Sandbox de PayPal antes de desplegar (usuario + agente):** ✅ **id de venta y ventana de 35 días comprobados el 2026-11-16** (ver [[0121-relleno-de-ventas-perdidas-de-paypal-en-el-repaso]]); **Doble cobro medido el 2026-11-16: PayPal NO cobra la renovación antes de `next_billing_time`** (`next_billing_time` 10:00Z → cobro `6BA88145UM5023405` a las 13:43:22Z, 3 h 43 min después; el ciclo va por la fecha del Pacífico: el primer cobro, 01:35Z, era aún el día 15 en PT). Una suscripción PayPal `ACTIVE` sin baja nunca vence por un cobro que llega tarde (`isDue`). Reembolso v1 y forma de `PAYMENT.SALE.REFUNDED` también comprobados ([[0122-repaso-de-reembolsos-perdidos-de-membresias]]). Queda: `start_time` futuro de la sucesora. `I-J1CYTT5XBTAF` cancelada el 2026-11-16 (`probe cancel`). Medición original: suscripción diaria de 1 USD `I-J1CYTT5XBTAF` (plan `P-8T3581290E238374UNL5F2MY`), primer cobro 2026-11-16T01:35:01Z (venta `5LE16506TE356910G`, id igual al del webhook), `next_billing_time` **2026-11-16T10:00:00Z**; correr `check I-J1CYTT5XBTAF` después de las 10:00Z (y otra vez tras el 2026-11-17T10:00Z) y comparar la hora de cada cobro con el `next_billing_time` previo; luego cancelarla desde sandbox.paypal.com. Original: comprobar que el `id` de `GET /v1/billing/subscriptions/{id}/transactions` es el mismo id de venta que trae `PAYMENT.SALE.COMPLETED` (si no, doble pago y doble asiento al recuperar). Junto con lo pendiente de sandbox de «Cobros: cancelación» (reembolso v1, `start_time` futuro, `PAYMENT.SALE.REFUNDED`) y el doble cobro de la sucesora. Herramienta: `infra/paypal-sandbox-probe.sh` (`list`, `check I-…` da `RESULTADO ventana-35-dias` e `id-venta` y la forma de los webhooks de reembolso/reversión; `daily-plan` crea un plan diario de 1 USD para ver si la renovación se cobra antes de `next_billing_time`). Pide las credenciales sandbox por teclado; la salida no lleva secretos.
- [x] Recuperar también reembolsos y reversiones perdidos (`PAYMENT.SALE.REFUNDED`/`REVERSED`): **hecho en la rama 2026-11-16, sin desplegar** ([[0122-repaso-de-reembolsos-perdidos-de-membresias]]): repaso diario de las membresías (`GET /v1/payments/sale/{id}`); `refunded` se aplica entero, parcial y otros estados quedan en `WARN`. Planes de la plataforma fuera (no mueven saldo). **`state = refunded` comprobado en sandbox (2026-11-16).**
- [x] ~~Una pasada con PayPal caído hace una llamada fallida más por fila~~ (hecho: corte tras 5 caídas seguidas, 10 min).
- [x] **Cerrado 2026-11-16:** las tres pruebas que faltaban están en `MembershipKeepTest` (carrera webhook/relleno → un pago y una venta en el libro mayor; fila EXPIRED reabierta por una renovación legítima recuperada; transacción `PENDING` sin registrar ni asentar). Los tres menores de código se aceptan sin cambio: el contador cuenta una carrera perdida pero nada se duplica; el plazo doble solo cuando hay que pedir token; la llamada en filas que no vencen la necesita el libro mayor. Original — Menores de la revisión: `replayed++` y el `WARN` «recuperada» cuentan una carrera perdida con el webhook (nada se duplica); una llamada puede durar 2× el plazo si antes pide token; filas sin vencer ni baja también hacen la llamada (necesaria para el libro mayor de membresías); faltan pruebas de carrera simultánea webhook/relleno, de membresía EXPIRED reabierta por venta recuperada y de transacción no COMPLETED en membresías.
- [ ] Sandbox: comprobar el intervalo máximo que admite `.../transactions` (se piden 35 días).
- [ ] `docs/deploy.md`: añadir a la sección de cobros que el `WARN` «recuperada por el repaso» en los registros indica webhooks perdidos (revisar la entrega de webhooks en PayPal).

## Bloque 5 del repaso: bundle y cuestionarios (2026-11-16)

Hecho en la rama, sin desplegar: la ficha del curso baja de 323 a 294 KB (`5bfe6633`) y dos salidas en los cuestionarios (`e413688c`).
- [x] **`/tenant/design` sigue en 306 KB** (excepción 306): **revisado 2026-11-16, se deja así.** 227 KB iniciales son los de todo el panel; los 79 KB restantes son la galería de componentes (`next/dynamic`) que se carga siempre al abrir la página (y en el iframe de la vista previa del tema). Pasarla a `React.lazy` solo la escondería del contador; trocearla por secciones no compensa por 6 KB en una página interna del personal.
- [ ] **Más margen en la ficha (opcional):** el muro (≈7,6 KB) y el calendario (≈12,7 KB) van con `next/dynamic` y cuentan; solo se montan al cargar con `?tab=community`/`?tab=calendar` o si la persona no ve el contenido (pestaña por defecto `community`). Pasarlos a `React.lazy` exigiría declarar esas excepciones como la de `?vista=mes`. El comentario de `check-bundle.mjs` que dice que el muro se monta al cargar (ADR-0070) está desfasado: hoy la pestaña por defecto es el contenido.
- [ ] **Turbopack deja entradas huérfanas en `react-loadable-manifest.json`** (tres ids en la ficha tras el cambio; ningún chunk del navegador las pide). `check-bundle` ahora las cuenta 0 con aviso; vigilar si aparecen en otras rutas o si alguna vez sí se pide uno (404 en el navegador).
- [ ] **No probado en un navegador:** abrir «Editar contenido» en la ficha (carga del editor por `React.lazy`), «Abrir mi intento» y «Volver a entrar» con una sesión real; solo pruebas unitarias, `tsc`, `eslint` y el build.
- [x] (hecho el 2026-11-16: confirmación cargada aparte, sin coste en el presupuesto) **Cerrar sesión con respuestas de examen sin enviar** sigue borrándolas sin avisar (privacidad en equipos compartidos); ahora hay «Volver a entrar», pero un aviso en «Cerrar sesión» cuando quedan respuestas pendientes completaría el arreglo (cuidado: el menú está en todas las rutas, presupuesto).

## PagoPlux, revisión final del Plan 1: seguimientos (2026-11-19)

Contexto: [[0009-integracion-pagoplux]] · [[0125-pagoplux-procesador-principal-junto-a-paypal]] · `docs/deploy.md` §54. La ola de arreglos de la revisión final cerró los obligatorios (descartar solo avisos de bandeja, referencia de reembolso con otro importe, candidatos y atascados en la bandeja, WARN de descartes, bloqueo de PayPal sobre un prepago vigente, tope por referencia); esto queda, agrupado:

- [x] (hecho el 2026-11-19, rama `claude/pagoplux-c6-ref-canonico`) **C6 — referencia canónica antes del tope por referencia:** el tope de 5 pedidos/h por `(propósito, referencia)` contaba la cadena del cliente y las grafías de un mismo UUID lo esquivaban. `PaymentPurposeHandler.canonicalRef` (MEMBERSHIP → UUID en minúsculas, PACK → `normalizeCode`, PLAN → `<código>:<periodo>` sin espacios) se aplica antes del tope y es lo que se cotiza y se guarda. Informe en `.superpowers/sdd/2026-11-18-pagoplux/c6-report.md`.
- [x] (hecho el 2026-11-20, rama `claude/paypal-cobro-tardio-huerfano`, apilada sobre la de la ola 3; fusionada a `main` el 2026-11-20 (`ef154325`) y desplegada ese día como `v2.16.0`, sin migración: `MemberSubscriptionService.isOrphanCharge` (fila cerrada, sin baja y sin periodo) trata la venta como cobro tardío —`late_charge`, sin asientos, reembolso entero `late-<saleId>`, baja en PayPal con «Membresía no vigente», nota `ORPHAN_CHARGE`—, `closeNow` no cierra una `PENDING` con venta y `membership.return.failed` avisa del reembolso; **corrección del texto original: no existe ningún cierre de las `PENDING` de PayPal a los 15 minutos** —los 15 min son la guarda `MembershipJoinService.PAYPAL_SWITCH_MIN_AGE`, que impide cambiar una `PENDING` joven a PagoPlux; los cierres reales son el barrido de 24 h, el alta que retoma pasadas 20 h (`RESUME_MAX_AGE`), el cambio a PagoPlux pasados 15 min y los demás llamadores de `closeNow`—; despliegue y consulta de los ya acreditados en `docs/deploy.md` §56, decisiones en [[0135-paypal-cobro-huerfano-sobre-membresia-cerrada]]; los seguimientos están en «PayPal, cobro huérfano: seguimientos (2026-11-20)») **ALTA — huérfano del cobro tardío de PayPal:** un primer cobro que llega para una fila ya cerrada localmente se registraba y se acreditaba a la institución pero **no se reembolsaba al pagador** (PayPal no deja invalidar una suscripción sin aprobar: aprobar tarde es inevitable). **Hechas el 2026-11-20:** desplegar (con la ola 3, `v2.16.0`, §54.10) y la consulta de detección de los huérfanos ya acreditados de `docs/deploy.md` §56, en recuentos sobre producción: 0 ventas de PayPal de membresías en total, nada que reembolsar. **Queda:** repetir la consulta completa (con ids) cada semana el primer mes y tras cualquier incidente de PayPal (§56).
- [ ] **Robustez y operación:** intermitente `MemberLifecycleTest.aFailedCancellationForASuspendedInstitutionStaysOpenFlaggedAndIsRetried` (familia de candados consultivos; `openForSweep` ahora admite filas `ACTIVE PAGOPLUX` que compiten por `MAX_PER_TICK=200`, sin verificar); paso automático `SETTLING → REVIEW` tras N intentos (hoy solo visible en «Pedidos atascados»); acción para cerrar pedidos liberados y perdedores `TRANSACTION_TAKEN` que se quedan en `REVIEW`; pedidos `EXPIRED` reclamables sin tope de antigüedad; un secreto del webhook que no se puede descifrar responde 401 (debería ser 500); índices de candidatos y bandeja si crece el volumen; retención de `pagoplux_event` y `payment_intent`.
- [ ] **Membresías:** la renovación `MEMBERSHIP` cotiza con el precio actual de la oferta y `member_subscription.price_cents` nunca se actualiza; `MembershipJoinService.resume` devuelve el enlace de pago de PagoPlux sin comprobar que siga activo.
- [ ] **Código:** pasar el SpEL `@perm` de `TenantIntentController` a `access.Permissions.has`.
- [ ] **Frontend (verificar en sandbox):** tiempo máximo del cargador del Paybox y detección de que el SDK no enlaza `#pay`; etiqueta duplicada «PagoPlux» en el menú del portal (→ «Bandeja PagoPlux»), nota cruda del backend en la bandeja y tope silencioso de 100 filas; la interfaz no refleja el 409 «otro plan PagoPlux abierto».

## PagoPlux, revisión independiente de `main` tras el merge: hallazgos nuevos (2026-11-19)

Contexto: [[0009-integracion-pagoplux]] · [[0125-pagoplux-procesador-principal-junto-a-paypal]] · [[pagoplux-estudio-de-integracion]] · `docs/deploy.md` §54. Revisión de **solo lectura** de `main` en `8f583846` (merge del PR #4); no se ejecutaron pruebas ni build. Sin críticos verificados: no hay ruta de doble acreditación ni de acceso sin aviso `PAGADO` autenticado. **Veredicto:** sandbox sí (en staging con base propia, tras I1; C6 ya está en `main`); producción no hasta cerrar I1–I5, la tarea 17, el RUC societario y el huérfano de PayPal de la sección anterior (**el huérfano ya está arreglado en la rama `claude/paypal-cobro-tardio-huerfano`, 2026-11-20: falta desplegarlo y consultar los ya acreditados, `docs/deploy.md` §56**). Lo que ya estaba en la sección anterior o en el ledger no se repite aquí.

**Ola 1 de correcciones (2026-11-19, rama `claude/pagoplux-ola1-correcciones`, sin fusionar ni desplegar):** cerrados **I1, I3, I5, I6** y los menores baratos (abajo, con fecha); decisiones en [[0131-pagoplux-cuarentena-y-pago-en-curso]], despliegue en `docs/deploy.md` §54 (V61) y seguimientos en «PagoPlux, ola 1: seguimientos». **Siguen pendientes I2, I4, I7, I8 y «Preguntas para PagoPlux o el sandbox»: esperan las llaves del sandbox, que ya vienen en camino (decisión del usuario, 2026-11-19).**

**Importantes (antes de activar en producción):**

- [x] (hecho el 2026-11-19, rama `claude/pagoplux-ola1-correcciones`: un solo saneador `ParamSanitizer` para nombre, dirección, teléfono, correo, descripción y `PayboxRename`; un campo que queda vacío al sanear es 422 `payer.*`) **I1 — Datos del pagador sin sanear `&` ni `=` (defecto real, S).** `PayboxDataBuilder.data` pasa nombre, dirección, teléfono y correo tal cual y `PayerBody` solo valida el tamaño; solo la descripción pasa por `DescriptionSanitizer`. El estudio (§ parámetros del Paybox) exige sanear también nombres y direcciones: una dirección «Av. Amazonas & Colón» rompe la integración en móviles. Sanear en el backend, quitar de paso `{}<>` (posible inyección de expresiones AngularJS, sin verificar) y añadir prueba.
- [ ] **I2 — Importe distinto: sin resolución en la aplicación (M).** `SettlementService.settle` manda el pedido a `REVIEW` y cierra el aviso; `linkFromInbox` rechaza con 409 si el importe difiere, así que «Liberar» + «Vincular» no sirve y solo queda «Descartar» y conceder a mano. Disparador probable (**sin verificar**): `onAuthorize` trae `interest`/`interestValue`; si el `amount` del aviso incluye intereses de diferido, cada pago diferido cae aquí. Añadir «Liquidar con importe distinto» (nota obligatoria, auditada) y confirmar en sandbox si hay que comparar contra `amountWoTaxes`.
- [x] (hecho el 2026-11-19, rama `claude/pagoplux-ola1-correcciones`: `?intent=` en la URL, 409 `PAYMENT_IN_PROGRESS` en una ventana de 24 h y reclamo guardado en `sessionStorage` antes del POST; límites y seguimientos abajo) **I3 — Recargar `/pagar` pierde el pedido: doble pago del usuario (S–M).** El `intentId` vive solo en estado de React y cada envío crea un pedido nuevo; tras el timeout de 60 s o una recarga vuelve el formulario y el servidor no avisa de que ya hay un `CLAIMED`/`SETTLING` de la misma referencia. Llevar `intent=<id>` en la URL y reanudar la consulta; en `IntentService.create`, 409 «pago en curso» si existe uno reciente del mismo `(institución, propósito, referencia)`.
- [ ] **I4 — Colisión de `id_transaccion` entre sandbox y producción (plausible, sin verificar; S).** Las tres claves únicas (`payment_intent.transaction_id`, `pagoplux_event (transaction_id, state)`, `billing_payment (provider, external_ref)`) no distinguen entorno. Si se certifica sobre la base de producción y PagoPlux numera cada entorno por separado, un pago real con un id ya visto entra por la rama «repetido» del webhook: 200 y no liquida. Columna `environment` dentro de las claves, o prohibir certificar sobre la base de producción. Preguntar a PagoPlux.
- [x] (hecho el 2026-11-19, rama `claude/pagoplux-ola1-correcciones`: cuarentena `pagoplux_rejected_notice`, V61, y respuesta 200; 500 si la cuarentena no se puede guardar) **I5 — Aviso autenticado pero ilegible: 401, no se guarda y gasta el cupo por IP (M).** `WebhookService.rejected` devuelve 401 y `RateLimitFilter` cuenta los 4xx del webhook por IP: 60 avisos raros por minuto (otros eventos, `amount` 0 o ausente) dejan en 429 a los `PAGADO` legítimos, y de lo perdido solo queda un `WARN`. Guardar una fila de cuarentena (id si se leyó, campos que fallan, tamaño) y responder 200, o un 422 que no cuente.
- [x] (hecho el 2026-11-19, rama `claude/pagoplux-ola1-correcciones`: cuarta lista «Avisos con otro estado» con los resaltes «Pedido ya cobrado» y «Posible pago sin aplicar») **I6 — Estados distintos de `PAGADO` se cierran fuera de la bandeja (S; sube la prioridad del Ruling I4 del ledger).** Un éxito con otro texto (el panel dice «Aprobada») o un reverso de un pedido ya `PAID` solo dejan un `WARN`. Cuarta lista en la bandeja, «avisos con otro estado», resaltando los de pedidos `PAID`. **Hacerlo antes del sandbox.**
- [ ] **I7 — El reembolso manual no termina el acceso (decisión + S).** `ManualRefundService` asienta y marca `REFUNDED` pero no llama a `endNowAfterRefund` (el reembolso de la institución sí): reembolso total y el miembro conserva el periodo. Casilla «terminar acceso ahora» o documentarlo como decisión.
- [ ] **I8 — Script de tercero con sesión de administrador en el origen de la institución (arquitectura, L; para el diseño del Plan 2).** `/pagar` exige `billing:manage` en el mismo origen donde corre el Paybox sin SRI; con `strict-dynamic`, un script comprometido puede llamar a toda la API de la institución. Crear el pedido en el origen de la institución y cargar el Paybox en un origen aislado sin cookies (reclamo y consulta ya son públicos por `intentId`).
- [x] (hecho el 2026-11-19: C6 ya está en `main`, `0c3d8147`) **I9 — Fusionar C6** (`claude/pagoplux-c6-ref-canonico`): en `8f583846` el tope por referencia usaba la referencia cruda. Diff leído y correcto.

**Menores:**

- [x] (hecho el 2026-11-19, rama `claude/pagoplux-ola1-correcciones`: pantalla «Estamos verificando tu pago», foco en el resultado y `beforeunload` mientras se procesa; falta probarlo en un navegador real) **Frontend:** `EXPIRED` es estado final también tras un `onAuthorize` con `succeeded` (`hooks.ts`, `FINAL`): con dos reclamos fallidos y el pedido caducado la página dice «inícialo de nuevo» a quien acaba de pagar; al pasar a «listo» se desmonta el formulario y se pierde el foco; sin `beforeunload` durante «procesando».
- [ ] **Bandeja:** «Liberar» se deshace solo (`retryStuck` vuelve a casar el aviso reabierto con el mismo pedido en ≤ 5 min si coincide la identificación); la lista de revisión solo ofrece «Liberar», falta «Reintentar liquidación» para un conflicto ya resuelto (el backend lo admite vinculando el aviso a su mismo pedido).
- [x] (hecho el 2026-11-19, rama `claude/pagoplux-ola1-correcciones`: el log sanea ambos y `state` admite hasta 64 caracteres, más va a cuarentena) **Webhook:** el log del fallo (`WebhookService`, rama 500) registra `state` e `id_transaccion` sin `forLog`; `state` no tiene tope de longitud y entra en un índice único (uno muy largo daría 500 en bucle, sin verificar).
- [ ] **Operación:** el módulo no tiene métricas ni alerta; añadir aviso al superadministrador con bandeja no vacía, `SETTLING` > 30 min y 401 autenticados.
- [x] (hecho el 2026-11-19, rama `claude/pagoplux-ola1-correcciones`: `actor()` exige un principal `Kind.PLATFORM` en `update` y `test`) **Código:** `PlatformPagoPluxController.actor()` no comprueba `Kind.PLATFORM` (el de la bandeja sí).
- [ ] **Código:** validador de notas copiado en dos controladores más retiros; constante `PAGOPLUX` repetida; extraer el prepago de `SubscriptionService` y `MemberSubscriptionService` antes del Plan 2; SPI neutral de proveedor (`PaymentPurposeHandler` fuera de `pagoplux`, `provider` en `PaidIntent` y `payment_intent`) pensando en el Plan 2 y DeUna.
- [ ] **Pruebas que faltan:** liberar seguido de reintento, reverso tras `PAID`, importe con intereses, e2e de plan y de alta pública con resultado en revisión y con timeout.

**Preguntas para PagoPlux o el sandbox (además de spec §10):** semántica de `clientID` y si es editable; si `amount` incluye intereses o IVA; qué hace PagoPlux ante 401, 429 y 500; si `id_transaccion` es predecible y único entre entornos; si `token` es un voucher o un token de tarjeta reutilizable (hoy se guarda en claro y se muestra en la bandeja); si efectivo y transferencia se pueden desactivar en el establecimiento (un pago a más de 24 h del pedido queda fuera de la ventana de candidatos y la membresía `PENDING` se abandona a las 48 h); plazo de liquidación y contracargos (la venta de membresía suma saldo retirable al instante).

## PagoPlux, ola 1: seguimientos (2026-11-19)

Contexto: [[0131-pagoplux-cuarentena-y-pago-en-curso]] · [[0132-pagoplux-reconciliacion-desde-la-bandeja]] (la ola 2 cierra los marcados con la rama `claude/pagoplux-ola2-bandeja`, desplegada como `v2.15.0`) · [[0009-integracion-pagoplux]] · `docs/deploy.md` §54 · rama `claude/pagoplux-ola1-correcciones`. Menores que la revisión de cada tarea dejó diferidos; ninguno bloquea el sandbox. La revisión final de la ola (2026-11-19) añadió los dos de prioridad alta de abajo y arregló en la propia rama el 500 a un `PAGADO` ilegible (Ruling 6), el id numérico en la cuarentena, `restartable` (M3) y el mensaje por campo de un 422 `payer.*` (M4).

**Prioridad ALTA: antes de habilitar PagoPlux en producción** (revisión final de la ola, I-1 c e I-2)
- [x] (hecho el 2026-11-19, rama `claude/pagoplux-ola2-bandeja`: V62 `resolved_at`, `POST /api/platform/pagoplux/inbox/quarantine/{id}/register` y diálogo en la bandeja; el aviso registrado lleva la nota `REGISTRADO:` y **nunca se liquida solo**, solo «Vincular a pedido»; procedimiento en `docs/deploy.md` §54.9, decisiones en [[0132-pagoplux-reconciliacion-desde-la-bandeja]]) **Acción de bandeja «Registrar aviso» sobre una fila de cuarentena `PAGADO`** (I-1 c): el operador introduce el `id_transaccion` y el importe leídos del panel de PagoPlux y una nota; crea un `pagoplux_event` manual que cae en «Avisos sin casar», desde donde se usa «Vincular a pedido». Requiere **V62** con `resolved_at` en `pagoplux_rejected_notice` (la fila queda resuelta y deja de contar). Restaura la traza `billing_payment` y el asiento del libro mayor que una concesión manual no deja. Con el 500 del Ruling 6 un `PAGADO` ilegible se reintenta, pero si el reintento no llega (o PagoPlux no reintenta 5xx) esta es la única vía con traza contable.
- [x] (hecho el 2026-11-19, rama `claude/pagoplux-ola2-bandeja`: `POST /api/platform/pagoplux/inbox/intents/{id}/review`, nota `REVISIÓN MANUAL:`, conserva la transacción, solo un `CLAIMED` atascado y nunca degrada un `SETTLING` o `PAID`; §54.9 y [[0132-pagoplux-reconciliacion-desde-la-bandeja]]) **Acción «Enviar a revisión» para un pedido `CLAIMED` atascado** (I-2; antes en «Cuarentena y bandeja»: «no se puede liberar desde la bandeja»): nota obligatoria y auditoría; `markReview` ya admite `CLAIMED`; un `REVIEW` no dispara el 409 `PAYMENT_IN_PROGRESS` (deja de bloquear su referencia 24 h) y «Liberar» ya funciona después.

**Cuarentena y bandeja**
- [ ] **Reintentos sin fin de un `PAGADO` ilegible** (Ruling 6): cada 500 añade otra fila de cuarentena con el mismo `id_transaccion`. Si el sandbox muestra que PagoPlux reintenta sin límite, acotarlo (p. ej. 200 a partir de N filas del mismo `id_transaccion`) sin migración.
- [ ] **M5: la cuarentena solo conserva `[A-Za-z0-9_ -]`** del `id_transaccion`: un id real con `.`, `:` o `/` no coincidiría exacto con el del panel de PagoPlux al conciliar. Ampliar el conjunto (manteniendo el `CHECK` de la tabla sin texto libre) cuando el sandbox muestre el formato real.
- [x] (hecho el 2026-11-19, rama `claude/pagoplux-ola2-bandeja`: las `PAGADO` de cuarentena sin resolver van primero, `COALESCE(state = 'PAGADO', false) DESC` para que un estado nulo no cuente) **M6: fijar arriba las filas de cuarentena `PAGADO`** de «Avisos con otro estado»: con el tope de 100, una ráfaga de basura autenticada puede sacar de la lista un «Posible pago sin aplicar».
- [ ] **Retención de la cuarentena e índices:** la tabla no tiene purga ni cierre (solo crece con avisos autenticados) y `pagoplux_event` no tiene índice por `received_at` ni parcial `state <> 'PAGADO'` para la lista «Avisos con otro estado»; una fila de cuarentena más vieja que las 100 más nuevas sale de la lista aunque siga en la tabla. Cierre o descarte con nota, retención y migración del índice si el volumen crece.
- [x] (hecho el 2026-11-19, rama `claude/pagoplux-ola2-bandeja`: `Reason.read(String)` devuelve `UNKNOWN`, solo de lectura, y la bandeja lo muestra como «Motivo no reconocido») **`Reason.valueOf` al leer filas de cuarentena** rompería la lectura de un backend anterior ante un motivo nuevo (como `SubscriptionSource.valueOf`): leer con tolerancia o no añadir motivos sin pensar en el N-1.
- [ ] **`sanitized()` podría colapsar «PAG*ADO» a `PAGADO` en cuarentena** (falso positivo inocuo; exige un emisor autenticado).

**Frontend de pago**
- [x] **`restartable` debe exigir además que no haya un id de transacción guardado** (hecho en la revisión final de la ola, M3: `transactionId === null && !storedTransaction(id)`, con prueba del `CLAIMED` tras un 409 con id guardado).
- [ ] **M7: presupuesto de bundle al límite:** la ruta más pesada sujeta al límite general es `/platform/console/design` con 299/300 KB (`/tenant/pagar` está en 180 KB, medido en la revisión final de la ola; la cifra «/pagar en 299» de la revisión venía del máximo global); el próximo cambio en esa ruta o en lo común lo rompe.
- [ ] **Las claves `pagoplux:claim:<intentId>` de pedidos abandonados no se limpian nunca** (acotadas a la pestaña; solo el id de transacción, sin datos personales).
- [ ] **La comprobación al reanudar compara solo el `purpose`:** un pedido pagado del mismo propósito pero otra referencia (p. ej. otro plan) aún mostraría «Pago confirmado» en un enlace manipulado; la vista de estado no trae `ref`. Añadir la referencia canónica a la vista de estado y compararla.
- [ ] **`history.replaceState` con `?intent=` (Next 16) y `beforeunload` solo están probados en jsdom:** comprobarlos a mano en un navegador real durante el sandbox (§54.5 del despliegue, punto 4).
- [ ] **El 409 `PAYMENT_IN_PROGRESS` revela el `intentId` existente** a quien ya está autorizado para esa referencia (aceptado y documentado en el ADR); el límite de diseño de dos pestañas que crean entre la comprobación y el insert sigue permitiendo un segundo pedido.

**Datos del pagador**
- [x] (hecho el 2026-11-19, rama `claude/pagoplux-ola2-bandeja`: `PagoPluxConfig.ready()` mira el nombre saneado y `SettingRegistry` exige una letra o un dígito) **`PayboxRename` puede quedar vacío tras sanear** mientras `PagoPluxConfig.ready()` comprueba el valor sin sanear: validarlo en `SettingRegistry` (rechazar un nombre que quede vacío).
- [x] (hecho el 2026-11-19, rama `claude/pagoplux-ola2-bandeja`: 422 `payer.email` si el saneado difiere del correo recortado) **Sanear un correo por borrado puede cambiar el buzón** (`o&brien@…` → `obrien@…`): preferir un 422 `payer.email` si el saneado difiere del crudo (desde M4 la página ya marca el campo con su mensaje).
- [ ] **`+`, `%`, `#`, `?`, `;`, comillas y barra invertida** en nombre, dirección, teléfono, correo y `PayboxRename` no se han verificado contra el Paybox (un `juan+pagos@gmail.com` se volvería espacio si arma una query sin codificar): comprobar en el sandbox (`docs/deploy.md` §54.5, punto 5).
- [x] (hecho el 2026-11-19, rama `claude/pagoplux-ola2-bandeja`: `ParamSanitizer` los quita sin dejar hueco; el unidor de ancho cero deshace los emoji compuestos: aceptado) **Los caracteres de formato Unicode** (ancho cero, direccionales) pasan el saneador.

**Pruebas**
- [ ] **Aislamiento de la limpieza de la cuarentena en `PagoPluxWebhookTest`:** borra por `received_at` sobre una tabla global (posible flaky si otra clase escribe a la vez) y falta una prueba de JSON anidado muy profundo (≈ 8000 `[`).

## PagoPlux, ola 2: seguimientos (2026-11-19)

Contexto: [[0132-pagoplux-reconciliacion-desde-la-bandeja]] · [[0131-pagoplux-cuarentena-y-pago-en-curso]] · [[0134-pagoplux-anular-registro-y-descartar-cuarentena]] (la ola 3 cierra las dos de prioridad alta y las dos de redacción) · [[0009-integracion-pagoplux]] · `docs/deploy.md` §54.9 y §54.10 · rama `claude/pagoplux-ola2-bandeja` (desplegada como `v2.15.0` el 2026-11-19) y rama `claude/pagoplux-ola3-bandeja` (fusionada a `main` y desplegada como `v2.16.0` el 2026-11-20). Lo que la revisión final de la ola 2 y la de cada tarea dejaron abierto: dos acciones de prioridad alta que se mitigaron con documentación y con el texto de la interfaz (Ruling P6 del ADR) y los menores que no entraron en la tanda final de arreglos. Lo cerrado en esa tanda (importe de «Registrar aviso» como `BigDecimal`, Javadoc, textos del diálogo, receta SQL, retroceso a N-1) no se repite aquí.

**Prioridad ALTA: antes de habilitar PagoPlux en producción**
- [x] (hecho el 2026-11-19, rama `claude/pagoplux-ola3-bandeja`; fusionado a `main` el 2026-11-20 (`ef154325`) y desplegado como `v2.16.0`: V63 `registered_event_id`, `POST /api/platform/pagoplux/inbox/events/{id}/annul` «Anular registro» borra el aviso registrado abierto y sin casar y reabre su fila de cuarentena, con su fecha original; corregir = anular y registrar de nuevo; «Descartar» un aviso registrado pasa a 409; procedimiento en `docs/deploy.md` §54.9, despliegue en §54.10, decisiones en [[0134-pagoplux-anular-registro-y-descartar-cuarentena]]) **Acción «Corregir/anular aviso registrado»** (I-1): hoy un `id_transaccion` o un importe equivocados en un aviso `REGISTRADO:` solo se corrigen por SQL (`docs/deploy.md` §54.9) y «Descartar» sobre un aviso registrado **envenena la transacción**: el reintento real `PAGADO` se deduplica contra el descartado (200, sin acceso, sin camino de interfaz). Opciones: descartar un aviso `REGISTRADO:` lo **borra y reabre la fila de cuarentena**, y/o corregir importe e id con auditoría (solo ids, nunca valores).
- [x] (hecho el 2026-11-19, rama `claude/pagoplux-ola3-bandeja`; fusionado a `main` el 2026-11-20 (`ef154325`) y desplegado como `v2.16.0`: `POST /api/platform/pagoplux/inbox/quarantine/{id}/discard`, nota obligatoria guardada en `discard_note` (solo visible por SQL), auditoría `pagoplux.inbox.discard-quarantine` con el id, cualquier fila sin resolver; `docs/deploy.md` §54.9 Procedimiento C, [[0134-pagoplux-anular-registro-y-descartar-cuarentena]]) **Acción «Descartar fila de cuarentena»** (I-3): fija `resolved_at` sin crear aviso, auditada por id y con nota obligatoria. Las pruebas del sandbox pegan a la base de producción (`docs/deploy.md` §54.2) y dejarán filas `PAGADO` fijadas arriba sin cobro real; hoy solo se cierran por SQL (§54.9, Procedimiento C), sin rastro en la auditoría del portal.

**Menores abiertos**
- [ ] **M-T1-4:** el marcador `REGISTRADO:` (por prefijo de la nota) se pierde si un aviso registrado se vincula, acaba en `REVIEW` por un conflicto y «Liberar» lo reabre: queda como aviso normal sin identificación. Una columna propia (y otra migración) si la regla importa más.
- [ ] **M-T2-2 / P5:** `markReview` admite `REVIEW`→`REVIEW` y puede sobrescribir la nota `REVISIÓN MANUAL: …` por la del sistema (aceptado en el ADR, sin riesgo de dinero); decidir si se añade una guarda por `MANUAL_REVIEW_PREFIX`.
- [ ] **M-T2-3:** helper `claimedIntent(Duration)` en las pruebas de la bandeja (hoy `new Intent(...)` de 19 argumentos repetido en `PlatformPagoPluxInboxControllerTest`).
- [ ] **M-T3-2:** `PagoPluxEventStore.PINNED_STATE` es un alias del `SettlementService.PAID_STATE` de paquete; hacer público `PAID_STATE` y quitar el alias.
- [ ] **M-T3-3:** la prueba de fijado (`pinnedPaidQuarantineSurvivesTheCapAndComesFirst`) asume que ninguna otra clase deja una fila `PAGADO` sin resolver en la tabla compartida (hoy es cierto).
- [ ] **M-T4-4:** no hay prueba directa de `DescriptionSanitizer` con caracteres de formato.
- [ ] **M-T4-5:** el texto del error de correo en `/pagar` cuando el correo trae un carácter invisible (ZWSP o LRM de Teams): da 422 `payer.email` sin nada visible que corregir.
- [ ] **M-T5-2:** cobertura del diálogo «Registrar aviso»: solo Escape está probado con un envío pendiente; faltan `+12`, importes de 10 o más dígitos y `12,5`, y el aviso de importe no distingue «demasiado grande».
- [ ] **M-T5-3:** `registerDialogValidatesBeforeCalling` es un test secuencial largo: partirlo en casos.
- [ ] **M-T5-4:** la propiedad `conflict` de `NoteDialogContent` es inalcanzable para el diálogo de revisión.
- [ ] **M-T5-5 / M-T5-6:** `centsToUsd` se importa de `platform-billing/format` (acoplamiento menor) e `inbox-view.tsx` ronda las 600 líneas con cinco diálogos: extraerlos a un archivo hermano si vuelve a crecer.
- [ ] **m-4:** tras registrar o enviar a revisión, la fila desaparece y el foco cae al `body`.
- [ ] **m-5:** el lote de reintentos `unprocessed(…, 100)` lo pueden ocupar los avisos registrados abiertos (el reintento los salta); solo importa con 100 o más abiertos en 24 h.
- [x] (hecho el 2026-11-20, rama `claude/pagoplux-ola3-bandeja`: el comentario SQL ya dice que una fila resuelta solo dice que se registró un aviso —o se descartó la fila— y manda a mirar el aviso y el pedido de esa transacción, y el punto (d) del retroceso lo dice igual; `docs/deploy.md` §54.7 y §54.9) **Redacción de `docs/deploy.md` (re-revisión de la tanda final):** el comentario SQL del Procedimiento C (≈ línea 3943: «si hay una fila con `resolved_at` no nulo, el cobro ya se aplicó») y el punto (d) del retroceso (≈ 3827: «N-1 no sabe que ya se aplicaron») afirman de más: una fila resuelta solo dice que se registró un aviso, que puede seguir abierto, vinculado y liquidado, o descartado. La instrucción segura es «ya se registró; mirar el aviso y el pedido de esa transacción (consultas del paso 6 de A) antes de actuar». La regla (d) «comprobar `resolved_at`» sigue siendo correcta.
- [x] (hecho el 2026-11-19, rama `claude/pagoplux-ola3-bandeja`, commit `f36e3973`: el Javadoc de `otherStates` y el de la clase ya describen «Registrar aviso» y «Descartar») **Javadoc residual:** `PlatformPagoPluxInboxController.otherStates` (≈ línea 112) aún dice «(ola 1, R2; ola 2, R7; solo lectura)» para una lista que ya tiene «Registrar aviso».

## PagoPlux, ola 3: seguimientos (2026-11-20)

Contexto: [[0134-pagoplux-anular-registro-y-descartar-cuarentena]] · [[0132-pagoplux-reconciliacion-desde-la-bandeja]] · [[0009-integracion-pagoplux]] · `docs/deploy.md` §54.10 · rama `claude/pagoplux-ola3-bandeja` (fusionada a `main` y desplegada como `v2.16.0` el 2026-11-20). Lo que la revisión final de la rama y la de cada tarea dejaron abierto; los ids son los del registro de la ola (`.superpowers/sdd/2026-11-19-pagoplux-ola3/progress.md`, fuera de git): M = tarea 1, N = tarea 2, F = tarea 3, G y H = tarea 4, K = hallado en la tanda final. Lo cerrado en esa tanda (I1 a I3, J4 a J10, G1 a G8, H1, F4 y N1) no se repite aquí. **El de accesibilidad que más vale hacer a continuación es F2.**

**Recomendaciones del revisor final (la siguiente ola; R1 y R3 de la ola 3 son vinculantes tal como están)**
- [ ] **R-a:** proteger `discard` por el enlace `registered_event_id` y no por el prefijo de la nota: cierra «Liberar y luego Descartar» para todo registro posterior a V63, sin migración; permitir anular si una fila enlaza el aviso abierto y sin pedido, sea cual sea su nota (R1/R3 de la ola 3 son vinculantes tal como están: va a la siguiente ola). Relacionado con `M-T1-4` del grupo de la ola 2 (la marca por prefijo de la nota).
- [ ] **R-b:** código de error propio para `NO_SOURCE` para que la interfaz señale la receta SQL en lugar de un conflicto genérico (hoy el 409 de «Anular registro» es el mismo para `NOT_ANNULLABLE` y `NO_SOURCE` y el texto del diálogo cubre las dos causas, I1).

**Menores abiertos: interfaz y accesibilidad**
- [ ] **F2 (el de accesibilidad que más vale hacer a continuación):** la advertencia fuerte de una fila `PAGADO` va en un `Alert role="status"` fuera de `aria-describedby`: plegarla a la descripción del diálogo para `PAGADO`; el aviso intermedio de una fila sin estado legible (J7) tiene el mismo problema.
- [ ] **F1:** botones ocultos «Descartar Sin transacción» duplicados en varias filas (`aria-describedby` hacia la celda de motivo o de fecha).
- [ ] **F3:** frase torpe «La fila de cuarentena Sin transacción se cierra…» cuando la fila no tiene `id_transaccion`.
- [ ] **F6:** tras descartar o anular con éxito, el foco cae al `body` (patrón existente; ver `m-4` del grupo de la ola 2).
- [ ] **F7:** tres bloques `submit*` parecidos en `inbox-view.tsx`.

**Menores abiertos: pruebas del frontend**
- [ ] **F5:** el nombre `discardQuarantineConflictAndNotFoundCloseAndRefresh` no coincide con el comportamiento: el diálogo sigue abierto con el mensaje (la anulación sí cierra).
- [ ] **F8:** las 9 líneas `HTMLCanvasElement getContext` del ayudante axe, sin `act()`.
- [ ] **F9:** `const row` repetido en dos `describe` de `inbox-view.test.tsx`.
- [ ] **F10:** el informe de la tarea 3 contó 14 claves de mensajes nuevas y eran 15 (de proceso, sin efecto en el producto).

**Menores abiertos: backend y pruebas del backend**
- [ ] **M1:** `registerFromQuarantine`, rama `ALREADY_RECORDED`: si una anulación borra el aviso entre el `ON CONFLICT` y el `SELECT … .single()`, `EmptyResultDataAccessException` ⇒ 500 espurio (la transacción se revierte y el reintento funciona); leer con `.optional()` y reintentar el insert.
- [ ] **M2 / G11:** `blockedOn` / `awaitBlockedOn` duplican `blockedOnTheRow` / `awaitBlockedOnTheRow` en `PagoPluxEventStoreTest`.
- [ ] **M3:** ninguna prueba fija el orden `NOT_ANNULLABLE` antes de `NO_SOURCE` (un aviso cerrado o vinculado sin fila de origen).
- [ ] **M4:** aserción críptica `isPresent()).isNotEqualTo(!resolved(q))` (≈ línea 728 de `PagoPluxEventStoreTest`).
- [ ] **M5:** `PagoPluxEventStoreTest` ya tiene ≈ 891 líneas: separar la parte de anular y descartar en otra clase.
- [ ] **M6:** una nota de más de 500 caracteres en el almacén solo se prueba en el esquema (el 422 del controlador sí se prueba).
- [ ] **N2:** `.doesNotContain("control")` sobre el 422 de la bandeja depende del texto del error.
- [ ] **N3:** el `Event` de 14 argumentos «registrado sin fila de origen» se construye dos veces (servicio y controlador): fábrica compartida.
- [ ] **N4:** los casos 404 de la bandeja no comprueban que no se escribió auditoría (los 409 sí).
- [ ] **N5:** `anAnnulledRowComesBackPinnedAtTheTop` supone que no hay otra fila `PAGADO` sin resolver en la base compartida (hoy es cierto).
- [ ] **N6:** `WebhookServiceTest:342` tiene `.doesNotContain("123")` sobre un log: la misma intermitencia que arregló L6 si el mensaje lleva un UUID (sin verificar).
- [ ] **K2:** la rama `body == null` (inalcanzable: `@RequestBody` es obligatorio y da 400) existe también en `discard` (aviso) y en `register`, y la prueba que fija el 400 sin cuerpo solo cubre «Descartar» una fila de cuarentena (J8); decidir si se quita la rama o se prueba también.

**Menores abiertos: documentación**
- [ ] **G9:** el informe de la tarea 4 decía que el ADR 0132 lleva el aviso de la ola 3 «en cada límite» y solo lleva una nota arriba (de proceso; la tanda final no reescribió el ADR 0132, solo corrigió su frase de estado).
- [ ] **G10:** `docs/deploy.md` §54.9 A y C usan «se corregían» y «era definitivo» para un comportamiento que sigue vigente hasta `v2.16.0` (lo cubre el aviso «Qué vale hoy y qué vale desde la ola 3»): revisar el tiempo verbal al desplegar.
- [ ] **H2:** el aviso de §54.9 dice que «cada consulta y receta» lleva etiqueta de esquema, pero el Procedimiento A (paso 6), el B (paso 1) y el `UPDATE` de corrección no la llevan (todas son seguras en V62).
- [ ] **H3:** §54.7 V63 (a) cita «Avisos registrados a mano abiertos sin fila de origen» y la consulta de §54.9 se llama «Los registrados a mano abiertos SIN fila de origen»: unificar el nombre.
- [ ] **H4:** el Procedimiento C (paso 7) manda a reabrir la fila «por SQL (abajo)» y con V62 esa receta no se publica (necesita V63): decir «con V63».
- [ ] **K1:** `docs/deploy.md` §54.7, retroceso de la ola 2 (b), manda a «redesplegar los Workers desde la etiqueta `v2.14.0`»: tras `v2.15.1` revertiría también esa versión de rendimiento (el mismo error que I2 en la ola 3); decir `v2.15.1` o `wrangler rollback`.
- [ ] **H5:** el ADR 0132 (línea 10) aún dice «próxima etiqueta `v2.15.0`» junto a «desplegada como `v2.15.0`» (tiempo verbal de la frase de estado que corrigió la tanda final).
- [ ] **H6:** `docs/deploy.md`, receta «Reabrir una fila», paso 1 («Regla»): ante cualquier aviso existente manda a «Anular registro» o a la receta SQL de corrección, y ambas valen solo para un aviso `REGISTRADO:` abierto; para uno real, vinculado o cerrado se inspecciona el pedido (Procedimiento A, paso 6). Falta decir qué hacer ante `UPDATE 0` (volver al paso 1).
- [ ] **H7:** el aviso intermedio para una fila de cuarentena sin estado (`info`, `discardQuarantineUnreadableHint`) está en el CHANGELOG y en `estado-actual.md`, pero no en `docs/deploy.md` (Procedimiento C paso 2 ni la viñeta «Interfaz» de §54.10), que solo describen la advertencia fuerte de `PAGADO`.
- [ ] **H8:** la rama inalcanzable `body == null` de K2 también está en `sendToReview` (líneas ≈ 168, 182, 217 y 231 del controlador): K2 la omite.

## PayPal, cobro huérfano: seguimientos (2026-11-20)

Contexto: [[0135-paypal-cobro-huerfano-sobre-membresia-cerrada]] · [[0134-pagoplux-anular-registro-y-descartar-cuarentena]] (la ola 3 sobre la que va apilada la rama; esta era «la siguiente pieza») · [[0107-baja-con-intencion-primero-y-sucesora]] (la tubería del cobro tardío) · `docs/deploy.md` §56 · rama `claude/paypal-cobro-tardio-huerfano` (fusionada a `main` y desplegada como `v2.16.0` el 2026-11-20). Lo que el plan dejó fuera y lo que la revisión de cada tarea dejó parqueado; los ids son los del registro del plan (`.superpowers/sdd/2026-11-20-paypal-cobro-tardio-huerfano/progress.md`, fuera de git): Q = tarea 1 (el cobro huérfano, `39cc6b1d`), S = tarea 2 (la guarda de `closeNow`, `f9f88927`), U = tarea 3 (el texto de la página de retorno, `477333d0`).

**Antes de ofrecer los dos medios en membresías en producción**
- [ ] **Desplegar y probar en el sandbox de PayPal:** fusionar y desplegar la rama (con la ola 3, `v2.16.0`; `docs/deploy.md` §54.10 y §56) y comprobar el flujo completo —aprobar tarde una suscripción cuya fila ya se cerró: pago `late_charge`, ningún asiento, nota `ORPHAN_CHARGE`, reembolso `late-<saleId>`, baja con «Membresía no vigente»—, que hasta hoy solo se probó con `FakePayPal`.
- [ ] **Huérfanos ya acreditados en producción (R7):** el dueño ejecuta la consulta de detección de `docs/deploy.md` §56 (solo lectura; no se ha ejecutado contra producción) y reembolsa lo que salga en el panel de PayPal; el `PAYMENT.SALE.REFUNDED` se concilia solo. Decidir si la plataforma absorbe la tarifa del procesador de esos (un `ADJUSTMENT`).

**Hermanos fuera de alcance**
- [ ] **`PLATFORM_PLAN`, la misma forma:** `SubscriptionService.closePending` cierra una `PENDING` del plan de la plataforma que PayPal puede cobrar si se aprueba tarde, y `PayPalWebhookService.saleCompleted` registra esa venta como un cobro legítimo del plan (pago `PLATFORM_PLAN`) sobre la fila cerrada, sin reembolso.
- [ ] **Pedido de paquetes:** `PackOrderStore.complete` (llamado desde `PackService.credit`) devuelve `false` para un pedido ya cancelado y la captura de `PAYMENT.CAPTURE.COMPLETED` se descarta en silencio (el comentario supone que «otro camino ya acreditó»): ni créditos, ni pago registrado, ni reembolso.
- [ ] **`retireStranded` sin marca ni reintento:** si PayPal no cancela la suscripción de una fila cerrada que cobra, nada la marca ni la reintenta por calendario; un cobro huérfano cada ciclo se reembolsa solo (con la tarifa de PayPal a cargo de la plataforma). Marcar la baja pendiente (como la de una baja pedida) o un repaso de suscripciones activas de filas cerradas (relacionado con Q7).
- [ ] **La nota `unknown subscription`** (`PayPalWebhookService.UNKNOWN_SUBSCRIPTION`): un cobro de una suscripción que ninguna fila local reclama solo deja esa nota y nadie lo reembolsa (`docs/deploy.md` §24.5 la manda a vigilar).
- [ ] **`remoteEnded` con venta acreditada** (la preocupación 1 de la tarea 2; ver S3): una `PENDING` con una venta acreditada cuya suscripción PayPal da por `CANCELLED`/`EXPIRED` se cierra con la venta acreditada, sin periodo y sin reembolso; el tratamiento correcto (activar con periodo y registrar la baja, o reembolsar) es un rediseño. Mientras tanto deja un `warn` con ids (I1, 2026-11-20) y la consulta de §56 la lista (§56 manda repetirla cada semana el primer mes y tras un incidente de PayPal o del webhook).

**Menores abiertos: tarea 1 (el cobro huérfano)**
- [ ] **Q1:** el `warn` compartido de `refundLateCharge` ya no dice «llegó con la baja pedida» y cada huérfano deja dos líneas (una específica y una neutra): dejar una.
- [ ] **Q2:** «Baja pedida» sigue como literal junto a la constante `NOT_IN_FORCE` en `MemberSubscriptionService`: subirlo a constante.
- [ ] **Q3:** un evento huérfano sobre una venta ya registrada en la misma fila (la carrera de R6 o un huérfano acreditado por el comportamiento anterior) deja la nota `ORPHAN_CHARGE` aunque no se reembolsó nada (igual que `LATE_CHARGE`).
- [ ] **Q4:** ninguna prueba fija la pata `cancellation() == null` del predicado (se podría con `superuser(...)` poniendo `cancel_requested_at` en una fila cerrada sin periodo).
- [ ] **Q5:** `entries` y `paymentsWhere` de `MembershipOrphanChargeTest` son copias literales de las de `MemberLifecycleTest` (≈ 74-85): subirlos a `MembershipTestSupport`.
- [ ] **Q6:** `theOrphanWarningCarriesOnlyIds` solo captura el logger de `MemberSubscriptionService`: las demás líneas del camino (p. ej. las de `LateChargeRefunds`) no se vigilan.
- [ ] **Q7 (aceptado, R4/R5):** si la baja en PayPal falla siempre, nada la reintenta por calendario y cada ciclo se reembolsa con la tarifa de PayPal a cargo de la plataforma (ver el ítem de `retireStranded`).

**Menores abiertos: tarea 2 (la guarda de `closeNow`)**
- [ ] **S1 (resto):** `cancelForSuspendedTenant` (≈ 1197-1206 de `MemberSubscriptionService`) pide la baja a PayPal **antes** de que `closeNow` rechace. **Hecho el 2026-11-20 (tanda final de la revisión):** el Javadoc ya dice el orden real (una venta implica PayPal `ACTIVE`, la baja prospera, `closeNow` se niega y la fila acaba por `remoteEnded` con la venta acreditada, sin periodo y sin reembolso, con el `warn` de I1) y `theSuspendedInstitutionSweepOverAChargedPendingRowEndsClosedWithTheSaleCreditedAndNoRefund` prueba ese orden; la prueba anterior queda etiquetada como la de la guarda con PayPal aún en `APPROVAL_PENDING`. **Queda abierto:** mientras la institución siga suspendida cada barrido repite la baja, la lectura y el `warn`; comprobar `charged()` antes de `tryCancel`, o usar `closePending`, lo evitaría pero cambia el comportamiento (con una venta acreditada, no pedir la baja deja a PayPal cobrando el ciclo siguiente): decidirlo con una prueba del cobro posterior.
- [ ] **S2:** cancelar la institución (`MemberCancellationService.stop`) una sucesora `PENDING` ya cobrada no queda aplicado (200 sin cancelación; el miembro sigue cobrándose hasta repetirla); ventana muy estrecha.
- [x] (hecho el 2026-11-20, tanda final de la revisión: la prueba fija un asiento `SALE`, ningún reembolso pedido, la cuenta del alta borrada y el `warn` con solo ids) **S3:** la prueba de `remoteEnded` (`aChargedPendingRowThatPayPalAlreadyEndedIsNotLeftPendingForever`, ≈ 787-795) solo afirma `CANCELLED`: fijar también la traza de dinero (un `SALE`, sin reembolso, estado de la cuenta), porque ese camino sigue siendo un huérfano ya acreditado que exige el remedio manual.
- [ ] **S4:** `charged()` cuenta también una venta `REFUNDED` (`PaymentStore.lastMembershipSale`, sin filtro de estado): inalcanzable en la práctica; una nota de Javadoc bastaría.
- [ ] **S5:** la guarda de `closeNow` no mira el origen del pago, así que también se aplica a filas `PAGOPLUX` por `abandonPending`; seguro hoy porque `MemberSubscriptionService.activatePrepaid` inserta el pago y activa la fila en la misma transacción: decirlo en el Javadoc de `closeNow` o limitarla a `PAYPAL`.

**Menores abiertos: tarea 3 (la página de retorno)**
- [ ] **U1:** el estado `failed` de `/unirse/retorno` se deriva solo de que la fila no esté `ACTIVE`/`PAST_DUE`/`PENDING`: una membresía legítima que terminó y se reabre con un enlace antiguo `?sub=` también diría «no se completó… se reembolsará» (ya era impreciso antes); arreglarlo exige que `/return` diga si la fila llegó a tener periodo. Anotado como límite en el ADR 0135.
- [ ] **U2:** las expresiones de «sin plazo» de `return-view.test.tsx` no cubren «pronto», «enseguida», «al instante», «soon», «shortly», «right away» ni «week».
- [ ] **U3:** la prueba nueva de PayPal de `return-view.test.tsx` se solapa con `a cancelled subscription invites to try again`.

**Revisión final de la rama (revisor más capaz: 0 críticos, 1 importante, 5 menores; tanda única de arreglos, 2026-11-20)**
- [x] (hecho el 2026-11-20) **I1:** una `PENDING` con una venta acreditada que PayPal da por `CANCELLED`/`EXPIRED` (`remoteEnded`, y por ahí `cancelForSuspendedTenant`) se cerraba sin ninguna señal; ahora `remoteEnded` deja un `warn` con solo ids antes de cerrar (sin cambiar el cierre ni reembolsar) y `docs/deploy.md` §56 manda repetir la consulta de detección cada semana durante el primer mes y tras cualquier incidente de PayPal o caída del webhook; el ADR 0135 (límites 5 y 7) lo recoge.
- [x] (hecho el 2026-11-20) **V1:** el remedio de §56 hace **obligatorio** cancelar la suscripción de PayPal de cada huérfano acreditado antes de reembolsar (antes del despliegue la imagen vieja volvería a acreditar el ciclo siguiente; después, el código nuevo lo reembolsaría pero el pagador pagaría de más y la plataforma absorbería otra tarifa).
- [x] (hecho el 2026-11-20) **W1:** §56 (vuelta atrás) decía que «la imagen anterior no sabe leer una fila `PAGOPLUX`», falso para `v2.15.0` (`SubscriptionSource` y `MemberSource` ya incluyen `PAGOPLUX` desde `v2.13.0`; `v2.12.1` es la última etiqueta sin ellos): ahora cita solo la condición de §54.7 y que `rollback.sh` no la comprueba; el ADR y el CHANGELOG ya decían solo eso.
- [ ] **X1:** la recuperación de ventas perdidas `sales.recover` (ADR-0121) solo recorre filas abiertas no `PENDING` (`sweepStep`, ≈ 1078 de `MemberSubscriptionService`): si todos los reintentos del webhook `PAYMENT.SALE.COMPLETED` de un huérfano fallan, el pagador queda cobrado sin reembolso mientras la página de retorno promete uno automático. Mitigación barata: llamar a `sales.recover` desde `retireStranded` (junto a Q7).
- [ ] **X2:** las viñetas de §54.7 (≈ 3830 y 3836 de `docs/deploy.md`) dicen que `rollback.sh` solo se admite sin filas `PAGOPLUX`, y su única razón escrita (≈ 3828: los enums `SubscriptionSource` y `MemberSource`) vale para retroceder a `v2.12.1`, no a `v2.14.0` ni a `v2.15.0`: restablecer la razón real (p. ej. los avisos registrados de la ola 3, V63) o relajar la condición. Texto de olas anteriores: no se tocó en esta rama.
- [ ] **X3:** verificar en el sandbox de PayPal todo el flujo (el cobro tras aprobar tarde, la cancelación de una suscripción ya cancelada, la forma de `PAYMENT.SALE.REFUNDED`): hoy solo se probó con `FakePayPal`.
- [ ] **W3:** §56 (≈ 4127) dice «sale con `v2.16.0` de la ola 3 o después de ella» y el resto del texto es categórico (título, retrocesos a `v2.15.0` y a `v2.15.1`): si sale sola o con otra etiqueta, revisar las versiones.
- [ ] **W4:** §56 solo nombra el Worker `aulasvirtuales-frontend` al retroceder, y §54.7 (V63, c) exige devolver también `aulasvirtuales-admin`: unificar las dos.
- [ ] **V2:** `docs/deploy.md` §56, paso 3 del remedio: `paypal_event.resource_id` guarda `resource.id` (para `PAYMENT.SALE.REFUNDED` es el id del reembolso; el id de la venta va en `resource.sale_id`); buscar por `event_type = 'PAYMENT.SALE.REFUNDED' ORDER BY received_at DESC` o por el id del reembolso del panel de PayPal.
- [ ] **V3:** la consulta de detección de §56 no saca la tarifa (`p.fee_cents`, `p.fee_estimated`, `p.commission_cents`): el dueño no puede dimensionar el `ADJUSTMENT` del paso 4, que además no dice signo ni importe (`LedgerService.recordReversal` no devuelve el `PROCESSOR_FEE`). Si se toca el SQL, volver a probarlo con el DDL real.
- [ ] **V4:** §56 «Sin filas: no hay nada que hacer» cubre solo `MEMBERSHIP`; decir que los hermanos `PLATFORM_PLAN` y los pedidos de paquetes quedan fuera (seguimientos de este grupo).
- [ ] **V5:** versiones fijadas a la publicación conjunta en §56 (título `v2.16.0`, retrocesos a `v2.15.0` y `v2.15.1`, «o después de ella»): si sale con otra etiqueta, la versión anterior y el tipo de salto cambian.
- [ ] **V6:** §56, bloques 1 y 2 del SQL: falta decir dónde ejecutarlos (CT 103, `psql`, rol dueño `aulas`, como §54.7) y «backend antes que Workers» para el texto nuevo de la página de retorno.
- [ ] **V7:** el ADR 0135 cita `SubscriptionService.abandonPending, R22` (servicio de planes) para «PayPal solo admite cancelar ACTIVE/SUSPENDED»: el de membresías es `MemberSubscriptionService.abandonPending` (Javadoc R12).
- [ ] **V8:** la regla P2 del ADR 0135 (modelos) no lleva «Coste si estamos equivocados» (es de proceso).
- [ ] **Y1:** §56, paso 1 del remedio (cancelar la suscripción de PayPal es obligatorio): añadir «si ya figura `CANCELLED` o `EXPIRED`, no hay nada que cancelar»; las filas halladas por la vía de `remoteEnded` siempre tienen la suscripción ya terminada.
- [ ] **Y2:** la cadencia semanal de la consulta de detección acaba tras el primer mes salvo incidentes o retrocesos, y la vía de `remoteEnded` (la señal es solo un `WARN`, sin alerta) persiste: valorar una alerta o una tarea periódica (junto a «Operación: métricas y alertas»).
