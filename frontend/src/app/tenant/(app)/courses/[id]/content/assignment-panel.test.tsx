import type { AssignmentDto, SubmissionDto } from '@/lib/assignment/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { act, fireEvent, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { AssignmentPanel } from './assignment-panel';

vi.mock('next/navigation', () => ({
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn(), back: vi.fn() }),
  usePathname: () => '/',
  useSearchParams: () => new URLSearchParams(),
}));

const uploadMock = vi.hoisted(() => vi.fn());
vi.mock('@/lib/assignment/upload', async (orig) => ({ ...(await orig<typeof import('@/lib/assignment/upload')>()), uploadSubmissionFile: uploadMock }));

const item = { id: 'i1', kind: 'ASSIGNMENT', title: 'Ensayo' } as never;
const FUTURE = '2099-03-01T15:00:00Z';
const FAR = '2099-06-10T10:00:00Z';
const PAST = '2020-01-01T10:00:00Z';

const base: AssignmentDto = {
  itemId: 'i1', sectionId: 's1', title: 'Ensayo', instructions: 'Escribe un ensayo.\nSegunda línea <b>no html</b>',
  acceptFiles: true, acceptText: true, acceptLink: true, maxFiles: 3, maxFileBytes: 10 * 1024 * 1024, maxWords: 500,
  openAt: PAST, dueAt: FUTURE, cutoffAt: FAR, maxPoints: 10, window: 'OPEN', canEdit: false, canGrade: false, submission: null, pendingToGrade: null, readOnly: false,
};
const sub: SubmissionDto = { id: 's1', userId: 'u1', text: 'Mi ensayo', linkUrl: null, files: [], submittedAt: '2099-02-01T09:30:00Z', updatedAt: null, late: false, points: null, feedback: null, gradedAt: null };

interface Mock { dto: AssignmentDto; calls: { method: string; url: string; body?: unknown }[]; putResponse?: () => Response; gate?: Promise<void> }
function mockApi(dto: AssignmentDto): Mock {
  const m: Mock = { dto, calls: [] };
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = init?.method ?? 'GET';
    m.calls.push({ method, url, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (method === 'PUT' && url.endsWith('/submission')) {
      if (m.gate) await m.gate;
      if (m.putResponse) return m.putResponse();
      const body = JSON.parse(String(init!.body)) as { text: string | null; linkUrl: string | null };
      const late = m.dto.window === 'LATE';
      const saved: SubmissionDto = { ...sub, text: body.text, linkUrl: body.linkUrl, late, submittedAt: '2099-02-02T10:00:00Z' };
      m.dto = { ...m.dto, submission: saved };
      return Response.json(saved);
    }
    if (url.includes('/progress')) return Response.json({ tracked: true, course: { percent: 0 }, items: [] });
    return Response.json(m.dto);
  });
  return m;
}
const problem = (status: number, code: string) => new Response(JSON.stringify({ status, code }), { status, headers: { 'content-type': 'application/problem+json' } });

