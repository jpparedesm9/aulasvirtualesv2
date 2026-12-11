# App móvil (Flutter), etapa 1: conectar institución e ingresar

Fecha: 2026-12-11 · Estado: aprobada por el dueño (2026-12-11) · Relacionado: [[0153-app-movil-flutter-una-app-muchas-instituciones]], [[0014-resolucion-host-dominios]], [[0015-auth-jwt-stateless]], [[0018-frontend-bff-cloudflare]], [[0114-inicio-de-sesion-con-google-y-microsoft-abierto-por-defecto]], [[moodle-profundo-app-movil-arquitectura-login]]

## 1. Intención

Empezar la app móvil de AulasVirtuales con el mismo modelo que la app de Moodle: **una sola app en las tiendas** y cada persona la conecta a su institución. Al conectarla ve el logo y el nombre de su institución en el ingreso, y puede guardar varias instituciones y cambiar entre ellas.

Esta etapa entrega solo eso (conectar, ingresar con contraseña o con Google/Microsoft, lista de instituciones, un inicio mínimo y la configuración de la app) y, sobre todo, **deja fijada la estructura del proyecto** para que las pantallas siguientes (cursos, calendario, avisos…) se añadan sin rehacer nada y la app sea rápida.

Pedido del dueño (2026-12-11): seguir la línea de Moodle, colores neutros para que ningún color institucional choque, incluir OAuth, y por ahora solo las pantallas necesarias.

## 2. Objetivos, no objetivos y anti-objetivos

**Objetivos**
- Conectar una institución escribiendo su dirección o escaneando un QR, y ver su logo y nombre antes de ingresar.
- Ingresar con usuario y contraseña, y con Google o Microsoft cuando la institución los tenga activos.
- Guardar varias instituciones en el teléfono y entrar a cualquiera con un toque; la sesión dura lo que dura el token de refresco (30 días, rotatorio).
- Estructura por funcionalidad en la que añadir una pantalla nueva es añadir una carpeta, sin tocar las demás.
- Primer cuadro sin esperar a la red.
- iOS y Android desde el mismo código.

**No objetivos (esta etapa)**
- Cursos, aula, calendario, avisos, mensajes, notificaciones *push*, modo sin conexión.
- Buscar la institución por nombre (decidido: solo dirección y QR).
- QR que además inicie sesión (el QR lleva solo la dirección).
- Colores de la institución en la interfaz; recuperación de contraseña nativa; biometría; diseño para tableta.
- Publicar en App Store o Google Play (firma, fichas, revisión).

**Anti-objetivos** (serían un fallo aunque «funcione»)
- Guardar tokens fuera del almacén seguro del sistema.
- Hacer el ingreso de Google/Microsoft en un *webview* embebido.
- Una segunda forma de decirle al backend qué institución es (cabecera o parámetro elegido por el cliente).
- Que una funcionalidad importe código de otra.
- Que el arranque espere una respuesta de red para pintar.

## 3. Estado actual (verificado en el código el 2026-12-11)

