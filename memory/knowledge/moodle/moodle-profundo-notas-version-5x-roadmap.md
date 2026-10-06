---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, roadmap, releases, soporte, deprecacion]
---

# Moodle 4.4 -> 5.3: notas de versión, ciclo de soporte y hoja de ruta (según la documentación oficial)

Parte del mapa [[moodle-00-mapa]]. Complementa y corrige [[moodle-profundo-historia-4x-a-5x]] (escrita sin acceso a la documentación oficial). Relacionadas: [[moodle-profundo-guia-desarrollo-arquitectura-oficial]], [[moodle-profundo-entorno-dev-y-ci]], [[moodle-profundo-politicas-plugins-licencias]], [[moodle-profundo-pruebas-calidad]], [[moodle-bootstrap-routing-di]], [[moodle-sintesis-nueva-plataforma]].

> [!info] Fuentes y grado de certeza
> - **[devdocs ruta]**: leído en el clon de `https://github.com/moodle/devdocs` (rama `main`, commit `8c7b3847`, 2026-10-06; es el repositorio desde el que se construye moodledev.io). Las rutas son relativas a `devdocs_src/` (ver "Rutas clave"). Es la fuente oficial primaria, **pero** sus notas de versión son listas de títulos de incidencias (MDL-xxxxx): no se puede leer la descripción de cada incidencia (el tracker `moodle.atlassian.net` no se consultó).
> - **[código]**: árbol Moodle 5.0.11 (`src/moodle`, `version.php` Build 20261005).
> - **[no verificado]**: inferencias propias o datos no accesibles (docs.moodle.org de usuario, foros de moodle.org, tablero Jira de la hoja de ruta salvo la captura PNG incluida en devdocs).
> - Importante: el clon de devdocs es **posterior** a nuestro código (contiene 5.1, 5.2 y 5.3). Lo dicho sobre 5.1-5.3 no se puede contrastar con código; solo con la documentación.

## 1. Resumen: 5 hallazgos clave

1. **Estado a 2026-10-06**: Moodle 5.3 (LTS) figura publicada el 5-oct-2026; 5.0 ya no recibe ni correcciones de seguridad (terminó el 5-oct-2026) y 5.1 acaba de terminar las correcciones generales; vigentes: 4.5 LTS (seguridad hasta 4-oct-2027), 5.1 (seguridad hasta 19-abr-2027), 5.2 y 5.3 LTS (seguridad hasta 1-oct-2029) [devdocs data/versions.json; general/releases.md]. Nuestro árbol de estudio (5.0.11) es el **último parche de una rama ya en fin de vida**.
2. **Ritmo**: dos versiones mayores al año (abril y octubre), parche cada dos meses, LTS cada ~2 años (4.1, 4.5, 5.3), 12 meses de correcciones generales y 18 de seguridad (36 para LTS) [devdocs general/releases.md; general/development/process.md]. La política de deprecación se alineó con las LTS desde 4.5 [devdocs general/development/policies/deprecation/index.md].
3. **El proyecto "Tech Transformation" es la dirección real**: ruteo con atributos (4.5), DI/reloj PSR-20 (4.4), hooks (4.3), `public/` (5.1), instalación por Composer (5.2), React/TypeScript + Design System (5.2), OAuth 2 y *scopes* para la API REST (5.3), Symfony Console y DI por atributos (5.3). Su tablero público lo dice con todas las letras: "Implement New Webservice Framework", "Add Authorisation layer to REST framework using OAuth2", "Split up the Moodle Platform" [devdocs general/community/roadmap/_roadmaps/tt_roadmap.png].
4. **Los mínimos de infraestructura suben cada versión**: PostgreSQL 14 (5.0) -> 15 (5.1) -> 16 (5.2) -> 17 (5.3); PHP 8.2 -> 8.3 (5.2) y 8.4 será el mínimo en 6.0; MariaDB 10.11 -> 11.4 (5.3); MSSQL 2017 -> 2019 (5.2); Oracle y SQLite eliminados en 5.0 [devdocs general/releases/5.0.md ... 5.3.md; general/development/policies/deprecation/index.md].
5. **Visión de producto (FY29)**: "la LMS más centrada en el educador", con tres ejes: crear (rediseño visual, curso por resultados de aprendizaje), colaborar (LTI al núcleo, IA sin *lock-in*, estabilidad para plugins) y optimizar resultados (marcado múltiple, doble corrección moderada) [devdocs general/community/roadmap/lmsroadmap.md]. Quiz, Foro y Tareas se "modernizan" recién en *Later* [devdocs lms_roadmap.png]: ahí hay hueco competitivo.

## 2. Calendario de lanzamientos y ventanas de soporte

### 2.1 Política

