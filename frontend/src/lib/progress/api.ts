import { apiFetch } from '@/lib/api/client';
import type { Beat, ItemProgress } from './types';

export const progressKey = (courseId: string) => ['course-progress', courseId] as const;
const base = (courseId: string, itemId: string) => `tenant/courses/${encodeURIComponent(courseId)}/items/${encodeURIComponent(itemId)}/progress`;

export function sendBeat(courseId: string, itemId: string, beat: Beat, opts: { keepalive?: boolean } = {}): Promise<ItemProgress> {
  return apiFetch<ItemProgress>(base(courseId, itemId), { method: 'PUT', body: beat, keepalive: opts.keepalive, redirectOn401: false });
}
export const markComplete = (courseId: string, itemId: string) => apiFetch<ItemProgress>(`${base(courseId, itemId)}/complete`, { method: 'POST', body: {}, redirectOn401: false });
export const unmarkComplete = (courseId: string, itemId: string) => apiFetch<ItemProgress>(`${base(courseId, itemId)}/complete`, { method: 'DELETE', redirectOn401: false });
