import type { RecordingView } from '@/lib/calendar/types';
import { DataSaverProvider } from '@/components/app/data-saver';
import { expectNoA11yViolations } from '@/test/a11y';
import { act, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { RecordingsPanel } from './recordings-panel';

// Cada prueba abre diálogos de Radix y un `Select`: bajo la carga de la suite completa superan los 5 s por defecto.
vi.setConfig({ testTimeout: 20_000 });

const rec = (over: Partial<RecordingView> = {}): RecordingView => ({
  id: 'r1', status: 'READY', error: null, startedAt: '2026-11-03T15:00:00Z', stoppedAt: '2026-11-03T16:02:05Z', durationSeconds: 3725,
  sizeBytes: 150 * 1024 * 1024, publishedItemId: null, ...over,
});
const PLAYBACK_URL = 'https://cdn.example.com/r1.mp4?sig=secreta';

let recordings: RecordingView[];
let calls: { url: string; method: string; body?: unknown }[];
let failWith: { status: number; code: string } | null;
const count = (method: string, suffix: string) => calls.filter((c) => c.method === method && c.url.endsWith(suffix)).length;

beforeEach(() => {
  vi.restoreAllMocks();
  recordings = [rec()]; calls = []; failWith = null;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input); const method = init?.method ?? 'GET';
    const body = typeof init?.body === 'string' ? JSON.parse(init.body) : undefined;
    calls.push({ url, method, body });
    if (url.endsWith('/tenant/events/e1/recordings') && method === 'GET') return Response.json(recordings);
    if (url.includes('/material')) return Response.json({ courseId: 'c1', canEdit: true, sections: [
      { id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [] },
      { id: 's2', title: 'Funciones lineales', summary: '', position: 1, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [] },
    ] });
    if (failWith) return Response.json({ status: failWith.status, code: failWith.code, title: 'x' }, { status: failWith.status });
    if (url.endsWith('/recordings/r1/playback')) return Response.json({ url: PLAYBACK_URL, expiresAt: '2026-11-03T17:00:00Z' });
    if (url.endsWith('/recordings/r1/publish') && method === 'POST') { recordings = [rec({ publishedItemId: 'i9' })]; return Response.json({ itemId: 'i9' }, { status: 201 }); }
    if (url.endsWith('/recordings/r1') && method === 'DELETE') { recordings = []; return new Response(null, { status: 204 }); }
    return Response.json({ title: 'not found' }, { status: 404 });
  });
});

const panel = (props: { courseId?: string | null; defaultSectionId?: string } = {}) =>
  render(<RecordingsPanel eventId="e1" courseId={props.courseId === undefined ? 'c1' : props.courseId} eventTitle="Clase en vivo" defaultSectionId={props.defaultSectionId} />);
const row = async () => (await screen.findAllByRole('listitem'))[0] as HTMLElement;

