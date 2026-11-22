/**
 * File: retry-mark.ts
 *
 * Marks in the `next` URL to break redirect loops of the session flow. Pure: used by the proxy, the BFF and `requireSession`.
 *
 * About:
 *
 *  - `r=1` (retry): we already came back from a refresh rejected with TOKEN_INVALID (a parallel refresh may have left new cookies).
 *    If there is still no valid `av_at`, or /me gives 401, the session is closed through /bff/auth/logout instead of refreshing again.
 *  - `b=1` (bounce): first same-site bounce because `av_rt` (SameSite=Strict) did not arrive in a navigation started from another site.
 *    If on the second attempt there is still no cookie, it goes to /login.
 */

/**
 * Constant: BASE
 *
 * Fictitious origin so relative paths can be parsed with `URL`; it never appears in the result.
 */
const BASE = 'http://x';

function mark(path: string, key: 'r' | 'b'): string {
  const u = new URL(path, BASE);
  u.searchParams.set(key, '1');
  return u.pathname + u.search + u.hash;
}

function has(path: string, key: 'r' | 'b'): boolean {
  try { return new URL(path, BASE).searchParams.get(key) === '1'; } catch { return false; }
}

function strip(path: string, keys: ('r' | 'b')[]): string {
  try {
    const u = new URL(path, BASE);
    for (const k of keys) u.searchParams.delete(k);
    return u.pathname + u.search + u.hash;
  } catch { return '/'; }
}

/**
 * Function: markRetry
 *
 * `/a?x=1` -> `/a?x=1&r=1` (keeps the existing query and hash). `path` must be a destination already validated with <safeNext>.
 */
export function markRetry(path: string): string { return mark(path, 'r'); }
/**
 * Function: hasRetryMark
 *
 * Does the path carry `r=1`? An unreadable path gives `false`.
 */
export function hasRetryMark(path: string): boolean { return has(path, 'r'); }
/**
 * Function: stripRetryMark
 *
 * Removes `r`; an unreadable path returns `/`.
 */
export function stripRetryMark(path: string): string { return strip(path, ['r']); }

/**
 * Function: markBounce
 *
 * `/a?x=1` -> `/a?x=1&b=1`.
 */
export function markBounce(path: string): string { return mark(path, 'b'); }
/**
 * Function: hasBounceMark
 *
 * Does the path carry `b=1`?
 */
export function hasBounceMark(path: string): boolean { return has(path, 'b'); }
/**
 * Function: stripBounceMark
 *
 * Removes `b`.
 */
export function stripBounceMark(path: string): string { return strip(path, ['b']); }

/**
 * Function: stripMarks
 *
 * Removes both marks (`r` and `b`): a clean destination for the user.
 */
export function stripMarks(path: string): string { return strip(path, ['r', 'b']); }
