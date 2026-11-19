---
tipo: conocimiento
estado: propuesta
fecha: 2026-11-16
actualizado: 2026-11-16
tags: [conocimiento, rendimiento, backend, concurrencia, pool, hikari, s3, hilos-virtuales, cache, auditoria]
---

# Rendimiento del backend: auditoría de carga y concurrencia (2026-11-16)

> [!abstract] Resumen
> Auditoría de **solo lectura** sobre `v2.10.0` (nada se cambió ni se midió). El flujo de archivos ya cumple la regla «nada pasa por el backend»: las subidas son PUT prefirmado directo a S3/R2 y las descargas son URL firmada o del borde. Quedan cuatro excepciones menores. El techo real de concurrencia no son los archivos sino **el pool de 8 conexiones por réplica**, que hoy se gasta en trabajo que no es de base de datos: una transacción por petición solo para leer una caché, ~40 consultas en `/api/auth/me`, Argon2 con la conexión tomada y tareas programadas que recorren todas las instituciones. Complementa a [[rendimiento-frontend-diagnostico]].

> [!warning] Sin medidas de producción
> Todo sale de leer el código. Antes de tocar el resto conviene confirmar con `pg_stat_statements`, las métricas de Hikari y una prueba de carga (aula de 200–500 entrando a la vez). Los puntos marcados «inferido» dependen del comportamiento de Spring/Hibernate o del plan de Postgres.

> [!success] Hecho y desplegado el 2026-11-16 (`v2.12.0`): puntos 1, 2 y 3 del camino caliente y el índice del punto 8
> Decisión y números en [[0123-lecturas-con-cache-sin-transaccion-y-argon2-con-tope]]. Las pruebas midieron lo que aquí era inferido: con la caché caliente, resolver el host tomaba una conexión por llamada y `/api/auth/me` ejecutaba 40 sentencias; ahora 0 en ambos.

## 1. Archivos: lo que ya está bien

- Subida: `AssetService.requestUpload` → `presignPut` (tipo y tamaño firmados, escritura condicional); el navegador sube a R2 y `complete` solo hace un `HEAD`.
- Descarga: `presignGet` o URL firmada del borde (`EdgeUrlSigner`); el contenido SCORM lo sirve el Worker.
- Multipart: un solo endpoint (`ImportController`, 10 MiB). Sin `bytea` de archivos salvo `quiz_import.content`.
- Llamadas a S3 fuera de transacción (`NOT_SUPPORTED` + `TransactionTemplate`).

## 2. Archivos: excepciones

| # | Qué | Dónde | Arreglo |
|---|---|---|---|
| A1 | El PDF público del certificado se descarga de S3 a memoria (`readAllBytes`, hasta 5 MB) y se reenvía; la transacción de lectura sigue abierta durante la descarga | `PublicVerificationService.validPdf` / `PublicCertificateController.pdf` | Redirección 302 a un GET prefirmado corto, como ya hace `CertificateReadService` |
| A2 | Importación de preguntas: multipart de 10 MiB al heap, guardado en `quiz_import.content` (`bytea`), releído y reparseado al confirmar; las imágenes se suben a S3 desde la petición | `ImportController`, `ImportStore`, `ImportService.confirm` | Subida prefirmada a un prefijo temporal y parseo desde S3 (o en un Worker); quitar el `bytea` |
| A3 | Respaldo de institución con archivos: baja cada asset a disco local, comprime y sube, dentro de la JVM de `app` | `BackupEngine.dumpFiles`, `BackupService` | Ejecutarlo en `platform-app` o en un proceso aparte |
| A4 | Desempaquetado SCORM: baja el `.zip` y sube cada archivo desde la JVM de `app` (tarea de fondo) | `PackageProcessor` | Aceptable; a futuro, moverlo fuera de las réplicas que atienden peticiones |
| A5 | Material y vídeo: un único PUT de hasta 1 GiB, sin subida multiparte reanudable | `application.yml` `S3_MATERIAL_MAX_UPLOAD_BYTES` | Multiparte prefirmado desde el navegador (fiabilidad, no carga del servidor) |

La duplicación de imágenes de preguntas (`QuestionImages.duplicate`) baja y vuelve a subir bytes cuando bastaría `copyObject`.

## 3. Camino caliente (por impacto)

