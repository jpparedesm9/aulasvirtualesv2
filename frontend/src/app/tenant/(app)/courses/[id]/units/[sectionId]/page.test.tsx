// @vitest-environment node
import type { CourseMaterialDto } from '@/lib/api/types';
import { lockedSection, material, section } from '../fixtures';
import UnitPage from './page';

vi.mock('server-only', () => ({}));

const mocks = vi.hoisted(() => ({
  requireSession: vi.fn(),
  state: { canUpdate: false, roles: ['student'] as string[], paths: [] as string[], material: null as CourseMaterialDto | null },
}));
vi.mock('next/navigation', () => ({
  notFound: () => { throw new Error('NEXT_NOT_FOUND'); },
  redirect: (u: string) => { throw new Error(`NEXT_REDIRECT:${u}`); },
}));
vi.mock('next-intl/server', () => ({
  getTimeZone: async () => 'America/Guayaquil',
  getTranslations: async () => (key: string, values?: Record<string, string | number>) => (key === 'unitN' ? `Unidad ${values?.n}` : key),
}));
vi.mock('@/lib/auth/server', () => ({
  requireSession: mocks.requireSession,
  // Versión mínima del helper real: el principal nulo es 404 y el resto se espera en paralelo.
  loadWithPrimary: async (primary: Promise<unknown>, rest: Promise<unknown>[]) => { const p = await primary; if (p == null) throw new Error('NEXT_NOT_FOUND'); return [p, ...(await Promise.all(rest))]; },
  serverApiOrNull: async () => ({ id: 'c1', shortName: 'MAT', fullName: 'Matemática' }),
  serverApi: async (path: string) => {
    mocks.state.paths.push(path);
    if (path.endsWith('/access')) return { canUpdate: mocks.state.canUpdate };
    if (path === '/api/tenant/me/courses') return [{ course: { id: 'c1' }, roles: mocks.state.roles }];
    if (path.includes('/material')) return mocks.state.material;
    return [];
  },
}));
vi.mock('./unit-view', () => ({ UnitView: () => null }));

const units = material([
  section('s1', 'Sección 1', 0, []),
  section('s2', 'Funciones lineales', 1, []),
  lockedSection('s4', 'Matrices', 3, '2026-11-24T15:00:00Z'),
]);

const page = (sectionId = 's2', sp: Record<string, string> = {}) =>
  UnitPage({ params: Promise.resolve({ id: 'c1', sectionId }), searchParams: Promise.resolve(sp) });
const props = async (sectionId?: string, sp?: Record<string, string>) => ((await page(sectionId, sp)) as { props: Record<string, unknown> }).props;

describe('/courses/[id]/units/[sectionId]', () => {
  beforeEach(() => {
    Object.assign(mocks.state, { canUpdate: false, roles: ['student'], paths: [], material: units });
    mocks.requireSession.mockReset();
    // Como el helper real: `load` corre con el token y su resultado llega en `data`.
    mocks.requireSession.mockImplementation(async (_path: string, load: (t: string) => Promise<unknown>) => ({ me: { id: 'u1' }, access: 'tok', data: await load('tok') }));
  });

  it('loads the course, access and my courses with /me, and passes the unit to the view', async () => {
    const result = await props();
    expect(mocks.requireSession).toHaveBeenCalledTimes(1);
    expect(mocks.requireSession.mock.calls[0]?.[0]).toBe('/courses/c1/units/s2');
    expect(result).toMatchObject({ courseId: 'c1', sectionId: 's2', view: 'student', canEdit: false, timezone: 'America/Guayaquil', initialMaterial: units, course: { shortName: 'MAT' } });
    // Migas: «Cursos › MAT › Funciones lineales».
    expect((result.breadcrumbs as { props: Record<string, unknown> }).props).toMatchObject({ courseId: 'c1', trail: [{ label: 'Funciones lineales' }] });
  });

  it('names a generic unit «Unidad n» in the breadcrumbs', async () => {
    const result = await props('s1');
    expect((result.breadcrumbs as { props: { trail: unknown } }).props.trail).toEqual([{ label: 'Unidad 1' }]);
  });

  it('keeps ?preview=1 in the return path after signing in', async () => {
    mocks.state.canUpdate = true;
    await props('s2', { preview: '1' });
    expect(mocks.requireSession.mock.calls[0]?.[0]).toBe('/courses/c1/units/s2?preview=1');
  });

  it('sends whoever cannot see the content back to the course page', async () => {
    mocks.state.roles = [];
    await expect(page()).rejects.toThrow('NEXT_REDIRECT:/courses/c1');
  });

  it('answers 404 for a unit that does not exist', async () => {
    await expect(page('nope')).rejects.toThrow('NEXT_NOT_FOUND');
  });

  it('answers 404 for a locked marker to the student, and to the editor previewing as a student', async () => {
    await expect(page('s4')).rejects.toThrow('NEXT_NOT_FOUND');
    Object.assign(mocks.state, { canUpdate: true, roles: [] });
    await expect(page('s4', { preview: '1' })).rejects.toThrow('NEXT_NOT_FOUND');
  });

  it('the editor sees a scheduled unit in its own view', async () => {
    Object.assign(mocks.state, { canUpdate: true, roles: [] });
    expect(await props('s4')).toMatchObject({ view: 'editor', canEdit: true, sectionId: 's4' });
  });

  it.each([
    [false, {}, 'student', '/api/tenant/courses/c1/material?view=student'],
    [true, {}, 'editor', '/api/tenant/courses/c1/material'],
    [true, { preview: '1' }, 'student', '/api/tenant/courses/c1/material?view=student'],
  ] as const)('canUpdate=%s %j → %s view', async (canUpdate, sp, view, path) => {
    mocks.state.canUpdate = canUpdate;
    expect(await props('s2', sp)).toMatchObject({ view });
    expect(mocks.state.paths).toContain(path);
  });
});
