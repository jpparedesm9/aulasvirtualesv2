export type Playability = 'ok' | 'unsupported' | 'unknown';
export interface ProbeResult { playability: Playability; durationSeconds?: number }

export const PROBE_TIMEOUT_MS = 8000;
/** `MediaError.MEDIA_ERR_SRC_NOT_SUPPORTED`: el navegador no decodifica el contenedor o el códec. */
const MEDIA_ERR_SRC_NOT_SUPPORTED = 4;

/**
 * Segunda red tras la inspección: un `<video>` oculto sobre un `objectURL`. `loadedmetadata` da la duración y confirma que el
 * navegador del docente lo decodifica; solo un error de «fuente no soportada» bloquea; red, tiempo agotado o un entorno sin
 * `createObjectURL` no dicen nada (`unknown`). La URL se revoca siempre.
 */
export function probeVideo(file: Blob, opts: { timeoutMs?: number; createElement?: () => HTMLVideoElement } = {}): Promise<ProbeResult> {
  const create = typeof URL !== 'undefined' ? (URL as { createObjectURL?: (b: Blob) => string }).createObjectURL : undefined;
  if (typeof create !== 'function') return Promise.resolve({ playability: 'unknown' });
  const url = create.call(URL, file);
  const el = opts.createElement ? opts.createElement() : document.createElement('video');
  return new Promise((resolve) => {
    let done = false;
    const finish = (r: ProbeResult) => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      el.removeEventListener('loadedmetadata', onMeta);
      el.removeEventListener('error', onError);
      try { el.removeAttribute('src'); el.load(); } catch { /* elemento falso en pruebas */ }
      try { URL.revokeObjectURL(url); } catch { /* ya revocada */ }
      resolve(r);
    };
    const onMeta = () => {
      const d = el.duration;
      finish(Number.isFinite(d) && d > 0 ? { playability: 'ok', durationSeconds: Math.round(d) } : { playability: 'ok' });
    };
    const onError = () => finish({ playability: el.error?.code === MEDIA_ERR_SRC_NOT_SUPPORTED ? 'unsupported' : 'unknown' });
    const timer = setTimeout(() => finish({ playability: 'unknown' }), opts.timeoutMs ?? PROBE_TIMEOUT_MS);
    el.addEventListener('loadedmetadata', onMeta);
    el.addEventListener('error', onError);
    el.preload = 'metadata';
    el.muted = true;
    el.src = url;
  });
}
