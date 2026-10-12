import { useRouter } from 'next/navigation';
import { NotificationsList } from './notifications-list';
import type { NotificationItem, NotificationPage } from '@/lib/api/types';
import { NOTIFICATIONS_CHANGED } from '@/lib/notifications/constants';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';

const item = (id: string, over: Partial<NotificationItem> = {}): NotificationItem => ({
  id, type: 'COURSE_ANNOUNCEMENT', title: `Aviso ${id}`, body: `Cuerpo ${id}`, link: '/courses/c1', courseId: 'c1',
  createdAt: new Date(Date.now() - 5 * 60_000).toISOString(), read: false, ...over,
});

let pages: Record<string, NotificationPage>;
let unread: number;
let calls: { url: string; method: string }[];

beforeEach(() => {
  vi.restoreAllMocks();
  calls = []; unread = 1;
  pages = { first: { items: [item('n1'), item('n2', { read: true, link: null })], nextCursor: 'c2' }, c2: { items: [item('n2', { read: true, link: null }), item('n3')], nextCursor: null } };
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input); const method = init?.method ?? 'GET';
    if (url.endsWith('/unread-count')) return Response.json({ count: unread });
    calls.push({ url, method });
    if (url.endsWith('/read-all')) unread = 0;
    if (method === 'POST') return new Response(null, { status: 204 });
    return Response.json(pages[new URL(url, 'http://x').searchParams.get('cursor') ?? 'first']);
  });
});

describe('NotificationsList', () => {
  it('loads the first page', async () => {
    render(<NotificationsList />);
    expect(await screen.findByText('Aviso n1')).toBeInTheDocument();
    expect(calls[0]!.url).toBe('/bff/tenant/notifications?limit=20');
    expect(screen.getAllByRole('listitem')).toHaveLength(2);
  });

  it('"Cargar más" requests the cursor, appends without duplicates and disappears at the end', async () => {
    render(<NotificationsList />);
    await screen.findByText('Aviso n1');
    await userEvent.click(screen.getByRole('button', { name: 'Cargar más' }));
    expect(await screen.findByText('Aviso n3')).toBeInTheDocument();
    expect(calls.some((c) => c.url === '/bff/tenant/notifications?limit=20&cursor=c2')).toBe(true);
    expect(screen.getAllByRole('listitem')).toHaveLength(3);
    expect(screen.queryByRole('button', { name: 'Cargar más' })).toBeNull();
  });

  it('clicking marks read and navigates to internal links', async () => {
    render(<NotificationsList />);
    await userEvent.click(await screen.findByRole('button', { name: /Aviso n1/ }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/notifications/n1/read', method: 'POST' }));
    expect(useRouter().push).toHaveBeenCalledWith('/courses/c1');
  });

  it('only marks read when the link is missing or not an internal path', async () => {
    pages.first = { items: [item('n1', { link: 'https://evil.test' }), item('n2', { link: null })], nextCursor: null };
    render(<NotificationsList />);
    await userEvent.click(await screen.findByRole('button', { name: /Aviso n1/ }));
    await userEvent.click(screen.getByRole('button', { name: /Aviso n2/ }));
    await waitFor(() => expect(calls.filter((c) => c.method === 'POST')).toHaveLength(2));
    expect(useRouter().push).not.toHaveBeenCalledWith('https://evil.test');
    expect(useRouter().push).not.toHaveBeenCalledWith('/courses/c1');
  });

  it('"Marcar todas como leídas" posts read-all and clears the unread state', async () => {
    render(<NotificationsList />);
    await screen.findByText('Aviso n1');
    await userEvent.click(screen.getByRole('button', { name: 'Marcar todas como leídas' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/notifications/read-all', method: 'POST' }));
    await waitFor(() => expect(screen.queryByText('Sin leer:')).toBeNull());
    expect(screen.getByRole('button', { name: 'Marcar todas como leídas' })).toBeDisabled();
  });

  it.each([
    ['marking one', async () => { await userEvent.click(await screen.findByRole('button', { name: /Aviso n1/ })); }],
    ['marking all', async () => { await screen.findByText('Aviso n1'); await userEvent.click(screen.getByRole('button', { name: 'Marcar todas como leídas' })); }],
  ])('tells the bell to refresh its count after %s', async (_name, act) => {
    const changed = vi.fn();
    window.addEventListener(NOTIFICATIONS_CHANGED, changed);
    render(<NotificationsList />);
    await act();
    await waitFor(() => expect(changed).toHaveBeenCalledTimes(1));
    window.removeEventListener(NOTIFICATIONS_CHANGED, changed);
  });

  it('shows the empty state', async () => {
    pages.first = { items: [], nextCursor: null };
    render(<NotificationsList />);
    expect(await screen.findByText('No tienes avisos')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Cargar más' })).toBeNull();
  });

  it('shows an error with retry', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(JSON.stringify({ code: 'X', title: 'x', status: 500 }), { status: 500, headers: { 'content-type': 'application/problem+json' } }));
    render(<NotificationsList />);
    expect(await screen.findByText('No se pudieron cargar los avisos.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
  });

  it('has no accessibility violations', async () => {
    const { container } = render(<NotificationsList />);
    await screen.findByText('Aviso n1');
    await expectNoA11yViolations(container);
  });
});
