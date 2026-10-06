---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, docker, ci, testing, calidad, devops]
---

# Entorno de desarrollo (moodle-docker) y CI de plugins (moodle-plugin-ci): y cómo replicar el modelo de calidad

Parte del mapa [[moodle-00-mapa]]. Se apoya en [[moodle-profundo-pruebas-calidad]] (qué hay dentro del core), [[moodle-laboratorio-ejecucion-real]] y [[moodle-prueba-carga-capacidad]] (nuestro laboratorio real), y se complementa con [[moodle-profundo-guia-desarrollo-arquitectura-oficial]], [[moodle-profundo-notas-version-5x-roadmap]], [[moodle-operacion-despliegue]], [[0006-presupuesto-rendimiento]] y [[0009-oraculo-casos-dorados]].

> [!info] Fuentes y grado de certeza
> - **[moodle-docker ruta]**: clon de `github.com/moodlehq/moodle-docker` (commit `f4c2324d`, 2026-07-30) en `moodle_docker_src/`.
> - **[plugin-ci ruta]**: clon de `github.com/moodlehq/moodle-plugin-ci` (commit `9276f968`, 2026-08-06; serie 4.5.x, última 4.5.11) en `plugin_ci_src/`.
> - **[devdocs ruta]**: `devdocs_src/` (commit `8c7b3847`, 2026-10-06).
> - **[código]**: árbol 5.0.11. **[no verificado]**: lo que depende de repositorios no clonados (imágenes `moodlehq/moodle-php-apache`, `moodle-local_ci`, `moodle-cs`) o de ejecuciones reales. **No se ejecutó nada** (sin Docker en este entorno; solo lectura).

## 1. moodle-docker: el entorno de desarrollo y pruebas

### 1.1 Qué es

Un conjunto de **ficheros Docker Compose** y un envoltorio (`bin/moodle-docker-compose`) que levantan un Moodle en cualquier combinación de PHP y base de datos para **desarrollar y probar** (no para producción). Objetivo declarado: "enfoque de cero configuración" [moodle-docker README.md]. Es la forma oficial de reproducir el entorno del CI de HQ [devdocs general/development/tools/behat/running.md "Quick setup and testing using moodle-docker"].

### 1.2 Servicios

| Servicio | Imagen | Función | Fichero |
|---|---|---|---|
| `webserver` | `moodlehq/moodle-php-apache:<PHP>` | Apache + PHP con **todas** las extensiones; monta el código en `/var/www/html`; variables `MOODLE_DOCKER_*` | `base.yml` |
| `db` | `postgres:17` (defecto), `mariadb:11.4`, `mysql:8.0`, `moodlehq/moodle-db-mssql`, `moodlehq/moodle-db-oracle` | Base de datos elegida por `MOODLE_DOCKER_DB`; usuario `moodle`, clave `m@0dl3ing` | `db.<motor>.yml` |
| `selenium` | `selenium/standalone-firefox` o `-chrome` (etiqueta `MOODLE_DOCKER_BROWSER_TAG`) | Navegador para Behat; monta el código en solo lectura; VNC opcional (puerto 5900, clave `secret`) | `base.yml`, `selenium.chrome.yml`, `selenium.debug.yml` |
| `exttests` | `moodlehq/moodle-exttests` | Servidor HTTP de pruebas para tests que llaman por `curl` (sin internet) | `base.yml` |
| `mailpit` | `axllent/mailpit:v1.10` | Servidor SMTP "sumidero" + interfaz web en `http://localhost:8000/_/mail` | `service.mail.yml` |
| `mlbackendpython` | `moodlehq/moodle-mlbackend-python` | Backend de aprendizaje automático (analytics) | `mlbackend.yml` |
| `bbbmock`, `matrixmock` | `moodlehq/bigbluebutton_mock`, `moodlehq/matrixsynapse_mock` | *Mocks* de BigBlueButton y Matrix, con clave derivada de `sha1(wwwroot)` | `bbb-mock.yml`, `matrix-mock.yml` |
| `memcached0/1`, `mongo`, `redis`, `solr`, `ldap` | imágenes públicas | "Servicios externos" para tests de caché, sesión, búsqueda y LDAP (`MOODLE_DOCKER_PHPUNIT_EXTERNAL_SERVICES`) | `phpunit-external-services.yml` |
| `moodleapp` | `moodlehq/moodleapp:<versión>` | App móvil para Behat de la app (`@app`) con el plugin `local_moodleappbehat` | `moodle-app.yml`, `moodle-app-dev.yml` |

