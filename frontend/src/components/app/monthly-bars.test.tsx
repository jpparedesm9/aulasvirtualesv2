import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen } from '@/test/render';
import { MonthlyBars } from './monthly-bars';

const data = [{ key: '2026-09', label: 'sept', value: 1000 }, { key: '2026-10', label: 'oct', value: 2500 }, { key: '2026-11', label: 'nov', value: -300 }];

describe('MonthlyBars', () => {
  it('draws one bar per month and an equivalent table for screen readers', async () => {
    const { container } = render(<MonthlyBars label="Ingresos" data={data} format={(v) => `$${v / 100}`} columns={{ month: 'Mes', value: 'Neto' }} caption="Neto por mes de la venta" />);
    expect(screen.getByRole('img', { name: 'Ingresos' })).toBeInTheDocument();
    expect(container.querySelectorAll('rect[data-bar]')).toHaveLength(3);
    expect(screen.getByRole('table', { name: 'Ingresos' })).toBeInTheDocument();
    expect(screen.getByRole('cell', { name: '$25' })).toBeInTheDocument();
    expect(screen.getByRole('cell', { name: '$-3' })).toBeInTheDocument();
    expect(screen.getByText('Neto por mes de la venta')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });
});
