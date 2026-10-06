---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, mapa, indice]
---

# Moodle 5.0 — Mapa del conocimiento

> [!info] Alcance
> Estudio del código real y de una instalación **ejecutada** de **Moodle 5.0.11** (rama `MOODLE_500_STABLE`, build 2026-10-05, `version 2025041411`, sin carpeta `public/` — llega en 5.1). Objetivo: extraer qué hacer, qué evitar y cómo mapearlo a nuestro stack (Spring Boot + PostgreSQL + Next.js). Síntesis para decidir: [[moodle-sintesis-nueva-plataforma]].

## Cifras clave
| Dato | Valor |
|---|---|
| PHP / DB | PHP ≥ 8.2; PostgreSQL ≥ 14, MySQL ≥ 8.4, MariaDB ≥ 10.11, SQL Server (Oracle eliminado) |
| Tablas XMLDB | ~487-488 en 83-84 `install.xml` (257 en `lib/db`) |
| Plugintypes / plugins | 42 tipos; ~327 plugins de tipo raíz (~400 `version.php` con subplugins) |
| Código | ~1,5 M LOC PHP (sin tests), ~323 k JS AMD |
| Eventos / hooks | 628 clases de evento, 63 clases de hook |
| API externa | ~755 funciones web service en 68 `db/services.php` (401 `core_*`, 230 `mod_*`) |
| Actividades (`mod/`) | 23 (sin `chat` ni `survey` desde 5.0; nuevos `subsection`, `qbank`) |
| Formatos de curso | 4 (topics, weeks, singleactivity, social) |

## 1. Arquitectura y plataforma técnica
- [[moodle-arquitectura-core]] — directorios, plugintypes, frankenstyle, anatomía de plugin, dimensiones.
- [[moodle-bootstrap-routing-di]] — `lib/setup.php`, globales, `require_login`, router Slim, PHP-DI.
- [[moodle-eventos-hooks-tareas-cache]] — Events, Hooks PSR-14, tareas/cron, MUC, locks, sesiones.
- [[moodle-datos-dml-xmldb-upgrade]] — DML, XMLDB, install/upgrade, admin settings, persistent.
- [[moodle-frontend-i18n-privacidad]] — Mustache, Boost, AMD/reactive, strings, Privacy API.
- [[moodle-ux-temas-navegacion]] — temas, navegación, dashboard, TinyMCE, app móvil.

## 2. Identidad, acceso y matrícula
- [[moodle-usuarios-perfil]] · [[moodle-autenticacion-sesiones]]
- [[moodle-contextos-roles-capabilities]] — el corazón del modelo de permisos.
- [[moodle-matricula-enrol]] · [[moodle-grupos-cohortes-restricciones]]
- [[moodle-finalizacion-competencias-insignias]]

## 3. Cursos, contenido y archivos
- [[moodle-curso-modelo-datos-y-formatos]] · [[moodle-actividades-bloques-filtros-editores]]
- [[moodle-backup-restore-copia-cursos]] · [[moodle-file-api-repositorios-contentbank-h5p]]
- [[moodle-rendimiento-cache-modinfo-reuso]]

## 4. Actividades
- [[moodle-actividades-contrato-core]] — matriz `FEATURE_*`.
- [[moodle-mod-forum]] · [[moodle-mod-colaboracion-aprendizaje]] · [[moodle-mod-recursos-contenido]] · [[moodle-mod-contenido-interactivo-externo]]
- [[moodle-actividad-como-plugin]] — propuesta `ActivityType`. · [[moodle-priorizacion-actividades]] — MVP/v2/v3.

## 5. Evaluación
- [[moodle-libro-calificaciones]] · [[moodle-calificacion-avanzada-reportes]]
- [[moodle-banco-preguntas]] · [[moodle-motor-preguntas]] · [[moodle-cuestionario]] · [[moodle-tareas]] · [[moodle-otras-actividades-evaluativas]]
- [[moodle-evaluacion-modelo-postgresql]] — DDL propuesto (diseño propio).

## 6. Integración, comunicación y analítica
- [[moodle-webservices-api-externa]] · [[moodle-interoperabilidad-lti-oauth-estandares]]
- [[moodle-ia-sms-comunicacion-pagos]] · [[moodle-mensajeria-calendario-social]]
- [[moodle-busqueda-analitica-reportes]] · [[moodle-admin-tools-catalogo]]

