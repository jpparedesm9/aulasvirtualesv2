# Almacenamiento independiente del proveedor: diseño

Fecha: 2026-12-07. Estado: pendiente de aprobación.

## 1. Intención

La plataforma guarda sus archivos en Cloudflare R2. Se proyecta mucho volumen y OVHcloud Object Storage cuesta cerca de la mitad por GB (el servicio de vídeo ya guarda allí). Hoy no hay clientes y se puede perder lo almacenado, así que es el momento de dejar una estrategia de almacenamiento que no dependa de un proveedor y que esté probada.

Resultado buscado: **un solo almacén activo a la vez, cualquiera compatible con S3; cambiar de proveedor es un cambio de configuración, no de código**, y existe una batería de pruebas que dice si un proveedor nuevo sirve antes de usarlo.

## 2. Objetivos, no objetivos y anti-objetivos

**Objetivos**

1. Ninguna pieza usa funciones exclusivas de R2. Todo acceso al almacén es por API S3.
2. Cambiar de proveedor = portal (conexión) + un secreto por Worker. Sin tocar código.
3. Pruebas de contrato que se ejecutan contra MinIO en la CI y, a demanda, contra un bucket real (OVH, R2 u otro).
4. El portal comprueba las capacidades del almacén antes de guardarlo.
5. Dejar OVH (región BHS) como almacén activo al terminar.

**No objetivos**

- Varios almacenes a la vez (bucket por institución, clases frías). Se descartó en la conversación.
- Almacenes que no hablen S3 (Azure Blob, GCS nativo, disco local).
- Garantizar la migración de los datos actuales de R2: son prescindibles. Aun así, en el corte se ejecuta `rclone sync` de R2 a OVH como **ensayo** del runbook con datos (§5.8, decisión mía): las claves son idénticas, así que las filas de la base siguen apuntando a objetos que existen. Si el ensayo falla no bloquea el corte, pero se anota.
- Mover el bucket de respaldos de base (`aulasvirtuales-backups`): es otro bucket, pesa MB y se queda en R2.
- Tocar el servicio de vídeo: ya guarda en OVH por su cuenta.
- Subida multiparte desde el navegador.
- Retirar RealtimeKit: se hará cuando Nexora grabe. Aquí solo se le quita la dependencia de R2 (§5.5).
- Anotar en cada archivo en qué almacén vive. Se propuso en la conversación y **se retira** (decisión mía, §7): con un solo almacén activo las claves son idénticas entre proveedores, así que un cambio futuro con datos es `rclone sync` al bucket nuevo y vacío + cambio de configuración + `rclone copy` de lo escrito entre medias (nunca un segundo `sync`, que borraría lo ya escrito en el almacén nuevo). La columna solo sirve para convivencia, que es no objetivo; añadirla después es una migración aditiva.

**Anti-objetivos** (sería un fracaso aunque funcione)

- Que el backend transporte bytes de entrega (hoy solo firma).
- Que un objeto privado (`prv/`, SCORM, respaldos) se pueda leer sin firma con algún proveedor.
- Ramas del tipo «si es R2, entonces…» en el código de aplicación.
- Que cambiar de proveedor exija cambiar código o hacer una versión del backend.

## 3. Estado actual (verificado en el código el 2026-12-07)

**Ya es neutral**

- Backend: puerto `ObjectStorage` con una implementación, `S3ObjectStorage` (AWS SDK v2). Endpoint, región, bucket, claves y URL pública se guardan en el portal (`platform_setting`, claves `storage.r2.*`) y se recargan en caliente (`StorageConfigProvider`, `S3Clients`). `S3_PATH_STYLE` y `S3_CONDITIONAL_PUT` solo existen como variables de entorno.
- La base guarda la clave del objeto (`asset.storage_key`, `t/<tenant>/<pub|prv>/<año>/<id>`), nunca el bucket ni el endpoint.
- Subida: PUT prefirmado directo del navegador al almacén; descarga privada: GET prefirmado.
- El vídeo de curso va por defecto al servicio de vídeo (`VIDEO_SERVICE`), que guarda en OVH.

