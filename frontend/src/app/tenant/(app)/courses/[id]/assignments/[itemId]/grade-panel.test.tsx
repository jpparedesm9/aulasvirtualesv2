import type { SubmissionDetailDto, SubmissionDto } from '@/lib/assignment/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { GradePanel } from './grade-panel';

const sub: SubmissionDto = {
  id: 's1', userId: 'u1', text: 'Mi ensayo <b>no html</b>', linkUrl: 'https://example.com/trabajo', files: [], submittedAt: '2030-05-01T09:30:00Z', updatedAt: null, late: false,
  points: null, feedback: null, gradedAt: null,
};
const detail = (over: Partial<SubmissionDto> = {}, files: SubmissionDetailDto['files'] = []): SubmissionDetailDto => ({ submission: { ...sub, ...over }, displayName: 'Ana Pérez', files });
const problem = (status: number, code: string) => new Response(JSON.stringify({ status, code }), { status, headers: { 'content-type': 'application/problem+json' } });

interface Mock { detail: SubmissionDetailDto; calls: { method: string; url: string; body?: Record<string, unknown> }[]; write?: () => Response }
function mockApi(d: SubmissionDetailDto): Mock {
  const m: Mock = { detail: d, calls: [] };
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = init?.method ?? 'GET';
    m.calls.push({ method, url, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (method === 'PUT' && url.endsWith('/grade')) {
      if (m.write) return m.write();
      const body = JSON.parse(String(init!.body)) as { points: number; feedback: string | null };
      m.detail = { ...m.detail, submission: { ...m.detail.submission, points: body.points, feedback: body.feedback, gradedAt: '2030-05-02T10:00:00Z' } };
      return Response.json(m.detail.submission);
    }
    if (method === 'DELETE' && url.endsWith('/grade')) {
      m.detail = { ...m.detail, submission: { ...m.detail.submission, points: null, feedback: null, gradedAt: null } };
      return Response.json(m.detail.submission);
    }
    return Response.json(m.detail);
  });
  return m;
}
const renderPanel = (onDone = vi.fn()) => ({ onDone, ...render(<GradePanel courseId="c1" itemId="i1" userId="u1" displayName="Ana Pérez" maxPoints={10} onDone={onDone} />) });

