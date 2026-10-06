---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, plugins, licencias, gpl, marketplace, politicas]
---

# Políticas de plugins, calidad exigida y licencias (GPL v3+): qué permite y qué implica para la nueva plataforma

Parte del mapa [[moodle-00-mapa]]. Complementa [[moodle-profundo-ecosistema-plugins]] (qué plugins existen y qué huecos revelan) y se relaciona con [[moodle-profundo-guia-desarrollo-arquitectura-oficial]], [[moodle-profundo-notas-version-5x-roadmap]], [[moodle-profundo-entorno-dev-y-ci]], [[moodle-sintesis-nueva-plataforma]] y [[0001-monolito-modular]].

> [!danger] NO ES ASESORÍA LEGAL
> Todo lo que sigue sobre licencias es **una lectura técnica y prudente de la documentación oficial** y de conocimiento general de la comunidad de software libre. **No es asesoría legal.** Las consecuencias reales dependen de la jurisdicción, de cómo se distribuya el software, de cuánto y qué se reutilice y de hechos concretos. Antes de **copiar, traducir o adaptar** cualquier código, texto, esquema, icono, cadena de idioma o imagen de Moodle, o de usar la marca "Moodle", consultar a un abogado especializado en software libre. Las afirmaciones sobre derecho de autor y GPL que no figuran en devdocs están marcadas **[conocimiento general, no verificado]**.

> [!info] Fuentes y grado de certeza
> - **[devdocs ruta]**: `devdocs_src/` (clon de `github.com/moodle/devdocs`, commit `8c7b3847`, 2026-10-06). Páginas de políticas de plugins: `general/license.md`, `general/community/plugincontribution/`, `docs/apis/commonfiles/`, `data/libraries.json`.
> - **[código]**: árbol 5.0.11 (`COPYING.txt`, `TRADEMARK.txt`, `lib/thirdpartylibs.xml`, cabeceras de ficheros, `admin/tool/installaddon`).
> - **[no verificado]**: política vigente del Moodle Marketplace (los documentos de proveedores están en un wiki Atlassian externo, no accesible); texto íntegro de los términos y de las "Commercial Listing Policy"/"Plugin Submission Guidelines"; cualquier interpretación jurídica.

## 1. Resumen: 5 hallazgos

1. **Moodle es GPL v3 o posterior** (código y documentación): cada fichero PHP lleva cabecera "either version 3 of the License, or (at your option) any later version" [código `lib/classes/di.php`; devdocs general/license.md].
2. **Lo que se hereda al copiar código es un asunto de derivación**, no de "inspiración": la propia política de plugins dice que los ficheros que implementan la interfaz con el core **deben ser GPL v3+** [devdocs general/community/plugincontribution/checklist.md "Licensing"], aunque otra página afirma que la GPL "no se extiende automáticamente" a plugins y add-ons distribuidos en el Marketplace (se licencian individualmente) [devdocs general/license.md]. Esa tensión es una **señal de cautela**, no una respuesta.
3. **El Directorio de plugins fue sustituido por el Moodle Marketplace** (incluye plugins de pago y API con tokens para CI); las guías antiguas siguen en devdocs marcadas como "legado" [devdocs general/community/plugincontribution/index.md; moodlemarketplaceapi.md]. El código 5.0.11 ya apunta a `https://marketplace.moodle.com/` [código `admin/tool/installaddon/classes/installer.php`].
4. **La marca "Moodle" está protegida** y no puede usarse comercialmente ni de forma que confunda sobre el origen [código `TRADEMARK.txt`; devdocs general/license.md "Use of Moodle Marks"].
5. **El core embebe 125 bibliotecas de terceros, el 65% bajo MIT**, y su política exige licencias **compatibles con GPLv3**; hay 7 con GPL, 5 LGPL, 4 licencia PHP, 12+ Apache, etc. [devdocs data/libraries.json]. Eso es una buena fuente de dependencias permisivas reutilizables **desde sus repositorios originales**.

