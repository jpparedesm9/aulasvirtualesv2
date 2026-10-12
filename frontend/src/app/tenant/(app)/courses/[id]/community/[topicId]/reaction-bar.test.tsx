import { useTopicThread } from '@/lib/community/hooks';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { post, topicView } from '../fixtures';
import { ReactionBar } from './reaction-bar';

let calls: { url: string; method: string }[];
let reactionResponse: () => Promise<Response>;
let initial = post({ reactions: { counts: { LIKE: 2 }, mine: null } });

/** Lee el mensaje del caché del tema (como lo hace el hilo) para ver la vista optimista. */
function Harness({ disabled = false }: { disabled?: boolean }) {
  const thread = useTopicThread('c1', 't1');
  const p = thread.data?.pages[0]?.posts[0];
  return p ? <ReactionBar courseId="c1" topicId="t1" post={p} disabled={disabled} /> : null;
}

beforeEach(() => {
  vi.restoreAllMocks();
  calls = [];
  initial = post({ reactions: { counts: { LIKE: 2 }, mine: null } });
  reactionResponse = async () => new Response(null, { status: 204 });
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input); const method = init?.method ?? 'GET';
    calls.push({ url, method });
    if (url.endsWith('/reaction')) return reactionResponse();
    return Response.json(topicView([initial]));
  });
});

const btn = (name: RegExp) => screen.findByRole('button', { name });

describe('ReactionBar', () => {
  it('reactionButtonsAreTogglesWithAriaPressed', async () => {
    initial = post({ reactions: { counts: { LIKE: 2, HELPED: 1 }, mine: 'HELPED' } });
    render(<Harness />);
    const like = await btn(/Me gusta/); const helped = await btn(/Me ayudó/); const celebrate = await btn(/Felicitaciones/);
    expect(like).toHaveAttribute('aria-pressed', 'false');
    expect(helped).toHaveAttribute('aria-pressed', 'true');
    expect(celebrate).toHaveAttribute('aria-pressed', 'false');
    expect(like).toHaveTextContent('2');
    expect(helped).toHaveTextContent('1');
  });

  it('tapping an unpressed reaction PUTs it optimistically, tapping it again DELETEs it', async () => {
    render(<Harness />);
    const like = await btn(/Me gusta/);
    initial = post({ reactions: { counts: { LIKE: 3 }, mine: 'LIKE' } }); // lo que el servidor devolverá tras reaccionar
    await userEvent.click(like);
    await waitFor(() => expect(calls.some((c) => c.method === 'PUT' && c.url.endsWith('/posts/p0/reaction'))).toBe(true));
    await waitFor(() => expect(screen.getByRole('button', { name: /Me gusta/ })).toHaveAttribute('aria-pressed', 'true'));
    expect(screen.getByRole('button', { name: /Me gusta/ })).toHaveTextContent('3');
    await userEvent.click(screen.getByRole('button', { name: /Me gusta/ }));
    await waitFor(() => expect(calls.some((c) => c.method === 'DELETE')).toBe(true));
  });

  it('reactionRevertsWhenServerFails', async () => {
    reactionResponse = async () => new Response(JSON.stringify({ type: 'about:blank', title: 'x', status: 500, code: 'INTERNAL' }), { status: 500, headers: { 'content-type': 'application/problem+json' } });
    render(<Harness />);
    await userEvent.click(await btn(/Me gusta/));
    await waitFor(() => expect(calls.some((c) => c.method === 'PUT')).toBe(true));
    await waitFor(() => expect(screen.getByRole('button', { name: /Me gusta/ })).toHaveAttribute('aria-pressed', 'false'));
    expect(screen.getByRole('button', { name: /Me gusta/ })).toHaveTextContent('2');
    expect(await screen.findByText(/No se pudo completar la acción/)).toBeInTheDocument();
  });

  it('twoRapidTapsOnSameReactionSendConsistentRequests', async () => {
    let release!: () => void;
    const first = new Promise<void>((r) => { release = r; });
    let n = 0;
    reactionResponse = async () => { n += 1; if (n === 1) await first; return new Response(null, { status: 204 }); };
    render(<Harness />);
    const like = await btn(/Me gusta/);
    await userEvent.click(like);
    await userEvent.click(like);
    expect(screen.getByRole('button', { name: /Me gusta/ })).toHaveAttribute('aria-pressed', 'false');
    release();
    await waitFor(() => expect(calls.filter((c) => c.url.endsWith('/reaction')).map((c) => c.method)).toEqual(['PUT', 'DELETE']));
    await waitFor(() => expect(screen.getByRole('button', { name: /Me gusta/ })).toHaveAttribute('aria-pressed', 'false'));
  });

  it('is disabled in read-only spaces', async () => {
    render(<Harness disabled />);
    for (const name of [/Me gusta/, /Me ayudó/, /Felicitaciones/]) expect(await btn(name)).toBeDisabled();
  });
});
