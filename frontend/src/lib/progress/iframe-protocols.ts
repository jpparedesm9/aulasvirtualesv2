/**
 * File: progress/iframe-protocols.ts
 *
 * Interpretation of the `postMessage` messages from iframe players (YouTube, Bunny and the in-house video service) as normalized playback
 * signals.
 */

/**
 * Type: PlayerSignal
 *
 * Normalized playback signal consumed by <ProgressTracker>.
 */
export type PlayerSignal = { type: 'tick'; time: number; duration?: number } | { type: 'stop'; time?: number };

export const YOUTUBE_ORIGIN = 'https://www.youtube-nocookie.com';

/**
 * Function: youtubeEmbedUrl
 *
 * YouTube only emits events via `postMessage` if the embed is loaded with `enablejsapi=1`.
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
 * Signal from a YouTube message, or `null`. Only accepted from the <YOUTUBE_ORIGIN> origin; an `infoDelivery` counts while playing
 * (`playerState` absent or 1) and state changes 0 (end) and 2 (pause) stop.
 */
export function parseYouTubeMessage(raw: unknown, origin: string): PlayerSignal | null {
  if (origin !== YOUTUBE_ORIGIN) return null;
  const m = json(raw);
  if (!m) return null;
  if (m.event === 'infoDelivery' && m.info && typeof m.info === 'object') {
    const info = m.info as Record<string, unknown>;
    const time = num(info.currentTime);
    // Only while playing; YouTube may omit playerState in the periodic infoDelivery (it is not rejected), but an explicit one ≠ 1 is.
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
 * Signal from a Bunny message (player.js protocol): `timeupdate` advances; `pause` and `ended` stop.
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
 * Signals from the video-service player: the progress ones plus token expiry and failures.
 */
export type VideoServiceSignal = PlayerSignal | { type: 'tokenexpired'; time: number } | { type: 'error'; code: string };

/**
 * Function: parseVideoServiceMessage
 *
 * Events from the video-service iframe (`{source:'vp-player', name, detail}`, spec §2.6). Only accepted if they come from the delivery
 * origin (`playerOrigin`) and with `source === 'vp-player'`; there is no subscription message. `ready`, `play` and the rest are ignored.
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
