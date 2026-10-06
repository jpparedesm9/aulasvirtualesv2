---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, cron, colas, tareas, verificacion]
---

# Cron y colas de tareas: lo observado ejecutándolo

> [!info] Origen
> Ejecución real de `php admin/cli/cron.php` en la instalación de [[moodle-laboratorio-ejecucion-real]] con la cola pendiente tras la instalación y el uso de pruebas (log recortado en `memory/attachments/moodle-lab/carga/cron1.log`). Teoría de la Task API en [[moodle-eventos-hooks-tareas-cache]]; operación en [[moodle-operacion-despliegue]]; interacción con la carga en [[moodle-prueba-carga-capacidad]].

## Resultado de la ejecución
| Métrica | Valor |
|---|---|
| Tareas programadas **habilitadas** | 107 (116 definidas) |
| Tareas programadas vencidas al inicio | 47 |
| Tareas ejecutadas en el ciclo | 101 programadas + 6 ad hoc |
| Tiempo **de reloj** del proceso | **3 min 0 s** |
| Tiempo **de CPU** del proceso | 17,2 s |
| Suma de las 101 tareas programadas | **0,3 s** (sitio casi vacío) |
| Pico de memoria | 121 MB (la tarea de temas), ~56 MB el resto |
| Tareas con fallo | `send_failed_login_notifications` ×4 y 3× `Failed to send notification` (sin SMTP) |

## Por qué 3 minutos con 17 s de trabajo
1. **El cron CLI se queda vivo a propósito.** Tras el ciclo imprime `Continuing to check for tasks for 163 more seconds` y sondea la cola **cada segundo** (ad hoc) hasta agotar `cron_keepalive` (`cron_keepalive`=180 s, verificado en BD). No es bloqueo: es un *runner* con *keepalive* para que una sola invocación de `cron.php` por minuto cubra el hueco.
2. **El trabajo real fueron 16,3 s en una única tarea ad hoc**: `core\task\build_installed_themes_task` (compilar SCSS de `boost`/`classic`), con 121 MB de pico. Es un coste **de instalación/actualización**, no del régimen estable.
3. Las 101 tareas programadas sumaron 0,3 s porque no hay datos; con 1 500 matriculados y 700 intentos tampoco subieron (completado: 4 ejecuciones de 20–50 ms).
4. Cada minuto el *runner* vuelve a comprobar las programadas (hueco de 59–60 s entre `workshopallocation_scheduled` y la siguiente ronda).

## Modelo de ejecución (verificado en `lib/classes/cron.php`)
```
cron.php  →  core\cron::run_main_process()
   ├─ run_scheduled_tasks()   : toma tareas con nextruntime<=now (lock por tarea), máx. task_scheduled_concurrency_limit
   ├─ run_adhoc_tasks()       : cola task_adhoc, máx. task_adhoc_concurrency_limit, reintento con faildelay
   └─ keepalive               : repite cada 1 s mientras queden segundos (cron_keepalive)
```
- **Ad hoc**: tabla `task_adhoc` (clase, `customdata` JSON, `nextruntime`, `faildelay`, `userid`). Se inserta en la misma transacción que el evento que la origina; **no hay broker**.
- **Programadas**: `task_scheduled` (116 filas) con cron-like `minute/hour/day/month/dayofweek`, `lastruntime`, `nextruntime`, `faildelay`, `disabled`.
- **Bloqueo**: lock distribuido por tarea (Lock API) → permite varios procesos cron en paralelo (`task_*_concurrency_limit`), con límite de ejecución `task_*_max_runtime`.
- **Salida estandarizada** por tarea: `started`, `used N dbqueries`, `used X seconds`, `used Y MB peak memory`.

## Tareas relevantes para el dominio (qué hace cada una)
| Tarea | Para qué | Notas |
|---|---|---|
| `completion_regular_task` (×4 en el ciclo) | agrega finalización por tiempo/nota/rol | cada minuto; 18 consultas aun vacía |
| `mod_assign/quiz/forum/scorm/workshop … cron` | vencimientos, avisos, bloqueos de intentos, digest | quiz: `update_overdue_attempts`, `precreate_attempts`, `statistics recalculate` |
| `core\task\badges_cron_task` | emisión de insignias | |
| `core\task\messaging_cleanup_task`, `session_cleanup_task`, `cache_cleanup_task` | limpieza | |
| `core\task\send_login_notifications` (ad hoc) | avisos de inicio de sesión | falló sin SMTP |
| `core\task\build_installed_themes_task` (ad hoc) | compila SCSS | 16 s, 121 MB |
| `mod_qbank\task\transfer_question_categories` (ad hoc) | migra bancos de preguntas | origen en `mod/qbank/db/install.php` |
| `core_course\task\regrade_final_grades` (ad hoc, 5.0) | recálculo de notas asíncrono | solo la UI > 100 `grade_grades` |

## Interacción cron ↔ carga (hipótesis razonada, no medida)
El cron compite por CPU con las peticiones web (misma máquina). En el sitio de prueba el cron consumió **<10 %** de un núcleo; con datos reales (miles de matrículas/intentos) las tareas pesadas (`completion`, `quiz statistics`, `backup`, `forum digest`) pueden tardar minutos y deben moverse a **otro nodo** o a ventanas de baja carga. El *keepalive* de 180 s mantiene un proceso PHP vivo con ~56 MB residentes por runner.

## Lecciones para la nueva plataforma
- **Cola real con garantías**: ad hoc en tabla (como Moodle) es aceptable al inicio con `SELECT … FOR UPDATE SKIP LOCKED`, reintentos con *backoff* (`faildelay`) y *dead-letter*; migrar a un broker cuando haga falta. Insertar en la **misma transacción** que el cambio de dominio (outbox).
- **Separar planificadas de ad hoc** y limitar concurrencia por tipo de tarea con límites configurables y tiempo máximo.
- **Salida de métricas estándar por tarea** (duración, consultas, memoria): copiar el formato `used N dbqueries / seconds / MB` hacia métricas Prometheus.
- **Idempotencia y bloqueo por tarea** para poder ejecutar varios *workers* (Moodle usa locks distribuidos por tarea).
- **Aislar tareas pesadas** (compilación de temas, backups, estadísticas) del nodo web; en una app Next.js/Spring no existe equivalente a compilar SCSS en servidor: hacerlo en *build*.
- **Fallos de notificación no deben romper tareas** y deben ser visibles (Moodle los pierde en log con `email_failed`).
- Exponer **estado de la cola** en la administración (pendientes, vencidas, fallidas, última ejecución), como `admin/tool/task`.

## Rutas clave en el código
`admin/cli/cron.php`, `lib/classes/cron.php:106` (`cron_keepalive`), `:177-178` (concurrencia programadas), `:243-244` (concurrencia ad hoc), `lib/classes/task/manager.php`, `lib/classes/task/scheduled_task.php`, `lib/classes/task/adhoc_task.php`, `lib/db/tasks.php` (definición de tareas del core), `mod/*/db/tasks.php`, tablas `task_adhoc`, `task_scheduled`, `task_log`.
