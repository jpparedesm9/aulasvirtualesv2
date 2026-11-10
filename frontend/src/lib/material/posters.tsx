'use client';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { createContext, useCallback, useContext, useEffect, useMemo, useRef, type ReactNode } from 'react';
import { useDataSaver } from '@/components/app/data-saver';
import { apiFetch } from '@/lib/api/client';
import type { CourseMaterialDto } from '@/lib/api/types';

const POSTERS_TTL_MS = 30 * 60_000;
const REFRESH_GAP_MS = 2000;
const EMPTY: Record<string, string> = {};

export const videoPostersKey = (courseId: string) => ['video-posters', courseId] as const;

/** ¿Hay algún vídeo del servicio ya listo? Solo entonces tiene sentido pedir pósters. */
export const hasReadyServiceVideo = (m: CourseMaterialDto | undefined): boolean =>
  Boolean(m?.sections.some((s) => s.items.some((i) => i.video?.provider === 'VIDEO_SERVICE' && i.video.status === 'READY')));

const readyIds = (m: CourseMaterialDto | undefined): string[] =>
  m?.sections.flatMap((s) => s.items.filter((i) => i.video?.provider === 'VIDEO_SERVICE' && i.video.status === 'READY').map((i) => i.id)) ?? [];

/**
 * Pósters firmados de los vídeos del servicio (`itemId → URL https`). Las URL caducan en 3-4 h y son sensibles: viven solo en la caché de
 * react-query (en memoria), nunca en la caché del material, en localStorage ni en logs.
 */
export function useVideoPosters(courseId: string, enabled: boolean): Record<string, string> {
  const { data } = useQuery({
    queryKey: videoPostersKey(courseId),
    queryFn: () => apiFetch<{ posters: Record<string, string> }>(`tenant/courses/${encodeURIComponent(courseId)}/material/video-posters`, { redirectOn401: false }),
    enabled, staleTime: POSTERS_TTL_MS, retry: 1,
  });
  return data?.posters ?? EMPTY;
}

interface PostersContext { posters: Record<string, string>; refreshPosters: () => void }
const Ctx = createContext<PostersContext>({ posters: EMPTY, refreshPosters: () => undefined });
export const usePosters = () => useContext(Ctx);

/** Reparte los pósters del curso a las miniaturas; no pide nada si el material no tiene vídeos del servicio listos. */
export function VideoPostersProvider({ courseId, material, children }: { courseId: string; material: CourseMaterialDto | undefined; children: ReactNode }) {
  // Con el ahorro de datos las miniaturas no se pintan: tampoco se piden sus URL firmadas.
  const { active: saver } = useDataSaver();
  const posters = useVideoPosters(courseId, !saver && hasReadyServiceVideo(material));
  const qc = useQueryClient();
  // Un vídeo del servicio nuevo en READY (subida lista, ítem publicado) no está en los pósters cacheados: se piden de nuevo cuando crece el conjunto.
  const ids = readyIds(material).join(',');
  const seen = useRef<Set<string> | null>(null);
  useEffect(() => {
    const prev = seen.current;
    const cur = ids ? ids.split(',') : [];
    seen.current = new Set(cur);
    if (prev?.size && cur.some((i) => !prev.has(i))) void qc.invalidateQueries({ queryKey: videoPostersKey(courseId) });
  }, [ids, qc, courseId]);
  // Varias miniaturas fallan a la vez (URL caducada): una ráfaga provoca una sola petición, no una por imagen.
  const last = useRef(0);
  const refreshPosters = useCallback(() => {
    if (Date.now() - last.current < REFRESH_GAP_MS) return;
    last.current = Date.now();
    void qc.invalidateQueries({ queryKey: videoPostersKey(courseId) });
  }, [qc, courseId]);
  const value = useMemo<PostersContext>(() => ({ posters, refreshPosters }), [posters, refreshPosters]);
  return <Ctx.Provider value={value}>{children}</Ctx.Provider>;
}
