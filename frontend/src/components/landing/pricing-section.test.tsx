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
    { code: 'FREE', name: 'Gratis', kind: 'FREE', maxUsers: 5, monthlyPriceCents: 0, annualPriceCents: 0, annualAllowed: true, active: true, description: null, ...PRICE_V2, aiCallsMonth: 100, meetingMinutesMonth: 300, recordingMinutesMonth: 0, transcriptionMinutesMonth: 0, videoGb: 2 },
    { code: 'BASIC', name: 'Básico', kind: 'TIERED', maxUsers: 20, monthlyPriceCents: 2000, annualPriceCents: 20400, annualAllowed: true, active: true, description: 'De 6 a 20 usuarios.', ...PRICE_V2, aiCallsMonth: 1000, meetingMinutesMonth: 2000, recordingMinutesMonth: 200, transcriptionMinutesMonth: 180, videoGb: 25, commissionPct: 8 },
    { code: 'COMMUNITY', name: 'Comunidad', kind: 'COMMUNITY', maxUsers: null, monthlyPriceCents: 2000, annualPriceCents: 0, annualAllowed: false, active: true, description: null, ...PRICE_V2 },
  ],
};

const card = (code: string) => document.querySelector(`[data-plan="${code}"]`) as HTMLElement;
/** Valor de una fila de cupos de la tarjeta (el `dd` que sigue a su etiqueta). */
const rowValue = (code: string, label: string) => within(card(code)).getByText(label).nextElementSibling as HTMLElement;

describe('PricingSection', () => {
  it('renders nothing without plans', () => {
    expect(render(<PricingSection plans={null} locale="en" />).container.firstChild).toBeNull();
    expect(render(<PricingSection plans={{ ...plans, plans: [] }} locale="en" />).container.firstChild).toBeNull();
  });

  it('shows the price, the size and the main quotas of each plan in aligned rows', () => {
    render(<PricingSection plans={plans} locale="en" />);
    expect(within(card('BASIC')).getByText('$20.00')).toBeInTheDocument();
    expect(within(card('BASIC')).getByText('/mes')).toBeInTheDocument();
    expect(within(card('BASIC')).getByText('Hasta 20 usuarios activos')).toBeInTheDocument();
    expect(within(card('BASIC')).getByText('Se factura cada mes')).toBeInTheDocument();
    expect(rowValue('BASIC', 'Consultas de IA al mes')).toHaveTextContent('1,000');
    expect(rowValue('BASIC', 'Reuniones en vivo')).toHaveTextContent('2,000 min/mes');
    expect(rowValue('BASIC', 'Vídeo alojado')).toHaveTextContent('25 GB');
    expect(rowValue('BASIC', 'Comisión por venta')).toHaveTextContent('8 %');
    expect(rowValue('BASIC', 'Dominio propio')).toHaveTextContent('No incluido');
    expect(within(card('FREE')).getByText('Hasta 5 usuarios activos')).toBeInTheDocument();
    expect(rowValue('FREE', 'Consultas de IA al mes')).toHaveTextContent('100');
    // un cupo ilimitado se dice, uno sin cupo también
    expect(within(card('COMMUNITY')).getByText('Usuarios ilimitados')).toBeInTheDocument();
    expect(rowValue('COMMUNITY', 'Consultas de IA al mes')).toHaveTextContent('Ilimitado');
    // la descripción del backend (solo en español) ya no se pinta: la tarjeta queda en un solo idioma
    expect(screen.queryByText('De 6 a 20 usuarios.')).toBeNull();
    expect(screen.getByRole('heading', { name: /Planes según el tamaño de tu institución/ })).toBeInTheDocument();
    expect(screen.getByText(/1000 consultas de IA$/)).toBeInTheDocument();   // paquete
  });

  it('the details button reveals the recording and subtitles rows for every plan', async () => {
    render(<PricingSection plans={plans} locale="en" />);
    expect(within(card('BASIC')).queryByText('Grabación de reuniones')).toBeNull();
    const toggle = screen.getByRole('button', { name: 'Ver todos los detalles de los planes' });
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    await userEvent.click(toggle);
    expect(screen.getByRole('button', { name: 'Ocultar detalles' })).toHaveAttribute('aria-expanded', 'true');
    expect(rowValue('BASIC', 'Grabación de reuniones')).toHaveTextContent('200 min/mes');
    expect(rowValue('BASIC', 'Subtítulos y búsqueda en vídeo')).toHaveTextContent('180 min/mes');
    expect(rowValue('FREE', 'Grabación de reuniones')).toHaveTextContent('No incluido');
  });

  it('the annual toggle shows the billed amount, the saving and the display-only monthly equivalent', async () => {
    render(<PricingSection plans={plans} locale="en" />);
    await userEvent.click(screen.getByRole('radio', { name: /Anual/ }));
    const basic = card('BASIC');
    expect(within(basic).getByText('$204.00', { selector: 'span' })).toBeInTheDocument();
    expect(within(basic).getByText('/año')).toBeInTheDocument();
    expect(within(basic).getByText(/Se factura \$204\.00 al año/)).toBeInTheDocument();
    expect(within(basic).getByText(/equivale a \$17\.00\/mes/)).toBeInTheDocument();
    // el ahorro sale de los datos: 12 meses × 20 − 204 = 36
    expect(within(basic).getByText('Ahorras $36.00 al año')).toBeInTheDocument();
    // un plan solo mensual conserva su precio mensual y lo dice
    expect(within(card('COMMUNITY')).getByText('$20.00')).toBeInTheDocument();
    expect(within(card('COMMUNITY')).getByText('Este plan solo se factura cada mes.')).toBeInTheDocument();
    // el plan gratuito no cambia de precio
    expect(within(card('FREE')).getByText('/mes')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('radio', { name: /Mensual/ }));
    expect(within(basic).getByText('$20.00')).toBeInTheDocument();
  });

  it('explains how each term is counted, including the annual months free from the data', () => {
    render(<PricingSection plans={plans} locale="en" />);
    expect(screen.getByRole('heading', { name: 'Cómo se cuenta cada cosa' })).toBeInTheDocument();
    for (const term of ['Usuario activo', 'Consulta de IA', 'Minuto de reunión', 'Si se agota un cupo', 'Facturación anual', 'Comisiones y procesador de pagos']) {
      expect(screen.getByText(term, { selector: 'dt' })).toBeInTheDocument();
    }
    expect(screen.getByText(/Pagas 2 meses menos al año/)).toBeInTheDocument();
  });

  it('every plan points to the hero launcher and the sales card uses the contact link', () => {
    render(<PricingSection plans={plans} locale="en" />);
    // el gratuito es la entrada (primario); los de pago nombran el plan
    const ctas = [
      screen.getByRole('link', { name: 'Crear mi campus gratis' }),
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
