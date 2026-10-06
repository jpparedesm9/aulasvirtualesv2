---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, app-movil]
---

# App móvil oficial - Inventario de funciones WS (app 5.3.0 vs servicio `moodle_mobile_app` 5.0.11)

Parte del mapa [[moodle-00-mapa]]. Continúa [[moodle-profundo-app-movil-arquitectura-login]] (cómo llama la app) y precede a [[moodle-profundo-app-movil-offline-sync-push]] (qué hace con los datos). Corrige/valida [[moodle-profundo-contrato-app-movil-api]] (escrita sin ver la app) y [[moodle-ejecucion-api-webservices]]. Relacionadas: [[moodle-webservices-api-externa]], [[moodle-profundo-diseno-equivalente-spring-postgresql]].

> [!info] Fuentes y método
> **[código app]** = `moodlehq/moodleapp` HEAD `9d52da9` (versión `5.3.0`, `versioncode 53000`, `moodle.config.json:4-5`), leído en `scratchpad/moodleapp_src`. **[código servidor]** = Moodle 5.0.11 (`lib/db/services.php` y los `db/services.php` de cada plugin). **[no verificado]** = inferencia.
> Inventario extraído con script de solo lectura: se buscan en `src/**/*.ts` (sin tests) los literales entrecomillados con forma `<componente>_<verbo>_...` y se cruzan con las **753** funciones declaradas por el servidor más una lista manual de funciones ausentes del servidor 5.0 (`appfn.py`, `appfn2.py`, `classify.py` en el scratchpad). **No** se ejecutó la app. Las columnas "obligatoria" y "feature" son **heurísticas** (ver 2.2); el CSV completo está en `memory/attachments/moodle-lab/api/app-ws-functions.csv`.

> [!warning] Desfase de versiones
> La app clonada es la **5.3.0** (rama de desarrollo, `MOODLE_RELEASES['5.3']` es un valor temporal: `core/constants.ts:96`), mientras que el servidor del vault es **5.0.11**. Por eso hay funciones que la app llama y el servidor 5.0 no tiene (sección 3) y al revés. La app mantiene compatibilidad hacia atrás hasta Moodle 3.5 (`MINIMUM_MOODLE_VERSION = '3.5'`, `core/constants.ts:76`).

## 1. Resumen cuantitativo

| Métrica | Valor |
|---|---:|
| Funciones WS distintas que referencia la app (literales en código) | **378** |
| ...de ellas incluidas en el servicio `moodle_mobile_app` 5.0.11 | **346** |
| ...no incluidas en el servicio (ver sección 3) | 32 |
| Funciones del servicio móvil (servidor) | **425** |
| ...usadas por la app 5.3 | 346 (81 %) |
| ...que la app 5.3 **no** llama (ver sección 4) | **79** |
| Marcadas "obligatoria" por la heurística | 269 |
| Marcadas "opcional" (guardada con `wsAvailable`, log de vista, legado, posterior a 5.0, terceros) | 109 |

Comprobación aritmética: 346 + 79 = 425 [código app + servidor].

## 2. Cómo decide la app qué funciones necesita

### 2.1 Cinco mecanismos (de más a menos estricto)

| # | Mecanismo | Dónde | Efecto |
|---|---|---|---|
| 1 | **Pre-vuelo en `requestObservable`**: si ya hay `site info` y la función **no está** en `functions[]`, lanza `core.wsfunctionnotavailable` **sin hacer la petición** | `core/classes/sites/authenticated-site.ts:441-445` | Cualquier función no incluida en el servicio del servidor falla localmente. Es el contrato duro: el servicio define lo que la app *puede* llamar |
| 2 | `site.wsAvailable(nombre)` / `CoreSites.wsAvailableInCurrentSite` antes de mostrar la UI | `authenticated-site.ts:1092` (`!!infos.functionsByName[method]`); 46 funciones distintas (lista en 2.2) | La feature o el botón se **degradan** en vez de fallar |
| 3 | `site.canUseAdvancedFeature('enablebadges'...)` sobre `advancedfeatures[]` de `get_site_info` | `authenticated-site.ts:285-299` (por defecto `true` si falta) | Muestra/oculta módulos: `enablebadges`, `enablecompetencies`, `enableblogs`, `enablenotes`, `usecomments`, `usetags`, `enablecompletion`, `enableglobalsearch`, `enablecustomreports`, `messaging`, `messagingallusers`, `privatefiles` |
| 4 | `site.isVersionGreaterEqualThan('4.5')` sobre `version`/`release` de `get_site_info` | `authenticated-site.ts:1488`; ~75 usos | Cambia parámetros o comportamiento según versión (p. ej. `includeinlineattachments` en `mod_forum_get_discussion_posts` solo si >= 4.0, `forum.ts:636-638`) |
| 5 | **Opciones por curso**: `core_course_get_user_navigation_options` y `core_course_get_user_administration_options` | `addons/competency/.../course-option.ts:57`, `core/features/user/.../course-option.ts:40-68`, `addons/badges/.../user.ts:73`, `addons/blog/.../course-option.ts:64`, `addons/notes/.../course-option.ts:54` | El **servidor** decide qué pestañas (participantes, notas, badges, competencias, blogs, resumen) existen en cada curso; la app solo pinta |
| + | `tool_mobile_disabledfeatures` (admin) | `unauthenticated-site.ts:437-462` | El administrador apaga módulos/pantallas; ver [[moodle-profundo-app-movil-arquitectura-login]] sección 3.3 |

> [!important] Hallazgo: la app NO oculta una actividad por falta de sus funciones
> Los handlers de módulo (`AddonModQuizModuleHandler`, etc.) siempre están habilitados; si el servicio no incluyera `mod_quiz_*`, la actividad aparecería y fallaría con `wsfunctionnotavailable`. La única defensa fina es `wsAvailable` en las funciones **añadidas después** (columna "opcional" de abajo). Por eso el servidor mantiene el servicio móvil como lista cerrada y versionada junto al plugin.

### 2.2 Criterio de "obligatoria" vs "opcional" (heurística usada en el CSV)

| Valor | Criterio | Nº |
|---|---|---:|
| `si` | Llamada sin comprobación de disponibilidad: sin ella la feature falla | 269 |
| `no` + "guardada con wsAvailable" | Aparece en un `wsAvailable()`/`isXAvailable()` (lista completa abajo; son 46 nombres, 2 de ellos clasificados como "posterior a 5.0") | 44 |
| `no` + "registro de vista/log" | `*_view_*`/`log_*` enviados por `CoreCourseLogHelper.log` (`core/features/course/services/log-helper.ts:134`): si no hay red se encolan en la tabla `course_activity_log`; un error WS no bloquea la UI | 40 |
| `no` + "fallback/legado" | `mod_chat_*`, `mod_survey_*`, `mod_forum_get_forum_discussion_posts`, `..._discussions_paginated`: soporte para sitios antiguos o módulos retirados en 5.0 | 15 |
| `no` + "posterior a 5.0" | `core_courseformat_*`, `core_course_view_module_instance_list`, `core_badges_view_user_badges`, `mod_forum_set_read_state` (no existen en 5.0.11) | 6 |
| `no` + "terceros/Workplace" | `mod_certificate_*`, `tool_catalogue_*`, `tool_program_*` | 4 |
| `si` (ajax) | 8 funciones sin token por `/lib/ajax/service-nologin.php`: se usan antes del login | 8 |

Funciones **guardadas con `wsAvailable`** (la app comprueba su presencia antes de usarlas) [código app, `grep wsAvailable`]:

`core_badges_get_badge`, `core_block_get_dashboard_blocks`, `core_blog_get_entries`, `core_blog_update_entry`, `core_comment_add_comments`, `core_courseformat_get_overview_information`, `core_enrol_search_users`, `core_files_delete_draft_files`, `core_filters_get_all_states`, `core_h5p_get_trusted_h5p_file`, `core_message_get_conversations`, `core_message_get_self_conversation`, `core_message_get_unread_notification_count`, `core_message_mute_conversations`, `core_my_view_page`, `core_search_get_results`, `core_tag_get_tag_cloud`, `core_tag_get_tag_collections`, `core_tag_get_tagindex_per_area`, `core_user_update_private_files`, `core_user_update_user_device_public_key`, `core_xapi_statement_post`, `enrol_guest_validate_password`, `gradereport_user_get_access_information`, `mod_assign_remove_submission`, `mod_bigbluebuttonbn_meeting_info`, `mod_forum_delete_post`, `mod_forum_get_discussion_post`, `mod_forum_get_discussion_posts`, `mod_forum_get_forum_access_information`, `mod_forum_get_forum_discussions`, `mod_forum_set_pin_state`, `mod_forum_set_read_state`, `mod_forum_update_discussion_post`, `mod_glossary_delete_entry`, `mod_glossary_update_entry`, `mod_h5pactivity_get_h5pactivities_by_courses`, `mod_h5pactivity_get_user_attempts`, `mod_h5pactivity_log_report_viewed`, `mod_quiz_get_user_quiz_attempts`, `mod_scorm_get_scorm_access_information`, `report_insights_action_executed`, `tool_dataprivacy_get_data_requests`, `tool_mobile_call_external_functions`, `tool_policy_get_user_acceptances`, `tool_policy_set_acceptances_status`.

