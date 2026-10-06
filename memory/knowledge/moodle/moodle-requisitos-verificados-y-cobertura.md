---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, sintesis, requisitos-no-funcionales, cobertura]
---

# Requisitos verificados y cobertura del estudio de Moodle

> [!abstract] Para qué sirve
> Cierra el estudio de Moodle 5.0.11: convierte lo **observado ejecutando Moodle** en requisitos y presupuestos para la nueva plataforma, y declara con honestidad **qué quedó cubierto, qué quedó verificado y qué no**. Índice general: [[moodle-00-mapa]]. Visión de diseño: [[moodle-sintesis-nueva-plataforma]].

## 1. Niveles de evidencia usados en el vault
| Nivel | Significado | Dónde |
|---|---|---|
| **Observado** | ejecutado en una instancia real y medido | [[moodle-laboratorio-ejecucion-real]], [[moodle-prueba-carga-capacidad]], [[moodle-cron-colas-observado]], `moodle-ejecucion-*`, `moodle-validacion-*` |
| **Validado** | resultado esperado derivado de leer código y luego **contrastado** con la instancia | [[moodle-validacion-calificaciones-casos-dorados]] (96/102), [[moodle-validacion-permisos-restricciones-finalizacion]] (119/120) |
| **Leído** | código real citado con archivo:línea, sin ejecutar | notas `moodle-*` generales y `moodle-profundo-*` |
| **No verificado** | marcado como tal en cada nota (p. ej. documentación web inaccesible) | [[moodle-profundo-ecosistema-plugins]], [[moodle-profundo-historia-4x-a-5x]] |

## 2. Resultados clave de la validación empírica
- **Libro de calificaciones:** 102 subcasos, 317 comprobaciones; **el núcleo numérico es correcto** (las 45 variantes de agregación coinciden a 1e-5). Discrepancias de detalle: `keephigh` forzado a 0 por defecto, estado `dropped` que queda `unknown` con empates, `validate_formula` que devuelve string, `set_hidden(0)` que no destapa el total. Los casos dorados **ya pueden congelarse como oráculo** de tests de la nueva plataforma.
- **Permisos y restricciones:** 120 casos, 119 OK. Único DIFF: `contains` en SQL es **sensible** a mayúsculas en PostgreSQL (la nota decía lo contrario). Trampas confirmadas: `max` de nota exclusivo, AND sin cortocircuito, bypass `accessallgroups` bajo NOT, ciclos A↔B no detectados, override COMPLETE congelado, suspender matrícula **no** quita el rol.
- **Capacidad:** ~93 ms de CPU por petición (58 PHP + 33 PostgreSQL), ~41 req/s en 4 vCPU, ≈10 usuarios activos por vCPU a ritmo de 15 s; los workers de PHP no ayudan (CPU-bound).
- **API:** el WS clásico responde 200 en error y no pagina de forma uniforme; REST v2 solo tiene 5 operaciones, solo cookie de sesión y sin CSRF por sesskey; LTI 1.3 funciona completo (launch, JWKS, NRPS, AGS).
- **Backup/restore:** con datos de usuario **no escala** (restore de 1 506 usuarios y 2 301 intentos = 455–515 s, ~400 k consultas; extrapolado 10× ≈ 80 min), no hay rollback ni reanudación, y el round-trip falla en PostgreSQL (`_order=''`).

