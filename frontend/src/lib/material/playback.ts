'use client';
import { useQuery } from '@tanstack/react-query';
import { useCallback, useState } from 'react';
import { apiFetch } from '@/lib/api/client';
import type { PlaybackDto } from '@/lib/api/types';
import type { PlaybackReport } from './playback-meter';

/** A signed URL closer than this to expiry is not used to mount the player (it could be rejected halfway through loading). */
export const PLAYBACK_MARGIN_MS = 60_000;
export const playbackKey = (itemId: string) => ['material-playback', itemId] as const;

/** Is this URL good to load a player now? It only decides whether to ask for another on (re)mount; NEVER to unmount one already loaded. */
export function isPlaybackFresh(p: PlaybackDto | undefined, now = Date.now()): boolean {
  if (!p) return false;
  if (!p.expiresAt) return true;                      // YouTube: it does not expire
  return new Date(p.expiresAt).getTime() - now > PLAYBACK_MARGIN_MS;
}

/**
 * Signed URL of the player. `data` is pinned on mount: it is stable while the consumer stays mounted (the passage of time neither
 * replaces nor unmounts it). A cached URL only reaches `data` if it was still valid on mount; otherwise another one is requested
 * (`gcTime: 0` drops the previous one on unmount). `reload()` asks for another on demand (e.g. the student reopens after a long time).
 *
 * Errors: 404/409 (`VIDEO_NOT_READY`, `MEDIA_NOT_CONFIGURED`…) arrive in `error`/`isError` and `data` is `undefined`; an old URL is
 * never returned after a failed attempt. The consumer branches on `isError`.
 */
export function usePlayback(itemId: string, enabled = true) {
  const query = useQuery<PlaybackDto>({
    queryKey: playbackKey(itemId),
    queryFn: () => apiFetch<PlaybackDto>(`tenant/items/${encodeURIComponent(itemId)}/playback`),
    enabled,
    // Only evaluated on mount (no interval, no refetch on focus): a URL about to expire is requested again when mounting.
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
  // Pinned once: the first valid URL that arrives (from cache or network). State adjustment during render.
  if (!pinned && data && !isFetching && !isError && isPlaybackFresh(data)) setPinned(data);
  // Returns the new playback (or `undefined` if it failed): the video-service renewal sends its `base` to the iframe.
  const reload = useCallback(async (): Promise<PlaybackDto | undefined> => {
    const r = await refetch();
    const next = r.isError ? undefined : r.data;
    setPinned(next);
    return next;
  }, [refetch]);
  return { data: isError ? undefined : pinned, error: query.error, isError, isPending: !isError && !pinned, reload };
}

/**
 * Startup and stall report of an S3 playback (spec 2026-10-14 §3.3): once per mount, with `keepalive` because it is sent on end,
 * when the page is hidden (closing the tab, locking the phone) or on unmount. It never interrupts the user: any error is dropped.
 */
export async function sendPlaybackReport(itemId: string, report: PlaybackReport): Promise<void> {
  try {
    await apiFetch<void>(`tenant/items/${encodeURIComponent(itemId)}/playback/report`, { method: 'POST', body: report, keepalive: true, redirectOn401: false });
  } catch {
    // measurement only
  }
}