| Regla | Valor | Fuente |
|---|---|---|
| Versiones mayores | cada 6 meses, **abril y octubre** (desde 4.2; antes mayo y noviembre) | [devdocs general/development/process.md "Major release cycles"] |
| Versiones menores (parche) | cada 2 meses: feb, abr, jun, ago, oct, dic; la x.y.1 sale ~2 meses después de la mayor; hay parches no planificados (p. ej. 5.2.3, 14-sep-2026) | [devdocs general/releases.md; data/versions.json] |
| Correcciones generales | **12 meses** (4.1 LTS: 13) | [devdocs general/releases.md] |
| Correcciones de seguridad | **18 meses** (no LTS) / **36 meses** (LTS) | [devdocs general/releases.md] |
| LTS | 4.1 (nov-2022), 4.5 (oct-2024), **5.3 (oct-2026)**; la serie 5.x tiene 4 versiones (5.0-5.3) y la 6.0 sigue a la LTS 5.3 | [devdocs data/versions.json; policies/deprecation/index.md] |
| Congelación de código | ~5 semanas antes (5.3: 31-ago-2026 para salir el 5-oct-2026) y un mes de QA manual voluntario | [devdocs data/versions.json; development/process.md "Testing"] |
| Versión desde la que se puede actualizar | una LTS exige **la LTS anterior o posterior** (4.5 exige 4.1; 5.3 exige 4.4+); el resto: la mayor entre "mínima soportada por el PHP mínimo" y el mínimo de la LTS previa (5.0 exige 4.2.3 porque es la primera con PHP 8.2) | [devdocs general/development/policies/moodle-versions.md; policies/php.md] |
| Política de PHP | mínimo = el menor entre (PHP aún soportado >= 12 meses al lanzar) y (máximo PHP de la LTS previa); máximo = el mayor alcanzado durante la vida de la rama | [devdocs general/development/policies/php.md] |

### 2.2 Tabla de versiones (estado a 2026-10-06)

| Versión | Lanzamiento | Fin correcciones generales | Fin seguridad | LTS | Estado hoy |
|---|---|---|---|---|---|
| 4.1 | 28-nov-2022 | 11-dic-2023 | 8-dic-2025 | Sí | Fin de vida |
| 4.4 | 22-abr-2024 | 21-abr-2025 | 8-dic-2025 | No | Fin de vida |
| 4.5 | 7-oct-2024 | 6-oct-2025 | **4-oct-2027** | **Sí** | Solo seguridad |
| 4.6 (experimental) | 20-dic-2024 | 14-abr-2025 | 14-abr-2025 | No | Vista previa de MDL-71378 sobre 4.5; no producción |
| 5.0 | 14-abr-2025 | 20-abr-2026 | 5-oct-2026 | No | **Fin de vida** (último parche 5.0.11, 5-oct-2026; es nuestro código) |
| 5.1 | 6-oct-2025 | 5-oct-2026 | 19-abr-2027 | No | Solo seguridad |
| 5.2 | 20-abr-2026 | 19-abr-2027 | 4-oct-2027 | No | Estable |
| 5.3 | 5-oct-2026 | 4-oct-2027 | **1-oct-2029** | **Sí** | Estable (LTS); 5.3.1 prevista 7-dic-2026 |

Fuente de todas las fechas: [devdocs data/versions.json] y [devdocs general/releases.md]. Nota: `general/releases/` aún no tiene carpeta `5.3/` de parches ni lista de correcciones; las notas `5.3.md` contienen los cambios de la mayor.

### 2.3 Requisitos por versión (la escalera de mínimos)

| Requisito | 4.4 | 4.5 | 5.0 | 5.1 | 5.2 | 5.3 |
|---|---|---|---|---|---|---|
| PHP mínimo / soportado | 8.1 / 8.3 | 8.1 / 8.3 | **8.2** / 8.4 | 8.2 / 8.4 | **8.3** / 8.4 | 8.3 / 8.4 |
| PostgreSQL mín. | 13 | 13 | **14** | **15** | **16** | **17** |
| MySQL mín. | 8.0 | 8.0 | **8.4** | 8.4 | 8.4 | 8.4 |
| MariaDB mín. | 10.6.7 | 10.6.7 | **10.11** | 10.11 | 10.11 | **11.4** |
| SQL Server mín. | 2017 | 2017 | 2017 | 2017 | **2019** | 2019 |
| Actualizar desde | 4.1.2 | 4.1.2 | 4.2.3 | 4.2.3 | **4.4** | 4.4 |
| Oracle | 19c | 19c | **eliminado** | - | - | - |

Notas: [devdocs general/releases/5.0.md ... 5.3.md "Server requirements"]. El árbol 5.0.11 confirma PHP >= 8.2 y las BD de 5.0 [código `composer.json`, `admin/environment.xml`]. El README de `moodle-plugin-ci` confirma la escalera en su historial (Postgres 15 para 5.1, 16 para 5.2, 17 y MariaDB 11 para 5.3) [plugin_ci_src docs/CHANGELOG.md].

### 2.4 Ciclo semanal de integración y proceso (cómo se produce cada parche)

- Flujo: tracker -> *peer review* -> **integración (lunes-jueves, equipo de HQ)** -> **pruebas semanales** -> **jueves: mantenedores de producción** fusionan al repositorio de producción [devdocs general/development/process.md "Roles"].
- Sprints de 3 semanas; planificación trimestral con una semana sin desarrollo y hoja de ruta "rodante" de 12 a 18 meses [devdocs process.md "Scrum"; general/community/roadmap/index.md].
- Obligatorio para cualquier característica nueva: pruebas PHPUnit o Behat [devdocs process.md "Develop the code using Git"].
- Regla de oro de estables: **sin cambios de BD en una rama estable**; si es inevitable, el script de actualización debe ser idempotente [devdocs docs/guides/upgrade/index.md].

