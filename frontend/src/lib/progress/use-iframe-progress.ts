'use client';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  bunnyListenMessages, parseBunnyMessage, parseVideoServiceMessage, parseYouTubeMessage, youtubeListenMessage, YOUTUBE_ORIGIN, type VideoServiceSignal,
} from './iframe-protocols';

/**
 * Constant: IFRAME_ADAPTERS_ENABLED
 *
 * Interruptor único de los adaptadores de iframe de terceros (YouTube y Bunny; el servicio de vídeo propio no depende de él). Sus protocolos postMessage no se han podido verificar contra los
 * reproductores reales (ver task-6-report): con `false` ningún iframe emite ni escucha nada y el resto del progreso (vídeo nativo,
 * archivo y enlace) no cambia.
 */
export const IFRAME_ADAPTERS_ENABLED = true;

export type IframeProtocol = 'youtube' | 'bunny' | 'video-service';

/**
 * Interface: IframeProgressOptions
 *
 * Solo `video-service`: origen de entrega (filtro de los `message`) y avisos de token caducado y de fallo del reproductor.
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
 * Origen destino de los mensajes: nunca `'*'`. YouTube es fijo; Bunny, el del propio `src` del iframe.
 */
function targetOrigin(protocol: IframeProtocol, src: string | undefined): string | null {
  if (protocol === 'youtube') return YOUTUBE_ORIGIN;
  try { return src ? new URL(src).origin : null; } catch { return null; }
}

/**
 * Function: useIframeProgress
 *
 * Conecta un iframe de YouTube, Bunny o el servicio de vídeo con el latido: escucha sus `message` (solo los que vienen de su
 * `contentWindow`) y, al cargar, le pide los eventos (el servicio de vídeo los emite sin suscripción y solo se aceptan del
 * `playerOrigin`). Con `active=false` no hace nada. Devuelve el `ref` y el `onLoad` que se pasan al `VideoFrame`.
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

  // Cada carga del iframe incrementa el contador (aunque aún no se mida); la suscripción se envía una vez por carga cuando `on` y
  // `loads > 0` se cumplen, así que si `tracked` llega después de la carga igualmente se suscribe.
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
