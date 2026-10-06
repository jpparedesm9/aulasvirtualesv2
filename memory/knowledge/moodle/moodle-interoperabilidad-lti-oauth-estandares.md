---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, interoperabilidad, lti, oauth2, scorm, xapi, badges, mobile]
---

# Moodle 5.0 - Interoperabilidad: LTI, OAuth2, estándares y móvil

Parte de [[moodle-00-mapa]]. Complementa [[moodle-webservices-api-externa]], [[moodle-ia-sms-comunicacion-pagos]] y [[moodle-admin-tools-catalogo]]. Para auth en general ver [[moodle-arquitectura-core]].

## 1. LTI (Learning Tools Interoperability)

Moodle implementa LTI en **dos direcciones** con dos plugins distintos. Esta es la distinción más importante.

| Rol | Plugin | Qué hace |
|---|---|---|
| **Moodle como plataforma/consumidor** (lanza herramientas externas) | `mod/lti` (actividad "Herramienta externa") | Lanza LTI 1.1, 1.3 y LTI 2 (legado); Deep Linking (`contentitem.php`); actúa como *Platform* LTI 1.3 con endpoints propios |
| **Moodle como herramienta/proveedor** (otra plataforma lanza cursos de Moodle) | `enrol/lti` | Publica cursos/actividades como herramientas; LTI 1.3 Advantage (y legado 1.1/2 con tablas `enrol_lti_lti2_*`) |
| Login con identidad LMS | `auth/lti` | Autentica usuarios que llegan por LTI |

### 1.1 `mod/lti` (Moodle = Platform)

Archivos: `mod/lti/launch.php`, `auth.php` (OIDC auth endpoint), `token.php` (token OAuth2 client-credentials para servicios), `certs.php` (JWKS), `openid-configuration.php`, `openid-registration.php` (Dynamic Registration), `contentitem.php`/`contentitem_return.php` (Deep Linking), `service.php`, `toolproxies.php`/`register.php` (LTI 2), `OAuth.php` (firmas LTI 1.1).

Tablas (`mod/lti/db/install.xml`): `lti`, `lti_types` (herramienta preconfigurada, a nivel sitio o curso), `lti_types_config`, `lti_types_categories`, `lti_coursevisible`, `lti_tool_proxies`, `lti_tool_settings`, `lti_submission`, `lti_access_tokens` (tokens de servicio), `ltiservice_gradebookservices`.

Servicios LTI Advantage y legados, como subplugins `ltiservice_*` en `mod/lti/service/`:

| Subplugin | Especificación | Recursos (`classes/local/resources`) |
|---|---|---|
| `gradebookservices` | **AGS** (Assignment and Grade Services) | `lineitems`, `lineitem`, `scores`, `results` |
| `memberships` | **NRPS** (Names and Role Provisioning) | `contextmemberships`, `linkmemberships` |
| `basicoutcomes` | LTI 1.1 Basic Outcomes | `basicoutcomes` |
| `profile`, `toolproxy`, `toolsettings` | LTI 2 (legado) | `profile`, `toolproxy`, `contextsettings`, `linksettings`, `systemsettings` |

Flujo LTI 1.3 resumido: registro (manual o dinámico) -> `lti_types` guarda `clientid`, claves y URLs -> lanzamiento: Moodle redirige a `login initiation` de la herramienta -> la herramienta llama a `mod/lti/auth.php` -> Moodle firma un `id_token` JWT (clave pública en `certs.php`) -> la herramienta pide token a `token.php` y usa AGS/NRPS con ese Bearer.

### 1.2 `enrol/lti` (Moodle = Tool)

- Clases LTI 1.3: `enrol/lti/classes/local/ltiadvantage/` con `entity/` (`application_registration`, `deployment`, `resource_link`, `context`, `user`, `ags_info`, `nrps_info`), `repository/`, `service/` (`application_registration_service`, `tool_deployment_service`, `tool_launch_service`), `lib/issuer_database`.
- Endpoints: `login.php` (OIDC), `launch.php`, `launch_deeplink.php`, `jwks.php`, `register.php`/`register_platform.php`, `manage_deployment.php`.
- Tablas LTI 1.3: `enrol_lti_app_registration`, `enrol_lti_deployment`, `enrol_lti_context`, `enrol_lti_resource_link`, `enrol_lti_user_resource_link`; tablas comunes: `enrol_lti_tools`, `enrol_lti_users`, `enrol_lti_tool_consumer_map`.
- Legado LTI 1.1/2: `enrol_lti_lti2_consumer`, `_tool_proxy`, `_context`, `_nonce`, `_resource_link`, `_share_key`, `_user_result` y `classes/tool_provider.php`, `data_connector.php`, `ims-blti/`.
- Sincroniza notas (`task/sync_grades`) y membresías (`task/sync_members`) hacia la plataforma origen mediante AGS y NRPS.