| Pieza | Hoy |
|---|---|
| Resolución de institución | Por host, en `TenantContextFilter`. El host real solo se acepta de quien presenta `X-Proxy-Token` (`TrustedProxyResolver`); sin él vale el nombre del servidor. Una llamada directa a `api.aulasvirtuales.cloud` da `404 TENANT_NOT_FOUND`. |
| Datos públicos de la institución | `GET /api/public/tenant` (`id`, `slug`, `name`, `status`, `defaultLocale`, `supportedLocales`, `primaryHostname`), `GET /api/public/theme` (`logoUrl`, `faviconUrl`, `tokens`, `version`; ETag y `max-age=60`), `GET /api/public/auth-methods` (`{"methods": [...]}`: el local y, si están activos y configurados, `google` y `microsoft`). |
| Sesión | `POST /api/auth/login {login, password}` → `{accessToken, refreshToken, tokenType, expiresIn}`; acceso 15 min, refresco 30 días con rotación (`application.yml`). `POST /api/auth/refresh {refreshToken}`, `POST /api/auth/logout {refreshToken}`, `GET /api/auth/me` (`id`, `displayName`, `email`, `locale`, `roles`…). Un token de acceso vencido da `401 UNAUTHORIZED`. Presentar un token de refresco ya rotado da siempre `401 TOKEN_INVALID`: dentro de los 30 s de gracia (`refresh-reuse-grace`) no se revoca la familia, pero tampoco se vuelve a entregar el par; fuera de la gracia se revoca la familia entera (`TokenService`). Un token solo vale en el host de su institución (`PrincipalJwtConverter` compara `tid`). |
| Google y Microsoft | `POST /api/auth/sso/start {provider, next}` → `{authorizationUrl, binding}`; el proveedor vuelve al dominio principal (`/sso/callback/{provider}` → `POST /api/public/sso/callback`), que redirige a `ORIGEN/bff/sso/finish?pase=…`; `POST /api/auth/sso/exchange {pase, binding}` → tokens. El pase dura 60 s y solo vale con el vínculo, que la web guarda en la cookie `av_sso`. |
| Web | El navegador nunca llama al backend: usa `/bff/[...path]` (cookies `av_at`/`av_rt`, comprobación de mismo origen, lista de prefijos `public/`, `auth/`, `tenant/`, `platform/`). `proxy.ts` deja pasar `/bff/` sin reescribir. |
| Errores | `application/problem+json` con `code`: `INVALID_CREDENTIALS` 401, `ACCOUNT_LOCKED` 423, `ACCOUNT_SUSPENDED` 403 (cuenta no activa, en el ingreso), `UNAUTHORIZED` 401, `TOKEN_INVALID` 401, `RATE_LIMITED` 429 (con `Retry-After: 60` fijo), `TENANT_NOT_FOUND` 404 (también instituciones suspendidas o pendientes), `VALIDATION` 422 con `errors[0].reason` (inicio de SSO); el BFF añade `UPSTREAM_UNAVAILABLE` 502/503. |
| Mantenimiento | `MaintenanceFilter` deja pasar `/api/public/**` y `/api/auth/**`: ninguna llamada de esta etapa puede responder `MAINTENANCE` (503). Solo lo harán las rutas `tenant/` de etapas futuras. |
| Logo | `logoUrl` es una URL absoluta en el host público del almacén (`S3ObjectStorage.publicUrl`), no en el host de la institución. No hay servicio de redimensionado. |
| App móvil | No existe. No hay carpeta `mobile/`. |

Dos huecos impiden que una app use esto tal cual: no tiene por dónde llegar al backend con el host de la institución, y el regreso de Google/Microsoft termina en una ruta web con cookie.

## 4. Enfoques

### 4.1 Cómo llega la app al backend

| | Enfoque | A favor | En contra |
|---|---|---|---|
| **A1 (elegido)** | Ruta móvil en el host de la institución, en el frontend: gemela de `/bff/[...path]` pero con `Authorization: Bearer` y sin cookies | La resolución por host no cambia; los dominios propios funcionan solos; el backend no se toca | Un salto más (el mismo que ya paga la web) |
| A2 | Cabecera de institución sobre `api.aulasvirtuales.cloud` | Un salto menos | Abre una segunda vía en `TenantContextFilter`, la pieza de aislamiento; duplica límites por IP y reglas de borde |
| A3 | Usar `/bff` con cookies desde la app | Cero cambios de servidor | Choca con la comprobación de origen; tokens fuera del almacén seguro |

### 4.2 Regreso de Google y Microsoft

| | Enfoque | A favor | En contra |
|---|---|---|---|
| **B1 (elegido)** | Hoja del navegador del sistema (`ASWebAuthenticationSession`, Custom Tabs) y regreso por esquema propio `aulasvirtuales://` | Es lo que exigen Google y Microsoft (RFC 8252); la app nunca ve la contraseña; reutiliza la sesión de Google del teléfono; el vínculo protege el pase | Un campo nuevo en el flujo y una rama en el regreso |
| B2 | Enlaces universales (`https://…`) | Nadie más puede reclamarlos | iOS exige declarar los dominios al compilar: los dominios propios quedarían fuera |
| B3 | *Webview* embebido | Simple | Google lo bloquea; la app podría leer la contraseña |

