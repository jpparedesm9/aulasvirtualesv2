---
tipo: adr
estado: aceptada
fecha: 2026-12-07
tags: [decision, almacenamiento, s3, ovhcloud, r2, workers, media-worker, scorm, sondeo, realtimekit, csp]
---

# ADR-0150: Almacenamiento independiente del proveedor (S3 en cualquier almacén, OVHcloud como destino)

## Contexto
La plataforma guardaba sus archivos en Cloudflare R2 ([[0017-almacenamiento-s3]]). Se proyecta mucho volumen y OVHcloud Object Storage cuesta cerca de la mitad por GB (el servicio de vídeo ya guarda allí). No hay clientes y lo almacenado se puede perder, así que era el momento de dejar una estrategia de almacenamiento que no dependa de un proveedor y que esté probada.

El backend ya era neutral (puerto `ObjectStorage`, `S3ObjectStorage` con el SDK de AWS, URL prefirmadas, la base guarda solo la clave del objeto). Lo que seguía atado a R2:

- Los dos Workers de borde leían el bucket por **binding R2** (`media-worker`, [[0065-video-s3-entrega-por-el-borde]]; `scorm-worker`, [[0117-scorm-contenido-en-dominio-aparte-y-nota-calculada]]).
- Lo público salía por el **dominio propio del bucket** `s3.aulasvirtuales.cloud` más una regla WAF que bloqueaba `/prv/`.
- La bandeja de grabaciones de RealtimeKit era un bucket R2 de la misma cuenta ([[0095-reuniones-realtimekit-grabadas-a-r2]]).
- La CSP (`STORAGE_ORIGINS`) listaba el endpoint de R2.
- Ninguna prueba hablaba con un S3 real, `media-worker` no tenía trabajo en la CI y «Probar conexión» solo hacía PUT/GET/DELETE.

Spec: `docs/superpowers/specs/2026-12-07-almacenamiento-independiente-del-proveedor-diseno.md`. Plan: `docs/superpowers/plans/2026-12-07-almacenamiento-independiente-del-proveedor.md`. Runbook: `docs/deploy.md` §59.

Resultado buscado: **un solo almacén activo a la vez, cualquiera compatible con S3; cambiar de proveedor es un cambio de configuración, no de código**, con una batería de pruebas que dice si un proveedor nuevo sirve antes de usarlo.

## Decisión
Las nueve decisiones de §7 del diseño (todas mías, corregibles):

1. **Un solo camino de lectura en los Workers: la API S3**, sin conservar el binding de R2 como alternativa. Con R2 como almacén también funciona (R2 habla S3); se pierde la lectura por binding a propósito para tener un solo camino probado con todos los proveedores. Un adaptador `s3Bucket` por Worker firma con SigV4 (`aws4fetch` 1.0.20) y cumple el `BucketLike` que ya existía (`HEAD`, `GET` con `Range` exigiendo `206`).
2. **Un secreto JSON `STORAGE_S3` por Worker** (endpoint, región, bucket, clave de acceso, secreta y estilo de ruta), no variables sueltas: el cambio es atómico (no hay un instante con endpoint nuevo y clave vieja) y la clave es de **solo lectura**, distinta de la del backend. Sin el secreto, o con un JSON inválido, el Worker responde `503` con `Cache-Control: no-store`.
3. **Lo público se sirve en `media-worker` por host** (`s3.aulasvirtuales.cloud`, var `PUBLIC_HOST`), sin Worker nuevo: `GET|HEAD /<clave>` sin token, solo claves `t/<uuid>/pub/<año>/<uuid>`; todo lo demás, `404`. Así `prv/`, SCORM y respaldos no se pueden pedir por ese host con ningún proveedor y la regla WAF «Bloquear objetos privados de R2» deja de hacer falta.
4. **No renombrar las claves de ajuste `storage.r2.*`**: `SettingsCipher` cifra cada secreto atado al nombre de su clave, así que renombrarlas dejaría ilegibles la clave de acceso y la secreta (el backend caería en silencio a las del entorno). Solo cambian los textos de la pantalla («Almacenamiento S3»). Sin migración Flyway. Dos ajustes nuevos: `storage.r2.path_style` y `storage.r2.conditional_put`.
5. **«Guardar» exige que pasen los pasos obligatorios del sondeo de capacidades** (`StorageProbe`): `roundtrip`, `range`, `list-delete`, `multipart` y `presigned` son obligatorios; `conditional-put`, `copy` y `cors` son opcionales y solo avisan (el sondeo nunca escribe CORS, política ni ciclo de vida). Un paso obligatorio fallido rechaza el guardado con `422` y la propiedad `step`; guardar con el endpoint en blanco borra la conexión sin sondear. `conditional_put` se guarda con lo que el sondeo detectó.
6. **La bandeja de RealtimeKit pasa a opcional**, según el nombre del bucket (vacío = sin bandeja), en vez de eliminarse: `isConfigured` deja de exigirla, no se envía `storage_config`, `RecordingImportJob` ignora la clave de bandeja de la fila y descarga por la URL de la API, y «Probar» devuelve `inboxOk: null`. Con pruebas unitarias y **sin verificación contra RealtimeKit real** (RealtimeKit nunca se verificó y se va a retirar).
7. **Se retira la anotación del almacén por archivo**: con un solo almacén activo las claves son idénticas entre proveedores, así que un cambio futuro con datos es `rclone sync` al bucket nuevo y vacío + cambio de configuración + `rclone copy` de lo escrito entre medias (nunca un segundo `sync`, que borraría lo ya escrito en el almacén nuevo). Añadir la columna después sería una migración aditiva.
8. **`STORAGE_ORIGINS` conserva el endpoint de R2** y añade `https://s3.bhs.io.cloud.ovh.net`, para que volver atrás no necesite una versión.
9. **En el corte se sincronizan los datos de R2 a OVH con `rclone` como ensayo del runbook** (`sync` al bucket vacío y después `copy`, nunca un segundo `sync`), aunque se puedan perder. Si el ensayo falla no bloquea el corte, pero se anota.

