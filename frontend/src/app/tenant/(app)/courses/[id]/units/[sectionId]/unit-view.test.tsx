import type { CourseDto, CourseMaterialDto } from '@/lib/api/types';
import type { CalendarPage } from '@/lib/calendar/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { act, renderWithProviders as render, screen, within } from '@/test/render';
import { deadline, event } from '../../calendar/fixtures';
import { item, lockedSection, material, page, progress, section } from '../fixtures';
import { UnitView } from './unit-view';

vi.mock('next/navigation', () => ({
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn(), back: vi.fn(), prefetch: vi.fn() }),
  usePathname: () => '/courses/c1/units/s2',
  useSearchParams: () => new URLSearchParams(''),
}));

const course: CourseDto = { id: 'c1', categoryId: null, shortName: 'MAT', fullName: 'Matemática', idNumber: null, summary: '', visible: true, startAt: null, endAt: null };
const units = material([
  section('s1', 'Sección 1', 0, [item('a', 's1', 'RESOURCES', { title: 'Conjuntos' })]),
  section('s2', 'Funciones lineales', 1, [
    item('b', 's2', 'RESOURCES', { title: 'Vídeo: la recta' }),
    item('c', 's2', 'ASSESSMENT', { kind: 'ASSIGNMENT', title: 'Prueba de unidad', link: null }),
  ], { summary: 'Rectas, pendientes y ecuaciones' }),
  section('s3', 'Sección 3', 2, []),
  lockedSection('s4', 'Matrices', 3, '2026-11-24T15:00:00Z'),
]);
const unit = { id: 's2', title: 'Funciones lineales', position: 1 };

function mockApi(cal: CalendarPage = page({ deadlines: [deadline({ itemId: 'c', at: '2099-01-10T04:59:00Z' })] }), mat: CourseMaterialDto = units) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    if (url.includes('/material')) return Response.json(mat);
    if (url.endsWith('/progress')) return Response.json(progress({ s1: 100, s2: 60 }));
    if (url.includes('tenant/calendar?')) return Response.json(cal);
    return Response.json({});
  });
}

const view = (over: Partial<Parameters<typeof UnitView>[0]> = {}) =>
  render(<UnitView courseId="c1" course={course} sectionId="s2" view="student" canEdit={false} timezone="America/Guayaquil" initialMaterial={units} breadcrumbs={<nav aria-label="Ruta">migas</nav>} {...over} />);