(Referencias puntuales: `badges.ts:234`, `forum.ts:335,347,548,786,1209`, `messages.ts:1537,1567,1585`, `notifications.ts:279`, `quiz.ts:1131`, `scorm.ts:493`, `h5pactivity.ts:74,848,893`, `blog.ts:57,286`, `dashboard.ts:233`, `courses.ts:1197`, `global-search.ts:107`, `tag.ts:58-60`, `policy.ts:211`, `dataprivacy.ts:42`, `xapi.ts:65`, `authenticated-site.ts:898`.)

## 3. Funciones que la app llama y NO están en el servicio móvil de 5.0.11 (32)

| Grupo | Funciones | Por qué |
|---|---|---|
| Pre-login por AJAX (no usan token; `ajax => true, loginrequired => false`) | `core_auth_request_password_reset`, `core_auth_resend_confirmation_email`, `core_auth_is_minor`, `core_auth_is_age_digital_consent_verification_enabled`, `auth_email_get_signup_settings`, `auth_email_signup_user`, `core_output_load_fontawesome_icon_system_map` | Están declaradas en `lib/db/services.php:45-76,1721` y `auth/email/db/services.php:29-44` **sin** `services => [moodle_mobile_app]`: se alcanzan por `/lib/ajax/service-nologin.php` (`core/services/ws.ts:476`), que no mira el servicio. (`tool_mobile_get_public_config` también es AJAX sin login pero **sí** está en el servicio) |
| Posteriores a 5.0 | `core_courseformat_get_overview_information`, `core_courseformat_view_overview_information`, `core_courseformat_log_view_overview_information`, `core_course_view_module_instance_list`, `core_badges_view_user_badges`, `mod_forum_set_read_state` | Llegan en 5.1-5.3; la app 5.3 los usa tras `wsAvailable`/versión (`course-overview.ts:51`, `forum-ws.ts:112`) |
| Módulos retirados del core en 5.0 | `mod_chat_*` (8), `mod_survey_*` (4) | `mod/chat` y `mod/survey` ya no existen en el árbol 5.0 (`ls mod/`); la app aún los trae para sitios <= 4.5 |
| Legado de foros | `mod_forum_get_forum_discussion_posts`, `mod_forum_get_forum_discussions_paginated` | Sustituidas por `mod_forum_get_discussion_posts` y `mod_forum_get_forum_discussions` (`forum.ts:636,779`); no existen en 5.0 |
| Plugins externos | `mod_certificate_*`, `tool_catalogue_get_user_catalogue`, `tool_program_get_user_programs` | Plugins de terceros/Workplace (`core/services/sites.ts:1081-1082`) |

> [!tip] Lectura para la nueva plataforma
> Ninguna función **crítica** del flujo estudiante falta en el servidor 5.0: todo lo ausente es pre-login (que se sirve por otro camino), posterior o retirado.

## 4. Funciones del servicio móvil que la app 5.3 NO llama (79)

Existen en el servicio (`MOODLE_OFFICIAL_MOBILE_SERVICE`) pero la app oficial no las referencia. Son candidatas a **no** replicar para una app de estudiante (se agrupan por motivo probable; el motivo es **[no verificado]**: la app puede usarlas en una rama futura o servirlas a apps de terceros/docentes).

| Grupo | Funciones |
|---|---|
| Calificar/gestionar entregas (rol docente, no implementado en la app) | `mod_assign_save_grade`, `mod_assign_save_grades`, `mod_assign_lock_submissions`, `mod_assign_unlock_submissions`, `mod_assign_revert_submissions_to_draft`, `mod_assign_reveal_identities`, `mod_assign_save_user_extensions`, `mod_assign_set_user_flags`, `mod_assign_get_user_flags`, `mod_assign_get_participant`, `core_grades_get_gradable_users`, `core_grades_get_gradeitems`, `core_grades_get_groups_for_selector`, `core_grades_grader_gradingpanel_point_fetch/store`, `core_grades_grader_gradingpanel_scale_fetch/store`, `gradereport_grader_get_users_in_report`, `gradereport_singleview_get_grade_items_for_search_widget` |
| Funciones sustituidas por otra | `core_course_get_updates_since` (la app usa `core_course_check_updates`), `core_message_get_unread_conversations_count` (usa `..._conversation_counts`), `message_popup_get_popup_notifications` y `message_popup_get_unread_popup_notification_count` (la app usa `core_message_get_messages` y `core_message_get_unread_notification_count`), `core_get_component_strings` (la app trae su propio `lang.json` + `tool_mobile_customlangstrings`), `core_files_get_unused_draft_itemid` (la app sube con `itemid=0` a `webservice/upload.php`) |
| Foros: suscripción y leídos | `mod_forum_set_subscription_state`, `mod_forum_mark_posts_read` (la 5.3 estrena `mod_forum_set_read_state`) |
| Glosario: vistas por autor/término/pendientes | `mod_glossary_get_authors`, `..._get_entries_by_author_id`, `..._get_entries_by_term`, `..._get_entries_to_approve` |
| Competencias/portafolio de evidencias | `core_competency_delete_evidence`, `..._get_scale_values`, `..._grade_competency_in_course`, `..._list_course_competencies`, `..._user_competency_viewed`, `tool_lp_data_for_user_evidence_list_page`, `tool_lp_data_for_user_evidence_page` |
| Grupos | `core_group_get_course_groups`, `core_group_get_course_groupings`, `core_group_get_groups_for_selector` (la app usa `core_group_get_activity_allowed_groups` y `core_group_get_course_user_groups`) |
| Mensajería avanzada | `core_message_get_blocked_users`, `core_message_get_unsent_message`, `core_message_message_processor_config_form`, `core_message_search_contacts`, `message_airnotifier_are_notification_preferences_configured` |
| Calendario | `core_calendar_create_calendar_events`, `core_calendar_get_calendar_export_token`, `core_calendar_update_event_start_day` (la app crea eventos con `core_calendar_submit_create_update_form`) |
| IA y editor | `core_ai_get_policy_status`, `core_ai_set_policy_status`, `aiplacement_courseassist_explain_text`, `aiplacement_courseassist_summarise_text`, `aiplacement_editor_generate_image`, `aiplacement_editor_generate_text`, `editor_tiny_get_configuration`, `tiny_premium_get_api_key` |
| Otros | `core_block_fetch_addable_blocks`, `core_blog_get_access_information`, `core_question_update_flag`, `core_search_get_top_results`, `core_table_get_dynamic_table_content`, `core_tag_get_tag_areas`, `core_tag_get_tagindex`, `core_user_set_user_preferences`, `core_xapi_delete_states`, `mod_bigbluebuttonbn_can_join`, `..._completion_validate`, `..._get_recordings_to_import`, `..._update_recording`, `mod_lesson_get_user_attempt_grade`, `mod_lesson_get_user_grade`, `mod_scorm_get_scorm_sco_tracks`, `tool_analytics_potential_contexts`, `tool_mobile_get_tokens_for_qr_login`, `tool_mobile_validate_subscription_key`, `tool_moodlenet_search_courses`, `tool_moodlenet_verify_webfinger` |

> [!important] Hallazgo sobre el QR de login
> `tool_mobile_get_tokens_for_qr_login` **no se referencia en ningún lugar de `src/`** de la app 5.3 y tampoco se lee el parámetro `qrlogin` (grep sin resultados). La app solo sabe procesar `moodlemobile://token=...` y `moodlemobile://<url>?token=...&privatetoken=...&redirect=...` (`core/services/urlschemes.ts:410-463`). El servidor genera el QR como `moodlemobile://<wwwroot>?qrlogin=<clave>&userid=<id>` (`admin/tool/mobile/classes/api.php:785-786`). Conclusión: [código app + servidor] en esta revisión de la app el QR de tipo "login" **no completa el inicio de sesión por sí mismo**; el QR "solo URL" sí funciona (abre el flujo de alta de sitio). Si esto es una regresión o va por otra ruta (p. ej. página web intermedia) es **[no verificado]**.

## 5. Inventario completo por feature

Leyenda: **Oblig.** = `si` obligatoria / `no` opcional según 2.2. **Servicio** = incluida en `moodle_mobile_app` 5.0.11. **Uso** = primer punto de llamada en `moodleapp/src` (archivo:línea). Las 378 filas están también en el CSV.

