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
    { code: 'FREE', name: 'Gratis', kind: 'FREE', maxUsers: 5, monthlyPriceCents: 0, annualPriceCents: 0, annualAllowed: true, active: true, description: null, ...PRICE_V2, aiCallsMonth: 100, meetingMinutesMonth: 300, videoGb: 2 },
    { code: 'BASIC', name: 'Básico', kind: 'TIERED', maxUsers: 20, monthlyPriceCents: 2000, annualPriceCents: 20400, annualAllowed: true, active: true, description: null, ...PRICE_V2 },
    { code: 'PRO', name: 'Pro', kind: 'TIERED', maxUsers: 60, monthlyPriceCents: 5000, annualPriceCents: 50000, annualAllowed: true, active: true, description: null, ...PRICE_V2, customDomain: true },
  ],
};

async function show(p: PublicPlans | null) {
  return render(await LandingPage({ baseDomain: 'aulasvirtuales.cloud', directory, plans: p, locale: 'en', accessHref: null }));
}

describe('LandingPage structure', () => {
  it('tells the story in order with a single H1 and a single FAQ section', async () => {
    await show(plans);
    expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1);
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Tu institución. Tu campus virtual. Sin complicaciones.');
    // hero → diferenciadores → cómo funciona → IA → funciones → tipos → seguridad → precios → preguntas → cierre
    const order = ['crear', 'como-funciona', 'ia', 'funciones', 'seguridad', 'precios', 'preguntas', 'entrar'].map((id) => document.getElementById(id));
    for (const el of order) expect(el).not.toBeNull();
    for (let i = 1; i < order.length; i++) {
      expect(order[i - 1]!.compareDocumentPosition(order[i]!) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    }
    expect(screen.getAllByRole('heading', { name: 'Preguntas frecuentes' })).toHaveLength(1);
    expect(screen.getByRole('heading', { level: 2, name: 'Inteligencia artificial que trabaja con tu contenido' })).toBeInTheDocument();
    // cada sección con título tiene nombre accesible
    for (const region of screen.getAllByRole('region')) expect(region).toHaveAccessibleName();
  });

  it('has no decorative cloud shapes (the cloud is only the logo)', async () => {
    await show(plans);
    expect(document.querySelector('[class*="av-cloud"]')).toBeNull();
    // las únicas nubes son los logotipos de la cabecera y del pie
    expect(document.querySelectorAll('svg[viewBox="0 0 64 42"]').length).toBeLessThanOrEqual(2);
  });

  it('the closing call to action points to the hero form instead of repeating it', async () => {
    await show(plans);
    const closing = document.getElementById('final-title')!.closest('section')!;
    expect(within(closing).getByRole('link', { name: 'Crear mi campus gratis' })).toHaveAttribute('href', '#crear');
    expect(within(closing).queryByRole('textbox')).toBeNull();
    // el único campo de nombre de institución está en el hero
    expect(screen.getAllByLabelText('Nombre de tu institución')).toHaveLength(1);
  });

  it('composes the FAQ with the real plans: free quotas and the plans that include a custom domain', async () => {
    await show(plans);
    expect(screen.getByText('¿Qué incluye el plan gratuito?')).toBeInTheDocument();
    expect(screen.getByText('Hasta 5 usuarios activos, 100 consultas de IA, 300 minutos de reunión y 2 GB de vídeo al mes, sin tarjeta.')).toBeInTheDocument();
    expect(screen.getByText(/En los planes Pro puedes conectar un dominio propio/)).toBeInTheDocument();
  });

  it('does not promise what the product does not have', async () => {
    await show(plans);
    const text = document.body.textContent ?? '';
    expect(text).not.toMatch(/ISO\s?27001|SOC\s?2|GDPR|garantizad[oa]/i);
    // lo que falta se dice sin rodeos
    expect(screen.getByText(/Todavía no hay un tutor de IA conversacional ni certificados/)).toBeInTheDocument();
  });
});

describe('LandingPage pricing', () => {
  it('shows the nav link, the pricing section and a truthful FAQ answer when there are plans', async () => {
    await show(plans);
    expect(screen.getAllByRole('link', { name: 'Precios' }).length).toBeGreaterThan(0);
    const section = document.getElementById('precios')!;
    expect(within(section).getByRole('heading', { name: /Planes según el tamaño de tu institución/ })).toBeInTheDocument();
    expect(within(section).getByText('$20.00')).toBeInTheDocument();
    expect(screen.queryByText(/Estamos cerrando los planes/)).toBeNull();
  });

  it('without plans (and without contact email) hides the section and the nav link, keeping a general answer', async () => {
    await show(null);
    expect(document.getElementById('precios')).toBeNull();
    expect(screen.queryByRole('link', { name: 'Precios' })).toBeNull();
    expect(screen.getByText('Puedes empezar sin tarjeta. Los límites de cada plan están en la sección de precios.')).toBeInTheDocument();
    expect(screen.getByText('Empiezas siempre con tu subdominio, por ejemplo tu-institucion.aulasvirtuales.cloud.')).toBeInTheDocument();
  });

  it('el pie enlaza a privacidad y términos del dominio principal', async () => {
    await show(null);
    const footer = screen.getByRole('contentinfo');
    expect(within(footer).getByRole('link', { name: 'Privacidad' })).toHaveAttribute('href', '/privacidad');
    expect(within(footer).getByRole('link', { name: 'Términos' })).toHaveAttribute('href', '/terminos');
  });
});
