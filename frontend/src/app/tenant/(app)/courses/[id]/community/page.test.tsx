// @vitest-environment node
import CommunityPage from './page';

vi.mock('server-only', () => ({}));
vi.mock('next/navigation', () => ({ redirect: (u: string) => { throw new Error(`NEXT_REDIRECT:${u}`); } }));

const page = (search: Record<string, string | string[] | undefined> = {}) => CommunityPage({ params: Promise.resolve({ id: 'c 1' }), searchParams: Promise.resolve(search) });

describe('/courses/[id]/community', () => {
  it('redirects to the Comunidad tab of the course page', async () => {
    await expect(page()).rejects.toThrow('NEXT_REDIRECT:/courses/c%201?tab=community');
  });

  it('keeps the open topic (?tema=) in the redirect', async () => {
    await expect(page({ tema: 't1' })).rejects.toThrow('NEXT_REDIRECT:/courses/c%201?tab=community&tema=t1');
  });
});
