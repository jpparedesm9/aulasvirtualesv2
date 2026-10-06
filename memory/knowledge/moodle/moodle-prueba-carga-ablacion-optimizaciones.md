---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, carga, rendimiento, optimizacion, ablacion, verificacion]
---

# Estudio de ablación: qué optimizaciones mueven la aguja en Moodle

> [!info] Qué es
> Continuación de [[moodle-prueba-carga-capacidad]]. Se parte de la misma máquina (4 vCPU) y de la misma mezcla de acciones y se **activan una a una, de forma acumulativa**, las palancas de optimización habituales para medir cuánto aporta cada una: `debug`, conexiones persistentes a PostgreSQL, sesiones en Redis, caché MUC en Redis y log estándar apagado. Scripts: `memory/attachments/moodle-lab/{ablation.php,mucredis.php,runabl.sh}`; resultados crudos en `carga/ablacion/`.

## Método
- 120 usuarios virtuales, think time 2 s, 50 s de calentamiento + 70 s medidos, 8 workers PHP-FPM (fijos), caché de aplicación purgada y Redis vaciado antes de cada variante.
- Variantes acumulativas controladas por `ablation.php` (incluido desde `config.php`): **V0** base (`debug=DEVELOPER`, sesión y MUC en fichero) → **V1** `debug=0` → **V2** `dboptions['dbpersist']=true` → **V3** sesiones en Redis → **V4** MUC de aplicación en Redis → **V5** `tool_log/enabled_stores=''` (sin `logstore_standard_log`).
- CPU exacta por proceso (`/proc`) y PostgreSQL = backends vivos + hijos reapeados; contadores de `pg_stat_database` para conexiones y escrituras.

## Resultados (pasada válida)
| Variante | req/s | Δ vs V0 | Δ vs anterior | p50 ms | p95 ms | CPU/petición (PHP + PG) | Conexiones nuevas/req | Inserts/req |
|---|---|---|---|---|---|---|---|---|
| V0 base | 35,0 | — | — | 1 671 | 2 854 | 67,8 + 38,8 = **108 ms** | 1,49 | 4,4 |
| V1 `debug=0` | 38,9 | **+11 %** | +11 % | 1 309 | 2 408 | 59,2 + 36,0 = 96 ms | 1,47 | 4,2 |
| **V2 conexiones persistentes** | **56,9** | **+63 %** | **+46 %** | 527 | 932 | 48,5 + 16,0 = **66 ms** | **0,01** | 4,3 |
| V3 sesiones en Redis | 53,7 | +53 % | −6 % | 657 | 1 048 | 51,3 + 16,6 = 69 ms | 0,01 | 4,7 |
| V4 + MUC en Redis | 46,8 | +34 % | −13 % | 969 | 1 689 | 54,3 + 16,8 = 72 ms | 0,01 | 4,4 |
| V5 + log apagado | 48,7 | +39 % | +4 % | 853 | 1 481 | 52,7 + 16,0 = 70 ms | 0,01 | **2,9** |
Cero errores en todas las variantes. CPU total al 385–399 % de 400 % (siempre limitado por CPU).

### Confirmación en una primera pasada (con ruido y datos dañados)
Una pasada anterior dio la misma tendencia: V0 29,8 → V1 30,3 → **V2 56,5** → V3 52,5 req/s (los V4/V5 de esa pasada se descartan: ver el incidente de datos más abajo). Dos pasadas independientes coinciden en el orden de magnitud: **las conexiones persistentes casi duplican el throughput**, `debug=0` aporta poco y Redis local no acelera.

