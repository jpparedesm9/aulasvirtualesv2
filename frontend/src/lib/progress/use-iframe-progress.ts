'use client';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  bunnyListenMessages, parseBunnyMessage, parseVideoServiceMessage, parseYouTubeMessage, youtubeListenMessage, YOUTUBE_ORIGIN, type VideoServiceSignal,
} from './iframe-protocols';

/**
 * Constant: IFRAME_ADAPTERS_ENABLED
 *
 * Single switch for the third-party iframe adapters (YouTube and Bunny; the in-house video service does not depend on it). Their postMessage protocols could not be verified against the
 * real players (see task-6-report): with `false` no iframe emits or listens to anything and the rest of the progress (native video,
 * file and link) does not change.
 */
export const IFRAME_ADAPTERS_ENABLED = true;

export type IframeProtocol = 'youtube' | 'bunny' | 'video-service';

/**
 * Interface: IframeProgressOptions
 *
 * `video-service` only: delivery origin (filter of the `message` events) and notices of an expired token and of a player failure.
 */
export interface IframeProgressOptions {
  playerOrigin?: string | null;
  onTokenExpired?: (currentTime: number) => void;
  onError?: (code: string) => void;
}

interface Beacon { onTick: (time: number, duration?: number) => void; onStop: (time?: number) => void }

/**
 * Function: targetOrigin
 *
 * Target origin of the messages: never `'*'`. YouTube is fixed; Bunny, the iframe's own `src`.
 */
function targetOrigin(protocol: IframeProtocol, src: string | undefined): string | null {
  if (protocol === 'youtube') return YOUTUBE_ORIGIN;
  try { return src ? new URL(src).origin : null; } catch { return null; }
}

/**
 * Function: useIframeProgress
 *
 * Connects a YouTube, Bunny or video-service iframe to the heartbeat: it listens to its `message` events (only those coming from its
 * `contentWindow`) and, on load, asks it for the events (the video service emits them without a subscription and they are only accepted from the
 * `playerOrigin`). With `active=false` it does nothing. It returns the `ref` and the `onLoad` that are passed to the `VideoFrame`.
 */
export function useIframeProgress(protocol: IframeProtocol, src: string | undefined, beacon: Beacon, active: boolean, options: IframeProgressOptions = {}) {
  const frame = useRef<HTMLIFrameElement>(null);
  const service = protocol === 'video-service';
  const on = active && !!src && (service ? !!options.playerOrigin : IFRAME_ADAPTERS_ENABLED);
  const { onTick, onStop } = beacon;
  const { playerOrigin, onTokenExpired, onError } = options;

  useEffect(() => {
    if (!on) return;
    const handler = (e: MessageEvent) => {
      const win = frame.current?.contentWindow;
      if (!win || e.source !== win) return;
      const signal: VideoServiceSignal | null = protocol === 'youtube' ? parseYouTubeMessage(e.data, e.origin)
        : protocol === 'bunny' ? parseBunnyMessage(e.data) : parseVideoServiceMessage(e.data, e.origin, playerOrigin);
      if (!signal) return;
      if (signal.type === 'tick') onTick(signal.time, signal.duration);
      else if (signal.type === 'stop') onStop(signal.time);
      else if (signal.type === 'tokenexpired') onTokenExpired?.(signal.time);
      else onError?.(signal.code);
    };
    window.addEventListener('message', handler);
    return () => window.removeEventListener('message', handler);
  }, [on, protocol, onTick, onStop, playerOrigin, onTokenExpired, onError]);

  // Each iframe load increments the counter (even if nothing is measured yet); the subscription is sent once per load when `on` and
  // `loads > 0` hold, so if `tracked` arrives after the load it still subscribes.
  const [loads, setLoads] = useState(0);
  const onLoad = useCallback(() => setLoads((n) => n + 1), []);

  useEffect(() => {
    if (!on || service || loads === 0) return;
    const win = frame.current?.contentWindow;
    const origin = targetOrigin(protocol, src);
    if (!win || !origin) return;
    const msgs = protocol === 'youtube' ? [youtubeListenMessage()] : bunnyListenMessages();
    for (const m of msgs) win.postMessage(m, origin);
  }, [on, service, loads, protocol, src]);

  return { iframeRef: frame, onLoad };
}
