import { renderWithProviders as render, screen } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import { MaintenanceBanner } from './maintenance-banner';

describe('MaintenanceBanner', () => {
  it('announces maintenance mode and links to the admin screen', async () => {
    const { container } = render(<MaintenanceBanner href="/admin/maintenance" />);
    expect(screen.getByText('Modo mantenimiento activo — los usuarios no pueden entrar')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: /Gestionar mantenimiento/ })).toHaveAttribute('href', '/admin/maintenance');
    await expectNoA11yViolations(container);
  });
});
