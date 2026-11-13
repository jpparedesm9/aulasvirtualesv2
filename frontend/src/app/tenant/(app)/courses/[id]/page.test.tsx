// @vitest-environment node
import CoursePage from './page';

vi.mock('server-only', () => ({}));

const mocks = vi.hoisted(() => ({ requireSession: vi.fn(), getTimeZone: vi.fn() }));
vi.mock('next/navigation', () => ({
  notFound: () => { throw new Error('NEXT_NOT_FOUND'); },
  redirect: (u: string) => { throw new Error(`NEXT_REDIRECT:${u}`); },
}));
// La zona sale de la configuración de next-intl (src/i18n/request.ts), que ya la valida con isValidZone; aquí se simula su resultado.
vi.mock('next-intl/server', () => ({ getTimeZone: mocks.getTimeZone }));
vi.mock('@/lib/auth/server', () => ({
  requireSession: mocks.requireSession,
  // Versión mínima del helper real: el principal nulo es 404 y el resto se espera en paralelo.
  loadWithPrimary: async (primary: Promise<unknown>, rest: Promise<unknown>[]) => { const p = await primary; if (p == null) throw new Error('NEXT_NOT_FOUND'); return [p, ...(await Promise.all(rest))]; },
  hasCapability: (me: { capabilities: string[] }, c: string) => me.capabilities.includes(c),
  serverApiOrNull: async (path: string) => (path.endsWith('/forum/space') ? null : { id: 'c1', fullName: 'Curso 1' }),
  serverApi: async (path: string) => {
    if (path.endsWith('/access')) return { canUpdate: false };
    if (path === '/api/tenant/me/courses') return [{ course: { id: 'c1' }, roles: ['student'] }];
    if (path === '/api/tenant/course-roles') return [{ code: 'student', name: 'Estudiante', archetype: 'STUDENT' }, { code: 'teacher', name: 'Docente', archetype: 'TEACHER' }];
    return [];
  },
}));
vi.mock('./course-view', () => ({ CourseView: () => null }));

const page = () => CoursePage({ params: Promise.resolve({ id: 'c1' }), searchParams: Promise.resolve({}) });
const props = async () => ((await page()) as { props: Record<string, unknown> }).props;
// Como el helper real: `load` corre con el token y su resultado llega en `data`.
const session = (timezone: string | null, capabilities: string[] = []) =>
  mocks.requireSession.mockImplementation(async (_path: string, load?: (t: string) => Promise<unknown>) => ({ me: { id: 'u1', timezone, capabilities }, access: 'tok', data: load ? await load('tok') : undefined }));

describe('/courses/[id]', () => {
  beforeEach(() => mocks.getTimeZone.mockReset());

  it('passes the zone resolved by next-intl, not the raw profile value', async () => {
    session('America/Guayaquil');
    mocks.getTimeZone.mockResolvedValue('America/Guayaquil');
    expect(await props()).toMatchObject({ timezone: 'America/Guayaquil' });
    expect(mocks.requireSession.mock.calls[0]?.[0]).toBe('/courses/c1');
  });

  it.each([[''], ['Foo/Bar'], [null]])('renders with UTC when the profile zone is %j', async (zone) => {
    session(zone);
    mocks.getTimeZone.mockResolvedValue('UTC');
    expect(await props()).toMatchObject({ timezone: 'UTC' });
  });
});

describe('/courses/[id] carga en paralelo', () => {
  it('pide la ficha y las otras cinco lecturas en una sola ronda junto a /me', async () => {
    session('UTC');
    mocks.getTimeZone.mockResolvedValue('UTC');
    const result = await props();
    // `isStudent`: algún rol del curso es de arquetipo estudiante (enlace «Mis notas» en la cabecera)
    expect(result).toMatchObject({ course: { id: 'c1' }, caps: { canUpdate: false }, myRoles: ['student'], isStudent: true, space: null });
    // Un solo `requireSession` con cargador: nada se pide después de /me.
    expect(mocks.requireSession).toHaveBeenCalledTimes(1);
    expect(typeof mocks.requireSession.mock.calls[0]?.[1]).toBe('function');
  });
});
