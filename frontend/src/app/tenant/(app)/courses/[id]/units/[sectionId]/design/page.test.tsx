// @vitest-environment node
import type { CourseMaterialDto } from '@/lib/api/types';
import type { DesignDraft } from '@/lib/designer/types';
import { material, section } from '../../fixtures';
import DesignPage from './page';

vi.mock('server-only', () => ({}));

const mocks = vi.hoisted(() => ({
  requireSession: vi.fn(),
  state: { designer: { enabled: true } as { enabled: boolean } | 'fail', canUpdate: true, paths: [] as string[], material: null as CourseMaterialDto | null, draft: null as DesignDraft | null },
}));
vi.mock('next/navigation', () => ({
  notFound: () => { throw new Error('NEXT_NOT_FOUND'); },
  redirect: (u: string) => { throw new Error(`NEXT_REDIRECT:${u}`); },
}));
vi.mock('@/lib/auth/server', () => ({
  requireSession: mocks.requireSession,
  // Minimal version of the real helper: a null primary is a 404 and the rest is awaited in parallel.
  loadWithPrimary: async (primary: Promise<unknown>, rest: Promise<unknown>[]) => { const p = await primary; if (p == null) throw new Error('NEXT_NOT_FOUND'); return [p, ...(await Promise.all(rest))]; },
  serverApiOrNull: async () => ({ id: 'c1', shortName: 'MAT', fullName: 'Matemática' }),
  serverApi: async (path: string) => {
    mocks.state.paths.push(path);
    if (path.endsWith('/access')) return { canUpdate: mocks.state.canUpdate, canViewAsEditor: mocks.state.canUpdate };
    if (path === '/api/tenant/designer/availability') {
      if (mocks.state.designer === 'fail') throw new Error('availability down');
      return mocks.state.designer;
    }
    if (path.includes('/material')) return mocks.state.material;
    if (path.endsWith('/design')) return mocks.state.draft;
    return [];
  },
}));
vi.mock('./designer-view', () => ({ DesignerView: () => null }));

const units = material([section('s1', 'Sección 1', 0, []), section('s2', 'Funciones lineales', 1, [])]);

const brief = (over: Partial<DesignDraft['brief']> = {}): DesignDraft['brief'] => ({
  objective: 'Que resuelvan problemas con funciones lineales', durationWeeks: 2, level: '', language: 'es', tone: 'WARM', blocks: ['RESOURCES'], ...over,
});
const draft = (over: Partial<DesignDraft> = {}): DesignDraft => ({
  sectionId: 's2', courseId: 'c1', saved: false, brief: brief(), sources: [], levelSuggestions: [], ai: 'READY', updatedAt: null, ...over,
});

const page = (sectionId = 's2', sp: Record<string, string> = {}) =>
  DesignPage({ params: Promise.resolve({ id: 'c1', sectionId }), searchParams: Promise.resolve(sp) });
const props = async (sectionId?: string, sp?: Record<string, string>) => ((await page(sectionId, sp)) as { props: Record<string, unknown> }).props;

describe('/courses/[id]/units/[sectionId]/design', () => {
  beforeEach(() => {
    Object.assign(mocks.state, { designer: { enabled: true }, canUpdate: true, paths: [], material: units, draft: draft() });
    mocks.requireSession.mockReset();
    mocks.requireSession.mockImplementation(async (_path: string, load: (t: string) => Promise<unknown>) => ({ me: { id: 'u1' }, access: 'tok', data: await load('tok') }));
  });

  it('notFoundWhenSwitchIsOff', async () => {
    mocks.state.designer = { enabled: false };
    await expect(page()).rejects.toThrow('NEXT_NOT_FOUND');
    // The draft is not even requested when the designer is off.
    expect(mocks.state.paths.some((p) => p.endsWith('/design'))).toBe(false);
  });

  it('notFoundWhenAvailabilityFails', async () => {
    mocks.state.designer = 'fail';
    await expect(page()).rejects.toThrow('NEXT_NOT_FOUND');
  });

  it('notFoundWhenUnitDoesNotExist', async () => {
    await expect(page('nope')).rejects.toThrow('NEXT_NOT_FOUND');
    expect(mocks.state.paths.some((p) => p.endsWith('/design'))).toBe(false);
  });

  it('redirectsToTheUnitWithoutUpdatePermission', async () => {
    mocks.state.canUpdate = false;
    await expect(page()).rejects.toThrow('NEXT_REDIRECT:/courses/c1/units/s2');
    expect(mocks.state.paths.some((p) => p.endsWith('/design'))).toBe(false);
  });

  it('opensDescribeByDefault', async () => {
    const result = await props();
    expect(mocks.requireSession.mock.calls[0]?.[0]).toBe('/courses/c1/units/s2/design');
    expect(result).toMatchObject({ courseId: 'c1', course: { shortName: 'MAT' }, unit: { id: 's2', title: 'Funciones lineales', position: 1 }, step: 'describe', draft: mocks.state.draft });
    expect(mocks.state.paths).toContain('/api/tenant/courses/c1/material');
    expect(mocks.state.paths).toContain('/api/tenant/sections/s2/design');
  });

  it('stepPlanByHandWithoutSavedDraftFallsBackToDescribe', async () => {
    mocks.state.draft = draft({ saved: false });
    expect(await props('s2', { step: 'plan' })).toMatchObject({ step: 'describe' });
  });

  it('stepPlanByHandWithSavedButInvalidDraftFallsBackToDescribe', async () => {
    mocks.state.draft = draft({ saved: true, brief: brief({ objective: 'corto' }) });
    expect(await props('s2', { step: 'plan' })).toMatchObject({ step: 'describe' });
    mocks.state.draft = draft({ saved: true, brief: brief({ blocks: [] }) });
    expect(await props('s2', { step: 'plan' })).toMatchObject({ step: 'describe' });
  });

  it('stepPlanWithSavedValidDraftOpensPlan', async () => {
    mocks.state.draft = draft({ saved: true });
    expect(await props('s2', { step: 'plan' })).toMatchObject({ step: 'plan' });
    // Without the param, a saved valid draft still opens Describe.
    expect(await props('s2')).toMatchObject({ step: 'describe' });
  });
});