**Atado a R2**

| Pieza | Dónde | Cómo depende de R2 |
|---|---|---|
| Worker de vídeo MP4 | `media-worker/src/index.ts` (`r2Bucket`), `media-worker/wrangler.jsonc` (`r2_buckets`) | Lee el bucket por binding |
| Worker de SCORM | `scorm-worker/src/index.ts` (`r2Bucket`), `scorm-worker/wrangler.jsonc` | Igual |
| Archivos públicos | Dominio propio del bucket `s3.aulasvirtuales.cloud` + regla WAF que bloquea `/prv/` | Función de R2; el dominio es todo o nada |
| Bandeja de grabaciones de RealtimeKit | `RealtimeKitClient.createMeeting` (host `*.r2.cloudflarestorage.com` fijo); `S3ObjectStorage.openSource` reutiliza el endpoint del almacén principal | Bucket R2 aparte en la misma cuenta |
| CSP | `STORAGE_ORIGINS` en `frontend/wrangler.jsonc` y `frontend/wrangler.admin.jsonc` | Lista el endpoint de R2 |

**Huecos de prueba**

- `S3ObjectStorageTest` usa mocks; el resto de pruebas usa `InMemoryObjectStorage`. Ninguna prueba habla con un S3 real.
- `media-worker` no tiene trabajo en la CI (`scorm-worker` sí).
- «Probar conexión» del portal solo hace PUT/GET/DELETE.

**OVH (documentación leída el 2026-12-07, sin probar)**

- Soportado: presign GET/PUT, multiparte, `DeleteObjects`, `ListObjectsV2`, `CopyObject`, `PutBucketCors`, versionado, Object Lock, ciclo de vida.
- No soportado en regiones normales: `GetBucketPolicy`/`PutBucketPolicy`. El bucket es privado; lo público es por ACL de objeto o URL firmada.
- No documentado: escritura condicional (`If-None-Match: *`), copia entre buckets, `Range`.
- Límites: PUT único 5 GiB; 300 PUT/s y 900 GET/s por bucket.
- Endpoint `https://s3.<región>.io.cloud.ovh.net`; el servicio de vídeo ya recibe subidas del navegador en `https://s3.bhs.io.cloud.ovh.net` (estilo de ruta).

## 4. Enfoques

**A. Los Workers leen por API S3 con su propia clave de solo lectura (elegido por el usuario).** Un adaptador por Worker sustituye el binding; el manejador no cambia. Los archivos públicos salen por el mismo Worker. Contra: la conexión vive en el portal y en los secretos de los Workers.

**B. Los Workers piden al backend una URL firmada por archivo.** Una sola fuente de configuración y lista para varios almacenes. Descartado: mete al backend en cada fallo de caché, y SCORM son cientos de archivos pequeños por paquete.

**C. Sin Workers, URL firmadas directas al navegador.** Descartado: SCORM necesita rutas relativas en un dominio propio.

Se eligió A porque cambiar de proveedor es raro y un paso documentado más cuesta poco, y el backend sigue fuera del camino de los bytes.

## 5. Diseño

### 5.1 Los Workers leen por API S3

- Se elimina `r2_buckets` de los dos `wrangler.jsonc` y la función `r2Bucket` de los dos `index.ts`.
- Cada Worker recibe **un secreto `STORAGE_S3`** con un JSON:
  `{"endpoint":"https://s3.bhs.io.cloud.ovh.net","region":"bhs","bucket":"…","accessKeyId":"…","secretAccessKey":"…","pathStyle":true}`.
  Un solo secreto hace el cambio atómico: no hay instante con endpoint nuevo y clave vieja. La clave es de **solo lectura** y distinta de la del backend.