### 4.3 Estructura del proyecto Flutter

| | Enfoque | A favor | En contra |
|---|---|---|---|
| **C1 (elegido)** | Carpetas por funcionalidad + Riverpod + go_router + dio | Poca ceremonia; cada funcionalidad es una carpeta aislada que mañana puede ser un paquete | La regla «no importar otra funcionalidad» hay que vigilarla con una prueba |
| C2 | Bloc + capas estrictas | Igual de escalable | Más archivos por pantalla |
| C3 | Monorepo de paquetes (melos) desde el primer día | Aislamiento forzado por el compilador | Coste de herramientas que hoy no se necesita |

El dueño eligió A1 + B1 + C1 el 2026-12-11.

## 5. Pantallas y flujo

Seis pantallas. La maqueta se mostró y aceptó en la conversación del 2026-12-11 y no está en el repositorio: **el contrato es el texto de este apartado y del 6**; la disposición fina queda a quien lo construya.

1. **Conectar institución** (`/connect`). Marca de AulasVirtuales en gris, campo «Dirección de tu institución», «Continuar», «Escanear código QR», «¿Necesitas ayuda?», acceso a Configuración. Errores en línea bajo el campo.
2. **Ingreso** (`/login`). Logo y nombre de la institución arriba; debajo el host en texto pequeño. Usuario, contraseña, «Ingresar», «¿Olvidaste tu contraseña?», y un botón por cada proveedor que devuelva `auth-methods`. «Cambiar» vuelve a 1 o a 3.
3. **Tus instituciones** (`/institutions`). Una fila por institución guardada: logo, nombre, nombre de la persona o «Sesión vencida» / «Sin sesión». Tocar entra (o lleva a 2 si no hay sesión). «Agregar institución». Quitar una institución desde un menú de la fila, con confirmación.
4. **Google o Microsoft**. Hoja del navegador del sistema; al cerrarse, la app muestra «Ingresando…» mientras canjea.
5. **Inicio** (`/home`). Logo en la barra, saludo con el nombre, un hueco que anuncia lo que vendrá, «Cambiar de institución» y «Cerrar sesión». Es un destino provisional.
6. **Configuración de la app** (`/settings`). Idioma (español, inglés; por defecto el del sistema), apariencia (sistema, claro, oscuro), «Acerca de» (versión, licencias).

**Al abrir la app:** sin instituciones → 1. Una sola con sesión viva → 5. En cualquier otro caso → 3.

**Dirección de la institución.** Se acepta `micolegio`, `micolegio.aulasvirtuales.cloud`, `campus.colegio.edu` y cualquiera de ellas con `https://`, ruta o barra final. Una sola etiqueta sin puntos se completa con el dominio base (`aulasvirtuales.cloud`, configurable al compilar). Siempre `https`. Se valida pidiendo `public/tenant` a ese host; no se siguen redirecciones a otro host.

**QR.** Contiene la dirección de la institución como URL `https://…` normal (cualquier generador sirve; la cámara del teléfono abriría la web, la app la conecta). La cámara se pide solo al tocar el botón.

**«¿Olvidaste tu contraseña?»** abre la página de recuperación de la web de la institución en el navegador del sistema. *(Decisión de diseño: cero pantallas nuevas en esta etapa.)*

**«¿Necesitas ayuda?»** abre una hoja con un texto corto: qué es la dirección de la institución, dónde encontrarla (la que usan en el navegador) y que pueden pedirla a su institución. *(Decisión de diseño.)*

**Cerrar sesión** revoca el token de refresco en el servidor, borra los tokens del teléfono y **conserva** la institución en la lista. «Quitar institución» la borra del teléfono.

**Estados que cada pantalla con red debe tener:** cargando (sin saltos de diseño), sin conexión, institución no encontrada o no disponible (`TENANT_NOT_FOUND`), servicio no disponible (`UPSTREAM_UNAVAILABLE`), demasiados intentos (`RATE_LIMITED`, con la espera de `Retry-After`), credenciales incorrectas, cuenta bloqueada (`ACCOUNT_LOCKED`), cuenta suspendida (`ACCOUNT_SUSPENDED`), proveedor no disponible o ingreso fallido (códigos de SSO, los mismos de `SSO_ERRORS` en la web). Los textos son propios de la app, por `code`; nunca se muestra el `detail` crudo. Un `code` desconocido cae en un aviso genérico.

