---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, arquitectura, desarrollo, plugins, testing, seguridad]
---

# Guía oficial de desarrollo de Moodle: qué dice sobre arquitectura, contrastado con el código 5.0.11

Parte del mapa [[moodle-00-mapa]]. Se apoya en [[moodle-arquitectura-core]], [[moodle-bootstrap-routing-di]], [[moodle-eventos-hooks-tareas-cache]], [[moodle-datos-dml-xmldb-upgrade]], [[moodle-seguridad-privacidad]], [[moodle-webservices-api-externa]], [[moodle-ejecucion-rest-v2-openapi]] y [[moodle-profundo-pruebas-calidad]]. Hermanas: [[moodle-profundo-notas-version-5x-roadmap]], [[moodle-profundo-entorno-dev-y-ci]], [[moodle-profundo-politicas-plugins-licencias]].

> [!info] Fuentes y grado de certeza
> - **[devdocs ruta]**: leído en `devdocs_src/` (clon de `github.com/moodle/devdocs`, commit `8c7b3847`, 2026-10-06; es la fuente de moodledev.io). Documentación **más reciente** que nuestro código (incluye 5.1 a 5.3), por lo que algunas piezas citadas **no existen** en 5.0.11 y se marcan.
> - **[código]**: árbol 5.0.11 (`src/moodle`). Conteos con `find` acotados (aproximados).
> - **[no verificado]**: lo que no pude comprobar. Páginas de `docs.moodle.org/dev/...` enlazadas desde devdocs (Events API, Page API, Logging 2, MUC, Competency API...) **no se leyeron** (bloqueadas): solo se sabe de ellas lo que devdocs resume.

## 1. Cómo está organizada la documentación oficial

| Bloque | Ruta en devdocs | Contenido | Estado |
|---|---|---|---|
| API Guides | `docs/apis.md`, `docs/apis/{core,subsystems,plugintypes}` | ~60 APIs: Access, DML/DDL, Files, Form, Output, Navigation, Hooks, DI, Clock, Routing, External, Task, Privacy, Reportbuilder, AI, SMS... | Parte migrada desde docs.moodle.org; el resto sigue como enlace externo [devdocs docs/apis.md] |
| Guías | `docs/guides/` | testing (PHPUnit), javascript (AMD, ESM, reactive, React, YUI), frontend, templates, upgrade, composer, rest, restructure, bs5migration, git, profiling | [devdocs docs/guides/] |
| Desarrollo | `general/development/` | proceso, políticas (estilo, deprecación, seguridad, accesibilidad, nombres, PHP), herramientas (phpunit, behat, grunt, xmldb, MDK, GHA, CiBot) | [devdocs general/development/] |
| Comunidad | `general/community/` | contribuir, hoja de ruta, plugins | [devdocs general/community/] |
| Actualizaciones de desarrollador | `docs/devupdate.md`, `versioned_docs/version-X/devupdate.md` | cambios por versión orientados a quien escribe plugins | [devdocs docs/devupdate.md] |
| Versionado | `versions.json`: **5.2, 5.1, 5.0, 4.5** con `versioned_docs/` | cada versión estable conserva su doc | [devdocs versions.json] |

> [!warning] La documentación tiene partes obsoletas
> `docs/gettingstarted/requirements.md` aún dice "Moodle 4.0 supports PHP 7.3, 7.4, 8.0" [devdocs docs/gettingstarted/requirements.md]; la tabla principal de tipos de plugin no lista `aiplacement`, `aiprovider`, `smsgateway`, `gradepenalty`, `paygw` y sigue listando `atto` y `mnetservice` [devdocs docs/apis/plugintypes/index.md] mientras el código 5.0.11 tiene 45 tipos distintos [código `lib/components.json`]. El README de `moodle-docker` todavía habla de PHPUnit 9.5 y Oracle [moodle_docker_src README.md]. Regla práctica: **confiar en el código y en las notas de versión; usar la doc como intención de diseño**.