## 2. La licencia de Moodle

| Hecho | Detalle | Fuente |
|---|---|---|
| Titularidad | Copyright 1999+ Martin Dougiamas "con partes contribuidas y con copyright de otros" | [devdocs general/license.md] |
| Licencia del software | GPL v2 o posterior (Moodle 1.x); **GPL v3 o posterior** (2.x en adelante) | idem; `COPYING.txt` es GPL v3 [código] |
| Licencia de la documentación | Copyright de cada autor de página, "bajo los mismos términos de la GPL"; el repositorio devdocs trae `COPYING.txt` GPL v3 (Copyright 2022 Moodle Pty Ltd) | [devdocs general/license.md; COPYING.txt] |
| Cabecera estándar | "Moodle is free software: ... GNU General Public License ... either version 3 ... or (at your option) any later version" + `@copyright` y `@license ... GNU GPL v3 or later` en el PHPDoc | [código `lib/classes/di.php`] |
| `composer.json` | `"license": "GPL-3.0-or-later"` (core, moodle-plugin-ci) | [código composer.json; plugin_ci_src composer.json] |
| Autoría | El `@author` no debe cambiarse aunque se reescriba el fichero: "es una declaración legal GPL, no una línea de créditos" | [devdocs general/community/plugincontribution/adoption.md "Notes"] |
| Copyright de derivados | Conservar el `@copyright` original y añadir el propio (`@copyright based on work by ...`) | [devdocs checklist.md "Copyrights"] |
| Sin garantía | "WITHOUT ANY WARRANTY" | [devdocs general/license.md] |
| README | "Moodle is provided freely as open source software, under version 3 of the GNU General Public License" | [código README.md] |

### 2.1 Plugins: qué dice la política sobre la licencia de los add-ons

- **Interfaz con el core**: "todos los ficheros que implementan la interfaz entre el core de Moodle y el plugin **deben** estar licenciados bajo GNU GPL v3 (o posterior)". Ficheros adicionales del paquete (bibliotecas de terceros, medios) pueden usar otra licencia **compatible con GPL**; los binarios violan la GPL salvo que el fuente esté incluido o disponible [devdocs checklist.md "Licensing"].
- **Marketplace**: "La licencia GPL se aplica a la plataforma Moodle y a su código base. **No se extiende automáticamente** a plugins, temas u otros add-ons desarrollados para uso con Moodle. Los plugins se licencian individualmente por sus desarrolladores" [devdocs general/license.md "Licensing of plugins and third-party add-ons"].
- **Lectura prudente** (no asesoría legal): la página `license.md` parece más reciente que el checklist (que está marcado "legado"); la primera es una postura de Moodle HQ para el Marketplace, no un fallo judicial; que algo "no se extienda automáticamente" no significa que no pueda extenderse si hay obra derivada. **[no verificado]** cómo se aplica en la práctica a plugins de pago del Marketplace.

## 3. Marca registrada

| Regla | Fuente |
|---|---|
| "Moodle" tiene protección de marca en muchos países; titular Moodle Pty Ltd y afines | [código `TRADEMARK.txt`] |
| Sin permiso escrito **no** se puede usar la palabra "Moodle" ni los logotipos (ni derivados o similares) con fines comerciales ni de modo que confunda sobre el origen o sugiera asociación o aval | [código `TRADEMARK.txt`; devdocs general/license.md] |
| Existen "Trademark Guidelines" (PDF 2023) para partners y comunidad | [código `TRADEMARK.txt`] |
| Un bloqueador de aprobación de plugins: uso de marcas "en forma que viole la política de marcas" | [devdocs checklist.md "Approval blockers"] |

Implicación: la nueva plataforma **no debe llevar "Moodle" en su nombre, dominio ni marca**; la mención descriptiva ("importa copias de seguridad de Moodle") es un caso que requiere criterio legal **[no verificado]**.

## 4. Frankenstyle y el registro de nombres

