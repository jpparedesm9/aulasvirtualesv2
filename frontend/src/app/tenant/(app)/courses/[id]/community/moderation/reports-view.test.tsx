import type { ReportView } from '@/lib/community/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { space } from '../fixtures';
import { ReportsView } from './reports-view';

const report = (id: string, over: Partial<ReportView> = {}): ReportView => ({
  id, reason: `Motivo ${id}`, createdAt: '2026-10-12T10:00:00Z', reporter: { id: 'u2', name: 'Luis Gómez' },
  post: { id: `p${id}`, author: { id: 'u1', name: 'Ana Pérez' }, body: `Contenido **${id}**`, hidden: false, deleted: false, createdAt: '2026-10-12T09:00:00Z' },
  topic: { id: 't1', title: 'Bienvenida' }, ...over,
});

let queue: ReportView[];
let reportFetches: number;
let nextFails: boolean;
let spaceNow = space({ canModerate: true });
let resolveStatus: number;
let resolveCode: string;
let posts: { url: string; body: unknown }[];
beforeEach(() => {
  vi.restoreAllMocks();
  reportFetches = 0; nextFails = false;
  queue = [report('r1'), report('r2')]; spaceNow = space({ canModerate: true });
  resolveStatus = 204; resolveCode = 'CONFLICT'; posts = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    if (init?.method === 'POST' && url.includes('/reports/') && url.endsWith('/resolve')) {
      posts.push({ url, body: JSON.parse(String(init.body)) });
      if (resolveStatus === 204) { const id = /reports\/([^/]+)\/resolve/.exec(url)![1]; queue = queue.filter((r) => r.id !== id); return new Response(null, { status: 204 }); }
      if (resolveStatus === 409) queue = queue.filter((r) => !url.includes(`/${r.id}/`));
      return new Response(JSON.stringify({ type: 'about:blank', title: 'x', status: resolveStatus, code: resolveCode }), { status: resolveStatus, headers: { 'content-type': 'application/problem+json' } });
    }
    if (url.includes('/forum/reports')) {
      reportFetches++;
      if (url.includes('cursor=')) return new Response(JSON.stringify({ type: 'about:blank', title: 'x', status: 500, code: 'BOOM' }), { status: 500, headers: { 'content-type': 'application/problem+json' } });
      return Response.json({ items: queue, nextCursor: nextFails ? 'c2' : null });
    }
    if (url.endsWith('/forum/space')) return Response.json(spaceNow);
    return Response.json({});
  });
});

const item = (n: string) => screen.getByText(`Motivo ${n}`).closest('li')!;

describe('ReportsView', () => {
  it('moderationQueueHideAndDismiss', async () => {
    render(<ReportsView courseId="c1" initialSpace={space({ canModerate: true })} />);
    const first = await screen.findByText('Motivo r1');
    expect(first).toBeInTheDocument();
    expect(within(item('r1')).getByText('Reportado por Luis Gómez')).toBeInTheDocument();
    expect(within(item('r1')).getByText('r1', { selector: 'strong' })).toBeInTheDocument();
    expect(within(item('r1')).getByRole('link', { name: /^Abrir tema/ })).toHaveAttribute('href', '/courses/c1/community/t1');
    await userEvent.click(within(item('r1')).getByRole('button', { name: 'Ocultar' }));
    await waitFor(() => expect(screen.queryByText('Motivo r1')).not.toBeInTheDocument());
    await userEvent.click(within(item('r2')).getByRole('button', { name: 'Descartar' }));
    await waitFor(() => expect(posts).toHaveLength(2));
    expect(posts.map((p) => p.body)).toEqual([{ resolution: 'HIDDEN' }, { resolution: 'DISMISSED' }]);
    expect(await screen.findByText('No hay reportes pendientes.')).toBeInTheDocument();
  });

  it('removes optimistically and puts the report back when the server fails', async () => {
    resolveStatus = 500; resolveCode = 'BOOM';
    render(<ReportsView courseId="c1" initialSpace={space({ canModerate: true })} />);
    await screen.findByText('Motivo r1');
    await userEvent.click(within(item('r1')).getByRole('button', { name: 'Descartar' }));
    expect(await screen.findByText('Motivo r1')).toBeInTheDocument();
    expect(await screen.findByText('No se pudo completar la acción. Inténtalo de nuevo.')).toBeInTheDocument();
  });

  it('a double resolve (409 CONFLICT) is not an error: the report stays gone', async () => {
    resolveStatus = 409;
    render(<ReportsView courseId="c1" initialSpace={space({ canModerate: true })} />);
    await screen.findByText('Motivo r1');
    await userEvent.click(within(item('r1')).getByRole('button', { name: 'Ocultar' }));
    await waitFor(() => expect(screen.queryByText('Motivo r1')).not.toBeInTheDocument());
    expect(screen.getByText('Motivo r2')).toBeInTheDocument();
    expect(screen.queryByText(/No se pudo completar/)).not.toBeInTheDocument();
    expect(await screen.findByText('Otra persona ya resolvió este reporte.')).toBeInTheDocument();
    expect(screen.queryByText(/El contenido cambió/)).not.toBeInTheDocument();
    expect(document.querySelector('[data-tone="danger"]')).toBeNull();
    await waitFor(() => expect(reportFetches).toBeGreaterThanOrEqual(2));
    expect(screen.queryByText('Motivo r1')).not.toBeInTheDocument();
  });

  it('keeps the loaded reports and shows an inline retry when the next page fails', async () => {
    nextFails = true;
    render(<ReportsView courseId="c1" initialSpace={space({ canModerate: true })} />);
    await screen.findByText('Motivo r1');
    await userEvent.click(screen.getByRole('button', { name: 'Ver más temas' }));
    expect(await screen.findByText('No se pudo cargar la comunidad.')).toBeInTheDocument();
    expect(screen.getByText('Motivo r1')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
  });

  it('shows a placeholder when the post content is not available', async () => {
    queue = [report('r1', { post: { id: 'p', author: null, body: null, hidden: true, deleted: true, createdAt: '2026-10-12T09:00:00Z' }, reporter: null })];
    render(<ReportsView courseId="c1" initialSpace={space({ canModerate: true })} />);
    expect(await screen.findByText('El contenido de este mensaje no está disponible.')).toBeInTheDocument();
    expect(screen.getByText('Reportado por Usuario eliminado')).toBeInTheDocument();
  });

  it('moderationPageDeniedForStudent', async () => {
    spaceNow = space({ canModerate: false });
    render(<ReportsView courseId="c1" initialSpace={spaceNow} />);
    expect(await screen.findByText('No tienes permiso para moderar esta comunidad.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Ocultar' })).not.toBeInTheDocument();
    expect(vi.mocked(globalThis.fetch).mock.calls.some(([u]) => String(u).includes('/forum/reports'))).toBe(false);
    expect(screen.getByRole('link', { name: 'Volver a la comunidad' })).toHaveAttribute('href', '/courses/c1/community');
  });

  it('has no accessibility violations', async () => {
    const { container } = render(<ReportsView courseId="c1" initialSpace={space({ canModerate: true })} />);
    await screen.findByText('Motivo r1');
    await expectNoA11yViolations(container, { iframes: false });
  });
});
