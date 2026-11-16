import type { MyGrades } from '@/lib/gradebook/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, within } from '@/test/render';
import { grade, myCategory, myGrades, myItem } from './fixtures';
import { MyGradesView } from './my-grades-view';

const urls: string[] = [];
function mockApi(data: MyGrades = myGrades()) {
  urls.length = 0;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    urls.push(String(input));
    return Response.json(data);
  });
}
const region = (name: string) => screen.getByRole('region', { name });
const row = (scope: HTMLElement, name: string) => within(scope).getByRole('row', { name: new RegExp(name) });

describe('MyGradesView («Mis notas» del curso)', () => {
  afterEach(() => vi.restoreAllMocks());

  it('lee solo «Mis notas» (nunca la cuadrícula ni la vista previa del docente) y pinta lo que llega', async () => {
    mockApi();
    const { container } = render(<MyGradesView courseId="c1" />);
    expect(await screen.findByRole('region', { name: 'Nota al día' })).toBeInTheDocument();
    expect(urls).toEqual(['/bff/tenant/courses/c1/gradebook/me']);
    expect(screen.queryByText(/vista previa|oficial/i)).not.toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('nota al día con la mínima, si la alcanza, la equivalencia y las pendientes', () => {
    mockApi();
    render(<MyGradesView courseId="c1" initial={myGrades()} />);
    const summary = region('Nota al día');
    expect(summary).toHaveTextContent('8,25');
    expect(summary).toHaveTextContent('sobre 10');
    expect(summary).toHaveTextContent('Nota mínima para aprobar: 7,00');
    expect(summary).toHaveTextContent('Alcanza la nota mínima');
    expect(summary).toHaveTextContent('Equivalencia: Bueno');
    expect(summary).toHaveTextContent('2 pendientes');
    expect(summary).toHaveTextContent('Todavía puede cambiar: hay notas pendientes.');
  });

  it('nota definitiva por debajo de la mínima y sin equivalencia cuando el servidor no manda etiqueta (curso con escala propia)', () => {
    mockApi();
    render(<MyGradesView courseId="c1" initial={myGrades({ scale: 100, passing: 70, official: grade(65.5, { definitive: true, passed: false, label: null }) })} />);
    const summary = region('Nota definitiva');
    expect(summary).toHaveTextContent('65,50');
    expect(summary).toHaveTextContent('sobre 100');
    expect(summary).toHaveTextContent('No alcanza la nota mínima');
    expect(summary).toHaveTextContent('Ya no queda nada pendiente.');
    expect(summary).not.toHaveTextContent('Equivalencia');
    expect(summary).not.toHaveTextContent('pendientes');
  });

  it('«sin nota» se muestra como —, nunca como 0, y no dice si alcanza la mínima', () => {
    mockApi();
    render(<MyGradesView courseId="c1" initial={myGrades({ official: grade(null, { definitive: true }) })} />);
    const summary = region('Nota definitiva');
    expect(summary).toHaveTextContent('—');
    expect(summary).toHaveTextContent('Sin nota');
    expect(summary).not.toHaveTextContent('0,00');
    expect(summary).not.toHaveTextContent(/Alcanza|No alcanza/);
  });

  it('«cómo se compone»: multiplica el peso efectivo por el camino (bloque → categoría → ítem)', () => {
    mockApi();
    render(<MyGradesView courseId="c1" initial={myGrades()} />);
    const t1 = region('Trimestre 1');
    expect(within(t1).getByText('Vale 60 % del curso')).toBeInTheDocument();
    const formative = region('Formativa');
    expect(formative).toHaveTextContent('Vale 70 % de Trimestre 1 (42 % del curso)');
    // 60 % × 70 % × 50 % = 21 % del curso
    expect(row(formative, 'Ensayo')).toHaveTextContent('21 %');
    expect(row(formative, 'Examen')).toHaveTextContent('21 %');
    expect(region('Sumativa')).toHaveTextContent('Vale 30 % de Trimestre 1 (18 % del curso)');
    expect(row(region('Sumativa'), 'Prueba')).toHaveTextContent('18 %');
    expect(region('Trimestre 2')).toHaveTextContent('Vale 40 % del curso');
    // las partes cuadran: sin aviso de redondeo
    expect(screen.queryByText(/redondeados/)).not.toBeInTheDocument();
  });

  it('estados de cada ítem: calificada con su máximo y comentario, sin entrega cuenta 0, exonerado con motivo, pendiente que aún no cuenta, cualitativa', () => {
    mockApi();
    render(<MyGradesView courseId="c1" initial={myGrades()} />);
    const essay = row(region('Formativa'), 'Ensayo');
    expect(essay).toHaveTextContent('9,00 de 10');
    expect(essay).toHaveTextContent('Calificada');
    expect(essay).toHaveTextContent('Comentario: Buen trabajo');
    expect(essay).toHaveTextContent('Tarea');
    const missed = row(region('Sumativa'), 'Prueba');
    expect(missed).toHaveTextContent('0,00 de 10');
    expect(missed).toHaveTextContent('Sin entrega');
    const t2 = region('Trimestre 2');
    expect(row(t2, 'Proyecto')).toHaveTextContent('Exonerado — Viaje');
    expect(row(t2, 'Proyecto')).toHaveTextContent('—');
    expect(row(t2, 'Proyecto')).toHaveTextContent('No cuenta: exonerado');
    const loose = region('Ítems sin bloque');
    expect(row(loose, 'Proyecto final')).toHaveTextContent('Pendiente');
    expect(row(loose, 'Proyecto final')).toHaveTextContent('Aún no cuenta');
    const attitude = row(region('Trimestre 1'), 'Actitud');
    expect(attitude).toHaveTextContent('B');
    expect(attitude).toHaveTextContent('Cualitativa, no suma');
  });

  it('un ítem exonerado en un bloque abierto dice que no cuenta por la exoneración, no «Aún no cuenta»', () => {
    mockApi();
    const data = myGrades({
      root: myCategory({
        id: 'root', kind: 'ROOT', name: 'Matemática', method: 'PERCENT', effectiveWeight: 100, total: grade(8),
        categories: [myCategory({ id: 'b1', kind: 'BLOCK', name: 'Trimestre 1', weight: 100, effectiveWeight: 100, total: grade(8), items: [
          myItem({ ref: 'm1', name: 'Examen', source: 'MANUAL', points: 8, effectiveWeight: 100 }),
          myItem({ ref: 'm2', name: 'Lección', source: 'MANUAL', state: 'EXEMPT', exemptReason: 'Enfermedad', effectiveWeight: 0 }),
        ] })],
      }),
    });
    render(<MyGradesView courseId="c1" initial={data} />);
    const lesson = row(region('Trimestre 1'), 'Lección');
    expect(lesson).toHaveTextContent('Exonerado — Enfermedad');
    expect(lesson).toHaveTextContent('No cuenta: exonerado');
    expect(lesson).not.toHaveTextContent('Aún no cuenta');
  });

  it('un bloque cerrado lista las columnas que se veían al cerrar (Ruling 29) con el valor de la foto, sin peso por ítem', () => {
    mockApi();
    render(<MyGradesView courseId="c1" initial={myGrades()} />);
    const t2 = region('Trimestre 2');
    expect(within(t2).getByText('Cerrado')).toBeInTheDocument();
    expect(t2).toHaveTextContent('Total: 7,00');
    const lesson = row(t2, 'Lección');
    expect(lesson).toHaveTextContent('7,00 de 10');
    expect(lesson).not.toHaveTextContent('%');
  });

  it('avisa cuando las partes redondeadas a 2 decimales no suman lo que vale su padre', () => {
    mockApi();
    const third = 100 / 3;
    const data = myGrades({
      root: myCategory({
        id: 'root', kind: 'ROOT', name: 'Matemática', method: 'SUM', effectiveWeight: 100, total: grade(8),
        categories: [myCategory({
          id: 'b1', kind: 'BLOCK', name: 'Único', effectiveWeight: 100, total: grade(8),
          items: ['Uno', 'Dos', 'Tres'].map((name, i) => myItem({ ref: `i${i}`, name, source: 'MANUAL', points: 8, effectiveWeight: third })),
        })],
      }),
    });
    render(<MyGradesView courseId="c1" initial={data} />);
    const block = region('Único');
    expect(row(block, 'Uno')).toHaveTextContent('33,33 %');
    expect(block).toHaveTextContent('Los porcentajes se muestran redondeados a 2 decimales: aquí suman 99,99 % en vez de 100 %.');
  });

  it('el tipo de actividad: la tarea y el cuestionario enlazan a su ítem del aula; un ítem del libro, no', async () => {
    mockApi();
    const data = myGrades({
      root: myCategory({
        id: 'root', kind: 'ROOT', name: 'Matemática', method: 'SUM', effectiveWeight: 100, total: grade(8),
        items: [
          myItem({ ref: 'z1', name: 'Prueba 1', source: 'ACTIVITY', kind: 'QUIZ', points: 7, effectiveWeight: 50 }),
          myItem({ ref: 'a1', name: 'Ensayo', source: 'ACTIVITY', points: 9, effectiveWeight: 50 }),
          myItem({ ref: 'm1', name: 'Examen', source: 'MANUAL', points: 8, effectiveWeight: 0 }),
        ],
      }),
    });
    const { container } = render(<MyGradesView courseId="c1" initial={data} />);
    const loose = region('Ítems sin bloque');
    const quiz = row(loose, 'Prueba 1');
    expect(within(quiz).getByRole('link', { name: 'Prueba 1' })).toHaveAttribute('href', '/courses/c1/learn?item=z1');
    expect(quiz).toHaveTextContent('Cuestionario');
    expect(quiz).toHaveTextContent('7,00 de 10');
    expect(within(row(loose, 'Ensayo')).getByRole('link', { name: 'Ensayo' })).toHaveAttribute('href', '/courses/c1/learn?item=a1');
    expect(row(loose, 'Ensayo')).toHaveTextContent('Tarea');
    expect(within(row(loose, 'Examen')).queryByRole('link')).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('scormItemHasItsLabel: un paquete SCORM enlaza a su ítem del aula y dice «Paquete SCORM»', async () => {
    mockApi();
    const data = myGrades({
      root: myCategory({
        id: 'root', kind: 'ROOT', name: 'Matemática', method: 'SUM', effectiveWeight: 100, total: grade(8),
        items: [myItem({ ref: 'p1', name: 'Seguridad', source: 'ACTIVITY', kind: 'SCORM', points: 8, effectiveWeight: 100 })],
      }),
    });
    const { container } = render(<MyGradesView courseId="c1" initial={data} />);
    const scorm = row(region('Ítems sin bloque'), 'Seguridad');
    expect(within(scorm).getByRole('link', { name: 'Seguridad' })).toHaveAttribute('href', '/courses/c1/learn?item=p1');
    expect(scorm).toHaveTextContent('Paquete SCORM');
    expect(scorm).not.toHaveTextContent('Tarea');
    await expectNoA11yViolations(container);
  });

  it('sin ítems publicados lo dice', () => {
    mockApi();
    render(<MyGradesView courseId="c1" initial={myGrades({ official: grade(null), root: myCategory({ id: 'root', kind: 'ROOT', name: 'Matemática' }) })} />);
    expect(screen.getByText('Aún no hay notas publicadas en este curso.')).toBeInTheDocument();
  });

  it('cuenta las entregas por calificar', () => {
    mockApi();
    render(<MyGradesView courseId="c1" initial={myGrades({ ungradedSubmissions: 1 })} />);
    expect(region('Nota al día')).toHaveTextContent('1 entrega por calificar');
  });
});
