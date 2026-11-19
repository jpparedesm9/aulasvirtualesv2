---
tipo: adr
estado: aceptada
fecha: 2026-11-19
tags: [decision, rendimiento, backend, pool, hikari, contrapresion, memoria, docker, compose, matricula]
---

# ADR-0129 — Contrapresión del pool (503 a los 10 s), «Mis cursos» sin consultas por curso y topes de memoria en producción

## Contexto

Quedaban tres ganancias baratas de [[rendimiento-backend-auditoria]] (puntos 5 y 9 del camino caliente y el bloque de infraestructura), pedidas por el usuario tras [[0128-mensajes-de-traduccion-por-zona]]:

- **Pool sin contrapresión.** Hikari esperaba 30 s (su valor de fábrica) por una conexión libre. Con el pool de 8 agotado, cada petición se quedaba medio minuto colgada y terminaba en un 500 genérico.
- **«Mis cursos»** (`GET /api/tenant/me/courses`, lo pide el panel y la lista de cursos) llamaba a `isHiddenFor` por curso, que relee todas las categorías cada vez. Medido en la prueba: 5 sentencias con un curso, 9 con cinco.
- **Memoria y apagado.** Ningún contenedor tenía tope: cada JVM calculaba su heap máximo sobre los 24 GB del CT 103 (75 % cada réplica de `app`, 40 % `platform-app`: 190 % en teoría). Y Docker mataba cada proceso a los 10 s de pedirle que parase, aunque Spring cierra de forma ordenada en hasta 30 s.

## Decisión

1. **`spring.datasource.hikari.connection-timeout` = 10 s** (`DB_POOL_CONNECTION_TIMEOUT_MS`, en milisegundos). Diez segundos y no menos: las tareas de fondo y los caminos que toman dos conexiones salen del mismo pool y no deben fallar por una ráfaga corta.
2. **503 `SERVICE_BUSY` con `Retry-After: 2`** cuando la transacción no consigue conexión o la base no responde (`CannotCreateTransactionException`, `CannotGetJdbcConnectionException`, `DataAccessResourceFailureException`), en `ProblemAdvice.handleDatabaseUnavailable`. Una línea `WARN` con la causa raíz y sin traza.
3. **`EnrollmentService.myCourses` usa `Courses.hiddenForAmong`**, que ya existía (lo usa «Mis notas»): cursos y categorías se leen una vez. Mismo resultado.
4. **`mem_limit` en `compose.prod.yml`**, configurable por variable: `app` 6g por réplica (`APP_MEM_LIMIT`; heap máximo 4,5 GB), `platform-app` 4g (`ADMIN_MEM_LIMIT`; 1,6 GB), `postgres` 4g (`POSTGRES_MEM_LIMIT`). Con dos réplicas suman 20 GB de 24. Se usa `mem_limit` y no `deploy.resources`: el compose evita la clave `deploy` porque `deploy.replicas` choca con `--scale`.
5. **`stop_grace_period`**: 45 s en `app` y `platform-app` (30 s del cierre ordenado de Spring, 10 s de la cola de correo y margen) y 60 s en `postgres` (cierra con un checkpoint).

## Alternativas descartadas

- **Tope de espera corto (2–3 s):** falla antes, pero convierte cualquier ráfaga en errores y rompe los caminos que toman dos conexiones.
- **Un semáforo de concurrencia en la capa web:** más preciso que el tope de espera, pero es código nuevo en el camino de todas las peticiones; primero medir.
- **Subir el pool:** sin medidas de Postgres (`pg_stat_statements`, CPU) solo mueve el cuello de botella.

## Consecuencias

- Bajo saturación el cliente recibe un 503 que puede reintentar en vez de un 500 tras 30 s. El frontend ya reintenta una vez las lecturas.
- **Tres pantallas del frontend trataban cualquier 503 como otra cosa** («los cobros no están configurados» en el pago del plan, «no disponible todavía» en la búsqueda en vídeos, «no se pudo cancelar en PayPal» al conceder un plan desde la consola). Ahora excluyen `SERVICE_BUSY` y muestran el error genérico o el texto del servidor. Al añadir un 503 nuevo en el backend, buscar `status === 503` en el frontend.
- Los fallos que ocurren en filtros, antes de llegar a Spring MVC, no pasan por `ProblemAdvice` y siguen saliendo como 500.
- **Los topes son un techo frente al «sin límite», no un presupuesto.** Medido en el CT 103 el 2026-11-19 con `v2.12.1` y poco tráfico (`docker stats --no-stream`): cada `app` 1,1–1,2 GiB, `platform-app` 1,0 GiB, `postgres` 127 MiB. El CT sí delega el controlador de memoria a Docker (los contenedores de otro proyecto que comparte el CT, `tiendita-*`, ya llevan 1 GiB de tope cada uno). Volver a medir bajo carga real; si una `app` se acerca a 4 GB, subir `APP_MEM_LIMIT`.
- Un despliegue puede tardar hasta 45 s más por contenedor si hay peticiones largas en curso.
- Pruebas: `GradebookQueryCountTest.myCoursesUsesAFixedNumberOfStatementsWhateverTheCourses` y `ProblemAdviceServiceBusyTest`.
- Despliegue: `docs/deploy.md` §55. Solo backend e infraestructura; sin migración.
- Siguen pendientes de la auditoría: medir (`pg_stat_statements`, Hikari, prueba de carga), ajuste de Postgres, tareas de fondo por institución y archivos A1–A3.

Relacionado: [[0123-lecturas-con-cache-sin-transaccion-y-argon2-con-tope]] · [[0124-el-hash-se-prepara-antes-de-abrir-la-transaccion]] · [[infra-produccion]]
