import { NextIntlClientProvider } from 'next-intl';
import { renderWithProviders as render, screen } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import en from '../../../messages/en.json';
import es from '../../../messages/es.json';
import { MaintenanceScreen } from './maintenance-screen';

describe('MaintenanceScreen', () => {
  it('shows the title as h1 and the message inside a status region', () => {
    render(<MaintenanceScreen title="Estamos actualizando" message="Volvemos **pronto**." endsAt={null} />);
    expect(screen.getByRole('heading', { level: 1, name: 'Estamos actualizando' })).toBeInTheDocument();
    const status = screen.getByRole('status');
    expect(status).toHaveTextContent('Volvemos pronto.');
    expect(status.querySelector('strong')).toHaveTextContent('pronto');
  });

  it('shows the estimated return in the viewer locale with an explicit time zone label (the app clock is UTC)', () => {
    render(<MaintenanceScreen title="T" message="M" endsAt="2026-10-10T15:30:00Z" />);
    expect(screen.getByText(/Volvemos aproximadamente el/)).toHaveTextContent(/10 de octubre de 2026/);
    expect(screen.getByText(/Volvemos aproximadamente el/)).toHaveTextContent(/15:30/);
    expect(screen.getByText(/Volvemos aproximadamente el/)).toHaveTextContent(/UTC/);
  });

  it('hides the estimate when endsAt is null', () => {
    render(<MaintenanceScreen title="T" message="M" endsAt={null} />);
    expect(screen.queryByText(/aproximadamente/)).toBeNull();
  });

  it('falls back to a default title and message when the institution set none', () => {
    render(<MaintenanceScreen title="" message="" endsAt={null} />);
    expect(screen.getByRole('heading', { level: 1, name: es.site.maintenance.defaultTitle })).toBeInTheDocument();
    expect(screen.getByRole('status')).toHaveTextContent(es.site.maintenance.defaultMessage);
  });

  it('offers a link back to /, outside the status region', () => {
    render(<MaintenanceScreen title="T" message="M" endsAt={null} />);
    const retry = screen.getByRole('link', { name: es.site.maintenance.retry });
    expect(retry).toHaveAttribute('href', '/');
    expect(screen.getByRole('status')).not.toContainElement(retry);
    expect(screen.getByRole('status')).not.toContainElement(screen.getByRole('heading', { level: 1 }));
  });

  it('has no axe violations in Spanish', async () => {
    const { container } = render(<MaintenanceScreen title="Mantenimiento" message="Volvemos pronto." endsAt="2026-10-10T15:30:00Z" />);
    await expectNoA11yViolations(container);
  });

  it('has no axe violations and English strings in English', async () => {
    const { container } = render(
      <NextIntlClientProvider locale="en" messages={en} timeZone="UTC"><MaintenanceScreen title="Maintenance" message="Back soon." endsAt="2026-10-10T15:30:00Z" /></NextIntlClientProvider>,
    );
    expect(screen.getByText(/We expect to be back around/)).toBeInTheDocument();
    expect(screen.getByRole('link', { name: en.site.maintenance.retry })).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });
});
