import type { CategoryDto, CourseDto } from '@/lib/api/types';
import type { PeriodDto } from '@/lib/periods/types';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { EditCourseSheet } from './edit-course-sheet';

const course: CourseDto = { id: 'c1', categoryId: null, shortName: 'MAT101', fullName: 'Matemática 101', idNumber: null, summary: '', visible: true, startAt: null, endAt: null, groupMode: 'NONE', periodId: null, readOnly: false };
const cats: CategoryDto[] = [{ id: 'k1', parentId: null, name: 'Ciencias', idNumber: null, description: '', visible: true, sortOrder: 0 }];
const period = (id: string, name: string, status: PeriodDto['status']): PeriodDto => ({ id, name, code: null, startsOn: null, endsOn: null, status, courseCount: null });
const periods = [period('p1', '2026-1', 'ACTIVE'), period('p0', '2025-2', 'CLOSED')];
const problem = (status: number, code: string) => new Response(JSON.stringify({ status, code }), { status, headers: { 'content-type': 'application/problem+json' } });

/** Serves the periods and records the PATCH and move calls; `patchReply` decides the answer to saving. */
function serve(patchReply: () => Response = () => Response.json(course)) {
  const patches: Record<string, unknown>[] = [];
  const moves: unknown[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
    const u = String(url);
    if (init?.method === 'PATCH') { patches.push(JSON.parse(String(init.body))); return patchReply(); }
    if (init?.method === 'POST' && u.endsWith('/move')) { moves.push(JSON.parse(String(init.body))); return Response.json(course); }
    if (u.endsWith('/tenant/periods')) return Response.json(periods);
    return Response.json({});
  });
  return { patches, moves };
}
const show = (c: CourseDto = course, onOpenChange = vi.fn()) => {
  render(<EditCourseSheet course={c} categories={cats} canCreate open onOpenChange={onOpenChange} />);
  return onOpenChange;
};

describe('EditCourseSheet', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('is a dialog titled «Editar curso» prefilled with the course', async () => {
    serve();
    show();
    expect(await screen.findByRole('dialog', { name: 'Editar curso' })).toBeInTheDocument();
    expect(screen.getByLabelText(/^Nombre completo/)).toHaveValue('Matemática 101');
    expect(screen.getByLabelText(/^Código/)).toHaveValue('MAT101');
    expect(screen.getByRole('checkbox', { name: 'Visible para los estudiantes' })).toBeChecked();
  });

  it('sends the edited values in one PATCH, closes and does not move nor send the period when they did not change', async () => {
    const { patches, moves } = serve();
    const onOpenChange = show();
    const full = screen.getByLabelText(/^Nombre completo/);
    await userEvent.clear(full);
    await userEvent.type(full, '  Álgebra  ');
    await userEvent.click(screen.getByRole('checkbox', { name: 'Visible para los estudiantes' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(patches).toHaveLength(1));
    expect(patches[0]).toEqual({ fullName: 'Álgebra', shortName: 'MAT101', visible: false });
    expect(moves).toHaveLength(0);
    await waitFor(() => expect(onOpenChange).toHaveBeenCalledWith(false));
    expect(await screen.findByText('Cambios guardados')).toBeInTheDocument();
  });

  it('sends the new period (periodId) and, when it is cleared, clearPeriod', async () => {
    const { patches } = serve();
    const { unmount } = render(<EditCourseSheet course={course} categories={cats} canCreate open onOpenChange={vi.fn()} />);
    await userEvent.click(await screen.findByRole('combobox', { name: 'Periodo' }));
    await userEvent.click(screen.getByRole('option', { name: '2026-1 · Activo' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(patches).toHaveLength(1));
    expect(patches[0]).toMatchObject({ periodId: 'p1' });
    expect(patches[0]).not.toHaveProperty('clearPeriod');
    unmount();

    render(<EditCourseSheet course={{ ...course, periodId: 'p1' }} categories={cats} canCreate open onOpenChange={vi.fn()} />);
    await userEvent.click(await screen.findByRole('combobox', { name: 'Periodo' }));
    await userEvent.click(screen.getByRole('option', { name: 'Sin periodo' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(patches).toHaveLength(2));
    expect(patches[1]).toMatchObject({ clearPeriod: true });
    expect(patches[1]).not.toHaveProperty('periodId');
  });

  it('calls move only when the category changed', async () => {
    const { patches, moves } = serve();
    show();
    await userEvent.click(screen.getByRole('combobox', { name: 'Categoría' }));
    await userEvent.click(screen.getByRole('option', { name: 'Ciencias' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(moves).toEqual([{ categoryId: 'k1' }]));
    expect(patches).toHaveLength(1);
    expect(patches[0]).not.toHaveProperty('categoryId');
  });

  it('without canCreate the category is locked (the move needs course:create) and a save only sends the PATCH', async () => {
    const { patches, moves } = serve();
    render(<EditCourseSheet course={{ ...course, categoryId: 'k1' }} categories={cats} canCreate={false} open onOpenChange={vi.fn()} />);
    const category = screen.getByRole('combobox', { name: 'Categoría' });
    expect(category).toBeDisabled();
    expect(category).toHaveTextContent('Ciencias');
    expect(screen.getByText('Necesitas el permiso para crear cursos para cambiar la categoría.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(patches).toHaveLength(1));
    expect(moves).toHaveLength(0);
  });

  it('shows the duplicate-code notice on 409 CONFLICT and stays open', async () => {
    serve(() => problem(409, 'CONFLICT'));
    const onOpenChange = show();
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Ya existe un curso con ese código.')).toBeInTheDocument();
    expect(onOpenChange).not.toHaveBeenCalled();
  });

  it('explains a closed period (COURSE_READ_ONLY) and any other failure generically', async () => {
    serve(() => problem(409, 'COURSE_READ_ONLY'));
    const { unmount } = render(<EditCourseSheet course={course} categories={cats} canCreate open onOpenChange={vi.fn()} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText(/solo lectura/)).toBeInTheDocument();
    unmount();

    vi.restoreAllMocks();
    serve(() => problem(500, 'INTERNAL'));
    render(<EditCourseSheet course={course} categories={cats} canCreate open onOpenChange={vi.fn()} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByRole('alert')).toBeInTheDocument();
  });

  it('requires name and code before calling the API', async () => {
    const spy = serve();
    show();
    await userEvent.clear(screen.getByLabelText(/^Nombre completo/));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Este campo es obligatorio')).toBeInTheDocument();
    expect(spy.patches).toHaveLength(0);
  });
});
