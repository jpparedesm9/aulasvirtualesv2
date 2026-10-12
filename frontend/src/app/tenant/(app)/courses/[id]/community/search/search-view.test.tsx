import type { SearchHit } from '@/lib/community/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { SearchView } from './search-view';

const hit = (over: Partial<SearchHit> = {}): SearchHit => ({
  topicId: 't1', postId: 'p1', topicTitle: 'Examen final', snippet: 'Cuándo es el <b>x</b> del examen', author: { id: 'u1', name: 'Ana Pérez' },
  createdAt: new Date(Date.now() - 3_600_000).toISOString(), category: 'QUESTIONS', ...over,
});

let pages: Record<string, { items: SearchHit[]; nextCursor: string | null }>;
let failing: boolean;
let failNext = false;
let calls: string[];
beforeEach(() => {
  vi.restoreAllMocks();
  calls = []; failing = false; failNext = false;
  pages = { first: { items: [hit()], nextCursor: null } };
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    calls.push(url);
    if (!url.includes('/forum/search')) return Response.json({});
    if (failing || (failNext && url.includes('cursor='))) return new Response(JSON.stringify({ type: 'about:blank', title: 'x', status: 500, code: 'BOOM' }), { status: 500, headers: { 'content-type': 'application/problem+json' } });
    return Response.json(new URL(url, 'http://x').searchParams.get('cursor') ? pages['more']! : pages['first']!);
  });
});

const type = (text: string) => userEvent.type(screen.getByRole('searchbox', { name: 'Buscar en la comunidad' }), text);
const searches = () => calls.filter((u) => u.includes('/forum/search'));

describe('SearchView', () => {
  it('searchRendersSnippetAsPlainText', async () => {
    const { container } = render(<SearchView courseId="c1" />);
    await type('examen');
    expect(await screen.findByText('Cuándo es el <b>x</b> del examen')).toBeInTheDocument();
    expect(container.querySelector('b')).toBeNull();
    const item = screen.getByRole('listitem');
    expect(within(item).getByRole('link', { name: 'Examen final' })).toHaveAttribute('href', '/courses/c1/community/t1');
    expect(within(item).getByText('Ana Pérez', { exact: false })).toBeInTheDocument();
    expect(within(item).getByText('Preguntas')).toBeInTheDocument();
    expect(searches()[0]).toContain('q=examen');
  });

  it('searchEmptyStateAndError', async () => {
    pages['first'] = { items: [], nextCursor: null };
    render(<SearchView courseId="c1" />);
    await type('nada');
    expect(await screen.findByText('No encontramos nada para esa búsqueda.')).toBeInTheDocument();
    failing = true;
    await userEvent.type(screen.getByRole('searchbox'), 's');
    expect(await screen.findByText('No se pudo cargar la comunidad.')).toBeInTheDocument();
    failing = false;
    pages['first'] = { items: [hit()], nextCursor: null };
    await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
    expect(await screen.findByRole('link', { name: 'Examen final' })).toBeInTheDocument();
  });

  it('searchHintBelowTwoChars', async () => {
    render(<SearchView courseId="c1" />);
    expect(screen.getByText('Escribe al menos 2 caracteres.')).toBeInTheDocument();
    await type('a');
    await new Promise((r) => setTimeout(r, 450));
    expect(searches()).toEqual([]);
    expect(screen.getByText('Escribe al menos 2 caracteres.')).toBeInTheDocument();
    expect(screen.getByRole('searchbox')).toHaveAttribute('maxlength', '100');
  });

  it('debounces typing into a single request', async () => {
    render(<SearchView courseId="c1" />);
    await type('exa');
    await screen.findByRole('link', { name: 'Examen final' });
    expect(searches()).toHaveLength(1);
    expect(searches()[0]).toContain('q=exa');
  });

  it('titleOnlyHitLinksToTopic', async () => {
    pages['first'] = { items: [hit({ postId: null, snippet: null, topicTitle: 'Solo título' }), hit({ topicId: 't9', topicTitle: null, snippet: 'texto', author: null })], nextCursor: null };
    render(<SearchView courseId="c1" />);
    await type('ti');
    expect(await screen.findByRole('link', { name: 'Solo título' })).toHaveAttribute('href', '/courses/c1/community/t1');
    expect(screen.getByRole('link', { name: 'Tema sin título visible' })).toHaveAttribute('href', '/courses/c1/community/t9');
    expect(screen.getByText('Usuario eliminado', { exact: false })).toBeInTheDocument();
  });

  it('loads more results with the cursor', async () => {
    pages['first']!.nextCursor = 'abc';
    pages['more'] = { items: [hit({ topicId: 't2', topicTitle: 'Otro tema' })], nextCursor: null };
    render(<SearchView courseId="c1" />);
    await type('examen');
    await userEvent.click(await screen.findByRole('button', { name: 'Ver más resultados' }));
    expect(await screen.findByRole('link', { name: 'Otro tema' })).toBeInTheDocument();
    await waitFor(() => expect(searches().some((u) => u.includes('cursor=abc'))).toBe(true));
    expect(screen.queryByRole('button', { name: 'Ver más resultados' })).not.toBeInTheDocument();
  });

  it('keeps the loaded results and shows an inline retry when the next page fails', async () => {
    pages['first']!.nextCursor = 'abc';
    render(<SearchView courseId="c1" />);
    await type('examen');
    failNext = true;
    await userEvent.click(await screen.findByRole('button', { name: 'Ver más resultados' }));
    expect(await screen.findByText('No se pudo cargar la comunidad.')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Examen final' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
  });

  it('has no accessibility violations', async () => {
    const { container } = render(<SearchView courseId="c1" />);
    await type('examen');
    await screen.findByRole('link', { name: 'Examen final' });
    await expectNoA11yViolations(container);
  });
});
