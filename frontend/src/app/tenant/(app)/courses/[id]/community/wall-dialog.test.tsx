import type { PostView, TopicSummary, TopicView as TopicViewData } from '@/lib/community/types';
import { fireEvent } from '@testing-library/react';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { post, space, topic, topicView } from './fixtures';
import { Wall } from './wall';

let items: TopicSummary[];
let thread: TopicViewData;
let calls: { url: string; method: string; body?: unknown }[];

const root = (over: Partial<PostView> = {}) => post({ id: 'p0', body: 'Cuerpo de la raíz', ...over });
const reply = (id: string) => post({ id, parentId: 'p0', depth: 1, author: { id: 'u2', name: 'Luis Gómez' }, body: `Comentario ${id}` });

beforeEach(() => {
  vi.restoreAllMocks();
  window.history.replaceState(null, '', '/courses/c1/community');
  calls = [];
  items = [topic({ id: 't1', title: 'Otro TP Asia' }), topic({ id: 't2', title: 'Short Asia' })];
  thread = topicView([root(), reply('r1')], { topic: topic({ id: 't1', title: 'Otro TP Asia', replyCount: 1 }) });
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input); const method = init?.method ?? 'GET';
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (method === 'POST' && url.endsWith('/topics/t1/posts')) return Response.json({ id: 'new' }, { status: 201 });
    const id = /\/forum\/topics\/(t\d)(\?|$)/.exec(url)?.[1];
    if (id) return Response.json({ ...thread, topic: { ...thread.topic, id, title: items.find((i) => i.id === id)?.title ?? null } });
    if (url.includes('/forum/topics')) return Response.json({ items, nextCursor: null });
    if (url.endsWith('/auth/me')) return Response.json({ id: 'u1', kind: 'USER', email: 'a@b.c', displayName: 'Ana Pérez', locale: 'es', roles: [], capabilities: [], entitlement: null });
    return Response.json(space());
  });
});

const renderWall = () => render(<Wall courseId="c1" initialSpace={space()} />);

describe('Wall: the topic opens in a dialog', () => {
  it('clicking a card opens the topic over the wall, with its comments and the comment box', async () => {
    renderWall();
    await userEvent.click(await screen.findByRole('link', { name: 'Otro TP Asia' }));
    const dialog = await screen.findByRole('dialog', { name: 'Otro TP Asia' });
    expect(await within(dialog).findByText('Cuerpo de la raíz')).toBeInTheDocument();
    expect(within(dialog).getByText('Comentario r1')).toBeInTheDocument();
    expect(within(dialog).getByText('1 comentario')).toBeInTheDocument();
    expect(await within(dialog).findByRole('textbox', { name: 'Responder' })).toHaveAttribute('placeholder', 'Escribe un comentario…');
    // No hay barra de Markdown ni «Volver».
    expect(within(dialog).queryByRole('tab')).not.toBeInTheDocument();
    expect(within(dialog).queryByRole('link', { name: /Volver/ })).not.toBeInTheDocument();
    // La lista sigue detrás y la dirección se puede compartir.
    expect(window.location.search).toBe('?tema=t1');
  });

  it('clicking the card body (not the title) opens it too', async () => {
    renderWall();
    const card = (await screen.findByRole('link', { name: 'Short Asia' })).closest('li') as HTMLElement;
    await userEvent.click(within(card).getByText('Hola a todos'));
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
    expect(window.location.search).toBe('?tema=t2');
  });

  it('a modified click keeps the link behaviour (new tab) and does not open the dialog', async () => {
    renderWall();
    const link = await screen.findByRole('link', { name: 'Otro TP Asia' });
    expect(link).toHaveAttribute('href', '/courses/c1/community/t1');
    fireEvent.click(link, { ctrlKey: true });
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('the close button, Escape and the browser back button close it and restore the address', async () => {
    renderWall();
    await userEvent.click(await screen.findByRole('link', { name: 'Otro TP Asia' }));
    await screen.findByRole('dialog');
    await userEvent.click(screen.getByRole('button', { name: 'Cerrar tema abierto' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    await waitFor(() => expect(window.location.search).toBe(''));

    await userEvent.click(screen.getByRole('link', { name: 'Short Asia' }));
    await screen.findByRole('dialog');
    await userEvent.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

    await userEvent.click(screen.getByRole('link', { name: 'Otro TP Asia' }));
    await screen.findByRole('dialog');
    window.history.back();
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(window.location.search).toBe('');
  });

  it('comments from the dialog post to the topic', async () => {
    renderWall();
    await userEvent.click(await screen.findByRole('link', { name: 'Otro TP Asia' }));
    const dialog = await screen.findByRole('dialog');
    const box = await within(dialog).findByRole('textbox', { name: 'Responder' });
    await userEvent.type(box, 'comentario de prueba');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Comentar' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'POST' && c.url.endsWith('/topics/t1/posts'))?.body).toEqual({ parentId: 'p0', body: 'comentario de prueba', attachmentIds: [] }));
  });

  it('has no axe violations with the dialog open', async () => {
    renderWall();
    await userEvent.click(await screen.findByRole('link', { name: 'Otro TP Asia' }));
    const dialog = await screen.findByRole('dialog');
    await within(dialog).findByText('Cuerpo de la raíz');
    await expectNoA11yViolations(document.body);
  });
});
