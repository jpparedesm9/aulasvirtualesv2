# Workers opcionales: el backend entrega lo público y el SCORM sin Cloudflare

Fecha: 2026-12-08 · Estado: propuesta, pendiente de aprobación · Relacionado: [[0150-almacenamiento-independiente-del-proveedor]], `docs/deploy.md` §59, `docs/superpowers/specs/2026-11-14-frente-e-entrega-3-scorm-diseno.md`

## 1. Intención

Que AulasVirtuales funcione con **un solo dato de almacén** (el bucket S3 del portal) en el portátil de un desarrollador y en una instalación propia, sin desplegar Workers de Cloudflare ni usar `wrangler`. Los Workers siguen en producción como mejora (caché en el borde y cercanía a Ecuador) y se encienden por configuración.

Motivo: tras el cambio a OVH (2026-12-08) el almacén ya es cualquier S3, pero los logos públicos solo se entregan por el Worker de vídeo, y el SCORM fuera del perfil `dev` solo por el Worker de SCORM. Eso obliga a Cloudflare en cualquier despliegue y deja a los desarrolladores sin logos.

## 2. Objetivos, no objetivos y anti-objetivos

**Objetivos**
- Un desarrollador con `make up` y un bucket configurado ve logos, imágenes públicas, SCORM y vídeo propio, sin Workers.
- Una instalación propia (sin Cloudflare) entrega lo público y el SCORM desde el backend, con un segundo nombre de host para el SCORM.
- En producción nada cambia hasta que alguien cambie la configuración: mismas URL, mismos Workers.
- Pasar de backend a Worker o al revés es cambiar un valor, sin migración y sin romper enlaces ya guardados.

**No objetivos**
- Quitar los Workers de producción.
- Cambiar cómo se entregan los privados (URL firmada directa) o el vídeo propio (Worker con token, o URL firmada sin él): ya funcionan sin Worker.
- Un botón «Comprobar entrega» en el portal (queda como trabajo aparte).

**Anti-objetivos**
- Que el SCORM, código de terceros, se ejecute en el mismo origen que la API o que la aplicación: sería un fallo aunque «funcione».
- Que la ruta pública del backend sirva algo que no sea `pub/` (privados, SCORM, salud del almacén).
- Abrir el bucket al público o depender de funciones del proveedor que no todos tienen (buckets públicos, dominios propios del proveedor).

## 3. Estado actual (verificado en el código el 2026-12-08)

| Entrega | Producción | Local (`dev`) |
|---|---|---|
| Público (`t/<tenant>/pub/<año>/<uuid>`) | `media-worker`, host `s3.aulasvirtuales.cloud` (`media-worker/src/public.ts`) | Nada: `S3ObjectStorage.publicUrl` cae a `endpoint/bucket/clave`, que con un bucket privado da `403` |
| SCORM | `scorm-worker`, host `aulas-contenido.kiwikoders.com` | `DevContentController` en `/api/dev/scorm`, solo perfiles `dev` y `test`, con las mismas comprobaciones que el Worker |
| Vídeo propio | `media-worker` con token, si `app.media.edge.base-url` y `signing-key` están puestos | URL firmada directa (ya implementado) |
| Privados | URL firmada directa | Igual |

`publicUrl` arma `publicBaseUrl + "/" + clave`, con `publicBaseUrl` del portal («URL pública»). Lo usan logos de tema, `AssetService`, plantillas de certificado y eventos del calendario.

## 4. Enfoques

1. **El backend imita a los Workers (elegido).** Una ruta pública para `pub/` y el controlador de SCORM activable fuera de `dev`. Reutiliza `ObjectStorage` y el controlador que ya existe; los Workers pasan a ser opcionales por configuración.
2. **Ejecutar los Workers en local con `wrangler dev`.** Fiel a producción, pero añade dos procesos, Node y `wrangler` a cada equipo, y no sirve para una instalación propia sin Cloudflare.
3. **Bucket o carpeta pública para los logos.** Simple, pero no todos los proveedores lo permiten igual, expone la URL del proveedor y cambiar de proveedor rompería los enlaces ya guardados. Descartado.

Otros descartados: logos en la base de datos (binarios en la base, respaldos más pesados) y URL firmadas para logos (caducan, no sirven en correos ni se cachean).

## 5. Diseño

### 5.1 Público por el backend

