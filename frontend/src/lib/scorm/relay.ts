import type { ToAula, ToPlayer } from './protocol';

/**
 * File: scorm/relay.ts
 *
 * El relevo de mensajes entre la página del aula y la contenedora (`/player/<token>`, en el origen de contenido). Del otro lado,
 * `scorm-worker/player/bridge.ts`.
 *
 * - Acepta solo mensajes con `event.origin === contentOrigin` **y** `event.source === frame()` (la ventana del iframe de la contenedora),
 *   con la forma del protocolo: cualquier otra ventana (otro iframe, una pestaña que abrió esta, la propia página) o mal formado se ignora.
 * - Envía siempre con `targetOrigin = contentOrigin`: si el iframe navegara a otro origen, el navegador no entrega nada.
 * - `frame()` debe seguir devolviendo la ventana del iframe aunque React ya lo haya quitado: la contenedora manda su último `commit` o
 *   `terminate` en su `pagehide`, durante el retiro, y el mensaje llega después.
 */
/**
 * Interface: RelayOptions
 *
 * Ventana que escucha (`win`), cómo obtener la ventana del iframe de la contenedora (`frame`), su origen y el receptor de mensajes.
 */
export interface RelayOptions {
  win: Window;
  frame: () => Window | null;
  contentOrigin: string;
  onMessage: (message: ToAula) => void;
}

/**
 * Interface: Relay
 *
 * Canal con la contenedora: `send` hacia ella y `dispose` para dejar de escuchar.
 */
export interface Relay {
  send(message: ToPlayer): void;
  dispose(): void;
}

const isChanges = (v: unknown): v is Record<string, string> =>
  typeof v === 'object' && v !== null && !Array.isArray(v) && Object.values(v as Record<string, unknown>).every((x) => typeof x === 'string');

/**
 * Function: isToAula
 *
 * ¿Es `data` un mensaje de la contenedora bien formado? (`seq` entero ≥ 1: la contenedora suma 1 al guardado antes de enviar).
 */
export function isToAula(data: unknown): data is ToAula {
  if (typeof data !== 'object' || data === null) return false;
  const m = data as Record<string, unknown>;
  switch (m.type) {
    case 'ready': return true;
    case 'error': return m.code === 'load' || m.code === 'api' || m.code === 'missing';
    case 'commit':
    case 'terminate':
      return typeof m.scoId === 'string' && typeof m.seq === 'number' && Number.isSafeInteger(m.seq) && m.seq >= 1 && isChanges(m.changes);
    default: return false;
  }
}

/**
 * Function: createRelay
 *
 * Crea el relevo y empieza a escuchar `message` en `win`. Solo entrega a `onMessage` los mensajes de <isToAula> que vienen del origen y de
 * la ventana esperados; envía siempre con `targetOrigin = contentOrigin`.
 */
export function createRelay({ win, frame, contentOrigin, onMessage }: RelayOptions): Relay {
  const listener = (event: MessageEvent) => {
    const source = frame();
    if (!source || event.origin !== contentOrigin || event.source !== source) return;
    if (isToAula(event.data)) onMessage(event.data);
  };
  win.addEventListener('message', listener);
  return {
    send(message) {
      frame()?.postMessage(message, contentOrigin);
    },
    dispose() {
      win.removeEventListener('message', listener);
    },
  };
}
