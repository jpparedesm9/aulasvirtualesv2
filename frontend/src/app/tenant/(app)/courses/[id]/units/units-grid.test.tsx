import type { CourseMaterialDto } from '@/lib/api/types';
import type { CourseProgress } from '@/lib/progress/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import { event } from '../calendar/fixtures';
import { item, lockedSection, material, page, progress, section } from './fixtures';
import { UnitsGrid } from './units-grid';

const push = vi.hoisted(() => vi.fn());
vi.mock('next/navigation', () => ({
  useRouter: () => ({ push, replace: vi.fn(), refresh: vi.fn(), back: vi.fn(), prefetch: vi.fn() }),
  usePathname: () => '/courses/c1',
  useSearchParams: () => new URLSearchParams(''),
}));

const units = material([
  section('s1', 'Sección 1', 0, [item('a', 's1', 'RESOURCES', { title: 'Conjuntos' })]),
  section('s2', 'Funciones lineales', 1, [item('b', 's2', 'RESOURCES', { title: 'Rectas paralelas' }), item('c', 's2', 'ACTIVITIES', { title: 'Taller de rectas' })]),
  section('s3', 'Sistemas', 2, [item('d', 's3', 'ACTIVITIES', { title: 'Práctica' })]),
  lockedSection('s4', 'Matrices', 3, '2026-11-24T15:00:00Z'),
]);
const editorUnits = material([
  section('s1', 'Sección 1', 0, [item('a', 's1', 'RESOURCES', { title: 'Conjuntos' }), item('x', 's1', 'RESOURCES', { title: 'Borrador secreto', status: 'DRAFT', visibleToStudents: false })]),
  section('s2', 'Funciones lineales', 1, [], { status: 'DRAFT', visibleToStudents: false }),
  section('s4', 'Matrices', 2, [], { status: 'SCHEDULED', visibleToStudents: false, publishAt: '2026-11-24T15:00:00Z' }),
], true);

function mockApi({ student = units, editor = editorUnits, prog = progress({ s1: 100, s2: 60, s3: 0 }) }: { student?: CourseMaterialDto; editor?: CourseMaterialDto; prog?: CourseProgress } = {}) {
  const calls: string[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    calls.push(url);
    if (url.includes('/material?view=student')) return Response.json(student);
    if (url.endsWith('/material')) return Response.json(editor);
    if (url.endsWith('/progress')) return Response.json(prog);
    if (url.includes('tenant/calendar?')) return Response.json(page({ events: [event({ startsAt: '2099-01-01T15:00:00Z', endsAt: '2099-01-01T16:00:00Z', section: { id: 's2', title: 'Funciones lineales', position: 1 } })] }));
    return Response.json({});
  });
  return calls;
}

const grid = (over: Partial<Parameters<typeof UnitsGrid>[0]> = {}) =>
  render(<UnitsGrid courseId="c1" view="student" timezone="America/Guayaquil" canEdit={false} {...over} />);

