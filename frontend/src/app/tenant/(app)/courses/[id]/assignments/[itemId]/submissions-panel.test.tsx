import type { GroupDto } from '@/lib/groups/types';
import type { AssignmentDto, SubmissionDetailDto, SubmissionPageDto, SubmissionRowDto } from '@/lib/assignment/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { SubmissionsPanel } from './submissions-panel';

vi.mock('next/navigation', () => ({
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn(), back: vi.fn() }),
  usePathname: () => '/',
  useSearchParams: () => new URLSearchParams(),
}));

const assignment: AssignmentDto = {
  itemId: 'i1', sectionId: 's1', title: 'Ensayo', instructions: 'Escribe.', acceptFiles: false, acceptText: true, acceptLink: false, maxFiles: 3, maxFileBytes: 1024,
  maxWords: null, openAt: null, dueAt: '2030-05-10T15:00:00Z', cutoffAt: null, maxPoints: 10, window: 'OPEN', canEdit: true, canGrade: true, submission: null, pendingToGrade: 2, readOnly: false,
};
const row = (userId: string, displayName: string, status: SubmissionRowDto['status'], points: number | null = null): SubmissionRowDto => ({
  userId, displayName, status, submittedAt: status === 'NOT_SUBMITTED' ? null : '2030-05-01T09:30:00Z', points,
});
const ALL = [row('u1', 'Ana Pérez', 'SUBMITTED'), row('u2', 'Beto Ruiz', 'NOT_SUBMITTED'), row('u3', 'Carla Sosa', 'LATE'), row('u4', 'Diego Vera', 'GRADED', 8.5), row('u5', 'Elena Mora', 'SUBMITTED')];
const problem = (status: number, code: string) => new Response(JSON.stringify({ status, code }), { status, headers: { 'content-type': 'application/problem+json' } });

interface Mock { calls: { method: string; url: string; body?: Record<string, unknown> }[]; pages: (url: URL) => SubmissionPageDto | Response }
function mockApi(pages: Mock['pages']): Mock {
  const m: Mock = { calls: [], pages };
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const raw = String(input);
    const url = new URL(raw, 'http://x');
    const method = init?.method ?? 'GET';
    m.calls.push({ method, url: raw, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (method === 'PUT' && url.pathname.endsWith('/grade')) return Response.json({ id: 's', userId: 'u', points: 9, gradedAt: '2030-05-02T10:00:00Z' });
    if (method === 'GET' && url.pathname.includes('/submissions/')) {
      const d: SubmissionDetailDto = { displayName: 'Ana Pérez', files: [], submission: { id: 's1', userId: 'u1', text: 'Texto de Ana', linkUrl: null, files: [], submittedAt: '2030-05-01T09:30:00Z',
        updatedAt: null, late: false, points: null, feedback: null, gradedAt: null } };
      return Response.json(d);
    }
    if (url.pathname.endsWith('/groups')) return Response.json(courseGroups);
    if (url.pathname.endsWith('/submissions')) { const r = m.pages(url); return r instanceof Response ? r : Response.json(r); }
    return Response.json(served);
  });
  return m;
}
// Los paralelos del curso que devuelve el servidor (vacío = curso sin paralelos).
let courseGroups: GroupDto[] = [];
// La tarea que devuelve el servidor al releerla (la pantalla la refresca tras montarse).
let served: AssignmentDto = assignment;
const renderPanel = (a: AssignmentDto = assignment) => { served = a; return render(<SubmissionsPanel courseId="c1" courseTitle="Redacción" assignment={a} />); };
const submissionCalls = (m: Mock) => m.calls.filter((c) => c.method === 'GET' && c.url.includes('/submissions?') || c.url.endsWith('/submissions'));

