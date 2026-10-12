import { renderWithProviders as render, screen } from '@/test/render';
import type { ActivityDto } from '@/lib/community/types';
import { activity } from '../../fixtures';
import ActivityPage from './page';
import ActivityTopicPage from './[topicId]/page';

vi.mock('server-only', () => ({}));
const m = vi.hoisted(() => ({ result: null as unknown, serverApiOrNull: vi.fn() }));
vi.mock('next/navigation', () => ({ redirect: (u: string) => { throw new Error(`NEXT_REDIRECT:${u}`); }, notFound: () => { throw new Error('NEXT_NOT_FOUND'); } }));
vi.mock('@/lib/auth/server', () => ({
  requireSession: async () => ({ access: 'tok' }),
  serverApiOrNull: (...a: unknown[]) => m.serverApiOrNull(...a),
}));
vi.mock('./lazy', () => ({ LazyActivity: ({ initialActivity }: { initialActivity: ActivityDto }) => <p>vista:{initialActivity.title}</p> }));
vi.mock('./[topicId]/lazy', () => ({ LazyActivityTopic: ({ topicId, initialActivity }: { topicId: string; initialActivity: ActivityDto }) => <p>tema:{topicId}:{initialActivity.spaceId}</p> }));

beforeEach(() => { m.serverApiOrNull.mockReset(); });

describe('activity pages', () => {
  it('resolves the item to its activity on the server', async () => {
    m.serverApiOrNull.mockResolvedValue(activity());
    render(await ActivityPage({ params: Promise.resolve({ id: 'c1', itemId: 'i1' }) }));
    expect(m.serverApiOrNull).toHaveBeenCalledWith('/api/tenant/courses/c1/forum/activities/by-item/i1', 'tok');
    expect(screen.getByText('vista:Debate del tema 1')).toBeInTheDocument();
  });

  it('unpublishedActivityIs404PageForStudent', async () => {
    m.serverApiOrNull.mockResolvedValue(null);
    await expect(ActivityPage({ params: Promise.resolve({ id: 'c1', itemId: 'i1' }) })).rejects.toThrow('NEXT_NOT_FOUND');
    await expect(ActivityTopicPage({ params: Promise.resolve({ id: 'c1', itemId: 'i1', topicId: 't1' }) })).rejects.toThrow('NEXT_NOT_FOUND');
  });

  it('passes the activity to the topic page', async () => {
    m.serverApiOrNull.mockResolvedValue(activity());
    render(await ActivityTopicPage({ params: Promise.resolve({ id: 'c1', itemId: 'i1', topicId: 't1' }) }));
    expect(screen.getByText('tema:t1:s9')).toBeInTheDocument();
  });
});
