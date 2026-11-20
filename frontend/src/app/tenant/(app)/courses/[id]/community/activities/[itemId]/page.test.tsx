import { renderWithProviders as render, screen, within } from '@/test/render';
import type { ActivityDto } from '@/lib/community/types';
import { activity } from '../../fixtures';
import ActivityPage from './page';
import ActivityTopicPage from './[topicId]/page';

vi.mock('server-only', () => ({}));
const m = vi.hoisted(() => ({ result: null as unknown, serverApiOrNull: vi.fn() }));
vi.mock('next/navigation', () => ({ redirect: (u: string) => { throw new Error(`NEXT_REDIRECT:${u}`); }, notFound: () => { throw new Error('NEXT_NOT_FOUND'); } }));
vi.mock('@/lib/auth/server', () => ({
  requireSession: async (_path: string, load: (access: string) => Promise<unknown>) => ({ access: 'tok', data: await load('tok') }),
  serverApiOrNull: (...a: unknown[]) => m.serverApiOrNull(...a),
}));
vi.mock('./lazy', () => ({ LazyActivity: ({ initialActivity, canEdit, viewAsEditor }: { initialActivity: ActivityDto; canEdit: boolean; viewAsEditor: boolean }) => <p>vista:{initialActivity.title}:{String(canEdit)}:{String(viewAsEditor)}</p> }));
vi.mock('./[topicId]/lazy', () => ({ LazyActivityTopic: ({ topicId, initialActivity }: { topicId: string; initialActivity: ActivityDto }) => <p>tema:{topicId}:{initialActivity.spaceId}</p> }));

beforeEach(() => { m.serverApiOrNull.mockReset(); });

describe('activity pages', () => {
  it('resolves the item to its activity on the server', async () => {
    m.serverApiOrNull.mockImplementation(async (url: string) => (url.endsWith('/access') ? { canUpdate: true, canViewAsEditor: true } : activity()));
    render(await ActivityPage({ params: Promise.resolve({ id: 'c1', itemId: 'i1' }) }));
    expect(m.serverApiOrNull).toHaveBeenCalledWith('/api/tenant/courses/c1/forum/activities/by-item/i1', 'tok');
    expect(m.serverApiOrNull).toHaveBeenCalledWith('/api/tenant/courses/c1/access', 'tok');
    // «Editar» sigue a course:update (el acceso del curso), no a moderar el foro.
    expect(screen.getByText('vista:Debate del tema 1:true:true')).toBeInTheDocument();
  });

  it('en un curso de solo lectura pasa el permiso real de editor para las lecturas (canUpdate rebajado, canViewAsEditor no)', async () => {
    m.serverApiOrNull.mockImplementation(async (url: string) => (url.endsWith('/access') ? { canUpdate: false, canViewAsEditor: true, readOnly: true } : activity()));
    render(await ActivityPage({ params: Promise.resolve({ id: 'c1', itemId: 'i1' }) }));
    expect(screen.getByText('vista:Debate del tema 1:false:true')).toBeInTheDocument();
  });

  it('unpublishedActivityIs404PageForStudent', async () => {
    m.serverApiOrNull.mockResolvedValue(null);
    await expect(ActivityPage({ params: Promise.resolve({ id: 'c1', itemId: 'i1' }) })).rejects.toThrow('NEXT_NOT_FOUND');
    await expect(ActivityTopicPage({ params: Promise.resolve({ id: 'c1', itemId: 'i1', topicId: 't1' }) })).rejects.toThrow('NEXT_NOT_FOUND');
  });

  const byUrl = (canUpdate: boolean) => async (url: string) => {
    if (url.endsWith('/access')) return { canUpdate };
    if (url === '/api/tenant/courses/c1') return { id: 'c1', shortName: 'MAT-1', fullName: 'Matemáticas' };
    return activity();
  };
  const crumbs = () => screen.getByRole('navigation', { name: 'Ruta de navegación' });

  it('a student gets a way back to the course and to the classroom at this item', async () => {
    m.serverApiOrNull.mockImplementation(byUrl(false));
    render(await ActivityPage({ params: Promise.resolve({ id: 'c1', itemId: 'i1' }) }));
    expect(within(crumbs()).getByRole('link', { name: 'Cursos' })).toHaveAttribute('href', '/courses');
    expect(within(crumbs()).getByRole('link', { name: 'MAT-1' })).toHaveAttribute('href', '/courses/c1');
    expect(within(crumbs()).getByRole('link', { name: 'Aula' })).toHaveAttribute('href', '/courses/c1/learn?item=i1');
    expect(within(crumbs()).getByText('Debate del tema 1')).toHaveAttribute('aria-current', 'page');
  });

  it('whoever edits the course goes back to its page (no classroom crumb)', async () => {
    m.serverApiOrNull.mockImplementation(byUrl(true));
    render(await ActivityPage({ params: Promise.resolve({ id: 'c1', itemId: 'i1' }) }));
    expect(within(crumbs()).queryByRole('link', { name: 'Aula' })).toBeNull();
    expect(within(crumbs()).getByRole('link', { name: 'MAT-1' })).toHaveAttribute('href', '/courses/c1');
  });

  it('a topic of the activity links back to the activity', async () => {
    m.serverApiOrNull.mockImplementation(byUrl(false));
    render(await ActivityTopicPage({ params: Promise.resolve({ id: 'c1', itemId: 'i1', topicId: 't1' }) }));
    expect(within(crumbs()).getByRole('link', { name: 'Debate del tema 1' })).toHaveAttribute('href', '/courses/c1/community/activities/i1');
  });

  it('passes the activity to the topic page', async () => {
    m.serverApiOrNull.mockResolvedValue(activity());
    render(await ActivityTopicPage({ params: Promise.resolve({ id: 'c1', itemId: 'i1', topicId: 't1' }) }));
    expect(screen.getByText('tema:t1:s9')).toBeInTheDocument();
  });
});