Fuente de la tabla: [moodle-docker base.yml, db.*.yml, service.mail.yml, mlbackend.yml, bbb-mock.yml, matrix-mock.yml, phpunit-external-services.yml, README.md].

### 1.3 Comandos

| Comando | Qué hace |
|---|---|
| `bin/moodle-docker-compose up -d` / `down` / `stop` / `start` | Ciclo de vida (envoltorio de `docker compose` con la lista de `-f` calculada según variables) |
| `bin/moodle-docker-wait-for-db` / `-wait-for-app` | Esperas activas (imprescindibles con mssql/oracle) |
| `... exec webserver php admin/cli/install_database.php --agree-license ...` | Instalación para pruebas manuales (admin `admin`, clave a elegir) |
| `... exec webserver php admin/tool/phpunit/cli/init.php` | Inicializa PHPUnit (prefijo `t_`, dataroot `/var/www/phpunitdata`) |
| `... exec webserver vendor/bin/phpunit <fichero>` | Ejecuta pruebas; con cobertura: `php -d pcov.enabled=1 ... --configuration reportbuilder --coverage-text` tras `util.php --buildcomponentconfigs` |
| `... exec webserver php admin/tool/behat/cli/init.php` y `... exec -u www-data webserver php admin/tool/behat/cli/run.php --tags=@auth_manual` | Behat (prefijo `b_`, volcados de fallos en `http://localhost:8000/_/faildumps/`) |

El script `tests/behat-setup.sh` ya detecta `public/` (5.1+) y usa `public/admin/tool/behat/cli` [moodle-docker tests/behat-setup.sh]. El README, en cambio, sigue mostrando rutas sin `public/` y salidas de PHPUnit 9.5: **documentación atrasada** [moodle-docker README.md].

### 1.4 Perfiles de base de datos, PHP y navegador

| Variable | Valores | Defecto | Notas |
|---|---|---|---|
| `MOODLE_DOCKER_DB` (obligatoria) | `pgsql`, `mariadb`, `mysql`, `mssql`, `oracle` | - | Oracle solo para ramas que aún lo soportaban (Moodle 5.0 lo eliminó) |
| `MOODLE_DOCKER_DB_VERSION` | etiqueta Docker | mysql 8.0, **pgsql 17**, mariadb 11.4, mssql 2017-latest, oracle 21 | Existen ficheros específicos `db.mysql.5.7.yml`, `db.mysql.5.6.yml` para versiones antiguas |
| `MOODLE_DOCKER_PHP_VERSION` | 8.4 ... 5.6 | **8.3** | |
| `MOODLE_DOCKER_BROWSER` | `firefox`, `chrome`, o `firefox:<etiqueta>` | `firefox:4` (Selenium 4) | Cambiarlo obliga a recrear contenedores |
| `MOODLE_DOCKER_WEB_HOST` / `_PORT` | host / `127.0.0.1:8000` | `localhost` / 8000 | Varias instancias a la vez con `COMPOSE_PROJECT_NAME` + otro puerto |
| `MOODLE_DOCKER_DB_PORT` | `[ip:]puerto` | sin publicar | Para conectar un cliente SQL |
| `MOODLE_DOCKER_PHPUNIT_EXTERNAL_SERVICES`, `_BBB_MOCK`, `_MATRIX_MOCK`, `_MLBACKEND` | cualquier valor | no definidas | Activan servicios extra |
| `MOODLE_DOCKER_BEHAT_FAILDUMP` | ruta | no definida | Para recoger volcados en lote |
| `MOODLE_DOCKER_TIMEOUT_FACTOR` | entero | 1 | Multiplica los *timeouts* de Behat |
| `MOODLE_DOCKER_APP_PATH`/`_APP_VERSION`, `MOODLE_DOCKER_SELENIUM_VNC_PORT` | - | - | App móvil y VNC |