- Sin el secreto, o con un JSON inválido, el Worker responde `503` con `cache-control: no-store` (igual que hoy sin la clave de firma).
- Adaptador nuevo `s3Bucket(config)` en cada Worker que implementa el `BucketLike` que ya existe (`types.ts` de cada uno, sin cambios de interfaz):
  - `head`: `HEAD` del objeto. `200` → tamaño, ETag y tipo; `404` → `null`; cualquier otro estado → excepción (el manejador ya la convierte en `502`). Un `403` **no** es «no existe»: debe verse como fallo.
  - Lectura por tramo: `GET` con `Range: bytes=a-b`. Se exige `206` y que la longitud devuelta sea la pedida; si el almacén ignora `Range` y devuelve el objeto entero, es un error, no datos válidos.
  - Lectura entera (SCORM): `GET` en streaming; el tamaño total sale de `Content-Length` (o de `Content-Range` cuando hay tramo).
  - Firma SigV4 en cabeceras. Las claves de SCORM llevan espacios, `+`, paréntesis y Unicode: la ruta se codifica segmento a segmento y hay pruebas con esos casos.
- El manejador, los tokens, la caché por trozos y las cabeceras no cambian. El backend no cambia: sigue firmando las mismas URL.
- Con R2 como almacén esto también funciona (R2 habla S3); se pierde la lectura por binding a propósito, para tener **un solo camino de código** probado con todos los proveedores.

### 5.2 Archivos públicos por el borde

- `media-worker` gana una segunda ruta de dominio: `s3.aulasvirtuales.cloud` (antes hay que quitar ese dominio del bucket R2).
- En ese host: `GET|HEAD /<clave>` sin token, **solo** si la clave empieza por `t/<uuid>/pub/` y usa el juego de caracteres de las claves de assets. Todo lo demás, `404`. Así `prv/`, SCORM y respaldos no se pueden pedir por ese host con ningún proveedor.
- En el host `media.` nada cambia (`/v/<clave>` con token).
- Respuesta: tipo guardado en el objeto, `x-content-type-options: nosniff`, `access-control-allow-origin: *`, objeto entero cacheado en la Cache API bajo una clave propia (`/_p/<clave>`).
- La forma de la URL pública no cambia (`<public_base_url>/<clave>`): el backend no se toca y las URL ya guardadas en portada, tema y certificados siguen sirviendo.
- La regla WAF «Bloquear objetos privados de R2» deja de hacer falta y se elimina en el corte.
- `BucketInitializer` sigue intentando la política de lectura pública (la usan MinIO y AWS, y el desarrollo local sin Worker). Cambia una cosa: **cualquier** rechazo del proveedor a leer o escribir la política (no solo `501`) se registra una vez y deja de reintentarse; en producción lo público sale por el borde.

### 5.3 Portal: conexión y sondeo de capacidades

- Las claves de ajuste **conservan su nombre** `storage.r2.*`: son identificadores internos, y `SettingsCipher` cifra cada secreto atado al nombre de su clave, así que renombrarlas dejaría ilegibles la clave de acceso y la secreta (el backend caería en silencio a las del entorno). Solo cambian los textos de la pantalla: «Almacenamiento S3», sin nombrar a R2. No hay migración de base.
- Dos ajustes nuevos en el portal, que hoy solo son variables de entorno: **estilo de ruta** (`storage.r2.path_style`) y **escritura condicional** (`storage.r2.conditional_put`). Las variables siguen valiendo como respaldo cuando el portal no tiene valor, igual que el resto.
- «Probar conexión» pasa a ser un **sondeo de capacidades** contra la configuración escrita en el formulario (sin guardarla), con objetos bajo `_platform_healthcheck/<uuid>/` que se borran al terminar:

