'use client';
import { useQuery } from '@tanstack/react-query';
import { apiFetch } from '@/lib/api/client';
import type { PlaybackDto } from '@/lib/api/types';

/** Una URL firmada a menos de esto de caducar no se usa para montar el reproductor (Bunny la rechazaría a mitad de carga). */
export const PLAYBACK_MARGIN_MS = 60_000;
export const playbackKey = (itemId: string) => ['material-playback', itemId] as const;

export function isPlaybackFresh(p: PlaybackDto | undefined, now = Date.now()): boolean {
  if (!p) return false;
  if (!p.expiresAt) return true;                      // YouTube: no caduca
  return new Date(p.expiresAt).getTime() - now > PLAYBACK_MARGIN_MS;
}

/**
 * URL firmada (15 min) del reproductor. Se considera obsoleta un minuto antes de caducar, así que al volver a montar el
 * reproductor (anterior/siguiente) se pide otra; mientras está montado no se refresca (recargaría el vídeo a mitad).
 */
export function usePlayback(itemId: string, enabled = true) {
  return useQuery<PlaybackDto>({
    queryKey: playbackKey(itemId),
    queryFn: () => apiFetch<PlaybackDto>(`tenant/items/${encodeURIComponent(itemId)}/playback`),
    enabled,
    staleTime: (q) => {
      const p = q.state.data as PlaybackDto | undefined;
      return p?.expiresAt ? Math.max(0, new Date(p.expiresAt).getTime() - Date.now() - PLAYBACK_MARGIN_MS) : Infinity;
    },
    gcTime: 0,
    refetchOnWindowFocus: false,
    retry: false,
  });
}
