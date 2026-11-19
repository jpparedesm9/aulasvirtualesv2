import { api, apiFetch } from '@/lib/api/client';
import type { PageResponse } from '@/lib/api/types';
import type { CancelBody, CancelPreview, IncomeView, JoinBody, JoinProvider, JoinResponse, KeepResponse, MemberCancelBody, MemberCancelResponse, MemberRow, MemberStatus, MembershipPaymentRow, MyMembership, OfferUpdate, OfferView, RenewResponse, ReturnResponse } from './types';

/** Las llamadas públicas no tienen sesión: un 401 (enlace no válido) es un error de la pantalla, no una sesión caducada. */
const anonymous = { retry: false, redirectOn401: false } as const;

export interface PageParams { page: number; size: number }
export interface MembersParams extends PageParams { status?: MemberStatus | null }

export const membershipApi = {
  join: (body: JoinBody) => apiFetch<JoinResponse>('public/membership/join', { method: 'POST', body, ...anonymous }),
  afterReturn: (subscriptionId: string) => apiFetch<ReturnResponse>('public/membership/return', { method: 'POST', body: { subscriptionId }, ...anonymous }),
  confirm: (token: string) => apiFetch<ReturnResponse>('public/membership/confirm', { method: 'POST', body: { token }, ...anonymous }),
  me: () => api.get<MyMembership>('tenant/membership/me'),
  /** Con `provider` el medio se elige explícitamente; sin él el cuerpo va vacío y decide el servidor. */
  joinSignedIn: (provider?: JoinProvider) => api.post<JoinResponse>('tenant/membership/join', provider ? { provider } : {}),
  /** «Renovar» una membresía prepago de PagoPlux: devuelve la ruta relativa a `/pagar` que se paga. */
  renew: () => api.post<RenewResponse>('tenant/membership/me/renew', {}),
  cancel: (body: CancelBody = {}) => api.post<MyMembership>('tenant/membership/me/cancel', body),
  keep: () => api.post<KeepResponse>('tenant/membership/me/keep', {}),
  cancelPreview: (userId: string) => api.get<CancelPreview>(`tenant/membership/members/${encodeURIComponent(userId)}/cancel-preview`),
  cancelMember: (userId: string, body: MemberCancelBody) => api.post<MemberCancelResponse>(`tenant/membership/members/${encodeURIComponent(userId)}/cancel`, body),
  offer: () => api.get<OfferView>('tenant/membership/offer'),
  updateOffer: (body: OfferUpdate) => api.put<OfferView>('tenant/membership/offer', body),
  income: () => api.get<IncomeView>('tenant/membership/income'),
  members: ({ page, size, status }: MembersParams) =>
    api.get<PageResponse<MemberRow>>(`tenant/membership/members?page=${page}&size=${size}${status ? `&status=${status}` : ''}`),
  payments: ({ page, size }: PageParams) => api.get<PageResponse<MembershipPaymentRow>>(`tenant/membership/payments?page=${page}&size=${size}`),
};
