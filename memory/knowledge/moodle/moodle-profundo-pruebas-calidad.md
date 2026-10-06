---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, calidad, testing, phpunit, behat, ci]
---

# Moodle 5.0 en profundidad - Pruebas, calidad y política de deprecación

Parte del mapa [[moodle-00-mapa]]. Relacionadas: [[moodle-arquitectura-core]], [[moodle-profundo-historia-4x-a-5x]], [[moodle-profundo-contrato-app-movil-api]], [[moodle-profundo-ecosistema-plugins]], [[moodle-sintesis-nueva-plataforma]].

> [!info] Cómo leer esta nota
> Todo lo marcado **[código]** se verificó leyendo/contando sobre `5.0.11 (Build: 20261005)` (`version.php`, rama `500`). Los conteos son con `find`/`grep` (solo lectura) y son aproximados: cuentan métodos `public function test_*` y líneas `Scenario`, no casos expandidos por *data providers*. Lo marcado **[no verificado]** es conocimiento general que no se pudo contrastar: `moodledev.io` y `docs.moodle.org` están bloqueados por el proxy de salida de esta sesión.

## 1. Mapa de la "pirámide" de calidad en Moodle

| Capa | Herramienta | Dónde está configurado | Qué cubre |
|---|---|---|---|
| Unitarias/integración PHP | PHPUnit 11 (`composer.lock` 11.5.55; el "10.5" inicial salía de la URL del XSD en `phpunit.xml.dist`; corregido el 2026-10-06 con [[moodle-profundo-guia-desarrollo-arquitectura-oficial]]) | `phpunit.xml.dist` (363 líneas, 60 `<testsuite>`) | Lógica de servidor con BD real |
| Aceptación E2E | Behat + Mink + Gherkin | `behat.yml.dist` (stub; se genera por `admin/tool/behat`) | Flujos de UI con navegador (Selenium/Chrome) |
| JS | AMD con Babel + Grunt; **sin Jest** | `Gruntfile.js`, `.grunt/tasks/*`, `package.json` | Compilación `amd/src` a `amd/build`; no hay tests unitarios JS |
| Estilo PHP | PHP_CodeSniffer + `moodle-cs` | `phpcs.xml.dist` (3 líneas) | Coding style, phpdoc, compatibilidad PHP >= 8.2 |
| Estilo JS | ESLint 8 | `.eslintrc`, `.grunt/tasks/eslint.js` | JS estándar + JSDoc |
| Estilo CSS/SCSS | Stylelint 15 | `.stylelintrc`, `.grunt/tasks/stylelint.js` | SCSS del tema Boost |
| Gherkin | gherkin-lint | `.gherkin-lintrc`, `.grunt/tasks/gherkinlint.js` | Formato de los `.feature` |
| Notas de cambio | `grunt`/`npm run upgradenote` | `.grunt/upgradenotes.mjs`, `.upgradenotes/` | Changelog de API por incidencia |
| CI | GitHub Actions (solo "Core" y espejos) | `.github/workflows/*.yml` | Grunt + PHPUnit |

> [!warning] El CI de GitHub **no ejecuta Behat** [código]
> `grep -il behat .github/workflows/*` no devuelve nada. Los workflows son `push.yml` (Grunt + PHPUnit), `onebyone.yml` (cada test aislado), `windows.yml`, `web-installer-test.yml` y `close-pull-requests.yml`. El README del repo aclara que GitHub es solo un espejo: los parches van por el tracker propio (`CONTRIBUTING.md`: "Please do not open pull requests via Github"). Behat y el resto de la matriz corren en la infraestructura del proyecto (Jenkins/CI interno) **[no verificado, documentación externa no accesible]**.

## 2. PHPUnit

### 2.1 Configuración (`phpunit.xml.dist`) [código]