- **Formato**: prefijo del tipo + `_` + carpeta (`mod_quiz`); se usa en espacios de nombres, módulos JS, plantillas, `@package`, tablas y funciones externas [devdocs general/development/policies/codingstyle/frankenstyle.md].
- **Subsistemas** `core_<x>` (80 en 5.0.11 [código `lib/components.json`]).
- **Nombres válidos**: regex `/^[a-z](?:[a-z0-9_](?!__))*[a-z0-9]+$/`; módulos de actividad sin `_`; plugin con nombre inválido "se ignora en silencio" [devdocs docs/apis/plugintypes/index.md].
- **Reserva de nombre**: registrar el plugin "reserva el nombre del componente (frankenstyle)"; "como con los dominios de internet, no puede haber dos plugins con el mismo nombre" [devdocs plugincontribution/index.md "Why"]. Convención de repositorio: `moodle-{tipo}_{nombre}` (por ejemplo `moodle-block_birthday`).
- **Colisiones de espacio de nombres** son causa de rechazo: todas las tablas, ajustes, funciones, clases y constantes deben llevar el prefijo (salvo módulos de actividad) [devdocs checklist.md "Namespace collisions"].
- **Ajustes**: guardados en `config_plugins`, con nombre `tipo_nombre/ajuste` (con barra) [devdocs checklist.md "Settings storage"].

## 5. Del Directorio de plugins al Moodle Marketplace

| Tema | Estado | Fuente |
|---|---|---|
| Directorio de plugins (moodle.org/plugins) | "Se ha trasladado al Moodle Marketplace". El proceso de `plugincontribution/index.md` es **legado** y "no debe usarse para nuevos envíos"; los nuevos requisitos están en "Moodle Marketplace Plugin Submission Guidelines" (wiki externo) | [devdocs general/community/plugincontribution/index.md, checklist.md] |
| Instalador de add-ons del core | `tool_installaddon` ofrece el enlace a `marketplace.moodle.com`; 5.0.11 corrige que la página "aún ofrece instalar desde el directorio de plugins, lo que ya no es posible" (MDL-89870) | [código `admin/tool/installaddon`; devdocs releases/5.0/5.0.11.md] |
| API del Marketplace | Tokens *bearer* (hasta 10 activos, se muestran una sola vez durante 60 s), fechas ISO 8601, subir **nuevas versiones desde CI**; respuestas JSON | [devdocs plugincontribution/moodlemarketplaceapi.md] |
| Hoja de ruta | *Now*: publicar versiones por API **con prueba de CI**, ver desde la API si es gratuito o de pago, mostrar todas las ramas mantenidas; *Next*: **proceso claro de reporte de seguridad para plugins del Marketplace**, convertir gratuitos en de pago | [devdocs general/community/roadmap/_roadmaps/mktplc_roadmap.png] |
| Plugins de pago | Existen ("free and paid plugins"); la política prohíbe plugins que "replican o compiten directamente con la funcionalidad de productos comerciales de Moodle (por ejemplo, Moodle Workplace)" (*Commercial Listing Policy*, wiki externo **[no verificado]**) | [devdocs checklist.md "Approval blockers"; mktplc_roadmap.md] |
| Composer (5.2+) | Los plugins se pueden publicar en **Packagist** con `composer.json` (`type: moodle-<tipo>`, `license: GPL-3.0-or-later` en el ejemplo oficial) y se instalan con `composer require`; instalador `moodle/composer-installer` | [devdocs docs/guides/composer/index.md] |
| Programas comunitarios | **Guardians** (revisores voluntarios) en pausa "volverá para el Marketplace"; **Adoption programme** (plugins huérfanos: 90 días sin acceso + 30 días sin responder correo + 30 días sin responder mensaje -> se puede ofrecer en adopción) sigue, con terminología aún del Directorio | [devdocs plugincontribution/guardians/index.md; adoption.md] |

## 6. Requisitos de calidad de un plugin (checklist oficial, versión legado)