## 3. Requisitos no funcionales derivados para la nueva plataforma
| Área | Requisito propuesto | Evidencia en Moodle |
|---|---|---|
| Rendimiento | ≤ 15 ms de CPU y ≤ 10 consultas por petición de lectura; ≤ 1 conexión nueva por petición (pool) | 93 ms, ~55 transacciones, ~7 000 filas, 1,4 conexiones por petición ([[moodle-prueba-carga-capacidad]]) |
| Escrituras | las lecturas **no escriben** en BD transaccional (logs/visitas por evento asíncrono) | 3–4 inserts y 2–3 updates por petición |
| Login | ≥ 100 logins/s en 4 vCPU o cola de admisión; sesiones fuera del hash lento | ~25 logins/s máx. y p50 de 11–16 s con 400–600 simultáneos |
| Escalado | capa de aplicación **sin estado** y horizontal; medir CPU, no workers | 4→32 workers sin mejora |
| Degradación | *load shedding* y tiempos límite; prioridad al intento de examen | p95 de 14 s sin un solo error HTTP |
| Colas | cola con reintento/*backoff*, idempotencia, concurrencia por tipo, métricas por tarea | [[moodle-cron-colas-observado]] |
| Exportar/importar curso | formato de dominio **versionado**, transaccional, reanudable, con progreso real; clonado directo sin pasar por ficheros | restore 455–515 s, sin rollback ([[moodle-ejecucion-backup-restore]]) |
| Integridad | FKs reales + `ON DELETE` definidos; limpieza de huérfanos innecesaria | huérfanos tras restores fallidos; `check_database_schema` dice OK ([[moodle-ejecucion-copia-reset-borrado]]) |
| API | REST+OpenAPI con códigos HTTP correctos (401/403/404/422), paginación obligatoria, tokens OAuth2/OIDC, CSRF claro, lotes atómicos | [[moodle-ejecucion-api-webservices]], [[moodle-ejecucion-rest-v2-openapi]] |
| Seguridad | validar fechas y reglas en la capa de servicio (no en el controlador); anonimato real si se promete; proteger SSRF en conectores | `assign::save_submission` tras `cutoffdate`; feedback "anónimo" guarda `userid`; repositorios `url/youtube` |
| Calidad | tests dorados (notas, permisos, restricciones) + pruebas de contrato + carga reproducible en CI | [[moodle-profundo-pruebas-calidad]] |
| Datos | JSON Schema para config de actividad/plugin; `jsonb` en lugar de EAV | `scorm_scoes_value`, `data_content`, `enrol.customint*` |

## 3b. Requisitos añadidos en la segunda ronda de experimentos
| Área | Requisito propuesto | Evidencia |
|---|---|---|
| Pool de conexiones | obligatorio (HikariCP/PgBouncer) | conexiones persistentes: +46 % a +90 % de throughput; PG 36→16 ms CPU/req ([[moodle-prueba-carga-ablacion-optimizaciones]]) |
| Redis | para estado **compartido** entre nodos, no para velocidad (sesiones −6 %, MUC −13 % en un nodo) | ablación |
| Frontend | ≤170 KB de JS inicial por ruta; sin descargas duplicadas | bundle AMD 3,67 MB × 5 copias en un intento de quiz ([[moodle-ejecucion-frontend-rendimiento-navegador]]) |
| Accesibilidad | WCAG 2.2 AA con axe + teclado en CI | fallos 2.5.3, 2.5.8, 1.4.10, 2.4.3 ([[moodle-ejecucion-accesibilidad-wcag]]) |
| Editor de curso | acciones con respuesta de diff (≤40 ms servidor, ≤2 KB) | `core_courseformat_update_course` ([[moodle-ejecucion-responsive-editor-reactivo]]) |
| Motor de preguntas | estado y fracción guardados por separado; versión fija por intento | 362 comprobaciones, 356 OK ([[moodle-validacion-motor-preguntas]]) |
| Pruebas | fixtures neutrales JSON con `esperado` y `esperado_recomendado` | 168 casos, 25 divergencias ([[moodle-golden-fixtures-guia]]) |
| Integridad | arranque en frío en CI; FKs reales | categoría de preguntas inexistente enmascarada por la caché |
| App móvil | contrato por **lista de funciones disponibles** (get_site_info) y errores con códigos | app 5.3: 378 funciones, 269 obligatorias ([[moodle-profundo-app-movil-funciones-ws]]) |
| Soporte/versionado | ciclo semestral, LTS y fin de soporte explícitos | 5.0 ya sin parches de seguridad desde 2026-10-05 ([[moodle-profundo-notas-version-5x-roadmap]]) |

## 4. Cobertura: qué falta aún (honesto)
| Hueco | Estado | Motivo |
|---|---|---|
| ~~App móvil oficial~~ | ✅ **cerrado**: código de la app 5.3.0 leído (arquitectura, login, 378 funciones, offline/sync/push) | [[moodle-profundo-app-movil-arquitectura-login]] |
| Plugins de terceros reales | catálogo por conocimiento general, **no verificado** | moodle.org y el directorio de plugins están bloqueados por el proxy |
| ~~Notas de versión y roadmap~~ | ✅ **cerrado** vía `moodle/devdocs` en GitHub; sigue pendiente la **estadística de uso de plugins** (Marketplace) | [[moodle-profundo-notas-version-5x-roadmap]] |
| Multinodo (balanceo, réplicas de lectura) | **no medido**; Redis local sí (ver ablación) | una sola máquina de 4 vCPU |
| ~~Navegador real~~ | ✅ **parcialmente cerrado**: rendimiento de frontend en Chromium real, 4G y CPU x4; la **carga multiusuario con navegador real** sigue sin medirse | [[moodle-ejecucion-frontend-rendimiento-navegador]] |
| LTI Deep Linking, `enrol_lti`, LTI 1.1/2, `autologin_key` (exige HTTPS), OAuth2 con proveedor real | no probados | sin plataforma externa/Internet |
| Copia de seguridad automatizada completa y restauración en **otro** sitio | parcial | instancia única compartida |
| Calificación de foro, concurrencia (cupos de *choice*, wiki), asignadores aleatorios del taller | no probados | acotado por tiempo/instancia compartida |
| Accesibilidad | ✅ **parcialmente cerrado**: axe-core, teclado, contraste y reflow; **lectores de pantalla reales** y criterios 1.4.1/1.4.11/1.4.12/1.4.13/2.4.11 sin probar | [[moodle-ejecucion-accesibilidad-wcag]] |
| `debug=0` | ✅ **cerrado**: +11 % de throughput | [[moodle-prueba-carga-ablacion-optimizaciones]]; modo mantenimiento sigue sin probar |
| Carga con cuestionarios complejos | no medida a nivel HTTP | el coste del **motor** sí: 0,01–0,7 ms por pregunta en memoria y 15–25 ms por 10 preguntas persistidas ([[moodle-validacion-motor-preguntas]]) |
> [!tip] Cómo cerrar los huecos restantes
> (1) Medir multinodo con Redis y réplicas de lectura; (2) repetir la carga con navegador real (Playwright/k6 browser) y `debug=0`; (3) validar el contrato móvil contra la app oficial; (4) cuando haya salida a Internet, leer notas de versión y estadísticas del directorio de plugins; (5) incorporar al CI de la nueva plataforma los casos dorados como contrato.

## 4b. Huecos que siguen abiertos tras la segunda ronda
1. **Multinodo real** (balanceador, réplicas PostgreSQL, caché compartida bajo carga).
2. **Carga multiusuario con navegador real** (el frontend se midió por página, no a escala).
3. **Lectores de pantalla** y criterios WCAG sin automatizar.
4. **Estadísticas de uso de plugins** del Marketplace y políticas de envío (wiki externo).
5. **LTI Deep Linking / `enrol_lti`, OAuth2 con proveedor real, `autologin_key` (HTTPS), login por QR** (la app 5.3 no parece procesar `qrlogin`: no verificado).
6. **Estadísticas de calidad de preguntas** (`question_statistics`) y GIFT/XML en vivo.
7. **Backup automatizado completo y restore en otro sitio.**
8. **Revisión legal** de la licencia GPL (el estudio no es asesoría legal).

## 5. Veredicto de cobertura
- **Muy sólido** (leído + observado/validado): arquitectura, modelo de datos, permisos, matrícula, restricciones y finalización, libro de calificaciones, **motor de preguntas**, cuestionario, backup/restore, API externa, cron/colas, **rendimiento y optimización**, seguridad y privacidad, **contrato de la app móvil**, **versionado y hoja de ruta oficial**.
- **Sólido** (leído, parcialmente observado): actividades de colaboración y contenido, informes y logs, filtros/editores/bloques, **frontend y accesibilidad** (parcial).
- **Superficial o no verificado:** ecosistema de terceros (uso real), multinodo, lectores de pantalla, aspectos legales.

## Lecciones para la nueva plataforma
- Tratar los **casos dorados verificados** como contrato: portarlos tal cual a JUnit y mantenerlos como regresión.
- Fijar presupuestos de rendimiento y medirlos desde el MVP con la misma mezcla de acciones usada aquí (28 % dashboard, 30 % curso, 14 % cuestionario).
- Diseñar el **export/import y la clonación de curso** como capacidades de dominio desde el principio: es donde Moodle es más débil a escala.
- Registrar cada requisito no funcional en un ADR con su evidencia (ver ADR 0006–0009).

## Rutas clave en el código
Ver las notas enlazadas; scripts reproducibles en `memory/attachments/moodle-lab/` (`validacion-calificaciones.php`, `validacion-permisos-restricciones.php`, `load.js`, `backup/`, `api/`, `actividades/`).