describe('UnitView', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('shows the five blocks in order: resources, activities, assessment, project and live classes', () => {
    mockApi();
    view();
    expect(screen.getAllByRole('region').map((r) => within(r).getByRole('heading', { level: 2 }).textContent))
      .toEqual(['Recursos de aprendizaje', 'Actividades de aprendizaje autónomo', 'Evaluación de la unidad', 'Proyecto interdisciplinario', 'Clases síncronas']);
    expect(screen.getByRole('button', { name: /Vídeo: la recta/ })).toBeInTheDocument();
  });

  it('heads the unit with «course · Unidad n», its own title as h1 and its summary', () => {
    mockApi();
    view();
    expect(screen.getByText('MAT · Unidad 2')).toBeInTheDocument();
    expect(screen.getByRole('heading', { level: 1, name: 'Funciones lineales' })).toBeInTheDocument();
    expect(screen.getByText('Rectas, pendientes y ecuaciones')).toBeInTheDocument();
  });

  it('a generic title («Sección 3») becomes «Unidad 3» with only the course above', () => {
    mockApi();
    view({ sectionId: 's3' });
    expect(screen.getByRole('heading', { level: 1, name: 'Unidad 3' })).toBeInTheDocument();
    expect(screen.getByText('MAT')).toBeInTheDocument();
    expect(screen.queryByText('MAT · Unidad 3')).toBeNull();
  });

  it('chips: the progress of the unit and the next due date', async () => {
    mockApi();
    view();
    expect(await screen.findByText('60 % completado')).toBeInTheDocument();
    expect(await screen.findByText('Próxima entrega: 9 ene')).toBeInTheDocument();
  });

  it('the closest of next class and next due date wins', async () => {
    mockApi(page({
      events: [event({ startsAt: '2099-01-05T15:00:00Z', endsAt: '2099-01-05T16:00:00Z', section: unit })],
      deadlines: [deadline({ itemId: 'c', at: '2099-01-10T04:59:00Z' })],
    }));
    view();
    expect(await screen.findByText(/^Próxima clase:/)).toBeInTheDocument();
    expect(screen.queryByText(/^Próxima entrega:/)).toBeNull();
  });

  it('«Editar unidad» only for whoever edits, pointing at the editor revealing this unit', () => {
    mockApi();
    const { unmount } = view();
    expect(screen.queryByRole('link', { name: 'Editar unidad' })).toBeNull();
    unmount();
    view({ view: 'editor', canEdit: true });
    expect(screen.getByRole('link', { name: 'Editar unidad' })).toHaveAttribute('href', '/courses/c1?tab=content&edit=1&unit=s2');
  });

  it('the units list marks the current one, states each one in text and does not link the locked one', async () => {
    mockApi();
    view();
    const nav = screen.getByRole('navigation', { name: 'Unidades' });
    const current = within(nav).getByRole('link', { name: /Funciones lineales/ });
    expect(current).toHaveAttribute('aria-current', 'page');
    expect(within(nav).getByRole('link', { name: /Unidad 1/ })).toHaveAttribute('href', '/courses/c1/units/s1');
    expect(await within(nav).findByText(/Completada/)).toBeInTheDocument();
    expect(within(current).getByText(/En curso/)).toBeInTheDocument();
    expect(within(nav).queryByRole('link', { name: /Matrices/ })).toBeNull();
    const locked = within(nav).getByText('Matrices').closest('[title]');
    expect(locked).toHaveAttribute('title', 'Se abre el 24 nov');
    expect(within(nav).getByText(/Bloqueada/)).toBeInTheDocument();
  });

  it('in the preview the units list keeps ?preview=1', () => {
    mockApi();
    view({ canEdit: true });
    expect(within(screen.getByRole('navigation', { name: 'Unidades' })).getByRole('link', { name: /Unidad 1/ })).toHaveAttribute('href', '/courses/c1/units/s1?preview=1');
  });

  describe('clock', () => {
    // «Clase en vivo» de la unidad: 15:00Z–16:00Z del 3 de noviembre de 2026; «Unirse» desde las 14:45Z.
    const live = () => mockApi(page({ events: [event({ section: unit })] }));
    // Solo el reloj y el intervalo: las esperas de Testing Library y de React Query siguen con temporizadores reales.
    beforeEach(() => vi.useFakeTimers({ toFake: ['Date', 'setInterval', 'clearInterval'] }));
    afterEach(() => vi.useRealTimers());

    it('offers «Unirse» once the join window opens, without reloading', async () => {
      vi.setSystemTime(new Date('2026-11-03T14:40:00Z'));
      live();
      view();
      const region = screen.getByRole('region', { name: 'Clases síncronas' });
      expect(await within(region).findByRole('heading', { level: 3, name: 'Clase en vivo' })).toBeInTheDocument();
      expect(within(region).queryByRole('link', { name: 'Unirse' })).toBeNull();
      act(() => { vi.advanceTimersByTime(6 * 60_000); });
      expect(within(region).getByRole('link', { name: 'Unirse' })).toHaveAttribute('href', 'https://zoom.us/j/1');
    });

    it('a class in progress is still the current one: «Unirse» and the header chip', async () => {
      vi.setSystemTime(new Date('2026-11-03T15:30:00Z'));
      live();
      view();
      const region = screen.getByRole('region', { name: 'Clases síncronas' });
      expect(await within(region).findByRole('heading', { level: 3, name: 'Clase en vivo' })).toBeInTheDocument();
      expect(within(region).getByRole('link', { name: 'Unirse' })).toBeInTheDocument();
      expect(screen.getByText(/^Próxima clase:/)).toBeInTheDocument();
      // Al terminar deja de ser la próxima clase.
      act(() => { vi.advanceTimersByTime(31 * 60_000); });
      expect(within(region).queryByRole('heading', { level: 3, name: 'Clase en vivo' })).toBeNull();
      expect(within(region).getByText('No hay clases programadas')).toBeInTheDocument();
    });
  });

  it('has no axe violations', async () => {
    mockApi();
    const { container } = view({ view: 'editor', canEdit: true });
    await screen.findByText('Próxima entrega: 9 ene');
    await expectNoA11yViolations(container);
  });
});