## 3. Política de seguridad (lo que dice la documentación)

| Aspecto | Qué dice | Fuente |
|---|---|---|
| Divulgación | *Responsible disclosure*: se corrige primero y se informa después a los sitios registrados | [devdocs general/development/process/security/index.md] |
| Canal | Formulario `moodle.org/security/report` enlazado a **Bugcrowd** (triage); alternativa: incidencia con nivel de seguridad "Serious"/"Minor" (oculta) | idem |
| Flujo | Triage -> evaluación sobre todas las versiones soportadas -> incidencia restringida -> parche **sin detalles en el mensaje de commit** -> versión y paquetes -> CVE -> aviso por correo a administradores registrados -> anuncio público **una semana después** de la versión menor -> notificación a oss-security | idem; [devdocs development/process.md "Security issues"] |
| Cuándo se integra | La solución no se integra hasta la semana previa a la versión menor (lo más tarde posible) | [devdocs development/process.md] |
| Recompensas | Se acredita al primer reportante; **no hay programa público de recompensas** | [devdocs process/security/index.md] |
| Guías de código seguro | 15 páginas por clase de vulnerabilidad: fuerza bruta de login, desbordamiento de búfer, inyección de comandos, fuga de configuración, CSRF, XSS, pérdida de datos, DoS, fuga de información, configuración insegura, fijación de sesión, ingeniería social, inyección SQL, acceso no autenticado/no autorizado | [devdocs general/development/policies/security/] |
| Evidencia en 5.0.11 | El último parche corrige la fuga de ruta interna por traza de excepción del router con depuración activa (MDL-89137) | [devdocs general/releases/5.0/5.0.11.md] |
| Tendencia | 5.3: avisos de nuevo inicio de sesión activados por defecto y advertencia a admins (MDL-89465); "mejorar visibilidad y auditabilidad de riesgos con roles" (MDL-86934); `login/token.php` más estricto (MDL-87010); 5.1: CAPTCHA en `forgot_password.php` (MDL-65027); 5.0: JSON en vez de serialización PHP en el repositorio Wikimedia (MDL-84011), repetido en Flickr (5.2, MDL-87914) | [devdocs general/releases/5.0.md, 5.1.md, 5.3.md] |

Los parches de seguridad se publican **solo** dentro de las versiones menores programadas (más parches no planificados, como 5.2.3). Para un cliente, el SLA efectivo es "parche cada 2 meses" y "fecha de fin de vida conocida con 18 o 36 meses de antelación".

## 4. Política de deprecación (3 etapas, alineada con LTS)

| Etapa | Qué ocurre | Cuándo |
|---|---|---|
| 1. Deprecación inicial | La función sigue funcionando y avisa en modo desarrollador (`debugging()` o atributo `#[\core\attribute\deprecated]`); nota de actualización obligatoria | En `main`, lo antes posible del ciclo de 6 meses; nunca tras la congelación de código |
| 2. Deprecación final | Se vacía el cuerpo y se lanza `coding_exception`; la **firma no se puede cambiar** (la política antigua de quitar tipos rompía subclases) | Tras una LTS: lo deprecado en versión no LTS de la serie X pasa a final en `X+1.0`; lo deprecado en una LTS pasa a final en `X+2.0` |
| 3. Eliminación | Se retira el código | Nueva etapa desde 5.0: la siguiente mayor tras la final (ej.: deprecado en 4.4 -> final en 5.0 -> eliminado en 6.0; deprecado en 4.5 LTS -> final en 6.0 -> eliminado en 7.0) |

Fuente: [devdocs general/development/policies/deprecation/index.md]. Extras: "API pública" no es la palabra clave `public`, sino lo que razonablemente puede llamarse o sobrescribirse desde fuera; aplica a PHP, JS, plantillas, React, servicios web, SCSS, iconos y *behat steps*; las funciones **externas** deprecadas se eliminan completas, sin esqueleto; en 6.0 el PHP mínimo será 8.4 y se usarán *property hooks* para deprecar propiedades; los tipos de plugin tienen su propio ciclo (marcado deprecado -> borrado, que bloquea la actualización si quedan plugins -> retirada) [devdocs docs/apis/plugintypes/index.md "Plugin type deprecation"]. Evidencia de aplicación en nuestro código: `components.json` de 5.0.11 contiene `deprecatedplugintypes: {mnetservice: ...}` y 0 `deletedplugintypes` [código `lib/components.json`].

## 5. Cambios por versión: 4.4 -> 4.5 -> (4.6 exp.) -> 5.0 -> 5.1 -> 5.2 -> 5.3

Los títulos provienen de las notas de versión (códigos MDL entre paréntesis).

### 5.1 Matriz por área

