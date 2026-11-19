import type { Entitlement, PriceView, Quota, Quotas } from '@/lib/billing/types';

/** Cupo sin límite y sin uso (v2), para completar fixtures que no miran los cupos. */
export const unlimitedQuota: Quota = { limit: null, used: 0, fromCredits: 0, credits: 0 };
export const quota = (limit: number | null, used = 0, credits = 0, fromCredits = 0): Quota => ({ limit, used, fromCredits, credits });
export const UNLIMITED_QUOTAS: Quotas = { aiCalls: unlimitedQuota, meetingMinutes: unlimitedQuota, recordingMinutes: unlimitedQuota, transcriptionMinutes: unlimitedQuota };

/** Campos v2 de `Entitlement` con valores neutros (sin exención, sin cupos, cupos no impuestos). */
export const ENTITLEMENT_V2: Pick<Entitlement, 'exempt' | 'quotas' | 'videoBytesLimit' | 'commissionPct' | 'quotasEnforced'> = {
  exempt: false, quotas: UNLIMITED_QUOTAS, videoBytesLimit: null, commissionPct: 10, quotasEnforced: false,
};
/** Campos v2 de `PriceView` (cupos sin límite, comisión 10 %). */
export const PRICE_V2: Pick<PriceView, 'aiCallsMonth' | 'meetingMinutesMonth' | 'recordingMinutesMonth' | 'transcriptionMinutesMonth' | 'videoGb' | 'commissionPct' | 'customDomain'> = {
  aiCallsMonth: null, meetingMinutesMonth: null, recordingMinutesMonth: null, transcriptionMinutesMonth: null, videoGb: null, commissionPct: 10, customDomain: false,
};
/** `pagoPluxEnabled` de `BillingOverview`: PagoPlux apagado en la plataforma (los casos de PayPal de siempre). */
export const PAGOPLUX_OFF = { pagoPluxEnabled: false } as const;
/** Campos v2 de `BillingPlanView` del portal. */
export const PLAN_V2 = { aiCallsMonth: null, meetingMinutesMonth: null, recordingMinutesMonth: null, transcriptionMinutesMonth: null, videoGb: null, commissionPct: null, customDomain: false } as const;