## 2. Componentes: núcleo, subsistemas, plugins

### 2.1 Qué dice la documentación

| Concepto | Definición oficial | Fuente |
|---|---|---|
| `core` | Biblioteca base no opcional, en `/lib/` y `/lib/classes/`; se puede llamar desde cualquier parte | [devdocs general/development/policies/component-communication/index.md] |
| Subsistema | Grupo de funciones del core agrupadas por funcionalidad, a veces desactivables por ajuste pero nunca eliminables; `core_component::get_core_subsystems()` | idem |
| Plugin | Componente **opcional**: "M de Moodle es Modular". Incluso los incluidos por defecto ("más de 370 plugins") son opcionales: **nunca se puede suponer que otro plugin existe** | idem |
| Subplugin | Plugins que cuelgan de otro (solo mod, editor, tool y local según esta página); pueden asumir que su padre existe, nada más | idem |
| Frankenstyle | Nombre = prefijo del tipo + `_` + carpeta (`mod_quiz`, `core_course`); se usa en espacios de nombres, módulos JS, plantillas, `@package`, tablas, funciones externas y URLs REST | [devdocs general/development/policies/codingstyle/frankenstyle.md] |
| Nombre válido | Regex `/^[a-z](?:[a-z0-9_](?!__))*[a-z0-9]+$/`; sin guion; módulos de actividad no admiten `_` | [devdocs docs/apis/plugintypes/index.md] |

**Regla de comunicación entre componentes** (la más importante de la arquitectura): solo se permite hablar con (1) el core y subsistemas, (2) uno mismo, (3) componentes de los que se **depende explícitamente** en `version.php`, y (4) el padre de un subplugin. Todo lo demás está prohibido; los canales son llamadas PHP directas, funciones externas, módulos AMD, plantillas, `get_string`, observadores de eventos y callbacks/hooks. Para llamar a una función externa desde PHP hay que usar `\core_external\external_api::call_external_function()` porque las funciones externas repiten las comprobaciones de seguridad y el tema/idioma [devdocs component-communication/index.md].

### 2.2 Contraste con el código 5.0.11

| Aspecto | Doc | Código |
|---|---|---|
| Tipos de plugin | Tabla de ~50 filas | **45** en `lib/components.json` (incluye `aiplacement`, `aiprovider`, `smsgateway`, `gradepenalty`, `paygw`, `communication`, `qbank`; **sin** `atto`; `mnetservice` en `deprecatedplugintypes`) [código] |
| Subsistemas | "get_core_subsystems()" | **80** entradas en `components.json` `subsystems` [código] |
| Nº de plugins | "más de 370" | ~397 `version.php` (profundidad <= 6, excluyendo `lib/`, `node_modules`, `vendor`) [código, aproximado] |
| Dependencias | declaradas en `version.php` (`$plugin->dependencies`) | confirmado en [[moodle-profundo-ecosistema-plugins]] |
| Subplugins | `subplugins.json` con `subplugintypes` (5.0) | 5.0.11 solo lee JSON [código; UPGRADING 5.0] |

Lección: la separación núcleo/subsistemas/plugins con **dependencias explícitas** es lo que permite al core ofrecer ~45 puntos de extensión sin acoplarse. En un monolito modular Java esto equivale a módulos con `module-info`/ArchUnit y puertos publicados (ver [[0001-monolito-modular]]).

## 3. APIs principales: lo que dice la doc y lo que vimos

