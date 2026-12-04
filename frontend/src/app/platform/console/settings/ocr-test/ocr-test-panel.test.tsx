import { api } from '@/lib/api/client';
import type { DocumentTestDetail, DocumentTestList, DocumentTestSummary } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { act, fireEvent, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { OcrTestPanel } from './ocr-test-panel';

const LIST = 'platform/documents/tests';

const done: DocumentTestSummary = {
  id: '11111111-1111-1111-1111-111111111111', filename: 'apuntes.pdf', sizeBytes: 1000, status: 'READY', ocr: true, pages: 3,
  imageCount: 1, durationMs: 42_000, errorCode: null, errorMessage: null, createdAt: '2026-12-04T10:00:00Z',
};
const running: DocumentTestSummary = { ...done, status: 'PROCESSING', pages: null, imageCount: null, durationMs: null };
const failed: DocumentTestSummary = {
  ...done, id: '22222222-2222-2222-2222-222222222222', filename: 'cifrado.pdf', status: 'FAILED', pages: null,
  errorCode: 'ENCRYPTED', errorMessage: 'the PDF is encrypted',
};
const list = (...items: DocumentTestSummary[]): DocumentTestList => ({ configured: true, defaultOcr: true, items });
const detail: DocumentTestDetail = {
  summary: done, markdownPreview: '# Título\n<img src=x onerror=alert(1)>', markdownTruncated: true, jsonPreview: '{"pages":[1]}',
  jsonTruncated: false, images: [{ name: 'abc.png', url: 'https://s3.example.test/prv/abc.png?sig=1' }], warnings: ['OCR_SKIPPED: pages 1'],
  markdownUrl: 'https://s3.example.test/prv/document.md?sig=2', jsonUrl: 'https://s3.example.test/prv/document.json?sig=3',
};

const pdf = (size = 10) => new File([new Uint8Array(size)], 'apuntes.pdf', { type: 'application/pdf' });

describe('OcrTestPanel', () => {
  beforeEach(() => vi.restoreAllMocks());
  afterEach(() => vi.useRealTimers());

  it('without a key says what is missing and links to the connection screen', () => {
    render(<OcrTestPanel initial={{ configured: false, defaultOcr: true, items: [] }} />);
    expect(screen.getByText(/Falta la clave de documentos/)).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Ir a Servicio de vídeo' })).toHaveAttribute('href', '/console/settings/video-service');
    expect(screen.queryByRole('button', { name: 'Probar' })).toBeNull();
  });

  it('uploads the file with the OCR choice of this test', async () => {
    const post = vi.spyOn(api, 'post').mockResolvedValue(running);
    vi.spyOn(api, 'get').mockResolvedValue(list(running));
    const { container } = render(<OcrTestPanel initial={list()} />);
    expect(screen.getByText('Todavía no hay pruebas.')).toBeInTheDocument();
    await expectNoA11yViolations(container);
    await userEvent.upload(screen.getByLabelText(/^Archivo/), pdf());
    await userEvent.click(screen.getByRole('switch', { name: 'Usar OCR en esta prueba' }));
    await userEvent.click(screen.getByRole('button', { name: 'Probar' }));

    expect(post).toHaveBeenCalledWith(LIST, expect.any(FormData));
    const body = post.mock.calls[0]![1] as FormData;
    expect((body.get('file') as File).name).toBe('apuntes.pdf');
    expect(body.get('ocr')).toBe('false');
    expect(await screen.findByText('En proceso')).toBeInTheDocument();
  });

  it('says that a test failed at submission instead of announcing it was sent, and opens it', async () => {
    const rejected: DocumentTestSummary = { ...failed, errorCode: 'OCR_NOT_AVAILABLE', errorMessage: 'HTTP 422' };
    vi.spyOn(api, 'post').mockResolvedValue(rejected);
    vi.spyOn(api, 'get').mockImplementation((async (path: string) => (path === LIST
      ? list(rejected)
      : { ...detail, summary: rejected, markdownPreview: null, jsonPreview: null, images: [], warnings: [], markdownUrl: null, jsonUrl: null })) as typeof api.get);
    render(<OcrTestPanel initial={list()} />);
    await userEvent.upload(screen.getByLabelText(/^Archivo/), pdf());
    await userEvent.click(screen.getByRole('button', { name: 'Probar' }));

    expect(await screen.findByText('Código: OCR_NOT_AVAILABLE')).toBeInTheDocument();
    expect(screen.getAllByText('La prueba falló').length).toBeGreaterThan(0);
    expect(screen.queryByText('Archivo enviado')).toBeNull();
  });

  it('rejects a file over 10 MB without sending it', async () => {
    const post = vi.spyOn(api, 'post');
    render(<OcrTestPanel initial={list()} />);
    await userEvent.upload(screen.getByLabelText(/^Archivo/), pdf(10 * 1024 * 1024 + 1));
    await userEvent.click(screen.getByRole('button', { name: 'Probar' }));

    expect(screen.getByText('El archivo supera los 10 MB.')).toBeInTheDocument();
    expect(post).not.toHaveBeenCalled();
  });

  it('polls every 5 seconds while a test is running and then stops', async () => {
    vi.useFakeTimers();
    const get = vi.spyOn(api, 'get').mockResolvedValueOnce(list(running)).mockResolvedValue(list(done));
    render(<OcrTestPanel initial={list(running)} />);
    expect(get).not.toHaveBeenCalled();

    await act(() => vi.advanceTimersByTimeAsync(5_000));
    expect(get).toHaveBeenCalledTimes(1);
    expect(get).toHaveBeenCalledWith(LIST);
    await act(() => vi.advanceTimersByTimeAsync(5_000));
    expect(get).toHaveBeenCalledTimes(2);
    expect(screen.getByText('Lista')).toBeInTheDocument();

    await act(() => vi.advanceTimersByTimeAsync(30_000));
    expect(get).toHaveBeenCalledTimes(2);
  });

  it('shows everything a ready test returned, without interpreting the Markdown', async () => {
    const get = vi.spyOn(api, 'get').mockResolvedValue(detail);
    const { container } = render(<OcrTestPanel initial={list(done)} />);
    fireEvent.click(screen.getByRole('button', { name: 'Ver apuntes.pdf' }));

    expect(await screen.findByText('OCR_SKIPPED: pages 1')).toBeInTheDocument();
    expect(get).toHaveBeenCalledWith(`${LIST}/${done.id}`);
    const pre = container.querySelector('pre')!;
    expect(pre.textContent).toBe(detail.markdownPreview);
    expect(pre.querySelector('img')).toBeNull();
    expect(screen.getByText(/Se muestran los primeros 200 KB/)).toBeInTheDocument();
    expect(screen.getByRole('img', { name: 'abc.png' })).toHaveAttribute('src', detail.images[0]!.url);
    const json = screen.getByText('JSON').closest('details')!;
    expect(json).not.toHaveAttribute('open');
    expect(json).toHaveTextContent('{"pages":[1]}');
    expect(screen.getByRole('link', { name: 'Descargar document.md' })).toHaveAttribute('href', detail.markdownUrl!);
    expect(screen.getByRole('link', { name: 'Descargar document.json' })).toHaveAttribute('href', detail.jsonUrl!);
  });

  it('shows the code and the reason of a failed test', async () => {
    vi.spyOn(api, 'get').mockResolvedValue({ ...detail, summary: failed, markdownPreview: null, jsonPreview: null, images: [], warnings: [], markdownUrl: null, jsonUrl: null });
    render(<OcrTestPanel initial={list(failed)} />);
    fireEvent.click(screen.getByRole('button', { name: 'Ver cifrado.pdf' }));

    expect(await screen.findByText('Código: ENCRYPTED')).toBeInTheDocument();
    expect(screen.getByText('Motivo: the PDF is encrypted')).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Descargar document.md' })).toBeNull();
  });

  it('asks before deleting a test', async () => {
    const del = vi.spyOn(api, 'delete').mockResolvedValue(undefined);
    vi.spyOn(api, 'get').mockResolvedValue(list());
    render(<OcrTestPanel initial={list(done)} />);
    await userEvent.click(screen.getByRole('button', { name: 'Borrar apuntes.pdf' }));
    expect(del).not.toHaveBeenCalled();
    await userEvent.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Borrar' }));

    expect(del).toHaveBeenCalledWith(`${LIST}/${done.id}`);
    await waitFor(() => expect(screen.getByText('Todavía no hay pruebas.')).toBeInTheDocument());
  });
});