| Área | 4.4 (abr-2024) | 4.5 LTS (oct-2024) | 5.0 (abr-2025) | 5.1 (oct-2025) | 5.2 (abr-2026) | 5.3 LTS (oct-2026) |
|---|---|---|---|---|---|---|
| **Estructura de código** | - | Romper `*lib.php` monolíticos (setuplib, weblib, output, cache, filterlib) | `subplugins.json` con `subplugintypes`; se acaba `subplugins.php` | **Carpeta `public/`** (MDL-83424) | Instalación con **Composer** (MDL-87950, MDL-87473); `moodle/moodle-testing` | `\core\di::make()`, **inyección por atributos PHP** (MDL-89528) |
| **Router / API** | - | **Routing inicial** (MDL-81031), nueva API de excepciones | Enrutar páginas normales (MDL-82565) | URL cortas (MDL-83519) | Check de entorno "Routing configurado" (MDL-87648) | **OAuth 2 para servicios web ruteados**, tokens personales, `#[scopeset]` (MDL-89710, MDL-89251) |
| **DI / reloj / hooks** | **DI (PSR-11)**, **reloj PSR-20** (MDL-80838), hooks con atributos (MDL-81011, MDL-73483) | Hooks: menú de usuario, home por defecto, navegación secundaria (MDL-82066, MDL-80797) | Hook `before_course_viewed` reemplaza `externservercourse.php` (MDL-83473); deprecación de tipos de plugin (MDL-79843) | - | Integración **OpenTelemetry** (MDL-87045); tablas forzadas a la conexión escritora con réplicas (MDL-87703) | API de filtrado/mutación de correo (MDL-69724); **Symfony Console** para CLI (MDL-85847) |
| **Curso / contenido** | **Jerarquía de curso**: secciones delegadas (MDL-80186), página de sección (MDL-79986) | **mod_subsection** en core (MDL-81765) | Subsección habilitada por defecto (MDL-82034); página de **Resumen de curso** centralizada | Selector de actividades por *propósito* (MDL-85654); secciones ilimitadas (`maxsections` deprecado) | Subsecciones rediseñadas (se eliminan páginas de subsección); navegación **lineal** (fase 1) | Navegación lineal para todos los cursos (MDL-89406); superficies nuevas y estados de tarjeta |
| **Frontend** | TinyMCE 6 por defecto en instalaciones existentes (MDL-77325); Boost: prep. Bootstrap 5 | Font Awesome 6; iconos deprecables | **Bootstrap 5** (MDL-75669) con capa de compatibilidad; **Atto eliminado** | TinyMCE Premium on-premise | **Design System (tokens)** (MDL-87909); **React base** (MDL-87908, 87922...); tamaño de fuente 16px | Subida visual global, **modo oscuro experimental** (MDL-68037); navegación migrada a componentes React (MDL-89294); módulos AMD a **ESM** (MDL-88762); **tema Classic eliminado** (MDL-88351) |
| **IA** | - | **Subsistema de IA** (MDL-82627): colocaciones (editor, asistente de curso), proveedores OpenAI y Azure AI | Ollama, "Explicar", **varias instancias de proveedor**, ajustes por modelo, informes de uso y de aceptación de política | DeepSeek; **controles de acceso por curso/actividad** (MDL-85738) | AWS Bedrock, Gemini | **Anthropic Claude**, informes de usuario de IA, normalizar tablas de acciones |
| **SMS / mensajería** | Matrix: soporte de grupos; SMS como factor MFA | **Subsistema SMS** (MDL-81924), pasarela AWS | Notificaciones por SMS (tareas), pasarela Modica, envío asíncrono | Acortador de URL en SMS | Reenvío asíncrono si falla la pasarela | - |
| **Banco de preguntas / quiz** | Tipo *ordering* en core; varias notas por sección (MDL-74610) | Mejoras de categorías | **Bancos compartidos** (MDL-71378; vista previa en "4.6" exp.); **nuevos estados de intento** y creación asíncrona (MDL-68806) | - | Categorías colapsables, mover categoría entre bancos | Fecha de entrega en quiz (MDL-82521); SEB: captura de pantalla |
| **Calificación / tareas** | - | Tareas fase 1 (filtros, sticky) | **Penalizaciones genéricas en el libro** (MDL-80984) | Panel del calificador redimensionable | **Varios marcadores** (MDL-86006) | Marcado fase 2 y 3: feedback por marcador, muestreo (MDL-86007, 87709); **resultados de aprendizaje** MVP (MDL-89106) |
| **Calificación/reportes** | Report builder: decenas de mejoras | Report builder: fuente de competencias | Duplicar informe, campos personalizados | Fuentes de foro y mensajes del sitio, recurrencia horaria | Filtros comodín, informes coherentes por módulo de curso | Fuente SQL no restringida a una tabla (MDL-88397) |
| **Operación / BD** | Redis con **clúster** (MDL-63128); copia de seguridad asíncrona por defecto (MDL-81172) | Sesiones gestionadas por el almacén (MDL-66151); **MyISAM eliminado** | **Oracle y SQLite eliminados**; regrade asíncrono | PostgreSQL 15 | PostgreSQL 16, PHP 8.3, **actualizar desde 4.4**; reset de cursos grandes asíncrono | PostgreSQL 17, MariaDB 11.4; **borrado de curso asíncrono** (MDL-77760); ejecutar tarea programada ahora en el servidor |
| **Seguridad** | SMS como factor MFA (MDL-78511) | Eliminar metadatos EXIF; reemplazo de RC4 | JSON en vez de serialización PHP | CAPTCHA en recuperación de contraseña | JSON (Flickr) | Avisos de login por defecto; *scopes* |
| **Pruebas** | PHPUnit 9.6 | Herramienta `upgradenotes` (MDL-81125) | **PHPUnit 11.4** (MDL-83468) | - | Dependencias de prueba por Composer | Snapshots de BD PHPUnit para acelerar CI de plugins (MDL-88495) |
| **Móvil / servicios web** | Servicios web de privacidad, blogs, overrides de quiz | Servicios para tareas con progreso, insignias, archivos privados | Los WS externos deprecados se eliminan | WS para vista del resumen de curso | Ajustes de la app (URL, scripts, "Mobile app subscription") | Avisos de límites de la **app Premium** (MDL-88877) |

