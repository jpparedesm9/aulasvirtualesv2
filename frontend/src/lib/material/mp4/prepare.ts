import { faststart as doFaststart, needsFaststart } from './faststart';
import { inspectMp4, type Mp4Info } from './inspect';
import { probeVideo, type ProbeResult } from './probe';

/** Por encima de esto (bits por segundo) se avisa del peso por minuto: con una sola calidad, es lo que corta a quien tiene mala conexión. */
export const MAX_BITRATE_BPS = 5_000_000;
/** Lo que reproducen los navegadores de los estudiantes; HEVC (`hvc1`/`hev1`), ProRes o MPEG-4 parte 2 quedan fuera. */
export const ALLOWED_VIDEO_CODECS: ReadonlySet<string> = new Set(['avc1', 'avc3', 'av01', 'vp09']);
export const ALLOWED_AUDIO_CODECS: ReadonlySet<string> = new Set(['mp4a', 'Opus', 'fLaC']);
const MAX_DURATION_SECONDS = 86_400;

export type VideoWarning = 'slowStart' | 'highBitrate';
export interface PreparedVideo { file: File; durationSeconds?: number; warnings: VideoWarning[]; blocker?: 'codec'; remuxed: boolean }

export interface PrepareDeps {
  inspect?: (file: Blob) => Promise<Mp4Info>;
  probe?: (file: Blob) => Promise<ProbeResult>;
  faststart?: (file: File, info: Mp4Info) => Promise<File>;
}

const isMp4 = (file: File) => /^video\/mp4\b/i.test(file.type) || /\.(mp4|m4v)$/i.test(file.name);
const validDuration = (d: number | undefined) => (d !== undefined && Number.isFinite(d) && d >= 1 && d <= MAX_DURATION_SECONDS ? Math.round(d) : undefined);

/**
 * Duración que lee el navegador (`<video>` metadata, la misma sonda de la preparación S3), redondeada y dentro de 1..86 400 s.
 * Mejor esfuerzo: sin `<video>`, sin metadatos o con un valor fuera de rango devuelve `undefined` (nunca lanza).
 */
export async function readDuration(file: Blob, probe: (file: Blob) => Promise<ProbeResult> = probeVideo): Promise<number | undefined> {
  try {
    return validDuration((await probe(file)).durationSeconds);
  } catch {
    return undefined;
  }
}

/**
 * Prepara un vídeo del camino S3 antes de pedir el ticket (spec 2026-10-14 §2): inspección → códec (bloquea) → `moov` al principio →
 * duración (`mvhd`, si no la sonda) → sonda (solo «no soportado» bloquea) → bitrate (avisa). Cualquier fallo del analizador o del
 * reordenado deja el archivo original: la preparación solo mejora, nunca empeora.
 */
export async function prepareVideoUpload(file: File, deps: PrepareDeps = {}): Promise<PreparedVideo> {
  const inspect = deps.inspect ?? inspectMp4;
  const probe = deps.probe ?? probeVideo;
  const faststart = deps.faststart ?? doFaststart;
  const result: PreparedVideo = { file, warnings: [], remuxed: false };
  let info: Mp4Info | null = null;
  if (isMp4(file)) {
    try {
      info = await inspect(file);
    } catch {
      info = null;   // archivo ilegible para el analizador: se sube tal cual
    }
  }
  if (info) {
    const badVideo = info.videoCodecs.some((c) => !ALLOWED_VIDEO_CODECS.has(c));
    const badAudio = info.audioCodecs.some((c) => !ALLOWED_AUDIO_CODECS.has(c));
    if (badVideo || badAudio) return { ...result, blocker: 'codec' };
    if (!info.moovBeforeMdat) {
      if (needsFaststart(info)) {
        try {
          result.file = await faststart(file, info);
          result.remuxed = true;
        } catch {
          result.warnings.push('slowStart');
        }
      } else {
        result.warnings.push('slowStart');
      }
    }
    result.durationSeconds = validDuration(info.durationSeconds);
  }
  let probed: ProbeResult;
  try {
    probed = await probe(file);
  } catch {
    probed = { playability: 'unknown' };   // sin objectURL o sin <video>: no se sabe, no se bloquea
  }
  if (probed.playability === 'unsupported') return { ...result, file, remuxed: false, blocker: 'codec' };
  if (result.durationSeconds === undefined) result.durationSeconds = validDuration(probed.durationSeconds);
  if (result.durationSeconds !== undefined && (file.size * 8) / result.durationSeconds > MAX_BITRATE_BPS) result.warnings.push('highBitrate');
  return result;
}
