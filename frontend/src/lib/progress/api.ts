import { apiFetch } from '@/lib/api/client';
import type { Beat, ItemProgress } from './types';

/**
 * File: progress/api.ts
 *
 * Calls to the item progress API. None redirects to /login on a 401 (`redirectOn401: false`): progress never interrupts
 * the student.
 */

/**
 * Function: progressKey
 *
 * Cache key of a course's progress.
 */
export const progressKey = (courseId: string) => ['course-progress', courseId] as const;
const base = (courseId: string, itemId: string) => `tenant/courses/${encodeURIComponent(courseId)}/items/${encodeURIComponent(itemId)}/progress`;

/**
 * Function: sendBeat
 *
 * Sends a playback heartbeat (`PUT`); with `keepalive` it survives the tab closing.
 */
export function sendBeat(courseId: string, itemId: string, beat: Beat, opts: { keepalive?: boolean } = {}): Promise<ItemProgress> {
  return apiFetch<ItemProgress>(base(courseId, itemId), { method: 'PUT', body: beat, keepalive: opts.keepalive, redirectOn401: false });
}
/**
 * Function: markComplete
 *
 * Marks the item as completed (`POST …/complete`).
 */
export const markComplete = (courseId: string, itemId: string) => apiFetch<ItemProgress>(`${base(courseId, itemId)}/complete`, { method: 'POST', body: {}, redirectOn401: false });
export const unmarkComplete = (courseId: string, itemId: string) => apiFetch<ItemProgress>(`${base(courseId, itemId)}/complete`, { method: 'DELETE', redirectOn401: false });
