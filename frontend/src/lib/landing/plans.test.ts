import { describe, expect, it } from 'vitest';
import { parsePublicPlans, SAMPLE_PLANS } from './plans';

const free = { code: 'FREE', name: 'Gratis', kind: 'FREE', maxUsers: 5, monthlyPriceCents: 0, annualPriceCents: 0, annualAllowed: true, active: true, description: null };

describe('parsePublicPlans', () => {
  it('keeps valid plans, drops broken ones and reads the discount', () => {
    const r = parsePublicPlans({ annualDiscountPct: 15, salesContactUrl: 'mailto:v@x.test', plans: [
      free,
      { code: 'BAD', name: '', kind: 'TIERED', maxUsers: -1, monthlyPriceCents: 'x' },
      null,
    ] });
    expect(r?.plans.map((p) => p.code)).toEqual(['FREE']);
    expect(r?.annualDiscountPct).toBe(15);
    expect(r?.salesContactUrl).toBe('mailto:v@x.test');
  });

  it('keeps the backend values untouched, including the annual price and unlimited users', () => {
    const r = parsePublicPlans({ annualDiscountPct: 15, salesContactUrl: null, plans: [
      { code: 'COMMUNITY', name: 'Comunidad', kind: 'COMMUNITY', maxUsers: null, monthlyPriceCents: 2000, annualPriceCents: 0, annualAllowed: false, active: true, description: 'Abierta' },
      { code: 'BASIC', name: 'Básico', kind: 'TIERED', maxUsers: 20, monthlyPriceCents: 2000, annualPriceCents: 20400, annualAllowed: true, active: true },
    ] });
    expect(r?.plans[0]).toMatchObject({ code: 'COMMUNITY', maxUsers: null, annualAllowed: false, description: 'Abierta' });
    expect(r?.plans[1]).toMatchObject({ code: 'BASIC', annualPriceCents: 20400, description: null });
  });

  it('only accepts https and mailto contact links', () => {
    const base = { annualDiscountPct: 0, plans: [free] };
    expect(parsePublicPlans({ ...base, salesContactUrl: 'https://x.test/ventas' })?.salesContactUrl).toBe('https://x.test/ventas');
    expect(parsePublicPlans({ ...base, salesContactUrl: 'javascript:alert(1)' })?.salesContactUrl).toBeNull();
    expect(parsePublicPlans({ ...base, salesContactUrl: 'http://x.test' })?.salesContactUrl).toBeNull();
    expect(parsePublicPlans({ ...base, salesContactUrl: '' })?.salesContactUrl).toBeNull();
    expect(parsePublicPlans({ ...base })?.salesContactUrl).toBeNull();
  });

  it('returns null for a malformed payload', () => {
    expect(parsePublicPlans({ nope: true })).toBeNull();
    expect(parsePublicPlans(null)).toBeNull();
    expect(parsePublicPlans({ annualDiscountPct: 15, plans: 'x' })).toBeNull();
  });

  it('the sample plans are themselves valid', () => {
    expect(parsePublicPlans(SAMPLE_PLANS)?.plans).toHaveLength(SAMPLE_PLANS.plans.length);
  });
});