Personalización: un `local.yml` se añade automáticamente (p. ej., Adminer) [moodle-docker README.md "Local customisations"]. XDebug no viene incluido; se instala con `pecl` en caliente.

### 1.5 `config.docker-template.php`: el "perfil de desarrollo"

Se copia como `config.php` y activa: `debug = E_ALL` (DEBUG_DEVELOPER), `debugdisplay`, `perfdebug = 15`, `passwordpolicy = 0`, `cronclionly = 0`, `allowthemechangeonurl`, SMTP a `mailpit:1025`; **tres entornos aislados** (dataroot y prefijo) para uso normal (`m_`), PHPUnit (`t_`, `/var/www/phpunitdata`) y Behat (`b_`, `behat_wwwroot = http://webserver`); perfiles Behat que apuntan a `http://selenium:4444/wd/hub`; constantes `TEST_*` para Solr, Redis, Mongo, Memcached y LDAP; `PHPUNIT_LONGTEST = true`; y detección de Gitpod [moodle-docker config.docker-template.php]. Un único contenedor sirve las tres "personalidades" gracias al prefijo de tablas y a directorios de datos distintos.

### 1.6 CI propio de moodle-docker

Una matriz **ramas x PHP x BD x navegador**: `main` y `MOODLE_405_STABLE` ... `MOODLE_39_STABLE`, PHP mín. y máx. de cada rama, BD pgsql/mariadb/mssql/mysql/oracle; PHPUnit completo (`phpunit-full`) solo para `main` con PostgreSQL y el resto con el subconjunto `--filter core_dml_testcase` (prueba de DML en cada motor); Behat con Chrome y Firefox alternados [moodle-docker .github/workflows/ci.yml]. No contiene ramas 5.x aún: **[no verificado]** que el repositorio las haya añadido en otra rama.

### 1.7 Otras herramientas oficiales de entorno

| Herramienta | Qué hace | Fuente |
|---|---|---|
| **MDK** (Moodle Development Kit, Python) | "Instancias" de Moodle (carpeta + BD + motor), scripts para crear, actualizar, parchear y probar | [devdocs general/development/tools/mdk.md] |
| **Gitpod** | Entorno en la nube; `.gitpod.yml` y `setup-env.sh` (detecta `public/`); variables `MOODLE_REPOSITORY`, `MOODLE_BRANCH`, `DATAFILE` (generadores Behat) | [moodle-docker .gitpod/setup-env.sh; devdocs general/development/tools/gitpod.md] |
| **`tool_generator`** | Crear cursos/sitios de prueba, ejecutar generadores Behat y **planes JMeter** | [devdocs general/development/tools/generator.md] |
| **`moodle/seed` + Composer** (5.2) | Sitio reproducible por Composer, plugins por Packagist | [devdocs docs/guides/composer/index.md] |
| **Perfilado** | Guía de perfilado (`docs/guides/profiling`) y, en 5.2, integración OpenTelemetry (MDL-87045) | [devdocs docs/guides/profiling; releases/5.2.md] |

## 2. moodle-plugin-ci: el CI de plugins

### 2.1 Qué es y cómo se instala

Herramienta CLI (Symfony Console, PHAR) para ejecutar **tests y análisis estático de un plugin** en GitHub Actions (Travis quedó obsoleto en 4.5.8 y se retira en 5.0.0 de la herramienta). Fork mantenido oficialmente por Moodle HQ desde el original de Blackboard/Moodlerooms [plugin-ci README.md]. Instalación en el flujo: `composer create-project moodlehq/moodle-plugin-ci ci ^4` y luego `moodle-plugin-ci install --plugin ./plugin --db-host=127.0.0.1` [plugin-ci gha.dist.yml].

