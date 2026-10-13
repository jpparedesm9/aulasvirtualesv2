'use client';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  bunnyListenMessages, parseBunnyMessage, parseYouTubeMessage, youtubeListenMessage, YOUTUBE_ORIGIN, type PlayerSignal,
} from './iframe-protocols';

/**
 * Interruptor único de los adaptadores de iframe (YouTube y Bunny). Sus protocolos postMessage no se han podido verificar contra los
 * reproductores reales (ver task-6-report): con `false` ningún iframe emite ni escucha nada y el resto del progreso (vídeo nativo,
 * archivo y enlace) no cambia.
 */
export const IFRAME_ADAPTERS_ENABLED = true;

export type IframeProtocol = 'youtube' | 'bunny';

interface Beacon { onTick: (time: number, duration?: number) => void; onStop: (time?: number) => void }

/** Origen destino de los mensajes: nunca `'*'`. YouTube es fijo; Bunny, el del propio `src` del iframe. */
function targetOrigin(protocol: IframeProtocol, src: string | undefined): string | null {
  if (protocol === 'youtube') return YOUTUBE_ORIGIN;
  try { return src ? new URL(src).origin : null; } catch { return null; }
}

/**
 * Conecta un <iframe> de YouTube o Bunny con el latido: escucha sus `message` (solo los que vienen de su `contentWindow`) y, al cargar,
 * le pide los eventos. Con `active=false` no hace nada. Devuelve el `ref` y el `onLoad` que se pasan al `VideoFrame`.
 */
export function useIframeProgress(protocol: IframeProtocol, src: string | undefined, beacon: Beacon, active: boolean) {
  const frame = useRef<HTMLIFrameElement>(null);
  const on = active && IFRAME_ADAPTERS_ENABLED && !!src;
  const { onTick, onStop } = beacon;

  useEffect(() => {
    if (!on) return;
    const handler = (e: MessageEvent) => {
      const win = frame.current?.contentWindow;
      if (!win || e.source !== win) return;
      const signal: PlayerSignal | null = protocol === 'youtube' ? parseYouTubeMessage(e.data, e.origin) : parseBunnyMessage(e.data);
      if (!signal) return;
      if (signal.type === 'tick') onTick(signal.time, signal.duration);
      else onStop(signal.time);
    };
    window.addEventListener('message', handler);
    return () => window.removeEventListener('message', handler);
  }, [on, protocol, onTick, onStop]);

  // Cada carga del iframe incrementa el contador (aunque aún no se mida); la suscripción se envía una vez por carga cuando `on` y
  // `loads > 0` se cumplen, así que si `tracked` llega después de la carga igualmente se suscribe.
  const [loads, setLoads] = useState(0);
  const onLoad = useCallback(() => setLoads((n) => n + 1), []);

  useEffect(() => {
    if (!on || loads === 0) return;
    const win = frame.current?.contentWindow;
    const origin = targetOrigin(protocol, src);
    if (!win || !origin) return;
    const msgs = protocol === 'youtube' ? [youtubeListenMessage()] : bunnyListenMessages();
    for (const m of msgs) win.postMessage(m, origin);
  }, [on, loads, protocol, src]);

  return { iframeRef: frame, onLoad };
}