| Paso | Tipo | Qué comprueba |
|---|---|---|
| Escribir, leer cabecera, leer, borrar | obligatorio | Lo de hoy, más que el tipo y el tamaño vuelven iguales |
| Leer un tramo | obligatorio | `Range` devuelve `206` y los bytes pedidos |
| Listar por prefijo y borrar en lote | obligatorio | `ListObjectsV2`, `DeleteObjects` |
| Subida multiparte | obligatorio | Dos partes (la primera de 5 MiB) |
| PUT y GET prefirmados | obligatorio | El backend los ejecuta por HTTP con las cabeceras firmadas; el GET con `response-content-disposition` |
| Escritura condicional | opcional | Un segundo PUT con `If-None-Match: *` da `412` |
| Copia en el servidor | opcional | `CopyObject` dentro del bucket |
| CORS del bucket | opcional | Solo lectura (`GetBucketCors`): el sondeo nunca reescribe la regla CORS viva; escribirla sigue siendo «Preparar bucket» |

- Resultado: lista por paso con correcto, falla o no soportado, y su tiempo.
- **Guardar** ejecuta el sondeo: si falla un paso obligatorio, no guarda y dice cuál. `conditional_put` se guarda con lo que el sondeo detectó (ya no se decide a mano).
- Sin escritura condicional, una URL de subida podría reutilizarse para sobrescribir el objeto durante sus 10 minutos de vida: el sondeo lo muestra como aviso, no como error.

Boceto de la pantalla tras «Probar»:

```
Almacenamiento S3
  Endpoint        [https://s3.bhs.io.cloud.ovh.net      ]
  Región          [bhs      ]   Bucket [aulasvirtuales  ]
  URL pública     [https://s3.aulasvirtuales.cloud      ]
  Estilo de ruta  [x]
  Clave de acceso [••••AB12]   Clave secreta [••••9F0C]

  [Probar]  [Guardar]  [Preparar bucket]

  ✓ Escribir, leer y borrar        212 ms
  ✓ Leer un tramo                   48 ms
  ✓ Listar y borrar en lote         97 ms
  ✓ Subida multiparte              1,9 s
  ✓ URL prefirmadas                160 ms
  ! Escritura condicional          no soportada (aviso)
  ✓ Copia en el servidor            61 ms
  ✓ CORS del bucket                 83 ms
```

### 5.4 Pruebas de contrato

- **Backend.** Una batería abstracta que ejercita **todos** los métodos de `ObjectStorage` sobre `S3ObjectStorage` real, incluidas las URL prefirmadas por HTTP. Dos ejecuciones:
  - contra MinIO con Testcontainers, dentro de `./mvnw verify` (corre en la CI);
  - contra un bucket real, solo si están las variables `STORAGE_CONTRACT_ENDPOINT`, `_REGION`, `_BUCKET`, `_ACCESS_KEY`, `_SECRET_KEY`, `_PATH_STYLE`; objetivo `make storage-contract`. Trabaja bajo `_contract/<uuid>/` y limpia.
  El sondeo del portal (§5.3) se prueba también contra MinIO: todo en verde.
- **Workers.** Pruebas unitarias del adaptador con un `fetch` falso (estados, cabecera `Range`, codificación de claves) y una prueba de integración contra MinIO. `media-worker` entra en la CI con un trabajo como el de `scorm-worker`; ambos trabajos levantan MinIO. Las mismas variables permiten apuntar a un bucket real.
- **Humo manual** tras cada cambio de proveedor, en el runbook: subir y bajar un documento, ver un logo público, reproducir un paquete SCORM, reproducir un MP4 directo, hacer un respaldo de institución.

### 5.5 RealtimeKit sin bandeja R2

«Sin bandeja» significa **nombre del bucket de la bandeja vacío**. Las dos claves no se pueden vaciar desde el portal (un secreto en blanco significa «sin cambios») y no hace falta: sin nombre de bucket se ignoran.

