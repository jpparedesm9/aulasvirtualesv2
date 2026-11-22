/**
 * File: progress/iframe-protocols.ts
 *
 * Interpretación de los mensajes `postMessage` de los reproductores en iframe (YouTube, Bunny y el servicio de vídeo propio) como señales
 * de reproducción normalizadas.
 */

/**
 * Type: PlayerSignal
 *
 * Señal de reproducción normalizada que consume <ProgressTracker>.
 */
export type PlayerSignal = { type: 'tick'; time: number; duration?: number } | { type: 'stop'; time?: number };

export const YOUTUBE_ORIGIN = 'https://www.youtube-nocookie.com';

/**
 * Function: youtubeEmbedUrl
 *
 * YouTube solo emite eventos por `postMessage` si el embed se carga con `enablejsapi=1`.
 */
export function youtubeEmbedUrl(src: string): string {
  try {
    const u = new URL(src);
    u.searchParams.set('enablejsapi', '1');
    return u.toString();
  } catch { return src; }
}

export const youtubeListenMessage = () => JSON.stringify({ event: 'listening', id: 1, channel: 'widget' });

function json(raw: unknown): Record<string, unknown> | null {
  try {
    const v = typeof raw === 'string' ? JSON.parse(raw) : raw;
    return v && typeof v === 'object' ? (v as Record<string, unknown>) : null;
  } catch { return null; }
}

const num = (v: unknown): number | undefined => (typeof v === 'number' && Number.isFinite(v) ? v : undefined);

/**
 * Function: parseYouTubeMessage
 *
 * Señal de un mensaje de YouTube, o `null`. Solo se acepta del origen <YOUTUBE_ORIGIN>; un `infoDelivery` cuenta mientras reproduce
 * (`playerState` ausente o 1) y los cambios de estado 0 (fin) y 2 (pausa) paran.
 */
export function parseYouTubeMessage(raw: unknown, origin: string): PlayerSignal | null {
  if (origin !== YOUTUBE_ORIGIN) return null;
  const m = json(raw);
  if (!m) return null;
  if (m.event === 'infoDelivery' && m.info && typeof m.info === 'object') {
    const info = m.info as Record<string, unknown>;
    const time = num(info.currentTime);
    // Solo mientras reproduce; YouTube puede omitir playerState en el infoDelivery periódico (no se rechaza), pero uno explícito ≠ 1 sí.
    if (time === undefined || (info.playerState !== undefined && info.playerState !== 1)) return null;
    return { type: 'tick', time, duration: num(info.duration) };
  }
  if (m.event === 'onStateChange' && (m.info === 0 || m.info === 2)) return { type: 'stop' };
  return null;
}

export const bunnyListenMessages = () => ['timeupdate', 'pause', 'ended']
  .map((value) => JSON.stringify({ context: 'player.js', version: '0.0.11', method: 'addEventListener', value }));

/**
 * Function: parseBunnyMessage
 *
 * Señal de un mensaje de Bunny (protocolo player.js): `timeupdate` avanza; `pause` y `ended` paran.
 */
export function parseBunnyMessage(raw: unknown): PlayerSignal | null {
  const m = json(raw);
  if (!m || m.context !== 'player.js') return null;
  if (m.event === 'timeupdate' && m.value && typeof m.value === 'object') {
    const v = m.value as Record<string, unknown>;
    const time = num(v.seconds);
    return time === undefined ? null : { type: 'tick', time, duration: num(v.duration) };
  }
  if (m.event === 'pause' || m.event === 'ended') return { type: 'stop' };
  return null;
}

/**
 * Type: VideoServiceSignal
 *
 * Señales del reproductor del servicio de vídeo: las de progreso más la caducidad del token y los fallos.
 */
export type VideoServiceSignal = PlayerSignal | { type: 'tokenexpired'; time: number } | { type: 'error'; code: string };

/**
 * Function: parseVideoServiceMessage
 *
 * Eventos del iframe del servicio de vídeo (`{source:'vp-player', name, detail}`, spec §2.6). Solo se aceptan si vienen del origen de
 * entrega (`playerOrigin`) y con `source === 'vp-player'`; no hay mensaje de suscripción. `ready`, `play` y el resto se ignoran.
 */
export function parseVideoServiceMessage(raw: unknown, origin: string, playerOrigin: string | null | undefined): VideoServiceSignal | null {
  if (!playerOrigin || origin !== playerOrigin) return null;
  const m = json(raw);
  if (!m || m.source !== 'vp-player') return null;
  const detail = m.detail && typeof m.detail === 'object' ? (m.detail as Record<string, unknown>) : {};
  switch (m.name) {
    case 'timeupdate': {
      const time = num(detail.currentTime);
      return time === undefined ? null : { type: 'tick', time, duration: num(detail.duration) };
    }
    case 'pause':
    case 'ended':
      return { type: 'stop' };
    case 'tokenexpired':
      return { type: 'tokenexpired', time: num(detail.currentTime) ?? 0 };
    case 'error':
      return { type: 'error', code: typeof detail.code === 'string' ? detail.code : 'failed' };
    default:
      return null;
  }
}