**Qué hace `install`** (instaladores en `src/Installer/`): (1) **clona Moodle** de la rama indicada (`MOODLE_BRANCH`), incluidos submódulos; (2) crea directorios (`moodledata`, `phpu_moodledata`, `behat_moodledata`, `behat_dump`) y `config.php` con prefijos de prueba; (3) crea la BD (pgsql, mariadb o mysql: **solo estos tres**); (4) instala el plugin y sus dependencias en el árbol de Moodle ordenadas por dependencias (`add-plugin` añade otros); (5) instala `vendor` y `node` (y la app móvil si `MOODLE_APP`); (6) inicializa PHPUnit y/o Behat y genera `phpunit.xml` del plugin con filtro de cobertura [plugin-ci src/Installer/{MoodleInstaller,PluginInstaller,VendorInstaller,TestSuiteInstaller}.php]. Usa `getPublicDirectory()` para soportar `public/` desde 4.5.8 [plugin-ci docs/CHANGELOG.md].

### 2.2 Qué comprueba cada paso

| Paso (comando) | Qué verifica | Falla cuando | Fuente |
|---|---|---|---|
| `phplint` | Sintaxis PHP de todos los ficheros | Cualquier error de análisis | [plugin-ci src/Command/PHPLintCommand.php] |
| `phpmd` | *PHP Mess Detector*: complejidad, código muerto | No bloquea en la plantilla oficial (`continue-on-error`) | [gha.dist.yml] |
| `phpcpd` | Duplicación de código | **Obsoleto** | [docs/Help.md] |
| `phpcs` (alias `codechecker`) | Estándar de código **moodle** (paquete `moodle-cs`, v3.7.0 en 4.5.10), con PHP_CodeSniffer | Errores; con `--max-warnings 0`, también avisos | [CodeCheckerCommand.php; CHANGELOG 4.5.10] |
| `phpdoc` | PHPDoc de ficheros, clases y funciones (comprobador de `moodle-local_ci`) | Con `--max-warnings 0` | [PHPDocCommand.php; Help.md] |
| `validate` | **Estructura del plugin** por tipo (ver §2.3) | Falta un fichero, función, cadena, capacidad, tabla o etiqueta Behat requerida | [src/PluginValidate/] |
| `savepoints` | `db/upgrade.php`: cada paso termina con `upgrade_plugin_savepoint` correcto (script `check_upgrade_savepoints.php` de `moodle-local_ci`) | Salida con `WARN` o `ERROR`; se salta si no hay `upgrade.php` | [SavePointsCommand.php] |
| `mustache` | HTML y JS de plantillas con **`vnu.jar`** (validador W3C, requiere Java); omite plantillas de la app móvil | Cualquier error del validador | [MustacheCommand.php] |
| `grunt` | Tareas `amd`, `yui`, `gherkinlint`, `stylelint` (esta última solo si hay `.css/.scss`); además comprueba que Grunt **no deja cambios** (el `build` commiteado coincide con la fuente) | Lint con `--max-lint-warnings`; ficheros regenerados distintos | [GruntCommand.php] |
| `phpunit` | Ejecuta las pruebas del plugin (suite generada en `phpunit.xml`); opciones: `--filter`, `--testdox`, `--fail-on-warning`, `--fail-on-incomplete`, cobertura `pcov`/`xdebug`/`phpdbg` (en ese orden de preferencia), `--coverage-clover` | Fallos, avisos si `--fail-on-warning` | [PHPUnitCommand.php; docs/CodeCoverage.md] |
| `behat` | Escenarios Gherkin del plugin con Selenium; `--profile chrome`, `--suite` (tema), `--tags`, `--auto-rerun 2` (reintenta fallos dos veces), `--dump` (imprime volcados), `--scss-deprecations` | Escenarios fallidos tras reintentos | [BehatCommand.php; gha.dist.yml] |
| `parallel` | Ejecuta **todo** el conjunto en un solo comando | Cualquiera falla | [ParallelCommand.php] |
| `coveralls-upload` | Sube cobertura | - | [CoverallsUploadCommand.php] |
| `phpcbf` (`codefixer`) | Corrige automáticamente el estilo | - | [CodeFixerCommand.php] |
| `add-config`, `add-plugin` | Añade líneas a `config.php` y plugins dependientes | - | [docs/AddExtraConfig.md; AddExtraPlugins.md] |