Fuente: [devdocs general/community/plugincontribution/checklist.md] salvo indicación.

| Bloque | Requisito | ¿Automatizado? |
|---|---|---|
| Metadatos | Descripción en inglés (corta y larga); soporta **al menos una versión mantenida** (MDL-47579); repositorio `moodle-{tipo}_{nombre}` público; tracker público; URL de documentación; capturas | No |
| Licencia | Ficheros de interfaz GPL v3+; terceros compatibles con GPL; sin binarios sin fuente; declaración de propiedad intelectual (el autor garantiza ser titular o tener derechos y concede licencia a Moodle para alojar/copiar) | No |
| Suscripciones | Si requiere servicio externo de pago: indicarlo claramente y dar credenciales de demo al equipo de aprobación | No |
| Instalación | Se instala desde el ZIP en la interfaz; pasos especiales documentados | Parcial |
| Dependencias | Declaradas en `version.php`; **no exigir `composer`/gestores al administrador** (los paquetes deben funcionar "fuera de la caja") | `validate` |
| Funcionalidad | Probar con depuración de desarrollador completa, sin avisos ni errores | PHPUnit/Behat |
| Multi-BD | Funcionar al menos con **MySQL y PostgreSQL**; SQL que falla en PostgreSQL es bloqueo | CI con matriz |
| Estilo | Guía de estilo de Moodle; "no siempre se logra todo verde" | `phpcs` |
| Idioma | Comentarios, variables y funciones en inglés | - |
| Cabecera | GPL explícita en cada fichero; `@copyright` con el nombre del autor | `phpcs` |
| CSS | Selectores con espacio de nombres (`.path-mod-x ...`) porque todos los `styles.css` se concatenan | - |
| Cadenas | Sin texto fijo; solo inglés en el paquete (traducciones por AMOS/lang.moodle.org); sin depender de espacios al inicio/fin; fichero de cadenas = datos puros | `phpcs` |
| Privacidad | No recopilar datos innecesarios; **Privacy API obligatoria** si integra un sistema externo | Parcial |
| Seguridad | Entrada con `required_param`; SQL con placeholders; `sesskey`; `require_login`; capacidades; sin `eval`/`unserialize` con datos de usuario | Revisión |
| **Bloqueadores** | Sin tracker público; SQL no funciona en PostgreSQL; colisiones de nombres; incumplir guías de seguridad; integra sistema externo sin Privacy API; módulo de actividad sin backup/restore; incumplir la política del sitio moodle.org; **replicar/competir con productos comerciales de Moodle**; mal uso de marcas | - |

**Pre-validaciones automáticas del Directorio** ("code prechecks"): `phplint`, `phpcs`, `js`, `css`, `phpdoc`, `savepoint`, `thirdparty`, `grunt`, `mustache`; no miden funcionalidad ni seguridad, solo aspectos formales [devdocs plugincontribution/codeprechecks.md]. Son los mismos pasos que ejecuta `moodle-plugin-ci` (ver [[moodle-profundo-entorno-dev-y-ci]]). Tiempos: "unas semanas" de espera y casi todos los plugins vuelven como "necesita más trabajo" [devdocs plugincontribution/index.md].

## 7. Bibliotecas de terceros

### 7.1 Proceso oficial

[devdocs general/community/plugincontribution/thirdpartylibraries.md]:
1. Comprobar que la licencia es **compatible con GPLv3** (lista de la FSF); si no, no se puede distribuir junto al plugin en un ZIP.
2. Comprobar que el core no la trae ya (evitar versiones duplicadas).
3. Descargar la última versión estable y compilar si hace falta.
4. Ponerla en una subcarpeta **sin número de versión**.
5. Declarar en `thirdpartylibs.xml` (`location`, `name`, `version`, `license`, `repository`...) y escribir `readme_moodle.txt` con las instrucciones exactas de actualización.
6. Anotar la alta, actualización o baja en `upgrade.txt`/`.upgradenotes`; ejecutar `grunt ignorefiles`.
Excepción AMD: un solo `.js` en `amd/src`; licencia y readme van como comentario al inicio.

