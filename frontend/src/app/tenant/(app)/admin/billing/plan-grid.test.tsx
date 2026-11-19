import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import type { PriceView } from '@/lib/billing/types';
import { PRICE_V2 } from '@/test/billing-fixtures';
import { PlanGrid, type PlanGridProps } from './plan-grid';

const plans: PriceView[] = [
  { code: 'FREE', name: 'Gratis', kind: 'FREE', maxUsers: 5, monthlyPriceCents: 0, annualPriceCents: 0, annualAllowed: true, active: true, description: null, ...PRICE_V2 },
  { code: 'BASIC', name: 'Básico', kind: 'TIERED', maxUsers: 20, monthlyPriceCents: 2000, annualPriceCents: 20400, annualAllowed: true, active: true, description: null, ...PRICE_V2 },
  { code: 'COMMUNITY', name: 'Comunidad', kind: 'COMMUNITY', maxUsers: null, monthlyPriceCents: 3000, annualPriceCents: 30600, annualAllowed: false, active: true, description: null, ...PRICE_V2 },
];

const base: PlanGridProps = { plans, annualDiscountPct: 15, currentCode: 'FREE', currentPeriod: null, period: 'MONTHLY', onPeriod: vi.fn(), onChoose: vi.fn(), busyCode: null, paypalConfigured: true, salesContactUrl: null, blockedReason: null };
const card = (name: string) => screen.getByRole('heading', { name }).closest('[data-plan]') as HTMLElement;

describe('PlanGrid', () => {
  it('shows monthly prices, marks the current plan, switches to annual and picks a plan', async () => {
    const onChoose = vi.fn();
    const onPeriod = vi.fn();
    const { container } = render(<PlanGrid {...base} onChoose={onChoose} onPeriod={onPeriod} salesContactUrl="mailto:ventas@x.test" />);
    expect(within(card('Básico')).getByText(/20,00/)).toBeInTheDocument();
    expect(within(card('Gratis')).getByText('Tu plan')).toBeInTheDocument();
    expect(within(card('Gratis')).queryByRole('button')).toBeNull();
    expect(screen.getByRole('radiogroup', { name: 'Periodo de cobro' })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('radio', { name: /Anual/ }));
    expect(onPeriod).toHaveBeenCalledWith('ANNUAL');
    await userEvent.click(within(card('Básico')).getByRole('button', { name: 'Elegir' }));
    expect(onChoose).toHaveBeenCalledWith('BASIC');
    expect(screen.getByRole('link', { name: 'Contactar ventas' })).toHaveAttribute('href', 'mailto:ventas@x.test');
    await expectNoA11yViolations(container);
  });

  it('annual: uses the backend annual price, the monthly equivalent and marks monthly-only plans', () => {
    render(<PlanGrid {...base} period="ANNUAL" />);
    expect(within(card('Básico')).getByText(/204,00/)).toBeInTheDocument();
    expect(within(card('Básico')).getByText(/equivale a .*17,00/)).toBeInTheDocument();
    expect(within(card('Comunidad')).getByText('Solo mensual')).toBeInTheDocument();
    expect(within(card('Comunidad')).getByRole('button', { name: 'Elegir' })).toBeDisabled();
    expect(within(card('Básico')).getByRole('button', { name: 'Elegir' })).toBeEnabled();
  });

  it('disables every choose button without PayPal and explains it', () => {
    render(<PlanGrid {...base} paypalConfigured={false} />);
    expect(screen.getByText('Los cobros aún no están configurados en la plataforma.')).toBeInTheDocument();
    for (const b of screen.getAllByRole('button', { name: 'Elegir' })) expect(b).toBeDisabled();
  });

  it('enabledWithOnlyPagoPlux: PagoPlux alone enables the choose buttons and hides the platform message', async () => {
    const onChoose = vi.fn();
    render(<PlanGrid {...base} paypalConfigured={false} pagoPluxEnabled onChoose={onChoose} />);
    expect(screen.queryByText('Los cobros aún no están configurados en la plataforma.')).toBeNull();
    for (const b of screen.getAllByRole('button', { name: 'Elegir' })) expect(b).toBeEnabled();
    await userEvent.click(within(card('Básico')).getByRole('button', { name: 'Elegir' }));
    expect(onChoose).toHaveBeenCalledWith('BASIC');
  });

  it('with PagoPlux and PayPal both off every choose button is disabled', () => {
    render(<PlanGrid {...base} paypalConfigured={false} pagoPluxEnabled={false} />);
    expect(screen.getByText('Los cobros aún no están configurados en la plataforma.')).toBeInTheDocument();
    for (const b of screen.getAllByRole('button', { name: 'Elegir' })) expect(b).toBeDisabled();
  });

  it('a PAGOPLUX current plan is badged with its source and «Elegir» stays enabled to pay again', async () => {
    const onChoose = vi.fn();
    render(<PlanGrid {...base} paypalConfigured={false} pagoPluxEnabled currentCode="BASIC" currentPeriod="MONTHLY" currentSource="PAGOPLUX" onChoose={onChoose} />);
    expect(within(card('Básico')).getByText('Tu plan (PagoPlux)')).toBeInTheDocument();
    expect(within(card('Básico')).queryByText('Tu plan')).toBeNull();
    await userEvent.click(within(card('Básico')).getByRole('button', { name: 'Elegir' }));
    expect(onChoose).toHaveBeenCalledWith('BASIC');
  });

  it('disables choose buttons with the given blocked reason', () => {
    render(<PlanGrid {...base} blockedReason="Ya tienes un cambio programado. Cancélalo para elegir otro plan." />);
    expect(screen.getByText('Ya tienes un cambio programado. Cancélalo para elegir otro plan.')).toBeInTheDocument();
    for (const b of screen.getAllByRole('button', { name: 'Elegir' })) expect(b).toBeDisabled();
  });

  it('marks the current paid plan only for its own period', () => {
    render(<PlanGrid {...base} currentCode="BASIC" currentPeriod="MONTHLY" period="ANNUAL" />);
    expect(within(card('Básico')).queryByText('Tu plan')).toBeNull();
    expect(within(card('Básico')).getByRole('button', { name: 'Elegir' })).toBeEnabled();
  });
  it.each([['COUPON', 'Tu plan (cupón)'], ['MANUAL', 'Tu plan (asignado)']] as const)('a %s current plan is badged with its source but «Elegir» stays enabled', async (source, badge) => {
    const onChoose = vi.fn();
    render(<PlanGrid {...base} currentCode="BASIC" currentPeriod="MONTHLY" currentSource={source} onChoose={onChoose} />);
    expect(within(card('Básico')).getByText(badge)).toBeInTheDocument();
    expect(within(card('Básico')).queryByText('Tu plan')).toBeNull();
    await userEvent.click(within(card('Básico')).getByRole('button', { name: 'Elegir' }));
    expect(onChoose).toHaveBeenCalledWith('BASIC');
  });

  it('a PAYPAL current plan keeps «Tu plan» and has no choose button', () => {
    render(<PlanGrid {...base} currentCode="BASIC" currentPeriod="MONTHLY" currentSource="PAYPAL" />);
    expect(within(card('Básico')).getByText('Tu plan')).toBeInTheDocument();
    expect(within(card('Básico')).queryByRole('button', { name: 'Elegir' })).toBeNull();
  });
});