> [!tip] Idea clave
> Con LTI 1.3 Advantage tu plataforma puede integrarse en cualquier LMS (rol herramienta) **y** embeber herramientas de terceros (rol plataforma). Para una plataforma nueva, el rol más rentable es **herramienta + plataforma** con un único módulo LTI 1.3 bien aislado.

## 2. OAuth2

Moodle **no es proveedor OAuth2**; es **cliente** (usa servicios de otros) en `lib/classes/oauth2/`.

| Elemento | Detalle |
|---|---|
| Entidades | `issuer.php` (tabla `oauth2_issuer`), `endpoint.php` (`oauth2_endpoint`), `user_field_mapping.php` (`oauth2_user_field_mapping`), `system_account.php` (`oauth2_system_account`), `access_token.php` (`oauth2_access_token`), `refresh_token` (`oauth2_refresh_token`), `client.php` |
| Alcance del issuer | constantes `EVERYWHERE=1`, `LOGINONLY=2`, `SMTPWITHXOAUTH2=3`, `SERVICEONLY=0` |
| Servicios preconfigurados (`oauth2/service/`) | `google`, `microsoft`, `facebook`, `linkedin`, `clever`, `nextcloud`, `moodlenet`, `imsobv2p1` (Open Badges backpack), `custom` |
| Descubrimiento | `oauth2/discovery/` (lee `.well-known/openid-configuration`) |
| Admin | `admin/tool/oauth2/` (listar issuers, endpoints, mapeo de campos) |
| Uso | `auth/oauth2` (login social/OIDC), `repository` (Google Drive, OneDrive, Nextcloud, Dropbox), correo saliente SMTP con XOAUTH2, `badges` backpack, `moodlenet`, tarea `refresh_system_tokens_task` |

Un `issuer` se aprovecha para varias finalidades a la vez; el *system account* es una cuenta técnica con token propio (por ej. Nextcloud para `repository`).

## 3. MNet y XML-RPC

- `mnet/` sigue en el árbol (`environment.php`, `peer.php`, `publickey.php`, `remote_client.php`, `xmlrpc/`, `classes/`) con tablas `mnet_host`, `mnet_session`, `mnet_rpc`, `mnet_service`, `mnet_log`, etc. (ver `lib/db/install.xml`).
- Los plugins `auth_mnet`, `enrol_mnet` y `block_mnet_hosts` **fueron eliminados del core** (ver `UPGRADING.md`, líneas "Removed auth_mnet plugin from core", "Removed enrol_mnet plugin from core", "Removed block_mnet_hosts plugin from core"). Lo que queda es infraestructura heredada (`$CFG->mnet_dispatcher_mode`, `lib/phpxmlrpc/`).
- No existe protocolo `webservice_xmlrpc` en `webservice/` (solo `rest` y `soap`).

> [!warning] Estado
> MNet = **legado en extinción**. No es una referencia para la nueva plataforma; la federación moderna se hace con LTI 1.3, SAML/OIDC y APIs REST.

## 4. SCORM, IMS, xAPI, H5P

| Estándar | Dónde | Notas |
|---|---|---|
| SCORM 1.2/2004 + AICC | `mod/scorm` (`datamodels/`, `player.php`, `loadSCO.php`, `aicc.php`, `datamodel.php`) | Reproductor propio con API JS; tablas `scorm`, `scorm_scoes`, `scorm_scoes_data`, `scorm_scoes_value` (modelo de datos en `mod/scorm/db/install.xml`) |
| IMS Content Package | `mod/imscp` | Publicación de paquetes IMS |
| IMS Enterprise | `enrol/imsenterprise` | Importación XML de usuarios/cursos/matrículas |
| xAPI (4.2+) | `lib/xapi/` (`classes/api.php`, `handler.php`, `iri.php`, `state_store.php`, `local/statement`, `local/state`) | Tabla `xapi_states`; funciones WS `core_xapi_statement_post`, `core_xapi_get_state(s)`, `post_state`, `delete_state(s)` (`lib/xapi/classes/external/`) |
| H5P | `h5p/` (núcleo: tablas `h5p`, `h5p_libraries`, `h5p_library_dependencies`, `h5p_contents_libraries`, `h5p_libraries_cachedassets`), `mod/h5pactivity` (tablas `h5pactivity`, `h5pactivity_attempts`, `h5pactivity_attempts_results`), `contentbank` | `mod/h5pactivity/classes/xapi/handler.php` convierte sentencias xAPI de H5P en intentos/resultados |
| Banco de contenidos | `contentbank/` (`contentbank_content`) | Contenido reutilizable (H5P) |
| Videoconferencia | `mod/bigbluebuttonbn` | BigBlueButton |

