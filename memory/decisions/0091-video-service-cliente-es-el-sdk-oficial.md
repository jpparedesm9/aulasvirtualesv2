---
tipo: adr
estado: aceptada
fecha: 2026-10-27
tags: [decision, video, media, video-service, sdk, errores, build]
---

# ADR-0091: El cliente del servicio de vídeo es el SDK oficial

## Contexto
[[0084-proveedor-de-video-propio-video-service]] se implementó con un cliente HTTP propio (`VideoServiceHttpClient`) y copias de las firmas del contrato. El servicio publica un SDK Java, `com.kiwikoders.video:video-sdk:0.1.1` (repositorio `VideoProcessor`, etiqueta `sdk-java-0.1.1`, commit `14bb808`). Se migra el backend a él en la rama `feat/video-service-sdk` (commits `12d79679` a `6ebb13c0`). El contrato HTTP no cambia.

## Decisión
1. **Sin reintentos en el SDK** (`maxRetries(0)`): AV ya reintenta en sus colas y sondeos, y los hilos de petición tienen presupuesto `requestTimeout` (10 s).
2. **`VideoServiceClients`** (`@Component`): un solo `HttpClient` compartido (`followRedirects(NEVER)`, `connectTimeout`, cerrado en `@PreDestroy`) y un cliente fino del SDK por llamada, porque la configuración cambia en caliente desde la consola. Todas las llamadas pasan por `VideoServiceClients.call(config, op)`.
3. **Las descargas de artefactos no usan el SDK.** `VideoServiceTransport` conserva `headStatus` (HEAD de entrega) y `downloadArtifact` con la política anti-SSRF R15 ([[0084-proveedor-de-video-propio-video-service]]), el tope de bytes y el plazo total. Del SDK solo se usa `getAnalysis`, que trae las URLs.
   > [!note] Superado por [[0094-video-sdk-0-3-limites-ayudas-y-descargas-en-el-sdk]]
   > Desde el SDK 0.3.1 las descargas de artefactos sí usan el SDK (`downloadArtifact`, con su `ArtifactPolicy`); el texto de arriba es el original.
4. **Una sola excepción**, `com.kiwikoders.video.VideoServiceException`: `status()` (0 si no hubo respuesta) y `code()` normalizado por `VideoServiceClients.call` (el SDK acepta cualquier cadena del cuerpo): solo pasa si encaja en `^[A-Za-z0-9_.-]{1,64}$`; si no, o si viene vacío, se relanza `HTTP_<status>` con mensaje fijo, sin causa ni detalles (con status 0, `INVALID_RESPONSE`); los códigos propios del SDK son `NETWORK_ERROR`, `TIMEOUT` o `INTERRUPTED` con status 0. Pasajero = `status 0` con uno de esos tres códigos, o `>= 500`, o `429`.
5. **El 404 es excepción en el SDK.** `MediaService.readServiceVideo` lo vuelve `Optional.empty()`; `MediaJobs.deleteRemote` lo vuelve `false`; `VideoKnowledgeIngest.fetch` devuelve vacío con 404 o `409 ANALYSIS_NOT_READY`.
6. **Jackson:** AV usa Jackson 3 (`tools.jackson`, Spring Boot 4) y el SDK Jackson 2 con su propio mapper; conviven y no se le pasa el `ObjectMapper` de Spring.
7. **Reproducción y webhook** firman con `PlaybackSigner` y `Webhooks.verify` del SDK, con los mismos bytes que antes ([[0085-video-service-webhook-como-disparador-y-sondeo-como-verdad]]). `VideoServiceSignatures` se borró.

Se borraron `VideoServiceHttpClient` (+ test), la excepción propia, `VideoServiceVideoView`, `UploadGrantView`, `AnalysisView` y `CreateUploadRequest`. `AllowedOrigins` de AV se queda como record con `of(sdk)`: su `DEFAULT_MAX` y el respaldo «max ausente o <= 0 es 50» tienen 4 usos.

## Códigos propios
- `CONFIG_INVALID` (status 0): URL base o clave que el JDK rechazaría. Se comprueba antes de construir el cliente para no devolver un 500; es definitivo (no se reintenta). Los validadores de ajustes ya lo impiden, así que solo sale de filas editadas a mano.
- `INVALID_RESPONSE` (status 0): un 2xx mal formado hace que el SDK lance `IllegalArgumentException`; `call()` lo convierte, junto con un resultado nulo, en esta excepción con mensaje fijo. También un `DELETE` 204 sin cuerpo (diferido, ver abajo). Es definitivo.

## Higiene de errores
- **Nunca registrar ni persistir `getMessage()` ni `toString()` de una excepción del SDK**: con `NETWORK_ERROR` el mensaje incluye el de la `IOException`, que puede llevar el host.
- `VideoServiceClients.safeDescription(Throwable)` da `VideoServiceException <status> <code>` para el SDK y solo el nombre de clase para el resto. Lo usan `MediaScheduler` (5 manejadores) y `PlatformVideoServiceController`; `ProblemAdvice` no lo usa: compone estado y código por su cuenta (sin traza para el SDK).
- `MediaJobs` persiste `status + " " + code`; `VideoServiceConnectionTester.describe` usa textos fijos por código.
- `Analysis`, `Artifacts` y `UploadTarget` ya ocultan las URLs en `toString()`: aun así no se registran.

## Pérdidas aceptadas
- **Tope de 256 KB** sobre respuestas JSON y **plazo total** (cabecera + cuerpo) en las llamadas a la API: el SDK solo acota con `HttpRequest.timeout`. No se parchea.
- **Validación local del `vid_…`** en `complete`, `renew` y `delete`: el SDK codifica el id en la URL; `getVideo` sigue guardado por `serviceId`.
- **Nombre de archivo de 255 caracteres UTF-16**: el SDK cuenta unidades UTF-16 y `safeFilename` trunca a 255 puntos de código; un nombre con caracteres astrales puede dar error de proveedor (`VALIDATION_ERROR`) antes de enviar, donde antes lo rechazaba el servicio con 400.

## El jar viaja en el repositorio
> [!note] Superado por [[0147-video-sdk-desde-maven-central]]
> Desde el 2026-12-02 el SDK (0.6.0) se descarga de Maven Central y `backend/libs-repo` ya no existe; el texto de abajo es el original.

El SDK aún no está en un registro público. Se vendoriza en `backend/libs-repo` (repositorio Maven de archivo, `file://${project.basedir}/libs-repo` en el `pom.xml`) y **se versiona**: el `Dockerfile` hace `COPY libs-repo libs-repo` porque el build de Docker no tiene credenciales de ningún registro. Fuente: `VideoProcessor`, etiqueta `sdk-java-0.1.1`, commit `14bb808`.

## Consecuencias
- Un solo contrato de errores y menos código propio (41 archivos, +1377 −1104).
- Pendiente: publicar el SDK en GitHub Packages o Maven Central y quitar `backend/libs-repo` (ver [[backlog]]).
- Menores diferidos: `fetch` con `arev` ausente cuenta como «otro arev»; `DELETE` 204 sin cuerpo da `INVALID_RESPONSE`; `ProblemAdvice` importa el SDK desde `shared`.
