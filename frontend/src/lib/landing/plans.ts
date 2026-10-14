import { z } from 'zod';
import type { PriceView, PublicPlans } from '@/lib/billing/types';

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
});
const responseSchema = z.object({ plans: z.array(z.unknown()), annualDiscountPct: z.number().int().min(0).max(90), salesContactUrl: z.string().nullish() });

/** Valida `GET /api/public/plans`; los planes defectuosos se descartan en lugar de romper la portada. Nunca lanza. */
export function parsePublicPlans(raw: unknown): PublicPlans | null {
  const top = responseSchema.safeParse(raw);
  if (!top.success) return null;
  const plans: PriceView[] = [];
  for (const candidate of top.data.plans) {
    const p = planSchema.safeParse(candidate);
    if (p.success) plans.push({ ...p.data, description: p.data.description ?? null });
  }
  const url = top.data.salesContactUrl ?? null;
  return { plans, annualDiscountPct: top.data.annualDiscountPct, salesContactUrl: url && /^(https:\/\/|mailto:)/.test(url) ? url : null };
}

/** Datos de muestra para ver el diseño en `next dev` sin backend. */
export const SAMPLE_PLANS: PublicPlans = {
  annualDiscountPct: 15,
  salesContactUrl: null,
  plans: [
    { code: 'FREE', name: 'Gratis', kind: 'FREE', maxUsers: 5, monthlyPriceCents: 0, annualPriceCents: 0, annualAllowed: true, active: true, description: 'Hasta 5 usuarios. Sin IA.' },
    { code: 'BASIC', name: 'Básico', kind: 'TIERED', maxUsers: 20, monthlyPriceCents: 2000, annualPriceCents: 20400, annualAllowed: true, active: true, description: 'De 6 a 20 usuarios. Incluye IA.' },
    { code: 'STANDARD', name: 'Estándar', kind: 'TIERED', maxUsers: 50, monthlyPriceCents: 5000, annualPriceCents: 51000, annualAllowed: true, active: true, description: 'De 21 a 50 usuarios.' },
    { code: 'PRO', name: 'Pro', kind: 'TIERED', maxUsers: 100, monthlyPriceCents: 10000, annualPriceCents: 102000, annualAllowed: true, active: true, description: 'De 51 a 100 usuarios.' },
  ],
};
