import type { MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import { act, renderWithProviders as render, screen, waitFor } from '@/test/render';
import { ItemViewer } from './item-viewer';

vi.mock('next/navigation', () => ({
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn(), back: vi.fn() }),
  usePathname: () => '/',
  useSearchParams: () => new URLSearchParams(),
  redirect: vi.fn(),
  notFound: vi.fn(),
}));

const base = { status: 'PUBLISHED', publishAt: '2026-01-01T00:00:00Z', visibleToStudents: true, file: null, link: null, video: null } as const;
const yt: MaterialItemDto = { ...base, id: 'v1', sectionId: 's1', kind: 'VIDEO', title: 'Clase', position: 0,
  video: { videoId: 'mv1', provider: 'YOUTUBE', externalId: 'abc', status: 'READY', durationSeconds: null, thumbnailUrl: null, embedUrl: 'https://www.youtube-nocookie.com/embed/abc' } };
const link: MaterialItemDto = { ...base, id: 'l1', sectionId: 's1', kind: 'LINK', title: 'Enlace', position: 1, link: { url: 'https://example.org/x' } };
const section = { id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [yt, link] } as MaterialSectionDto;

function mockApi(tracked: boolean) {
  const calls: { url: string; method: string }[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = init?.method ?? 'GET';
    calls.push({ url, method });
    if (url.endsWith('/progress')) return Response.json({ tracked, course: { completed: 0, total: 2, percent: 0 }, sections: [], items: [] });
    return Response.json({ itemId: 'x', completed: false, position: 0 });
  });
  return calls;
}

const mutating = (calls: { url: string; method: string }[]) => calls.filter((c) => c.method !== 'GET');
const YT = 'https://www.youtube-nocookie.com';

function post(source: MessageEventSource | null, origin: string, data: unknown) {
  act(() => { window.dispatchEvent(new MessageEvent('message', { data: JSON.stringify(data), origin, source })); });
}

describe('ItemViewer — progreso', () => {
  beforeEach(() => { vi.restoreAllMocks(); });

  it('con progreso activo, YouTube lleva enablejsapi y solo se atiende su contentWindow', async () => {
    const calls = mockApi(true);
    render(<ItemViewer courseId="c1" entry={{ item: yt, section }} position={1} total={2} onBack={() => {}} />);
    const frame = (await waitFor(() => {
      const f = document.querySelector('iframe')!;
      expect(f.getAttribute('src')).toContain('enablejsapi=1');
      return f;
    })) as HTMLIFrameElement;
    // Mensaje de otra ventana: ignorado.
    post(window, YT, { event: 'infoDelivery', info: { currentTime: 1, duration: 100, playerState: 1 } });
    post(window, YT, { event: 'onStateChange', info: 2 });
    expect(mutating(calls)).toHaveLength(0);
    // Del propio iframe: tick + parada => un latido.
    post(frame.contentWindow, YT, { event: 'infoDelivery', info: { currentTime: 3, duration: 100, playerState: 1 } });
    post(frame.contentWindow, YT, { event: 'onStateChange', info: 2 });
    await waitFor(() => expect(mutating(calls).some((c) => c.method === 'PUT' && c.url.endsWith('/items/v1/progress'))).toBe(true));
  });

  it('sin progreso (quien edita) no cambia el embed ni envía nada', async () => {
    const calls = mockApi(false);
    render(<ItemViewer courseId="c1" entry={{ item: yt, section }} position={1} total={2} onBack={() => {}} />);
    await waitFor(() => expect(calls.some((c) => c.url.endsWith('/progress'))).toBe(true));
    const frame = document.querySelector('iframe')!;
    expect(frame.getAttribute('src')).toBe('https://www.youtube-nocookie.com/embed/abc');
    post(frame.contentWindow, YT, { event: 'infoDelivery', info: { currentTime: 3, duration: 100, playerState: 1 } });
    post(frame.contentWindow, YT, { event: 'onStateChange', info: 2 });
    expect(mutating(calls)).toHaveLength(0);
  });

  it('un enlace se marca completado al abrirlo solo cuando hay progreso', async () => {
    const calls = mockApi(true);
    render(<ItemViewer courseId="c1" entry={{ item: link, section }} position={2} total={2} onBack={() => {}} />);
    expect(await screen.findByText('https://example.org/x')).toBeInTheDocument();
    await waitFor(() => expect(mutating(calls).some((c) => c.method === 'POST' && c.url.endsWith('/items/l1/progress/complete'))).toBe(true));
  });
});
