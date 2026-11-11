// @vitest-environment node
import LearnPage from './page';

vi.mock('server-only', () => ({}));

const mocks = vi.hoisted(() => ({ access: { canUpdate: false, canViewAsEditor: false }, roles: [] as string[] }));
vi.mock('next/navigation', () => ({ redirect: (u: string) => { throw new Error(`NEXT_REDIRECT:${u}`); } }));
vi.mock('@/lib/tenant/request', () => ({ tenantRequest: async () => ({ host: 'demo.test' }) }));
vi.mock('@/lib/tenant/server', () => ({ getTenant: async () => ({ name: 'Demo' }), getTheme: async () => ({ logoUrl: null }) }));
vi.mock('@/lib/auth/server', () => ({
  requireSession: async (_path: string, load: (t: string) => Promise<unknown>) => ({ access: 'tok', data: await load('tok') }),
  loadWithPrimary: async (primary: Promise<unknown>, rest: Promise<unknown>[]) => [await primary, ...(await Promise.all(rest))],
  serverApiOrNull: async () => ({ id: 'c1', shortName: 'MAT', fullName: 'Matemática' }),
  serverApi: async (path: string) => (path.endsWith('/access') ? mocks.access : [{ course: { id: 'c1' }, roles: mocks.roles }]),
}));
vi.mock('../content/classroom-view', () => ({ ClassroomView: () => null }));

const page = () => LearnPage({ params: Promise.resolve({ id: 'c1' }), searchParams: Promise.resolve({}) });

describe('/courses/[id]/learn', () => {
  beforeEach(() => { mocks.access = { canUpdate: false, canViewAsEditor: false }; mocks.roles = []; });

  it('quien no ve el contenido vuelve a la ficha', async () => {
    await expect(page()).rejects.toThrow('NEXT_REDIRECT:/courses/c1');
  });

  it('el matriculado entra al aula', async () => {
    mocks.roles = ['student'];
    expect(await page()).toMatchObject({ props: { courseId: 'c1', courseTitle: 'Matemática' } });
  });

  it('en un curso de solo lectura quien edita sin matrícula sigue entrando al aula (canUpdate rebajado, canViewAsEditor no)', async () => {
    mocks.access = { canUpdate: false, canViewAsEditor: true };
    expect(await page()).toMatchObject({ props: { courseId: 'c1' } });
  });
});
