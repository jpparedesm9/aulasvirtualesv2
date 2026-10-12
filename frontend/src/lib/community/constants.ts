import type { ForumCategory, ReactionKind } from './types';

/** Categorías en el orden en que se muestran las pestañas del muro. */
export const COMMUNITY_CATEGORIES: readonly ForumCategory[] = ['ANNOUNCEMENTS', 'QUESTIONS', 'INTRODUCTIONS', 'GENERAL'];
export const REACTION_KINDS: readonly ReactionKind[] = ['LIKE', 'HELPED', 'CELEBRATE'];
/** Longitud máxima del motivo de un reporte (igual que el backend). */
export const REPORT_REASON_MAX = 500;