- `RealtimeKitConfig.isConfigured` deja de exigir la bandeja.
- `RealtimeKitClient.createMeeting` no envía `storage_config` sin bandeja; la grabación se queda en el bucket de RealtimeKit (7 días).
- `RecordingService.uploaded` hoy escribe siempre una clave de bandeja cuando el nombre de archivo es utilizable, y `RecordingImportJob` intenta primero la bandeja y, si falla por algo distinto de «no existe», reintenta sin llegar nunca a la API. Sin bandeja, el importador **ignora** la clave de bandeja de la fila y va directo a la URL de la API autenticada (el camino que ya existe para filas sin clave). La decisión vive en `RecordingImportJob`, no en `RecordingService`: así también cubre las filas creadas antes de vaciar la bandeja.
- «Probar» de `PlatformRealtimeKitController` no comprueba la bandeja cuando no hay.
- Pruebas unitarias de los cuatro puntos. No se verifica contra RealtimeKit real: queda como el resto de RealtimeKit, que nunca se verificó y se va a retirar.
- En el corte a OVH se vacía el nombre del bucket de la bandeja en el portal.

### 5.6 CSP

`STORAGE_ORIGINS` en los dos `wrangler` del frontend añade `https://s3.bhs.io.cloud.ovh.net` y **conserva** el endpoint de R2, para que volver atrás no necesite una versión. `s3.` y `media.` no cambian.

### 5.7 Entrega en dos fases

0. **Requisito previo (lo aporta el usuario):** un bucket de prueba en OVH BHS con sus dos claves, disponible desde el inicio de la fase 1, para ejecutar `make storage-contract` contra OVH mientras se construye. Sin él, todo lo de §6 llega sin probar a la fase 2 y esta debe prever una vuelta de código.
1. **Fase 1, sin cambiar de proveedor.** Todo lo de §5.1 a §5.6 se despliega con R2 como almacén (por su API S3). Demuestra que nada depende ya del binding ni del dominio del bucket.
2. **Fase 2, cambio a OVH solo por configuración.** Sigue el runbook nuevo. Si hiciera falta código, la fase 1 no cumplió su objetivo.

### 5.8 Runbook «Cambiar de proveedor de almacenamiento» (sección nueva de `docs/deploy.md`)

1. Crear bucket y dos claves: lectura y escritura (backend), solo lectura (Workers).
2. `make storage-contract` contra el bucket nuevo.
3. Portal: rellenar, probar, guardar, «Preparar bucket» (CORS).
4. `wrangler secret put STORAGE_S3` en `media-worker` y `scorm-worker`.
5. Humo manual (§5.4).
6. Con datos que conservar: `rclone sync` al bucket vacío antes del paso 3 y `rclone copy` después (nunca un segundo `sync`: borraría lo escrito en el almacén nuevo desde el cambio). En el primer corte se hace como ensayo aunque los datos sean prescindibles.

Pasos únicos del primer corte: quitar el dominio `s3.aulasvirtuales.cloud` del bucket R2 y desplegar `media-worker` con esa ruta (fase 1); borrar la regla WAF; vaciar el nombre del bucket de la bandeja de RealtimeKit (fase 2).

### 5.9 Documentación al terminar

ADR nuevo en `memory/decisions/` (enmienda a 0017, 0065, 0095 y 0117), `memory/context/estado-actual.md`, `memory/knowledge/infra-produccion.md` (R2 → OVH, regla WAF retirada) y los README de los dos Workers.

## 6. Pendiente de verificar contra un bucket OVH real

Lo resuelve `make storage-contract` y el sondeo; ninguno bloquea la fase 1.

1. Escritura condicional (`If-None-Match: *`).
2. `CopyObject` (dentro del bucket; entre buckets ya no se usa sin bandeja).
3. `PutBucketCors` con origen comodín `https://*.dominio` (el código ya cae a `*` si da `400`).
4. Qué estado devuelve OVH a `GetBucketPolicy`/`PutBucketPolicy`.
5. `Range` → `206`, `HEAD` con `Content-Type`, `response-content-disposition` en GET prefirmado.

## 7. Decisiones tomadas por mí (corregibles)

