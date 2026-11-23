'use client';
import { useCallback, useEffect, useRef, useState } from 'react';
import { isApiError } from '@/lib/api/problem';
import { pagoPluxApi } from './api';
import { isIntentId, withIntent } from './checkout-url';
import { loadPaybox, PayboxLoadError, removePaybox } from './paybox-loader';
import type { IntentStatus, Payer, PayboxData, PayboxResponse, PaymentPurpose } from './types';

/**
 * File: pagoplux/hooks.ts
 *
 * Hook for charging with PagoPlux's Paybox (<usePagoPluxCheckout>) and the types of its state. The browser is never proof of payment: the
 * result is decided by the server (PAID, REVIEW or EXPIRED). The full flow is described in <usePagoPluxCheckout>.
 */

/**
 * Type: CheckoutPhase
 *
 * Phase of the payment page. `verifying`: the order expired after an `onAuthorize` with `succeeded` whose `id_transaccion` the server never got to accept (failed
 * claims). It is not a confirmed payment nor an order «to start over»: PagoPlux's notice can still settle it (the server books
 * an expired order that receives money), so the page asks not to pay again.
 */
export type CheckoutPhase = 'form' | 'loading' | 'resuming' | 'ready' | 'processing' | 'paid' | 'review' | 'expired' | 'verifying' | 'error';
/**
 * Type: CheckoutErrorKind
 *
 * Kind of charge error, which the view translates into a message. It comes out of `toCheckoutError`, except `callback` (an `onAuthorize` without
 * `succeeded`) and `timeout` (the status query ran out), which the hook itself sets.
 */
export type CheckoutErrorKind = 'notConfigured' | 'conflict' | 'invalid' | 'identification' | 'rateLimited' | 'forbidden' | 'scripts' | 'callback' | 'timeout' | 'generic';
/**
 * Type: InvalidPayerField
 *
 * Payer datum that the server rejected by name (422 `payer.<field>`); the identification has its own `kind`.
 */
export type InvalidPayerField = 'name' | 'address' | 'phone' | 'email';
/**
 * Interface: CheckoutError
 *
 * Charge error exposed by the hook. `restartable`: timeout on a resumed order without its own `id_transaccion` (neither in the call nor stored in the tab); the view
 * offers «Empezar de nuevo» (`restart`). `field`: with `invalid`, the payer datum the server named, to mark it.
 */
export interface CheckoutError { kind: CheckoutErrorKind; retryAfterSeconds?: number; restartable?: boolean; field?: InvalidPayerField }
/**
 * Type: CheckoutNotice
 *
 * Informational notice of a resumed order: `inProgress` if the server answered that there was already a payment in progress for this reference (409),
 * `pendingResumed` if the URL's order has not been paid yet (or expired) and the page offers the form again.
 */
export type CheckoutNotice = 'inProgress' | 'pendingResumed';

/**
 * Constant: FINAL
 *
 * States in which the SERVER has already decided: the page stops polling.
 */
const FINAL: Partial<Record<IntentStatus, 'paid' | 'review' | 'expired'>> = { PAID: 'paid', REVIEW: 'review', EXPIRED: 'expired' };
const MAX_TRANSACTION_ID = 128;
/**
 * Constant: OPEN_CHECK_MS
 *
 * How often it checks whether the Paybox painted its window and whether it is already showing it.
 */
const OPEN_CHECK_MS = 100;
/**
 * Constant: OPEN_TIMEOUT_MS
 *
 * Maximum wait, from the click on `#pay`, for the Paybox to SHOW its window before offering to open it by hand. Measured in the sandbox
 * (2026-11-21): the click launches `execute`, which requests the session token (6 s) and the merchant data (1 to 11 s) and waits 1 s more before
 * handing them to the iframe, which is the one that asks to show the window: 7 to 20 s. With less, the page would offer to open it by hand (and a second
 * `execute` in parallel) while the first is still on its way.
 */
const OPEN_TIMEOUT_MS = 45_000;

