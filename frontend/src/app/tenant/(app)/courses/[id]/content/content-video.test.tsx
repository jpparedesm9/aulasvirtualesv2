import type { CourseMaterialDto, MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import { uploadForItem } from '@/lib/material/video-uploads';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { ContentEditor } from './content-editor';
import { formatDuration, itemMeta } from './item-meta';

// The MP4 preparation (moov, codec, probe) has its own tests in lib/material/mp4; here the file goes through as is.
vi.mock('@/lib/material/mp4', () => ({ prepareVideoUpload: async (file: File) => ({ file, warnings: [], remuxed: false }), readDuration: async () => undefined }));
const { put } = vi.hoisted(() => ({ put: vi.fn() }));
vi.mock('@/lib/material/upload', async (original) => ({ ...(await original<typeof import('@/lib/material/upload')>()), putWithProgress: put }));

/** A PUT that reports half of the file and stays open until `finish` is called or it is aborted. */
function heldPut() {
  const held = { finish: () => {}, signal: undefined as AbortSignal | undefined };
  put.mockImplementation((_u: string, _h: Record<string, string>, _b: Blob, onProgress?: (p: number) => void, signal?: AbortSignal) =>
    new Promise<void>((resolve, reject) => {
      held.finish = resolve;
      held.signal = signal;
      signal?.addEventListener('abort', () => reject(new DOMException('Aborted', 'AbortError')));
      onProgress?.(50);
    }));
  return held;
}

type Call = { url: string; method: string; body?: unknown };
const section = (items: MaterialItemDto[]): MaterialSectionDto => ({ id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'DRAFT', publishAt: null, visibleToStudents: false, items });
const videoItem = (id: string, status: string, over: Partial<MaterialItemDto> = {}): MaterialItemDto => ({ id, sectionId: 's1', kind: 'VIDEO', block: 'RESOURCES', title: 'Clase 1', position: 0,
  status: 'DRAFT', publishAt: null, visibleToStudents: false, file: null, link: null, publishWhenReady: false,
  video: { videoId: 'm1', provider: 'VIDEO_SERVICE', externalId: 'vid_1', status: status as never, durationSeconds: null, thumbnailUrl: null, embedUrl: null }, ...over });
const quota = { fileBytesUsed: 0, fileBytesLimit: 1000, maxFileBytes: 500, videoBytesUsed: 0, videoBytesLimit: 1000, maxVideoBytes: 100, videoProvider: 'VIDEO_SERVICE' };
const ticket = (itemId: string) => ({ provider: 'VIDEO_SERVICE', itemId, videoId: 'm1', uploadUrl: 'https://bucket.test/put', headers: { 'Content-Type': 'video/mp4' },
  expiresAt: new Date(Date.now() + 3_600_000).toISOString() });

function mockApi(calls: Call[], opts: { items?: () => MaterialItemDto[]; upload?: () => Response; quota?: Record<string, unknown>; del?: (n: number) => Response } = {}) {
  let deletes = 0;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = init?.method ?? 'GET';
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (method === 'GET' && url.endsWith('/material')) {
      const m: CourseMaterialDto = { courseId: 'c1', canEdit: true, sections: [section(opts.items?.() ?? [])] };
      return Response.json(m);
    }
    if (method === 'GET' && url.endsWith('/material/quota')) return Response.json(opts.quota ?? quota);
    if (url.endsWith('/material/video-uploads')) return opts.upload?.() ?? Response.json(ticket('v1'), { status: 201 });
    if (method === 'DELETE') return opts.del?.(++deletes) ?? new Response(null, { status: 204 });
    return Response.json(videoItem('v9', 'PROCESSING'));
  });
}

async function openFileDialog() {
  await userEvent.click(await screen.findByRole('button', { name: 'Agregar a «Unidad 1»' }));
  await userEvent.click(await screen.findByRole('menuitem', { name: 'Archivo' }));
  return screen.findByRole('dialog');
}

describe('menú «Agregar» — vídeo', () => {
  it('ofrece «Vídeo» y abre el diálogo de subida de vídeo', async () => {
    vi.restoreAllMocks();
    mockApi([]);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Agregar a «Unidad 1»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Vídeo' }));
    expect(await screen.findByRole('dialog', { name: 'Subir vídeo' })).toBeInTheDocument();
  });
});