| API oficial | Resumen oficial | Contraste con código / notas previas | Equivalente en la nueva plataforma |
|---|---|---|---|
| Access (roles/capabilities) | `has_capability`, `require_capability`, riesgos (`RISK_*`) por capacidad | Ver [[moodle-contextos-roles-capabilities]] y [[moodle-profundo-accessdata-cache-has-capability]] | Servicio de autorización por contexto con caché |
| DML | Acceso a BD portable, siempre con parámetros; transacciones delegadas; en 5.2 se marcan tablas "solo escritor" con réplicas (MDL-87703) | 5.0.11 ya renombró *slave* -> *replica* [código UPGRADING 5.0] | Spring Data/JdbcTemplate con parámetros; `@Transactional`; lectura en réplica por anotación |
| DDL / XMLDB | Esquema en `db/install.xml`, cambios en `db/upgrade.php` con `upgrade_plugin_savepoint` | [[moodle-datos-dml-xmldb-upgrade]] | Flyway/Liquibase; **sin** cambios de BD en ramas estables (o idempotentes) |
| File API | Archivos por (contexto, componente, área, itemid, ruta) | [[moodle-file-api-repositorios-contentbank-h5p]] | Almacenamiento de objetos con metadatos equivalentes |
| Form API | `moodleform`, tipos obligatorios con `setType`, validación servidor | 5.1 añade `hideIf()` en cabeceras [devdocs 5.1.md] | Formularios Next.js + validación en servidor (Bean Validation) |
| Output / Renderers | Todo HTML pasa por *renderers* y plantillas Mustache; `format_string`/`format_text`/`s()` | 1271 plantillas `.mustache` [código] | Componentes React + API; sanitización en servidor para HTML de usuario |
| Navigation | Árbol de navegación manipulable; en 4.5 hooks para navegación secundaria | [[moodle-ux-temas-navegacion]] | Navegación declarativa desde manifiestos |
| Events (+ Logging 2) | Eventos con carga útil; "forma recomendada de comunicación entre plugins" **y base del log** | Observadores no pueden modificar datos ni evitar la acción [devdocs component-communication] | Eventos de dominio tipados + *outbox* |
| **Hooks (PSR-14)** | Sustituyen callbacks `lib.php` de uno-a-muchos; `db/hooks.php`; nombre `before_/after_` como prefijo; el hook es un objeto PHP | **Desde 4.3** (MDL-74954) [devdocs docs/apis/core/hooks/index.md]; 73 clases en `*/classes/hook/` [[moodle-profundo-historia-4x-a-5x]] | Puntos de extensión síncronos con interfaz y orden |
| **DI (PSR-11)** | `\core\di::get()`, PHP-DI con autowiring; configuración solo mediante hook `di_configuration`; inyección por constructor | **Desde 4.4** (MDL-80072); `di::make()` y atributos son **5.3** [devdocs docs/apis/core/di/index.md]; `lib/classes/di.php` [código] | Spring DI (nativo) |
| **Clock (PSR-20)** | Usar `\core\clock` en vez de `time()`; permite simular tiempo | **4.4** (MDL-80838) [devdocs docs/apis/core/clock/index.md] | `java.time.Clock` inyectado |
| **Routing** | Slim + FastRoute; rutas = métodos con atributo `#[\core\router\route]` en `classes/route/<grupo>/`; grupo `api` -> `/api/rest/v2`; parámetros por DI + ruta/consulta/cabecera; middleware (CORS, saneado entrada/salida) | **4.5**; en 5.0.11: 7 ficheros con `#[route]`, `r.php`, sin `scopeset` (**5.3**) [código; devdocs routing] | Controladores Spring MVC + OpenAPI |
| External functions | Funciones con parámetros/retornos descritos y validados; `db/services.php` | 68 `db/services.php` [código]; WS RPC `core_*` | Capa de servicios + REST |
| Task API | Tareas **programadas** (cron) y **ad hoc** (cola con datos propios, reintentos con retardo creciente); "cualquier operación de más de unos segundos"; cron al menos cada minuto | [[moodle-cron-colas-observado]] | `@Scheduled` + cola persistente (SKIP LOCKED) |
| Cache (MUC) | Definiciones de caché por plugin, almacenes enchufables | [[moodle-rendimiento-cache-modinfo-reuso]] | Caffeine/Redis con definiciones declarativas |
| Lock API | Sincronización entre peticiones, también entre nodos | idem | `pg_advisory_lock`/ShedLock |
| Privacy API | `metadata provider` + `request providers`: ubicar contextos con datos del usuario, exportar, borrar; también por contexto y por usuarios | [[moodle-seguridad-privacidad]] | Contrato `PersonalDataProvider` por módulo |
| Report builder | Entidades, fuentes y sistema de informes; **API pública para plugins** | 5.1 y 5.3 amplían (fuentes SQL, programación horaria) | Motor de informes con metadatos |
| Check API | Comprobaciones de seguridad/rendimiento/salud | 5.3: renderizado incremental de los informes [devdocs 5.3.md] | Endpoint `health` + *actuator* |
| Calendar, Message, Comment, Tag, Favourites, Rating, Competency, xAPI, Payment, OAuth2, Portfolio, RSS, Search, Analytics, H5P, Badges... | Un API por tema | [[moodle-mensajeria-calendario-social]], [[moodle-finalizacion-competencias-insignias]], [[moodle-busqueda-analitica-reportes]] | Módulos del monolito |