/**
 * Function: samePayer
 *
 * Same payer: the five data fields equal after trimming spaces (the view already trims them; here it does not depend on that).
 */
function samePayer(a: Payer, b: Payer): boolean {
  return (['identification', 'name', 'phone', 'address', 'email'] as const).every((f) => a[f].trim() === b[f].trim());
}

/**
 * Function: payboxMounted
 *
 * The Paybox paints its window inside `#modalPaybox` as soon as it finishes loading its environment (a few hundred milliseconds after `Data.init`),
 * but leaves it HIDDEN, with the payment iframe inside. Until then a click on `#pay` fails inside the script (there is no iframe to talk to) and
 * opens nothing. Without the anchor, never.
 */
function payboxMounted(): boolean {
  return (document.getElementById('modalPaybox')?.childElementCount ?? 0) > 0;
}

/**
 * Function: payboxOpened
 *
 * The Paybox window is already visible: the script removes the `display:none` and `visibility:hidden` it painted it with when the iframe asks to
 * show it.
 */
function payboxOpened(): boolean {
  const box = document.getElementById('modalPaybox')?.firstElementChild;
  if (!box) return false;
  const style = getComputedStyle(box);
  return style.display !== 'none' && style.visibility !== 'hidden';
}

/**
 * Function: transactionIdOf
 *
 * The `id_transaccion` of an `onAuthorize` with `status === 'succeeded'`, or `null` if the response does not have that exact form. The Paybox
 * delivers `{ code, description, status: 'succeeded', detail: { id_transaccion, state, token, … } }` (captured in the sandbox on 2026-11-21: the
 * id is the 36-character UUID of the notice and it does NOT come at the top level); PagoPlux's guide lists the `detail` fields as if they were
 * flat, so an `id_transaccion` at the top level is also valid if `detail` does not carry it.
 *
 * Parameters:
 *
 *    response - What the Paybox delivered to `onAuthorize` (it comes from the browser: its form is not trusted).
 *
 * Returns:
 *
 *    The trimmed id (1 to 128 characters) or `null` if there is no `succeeded` or the id is missing, empty or too long.
 */
export function transactionIdOf(response: unknown): string | null {
  if (!response || typeof response !== 'object') return null;
  const r = response as PayboxResponse;
  if (r.status !== 'succeeded') return null;
  const nested = r.detail && typeof r.detail === 'object' ? (r.detail as { id_transaccion?: unknown }).id_transaccion : undefined;
  const raw = typeof nested === 'string' ? nested : r.id_transaccion;
  if (typeof raw !== 'string') return null;
  const id = raw.trim();
  return id.length > 0 && id.length <= MAX_TRANSACTION_ID ? id : null;
}

/**
 * Function: inProgressIntent
 *
 * The in-progress order reported by a 409 `PAYMENT_IN_PROGRESS` on creation, if it carries an id in UUID form.
 */
function inProgressIntent(e: unknown): string | null {
  if (!isApiError(e) || e.status !== 409 || e.code !== 'PAYMENT_IN_PROGRESS') return null;
  const id = e.problem?.intentId;
  return isIntentId(id) ? id : null;
}

const INVALID_FIELDS: readonly InvalidPayerField[] = ['name', 'address', 'phone', 'email'];

/**
 * Function: toCheckoutError
 *
 * Translates a failure when creating the order or loading the Paybox into a <CheckoutError>: 503 `PAGOPLUX_NOT_CONFIGURED` to `notConfigured`, 409 to
 * `conflict`, 400/422 to `identification` or `invalid` (with the payer field the server named), 429 to `rateLimited` (with
 * `retryAfterSeconds` if present), 401/403 to `forbidden`, script failure to `scripts` and the rest to `generic`.
 */