/** Uploads «Clase_1.mp4» (item v1) and waits until the row shows the progress bar. */
async function startUpload(calls: Call[], del?: (n: number) => Response) {
  const held = heldPut();
  let status: 'none' | 'CREATED' | 'PROCESSING' = 'none';
  mockApi(calls, { items: () => (status === 'none' ? [] : [videoItem('v1', status)]), upload: () => { status = 'CREATED'; return Response.json(ticket('v1'), { status: 201 }); }, del });
  const view = render(<ContentEditor courseId="c1" timezone="UTC" />);
  const dialog = await openFileDialog();
  await userEvent.upload(within(dialog).getByLabelText(/^Archivo/), new File(['x'.repeat(10)], 'Clase_1.mp4', { type: 'video/mp4' }));
  await userEvent.click(within(dialog).getByRole('button', { name: 'Subir' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  await screen.findByRole('progressbar', { name: 'Progreso de la subida de «Clase 1»' });
  /** Ends the PUT: from now on the server reports the video as processing. */
  const finish = () => { status = 'PROCESSING'; held.finish(); };
  return { view, held, finish };
}

describe('formatDuration / itemMeta', () => {
  it('shows the hosted video length and nothing while it is unknown', () => {
    expect(formatDuration(75)).toBe('1:15');
    expect(formatDuration(3725)).toBe('1:02:05');
    expect(formatDuration(-3)).toBe('0:00');
    expect(itemMeta(videoItem('v1', 'READY', { video: { ...videoItem('v1', 'READY').video!, durationSeconds: 75 } }))).toBe('1:15');
    expect(itemMeta(videoItem('v1', 'PROCESSING'))).toBe('');
  });
});

describe('ContentEditor — vídeo', () => {
  beforeEach(() => { vi.restoreAllMocks(); put.mockReset(); heldPut(); });
  afterEach(() => { for (const id of ['v1', 'v2', 'v3']) uploadForItem(id)?.cancel(); });

  it('uploads a video straight to the video service and shows its progress in the row', async () => {
    const calls: Call[] = [];
    let created = false;
    mockApi(calls, { items: () => (created ? [videoItem('v1', 'CREATED')] : []), upload: () => { created = true; return Response.json(ticket('v1'), { status: 201 }); } });
    const { container } = render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openFileDialog();
    await userEvent.upload(within(dialog).getByLabelText(/^Archivo/), new File(['x'.repeat(10)], 'Clase_1.mp4', { type: 'video/mp4' }));
    expect(within(dialog).getByText(/Se subirá a la biblioteca de vídeo/)).toBeInTheDocument();
    expect(dialog).toHaveAccessibleDescription(/Máximo 100 B por vídeo/);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Subir' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(calls.find((c) => c.url.endsWith('/material/video-uploads'))?.body)
      .toEqual({ sectionId: 's1', title: 'Clase 1', filename: 'Clase_1.mp4', sizeBytes: 10, contentType: 'video/mp4', block: 'RESOURCES' });
    const bar = await screen.findByRole('progressbar', { name: 'Progreso de la subida de «Clase 1»' });
    await waitFor(() => expect(bar).toHaveAttribute('aria-valuenow', '50'));
    expect(screen.queryByRole('button', { name: /Pausar la subida/ })).toBeNull();
    expect(screen.getByRole('button', { name: 'Cancelar la subida de «Clase 1»' })).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('without a video library the teacher sees a clear notice and nothing is uploaded', async () => {
    const calls: Call[] = [];
    mockApi(calls, { upload: () => Response.json({ status: 409, code: 'MEDIA_NOT_CONFIGURED', detail: 'x' },
      { status: 409, headers: { 'content-type': 'application/problem+json' } }) });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openFileDialog();
    await userEvent.upload(within(dialog).getByLabelText(/^Archivo/), new File(['x'], 'clase.mp4', { type: 'video/mp4' }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Subir' }));
    expect(await within(dialog).findByText(/La biblioteca de vídeo no está activada/)).toBeInTheDocument();
    expect(within(dialog).queryByText(/Se subirá a la biblioteca de vídeo/)).toBeNull();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(put).not.toHaveBeenCalled();
  });

  it('checks the video limits before asking for an upload', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openFileDialog();
    await userEvent.upload(within(dialog).getByLabelText(/^Archivo/), new File(['x'.repeat(200)], 'larga.mp4', { type: 'video/mp4' }));
    expect(within(dialog).getByText('El vídeo supera el máximo de 100 B.')).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Subir' }));
    expect(calls.some((c) => c.url.endsWith('/material/video-uploads'))).toBe(false);
  });

  it('checks the institution video quota, not the file quota', async () => {
    const calls: Call[] = [];
    mockApi(calls, { quota: { ...quota, videoBytesUsed: 995 } });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openFileDialog();
    await userEvent.upload(within(dialog).getByLabelText(/^Archivo/), new File(['x'.repeat(10)], 'clase.mp4', { type: 'video/mp4' }));
    expect(within(dialog).getByText('No queda espacio para vídeos: disponibles 5 B.')).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Subir' }));
    expect(calls.some((c) => c.url.endsWith('/material/video-uploads'))).toBe(false);
    expect(put).not.toHaveBeenCalled();
  });

  it('shows the processing state and lets the teacher publish when ready', async () => {
    const calls: Call[] = [];
    mockApi(calls, { items: () => [videoItem('v2', 'PROCESSING')] });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    expect(await screen.findByText('Procesando')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Acciones de «Clase 1»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Publicar cuando esté listo' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/items/v2/publish-when-ready', method: 'PUT', body: { enabled: true } }));
  });

  it.each([
    ['a published item', videoItem('v2', 'PROCESSING', { status: 'PUBLISHED', visibleToStudents: true })],
    ['a ready video', videoItem('v2', 'READY')],
    ['a failed video', videoItem('v2', 'FAILED')],
  ])('only drafts with a video still on its way offer «Publicar cuando esté listo» (not %s)', async (_case, item) => {
    mockApi([], { items: () => [item] });
    const { unmount } = render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Acciones de «Clase 1»' }));
    await screen.findByRole('menu');
    expect(screen.queryByRole('menuitem', { name: 'Publicar cuando esté listo' })).toBeNull();
    unmount();
  });

  it('a failed video hides the auto-publish mark but still lets the teacher turn it off', async () => {
    const calls: Call[] = [];
    mockApi(calls, { items: () => [videoItem('v2', 'FAILED', { publishWhenReady: true })] });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    expect(await screen.findByText('Error al procesar')).toBeInTheDocument();
    expect(screen.queryByText('Se publica al estar listo')).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Acciones de «Clase 1»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'No publicar automáticamente' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/items/v2/publish-when-ready', method: 'PUT', body: { enabled: false } }));
  });

  it('warns in text when the video quota is full', async () => {
    mockApi([], { quota: { ...quota, videoBytesUsed: 1000 } });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    expect(await screen.findByText('Se alcanzó la cuota de vídeo de la institución.')).toBeInTheDocument();
  });

  it('marks the items that will publish themselves and shows the video quota', async () => {
    mockApi([], { items: () => [videoItem('v3', 'PROCESSING', { publishWhenReady: true })], quota: { ...quota, videoBytesUsed: 900 } });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    expect(await screen.findByText('Se publica al estar listo')).toBeInTheDocument();
    await userEvent.click(await screen.findByRole('button', { name: /^Espacio usado/ }));
    const meter = await screen.findByRole('meter', { name: 'Espacio de vídeo de la institución' });
    expect(meter).toHaveAttribute('aria-valuetext', '900 B de 1000 B');
    expect(screen.getByText('Queda poco espacio para vídeos.')).toBeInTheDocument();
  });

  it('once the bytes are in the video service the row offers «Descartar», never «Cancelar», and dismissing deletes nothing', async () => {
    const calls: Call[] = [];
    const { held, finish } = await startUpload(calls);
    finish();
    expect(await screen.findByText('Procesando el vídeo…')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Cancelar la subida de «Clase 1»' })).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Descartar «Clase 1» de las subidas' }));
    expect(await screen.findByText('Procesando')).toBeInTheDocument();
    expect(screen.queryByText('Procesando el vídeo…')).toBeNull();
    expect(calls.some((c) => c.method === 'DELETE')).toBe(false);
    expect(held.signal?.aborted).toBe(false);
    // The button disappears: focus goes back to the row menu, not to the body.
    expect(screen.getByRole('button', { name: 'Acciones de «Clase 1»' })).toHaveFocus();
  });

  it('deleting an item with an upload in progress also stops the upload', async () => {
    const calls: Call[] = [];
    const { held } = await startUpload(calls);
    await userEvent.click(screen.getByRole('button', { name: 'Acciones de «Clase 1»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Eliminar' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Eliminar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/items/v1', method: 'DELETE', body: undefined }));
    await waitFor(() => expect(held.signal?.aborted).toBe(true));
    await waitFor(() => expect(screen.queryByRole('progressbar', { name: 'Progreso de la subida de «Clase 1»' })).toBeNull());
  });

  it('deleting a section also stops the uploads of its items', async () => {
    const calls: Call[] = [];
    const { held } = await startUpload(calls);
    await userEvent.click(screen.getByRole('button', { name: 'Acciones de la unidad «Unidad 1»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Eliminar' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Eliminar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/sections/s1', method: 'DELETE', body: undefined }));
    await waitFor(() => expect(held.signal?.aborted).toBe(true));
    expect(uploadForItem('v1')).toBeUndefined();
  });

  it('deletes through the menu first: the repeated DELETE of the stopped upload (404) shows no error', async () => {
    const calls: Call[] = [];
    await startUpload(calls, (n) => (n === 1 ? new Response(null, { status: 204 })
      : Response.json({ status: 404, code: 'NOT_FOUND', detail: 'El ítem ya no existe' }, { status: 404, headers: { 'content-type': 'application/problem+json' } })));
    await userEvent.click(screen.getByRole('button', { name: 'Acciones de «Clase 1»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Eliminar' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Eliminar' }));
    await waitFor(() => expect(calls.filter((c) => c.method === 'DELETE')).toHaveLength(2));
    expect(await screen.findByText('Eliminado')).toBeInTheDocument();
    expect(screen.queryByText('El ítem ya no existe')).toBeNull();
    expect(screen.queryByRole('alertdialog')).toBeNull();
  });
  const mockPreview = (calls: Call[], status: string) => vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    calls.push({ url, method: init?.method ?? 'GET' });
    if (url.endsWith('/playback')) return Response.json({ type: 'iframe', protocol: 'video-service', playerOrigin: 'https://video.test', url: null, embedUrl: 'https://video.test/embed/vid_1?t=x', expiresAt: new Date(Date.now() + 900_000).toISOString() });
    if (url.endsWith('/material/quota')) return Response.json(quota);
    return Response.json({ courseId: 'c1', canEdit: true, sections: [section([videoItem('v4', status)])] });
  });

  it('lets the teacher preview a ready video before publishing it', async () => {
    const calls: Call[] = [];
    mockPreview(calls, 'READY');
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Acciones de «Clase 1»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Ver vídeo' }));
    const dialog = await screen.findByRole('dialog', { name: 'Vista previa: Clase 1' });
    expect(await within(dialog).findByTitle('Vídeo: Clase 1')).toHaveAttribute('src', expect.stringContaining('https://video.test/embed/vid_1'));
    expect(calls.some((c) => c.url === '/bff/tenant/items/v4/playback')).toBe(true);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cerrar' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(screen.queryByTitle('Vídeo: Clase 1')).toBeNull();
    await waitFor(() => expect(screen.getByRole('button', { name: 'Acciones de «Clase 1»' })).toHaveFocus());
  });

  it('offers no preview until the video is ready', async () => {
    const calls: Call[] = [];
    mockPreview(calls, 'PROCESSING');
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Acciones de «Clase 1»' }));
    await screen.findByRole('menuitem', { name: 'Eliminar' });
    expect(screen.queryByRole('menuitem', { name: 'Ver vídeo' })).toBeNull();
  });
});

describe('Vídeo directo a S3', () => {
  beforeEach(() => { vi.restoreAllMocks(); put.mockReset(); });
  const s3Quota = { ...quota, maxVideoBytes: 1_073_741_824, videoProvider: 'S3' };
  const s3Item = (status: string): MaterialItemDto => ({ ...videoItem('v1', status), video: { ...videoItem('v1', status).video!, provider: 'S3', externalId: 'a-1' } });

  it('describes the S3 path and rejects other formats before asking for a ticket', async () => {
    const calls: Call[] = [];
    mockApi(calls, { quota: s3Quota });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openFileDialog();
    await userEvent.upload(within(dialog).getByLabelText(/^Archivo/), new File(['x'], 'clase.mov', { type: 'video/quicktime' }));
    expect(await within(dialog).findByText(/Este formato de vídeo no se puede subir/)).toBeInTheDocument();
    expect(within(dialog).getByText(/Vídeos en MP4 \(H\.264 y AAC\) o WebM, hasta 1\.00 GB por vídeo/)).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Subir' }));
    expect(calls.some((c) => c.url.endsWith('/material/video-uploads'))).toBe(false);
  });

  it('uploads an MP4 to S3 from the row without offering pause and completes it', async () => {
    let finish: () => void = () => undefined;
    put.mockImplementation(() => new Promise<void>((resolve) => { finish = resolve; }));
    let state: 'none' | 'created' | 'ready' = 'none';
    const calls: Call[] = [];
    const ticket = { provider: 'S3', itemId: 'v1', assetId: 'a-1', uploadUrl: 'https://s3.test/put', headers: { 'Content-Type': 'video/mp4' },
      expiresAt: new Date(Date.now() + 600_000).toISOString() };
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      const method = init?.method ?? 'GET';
      calls.push({ url, method });
      if (method === 'GET' && url.endsWith('/material')) {
        const items = state === 'none' ? [] : [s3Item(state === 'ready' ? 'READY' : 'CREATED')];
        return Response.json({ courseId: 'c1', canEdit: true, sections: [section(items)] });
      }
      if (method === 'GET' && url.endsWith('/material/quota')) return Response.json(s3Quota);
      if (url.endsWith('/material/video-uploads')) { state = 'created'; return Response.json(ticket, { status: 201 }); }
      if (url.endsWith('/video-upload/complete')) { state = 'ready'; return Response.json(s3Item('READY')); }
      return new Response(null, { status: 204 });
    });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openFileDialog();
    await userEvent.upload(within(dialog).getByLabelText(/^Archivo/), new File(['x'.repeat(10)], 'Clase_1.mp4', { type: 'video/mp4' }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Subir' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    await screen.findByRole('progressbar');
    expect(screen.queryByRole('button', { name: /Pausar la subida/ })).toBeNull();
    expect(screen.getByRole('button', { name: /Cancelar la subida/ })).toBeInTheDocument();
    finish();
    await waitFor(() => expect(calls.some((c) => c.url.endsWith('/video-upload/complete'))).toBe(true));
    await waitFor(() => expect(screen.queryByRole('progressbar')).toBeNull());
  });

  it('offers «Ver vídeo» for a ready S3 video', async () => {
    mockApi([], { items: () => [s3Item('READY')], quota: s3Quota });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Acciones de «Clase 1»' }));
    expect(await screen.findByRole('menuitem', { name: 'Ver vídeo' })).toBeInTheDocument();
  });

  it('flags an S3 upload that never finished (page reloaded mid-PUT) and does not offer to publish it when ready', async () => {
    mockApi([], { items: () => [s3Item('CREATED')], quota: s3Quota });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    expect(await screen.findByText('Subida interrumpida')).toBeInTheDocument();
    expect(screen.queryByText('Esperando la subida')).toBeNull();
    await userEvent.click(await screen.findByRole('button', { name: 'Acciones de «Clase 1»' }));
    await screen.findByRole('menuitem', { name: 'Eliminar' });                       // it can be removed to free the reserved quota
    expect(screen.queryByRole('menuitem', { name: /Publicar cuando esté listo/ })).toBeNull();
  });

  it('flags a video-service upload that never finished (page reloaded mid-PUT)', async () => {
    const serviceItem: MaterialItemDto = { ...videoItem('v1', 'CREATED'), video: { ...videoItem('v1', 'CREATED').video!, provider: 'VIDEO_SERVICE', externalId: 'vid_1' } };
    mockApi([], { items: () => [serviceItem], quota: { ...quota, videoProvider: 'VIDEO_SERVICE' } });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    expect(await screen.findByText('Subida interrumpida')).toBeInTheDocument();
    expect(screen.queryByText('Esperando la subida')).toBeNull();
  });

  it('shows a hosted video duration once visually (thumbnail), keeping it only for screen readers in the meta line', async () => {
    const video = { ...videoItem('v1', 'READY').video!, durationSeconds: 75 };
    mockApi([], { items: () => [videoItem('v1', 'READY', { video })] });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const row = (await screen.findByText('Clase 1')).closest('[data-item-id]') as HTMLElement;
    const matches = within(row).getAllByText('1:15');
    expect(matches).toHaveLength(2);
    const visible = matches.filter((el) => !el.classList.contains('sr-only') && el.getAttribute('aria-hidden') !== 'true');
    expect(visible).toHaveLength(0);
  });
});