## 4. Convenciones de plugin ("Common files")

Fuente: [devdocs docs/apis/commonfiles/index.mdx; docs/apis/_files/*.mdx]. Estructura mínima y opcional de cualquier componente:

| Fichero | Función | Regla oficial destacada |
|---|---|---|
| `version.php` | Versión, requisitos, dependencias, madurez | **Nunca `require_once`**: se parsea en rutas críticas de arranque |
| `lang/en/<componente>.php` | Cadenas | Archivo de datos puro `$string['id'] = 'valor';` sin concatenación ni heredoc (herramientas de traducción) |
| `lib.php` / `locallib.php` | Callbacks (clásicos) y lógica local | El `lib.php` se carga en muchas páginas: mantener liviano |
| `db/install.xml` | Esquema XMLDB | Prefijo de tablas con el nombre del plugin |
| `db/upgrade.php` | Migraciones | Debe usar savepoints; no incluye ficheros |
| `db/access.php` | Capacidades | Anotar riesgos |
| `db/events.php`, `db/hooks.php`, `db/messages.php`, `db/services.php`, `db/tasks.php`, `db/mobile.php` | Registros declarativos | Sin `require_once` dentro de `db/` |
| `db/renamedclasses.php`, `db/legacyclasses.php` | Compatibilidad al renombrar clases | Proceso de renombrado de clases |
| `classes/` | Código autocargado por espacio de nombres frankenstyle | PSR-4 equivalente |
| `amd/src` -> `amd/build` | JavaScript AMD/ES6 transpilado con Grunt | Los ficheros `build` **se commitean** |
| `templates/` | Mustache | Ver §9 |
| `styles.css` | CSS de plugin | Se concatenan todos los `styles.css` en un recurso único: selectores con espacio de nombres (`.path-mod-x ...`) |
| `thirdpartylibs.xml`, `readme_moodle.txt` | Bibliotecas de terceros | Licencia compatible con GPLv3; ver [[moodle-profundo-politicas-plugins-licencias]] |
| `composer.json` | Metadatos para Packagist | **5.2+**; `type: moodle-<tipo>`, instalador `moodle/composer-installer` [devdocs docs/guides/composer/index.md] |
| `upgrade.txt` / `.upgradenotes/` | Notas de cambio de API | Desde 4.5 se generan con `.grunt/upgradenotes.mjs` [devdocs general/development/upgradenotes.md] |
| `environment.xml`, `backup/`, `cli/`, `pix/icon.svg` | Requisitos, copia, scripts, icono | Los módulos de actividad **deben** implementar backup/restore |

Código 5.0.11: `.upgradenotes/` existe pero **vacío** (se vacía al compilar `UPGRADING.md` en cada versión); `.grunt/upgradenotes.mjs` presente [código].

## 5. Extensibilidad: callbacks -> eventos -> hooks

| Mecanismo | Cuándo se usa según la doc | Observación |
|---|---|---|
| Callbacks de `lib.php` | Legado de uno-a-muchos; **se migran a hooks** (decoradores `#[replaces_callbacks]`) | Hay ficheros que se llaman por convención de nombre `<plugin>_<callback>` |
| Eventos | Notificar que algo ocurrió; solo lectura; base del log | Difíciles de seguir si hay cadenas de observadores ("ejecución a distancia") |
| Hooks | Permitir que otros **modifiquen o añadan** a una acción (antes/después); también a nivel de DI | Políticas: prefijo `before_`/`after_`; ubicarse en el subsistema; descripción en inglés [devdocs core/hooks/index.md "Hook Policies"] |
| Funciones externas | Contrato entre cliente y servidor | Llamarlas desde PHP con el *wrapper* |

El Hook Manager de 5.0.11 usa `localcache` desde 5.0.4 en vez de MUC (rendimiento) [código UPGRADING 5.0.4]. En 5.2 se llega a "Implementar módulo JS para deprecaciones" (MDL-87867) y en 5.3 a `extend_user_menu` mejorado [devdocs 5.2.md, 5.3.md].

## 6. Router y guía de estilo REST (normativa)

Documentada como "capa REST moderna" y escrita para humanos **y motores de IA** ("deterministic AI-assisted specification generation") [devdocs docs/guides/rest/style.md]. Reglas MUST más útiles:

| Tema | Regla | Nota |
|---|---|---|
| Madurez | Nivel 2 de Richardson; recursos (sustantivos) y semántica HTTP; **prohibido** RPC (`/core_course_get_courses`) y acciones en URL | Cambio frente al WS RPC actual |
| Base | `/api/rest/v{major}/<componente>/<recurso>/{id}` | 5.0.11 ya usa `/api/rest/v2` [código] |
| Namespaces | Plugins con frankenstyle (`mod_forum/discussions`); core **sin** prefijo `core_` (`course/courses`) | |
| JSON | camelCase; fechas ISO-8601 con zona (no Unix timestamp) en la zona del usuario; nulos explícitos | |
| Colecciones | Sobre `{items, pagination{page, pageSize, totalItems}}`; `?page=1&pagesize=25` (máx. 100); `?sort=createdat,-fullname`; filtros por query | Sin envoltorio genérico `data` |
| Errores | RFC 9457; validación con detalles por campo; códigos estables en minúsculas concatenadas (`coursenotfound`) | Estados 200/201/202/204/400/401/403/404/409/412/422/429/500 |
| Auth | OAuth2 y tokens personales preferidos; cookie de sesión "evitar"; **scopes obligatorios** por endpoint (`core_course:course:content:read`) | Scopes: **5.3**, no en 5.0.11 [devdocs docs/apis/subsystems/routing/scopes.md] |
| Concurrencia | `ETag` + `If-Match` -> 412; `Idempotency-Key` en POST reintentables | |
| Migración | El payload REST debe ser **superconjunto** del de la función RPC; quitar campos solo en versión mayor | Sección marcada "TO DO, en revisión" en la propia doc |

Contraste: nuestras notas [[moodle-ejecucion-rest-v2-openapi]] y [[moodle-profundo-contrato-app-movil-api]] describen el estado real 5.0.11: pocos endpoints (`preferences`, `templates`, shim de curso). **La guía es una intención, no un estado**.

## 7. Testing (guía oficial) y su contraste

| Tema | Doc | Código/CI |
|---|---|---|
| Versión de PHPUnit | Moodle 5.0+: **PHPUnit 11** (11.4); 4.4-4.5: 9.6; 3.11-4.3: 9.5 [devdocs docs/guides/testing/index.md; general/development/tools/phpunit/index.md] | `composer.json` `^11`; lock **11.5.55** [código]. (Nota previa decía 10.5: venía del XSD; corregido) |
| Clases base | `basic_testcase` (sin BD/globales) y `advanced_testcase` (generadores, `resetAfterTest`); una clase por fichero, nombre = fichero | [[moodle-profundo-pruebas-calidad]] |
| Estado | "Al inicio de cada test el estado se reinicia a una instalación nueva" (se revierten tablas modificadas) | 442 directorios `tests/` [código, nota previa] |
| Buenas prácticas | respetar encapsulación; `::class`; mínimo uso de `resetAfterTest`; cuidado con `setUp` compartido; *dataProviders*; cobertura declarando código cubierto | [devdocs docs/guides/testing/index.md "Best practice"] |
| Rutas | `\route_testcase` con `get_router()` para probar rutas y parámetros | [devdocs docs/apis/subsystems/routing/testing.md] |
| Generadores | `$generator->create_user/course/module...`; también los usa Behat (`behat generators`) | idem |
| Behat | Gherkin + Selenium; `@javascript`; faildump; "Acceptance testing" admin tool | [devdocs general/development/tools/behat/] |
| CI oficial | **Jenkins** es el CI canónico; GitHub Actions da aviso temprano (workflow en el repo core desde nov-2020) [devdocs general/development/tools/gha.md]; CiBot revisa estilo en las líneas del parche | `push.yml`: grunt + comprobación de "cambios sin commitear" + PHPUnit en matriz (pg14/MySQL; PHP 8.2/8.4) [código `.github/workflows/push.yml`] |
| Obligatoriedad | Pruebas PHPUnit o Behat **obligatorias** para nuevas funcionalidades | [devdocs general/development/process.md] |

## 8. JavaScript

| Tema | Doc | Código 5.0.11 |
|---|---|---|
| Módulos | AMD `amd/src/*.js` -> `amd/build` con Grunt (Babel); ES6 soportado desde 3.8 | 843 ficheros `amd/src` [código] |
| ESM + TypeScript + React | **5.2+**: `component/js/esm/src`, TypeScript, plantilla `{{#react}}`, importmaps, perfilado React; guía "frontend" | **0** ficheros `js/esm` en 5.0.11 [código] |
| Conversión | 5.3: "convertir módulos AMD muy usados a ESM" (MDL-88762) | - |
| Estado reactivo | Biblioteca propia "Reactive" (desde 4.0): componentes + **estado** + mutaciones; "la interacción del usuario nunca cambia la UI directamente" | Usada en el editor de curso [[moodle-profundo-historia-4x-a-5x]] |
| jQuery | Desaconsejado desde 3.8; "no lo necesitamos" | Aún presente como capa de compatibilidad Bootstrap 5 |
| YUI | Obsoleto: formatos de curso pre-4.0 dejarán de funcionar en 6.0 | **89** ficheros `yui/src` [código] |
| Deprecación JS | Módulo `core/deprecation` (5.2) | - |
| Filosofía React | "Las plantillas dan *ubicación*, no estructura"; el servidor entrega **props mínimas** y el componente carga datos por servicios; componentes autocontenidos | [devdocs docs/guides/frontend/index.md "Design Philosophy"] |

## 9. Plantillas Mustache

[devdocs docs/guides/templates/index.md]: sintaxis lógica sin código (variables, secciones, parciales, bloques); helpers `{{#str}}`, `{{#pix}}`, `{{#quote}}`, `{{#userdate}}`, `{{#shortentext}}`; se renderizan igual en PHP y en JS; se sobrescriben desde temas. Reglas de estilo: cabecera GPL, comentario de documentación (con ejemplo de contexto JSON), `data-attributes` para enganches JS (no IDs), un único nodo raíz con la clase del nombre de la plantilla, reutilizar plantillas del core, clases de Bootstrap directamente, "evitar CSS propio". La validación es por *linter* HTML (`vnu.jar`) en CI [plugin_ci_src src/Command/MustacheCommand.php]. 1271 plantillas en 5.0.11 [código].

## 10. Seguridad (lo que obliga a un plugin y al core)

Resumen oficial [devdocs general/development/policies/security/index.md "Summary of the guidelines"]:

| Principio | Mecanismo Moodle | Mapeo a Spring/Next |
|---|---|---|
| Autenticar | `require_login`/`require_course_login` casi al inicio de cada script, con `$course` y `$cm` | Filtro de seguridad + comprobación de matrícula por curso |
| Verificar acceso a curso y módulo | idem con contexto | `@PreAuthorize` con contexto (curso/módulo) |
| Permisos | `has_capability`/`require_capability`; riesgos por capacidad; restringir por grupos | Motor de capacidades por contexto |
| No confiar en la entrada | `required_param`/`optional_param` con `PARAM_*`; **nunca** `$_GET/$_POST`; formularios con `setType`; `confirm_sesskey()` en acciones; confirmación antes de destruir | Validación tipada, CSRF, *double-submit* |
| Escapar la salida | `s()`/`p()`, `format_string`, `format_text` (`noclean` solo con capacidad `RISK_XSS`) | Sanitizar HTML de usuario (OWASP Java HTML Sanitizer) |
| Escapar para BD | XMLDB/DML con **placeholders**; sin `addslashes` | Consultas parametrizadas |
| Comandos de sistema | Evitar; si no, `escapeshellarg` | Evitar `Runtime.exec` |
| Registrar | "Todo script debe registrar un evento" | Auditoría por acción |
| Evitar | `eval`, `unserialize`, `call_user_func` con datos de usuario | Sin deserialización insegura |

Tendencia reciente visible en las notas de versión: PHP `unserialize` -> JSON (5.0, 5.2), CAPTCHA, `public/` (5.1) y, en plugins del Marketplace, proceso de reporte de seguridad (hoja de ruta) [[moodle-profundo-notas-version-5x-roadmap]].

## 11. Privacidad (Privacy API)

Nace con el RGPD (2018). Cada plugin implementa **un** *metadata provider* y 0, 1 o 2 *request providers*; el *manager* los orquesta para: (1) detectar contextos con datos del usuario, (2) exportarlos, (3) borrarlos, (4) detectar usuarios con datos en un contexto, (5) borrar datos de esos usuarios, (6) borrar todo en un contexto. "Dato personal" incluye comentarios y calificaciones **hechos por otros** sobre el estudiante [devdocs docs/apis/subsystems/privacy/index.md]. Es requisito de aprobación de plugins que integran sistemas externos [devdocs general/community/plugincontribution/checklist.md]. Ver [[moodle-seguridad-privacidad]] y [[moodle-frontend-i18n-privacidad]].

## 12. Estilo de código, calidad y proceso

| Tema | Regla | Fuente |
|---|---|---|
| Estilo PHP | Guía propia (snake_case en funciones/variables, PHPDoc obligatorio, comillas simples, 132 columnas recomendadas y 180 como tope, cabecera GPL), verificada con `phpcs` + `moodle-cs`; "no reformatear código existente" | [devdocs general/development/policies/codingstyle/index.md; tools/cibot.md] |
| Accesibilidad | Política y *checklist* en revisión por pares | [devdocs general/development/policies/accessibility/] |
| Revisión por pares | Lista de 17 puntos: sintaxis, salida, biblioteca de componentes, iconos, idioma, accesibilidad, BD, **cálculos del libro de calificaciones**, rendimiento y clúster, seguridad, privacidad, app móvil/WS, terceros, documentación, git, pruebas | [devdocs general/development/process/peer-review/index.md] |
| Integración | Semanal, equipo senior de HQ (lun-jue); pruebas semanales; producción los jueves | [devdocs general/development/process.md] |
| Deprecación | 3 etapas; nota de cambio obligatoria | [[moodle-profundo-notas-version-5x-roadmap]] |
| Política de commits | Mensaje con MDL; ramas `MDL-12345-405_nombre`; un commit por rama estable | [devdocs process.md "Fixing a bug"] |
| Cambios de calificaciones | Proceso especial "gradebook-calculation-changes" | [devdocs general/development/process/gradebook-calculation-changes.md] |

## 13. Discrepancias entre la documentación y el código (resumen)

| Documentación | Realidad en 5.0.11 | Efecto |
|---|---|---|
| "Se inyectan dependencias" | Casi todo el código legado sigue con `global $DB, $USER`; DI es opcional y `\core\di::get()` se usa como localizador | La arquitectura es **híbrida**; no copiar el patrón global |
| Guía REST: scopes, ETag, Idempotency-Key | No existen en 5.0.11 (scopes llegan en 5.3) | La guía es objetivo, no estado |
| Hooks "sustituyen" callbacks | Conviven ambos (19 `db/hooks.php`, callbacks legacy en `lib.php`) | Doble vía de extensión durante años |
| Tabla de plugin types | Desactualizada | Usar `components.json` |
| `public/` | No existe hasta 5.1 | Los scripts de despliegue 5.0 y 5.1+ difieren |
| Documentación de plugins en el Directorio | Sustituido por el Marketplace (el instalador usa `marketplace.moodle.com`) | [código `admin/tool/installaddon/classes/installer.php`] |

## Lecciones para la nueva plataforma

1. **Replicar la regla de comunicación entre componentes** (solo core, uno mismo, dependencias declaradas) con ArchUnit y puertos publicados; es lo que más protege de la entropía en un monolito modular.
2. **Declarar todo lo extensible en ficheros de metadatos** (permisos, tareas, eventos, hooks, servicios) en vez de convenciones de nombre: evita lo que Moodle sufre con callbacks `lib.php`.
3. **Nacer con la guía REST de Moodle** (recursos, ISO-8601, RFC 9457, paginación, ETag, Idempotency-Key, scopes) y publicar un OpenAPI como contrato.
4. **Reloj y DI desde el día 1**; evitar `global` y `time()` (Moodle los necesitó para poder probar el tiempo).
5. **La Privacy API como interfaz obligatoria de cada módulo** (6 operaciones) con pruebas automáticas de "exportar y borrar" por módulo.
6. **Hooks con prefijos `before_/after_` y política escrita**, y eventos solo de lectura; separar "notificar" de "modificar".
7. **Aprender del coste de tener dos mundos** (YUI/AMD/ESM/React; callbacks/hooks; WS RPC/REST): en la nueva plataforma, una sola forma por capa y una política de retirada del camino viejo.
8. **Documentación como código con versiones** (devdocs versionada por rama y con "Since version X"): publicar nuestros contratos con la misma disciplina.
9. **Desconfiar de la documentación sin versión**: marcar cada API con `since`/`deprecatedIn`.

## Rutas clave

Base: `/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/`.

| Ruta | Tema |
|---|---|
| `devdocs_src/docs/apis.md` | Índice de APIs |
| `devdocs_src/docs/apis/core/{di,clock,hooks,dml,reportbuilder,deprecation}/` | DI, reloj, hooks, DML, informes, deprecación |
| `devdocs_src/docs/apis/subsystems/{routing,external,privacy,task,ai,sms,form,output,muc}/` | Subsistemas |
| `devdocs_src/docs/apis/plugintypes/index.md`, `docs/apis/commonfiles/`, `docs/apis/_files/` | Tipos de plugin y ficheros comunes |
| `devdocs_src/docs/guides/{testing,javascript,frontend,templates,upgrade,rest,restructure,composer}/` | Guías |
| `devdocs_src/general/development/policies/` | Estilo, seguridad, deprecación, comunicación entre componentes |
| `devdocs_src/general/development/process.md`, `process/peer-review/` | Proceso y revisión |
| `devdocs_src/general/development/tools/{phpunit,behat,gha.md,cibot.md}` | Herramientas |
| `src/moodle/lib/components.json`, `lib/classes/di.php`, `lib/classes/router/`, `lib/classes/hook/` | Contraste en código |
| `src/moodle/.github/workflows/push.yml`, `.upgradenotes/`, `.grunt/upgradenotes.mjs` | CI y notas de cambio |