| Feature | Total | Oblig. (si) | Opcionales (no) | En servicio móvil |
|---|---:|---:|---:|---:|
| Archivos | 6 | 4 | 2 | 6 |
| Base de datos (data) | 11 | 10 | 1 | 11 |
| BigBlueButton | 6 | 4 | 2 | 6 |
| Blog | 6 | 3 | 3 | 6 |
| Bloques | 4 | 3 | 1 | 4 |
| Búsqueda global | 3 | 1 | 2 | 3 |
| Calendario | 12 | 12 | 0 | 12 |
| Calificaciones | 6 | 3 | 3 | 6 |
| Calificación por pares (ratings) | 2 | 2 | 0 | 2 |
| Chat (retirado) | 9 | 0 | 9 | 0 |
| Comentarios | 3 | 2 | 1 | 3 |
| Competencias | 10 | 10 | 0 | 10 |
| Consulta (choice) | 6 | 5 | 1 | 6 |
| Cuestionarios (quiz) | 19 | 14 | 5 | 19 |
| Cursos | 17 | 12 | 5 | 13 |
| Cursos - sincronización/prefetch | 1 | 1 | 0 | 1 |
| Dashboard | 1 | 0 | 1 | 1 |
| Encuesta (survey, retirada) | 4 | 0 | 4 | 0 |
| Etiquetas | 3 | 0 | 3 | 3 |
| Feedback | 14 | 13 | 1 | 14 |
| Filtros | 2 | 1 | 1 | 2 |
| Finalización | 4 | 4 | 0 | 4 |
| Foros | 19 | 7 | 12 | 16 |
| Glosario | 14 | 10 | 4 | 14 |
| Grupos | 3 | 3 | 0 | 3 |
| H5P | 8 | 3 | 5 | 8 |
| Informes | 6 | 3 | 3 | 6 |
| Insignias | 4 | 2 | 2 | 3 |
| LTI | 3 | 2 | 1 | 3 |
| Lección | 15 | 14 | 1 | 15 |
| Login y descubrimiento | 14 | 13 | 1 | 7 |
| Matrícula | 8 | 6 | 2 | 8 |
| Mensajería | 32 | 29 | 3 | 32 |
| Notas privadas | 4 | 3 | 1 | 4 |
| Notificaciones | 5 | 4 | 1 | 5 |
| Plugins de terceros / Workplace | 4 | 0 | 4 | 0 |
| Políticas | 2 | 0 | 2 | 2 |
| Privacidad de datos | 5 | 4 | 1 | 5 |
| Push / dispositivos | 6 | 5 | 1 | 6 |
| Recursos (book/folder/imscp/label/page/resource/url) | 13 | 7 | 6 | 13 |
| SCORM | 8 | 5 | 3 | 8 |
| Taller (workshop) | 19 | 17 | 2 | 19 |
| Tareas (assign) | 14 | 10 | 4 | 14 |
| Usuarios y perfil | 8 | 6 | 2 | 8 |
| Wiki | 10 | 8 | 2 | 10 |
| xAPI | 5 | 4 | 1 | 5 |
| **Total** | **378** | **269** | **109** | **346** |

### Archivos

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_files_delete_draft_files` | no | si | `core/features/fileuploader/services/fileuploader.ts:132` | guardada con wsAvailable: la UI se degrada si falta |
| `core_files_get_files` | si | si | `addons/privatefiles/services/privatefiles.ts:90` |  |
| `core_user_add_user_private_files` | si | si | `addons/privatefiles/services/privatefiles.ts:362` |  |
| `core_user_get_private_files_info` | si | si | `addons/privatefiles/services/privatefiles.ts:169` |  |
| `core_user_prepare_private_files_for_edition` | si | si | `addons/privatefiles/services/privatefiles.ts:375` |  |
| `core_user_update_private_files` | no | si | `addons/privatefiles/services/privatefiles.ts:384` | guardada con wsAvailable: la UI se degrada si falta |

### Base de datos (data)

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `mod_data_add_entry` | si | si | `addons/mod/data/services/data.ts:165` |  |
| `mod_data_approve_entry` | si | si | `addons/mod/data/services/data.ts:244` |  |
| `mod_data_delete_entry` | si | si | `addons/mod/data/services/data.ts:337` |  |
| `mod_data_get_data_access_information` | si | si | `addons/mod/data/services/data.ts:633` |  |
| `mod_data_get_databases_by_courses` | si | si | `addons/mod/data/services/data.ts:556` |  |
| `mod_data_get_entries` | si | si | `addons/mod/data/services/data.ts:672` |  |
| `mod_data_get_entry` | si | si | `addons/mod/data/services/data.ts:730` |  |
| `mod_data_get_fields` | si | si | `addons/mod/data/services/data.ts:782` |  |
| `mod_data_search_entries` | si | si | `addons/mod/data/components/index/index.ts:576` |  |
| `mod_data_update_entry` | si | si | `addons/mod/data/services/data.ts:459` |  |
| `mod_data_view_database` | no | si | `addons/mod/data/components/index/index.ts:554` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |

### BigBlueButton

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `mod_bigbluebuttonbn_end_meeting` | si | si | `addons/mod/bigbluebuttonbn/services/bigbluebuttonbn.ts:58` |  |
| `mod_bigbluebuttonbn_get_bigbluebuttonbns_by_courses` | si | si | `addons/mod/bigbluebuttonbn/services/bigbluebuttonbn.ts:83` |  |
| `mod_bigbluebuttonbn_get_join_url` | si | si | `addons/mod/bigbluebuttonbn/services/bigbluebuttonbn.ts:123` |  |
| `mod_bigbluebuttonbn_get_recordings` | si | si | `addons/mod/bigbluebuttonbn/services/bigbluebuttonbn.ts:238` |  |
| `mod_bigbluebuttonbn_meeting_info` | no | si | `addons/mod/bigbluebuttonbn/services/bigbluebuttonbn.ts:174` | guardada con wsAvailable: la UI se degrada si falta |
| `mod_bigbluebuttonbn_view_bigbluebuttonbn` | no | si | `addons/mod/bigbluebuttonbn/components/index/index.ts:320` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |

### Blog

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_blog_add_entry` | si | si | `addons/blog/services/blog.ts:147` |  |
| `core_blog_delete_entry` | si | si | `addons/blog/services/blog.ts:260` |  |
| `core_blog_get_entries` | no | si | `addons/blog/services/blog.ts:57` | guardada con wsAvailable: la UI se degrada si falta |
| `core_blog_prepare_entry_for_edition` | si | si | `addons/blog/services/blog.ts:222` |  |
| `core_blog_update_entry` | no | si | `addons/blog/services/blog.ts:205` | guardada con wsAvailable: la UI se degrada si falta |
| `core_blog_view_entries` | no | si | `addons/blog/services/blog.ts:303` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |

### Bloques

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `block_recentlyaccesseditems_get_recent_items` | si | si | `addons/block/recentlyaccesseditems/services/recentlyaccesseditems.ts:54` |  |
| `block_starredcourses_get_starred_courses` | si | si | `addons/block/starredcourses/services/starredcourses.ts:51` |  |
| `core_block_get_course_blocks` | si | si | `core/features/course/services/course.ts:391` |  |
| `core_block_get_dashboard_blocks` | no | si | `core/features/courses/services/dashboard.ts:111` | guardada con wsAvailable: la UI se degrada si falta |

### Búsqueda global

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_search_get_results` | no | si | `core/features/search/services/global-search.ts:107` | guardada con wsAvailable: la UI se degrada si falta |
| `core_search_get_search_areas_list` | si | si | `core/features/search/services/global-search.ts:158` |  |
| `core_search_view_results` | no | si | `addons/mod/forum/pages/search/search.ts:129` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |

### Calendario

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_calendar_delete_calendar_events` | si | si | `addons/calendar/services/calendar.ts:237` |  |
| `core_calendar_get_action_events_by_course` | si | si | `addons/block/timeline/services/timeline.ts:74` |  |
| `core_calendar_get_action_events_by_courses` | si | si | `addons/block/timeline/services/timeline.ts:128` |  |
| `core_calendar_get_action_events_by_timesort` | si | si | `addons/block/timeline/services/timeline.ts:191` |  |
| `core_calendar_get_allowed_event_types` | si | si | `addons/calendar/services/calendar.ts:504` |  |
| `core_calendar_get_calendar_access_information` | si | si | `addons/calendar/services/calendar.ts:424` |  |
| `core_calendar_get_calendar_day_view` | si | si | `addons/calendar/services/calendar.ts:833` |  |
| `core_calendar_get_calendar_event_by_id` | si | si | `addons/calendar/services/calendar.ts:661` |  |
| `core_calendar_get_calendar_events` | si | si | `addons/calendar/services/calendar.ts:634` |  |
| `core_calendar_get_calendar_monthly_view` | si | si | `addons/calendar/components/calendar/calendar.ts:128` |  |
| `core_calendar_get_calendar_upcoming_view` | si | si | `addons/calendar/components/upcoming-events/upcoming-events.ts:118` |  |
| `core_calendar_submit_create_update_form` | si | si | `addons/calendar/services/calendar.ts:1737` |  |

### Calificaciones

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `gradereport_overview_get_course_grades` | si | si | `core/features/grades/services/grades.ts:245` |  |
| `gradereport_overview_view_grade_report` | no | si | `core/features/grades/services/grades.ts:385` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |
| `gradereport_user_get_access_information` | no | si | `core/features/grades/services/grades.ts:397` | guardada con wsAvailable: la UI se degrada si falta |
| `gradereport_user_get_grade_items` | si | si | `core/features/grades/services/grades.ts:173` |  |
| `gradereport_user_get_grades_table` | si | si | `core/features/grades/services/grades.ts:219` |  |
| `gradereport_user_view_grade_report` | no | si | `core/features/grades/services/grades.ts:365` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |

### Calificación por pares (ratings)

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_rating_add_rating` | si | si | `core/features/rating/services/rating.ts:183` |  |
| `core_rating_get_item_ratings` | si | si | `core/features/rating/services/rating.ts:249` |  |

### Chat (retirado)

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `mod_chat_get_chat_latest_messages` | no | no | `addons/mod/chat/services/chat.ts:172` | fallback/legado: la app conserva soporte para sitios antiguos o módulos retirados |
| `mod_chat_get_chat_users` | no | no | `addons/mod/chat/services/chat.ts:233` | fallback/legado: la app conserva soporte para sitios antiguos o módulos retirados |
| `mod_chat_get_chats_by_courses` | no | no | `addons/mod/chat/services/chat.ts:56` | fallback/legado: la app conserva soporte para sitios antiguos o módulos retirados |
| `mod_chat_get_session_messages` | no | no | `addons/mod/chat/services/chat.ts:305` | fallback/legado: la app conserva soporte para sitios antiguos o módulos retirados |
| `mod_chat_get_sessions` | no | no | `addons/mod/chat/services/chat.ts:266` | fallback/legado: la app conserva soporte para sitios antiguos o módulos retirados |
| `mod_chat_login_user` | no | no | `addons/mod/chat/services/chat.ts:75` | fallback/legado: la app conserva soporte para sitios antiguos o módulos retirados |
| `mod_chat_send_chat_message` | no | no | `addons/mod/chat/services/chat.ts:145` | fallback/legado: la app conserva soporte para sitios antiguos o módulos retirados |
| `mod_chat_view_chat` | no | no | `addons/mod/chat/components/index/index.ts:79` | fallback/legado: la app conserva soporte para sitios antiguos o módulos retirados |
| `mod_chat_view_sessions` | no | no | `addons/mod/chat/services/chat.ts:120` | fallback/legado: la app conserva soporte para sitios antiguos o módulos retirados |

### Comentarios

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_comment_add_comments` | no | si | `core/features/comments/services/comments.ts:188` | guardada con wsAvailable: la UI se degrada si falta |
| `core_comment_delete_comments` | si | si | `core/features/comments/services/comments.ts:320` |  |
| `core_comment_get_comments` | si | si | `core/features/comments/services/comments.ts:412` |  |

### Competencias

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_competency_competency_viewed` | si | si | `addons/competency/services/competency.ts:583` |  |
| `core_competency_user_competency_plan_viewed` | si | si | `addons/competency/services/competency.ts:525` |  |
| `core_competency_user_competency_viewed_in_course` | si | si | `addons/competency/services/competency.ts:561` |  |
| `core_competency_user_competency_viewed_in_plan` | si | si | `addons/competency/services/competency.ts:526` |  |
| `tool_lp_data_for_course_competencies_page` | si | si | `addons/competency/services/competency.ts:397` |  |
| `tool_lp_data_for_plan_page` | si | si | `addons/competency/services/competency.ts:223` |  |
| `tool_lp_data_for_plans_page` | si | si | `addons/competency/services/competency.ts:199` |  |
| `tool_lp_data_for_user_competency_summary` | si | si | `addons/competency/services/competency.ts:330` |  |
| `tool_lp_data_for_user_competency_summary_in_course` | si | si | `addons/competency/services/competency.ts:294` |  |
| `tool_lp_data_for_user_competency_summary_in_plan` | si | si | `addons/competency/services/competency.ts:252` |  |

### Consulta (choice)

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `mod_choice_delete_choice_responses` | si | si | `addons/mod/choice/services/choice.ts:173` |  |
| `mod_choice_get_choice_options` | si | si | `addons/mod/choice/services/choice.ts:274` |  |
| `mod_choice_get_choice_results` | si | si | `addons/mod/choice/services/choice.ts:310` |  |
| `mod_choice_get_choices_by_courses` | si | si | `addons/mod/choice/services/choice.ts:243` |  |
| `mod_choice_submit_choice_response` | si | si | `addons/mod/choice/services/choice.ts:453` |  |
| `mod_choice_view_choice` | no | si | `addons/mod/choice/components/index/index.ts:394` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |

### Cuestionarios (quiz)

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `mod_quiz_get_attempt_access_information` | si | si | `addons/mod/quiz/services/quiz.ts:190` |  |
| `mod_quiz_get_attempt_data` | si | si | `addons/mod/quiz/services/quiz.ts:249` |  |
| `mod_quiz_get_attempt_review` | si | si | `addons/mod/quiz/services/quiz.ts:536` |  |
| `mod_quiz_get_attempt_summary` | si | si | `addons/mod/quiz/services/quiz.ts:585` |  |
| `mod_quiz_get_combined_review_options` | si | si | `addons/mod/quiz/services/quiz.ts:643` |  |
| `mod_quiz_get_quiz_access_information` | si | si | `addons/mod/quiz/services/quiz.ts:910` |  |
| `mod_quiz_get_quiz_feedback_for_grade` | si | si | `addons/mod/quiz/services/quiz.ts:704` |  |
| `mod_quiz_get_quiz_required_qtypes` | si | si | `addons/mod/quiz/services/quiz.ts:974` |  |
| `mod_quiz_get_quizzes_by_courses` | si | si | `addons/mod/quiz/services/quiz.ts:844` |  |
| `mod_quiz_get_user_attempts` | si | si | `addons/mod/quiz/services/quiz.ts:1156` |  |
| `mod_quiz_get_user_best_grade` | si | si | `addons/mod/quiz/services/quiz.ts:1205` |  |
| `mod_quiz_get_user_quiz_attempts` | no | si | `addons/mod/quiz/services/quiz.ts:1131` | guardada con wsAvailable: la UI se degrada si falta |
| `mod_quiz_process_attempt` | si | si | `addons/mod/quiz/services/quiz.ts:1809` |  |
| `mod_quiz_save_attempt` | si | si | `addons/mod/quiz/services/quiz.ts:1961` |  |
| `mod_quiz_start_attempt` | si | si | `addons/mod/quiz/services/quiz.ts:2017` |  |
| `mod_quiz_view_attempt` | no | si | `addons/mod/quiz/services/quiz.ts:1662` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |
| `mod_quiz_view_attempt_review` | no | si | `addons/mod/quiz/services/quiz.ts:1684` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |
| `mod_quiz_view_attempt_summary` | no | si | `addons/mod/quiz/services/quiz.ts:1717` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |
| `mod_quiz_view_quiz` | no | si | `addons/mod/quiz/components/index/index.ts:402` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |

### Cursos

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_course_get_categories` | si | si | `core/features/courses/services/courses.ts:147` |  |
| `core_course_get_contents` | si | si | `core/features/course/services/course.ts:525` | núcleo: login/listado de cursos |
| `core_course_get_course_module` | si | si | `core/features/course/services/course.ts:650` | núcleo: login/listado de cursos |
| `core_course_get_course_module_by_instance` | si | si | `core/features/course/services/course.ts:713` | núcleo: login/listado de cursos |
| `core_course_get_courses` | si | si | `core/features/courses/services/courses.ts:356` | núcleo: login/listado de cursos |
| `core_course_get_courses_by_field` | si | si | `core/features/courses/services/courses.ts:526` | núcleo: login/listado de cursos |
| `core_course_get_enrolled_courses_by_timeline_classification` | si | si | `core/features/courses/services/courses.ts:623` | núcleo: login/listado de cursos |
| `core_course_get_recent_courses` | si | si | `core/features/courses/services/courses.ts:712` |  |
| `core_course_get_user_administration_options` | si | si | `core/features/courses/services/courses.ts:776` | núcleo: login/listado de cursos |
| `core_course_get_user_navigation_options` | si | si | `core/features/courses/services/courses.ts:847` | núcleo: login/listado de cursos |
| `core_course_search_courses` | si | si | `core/features/courses/services/courses.ts:1235` |  |
| `core_course_set_favourite_courses` | si | si | `core/features/courses/services/courses.ts:1260` |  |
| `core_course_view_course` | no | si | `core/features/sitehome/pages/index/index.ts:89` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea; núcleo: login/listado de cursos |
| `core_course_view_module_instance_list` | no | no | `core/features/course/services/course.ts:1197` | función posterior a 5.0 (app 5.3 la usa condicionada por versión o wsAvailable) |
| `core_courseformat_get_overview_information` | no | no | `core/features/course/services/course-overview.ts:51` | función posterior a 5.0 (app 5.3 la usa condicionada por versión o wsAvailable) |
| `core_courseformat_log_view_overview_information` | no | no | `core/features/course/services/course-overview.ts:162` | función posterior a 5.0 (app 5.3 la usa condicionada por versión o wsAvailable) |
| `core_courseformat_view_overview_information` | no | no | `core/features/course/pages/overview/overview.ts:83` | función posterior a 5.0 (app 5.3 la usa condicionada por versión o wsAvailable) |

### Cursos - sincronización/prefetch

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_course_check_updates` | si | si | `core/features/course/services/module-prefetch-delegate.ts:280` | núcleo: login/listado de cursos |

### Dashboard

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_my_view_page` | no | si | `core/features/courses/services/courses.ts:1197` | guardada con wsAvailable: la UI se degrada si falta |

### Encuesta (survey, retirada)

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `mod_survey_get_questions` | no | no | `addons/mod/survey/services/survey.ts:62` | fallback/legado: la app conserva soporte para sitios antiguos o módulos retirados |
| `mod_survey_get_surveys_by_courses` | no | no | `addons/mod/survey/services/survey.ts:113` | fallback/legado: la app conserva soporte para sitios antiguos o módulos retirados |
| `mod_survey_submit_answers` | no | no | `addons/mod/survey/services/survey.ts:259` | fallback/legado: la app conserva soporte para sitios antiguos o módulos retirados |
| `mod_survey_view_survey` | no | no | `addons/mod/survey/components/index/index.ts:172` | fallback/legado: la app conserva soporte para sitios antiguos o módulos retirados |