### 7.2 Qué trae el core 5.0 / 5.x

| Dato | Valor | Fuente |
|---|---|---|
| Bibliotecas catalogadas | **125** | [devdocs data/libraries.json] |
| Por licencia | MIT 81 (+1 "(MIT)"), Apache 12 (+1 "Apache 2.0"), BSD 10, **GPL 7**, LGPL 5, **PHP 4**, BSD/LGPL 1 (ADOdb), MPL 1 (axe-core), SIL OFL 1 (Font Awesome), GNU 1 (`@moodlehq/design-system`) | idem |
| Las 7 GPL | Roundcube Framework, WeBWorK, h5p-php-library, h5p-editor-php-library, Graph Class, HTML2Text, validateUrlSyntax | idem |
| LGPL notables | HTML Purifier, PHPMailer, TCPDF, Bennu, lamejs | idem |
| Licencia PHP | PEAR HTML QuickForm y relacionados; 5.3 "aclara el camino de compatibilidad con la licencia PHP v4" (MDL-88831) | [devdocs data/libraries.json; releases/5.3.md] |
| Archivo del core | `lib/thirdpartylibs.xml` (843 líneas; 51 MIT, 9 BSD, 7 Apache, 4 PHP, 4 LGPL, 3 GPL, ...) | [código `lib/thirdpartylibs.xml`, conteo propio de etiquetas `<license>`] |
| Visible al administrador | "Administración del sitio > Desarrollo > Bibliotecas de terceros" | [devdocs thirdpartylibraries.md] |
| Rutas | Ya con `public/...` en el catálogo de devdocs (5.1+) | [devdocs data/libraries.json] |

Nota: la lista oficial es una **buena guía de dependencias de referencia** (Mustache.php/Mustache.js, Guzzle, Slim Framework, Chart.js, jQuery, Bootstrap, H5P... según `data/libraries.json`). Si se usan, hay que tomarlas **de su proyecto original y bajo su propia licencia**, no del código de Moodle, y respetar sus avisos de copyright. Las 7 bibliotecas GPL y la H5P merecen revisión especial antes de cualquier reutilización **[conocimiento general, no verificado]**.

## 8. Implicaciones para reutilizar ideas o código de Moodle (con cautela; NO es asesoría legal)

Marco general, **[conocimiento general, no verificado]**: la GPL v3 es una licencia *copyleft fuerte*; quien **distribuye** una obra derivada (o una obra que incorpora código GPL) debe ofrecerla completa bajo GPL con fuente. No es AGPL: ofrecer el software solo como servicio de red (SaaS) normalmente no cuenta como "distribución", pero **entregar copias** (instalación en el cliente, appliance, imagen de contenedor, app móvil) sí. Los derechos de autor protegen la **expresión**, no las ideas ni los métodos; dónde está la frontera (estructuras, esquemas, API) es una cuestión legal delicada.

