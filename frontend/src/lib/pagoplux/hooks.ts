'use client';
import { useCallback, useEffect, useRef, useState } from 'react';
import { isApiError } from '@/lib/api/problem';
import { pagoPluxApi } from './api';
import { isIntentId, withIntent } from './checkout-url';
import { loadPaybox, PayboxLoadError, removePaybox } from './paybox-loader';
import type { IntentStatus, Payer, PayboxData, PayboxResponse, PaymentPurpose } from './types';

/**
 * `verifying`: el pedido caducó tras un `onAuthorize` con `succeeded` cuyo `id_transaccion` el servidor nunca llegó a aceptar (reclamos
 * caídos). No es un pago confirmado ni un pedido «para empezar de nuevo»: el aviso de PagoPlux aún puede liquidarlo (el servidor asienta
 * un pedido caducado que recibe dinero), así que la página pide no volver a pagar.
 */
export type CheckoutPhase = 'form' | 'loading' | 'resuming' | 'ready' | 'processing' | 'paid' | 'review' | 'expired' | 'verifying' | 'error';
export type CheckoutErrorKind = 'notConfigured' | 'conflict' | 'invalid' | 'identification' | 'rateLimited' | 'forbidden' | 'scripts' | 'callback' | 'timeout' | 'generic';
/** Dato del pagador que el servidor rechazó por su nombre (422 `payer.<campo>`); la identificación tiene su propio `kind`. */
export type InvalidPayerField = 'name' | 'address' | 'phone' | 'email';
/**
 * `restartable`: tiempo agotado en un pedido reanudado sin `id_transaccion` propio (ni en la llamada ni guardado en la pestaña); la vista
 * ofrece «Empezar de nuevo» (`restart`). `field`: con `invalid`, el dato del pagador que el servidor nombró, para marcarlo.
 */
export interface CheckoutError { kind: CheckoutErrorKind; retryAfterSeconds?: number; restartable?: boolean; field?: InvalidPayerField }
/**
 * Aviso informativo de un pedido reanudado: `inProgress` si el servidor respondió que ya había un pago en curso de esta referencia (409),
 * `pendingResumed` si el pedido de la URL aún no se pagó (o caducó) y la página vuelve a ofrecer el formulario.
 */
export type CheckoutNotice = 'inProgress' | 'pendingResumed';

/** Estados en los que el SERVIDOR ya decidió: la página deja de consultar. */
const FINAL: Partial<Record<IntentStatus, 'paid' | 'review' | 'expired'>> = { PAID: 'paid', REVIEW: 'review', EXPIRED: 'expired' };
const MAX_TRANSACTION_ID = 128;

/** El `id_transaccion` de un `onAuthorize` con `status === 'succeeded'`, o `null` si la respuesta no tiene esa forma exacta. */
export function transactionIdOf(response: unknown): string | null {
  if (!response || typeof response !== 'object') return null;
  const r = response as PayboxResponse;
  if (r.status !== 'succeeded' || typeof r.id_transaccion !== 'string') return null;
  const id = r.id_transaccion.trim();
  return id.length > 0 && id.length <= MAX_TRANSACTION_ID ? id : null;
}

/** El pedido en curso que reporta un 409 `PAYMENT_IN_PROGRESS` al crear, si trae un id con forma de UUID. */
function inProgressIntent(e: unknown): string | null {
  if (!isApiError(e) || e.status !== 409 || e.code !== 'PAYMENT_IN_PROGRESS') return null;
  const id = e.problem?.intentId;
  return isIntentId(id) ? id : null;
}

const INVALID_FIELDS: readonly InvalidPayerField[] = ['name', 'address', 'phone', 'email'];

