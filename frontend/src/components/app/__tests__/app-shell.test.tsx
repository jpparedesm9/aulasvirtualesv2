import { Home, Settings } from 'lucide-react';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import { AppShell } from '@/components/app/app-shell';

const nav = [{ label: 'Espacio', items: [{ href: '/', label: 'Inicio', icon: Home, exact: true }, { href: '/admin/settings', label: 'Ajustes', icon: Settings, pill: '2' }] }];
const user = { name: 'Sofía Martín', email: 's@x.test' };
const brand = { name: 'Aurora Academy' };

describe('AppShell', () => {
  it('renders sidebar nav with active item and skip link', async () => {
    const { container } = render(<AppShell nav={nav} user={user} brand={brand} navStyle="sidebar" currentPath="/admin/settings"><p>Contenido</p></AppShell>);
    expect(screen.getByRole('link', { name: 'Saltar al contenido' })).toHaveAttribute('href', '#main');
    expect(screen.getAllByRole('link', { name: /Ajustes/ })[0]).toHaveAttribute('aria-current', 'page');
    expect(screen.getByRole('main')).toHaveTextContent('Contenido');
    expect(screen.getAllByText('Aurora Academy')[0]).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });
  it('topbar variant renders horizontal navigation and no sidebar', () => {
    render(<AppShell nav={nav} user={user} brand={brand} navStyle="topbar" currentPath="/"><p>C</p></AppShell>);
    expect(screen.getByRole('navigation', { name: 'Espacio' })).toBeInTheDocument();
    expect(screen.queryByTestId('sidebar')).toBeNull();
  });
  it('user menu exposes profile and logout', async () => {
    const onLogout = vi.fn();
    render(<AppShell nav={nav} user={user} brand={brand} navStyle="sidebar" currentPath="/" onLogout={onLogout}><p>C</p></AppShell>);
    await userEvent.click(screen.getByRole('button', { name: /Sofía Martín/ }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Cerrar sesión' }));
    expect(onLogout).toHaveBeenCalled();
  });
});