Ignorar ficheros: variables `IGNORE_PATHS`, `IGNORE_NAMES`, `CODECHECKER_IGNORE_*`, `MUSTACHE_IGNORE_NAMES` (valores CSV, rutas literales o regex) y lo declarado en `thirdpartylibs.xml`; además, desde 4.5.11 se respeta `.moodle-plugin-ci.yml` en subdirectorios (subplugins) [plugin-ci docs/IgnoringFiles.md; CHANGELOG 4.5.11].

### 2.3 `validate`: los requisitos estructurales por tipo de plugin

Genéricos (cualquier plugin) [plugin-ci src/PluginValidate/Requirements/GenericRequirements.php]: existen `version.php` y `lang/en/<componente>.php`; la cadena `pluginname`; la función `xmldb_<componente>_upgrade` en `db/upgrade.php`; las tablas de `db/install.xml` con prefijo del componente; etiquetas Behat `@<tipo>` y `@<componente>`. Existen clases específicas para **auth, block, dataformat, filter, format, module, question (qtype), repository y theme**. Ejemplo de **módulo de actividad** [ModuleRequirements.php]: `lib.php` con `<mod>_add_instance` y `<mod>_update_instance`, `mod_form.php`, `view.php`, `index.php`, `db/install.xml`, `db/access.php`, cadenas `modulename|pluginname` y `<mod>:addinstance`, y la capacidad `mod/<mod>:addinstance`. Es la versión **automatizada** de la lista de bloqueadores de aprobación del Directorio (ver [[moodle-profundo-politicas-plugins-licencias]]).

### 2.4 Plantilla de GitHub Actions (resumen de `gha.dist.yml`)

1. Matriz: `php` (8.1, 8.2, 8.3) x `moodle-branch` (`MOODLE_405_STABLE`) x `database` (pgsql, mariadb); servicios `postgres:17` y `mariadb:11` con *healthchecks*.
2. `actions/checkout` del plugin en `./plugin`; `shivammathur/setup-php` con `max_input_vars=5000`, `opcache.enable_cli=1`.
3. `composer create-project ... moodle-plugin-ci ^4` y `locale-gen en_AU.UTF-8` (los tests de Moodle exigen la configuración regional `en_AU`).
4. `install`, y luego los pasos **todos con `if: !cancelled()`** para que un fallo no oculte los demás: `phplint`, `phpmd` (no bloquea), `phpcs --max-warnings 0`, `phpdoc --max-warnings 0`, `validate`, `savepoints`, `mustache`, `grunt --max-lint-warnings 0`, `phpunit --fail-on-warning`, `behat --profile chrome --scss-deprecations`.
5. En fallo de Behat se sube `behat_dump` como artefacto (7 días).

Cada versión de Moodle sube el mínimo de base de datos y el CHANGELOG lo refleja como "ACTION SUGGESTED": Postgres 15 (Moodle 5.1) -> 16 (5.2) -> 17 (5.3) y MariaDB 11 (5.3) [plugin-ci docs/CHANGELOG.md].

## 3. El CI del propio Moodle

