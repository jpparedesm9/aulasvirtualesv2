import { describe, expect, it } from 'vitest';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import type { PublicPlans } from '@/lib/billing/types';
import { PRICE_V2 } from '@/test/billing-fixtures';
import { PricingSection } from './pricing-section';

const plans: PublicPlans = {
  annualDiscountPct: 15,
  annualFreeMonths: 2,
  salesContactUrl: 'mailto:ventas@x.test',
  packs: [{ code: 'AI_1000', name: 'Paquete de IA', kind: 'AI', units: 1000, bonusKind: null, bonusUnits: null, priceCents: 700, active: true, sortOrder: 10 }],
  plans: [
    { code: 'FREE', name: 'Gratis', kind: 'FREE', maxUsers: 5, monthlyPriceCents: 0, annualPriceCents: 0, annualAllowed: true, active: true, description: null, ...PRICE_V2, aiCallsMonth: 100, meetingMinutesMonth: 300, videoGb: 2 },
    { code: 'BASIC', name: 'Básico', kind: 'TIERED', maxUsers: 20, monthlyPriceCents: 2000, annualPriceCents: 20400, annualAllowed: true, active: true, description: 'De 6 a 20 usuarios.', ...PRICE_V2, aiCallsMonth: 1000, meetingMinutesMonth: 2000, recordingMinutesMonth: 200, transcriptionMinutesMonth: 180, videoGb: 25, commissionPct: 8 },
    { code: 'COMMUNITY', name: 'Comunidad', kind: 'COMMUNITY', maxUsers: null, monthlyPriceCents: 2000, annualPriceCents: 0, annualAllowed: false, active: true, description: null, ...PRICE_V2 },
  ],
};

const card = (code: string) => document.querySelector(`[data-plan="${code}"]`) as HTMLElement;

describe('PricingSection', () => {
  it('renders nothing without plans', () => {
    expect(render(<PricingSection plans={null} locale="en" />).container.firstChild).toBeNull();
    expect(render(<PricingSection plans={{ ...plans, plans: [] }} locale="en" />).container.firstChild).toBeNull();
  });

  it('shows monthly prices from the backend, users and AI per plan', () => {
    render(<PricingSection plans={plans} locale="en" />);
    expect(within(card('BASIC')).getByText('$20.00')).toBeInTheDocument();
    expect(within(card('BASIC')).getByText('/mes')).toBeInTheDocument();
    expect(within(card('BASIC')).getByText('Hasta 20 usuarios')).toBeInTheDocument();
    expect(within(card('BASIC')).getByText('1000 consultas de IA al mes')).toBeInTheDocument();
    expect(within(card('BASIC')).getByText('2000 min de reunión al mes')).toBeInTheDocument();
    expect(within(card('BASIC')).getByText('Vende membresías: 8 % de comisión por venta, más la tarifa del procesador de pagos')).toBeInTheDocument();
    expect(within(card('BASIC')).getByText('De 6 a 20 usuarios.')).toBeInTheDocument();
    expect(within(card('FREE')).getByText('100 consultas de IA al mes')).toBeInTheDocument();
    expect(within(card('FREE')).getByText('Hasta 5 usuarios')).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: /Elige el plan por el tamaño de tu institución/ })).toBeInTheDocument();
    expect(screen.getByText('¿Qué es un usuario activo?')).toBeInTheDocument();
    expect(screen.getByText(/1000 consultas de IA$/)).toBeInTheDocument();   // paquete
    expect(within(card('COMMUNITY')).getAllByText('Usuarios ilimitados').length).toBeGreaterThan(0);
    expect(within(card('COMMUNITY')).getByText('IA sin límite')).toBeInTheDocument();
  });

  it('the annual toggle shows the backend annual price and the display-only monthly equivalent', async () => {
    render(<PricingSection plans={plans} locale="en" />);
    await userEvent.click(screen.getByRole('radio', { name: /Anual/ }));
    const basic = card('BASIC');
    expect(within(basic).getByText('$204.00')).toBeInTheDocument();
    expect(within(basic).getByText('/año')).toBeInTheDocument();
    expect(within(basic).getByText(/equivale a \$17\.00\/mes/)).toBeInTheDocument();
    // un plan solo mensual conserva su precio mensual y lo dice
    expect(within(card('COMMUNITY')).getByText('$20.00')).toBeInTheDocument();
    expect(within(card('COMMUNITY')).getByText('Solo mensual')).toBeInTheDocument();
    // el plan gratuito no cambia de precio
    expect(within(card('FREE')).getByText('/mes')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('radio', { name: /Mensual/ }));
    expect(within(basic).getByText('$20.00')).toBeInTheDocument();
  });

  it('every plan points to the hero launcher and the sales card uses the contact link', () => {
    render(<PricingSection plans={plans} locale="en" />);
    // el gratuito es la entrada (primario); los de pago nombran el plan
    const ctas = [
      screen.getByRole('link', { name: 'Crear mi aula' }),
      screen.getByRole('link', { name: 'Empezar con Básico' }),
      screen.getByRole('link', { name: 'Empezar con Comunidad' }),
    ];
    for (const a of ctas) expect(a).toHaveAttribute('href', '#crear');
    expect(screen.getByText('¿Más de 20 usuarios?')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Contactar ventas' })).toHaveAttribute('href', 'mailto:ventas@x.test');
  });

  it('hides the sales card and the toggle when there is nothing to show', () => {
    render(<PricingSection plans={{ annualDiscountPct: 0, annualFreeMonths: 0, salesContactUrl: null, packs: [], plans: [plans.plans[0]!] }} locale="en" />);
    expect(screen.queryByRole('link', { name: 'Contactar ventas' })).toBeNull();
    expect(screen.queryByRole('radiogroup')).toBeNull();
  });

  it('has no accessibility violations', async () => {
    const { container } = render(<PricingSection plans={plans} locale="es" />);
    await expectNoA11yViolations(container);
  });
});