describe('UnitsGrid', () => {
  beforeEach(() => { vi.restoreAllMocks(); push.mockClear(); });

  it('shows one card per unit under the h2, with the unit number as overline and the own title as heading', async () => {
    mockApi();
    grid();
    expect(await screen.findByRole('heading', { level: 2, name: 'Mis unidades de estudio' })).toBeInTheDocument();
    const cards = await screen.findAllByRole('listitem');
    expect(cards).toHaveLength(4);
    const second = within(cards[1]!);
    expect(second.getByText('Unidad 2')).toBeInTheDocument();
    expect(second.getByRole('heading', { level: 3, name: 'Funciones lineales' })).toBeInTheDocument();
    expect(second.getByRole('link', { name: /Funciones lineales/ })).toHaveAttribute('href', '/courses/c1/units/s2');
    expect(second.getByText('En curso · 60 %')).toBeInTheDocument();
    // La línea de contexto: la próxima clase de la unidad gana a los conteos.
    expect(await second.findByText(/^Próxima clase:/)).toBeInTheDocument();
    expect(within(cards[0]!).getByText('Completada · 100 %')).toBeInTheDocument();
    expect(within(cards[2]!).getByText('Disponible')).toBeInTheDocument();
    expect(within(cards[2]!).getByText('0 recursos · 1 actividad')).toBeInTheDocument();
  });

  it('el enlace de la tarjeta se nombra con el antetítulo y el título (aria-labelledby), sin el estado', async () => {
    mockApi();
    const { container } = grid();
    expect(await screen.findByRole('link', { name: 'Unidad 2 Funciones lineales' })).toBeInTheDocument();
    // Sin antetítulo (título genérico) el nombre es solo el título.
    expect(screen.getByRole('link', { name: 'Unidad 1' })).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('a unit titled «Sección 1» does not repeat the label', async () => {
    mockApi();
    grid();
    const first = within((await screen.findAllByRole('listitem'))[0]!);
    expect(first.getByRole('heading', { level: 3, name: 'Unidad 1' })).toBeInTheDocument();
    expect(first.getAllByText('Unidad 1')).toHaveLength(1);
  });

  it('the locked unit is not a link and says when it opens', async () => {
    mockApi();
    grid();
    const cards = await screen.findAllByRole('listitem');
    const locked = within(cards[3]!);
    expect(locked.queryByRole('link')).toBeNull();
    expect(locked.getByText('Bloqueada · Se abre el 24 nov')).toBeInTheDocument();
    expect(screen.getAllByRole('link')).toHaveLength(3);
  });

  it('shows «Avance del curso» only with tracking', async () => {
    mockApi();
    const first = grid();
    expect(await screen.findByRole('progressbar', { name: 'Avance del curso' })).toHaveAttribute('aria-valuenow', '38');
    // El rótulo también se ve (no solo el nombre accesible de la barra).
    expect(screen.getByText('Avance del curso', { selector: 'span' })).toBeVisible();
    first.unmount();
    mockApi({ prog: progress({}, false) });
    grid();
    await screen.findAllByRole('listitem');
    expect(screen.queryByRole('progressbar', { name: 'Avance del curso' })).toBeNull();
    expect(screen.queryByText('Avance del curso')).toBeNull();
    // Sin seguimiento no hay barra ni estado en las tarjetas: solo conteos.
    expect(screen.queryByText(/Disponible|En curso|Completada/)).toBeNull();
  });

  it('offers «Editar contenido» only in the editor view to someone who can edit, with status badges', async () => {
    const calls = mockApi();
    const onEdit = vi.fn();
    const first = grid({ canEdit: true, onEdit });
    await screen.findAllByRole('listitem');
    expect(screen.queryByRole('button', { name: 'Editar contenido' })).toBeNull();
    first.unmount();
    grid({ view: 'editor', canEdit: true, onEdit });
    const cards = await screen.findAllByRole('listitem');
    expect(calls).toContain('/bff/tenant/courses/c1/material');
    await userEvent.click(screen.getByRole('button', { name: 'Editar contenido' }));
    expect(onEdit).toHaveBeenCalledTimes(1);
    expect(within(cards[1]!).getByText('Borrador')).toBeInTheDocument();
    expect(within(cards[2]!).getByText('Programada')).toBeInTheDocument();
    // Quien edita abre también las unidades en borrador o programadas.
    expect(screen.getAllByRole('link')).toHaveLength(3);
  });

  it('«Buscar en el contenido» opens and filters by title', async () => {
    mockApi();
    grid();
    const toggle = await screen.findByRole('button', { name: 'Buscar en el contenido' });
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    expect(screen.queryByRole('searchbox')).toBeNull();
    await userEvent.click(toggle);
    expect(toggle).toHaveAttribute('aria-expanded', 'true');
    await userEvent.type(await screen.findByRole('searchbox', { name: 'Buscar en el contenido' }), 'taller');
    expect(screen.getByRole('button', { name: /Taller de rectas/ })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Rectas paralelas/ })).toBeNull();
  });

  it('in the preview of the editor the cards open the unit with ?preview=1; elsewhere, without it', async () => {
    mockApi();
    const first = grid({ canEdit: true, preview: true });
    expect(await screen.findByRole('link', { name: /Funciones lineales/ })).toHaveAttribute('href', '/courses/c1/units/s2?preview=1');
    first.unmount();
    const second = grid({ view: 'editor', canEdit: true, onEdit: vi.fn() });
    expect(await screen.findByRole('link', { name: /Funciones lineales/ })).toHaveAttribute('href', '/courses/c1/units/s2');
    second.unmount();
    grid();
    expect(await screen.findByRole('link', { name: /Funciones lineales/ })).toHaveAttribute('href', '/courses/c1/units/s2');
  });

  it('the search under the editor grid looks in the student view: no drafts', async () => {
    const calls = mockApi();
    grid({ view: 'editor', canEdit: true, onEdit: vi.fn() });
    await userEvent.click(await screen.findByRole('button', { name: 'Buscar en el contenido' }));
    await userEvent.type(await screen.findByRole('searchbox', { name: 'Buscar en el contenido' }), 'o');
    expect(await screen.findByRole('button', { name: /Conjuntos/ })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Borrador secreto/ })).toBeNull();
    expect(calls).toContain('/bff/tenant/courses/c1/material?view=student');
    await userEvent.click(screen.getByRole('button', { name: /Conjuntos/ }));
    expect(push).toHaveBeenCalledWith('/courses/c1/learn?item=a&preview=1');
  });

  it('shows the empty state without units', async () => {
    mockApi({ student: material([]) });
    grid();
    expect(await screen.findByText('Todavía no hay contenido')).toBeInTheDocument();
    expect(screen.queryByRole('list')).toBeNull();
  });

  it('has no axe violations', async () => {
    mockApi();
    const { container } = grid();
    await screen.findAllByRole('listitem');
    await screen.findByText(/^Próxima clase:/);
    await expectNoA11yViolations(container);
  });
});
