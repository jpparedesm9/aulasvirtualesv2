import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { NextIntlClientProvider } from 'next-intl';
import type { ReactNode } from 'react';
import es from '../../../../../../../../messages/es.json';
import { render, screen, waitFor } from '@/test/render';
import { mockFetch } from '../../questions/fixtures';
import { BASE, launchView } from './fixtures';
import ScormPlayerPage from './page';

vi.mock('server-only', () => ({}));
const m = vi.hoisted(() => ({ serverApiOrNull: vi.fn(), requireSession: vi.fn() }));
vi.mock('next/navigation', () => ({ notFound: () => { throw new Error('NEXT_NOT_FOUND'); }, useRouter: () => ({ push: vi.fn(), replace: vi.fn() }), usePathname: () => '/' }));
vi.mock('@/lib/auth/server', () => ({
  requireSession: async (path: string, load: (access: string) => Promise<unknown>) => { m.requireSession(path); return { access: 'tok', me: { capabilities: [] }, data: await load('tok') }; },
  serverApiOrNull: (...a: unknown[]) => m.serverApiOrNull(...a),
  loadWithPrimary: async (primary: Promise<unknown>, rest: Promise<unknown>[]) => {
    const first = await primary;
    if (first == null) throw new Error('NEXT_NOT_FOUND');
    return [first, ...(await Promise.all(rest))];
  },
}));
// La pantalla real (sin `next/dynamic`): lo que se prueba es que cada montaje lanza.
vi.mock('./lazy', async () => ({ LazyPlayerView: (await import('./player-view')).PlayerView }));

const course = { id: 'c1', shortName: 'SEG', fullName: 'Seguridad' };
const material = (kind = 'SCORM') => ({ courseId: 'c1', canEdit: false, sections: [{ id: 's1', title: 'U1', items: [{ id: 'i1', kind, title: 'Seguridad laboral' }] }] });
const params = (query: Record<string, string> = {}) => ({ params: Promise.resolve({ id: 'c1', itemId: 'i1' }), searchParams: Promise.resolve(query) });

function serverData(mat: unknown = material()) {
  m.serverApiOrNull.mockImplementation(async (path: string) => (path.endsWith('/material') ? mat : course));
}

beforeEach(() => { m.serverApiOrNull.mockReset(); m.requireSession.mockReset(); localStorage.clear(); });
afterEach(() => vi.restoreAllMocks());

describe('scorm player page', () => {
  it('launchesOnEveryMount', async () => {
    serverData();
    const calls = mockFetch((method, url) => (method === 'POST' && url === `${BASE}/launch` ? Response.json(launchView()) : undefined));
    // Un mismo QueryClient en las dos visitas: aun con el lanzamiento anterior en caché, se vuelve a pedir (token y estado cambian).
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const wrap = (ui: ReactNode) => <NextIntlClientProvider locale="es" messages={es} timeZone="UTC"><QueryClientProvider client={client}>{ui}</QueryClientProvider></NextIntlClientProvider>;
    const launches = () => calls.filter((c) => c.method === 'POST' && c.url === `${BASE}/launch`).length;

    window.history.replaceState(null, '', '/courses/c1/scorm/i1?newAttempt=1');
    const first = render(wrap(await ScormPlayerPage(params({ newAttempt: '1' }))));
    expect(await screen.findByTitle('Seguridad laboral')).toBeInTheDocument();
    expect(window.location.search).toBe('');   // «nuevo intento» vale una vez
    expect(launches()).toBe(1);
    expect(calls.find((c) => c.url === `${BASE}/launch`)?.body).toEqual({ newAttempt: true });
    expect(m.requireSession).toHaveBeenCalledWith('/courses/c1/scorm/i1?newAttempt=1');
    first.unmount();

    render(wrap(await ScormPlayerPage(params())));
    await waitFor(() => expect(launches()).toBe(2));
    expect(calls.filter((c) => c.url === `${BASE}/launch`)[1]!.body).toEqual({});
    expect(await screen.findByTitle('Seguridad laboral')).toBeInTheDocument();
  });

  it('isA404WhenTheCourseCannotBeReadOrTheItemIsNotScorm', async () => {
    m.serverApiOrNull.mockResolvedValue(null);
    await expect(ScormPlayerPage(params())).rejects.toThrow('NEXT_NOT_FOUND');
    serverData(material('QUIZ'));
    await expect(ScormPlayerPage(params())).rejects.toThrow('NEXT_NOT_FOUND');
  });
});