- `bootstrap="lib/phpunit/bootstrap.php"`, `processIsolation="false"`, `backupGlobals="false"`: los tests comparten proceso, por eso cada test debe limpiar su estado (ver `resetAfterTest`).
- `failOnDeprecation="true"` y `failOnWarning="true"` (restaurado en 5.0.3, ver `lib/UPGRADING.md`): un `E_WARNING`/deprecación de PHP rompe el test.
- `beStrictAboutOutputDuringTests="true"`: un test que imprime algo falla.
- Extensión `core\tests\phpunit\moodle_extension`.
- Constantes opcionales: `PHPUNIT_LONGTEST` (tests lentos), `TEST_EXTERNAL_FILES_HTTP_URL` y el contenedor `moodlehq/moodle-exttests` (servidor HTTP de pruebas para tests de `curl`, usado en CI).
- **Suites declaradas a mano** ("All core suites need to be manually added here"): 60 `<testsuite>` con patrón `core_<x>_testsuite` -> `<dir>/tests` con `suffix="_test.php"`, excluyendo `tests/classes` y `tests/fixtures`. Los plugins se descubren automáticamente con `lib/testing/classes/tests_finder.php` (genera suites por componente).

### 2.2 Anatomía de un componente testeable [código]

Hay **442 directorios `tests/`** en el árbol. Estructura típica de un plugin (`mod/forum/tests/`):

