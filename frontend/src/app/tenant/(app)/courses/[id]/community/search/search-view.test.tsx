import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { SearchHit, SemanticPage } from '@/lib/community/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { act, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { SearchView } from './search-view';

const nav = vi.hoisted(() => ({ query: '', replace: vi.fn(), listeners: new Set<() => void>(), set(q: string) { nav.query = q; nav.listeners.forEach((l) => l()); } }));
vi.mock('next/navigation', async () => {
  const { useSyncExternalStore } = await import('react');
  return {
    useRouter: () => ({ push: vi.fn(), replace: nav.replace, refresh: vi.fn(), back: vi.fn() }),
    usePathname: () => '/courses/c1/community/search',
    // Como en Next: `history.replaceState` actualiza `useSearchParams` sin pasar por el router.
    useSearchParams: () => new URLSearchParams(useSyncExternalStore((cb) => { nav.listeners.add(cb); return () => { nav.listeners.delete(cb); }; }, () => nav.query, () => nav.query)),
    redirect: vi.fn(),
    notFound: vi.fn(),
  };
});
let replaceState: ReturnType<typeof vi.spyOn>;

const hit = (over: Partial<SearchHit> = {}): SearchHit => ({
  topicId: 't1', postId: 'p1', topicTitle: 'Examen final', snippet: 'Cuándo es el <b>x</b> del examen', author: { id: 'u1', name: 'Ana Pérez' },
  createdAt: new Date(Date.now() - 3_600_000).toISOString(), category: 'QUESTIONS', ...over,
});

let pages: Record<string, { items: SearchHit[]; nextCursor: string | null }>;
let failing: boolean;
let failNext = false;
let calls: string[];
let semantic: SemanticPage;
let semanticFailing: boolean;
let me: { capabilities: string[] };
beforeEach(() => {
  vi.restoreAllMocks();
  nav.query = ''; nav.replace.mockClear();
  replaceState = vi.spyOn(window.history, 'replaceState').mockImplementation((_d, _u, url) => { nav.set(String(url).split('?')[1] ?? ''); });
  me = { capabilities: [] }; calls = []; failing = false; failNext = false; semanticFailing = false;
  semantic = { items: [{ ...hit({ topicTitle: 'Fecha del examen' }), score: 0.82 }, { ...hit({ topicId: 't2', topicTitle: 'Otro tema' }), score: 0.41 }], status: 'OK' };
  pages = { first: { items: [hit()], nextCursor: null } };
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    calls.push(url);
    if (url.endsWith('/auth/me')) return Response.json(me);
    if (!url.includes('/forum/search')) return Response.json({});
    if (url.includes('/forum/search/semantic')) {
      if (semanticFailing) return new Response(JSON.stringify({ type: 'about:blank', title: 'x', status: 500, code: 'BOOM' }), { status: 500, headers: { 'content-type': 'application/problem+json' } });
      return Response.json(semantic);
    }
    if (failing || (failNext && url.includes('cursor='))) return new Response(JSON.stringify({ type: 'about:blank', title: 'x', status: 500, code: 'BOOM' }), { status: 500, headers: { 'content-type': 'application/problem+json' } });
    return Response.json(new URL(url, 'http://x').searchParams.get('cursor') ? pages['more']! : pages['first']!);
  });
});

