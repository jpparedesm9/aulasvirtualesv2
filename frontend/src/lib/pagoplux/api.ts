import { api, apiFetch } from '@/lib/api/client';
import type { ClaimBody, IntentBody, IntentCreated, IntentStatusView } from './types';

/**
 * Constant: anonymous
 *
 * Llamadas públicas sin sesión: un 401 es un error de la pantalla, no una sesión caducada (no se refresca ni se lleva a /login).
 */
const anonymous = { retry: false, redirectOn401: false } as const;

/**
 * Constant: pagoPluxApi
 *
 * Cliente de la API de PagoPlux: `createIntent` crea el pedido, `claim` asigna el `id_transaccion` y `status` consulta el estado.
 */
export const pagoPluxApi = {
  /**
   * Function: createIntent
   *
   * `PLAN`/`PACK` (y la renovación de membresía con sesión) van por la API de la institución; el alta pública de membresía, sin sesión,
   * por la pública (el backend solo la admite para `MEMBERSHIP`).
   */
  createIntent: (body: IntentBody, { signedIn }: { signedIn: boolean }) =>
    body.purpose !== 'MEMBERSHIP' || signedIn
      ? api.post<IntentCreated>('tenant/pagoplux/intents', body)
      : apiFetch<IntentCreated>('public/pagoplux/intents', { method: 'POST', body, ...anonymous }),
  /**
   * Function: claim
   *
   * Asigna el `id_transaccion` al pedido. No liquida: solo el aviso autenticado de PagoPlux lo hace.
   */
  claim: (body: ClaimBody) => apiFetch<IntentStatusView>('public/pagoplux/claim', { method: 'POST', body, ...anonymous }),
  status: (intentId: string) => apiFetch<IntentStatusView>(`public/pagoplux/intents/${encodeURIComponent(intentId)}`, anonymous),
};
