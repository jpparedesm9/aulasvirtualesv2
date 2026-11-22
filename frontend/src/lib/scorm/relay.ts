import type { ToAula, ToPlayer } from './protocol';

/**
 * File: scorm/relay.ts
 *
 * The message relay between the classroom page and the container (`/player/<token>`, on the content origin). On the other side,
 * `scorm-worker/player/bridge.ts`.
 *
 * - It accepts only messages with `event.origin === contentOrigin` **and** `event.source === frame()` (the container iframe's window),
 *   with the protocol's shape: any other window (another iframe, a tab that opened this one, the page itself) or malformed message is ignored.
 * - It always sends with `targetOrigin = contentOrigin`: if the iframe navigated to another origin, the browser would deliver nothing.
 * - `frame()` must keep returning the iframe's window even after React has removed it: the container sends its last `commit` or
 *   `terminate` on its `pagehide`, during removal, and the message arrives afterwards.
 */
/**
 * Interface: RelayOptions
 *
 * Window that listens (`win`), how to obtain the container iframe's window (`frame`), its origin and the message receiver.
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
 * Channel with the container: `send` toward it and `dispose` to stop listening.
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
 * Is `data` a well-formed message from the container? (`seq` integer ≥ 1: the container adds 1 to the saved one before sending).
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
 * Creates the relay and starts listening to `message` on `win`. It only delivers to `onMessage` the <isToAula> messages that come from the expected origin and
 * window; it always sends with `targetOrigin = contentOrigin`.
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