describe('SubmissionsPanel', () => {
  beforeEach(() => { vi.restoreAllMocks(); courseGroups = []; });

  it('muestra encabezado, cuenta y una tabla con el estado en texto; sin entregar no es botón', async () => {
    mockApi(() => ({ items: ALL, nextCursor: null }));
    const { container } = renderPanel();
    expect(await screen.findByRole('heading', { name: /Entregas de «Ensayo»/ })).toBeInTheDocument();
    expect(screen.getByText('2 entregas por calificar')).toBeInTheDocument();
    const table = await screen.findByRole('table', { name: 'Entregas de los estudiantes' });
    const rows = within(table).getAllByRole('row');
    expect(rows).toHaveLength(ALL.length + 1);
    expect(within(rows[1]!).getByText('Entregada')).toBeInTheDocument();
    expect(within(rows[2]!).getByText('Sin entregar')).toBeInTheDocument();
    expect(within(rows[3]!).getByText('Tardía')).toBeInTheDocument();
    expect(within(rows[4]!).getByText('Calificada')).toBeInTheDocument();
    expect(within(rows[4]!).getByText('8,5 / 10')).toBeInTheDocument();
    expect(within(rows[2]!).queryByRole('button')).toBeNull();
    expect(within(rows[2]!).getByText('Aún no entrega: no hay nada que calificar.')).toBeInTheDocument();
    expect(within(rows[1]!).getByRole('button', { name: 'Ana Pérez' })).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('el filtro «Por calificar» pide status=pending y «Calificadas» status=GRADED', async () => {
    const m = mockApi((url) => ({ items: url.searchParams.get('status') === 'pending' ? [ALL[0]!, ALL[2]!] : ALL, nextCursor: null }));
    renderPanel();
    await screen.findByRole('table');
    expect(screen.getByRole('button', { name: 'Todas' })).toHaveAttribute('aria-pressed', 'true');
    await userEvent.click(screen.getByRole('button', { name: 'Por calificar' }));
    await waitFor(() => expect(within(screen.getByRole('table')).getAllByRole('row')).toHaveLength(3));
    expect(screen.getByRole('button', { name: 'Por calificar' })).toHaveAttribute('aria-pressed', 'true');
    expect(m.calls.some((c) => c.url.includes('status=pending'))).toBe(true);
    await userEvent.click(screen.getByRole('button', { name: 'Calificadas' }));
    await waitFor(() => expect(m.calls.some((c) => c.url.includes('status=GRADED'))).toBe(true));
  });

  it('«Cargar más» pide la página siguiente con el cursor y la añade', async () => {
    const m = mockApi((url) => (url.searchParams.get('cursor') === 'c2'
      ? { items: [ALL[4]!], nextCursor: null } : { items: [ALL[0]!, ALL[1]!], nextCursor: 'c2' }));
    renderPanel();
    await screen.findByRole('table');
    expect(within(screen.getByRole('table')).getAllByRole('row')).toHaveLength(3);
    await userEvent.click(screen.getByRole('button', { name: 'Cargar más' }));
    await waitFor(() => expect(within(screen.getByRole('table')).getAllByRole('row')).toHaveLength(4));
    expect(m.calls.some((c) => c.url.includes('cursor=c2'))).toBe(true);
    expect(screen.queryByRole('button', { name: 'Cargar más' })).toBeNull();
  });

  it('estado vacío y error con Reintentar', async () => {
    let fail = true;
    mockApi(() => (fail ? problem(500, 'INTERNAL') : { items: [], nextCursor: null }));
    renderPanel();
    expect(await screen.findByRole('alert')).toHaveTextContent('No se pudieron cargar las entregas.');
    fail = false;
    await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
    expect(await screen.findByText('No hay estudiantes en este filtro.')).toBeInTheDocument();
  });

  it('con el teclado se abre la entrega, se califica y el foco pasa a la siguiente pendiente', async () => {
    const m = mockApi(() => ({ items: ALL, nextCursor: null }));
    renderPanel();
    await screen.findByRole('table');
    screen.getByRole('button', { name: 'Ana Pérez' }).focus();
    await userEvent.keyboard('{Enter}');
    const sheet = await screen.findByRole('dialog', { name: /Entrega de Ana Pérez/ });
    expect(await within(sheet).findByText('Texto de Ana')).toBeInTheDocument();
    await userEvent.type(within(sheet).getByRole('textbox', { name: /Puntos/ }), '9');
    await userEvent.click(within(sheet).getByRole('button', { name: 'Guardar calificación' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(m.calls.some((c) => c.method === 'PUT' && c.url.endsWith('/submissions/u1/grade'))).toBe(true);
    // La siguiente pendiente tras Ana es Carla (Beto no entregó y Diego ya está calificado).
    await waitFor(() => expect(screen.getByRole('button', { name: 'Carla Sosa' })).toHaveFocus());
  });

  it('«Editar tarea» abre el diálogo en modo edición', async () => {
    mockApi(() => ({ items: ALL, nextCursor: null }));
    renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: 'Editar tarea' }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByRole('heading', { name: 'Editar tarea' })).toBeInTheDocument();
    expect(await within(dialog).findByLabelText(/^Título/)).toHaveValue('Ensayo');
  });

  it('quien califica sin poder editar el curso ve las entregas y el contador, pero no «Editar tarea»', async () => {
    mockApi(() => ({ items: ALL, nextCursor: null }));
    renderPanel({ ...assignment, canEdit: false });
    expect(await screen.findByRole('button', { name: 'Ana Pérez' })).toBeInTheDocument();
    expect(screen.getByText(/2 entregas por calificar/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Editar tarea' })).toBeNull();
  });

  it('en un curso de solo lectura pinta el aviso, ve las entregas y las notas, sin «Editar tarea» y con calificar desactivado', async () => {
    const m = mockApi(() => ({ items: ALL, nextCursor: null }));
    // `canEdit` y `canGrade` no bajan con el periodo cerrado: lo decide `readOnly`.
    const { container } = renderPanel({ ...assignment, readOnly: true });
    expect(await screen.findByText('Periodo cerrado: este curso es de solo lectura')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Editar tarea' })).toBeNull();
    const table = await screen.findByRole('table');
    expect(within(table).getByText('8,5 / 10')).toBeInTheDocument();
    await expectNoA11yViolations(container);
    await userEvent.click(screen.getByRole('button', { name: 'Ana Pérez' }));
    const sheet = await screen.findByRole('dialog', { name: /Entrega de Ana Pérez/ });
    expect(await within(sheet).findByText('Texto de Ana')).toBeInTheDocument();
    expect(within(sheet).getByRole('button', { name: 'Guardar calificación' })).toBeDisabled();
    expect(within(sheet).getByRole('textbox', { name: /Puntos/ })).toBeDisabled();
    expect(m.calls.some((c) => c.method === 'PUT')).toBe(false);
  });

  it('sin periodo cerrado no pinta el aviso', async () => {
    mockApi(() => ({ items: ALL, nextCursor: null }));
    renderPanel();
    await screen.findByRole('table');
    expect(screen.queryByText('Periodo cerrado: este curso es de solo lectura')).toBeNull();
  });

  it('cada celda de datos lleva la etiqueta de su columna', async () => {
    mockApi(() => ({ items: ALL, nextCursor: null }));
    renderPanel();
    await screen.findAllByRole('cell');
    expectStackedLabels();
  });
  describe('filtro por paralelo', () => {
    const group = (id: string, name: string): GroupDto => ({ id, name, idNumber: null, description: '', students: 3, teachers: 1 });
    const pickGroup = async (name: string) => {
      await userEvent.click(screen.getByRole('combobox', { name: 'Paralelo' }));
      await userEvent.click(await screen.findByRole('option', { name }));
    };

    it('el panel de entregas filtra por paralelo y lo manda en la petición', async () => {
      courseGroups = [group('g1', 'Paralelo A'), group('g2', 'Paralelo B')];
      const m = mockApi((url) => ({ items: url.searchParams.get('group') === 'g1' ? [ALL[0]!] : ALL, nextCursor: null }));
      renderPanel();
      await screen.findByRole('table');
      await waitFor(() => expect(screen.getByRole('combobox', { name: 'Paralelo' })).toHaveTextContent('Todos los paralelos'));
      expect(m.calls.some((c) => c.url.includes('group='))).toBe(false);
      await pickGroup('Paralelo A');
      await waitFor(() => expect(within(screen.getByRole('table')).getAllByRole('row')).toHaveLength(2));
      expect(m.calls.some((c) => c.url.includes('group=g1'))).toBe(true);
      // Se combina con el estado: ambos viajan en la misma petición.
      await userEvent.click(screen.getByRole('button', { name: 'Por calificar' }));
      await waitFor(() => expect(m.calls.some((c) => c.url.includes('status=pending') && c.url.includes('group=g1'))).toBe(true));
      await pickGroup('Sin paralelo');
      await waitFor(() => expect(m.calls.some((c) => c.url.includes('group=none'))).toBe(true));
    });

    it('cambiar de paralelo reinicia la lista: no arrastra la página siguiente del anterior', async () => {
      courseGroups = [group('g1', 'Paralelo A')];
      const m = mockApi((url) => (url.searchParams.get('group') === 'g1'
        ? { items: [ALL[3]!], nextCursor: null } : { items: [ALL[0]!], nextCursor: 'c2' }));
      renderPanel();
      await screen.findByRole('table');
      await userEvent.click(await screen.findByRole('button', { name: 'Cargar más' }));
      await waitFor(() => expect(m.calls.some((c) => c.url.includes('cursor=c2'))).toBe(true));
      await pickGroup('Paralelo A');
      await waitFor(() => expect(within(screen.getByRole('table')).getAllByRole('row')).toHaveLength(2));
      const last = m.calls.filter((c) => c.url.includes('group=g1')).at(-1)!;
      expect(last.url).not.toContain('cursor=');
    });

    it('sin paralelos no aparece ningún selector y la petición no lleva group', async () => {
      const m = mockApi(() => ({ items: ALL, nextCursor: null }));
      const { container } = renderPanel();
      await screen.findByRole('table');
      await waitFor(() => expect(m.calls.some((c) => c.url.endsWith('/groups'))).toBe(true));
      expect(screen.queryByRole('combobox', { name: 'Paralelo' })).toBeNull();
      expect(m.calls.some((c) => c.url.includes('group='))).toBe(false);
      await expectNoA11yViolations(container);
    });

    it('con paralelos el selector no tiene violaciones de accesibilidad', async () => {
      courseGroups = [group('g1', 'Paralelo A')];
      mockApi(() => ({ items: ALL, nextCursor: null }));
      const { container } = renderPanel();
      await screen.findByRole('combobox', { name: 'Paralelo' });
      await expectNoA11yViolations(container);
    });
  });
});