**Mantenimiento.** En esta etapa una institución en mantenimiento deja ingresar y llegar a Inicio (que no pide datos de la institución). El traductor de errores ya reconoce `MAINTENANCE` y tiene su texto, para las rutas `tenant/` de las etapas siguientes; no se añade una llamada extra para consultarlo. *(Decisión de diseño.)*

## 6. Aspecto

- **Neutro.** Escala de grises, texto casi negro, un solo botón principal por pantalla en casi negro (casi blanco en oscuro). El único color de la pantalla es el logo de la institución. Rojo, ámbar y verde solo para estados.
- **Logo de la institución** siempre sobre una ficha clara con borde, también en modo oscuro (un logo oscuro no se pierde). Sin `logoUrl`: ficha con las iniciales del nombre.
- **Tipografía del sistema** (San Francisco, Roboto). *(Decisión de diseño: no se empaqueta Geist; arranque más ligero y aspecto nativo.)*
- Claro y oscuro. Respeta el tamaño de letra del sistema, objetivos táctiles de 48 dp, etiquetas para lector de pantalla y contraste AA.
- Los colores salen de tokens semánticos (`surface`, `ink`, `border`, `action`, `danger`…) en `core/theme`. Ningún widget usa un color literal.

## 7. Arquitectura de la app

Carpeta `mobile/` en este repositorio.

```
mobile/
  lib/
    main.dart            arranque
    app.dart             MaterialApp.router, tema, idioma
    core/
      config/            dominio base, esquema de regreso, versión
      network/           cliente HTTP por host, interceptor de sesión, lectura de problem+json
      storage/           almacén seguro (tokens) y preferencias (lo no secreto)
      session/           cuentas guardadas, cuenta activa, refresco de token
      theme/             tokens y temas claro/oscuro
      router/            rutas y guardas
      l10n/              textos (ARB: es, en)
      errors/            tipos de fallo y su texto
      widgets/           piezas comunes (botones, campos, logo de institución, estados)
    features/
      institutions/      conectar, QR, lista
      auth/              ingreso con contraseña y con proveedor
      home/              inicio mínimo
      settings/          configuración de la app
  test/
```

Cada funcionalidad tiene `data/` (llamadas y DTO), `domain/` (modelos y reglas, sin Flutter) y `presentation/` (pantallas y sus controladores). Las que no necesiten una capa no la crean.

**Reglas que una prueba vigila**
1. `features/x` no importa nada de `features/y`. Lo compartido vive en `core`.
2. `core` no importa nada de `features`.
3. Solo `core/network` hace peticiones (la API con dio y la descarga de imágenes); solo `core/storage` toca el almacén seguro.

**Cuenta y sesión (`core/session`)**
- *Cuenta guardada*: `id` local, host, `tenantId`, nombre de la institución, `logoUrl`, versión del tema, y, si ingresó, `userId` y nombre de la persona. Se guarda en preferencias (no es secreto). Clave de unicidad: `tenantId` + `userId`; una institución conectada sin ingresar es una cuenta sin `userId`.
- *Tokens*: el de refresco en el almacén seguro (Keychain en iOS, Keystore en Android), bajo el `id` de la cuenta. El de acceso solo en memoria.
- *Cuenta activa*: un proveedor de Riverpod. El cliente HTTP, y todo lo que dependa de él, se deriva de la cuenta activa; cambiar de institución lo invalida y lo recrea. Ninguna funcionalidad recibe un host ni un token a mano.
- *Refresco*: ante un `401 UNAUTHORIZED` o un token de acceso ausente, **un solo refresco a la vez** por cuenta; las demás peticiones esperan su resultado y se repiten una vez con el token nuevo. El par nuevo se guarda antes de usarse (el refresco rota). Si el refresco responde `TOKEN_INVALID`, la cuenta pasa a «Sesión vencida» y se lleva a la persona al ingreso de esa institución, sin borrar la institución. Un fallo de red durante el refresco no cambia el estado de la cuenta: se reintenta en la siguiente petición.
- *Límite conocido (aceptado por el dueño el 2026-12-11):* si el servidor rota el token y la respuesta se pierde (sin cobertura, app cerrada a mitad), el teléfono se queda con un token ya rotado y la persona tiene que volver a ingresar. Esta etapa lo acepta y lo deja en el [[backlog]]; la alternativa (que el backend vuelva a entregar el mismo par dentro de la gracia) cambia las reglas de detección de robo de `TokenService` y merece su propio diseño.