## 6b. Laboratorio ejecutado (verificación empírica)
- [[moodle-laboratorio-ejecucion-real]] — instalación real, trampas, verificación de cifras, rendimiento.
- [[moodle-flujos-funcionales-por-rol]] — historias de usuario admin/docente/estudiante con 45 capturas (`attachments/moodle-ui/`).
- [[moodle-huella-datos-por-flujo]] — qué filas crea cada acción (matrícula, quiz, intento, nota, foro).
- [[moodle-catalogo-ajustes-admin]] — 1 767 ajustes y defaults.

## 6c. Pase profundo (algoritmos y plugins, leído en código)
- Calificaciones: [[moodle-profundo-calificaciones-agregacion]] · [[moodle-profundo-calificaciones-recalculo]] · [[moodle-profundo-calificaciones-casos-dorados]]
- Restricciones y finalización: [[moodle-profundo-availability-motor-restricciones]] · [[moodle-profundo-finalizacion-motor-estados]] · [[moodle-profundo-diseno-equivalente-restricciones-finalizacion]]
- Permisos a escala: [[moodle-profundo-accessdata-cache-has-capability]] · [[moodle-profundo-pitfalls-escala-permisos]] · [[moodle-profundo-diseno-equivalente-spring-postgresql]]
- Preguntas y informes: [[moodle-profundo-tipos-pregunta-comportamientos]] · [[moodle-profundo-qbank-plugins-formatos]] · [[moodle-profundo-repositorios-portfolio-plagio]] · [[moodle-profundo-informes-logstore-eventos]]
- UI y contenido: [[moodle-profundo-bloques]] · [[moodle-profundo-filtros]] · [[moodle-profundo-editores-media]] · [[moodle-profundo-plantillas-pagina-bloques]]
- Calidad, historia y ecosistema: [[moodle-profundo-pruebas-calidad]] · [[moodle-profundo-historia-4x-a-5x]] · [[moodle-profundo-contrato-app-movil-api]] · [[moodle-profundo-ecosistema-plugins]]

## 6c-bis. Fuentes oficiales y app móvil (GitHub: `moodle/devdocs`, `moodlehq/moodleapp`)
- [[moodle-profundo-notas-version-5x-roadmap]] · [[moodle-profundo-guia-desarrollo-arquitectura-oficial]] · [[moodle-profundo-entorno-dev-y-ci]] · [[moodle-profundo-politicas-plugins-licencias]]
- App móvil: [[moodle-profundo-app-movil-arquitectura-login]] · [[moodle-profundo-app-movil-funciones-ws]] · [[moodle-profundo-app-movil-offline-sync-push]]

## 6d. Validación y ejecución en vivo (observado)
- Carga y cron: [[moodle-prueba-carga-capacidad]] · [[moodle-cron-colas-observado]]
- Casos dorados contrastados: [[moodle-validacion-calificaciones-casos-dorados]] · [[moodle-validacion-permisos-restricciones-finalizacion]]
- Actividades en funcionamiento: [[moodle-ejecucion-actividades-evaluativas]] · [[moodle-ejecucion-actividades-colaboracion]] · [[moodle-ejecucion-actividades-contenido-externo]] · [[moodle-ejecucion-actividades-completion-calendario]]
- API: [[moodle-ejecucion-api-webservices]] · [[moodle-ejecucion-rest-v2-openapi]] · [[moodle-ejecucion-lti-descubrimiento]]
- Backup y borrado: [[moodle-ejecucion-backup-restore]] · [[moodle-ejecucion-copia-reset-borrado]]
- Ablación de optimizaciones: [[moodle-prueba-carga-ablacion-optimizaciones]]
- Motor de preguntas contrastado: [[moodle-validacion-motor-preguntas]]
- Frontend y UX en navegador real: [[moodle-ejecucion-frontend-rendimiento-navegador]] · [[moodle-ejecucion-accesibilidad-wcag]] · [[moodle-ejecucion-responsive-editor-reactivo]]
- **Fixtures dorados ejecutables:** [[moodle-golden-fixtures-guia]] (JSON + esquemas + validador en `attachments/moodle-lab/golden/`)
- **Cierre:** [[moodle-requisitos-verificados-y-cobertura]] — requisitos no funcionales derivados y huecos pendientes.

## 7. Datos, operación y seguridad
- [[moodle-modelo-datos-catalogo]] · [[moodle-operacion-despliegue]] · [[moodle-seguridad-privacidad]]
- [[moodle-mapa-conceptos-glosario]] — glosario Moodle → término propuesto.

Volver a [[00-index]] · [[estado-actual]] · [[aprendizajes]]