### Etiquetas

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_tag_get_tag_cloud` | no | si | `core/features/tag/services/tag.ts:59` | guardada con wsAvailable: la UI se degrada si falta |
| `core_tag_get_tag_collections` | no | si | `core/features/tag/services/tag.ts:60` | guardada con wsAvailable: la UI se degrada si falta |
| `core_tag_get_tagindex_per_area` | no | si | `core/features/tag/services/tag.ts:58` | guardada con wsAvailable: la UI se degrada si falta |

### Feedback

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `mod_feedback_get_analysis` | si | si | `addons/mod/feedback/services/feedback.ts:336` |  |
| `mod_feedback_get_current_completed_tmp` | si | si | `addons/mod/feedback/services/feedback.ts:449` |  |
| `mod_feedback_get_feedback_access_information` | si | si | `addons/mod/feedback/services/feedback.ts:547` |  |
| `mod_feedback_get_feedbacks_by_courses` | si | si | `addons/mod/feedback/services/feedback.ts:608` |  |
| `mod_feedback_get_finished_responses` | si | si | `addons/mod/feedback/services/feedback.ts:506` |  |
| `mod_feedback_get_items` | si | si | `addons/mod/feedback/services/feedback.ts:661` |  |
| `mod_feedback_get_last_completed` | si | si | `addons/mod/feedback/services/feedback.ts:1086` |  |
| `mod_feedback_get_non_respondents` | si | si | `addons/mod/feedback/services/feedback.ts:703` |  |
| `mod_feedback_get_page_items` | si | si | `addons/mod/feedback/services/feedback.ts:743` |  |
| `mod_feedback_get_responses_analysis` | si | si | `addons/mod/feedback/services/feedback.ts:881` |  |
| `mod_feedback_get_unfinished_responses` | si | si | `addons/mod/feedback/services/feedback.ts:495` |  |
| `mod_feedback_launch_feedback` | si | si | `addons/mod/feedback/services/feedback.ts:925` |  |
| `mod_feedback_process_page` | si | si | `addons/mod/feedback/services/feedback.ts:1230` |  |
| `mod_feedback_view_feedback` | no | si | `addons/mod/feedback/components/index/index.ts:162` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |

### Filtros

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_filters_get_all_states` | no | si | `core/features/filter/services/filter.ts:88` | guardada con wsAvailable: la UI se degrada si falta |
| `core_filters_get_available_in_context` | si | si | `core/features/filter/services/filter.ts:382` |  |

### Finalización

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_completion_get_activities_completion_status` | si | si | `core/features/course/services/course.ts:296` |  |
| `core_completion_get_course_completion_status` | si | si | `addons/coursecompletion/services/coursecompletion.ts:166` |  |
| `core_completion_mark_course_self_completed` | si | si | `addons/coursecompletion/services/coursecompletion.ts:301` |  |
| `core_completion_update_activity_completion_status_manually` | si | si | `core/features/course/services/course.ts:1281` |  |

### Foros

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `mod_forum_add_discussion` | si | si | `addons/mod/forum/services/forum.ts:238` |  |
| `mod_forum_add_discussion_post` | si | si | `addons/mod/forum/components/post/post.ts:364` |  |
| `mod_forum_can_add_discussion` | si | si | `addons/mod/forum/services/forum.ts:272` |  |
| `mod_forum_delete_post` | no | si | `addons/mod/forum/components/post/post.ts:197` | guardada con wsAvailable: la UI se degrada si falta |
| `mod_forum_get_discussion_post` | no | si | `addons/mod/forum/services/forum.ts:335` | guardada con wsAvailable: la UI se degrada si falta |
| `mod_forum_get_discussion_posts` | no | si | `addons/mod/forum/services/forum.ts:347` | guardada con wsAvailable: la UI se degrada si falta |
| `mod_forum_get_forum_access_information` | no | si | `addons/mod/forum/services/forum.ts:548` | guardada con wsAvailable: la UI se degrada si falta |
| `mod_forum_get_forum_discussion_posts` | no | no | `addons/mod/forum/services/forum.ts:643` | fallback/legado: la app conserva soporte para sitios antiguos o módulos retirados |
| `mod_forum_get_forum_discussions` | no | si | `addons/mod/forum/services/forum.ts:786` | guardada con wsAvailable: la UI se degrada si falta |
| `mod_forum_get_forum_discussions_paginated` | no | no | `addons/mod/forum/services/forum.ts:779` | fallback/legado: la app conserva soporte para sitios antiguos o módulos retirados |
| `mod_forum_get_forums_by_courses` | si | si | `addons/mod/forum/services/forum.ts:463` |  |
| `mod_forum_prepare_draft_area_for_post` | si | si | `addons/mod/forum/services/forum.ts:1320` |  |
| `mod_forum_set_lock_state` | si | si | `addons/mod/forum/services/forum.ts:1199` |  |
| `mod_forum_set_pin_state` | no | si | `addons/mod/forum/services/forum.ts:1209` | guardada con wsAvailable: la UI se degrada si falta |
| `mod_forum_set_read_state` | no | no | `addons/mod/forum/services/forum-ws.ts:112` | función posterior a 5.0 (app 5.3 la usa condicionada por versión o wsAvailable) |
| `mod_forum_toggle_favourite_state` | si | si | `addons/mod/forum/services/forum.ts:1247` |  |
| `mod_forum_update_discussion_post` | no | si | `addons/mod/forum/components/post/post.ts:412` | guardada con wsAvailable: la UI se degrada si falta |
| `mod_forum_view_forum` | no | si | `addons/mod/forum/components/index/index.ts:750` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |
| `mod_forum_view_forum_discussion` | no | si | `addons/mod/forum/services/forum.ts:1047` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |

### Glosario

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `mod_glossary_add_entry` | si | si | `addons/mod/glossary/services/glossary.ts:921` |  |
| `mod_glossary_delete_entry` | no | si | `addons/mod/glossary/services/glossary.ts:633` | guardada con wsAvailable: la UI se degrada si falta |
| `mod_glossary_get_categories` | si | si | `addons/mod/glossary/services/glossary.ts:471` |  |
| `mod_glossary_get_entries_by_author` | si | si | `addons/mod/glossary/services/glossary.ts:147` |  |
| `mod_glossary_get_entries_by_category` | si | si | `addons/mod/glossary/services/glossary.ts:191` |  |
| `mod_glossary_get_entries_by_date` | si | si | `addons/mod/glossary/services/glossary.ts:261` |  |
| `mod_glossary_get_entries_by_letter` | si | si | `addons/mod/glossary/services/glossary.ts:320` |  |
| `mod_glossary_get_entries_by_search` | si | si | `addons/mod/glossary/components/index/index.ts:466` |  |
| `mod_glossary_get_entry_by_id` | si | si | `addons/mod/glossary/services/glossary.ts:531` |  |
| `mod_glossary_get_glossaries_by_courses` | si | si | `addons/mod/glossary/services/glossary.ts:86` |  |
| `mod_glossary_prepare_entry_for_edition` | si | si | `addons/mod/glossary/services/glossary.ts:1118` |  |
| `mod_glossary_update_entry` | no | si | `addons/mod/glossary/services/glossary.ts:646` | guardada con wsAvailable: la UI se degrada si falta |
| `mod_glossary_view_entry` | no | si | `addons/mod/glossary/services/glossary.ts:1056` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |
| `mod_glossary_view_glossary` | no | si | `addons/mod/glossary/components/index/index.ts:531` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |

### Grupos

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_group_get_activity_allowed_groups` | si | si | `core/services/groups.ts:91` |  |
| `core_group_get_activity_groupmode` | si | si | `core/services/groups.ts:215` |  |
| `core_group_get_course_user_groups` | si | si | `core/services/groups.ts:293` |  |

### H5P

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_h5p_get_trusted_h5p_file` | no | si | `core/features/h5p/components/h5p-iframe/h5p-iframe.ts:137` | guardada con wsAvailable: la UI se degrada si falta |
| `mod_h5pactivity_get_attempts` | si | si | `addons/mod/h5pactivity/services/h5pactivity.ts:711` |  |
| `mod_h5pactivity_get_h5pactivities_by_courses` | no | si | `addons/mod/h5pactivity/services/h5pactivity.ts:522` | guardada con wsAvailable: la UI se degrada si falta |
| `mod_h5pactivity_get_h5pactivity_access_information` | si | si | `addons/mod/h5pactivity/services/h5pactivity.ts:176` |  |
| `mod_h5pactivity_get_results` | si | si | `addons/mod/h5pactivity/services/h5pactivity.ts:376` |  |
| `mod_h5pactivity_get_user_attempts` | no | si | `addons/mod/h5pactivity/services/h5pactivity.ts:74` | guardada con wsAvailable: la UI se degrada si falta |
| `mod_h5pactivity_log_report_viewed` | no | si | `addons/mod/h5pactivity/services/h5pactivity.ts:893` | guardada con wsAvailable: la UI se degrada si falta |
| `mod_h5pactivity_view_h5pactivity` | no | si | `addons/mod/h5pactivity/components/index/index.ts:541` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |

### Informes

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_reportbuilder_can_view_system_report` | no | si | `core/features/reportbuilder/services/reportbuilder-ws.ts:150` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |
| `core_reportbuilder_list_reports` | si | si | `core/features/reportbuilder/services/reportbuilder-ws.ts:38` |  |
| `core_reportbuilder_retrieve_report` | si | si | `core/features/reportbuilder/services/reportbuilder-ws.ts:60` |  |
| `core_reportbuilder_retrieve_system_report` | si | si | `core/features/reportbuilder/services/reportbuilder-ws.ts:127` |  |
| `core_reportbuilder_view_report` | no | si | `core/features/reportbuilder/components/report-detail/report-detail.ts:110` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |
| `report_insights_action_executed` | no | si | `addons/report/insights/services/insights.ts:50` | guardada con wsAvailable: la UI se degrada si falta |

