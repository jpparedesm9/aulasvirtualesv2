import { Home, Settings } from 'lucide-react';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import { AppShell } from '@/components/app/app-shell';
import { DataSaverProvider } from '@/components/app/data-saver';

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
  // A 320 px el botón de búsqueda es una píldora de ~50 px: el icono se encogía a 0 (quedaba una caja vacía con «⌘K») y la pista de teclado no sirve en un teléfono.
  it('el botón de búsqueda conserva su icono en pantallas estrechas y oculta la pista de teclado', () => {
    render(<AppShell nav={nav} user={user} brand={brand} navStyle="sidebar" currentPath="/"><p>C</p></AppShell>);
    const button = screen.getByRole('button', { name: /Buscar páginas y acciones/ });
    expect(button.querySelector('svg')).toHaveClass('shrink-0');
    expect(button.querySelector('kbd')).toHaveClass('hidden', 'sm:inline');
  });
  it('la cabecera marca `data-app-topbar` (gancho del scroll-padding global)', () => {
    const { container } = render(<AppShell nav={nav} user={user} brand={brand} navStyle="sidebar" currentPath="/"><p>C</p></AppShell>);
    expect(container.querySelector('header[data-app-topbar]')).not.toBeNull();
  });
  it('topbar variant renders horizontal navigation and no sidebar', () => {
    render(<AppShell nav={nav} user={user} brand={brand} navStyle="topbar" currentPath="/"><p>C</p></AppShell>);
    expect(screen.getByRole('navigation', { name: 'Espacio' })).toBeInTheDocument();
    expect(screen.queryByTestId('sidebar')).toBeNull();
  });
  it('el menú de usuario cambia el ahorro de datos y la cabecera lo avisa solo si está activo', async () => {
    const { rerender } = render(<AppShell nav={nav} user={user} brand={brand} navStyle="sidebar" currentPath="/"><p>C</p></AppShell>);
    expect(screen.queryByText('Ahorro de datos activo')).toBeNull();
    rerender(<DataSaverProvider initial={{ pref: 'on', active: true }}><AppShell nav={nav} user={user} brand={brand} navStyle="sidebar" currentPath="/"><p>C</p></AppShell></DataSaverProvider>);
    expect(screen.getByText('Ahorro de datos activo')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: /Sofía Martín/ }));
    expect(await screen.findByRole('menuitemradio', { name: 'Activado' })).toBeChecked();
    await userEvent.click(screen.getByRole('menuitemradio', { name: 'Desactivado' }));
    expect(document.cookie).toContain('av_ds=off');
    document.cookie = 'av_ds=; Path=/; Max-Age=0';
  });
  it('user menu exposes profile and logout', async () => {
    const onLogout = vi.fn();
    render(<AppShell nav={nav} user={user} brand={brand} navStyle="sidebar" currentPath="/" onLogout={onLogout}><p>C</p></AppShell>);
    await userEvent.click(screen.getByRole('button', { name: /Sofía Martín/ }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Cerrar sesión' }));
    expect(onLogout).toHaveBeenCalled();
  });
  it('topbar variant has no axe violations', async () => {
    const { container } = render(<AppShell nav={nav} user={user} brand={brand} navStyle="topbar" currentPath="/"><p>C</p></AppShell>);
    await expectNoA11yViolations(container);
  });
  it('labels the rail landmark and has no axe violations with sidebar + rail', async () => {
    const { container } = render(<AppShell nav={nav} user={user} brand={brand} navStyle="sidebar" currentPath="/" rail={<p>Resumen</p>}><p>C</p></AppShell>);
    expect(screen.getByRole('complementary', { name: 'Panel lateral' })).toHaveTextContent('Resumen');
    expect(screen.getAllByRole('complementary')).toHaveLength(1);
    await expectNoA11yViolations(container);
  });
  it('gives each unlabelled nav section a distinct name', () => {
    const two = [{ items: [{ href: '/', label: 'Inicio', icon: Home }] }, { items: [{ href: '/a', label: 'A', icon: Settings }] }];
    render(<AppShell nav={two} user={user} brand={brand} navStyle="sidebar" currentPath="/"><p>C</p></AppShell>);
    expect(screen.getByRole('navigation', { name: 'Espacio 1' })).toBeInTheDocument();
    expect(screen.getByRole('navigation', { name: 'Espacio 2' })).toBeInTheDocument();
  });
  it('closes the mobile menu when the route changes', async () => {
    const shell = (path: string) => <AppShell nav={nav} user={user} brand={brand} navStyle="sidebar" currentPath={path}><p>C</p></AppShell>;
    const { rerender } = render(shell('/'));
    await userEvent.click(screen.getByRole('button', { name: 'Abrir menú' }));
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
    rerender(shell('/admin/settings'));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });
  it('renders the banner slot above the whole shell without losing landmarks or the full-height layout', async () => {
    const { container } = render(<AppShell nav={nav} user={user} brand={brand} navStyle="sidebar" currentPath="/" banner={<div data-testid="banner">Aviso</div>}><p>C</p></AppShell>);
    const banner = screen.getByTestId('banner');
    expect(banner.compareDocumentPosition(screen.getByRole('banner')) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(screen.getByRole('main')).toHaveTextContent('C');
    const skip = screen.getByRole('link', { name: 'Saltar al contenido' });
    expect(skip.compareDocumentPosition(banner) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();   // el salto al contenido es la primera parada
    expect(container.firstElementChild).toHaveClass('min-h-dvh', 'flex-col');
    await expectNoA11yViolations(container);
  });
  it('keeps the top bar pinned while the content scrolls, above page content and below overlays', () => {
    render(<AppShell nav={nav} user={user} brand={brand} navStyle="sidebar" currentPath="/"><p>Contenido</p></AppShell>);
    expect(screen.getByRole('banner')).toHaveClass('sticky', 'top-0', 'z-30');
  });

  it('renders exactly as before without a banner', () => {
    const { container } = render(<AppShell nav={nav} user={user} brand={brand} navStyle="sidebar" currentPath="/"><p>C</p></AppShell>);
    expect(container.firstElementChild).toHaveClass('flex', 'min-h-dvh');
    expect(container.firstElementChild).not.toHaveClass('flex-col');
  });

  it('topbar: a collapsible section is a dropdown that lists its groups', async () => {
    const grouped = [...nav, { id: 'admin', label: 'Administración', collapsible: true, items: [
      { id: 'admin.people', label: 'Personas', icon: Home, items: [{ href: '/admin/users', label: 'Usuarios', icon: Home }, { href: '/admin/roles', label: 'Roles', icon: Home }] },
    ] }];
    render(<AppShell nav={grouped} user={user} brand={brand} navStyle="topbar" currentPath="/admin/users"><p>C</p></AppShell>);
    await userEvent.click(screen.getByRole('button', { name: 'Administración' }));
    expect(await screen.findByText('Personas')).toBeInTheDocument();
    expect(screen.getByRole('menuitem', { name: 'Usuarios' })).toHaveAttribute('aria-current', 'page');
  });
});