## Lectura
1. **La palanca dominante es el coste de abrir una conexión por petición.** Persistir conexiones baja PostgreSQL de 36 a 16 ms de CPU por petición (−56 %) y PHP de 59 a 48 ms (−18 %): el *fork* del backend, la autenticación y el calentamiento del catálogo en cada petición pesaban ~30 ms de los 96. Es la mayor mejora individual (+46 % a +90 % según la pasada) y no requiere cambiar código. ⚠ Con muchas réplicas PHP hay que dimensionar `max_connections` o usar un *pooler* (PgBouncer).
2. **`debug=DEVELOPER` cuesta ~11 %.** Medir siempre con `debug=0`; las cifras de [[moodle-prueba-carga-capacidad]] (que usaban `DEVELOPER`) son **conservadoras**.
3. **Redis no es una optimización en un solo nodo.** Sesiones y MUC en Redis fueron **más lentos** que ficheros locales (−6 % y −13 % en esta pasada; dirección repetida en la primera): añaden un viaje de red por lectura/escritura y serialización, mientras que la caché de ficheros vive en la *page cache* del SO. Su valor es **compartir estado entre nodos** (escalado horizontal y sesiones sin *sticky*), no ir más rápido. Una sola pasada por variante: diferencias de ±5 % están dentro del ruido; la tendencia es coherente pero no concluyente en magnitud.
4. **El log estándar cuesta ~4 % de throughput y 1,5 inserts por petición** (4,4 → 2,9). Moderado en CPU, relevante en **crecimiento de la tabla** (73 000 filas tras ~1 h de pruebas): ver [[moodle-profundo-informes-logstore-eventos]].
5. **Con todo activado quedan ~66–70 ms de CPU por petición**, aún lejos del presupuesto de 15 ms propuesto para la nueva plataforma ([[moodle-requisitos-verificados-y-cobertura]]): la mayor parte es PHP y número de consultas (~50 transacciones y ~7 000 filas por página), no configuración.
6. **Capacidad revisada (4 vCPU):** con conexiones persistentes y `debug=0` ≈ **55 req/s** (vs 35–41 base): ≈ **14 usuarios activos por vCPU a ritmo de 15 s** (antes ≈10).

## Incidente de integridad descubierto durante el estudio
> [!warning] Las cachés enmascaran los datos dañados
> La primera pasada mostró un 8 % de errores en V4/V5 (`quiz_start` 404 en el 100 % de los intentos). La causa **no** era Redis: las entradas 1 y 2 del banco de preguntas (`question_bank_entries`) apuntaban a una **categoría inexistente**. La migración de bancos de 5.0 (`mod_qbank\task\transfer_question_categories`, tarea ad hoc ejecutada por el cron) había eliminado la categoría `top` donde un script de siembra puso las preguntas directamente, y **no hay claves foráneas** que lo impidan. Con la caché de ficheros caliente (`core/questiondata`) el quiz siguió funcionando durante horas; al vaciar la caché (Redis recién creado) apareció `Can't find data record in database` (`question_finder::load_question_data`, `question/engine/bank.php:783`).
> Se reparó el dato (UPDATE de las dos entradas a una categoría existente) y se repitió toda la ablación con cachés purgadas.

## Lecciones para la nueva plataforma
- **Pool de conexiones desde el día 1** (HikariCP en Spring; PgBouncer delante): es la palanca con mayor retorno medido (+46 % a +90 %).
- **Medir siempre con el modo de producción** (sin depuración): evita sobreestimar el coste (~11 %).
- **No presentar Redis como "más rápido"**: usarlo para **estado compartido entre nodos** (sesiones, caché distribuida, rate limiting), y mantener cachés locales (Caffeine) para lecturas calientes de un solo nodo; combinar L1 local + L2 Redis con invalidación por versión.
- **Cuantificar el log**: sacar la auditoría de la ruta de lectura (eventos asíncronos por lote) ahorra ~4 % de CPU y evita ~1,5 escrituras por petición.
- **Integridad referencial real**: las cachés ocultan referencias rotas hasta el primer arranque en frío; Moodle depende de herramientas `fix_orphaned_*`. Con FKs y `ON DELETE` definidos (ver [[moodle-modelo-datos-catalogo]]) esa clase de fallo es imposible.
- **Probar el arranque en frío** (caché vacía) en CI/staging: es donde aparecen datos inconsistentes y *thundering herd*.
- Hacer de la **ablación** una práctica: repetir este experimento sobre la nueva plataforma con cada decisión técnica (ORM, caché, pool, serialización).

## Rutas clave en el código
`lib/dml/pgsql_native_moodle_database.php` (`dbpersist` en `connect()`), `lib/classes/session/redis.php`, `cache/stores/redis/`, `cache/classes/config_writer.php` (`add_store_instance`, `set_mode_mappings`), `admin/tool/log/store/standard/`, `admin/tool/log/classes/log/manager.php` (`enabled_stores`), `question/engine/bank.php:783` (`question_finder::load_question_data`), `mod/qbank/classes/task/transfer_question_categories.php`, `config-dist.php` (`$CFG->dboptions`, `$CFG->session_handler_class`).
