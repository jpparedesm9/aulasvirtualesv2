import type { CourseDto, CourseMaterialDto } from '@/lib/api/types';
import type { CalendarPage } from '@/lib/calendar/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { act, cleanup, fireEvent, renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import { deadline, event } from '../../calendar/fixtures';
import { item, lockedSection, material, page, progress, section } from '../fixtures';
import { UnitView } from './unit-view';

const nav = vi.hoisted(() => ({ path: '/courses/c1/units/s2', push: vi.fn() }));
vi.mock('next/navigation', () => ({
  useRouter: () => ({ push: nav.push, replace: vi.fn(), refresh: vi.fn(), back: vi.fn(), prefetch: vi.fn() }),
  usePathname: () => nav.path,
  useSearchParams: () => new URLSearchParams(''),
}));

const course: CourseDto = { id: 'c1', categoryId: null, shortName: 'MAT', fullName: 'Matemática', idNumber: null, summary: '', visible: true, startAt: null, endAt: null, groupMode: 'NONE', periodId: null, readOnly: false };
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

const view = (over: Partial<Parameters<typeof UnitView>[0]> = {}) => {
  // En producción la ruta es la de la página abierta; aquí sigue a `sectionId` salvo que una prueba la mueva a propósito.
  nav.path = `/courses/c1/units/${over.sectionId ?? 's2'}`;
  return render(<UnitView courseId="c1" course={course} sectionId="s2" view="student" canEdit={false} timezone="America/Guayaquil" initialMaterial={units} {...over} />);
};

