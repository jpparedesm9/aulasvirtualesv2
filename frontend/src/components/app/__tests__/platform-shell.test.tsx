import { useRouter } from 'next/navigation';
import { PlatformShell } from '@/components/app/platform-shell';
import type { MeResponse } from '@/lib/tenant/types';
import { __resetNavOpenForTests } from '@/lib/nav/nav-open';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';

const me: MeResponse = { id: 'p1', kind: 'PLATFORM', email: 'root@x.test', displayName: 'Root Admin', locale: 'es', timezone: 'UTC', roles: [], capabilities: ['platform:*'], entitlement: null, nationalId: null };
let calls: { url: string; init?: RequestInit }[];

beforeEach(() => {
  vi.restoreAllMocks();
  sessionStorage.clear();
  localStorage.clear();
  __resetNavOpenForTests();
  calls = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => { calls.push({ url: String(input), init }); return new Response(null, { status: 204 }); });
});

describe('PlatformShell', () => {
  it('has the fixed platform navigation and no profile entry', async () => {
    render(<PlatformShell me={me}><p>Contenido</p></PlatformShell>);
    const names = screen.getAllByRole('link', { hidden: true }).map((a) => a.textContent);
    expect(names).toEqual(expect.arrayContaining(['Instituciones', 'Temas', 'Componentes', 'Correo', 'Auditoría']));
    await userEvent.click(screen.getByRole('button', { name: /Root Admin/ }));
    expect(screen.queryByRole('menuitem', { name: 'Mi perfil' })).toBeNull();
  });

  it('groups appearance and services under collapsible headers', async () => {
    render(<PlatformShell me={me}><p>Contenido</p></PlatformShell>);
    const services = screen.getAllByRole('button', { name: 'Servicios' })[0]!;
    expect(services).toHaveAttribute('aria-expanded', 'false');
    await userEvent.click(services);
    expect(screen.getAllByRole('link', { name: 'Correo' })[0]).toHaveAttribute('href', '/console/settings/mail');
    expect(screen.getAllByRole('link', { name: 'PayPal' })[0]).toHaveAttribute('href', '/console/settings/paypal');
    expect(screen.getAllByRole('link', { name: 'PagoPlux' })[0]).toHaveAttribute('href', '/console/settings/pagoplux');
    expect(screen.getAllByRole('link', { name: 'Accesibilidad' })[0]).toHaveAttribute('href', '/console/settings/accessibility');
  });

  it('nav shows the realtimekit entry', async () => {
    render(<PlatformShell me={me}><p>Contenido</p></PlatformShell>);
    await userEvent.click(screen.getAllByRole('button', { name: 'Servicios' })[0]!);
    expect(screen.getAllByRole('link', { name: 'Reuniones (RealtimeKit)' })[0]).toHaveAttribute('href', '/console/settings/realtimekit');
  });

  it('nexoraMenuEntryPresent', async () => {
    render(<PlatformShell me={me}><p>Contenido</p></PlatformShell>);
    await userEvent.click(screen.getAllByRole('button', { name: 'Servicios' })[0]!);
    expect(screen.getAllByRole('link', { name: 'Reuniones (Nexora)' })[0]).toHaveAttribute('href', '/console/settings/nexora');
  });

  it('has a collapsible Cobros group after Servicios with plans, subscriptions, payments and coupons', async () => {
    render(<PlatformShell me={me}><p>Contenido</p></PlatformShell>);
    const headers = screen.getAllByRole('button', { name: /^(Servicios|Cobros)$/ }).filter((b) => b.hasAttribute('aria-expanded'));
    expect(headers.map((b) => b.textContent)).toEqual(['Servicios', 'Cobros']);
    const billing = screen.getAllByRole('button', { name: 'Cobros' })[0]!;
    expect(billing).toHaveAttribute('aria-expanded', 'false');
    await userEvent.click(billing);
    const href = (name: string) => screen.getAllByRole('link', { name })[0]!.getAttribute('href');
    expect(href('Planes')).toBe('/console/billing/plans');
    expect(href('Suscripciones')).toBe('/console/billing/subscriptions');
    expect(href('Pagos')).toBe('/console/billing/payments');
    // «PagoPlux» (bandeja de revisión) cuelga de Cobros, justo después de «Pagos»; la de ajustes está en Servicios
    expect(screen.getAllByRole('link', { name: 'PagoPlux' }).map((a) => a.getAttribute('href'))).toContain('/console/billing/pagoplux');
    expect(href('Cupones')).toBe('/console/billing/coupons');
    expect(href('Retiros')).toBe('/console/billing/withdrawals');
  });

  it('shows the requested withdrawals as a pill on «Retiros»', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) =>
      (String(input).includes('platform/withdrawals/counts') ? Response.json({ requested: 3, approved: 1 }) : new Response(null, { status: 204 })));
    render(<PlatformShell me={me}><p>Contenido</p></PlatformShell>);
    await userEvent.click(screen.getAllByRole('button', { name: 'Cobros' })[0]!);
    await waitFor(() => expect(screen.getAllByRole('link', { name: /^Retiros/ })[0]).toHaveTextContent('3'));
  });

  it('does not keep the session alive (platform accounts have no refresh token)', async () => {
    render(<PlatformShell me={me}><p>Contenido</p></PlatformShell>);
    await new Promise((r) => setTimeout(r, 50));
    expect(calls.some((c) => c.url === '/bff/auth/session' || c.url === '/bff/auth/refresh')).toBe(false);
  });

  it('logout posts to the BFF and goes to /login', async () => {
    render(<PlatformShell me={me}><p>Contenido</p></PlatformShell>);
    await userEvent.click(screen.getByRole('button', { name: /Root Admin/ }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Cerrar sesión' }));
    await waitFor(() => expect(useRouter().replace).toHaveBeenCalledWith('/login'));
    expect(calls.some((c) => c.url === '/bff/auth/logout' && c.init?.method === 'POST')).toBe(true);
  });
});
