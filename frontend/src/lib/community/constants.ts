import type { ForumCategory, ReactionKind } from './types';

/** Categorías en el orden en que se muestran las pestañas del muro. */
export const COMMUNITY_CATEGORIES: readonly ForumCategory[] = ['ANNOUNCEMENTS', 'QUESTIONS', 'INTRODUCTIONS', 'GENERAL'];
export const REACTION_KINDS: readonly ReactionKind[] = ['LIKE', 'HELPED', 'CELEBRATE'];
/** Longitud máxima del motivo de un reporte (igual que el backend). */
export const REPORT_REASON_MAX = 500;

/** Adjuntos (mismo contrato que `AssetTypePolicy.FORUM_ATTACHMENT` y `app.storage.forum.max-attachment-bytes`): sin vídeo ni SVG. */
export const MAX_ATTACHMENTS = 5;
export const MAX_ATTACHMENT_BYTES = 10 * 1024 * 1024;
export const ATTACHMENT_TYPES: ReadonlySet<string> = new Set(['image/png', 'image/jpeg', 'image/webp', 'image/gif', 'application/pdf', 'text/plain']);
export const ATTACHMENT_ACCEPT = '.png,.jpg,.jpeg,.webp,.gif,.pdf,.txt,image/png,image/jpeg,image/webp,image/gif,application/pdf,text/plain';

/** Ruta base de los temas de la comunidad de un curso (`…/community/{topicId}`); una actividad cuelga de `…/community/activities/{itemId}` y la pasa como `basePath`. */
export const communityBase = (courseId: string) => `/courses/${encodeURIComponent(courseId)}/community`;
/** Parámetro de la dirección que lleva el tema abierto en el diálogo (`?tema=ID`). */
export const TOPIC_PARAM = 'tema';
/** Parámetro de la dirección que lleva el evento del calendario abierto en el diálogo (`?evento=ID`). */
export const EVENT_PARAM = 'evento';
/** Parámetro de la dirección que lleva la vista del calendario (`?vista=mes`; sin él, la agenda). */
export const VIEW_PARAM = 'vista';
/** El muro: la pestaña Comunidad de la ficha del curso, opcionalmente con un tema abierto. */
export const communityHref = (courseId: string, topicId?: string | null) =>
  `/courses/${encodeURIComponent(courseId)}?tab=community${topicId ? `&${TOPIC_PARAM}=${encodeURIComponent(topicId)}` : ''}`;