const type = (text: string) => userEvent.type(screen.getByRole('searchbox', { name: 'Buscar en la comunidad' }), text);
const searches = () => calls.filter((u) => u.includes('/forum/search') && !u.includes('/semantic'));
const semanticCalls = () => calls.filter((u) => u.includes('/forum/search/semantic'));
const modeButton = (name: string) => screen.getByRole('button', { name });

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

  describe('semantic mode', () => {
    it('selectorSwitchesModeAndKeepsTheText', async () => {
      render(<SearchView courseId="c1" />);
      const group = screen.getByRole('group', { name: 'Tipo de búsqueda' });
      expect(within(group).getByRole('button', { name: 'Por palabras' })).toHaveAttribute('aria-pressed', 'true');
      expect(within(group).getByRole('button', { name: 'Por significado' })).toHaveAttribute('aria-pressed', 'false');
      await type('examen');
      await screen.findByRole('link', { name: 'Examen final' });
      await userEvent.click(modeButton('Por significado'));
      expect(screen.getByRole('searchbox')).toHaveValue('examen');
      expect(modeButton('Por significado')).toHaveAttribute('aria-pressed', 'true');
      expect(await screen.findByRole('link', { name: 'Fecha del examen' })).toBeInTheDocument();
      expect(replaceState).toHaveBeenLastCalledWith(null, '', '/courses/c1/community/search?mode=semantic');
      expect(nav.replace).not.toHaveBeenCalled();
      expect(semanticCalls()[0]).toContain('q=examen');
      await userEvent.click(modeButton('Por palabras'));
      expect(screen.getByRole('searchbox')).toHaveValue('examen');
      expect(replaceState).toHaveBeenLastCalledWith(null, '', '/courses/c1/community/search');
    });

    it('modeIsReadFromTheUrl', async () => {
      nav.query = 'mode=semantic';
      render(<SearchView courseId="c1" />);
      expect(modeButton('Por significado')).toHaveAttribute('aria-pressed', 'true');
      await type('examen');
      await screen.findByRole('link', { name: 'Fecha del examen' });
      expect(searches()).toEqual([]);
    });

    it('derivesTheModeFromTheUrlOnRerender', async () => {
      const { rerender } = render(<SearchView courseId="c1" />);
      await type('examen');
      expect(modeButton('Por palabras')).toHaveAttribute('aria-pressed', 'true');
      act(() => nav.set('mode=semantic'));
      expect(modeButton('Por significado')).toHaveAttribute('aria-pressed', 'true');
      rerender(<SearchView courseId="c1" />);
      expect(screen.getByRole('searchbox')).toHaveValue('examen');
      expect(await screen.findByRole('link', { name: 'Fecha del examen' })).toBeInTheDocument();
      act(() => nav.set(''));
      expect(modeButton('Por palabras')).toHaveAttribute('aria-pressed', 'true');
    });

    it('semanticResultsShowSimilarityAsText', async () => {
      nav.query = 'mode=semantic';
      render(<SearchView courseId="c1" />);
      await type('examen');
      const items = await screen.findAllByRole('listitem');
      expect(within(items[0]!).getByText('Muy parecido')).toBeInTheDocument();
      expect(within(items[1]!).getByText('Parecido')).toBeInTheDocument();
      expect(within(items[0]!).queryByText('Parecido')).not.toBeInTheDocument();
      expect(within(items[0]!).getByRole('link', { name: 'Fecha del examen' })).toHaveAttribute('href', '/courses/c1/community/t1');
      expect(screen.queryByRole('button', { name: 'Ver más resultados' })).not.toBeInTheDocument();
    });

    it.each([['NOT_READY', 'Todavía estamos preparando la búsqueda por significado para esta comunidad. Vuelve en unos minutos.'], ['UNAVAILABLE', 'La búsqueda por significado no está disponible por ahora.']] as const)('%s shows the message and offers a lexical button', async (status, message) => {
      nav.query = 'mode=semantic';
      semantic = { items: [], status };
      render(<SearchView courseId="c1" />);
      await type('examen');
      expect(await screen.findByText(message)).toBeInTheDocument();
      expect(screen.queryByText('No encontramos nada para esa búsqueda.')).not.toBeInTheDocument();
      await userEvent.click(screen.getByRole('button', { name: 'Buscar por palabras' }));
      expect(modeButton('Por palabras')).toHaveAttribute('aria-pressed', 'true');
      expect(await screen.findByRole('link', { name: 'Examen final' })).toBeInTheDocument();
      expect(screen.getByRole('searchbox')).toHaveValue('examen');
      expect(screen.getByRole('searchbox')).toHaveFocus();
    });

    it('NOT_IN_PLAN shows the plan notice (link for billing managers) and keeps the lexical fallback', async () => {
      nav.query = 'mode=semantic';
      semantic = { items: [], status: 'NOT_IN_PLAN' };
      me = { capabilities: ['billing:manage'] };
      const { container } = render(<SearchView courseId="c1" />);
      await type('examen');
      expect(await screen.findByText('La búsqueda por significado usa IA, que se activa con un plan de pago.')).toBeInTheDocument();
      expect(await screen.findByRole('link', { name: 'Ver planes' })).toHaveAttribute('href', '/admin/billing');
      expect(screen.queryByText('No encontramos nada para esa búsqueda.')).not.toBeInTheDocument();
      await expectNoA11yViolations(container);
      await userEvent.click(screen.getByRole('button', { name: 'Buscar por palabras' }));
      expect(modeButton('Por palabras')).toHaveAttribute('aria-pressed', 'true');
      expect(await screen.findByRole('link', { name: 'Examen final' })).toBeInTheDocument();
    });

    it('NOT_IN_PLAN without billing:manage shows plain text and no link', async () => {
      nav.query = 'mode=semantic';
      semantic = { items: [], status: 'NOT_IN_PLAN' };
      me = { capabilities: ['forum:read'] };
      render(<SearchView courseId="c1" />);
      await type('examen');
      expect(await screen.findByText(/se activa con un plan de pago/)).toBeInTheDocument();
      await waitFor(() => expect(calls.some((u) => u.endsWith('/auth/me'))).toBe(true));
      expect(screen.queryByRole('link', { name: 'Ver planes' })).toBeNull();
      expect(screen.getByRole('button', { name: 'Buscar por palabras' })).toBeInTheDocument();
    });

    it('axe on the NOT_READY state', async () => {
      nav.query = 'mode=semantic';
      semantic = { items: [], status: 'NOT_READY' };
      const { container } = render(<SearchView courseId="c1" />);
      await type('examen');
      await screen.findByText(/Vuelve en unos minutos/);
      await expectNoA11yViolations(container);
    });

    it('axe on the error state', async () => {
      nav.query = 'mode=semantic';
      semanticFailing = true;
      const { container } = render(<SearchView courseId="c1" />);
      await type('examen');
      await screen.findByText('No se pudo cargar la comunidad.');
      await expectNoA11yViolations(container);
    });

    it('emptyState', async () => {
      nav.query = 'mode=semantic';
      semantic = { items: [], status: 'OK' };
      render(<SearchView courseId="c1" />);
      await type('nada');
      expect(await screen.findByText('No encontramos nada para esa búsqueda.')).toBeInTheDocument();
    });

    it('shows a loading status while searching', async () => {
      nav.query = 'mode=semantic';
      render(<SearchView courseId="c1" />);
      await type('examen');
      expect(await screen.findByRole('status', { name: 'Buscando' })).toBeInTheDocument();
      await screen.findByRole('link', { name: 'Fecha del examen' });
    });

    it('networkErrorWithoutDataShowsRetry', async () => {
      nav.query = 'mode=semantic';
      semanticFailing = true;
      render(<SearchView courseId="c1" />);
      await type('examen');
      expect(await screen.findByText('No se pudo cargar la comunidad.')).toBeInTheDocument();
      semanticFailing = false;
      await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
      expect(await screen.findByRole('link', { name: 'Fecha del examen' })).toBeInTheDocument();
    });

    it('errorWithDataKeepsTheResults', async () => {
      nav.query = 'mode=semantic';
      const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
      render(<QueryClientProvider client={qc}><SearchView courseId="c1" /></QueryClientProvider>);
      await type('examen');
      await screen.findByRole('link', { name: 'Fecha del examen' });
      // Un refresco en segundo plano que falla (aquí, por invalidación) conserva los datos y avisa.
      semanticFailing = true;
      await act(async () => { await qc.invalidateQueries({ queryKey: ['forum', 'c1', 'search', 'semantic'] }); });
      expect(await screen.findByText('No pudimos actualizar los resultados. Se muestran los últimos que tenemos.')).toBeInTheDocument();
      expect(screen.getByRole('link', { name: 'Fecha del examen' })).toBeInTheDocument();
    });

    it('hasNoAxeViolations in semantic mode', async () => {
      nav.query = 'mode=semantic';
      const { container } = render(<SearchView courseId="c1" />);
      await type('examen');
      await screen.findByRole('link', { name: 'Fecha del examen' });
      await expectNoA11yViolations(container);
    });
  });

  it('lexicalModeUnchanged', async () => {
    pages['first']!.nextCursor = 'abc';
    pages['more'] = { items: [hit({ topicId: 't2', topicTitle: 'Otro tema' })], nextCursor: null };
    render(<SearchView courseId="c1" />);
    await type('examen');
    expect(await screen.findByRole('link', { name: 'Examen final' })).toBeInTheDocument();
    expect(screen.queryByText('Muy parecido')).not.toBeInTheDocument();
    expect(screen.queryByText('Parecido')).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Ver más resultados' }));
    expect(await screen.findByRole('link', { name: 'Otro tema' })).toBeInTheDocument();
    expect(semanticCalls()).toEqual([]);
    expect(nav.replace).not.toHaveBeenCalled();
  });
});
