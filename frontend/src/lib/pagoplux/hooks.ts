'use client';
import { useCallback, useEffect, useRef, useState } from 'react';
import { isApiError } from '@/lib/api/problem';
import { pagoPluxApi } from './api';
import { loadPaybox, PayboxLoadError, removePaybox } from './paybox-loader';
import type { IntentStatus, Payer, PayboxData, PayboxResponse, PaymentPurpose } from './types';

export type CheckoutPhase = 'form' | 'loading' | 'ready' | 'processing' | 'paid' | 'review' | 'expired' | 'error';
export type CheckoutErrorKind = 'notConfigured' | 'conflict' | 'invalid' | 'identification' | 'rateLimited' | 'forbidden' | 'scripts' | 'callback' | 'timeout' | 'generic';
export interface CheckoutError { kind: CheckoutErrorKind; retryAfterSeconds?: number }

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

function toCheckoutError(e: unknown): CheckoutError {
  if (e instanceof PayboxLoadError) return { kind: 'scripts' };
  if (!isApiError(e)) return { kind: 'generic' };
  if (e.status === 503 && e.code === 'PAGOPLUX_NOT_CONFIGURED') return { kind: 'notConfigured' };
  if (e.status === 409) return { kind: 'conflict' };
  if (e.status === 422 || e.status === 400) {
    const identification = Object.keys(e.fieldErrors).some((f) => f.endsWith('identification')) || e.message === 'identification';
    return { kind: identification ? 'identification' : 'invalid' };
  }
  if (e.status === 429) {
    const wait = e.problem?.retryAfterSeconds;
    return typeof wait === 'number' && wait > 0 ? { kind: 'rateLimited', retryAfterSeconds: wait } : { kind: 'rateLimited' };
  }
  if (e.status === 401 || e.status === 403) return { kind: 'forbidden' };
  return { kind: 'generic' };
}

export interface CheckoutOptions {
  purpose: PaymentPurpose;
  ref: string;
  /** Nonce de la CSP del documento: los scripts del Paybox lo llevan. */
  nonce: string;
  /** Con sesión de usuario de la institución (la membresía sin sesión usa la API pública). */
  signedIn: boolean;
  /** Intervalo y tope de la consulta del estado tras el reclamo (2 s y 60 s; las pruebas los acortan). */
  pollMs?: number;
  pollTimeoutMs?: number;
}

/**
 * Pago con el Paybox de PagoPlux (spec §4.4): crea el pedido con los datos de facturación, carga el Paybox y lo inicia; tras `onAuthorize`
 * con `succeeded` reclama el `id_transaccion` y consulta el estado del pedido hasta que el SERVIDOR dice PAID, REVIEW o EXPIRED. El
 * callback del navegador nunca se toma como prueba de pago: hasta entonces la fase es `processing`. Los datos del pagador solo viven en la
 * memoria de este componente.
 */
export function usePagoPluxCheckout({ purpose, ref, nonce, signedIn, pollMs = 2_000, pollTimeoutMs = 60_000 }: CheckoutOptions) {
  const [phase, setPhase] = useState<CheckoutPhase>('form');
  const [error, setError] = useState<CheckoutError | null>(null);
  const [intentId, setIntentId] = useState<string | null>(null);
  const alive = useRef(true);
  const currentIntent = useRef<string | null>(null);
  const claimed = useRef(false);
  const initialized = useRef(false);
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
   * Reclamo y consulta: termina solo con un estado final del servidor o al agotar el tiempo (sin dar el pago por hecho). Un reclamo que
   * falla por la red, un 429 o un 5xx se repite en los siguientes tics de la misma consulta (es idempotente) mientras el pedido siga
   * `PENDING` o su estado no se conozca: sin él, la liquidación dependería del casado automático. Un 409 es una decisión del servidor y no se
   * repite; tampoco tras un reclamo aceptado.
   */
  const settle = useCallback(async (id: string, transactionId: string) => {
    const deadline = Date.now() + pollTimeoutMs;
    let mustClaim = true;
    const claim = async (): Promise<IntentStatus | null> => {
      try {
        const claimed = (await pagoPluxApi.claim({ intentId: id, transactionId })).status;
        mustClaim = false;
        return claimed;
      } catch (e) {
        // un reclamo rechazado no decide nada: el aviso de PagoPlux puede liquidar o mandar a revisión igualmente
        if (isApiError(e) && e.status === 409) mustClaim = false;
        return null;
      }
    };
    let status: IntentStatus | null = await claim();
    for (;;) {
      if (!alive.current || currentIntent.current !== id) return;
      const final = status ? FINAL[status] : undefined;
      if (final) { setPhase(final); return; }
      if (Date.now() >= deadline) { fail({ kind: 'timeout' }); return; }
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

  /** `onAuthorize` del Paybox: estable y sin estado propio (lee las refs), así sirve aunque el pedido cambie tras un `reload`. */
  const onAuthorize = useCallback((response: PayboxResponse) => {
    const id = currentIntent.current;
    if (!id || claimed.current || !alive.current) return;
    const transactionId = transactionIdOf(response);
    if (!transactionId) { fail({ kind: 'callback' }); return; }
    claimed.current = true;
    setError(null);
    setPhase('processing');
    void settle(id, transactionId);
  }, [fail, settle]);

  const submit = useCallback(async (payer: Payer) => {
    setError(null);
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
      const data: PayboxData & { onAuthorize(r: PayboxResponse): void } = { ...created.data, onAuthorize };
      if (initialized.current) box.reload(data);
      else {
        box.init(data);
        initialized.current = true;
      }
      setPhase('ready');
    } catch (e) {
      fail(toCheckoutError(e));
    }
  }, [purpose, ref, signedIn, nonce, onAuthorize, fail]);

  /** Abre el modal: el Paybox vigila el botón oculto `#pay`. */
  const open = useCallback(() => {
    if (phase !== 'ready') return;
    document.getElementById('pay')?.click();
  }, [phase]);

  return { phase, error, intentId, submit, open };
}