function toCheckoutError(e: unknown): CheckoutError {
  if (e instanceof PayboxLoadError) return { kind: 'scripts' };
  if (!isApiError(e)) return { kind: 'generic' };
  if (e.status === 503 && e.code === 'PAGOPLUX_NOT_CONFIGURED') return { kind: 'notConfigured' };
  if (e.status === 409) return { kind: 'conflict' };
  if (e.status === 422 || e.status === 400) {
    // the field arrives in errors[] (body validation) or in the field property (a datum that ends up empty after sanitizing); never its value
    const named = typeof e.problem?.field === 'string' ? [...Object.keys(e.fieldErrors), e.problem.field] : Object.keys(e.fieldErrors);
    if (named.some((f) => f.endsWith('identification')) || e.message === 'identification') return { kind: 'identification' };
    const field = INVALID_FIELDS.find((f) => named.includes(`payer.${f}`));
    return field ? { kind: 'invalid', field } : { kind: 'invalid' };
  }
  if (e.status === 429) {
    const wait = e.problem?.retryAfterSeconds;
    return typeof wait === 'number' && wait > 0 ? { kind: 'rateLimited', retryAfterSeconds: wait } : { kind: 'rateLimited' };
  }
  if (e.status === 401 || e.status === 403) return { kind: 'forbidden' };
  return { kind: 'generic' };
}

/**
 * Function: rememberIntent
 *
 * Sets (or removes, with `null`) the order id in the `intent` parameter of the `/pagar` URL, without reloading or adding a history
 * entry: this way reloading the page resumes the order instead of offering another charge. Only the order's UUID, never payer data.
 */
function rememberIntent(id: string | null) {
  if (typeof window === 'undefined') return;
  const next = withIntent(window.location.href, id);
  if (next !== `${window.location.pathname}${window.location.search}`) window.history.replaceState(null, '', next);
}

/**
 * Function: claimKey
 *
 * `sessionStorage` key of the `id_transaccion` pending claim of an order (<storeTransaction>, <storedTransaction> and
 * <forgetTransaction>). The `id_transaccion` of an `onAuthorize` not yet accepted by the server, in `sessionStorage` (this tab only) under a key of the
 * order id: if the page reloads between the payment in the Paybox and the claim, the resumption claims it again. Only the transaction
 * id, never payer data; it proves nothing (the server matches it with PagoPlux's notice). A browser that blocks storage simply does not
 * save it.
 */
const claimKey = (intentId: string) => `pagoplux:claim:${intentId}`;

function storeTransaction(intentId: string, transactionId: string) {
  try { window.sessionStorage.setItem(claimKey(intentId), transactionId); } catch { /* almacenamiento bloqueado o lleno */ }
}

function storedTransaction(intentId: string): string | null {
  try {
    const v = window.sessionStorage.getItem(claimKey(intentId));
    return transactionIdOf({ status: 'succeeded', id_transaccion: v });
  } catch {
    return null;
  }
}

function forgetTransaction(intentId: string) {
  try { window.sessionStorage.removeItem(claimKey(intentId)); } catch { /* almacenamiento bloqueado */ }
}

/**
 * Interface: CheckoutOptions
 *
 * Options of <usePagoPluxCheckout>.
 */
export interface CheckoutOptions {
  purpose: PaymentPurpose;
  ref: string;
  /** CSP nonce of the document: the Paybox scripts carry it. */
  nonce: string;
  /** With an institution user session (membership without a session uses the public API). */
  signedIn: boolean;
  /** Order from the `intent` URL parameter (already in UUID form): on mount its status is queried instead of showing the form. */
  resumeIntent?: string | null;
  /** Interval and cap of the status query after the claim (2 s and 60 s; tests shorten them). */
  pollMs?: number;
  pollTimeoutMs?: number;
  /** Time without the Paybox SHOWING its window after launching the opening until offering to open it by hand (`manualOpen`; 45 s: the sandbox takes 7 to 20 s). */
  openTimeoutMs?: number;
}