1. ✅ **Transacción por petición para leer una caché** (medido: una conexión por llamada). `TenantContextFilter` llama a `TenantResolver.resolveHost`, que es `@Transactional(readOnly = true)`: aunque la caché acierte, se toma una conexión y se pagan `set_config` de ida y de vuelta. Arreglo: transacción solo en el cargador.
2. ✅ **`/api/auth/me` ≈ 40 consultas por navegación** (medido: 40 sentencias con la caché caliente). `PermissionService.capabilitiesOf` llama a `has()` por cada capacidad y `systemNodeId()` consulta la base cada vez; con la caché fría son ~160 más. La caché caduca a los 60 s y cualquier cambio de rol hace `invalidateAll()` para todas las instituciones (cada matrícula lo dispara). Arreglo: cachear el nodo de sistema, resolver las capacidades en una consulta, invalidar por institución y persona.
3. ✅ **Argon2 con la conexión tomada y sin tope.** `UserAccountService` es `@Transactional` de clase; `verifyPassword` calcula el hash (16 MiB, t=2) dentro. Ocho ingresos simultáneos por réplica vacían el pool; un aula entera satura la CPU. Arreglo: hash fuera de transacción y un semáforo ≈ núcleos. ✅ **Restos cerrados en [[0124-el-hash-se-prepara-antes-de-abrir-la-transaccion]]** (`v2.12.1`): alta de cuentas, cambio y restablecimiento de contraseña, alta pública y automatrícula con clave preparan el hash antes de abrir su transacción; el tope pasa a ser configurable con techo de 8 (en producción eran 48). Queda dentro de su transacción, a propósito: poner la clave de un método de matrícula, el alta del administrador de una institución nueva y la contraseña de plataforma.
4. **Cargadores con JDBC dentro de `Cache.get` de Caffeine en JDK 21.** `TenantResolver`, `PermissionService`, `EntitlementService`; también `PlatformSettingService.refresh` y `AiCatalog.load` bajo `synchronized`. Fija el hilo portador mientras espera a la base. Arreglo: cargar fuera del `compute`, o JDK 25.
5. **Pool de 8 sin contrapresión.** Sin `connection-timeout` (30 s por defecto) ni tope de concurrencia en la web; Postgres 17 con los valores de fábrica (`shared_buffers` 128 MB) y sin `pg_stat_statements`.
6. **`set_config` al tomar y al soltar cada conexión** (`TenantConnectionProvider`): dos viajes fijos por transacción, multiplicados por los servicios que abren varias transacciones por petición (`QuizAccess.requireAttempter` ≈ 8).
7. **Entrada masiva a una reunión.** `MeetingService.ensureMeeting`: el primero crea la reunión con la conexión tomada durante la llamada a RealtimeKit; los demás consultan la base cada 200 ms hasta 20 s.
8. **Cuestionarios.** ✅ Faltaba un índice `quiz_attempt(item_id, user_id)` (`seenCounts` no puede usar los parciales): V59. Sigue pendiente: un `INSERT` por pregunta al empezar y un `UPDATE` por pregunta al terminar; `FOR KEY SHARE` sobre la misma fila `course_item` en cada autoguardado (medir).
9. **`myCourses`** llama a `isHiddenFor` por curso (carga todas las categorías cada vez); ya existe `hiddenForAmong`.
10. **Sondeos y cachés HTTP.** Contador de avisos cada 60 s por pestaña sin caché; `auth-methods` sin caché en el backend ni en el BFF; árbol del curso recalculado por alumno; reintentos del autoguardado sin aleatoriedad.

## 4. Tareas de fondo e infraestructura

- **Tareas por institución con cadencia corta** (SCORM 5 s, carga de usuarios 10 s, certificados 30 s, varias de 1 min): una transacción o más por institución y pasada, en las dos réplicas, haya o no trabajo. Con muchas instituciones compiten con el tráfico. Arreglo: una consulta global «quién tiene trabajo» y un pool aparte.
- `SessionTryLock` retiene una conexión durante llamadas HTTP (embeddings, PayPal): excepción documentada, pero sale del mismo pool.
- `EnrollmentRepository.findOutOfSync` sin índice útil, cada minuto por institución (inferido el plan).
- **Memoria:** `app` hereda `-XX:MaxRAMPercentage=75` y no hay `mem_limit`; dos réplicas más `platform-app` suman 190 % de la RAM del host como máximo teórico, junto a Postgres.
- **Despliegue:** sin `stop_grace_period`, Docker corta a los 10 s aunque el cierre sea `graceful`.
- Lista de participantes paginada en memoria (`subList`); cola de correo en memoria que descarta al llenarse (ya conocido, ADR-0036).

## 5. Revisado y sin hallazgo

JWT (RSA, clave cargada una vez, sin base por petición); limitador en memoria con tope; todas las cachés Caffeine acotadas; clientes HTTP externos con tiempos de espera; compresión en Caddy; libro de notas, foro y avisos paginados por lotes o keyset; RLS con función `STABLE`; latido de progreso sin contención; sin contadores calientes en la base.

## 6. Orden sugerido

1. Medir: `pg_stat_statements`, métricas de Hikari, prueba de carga de ingreso y cuestionario.
2. ✅ Ganancias baratas del camino caliente: puntos 1, 2, 3 y el índice del punto 8 ([[0123-lecturas-con-cache-sin-transaccion-y-argon2-con-tope]]).
3. Infraestructura: ✅ `mem_limit`, `stop_grace_period` y `connection-timeout` con 503 `SERVICE_BUSY`, y ✅ el punto 9 («Mis cursos»), en [[0129-contrapresion-del-pool-mis-cursos-y-topes-de-memoria]] (2026-11-19, en la rama, sin desplegar). Pendiente: ajuste de Postgres y tamaño del pool según la medida.
4. Tareas de fondo: consulta global de pendientes y pool aparte.
5. Archivos: A1 y A2; después A3.
