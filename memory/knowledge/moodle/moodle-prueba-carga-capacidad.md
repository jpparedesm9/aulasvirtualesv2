---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, carga, rendimiento, capacidad, verificacion]
---

# Prueba de carga y modelo de capacidad de Moodle 5.0.11

> [!info] Qué es
> Prueba de carga **real** sobre la instalación de [[moodle-laboratorio-ejecucion-real]]: nginx + PHP-FPM (opcache) + PostgreSQL 16 en **una sola máquina de 4 vCPU / 15 GB**, con 2 007 usuarios, 1 506 matriculados y un cuestionario de 10 preguntas. Hasta 600 usuarios virtuales (VU) con login real, dashboard, curso, notas, foro, participantes e **intentos completos de cuestionario**. Scripts y resultados crudos: `memory/attachments/moodle-lab/` (ver `moodle-lab/README.md`). Complementa [[moodle-operacion-despliegue]] y [[moodle-rendimiento-cache-modinfo-reuso]].

## Método
| Elemento | Detalle |
|---|---|
| Generador | `load.js` (Node, `fetch`): cada VU conserva cookies, extrae `logintoken`/`sesskey` y formularios reales (los intentos usan el HTML del cuestionario) |
| Mezcla de acciones | dashboard 28 % (3 peticiones: página + 2 AJAX), curso 30 %, notas 15 %, foro 9 %, participantes 5 %, **cuestionario 14 %** (~11 peticiones: ver, empezar, ~8 envíos de página, terminar) → **2,99 peticiones/acción** |
| Think time | 2 s de media (×0,5–1,5) en las pruebas de saturación; 15 s en la prueba "ritmo humano" |
| Etapas | calentamiento + etapa medida (mismos VU, sin nuevos logins) |
| CPU | contadores exactos de `/proc` (los de `ps` son promedios de vida del proceso: **no usar**). CPU de los backends de PostgreSQL vía `cutime/cstime` del *postmaster* porque los backends mueren al acabar cada petición |
| BD | `pg_stat_database` (sesiones, transacciones, filas leídas, inserts, updates) |

## Resultados
### 1. Escalada 25 → 400 VU (pm = 8 workers, think 2 s)
| VU | req/s | p50 ms | p95 ms | p99 ms | errores |
|---|---|---|---|---|---|
| 25 | 15,8 | 126 | 199 | 356 | 0 |
| 50 | 28,7 | 153 | 377 | 962 | 0 |
| **100** | **37,8** | 1 041 | 1 707 | 2 572 | 0 |
| 200 | 36,8 | 2 900 | 5 294 | 6 476 | 0 |
| 400 | 35,4 | 6 432 | 13 763 | 15 516 | 0 |
La curva muestra el **codo en ~38–40 req/s (≈100 VU)**: por encima, el throughput deja de crecer y la latencia se multiplica por colas (efecto Little). **Cero errores HTTP incluso saturado**: Moodle degrada por latencia, no por fallos.

### 2. ¿Ayudan más workers PHP-FPM? (120 VU)
| Workers | req/s | p50 ms | p95 ms | CPU total |
|---|---|---|---|---|
| 4 | 39,3 | 1 277 | 2 448 | 366 % |
| 8 | 39,8 | 1 254 | 2 281 | 393 % |
| 16 | 41,6 | 1 222 | 2 137 | 399 % |
| 32 | 40,4 | 1 494 | 2 315 | 400 % |
**No.** El sistema está **limitado por CPU** (4 núcleos al 100 %), no por concurrencia de workers: pasar de 4 a 32 workers no mueve el throughput (±5 %) y con 32 empeora la latencia por cambios de contexto.

### 3. Dónde se va la CPU (medido, pm=8, 120 VU, 40,4 req/s)
| Componente | CPU (de 400 %) | ms de CPU por petición |
|---|---|---|
| PHP-FPM | 236 % | **58,5** |
| PostgreSQL (backends) | 133 % | **33,0** |
| nginx | 5 % | ~1 |
| generador de carga (Node) | 14 % | — |
| **Total por petición** | | **≈ 93 ms** |
Capacidad teórica = 4 000 ms/s ÷ 93 ms ≈ **43 req/s** (observado 40–42).

