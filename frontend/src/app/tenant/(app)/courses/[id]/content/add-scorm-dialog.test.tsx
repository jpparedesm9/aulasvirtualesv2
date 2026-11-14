import { useState } from 'react';
import * as uploadModule from '@/lib/scorm/upload';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { mockFetch, problem } from '../questions/fixtures';
import { AddScormDialog } from './add-scorm-dialog';

const BASE = '/bff/tenant/courses/c1/scorm';
const QUOTA = '/bff/tenant/courses/c1/material/quota';
const zip = (name = 'curso.zip', type = 'application/zip', size = 3) => { const f = new File(['x'], name, { type }); Object.defineProperty(f, 'size', { value: size }); return f; };

function Host({ block }: { block?: 'PROJECT' }) {
  const [open, setOpen] = useState(true);
  return <><span data-testid="state">{open ? 'abierto' : 'cerrado'}</span><AddScormDialog open={open} onOpenChange={setOpen} courseId="c1" sectionId="s1" block={block} /></>;
}
const quota = (maxFileBytes = 200 * 1024 * 1024) => Response.json({ fileBytesUsed: 0, fileBytesLimit: 1e12, maxFileBytes, videoBytesUsed: 0, videoBytesLimit: 1, maxVideoBytes: 1 });
const fileInput = () => document.querySelector('input[type="file"]') as HTMLInputElement;

