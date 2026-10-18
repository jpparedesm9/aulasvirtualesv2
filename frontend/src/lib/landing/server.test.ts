import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

vi.mock('server-only', () => ({}));
// La caché de datos de Next no existe en las pruebas: el envoltorio devuelve la función tal cual.
vi.mock('next/cache', () => ({ unstable_cache: (fn: unknown) => fn }));
const fetchBackend = vi.fn();
vi.mock('@/lib/tenant/server', () => ({ fetchBackend: (...a: unknown[]) => fetchBackend(...a) }));

import { SAMPLE_PLANS } from './plans';
import { getPublicPlans } from './server';

const payload = { annualDiscountPct: 15, salesContactUrl: null, plans: [
  { code: 'FREE', name: 'Gratis', kind: 'FREE', maxUsers: 5, monthlyPriceCents: 0, annualPriceCents: 0, annualAllowed: true, active: true, description: null },
] };

describe('getPublicPlans', () => {
  beforeEach(() => { fetchBackend.mockReset(); });
  afterEach(() => vi.unstubAllEnvs());

  it('fetches with a 5 minute cache tagged "plans" and parses the response', async () => {
    vi.stubEnv('NODE_ENV', 'production');
    fetchBackend.mockImplementation(async () => Response.json(payload));
    const r = await getPublicPlans('aulasvirtuales.cloud');
    expect(r?.plans.map((p) => p.code)).toEqual(['FREE']);
    expect(fetchBackend).toHaveBeenCalledWith('/api/public/plans', { host: 'aulasvirtuales.cloud', next: { revalidate: 300, tags: ['plans'] } });
  });

  it('returns null on 404, on a failure and never throws', async () => {
    vi.stubEnv('NODE_ENV', 'production');
    fetchBackend.mockImplementation(async () => new Response('', { status: 404 }));
    expect(await getPublicPlans('h')).toBeNull();
    fetchBackend.mockImplementation(async () => { throw new Error('down'); });
    expect(await getPublicPlans('h')).toBeNull();
    fetchBackend.mockImplementation(async () => new Response('not json', { status: 200 }));
    expect(await getPublicPlans('h')).toBeNull();
  });

  it('falls back to sample plans only in development', async () => {
    vi.stubEnv('NODE_ENV', 'development');
    fetchBackend.mockImplementation(async () => { throw new Error('down'); });
    expect(await getPublicPlans('h')).toEqual(SAMPLE_PLANS);
  });
});
