import { renderWithProviders as render, screen } from '@/test/render';
import type { ActivityDto } from '@/lib/community/types';
import { activity } from '../../../fixtures';
import ParticipationPage from './page';

vi.mock('server-only', () => ({}));
const m = vi.hoisted(() => ({ serverApiOrNull: vi.fn(), requireSession: vi.fn() }));
vi.mock('next/navigation', () => ({ redirect: (u: string) => { throw new Error(`NEXT_REDIRECT:${u}`); }, notFound: () => { throw new Error('NEXT_NOT_FOUND'); } }));
vi.mock('@/lib/auth/server', () => ({
  requireSession: (...a: unknown[]) => m.requireSession(...a),
  serverApiOrNull: (...a: unknown[]) => m.serverApiOrNull(...a),
}));
vi.mock('./lazy', () => ({ LazyParticipation: ({ activity: a }: { activity: ActivityDto }) => <p>participacion:{a.spaceId}</p> }));

beforeEach(() => { m.serverApiOrNull.mockReset(); m.requireSession.mockReset(); m.requireSession.mockImplementation(async (_path: string, load: (access: string) => Promise<unknown>) => ({ access: 'tok', data: await load('tok') })); });

describe('participation page', () => {
  it('resolves the item on the server, requiring a session that returns here after login', async () => {
    m.serverApiOrNull.mockResolvedValue(activity());
    render(await ParticipationPage({ params: Promise.resolve({ id: 'c1', itemId: 'i1' }) }));
    expect(m.requireSession).toHaveBeenCalledWith('/courses/c1/community/activities/i1/participation', expect.any(Function));
    expect(m.serverApiOrNull).toHaveBeenCalledWith('/api/tenant/courses/c1/forum/activities/by-item/i1', 'tok');
    expect(screen.getByText('participacion:s9')).toBeInTheDocument();
  });

  it('is a 404 when the activity does not exist or the student cannot see it', async () => {
    m.serverApiOrNull.mockResolvedValue(null);
    await expect(ParticipationPage({ params: Promise.resolve({ id: 'c1', itemId: 'i1' }) })).rejects.toThrow('NEXT_NOT_FOUND');
  });
});
