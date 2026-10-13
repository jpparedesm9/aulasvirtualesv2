'use client';
import { useQueryClient } from '@tanstack/react-query';
import { useCallback, useEffect, useRef } from 'react';
import { useApiQuery } from '@/lib/api/hooks';
import { markComplete, progressKey, sendBeat } from './api';
import { ProgressTracker } from './tracker';
import type { CourseProgress } from './types';

/** Mi progreso en el curso. `tracked=false` (quien edita o no está matriculado) significa que no se envían latidos. */
export function useCourseProgress(courseId: string | undefined, enabled = true) {
  return useApiQuery<CourseProgress>(progressKey(courseId ?? ''), `tenant/courses/${courseId ?? ''}/progress`, { enabled: enabled && !!courseId, staleTime: 30_000 });
}

/**
 * Manejadores para un reproductor. Con `enabled=false` no hacen nada. Un latido fallido se descarta (el progreso nunca rompe la
 * reproducción); al ocultar la pestaña se envía lo pendiente con `keepalive`.
 */
export function useProgressBeacon(courseId: string | undefined, itemId: string, enabled: boolean) {
  const qc = useQueryClient();
  const tracker = useRef<ProgressTracker | null>(null);

  // El tracker vive en un efecto (no en render): los refs solo se tocan en efectos y callbacks.
  useEffect(() => {
    if (!enabled || !courseId) return;
    let keepalive = false;
    let wasCompleted = false;
    const t = new ProgressTracker((beat) => {
      void sendBeat(courseId, itemId, beat, { keepalive })
        .then((r) => {
          // Solo en la transición a completado: después cada latido devolvería completed=true.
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

/** Archivo o enlace: al abrir el ítem se marca completado (una sola vez por montaje). */
export function useCompleteOnOpen(courseId: string | undefined, itemId: string, enabled: boolean) {
  const qc = useQueryClient();
  useEffect(() => {
    if (!enabled || !courseId) return;
    void markComplete(courseId, itemId)
      .then(() => qc.invalidateQueries({ queryKey: progressKey(courseId) }))
      .catch(() => { /* sin efecto: es un registro, no una acción del estudiante */ });
  }, [enabled, courseId, itemId, qc]);
}