describe('UnitView', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('pinta las migas «Cursos › código › unidad»', () => {
    mockApi();
    view();
    const crumbs = screen.getByRole('navigation', { name: 'Ruta de navegación' });
    expect(within(crumbs).getByRole('link', { name: 'Cursos' })).toHaveAttribute('href', '/courses');
    expect(within(crumbs).getByRole('link', { name: 'MAT' })).toHaveAttribute('href', '/courses/c1');
    expect(within(crumbs).getByText('Funciones lineales')).toHaveAttribute('aria-current', 'page');
  });

  describe('cambio de unidad sin recargar', () => {
    it('un clic en la lista cambia la ruta con pushState y no navega', async () => {
      mockApi();
      const push = vi.spyOn(window.history, 'pushState');
      const scroll = vi.spyOn(window, 'scrollTo').mockImplementation(() => {});
      view();
      const link = within(screen.getByRole('navigation', { name: 'Unidades' })).getByRole('link', { name: /Unidad 1/ });
      const notPrevented = fireEvent.click(link);
      expect(notPrevented).toBe(false);
      expect(push).toHaveBeenCalledWith(null, '', '/courses/c1/units/s1');
      expect(scroll).toHaveBeenCalledWith({ top: 0 });
    });

    it('Ctrl+clic deja que el navegador abra el enlace en otra pestaña', () => {
      mockApi();
      const push = vi.spyOn(window.history, 'pushState');
      view();
      const link = within(screen.getByRole('navigation', { name: 'Unidades' })).getByRole('link', { name: /Unidad 1/ });
      expect(fireEvent.click(link, { ctrlKey: true })).toBe(true);
      expect(push).not.toHaveBeenCalled();
    });

    it('la unidad abierta sigue a la ruta: título, marcador y foco; Atrás vuelve a la anterior', () => {
      mockApi();
      const { rerender } = view();
      expect(screen.getByRole('heading', { level: 1, name: 'Funciones lineales' })).toBeInTheDocument();
      nav.path = '/courses/c1/units/s1';
      rerender(<UnitView courseId="c1" course={course} sectionId="s2" view="student" canEdit={false} timezone="America/Guayaquil" initialMaterial={units} />);
      const h1 = screen.getByRole('heading', { level: 1, name: 'Unidad 1' });
      expect(h1).toHaveFocus();
      expect(h1.previousElementSibling).toHaveTextContent(/^MAT$/);
      expect(within(screen.getByRole('navigation', { name: 'Unidades' })).getByRole('link', { name: /Unidad 1/ })).toHaveAttribute('aria-current', 'page');
      expect(within(screen.getByRole('navigation', { name: 'Ruta de navegación' })).getByText('Unidad 1')).toHaveAttribute('aria-current', 'page');
      nav.path = '/courses/c1/units/s2';
      rerender(<UnitView courseId="c1" course={course} sectionId="s2" view="student" canEdit={false} timezone="America/Guayaquil" initialMaterial={units} />);
      expect(screen.getByRole('heading', { level: 1, name: 'Funciones lineales' })).toHaveFocus();
    });

    it('una ruta bloqueada o desconocida vuelve a la unidad de la carga', () => {
      mockApi();
      view();
      for (const path of ['/courses/c1/units/s4', '/courses/c1/units/nope', '/courses/c1/other']) {
        nav.path = path;
        expect(screen.getByRole('heading', { level: 1, name: 'Funciones lineales' })).toBeInTheDocument();
      }
    });

    it('anterior y siguiente: saltan la bloqueada, la primera no tiene anterior y la última no tiene siguiente', () => {
      mockApi();
      const push = vi.spyOn(window.history, 'pushState');
      vi.spyOn(window, 'scrollTo').mockImplementation(() => {});
      view();
      const pager = screen.getByRole('navigation', { name: 'Cambiar de unidad' });
      expect(within(pager).getByRole('link', { name: 'Unidad anterior: Unidad 1' })).toHaveAttribute('href', '/courses/c1/units/s1');
      fireEvent.click(within(pager).getByRole('link', { name: 'Siguiente unidad: Unidad 3' }));
      expect(push).toHaveBeenCalledWith(null, '', '/courses/c1/units/s3');
      cleanup();
      view({ sectionId: 's3' });
      const last = screen.getByRole('navigation', { name: 'Cambiar de unidad' });
      expect(within(last).queryByRole('link', { name: /Siguiente unidad/ })).toBeNull();
      expect(within(last).getByRole('link', { name: 'Unidad anterior: Funciones lineales' })).toBeInTheDocument();
    });

    it('en la vista previa los enlaces de anterior y siguiente conservan ?preview=1', () => {
      mockApi();
      view({ canEdit: true });
      expect(within(screen.getByRole('navigation', { name: 'Cambiar de unidad' })).getByRole('link', { name: /Siguiente unidad/ })).toHaveAttribute('href', '/courses/c1/units/s3?preview=1');
    });
  });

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
    expect(screen.getByRole('heading', { level: 1 }).previousElementSibling).toHaveTextContent(/^MAT$/);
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

  describe('«Diseñar con IA» entry', () => {
    it('showsDesignWithAiLinkToTheDesignPageWhenEditorAndEnabled', () => {
      mockApi();
      view({ view: 'editor', canEdit: true, designerEnabled: true });
      expect(screen.getByRole('link', { name: 'Diseñar con IA' })).toHaveAttribute('href', '/courses/c1/units/s2/design');
    });

    it('encodes both ids in the design link', () => {
      mockApi();
      view({ courseId: 'c 1', sectionId: 's/2', view: 'editor', canEdit: true, designerEnabled: true, initialMaterial: material([section('s/2', 'Funciones lineales', 0, [])]) });
      expect(screen.getByRole('link', { name: 'Diseñar con IA' })).toHaveAttribute('href', '/courses/c%201/units/s%2F2/design');
    });

    it('hidesItWhenDisabled', () => {
      mockApi();
      const { unmount } = view({ view: 'editor', canEdit: true });
      expect(screen.queryByRole('link', { name: 'Diseñar con IA' })).toBeNull();
      unmount();
      view({ view: 'editor', canEdit: true, designerEnabled: false });
      expect(screen.queryByRole('link', { name: 'Diseñar con IA' })).toBeNull();
    });

    it('hidesItForStudentsEvenIfEnabled', () => {
      mockApi();
      view({ canEdit: false, designerEnabled: true });
      expect(screen.queryByRole('link', { name: 'Diseñar con IA' })).toBeNull();
    });

    it('staysNextToEditUnit', () => {
      mockApi();
      view({ view: 'editor', canEdit: true, designerEnabled: true });
      const ai = screen.getByRole('link', { name: 'Diseñar con IA' });
      const edit = screen.getByRole('link', { name: 'Editar unidad' });
      // Same container, AI button first (to the left), same size.
      expect(ai.parentElement).toBe(edit.parentElement);
      expect(ai.compareDocumentPosition(edit) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
      expect(ai).toHaveAttribute('data-variant', 'ai');
      expect(ai.className).toContain('h-control');
      expect(edit.className).toContain('h-control');
    });

    it('also shows in the student preview, like «Editar unidad»', () => {
      mockApi();
      view({ canEdit: true, designerEnabled: true });
      expect(screen.getByRole('link', { name: 'Editar unidad' })).toBeInTheDocument();
      expect(screen.getByRole('link', { name: 'Diseñar con IA' })).toBeInTheDocument();
    });
  });

  it('en un curso de solo lectura quien edita ve la vista de editor sin «Editar unidad» ni «Nueva clase», y abre el aula en vista previa', async () => {
    mockApi(page({ events: [] }));
    view({ view: 'editor', canEdit: false, viewAsEditor: true });
    expect(screen.queryByRole('link', { name: 'Editar unidad' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Nueva clase' })).toBeNull();
    nav.push.mockClear();
    await userEvent.click(screen.getByRole('button', { name: /Vídeo: la recta/ }));
    expect(nav.push).toHaveBeenCalledWith('/courses/c1/learn?item=b&preview=1');
    // La lista de unidades del editor también muestra la bloqueada (está programada).
    expect(within(screen.getByRole('navigation', { name: 'Unidades' })).getByRole('link', { name: /Matrices/ })).toBeInTheDocument();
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