xAPI en Moodle es **canal de entrada** (el plugin xAPI de un componente implementa `\core_xapi\handler` y recibe statements firmados por la sesión), no un LRS completo.

## 5. Open Badges, portafolios, repositorios, MoodleNet

- **Open Badges**: `badges/` (`badge`, `badge_issued`, `badge_criteria`, `badge_criteria_met`, `badge_manual_award`, `badge_alignment`, `badge_endorsement`, `badge_related`, `badge_backpack`, `badge_external*`); constantes `OPEN_BADGES_V1`, `OPEN_BADGES_V2`, `OPEN_BADGES_V2P1` (`lib/badgeslib.php`); endpoints JSON `badge_json.php`, `issuer_json.php`, `endorsement_json.php`; exportación a mochila (`backpack_api2p1.php`, usa OAuth2 `imsobv2p1`). En este checkout **no hay Open Badges 3.0**.
- **Portafolios** (`portfolio/`): solo `download`, `flickr`, `googledocs` en 5.0 (tablas `portfolio_instance*`, `portfolio_log`, `portfolio_tempdata`). Subsistema casi sin uso.
- **Repositorios** (`repository/`, 23 plugins): `upload`, `url`, `user`, `recent`, `coursefiles`, `contentbank`, `areafiles`, `filesystem`, `googledocs`, `onedrive`, `dropbox`, `nextcloud`, `webdav`, `s3`, `youtube`, `flickr`, `flickr_public`, `wikimedia`, `equella`, `merlot`...; el selector de archivos (`filepicker.php`) los unifica.
- **MoodleNet**: `moodlenet/` + `admin/tool/moodlenet` + `lib/classes/external/moodlenet_*` (`send_course`, `send_activity`, `get_share_info_activity`, `moodlenet_auth_check`); tabla `moodlenet_share_progress`; compartir curso/actividad hacia MoodleNet con OAuth2 (`oauth2/service/moodlenet.php`).

## 6. App móvil oficial (`admin/tool/mobile`)

Requisitos y mecanismos reales:

| Aspecto | Implementación |
|---|---|
| Activación | `$CFG->enablewebservices` + `enablemobilewebservice` (activa servicio `moodle_mobile_app`, ver [[moodle-webservices-api-externa]]) |
| Descubrimiento | `tool_mobile_get_public_config` (sin login) devuelve versión, logo, `typeoflogin`, `tool_mobile_minimumversion`, `iosappid`, `androidappid`, `setuplink`, `qrcodetype` |
| Configuración autenticada | `tool_mobile_get_config`: `forcelogout`, `disabledfeatures`, `custommenuitems`, `customlangstrings`, `filetypeexclusionlist`, `apppolicy`, `autologin*`, `autologouttime` |
| Tipos de login | `LOGIN_VIA_APP=1` (usuario/clave en la app + `login/token.php`), `LOGIN_VIA_BROWSER=2`, `LOGIN_VIA_EMBEDDED_BROWSER=3` (SSO/OIDC/SAML mediante `launch.php`) |
| QR | `QR_CODE_DISABLED/URL/LOGIN`; `LOGIN_QR_KEY_TTL=600` s |
| Autologin seguro | `tool_mobile_get_autologin_key` (clave de un solo uso `LOGIN_KEY_TTL=60` s, `create_user_key('tool_mobile', ...)`), exige HTTPS y bloquea administradores (`autologinnotallowedtoadmins`) |
| Versión mínima | `tool_mobile/minimumversion` fuerza actualizar la app |
| Push | `message/output/airnotifier` (`message_airnotifier_devices`, `user_devices` con `pushid`, `platform`, `publickey`) |
| Suscripción/Branding | `admin/tool/mobile/subscription.php`, `mobile.webmanifest.php` (PWA manifest) |
| Addons remotos | funciones `tool_mobile_get_plugins_supporting_mobile`, plantillas `mobile/` de cada plugin renderizadas en la app (`remoteaddons`) |

> [!info] "Appless"
> No se encontró en este código un modo "appless" específico; lo que existe es la web responsive del tema Boost y un manifiesto web (`mobile.webmanifest.php`). Se anota como no verificado.

## 7. Sincronización de matrículas y usuarios