| Ruta | Propósito |
|---|---|
| `tests/*_test.php` | Clases de test, namespace `\<componente>`; el nombre del archivo debe terminar en `_test.php` |
| `tests/generator/lib.php` | `mod_<x>_generator extends testing_module_generator` (fábrica de datos del plugin). Hay **75** en el árbol; 109 ficheros en `tests/generator/` |
| `tests/behat/*.feature` | Escenarios Gherkin |
| `tests/behat/behat_<componente>.php` | Contexto Behat con steps propios (106 ficheros `behat_*.php` en `tests/behat`) |
| `tests/fixtures/` | Datos de apoyo (ficheros, XML de backup, CSV) |
| `tests/classes/` | Clases auxiliares autocargables en `\<componente>\tests\` (novedad 4.5: autoload de clases de test) |
| `tests/privacy/`, `tests/external/` | Convención para proveedores de privacidad y funciones externas |

### 2.3 Clases base y utilidades [código: `lib/phpunit/classes/`, `lib/testing/generator/`]

| Elemento | Archivo | Qué ofrece |
|---|---|---|
| `advanced_testcase` | `lib/phpunit/classes/advanced_testcase.php` | Base normal para tests con BD. `resetAfterTest()` (marca que el test modifica BD/`$CFG`/FS y debe revertirse; si no se llama, modificar BD lanza error), `preventResetByRollback()`, `setUser()`, `setAdminUser()`, `setTimezone()`, `getDataGenerator()`, `redirectMessages()/redirectEmails()/redirectEvents()` (sinks: `message_sink`, `phpmailer_sink`, `event_sink`), `assertDebuggingCalled()`, `mock_clock_with_frozen()`/`mock_clock_with_incrementing()` |
| `basic_testcase` | idem | Para tests sin BD |
| `database_driver_testcase` | idem | Tests de la capa DML/DDL contra el driver real |
| `restore_date_testcase` | idem | Verifica fechas relativas en backup/restore |
| `core\tests\...\externallib_testcase` | `lib/external/` (desde 5.0.3 sustituye a `externallib_advanced_testcase`) | Tests de funciones externas |
| `testing_data_generator` | `lib/testing/generator/data_generator.php` | `create_user`, `create_course`, `create_category`, `create_module`, `create_and_enrol`, `create_group`, `create_role`, `create_grade_item`, `create_custom_field`, `create_lti_tool`, `create_event`... (~40 métodos `create_*`) |
| `core\clock` / `frozen_clock` / `incrementing_clock` | `lib/testing/classes/` | Reloj inyectable (PSR-20) para tests deterministas |
| `nasty_strings` | `lib/testing/classes/nasty_strings.php` | Cadenas hostiles para tests de escape/XSS |

> [!tip] Mecanismo de aislamiento
> Moodle no recrea la BD por test. Con `resetAfterTest(true)`, al terminar el test se **revierten** las tablas modificadas (`util::reset_all_data()` en `lib/phpunit/classes/util.php`; el mecanismo exacto TRUNCATE/rollback no se leyó en detalle, [no verificado]) y se restauran `$CFG`, `$USER`, caches y ficheros. Un test que toca BD sin pedirlo falla con "Test is not allowed to modify database". Es un patrón caro pero simple.

### 2.4 Volumen de tests PHPUnit (conteo propio) [código]

Total: **1.997 ficheros `*_test.php`** bajo `tests/` y **~13.226 métodos `test_*`** (sin contar los casos generados por `@dataProvider`, que multiplican el total real).

| Componente | Ficheros `_test.php` | | Componente | Ficheros `_test.php` |
|---|---:|---|---|---:|
| `lib` (núcleo) | 401 | | `mod` (todos) | 396 |
| `question` | 205 | | `admin` (tools/plugins) | 184 |
| `reportbuilder` | 99 | | `enrol` | 61 |
| `course` | 60 | | `backup` | 54 |
| `grade` | 53 | | `ai` | 31 |
| `blocks` | 30 | | `calendar` | 29 |
| `user` | 27 | | `privacy` | 24 |
| `repository` | 23 | | `message` | 22 |

Dentro de `mod/`, métodos `test_*` por actividad: quiz 599, forum 433, assign 378, workshop 204, bigbluebuttonbn 192, data 173, lti 146, lesson 118, feedback 98, wiki 86, glossary 77, h5pactivity 72.

> [!note] Lectura
> El 20% del código (quiz, forum, assign) concentra la mayor densidad de tests: son los dominios con más reglas de negocio (intentos, calificación, discusiones). Los tests de `lib/` (401 ficheros) cubren DML/DDL, cache, sesiones, ficheros y seguridad: la "infraestructura" tiene tanta cobertura como las actividades.

## 3. Behat (aceptación E2E)

### 3.1 Cifras [código, conteo propio]

| Métrica | Valor |
|---|---:|
| Ficheros `.feature` bajo `tests/behat` | **1.423** |
| Líneas `Scenario`/`Scenario Outline` | **~4.978** |
| Líneas con tag `@javascript` | ~2.093 (en ~1.091 ficheros con al menos un `@javascript`) |
| Contextos `behat_*.php` | 106 |

Features por área: `mod` 445, `question` 146, `admin` 137, `blocks` 121, `course` 94, `grade` 90, `lib` 55, `user` 35, `report` 30, `theme` 26. Escenarios: `mod` 1.444, `admin` 547, `course` 445, `blocks` 439, `question` 361, `grade` 321, `lib` 207, `user` 148.

Tags más usados: `@javascript`, `@mod`, `@core`, `@block`, `@tool`, `@qtype` (83), `@qbank` (37), `@accessibility` (35), `@report`, `@_file_upload` (24), `@editor` (19), `@enrol`.

> [!important] Dato clave
> Hay **~2,5 escenarios Behat por cada 1 fichero PHPUnit** y más de la mitad requieren navegador real (`@javascript`). Moodle compensa un frontend server-rendered + AMD/Mustache con muchísimas pruebas de UI; una plataforma con Next.js debe hacer lo mismo con Playwright/Cypress pero sobre un API estable.

### 3.2 Cómo funciona [código]

- `behat.yml.dist` es un **stub**: `suites.default` vacío, `base_url: http://localhost:8000`, extensión `Moodle\BehatExtension`. El `behat.yml` real lo genera `admin/tool/behat` (CLI `init`) con una suite por componente.
- **Contextos**: `lib/tests/behat/behat_general.php`, `behat_forms.php`, `behat_navigation.php`, `behat_permissions.php`, `behat_data_generators.php`, `behat_hooks.php`, `behat_email.php` (Mailpit desde 5.0), `behat_download.php`, `behat_accessibility.php` (axe), `behat_moodlenet.php`; más `behat_<componente>.php` en cada plugin.
- **Given vía generadores**: los `Background` usan steps `the following "users" exist:` / `"courses" exist:` / `"activities" exist:` / `"course enrolments" exist:` que llaman a los mismos `testing_data_generator` que PHPUnit (`behat_data_generators.php`). Nunca se crean datos por UI salvo que sea lo probado.
- **Aislamiento**: la BD de Behat es un sitio aparte (`behat_prefix`, `behat_dataroot`, `behat_wwwroot`) que se resetea por escenario (restaurando la foto o tablas modificadas).
- **Lint Gherkin**: `.gherkin-lintrc` obliga indentación fija, un nombre de feature único, escenarios con nombre, sin espacios finales (`no-dupe-feature-names`, `no-unnamed-scenarios`, `new-line-at-eof`...).
- Novedades 5.0: step `the email to ... should contain` (Mailpit), `the URL should match`, selector `toast_message`, `I set the focus on` (5.0.10), `ensure_element_[does_not_]exists` con contenedor.
- Gherkin 4.11 exige escapar `\` en `.feature` (breaking change de 5.0).

## 4. JavaScript, CSS y Grunt

- `package.json`: solo `devDependencies` (Babel 7, Grunt 1.6, ESLint 8 + `eslint-plugin-jsdoc`, Stylelint 15, Sass 1.58, rollup, jsdoc, gherkin-lint, hugo para la *component library*) y un script `upgradenote`. Node `>=22.11 <23` (`.nvmrc` = `lts/jod`).
- `Gruntfile.js` (267 líneas) solo registra la tarea `default` -> `startup`; el resto vive en `.grunt/tasks/`: `javascript.js` (Babel -> `amd/build/*.min.js` + sourcemaps), `eslint.js`, `stylelint.js`, `sass.js`, `gherkinlint.js`, `jsdoc.js`, `componentlibrary.js`, `ignorefiles.js`, `shifter.js` (YUI legado), `upgradablelibs.js`, `watch.js`.
- **El job "Grunt" de CI** corre `npx grunt` y luego `git diff --cached --exit-code`: **falla si los artefactos compilados (`amd/build`, CSS) no están commiteados y al día**. Moodle versiona el build JS en git.
- **No hay Jest/Karma/Mocha** en el repositorio: los 843 ficheros `amd/src/*.js` no tienen tests unitarios JS; su cobertura es indirecta vía Behat `@javascript`. (`find -name '*.test.js'` = 0.)
- **PHPCS**: `phpcs.xml.dist` solo referencia el ruleset `moodle` (paquete `moodlehq/moodle-cs`, no instalado en este árbol) y `testVersion 8.2-`. Las reglas concretas (nombres en snake_case, 4 espacios, phpdoc obligatorio con `@package`, `@copyright`, `@license`, cabecera GPL) **no se pudieron leer aquí** [no verificado]; el estilo se deduce de cualquier fichero: cabecera GPL, `defined('MOODLE_INTERNAL') || die();` en ficheros legacy, phpdoc en cada clase/función con `@param/@return`.

## 5. Documentación de API y política de deprecación

### 5.1 `.upgradenotes` y `UPGRADING.md` [código]

- En desarrollo, cada incidencia aporta un fichero YAML en `.upgradenotes/` (en esta rama `.upgradenotes` solo tiene `.gitkeep`: los de 5.0.x ya se consolidaron). Se crea con `npm run upgradenote` (`.grunt/upgradenotes.mjs create`; desde 5.0.7 infiere el nº de issue de la rama git).
- Tipos de nota (`.grunt/notes/src/noteTypes.mjs`): `added`, `changed`, `deprecated`, `removed`, `fixed` (formato *Keep a Changelog*).
- Al publicar una versión, `generate.mjs` agrega todo en `UPGRADING.md` por componente (2.873 líneas en el raíz, más **89 `UPGRADING.md` por componente**, p. ej. `lib/`, `mod/quiz/`, `ai/`, `sms/`, y 122 `upgrade.txt` legados). Cada entrada enlaza a `MDL-xxxxx` en el tracker.

### 5.2 Mecanismo de deprecación moderno (4.5 -> 5.0) [código]

```php
#[\core\attribute\deprecated('core_component::get_core_subsystems', since: '4.5', mdl: 'MDL-82287')]
function get_core_subsystems($fullpaths = false) {
    \core\deprecation::emit_deprecation(__FUNCTION__);
    ...
}
```

- Atributo PHP 8 `\core\attribute\deprecated` (clases en `lib/classes/attribute/`: `deprecated`, `deprecated_with_reference`, `label`, `tags`, `hook\*`) + `\core\deprecation::emit_deprecation()` (`lib/classes/deprecation.php`), que usa reflexión para leer el atributo y emitir `debugging()` con el reemplazo; si falta el atributo lanza debugging ("no deprecation notice found"). **110 ficheros** ya usan el atributo.
- Convención por fases: "initial deprecation" (sigue funcionando + debugging), "final deprecation" (lanza excepción) y "removal" (se borra) en versiones posteriores; Moodle suele mantener 2+ ramas LTS. El `UPGRADING.md` de 5.0 anuncia *deprecaciones con plazo explícito*: "All course editing YUI modules are now deprecated ... must migrate before 6.0".
- Los hooks también soportan `#[\core\attribute\hook\replaces_callbacks]` y `deprecated_callback_replacement` para migrar callbacks `lib.php` a `\core\hook\*` ([[moodle-eventos-hooks-tareas-cache]]).
- Los ficheros `lib/deprecatedlib.php` y similares siguen existiendo con funciones antiguas que ahora llaman a `emit_deprecation`.

## 6. Qué mide la calidad en el flujo de contribución

| Etapa | Evidencia [código/doc del repo] |
|---|---|
| Incidencia obligatoria en tracker | `CONTRIBUTING.md` |
| Rama pública + revisión por pares + integración + testing + lanzamiento **semanal** | `CONTRIBUTING.md` |
| Nuevas funciones solo en `main`; correcciones se retroportan a ramas estables | `CONTRIBUTING.md` |
| Plugins: repositorio público + revisión antes de publicarse en el Directorio | `CONTRIBUTING.md`, ver [[moodle-profundo-ecosistema-plugins]] |
| Seguridad: divulgación responsable, `security.txt`, `.github/SECURITY.md` | raíz |
| Matriz CI | PHP 8.2 con MySQL (versión mínima) y PHP 8.4 con PostgreSQL 14; servicios `redis`, `postgres:14`, `moodlehq/moodle-exttests` (`push.yml`) |
| Entorno soportado | `admin/environment.xml` 5.0: PHP >= 8.2, MariaDB 10.11, MySQL 8.4, PostgreSQL 14, MSSQL 14 (**Oracle eliminado en 5.0**) |

## Lecciones para la nueva plataforma

1. **Plan de pruebas por capas** (traducción del modelo Moodle):
   - *Unitarias de dominio* (JUnit 5, sin Spring) para reglas puras: cálculo de notas, penalizaciones, restricciones de acceso, completado.
   - *Integración con **Testcontainers** (PostgreSQL real, igual que Moodle usa BD real y no mocks)*: repositorios, migraciones Flyway/Liquibase, consultas con JSON, bloqueos y transacciones. Moodle prueba `lib/dml` y `lib/ddl` contra cada motor; usar la misma versión de PostgreSQL que producción.
   - *Contract tests de API* (OpenAPI + Spring Cloud Contract/Pact o `springdoc` + validador de respuestas): Moodle protege su "contrato" con `external_api::validate_parameters/returns`. Aquí el esquema OpenAPI debe ser fuente de verdad y validar **también las respuestas** en test (el Router 5.0 de Moodle ya valida request/response contra OpenAPI: `lib/classes/router/response_validator.php`).
   - *E2E con Playwright* sobre Next.js con datos sembrados por API, no por UI (equivalente a los `the following "x" exist`).
   - *Golden tests* (ficheros "dorados" versionados) para: exportaciones (CSV/Excel de notas), render de informes, plantillas de correo, intercambio de cursos (backup/restore) y cálculo del libro de calificaciones con escenarios del `grade_*_test`. Moodle usa `fixtures/` equivalentes.
2. **Fábrica de datos común**: construir un `TestDataFactory` (builder por agregado: `aUser()`, `aCourse().withEnrolment(...)`) reutilizado por tests de servicio, de API y E2E. Es la pieza más valiosa de la infraestructura de Moodle (`data_generator.php` + `tests/generator/lib.php` por plugin) y evita fixtures SQL frágiles.
3. **Reloj inyectable desde el día 1** (`java.time.Clock` bean) y un `FrozenClock` de test: Moodle tuvo que migrar todo su código a `\core\clock` (PSR-20) en 4.5 por tests no deterministas con `time()`.
4. **Aislamiento barato**: Moodle revierte con TRUNCATE; en Spring usar `@Transactional` + rollback para tests de servicio, y un esquema/BD por clase con Testcontainers reutilizable (`withReuse(true)`) o plantilla `CREATE DATABASE ... TEMPLATE` de PostgreSQL para tests que necesitan commits reales.
5. **Falla en advertencias**: `failOnWarning/failOnDeprecation` de Moodle equivale a `-Werror` + ArchUnit + `@Deprecated(forRemoval=true)` tratado como error en CI. Imitar también `beStrictAboutOutputDuringTests`: tests que escriben a stdout/logs de error fallan.
6. **Test "uno a uno"** (`onebyone.yml`): ejecutar cada test aislado detecta dependencias ocultas entre tests; en CI nocturno, `--tests` por clase en JVM nueva.
7. **Política de deprecación explícita y automatizada**: anotación propia (`@DeprecatedApi(since, removeIn, replacement, ticket)`) + generación de changelog por componente a partir de ficheros pequeños por PR (como `.upgradenotes/*.yml`, formato *Keep a Changelog*). Comprobar en CI que cada PR que toca API pública añade nota. Esto es lo que permite a los integradores de terceros sobrevivir las versiones.
8. **Versionar lo generado y verificarlo** (`git diff --exit-code` tras el build): para el cliente TypeScript/OpenAPI generado, falla el CI si el SDK no está regenerado.
9. **Pruebas de accesibilidad automatizadas** (Moodle: `@accessibility` + axe, 35 features): integrar `axe-core` en Playwright.
10. **Cobertura de UI proporcional a la UI**: Moodle tiene ~4.978 escenarios Behat porque el HTML se arma en servidor. No copiar el volumen, sí la regla: *toda* acción crítica de cada rol (ver [[moodle-flujos-funcionales-por-rol]]) tiene al menos un escenario E2E.
11. **Sin Jest en Moodle no es un modelo a seguir**: en Next.js sí hay que tener unitarios de componentes (Vitest/Testing Library) y de hooks.

## Rutas clave en el código

| Ruta | Contenido |
|---|---|
| `phpunit.xml.dist` | Config y 60 suites core |
| `lib/phpunit/classes/advanced_testcase.php` | Clase base, `resetAfterTest`, relojes, sinks |
| `lib/phpunit/bootstrap.php`, `lib/phpunit/classes/util.php` | Preparación de BD de pruebas |
| `lib/testing/generator/data_generator.php`, `module_generator.php`, `component_generator_base.php` | Generadores de datos |
| `lib/testing/classes/{frozen_clock,incrementing_clock,nasty_strings,tests_finder}.php` | Utilidades |
| `<plugin>/tests/generator/lib.php`, `<plugin>/tests/behat/*.feature` | Generador y escenarios por plugin |
| `lib/tests/behat/behat_*.php`, `lib/behat/` | Contextos Behat y base |
| `behat.yml.dist`, `admin/tool/behat/` | Config Behat y herramienta de inicialización |
| `Gruntfile.js`, `.grunt/tasks/*.js`, `.grunt/upgradenotes.mjs`, `.grunt/notes/src/*.mjs` | Build y notas de cambios |
| `.eslintrc`, `.stylelintrc`, `.gherkin-lintrc`, `phpcs.xml.dist`, `.nvmrc` | Linters |
| `.github/workflows/{push,onebyone,windows,web-installer-test}.yml` | CI |
| `UPGRADING.md` (raíz) y `*/UPGRADING.md` | Changelog de API |
| `lib/classes/deprecation.php`, `lib/classes/attribute/deprecated.php` | Deprecación por atributo |
| `admin/environment.xml` | Requisitos de PHP/BD por versión |
| `CONTRIBUTING.md`, `.github/PULL_REQUEST_TEMPLATE.txt` | Proceso de contribución |