describe('RecordingsPanel', () => {
  it('lists recordings with status, duration and size', async () => {
    panel();
    const item = await row();
    expect(within(item).getByText('Lista')).toBeInTheDocument();
    expect(within(item).getByText(/3 nov 2026/)).toBeInTheDocument();
    expect(within(item).getByText('Duración 1:02:05')).toBeInTheDocument();
    expect(within(item).getByText('Tamaño 150.0 MB')).toBeInTheDocument();
    expect(calls[0]!.url).toBe('/bff/tenant/events/e1/recordings');
    await expectNoA11yViolations(document.body);
  });

  it('shows the empty state when there are no recordings', async () => {
    recordings = [];
    panel();
    expect(await screen.findByText(/Aún no hay grabaciones/)).toBeInTheDocument();
  });

  it('view opens a native video with the signed url', async () => {
    panel();
    await userEvent.click(await screen.findByRole('button', { name: 'Ver grabación del 3 nov' }));
    const dialog = await screen.findByRole('dialog', { name: 'Grabación del 3 nov' });
    await waitFor(() => expect(dialog.querySelector('video')).not.toBeNull());
    const video = dialog.querySelector('video') as HTMLVideoElement;
    expect(video).toHaveAttribute('src', PLAYBACK_URL);
    expect(video).toHaveAttribute('controls');
    await expectNoA11yViolations(document.body);
    expect(count('GET', '/recordings/r1/playback')).toBe(1);
  });

  it('with data saver the recording video does not preload and by default it preloads metadata', async () => {
    const { unmount } = panel();
    await userEvent.click(await screen.findByRole('button', { name: 'Ver grabación del 3 nov' }));
    const normal = await screen.findByRole('dialog', { name: 'Grabación del 3 nov' });
    await waitFor(() => expect(normal.querySelector('video')).not.toBeNull());
    expect(normal.querySelector('video')).toHaveAttribute('preload', 'metadata');
    unmount();
    render(<DataSaverProvider initial={{ pref: 'on', active: true }}><RecordingsPanel eventId="e1" courseId="c1" eventTitle="Clase en vivo" /></DataSaverProvider>);
    await userEvent.click(await screen.findByRole('button', { name: 'Ver grabación del 3 nov' }));
    const dialog = await screen.findByRole('dialog', { name: 'Grabación del 3 nov' });
    await waitFor(() => expect(dialog.querySelector('video')).not.toBeNull());
    expect(dialog.querySelector('video')).toHaveAttribute('preload', 'none');
  });

  it('closing the video dialog discards the url', async () => {
    panel();
    await userEvent.click(await screen.findByRole('button', { name: 'Ver grabación del 3 nov' }));
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(dialog.querySelector('video')).not.toBeNull());
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cerrar' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(document.querySelector('video')).toBeNull();
    // Al volver a abrir no se reutiliza la URL anterior: se pide otra firmada.
    await userEvent.click(screen.getByRole('button', { name: 'Ver grabación del 3 nov' }));
    await waitFor(() => expect(count('GET', '/recordings/r1/playback')).toBe(2));
  });

  it('shows an alert when the video cannot be prepared', async () => {
    failWith = { status: 409, code: 'RECORDING_NOT_READY' };
    panel();
    await userEvent.click(await screen.findByRole('button', { name: 'Ver grabación del 3 nov' }));
    const dialog = await screen.findByRole('dialog');
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('La grabación todavía se está procesando.');
    expect(dialog.querySelector('video')).toBeNull();
  });

  it('publish posts section and title and shows the item link', async () => {
    panel();
    await userEvent.click(await screen.findByRole('button', { name: /^Publicar en el curso… grabación del 3 nov$/ }));
    const dialog = await screen.findByRole('dialog', { name: 'Publicar en el curso' });
    const title = within(dialog).getByLabelText(/^Título/);
    expect(title).toHaveValue('Clase en vivo — 3 nov 2026');
    await userEvent.click(within(dialog).getByRole('combobox', { name: /^Sección/ }));
    await userEvent.click(await screen.findByRole('option', { name: 'Unidad 1' }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Publicar' }));
    const link = await within(dialog).findByRole('link', { name: 'Ver en el curso' });
    expect(link).toHaveAttribute('href', '/courses/c1/learn?item=i9');
    expect(calls.find((c) => c.method === 'POST')).toMatchObject({ url: '/bff/tenant/events/e1/recordings/r1/publish', body: { sectionId: 's1', title: 'Clase en vivo — 3 nov 2026' } });
    // La lista se vuelve a pedir: la fila ya figura como publicada.
    await waitFor(() => expect(count('GET', '/tenant/events/e1/recordings')).toBeGreaterThanOrEqual(2));
  });

  it('publish proposes the unit of the event and it can still be changed', async () => {
    panel({ defaultSectionId: 's2' });
    await userEvent.click(await screen.findByRole('button', { name: /^Publicar en el curso… grabación del 3 nov$/ }));
    const dialog = await screen.findByRole('dialog', { name: 'Publicar en el curso' });
    const section = await within(dialog).findByRole('combobox', { name: /^Sección/ });
    expect(section).toHaveTextContent('Funciones lineales');
    expect(within(dialog).getByRole('button', { name: 'Publicar' })).toBeEnabled();
    await userEvent.click(section);
    await userEvent.click(await screen.findByRole('option', { name: 'Unidad 1' }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Publicar' }));
    await within(dialog).findByRole('link', { name: 'Ver en el curso' });
    expect(calls.find((c) => c.method === 'POST')?.body).toMatchObject({ sectionId: 's1' });
  });

  it('publish without a unit leaves the section to choose', async () => {
    panel();
    await userEvent.click(await screen.findByRole('button', { name: /^Publicar en el curso… grabación del 3 nov$/ }));
    const dialog = await screen.findByRole('dialog', { name: 'Publicar en el curso' });
    await within(dialog).findByRole('combobox', { name: /^Sección/ });
    expect(within(dialog).getByRole('button', { name: 'Publicar' })).toBeDisabled();
  });

  it('publishing refreshes the course material so the new video shows up without waiting', async () => {
    panel();
    await userEvent.click(await screen.findByRole('button', { name: /^Publicar en el curso… grabación del 3 nov$/ }));
    const dialog = await screen.findByRole('dialog', { name: 'Publicar en el curso' });
    await userEvent.click(within(dialog).getByRole('combobox', { name: /^Sección/ }));
    await userEvent.click(await screen.findByRole('option', { name: 'Unidad 1' }));
    const materialLoads = () => calls.filter((c) => c.method === 'GET' && c.url.includes('/material')).length;
    const before = materialLoads();
    expect(before).toBeGreaterThanOrEqual(1);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Publicar' }));
    await within(dialog).findByRole('link', { name: 'Ver en el curso' });
    // el material del curso (la pestaña de contenido) se pide de nuevo: la caché quedó invalidada
    await waitFor(() => expect(materialLoads()).toBeGreaterThan(before));
  });

  it('maps API error codes to messages', async () => {
    panel();
    await userEvent.click(await screen.findByRole('button', { name: /^Publicar en el curso…/ }));
    const dialog = await screen.findByRole('dialog', { name: 'Publicar en el curso' });
    await userEvent.click(within(dialog).getByRole('combobox', { name: /^Sección/ }));
    await userEvent.click(await screen.findByRole('option', { name: 'Unidad 1' }));
    failWith = { status: 409, code: 'RECORDING_ALREADY_PUBLISHED' };
    await userEvent.click(within(dialog).getByRole('button', { name: 'Publicar' }));
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('Esta grabación ya está publicada en el curso.');
  });

  it('delete asks for confirmation then calls the api', async () => {
    panel();
    await userEvent.click(await screen.findByRole('button', { name: 'Eliminar grabación del 3 nov' }));
    const confirm = await screen.findByRole('alertdialog');
    expect(within(confirm).getByText('¿Eliminar esta grabación?')).toBeInTheDocument();
    expect(count('DELETE', '/recordings/r1')).toBe(0);
    await userEvent.click(within(confirm).getByRole('button', { name: 'Eliminar' }));
    await waitFor(() => expect(count('DELETE', '/recordings/r1')).toBe(1));
    expect(await screen.findByText(/Aún no hay grabaciones/)).toBeInTheDocument();
  });

  it('published recordings show the course link instead of delete', async () => {
    recordings = [rec({ publishedItemId: 'i9' })];
    panel();
    const item = await row();
    expect(within(item).getByText('Publicada en el curso')).toBeInTheDocument();
    expect(within(item).getByRole('link', { name: 'Ver en el curso grabación del 3 nov' })).toHaveAttribute('href', '/courses/c1/learn?item=i9');
    expect(within(item).getByText('Está publicada en el curso: elimínala desde el curso')).toBeInTheDocument();
    expect(within(item).queryByRole('button', { name: /Eliminar/ })).toBeNull();
    expect(within(item).queryByRole('button', { name: /Publicar/ })).toBeNull();
  });

  it('en un curso de solo lectura las grabaciones se ven pero no se publican ni se eliminan', async () => {
    recordings = [rec(), rec({ id: 'r2', status: 'FAILED', error: 'import-failed' }), rec({ id: 'r3', publishedItemId: 'i9' })];
    render(<RecordingsPanel eventId="e1" courseId="c1" eventTitle="Clase en vivo" readOnly />);
    const items = await screen.findAllByRole('listitem');
    expect(items).toHaveLength(3);
    expect(screen.queryByRole('button', { name: /Publicar/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /Eliminar/ })).toBeNull();
    // el consejo de eliminar desde el curso tampoco vale con el curso cerrado; el enlace al ítem publicado sí
    expect(screen.queryByText('Está publicada en el curso: elimínala desde el curso')).toBeNull();
    expect(within(items[2] as HTMLElement).getByRole('link', { name: 'Ver en el curso grabación del 3 nov' })).toHaveAttribute('href', '/courses/c1/learn?item=i9');
    // ver sigue funcionando: es una lectura
    await userEvent.click(within(items[0] as HTMLElement).getByRole('button', { name: 'Ver grabación del 3 nov' }));
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(dialog.querySelector('video')).toHaveAttribute('src', PLAYBACK_URL));
    await expectNoA11yViolations(document.body);
  });

  it('failed empty recording shows the empty label', async () => {
    recordings = [rec({ status: 'FAILED', error: 'rtk-errored', durationSeconds: null, sizeBytes: null })];
    panel();
    const item = await row();
    expect(within(item).getByText('Grabación vacía')).toBeInTheDocument();
    expect(within(item).getByRole('button', { name: 'Eliminar grabación del 3 nov' })).toBeInTheDocument();
    expect(within(item).queryByRole('button', { name: /^Ver/ })).toBeNull();
  });

  it('failed recordings with another error show the generic failure', async () => {
    recordings = [rec({ status: 'FAILED', error: 'import-failed' })];
    panel();
    expect(await within(await row()).findByText('La grabación falló')).toBeInTheDocument();
  });

  it('rows still processing offer no actions', async () => {
    recordings = [rec({ id: 'a', status: 'RECORDING' }), rec({ id: 'b', status: 'UPLOADING' }), rec({ id: 'c', status: 'IMPORTING' })];
    panel();
    const items = await screen.findAllByRole('listitem');
    expect(items).toHaveLength(3);
    expect(items.map((i) => within(i).getByText(/^(Grabando|Subiendo|Procesando)$/).textContent)).toEqual(['Grabando', 'Subiendo', 'Procesando']);
    expect(screen.queryAllByRole('button')).toHaveLength(0);
  });

  it('institution events offer no publish', async () => {
    panel({ courseId: null });
    const item = await row();
    expect(within(item).getByRole('button', { name: 'Ver grabación del 3 nov' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Publicar/ })).toBeNull();
    expect(screen.getByText(/no se publican en un curso/)).toBeInTheDocument();
  });

  it('shows an error with retry when the list cannot be loaded', async () => {
    (globalThis.fetch as ReturnType<typeof vi.fn>).mockImplementation(async () => Response.json({ status: 500, code: 'X', title: 'x' }, { status: 500 }));
    panel();
    expect(await screen.findByRole('alert')).toHaveTextContent('No se pudieron cargar las grabaciones.');
    expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
  });

  it('keeps showing the cached list when a background poll fails', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    try {
      recordings = [rec({ status: 'RECORDING', durationSeconds: null, sizeBytes: null })];
      panel();
      await screen.findByText('Grabando');
      const real = (globalThis.fetch as ReturnType<typeof vi.fn>).getMockImplementation()! as (input: RequestInfo | URL, init?: RequestInit) => Promise<Response>;
      (globalThis.fetch as ReturnType<typeof vi.fn>).mockImplementation(async (input: RequestInfo | URL, init?: RequestInit) =>
        String(input).endsWith('/tenant/events/e1/recordings') ? Response.json({ status: 500, code: 'X', title: 'x' }, { status: 500 }) : real(input, init));
      await act(async () => { await vi.advanceTimersByTimeAsync(30_000); });
      // un sondeo fallido no tira la lista que ya había: sigue la fila y, como mucho, un aviso con «Reintentar»
      expect(await screen.findByRole('alert')).toHaveTextContent('No se pudieron cargar las grabaciones.');
      expect(screen.getByText('Grabando')).toBeInTheDocument();
      expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
    } finally {
      vi.useRealTimers();
    }
  });

  describe('polling', () => {
    afterEach(() => vi.useRealTimers());

    it('polls every 30 seconds only while a row is processing', async () => {
      vi.useFakeTimers({ shouldAdvanceTime: true });
      recordings = [rec({ status: 'RECORDING', durationSeconds: null, sizeBytes: null })];
      panel();
      await screen.findByText('Grabando');
      const lists = () => count('GET', '/tenant/events/e1/recordings');
      expect(lists()).toBe(1);
      await act(async () => { await vi.advanceTimersByTimeAsync(30_000); });
      await waitFor(() => expect(lists()).toBe(2));
      recordings = [rec()];
      await act(async () => { await vi.advanceTimersByTimeAsync(30_000); });
      await screen.findByText('Lista');
      expect(lists()).toBe(3);
      // Todas terminales: se deja de preguntar.
      await act(async () => { await vi.advanceTimersByTimeAsync(120_000); });
      expect(lists()).toBe(3);
    });
  });
});