### 4. Qué hace cada petición en la base de datos (pg_stat_database)
| Métrica por petición | Valor |
|---|---|
| Conexiones nuevas a PostgreSQL | **1,3–1,5** (Moodle abre conexión por petición, sin pool) |
| Transacciones | **50–56** |
| Filas leídas (`tup_returned`) | **6 400–7 500** |
| Inserts / updates | 3–4 / 2–3 (también en peticiones de lectura: log, último acceso, vistas) |
| *Buffer cache hit* | 100 % (todo cabe en RAM) |
> [!warning] Lectura
> Con la BD 100 % en caché, **33 ms de CPU por petición en PostgreSQL** son consultas CPU-bound: ~7 000 filas leídas y ~55 transacciones por página. El coste no es de disco sino de **número de consultas y filas** (ver N+1 de [[moodle-profundo-pitfalls-escala-permisos]]).

### 5. Prueba "ritmo humano": 600 VU con think time 15 s
| Métrica | Valor |
|---|---|
| Throughput | 41,1 req/s (saturado) |
| Latencia p50 / p95 / p99 | 3,7 s / 7,7 s / 9,3 s |
| Páginas simples p50 | ~3,5 s |
| `quiz_start` p50 / p95 | 6,9 s / 11,9 s |
| Login p50 / p95 (rampa de 600) | 16 s / 26 s |
Con 600 usuarios activos (una acción cada ~15 s) la máquina ya está saturada: **la demanda era ~118 req/s frente a una capacidad de ~41**.

### 6. Latencia sin carga (4 VU) — la línea base
| Acción | p50 ms |
|---|---|
| Login (POST) | 255 |
| Dashboard (página) | 101 |
| AJAX cursos / mensajes | 31 / 24 |
| Curso / notas / foro / participantes | 90 / 96 / 129 / 115 |
| Cuestionario: ver / empezar / enviar página / terminar | 98 / 149 / 134 / 185 |
Una petición típica cuesta **~100 ms de reloj ≈ 93 ms de CPU**: Moodle casi no tiene I/O que esperar; **su latencia es CPU pura**.

## Modelo de capacidad (4 vCPU, configuración por defecto, sin Redis)
Peticiones por acción = 3,0 ; coste 93 ms CPU/petición ; capacidad ≈ 41 req/s.
| Ritmo del usuario | req/s por usuario | Usuarios concurrentes al 100 % CPU | **Recomendado (70 %)** |
|---|---|---|---|
| acción cada 10 s | 0,29 | 141 | **~100** |
| acción cada 15 s | 0,20 | 210 | **~147** |
| acción cada 30 s | 0,10 | 415 | **~290** |
| acción cada 60 s | 0,05 | 826 | **~578** |
Regla práctica: **≈ 10 usuarios activos por vCPU a ritmo de 15 s** (≈ 36 por vCPU a 60 s) con esta configuración. El coste crece linealmente con los vCPU hasta que otro recurso (BD, sesiones) se sature; no se midió escalado horizontal.

### Casos peores medidos
- **Tormenta de login**: login ≈ 255 ms en reposo, pero p50 11–16 s cuando 400–600 usuarios entran a la vez. Cada login cuesta ~0,14–0,25 s de CPU (hash de contraseña lento + sesión); **~25 logins/s es el máximo** de 4 vCPU → 600 estudiantes entrando al empezar la clase tardan >30 s.
- **Cuestionarios**: `quiz_page_submit` y `quiz_finish` son ~1,5–2× más lentos que una página normal bajo carga (más escrituras: ~24 pasos de intento por intento).

