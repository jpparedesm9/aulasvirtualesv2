import { useRouter } from 'next/navigation';
import type { PostView, SpaceInfo, TopicView as TopicViewData } from '@/lib/community/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { post, space, topic, topicView } from '../fixtures';
import { TopicView } from './topic-view';

let current: SpaceInfo;
let data: TopicViewData;
let more: TopicViewData;
let me = 'u1';
let calls: { url: string; method: string; body?: unknown }[];

const root = (over: Partial<PostView> = {}) => post({ id: 'p0', body: 'Cuerpo de la raíz', ...over });
const reply = (id: string, over: Partial<PostView> = {}) => post({ id, parentId: 'p0', depth: 1, author: { id: 'u2', name: 'Luis Gómez' }, body: `Respuesta ${id}`, ...over });
const nested = (id: string, parentId: string, over: Partial<PostView> = {}) => post({ id, parentId, depth: 2, author: { id: 'u3', name: 'Marta Ruiz' }, body: `Anidada ${id}`, ...over });

beforeEach(() => {
  vi.restoreAllMocks();
  me = 'u1'; calls = []; current = space(); data = topicView([root()]); more = topicView([]);
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input); const method = init?.method ?? 'GET';
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (method === 'GET' && /\/forum\/(spaces\/s9\/)?topics\/t1(\?|$)/.test(url)) return Response.json(url.includes('cursor=') ? more : data);
    if (method === 'GET' && /\/forum\/(spaces\/s9\/)?space$/.test(url)) return Response.json(current);
    if (method === 'GET' && url.endsWith('/auth/me')) return Response.json({ id: me, kind: 'USER', email: 'a@b.c', displayName: 'Yo', locale: 'es', roles: [], capabilities: [], entitlement: null });
    if (method === 'PUT' && url.endsWith('/posts/e1')) return Response.json(post());
    if (method === 'DELETE' || url.endsWith('/report') || url.endsWith('/reaction')) return new Response(null, { status: 204 });
    return Response.json(topic());
  });
});

const renderView = () => render(<TopicView courseId="c1" topicId="t1" initialSpace={current} />);
const article = (text: string) => screen.getByText(text).closest('article') as HTMLElement;