| Qué se hace | Riesgo orientativo | Razonamiento (prudente) |
|---|---|---|
| **Aprender de los comportamientos** (reglas de calificación, estados de intento, modelo de roles) y escribir una implementación **propia** desde la especificación | Bajo | Ideas, algoritmos y funcionalidad no están protegidos por el derecho de autor; documentar el comportamiento observado en notas como las de este vault es una forma habitual de especificar. Recomendado: que quien escribe el código use las **especificaciones** (notas, casos dorados), no el código fuente de Moodle |
| Redactar requisitos a partir de la documentación oficial | Bajo-medio | La documentación también es GPL ("mismos términos"): **parafrasear y citar fuentes**; no copiar páginas ni ejemplos largos de código |
| **Copiar o traducir** código PHP (aunque sea "portar a Java") | **Alto** | Una traducción/portado es normalmente una obra derivada: si se distribuye, la GPL v3+ aplicaría al conjunto |
| Reproducir **estructuras exactas** (nombres de tablas y columnas, XML de `install.xml`, claves de `access.php`) | Medio | Puede ser necesario por compatibilidad de datos (importar `.mbz`, migrar BD); aun así, la copiabilidad de un esquema es discutida. Preferir un modelo propio y una capa de **mapeo/importación** |
| Reutilizar **cadenas de idioma** (`lang/en`), textos de ayuda, correos, *plantillas Mustache*, CSS/SCSS, iconos | Medio-alto | Son obra con copyright y GPL; crear los propios (iconos propios; Font Awesome es SIL OFL: tomarlos de su origen) |
| Importar datos de **un cliente** (backups, usuarios) | Bajo | Son datos del cliente, no del software; el formato de backup es un hecho técnico; pero no incorporar código de Moodle para leerlos sin revisar |
| **Interoperar** vía estándares (LTI 1.3, OneRoster, QTI, SCORM, xAPI, Open Badges, OAuth2/OIDC) | Bajo | Implementar desde las especificaciones y bibliotecas de referencia, no desde las clases de Moodle |
| Usar **bibliotecas** MIT/Apache/BSD que Moodle también usa | Bajo | Se licencian por sí mismas; tomarlas de su repositorio y conservar avisos |
| Usar bibliotecas **GPL/LGPL** (H5P, Roundcube, TCPDF...) | Medio | Revisar el modo de enlace y distribución; LGPL permite enlace dinámico bajo condiciones |
| **Contribuir** parches de vuelta | n/a | Quedan bajo GPL |
| Mencionar "Moodle" en producto/dominio | **Alto** (marca) | Ver §3 |
| Presentarse como "compatible con plugins de Moodle" | Alto | Implica ejecutar PHP de Moodle: fuera de alcance |

### 8.1 Prácticas recomendadas (proceso, no consejo jurídico)

1. **Registro de procedencia**: cada requisito del backlog enlaza a una fuente (documentación oficial, estándar, nota del vault); ningún PR copia texto o código de Moodle. Plantilla de PR con casilla "No copiado de Moodle ni de otros proyectos con copyleft".
2. **Separación de funciones** (opcional, tipo *clean room*): analistas escriben especificaciones; desarrolladores implementan desde ellas y desde pruebas dorados ([[0009-oraculo-casos-dorados]]). Si se desea mayor garantía, que los desarrolladores no consulten el código de Moodle.
3. **Escáner de licencias y SBOM** en CI (CycloneDX + política de licencias permitidas: MIT, Apache-2.0, BSD, ISC, MPL con revisión; bloquear GPL/AGPL salvo decisión explícita), análogo al `thirdpartylibs.xml`.
4. **Decidir la licencia de la plataforma** antes de escribir código: propietaria, AGPL/GPL (permite reutilizar más de Moodle pero obliga a abrir el código distribuido) o abierta con núcleo permisivo; documentarlo en un ADR (ver [[0001-monolito-modular]] como formato).
5. **Marca**: nombre y dominio propios; una búsqueda de anterioridades.
6. **Revisión legal** antes del primer cliente y ante cualquier reutilización de esquema de BD o textos.

## 9. Políticas relevantes para nuestro propio ecosistema de extensiones

Aunque la plataforma será un monolito modular ([[0001-monolito-modular]]), las políticas de Moodle sugieren reglas para **módulos de terceros/actividades como plugins** ([[0004-actividades-como-plugins]]):