/**
 * Function: usePagoPluxCheckout
 *
 * Payment with PagoPlux's Paybox (spec §4.4): creates the order with the billing data, loads the Paybox and starts it; after `onAuthorize`
 * with `succeeded` it claims the `id_transaccion` and queries the order status until the SERVER says PAID, REVIEW or EXPIRED. The browser's
 * callback is never taken as proof of payment: until then the phase is `processing`. The payer's data lives only in the
 * memory of this component; the URL carries only the order id (`intent`), with which a reload, or the server's 409 `PAYMENT_IN_PROGRESS`,
 * resumes the status query of that order (without loading the Paybox; it only claims again an `id_transaccion` that the
 * tab stored before a claim that did not get accepted). While waiting for the result (`processing`), leaving asks for confirmation.
 *
 * A single click (spec §5.2): `submit` creates the order, starts the Paybox and opens it itself (a scheduled click on `#pay` once the Paybox has
 * painted its window), with no intermediate screen. While waiting for the window to be seen (7 to 20 s in the sandbox), `opening` is true
 * (the view keeps the button busy: another click would press `#pay` again). If the window was not shown after `openTimeoutMs`, `manualOpen`
 * asks the view for a button to open it by hand (`open`). The phase
 * stays in `ready` as long as there is a ready order: a closed window or an `onAuthorize` without `succeeded` (which leaves `error.kind ===
 * 'callback'`) loses nothing, and another `submit` with the same payer reopens that order; with another payer it creates a new one (`Data.reload`).
 *
 * Parameters:
 *
 *    options - <CheckoutOptions>: purpose and reference of the charge, CSP nonce, whether there is a session and, optionally, the order to resume.
 *
 * Returns:
 *
 *    `phase` (<CheckoutPhase>), `error` (<CheckoutError>), `notice` (<CheckoutNotice>), `intentId`, `manualOpen`, `opening` and the actions
 *    `submit(payer)`, `open()` and `restart()`.
 */
