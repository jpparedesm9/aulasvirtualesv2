'use client';
import { createElement, useEffect, useState } from 'react';
import { MeetLoading } from './meet-loading';

/** Tag the Nexora script registers. */
const TAG = 'nexora-meeting';

/** Reasons the element reports in `left` (Nexora integration guide, §6); anything else is treated as `error`. */
const LEAVE_REASONS: ReadonlySet<string> = new Set(['left', 'ended', 'kicked', 'suspended', 'replaced', 'error']);

/**
 * Function: scriptUrl
 *
 * Address of the element's script for a Nexora base URL, or null if the base is not acceptable. Only `https://` (and `http://localhost`,
 * for local development) bases without credentials, query or fragment are accepted: the value comes from the backend but ends up as a
 * script source, so it is never used unchecked.
 *
 * Parameters:
 *
 *    serverUrl - Nexora base URL (`join.serverUrl`).
 *
 * Returns:
 *
 *    `${serverUrl}/ui/v1/nexora-meeting.js` normalised, or null.
 */
function scriptUrl(serverUrl: string): string | null {
  let url: URL;
  try { url = new URL(serverUrl); } catch { return null; }
  const secure = url.protocol === 'https:' || (url.protocol === 'http:' && url.hostname === 'localhost');
  if (!secure || url.username || url.password || url.search || url.hash) return null;
  return `${url.origin}${url.pathname.replace(/\/+$/, '')}/ui/v1/nexora-meeting.js`;
}

/** The script already in the page for `src` (inserted by this room or by another one), if any. */
const existingScript = (src: string) => Array.from(document.scripts).find((s) => s.src === src);

/**
 * Function: loadScript
 *
 * Makes sure the element's script is in the page exactly once. `script-src` is `'nonce-…' 'strict-dynamic'`: a script inserted by the page's own
 * (nonce-trusted) code is allowed, so no nonce or host entry is needed. A script that fails to load is removed so that a retry inserts a fresh one.
 *
 * Returns:
 *
 *    The script element that carries the load (new or already there).
 */
function loadScript(src: string): HTMLScriptElement {
  const found = existingScript(src);
  if (found) return found;
  const script = document.createElement('script');
  script.type = 'module';
  script.src = src;
  script.addEventListener('error', () => script.remove(), { once: true });
  document.head.appendChild(script);
  return script;
}

/**
 * Function: NexoraMeetingRoom
 *
 * The Nexora room: the `<nexora-meeting>` element (a single ~39 KB file served by Nexora itself, no npm package). It is only loaded through
 * `next/dynamic` with `ssr: false` from `meet-room.tsx`. It inserts the script `${serverUrl}/ui/v1/nexora-meeting.js` once, waits for the element
 * to be defined and renders it with the token and the language; the element shows its own final screen.
 *
 * Removing or moving the element takes the person out of the meeting, so its `key` and its parent never change while the room is mounted.
 *
 * Parameters:
 *
 *    serverUrl - Nexora base URL (`join.serverUrl`); anything but `https://` (or `http://localhost`) is refused with `onError`.
 *    token     - Participant token (a credential: it only goes in the element's attribute; it is never logged or stored).
 *    locale    - Language of the element.
 *    onLeft    - Receives the `reason` of the element's `left` event: `left`, `ended`, `kicked`, `suspended`, `replaced` or `error`.
 *    onError   - Called when the address is not valid or the script fails to load.
 */
export default function NexoraMeetingRoom({ serverUrl, token, locale, onLeft, onError }: {
  serverUrl: string;
  token: string;
  locale: 'es' | 'en';
  onLeft: (reason: string) => void;
  onError: () => void;
}) {
  const [ready, setReady] = useState(false);
  // Callback ref kept in state: the listener below attaches as soon as the element exists.
  const [element, setElement] = useState<HTMLElement | null>(null);

  useEffect(() => {
    const src = scriptUrl(serverUrl);
    if (!src) { onError(); return; }
    let active = true;
    const failed = () => { if (active) onError(); };
    let script: HTMLScriptElement | null = null;
    if (!customElements.get(TAG)) {
      script = loadScript(src);
      script.addEventListener('error', failed);
    }
    void customElements.whenDefined(TAG).then(() => { if (active) setReady(true); });
    return () => {
      active = false;
      script?.removeEventListener('error', failed);
    };
  }, [serverUrl, onError]);

  useEffect(() => {
    if (!element) return;
    const onLeaveEvent = (event: Event) => {
      const reason = (event as CustomEvent<{ reason?: string } | null>).detail?.reason ?? '';
      onLeft(LEAVE_REASONS.has(reason) ? reason : 'error');
    };
    element.addEventListener('left', onLeaveEvent);
    return () => element.removeEventListener('left', onLeaveEvent);
  }, [element, onLeft]);

  // The element fills its container, so the container has a defined height (the room area of the page).
  return <div className="h-full w-full">{ready ? createElement(TAG, { ref: setElement, token, locale }) : <MeetLoading />}</div>;
}