| Política de Moodle | Adaptación sugerida |
|---|---|
| Ficheros obligatorios y validación (`validate`) | Manifiesto de módulo + validación automática en CI |
| Prefijo/nombre único registrado | Registro de identificadores de módulo y de claves de configuración por módulo |
| Privacy API obligatoria para integraciones externas | Contrato de datos personales exigido a todo módulo que guarde datos de usuario |
| Backup/restore obligatorio en actividades | Export/import por módulo como requisito de aceptación |
| Compatibilidad con versiones mantenidas y BD mínima | Matriz de versiones declarada en el manifiesto |
| Seguridad (guías por tipo de vulnerabilidad) | Lista de verificación y pruebas automáticas |
| Sin dependencias que obliguen al administrador a usar shell (`composer`) | Módulos empaquetados autocontenidos |
| Adopción de plugins huérfanos | Política de mantenimiento y de "propietario de módulo" |
| Reporte de seguridad para plugins | Canal y SLA de vulnerabilidades por módulo (el Marketplace lo tiene en hoja de ruta) |

## 10. Qué no pude verificar

- Texto de la *Marketplace Plugin Submission Guidelines*, *Commercial Listing Policy*, Términos de proveedor y Moodle Trademark Guidelines (documentos externos).
- Cualquier valoración legal (alcance real de la GPL sobre plugins, esquemas de BD, formatos de backup, marca descriptiva).
- Si los plugins de pago del Marketplace de hecho se distribuyen bajo GPL (la política general lo exige para los ficheros de interfaz; la página nueva dice que cada proveedor decide).
- Licencias de iconos y recursos gráficos del core (no se auditaron `pix/`).
- Qué parte del ecosistema de plugins usa `composer.json` con `license` (solo se vio el ejemplo oficial).

## Lecciones para la nueva plataforma

1. **Elegir y documentar la licencia antes de escribir código** y hacerlo en un ADR; si se elige propietaria, tratar el código de Moodle como **no reutilizable** y trabajar solo desde especificaciones y estándares.
2. **Aprovechar lo que Moodle hizo bien en políticas de ecosistema**: nombres únicos, manifiesto validado automáticamente, requisitos de privacidad y backup, avisos de compatibilidad por versión, política de adopción de huérfanos, reporte de seguridad.
3. **No depender de un único registro de extensiones**: el cambio Directorio -> Marketplace obligó a rehacer procesos; usar un paquete estándar (Composer/Packagist en PHP; Maven Central o un registro propio) y una API estable.
4. **Controlar la cadena de suministro**: SBOM, escáner de licencias y política de dependencias permitidas desde el primer commit.
5. **Evitar el conflicto "interfaz con el core debe ser GPL"** diseñando puntos de extensión como **API estable de red** (REST/eventos/webhooks) en lugar de enlazado en proceso; es una decisión de arquitectura con consecuencias de licencia **(consultar a un abogado)**.
6. **Proteger la marca propia** y no usar "Moodle" salvo asesoría legal.

## Rutas clave

Base: `/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/`.

| Ruta | Contenido |
|---|---|
| `devdocs_src/general/license.md` | Copyright, GPL v3 completa, licencia de plugins, marcas |
| `devdocs_src/general/community/plugincontribution/{index,checklist,codeprechecks,thirdpartylibraries,adoption,documentation,moodlemarketplaceapi,master2main}.md` | Proceso y requisitos de plugins |
| `devdocs_src/general/community/plugincontribution/{guardians,pluginsdirectory}/` | Guardians, API y actualizaciones del Directorio |
| `devdocs_src/general/community/roadmap/mktplc_roadmap.md` y `_roadmaps/mktplc_roadmap.png` | Hoja de ruta del Marketplace |
| `devdocs_src/general/development/policies/codingstyle/frankenstyle.md` | Frankenstyle |
| `devdocs_src/docs/apis/plugintypes/index.md`, `docs/apis/commonfiles/` | Tipos de plugin, nombres válidos, `thirdpartylibs.xml` |
| `devdocs_src/data/libraries.json` | 125 bibliotecas y licencias |
| `devdocs_src/docs/guides/composer/index.md` | Plugins por Composer (5.2) |
| `src/moodle/COPYING.txt`, `TRADEMARK.txt`, `README.md`, `lib/thirdpartylibs.xml` | Licencia, marca y terceros en el código |
| `src/moodle/admin/tool/installaddon/classes/installer.php` | Enlace al Marketplace |