Además, de la implementación: `BucketInitializer` sigue intentando la política de lectura pública (la usan MinIO y AWS), pero cualquier rechazo del proveedor que no sea transitorio (429, 500, 502, 503, 504 se reintentan) termina el paso con una línea INFO en vez de reintentar para siempre. Las pruebas usan **MinIO** (en la CI y con Testcontainers) y, a demanda, `make storage-contract` contra un bucket real.

## Consecuencias
- Cambiar de proveedor = conexión del portal + `wrangler secret put STORAGE_S3` en los dos Workers; **sin versión de backend** (runbook `docs/deploy.md` §59). Hay una ventana entre el portal y el secreto en la que los Workers leen el almacén viejo.
- La conexión vive ahora en dos sitios (portal y secretos de los Workers): un cambio olvidado en uno de ellos se nota como `404`/`502` de vídeo o SCORM, no como un error del portal.
- Los Workers dejan de exigir la misma cuenta de Cloudflare que el bucket.
- Hay que quitar el dominio `s3.aulasvirtuales.cloud` del bucket R2 y su DNS **antes** de desplegar `media-worker`, que lo reclama como dominio del Worker; hasta el despliegue lo público da error.
- **Sin verificar contra OVH:** escritura condicional, `CopyObject`, `PutBucketCors` con comodín, el estado de `Get/PutBucketPolicy` y `Range`/`Content-Type`/`response-content-disposition` solo se resuelven con `make storage-contract` y el sondeo sobre un bucket real (§6 del diseño).
- Abierto, sin cambio de código: OVH Standard en BHS es un solo centro de datos y los objetos no tienen copia en otro sitio (replicar a otra región duplica el coste; versionado protege de borrados pero no de perder el centro).
- Fuera de alcance: varios almacenes a la vez, almacenes que no hablen S3, el bucket de respaldos de la base (se queda en R2), el servicio de vídeo y la subida multiparte desde el navegador.

## Alternativas descartadas
- **B. Los Workers piden al backend una URL firmada por archivo:** una sola fuente de configuración y lista para varios almacenes, pero mete al backend en cada fallo de caché y SCORM son cientos de archivos pequeños por paquete.
- **C. Sin Workers, URL firmadas directas al navegador:** SCORM necesita rutas relativas en un dominio propio.
- **Conservar el binding de R2 junto a la API S3:** dos caminos de lectura, uno sin probar con los demás proveedores.
- **Renombrar `storage.r2.*` a `storage.s3.*`:** rompe el descifrado de los secretos guardados (decisión 4).
- **Anotar en cada archivo en qué almacén vive:** solo sirve para convivencia de almacenes, que es un no objetivo (decisión 7).
- **Variables sueltas en vez de un secreto JSON:** no hay cambio atómico.

## Qué enmienda
- [[0017-almacenamiento-s3]]: el almacén ya no es R2 por defecto sino cualquier S3; el sondeo de capacidades gobierna «Guardar»; dos ajustes nuevos (estilo de ruta y escritura condicional).
- [[0065-video-s3-entrega-por-el-borde]]: `media-worker` lee por API S3 con `STORAGE_S3` (ya no por binding R2) y sirve además lo público en `s3.<dominio>`.
- [[0095-reuniones-realtimekit-grabadas-a-r2]]: la bandeja R2 es opcional; sin ella la grabación se importa por la URL de la API.
- [[0117-scorm-contenido-en-dominio-aparte-y-nota-calculada]]: `scorm-worker` lee los paquetes por API S3 con `STORAGE_S3` (ya no por binding R2).

## Estado de la implementación
**Implementado en `main` el 2026-12-07 y desplegado como `v2.23.0` el 2026-12-08 (fase 1: R2 leído por su API S3); la fase 2 se hizo ese mismo 2026-12-08: producción usa OVHcloud Object Storage (BHS), con el contrato en verde contra un bucket de prueba de OVH, 76 objetos copiados de R2 y los dos Workers comprobados leyendo de OVH** (MinIO solo como doble de pruebas en la CI y en Testcontainers: el almacén real es siempre el servicio S3 de un proveedor). Commits `bd4a757c..9975494e` más el de documentación: Workers por API S3 (`bd4a757c`, `a5d63933`), lo público por el borde (`2663ab09`), CI de los Workers contra MinIO (`b7c0641a`), batería de contrato (`a3f8851b`), sondeo y «Guardar» (`113b0f5d`, `879c8f3a`, `ba537f38`), pantalla (`fda6f38a`), política de bucket (`34400279`, `ae5da561`) y RealtimeKit sin bandeja (`9975494e`). La tarea 11 del plan está hecha entera, incluidos los dos remates (bandeja de RealtimeKit vaciada y regla WAF de `prv/` borrada, 2026-12-08). Resultados del contrato contra OVH en la sección 10 del spec.

Relacionado: [[0017-almacenamiento-s3]] · [[0065-video-s3-entrega-por-el-borde]] · [[0095-reuniones-realtimekit-grabadas-a-r2]] · [[0117-scorm-contenido-en-dominio-aparte-y-nota-calculada]] · [[0149-reuniones-con-nexora-como-segundo-proveedor]] · [[decisions/README|ADR]]
