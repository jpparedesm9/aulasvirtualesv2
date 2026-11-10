import type { PostView } from '@/lib/community/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { post } from '../fixtures';
import { DataSaverProvider } from '@/components/app/data-saver';
import { PostItem, type PostCaps } from './post-item';

const caps = (over: Partial<PostCaps> = {}): PostCaps => ({ canReact: true, canReply: true, canModerate: false, canAccept: false, ...over });
const reply = (over: Partial<PostView> = {}) => post({ id: 'r1', parentId: 'p0', depth: 1, author: { id: 'u2', name: 'Luis Gómez' }, body: 'Una respuesta', ...over });
const renderPost = (p: PostView, c: PostCaps) => render(<PostItem courseId="c1" topicId="t1" spaceId="s9" post={p} caps={c} />);

let calls: { url: string; method: string; body?: unknown }[];
beforeEach(() => {
  vi.restoreAllMocks();
  calls = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    calls.push({ url: String(input), method: init?.method ?? 'GET', body: init?.body ? JSON.parse(String(init.body)) : undefined });
    return init?.method === 'DELETE' ? new Response(null, { status: 204 }) : Response.json(reply({ accepted: true }));
  });
});

describe('PostItem — accepted answer', () => {
  it('acceptButtonOnlyForTopicAuthorOrModerator', () => {
    const { unmount } = renderPost(reply(), caps({ canAccept: false }));
    expect(screen.queryByRole('button', { name: /aceptada/ })).not.toBeInTheDocument();
    unmount();
    renderPost(reply(), caps({ canAccept: true }));
    expect(screen.getByRole('button', { name: 'Marcar como aceptada' })).toBeInTheDocument();
  });

  it('never offers accepting on the root, on a hidden reply or on a deleted one', () => {
    const { unmount } = renderPost(post(), caps({ canAccept: true }));
    expect(screen.queryByRole('button', { name: /aceptada/ })).not.toBeInTheDocument();
    unmount();
    const hidden = renderPost(reply({ hidden: true }), caps({ canAccept: true, canModerate: true }));
    expect(screen.queryByRole('button', { name: 'Marcar como aceptada' })).not.toBeInTheDocument();
    hidden.unmount();
    renderPost(reply({ deleted: true, body: null, author: null }), caps({ canAccept: true }));
    expect(screen.queryByRole('button', { name: 'Marcar como aceptada' })).not.toBeInTheDocument();
  });

  it('marks the reply as accepted with PUT {postId}', async () => {
    renderPost(reply(), caps({ canAccept: true }));
    await userEvent.click(screen.getByRole('button', { name: 'Marcar como aceptada' }));
    await waitFor(() => expect(calls[0]).toMatchObject({ method: 'PUT', url: '/bff/tenant/courses/c1/forum/spaces/s9/topics/t1/accepted', body: { postId: 'r1' } }));
  });

  it('acceptedAnswerHighlightedWithBadgeAndAnchor: the badge is text, the card is highlighted and anchored, and the author can remove it', async () => {
    renderPost(reply({ accepted: true }), caps({ canAccept: true }));
    const card = screen.getByText('Una respuesta').closest('article') as HTMLElement;
    expect(card).toHaveAttribute('id', 'post-r1');
    expect(card).toHaveAttribute('data-accepted', 'true');
    expect(card).toHaveTextContent('Respuesta aceptada');
    expect(screen.queryByRole('button', { name: 'Marcar como aceptada' })).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Quitar respuesta aceptada' }));
    await waitFor(() => expect(calls[0]).toMatchObject({ method: 'DELETE', url: '/bff/tenant/courses/c1/forum/spaces/s9/topics/t1/accepted' }));
  });

  it('shows the badge to everyone but the controls only with the capability', () => {
    renderPost(reply({ accepted: true }), caps());
    expect(screen.getByText('Respuesta aceptada')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Quitar respuesta aceptada' })).not.toBeInTheDocument();
  });

  it('reports a failure with the mapped message and has no a11y violations', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(JSON.stringify({ type: 'about:blank', title: 'x', status: 409, code: 'FORUM_POLICY' }), { status: 409, headers: { 'content-type': 'application/problem+json' } }));
    const { container } = renderPost(reply({ accepted: true }), caps({ canAccept: true }));
    await userEvent.click(screen.getByRole('button', { name: 'Quitar respuesta aceptada' }));
    expect(await screen.findByText(/Las reglas de este foro no permiten esa acción/)).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });
});

describe('PostItem con ahorro de datos', () => {
  const withImage = () => post({ attachments: [{ assetId: 'as1', filename: 'foto.png', contentType: 'image/png', sizeBytes: 2048, url: 'https://files.test/foto.png' }] });
  it('con ahorro de datos el adjunto de imagen espera a «Ver imagen»', async () => {
    const { container } = render(<DataSaverProvider initial={{ pref: 'on', active: true }}><PostItem courseId="c1" topicId="t1" spaceId="s9" post={withImage()} caps={caps()} /></DataSaverProvider>);
    expect(container.querySelector('img')).toBeNull();
    expect(screen.getByText('foto.png')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Ver imagen' }));
    expect(container.querySelector('img')).toHaveAttribute('src', 'https://files.test/foto.png');
  });
  it('sin ahorro de datos la imagen se pinta directamente', () => {
    const { container } = renderPost(withImage(), caps());
    expect(container.querySelector('img')).toHaveAttribute('src', 'https://files.test/foto.png');
    expect(screen.queryByRole('button', { name: 'Ver imagen' })).toBeNull();
  });
});
