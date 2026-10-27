import type { RefObject } from 'react';
import type { NativeVideoControl } from '@/components/ui/native-video';

/** Control del iframe del servicio de vídeo: el de un `<video>` nativo más lo que solo tiene el iframe. */
export interface IframeVideoControl extends NativeVideoControl {
  /** Lo alimenta cada `timeupdate` del reproductor (cada `progress` s): `currentTime()` devuelve el último. */
  onTimeupdate(time: number): void;
  /** Renovación del token: nueva `base` firmada y segundo en el que seguir, sin recargar el iframe. */
  setSource(base: string, startAt: number): void;
}

/**
 * `NativeVideoControl` sobre `postMessage` (spec §3.5, comandos `vp-host` §2.6). Los comandos van SIEMPRE con `targetOrigin =
 * playerOrigin` (nunca `'*'`): si el iframe navegara a otro origen, el navegador los descarta. `currentTime()` es el último
 * `timeupdate` (con `progress=5`, error máximo de 5 s) o el último `seek`.
 */
export function createIframeVideoControl(iframeRef: RefObject<HTMLIFrameElement | null>, playerOrigin: string): IframeVideoControl {
  let last = 0;
  const post = (cmd: Record<string, unknown>) => iframeRef.current?.contentWindow?.postMessage({ source: 'vp-host', ...cmd }, playerOrigin);
  return {
    currentTime: () => last,
    seek(seconds, play) {
      const time = Number.isFinite(seconds) ? Math.max(0, seconds) : 0;
      last = time;
      post({ name: 'seek', time });
      if (play) post({ name: 'play' });
    },
    pause: () => post({ name: 'pause' }),
    onTimeupdate(time) { if (Number.isFinite(time)) last = time; },
    setSource: (base, startAt) => post({ name: 'setSource', base, startAt }),
  };
}