### Insignias

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_badges_get_badge` | no | si | `addons/badges/services/badges.ts:197` | guardada con wsAvailable: la UI se degrada si falta |
| `core_badges_get_user_badge_by_hash` | si | si | `addons/badges/services/badges.ts:141` |  |
| `core_badges_get_user_badges` | si | si | `addons/badges/services/badges.ts:77` |  |
| `core_badges_view_user_badges` | no | no | `addons/badges/pages/issued-badge/issued-badge.ts:82` | función posterior a 5.0 (app 5.3 la usa condicionada por versión o wsAvailable) |

### LTI

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `mod_lti_get_ltis_by_courses` | si | si | `addons/mod/lti/services/lti.ts:103` |  |
| `mod_lti_get_tool_launch_data` | si | si | `addons/mod/lti/services/lti.ts:140` |  |
| `mod_lti_view_lti` | no | si | `addons/mod/lti/services/lti.ts:260` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |

### Lección

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `mod_lesson_finish_attempt` | si | si | `addons/mod/lesson/services/lesson.ts:980` |  |
| `mod_lesson_get_attempts_overview` | si | si | `addons/mod/lesson/services/lesson.ts:2068` |  |
| `mod_lesson_get_content_pages_viewed` | si | si | `addons/mod/lesson/services/lesson.ts:1290` |  |
| `mod_lesson_get_lesson` | si | si | `addons/mod/lesson/services/lesson.ts:1480` |  |
| `mod_lesson_get_lesson_access_information` | si | si | `addons/mod/lesson/services/lesson.ts:1173` |  |
| `mod_lesson_get_lessons_by_courses` | si | si | `addons/mod/lesson/services/lesson.ts:1421` |  |
| `mod_lesson_get_page_data` | si | si | `addons/mod/lesson/services/lesson.ts:1656` |  |
| `mod_lesson_get_pages` | si | si | `addons/mod/lesson/services/lesson.ts:1720` |  |
| `mod_lesson_get_pages_possible_jumps` | si | si | `addons/mod/lesson/services/lesson.ts:1760` |  |
| `mod_lesson_get_questions_attempts` | si | si | `addons/mod/lesson/services/lesson.ts:2017` |  |
| `mod_lesson_get_user_attempt` | si | si | `addons/mod/lesson/services/lesson.ts:2281` |  |
| `mod_lesson_get_user_timers` | si | si | `addons/mod/lesson/services/lesson.ts:2159` |  |
| `mod_lesson_launch_attempt` | si | si | `addons/mod/lesson/services/lesson.ts:2715` |  |
| `mod_lesson_process_page` | si | si | `addons/mod/lesson/services/lesson.ts:3081` |  |
| `mod_lesson_view_lesson` | no | si | `addons/mod/lesson/components/index/index.ts:386` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |

### Login y descubrimiento

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `auth_email_get_signup_settings` | si | no | `core/features/policy/pages/site-policy/site-policy.ts:160` | AJAX sin login (service-nologin.php), no usa token |
| `auth_email_signup_user` | si | no | `core/features/login/services/signup.ts:63` | AJAX sin login (service-nologin.php), no usa token |
| `core_auth_is_age_digital_consent_verification_enabled` | si | no | `core/features/login/services/signup.ts:77` | AJAX sin login (service-nologin.php), no usa token |
| `core_auth_is_minor` | si | no | `core/features/login/services/signup.ts:98` | AJAX sin login (service-nologin.php), no usa token |
| `core_auth_request_password_reset` | si | no | `core/features/login/services/login-helper.ts:702` | AJAX sin login (service-nologin.php), no usa token |
| `core_auth_resend_confirmation_email` | si | no | `core/features/login/services/login-helper.ts:916` | AJAX sin login (service-nologin.php), no usa token |
| `core_output_load_fontawesome_icon_system_map` | si | no | `core/services/icon-map.ts:119` | AJAX sin login (service-nologin.php), no usa token |
| `core_webservice_get_site_info` | si | si | `core/classes/sites/authenticated-site.ts:328` | núcleo: login/listado de cursos |
| `tool_mobile_call_external_functions` | no | si | `core/classes/sites/authenticated-site.ts:68` | guardada con wsAvailable: la UI se degrada si falta |
| `tool_mobile_get_autologin_key` | si | si | `core/classes/sites/site.ts:725` |  |
| `tool_mobile_get_config` | si | si | `core/classes/sites/site.ts:588` | núcleo: login/listado de cursos |
| `tool_mobile_get_content` | si | si | `core/services/ws.ts:827` |  |
| `tool_mobile_get_plugins_supporting_mobile` | si | si | `core/features/siteplugins/services/siteplugins.ts:304` |  |
| `tool_mobile_get_public_config` | si | si | `core/classes/sites/unauthenticated-site.ts:311` | AJAX sin login (service-nologin.php), no usa token; núcleo: login/listado de cursos |

### Matrícula

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_enrol_get_course_enrolment_methods` | si | si | `core/features/enrol/services/enrol.ts:50` |  |
| `core_enrol_get_enrolled_users` | si | si | `core/features/user/services/user-ws.ts:155` |  |
| `core_enrol_get_users_courses` | si | si | `core/features/courses/services/courses.ts:942` | núcleo: login/listado de cursos |
| `core_enrol_search_users` | no | si | `core/features/user/services/user-ws.ts:192` | guardada con wsAvailable: la UI se degrada si falta |
| `enrol_guest_get_instance_info` | si | si | `addons/enrol/guest/services/guest.ts:51` |  |
| `enrol_guest_validate_password` | no | si | `addons/enrol/guest/services/guest.ts:84` | guardada con wsAvailable: la UI se degrada si falta |
| `enrol_self_enrol_user` | si | si | `addons/enrol/self/services/self.ts:98` |  |
| `enrol_self_get_instance_info` | si | si | `addons/enrol/self/services/self.ts:51` |  |

### Mensajería

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_message_block_user` | si | si | `addons/messages/services/messages.ts:185` |  |
| `core_message_confirm_contact_request` | si | si | `addons/messages/services/messages.ts:211` |  |
| `core_message_create_contact_request` | si | si | `addons/messages/services/messages.ts:240` |  |
| `core_message_data_for_messagearea_search_messages` | si | si | `addons/messages/services/messages.ts:1780` |  |
| `core_message_decline_contact_request` | si | si | `addons/messages/services/messages.ts:270` |  |
| `core_message_delete_contacts` | si | si | `addons/messages/services/messages.ts:1736` |  |
| `core_message_delete_conversations_by_id` | si | si | `addons/messages/services/messages.ts:310` |  |
| `core_message_delete_message` | si | si | `addons/messages/services/messages.ts:366` |  |
| `core_message_delete_message_for_all_users` | si | si | `addons/messages/services/messages.ts:385` |  |
| `core_message_get_contact_requests` | si | si | `addons/messages/services/messages.ts:654` |  |
| `core_message_get_conversation` | si | si | `addons/messages/services/messages.ts:754` |  |
| `core_message_get_conversation_between_users` | si | si | `addons/messages/services/messages.ts:815` |  |
| `core_message_get_conversation_counts` | si | si | `addons/messages/services/messages.ts:1044` |  |
| `core_message_get_conversation_members` | si | si | `addons/messages/services/messages.ts:859` |  |
| `core_message_get_conversation_messages` | si | si | `addons/messages/services/messages.ts:920` |  |
| `core_message_get_conversations` | no | si | `addons/messages/services/messages.ts:1005` | guardada con wsAvailable: la UI se degrada si falta |
| `core_message_get_member_info` | si | si | `addons/messages/services/messages.ts:1083` |  |
| `core_message_get_received_contact_requests_count` | si | si | `addons/messages/services/messages.ts:694` |  |
| `core_message_get_self_conversation` | no | si | `addons/messages/services/messages.ts:1246` | guardada con wsAvailable: la UI se degrada si falta |
| `core_message_get_unread_conversation_counts` | si | si | `addons/messages/services/messages.ts:1268` |  |
| `core_message_get_user_contacts` | si | si | `addons/messages/services/messages.ts:609` |  |
| `core_message_get_user_message_preferences` | si | si | `addons/messages/services/messages.ts:1118` |  |
| `core_message_mark_all_conversation_messages_as_read` | si | si | `addons/messages/services/messages.ts:1640` |  |
| `core_message_mark_message_read` | si | si | `addons/messages/services/messages.ts:1620` |  |
| `core_message_message_search_users` | si | si | `addons/messages/services/messages.ts:1836` |  |
| `core_message_mute_conversations` | no | si | `addons/messages/services/messages.ts:1537` | guardada con wsAvailable: la UI se degrada si falta |
| `core_message_send_instant_messages` | si | si | `addons/messages/services/messages.ts:1983` |  |
| `core_message_send_messages_to_conversation` | si | si | `addons/messages/services/messages.ts:2117` |  |
| `core_message_set_favourite_conversations` | si | si | `addons/messages/services/messages.ts:2151` |  |
| `core_message_unblock_user` | si | si | `addons/messages/services/messages.ts:2240` |  |
| `core_message_unmute_conversations` | si | si | `addons/messages/services/messages.ts:1674` |  |
| `core_message_unset_favourite_conversations` | si | si | `addons/messages/services/messages.ts:2151` |  |

### Notas privadas

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_notes_create_notes` | si | si | `addons/notes/services/notes.ts:137` |  |
| `core_notes_delete_notes` | si | si | `addons/notes/services/notes.ts:201` |  |
| `core_notes_get_course_notes` | si | si | `addons/notes/services/notes.ts:320` |  |
| `core_notes_view_notes` | no | si | `addons/notes/services/notes.ts:418` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |

