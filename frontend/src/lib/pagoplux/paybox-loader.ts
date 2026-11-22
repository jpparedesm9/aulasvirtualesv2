import { JQUERY_ORIGIN, PAYBOX_SCRIPT_ORIGINS } from './origins';
import type { PayboxScripts } from './types';

/**
 * File: pagoplux/paybox-loader.ts
 *
 * Loading of the PagoPlux Paybox scripts (jQuery 3.4.1 with SRI and the Paybox script) with the `/pagar` CSP nonce, and their removal
 * when the page unmounts.
 */

/**
 * Constant: JQUERY_URL
 *
 * jQuery required by the Paybox (PagoPlux's guide): fixed version so its hash can be pinned.
 */
export const JQUERY_URL = `${JQUERY_ORIGIN}/jquery-3.4.1.min.js`;
/**
 * Constant: JQUERY_SRI
 *
 * SRI of jQuery 3.4.1, computed from the real file on 2026-11-19:
 * `curl -s https://code.jquery.com/jquery-3.4.1.min.js | openssl dgst -sha256 -binary | openssl base64 -A` (88145 bytes).
 */
export const JQUERY_SRI = 'sha256-CSXorXvZcTkaix6Yvo6HppcZGetbYMGWSFlBw8HfCJo=';

/**
 * Class: PayboxLoadError
 *
 * Load error of the Paybox scripts (the screen tells it apart from an API error).
 */
export class PayboxLoadError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'PayboxLoadError';
  }
}

const MARK = 'data-pagoplux';
/**
 * Variable: pending
 *
 * One load per URL: two simultaneous calls share the promise and do not insert twice.
 */
const pending = new Map<string, { promise: Promise<void>; reject: (e: Error) => void }>();

/**
 * Function: isPayboxScript
 *
 * Only the Paybox script from the known hosts (<PAYBOX_SCRIPT_ORIGINS>), over https, with no credentials in the URL.
 */
function isPayboxScript(raw: string): boolean {
  try {
    const u = new URL(raw);
    return u.protocol === 'https:' && !u.username && !u.password && (PAYBOX_SCRIPT_ORIGINS as readonly string[]).includes(u.origin);
  } catch {
    return false;
  }
}

/**
 * Function: appendScript
 *
 * Inserts a `<script>` in `document.head` (with nonce, `async = false` and, if given, SRI with `crossorigin=anonymous`) and resolves on load.
 * If it fails, it removes it and rejects with <PayboxLoadError> so a retry inserts it again.
 */
function appendScript(src: string, nonce: string, integrity?: string): Promise<void> {
  const known = pending.get(src);
  if (known) return known.promise;
  let reject!: (e: Error) => void;
  const promise = new Promise<void>((resolve, rej) => {
    reject = rej;
    const script = document.createElement('script');
    script.src = src;
    script.async = false;
    // With 'strict-dynamic' the /pagar CSP trusts this script through the page's nonce (and whatever it loads).
    script.nonce = nonce;
    script.setAttribute('nonce', nonce);
    if (integrity) {
      // as attributes (not properties): so they work in any DOM and show up in the HTML
      script.setAttribute('integrity', integrity);
      script.setAttribute('crossorigin', 'anonymous');
    }
    script.setAttribute(MARK, '');
    script.addEventListener('load', () => resolve(), { once: true });
    script.addEventListener('error', () => {
      // it is removed so a retry inserts it again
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
 * Function: loadPaybox
 *
 * Loads jQuery 3.4.1 (with SRI) and then the Paybox script, both with the page's CSP nonce. It resolves when the Paybox exposed
 * `window.Data`; it rejects with <PayboxLoadError> if a URL is not the expected one, if a script fails or if `Data` does not appear.
 *
 * Parameters:
 *
 *    scripts - jQuery and Paybox URLs returned by the backend; `jquery` must be exactly <JQUERY_URL>.
 *    nonce   - CSP nonce of the document.
 */
export async function loadPaybox(scripts: PayboxScripts, nonce: string): Promise<void> {
  if (scripts.jquery !== JQUERY_URL) throw new PayboxLoadError('jquery');
  if (!isPayboxScript(scripts.paybox)) throw new PayboxLoadError('paybox');
  await appendScript(JQUERY_URL, nonce, JQUERY_SRI);
  // the Paybox script changes with every PagoPlux deployment: without SRI, it is bounded by the allowed host and the /pagar CSP
  await appendScript(scripts.paybox, nonce);
  if (typeof window.Data?.init !== 'function' || typeof window.Data.reload !== 'function') throw new PayboxLoadError('Data');
}

/**
 * Function: removePaybox
 *
 * When the page unmounts: removes the inserted scripts, cancels loads in progress and forgets `window.Data`.
 */
export function removePaybox(): void {
  for (const { reject } of pending.values()) reject(new PayboxLoadError('removed'));
  pending.clear();
  for (const s of document.querySelectorAll(`script[${MARK}]`)) s.remove();
  delete window.Data;
}