- Ruta nueva **`GET|HEAD /api/public/files/{clave}`**, sin sesión (`/api/public/**` ya es público en la seguridad), en el módulo `storage`.
- Solo acepta claves con **el mismo patrón que el Worker** (`PUBLIC_KEY_PATTERN` de `media-worker/src/public.ts`): `t/<uuid>/pub/<año 4 dígitos>/<uuid>`. Cualquier otra cosa, `404` sin leer el bucket. Mismo tope de tamaño (32 MiB): mayor, `404`.
- Lee con `ObjectStorage.head` y `read`. Responde como el Worker: `Content-Type` guardado, `Content-Length`, `Cache-Control: public, max-age=3600`, `X-Content-Type-Options: nosniff`, `Access-Control-Allow-Origin: *`, `Content-Security-Policy: default-src 'none'; sandbox`. Fallo del almacén: `502` con `no-store`. Almacén sin configurar: `503` con `no-store`.
- Límite de peticiones por IP en `RateLimitFilter`, como las demás rutas públicas (propuesta: 600 por minuto).
- **Cómo se elige backend o Worker:** por la «URL pública» del portal, como hoy. En local o en una instalación propia se pone `https://api.<dominio>/api/public/files` (o `http://localhost:8080/api/public/files`); en producción sigue `https://s3.aulasvirtuales.cloud`. Lo guardado es la clave, no la URL, así que cambiar el valor no rompe nada.
- **Sin «URL pública» configurada**, `publicUrl` dejará de caer a `endpoint/bucket` y usará la ruta del backend sobre la base pública de la API (la propiedad que ya exista; si no existe, se añade). Desaparece el `403` actual con un bucket privado, y un desarrollador solo configura el bucket.
- **CSP del frontend:** `STORAGE_ORIGINS` debe incluir el origen de la API cuando lo público sale del backend. En `compose.dev.yml` se pone por defecto `http://localhost:8080`.
- **Con Cloudflare delante del backend** (si algún día se usa este modo en producción): las claves no tienen extensión, así que hace falta una regla de caché para `/api/public/files/*`. Se documenta en el runbook; no se activa ahora.

### 5.2 SCORM por el backend fuera de `dev`

- `DevContentController` pasa a activarse por **configuración**, no por perfil: `app.scorm.backend-delivery: true`. En `dev` y `test` sigue activo por defecto. Se renombra para que no diga `Dev`.
- Ruta y comportamiento iguales a hoy (`/p/<token>/<ruta>` y `/player/<token>`, mismas comprobaciones, cabeceras y códigos que el Worker).
- **Aislamiento (obligatorio fuera de `dev`):** el SCORM se entrega desde un **host propio** (por ejemplo `contenido.<dominio>`), distinto del de la API y del de la aplicación. El controlador solo responde si el `Host` de la petición coincide con el host de `app.scorm.content-base-url`; si no, `404`. Así el código del paquete nunca corre en el origen de la API. En `dev` el origen ya es distinto por el puerto y la comprobación no aplica.
- Para una instalación propia: un bloque nuevo en Caddy (`contenido.{$APP_BASE_DOMAIN}`) hacia el backend, documentado en el runbook.
- En producción se mantiene el Worker de SCORM (muchos archivos por paquete, caché de 30 días en el borde).

### 5.3 Lo que no cambia

- Privados y vídeo propio: ya funcionan sin Worker.
- Producción: mismos valores; los Workers siguen leyendo con `STORAGE_S3`.
- Sin migración Flyway.

## 6. Pruebas

- Backend, ruta pública: clave `pub/` válida da `200` con las cabeceras del Worker; `prv/`, `scorm/`, `_platform_healthcheck/`, rutas con `..`, mayúsculas y claves mal formadas dan `404` sin llamar al almacén; `HEAD` sin cuerpo; objeto inexistente `404`; mayor de 32 MiB `404`; almacén caído `502`; sin almacén `503`.
- Las mismas claves de prueba que `media-worker/test/public.test.ts`, para que backend y Worker acepten y rechacen exactamente lo mismo.
- `publicUrl` sin «URL pública» devuelve la ruta del backend.
- SCORM: con `backend-delivery` apagado la ruta no existe; encendido y con `Host` distinto del de contenido, `404`; con el host correcto, igual que hoy.
- e2e local: con `make up` y un bucket, un logo subido se ve en la página.

## 7. Decisiones tomadas por mí (corregibles)

- Nombre de la ruta (`/api/public/files/...`) y de la propiedad (`app.scorm.backend-delivery`).
- Comprobar el `Host` en el SCORM en vez de servirlo en otro puerto o en otro proceso.
- Que `publicUrl` sin «URL pública» use el backend en vez de seguir cayendo al bucket.
- Límite de 600 peticiones por minuto por IP en la ruta pública.

## 8. Lo que queda al constructor

- Nombres de clases y la propiedad de la base pública de la API, si ya existe.
- Si la ruta pública lee entero o por flujo (el tope de 32 MiB permite cualquiera de los dos).
- Textos del runbook y del `README` de desarrollo.
