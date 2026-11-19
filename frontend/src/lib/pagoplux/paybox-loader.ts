import { JQUERY_ORIGIN, PAYBOX_SCRIPT_ORIGINS } from './origins';
import type { PayboxScripts } from './types';

/** jQuery que exige el Paybox (guía de PagoPlux): versión fija para poder fijar su hash. */
export const JQUERY_URL = `${JQUERY_ORIGIN}/jquery-3.4.1.min.js`;
/**
 * SRI de jQuery 3.4.1, calculado del fichero real el 2026-11-19:
 * `curl -s https://code.jquery.com/jquery-3.4.1.min.js | openssl dgst -sha256 -binary | openssl base64 -A` (88145 bytes).
 */
export const JQUERY_SRI = 'sha256-CSXorXvZcTkaix6Yvo6HppcZGetbYMGWSFlBw8HfCJo=';

/** Error de carga de los scripts del Paybox (la pantalla lo distingue de un error de la API). */
export class PayboxLoadError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'PayboxLoadError';
  }
}

const MARK = 'data-pagoplux';
/** Una carga por URL: dos llamadas a la vez comparten la promesa y no insertan dos veces. */
const pending = new Map<string, { promise: Promise<void>; reject: (e: Error) => void }>();

/** Solo el script del Paybox de los hosts conocidos, por https, sin credenciales en la URL. */
function isPayboxScript(raw: string): boolean {
  try {
    const u = new URL(raw);
    return u.protocol === 'https:' && !u.username && !u.password && (PAYBOX_SCRIPT_ORIGINS as readonly string[]).includes(u.origin);
  } catch {
    return false;
  }
}

function appendScript(src: string, nonce: string, integrity?: string): Promise<void> {
  const known = pending.get(src);
  if (known) return known.promise;
  let reject!: (e: Error) => void;
  const promise = new Promise<void>((resolve, rej) => {
    reject = rej;
    const script = document.createElement('script');
    script.src = src;
    script.async = false;
    // Con 'strict-dynamic' la CSP de /pagar confía en este script por el nonce de la página (y en lo que él cargue).
    script.nonce = nonce;
    script.setAttribute('nonce', nonce);
    if (integrity) {
      // como atributos (no propiedades): así valen en cualquier DOM y se ven en el HTML
      script.setAttribute('integrity', integrity);
      script.setAttribute('crossorigin', 'anonymous');
    }
    script.setAttribute(MARK, '');
    script.addEventListener('load', () => resolve(), { once: true });
    script.addEventListener('error', () => {
      // se retira para que un reintento lo vuelva a insertar
      script.remove();
      pending.delete(src);
      rej(new PayboxLoadError(`script ${src}`));
    }, { once: true });
    document.head.appendChild(script);
  });
  pending.set(src, { promise, reject });
  return promise;
}

/**
 * Carga jQuery 3.4.1 (con SRI) y después el script del Paybox, ambos con el nonce de la CSP de la página. Resuelve cuando el Paybox expuso
 * `window.Data`; rechaza con {@link PayboxLoadError} si una URL no es la esperada, si un script falla o si `Data` no aparece.
 */
export async function loadPaybox(scripts: PayboxScripts, nonce: string): Promise<void> {
  if (scripts.jquery !== JQUERY_URL) throw new PayboxLoadError('jquery');
  if (!isPayboxScript(scripts.paybox)) throw new PayboxLoadError('paybox');
  await appendScript(JQUERY_URL, nonce, JQUERY_SRI);
  // el script del Paybox cambia con cada despliegue de PagoPlux: sin SRI, lo acota el host permitido y la CSP de /pagar
  await appendScript(scripts.paybox, nonce);
  if (typeof window.Data?.init !== 'function' || typeof window.Data.reload !== 'function') throw new PayboxLoadError('Data');
}

/** Al desmontar la página: retira los scripts insertados, cancela las cargas en curso y olvida `window.Data`. */
export function removePaybox(): void {
  for (const { reject } of pending.values()) reject(new PayboxLoadError('removed'));
  pending.clear();
  for (const s of document.querySelectorAll(`script[${MARK}]`)) s.remove();
  delete window.Data;
}
