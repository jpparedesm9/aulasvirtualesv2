import { apiFetch } from '@/lib/api/client';
import type { Beat, ItemProgress } from './types';

/**
 * File: progress/api.ts
 *
 * Llamadas a la API del progreso de un ítem. Ninguna redirige a /login ante un 401 (`redirectOn401: false`): el progreso nunca interrumpe
 * al estudiante.
 */

/**
 * Function: progressKey
 *
 * Clave de caché del progreso de un curso.
 */
export const progressKey = (courseId: string) => ['course-progress', courseId] as const;
const base = (courseId: string, itemId: string) => `tenant/courses/${encodeURIComponent(courseId)}/items/${encodeURIComponent(itemId)}/progress`;

/**
 * Function: sendBeat
 *
 * Envía un latido de reproducción (`PUT`); con `keepalive` sobrevive al cierre de la pestaña.
 */
export function sendBeat(courseId: string, itemId: string, beat: Beat, opts: { keepalive?: boolean } = {}): Promise<ItemProgress> {
  return apiFetch<ItemProgress>(base(courseId, itemId), { method: 'PUT', body: beat, keepalive: opts.keepalive, redirectOn401: false });
}
/**
 * Function: markComplete
 *
 * Marca el ítem como completado (`POST …/complete`).
 */
export const markComplete = (courseId: string, itemId: string) => apiFetch<ItemProgress>(`${base(courseId, itemId)}/complete`, { method: 'POST', body: {}, redirectOn401: false });
export const unmarkComplete = (courseId: string, itemId: string) => apiFetch<ItemProgress>(`${base(courseId, itemId)}/complete`, { method: 'DELETE', redirectOn401: false });
