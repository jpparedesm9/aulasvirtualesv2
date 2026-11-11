import { useRouter } from 'next/navigation';
import type { TopicSummary } from '@/lib/community/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { space, topic } from './fixtures';
import { Wall } from './wall';

let pages: Record<string, { items: TopicSummary[]; nextCursor: string | null }>;
let current = space();
let calls: { url: string; method: string }[];

beforeEach(() => {
  vi.restoreAllMocks();
  calls = [];
  current = space();
  pages = { ALL: { items: [topic({ id: 'p', title: 'Normas del curso', pinned: true }), topic({ id: 'u', title: 'Duda sin leer', unread: true }), topic({ id: 'r', title: 'Tema leído' })], nextCursor: null } };
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input); const method = init?.method ?? 'GET';
    calls.push({ url, method });
    if (method === 'PUT' && url.endsWith('/reopen')) return new Response(null, { status: 204 });
    if (url.includes('/auth/me')) return Response.json({ id: 'me', kind: 'USER', email: 'yo@x.test', displayName: 'Carla Soto', locale: 'es', roles: [], capabilities: [], entitlement: null });
    if (method === 'POST' && url.endsWith('/forum/topics')) return Response.json({ topic: { id: 'new1' }, posts: [], nextCursor: null }, { status: 201 });
    if (url.includes('/forum/topics')) {
      const cat = new URL(url, 'http://x').searchParams.get('category') ?? 'ALL';
      const cursor = new URL(url, 'http://x').searchParams.get('cursor');
      return Response.json(cursor ? pages['MORE']! : pages[cat] ?? { items: [], nextCursor: null });
    }
    return Response.json(current);
  });
});

