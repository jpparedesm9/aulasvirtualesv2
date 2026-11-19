import type { VideoSearchHit } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { VideoSearch } from './video-search';

const push = vi.hoisted(() => vi.fn());
vi.mock('next/navigation', () => ({
  useRouter: () => ({ push, replace: vi.fn(), refresh: vi.fn(), back: vi.fn() }),
  usePathname: () => '/courses/c1',
  useSearchParams: () => new URLSearchParams(''),
  redirect: vi.fn(),
  notFound: vi.fn(),
}));

let searches: string[];
let respond: () => Response;
const problem = (status: number, code: string) => new Response(JSON.stringify({ type: 'about:blank', title: 'x', status, code }), { status, headers: { 'content-type': 'application/problem+json' } });
const hit: VideoSearchHit = { itemId: 'i2', itemTitle: 'Clase 2', chunkId: 'v:a1:c0009', kind: 'transcript', chapter: 2, startSec: 412.5, endSec: 471.8, snippet: 'la velocidad instantánea es dos x', score: 0.83 };

beforeEach(() => {
  vi.restoreAllMocks(); push.mockClear();
  searches = []; respond = () => Response.json([hit]);
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    if (url.includes('/tenant/courses/c1/videos/search')) { searches.push(url); return respond(); }
    return Response.json({});
  });
});

const box = () => screen.getByRole('searchbox', { name: 'Buscar en los vídeos' });

describe('VideoSearch', () => {
  it('searchesOnlyOnSubmitNotPerKeystroke', async () => {
    render(<VideoSearch courseId="c1" />);
    await userEvent.type(box(), 'velocidad');
    expect(searches).toHaveLength(0);
    await userEvent.keyboard('{Enter}');
    expect(await screen.findByText('la velocidad instantánea es dos x')).toBeInTheDocument();
    expect(searches).toHaveLength(1);
    expect(searches[0]).toContain('q=velocidad');
    await userEvent.type(box(), ' media');
    await userEvent.click(screen.getByRole('button', { name: 'Buscar' }));
    expect(await screen.findAllByText('la velocidad instantánea es dos x')).toHaveLength(1);
    expect(searches).toHaveLength(2);
    expect(decodeURIComponent(searches[1]!.replace(/\+/g, ' '))).toContain('q=velocidad media');
  });

  it('blankQueryDoesNotSearch', async () => {
    render(<VideoSearch courseId="c1" />);
    await userEvent.type(box(), '   {Enter}');
    expect(searches).toHaveLength(0);
  });

  it('resultNavigatesToTheItemAtTheSecond', async () => {
    render(<VideoSearch courseId="c1" />);
    await userEvent.type(box(), 'velocidad{Enter}');
    const result = await screen.findByRole('button', { name: /Clase 2/ });
    expect(result).toHaveTextContent('6:52');
    await userEvent.click(result);
    expect(push).toHaveBeenCalledWith('/courses/c1/learn?item=i2&t=412');
  });

  it('keepsThePreviewFlag', async () => {
    render(<VideoSearch courseId="c1" preview />);
    await userEvent.type(box(), 'velocidad{Enter}');
    await userEvent.click(await screen.findByRole('button', { name: /Clase 2/ }));
    expect(push).toHaveBeenCalledWith('/courses/c1/learn?item=i2&t=412&preview=1');
  });

  it('503ShowsNotAvailableYet', async () => {
    respond = () => problem(503, 'VIDEO_SEARCH_NOT_READY');
    render(<VideoSearch courseId="c1" />);
    await userEvent.type(box(), 'velocidad{Enter}');
    expect(await screen.findByText('No disponible todavía')).toBeInTheDocument();
  });

  it('aBusyServer503IsNotReportedAsSearchNotReady', async () => {
    respond = () => problem(503, 'SERVICE_BUSY');
    render(<VideoSearch courseId="c1" />);
    await userEvent.type(box(), 'velocidad{Enter}');
    expect(await screen.findByText('No se pudo buscar en los vídeos. Inténtalo de nuevo.')).toBeInTheDocument();
    expect(screen.queryByText('No disponible todavía')).not.toBeInTheDocument();
  });

  it('429And422ShowFriendlyMessages', async () => {
    respond = () => problem(429, 'RATE_LIMITED');
    const r = render(<VideoSearch courseId="c1" />);
    await userEvent.type(box(), 'velocidad{Enter}');
    expect(await screen.findByText('Demasiadas búsquedas seguidas. Espera un momento y vuelve a intentarlo.')).toBeInTheDocument();
    r.unmount();
    respond = () => problem(422, 'VALIDATION');
    render(<VideoSearch courseId="c1" />);
    await userEvent.type(box(), 'x{Enter}');
    expect(await screen.findByText('Escribe entre 1 y 200 caracteres.')).toBeInTheDocument();
  });

  it('emptyResults', async () => {
    respond = () => Response.json([]);
    render(<VideoSearch courseId="c1" />);
    await userEvent.type(box(), 'nada{Enter}');
    expect(await screen.findByText('Ningún vídeo habla de «nada».')).toBeInTheDocument();
  });

  it('hasNoA11yViolations', async () => {
    const { container } = render(<VideoSearch courseId="c1" />);
    await userEvent.type(box(), 'velocidad{Enter}');
    await screen.findByText('la velocidad instantánea es dos x');
    await expectNoA11yViolations(container);
  });
});