describe('GradePanel', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('muestra el texto como texto plano, el enlace https y los archivos con descarga firmada', async () => {
    mockApi(detail({}, [{ assetId: 'a1', filename: 'informe.pdf', sizeBytes: 2048, url: 'https://files.example.com/signed?sig=1' }]));
    const { container } = renderPanel();
    const text = await screen.findByText(/Mi ensayo/);
    expect(text.textContent).toContain('<b>no html</b>');
    expect(text.querySelector('b')).toBeNull();
    const link = screen.getByRole('link', { name: 'https://example.com/trabajo' });
    expect(link).toHaveAttribute('href', 'https://example.com/trabajo');
    expect(link).toHaveAttribute('rel', expect.stringContaining('noopener'));
    expect(link).toHaveAttribute('target', '_blank');
    const file = screen.getByRole('link', { name: 'Descargar informe.pdf' });
    expect(file).toHaveAttribute('href', 'https://files.example.com/signed?sig=1');
    expect(file).toHaveAttribute('target', '_blank');
    expect(file).toHaveAttribute('rel', expect.stringContaining('noopener'));
    await expectNoA11yViolations(container);
  });

  it('un enlace que no es https no se vuelve enlace', async () => {
    mockApi(detail({ linkUrl: 'javascript:alert(1)' }));
    renderPanel();
    await screen.findByText(/Mi ensayo/);
    expect(screen.queryByRole('link')).toBeNull();
    expect(screen.getByText(/javascript:alert\(1\)/)).toBeInTheDocument();
  });

  it('valida los puntos (vacío, formato y máximo) sin llamar al servidor', async () => {
    const m = mockApi(detail());
    renderPanel();
    const points = await screen.findByRole('textbox', { name: /Puntos/ });
    await userEvent.click(screen.getByRole('button', { name: 'Guardar calificación' }));
    expect(await screen.findByText('Escribe una nota válida, con a lo más dos decimales.')).toBeInTheDocument();
    expect(points).toHaveFocus();
    await userEvent.type(points, '12');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar calificación' }));
    expect(await screen.findByText('La nota no puede superar 10.')).toBeInTheDocument();
    await userEvent.clear(points);
    await userEvent.type(points, '7.555');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar calificación' }));
    expect(await screen.findByText('Escribe una nota válida, con a lo más dos decimales.')).toBeInTheDocument();
    expect(m.calls.some((c) => c.method === 'PUT')).toBe(false);
  });

  it('guarda la calificación, muestra «Calificada» y avisa', async () => {
    const m = mockApi(detail());
    const { onDone } = renderPanel();
    await userEvent.type(await screen.findByRole('textbox', { name: /Puntos/ }), '8,5');
    await userEvent.type(screen.getByRole('textbox', { name: /Comentarios para el estudiante/ }), 'Buen trabajo');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar calificación' }));
    await waitFor(() => expect(onDone).toHaveBeenCalledWith('graded'));
    expect(m.calls).toContainEqual({ method: 'PUT', url: '/bff/tenant/courses/c1/assignments/i1/submissions/u1/grade', body: { points: 8.5, feedback: 'Buen trabajo' } });
    expect(await screen.findByText('Calificada')).toBeInTheDocument();
  });

  it('un error del servidor se muestra y no avisa', async () => {
    const m = mockApi(detail());
    m.write = () => problem(409, 'CONFLICT');
    const { onDone } = renderPanel();
    await userEvent.type(await screen.findByRole('textbox', { name: /Puntos/ }), '8');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar calificación' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('No se puede bajar el máximo de puntos');
    expect(onDone).not.toHaveBeenCalled();
  });

  it('«Devolver entrega» pide confirmación antes de quitar la nota', async () => {
    const m = mockApi(detail({ points: 7, feedback: 'ok', gradedAt: '2030-05-02T10:00:00Z' }));
    const { onDone } = renderPanel();
    await screen.findByText('Calificada');
    await userEvent.click(screen.getByRole('button', { name: 'Devolver entrega' }));
    const confirm = await screen.findByRole('alertdialog');
    expect(within(confirm).getByText('¿Devolver la entrega de Ana Pérez?')).toBeInTheDocument();
    await userEvent.click(within(confirm).getByRole('button', { name: 'Cancelar' }));
    expect(m.calls.some((c) => c.method === 'DELETE')).toBe(false);
    await userEvent.click(screen.getByRole('button', { name: 'Devolver entrega' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Devolver' }));
    await waitFor(() => expect(onDone).toHaveBeenCalledWith('returned'));
    expect(m.calls).toContainEqual(expect.objectContaining({ method: 'DELETE', url: '/bff/tenant/courses/c1/assignments/i1/submissions/u1/grade' }));
  });

  it('en un curso de solo lectura se ve la entrega y la nota, con calificar y devolver desactivados', async () => {
    const m = mockApi(detail({ points: 7, feedback: 'ok', gradedAt: '2030-05-02T10:00:00Z' }));
    const { container } = render(<GradePanel courseId="c1" itemId="i1" userId="u1" displayName="Ana Pérez" maxPoints={10} onDone={vi.fn()} readOnly />);
    expect(await screen.findByText('Calificada')).toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: /Puntos/ })).toHaveValue('7');
    expect(screen.getByRole('textbox', { name: /Puntos/ })).toBeDisabled();
    expect(screen.getByRole('textbox', { name: /Comentarios/ })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Guardar calificación' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Devolver entrega' })).toBeDisabled();
    expect(m.calls.every((c) => c.method === 'GET')).toBe(true);
    await expectNoA11yViolations(container);
  });

  it('error de carga: alerta con Reintentar', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => problem(500, 'INTERNAL'));
    renderPanel();
    expect(await screen.findByRole('alert')).toHaveTextContent('No se pudo cargar la entrega.');
    spy.mockImplementation(async () => Response.json(detail()));
    await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
    expect(await screen.findByText(/Mi ensayo/)).toBeInTheDocument();
  });
});
