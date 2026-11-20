import type { CourseAccess } from '@/lib/api/types';
import { renderWithProviders as render, screen } from '@/test/render';
import { course, myGrades } from './fixtures';
import GradesPage from './page';

vi.mock('server-only', () => ({}));
const m = vi.hoisted(() => ({ serverApiOrNull: vi.fn(), requireSession: vi.fn() }));
vi.mock('next/navigation', () => ({ redirect: (u: string) => { throw new Error(`NEXT_REDIRECT:${u}`); }, notFound: () => { throw new Error('NEXT_NOT_FOUND'); } }));
vi.mock('@/lib/auth/server', () => ({
  requireSession: (...a: unknown[]) => m.requireSession(...a),
  serverApiOrNull: (...a: unknown[]) => m.serverApiOrNull(...a),
}));
vi.mock('./lazy', () => ({
  LazyGradebookView: ({ courseId, canGrade, canViewAll, canUpdate, initialTab }: { courseId: string; canGrade: boolean; canViewAll: boolean; canUpdate: boolean; initialTab: string }) =>
    <p>libro:{courseId}:{String(canGrade)}:{String(canViewAll)}:{String(canUpdate)}<span>pestaña:{initialTab}</span></p>,
  LazyStructurePanel: ({ courseId, canManage, standalone }: { courseId: string; canManage: boolean; standalone: boolean }) =>
    <p>estructura:{courseId}:{String(canManage)}:{String(standalone)}</p>,
  LazyMyGradesView: ({ courseId, initial }: { courseId: string; initial: { official: { value: number } } }) => <p>mis notas:{courseId}:{initial.official.value}</p>,
}));

const params = { params: Promise.resolve({ id: 'c1' }), searchParams: Promise.resolve({}) };
const respond = (access: Partial<CourseAccess> | null, c: unknown = course(), mine: unknown = null) =>
  m.serverApiOrNull.mockImplementation(async (path: string) => (path.endsWith('/access') ? access : path.endsWith('/gradebook/me') ? mine : c));

beforeEach(() => { m.serverApiOrNull.mockReset(); m.requireSession.mockReset(); m.requireSession.mockImplementation(async (_path: string, load: (access: string) => Promise<unknown>) => ({ access: 'tok', me: { capabilities: [] }, data: await load('tok') })); });

describe('grades page', () => {
  it('requiere sesión con retorno aquí y abre el libro a quien califica', async () => {
    respond({ canGrade: true, canViewAllGrades: false, canUpdate: true });
    render(await GradesPage(params));
    expect(m.requireSession).toHaveBeenCalledWith('/courses/c1/grades', expect.any(Function));
    expect(m.serverApiOrNull).toHaveBeenCalledWith('/api/tenant/courses/c1/access', 'tok');
    expect(screen.getByText('libro:c1:true:false:true')).toBeInTheDocument();
    expect(screen.getByRole('navigation', { name: 'Ruta de navegación' })).toHaveTextContent('Calificaciones');
  });

  it('la pestaña de la URL (`?tab=structure`) abre la estructura, solo para quien administra el libro', async () => {
    respond({ canGrade: true, canViewAllGrades: false, canUpdate: true });
    render(await GradesPage({ ...params, searchParams: Promise.resolve({ tab: 'structure' }) }));
    expect(screen.getByText('pestaña:structure')).toBeInTheDocument();
  });

  it('sin course:update la pestaña de la URL no abre la estructura', async () => {
    respond({ canGrade: true, canViewAllGrades: false, canUpdate: false });
    render(await GradesPage({ ...params, searchParams: Promise.resolve({ tab: 'structure' }) }));
    expect(screen.getByText('pestaña:grid')).toBeInTheDocument();
  });

  it('quien solo ve todas las notas también entra', async () => {
    respond({ canGrade: false, canViewAllGrades: true, canUpdate: false });
    render(await GradesPage(params));
    expect(screen.getByText('libro:c1:false:true:false')).toBeInTheDocument();
  });

  it('quien solo administra el curso (course:update) ve el editor de la estructura, no el error de la cuadrícula', async () => {
    respond({ canGrade: false, canViewAllGrades: false, canUpdate: true });
    render(await GradesPage(params));
    expect(screen.getByText('estructura:c1:true:true')).toBeInTheDocument();
    expect(screen.queryByText(/^libro:/)).not.toBeInTheDocument();
  });

  it('en un curso de solo lectura el editor de la estructura solo se lee', async () => {
    respond({ canGrade: false, canViewAllGrades: false, canUpdate: true }, course({ readOnly: true }));
    render(await GradesPage(params));
    expect(screen.getByText('estructura:c1:false:true')).toBeInTheDocument();
  });

  it('con el periodo cerrado quien solo administra el curso sigue viendo la estructura (de solo lectura), no el acceso denegado', async () => {
    // `canUpdate` baja con el periodo cerrado; `canViewAsEditor` (el permiso real) no
    respond({ canGrade: false, canViewAllGrades: false, canUpdate: false, canViewAsEditor: true, readOnly: true }, course({ readOnly: true }));
    render(await GradesPage(params));
    expect(screen.getByText('estructura:c1:false:true')).toBeInTheDocument();
    expect(m.serverApiOrNull).not.toHaveBeenCalledWith('/api/tenant/courses/c1/gradebook/me', 'tok');
  });

  it('con el periodo cerrado quien califica y administra el curso conserva la pestaña de la estructura', async () => {
    respond({ canGrade: true, canViewAllGrades: false, canUpdate: false, canViewAsEditor: true, readOnly: true }, course({ readOnly: true }));
    render(await GradesPage(params));
    expect(screen.getByText('libro:c1:true:false:true')).toBeInTheDocument();
  });

  it('el estudiante ve «Mis notas» en esta misma ruta, con lo que ya leyó el servidor', async () => {
    respond({ canGrade: false, canViewAllGrades: false, canUpdate: false }, course(), myGrades());
    render(await GradesPage(params));
    expect(m.serverApiOrNull).toHaveBeenCalledWith('/api/tenant/courses/c1/gradebook/me', 'tok');
    expect(screen.getByText('mis notas:c1:8.25')).toBeInTheDocument();
    expect(screen.getByRole('navigation', { name: 'Ruta de navegación' })).toHaveTextContent('Mis notas');
    expect(screen.queryByText(/^libro:/)).not.toBeInTheDocument();
  });

  it('quien no es estudiante ni califica (el servidor niega «Mis notas») ve el acceso denegado', async () => {
    respond({ canGrade: false, canViewAllGrades: false, canUpdate: false }, course(), null);
    await expect(GradesPage(params)).rejects.toThrow('NEXT_REDIRECT:/forbidden');
  });

  it('es un 404 si el curso o el acceso no se pueden leer', async () => {
    respond({ canGrade: true }, null);
    await expect(GradesPage(params)).rejects.toThrow('NEXT_NOT_FOUND');
    respond(null);
    await expect(GradesPage(params)).rejects.toThrow('NEXT_NOT_FOUND');
  });
});