| Capa | Qué | Fuente |
|---|---|---|
| CI canónico | **Jenkins** (`ci.moodle.org`); GitHub Actions solo "aviso temprano" para quien empuja ramas | [devdocs general/development/tools/gha.md] |
| `push.yml` (Actions) | Job 1: `npm install`, `npx grunt` y **fallar si hay cambios sin commitear**; Job 2: PHPUnit con Redis y `moodle-exttests`, PostgreSQL 14 o MySQL, PHP 8.2 y 8.4 | [código `.github/workflows/push.yml`] |
| `onebyone.yml`, `windows.yml`, `web-installer-test.yml` | Cada test aislado; Windows; instalador web | [código `.github/workflows/`] |
| CiBot | Revisa estilo y mensajes de commit **solo en las líneas del parche**, cada 20 min para incidencias con la etiqueta `cime` o en revisión | [devdocs general/development/tools/cibot.md] |
| Integración + QA | Revisión semanal; pruebas manuales por voluntarios el último mes (lista MDLQA-1) | [devdocs general/development/process.md] |
| Behat en Actions | **No** está en el core (ver [[moodle-profundo-pruebas-calidad]]); sí en Jenkins y en moodle-docker | [código; moodle-docker ci.yml] |

## 4. Cómo replicar este modelo de calidad en la nueva plataforma (Spring Boot + PostgreSQL + Next.js)

### 4.1 Mapa de equivalencias

| Compuerta de Moodle | Equivalente propuesto | Herramienta | Criterio de fallo |
|---|---|---|---|
| `phplint` | Compilar con `-Xlint:all -Werror`; `tsc --noEmit` | javac, TypeScript | Cualquier aviso |
| `phpcs` + `phpmd` | Estilo y análisis estático | Spotless/Checkstyle, Error Prone, SpotBugs, PMD; ESLint + Prettier | 0 errores; avisos en rastreo |
| `phpdoc` | Javadoc en API pública del módulo; TSDoc en SDK | Checkstyle `JavadocMethod`, `eslint-plugin-jsdoc` | Solo en puertos públicos |
| `validate` (estructura de plugin) | Reglas de **arquitectura** y de contrato de módulo | **ArchUnit** (dependencias entre módulos: solo core, uno mismo, declaradas), Spring Modulith `verify()` | Cualquier dependencia no declarada |
| `savepoints` (upgrades) | Validación de migraciones | Flyway/Liquibase: checksums, prohibido editar migración aplicada, ids correlativos; prueba de migración "vacío -> última" y "versión anterior -> última" | Migración alterada o fallida |
| `mustache` | Lint de plantillas de correo y de componentes | ESLint `jsx-a11y`, `html-validate`/vnu para HTML de correos | Error de accesibilidad |
| `grunt` (`build` commiteado) | Artefactos generados deben estar al día | OpenAPI + cliente TypeScript generado; `git diff --exit-code` tras `npm run generate` | Diferencias |
| `phpunit` | Pruebas de integración con BD real | JUnit 5 + **Testcontainers** (`postgres:N` y `N-1`), `@SpringBootTest`/`@DataJpaTest`/`@JdbcTest`, Awaitility | Cualquier fallo; avisos como fallo |
| Generadores de datos (`tests/generator`) | *Builders* de datos de prueba por módulo | Fábricas (`CourseFactory`, `UserFactory`...) y `Instancio`/Datafaker; escenarios en SQL/JSON | - |
| `resetAfterTest` | Aislamiento por transacción o por esquema | `@Transactional` + `@Rollback`; o plantilla de BD (`CREATE DATABASE ... TEMPLATE`) por clase | - |
| Behat (E2E) | E2E de flujos por rol | **Playwright** (Chromium + Firefox + WebKit), trazas y vídeo en fallo (equivalente al *faildump*) | Escenarios fallidos tras 1 reintento |
| `--auto-rerun 2` | Reintentos acotados y reporte de *flaky* | Playwright `retries: 1`, etiqueta `@flaky` con límite | Tasa de flaky > umbral |
| `exttests` (servidor externo) | Dobles de servicios externos | **WireMock** o MockServer en contenedor; Mailpit para correo; mock de IdP OIDC (Keycloak en contenedor) | - |
| Mocks BBB/Matrix | Dobles LTI/IA/SMS/pagos | Contratos con WireMock + pruebas de contrato | - |
| Matriz BD (pg, mariadb, mssql...) | Matriz de **PostgreSQL N y N-1** (y de Java LTS) | GitHub Actions `strategy.matrix` | Fallo en cualquiera |
| `core_dml_testcase` en cada motor | Pruebas de repositorio/consultas críticas con plan de ejecución | Testcontainers + `EXPLAIN` en pruebas; `pg_stat_statements` en pruebas de carga | Regresión de plan/latencia |
| CiBot (solo líneas del parche) | Revisión automática en PR sobre el diff | reviewdog, Danger, Sonar "new code" | Deuda nueva |
| Notas de cambio de API | Changelog por módulo a partir de ficheros | Changesets / `towncrier` / conventional commits | PR sin nota si toca API pública |
| Revisión por pares (17 puntos) | Plantilla de PR con la misma lista | `PULL_REQUEST_TEMPLATE.md` | Checklist incompleta |
| Deprecación en 3 etapas | `@Deprecated(since, forRemoval)` + anotación propia con `removeIn` | ArchUnit/`errorprone` que prohíbe uso de `forRemoval` en código propio | Uso de API retirada |
| Pruebas de privacidad | "Exportar y borrar" por módulo | Contrato JUnit parametrizado sobre todos los `PersonalDataProvider` | Módulo sin implementación |
| Licencias de terceros (`thirdpartylibs.xml`) | SBOM y política de licencias | CycloneDX + `license-maven-plugin` / `license-checker` | Licencia no permitida |
| Rendimiento (planes JMeter de `tool_generator`) | Escenarios de carga reproducibles | k6 (ya usado en [[moodle-prueba-carga-capacidad]]) con datos sembrados | Presupuesto de [[0006-presupuesto-rendimiento]] |

