import { createTranslator } from 'next-intl';
import { describe, expect, it, vi } from 'vitest';
import es from '../../../messages/es.json';
import { renderWithProviders as render, screen, within } from '@/test/render';
import type { PublicPlans } from '@/lib/billing/types';
import { PRICE_V2 } from '@/test/billing-fixtures';

vi.mock('next-intl/server', () => ({
  getTranslations: async (ns: string) => createTranslator({ locale: 'es', messages: es, namespace: ns as 'landing' }),
}));
vi.mock('next/navigation', () => ({ useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn() }), usePathname: () => '/', useSearchParams: () => new URLSearchParams() }));

vi.mock('@/lib/landing/media', async (orig) => ({ ...(await orig<typeof import('@/lib/landing/media')>()), CONTACT_EMAIL: null }));

import { LandingPage } from './landing-page';

const directory = { enabled: false, error: false, items: [] };
const plans: PublicPlans = {
  annualDiscountPct: 15,
  annualFreeMonths: 2,
  salesContactUrl: null,
  packs: [],
  plans: [
    { code: 'FREE', name: 'Gratis', kind: 'FREE', maxUsers: 5, monthlyPriceCents: 0, annualPriceCents: 0, annualAllowed: true, active: true, description: null, ...PRICE_V2 },
    { code: 'BASIC', name: 'Básico', kind: 'TIERED', maxUsers: 20, monthlyPriceCents: 2000, annualPriceCents: 20400, annualAllowed: true, active: true, description: null, ...PRICE_V2 },
  ],
};

async function show(p: PublicPlans | null) {
  return render(await LandingPage({ baseDomain: 'aulasvirtuales.cloud', directory, plans: p, locale: 'en', accessHref: null }));
}

describe('LandingPage pricing', () => {
  it('shows the nav link, the pricing section and a truthful FAQ answer when there are plans', async () => {
    await show(plans);
    expect(screen.getAllByRole('link', { name: 'Precios' }).length).toBeGreaterThan(0);
    const section = document.getElementById('precios')!;
    expect(within(section).getByRole('heading', { name: /Elige el plan por el tamaño de tu institución/ })).toBeInTheDocument();
    expect(within(section).getByText('$20.00')).toBeInTheDocument();
    expect(screen.getByText('Gratis hasta 5 usuarios; después, planes por número de usuarios desde $20.00 al mes. Consulta la sección Precios.')).toBeInTheDocument();
    expect(screen.queryByText(/Estamos cerrando los planes/)).toBeNull();
  });

  it('without plans (and without contact email) hides the section and the nav link, keeping a general answer', async () => {
    await show(null);
    expect(document.getElementById('precios')).toBeNull();
    expect(screen.queryByRole('link', { name: 'Precios' })).toBeNull();
    expect(screen.getByText('Puedes empezar gratis; después hay planes de pago según el número de usuarios.')).toBeInTheDocument();
  });

  it('el pie enlaza a privacidad y términos del dominio principal', async () => {
    await show(null);
    const footer = screen.getByRole('contentinfo');
    expect(within(footer).getByRole('link', { name: 'Privacidad' })).toHaveAttribute('href', '/privacidad');
    expect(within(footer).getByRole('link', { name: 'Términos' })).toHaveAttribute('href', '/terminos');
  });
});