**Rutas.** go_router con una guarda única que decide según el estado de la sesión (apartado 5, «Al abrir la app»). Las pantallas no navegan según tokens.

**Rapidez**
- El arranque lee solo preferencias y pinta. La marca de cada institución (nombre, logo) se muestra de lo guardado y se refresca por detrás con `If-None-Match`.
- Logos en caché de disco, decodificados al tamaño en que se muestran (no hay redimensionado en el servidor).
- Sin fuentes empaquetadas ni animaciones de entrada. Widgets `const` donde se pueda; listas perezosas.
- El escáner de QR se carga al abrirlo, no al arrancar.

**Datos del servidor.** Esta etapa usa nueve llamadas; sus DTO se escriben a mano dentro de `data/`. *(Decisión de diseño, distinta de lo dicho en la conversación: generar los modelos desde el OpenAPI del backend se decide cuando lleguen las funcionalidades con muchos tipos; la capa `data/` ya aísla ese cambio.)*

## 8. Cambios en el servidor

### 8.1 Frontend: ruta móvil `/bff/app/[...path]`

Ruta nueva, en hosts de institución (en un host de plataforma, `404`). Reenvía al backend igual que la genérica (`buildUpstreamRequest`: `X-Forwarded-Host`, `X-Proxy-Token`, IP real) con estas diferencias:
- Copia el `Authorization: Bearer` de la petición. **No lee ni escribe cookies.**
- Sin comprobación de mismo origen: no hay credencial ambiente que un tercero pueda aprovechar.
- Prefijos permitidos: `public/`, `auth/`, `tenant/`. Nunca `platform/`.
- Las respuestas llevan `Cache-Control: no-store` cuando el backend no fija otra cosa.

Vive bajo `/bff/` porque `proxy.ts` ya deja pasar ese prefijo. *(Decisión de diseño; en la conversación se llamó `/m/api`.)*

### 8.2 Backend: regreso a la app

- Migración aditiva `V67`: columna `sso_flow.client` (`web` por defecto, o `app`).
- `POST /api/auth/sso/start` acepta `client` opcional; cualquier valor que no sea `app` es `web`. Con `app`, `next` se ignora.
- `SsoService.callback`: si el flujo es de `app`, devuelve `aulasvirtuales://sso?pase=…` o `aulasvirtuales://sso?error=CÓDIGO` en vez de las direcciones web. El destino sale del flujo guardado, nunca de la petición. El esquema es una propiedad de configuración. La rama de `app` se decide **antes** de calcular `returnOrigin`: un flujo de app no necesita el host de regreso, así que una institución que ya no existe también vuelve a la app con `error=failed`.
- Caso sin salida: con un `state` desconocido o ya usado no se sabe si el flujo era de app, y el regreso acaba en la portada web (`/?sso_error=failed`) dentro de la hoja del navegador. La persona cierra la hoja y la app lo trata como cancelado.
- `exchange` no cambia: la app lo llama por `/bff/app/auth/sso/exchange` en el host de la institución con el pase y el vínculo.
- La ruta web del regreso central (`/sso/callback/[provider]`) hoy redirige a lo que devuelva el backend sin lista de permitidos. Hay que añadirla: una dirección `https` del propio sistema o exactamente el esquema configurado de la app; cualquier otra cosa va a la portada con el aviso genérico.

En las consolas de Google y Microsoft no cambia nada: la dirección de regreso sigue siendo la del dominio principal.

