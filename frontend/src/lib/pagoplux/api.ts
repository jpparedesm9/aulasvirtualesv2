import { api, apiFetch } from '@/lib/api/client';
import type { ClaimBody, IntentBody, IntentCreated, IntentStatusView } from './types';

/**
 * Constant: anonymous
 *
 * Public calls without a session: a 401 is a screen error, not an expired session (no refresh and no redirect to /login).
 */
const anonymous = { retry: false, redirectOn401: false } as const;

/**
 * Constant: pagoPluxApi
 *
 * PagoPlux API client: `createIntent` creates the order, `claim` assigns the `id_transaccion` and `status` queries the status.
 */
export const pagoPluxApi = {
  /**
   * Function: createIntent
   *
   * `PLAN`/`PACK` (and the membership renewal with a session) go through the institution's API; the public membership sign-up, without a session,
   * through the public one (the backend only admits it for `MEMBERSHIP`).
   */
  createIntent: (body: IntentBody, { signedIn }: { signedIn: boolean }) =>
    body.purpose !== 'MEMBERSHIP' || signedIn
      ? api.post<IntentCreated>('tenant/pagoplux/intents', body)
      : apiFetch<IntentCreated>('public/pagoplux/intents', { method: 'POST', body, ...anonymous }),
  /**
   * Function: claim
   *
   * Assigns the `id_transaccion` to the order. It does not settle: only PagoPlux's authenticated notice does.
   */
  claim: (body: ClaimBody) => apiFetch<IntentStatusView>('public/pagoplux/claim', { method: 'POST', body, ...anonymous }),
  status: (intentId: string) => apiFetch<IntentStatusView>(`public/pagoplux/intents/${encodeURIComponent(intentId)}`, anonymous),
};
