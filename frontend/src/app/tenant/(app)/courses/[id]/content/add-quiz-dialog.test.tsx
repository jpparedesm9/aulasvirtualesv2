import type { CourseMaterialDto, MaterialSectionDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { mockFetch, problem } from '../questions/fixtures';
import { AddQuizDialog } from './add-quiz-dialog';
import { ContentEditor } from './content-editor';
import { quiz, quizItem, structure } from './quiz-fixtures';

const section: MaterialSectionDto = { id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'DRAFT', publishAt: null, visibleToStudents: false, items: [] };
const material: CourseMaterialDto = { courseId: 'c1', canEdit: true, sections: [section] };

const api = (write: () => Response = () => Response.json(quiz(), { status: 201 })) => mockFetch((method, url) => {
  if (method === 'GET' && url.endsWith('/material')) return Response.json(material);
  if (method === 'POST' && url.includes('/quizzes/sections/')) return write();
  return undefined;
});

describe('AddQuizDialog', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('«Agregar → Cuestionario» propone «Evaluación», crea en ese apartado y devuelve el foco a «Agregar»', async () => {
    const calls = api();
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Agregar a «Unidad 1»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Cuestionario' }));
    const dialog = await screen.findByRole('dialog', { name: 'Nuevo cuestionario' });
    expect(within(dialog).getByRole('combobox', { name: 'Apartado' })).toHaveTextContent('Evaluación de la unidad');
    await expectNoA11yViolations(dialog);
    await userEvent.type(within(dialog).getByLabelText(/^Título/), '  Prueba de la unidad ');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear cuestionario' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(calls).toContainEqual({ method: 'POST', url: '/bff/tenant/courses/c1/quizzes/sections/s1', body: { title: 'Prueba de la unidad', block: 'ASSESSMENT' } });
    expect(screen.getByRole('button', { name: 'Agregar a «Unidad 1»' })).toHaveFocus();
    // El material se relee para mostrar el ítem nuevo.
    await waitFor(() => expect(calls.filter((c) => c.method === 'GET' && c.url.endsWith('/material')).length).toBeGreaterThan(1));
  });

  it('desde un apartado parte de ese apartado y crea en el que se elija', async () => {
    const calls = api();
    const onOpenChange = vi.fn();
    render(<AddQuizDialog open onOpenChange={onOpenChange} courseId="c1" sectionId="s1" block="ACTIVITIES" />);
    const dialog = await screen.findByRole('dialog');
    const block = within(dialog).getByRole('combobox', { name: 'Apartado' });
    expect(block).toHaveTextContent('Actividades de aprendizaje autónomo');
    await userEvent.click(block);
    await userEvent.click(await screen.findByRole('option', { name: 'Proyecto interdisciplinario' }));
    await userEvent.type(within(dialog).getByLabelText(/^Título/), 'Quiz del proyecto');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear cuestionario' }));
    await waitFor(() => expect(onOpenChange).toHaveBeenCalledWith(false));
    expect(calls.find((c) => c.method === 'POST')!.body).toEqual({ title: 'Quiz del proyecto', block: 'PROJECT' });
  });

  it('sin título no envía y marca el campo con el foco', async () => {
    const calls = api();
    render(<AddQuizDialog open onOpenChange={() => undefined} courseId="c1" sectionId="s1" />);
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear cuestionario' }));
    const title = within(dialog).getByLabelText(/^Título/);
    expect(title).toBeInvalid();
    expect(title).toHaveFocus();
    expect(title).toHaveAccessibleDescription(/Escribe un título de hasta 255 caracteres/);
    expect(calls.some((c) => c.method === 'POST')).toBe(false);
  });

  it('un error del servidor se muestra traducido y deja el diálogo abierto', async () => {
    api(() => problem(409, { code: 'COURSE_READ_ONLY' }));
    render(<AddQuizDialog open onOpenChange={() => undefined} courseId="c1" sectionId="s1" />);
    const dialog = await screen.findByRole('dialog');
    await userEvent.type(within(dialog).getByLabelText(/^Título/), 'Prueba');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear cuestionario' }));
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('El periodo de este curso está cerrado');
  });
});

describe('QUIZ en el editor del curso', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('«Configurar» abre la configuración (también de un borrador) y al cerrar devuelve el foco', async () => {
    mockFetch((method, url) => {
      if (url.endsWith('/material')) return Response.json({ ...material, sections: [{ ...section, items: [{ ...quizItem, status: 'DRAFT', visibleToStudents: false }] }] });
      if (url === '/bff/tenant/courses/c1/quizzes/z1') return Response.json(quiz());
      if (url.endsWith('/structure')) return Response.json(structure());
      return undefined;
    });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const open = await screen.findByRole('button', { name: 'Configurar «Prueba 1»' });
    await userEvent.click(open);
    const dialog = await screen.findByRole('dialog', { name: 'Cuestionario «Prueba 1»' });
    expect(await within(dialog).findByRole('tab', { name: 'Configuración', selected: true })).toBeInTheDocument();
    expect(within(dialog).getByRole('tab', { name: 'Preguntas' })).toBeInTheDocument();
    await expectNoA11yViolations(dialog);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cerrar' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(open).toHaveFocus();
  });
});