export function usePagoPluxCheckout({ purpose, ref, nonce, signedIn, resumeIntent = null, pollMs = 2_000, pollTimeoutMs = 60_000, openTimeoutMs = OPEN_TIMEOUT_MS }: CheckoutOptions) {
  const [phase, setPhase] = useState<CheckoutPhase>(() => (isIntentId(resumeIntent) ? 'resuming' : 'form'));
  const [error, setError] = useState<CheckoutError | null>(null);
  const [notice, setNotice] = useState<CheckoutNotice | null>(null);
  const [intentId, setIntentId] = useState<string | null>(null);
  const [manualOpen, setManualOpen] = useState(false);
  /** From `launch` until seeing the Paybox window or switching to the manual button: the view keeps the pay button busy. */
  const [windowOpening, setWindowOpening] = useState(false);
  const alive = useRef(true);
  const currentIntent = useRef<string | null>(null);
  const claimed = useRef(false);
  const initialized = useRef(false);
  const resumed = useRef(false);
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);
  /** Payer of the ready order (`ready`) in the Paybox; `null` in any other phase. In memory only, like the rest of their data. */
  const readyPayer = useRef<Payer | null>(null);
  /** Frame and timer of the opening in progress: they are cancelled on unmount and whenever the ready order stops being ready. */
  const opening = useRef<{ frame: number | null; timer: ReturnType<typeof setTimeout> | null }>({ frame: null, timer: null });

  const stopOpening = useCallback(() => {
    const o = opening.current;
    if (o.frame !== null) cancelAnimationFrame(o.frame);
    if (o.timer !== null) clearTimeout(o.timer);
    o.frame = null;
    o.timer = null;
    setWindowOpening(false);
  }, []);

  /** The ready order stops being ready (payment in progress, resumption, error, another order): no pending opening and no manual button. */
  const leaveReady = useCallback(() => {
    readyPayer.current = null;
    stopOpening();
    setManualOpen(false);
  }, [stopOpening]);

  useEffect(() => {
    alive.current = true;
    return () => {
      alive.current = false;
      if (timer.current) clearTimeout(timer.current);
      stopOpening();
      removePaybox();
    };
  }, [stopOpening]);

  const fail = useCallback((e: CheckoutError) => {
    if (!alive.current) return;
    leaveReady();
    setError(e);
    setPhase('error');
  }, [leaveReady]);

  /**
   * Function: launch
   *
   * Opens the ready order's window: ONE click on `#pay` (which the Paybox watches) as soon as the Paybox has painted its window in `#modalPaybox`, and
   * it waits for it to SHOW. The real order of the script (measured in the sandbox) is: `Data.init` hooks `#pay` instantly, a few
   * hundred milliseconds later it paints the hidden window with its iframe and only then does the click work (before that it fails inside the script and opens
   * nothing); the click starts an exchange with the PagoPlux API and it is the iframe that, 7 to 20 s later, asks to show it. That is why it does not
   * click blindly nor retry (each click launches another exchange in parallel) and «open» means «visible», not «painted». After
   * `openTimeoutMs` without a visible window it switches to the manual button. Without anchors it does not fail: it ends up in `manualOpen` all the same. Opening the window does not
   * decide anything about the payment.
   */
  const launch = useCallback(() => {
    stopOpening();
    setError(null);
    setWindowOpening(true);
    const started = Date.now();
    let clicked = false;
    const watch = () => {
      opening.current.timer = null;
      if (!alive.current) return;
      if (payboxOpened()) { setManualOpen(false); setWindowOpening(false); return; }
      // The single click comes BEFORE the timeout verdict: a first frame (or timer) that lands late, on a busy main thread, must not give up
      // on a window that is already painted without ever having pressed `#pay`.
      if (!clicked && payboxMounted()) {
        clicked = true;
        document.getElementById('pay')?.click();
        if (payboxOpened()) { setManualOpen(false); setWindowOpening(false); return; }
      }
      const elapsed = Date.now() - started;
      if (elapsed >= openTimeoutMs) { setManualOpen(true); setWindowOpening(false); return; }
      opening.current.timer = setTimeout(watch, Math.min(OPEN_CHECK_MS, openTimeoutMs - elapsed));
    };
    opening.current.frame = requestAnimationFrame(() => {
      opening.current.frame = null;
      if (!alive.current) return;
      watch();
    });
  }, [openTimeoutMs, stopOpening]);

  /**
   * Function: settle
   *
   * Claim (if there is a `transactionId`) and query: it ends only with a final server status or when time runs out (without assuming the payment
   * was made). A claim that fails because of the network, a 429 or a 5xx is repeated on the following ticks of the same query (it is idempotent)
   * as long as the order stays `PENDING` or its status is unknown: without it, settlement would depend on the automatic matching. A 409 is a
   * server decision and is not repeated; neither after an accepted claim. Without `transactionId` (resumed order) it only queries,
   * starting with `initial`, and when time runs out the page offers to start over.
   *
   * An accepted claim or a final status removes the `id_transaccion` stored in the tab, except `verifying`: if the order expired without
   * the server ever accepting the `id_transaccion` of a `succeeded`, it is kept so that a reload claims it again (the
   * server admits claiming an expired order) and the page does not invite paying again.
   */
  const settle = useCallback(async (id: string, transactionId: string | null, initial: IntentStatus | null = null) => {
    const deadline = Date.now() + pollTimeoutMs;
    let mustClaim = transactionId !== null;
    let accepted = false;
    const claim = async (): Promise<IntentStatus | null> => {
      try {
        const claimed = (await pagoPluxApi.claim({ intentId: id, transactionId: transactionId! })).status;
        mustClaim = false;
        accepted = true;
        forgetTransaction(id);
        return claimed;
      } catch (e) {
        // a rejected claim decides nothing: PagoPlux's notice can still settle or send it to review
        if (isApiError(e) && e.status === 409) mustClaim = false;
        return null;
      }
    };
    let status: IntentStatus | null = mustClaim ? await claim() : initial;
    for (;;) {
      if (!alive.current || currentIntent.current !== id) return;
      const final = status ? FINAL[status] : undefined;
      if (final) {
        const unconfirmed = final === 'expired' && transactionId !== null && !accepted;
        if (!unconfirmed) forgetTransaction(id);
        setNotice(null);
        setPhase(unconfirmed ? 'verifying' : final);
        return;
      }
      // «Empezar de nuevo» only if nobody paid from this tab: not with a stored id_transaccion either (e.g. a 409 that resumes the
      // order this tab already paid and that is still CLAIMED)
      if (Date.now() >= deadline) { fail(transactionId === null && !storedTransaction(id) ? { kind: 'timeout', restartable: true } : { kind: 'timeout' }); return; }
      await new Promise<void>((resolve) => { timer.current = setTimeout(resolve, pollMs); });
      if (!alive.current || currentIntent.current !== id) return;
      if (mustClaim && (status === null || status === 'PENDING')) {
        const claimed = await claim();
        if (claimed) { status = claimed; continue; }
        if (!alive.current || currentIntent.current !== id) return;
      }
      try {
        status = (await pagoPluxApi.status(id)).status;
      } catch {
        status = null;
      }
    }
  }, [fail, pollMs, pollTimeoutMs]);

  /**
   * Function: resume
   *
   * Resumes an existing order (the URL's on reload, or the one a 409 reports on creation): it only queries its status, which the
   * server decides. 404 (unknown or from another institution) or an order of a DIFFERENT purpose than the page's ⇒ it is removed from the URL and the
   * form returns (a link with the `intent` of someone else's paid order does not show «Pago confirmado» for something that was not bought). `PENDING` or
   * `EXPIRED` with an `id_transaccion` stored in the tab (reload between the payment and the claim) ⇒ it is claimed again (idempotent) and
   * queried. Without it ⇒ nobody has paid yet: the form returns with a notice (that order's Paybox cannot be reopened; a new
   * order for the same reference is admitted by the server, and if the old one was claimed in the meantime, the 409 returns it here). Any other
   * status ⇒ it continues as after the claim, claiming nothing: the browser is never proof of payment.
   */
  const resume = useCallback(async (id: string, reason: CheckoutNotice | null) => {
    leaveReady();
    currentIntent.current = id;
    claimed.current = true;   // a late onAuthorize from a previous Paybox does not claim on the resumed order
    setIntentId(id);
    setError(null);
    setNotice(reason);
    setPhase('resuming');
    rememberIntent(id);
    const backToForm = (notice: CheckoutNotice | null) => {
      currentIntent.current = null;
      claimed.current = false;
      setIntentId(null);
      setNotice(notice);
      setPhase('form');
    };
    let status: IntentStatus | null = null;
    try {
      const view = await pagoPluxApi.status(id);
      if (!alive.current || currentIntent.current !== id) return;
      if (view.purpose !== purpose) { rememberIntent(null); backToForm(null); return; }
      status = view.status;
    } catch (e) {
      if (!alive.current || currentIntent.current !== id) return;
      if (isApiError(e) && e.status === 404) { rememberIntent(null); backToForm(null); return; }
    }
    if (status === 'PENDING' || status === 'EXPIRED') {
      const transactionId = storedTransaction(id);
      if (transactionId) {
        setPhase('processing');
        void settle(id, transactionId);
        return;
      }
      backToForm('pendingResumed');
      return;
    }
    setPhase('processing');
    void settle(id, null, status);
  }, [purpose, settle, leaveReady]);

  /**
   * Function: restart
   *
   * «Empezar de nuevo» after time runs out with a resumed order, or after an expired order (`expired`): it removes the order from the URL and
   * the form returns.
   */
  const restart = useCallback(() => {
    leaveReady();
    currentIntent.current = null;
    claimed.current = false;
    setIntentId(null);
    setError(null);
    setNotice(null);
    rememberIntent(null);
    setPhase('form');
  }, [leaveReady]);

  // leaving or reloading while waiting for a payment result: the browser asks for confirmation (the text is its own)
  useEffect(() => {
    if (phase !== 'processing') return;
    const warn = (e: BeforeUnloadEvent) => {
      e.preventDefault();
      e.returnValue = true;   // browsers older than the version that allows preventDefault here
    };
    window.addEventListener('beforeunload', warn);
    return () => window.removeEventListener('beforeunload', warn);
  }, [phase]);

  useEffect(() => {
    if (resumed.current || !isIntentId(resumeIntent)) return;
    resumed.current = true;
    void resume(resumeIntent, null);
  }, [resumeIntent, resume]);

  /**
   * Function: onAuthorize
   *
   * The Paybox's `onAuthorize`: stable and with no state of its own (it reads the refs), so it works even if the order changes after a `reload`. Without
   * `succeeded` (rejection, odd response) the order stays ready with `error.kind === 'callback'`: the same button opens it again.
   */
  const onAuthorize = useCallback((response: PayboxResponse) => {
    const id = currentIntent.current;
    if (!id || claimed.current || !alive.current) return;
    stopOpening();
    const transactionId = transactionIdOf(response);
    if (!transactionId) {
      if (readyPayer.current) {
        setManualOpen(false);
        setError({ kind: 'callback' });
      } else fail({ kind: 'callback' });
      return;
    }
    leaveReady();
    claimed.current = true;
    // before the claim: if the page reloads now, the resumption can still claim it
    storeTransaction(id, transactionId);
    setError(null);
    setPhase('processing');
    void settle(id, transactionId);
  }, [fail, settle, stopOpening, leaveReady]);

  /**
   * Function: submit
   *
   * With a ready order and the same payer it only reopens the window (no other order or other server query). Otherwise it creates the order,
   * starts the Paybox (or reloads it with `Data.reload` if it was already started) and opens it.
   *
   * While a new order is being created (another payer), the previous one remains the current one (`currentIntent`): a late `succeeded` from its
   * Paybox is claimed all the same. If that happens during the waits, the new order is abandoned without touching anything (neither the URL, nor `intentId`, nor the
   * Paybox, nor the phase): the page continues with the previous payment and does not offer to pay again. The abandoned order expires on the server.
   */
  const submit = useCallback(async (payer: Payer) => {
    if (readyPayer.current && currentIntent.current && samePayer(payer, readyPayer.current)) {
      setNotice(null);
      launch();
      return;
    }
    leaveReady();
    setError(null);
    setNotice(null);
    setPhase('loading');
    // a payment of the previous order started during the waits (onAuthorize with succeeded): that payment takes precedence
    const wasClaimed = claimed.current;
    const paidMeanwhile = () => !wasClaimed && claimed.current;
    try {
      const created = await pagoPluxApi.createIntent({ purpose, ref, payer }, { signedIn });
      if (!alive.current || paidMeanwhile()) return;
      if (!created || typeof created.intentId !== 'string' || !created.data || typeof created.data !== 'object' || !created.scripts) throw new Error('intent');
      await loadPaybox(created.scripts, nonce);
      if (!alive.current || paidMeanwhile()) return;
      const box = window.Data;
      if (!box) throw new PayboxLoadError('Data');
      currentIntent.current = created.intentId;
      claimed.current = false;
      setIntentId(created.intentId);
      rememberIntent(created.intentId);
      const data: PayboxData & { onAuthorize(r: PayboxResponse): void } = { ...created.data, onAuthorize };
      if (initialized.current) box.reload(data);
      else {
        box.init(data);
        initialized.current = true;
      }
      readyPayer.current = { ...payer };
      setPhase('ready');
      launch();
    } catch (e) {
      if (!alive.current || paidMeanwhile()) return;
      const existing = inProgressIntent(e);
      if (existing) { void resume(existing, 'inProgress'); return; }
      fail(toCheckoutError(e));
    }
  }, [purpose, ref, signedIn, nonce, onAuthorize, fail, resume, launch, leaveReady]);

  /**
   * Function: open
   *
   * Opens the ready order's window by hand (the fallback button of `manualOpen`): the Paybox watches the hidden `#pay` button.
   */
  const open = useCallback(() => {
    if (readyPayer.current) launch();
  }, [launch]);

  return { phase, error, notice, intentId, manualOpen, opening: windowOpening, submit, open, restart };
}
