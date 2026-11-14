import type { GridView } from '@/lib/gradebook/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, within } from '@/test/render';
import { cell, column, columns, grid, rows } from './fixtures';
import { GradeGrid } from './grade-grid';

/** «Trimestre 1» con un cuestionario cuya nota solo se ve al cierre y otro siempre visible. */
const withQuizzes = (): GridView => grid({
  columns: [
    ...columns,
    column({ ref: 'z1', name: 'Prueba 1', categoryId: 'b1', source: 'ACTIVITY', kind: 'QUIZ', marksVisible: false }),
    column({ ref: 'z2', name: 'Prueba 2', categoryId: 'b1', source: 'ACTIVITY', kind: 'QUIZ' }),
  ],
  rows: rows.map((r) => ({ ...r, cells: { ...r.cells, z1: cell({ points: 7 }), z2: cell({ state: 'SUBMITTED' }) } })),
});

const renderGrid = (data: GridView) => render(
  <GradeGrid courseId="c1" data={data} label="Calificaciones" canEdit canManage publishing={null}
    onCommit={vi.fn()} onSelect={vi.fn()} onTogglePublish={vi.fn()} onCloseCategory={vi.fn()} />,
);

describe('GradeGrid: tipos de columna', () => {
  it('el cuestionario enlaza a su ítem del aula y dice su tipo; la tarea, a sus entregas', async () => {
    const { container } = renderGrid(withQuizzes());
    const table = screen.getByRole('grid', { name: 'Calificaciones' });
    const quiz = within(table).getByRole('columnheader', { name: /Prueba 2/ });
    expect(within(quiz).getByRole('link', { name: 'Prueba 2' })).toHaveAttribute('href', '/courses/c1/learn?item=z2');
    expect(quiz).toHaveTextContent('Cuestionario');
    expect(quiz).not.toHaveTextContent('Oculta hasta el cierre');
    const task = within(table).getByRole('columnheader', { name: /Ensayo/ });
    expect(within(task).getByRole('link', { name: 'Ensayo' })).toHaveAttribute('href', '/courses/c1/assignments/a1');
    expect(task).toHaveTextContent('Tarea');
    expect(task).not.toHaveTextContent('Cuestionario');
    await expectNoA11yViolations(container);
  });

  it('scormColumnLinksToTheClassroom: la columna SCORM enlaza a su ítem del aula y dice «Paquete SCORM»', async () => {
    const data = grid({
      columns: [...columns, column({ ref: 'p1', name: 'Seguridad', categoryId: 'b1', source: 'ACTIVITY', kind: 'SCORM' })],
      rows: rows.map((r) => ({ ...r, cells: { ...r.cells, p1: cell({ points: 8 }) } })),
    });
    const { container } = renderGrid(data);
    const header = within(screen.getByRole('grid', { name: 'Calificaciones' })).getByRole('columnheader', { name: /Seguridad/ });
    expect(within(header).getByRole('link', { name: 'Seguridad' })).toHaveAttribute('href', '/courses/c1/learn?item=p1');
    expect(header).toHaveTextContent('Paquete SCORM');
    expect(header).not.toHaveTextContent('Tarea');
    await expectNoA11yViolations(container);
  });

  it('la columna con `marksVisible=false` se marca «Oculta hasta el cierre» (el docente la ve igual)', () => {
    renderGrid(withQuizzes());
    const hidden = screen.getByRole('columnheader', { name: /Prueba 1/ });
    expect(hidden).toHaveTextContent('Oculta hasta el cierre');
    const badge = within(hidden).getByText('Oculta hasta el cierre', { exact: false });
    expect(badge).toHaveAttribute('title', 'Los estudiantes la verán cuando cierre el cuestionario.');
    // La explicación también para teclado y lector de pantalla (no solo el `title`).
    expect(within(badge).getByText('(Los estudiantes la verán cuando cierre el cuestionario.)')).toHaveClass('sr-only');
    expect(screen.getAllByText('7,00').length).toBeGreaterThan(0);
  });

  it('las celdas de un cuestionario son de solo lectura', () => {
    renderGrid(withQuizzes());
    // Orden en «Trimestre 1»: Ensayo, Examen, Actitud, Prueba 1, Prueba 2.
    expect(document.querySelector('[data-r="0"][data-c="3"]')).toHaveAttribute('aria-readonly', 'true');
    expect(document.querySelector('[data-r="0"][data-c="3"]')).toHaveTextContent('7,00');
    expect(document.querySelector('[data-r="0"][data-c="4"]')).toHaveTextContent('Por calificar');
    expect(document.querySelector('[data-r="0"][data-c="1"]')).not.toHaveAttribute('aria-readonly');
    const header = screen.getByRole('columnheader', { name: /Prueba 1/ });
    expect(within(header).queryByRole('button')).toBeNull();
  });
});
