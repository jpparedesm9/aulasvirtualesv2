'use client';
import { useQuery } from '@tanstack/react-query';
import { useCallback, useState } from 'react';
import { apiFetch } from '@/lib/api/client';
import type { PlaybackDto } from '@/lib/api/types';
import type { PlaybackReport } from './playback-meter';

/** Una URL firmada a menos de esto de caducar no se usa para montar el reproductor (Bunny la rechazaría a mitad de carga). */
export const PLAYBACK_MARGIN_MS = 60_000;
export const playbackKey = (itemId: string) => ['material-playback', itemId] as const;

/** ¿Sirve esta URL para cargar un reproductor ahora? Solo decide si pedir otra al (re)montar; NUNCA para desmontar uno ya cargado. */
export function isPlaybackFresh(p: PlaybackDto | undefined, now = Date.now()): boolean {
  if (!p) return false;
  if (!p.expiresAt) return true;                      // YouTube: no caduca
  return new Date(p.expiresAt).getTime() - now > PLAYBACK_MARGIN_MS;
}

/**
 * URL firmada (15 min) del reproductor. Bunny valida el token solo al CARGAR el iframe, así que `data` queda fijada al montar:
 * es estable mientras el consumidor siga montado (el paso del tiempo no la sustituye ni la desmonta). Una URL de caché solo llega a
 * `data` si estaba vigente al montar; si no, se pide otra (`gcTime: 0` descarta la anterior al desmontar). `reload()` pide otra
 * a petición (p. ej. el alumno reabre tras mucho tiempo).
 *
 * Errores: 404/409 (`VIDEO_NOT_READY`, `MEDIA_NOT_CONFIGURED`…) llegan en `error`/`isError` y `data` es `undefined`; nunca se
 * devuelve una URL vieja tras un intento fallido. El consumidor ramifica por `isError`.
 */
export function usePlayback(itemId: string, enabled = true) {
  const query = useQuery<PlaybackDto>({
    queryKey: playbackKey(itemId),
    queryFn: () => apiFetch<PlaybackDto>(`tenant/items/${encodeURIComponent(itemId)}/playback`),
    enabled,
    // Solo se evalúa al montar (sin intervalo ni refetch por foco): una URL a punto de caducar se vuelve a pedir en el montaje.
    staleTime: (q) => {
      const p = q.state.data as PlaybackDto | undefined;
      return p?.expiresAt ? Math.max(0, new Date(p.expiresAt).getTime() - Date.now() - PLAYBACK_MARGIN_MS) : Infinity;
    },
    gcTime: 0,
    refetchOnWindowFocus: false,
    refetchOnReconnect: false,
    retry: false,
  });
  const [pinned, setPinned] = useState<PlaybackDto | undefined>();
  const { data, isFetching, isError, refetch } = query;
  // Se fija una sola vez: la primera URL vigente que llega (de caché o de la red). Ajuste de estado durante el render.
  if (!pinned && data && !isFetching && !isError && isPlaybackFresh(data)) setPinned(data);
  // Devuelve la reproducción nueva (o `undefined` si falló): la renovación del servicio de vídeo envía su `base` al iframe.
  const reload = useCallback(async (): Promise<PlaybackDto | undefined> => {
    const r = await refetch();
    const next = r.isError ? undefined : r.data;
    setPinned(next);
    return next;
  }, [refetch]);
  return { data: isError ? undefined : pinned, error: query.error, isError, isPending: !isError && !pinned, reload };
}

/**
 * Informe de arranque y cortes de una reproducción S3 (spec 2026-10-14 §3.3): una vez por montaje, con `keepalive` porque sale
 * al terminar, al ocultarse la página (cerrar pestaña, bloquear el móvil) o al desmontar. Nunca interrumpe al usuario: cualquier error se descarta.
 */
export async function sendPlaybackReport(itemId: string, report: PlaybackReport): Promise<void> {
  try {
    await apiFetch<void>(`tenant/items/${encodeURIComponent(itemId)}/playback/report`, { method: 'POST', body: report, keepalive: true, redirectOn401: false });
  } catch {
    // solo medición
  }
}
