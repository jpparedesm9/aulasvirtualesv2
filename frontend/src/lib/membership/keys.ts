import type { MembersParams, PageParams } from './api';

/** Raíz de las claves de membresía. */
export const membershipKey = ['membership'] as const;
export const myMembershipKey = [...membershipKey, 'me'] as const;
export const offerKey = [...membershipKey, 'offer'] as const;
export const incomeKey = [...membershipKey, 'income'] as const;
export const membersKey = (p: MembersParams) => [...membershipKey, 'members', p.page, p.size, p.status ?? null] as const;
export const membershipPaymentsKey = (p: PageParams) => [...membershipKey, 'payments', p.page, p.size] as const;
export const cancelPreviewKey = (userId: string) => [...membershipKey, 'cancel-preview', userId] as const;