### 4.2 Contract tests (el equivalente moderno a "WS externos compatibles")

- **Contrato OpenAPI como artefacto versionado**; en cada PR comparar con la versión anterior (`oasdiff` o `openapi-diff`) y **fallar si hay cambio incompatible** salvo en versión mayor (regla del "superconjunto" de la guía REST de Moodle [devdocs docs/guides/rest/style.md §16]).
- **Pruebas de contrato del cliente** (Pact o Spring Cloud Contract): el SDK TypeScript y la futura app móvil verifican sus expectativas contra el servidor; Moodle mantuvo funciones antiguas (p. ej. `mod_quiz_get_user_attempts`) para no romper la app [[moodle-profundo-historia-4x-a-5x]].
- **Casos dorados** ([[0009-oraculo-casos-dorados]]): datos de entrada y salida de calificación contrastados con Moodle; se ejecutan en el mismo job que JUnit.
- **Pruebas de actualización "LTS a LTS"**: base de datos restaurada de la versión anterior + Flyway hasta la actual + humo de la API (equivalente al requisito "una LTS exige la LTS previa").

### 4.3 Entorno local reproducible (equivalente a moodle-docker)

```yaml
# compose.yaml (esquema; adaptar)
services:
  db:        { image: "postgres:17", environment: { POSTGRES_DB: lms, POSTGRES_USER: lms, POSTGRES_PASSWORD: lms } }
  api:       { build: ./backend, depends_on: [db, mailpit, wiremock], environment: { SPRING_PROFILES_ACTIVE: dev } }
  web:       { build: ./frontend, depends_on: [api], ports: ["3000:3000"] }
  mailpit:   { image: "axllent/mailpit", ports: ["8025:8025"] }          # = mailpit de moodle-docker
  wiremock:  { image: "wiremock/wiremock" }                                # = exttests
  keycloak:  { image: "quay.io/keycloak/keycloak", profiles: ["sso"] }     # = perfiles/servicios opcionales
  playwright:{ image: "mcr.microsoft.com/playwright", profiles: ["e2e"] }  # = selenium
```

Variables análogas a `MOODLE_DOCKER_*`: `LMS_DB_VERSION` (17 por defecto), `LMS_JAVA_VERSION`, `LMS_BROWSER`, `LMS_TIMEOUT_FACTOR`. Perfiles Compose en vez de ficheros `-f` apilados. Tres "personalidades" (dev, test, e2e) con esquemas separados, como los prefijos `m_/t_/b_`.

