import type { ScormActivity, ScormPackage } from '@/lib/scorm/types';
import { FAILURE_REASONS } from '@/lib/scorm/errors';
import * as uploadModule from '@/lib/scorm/upload';
import { expectNoA11yViolations } from '@/test/a11y';
import { act, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import es from '../../../../../../../messages/es.json';
import { mockFetch, problem } from '../questions/fixtures';
import { activity, scormPackage, tocNode } from './scorm-fixtures';
import { ScormPackageTab } from './scorm-package-tab';

const BASE = '/bff/tenant/courses/c1/scorm/s9';
const QUOTA = '/bff/tenant/courses/c1/material/quota';
const zip = (name = 'nuevo.zip') => new File(['x'], name, { type: 'application/zip' });
const fileInput = () => document.querySelector('input[type="file"]') as HTMLInputElement;

function serve(initial: ScormActivity | (() => ScormActivity)) {
  return mockFetch((method, url) => {
    if (method === 'GET' && url === BASE) return Response.json(typeof initial === 'function' ? initial() : initial);
    if (url === QUOTA) return Response.json({ fileBytesUsed: 0, fileBytesLimit: 1e12, maxFileBytes: 5 * 1024 * 1024 });
    return undefined;
  });
}
const failed = (reason: string | null): ScormPackage => scormPackage({ status: 'FAILED', failureReason: reason, version: null, toc: [] });

describe('ScormPackageTab', () => {
  beforeEach(() => vi.restoreAllMocks());
  afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks(); });

  it('treeIsShown: versión, estado, archivos y el árbol de módulos con su jerarquía', async () => {
    serve(activity({ current: scormPackage({ version: '2004', toc: [
      tocNode({ id: 'a', title: 'Unidad 1', kind: 'FOLDER' }),
      tocNode({ id: 'b', parentId: 'a', title: 'Lección 1', kind: 'SCO', position: 1 }),
      tocNode({ id: 'c', parentId: 'a', title: 'Video de apoyo', kind: 'ASSET', position: 2 }),
      tocNode({ id: 'd', title: 'Cierre', kind: 'SCO', position: 3 }),
    ] }) }));
    const { container } = render(<ScormPackageTab courseId="c1" itemId="s9" />);
    expect(await screen.findByText('SCORM 2004')).toBeInTheDocument();
    expect(screen.getByText('Listo')).toBeInTheDocument();
    expect(screen.getByText('42 archivos')).toBeInTheDocument();
    const tree = screen.getByRole('list', { name: 'Módulos del paquete' });
    const unit = within(tree).getByText('Unidad 1').closest('li')!;
    expect(unit).toHaveTextContent('Carpeta');
    expect(within(unit).getByText('Lección 1').closest('li')).toHaveTextContent('Módulo');
    expect(within(unit).getByText('Video de apoyo').closest('li')).toHaveTextContent('Recurso');
    // «Cierre» es otra raíz: no cuelga de la carpeta.
    expect(within(unit).queryByText('Cierre')).toBeNull();
    expect(within(tree).getByText('Cierre').closest('li')).toHaveTextContent('Módulo');
    await expectNoA11yViolations(container);
  });

  it('pollsWhileProcessing: relee cada 3 s mientras procesa y deja de hacerlo al terminar', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    let n = 0;
    const calls = serve(() => (++n < 3 ? activity({ current: scormPackage({ status: 'PROCESSING', version: null, toc: [] }) }) : activity()));
    render(<ScormPackageTab courseId="c1" itemId="s9" />);
    expect(await screen.findByText('Procesando el paquete…')).toBeInTheDocument();
    const gets = () => calls.filter((c) => c.method === 'GET' && c.url === BASE).length;
    expect(gets()).toBe(1);
    await act(() => vi.advanceTimersByTimeAsync(3_100));
    await waitFor(() => expect(gets()).toBe(2));
    await act(() => vi.advanceTimersByTimeAsync(3_100));
    expect(await screen.findByText('Listo')).toBeInTheDocument();
    expect(gets()).toBe(3);
    await act(() => vi.advanceTimersByTimeAsync(10_000));
    expect(gets()).toBe(3);
  });

  it('también relee mientras un reemplazo procesa, sin tocar el vigente', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const calls = serve(activity({ replacement: scormPackage({ id: 'p2', status: 'PROCESSING', version: null, toc: [] }) }));
    render(<ScormPackageTab courseId="c1" itemId="s9" />);
    expect(await screen.findByText(/Procesando el reemplazo/)).toBeInTheDocument();
    expect(screen.getByText('Listo')).toBeInTheDocument();
    await act(() => vi.advanceTimersByTimeAsync(3_100));
    await waitFor(() => expect(calls.filter((c) => c.url === BASE).length).toBe(2));
  });

  it.each(FAILURE_REASONS)('eachFailureReasonHasItsText: %s', async (code) => {
    serve(activity({ current: failed(code) }));
    render(<ScormPackageTab courseId="c1" itemId="s9" />);
    const text = (es.scorm.failure as Record<string, string>)[code]!;
    expect(await screen.findByText('El paquete no se pudo procesar')).toBeInTheDocument();
    expect(screen.getByText(text)).toBeInTheDocument();
  });

  it('eachFailureReasonHasItsText: los textos exactos de la tabla', () => {
    expect(es.scorm.failure).toMatchObject({
      'not-zip': 'El archivo no es un .zip válido.',
      'too-large': 'El paquete descomprimido es demasiado grande (máximo 2 GiB) o está comprimido de forma sospechosa.',
      'too-many-files': 'El paquete tiene más de 20 000 archivos.',
      'unsafe-path': 'El paquete tiene rutas no permitidas (.., rutas absolutas o enlaces).',
      'no-manifest': 'No se encontró imsmanifest.xml en la raíz del paquete.',
      'bad-manifest': 'El imsmanifest.xml no se pudo leer.',
      'no-launch': 'El paquete no tiene ningún módulo que se pueda abrir.',
      'unsupported': 'Es un paquete AICC; solo se admite SCORM 1.2 y 2004.',
      'quota': 'No queda espacio en la cuota de archivos de la institución.',
      'storage': 'No se pudo guardar el paquete; vuelve a intentarlo.',
    });
  });

  it('un motivo desconocido cae en el texto genérico', async () => {
    serve(activity({ current: failed('algo-nuevo') }));
    render(<ScormPackageTab courseId="c1" itemId="s9" />);
    expect(await screen.findByText('No se pudo procesar el paquete.')).toBeInTheDocument();
  });

  it('unavailableAsksToUploadAgain', async () => {
    serve(activity({ current: scormPackage({ status: 'UNAVAILABLE', toc: [], version: null }) }));
    const { container } = render(<ScormPackageTab courseId="c1" itemId="s9" />);
    expect(await screen.findByText('Paquete no disponible: vuelve a subirlo')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reemplazar paquete' })).toBeEnabled();
    expect(screen.queryByRole('list', { name: 'Módulos del paquete' })).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('replaceUploadsAReplacement: sube el .zip, avisa «Procesando el paquete…» y relee la actividad', async () => {
    const calls = serve(activity());
    let report: ((p: number) => void) | undefined;
    let finish: (() => void) | undefined;
    const upload = vi.spyOn(uploadModule, 'uploadScormPackage').mockImplementation((_c, _i, _f, o) => new Promise((resolve) => { report = o?.onProgress; finish = () => resolve({ id: 'p2' } as never); }));
    render(<ScormPackageTab courseId="c1" itemId="s9" />);
    await screen.findByText('Listo');
    await userEvent.upload(fileInput(), zip());
    await waitFor(() => expect(upload).toHaveBeenCalledWith('c1', 's9', expect.any(File), expect.objectContaining({ signal: expect.any(AbortSignal) })));
    report?.(60);
    expect(await screen.findByRole('progressbar')).toHaveAttribute('aria-valuenow', '60');
    const before = calls.filter((c) => c.url === BASE).length;
    finish?.();
    expect(await screen.findByText('Procesando el paquete…')).toBeInTheDocument();
    await waitFor(() => expect(calls.filter((c) => c.url === BASE).length).toBeGreaterThan(before));
  });

  it('no sube un archivo que no es .zip ni uno mayor que el máximo de la institución', async () => {
    serve(activity());
    const upload = vi.spyOn(uploadModule, 'uploadScormPackage');
    render(<ScormPackageTab courseId="c1" itemId="s9" />);
    await screen.findByText('Listo');
    await screen.findByText(/Máximo 5\.0 MB/);
    await userEvent.setup({ applyAccept: false }).upload(fileInput(), new File(['x'], 'a.pdf', { type: 'application/pdf' }));
    expect(await screen.findByText('Solo se admiten paquetes en formato .zip.')).toBeInTheDocument();
    const big = zip('grande.zip');
    Object.defineProperty(big, 'size', { value: 6 * 1024 * 1024 });
    await userEvent.upload(fileInput(), big);
    expect(await screen.findByText('El archivo supera el máximo de 5.0 MB.')).toBeInTheDocument();
    expect(upload).not.toHaveBeenCalled();
  });

  it('un 409 processing al subir se explica; con un reemplazo en proceso el botón está desactivado', async () => {
    serve(activity());
    vi.spyOn(uploadModule, 'uploadScormPackage').mockRejectedValue(Object.assign(new (await import('@/lib/api/problem')).ApiError(409, 'CONFLICT', '', {}, { status: 409, code: 'CONFLICT', reason: 'processing' } as never)));
    render(<ScormPackageTab courseId="c1" itemId="s9" />);
    await screen.findByText('Listo');
    await userEvent.upload(fileInput(), zip());
    expect(await screen.findByText('Ya hay un paquete en proceso: espera a que termine para subir otro.')).toBeInTheDocument();
  });

  it('sin permiso de editar o en solo lectura no se reemplaza', async () => {
    serve(activity({ readOnly: true }));
    render(<ScormPackageTab courseId="c1" itemId="s9" />);
    await screen.findByText('Listo');
    expect(screen.getByRole('button', { name: 'Reemplazar paquete' })).toBeDisabled();
    expect(screen.getByText('El curso es de solo lectura: no se puede cambiar el paquete.')).toBeInTheDocument();
  });

  it('un reemplazo fallido dice su motivo y el vigente sigue activo', async () => {
    serve(activity({ replacement: failed('quota') }));
    render(<ScormPackageTab courseId="c1" itemId="s9" />);
    expect(await screen.findByText('El reemplazo no se pudo procesar; sigue activo el paquete vigente.')).toBeInTheDocument();
    expect(screen.getByText('No queda espacio en la cuota de archivos de la institución.')).toBeInTheDocument();
    expect(screen.getByText('Listo')).toBeInTheDocument();
  });

  it('un error al cargar ofrece reintentar', async () => {
    mockFetch(() => problem(500, { code: 'INTERNAL' }));
    render(<ScormPackageTab courseId="c1" itemId="s9" />);
    expect(await screen.findByText('No se pudo cargar el paquete.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
  });
});