describe('Wall', () => {
  it('wallShowsUnreadTopicsInBoldAndPinnedFirst', async () => {
    render(<Wall courseId="c1" initialSpace={space()} />);
    const items = await screen.findAllByRole('listitem');
    expect(within(items[0]!).getByText('Normas del curso')).toBeInTheDocument();
    expect(within(items[0]!).getByText('Fijado')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: /Duda sin leer/ })).toHaveClass('font-bold');
    expect(within(items[1]!).getByText('Sin leer')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: /Tema leído/ })).not.toHaveClass('font-bold');
    expect(screen.getByRole('link', { name: /Tema leído/ })).toHaveAttribute('href', '/courses/c1/community/r');
  });

  it('categoryChipsFilterByCategory', async () => {
    pages['QUESTIONS'] = { items: [topic({ id: 'q', title: 'Pregunta del examen', category: 'QUESTIONS' })], nextCursor: null };
    render(<Wall courseId="c1" initialSpace={space()} />);
    await screen.findByText('Normas del curso');
    const chips = within(screen.getByRole('group', { name: 'Filtrar por categoría' })).getAllByRole('button');
    expect(chips.map((c) => c.textContent)).toEqual(['Todos', 'Anuncios', 'Preguntas', 'Presentaciones', 'General']);
    expect(chips[0]).toHaveAttribute('aria-pressed', 'true');
    await userEvent.click(screen.getByRole('button', { name: 'Preguntas' }));
    expect(await screen.findByText('Pregunta del examen')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Preguntas' })).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByRole('button', { name: 'Todos' })).toHaveAttribute('aria-pressed', 'false');
    expect(calls.some((c) => c.url.includes('category=QUESTIONS'))).toBe(true);
    expect(screen.queryByText('Normas del curso')).not.toBeInTheDocument();
  });

  it('the pinned topic wears the warm border', async () => {
    render(<Wall courseId="c1" initialSpace={space()} />);
    const items = await screen.findAllByRole('listitem');
    expect(items[0]).toHaveClass('border-status-warning');
    expect(items[2]).not.toHaveClass('border-status-warning');
  });

  it('loads more topics with the cursor', async () => {
    pages['ALL']!.nextCursor = 'abc';
    pages['MORE'] = { items: [topic({ id: 'm', title: 'Tema antiguo' })], nextCursor: null };
    render(<Wall courseId="c1" initialSpace={space()} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Ver más temas' }));
    expect(await screen.findByText('Tema antiguo')).toBeInTheDocument();
    expect(calls.some((c) => c.url.includes('cursor=abc'))).toBe(true);
    expect(screen.queryByRole('button', { name: 'Ver más temas' })).not.toBeInTheDocument();
  });

  it('readOnlyBannerHidesComposer', async () => {
    current = space({ writable: false });
    render(<Wall courseId="c1" initialSpace={current} />);
    expect(await screen.findByText(/solo lectura/i)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Escribe algo…' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Reabrir comunidad' })).not.toBeInTheDocument();
  });

  it('en un curso de solo lectura no pinta un segundo aviso (la ficha ya pinta el del periodo) ni ofrece «Reabrir»', async () => {
    // Lo que manda el servidor con el periodo cerrado; `canReopen: true` cubre el caso aunque el servidor ya lo baje.
    current = space({ writable: false, canReopen: true, courseReadOnly: true });
    render(<Wall courseId="c1" initialSpace={current} />);
    expect(await screen.findByText('Normas del curso')).toBeInTheDocument();
    expect(screen.queryByRole('status')).toBeNull();
    expect(screen.queryByText(/solo lectura/i)).toBeNull();
    expect(screen.queryByRole('button', { name: 'Reabrir comunidad' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Escribe algo…' })).toBeNull();
  });

  it('shows the «write something» pill with my avatar when I can post in a writable space', async () => {
    render(<Wall courseId="c1" initialSpace={space()} />);
    expect(await screen.findByRole('button', { name: 'Escribe algo…' })).toBeInTheDocument();
    expect(await screen.findByRole('img', { name: 'Carla Soto' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Nuevo tema' })).not.toBeInTheDocument();
  });

  it('the pill opens the new topic dialog', async () => {
    render(<Wall courseId="c1" initialSpace={space()} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Escribe algo…' }));
    expect(await screen.findByRole('dialog', { name: 'Nuevo tema' })).toBeInTheDocument();
  });

  it('hides the pill without the post capability', async () => {
    current = space({ canPost: false });
    render(<Wall courseId="c1" initialSpace={current} />);
    await screen.findByText('Normas del curso');
    expect(screen.queryByRole('button', { name: 'Escribe algo…' })).not.toBeInTheDocument();
  });

  it('reopens the community from the read-only banner when canReopen', async () => {
    current = space({ writable: false, canReopen: true });
    render(<Wall courseId="c1" initialSpace={current} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Reabrir comunidad' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'PUT' && c.url.endsWith('/forum/reopen'))).toBe(true));
  });

  it('authorNullShowsDeletedUserLabel', async () => {
    pages['ALL'] = { items: [topic({ id: 'a', title: 'Huérfano', author: null })], nextCursor: null };
    render(<Wall courseId="c1" initialSpace={space()} />);
    expect(await screen.findByText(/Usuario eliminado/)).toBeInTheDocument();
  });

  it('hiddenRootTopicShowsPlaceholderTitle', async () => {
    pages['ALL'] = { items: [topic({ id: 'h', title: null, excerpt: null, hidden: true })], nextCursor: null };
    render(<Wall courseId="c1" initialSpace={space()} />);
    expect(await screen.findByRole('link', { name: /Tema oculto/ })).toBeInTheDocument();
  });

  it('a topic without title that is not hidden uses the untitled wording, like the topic view', async () => {
    pages['ALL'] = { items: [topic({ id: 'd', title: null, excerpt: null, hidden: false })], nextCursor: null };
    render(<Wall courseId="c1" initialSpace={space()} />);
    expect(await screen.findByRole('link', { name: 'Tema sin título visible' })).toBeInTheDocument();
    expect(screen.queryByText('Tema oculto')).not.toBeInTheDocument();
  });

  it('wallLinksToSearchForEveryoneAndModerationOnlyForModerators', async () => {
    const { unmount } = render(<Wall courseId="c1" initialSpace={space()} />);
    expect(await screen.findByRole('link', { name: 'Buscar' })).toHaveAttribute('href', '/courses/c1/community/search');
    expect(screen.queryByRole('link', { name: 'Moderación' })).not.toBeInTheDocument();
    unmount();
    current = space({ canModerate: true });
    render(<Wall courseId="c1" initialSpace={current} />);
    expect(await screen.findByRole('link', { name: 'Moderación' })).toHaveAttribute('href', '/courses/c1/community/moderation');
  });

  it('shows an empty state', async () => {
    pages['ALL'] = { items: [], nextCursor: null };
    render(<Wall courseId="c1" initialSpace={space()} />);
    expect(await screen.findByText('Todavía no hay temas aquí')).toBeInTheDocument();
  });

  it('navigates nowhere on its own (router untouched)', async () => {
    render(<Wall courseId="c1" initialSpace={space()} />);
    await screen.findByText('Normas del curso');
    expect(useRouter().push).not.toHaveBeenCalled();
  });

  it('wallHasNoAxeViolations', async () => {
    current = space({ canReopen: true, writable: false });
    const { container } = render(<Wall courseId="c1" initialSpace={current} />);
    await screen.findByText('Normas del curso');
    await expectNoA11yViolations(container);
  });

  it('is a section of the course page: no h1, an sr-only h2, and the actions still there', async () => {
    current = space({ canModerate: true });
    render(<Wall courseId="c1" initialSpace={current} />);
    await screen.findByText('Normas del curso');
    expect(screen.queryByRole('heading', { level: 1 })).toBeNull();
    expect(screen.getByRole('heading', { level: 2, name: 'Comunidad del curso' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Buscar' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Moderación' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Escribe algo…' })).toBeInTheDocument();
  });

  it('publishing a new topic closes the form and opens the topic in the dialog, staying on the wall', async () => {
    render(<Wall courseId="c1" initialSpace={space()} />);
    await screen.findByText('Normas del curso');
    await userEvent.click(screen.getByRole('button', { name: /Escribe algo|Nuevo tema/ }));
    await userEvent.type(await screen.findByLabelText(/^Título/), 'Tema recién creado');
    await userEvent.type(await screen.findByRole('textbox', { name: 'Mensaje' }), 'Hola');
    await userEvent.click(screen.getByRole('button', { name: 'Publicar' }));
    await waitFor(() => expect(new URL(window.location.href).searchParams.get('tema')).toBe('new1'));
    expect(useRouter().push).not.toHaveBeenCalled();
    await waitFor(() => expect(screen.queryByRole('heading', { name: 'Nuevo tema' })).not.toBeInTheDocument());
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    window.history.replaceState(null, '', '/');
  });

  it('wallPageUnchanged', async () => {
    current = space({ canModerate: true });
    render(<Wall courseId="c1" initialSpace={current} />);
    await screen.findByText('Normas del curso');
    // Mismas rutas del muro (sin /spaces/…), mismos enlaces y mismas pestañas; nada de actividad.
    expect(calls.filter((c) => c.url.includes('/forum/')).every((c) => !c.url.includes('/spaces/') && !c.url.includes('/activities'))).toBe(true);
    expect(screen.getByRole('link', { name: 'Normas del curso' })).toHaveAttribute('href', '/courses/c1/community/p');
    expect(screen.getByRole('link', { name: 'Buscar' })).toHaveAttribute('href', '/courses/c1/community/search');
    expect(within(screen.getByRole('group', { name: 'Filtrar por categoría' })).getAllByRole('button')).toHaveLength(5);
    expect(screen.queryByText(/Fecha límite/)).not.toBeInTheDocument();
  });
});
