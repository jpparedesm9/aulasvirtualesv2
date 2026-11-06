import { z } from 'zod';
import type { PackView, PriceView, PublicPlans } from '@/lib/billing/types';

const planSchema = z.object({
  code: z.string().regex(/^[A-Z][A-Z0-9_]{1,31}$/),
  name: z.string().min(1).max(80),
  kind: z.enum(['FREE', 'TIERED', 'COMMUNITY']),
  maxUsers: z.number().int().min(1).nullable(),
  monthlyPriceCents: z.number().int().min(0),
  annualPriceCents: z.number().int().min(0),
  annualAllowed: z.boolean(),
  active: z.boolean(),
  description: z.string().max(500).nullish(),
  aiCallsMonth: z.number().int().min(0).nullish(),
  meetingMinutesMonth: z.number().int().min(0).nullish(),
  recordingMinutesMonth: z.number().int().min(0).nullish(),
  transcriptionMinutesMonth: z.number().int().min(0).nullish(),
  videoGb: z.number().int().min(0).nullish(),
  commissionPct: z.number().int().min(0).max(50).nullish(),
  customDomain: z.boolean().nullish(),
});
const packSchema = z.object({
  code: z.string().min(1).max(32), name: z.string().min(1).max(80), kind: z.enum(['AI', 'MEETING', 'RECORDING']), units: z.number().int().min(1),
  bonusKind: z.enum(['AI', 'MEETING', 'RECORDING']).nullish(), bonusUnits: z.number().int().min(1).nullish(), priceCents: z.number().int().min(1),
  active: z.boolean().nullish(), sortOrder: z.number().int().nullish(),
});
const responseSchema = z.object({
  plans: z.array(z.unknown()), annualDiscountPct: z.number().int().min(0).max(90), annualFreeMonths: z.number().int().min(0).max(6).nullish(),
  salesContactUrl: z.string().nullish(), packs: z.array(z.unknown()).nullish(),
});

/** Valida `GET /api/public/plans`; los planes defectuosos se descartan en lugar de romper la portada. Nunca lanza. */
export function parsePublicPlans(raw: unknown): PublicPlans | null {
  const top = responseSchema.safeParse(raw);
  if (!top.success) return null;
  const plans: PriceView[] = [];
  for (const candidate of top.data.plans) {
    const p = planSchema.safeParse(candidate);
    if (p.success) {
      plans.push({
        ...p.data, description: p.data.description ?? null, aiCallsMonth: p.data.aiCallsMonth ?? null, meetingMinutesMonth: p.data.meetingMinutesMonth ?? null,
        recordingMinutesMonth: p.data.recordingMinutesMonth ?? null, transcriptionMinutesMonth: p.data.transcriptionMinutesMonth ?? null, videoGb: p.data.videoGb ?? null,
        commissionPct: p.data.commissionPct ?? 10, customDomain: p.data.customDomain ?? false,
      });
    }
  }
  const packs: PackView[] = [];
  for (const candidate of top.data.packs ?? []) {
    const k = packSchema.safeParse(candidate);
    if (k.success) packs.push({ ...k.data, bonusKind: k.data.bonusKind ?? null, bonusUnits: k.data.bonusUnits ?? null, active: k.data.active ?? true, sortOrder: k.data.sortOrder ?? 100 });
  }
  const url = top.data.salesContactUrl ?? null;
  return {
    plans, annualDiscountPct: top.data.annualDiscountPct, annualFreeMonths: top.data.annualFreeMonths ?? 0, packs,
    salesContactUrl: url && /^(https:\/\/|mailto:)/.test(url) ? url : null,
  };
}

/** Datos de muestra para ver el diseño en `next dev` sin backend. */
const sample = (over: Partial<PriceView> & Pick<PriceView, 'code' | 'name' | 'kind' | 'maxUsers' | 'monthlyPriceCents' | 'annualPriceCents'>): PriceView => ({
  annualAllowed: true, active: true, description: null, aiCallsMonth: null, meetingMinutesMonth: null, recordingMinutesMonth: null, transcriptionMinutesMonth: null,
  videoGb: null, commissionPct: 10, customDomain: false, ...over,
});
export const SAMPLE_PLANS: PublicPlans = {
  annualDiscountPct: 17,
  annualFreeMonths: 2,
  salesContactUrl: null,
  packs: [
    { code: 'AI_1000', name: 'Paquete de IA', kind: 'AI', units: 1000, bonusKind: null, bonusUnits: null, priceCents: 700, active: true, sortOrder: 10 },
    { code: 'MEET_1000', name: 'Paquete de reuniones', kind: 'MEETING', units: 1000, bonusKind: 'RECORDING', bonusUnits: 100, priceCents: 600, active: true, sortOrder: 20 },
  ],
  plans: [
    sample({ code: 'FREE', name: 'Gratis', kind: 'FREE', maxUsers: 30, monthlyPriceCents: 0, annualPriceCents: 0, aiCallsMonth: 100, meetingMinutesMonth: 300, recordingMinutesMonth: 0, transcriptionMinutesMonth: 0, videoGb: 2 }),
    sample({ code: 'BASIC', name: 'Básico', kind: 'TIERED', maxUsers: 100, monthlyPriceCents: 2500, annualPriceCents: 25000, aiCallsMonth: 1000, meetingMinutesMonth: 2000, recordingMinutesMonth: 200, transcriptionMinutesMonth: 180, videoGb: 25, commissionPct: 8 }),
    sample({ code: 'PRO', name: 'Pro', kind: 'TIERED', maxUsers: 300, monthlyPriceCents: 5900, annualPriceCents: 59000, aiCallsMonth: 2500, meetingMinutesMonth: 5000, recordingMinutesMonth: 600, transcriptionMinutesMonth: 600, videoGb: 100, commissionPct: 5, customDomain: true }),
    sample({ code: 'CAMPUS', name: 'Campus', kind: 'TIERED', maxUsers: 1000, monthlyPriceCents: 16900, annualPriceCents: 169000, aiCallsMonth: 8000, meetingMinutesMonth: 12000, recordingMinutesMonth: 1500, transcriptionMinutesMonth: 1800, videoGb: 300, commissionPct: 3, customDomain: true }),
  ],
};
