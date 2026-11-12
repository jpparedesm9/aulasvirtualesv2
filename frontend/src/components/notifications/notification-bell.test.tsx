import { useRouter } from 'next/navigation';
import { PlatformShell } from '@/components/app/platform-shell';
import { NotificationBell } from '@/components/notifications/notification-bell';
import type { NotificationItem } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';

const item = (over: Partial<NotificationItem> = {}): NotificationItem => ({
  id: 'n1', type: 'COURSE_ANNOUNCEMENT', title: 'Nueva tarea', body: 'Entrega el viernes', link: '/courses/c1', courseId: 'c1',
  createdAt: new Date(Date.now() - 5 * 60_000).toISOString(), read: false, ...over,
});

let unread: number;
let items: NotificationItem[];
let calls: { url: string; method: string }[];

beforeEach(() => {
  vi.restoreAllMocks();
  unread = 3; items = [item(), item({ id: 'n2', title: 'Sin enlace', body: 'Solo texto', link: null, read: true })];
  calls = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input); const method = init?.method ?? 'GET';
    calls.push({ url, method });
    if (url.endsWith('/unread-count')) return Response.json({ count: unread });
    if (url.endsWith('/read-all')) { unread = 0; return new Response(null, { status: 204 }); }
    if (url.endsWith('/read')) return new Response(null, { status: 204 });
    return Response.json({ items, nextCursor: null });
  });
});

const open = async () => { await userEvent.click(await screen.findByRole('button', { name: /^Avisos/ })); return screen.findByRole('dialog'); };

describe('NotificationBell', () => {
  it('keeps "Marcar todas" enabled while the counter says there are unread notices the panel did not load', async () => {
    items = [item({ read: true })]; unread = 4;
    render(<NotificationBell />);
    await open();
    await screen.findByText('Nueva tarea');
    expect(screen.getByRole('button', { name: 'Marcar todas como leídas' })).toBeEnabled();
  });

  it('names the trigger with the unread count', async () => {
    render(<NotificationBell />);
    expect(await screen.findByRole('button', { name: 'Avisos, 3 sin leer' })).toBeInTheDocument();
  });

  it('is just "Avisos" with no unread notifications', async () => {
    unread = 0;
    render(<NotificationBell />);
    await waitFor(() => expect(calls.length).toBeGreaterThan(0));
    expect(screen.getByRole('button', { name: 'Avisos' })).toBeInTheDocument();
  });

  it('shows 99+ when the backend cap is reached', async () => {
    unread = 100;
    render(<NotificationBell />);
    expect(await screen.findByRole('button', { name: 'Avisos, más de 99 sin leer' })).toBeInTheDocument();
    expect(screen.getByText('99+')).toBeInTheDocument();
  });

  it('stays as "Avisos" when the count request fails', async () => {
    vi.spyOn(globalThis, 'fetch').mockRejectedValue(new TypeError('network'));
    render(<NotificationBell />);
    await new Promise((r) => setTimeout(r, 20));
    expect(screen.getByRole('button', { name: 'Avisos' })).toBeInTheDocument();
    expect(screen.queryByText(/\d/)).toBeNull();
  });

  it('loads the last 20 on open and shows title, body and relative time', async () => {
    render(<NotificationBell />);
    const panel = await open();
    expect(await screen.findByText('Nueva tarea')).toBeInTheDocument();
    expect(screen.getByText('Entrega el viernes')).toBeInTheDocument();
    expect(panel.textContent).toMatch(/hace 5 minutos/);
    expect(calls.some((c) => c.url === '/bff/tenant/notifications?limit=20')).toBe(true);
    expect(screen.getAllByRole('listitem')).toHaveLength(2);
  });

  it('clicking a notification marks it read, navigates and closes the panel', async () => {
    render(<NotificationBell />);
    await open();
    await userEvent.click(await screen.findByRole('button', { name: /Nueva tarea/ }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/notifications/n1/read', method: 'POST' }));
    expect(useRouter().push).toHaveBeenCalledWith('/courses/c1');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('a notification without link is only marked read', async () => {
    items = [item({ id: 'n2', title: 'Sin enlace', link: null })];
    render(<NotificationBell />);
    await open();
    await userEvent.click(await screen.findByRole('button', { name: /Sin enlace/ }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/notifications/n2/read', method: 'POST' }));
    expect(useRouter().push).not.toHaveBeenCalledWith(expect.stringContaining('/courses'));
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });

  it('never navigates to a link that is not an internal path, but marks it read', async () => {
    items = [item({ id: 'n3', title: 'Enlace externo', link: '//evil.test/x' })];
    render(<NotificationBell />);
    await open();
    await userEvent.click(await screen.findByRole('button', { name: /Enlace externo/ }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/notifications/n3/read', method: 'POST' }));
    expect(useRouter().push).not.toHaveBeenCalledWith('//evil.test/x');
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });

  it('mark all as read posts read-all and leaves the count at 0', async () => {
    render(<NotificationBell />);
    await open();
    await userEvent.click(await screen.findByRole('button', { name: 'Marcar todas como leídas' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/notifications/read-all', method: 'POST' }));
    expect(await screen.findByRole('button', { name: 'Avisos' })).toBeInTheDocument();
  });

  it('links to the full list and to the preferences', async () => {
    render(<NotificationBell />);
    await open();
    expect(screen.getByRole('link', { name: 'Ver todos' })).toHaveAttribute('href', '/notifications');
    expect(screen.getByRole('link', { name: 'Preferencias' })).toHaveAttribute('href', '/profile/notifications');
  });

  it('shows the empty state', async () => {
    items = [];
    render(<NotificationBell />);
    await open();
    expect(await screen.findByText('No tienes avisos')).toBeInTheDocument();
  });

  it('shows an error with retry', async () => {
    let fail = true;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.endsWith('/unread-count')) return Response.json({ count: 0 });
      return fail ? new Response(JSON.stringify({ code: 'X', title: 'x', status: 500 }), { status: 500, headers: { 'content-type': 'application/problem+json' } }) : Response.json({ items, nextCursor: null });
    });
    render(<NotificationBell />);
    await open();
    const retry = await screen.findByRole('button', { name: 'Reintentar' });
    fail = false;
    await userEvent.click(retry);
    expect(await screen.findByText('Nueva tarea')).toBeInTheDocument();
  });

  it('has no accessibility violations', async () => {
    const { container } = render(<NotificationBell />);
    await screen.findByRole('button', { name: 'Avisos, 3 sin leer' });
    await expectNoA11yViolations(container);
    await open();
    await screen.findByText('Nueva tarea');
    await expectNoA11yViolations(document.body);
  });
});

describe('PlatformShell', () => {
  it('does not render the bell', () => {
    render(<PlatformShell me={{ id: 'p1', kind: 'PLATFORM', email: 'r@x.test', displayName: 'Root', locale: 'es', timezone: 'UTC', roles: [], capabilities: ['platform:*'], entitlement: null, nationalId: null }}><p>x</p></PlatformShell>);
    expect(screen.queryByRole('button', { name: /^Avisos/ })).toBeNull();
  });
});
