'use client';
import { useQueryClient } from '@tanstack/react-query';
import { useCallback, useEffect, useRef } from 'react';
import { useApiQuery } from '@/lib/api/hooks';
import { markComplete, progressKey, sendBeat } from './api';
import { ProgressTracker } from './tracker';
import type { CourseProgress, ItemProgress } from './types';

/**
 * File: progress/hooks.ts
 *
 * Hooks of the student's progress in a course: reading, playback heartbeats and marking on open.
 */

/**
 * Function: patchItem
 *
 * Replaces (or adds) an item's progress keeping the rest.
 */
function patchItem(items: ItemProgress[] | undefined, next: ItemProgress): ItemProgress[] {
  const list = items ?? [];
  return list.some((i) => i.itemId === next.itemId) ? list.map((i) => (i.itemId === next.itemId ? { ...i, position: next.position, completed: next.completed } : i)) : [...list, next];
}

/**
 * Function: useCourseProgress
 *
 * My progress in the course. `tracked=false` (someone who edits or is not enrolled) means no heartbeats are sent.
 */
export function useCourseProgress(courseId: string | undefined, enabled = true) {
  return useApiQuery<CourseProgress>(progressKey(courseId ?? ''), `tenant/courses/${courseId ?? ''}/progress`, { enabled: enabled && !!courseId, staleTime: 30_000 });
}

/**
 * Function: useProgressBeacon
 *
 * Handlers for a player. With `enabled=false` they do nothing. A failed heartbeat is discarded (progress never breaks
 * playback); when the tab is hidden, whatever is pending is sent with `keepalive`. Each server response is put into the course's progress cache (to resume at the right position) and, only on
 * switching to completed, it is invalidated to re-read the totals.
 *
 * Parameters:
 *
 *    courseId - Course of the item.
 *    itemId   - Item being played.
 *    enabled  - False to measure nothing.
 *
 * Returns:
 *
 *    `onTick(time, duration?)` and `onStop(time?)`, for the player.
 */
export function useProgressBeacon(courseId: string | undefined, itemId: string, enabled: boolean) {
  const qc = useQueryClient();
  const tracker = useRef<ProgressTracker | null>(null);

  // The tracker lives in an effect (not in render): refs are only touched in effects and callbacks.
  useEffect(() => {
    if (!enabled || !courseId) return;
    let keepalive = false;
    let wasCompleted = false;
    const t = new ProgressTracker((beat) => {
      void sendBeat(courseId, itemId, beat, { keepalive })
        .then((r) => {
          // The cache reflects the last thing the server saved, so reopening the item resumes at the right position without waiting for a refetch.
          qc.setQueryData<CourseProgress>(progressKey(courseId), (old) => (old ? { ...old, items: patchItem(old.items, r) } : old));
          // Only on the transition to completed: afterwards every heartbeat would return completed=true.
          if (r.completed && !wasCompleted) { wasCompleted = true; void qc.invalidateQueries({ queryKey: progressKey(courseId) }); }
        })
        .catch(() => { /* se reintenta con el siguiente latido */ });
    });
    tracker.current = t;
    const onHide = () => { if (document.visibilityState === 'hidden') { keepalive = true; t.stop(); keepalive = false; } };
    document.addEventListener('visibilitychange', onHide);
    return () => {
      document.removeEventListener('visibilitychange', onHide);
      t.stop();
      if (tracker.current === t) tracker.current = null;
    };
  }, [enabled, courseId, itemId, qc]);

  const onTick = useCallback((time: number, duration?: number) => tracker.current?.tick(time, duration), []);
  const onStop = useCallback((time?: number) => tracker.current?.stop(time), []);
  return { onTick, onStop };
}

/**
 * Function: useCompleteOnOpen
 *
 * File or link: opening the item marks it completed (only once per mount).
 */
export function useCompleteOnOpen(courseId: string | undefined, itemId: string, enabled: boolean) {
  const qc = useQueryClient();
  useEffect(() => {
    if (!enabled || !courseId) return;
    void markComplete(courseId, itemId)
      .then(() => qc.invalidateQueries({ queryKey: progressKey(courseId) }))
      .catch(() => { /* sin efecto: es un registro, no una acción del estudiante */ });
  }, [enabled, courseId, itemId, qc]);
}