Fuente de la matriz: [devdocs general/releases/4.4.md, 4.5.md, 5.0.md, 5.1.md, 5.2.md, 5.3.md] y [devdocs versioned_docs/version-5.x/devupdate.md]. Los códigos MDL citados están en esos ficheros; el contenido exacto de cada incidencia **[no verificado]**.

### 5.2 Hechos destacados por versión (con motivo, cuando la documentación lo da)

**4.4 (22-abr-2024).** Se incorpora la **jerarquía de curso**: "campos de sección delegados" en `course_section` (MDL-80186), un editor de curso con tarjetas y botones "+" y una página propia de sección [devdocs 4.4.md]. Aparece la **inyección de dependencias PSR-11** y el **reloj PSR-20** para poder simular el tiempo en pruebas [devdocs docs/apis/core/di/index.md; core/clock/index.md]. Los hooks (que nacieron en 4.3, MDL-74954) pasan a poder usar atributos en lugar de la interfaz `described_hook` [devdocs docs/apis/core/hooks/index.md]. TinyMCE se vuelve el editor por defecto. El PHP mínimo sube a 8.1.

**4.5 (7-oct-2024, LTS).** Nace el **sistema de rutas** (Slim + FastRoute, prefijo `/api/rest/v2`) [devdocs docs/apis/subsystems/routing/index.md, "Since 4.5, MDL-81301"]; los subsistemas de **IA** (MDL-80888) y **SMS**; `mod_subsection`; la campaña de "romper los monolitos `lib.php`" (carga automática de clases) y las notas de actualización como ficheros YAML (`.upgradenotes/`). Este es el lanzamiento que fija la política "final deprecation alineada con LTS" [devdocs policies/deprecation].

**4.6 experimental (20-dic-2024).** No es una versión de producción: integra MDL-71378 ("hacer más manejables y usables los bancos de preguntas compartidos") sobre el código 4.5 como vista previa. Se publicó como línea separada y su soporte terminó en abril 2025 [devdocs general/releases/4.6.md; general/releases.md]. **Lección**: Moodle probó el cambio de modelo de datos más invasivo (preguntas fuera del contexto de curso) como rama pública aparte antes de integrarlo en 5.0.

**5.0 (14-abr-2025).** "Major UX": página de **resumen de curso** unificada (cada actividad aporta una clase `mod_X\courseformat\overview`); Bootstrap 5 con capa de compatibilidad; IA multi-proveedor; SMS; Open Badges 3.0; penalizaciones de calificación; bancos de preguntas compartidos; nuevos estados de intento. **Eliminaciones**: Atto, Oracle, SQLite DML/DDL, Chat y Survey del core, `auth_cas`, `mlbackend_php`, todos los plugins MNet, `subplugins.php`. Además "dos o más versiones deprecadas -> eliminadas" para funciones externas y para formatos de curso anteriores a 4.0 (dependen de YUI y dejarán de funcionar en 6.0) [devdocs 5.0.md; versioned_docs/version-5.0/devupdate.md]. Motivo declarado de las retiradas: reducir el ámbito del core (ver [[moodle-profundo-ecosistema-plugins]]) y quitar lo "deprecado hace muchos años".

**5.1 (6-oct-2025).** La **reestructuración de directorios**: todo el código web va a `public/`; `config.php`, `vendor/` y `node_modules/` quedan fuera de la raíz web; se introduce `$CFG->root` (solo lectura) y se mantiene `$CFG->dirroot`. Motivo oficial: es "mala práctica" que `config.php`, `.git`, `vendor` y `node_modules` sean accesibles desde la web, y "se cuestiona con regularidad en las revisiones de seguridad de usuarios, partners y sus clientes"; además permite instalar en el futuro software que no deba ser público [devdocs docs/guides/restructure/index.md; general/projects/directoryrestructure/index.md]. Requiere reconfigurar el servidor web (`DocumentRoot` .../public) y el *router* (`try_files ... /r.php`). `wwwroot` que termina en `/public` lanza error (MDL-85816). También: **selector de actividades por propósito** (`FEATURE_MOD_OTHERPURPOSE`), cursos con secciones ilimitadas, CAPTCHA, PostgreSQL 15.

**5.2 (20-abr-2026).** **Composer**: `moodle/composer-installer`, plugins en Packagist, `moodle/seed` para entornos de desarrollo [devdocs docs/guides/composer/index.md]; **frontend moderno**: ESM + TypeScript + React renderizado desde Mustache con el helper `{{#react}}` [devdocs docs/guides/frontend/index.md]; **Design System** como paquete npm de *tokens*; **Dashboard fase 1**: nuevas instalaciones sin "Mi página principal" ni "Mis cursos", con login por email y "forzar login" activos y botón de invitado desactivado [devdocs 5.2.md]; marcado múltiple de tareas; PHP mínimo 8.3 y PostgreSQL 16; **actualizar solo desde 4.4**. Desarrolladores: reorganización de la API de insignias para soportar varias versiones del esquema Open Badges; descripciones del selector de actividades por `modulename_summary/_help/_tip`.