### Notificaciones

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_message_get_messages` | si | si | `addons/notifications/services/notifications.ts:261` |  |
| `core_message_get_unread_notification_count` | no | si | `addons/notifications/services/notifications.ts:279` | guardada con wsAvailable: la UI se degrada si falta |
| `core_message_get_user_notification_preferences` | si | si | `addons/notifications/services/notifications.ts:208` |  |
| `core_message_mark_all_notifications_as_read` | si | si | `addons/notifications/services/notifications.ts:353` |  |
| `core_message_mark_notification_read` | si | si | `addons/notifications/services/notifications.ts:375` |  |

### Plugins de terceros / Workplace

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `mod_certificate_get_issued_certificates` | no | no | `core/features/siteplugins/directives/call-ws-new-content.ts:37` | plugin de tercero/Workplace |
| `mod_certificate_view_certificate` | no | no | `core/features/siteplugins/directives/call-ws.ts:35` | plugin de tercero/Workplace |
| `tool_catalogue_get_user_catalogue` | no | no | `core/services/sites.ts:1082` | plugin de tercero/Workplace |
| `tool_program_get_user_programs` | no | no | `core/services/sites.ts:1081` | plugin de tercero/Workplace |

### Políticas

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `tool_policy_get_user_acceptances` | no | si | `core/features/policy/services/policy.ts:148` | guardada con wsAvailable: la UI se degrada si falta |
| `tool_policy_set_acceptances_status` | no | si | `core/features/policy/services/policy.ts:211` | guardada con wsAvailable: la UI se degrada si falta |

### Privacidad de datos

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `tool_dataprivacy_cancel_data_request` | si | si | `core/features/dataprivacy/services/dataprivacy.ts:202` |  |
| `tool_dataprivacy_contact_dpo` | si | si | `core/features/dataprivacy/services/dataprivacy.ts:105` |  |
| `tool_dataprivacy_create_data_request` | si | si | `core/features/dataprivacy/services/dataprivacy.ts:179` |  |
| `tool_dataprivacy_get_access_information` | si | si | `core/features/dataprivacy/services/dataprivacy.ts:78` |  |
| `tool_dataprivacy_get_data_requests` | no | si | `core/features/dataprivacy/services/dataprivacy.ts:42` | guardada con wsAvailable: la UI se degrada si falta |

### Push / dispositivos

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_user_add_user_device` | si | si | `core/features/pushnotifications/services/pushnotifications.ts:682` | núcleo: login/listado de cursos |
| `core_user_remove_user_device` | si | si | `core/features/pushnotifications/services/pushnotifications.ts:501` | núcleo: login/listado de cursos |
| `core_user_update_user_device_public_key` | no | si | `core/features/pushnotifications/services/pushnotifications.ts:725` | guardada con wsAvailable: la UI se degrada si falta |
| `message_airnotifier_enable_device` | si | si | `addons/messageoutput/airnotifier/services/airnotifier.ts:68` |  |
| `message_airnotifier_get_user_devices` | si | si | `addons/messageoutput/airnotifier/services/airnotifier.ts:147` |  |
| `message_airnotifier_is_system_configured` | si | si | `addons/messageoutput/airnotifier/services/airnotifier.ts:108` |  |

### Recursos (book/folder/imscp/label/page/resource/url)

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `mod_book_get_books_by_courses` | si | si | `addons/mod/book/services/book.ts:61` |  |
| `mod_book_view_book` | no | si | `addons/mod/book/components/index/index.ts:112` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |
| `mod_folder_get_folders_by_courses` | si | si | `addons/mod/folder/services/folder.ts:58` |  |
| `mod_folder_view_folder` | no | si | `addons/mod/folder/components/index/index.ts:129` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |
| `mod_imscp_get_imscps_by_courses` | si | si | `addons/mod/imscp/services/imscp.ts:117` |  |
| `mod_imscp_view_imscp` | no | si | `addons/mod/imscp/components/index/index.ts:111` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |
| `mod_label_get_labels_by_courses` | si | si | `addons/mod/label/services/label.ts:67` |  |
| `mod_page_get_pages_by_courses` | si | si | `addons/mod/page/services/page.ts:58` |  |
| `mod_page_view_page` | no | si | `addons/mod/page/components/index/index.ts:116` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |
| `mod_resource_get_resources_by_courses` | si | si | `addons/mod/resource/services/resource.ts:74` |  |
| `mod_resource_view_resource` | no | si | `addons/mod/resource/components/index/index.ts:188` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |
| `mod_url_get_urls_by_courses` | si | si | `addons/mod/url/services/url.ts:121` |  |
| `mod_url_view_url` | no | si | `addons/mod/url/components/index/index.ts:177` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |

### SCORM

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `mod_scorm_get_scorm_access_information` | no | si | `addons/mod/scorm/services/scorm.ts:493` | guardada con wsAvailable: la UI se degrada si falta |
| `mod_scorm_get_scorm_attempt_count` | si | si | `addons/mod/scorm/services/scorm.ts:616` |  |
| `mod_scorm_get_scorm_scoes` | si | si | `addons/mod/scorm/services/scorm.ts:911` |  |
| `mod_scorm_get_scorm_user_data` | si | si | `addons/mod/scorm/services/scorm.ts:856` |  |
| `mod_scorm_get_scorms_by_courses` | si | si | `addons/mod/scorm/services/scorm.ts:1179` |  |
| `mod_scorm_insert_scorm_tracks` | si | si | `addons/mod/scorm/services/scorm.ts:1587` |  |
| `mod_scorm_launch_sco` | no | si | `addons/mod/scorm/services/scorm.ts:1482` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |
| `mod_scorm_view_scorm` | no | si | `addons/mod/scorm/components/index/index.ts:375` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |

### Taller (workshop)

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `mod_workshop_add_submission` | si | si | `addons/mod/workshop/services/workshop.ts:748` |  |
| `mod_workshop_delete_submission` | si | si | `addons/mod/workshop/services/workshop.ts:914` |  |
| `mod_workshop_evaluate_assessment` | si | si | `addons/mod/workshop/services/workshop.ts:1367` |  |
| `mod_workshop_evaluate_submission` | si | si | `addons/mod/workshop/services/workshop.ts:1279` |  |
| `mod_workshop_get_assessment` | si | si | `addons/mod/workshop/services/workshop.ts:996` |  |
| `mod_workshop_get_assessment_form_definition` | si | si | `addons/mod/workshop/services/workshop.ts:1045` |  |
| `mod_workshop_get_grades` | si | si | `addons/mod/workshop/services/workshop.ts:503` |  |
| `mod_workshop_get_grades_report` | si | si | `addons/mod/workshop/services/workshop.ts:547` |  |
| `mod_workshop_get_reviewer_assessments` | si | si | `addons/mod/workshop/services/workshop.ts:951` |  |
| `mod_workshop_get_submission` | si | si | `addons/mod/workshop/services/workshop.ts:464` |  |
| `mod_workshop_get_submission_assessments` | si | si | `addons/mod/workshop/services/workshop.ts:641` |  |
| `mod_workshop_get_submissions` | si | si | `addons/mod/workshop/services/workshop.ts:417` |  |
| `mod_workshop_get_user_plan` | si | si | `addons/mod/workshop/services/workshop.ts:366` |  |
| `mod_workshop_get_workshop_access_information` | si | si | `addons/mod/workshop/services/workshop.ts:323` |  |
| `mod_workshop_get_workshops_by_courses` | si | si | `addons/mod/workshop/services/workshop.ts:227` |  |
| `mod_workshop_update_assessment` | si | si | `addons/mod/workshop/services/workshop.ts:1190` |  |
| `mod_workshop_update_submission` | si | si | `addons/mod/workshop/services/workshop.ts:848` |  |
| `mod_workshop_view_submission` | no | si | `addons/mod/workshop/services/workshop.ts:1449` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |
| `mod_workshop_view_workshop` | no | si | `addons/mod/workshop/components/index/index.ts:274` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |

### Tareas (assign)

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `mod_assign_get_assignments` | si | si | `addons/mod/assign/services/assign.ts:185` |  |
| `mod_assign_get_grades` | si | si | `addons/mod/assign/services/assign.ts:293` |  |
| `mod_assign_get_submission_status` | si | si | `addons/mod/assign/services/assign.ts:551` |  |
| `mod_assign_get_submissions` | si | si | `addons/mod/assign/services/assign.ts:462` |  |
| `mod_assign_get_user_mappings` | si | si | `addons/mod/assign/services/assign.ts:247` |  |
| `mod_assign_list_participants` | si | si | `addons/mod/assign/services/assign.ts:688` |  |
| `mod_assign_remove_submission` | no | si | `addons/mod/assign/services/assign.ts:1430` | guardada con wsAvailable: la UI se degrada si falta |
| `mod_assign_save_submission` | si | si | `addons/mod/assign/services/assign.ts:1069` |  |
| `mod_assign_start_submission` | si | si | `addons/mod/assign/services/assign.ts:1091` |  |
| `mod_assign_submit_for_grading` | si | si | `addons/mod/assign/services/assign.ts:1181` |  |
| `mod_assign_submit_grading_form` | si | si | `addons/mod/assign/services/assign.ts:1328` |  |
| `mod_assign_view_assign` | no | si | `addons/mod/assign/components/index/index.ts:259` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |
| `mod_assign_view_grading_table` | no | si | `addons/mod/assign/components/index/index.ts:265` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |
| `mod_assign_view_submission_status` | no | si | `addons/mod/assign/components/index/index.ts:270` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |

### Usuarios y perfil

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_user_agree_site_policy` | si | si | `core/features/policy/services/policy.ts:44` |  |
| `core_user_get_course_user_profiles` | si | si | `core/features/user/services/user-ws.ts:61` | núcleo: login/listado de cursos |
| `core_user_get_user_preferences` | si | si | `core/features/user/services/user-preferences.ts:157` |  |
| `core_user_get_users_by_field` | si | si | `core/features/user/services/user-ws.ts:88` | núcleo: login/listado de cursos |
| `core_user_update_picture` | si | si | `core/features/user/services/user-ws.ts:243` |  |
| `core_user_update_user_preferences` | si | si | `core/features/user/services/user-preferences.ts:264` |  |
| `core_user_view_user_list` | no | si | `core/features/user/services/user-ws.ts:284` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |
| `core_user_view_user_profile` | no | si | `core/features/user/services/user-ws.ts:264` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea; núcleo: login/listado de cursos |

### Wiki

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `mod_wiki_edit_page` | si | si | `addons/mod/wiki/services/wiki.ts:105` |  |
| `mod_wiki_get_page_contents` | si | si | `addons/mod/wiki/services/wiki.ts:149` |  |
| `mod_wiki_get_page_for_editing` | si | si | `addons/mod/wiki/services/wiki.ts:191` |  |
| `mod_wiki_get_subwiki_files` | si | si | `addons/mod/wiki/services/wiki.ts:222` |  |
| `mod_wiki_get_subwiki_pages` | si | si | `addons/mod/wiki/components/map/map.ts:53` |  |
| `mod_wiki_get_subwikis` | si | si | `addons/mod/wiki/services/wiki.ts:340` |  |
| `mod_wiki_get_wikis_by_courses` | si | si | `addons/mod/wiki/services/wiki.ts:379` |  |
| `mod_wiki_new_page` | si | si | `addons/mod/wiki/services/wiki.ts:724` |  |
| `mod_wiki_view_page` | no | si | `addons/mod/wiki/components/index/index.ts:546` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |
| `mod_wiki_view_wiki` | no | si | `addons/mod/wiki/components/index/index.ts:508` | registro de vista/log: cola offline (course_activity_log); fallo no bloquea |

### xAPI

| Función | Oblig. | Servicio | Uso en la app | Nota |
|---|:-:|:-:|---|---|
| `core_xapi_delete_state` | si | si | `core/features/xapi/services/xapi.ts:167` |  |
| `core_xapi_get_state` | si | si | `core/features/xapi/services/xapi.ts:257` |  |
| `core_xapi_get_states` | si | si | `core/features/xapi/services/xapi.ts:288` |  |
| `core_xapi_post_state` | si | si | `core/features/xapi/services/xapi.ts:469` |  |
| `core_xapi_statement_post` | no | si | `core/features/xapi/services/xapi.ts:65` | guardada con wsAvailable: la UI se degrada si falta |

## 6. Núcleo mínimo: funciones sin las que la app no arranca

Marcadas `núcleo` en el CSV (19): `tool_mobile_get_public_config` (AJAX), `core_webservice_get_site_info`, `tool_mobile_get_config`, `core_enrol_get_users_courses`, `core_course_get_enrolled_courses_by_timeline_classification`, `core_course_get_courses`, `core_course_get_courses_by_field`, `core_course_get_contents`, `core_course_get_course_module`, `core_course_get_course_module_by_instance`, `core_course_view_course`, `core_course_get_user_navigation_options`, `core_course_get_user_administration_options`, `core_course_check_updates`, `core_user_get_users_by_field`, `core_user_get_course_user_profiles`, `core_user_view_user_profile`, `core_user_add_user_device`, `core_user_remove_user_device`. Una API propia que implemente solo esto ya permite login, listado de cursos, contenido y registro de push (ver [[moodle-profundo-app-movil-offline-sync-push]] sección 7 para el contrato mínimo completo).

## Lecciones para la nueva plataforma

1. **El contrato es la lista de funciones, no la versión**: la app bloquea localmente toda llamada a una función no anunciada (`authenticated-site.ts:441`). Para la API propia: `GET /api/me/capabilities` con la lista de features/endpoints habilitados y consumirla igual (mecanismo 1+2).
2. **Dos niveles de disponibilidad**: "feature entera" (flags `advancedfeatures`, `disabledfeatures`) y "capacidad fina" (`wsAvailable`). Mantenerlos separados evita ocultar una actividad solo porque falta un endpoint accesorio.
3. **Que el servidor decida las pestañas por curso** (`get_user_navigation_options`): evita duplicar reglas de permisos en el cliente. Equivalente: `GET /courses/{id}/navigation` -> `{participants,grades,badges,competencies,notes,blogs}` booleanos.
4. **Registro de vista y "log" son opcionales y diferibles**: 40 de 109 funciones opcionales. Diseñar `POST /activities/{id}/views` como idempotente, tolerante a fallo y encolable offline.
5. **No replicar lo sobrante**: 79 funciones del servicio móvil no las usa ni la app oficial; las de rol docente (calificar, bloquear entregas) son una app aparte. Empezar por las ~270 llamadas obligatorias y reducir con REST orientado a recursos.
6. **Mantener un camino sin autenticar** para el bootstrap (public config, alta, recuperar clave): en Moodle son 8 funciones AJAX con `loginrequired=false`; en REST: `/api/public/*`.
7. **Compatibilidad hacia atrás explícita**: la app arrastra `mod_chat`, `mod_survey` y variantes viejas de foros por apoyar hasta Moodle 3.5; el coste es enorme. Definir desde el inicio una ventana de soporte (N-2 versiones de API) y cabeceras `Sunset`.

## Rutas clave en el código

| Ruta | Línea(s) | Contenido |
|---|---|---|
| `moodleapp/src/core/classes/sites/authenticated-site.ts` | 441-445, 1092, 285-299, 1488 | Pre-vuelo `wsfunctionnotavailable`, `wsAvailable`, `canUseAdvancedFeature`, `isVersionGreaterEqualThan` |
| `moodleapp/src/core/services/ws.ts` | 476 | Script `service-nologin.php` para AJAX sin login |
| `moodleapp/src/core/features/course/services/log-helper.ts` | 134-300 | Cola offline de "vistas" (`course_activity_log`) |
| `moodleapp/src/core/services/sites.ts` | 1081-1082 | Funciones de Workplace (`tool_catalogue_*`, `tool_program_*`) |
| `moodleapp/src/core/services/urlschemes.ts` | 410-463 | Único parseo de la URL del esquema: `token=`, sin `qrlogin` |
| `moodleapp/src/addons/mod/forum/services/forum.ts` | 335, 347, 548, 636, 779, 786, 1209 | Ejemplos de funciones condicionadas por `wsAvailable`/versión |
| `scratchpad/mobilefn.txt` | - | Las 425 funciones del servicio móvil (`funcion archivo`) |
| `scratchpad/{allfn.py,appfn.py,appfn2.py,classify.py}` | - | Scripts de extracción y clasificación |
| `lib/db/services.php` | 45-76, 1721, 3322 | Funciones AJAX sin login y servicio móvil (servidor 5.0.11) |
| `auth/email/db/services.php` | 29-44 | `auth_email_*` AJAX sin login (servidor) |
| `admin/tool/mobile/classes/api.php` | 488-591, 785-786 | `get_features_list` (claves legado `$mm...`), contenido del QR (servidor) |
| `memory/attachments/moodle-lab/api/app-ws-functions.csv` | - | CSV `funcion,feature,obligatoria,en_servicio_movil,archivo_app,nota` |