describe('AddScormDialog', () => {
  beforeEach(() => vi.restoreAllMocks());
  afterEach(() => vi.restoreAllMocks());

  it('createsInResourcesAndUploadsWithProgress', async () => {
    const calls = mockFetch((method, url) => {
      if (url === QUOTA) return quota();
      if (method === 'POST' && url === `${BASE}/sections/s1`) return Response.json({ itemId: 'i9' }, { status: 201 });
      return undefined;
    });
    let report: ((p: number) => void) | undefined;
    let finish: (() => void) | undefined;
    const upload = vi.spyOn(uploadModule, 'uploadScormPackage').mockImplementation((_c, _i, _f, o) => new Promise((resolve) => { report = o?.onProgress; finish = () => resolve({ id: 'p1', status: 'PROCESSING' } as never); }));
    const { container } = render(<Host />);
    await userEvent.type(await screen.findByLabelText(/Título/), 'Seguridad laboral');
    await userEvent.upload(fileInput(), zip());
    await expectNoA11yViolations(container);
    await userEvent.click(screen.getByRole('button', { name: 'Agregar paquete' }));
    await waitFor(() => expect(upload).toHaveBeenCalledWith('c1', 'i9', expect.any(File), expect.objectContaining({ signal: expect.any(AbortSignal) })));
    // Sin apartado elegido: el servidor lo pone en «Recursos de aprendizaje».
    expect(calls.find((c) => c.method === 'POST')!.body).toEqual({ title: 'Seguridad laboral' });
    report?.(40);
    expect(await screen.findByRole('progressbar')).toHaveAttribute('aria-valuenow', '40');
    finish?.();
    expect(await screen.findByText('Procesando el paquete…')).toBeInTheDocument();
    await waitFor(() => expect(screen.getByTestId('state')).toHaveTextContent('cerrado'));
  });

  it('con apartado del menú lo manda; el título se propone del nombre del archivo', async () => {
    const calls = mockFetch((method, url) => (url === QUOTA ? quota() : method === 'POST' ? Response.json({ itemId: 'i9' }, { status: 201 }) : undefined));
    vi.spyOn(uploadModule, 'uploadScormPackage').mockResolvedValue({ id: 'p1' } as never);
    render(<Host block="PROJECT" />);
    await screen.findByText(/Máximo 200\.0 MB/);
    await userEvent.upload(fileInput(), zip('mi-curso_final.zip'));
    expect(screen.getByLabelText(/Título/)).toHaveValue('mi curso final');
    await userEvent.click(screen.getByRole('button', { name: 'Agregar paquete' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'POST')!.body).toEqual({ title: 'mi curso final', block: 'PROJECT' }));
  });

  it('rejectsAFileOverTheInstitutionMax: con la cifra formateada y sin crear nada', async () => {
    const calls = mockFetch((_m, url) => (url === QUOTA ? quota(5 * 1024 * 1024) : undefined));
    render(<Host />);
    await screen.findByText(/Máximo 5\.0 MB/);
    await userEvent.upload(fileInput(), zip('grande.zip', 'application/zip', 6 * 1024 * 1024));
    expect(await screen.findByText('El archivo supera el máximo de 5.0 MB.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Agregar paquete' }));
    expect(calls.some((c) => c.method === 'POST')).toBe(false);
  });

  it('onlyZip: otro tipo se rechaza antes de crear nada', async () => {
    const calls = mockFetch((_m, url) => (url === QUOTA ? quota() : undefined));
    render(<Host />);
    await screen.findByText(/Máximo/);
    expect(fileInput()).toHaveAttribute('accept', expect.stringContaining('.zip'));
    // `applyAccept: false`: el selector real filtraría; aquí se fuerza el archivo equivocado.
    await userEvent.setup({ applyAccept: false }).upload(fileInput(), zip('guia.pdf', 'application/pdf'));
    expect(await screen.findByText('Solo se admiten paquetes en formato .zip.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Agregar paquete' }));
    expect(calls.some((c) => c.method === 'POST')).toBe(false);
  });

  it('sin archivo o sin título lo dice', async () => {
    mockFetch((_m, url) => (url === QUOTA ? quota() : undefined));
    render(<Host />);
    await userEvent.click(await screen.findByRole('button', { name: 'Agregar paquete' }));
    expect(await screen.findByText('Escribe un título de hasta 255 caracteres.')).toBeInTheDocument();
  });

  it('un error del servidor al crear se muestra traducido y el diálogo sigue abierto', async () => {
    mockFetch((method, url) => (url === QUOTA ? quota() : method === 'POST' ? problem(409, { code: 'SCORM_UNAVAILABLE' }) : undefined));
    render(<Host />);
    await userEvent.type(await screen.findByLabelText(/Título/), 'X');
    await userEvent.upload(fileInput(), zip());
    await userEvent.click(screen.getByRole('button', { name: 'Agregar paquete' }));
    expect(await screen.findByText('El contenido SCORM no está disponible en esta institución.')).toBeInTheDocument();
    expect(screen.getByTestId('state')).toHaveTextContent('abierto');
  });

  it('Escape no cancela una subida en curso; Cancelar sí la aborta', async () => {
    mockFetch((method, url) => (url === QUOTA ? quota() : method === 'POST' ? Response.json({ itemId: 'i9' }, { status: 201 }) : undefined));
    let signal: AbortSignal | undefined;
    vi.spyOn(uploadModule, 'uploadScormPackage').mockImplementation((_c, _i, _f, o) => { signal = o?.signal; return new Promise(() => {}); });
    render(<Host />);
    await userEvent.type(await screen.findByLabelText(/Título/), 'X');
    await userEvent.upload(fileInput(), zip());
    await userEvent.click(screen.getByRole('button', { name: 'Agregar paquete' }));
    await screen.findByRole('progressbar');
    await userEvent.keyboard('{Escape}');
    expect(screen.getByTestId('state')).toHaveTextContent('abierto');
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.getByTestId('state')).toHaveTextContent('cerrado'));
    expect(signal?.aborted).toBe(true);
  });

  it('si la subida falla se avisa y reintentar sube al mismo ítem, sin crear otro', async () => {
    const calls = mockFetch((method, url) => (url === QUOTA ? quota() : method === 'POST' ? Response.json({ itemId: 'i9' }, { status: 201 }) : undefined));
    const upload = vi.spyOn(uploadModule, 'uploadScormPackage').mockRejectedValueOnce(new Error('boom')).mockResolvedValueOnce({ id: 'p1' } as never);
    render(<Host />);
    await userEvent.type(await screen.findByLabelText(/Título/), 'X');
    await userEvent.upload(fileInput(), zip());
    await userEvent.click(screen.getByRole('button', { name: 'Agregar paquete' }));
    expect(await screen.findByText('No se pudo completar la acción. Inténtalo de nuevo.')).toBeInTheDocument();
    expect(screen.getByTestId('state')).toHaveTextContent('abierto');
    await userEvent.click(screen.getByRole('button', { name: 'Agregar paquete' }));
    await waitFor(() => expect(screen.getByTestId('state')).toHaveTextContent('cerrado'));
    expect(upload).toHaveBeenLastCalledWith('c1', 'i9', expect.any(File), expect.anything());
    expect(calls.filter((c) => c.method === 'POST')).toHaveLength(1);
  });
});