**5.3 (5-oct-2026, LTS).** Visual: "Global visual uplift", modo oscuro experimental, **Classic eliminado**; navegación lineal "Anterior/Siguiente" para todos los cursos; **resultados de aprendizaje** (MVP: escalas opcionales, respaldo/restauración, importación/exportación); marcado con varios marcadores (feedback separado y muestreo); proveedor de IA Anthropic. Plataforma: **OAuth 2 + tokens de acceso personal + scopes en rutas** (cada ruta de la API debe declarar `#[scopeset]` o `#[unscoped_resource]`, y una prueba de PHPUnit del core lo hace cumplir) [devdocs docs/devupdate.md; docs/apis/subsystems/routing/scopes.md]; Symfony Console; React como API PHP estándar; PostgreSQL 17, MariaDB 11.4. Operación: borrado asíncrono de curso, informes de estado renderizados incrementalmente.

## 6. Dirección y motivos (síntesis)

| Tema | Qué hace Moodle | Motivo (documentado o inferido) |
|---|---|---|
| Deuda técnica de arquitectura | DI, reloj, hooks, rutas, "romper `lib.php`", ESM/TS | Mejor capacidad de prueba y extensión; HQ tiene un equipo y un tablero "Tech Transformation" [devdocs tt_roadmap.png]. Reducción de "ficheros mágicos" y de `global` [inferido de los títulos] |
| API externa | Rutas REST con OpenAPI, versionado `/v2`, OAuth 2 y *scopes*; guía de estilo REST normativa | Sustituir las ~funciones RPC `core_*` por recursos HTTP idiomáticos, mantener compatibilidad con la app móvil (regla del "superconjunto" en la guía de estilo) [devdocs docs/guides/rest/style.md] |
| Seguridad y despliegue | `public/`, Composer, instalación sin shell, menos plugins sin mantenimiento | Revisiones de seguridad de clientes; "deployment of Moodle does not require experienced IT admins" (*Later Still*) [devdocs tt_roadmap.png] |
| UI | Bootstrap 5 -> tokens -> React; retirar YUI/Atto/Classic | Coherencia visual, accesibilidad, productividad de desarrollo ("Use a UI framework to help speed up development of front end features", *Now*) |
| Producto | Resumen de curso, navegación lineal, resultados de aprendizaje, marcado múltiple, IA con elección de proveedor | Visión "educador primero"; la IA "debe apoyar, no reemplazar" y no crear *lock-in* [devdocs lmsroadmap.md] |
| Ecosistema | Marketplace sustituye al Directorio de plugins; API de Marketplace con tokens para CI; Composer | [devdocs general/community/plugincontribution/index.md aviso "Plugins Directory has moved to Moodle Marketplace"]; ver [[moodle-profundo-politicas-plugins-licencias]] |
| Monetización de la app móvil | Avisos de límites de uso y promoción de funciones de la app "Premium" en la administración (5.3: MDL-88877, MDL-89302) | [devdocs 5.3.md]; el modelo de suscripción de la app **[no verificado]** |

## 7. Hoja de ruta pública (qué viene)