describe('TopicView', () => {
  it('repliesNestTwoLevelsAndSecondLevelHasNoReplyButton', async () => {
    data = topicView([root(), reply('r1'), nested('n1', 'r1'), reply('r2')]);
    renderView();
    const level1 = (await screen.findByText('Respuesta r1')).closest('li') as HTMLElement;
    // El de nivel 2 cuelga del de nivel 1 (sangrado) y no del otro.
    expect(within(level1).getByText('Anidada n1')).toBeInTheDocument();
    expect(screen.getByText('Respuesta r2').closest('li')).not.toContainElement(screen.getByText('Anidada n1'));
    expect(within(article('Respuesta r1')).getByRole('button', { name: /^Responder a Luis Gómez/ })).toBeInTheDocument();
    expect(within(article('Anidada n1')).queryByRole('button', { name: /^Responder/ })).not.toBeInTheDocument();
    expect(within(article('Cuerpo de la raíz')).queryByRole('button', { name: /^Responder a/ })).not.toBeInTheDocument();
  });

  it('opens an inline reply box under a level-1 reply that posts to it', async () => {
    data = topicView([root(), reply('r1')]);
    renderView();
    await userEvent.click(await screen.findByRole('button', { name: /^Responder a Luis Gómez/ }));
    const boxes = await screen.findAllByRole('textbox', { name: 'Responder' });
    await userEvent.type(boxes[0]!, 'Hola');
    await userEvent.click(screen.getAllByRole('button', { name: 'Comentar' })[0]!);
    await waitFor(() => expect(calls.find((c) => c.method === 'POST' && c.url.endsWith('/topics/t1/posts'))?.body).toEqual({ parentId: 'r1', body: 'Hola', attachmentIds: [] }));
  });

  it('hiddenPostShowsTombstoneForStudents', async () => {
    data = topicView([root(), reply('r1', { hidden: true, body: null, author: null })]);
    renderView();
    expect(await screen.findByText('Mensaje retirado por moderación')).toBeInTheDocument();
    expect(screen.queryByText('Retirado')).not.toBeInTheDocument();
    const tomb = screen.getByText('Mensaje retirado por moderación').closest('article') as HTMLElement;
    expect(within(tomb).queryByRole('button', { name: /Me gusta/ })).not.toBeInTheDocument();
    expect(within(tomb).queryByRole('button', { name: 'Reportar' })).not.toBeInTheDocument();
  });

  it('moderatorSeesHiddenContentWithBadge', async () => {
    current = space({ canModerate: true });
    data = topicView([root(), reply('r1', { hidden: true })]);
    renderView();
    const a = (await screen.findByText('Respuesta r1')).closest('article') as HTMLElement;
    expect(within(a).getByText('Retirado')).toBeInTheDocument();
    expect(within(a).getByRole('button', { name: 'Mostrar de nuevo' })).toBeInTheDocument();
    expect(screen.queryByText('Mensaje retirado por moderación')).not.toBeInTheDocument();
  });

  it('shows the author their own hidden message with the badge and a note', async () => {
    data = topicView([root(), reply('r1', { hidden: true, canEdit: true })]);
    renderView();
    const a = (await screen.findByText('Respuesta r1')).closest('article') as HTMLElement;
    expect(within(a).getByText('Retirado')).toBeInTheDocument();
    expect(within(a).getByText('Solo tú y los moderadores ven este mensaje.')).toBeInTheDocument();
  });

  it('moderators hide a message and pin or close the topic', async () => {
    current = space({ canModerate: true });
    data = topicView([root(), reply('r1')]);
    renderView();
    await userEvent.click(within((await screen.findByText('Respuesta r1')).closest('article') as HTMLElement).getByRole('button', { name: 'Ocultar' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'POST' && c.url.endsWith('/posts/r1/hide'))).toBe(true));
    await userEvent.click(screen.getByRole('button', { name: 'Fijar' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'PUT' && c.url.endsWith('/topics/t1/pin'))).toBe(true));
    await userEvent.click(screen.getByRole('button', { name: 'Cerrar tema' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'PUT' && c.url.endsWith('/topics/t1/close'))).toBe(true));
  });

  it('students get no moderation buttons', async () => {
    data = topicView([root(), reply('r1')]);
    renderView();
    await screen.findByText('Respuesta r1');
    for (const name of ['Ocultar', 'Fijar', 'Cerrar tema']) expect(screen.queryByRole('button', { name })).not.toBeInTheDocument();
  });

  it('closedTopicDisablesReplyWithReason', async () => {
    data = topicView([root(), reply('r1')], { topic: topic({ closed: true }) });
    renderView();
    expect(await screen.findByText('Este tema está cerrado: no admite más respuestas.')).toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: 'Responder' })).toBeDisabled();
    expect(screen.queryByRole('button', { name: /^Responder a/ })).not.toBeInTheDocument();
  });

  it('read-only spaces disable replies and reactions with the reason', async () => {
    current = space({ writable: false });
    data = topicView([root(), reply('r1')]);
    renderView();
    expect(await screen.findByText('La comunidad está en modo solo lectura porque el curso terminó.')).toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: 'Responder' })).toBeDisabled();
    for (const b of screen.getAllByRole('button', { name: /Me gusta/ })) expect(b).toBeDisabled();
  });

  it('en un curso de solo lectura la caja de respuesta da el motivo del periodo', async () => {
    current = space({ writable: false, courseReadOnly: true });
    data = topicView([root(), reply('r1')]);
    renderView();
    expect(await screen.findByText('Periodo cerrado: este curso es de solo lectura')).toBeInTheDocument();
    expect(screen.queryByText('La comunidad está en modo solo lectura porque el curso terminó.')).toBeNull();
    expect(screen.getByRole('textbox', { name: 'Responder' })).toBeDisabled();
  });

  it('editAndDeleteOnlyOnOwnPosts', async () => {
    data = topicView([root(), reply('r1', { canEdit: true, canDelete: true }), reply('r2')]);
    renderView();
    await screen.findByText('Respuesta r1');
    expect(screen.getAllByRole('button', { name: 'Editar' })).toHaveLength(1);
    expect(screen.getAllByRole('button', { name: 'Eliminar' })).toHaveLength(1);
    expect(within(article('Respuesta r2')).queryByRole('button', { name: 'Editar' })).not.toBeInTheDocument();
    // Un moderador que puede borrar pero no editar: solo «Eliminar».
    expect(within(article('Respuesta r1')).getByRole('button', { name: 'Editar' })).toBeInTheDocument();
  });

  it('deleting asks for confirmation and then DELETEs the post', async () => {
    data = topicView([root(), reply('r1', { canEdit: true, canDelete: true })]);
    renderView();
    await userEvent.click(within((await screen.findByText('Respuesta r1')).closest('article') as HTMLElement).getByRole('button', { name: 'Eliminar' }));
    const dialog = await screen.findByRole('alertdialog');
    expect(calls.some((c) => c.method === 'DELETE')).toBe(false);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Eliminar' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'DELETE' && c.url.endsWith('/posts/r1'))).toBe(true));
    expect(useRouter().push).not.toHaveBeenCalled();
  });

  it('deleting the root navigates back to the wall', async () => {
    data = topicView([root({ canEdit: true, canDelete: true })]);
    renderView();
    await userEvent.click(within((await screen.findByText('Cuerpo de la raíz')).closest('article') as HTMLElement).getByRole('button', { name: 'Eliminar' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Eliminar' }));
    await waitFor(() => expect(useRouter().push).toHaveBeenCalledWith('/courses/c1/community'));
  });

  it('edits an own post with the editor and saves it', async () => {
    data = topicView([root(), reply('e1', { canEdit: true })]);
    renderView();
    await userEvent.click(within((await screen.findByText('Respuesta e1')).closest('article') as HTMLElement).getByRole('button', { name: 'Editar' }));
    const editor = await screen.findByRole('textbox', { name: 'Mensaje' });
    expect(editor).toHaveValue('Respuesta e1');
    await userEvent.clear(editor);
    await userEvent.type(editor, 'Texto corregido');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar cambios' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'PUT' && c.url.endsWith('/posts/e1'))?.body).toEqual({ body: 'Texto corregido' }));
  });

  it('opens the report dialog from Reportar and hides it for own or invisible posts', async () => {
    data = topicView([root(), reply('r1'), reply('r2', { canEdit: true })]);
    renderView();
    await screen.findByText('Respuesta r1');
    expect(within(article('Respuesta r2')).queryByRole('button', { name: 'Reportar' })).not.toBeInTheDocument();
    await userEvent.click(within(article('Respuesta r1')).getByRole('button', { name: 'Reportar' }));
    const dialog = await screen.findByRole('dialog', { name: 'Reportar mensaje' });
    await userEvent.type(within(dialog).getByLabelText(/^Motivo/), 'spam');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Enviar reporte' }));
    await waitFor(() => expect(calls.find((c) => c.url.endsWith('/posts/r1/report'))?.body).toEqual({ reason: 'spam' }));
  });

  it.each([
    ['a read-only space', { writable: false }],
    ['a user without the post capability', { canPost: false }],
  ])('offers no Reportar in %s (the server would refuse it)', async (_, over) => {
    current = space(over);
    data = topicView([root(), reply('r1')]);
    renderView();
    await screen.findByText('Respuesta r1');
    expect(screen.queryByRole('button', { name: 'Reportar' })).not.toBeInTheDocument();
  });

  it('deletedAuthorLabel', async () => {
    data = topicView([root({ author: null }), reply('r1')]);
    renderView();
    expect(await screen.findByText('Usuario eliminado')).toBeInTheDocument();
  });

  it('shows a marker for posts deleted by their author and keeps their replies', async () => {
    data = topicView([root(), reply('r1', { deleted: true, body: null }), nested('n1', 'r1')]);
    renderView();
    expect(await screen.findByText('Eliminado por su autor')).toBeInTheDocument();
    expect(screen.getByText('Anidada n1')).toBeInTheDocument();
  });

  it('shows a placeholder for a hidden topic without title', async () => {
    data = topicView([root({ hidden: true, body: null })], { topic: topic({ title: null, hidden: true }) });
    renderView();
    expect(await screen.findByRole('heading', { level: 1, name: 'Tema oculto' })).toBeInTheDocument();
  });

  it('imageAttachmentRendersAsImgWithAltAndOthersAsLinks', async () => {
    data = topicView([root({ attachments: [
      { assetId: 'a1', filename: 'foto.png', contentType: 'image/png', sizeBytes: 2048, url: 'https://cdn.example/foto.png' },
      { assetId: 'a2', filename: 'informe.pdf', contentType: 'application/pdf', sizeBytes: 2 * 1024 * 1024, url: 'https://cdn.example/informe.pdf' },
    ] })]);
    renderView();
    const img = await screen.findByRole('img', { name: 'foto.png' });
    expect(img).toHaveAttribute('src', 'https://cdn.example/foto.png');
    expect(img).toHaveAttribute('loading', 'lazy');
    const link = screen.getByRole('link', { name: /informe\.pdf/ });
    expect(link).toHaveAttribute('href', 'https://cdn.example/informe.pdf');
    expect(link).toHaveTextContent('2.0 MB');
    expect(screen.queryByRole('img', { name: 'informe.pdf' })).not.toBeInTheDocument();
  });

  it('renders an attachment with an unsafe url as plain text, without link or image', async () => {
    data = topicView([root({ attachments: [
      { assetId: 'a1', filename: 'foto.png', contentType: 'image/png', sizeBytes: 10, url: 'javascript:alert(1)' },
      { assetId: 'a2', filename: 'informe.pdf', contentType: 'application/pdf', sizeBytes: 10, url: '//evil.example/x.pdf' },
    ] })]);
    renderView();
    expect(await screen.findByText('foto.png')).toBeInTheDocument();
    expect(screen.getByText('informe.pdf')).toBeInTheDocument();
    expect(screen.queryByRole('img', { name: 'foto.png' })).not.toBeInTheDocument();
    expect(screen.queryByRole('link', { name: /foto\.png|informe\.pdf/ })).not.toBeInTheDocument();
    expect(document.querySelector('[href^="javascript"], [src^="javascript"], [href^="//"]')).toBeNull();
  });

  it('still shows attachments served by the local development storage (http://localhost)', async () => {
    data = topicView([root({ attachments: [
      { assetId: 'a1', filename: 'foto.png', contentType: 'image/png', sizeBytes: 10, url: 'http://localhost:9000/bucket/foto.png' },
    ] })]);
    renderView();
    expect(await screen.findByRole('img', { name: 'foto.png' })).toHaveAttribute('src', 'http://localhost:9000/bucket/foto.png');
  });

  it('loadMoreRepliesFetchesNextPage', async () => {
    data = topicView([root(), reply('r1')], { nextCursor: 'C1' });
    more = topicView([reply('r2')], { nextCursor: null });
    renderView();
    await screen.findByText('Respuesta r1');
    expect(screen.queryByText('Respuesta r2')).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Ver más comentarios' }));
    expect(await screen.findByText('Respuesta r2')).toBeInTheDocument();
    expect(calls.some((c) => c.url.includes('cursor=C1'))).toBe(true);
    expect(screen.queryByRole('button', { name: 'Ver más comentarios' })).not.toBeInTheDocument();
  });

  it('shows a not-found message when the topic does not exist', async () => {
    (globalThis.fetch as ReturnType<typeof vi.fn>).mockImplementation(async () => new Response(JSON.stringify({ type: 'about:blank', title: 'x', status: 404, code: 'NOT_FOUND' }), { status: 404, headers: { 'content-type': 'application/problem+json' } }));
    renderView();
    expect(await screen.findByText('Este tema ya no existe o no tienes acceso.')).toBeInTheDocument();
  });

  it('keeps the thread, drafts and loaded replies when loading more fails', async () => {
    data = topicView([root(), reply('r1')], { nextCursor: 'C1' });
    renderView();
    await userEvent.click(await screen.findByRole('button', { name: /^Responder a Luis Gómez/ }));
    const draft = (await screen.findAllByRole('textbox', { name: 'Responder' }))[0]!;
    await userEvent.type(draft, 'borrador a medias');
    const base = (globalThis.fetch as ReturnType<typeof vi.fn>).getMockImplementation() as typeof fetch;
    (globalThis.fetch as ReturnType<typeof vi.fn>).mockImplementation(async (input: RequestInfo | URL, init?: RequestInit) =>
      String(input).includes('cursor=C1') ? new Response(JSON.stringify({ type: 'about:blank', title: 'x', status: 500, code: 'INTERNAL' }), { status: 500, headers: { 'content-type': 'application/problem+json' } }) : base(input, init));
    await userEvent.click(screen.getByRole('button', { name: 'Ver más comentarios' }));
    expect(await screen.findByText(/No se pudo actualizar la conversación/)).toBeInTheDocument();
    expect(screen.getByText('Respuesta r1')).toBeInTheDocument();
    expect(screen.getAllByRole('textbox', { name: 'Responder' })[0]).toHaveValue('borrador a medias');
  });

  it('keeps the thread when the refetch after a reaction fails', async () => {
    data = topicView([root(), reply('r1')]);
    renderView();
    await screen.findByText('Respuesta r1');
    let gets = 0;
    const base = (globalThis.fetch as ReturnType<typeof vi.fn>).getMockImplementation() as typeof fetch;
    (globalThis.fetch as ReturnType<typeof vi.fn>).mockImplementation(async (input: RequestInfo | URL, init?: RequestInit) => {
      if ((init?.method ?? 'GET') === 'GET' && /\/forum\/topics\/t1(\?|$)/.test(String(input))) { gets += 1; return new Response(JSON.stringify({ type: 'about:blank', title: 'x', status: 500, code: 'INTERNAL' }), { status: 500, headers: { 'content-type': 'application/problem+json' } }); }
      return base(input, init);
    });
    await userEvent.click(within(article('Respuesta r1')).getByRole('button', { name: /Me gusta/ }));
    expect(await screen.findByText(/No se pudo actualizar la conversación/)).toBeInTheDocument();
    expect(gets).toBeGreaterThan(0);
    expect(screen.getByText('Respuesta r1')).toBeInTheDocument();
  });

  it('topicViewHasNoAxeViolations', async () => {
    current = space({ canModerate: true });
    data = topicView([root({ attachments: [{ assetId: 'a1', filename: 'foto.png', contentType: 'image/png', sizeBytes: 10, url: 'https://cdn.example/foto.png' }] }),
      reply('r1', { canEdit: true, canDelete: true }), nested('n1', 'r1'), reply('r2', { hidden: true, body: null })]);
    const { container } = renderView();
    await screen.findByText('Anidada n1');
    await screen.findByRole('textbox', { name: 'Responder' });
    await expectNoA11yViolations(container);
  });

  describe('accepted answer', () => {
    const renderActivity = (acceptAnswers = true) => render(<TopicView courseId="c1" topicId="t1" spaceId="s9" initialSpace={current} acceptAnswers={acceptAnswers} />);
    beforeEach(() => {
      current = space({ spaceId: 's9', kind: 'ACTIVITY' });
      data = topicView([root(), reply('r1'), reply('r2')]);
    });
    const fetchUrl = (re: RegExp) => (fetch as unknown as { mock: { calls: unknown[][] } }).mock.calls.some(([u]) => re.test(String(u)));

    it('acceptButtonOnlyForTopicAuthorOrModerator: the topic author sees it', async () => {
      me = 'u1'; // autor de la raíz (Ana Pérez, u1)
      renderActivity();
      expect(await screen.findAllByRole('button', { name: 'Marcar como aceptada' })).toHaveLength(2);
    });

    it('acceptButtonOnlyForTopicAuthorOrModerator: another student does not, and nobody does without the option', async () => {
      me = 'u7';
      const { unmount } = renderActivity();
      await screen.findByText('Respuesta r1');
      await waitFor(() => expect(fetchUrl(/\/auth\/me$/)).toBe(true));
      expect(screen.queryByRole('button', { name: 'Marcar como aceptada' })).not.toBeInTheDocument();
      unmount();
      me = 'u1';
      renderActivity(false);
      await screen.findByText('Respuesta r1');
      expect(screen.queryByRole('button', { name: 'Marcar como aceptada' })).not.toBeInTheDocument();
    });

    it('acceptButtonOnlyForTopicAuthorOrModerator: a moderator sees it; a read-only space hides it', async () => {
      me = 'u7';
      current = space({ spaceId: 's9', kind: 'ACTIVITY', canModerate: true });
      const { unmount } = renderActivity();
      expect(await screen.findAllByRole('button', { name: 'Marcar como aceptada' })).toHaveLength(2);
      unmount();
      current = space({ spaceId: 's9', kind: 'ACTIVITY', canModerate: true, writable: false });
      renderActivity();
      await screen.findAllByText('Respuesta r1');
      expect(screen.queryByRole('button', { name: 'Marcar como aceptada' })).not.toBeInTheDocument();
    });

    it('acceptedAnswerHighlightedWithBadgeAndAnchor: a header link points to the accepted reply, which carries the badge', async () => {
      data = topicView([root(), reply('r1'), reply('r2', { accepted: true })], { topic: topic({ resolved: true }) });
      renderActivity();
      const link = await screen.findByRole('link', { name: /Ir a la respuesta aceptada/ });
      expect(link).toHaveAttribute('href', '#post-r2');
      expect(screen.getByText('Resuelto')).toBeInTheDocument();
      expect(article('Respuesta r2')).toHaveTextContent('Respuesta aceptada');
      expect(article('Respuesta r1')).not.toHaveTextContent('Respuesta aceptada');
    });

    it('does not link to an accepted reply that is not loaded yet, but still says the topic is resolved', async () => {
      data = topicView([root(), reply('r1')], { topic: topic({ resolved: true }), nextCursor: 'C' });
      renderActivity();
      await screen.findByText('Respuesta r1');
      expect(screen.getByText('Resuelto')).toBeInTheDocument();
      expect(screen.queryByRole('link', { name: /Ir a la respuesta aceptada/ })).not.toBeInTheDocument();
    });
  });
});