function toCheckoutError(e: unknown): CheckoutError {
  if (e instanceof PayboxLoadError) return { kind: 'scripts' };
  if (!isApiError(e)) return { kind: 'generic' };
  if (e.status === 503 && e.code === 'PAGOPLUX_NOT_CONFIGURED') return { kind: 'notConfigured' };
  if (e.status === 409) return { kind: 'conflict' };
  if (e.status === 422 || e.status === 400) {
    // el campo llega en errors[] (validación del cuerpo) o en la propiedad field (dato que queda vacío tras sanear); nunca su valor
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
 * Pone (o quita, con `null`) el id del pedido en el parámetro `intent` de la URL de `/pagar`, sin recargar ni añadir una entrada al
 * historial: así recargar la página reanuda el pedido en lugar de ofrecer otro cobro. Solo el UUID del pedido, nunca datos del pagador.
 */
function rememberIntent(id: string | null) {
  if (typeof window === 'undefined') return;
  const next = withIntent(window.location.href, id);
  if (next !== `${window.location.pathname}${window.location.search}`) window.history.replaceState(null, '', next);
}

/**
 * `id_transaccion` de un `onAuthorize` aún no aceptado por el servidor, en `sessionStorage` (solo esta pestaña) bajo una clave del id del
 * pedido: si la página se recarga entre el pago en el Paybox y el reclamo, la reanudación lo vuelve a reclamar. Solo el id de la
 * transacción, nunca datos del pagador; no prueba nada (el servidor lo casa con el aviso de PagoPlux). Un navegador que bloquea el
 * almacenamiento simplemente no lo guarda.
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

export interface CheckoutOptions {
  purpose: PaymentPurpose;
  ref: string;
  /** Nonce de la CSP del documento: los scripts del Paybox lo llevan. */
  nonce: string;
  /** Con sesión de usuario de la institución (la membresía sin sesión usa la API pública). */
  signedIn: boolean;
  /** Pedido del parámetro `intent` de la URL (ya con forma de UUID): al montar se consulta su estado en lugar de mostrar el formulario. */
  resumeIntent?: string | null;
  /** Intervalo y tope de la consulta del estado tras el reclamo (2 s y 60 s; las pruebas los acortan). */
  pollMs?: number;
  pollTimeoutMs?: number;
}

/**
 * Pago con el Paybox de PagoPlux (spec §4.4): crea el pedido con los datos de facturación, carga el Paybox y lo inicia; tras `onAuthorize`
 * con `succeeded` reclama el `id_transaccion` y consulta el estado del pedido hasta que el SERVIDOR dice PAID, REVIEW o EXPIRED. El
 * callback del navegador nunca se toma como prueba de pago: hasta entonces la fase es `processing`. Los datos del pagador solo viven en la
 * memoria de este componente; la URL lleva solo el id del pedido (`intent`), con el que una recarga, o el 409 `PAYMENT_IN_PROGRESS` del
 * servidor, reanuda la consulta del estado de ese pedido (sin cargar el Paybox; solo reclama de nuevo un `id_transaccion` que la
 * pestaña guardó antes de un reclamo que no llegó a aceptarse). Mientras se espera el resultado (`processing`), salir pide confirmación.
 */
export function usePagoPluxCheckout({ purpose, ref, nonce, signedIn, resumeIntent = null, pollMs = 2_000, pollTimeoutMs = 60_000 }: CheckoutOptions) {
  const [phase, setPhase] = useState<CheckoutPhase>(() => (isIntentId(resumeIntent) ? 'resuming' : 'form'));
  const [error, setError] = useState<CheckoutError | null>(null);
  const [notice, setNotice] = useState<CheckoutNotice | null>(null);
  const [intentId, setIntentId] = useState<string | null>(null);
  const alive = useRef(true);
  const currentIntent = useRef<string | null>(null);
  const claimed = useRef(false);
  const initialized = useRef(false);
  const resumed = useRef(false);
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);

  useEffect(() => {
    alive.current = true;
    return () => {
      alive.current = false;
      if (timer.current) clearTimeout(timer.current);
      removePaybox();
    };
  }, []);

  const fail = useCallback((e: CheckoutError) => {
    if (!alive.current) return;
    setError(e);
    setPhase('error');
  }, []);

  /**
   * Reclamo (si hay `transactionId`) y consulta: termina solo con un estado final del servidor o al agotar el tiempo (sin dar el pago por
   * hecho). Un reclamo que falla por la red, un 429 o un 5xx se repite en los siguientes tics de la misma consulta (es idempotente)
   * mientras el pedido siga `PENDING` o su estado no se conozca: sin él, la liquidación dependería del casado automático. Un 409 es una
   * decisión del servidor y no se repite; tampoco tras un reclamo aceptado. Sin `transactionId` (pedido reanudado) solo consulta,
   * empezando por `initial`, y al agotar el tiempo la página ofrece empezar de nuevo.
   *
   * Un reclamo aceptado o un estado final quitan el `id_transaccion` guardado en la pestaña, salvo `verifying`: si el pedido caducó sin
   * que el servidor aceptara nunca el `id_transaccion` de un `succeeded`, se conserva para que una recarga lo vuelva a reclamar (el
   * servidor admite reclamar un pedido caducado) y la página no invita a pagar otra vez.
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
        // un reclamo rechazado no decide nada: el aviso de PagoPlux puede liquidar o mandar a revisión igualmente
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
      // «Empezar de nuevo» solo si nadie pagó desde esta pestaña: tampoco con un id_transaccion guardado (p. ej. un 409 que reanuda el
      // pedido que esta pestaña ya pagó y que sigue CLAIMED)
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
   * Reanuda un pedido existente (el de la URL al recargar, o el que reporta un 409 al crear): solo consulta su estado, que decide el
   * servidor. 404 (desconocido o de otra institución) o un pedido de OTRO propósito que el de la página ⇒ se quita de la URL y vuelve el
   * formulario (un enlace con el `intent` de un pedido pagado ajeno no muestra «Pago confirmado» de algo que no se compró). `PENDING` o
   * `EXPIRED` con un `id_transaccion` guardado en la pestaña (recarga entre el pago y el reclamo) ⇒ se vuelve a reclamar (idempotente) y
   * se consulta. Sin él ⇒ nadie lo pagó aún: vuelve el formulario con un aviso (el Paybox de ese pedido no se puede reabrir; un pedido
   * nuevo de la misma referencia lo admite el servidor, y si entretanto el antiguo se reclamó, el 409 lo devuelve aquí). Cualquier otro
   * estado ⇒ se sigue como tras el reclamo, sin reclamar nada: el navegador nunca es prueba de pago.
   */
  const resume = useCallback(async (id: string, reason: CheckoutNotice | null) => {
    currentIntent.current = id;
    claimed.current = true;   // un onAuthorize tardío de un Paybox anterior no reclama sobre el pedido reanudado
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
  }, [purpose, settle]);

  /** «Empezar de nuevo» tras agotar el tiempo con un pedido reanudado: quita el pedido de la URL y vuelve el formulario. */
  const restart = useCallback(() => {
    currentIntent.current = null;
    claimed.current = false;
    setIntentId(null);
    setError(null);
    setNotice(null);
    rememberIntent(null);
    setPhase('form');
  }, []);

  // salir o recargar mientras se espera el resultado de un pago: el navegador pide confirmación (el texto lo pone él)
  useEffect(() => {
    if (phase !== 'processing') return;
    const warn = (e: BeforeUnloadEvent) => {
      e.preventDefault();
      e.returnValue = true;   // navegadores anteriores a la versión que admite preventDefault aquí
    };
    window.addEventListener('beforeunload', warn);
    return () => window.removeEventListener('beforeunload', warn);
  }, [phase]);

  useEffect(() => {
    if (resumed.current || !isIntentId(resumeIntent)) return;
    resumed.current = true;
    void resume(resumeIntent, null);
  }, [resumeIntent, resume]);

  /** `onAuthorize` del Paybox: estable y sin estado propio (lee las refs), así sirve aunque el pedido cambie tras un `reload`. */
  const onAuthorize = useCallback((response: PayboxResponse) => {
    const id = currentIntent.current;
    if (!id || claimed.current || !alive.current) return;
    const transactionId = transactionIdOf(response);
    if (!transactionId) { fail({ kind: 'callback' }); return; }
    claimed.current = true;
    // antes del reclamo: si la página se recarga ahora, la reanudación aún puede reclamarlo
    storeTransaction(id, transactionId);
    setError(null);
    setPhase('processing');
    void settle(id, transactionId);
  }, [fail, settle]);

  const submit = useCallback(async (payer: Payer) => {
    setError(null);
    setNotice(null);
    setPhase('loading');
    try {
      const created = await pagoPluxApi.createIntent({ purpose, ref, payer }, { signedIn });
      if (!created || typeof created.intentId !== 'string' || !created.data || typeof created.data !== 'object' || !created.scripts) throw new Error('intent');
      await loadPaybox(created.scripts, nonce);
      if (!alive.current) return;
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
      setPhase('ready');
    } catch (e) {
      if (!alive.current) return;
      const existing = inProgressIntent(e);
      if (existing) { void resume(existing, 'inProgress'); return; }
      fail(toCheckoutError(e));
    }
  }, [purpose, ref, signedIn, nonce, onAuthorize, fail, resume]);

  /** Abre el modal: el Paybox vigila el botón oculto `#pay`. */
  const open = useCallback(() => {
    if (phase !== 'ready') return;
    document.getElementById('pay')?.click();
  }, [phase]);

  return { phase, error, notice, intentId, submit, open, restart };
}