Metodología declarada: tablero "Now / Next / Later / Later Still" por trimestre; *Now* = en la próxima versión o a lo sumo dos versiones; *Next* = 6 a 12 meses; *Later*/*Later Still* = sin fecha. "No son planes de entrega" [devdocs general/community/roadmap/index.md]. Las capturas PNG incluidas en el repositorio son una instantánea del tablero Jira (fecha de captura **[no verificado]**; el tablero en vivo no se consultó). La lectura se hizo sobre las capturas; las columnas "Later Still" quedaron cortadas.

**Hoja de ruta LMS Core (33 ideas)** [devdocs general/community/roadmap/_roadmaps/lms_roadmap.png]

| Fase | Elementos visibles |
|---|---|
| Awaiting Release | LMS-10 retirar el tema Classic; LMS-64 mejora visual global |
| Now | LMS-18 mejora visual de la página de curso; LMS-76 índice de curso redimensionable y navegación; LMS-71 **reescritura de "resumen de curso" en React** |
| Next | LMS-65 arrastrar y soltar en la página de curso; LMS-75 modernización de ajustes de curso y actividad; LMS-102 mejorar navegación del curso; LMS-69 "Línea de tiempo -> Próximas tareas"; LMS-9 **migrar LTI al núcleo** |
| Later | LMS-74 modernizar Tareas; LMS-70 modernizar Quiz; LMS-82 modernizar Foro; LMS-21 **reutilización de contenido entre cursos**; LMS-19 reimaginar el calificador de tareas; LMS-32 procesamiento de activos vía LTI; LMS-12 Open Badges 3.0; LMS-77 "mostrar a los usuarios las novedades" |
| Later Still | LMS-36 soporte multilingüe con flujos de traducción; LMS-13 UX de quiz; LMS-22 **convertir materiales del docente en cursos estructurados con IA**; LMS-33 ampliar LTI; LMS-34 incrustar herramientas LTI en TinyMCE; LMS-101 correos enriquecidos; LMS-27 mejorar precisión de la IA con datos del LMS; LMS-29 mejorar "Tareas" para el estudiante (otros no legibles) |

**Hoja de ruta Tech Transformation (18 ideas)** [devdocs tt_roadmap.png]

| Fase | Elementos visibles |
|---|---|
| Now | Capa de autorización OAuth 2 en el marco REST; UI framework para acelerar el front; **nuevo marco de servicios web**; (un cuarto no legible) |
| Next | Endpoints REST para **APIs de usuario** y de **curso** |
| Later | Gestión de dependencias para desplegar plugins; **revamp de Moodle Forms**; **segmentación del acceso a BD para proteger integridad de datos** |
| Later Still | **Separar componentes de carga pesada del core para escalar mejor**; mejor experiencia de desarrollo (APIs "camino fácil"); una sola forma de generar JavaScript; plugins de ejemplo del core; despliegue sin administradores expertos; simplificar el desarrollo de plugins |
| Metas vinculadas | "Split up the Moodle Platform...", "Make Moodle Plugin Develop...", "Make the Moodle codebase cl...", "Enable new Design System", "Simplify the deployment of Mo..." |

**Hoja de ruta Marketplace (25 ideas)** [devdocs mktplc_roadmap.png]: *Now*: publicar versiones por API con prueba de CI; que el administrador vea desde la API si un plugin es gratuito o de pago; mostrar todas las ramas mantenidas de un plugin. *Next*: mejorar la API; **proceso claro de reporte de seguridad para plugins del Marketplace**; convertir listados gratuitos en de pago. *Later Still*: valoraciones y reseñas, agrupar plugins, páginas de aterrizaje.

**Estrategia declarada (FY29)** [devdocs lmsroadmap.md]: *Unlocking Creativity* (rediseño visual global; diseño de curso por resultados; marcos de diseño de aprendizaje), *Facilitating Collaboration* (estabilidad para plugins, **LTI al core**, IA con elección de modelo y sin *lock-in*), *Optimising Outcomes* (marcado premium: múltiple, feedback individual, doble marcado moderado; plataforma más ligera; alineación de actividades con resultados).

## 8. Qué implica para quien construye una alternativa

| # | Implicación | Evidencia | Acción sugerida |
|---|---|---|---|
| 1 | Moodle ya reconoce que su arquitectura de plugins monolítica en PHP es el cuello de botella; su respuesta tarda 4+ años (hooks 4.3 -> OAuth 2 5.3) | tt_roadmap; matriz §5.1 | Diseñar desde el día 1: API REST con *scopes*, eventos tipados, DI, reloj inyectable (ver [[moodle-profundo-guia-desarrollo-arquitectura-oficial]]) |
| 2 | La guía de estilo REST de Moodle es un buen contrato por defecto (recursos, ISO-8601, RFC 9457, paginación 25/100, ETag/If-Match, Idempotency-Key, *scopes* por componente) | docs/guides/rest/style.md | Adoptarla casi tal cual en [[0007-api-rest-contrato]] |
| 3 | Quiz, Foro y Tareas se modernizan en *Later*: ventana de diferenciación en UX de evaluación | lms_roadmap.png | Priorizar quiz/tareas/calificación (ver [[moodle-priorizacion-actividades]]) |
| 4 | **Marcado múltiple, penalizaciones por demora, resultados de aprendizaje, bancos de preguntas compartidos, navegación lineal, subsecciones** son lo último que Moodle consideró imprescindible | 5.0 a 5.3 | Incluirlos en el modelo de datos inicial (ver [[moodle-profundo-diseno-equivalente-spring-postgresql]]) |
| 5 | Moodle abandona: Oracle, SQLite, MyISAM, MNet, Atto, CAS, Classic, Chat y Survey del core | 5.0, 5.3 | No migrarlos; una sola BD (PostgreSQL N y N-1) |
| 6 | Escalera de PostgreSQL: un mayor por versión | §2.3 | Política propia: soportar N y N-1; probar en CI ambas |
| 7 | Soporte: 18 meses (36 en LTS) frente a clientes institucionales con ciclos lentos | §2.1 | Definir LTS propias y ruta de actualización "LTS a LTS" con pruebas automáticas |
| 8 | Entrada de datos: clientes vendrán de 4.x y 5.x; su modelo de curso cambió (secciones delegadas, subsecciones, bancos de preguntas fuera del curso) | 4.4, 4.5, 5.0 | El importador de `.mbz` debe cubrir las tres formas del banco de preguntas y las subsecciones |
| 9 | IA y SMS como puertos/adaptadores con política de uso, informes y control de acceso por curso | 5.0, 5.1 | Ver [[moodle-ia-sms-comunicacion-pagos]] |
| 10 | LTI será "núcleo", no complemento; LTI en el editor y procesamiento de activos vía LTI | lms_roadmap | LTI 1.3 Advantage como requisito, no fase 2 ([[moodle-interoperabilidad-lti-oauth-estandares]]) |
| 11 | La licencia GPL v3+ y la marca registrada limitan la reutilización de código y del nombre | ver nota de políticas | Revisar [[moodle-profundo-politicas-plugins-licencias]] antes de copiar nada |

## 9. Correcciones a `moodle-profundo-historia-4x-a-5x.md` (resumen)

| Punto marcado [no verificado] / [web] | Resultado tras leer devdocs | Estado |
|---|---|---|
| "5.0 es la primera 5.x de una nueva política de numeración" | La serie 5.x dura 4 versiones (5.0-5.3) y termina en LTS 5.3; la 6.0 es la siguiente. La política de deprecación habla de "Series" | Confirmado y precisado |
| "El routing engine es novedad de 5.1" | El sistema de rutas se creó en **4.5** (MDL-81031); 5.0 añade rutas de páginas normales (MDL-82565); **5.1 aporta `public/`**; 5.2 verifica la configuración del router; 5.3 añade OAuth 2/scopes | **Corregido** |
| `public/` no existe | Correcto en 5.0.11; llega en 5.1 | Confirmado |
| Release exacto de `gradepenalty` | **5.0** (MDL-80984 "Implement generic penalties in gradebook") | Confirmado |
| Hoja de ruta 5.1/5.2/6.0, fin de soporte | Ver §2 y §7 | Completado |
| "PHPUnit 10.5" | `composer.json` pide `^11` y `composer.lock` fija 11.5.55; la doc dice 11.4 en 5.0 (el "10.5" salía de la URL del XSD) | **Corregido** |
| DI/hooks en 5.0 | Hooks 4.3, DI y reloj 4.4, routing 4.5; en 5.0 solo se amplían | **Corregido** |
| Faltaba | SQLite eliminado en 5.0 (MDL-84265); jerarquía de curso en 4.4; subsecciones en 4.5; 4.6 experimental | Añadido |

## 10. Qué no pude verificar

- Descripción y alcance de cada MDL (tracker Jira); solo se leyeron títulos.
- Fecha de captura de los tableros de hoja de ruta y el contenido de las columnas cortadas (*Later Still*).
- Si la versión 5.3.0 ya está disponible para descarga: el repositorio la fecha el 5-oct-2026 y `releases/5.3/` aún no existe.
- La fecha concreta de 6.0 (por el calendario general debería ser abril de 2027) **[no verificado]**.
- Docs de usuario (docs.moodle.org) y foros de moodle.org.

## Lecciones para la nueva plataforma

1. **Publicar la política de soporte antes del primer cliente**: ventanas de 12/18/36 meses, calendario fijo (dos mayores al año), LTS cada dos años, parches cada dos meses y seguridad dentro de ese parche.
2. **Deprecación en tres etapas con fecha y alineada con LTS** (inicial -> final -> eliminación), con nota de cambios por componente generada desde ficheros (equivalente a `.upgradenotes/`). Para la API REST, regla del superconjunto y versionado `/v{n}`.
3. **Cambios de dominio grandes se prueban en una rama pública experimental** (4.6 con MDL-71378) y se integran en la siguiente mayor; replicar para modelo de banco de preguntas, subsecciones, etc.
4. **Seguridad por defecto del despliegue** (`public/`, Composer, sin secretos ni dependencias en la raíz web): en una plataforma nueva eso es gratis; en Moodle costó una reestructuración completa.
5. **Fijar un único motor (PostgreSQL N y N-1)**; Moodle pasó de 5 motores a 4 y sube mínimos cada versión.
6. **Tratar la IA como puerto con políticas, informes de uso y control de acceso desde el MVP**; Moodle lo fue añadiendo en 4.5, 5.0 y 5.1.
7. **No poner funcionalidades de nicho en el núcleo** (Chat/Survey/Atto/CAS/MNet): su coste de mantenimiento fue tal que se eliminaron tras 10+ años.
8. **Divulgación responsable con SLA claro**: canal único, CVE, aviso a administradores y publicación una semana después.

## Rutas clave

Base de los clones: `/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/`.

| Ruta | Contenido |
|---|---|
| `devdocs_src/general/releases.md` | Calendario, ventanas de soporte, tabla de versiones |
| `devdocs_src/general/releases/{4.4,4.5,4.6,5.0,5.1,5.2,5.3}.md` | Notas de versión mayores; `5.0/5.0.11.md` último parche |
| `devdocs_src/data/versions.json` | Fechas exactas, LTS, congelación de código |
| `devdocs_src/versioned_docs/version-{4.5,5.0,5.1,5.2}/devupdate.md`, `devdocs_src/docs/devupdate.md` | Cambios para desarrolladores por versión (5.3 en `docs/devupdate.md`) |
| `devdocs_src/general/development/policies/{deprecation,php.md,moodle-versions.md}` | Políticas de deprecación, PHP y versión mínima de origen |
| `devdocs_src/general/development/process.md`, `process/security/index.md` | Proceso de desarrollo y seguridad |
| `devdocs_src/general/community/roadmap/` | Estrategia y capturas de las hojas de ruta (`_roadmaps/*.png`) |
| `devdocs_src/docs/guides/restructure/index.md`, `general/projects/directoryrestructure/index.md` | `public/` (5.1) |
| `devdocs_src/docs/apis/subsystems/routing/` | Router, scopes (5.3) |
| `devdocs_src/docs/guides/rest/style.md` | Guía de estilo REST normativa |
| `src/moodle/version.php`, `src/moodle/lib/components.json`, `src/moodle/composer.lock` | Verificación de 5.0.11 |