1. Un solo camino de lectura en los Workers (API S3), sin conservar el binding de R2 como alternativa.
2. Un secreto JSON `STORAGE_S3` por Worker, no variables sueltas.
3. Lo público se sirve en `media-worker` por host, sin Worker nuevo.
4. **No** renombrar las claves `storage.r2.*` (el cifrado de los secretos depende del nombre); solo cambian los textos.
5. «Guardar» exige que pasen los pasos obligatorios del sondeo.
6. La bandeja de RealtimeKit pasa a opcional (según el nombre del bucket) en vez de eliminarse, con pruebas unitarias y sin verificación contra RealtimeKit real.
7. Se retira la anotación del almacén por archivo (§2).
8. `STORAGE_ORIGINS` conserva el endpoint de R2.
9. En el corte se sincronizan los datos de R2 a OVH como ensayo del runbook, aunque se puedan perder.

## 8. Lo que queda al constructor

- Biblioteca de firma SigV4 en los Workers (recomendado `aws4fetch`) y si el adaptador se duplica en cada Worker o se comparte.
- Tiempos de caché de lo público (propuesta: 1 día en el borde, 1 hora en el navegador) y tope de tamaño cacheable.
- Forma exacta del resultado del sondeo y de los textos de interfaz (es/en).
- Nombres de clases y archivos.
- Cómo levanta MinIO cada trabajo de la CI.

## 9. Decisión de operación abierta (no cambia el código)

OVH Standard en BHS vive en un solo centro de datos, y hoy los objetos no tienen copia en otro sitio. Antes del primer cliente de pago hay que decidir entre replicar a una segunda región (duplica el coste de almacenamiento), activar solo versionado (protege de borrados, no de perder el centro) o aceptar el riesgo. La aplicación funciona igual con cualquiera de las tres.

## 10. Resultados contra OVH (2026-12-08)

`make storage-contract` contra un bucket de prueba vacío de OVHcloud Object Storage (BHS, `https://s3.bhs.io.cloud.ovh.net`, región `bhs`, estilo de ruta) con la clave de lectura y escritura. Todo en verde: Worker de vídeo 3/3, Worker de SCORM 4/4, backend 19/19 (18 del contrato y el sondeo). El bucket quedó vacío al terminar.

| Punto de la sección 6 | Resultado en OVH |
|---|---|
| 1. Escritura condicional (`If-None-Match: *`) | Soportada: el sondeo da `conditional-put OK` y el segundo PUT prefirmado se rechaza. |
| 2. `CopyObject` dentro del bucket | Soportado (`copy OK`). |
| 3. `PutBucketCors` con origen comodín | El paso `cors` del sondeo pasa en OVH una vez que la política del usuario lo permite (repetido el 2026-12-08 tras corregirla). La primera vez dio `403 AccessDenied`: la política tenía un `Deny` explícito de `s3:PutBucketCORS`. En el corte, «Preparar bucket (CORS)» quedó en `specific`: OVH acepta `https://*.aulasvirtuales.cloud` como origen. |
| 4. `GetBucketPolicy` / `PutBucketPolicy` | Sin verificar: ni el contrato ni el sondeo lo llaman. |
| 5. `Range` → `206`, `HEAD` con `Content-Type`, `response-content-disposition` en GET prefirmado | Los tres correctos, en el backend y en los dos Workers (rango y `HEAD` leídos con `aws4fetch`). |

Otros datos: multiparte de longitud desconocida correcto (2,5 s); claves con espacios, `+` y Unicode correctas; el sondeo completo tardó 7,5 s. `ListBuckets` da `403` con una política limitada a buckets concretos, y no hace falta: la aplicación nunca lista buckets.

Corte hecho el 2026-12-08: 76 objetos (77 MiB) copiados de R2 con `rclone copy`, iguales en tamaño y suma; los dos Workers comprobados leyendo de OVH con una marca subida solo allí.