describe('AssignmentPanel', () => {
  beforeEach(() => { vi.restoreAllMocks(); uploadMock.mockReset(); });

  it('muestra un esqueleto y luego el enunciado como texto plano con las fechas', async () => {
    mockApi(base);
    const { container } = render(<AssignmentPanel courseId="c1" item={item} />);
    expect(container.querySelector('[aria-busy="true"]')).toBeInTheDocument();
    const text = await screen.findByText(/Escribe un ensayo/);
    expect(text.textContent).toContain('<b>no html</b>');
    expect(text.querySelector('b')).toBeNull();
    expect(screen.getAllByText(/1 de marzo de 2099/).length).toBeGreaterThan(0);
    await expectNoA11yViolations(container);
  });

  it('error de carga: alerta con Reintentar', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => problem(500, 'INTERNAL'));
    render(<AssignmentPanel courseId="c1" item={item} />);
    expect(await screen.findByRole('alert')).toBeInTheDocument();
    spy.mockImplementation(async () => Response.json(base));
    await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
    expect(await screen.findByText(/Escribe un ensayo/)).toBeInTheDocument();
  });

  it('OPEN sin entrega: formulario con los tipos habilitados; «Entregar» espera contenido; envía y muestra «Entregada» con foco', async () => {
    const api = mockApi(base);
    const { container } = render(<AssignmentPanel courseId="c1" item={item} />);
    expect(await screen.findByText('Abierta')).toBeInTheDocument();
    expect(screen.getByText(/hasta el 1 de marzo de 2099/)).toBeInTheDocument();
    const submit = screen.getByRole('button', { name: 'Entregar' });
    expect(submit).toBeDisabled();
    expect(screen.getByLabelText('Texto')).toBeInTheDocument();
    expect(screen.getByLabelText('Enlace')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Elegir archivos' })).toBeInTheDocument();
    await expectNoA11yViolations(container);

    await userEvent.type(screen.getByLabelText('Texto'), 'Hola mundo uno');
    expect(screen.getByText('3 de 500 palabras')).toBeInTheDocument();
    expect(submit).toBeEnabled();
    await userEvent.click(submit);

    const done = await screen.findByText('Entregada');
    expect(done).toBeInTheDocument();
    expect(screen.getByText(/2 de febrero de 2099/)).toBeInTheDocument();
    expect(screen.queryByText('Tardía')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Entregar' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Reemplazar entrega' })).toBeInTheDocument();
    const put = api.calls.find((c) => c.method === 'PUT')!;
    expect(put.url).toMatch(/\/bff\/tenant\/courses\/c1\/assignments\/i1\/submission$/);
    expect(put.body).toEqual({ text: 'Hola mundo uno', linkUrl: null, assetIds: [] });
    await waitFor(() => expect(screen.getByTestId('assignment-status').contains(document.activeElement)).toBe(true));
    await expectNoA11yViolations(container);
  });

  it('solo muestra los tipos de entrega habilitados', async () => {
    mockApi({ ...base, acceptFiles: false, acceptLink: false });
    render(<AssignmentPanel courseId="c1" item={item} />);
    expect(await screen.findByLabelText('Texto')).toBeInTheDocument();
    expect(screen.queryByLabelText('Enlace')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Elegir archivos' })).toBeNull();
  });

  it('LATE: avisa «Entrega tardía» y la entrega queda marcada como tardía', async () => {
    mockApi({ ...base, window: 'LATE', dueAt: PAST, cutoffAt: FAR });
    render(<AssignmentPanel courseId="c1" item={item} />);
    expect(await screen.findByText('Entrega tardía')).toBeInTheDocument();
    expect(screen.getByText(/hasta el 10 de junio de 2099/)).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText('Texto'), 'tarde pero seguro');
    await userEvent.click(screen.getByRole('button', { name: 'Entregar' }));
    expect(await screen.findByText('Entregada')).toBeInTheDocument();
    expect(screen.getByText('Tardía')).toBeInTheDocument();
  });

  it('LATE sin fecha de cierre lo dice', async () => {
    mockApi({ ...base, window: 'LATE', dueAt: PAST, cutoffAt: null });
    render(<AssignmentPanel courseId="c1" item={item} />);
    expect(await screen.findByText(/sin fecha de cierre/i)).toBeInTheDocument();
  });

  it('NOT_OPEN: muestra la apertura y no hay formulario', async () => {
    mockApi({ ...base, window: 'NOT_OPEN', openAt: FUTURE });
    render(<AssignmentPanel courseId="c1" item={item} />);
    expect(await screen.findByText('Aún no abre')).toBeInTheDocument();
    expect(screen.getAllByText(/1 de marzo de 2099/).length).toBeGreaterThan(0);
    expect(screen.queryByRole('button', { name: 'Entregar' })).toBeNull();
    expect(screen.queryByLabelText('Texto')).toBeNull();
  });

  it('CLOSED sin entrega: «Cerrada» y sin formulario', async () => {
    mockApi({ ...base, window: 'CLOSED', openAt: PAST, dueAt: PAST, cutoffAt: PAST });
    render(<AssignmentPanel courseId="c1" item={item} />);
    expect(await screen.findByText('Cerrada')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Entregar' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Reemplazar entrega' })).toBeNull();
  });

  it('entregada sin calificar: contenido entregado, enlace seguro y «Reemplazar entrega» precarga el formulario', async () => {
    const api = mockApi({ ...base, submission: { ...sub, linkUrl: 'https://example.org/doc', files: [{ assetId: 'a1', filename: 'informe.pdf', contentType: 'application/pdf', sizeBytes: 2048 }] } });
    const { container } = render(<AssignmentPanel courseId="c1" item={item} />);
    expect(await screen.findByText('Entregada')).toBeInTheDocument();
    expect(screen.getByText('Mi ensayo')).toBeInTheDocument();
    const link = screen.getByRole('link', { name: /example\.org/ });
    expect(link).toHaveAttribute('href', 'https://example.org/doc');
    expect(link).toHaveAttribute('rel', 'noopener noreferrer');
    expect(screen.getByText('informe.pdf')).toBeInTheDocument();
    await expectNoA11yViolations(container);

    await userEvent.click(screen.getByRole('button', { name: 'Reemplazar entrega' }));
    expect(screen.getByLabelText('Texto')).toHaveValue('Mi ensayo');
    await userEvent.type(screen.getByLabelText('Texto'), ' editado');
    await userEvent.click(screen.getByRole('button', { name: 'Entregar' }));
    await waitFor(() => expect(api.calls.some((c) => c.method === 'PUT')).toBe(true));
    expect(api.calls.find((c) => c.method === 'PUT')!.body).toEqual({ text: 'Mi ensayo editado', linkUrl: 'https://example.org/doc', assetIds: ['a1'] });
  });

  it('un enlace entregado que no es https no se vuelve enlace', async () => {
    mockApi({ ...base, submission: { ...sub, linkUrl: 'javascript:alert(1)' } });
    render(<AssignmentPanel courseId="c1" item={item} />);
    await screen.findByText('Entregada');
    expect(screen.queryByRole('link')).toBeNull();
  });

  it('calificada: puntos «8,5 / 10», comentarios y sin formulario', async () => {
    const graded = { ...sub, points: 8.5, feedback: 'Buen trabajo', gradedAt: '2099-02-05T08:00:00Z' };
    mockApi({ ...base, submission: graded });
    const { container } = render(<AssignmentPanel courseId="c1" item={item} />);
    expect(await screen.findByText('Calificada')).toBeInTheDocument();
    expect(screen.getByText('8,5 / 10')).toBeInTheDocument();
    expect(screen.getByText('Buen trabajo')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Entregar' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Reemplazar entrega' })).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('curso de solo lectura, ventana abierta y sin entrega: sin formulario, con el aviso del periodo', async () => {
    mockApi({ ...base, readOnly: true });
    const { container } = render(<AssignmentPanel courseId="c1" item={item} />);
    expect(await screen.findByText('Periodo cerrado: este curso es de solo lectura')).toBeInTheDocument();
    expect(screen.getByText('Abierta')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Entregar' })).toBeNull();
    expect(screen.queryByLabelText('Texto')).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('curso de solo lectura con la entrega hecha: se ve lo entregado y la nota, sin «Reemplazar entrega»', async () => {
    mockApi({ ...base, readOnly: true, submission: { ...sub, points: 7, feedback: 'Bien', gradedAt: '2099-02-05T08:00:00Z' } });
    render(<AssignmentPanel courseId="c1" item={item} />);
    expect(await screen.findByText('Periodo cerrado: este curso es de solo lectura')).toBeInTheDocument();
    expect(screen.getByText('7 / 10')).toBeInTheDocument();
    expect(screen.getByText('Bien')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Reemplazar entrega' })).toBeNull();
  });

  it('curso de solo lectura con entrega sin calificar: se ve lo entregado, sin «Reemplazar entrega»', async () => {
    mockApi({ ...base, readOnly: true, submission: sub });
    render(<AssignmentPanel courseId="c1" item={item} />);
    expect(await screen.findByText('Mi ensayo')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Reemplazar entrega' })).toBeNull();
  });

  it('sin periodo cerrado no pinta el aviso', async () => {
    mockApi(base);
    render(<AssignmentPanel courseId="c1" item={item} />);
    expect(await screen.findByRole('button', { name: 'Entregar' })).toBeInTheDocument();
    expect(screen.queryByText('Periodo cerrado: este curso es de solo lectura')).toBeNull();
  });

  it('docente: sin formulario, enlace «Ver entregas» con el contador de pendientes', async () => {
    mockApi({ ...base, canEdit: true, canGrade: true, pendingToGrade: 4 });
    const { container } = render(<AssignmentPanel courseId="c1" item={item} />);
    const link = await screen.findByRole('link', { name: /Ver entregas/ });
    expect(link).toHaveAttribute('href', '/courses/c1/assignments/i1');
    expect(screen.getByText(/4 entregas por calificar/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Entregar' })).toBeNull();
    expect(screen.queryByLabelText('Texto')).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('docente sin edición (califica): ve «Ver entregas» y el contador, sin formulario de entrega', async () => {
    mockApi({ ...base, canEdit: false, canGrade: true, pendingToGrade: 2 });
    render(<AssignmentPanel courseId="c1" item={item} />);
    expect(await screen.findByRole('link', { name: /Ver entregas/ })).toBeInTheDocument();
    expect(screen.getByText(/2 entregas por calificar/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Entregar' })).toBeNull();
  });

  it('409 al entregar: mensaje amigable y se vuelve a leer la tarea', async () => {
    const api = mockApi(base);
    api.putResponse = () => problem(409, 'ASSIGNMENT_CLOSED');
    render(<AssignmentPanel courseId="c1" item={item} />);
    await userEvent.type(await screen.findByLabelText('Texto'), 'tarde');
    const before = api.calls.filter((c) => c.method === 'GET' && c.url.endsWith('/assignments/i1')).length;
    api.dto = { ...base, window: 'CLOSED', dueAt: PAST, cutoffAt: PAST };
    await userEvent.click(screen.getByRole('button', { name: 'Entregar' }));
    expect(await screen.findByText(/no admite entregas en este momento/)).toBeInTheDocument();
    await waitFor(() => expect(api.calls.filter((c) => c.method === 'GET' && c.url.endsWith('/assignments/i1')).length).toBeGreaterThan(before));
    expect(await screen.findByText('Cerrada')).toBeInTheDocument();
  });

  it('422: marca el campo con aria-invalid y muestra el mensaje junto al formulario', async () => {
    const api = mockApi(base);
    api.putResponse = () => problem(422, 'LINK_INVALID');
    render(<AssignmentPanel courseId="c1" item={item} />);
    await userEvent.type(await screen.findByLabelText('Enlace'), 'https://ok.example');
    await userEvent.click(screen.getByRole('button', { name: 'Entregar' }));
    const msg = await screen.findByText(/debe empezar por https/i);
    expect(msg).toBeInTheDocument();
    expect(screen.getByLabelText('Enlace')).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByRole('button', { name: 'Entregar' })).toBeEnabled();
  });

  it('enlace no https: error en el campo y «Entregar» deshabilitado', async () => {
    mockApi(base);
    render(<AssignmentPanel courseId="c1" item={item} />);
    await userEvent.type(await screen.findByLabelText('Enlace'), 'http://inseguro.example');
    expect(screen.getByLabelText('Enlace')).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByRole('button', { name: 'Entregar' })).toBeDisabled();
  });

  it('subida de archivos: progreso, «Entregar» bloqueado hasta completar, y se envía el assetId', async () => {
    const api = mockApi({ ...base, acceptText: false, acceptLink: false });
    let finish!: (v: unknown) => void;
    let progress!: (p: number) => void;
    uploadMock.mockImplementation((_c: string, _i: string, _f: File, o: { onProgress: (p: number) => void }) => {
      progress = o.onProgress;
      return new Promise((resolve) => { finish = resolve; });
    });
    const { container } = render(<AssignmentPanel courseId="c1" item={item} />);
    await screen.findByRole('button', { name: 'Elegir archivos' });
    const input = container.querySelector('input[type="file"]') as HTMLInputElement;
    await userEvent.upload(input, new File(['%PDF'], 'informe.pdf', { type: 'application/pdf' }));
    expect(await screen.findByText('informe.pdf')).toBeInTheDocument();
    act(() => progress(40));
    expect(await screen.findByRole('progressbar')).toHaveAttribute('aria-valuenow', '40');
    expect(screen.getByRole('button', { name: 'Entregar' })).toBeDisabled();
    await act(async () => { finish({ assetId: 'as1', filename: 'informe.pdf', contentType: 'application/pdf', sizeBytes: 4 }); });
    await waitFor(() => expect(screen.getByRole('button', { name: 'Entregar' })).toBeEnabled());
    await expectNoA11yViolations(container);
    await userEvent.click(screen.getByRole('button', { name: 'Entregar' }));
    await waitFor(() => expect(api.calls.some((c) => c.method === 'PUT')).toBe(true));
    expect(api.calls.find((c) => c.method === 'PUT')!.body).toEqual({ text: null, linkUrl: null, assetIds: ['as1'] });
  });

  it('un archivo de tipo no admitido se rechaza sin subirlo', async () => {
    mockApi({ ...base, acceptText: false, acceptLink: false });
    const { container } = render(<AssignmentPanel courseId="c1" item={item} />);
    await screen.findByRole('button', { name: 'Elegir archivos' });
    const input = container.querySelector('input[type="file"]') as HTMLInputElement;
    await userEvent.upload(input, new File(['x'], 'virus.exe', { type: 'application/x-msdownload' }), { applyAccept: false });
    expect(await screen.findByText(/virus\.exe: este tipo de archivo no se admite/)).toBeInTheDocument();
    expect(uploadMock).not.toHaveBeenCalled();
    expect(within(container).queryByRole('progressbar')).toBeNull();
  });

  it('reemplazar con la ventana tardía avisa que quedará marcada como tardía', async () => {
    mockApi({ ...base, window: 'LATE', dueAt: PAST, cutoffAt: FAR, submission: { ...sub, late: false } });
    render(<AssignmentPanel courseId="c1" item={item} />);
    await screen.findByText('Entregada');
    await userEvent.click(screen.getByRole('button', { name: 'Reemplazar entrega' }));
    expect(screen.getByText(/quedará marcada como tardía/)).toBeInTheDocument();
  });

  it('si ya era tardía no repite el aviso al reemplazar', async () => {
    mockApi({ ...base, window: 'LATE', dueAt: PAST, cutoffAt: FAR, submission: { ...sub, late: true } });
    render(<AssignmentPanel courseId="c1" item={item} />);
    await screen.findByText('Entregada');
    await userEvent.click(screen.getByRole('button', { name: 'Reemplazar entrega' }));
    expect(screen.queryByText(/Si reemplazas ahora/)).toBeNull();
  });

  it('el reloj del dispositivo no adelanta la ventana: con un reloj muy adelantado el formulario sigue si el servidor dice OPEN', async () => {
    vi.spyOn(Date, 'now').mockReturnValue(Date.parse('2100-01-01T00:00:00Z'));
    mockApi(base);
    render(<AssignmentPanel courseId="c1" item={item} />);
    expect(await screen.findByLabelText('Texto')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Entregar' })).toBeInTheDocument();
    expect(screen.getByText('Abierta')).toBeInTheDocument();
  });

  it('tras la frontera relee la tarea una sola vez y conserva lo escrito', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    try {
      const now = Date.now();
      const api = mockApi({ ...base, openAt: new Date(now - 60_000).toISOString(), dueAt: new Date(now + 60_000).toISOString(), cutoffAt: null });
      render(<AssignmentPanel courseId="c1" item={item} />);
      const area = await screen.findByLabelText('Texto');
      fireEvent.change(area, { target: { value: 'borrador' } });
      const gets = () => api.calls.filter((c) => c.method === 'GET' && c.url.endsWith('/assignments/i1')).length;
      expect(gets()).toBe(1);
      api.dto = { ...api.dto, window: 'LATE' };
      await act(async () => { await vi.advanceTimersByTimeAsync(120_000); });
      await waitFor(() => expect(gets()).toBe(2));
      await act(async () => { await vi.advanceTimersByTimeAsync(3 * 3_600_000); });
      expect(gets()).toBe(2);
      expect(screen.getByLabelText('Texto')).toHaveValue('borrador');
      expect(screen.getByText('Entrega tardía')).toBeInTheDocument();
    } finally { vi.useRealTimers(); }
  });

  it('un doble clic en «Entregar» envía una sola petición', async () => {
    const api = mockApi(base);
    let release!: () => void;
    api.gate = new Promise<void>((r) => { release = r; });
    render(<AssignmentPanel courseId="c1" item={item} />);
    await userEvent.type(await screen.findByLabelText('Texto'), 'hola');
    await userEvent.dblClick(screen.getByRole('button', { name: 'Entregar' }));
    release();
    await screen.findByText('Entregada');
    expect(api.calls.filter((c) => c.method === 'PUT')).toHaveLength(1);
  });

  it('el mismo archivo elegido dos veces se sube una sola vez', async () => {
    mockApi({ ...base, acceptText: false, acceptLink: false });
    uploadMock.mockImplementation(() => new Promise(() => {}));
    const { container } = render(<AssignmentPanel courseId="c1" item={item} />);
    await screen.findByRole('button', { name: 'Elegir archivos' });
    const input = container.querySelector('input[type="file"]') as HTMLInputElement;
    const file = new File(['%PDF'], 'informe.pdf', { type: 'application/pdf' });
    await userEvent.upload(input, file);
    await userEvent.upload(input, file);
    expect(uploadMock).toHaveBeenCalledTimes(1);
  });

  describe('subidas', () => {
    async function withUpload() {
      const api = mockApi({ ...base, acceptText: false, acceptLink: false });
      const view = render(<AssignmentPanel courseId="c1" item={item} />);
      await screen.findByRole('button', { name: 'Elegir archivos' });
      const input = view.container.querySelector('input[type="file"]') as HTMLInputElement;
      return { api, input, pdf: new File(['%PDF'], 'informe.pdf', { type: 'application/pdf' }) };
    }

    it('una subida fallida bloquea «Entregar»; reintentar la completa', async () => {
      const { input, pdf } = await withUpload();
      uploadMock.mockRejectedValueOnce(new Error('red'));
      await userEvent.upload(input, pdf);
      expect(await screen.findByText('No se pudo subir')).toBeInTheDocument();
      expect(screen.getByRole('button', { name: 'Entregar' })).toBeDisabled();
      expect(screen.getByText(/Quita o reintenta/)).toBeInTheDocument();
      uploadMock.mockResolvedValueOnce({ assetId: 'as9', filename: 'informe.pdf', contentType: 'application/pdf', sizeBytes: 4 });
      await userEvent.click(screen.getByRole('button', { name: 'Reintentar la subida de informe.pdf' }));
      await waitFor(() => expect(screen.getByRole('button', { name: 'Entregar' })).toBeEnabled());
      expect(uploadMock).toHaveBeenCalledTimes(2);
    });

    it('quitar un archivo fallido o ya subido lo saca de la lista', async () => {
      const { input, pdf } = await withUpload();
      uploadMock.mockRejectedValueOnce(new Error('red'));
      await userEvent.upload(input, pdf);
      await userEvent.click(await screen.findByRole('button', { name: 'Quitar informe.pdf' }));
      expect(screen.queryByText('informe.pdf')).toBeNull();
      expect(screen.getByText(/Agrega un texto, un enlace o un archivo/)).toBeInTheDocument();
    });

    it('cancelar una subida en curso la aborta y la quita', async () => {
      const { input, pdf } = await withUpload();
      let signal: AbortSignal | undefined;
      uploadMock.mockImplementation((_c: string, _i: string, _f: File, o: { signal: AbortSignal }) => { signal = o.signal; return new Promise(() => {}); });
      await userEvent.upload(input, pdf);
      await userEvent.click(await screen.findByRole('button', { name: 'Cancelar la subida de informe.pdf' }));
      expect(signal?.aborted).toBe(true);
      expect(screen.queryByText('informe.pdf')).toBeNull();
    });
  });
});
