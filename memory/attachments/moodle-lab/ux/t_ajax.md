| Página | Llamadas `lib/ajax/service.php` (métodos `core_*`/otros) observadas |
|---|---|
| Login (anónimo) | `media_videojs_get_language` |
| Dashboard alumno | `block_recentlyaccesseditems_get_recent_items`, `core_calendar_get_action_events_by_timesort`, `core_message_get_unsent_message`, `media_videojs_get_language` |
| Curso (alumno) | `core_courseformat_get_state`, `core_message_get_unsent_message`, `media_videojs_get_language` |
| Quiz: intento | `core_courseformat_get_state`, `core_message_get_unsent_message`, `media_videojs_get_language` |
| Foro (lista de debates) | `core_courseformat_get_state`, `core_message_get_unsent_message`, `tiny_autosave_resume_session`, `media_videojs_get_language` |
| Dashboard docente | `media_videojs_get_language`, `block_recentlyaccesseditems_get_recent_items`, `core_calendar_get_action_events_by_timesort`, `core_message_get_unsent_message` |
| Curso docente (sin edición) | `media_videojs_get_language`, `core_courseformat_get_state`, `core_message_get_unsent_message` |
| Curso docente (edición) | `media_videojs_get_language`, `core_courseformat_get_state`, `core_message_get_unsent_message`, `core_courseformat_file_handlers` |
| Calificador (1 506 matriculados) | `media_videojs_get_language`, `core_courseformat_get_state`, `core_message_get_unsent_message`, `gradereport_grader_get_users_in_report`, `core_courseformat_file_handlers`, `core_grades_get_gradeitems` |
| Participantes | `core_courseformat_get_state`, `media_videojs_get_language`, `core_message_get_unsent_message`, `core_courseformat_file_handlers` |
| Admin: plugins | `core_message_get_unsent_message`, `media_videojs_get_language` |
| Admin: búsqueda | `core_message_get_unsent_message`, `media_videojs_get_language` |
| Admin: usuarios | `core_message_get_unsent_message`, `media_videojs_get_language` |