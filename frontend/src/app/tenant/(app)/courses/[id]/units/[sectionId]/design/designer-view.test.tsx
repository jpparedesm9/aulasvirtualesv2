import type { CourseDto } from '@/lib/api/types';
import type { DesignDraft } from '@/lib/designer/types';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import { DesignerView } from './designer-view';

const nav = vi.hoisted(() => ({ push: vi.fn() }));
vi.mock('next/navigation', () => ({
  useRouter: () => ({ push: nav.push, replace: vi.fn(), refresh: vi.fn(), back: vi.fn(), prefetch: vi.fn() }),
  usePathname: () => '/courses/c1/units/s2/design',
  useSearchParams: () => new URLSearchParams(''),
}));

const course: CourseDto = { id: 'c1', categoryId: null, shortName: 'MAT', fullName: 'Matemática', idNumber: null, summary: '', visible: true, startAt: null, endAt: null, groupMode: 'NONE', periodId: null, readOnly: false };
const unit = { id: 's2', title: 'Funciones lineales', position: 1 };
const draft: DesignDraft = {
  sectionId: 's2', courseId: 'c1', saved: true, ai: 'READY', updatedAt: null, sources: [], levelSuggestions: [],
  brief: { objective: 'Que resuelvan problemas con funciones lineales', durationWeeks: 2, level: '', language: 'es', tone: 'WARM', blocks: ['RESOURCES'] },
};

const view = (step: 'describe' | 'plan') => render(<DesignerView courseId="c1" course={course} unit={unit} draft={draft} step={step} />);

describe('DesignerView', () => {
  beforeEach(() => nav.push.mockReset());

  it('showsBreadcrumbsTitleAndContextLine', () => {
    view('describe');
    const crumbs = screen.getByRole('navigation', { name: 'Ruta de navegación' });
    expect(within(crumbs).getByRole('link', { name: 'Cursos' })).toHaveAttribute('href', '/courses');
    expect(within(crumbs).getByRole('link', { name: 'MAT' })).toHaveAttribute('href', '/courses/c1');
    expect(within(crumbs).getByRole('link', { name: 'Unidad 2' })).toHaveAttribute('href', '/courses/c1/units/s2');
    expect(within(crumbs).getByText('Diseñar con IA')).toHaveAttribute('aria-current', 'page');
    expect(screen.getByRole('heading', { level: 1, name: '¿Qué quieres que aprendan tus estudiantes?' })).toBeInTheDocument();
    expect(screen.getByText('Matemática · Unidad 2: Funciones lineales')).toBeInTheDocument();
    expect(screen.getByText('tomado del curso')).toBeInTheDocument();
    expect(screen.getByRole('list', { name: 'Pasos del diseñador' }).querySelector('[aria-current="step"]')).toHaveTextContent('Describir');
  });

  it('breadcrumbsLeaveDirectlyWithoutChanges', async () => {
    view('describe');
    const crumbs = screen.getByRole('navigation', { name: 'Ruta de navegación' });
    await userEvent.click(within(crumbs).getByRole('link', { name: 'MAT' }));
    expect(nav.push).toHaveBeenCalledWith('/courses/c1');
    expect(screen.queryByRole('alertdialog')).toBeNull();
  });

  it('breadcrumbsAskBeforeLeavingWithUnsavedChanges', async () => {
    view('describe');
    await userEvent.type(screen.getByRole('textbox', { name: 'Describe el objetivo de aprendizaje' }), ' y las grafiquen');
    const crumbs = screen.getByRole('navigation', { name: 'Ruta de navegación' });
    await userEvent.click(within(crumbs).getByRole('link', { name: 'Unidad 2' }));
    expect(screen.getByRole('alertdialog', { name: '¿Salir sin guardar?' })).toBeInTheDocument();
    expect(nav.push).not.toHaveBeenCalled();
    await userEvent.click(screen.getByRole('button', { name: 'Salir' }));
    expect(nav.push).toHaveBeenCalledWith('/courses/c1/units/s2');
  });

  it('showsPlanStubAndBackButtonOnPlanStep', async () => {
    view('plan');
    expect(screen.getByText('Tu descripción quedó guardada. El plan de la unidad llega en la próxima etapa.')).toBeInTheDocument();
    expect(screen.getByRole('list', { name: 'Pasos del diseñador' }).querySelector('[aria-current="step"]')).toHaveTextContent('Plan');
    await userEvent.click(screen.getByRole('button', { name: 'Volver a describir' }));
    expect(nav.push).toHaveBeenCalledWith('/courses/c1/units/s2/design');
  });
});