### 4.4 Pipeline de referencia

| Etapa | Contenido | Duración objetivo |
|---|---|---|
| 1. Rápida (en cada commit) | compilar con `-Werror`, Spotless, ESLint, `tsc`, ArchUnit, pruebas unitarias | < 5 min |
| 2. Integración | JUnit + Testcontainers (PG N), pruebas de migración, OpenAPI diff, generación de cliente + `git diff --exit-code` | < 15 min |
| 3. Matriz | PostgreSQL N-1 y N, Java LTS actual, Chromium/Firefox | < 25 min |
| 4. E2E | Playwright por rol (estudiante, docente, administrador) sobre compose | < 20 min |
| 5. Nocturna | carga k6, SBOM + licencias, *mutation testing*, prueba de actualización LTS-a-LTS, pruebas de privacidad | < 2 h |
| 6. Pre-versión | congelación de código, QA manual guiado (lista tipo MDLQA) y candidato a versión | 1 semana |

Regla importante tomada de Moodle: **nunca saltarse un paso porque otro falló** (`if: !cancelled()`), para ver todos los problemas en una sola ejecución.

## Lecciones para la nueva plataforma

1. **Un solo comando levanta un entorno completo** con BD, correo-sumidero, dobles de servicios externos y navegador; tres entornos aislados (dev, test, e2e) en el mismo contenedor mediante prefijos/esquemas.
2. **La estructura del módulo se valida automáticamente** (`validate`): en la nueva plataforma, con ArchUnit y un contrato de módulo; así se protege la regla de comunicación entre componentes.
3. **Las migraciones se prueban como código** (`savepoints`): checksums, idempotencia y camino "versión anterior -> actual".
4. **Los artefactos generados se commitean y se verifican** (`grunt` + "cambios sin commitear"); aplicar a OpenAPI/SDK.
5. **Matriz mínima útil**: PostgreSQL N y N-1; Moodle cuesta mantener 5 motores y acabó eliminando Oracle y SQLite.
6. **Contratos y compatibilidad con clientes antiguos** como prueba automática, no como promesa.
7. **CI con "solo el diff"** para bajar la barrera (CiBot) y listas de revisión explícitas (17 puntos).
8. **Evaluar tiempos**: el Behat de Moodle es lento (minutos por escenario, ver [[moodle-profundo-pruebas-calidad]]); presupuestar E2E con parsimonia y paralelizar.

## Rutas clave

Base: `/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/`.

| Ruta | Contenido |
|---|---|
| `moodle_docker_src/README.md`, `base.yml`, `db.*.yml`, `selenium.*.yml`, `service.mail.yml`, `mlbackend.yml`, `*-mock.yml`, `phpunit-external-services.yml` | Servicios y variables |
| `moodle_docker_src/bin/moodle-docker-compose`, `bin/moodle-docker-wait-for-db` | Envoltorio y esperas |
| `moodle_docker_src/config.docker-template.php` | `config.php` de desarrollo |
| `moodle_docker_src/tests/*.sh`, `.github/workflows/ci.yml`, `.gitpod/` | Pruebas del entorno y Gitpod |
| `plugin_ci_src/src/Command/*.php` | Comandos (`PHPUnitCommand`, `BehatCommand`, `GruntCommand`, `SavePointsCommand`, `MustacheCommand`...) |
| `plugin_ci_src/src/PluginValidate/Requirements/*.php` | Requisitos de `validate` por tipo |
| `plugin_ci_src/src/Installer/*.php` | Qué instala `install` |
| `plugin_ci_src/gha.dist.yml`, `docs/GHAFileExplained.md`, `docs/CLI.md`, `docs/CHANGELOG.md` | Plantilla, explicación, comandos, historial |
| `devdocs_src/general/development/tools/{gha.md,cibot.md,mdk.md,generator.md,phpunit,behat}` | Herramientas oficiales |
| `src/moodle/.github/workflows/push.yml`, `phpunit.xml.dist`, `Gruntfile.js` | CI del core |