**Por qué es seguro.** En Android otra app podría registrar el mismo esquema y recibir el pase. No le sirve: el canje exige el vínculo, que solo existe en la memoria de la app que inició el flujo, y el pase muere a los 60 s y al primer intento. Es la misma defensa que hoy protege la web. Esa defensa cubre el robo del pase de un flujo ajeno, **no** el caso en que el atacante inicia él el flujo (y por tanto tiene el vínculo), envía a la víctima la dirección del proveedor y además tiene en el teléfono de la víctima una app maliciosa que reclama `aulasvirtuales://`: ver «Riesgos que quedan» en [[0153-app-movil-flutter-una-app-muchas-instituciones]] (`memory/decisions/0153-app-movil-flutter-una-app-muchas-instituciones.md`).

### 8.3 Flujo completo de Google/Microsoft en la app

1. App → `POST https://<host>/bff/app/auth/sso/start {provider, client: "app"}` → `{authorizationUrl, binding}`. El vínculo se queda en memoria.
2. App abre `authorizationUrl` en la hoja del navegador del sistema, esperando el esquema `aulasvirtuales`.
3. Proveedor → dominio principal → backend → redirección a `aulasvirtuales://sso?pase=…`. La hoja se cierra.
4. App → `POST https://<host>/bff/app/auth/sso/exchange {pase, binding}` → tokens. Luego `auth/me`.
5. Con `error`, o si la persona cierra la hoja, vuelve al ingreso con el aviso que corresponda (`cancelled` no es un error: no muestra nada).

## 9. Seguridad

- Solo `https` en compilaciones de publicación. En depuración se permite `http` para hosts locales.
- Las llamadas a la API, y con ellas las credenciales y los tokens, van únicamente al host que la persona conectó; ese host aparece escrito en la pantalla de ingreso.
- La única petición a otro host es la descarga del logo desde la `logoUrl` del tema: solo `https`, sin cabecera `Authorization` ni cookies, sin seguir redirecciones a `http`, con tope de tamaño, y tratada como imagen y nada más. *(Decisión de diseño: no se pasa el logo por `/bff/app`; sería un salto más para un archivo público.)*
- **Riesgo aceptado:** quien convenza a alguien de escribir una dirección falsa puede montar un servidor que imite la API y pedirle su contraseña (igual que en la app de Moodle). No se añade una comprobación central contra la plataforma porque rompería las instalaciones propias. Queda anotado como mejora posible.
- Nada secreto en registros: ni tokens, ni pases, ni vínculos, ni contraseñas.
- Tokens de refresco excluidos de las copias de seguridad del dispositivo.

## 10. Pruebas

- Unitarias: normalización de la dirección, lectura de `problem+json`, refresco único bajo peticiones simultáneas, rotación guardada antes de usarse, guarda de rutas.
- De widgets: cada pantalla con un servidor falso, incluidos sus estados de error.
- De arquitectura: las tres reglas de importación del apartado 7.
- Backend: `start` con `client`, las dos ramas del regreso (también con la institución desaparecida), y que un flujo `web` no pueda acabar en el esquema de la app. Frontend: la ruta móvil (sin cookies, sin `platform/`, `404` en plataforma) y la lista de permitidos del regreso central.
- CI: un trabajo `mobile` en `ci.yml` (análisis y pruebas), filtrado por carpeta como los demás.
- Prueba manual en simulador de iOS y emulador de Android contra la pila local, con una institución que tenga Google activo.

## 11. Lo que queda a quien lo construya

- Versiones exactas de Flutter y de los paquetes (las estables del día del plan), y los paquetes concretos para la hoja de autenticación, el almacén seguro, el escáner de QR y la caché de imágenes.
- Si los modelos usan generación de código (freezed, json_serializable) o se escriben a mano.
- Formatos de logo que hay que admitir (mirar qué acepta la subida de logos del tema).
- La ruta exacta de la página web de recuperación de contraseña.
- Cómo se llega a la pila local desde el simulador y el emulador (hosts de institución en local).
- Identificador de la app: se propone `cloud.aulasvirtuales.app`; se puede cambiar hasta el día en que se publique.

## 12. Fuera de este documento

Al aprobarse: ADR de la app móvil (modelo «una app, muchas instituciones», ruta móvil, regreso por esquema) y actualización de [[estado-actual]].
