/** Señal de reproducción normalizada que consume `ProgressTracker`. */
export type PlayerSignal = { type: 'tick'; time: number; duration?: number } | { type: 'stop'; time?: number };

export const YOUTUBE_ORIGIN = 'https://www.youtube-nocookie.com';

/** YouTube solo emite eventos por `postMessage` si el embed se carga con `enablejsapi=1`. */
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