## Huella de almacenamiento observada
| Dato | Valor |
|---|---|
| BD tras ~700 intentos extra y ~73 000 filas de log | 49 MB → **99 MB** |
| `logstore_standard_log` | 5 211 → **73 064** filas (≈ +1 fila de log por cada ~1,2 peticiones) |
| `question_attempt_steps` | 624 → ~17 700 (≈ 24 pasos por intento de 10 preguntas) |
| Sesiones (ficheros, `dbsessions=0`) | 1 624 ficheros, 11,8 MB → **~7,3 KB/sesión** |
| RAM PHP-FPM | ~84 MB RSS por worker (incl. opcache compartido): 8 workers ≈ 670 MB |
| Peso del dashboard | 212 KB de HTML sin comprimir |

## Límites de la prueba (para no sobreinterpretar)
- Una sola máquina compartida entre generador, nginx, PHP y PostgreSQL (el generador consumió ~14 % de un núcleo).
- Sesiones en ficheros, **sin Redis/MUC compartido**, caché por defecto, PostgreSQL sin tuning, nginx sin gzip, sin CDN. Un despliegue real optimizado rendiría más.
- El navegador real **no se simuló**: faltan los recursos estáticos (cacheables) y más llamadas AJAX del dashboard (calendario, línea de tiempo, recientes) → el coste real por "carga de dashboard" es **mayor** que el medido (3 peticiones).
- Cuestionario sencillo (10 verdadero/falso); preguntas con imágenes, cálculos o adjuntos cuestan más.
- Sin tareas de cron en paralelo (en producción compiten por CPU; ver [[moodle-cron-colas-observado]]).
- No se midió el efecto de `debug=DEVELOPER` (estaba activo en la instancia; reduce el rendimiento por avisos/profiling mínimo).

## Lecciones para la nueva plataforma
- **Presupuesto de CPU por petición**: Moodle gasta ~93 ms de CPU (7 000 filas, 55 transacciones) en una página. Fijar un objetivo explícito (p. ej. ≤15 ms de CPU y ≤10 consultas por petición de lectura) y medirlo en CI.
- **Pool de conexiones** (HikariCP/PgBouncer) y conexiones persistentes: Moodle paga 1,4 conexiones nuevas por petición (fork de backend PostgreSQL cada vez).
- **No escribir en peticiones de lectura**: 3–4 inserts y 2–3 updates por petición (log, último acceso, vistas) son escritura amplificada; usar eventos asíncronos/batch.
- **Diseñar el login como caso crítico**: hash lento y sesión cuestan ~0,2 s de CPU; usar sesiones en Redis/JWT, rate-limit de login y *warm-up*/colas para picos de inicio de clase.
- **El cuello es CPU de aplicación, no E/S ni workers**: escalar horizontalmente la capa de aplicación (stateless) y cachear estructura de curso/permisos (ver [[moodle-profundo-diseno-equivalente-spring-postgresql]]).
- **Degradación elegante**: Moodle no devuelve errores al saturar, solo latencia (p95 14 s). Añadir *load shedding*/timeouts y colas de admisión en el intento de cuestionario, donde la latencia afecta al estudiante en examen.
- **Medir con CPU exacta** (`/proc`, métricas de proceso) y con pruebas de carga reproducibles versionadas en el repo (k6/Gatling) desde el MVP.
- Dimensionar con la regla observada (≈10–35 usuarios activos por vCPU según ritmo) y validar con la misma mezcla de acciones (28 % dashboard, 30 % curso, 14 % cuestionario).

## Rutas clave en el código
`lib/dml/pgsql_native_moodle_database.php` (conexión por petición, `connect()`), `lib/setup.php` (bootstrap por petición), `lib/classes/session/` (manejador de sesiones), `lib/classes/event/` + `admin/tool/log/store/standard/` (log por petición), `lib/accesslib.php` (`reload_if_dirty`), `my/index.php` y `course/lib.php` (dashboard), `mod/quiz/processattempt.php`, `login/index.php` + `lib/moodlelib.php` (`validate_internal_user_password`, hash), `config-dist.php` (sesiones, `dboptions`, `readonly`).