| Mecanismo | Plugin | Notas |
|---|---|---|
| LDAP | `auth/ldap` (usuarios, `cli/sync_users.php`), `enrol/ldap` (cursos, roles, `sync_user_enrolments`) | Sincronización por cron y en login |
| BD externa | `enrol/database` (tareas `classes/task`) | Lee una tabla externa (SQL) |
| Fichero plano CSV | `enrol/flatfile` | Archivo programado |
| IMS Enterprise | `enrol/imsenterprise` | XML |
| Cohortes y meta | `enrol/cohort`, `enrol/meta` | Matrícula derivada |
| Otros | `enrol/lti`, `enrol/fee` (pagos), `enrol/paypal` (legado), `enrol/self`, `enrol/manual`, `enrol/guest` | `enrol/*/db/services.php` (manual, self, guest, meta) |
| Carga masiva | `admin/tool/uploaduser`, `admin/tool/uploadcourse` | CSV con previsualización |
| SSO | `auth/oauth2`, `auth/shibboleth`, `auth/lti`, `auth/email`, `auth/manual`, `auth/nologin` | Ver `auth/*` (también `auth/webservice` para tokens) |

## Lecciones para la nueva plataforma

- **LTI 1.3 Advantage es innegociable** para ser vendible a instituciones: implementar rol *tool* (lanzamiento, Deep Linking, AGS para devolver notas, NRPS para roster). Replicar las tablas `registration`, `deployment`, `context`, `resource_link`, `user_resource_link`; en Java usar `spring-security-oauth2` + librería JWT/JWKS (p. ej. Nimbus) y un módulo aislado `lti`.
- **Rol plataforma LTI** (embeber herramientas) puede ir en una fase 2; reproducir el esquema `lti_types` (registro de herramientas con alcance sitio/curso) y firmar `id_token` con rotación de claves JWKS.
- **OAuth2/OIDC como cliente** (Google, Microsoft, SAML vía broker) en Spring Security; modelar `issuer` + `endpoint` + `field_mapping` en BD para soportar proveedores adicionales sin código. Recomendado: delegar identidad a Keycloak/Auth0 en lugar de reescribir `auth/*`.
- **No replicar MNet, portafolios ni repositorios múltiples**; adoptar almacenamiento S3-compatible + selectores de archivo para 2-3 proveedores (Drive/OneDrive) vía OAuth2.
- **SCORM/H5P/xAPI**: SCORM 1.2/2004 sigue siendo exigido por el mercado corporativo; usar un reproductor open source embebido + endpoint de tracking. xAPI como bus de eventos de aprendizaje: guardar statements en tabla `xapi_statement` (jsonb en PostgreSQL) y exponer un endpoint LRS mínimo.
- **App móvil**: copiar el patrón de `tool_mobile` (endpoint público de configuración, versión mínima, login por navegador/OIDC con PKCE, QR de login de un solo uso con TTL corto, push) pero con **PWA en Next.js** como primera fase y OAuth2 PKCE en lugar de tokens permanentes.
- **Sincronización de matrículas**: ofrecer importador CSV y API SCIM/REST para sincronizar con SIS institucional; LDAP/BD directa solo bajo demanda del cliente (adaptadores opcionales).
- **Insignias**: modelar Open Badges **3.0** (Verifiable Credentials) desde el inicio, no 2.x; tabla `badge`, `badge_issued`, firmas con claves del emisor.

## Rutas clave en el código

- `mod/lti/` (`launch.php`, `auth.php`, `token.php`, `certs.php`, `contentitem.php`, `service/*`), `enrol/lti/classes/local/ltiadvantage/`, `auth/lti/`
- `lib/classes/oauth2/` (`issuer.php`, `client.php`, `service/*`, `discovery/`), `admin/tool/oauth2/`, `auth/oauth2/`
- `mnet/`, `lib/phpxmlrpc/`, `admin/settings/mnet.php`, `UPGRADING.md` (eliminación de auth_mnet/enrol_mnet)
- `mod/scorm/`, `mod/imscp/`, `mod/h5pactivity/`, `h5p/`, `lib/xapi/`, `contentbank/`, `mod/bigbluebuttonbn/`
- `badges/` (`lib/badgeslib.php` constantes OB), `portfolio/`, `repository/`, `moodlenet/`, `admin/tool/moodlenet/`
- `admin/tool/mobile/` (`classes/api.php`, `classes/external.php`, `launch.php`, `settings.php`), `message/output/airnotifier/`
- `enrol/ldap/`, `enrol/database/`, `enrol/flatfile/`, `enrol/imsenterprise/`, `auth/ldap/`, `admin/tool/uploaduser/`, `admin/tool/uploadcourse/`
