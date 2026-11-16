import { useRouter } from 'next/navigation';
import type { GroupDto } from '@/lib/groups/types';
import type { GridView } from '@/lib/gradebook/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { COL, course, grid, problem, settings, structure, tree } from './fixtures';
import { GradebookView } from './gradebook-view';

interface Call { method: string; url: string; body: unknown }
const calls: Call[] = [];
let view: GridView;
let groups: GroupDto[] = [];
type Handler = (call: Call) => Response | undefined | Promise<Response>;
let handler: Handler = () => undefined;

function mockApi(initial: GridView = grid(), h: Handler = () => undefined) {
  calls.length = 0;
  view = initial;
  handler = h;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = String(init?.method ?? 'GET');
    const raw = init?.body;
    const call = { method, url, body: typeof raw === 'string' ? JSON.parse(raw) : raw };
    calls.push(call);
    const custom = await handler(call);
    if (custom) return custom;
    if (url.endsWith('/groups')) return Response.json(groups);
    if (/\/gradebook(\?|$)/.test(url)) return Response.json(view);
    if (url.endsWith('/gradebook/structure')) return Response.json(structure);
    if (url.endsWith('/gradebook/cells') && method === 'PUT') return Response.json({ ref: 'm1', userId: 'u1', points: 8.5, label: null, exempt: false, reason: null, version: 4 });
    if (url.endsWith('/cells/exempt')) return Response.json({ ref: 'm1', userId: 'u1', points: null, label: null, exempt: true, reason: 'Viaje', version: 4 });
    if (url.includes('/cells/history')) return Response.json([]);
    return Response.json({});
  });
}

const show = (over: { canGrade?: boolean; canViewAll?: boolean; canUpdate?: boolean; readOnly?: boolean; initialTab?: 'grid' | 'structure' } = {}) =>
  render(<GradebookView courseId="c1" course={course({ readOnly: over.readOnly ?? false })} canGrade={over.canGrade ?? true} canViewAll={over.canViewAll ?? false} canUpdate={over.canUpdate ?? true}
    initialTab={over.initialTab} />);

const cellAt = (r: number, c: number) => {
  const el = document.querySelector<HTMLElement>(`[data-r="${r}"][data-c="${c}"]`);
  if (!el) throw new Error(`no hay celda ${r},${c}`);
  return el;
};
const ready = () => screen.findByRole('grid', { name: 'Calificaciones' });
const puts = (suffix: string) => calls.filter((c) => c.method === 'PUT' && c.url.endsWith(suffix));

describe('GradebookView', () => {
  beforeEach(() => { groups = []; });
  afterEach(() => vi.restoreAllMocks());

  it('pinta personas, columnas agrupadas por bloque, totales y el estado de la matrícula', async () => {
    mockApi();
    show();
    const table = await ready();
    expect(within(table).getByRole('columnheader', { name: /^Trimestre 1/ })).toHaveAttribute('colspan', '4');
    expect(within(table).getByRole('rowheader', { name: /Ana Pérez/ })).toBeInTheDocument();
    expect(within(table).getByRole('rowheader', { name: /Beto Ríos/ })).toHaveTextContent('Suspendida');
    expect(cellAt(0, COL.exam)).toHaveTextContent('8,00');
    expect(cellAt(0, COL.attitude)).toHaveTextContent('B');
    expect(cellAt(0, COL.total)).toHaveTextContent('7,75');
    expect(cellAt(0, COL.total)).toHaveTextContent('Bueno');
    // «sin nota» nunca es 0
    expect(cellAt(1, COL.exam)).toHaveTextContent('—');
    expect(cellAt(1, COL.total)).toHaveTextContent('—');
    expect(cellAt(1, COL.lesson)).toHaveTextContent('Sin entrega');
    expect(cellAt(1, COL.project)).toHaveTextContent('Exonerado');
  });

  it('la celda manual envía el cuerpo exacto con su versión y lo anuncia', async () => {
    mockApi();
    show();
    await ready();
    cellAt(0, COL.exam).focus();
    await userEvent.keyboard('{Enter}');
    const input = screen.getByRole('textbox', { name: 'Examen — Ana Pérez' });
    expect(input).toHaveValue('8,00');
    await userEvent.clear(input);
    await userEvent.type(input, '8,5{Enter}');
    await waitFor(() => expect(puts('/gradebook/cells')).toHaveLength(1));
    expect(puts('/gradebook/cells')[0]!.body).toEqual({ itemId: 'm1', userId: 'u1', points: 8.5, version: 3 });
    expect(await screen.findByText('Nota guardada: Ana Pérez, Examen: 8,50')).toBeInTheDocument();
    // Intro confirma y baja a la fila siguiente
    await waitFor(() => expect(cellAt(1, COL.exam)).toHaveFocus());
  });

  it('la celda cualitativa envía la etiqueta', async () => {
    mockApi();
    show();
    await ready();
    cellAt(0, COL.attitude).focus();
    await userEvent.keyboard('{Enter}');
    await userEvent.selectOptions(screen.getByRole('combobox', { name: 'Actitud — Ana Pérez' }), 'C');
    await userEvent.keyboard('{Enter}');
    await waitFor(() => expect(puts('/gradebook/cells')[0]?.body).toEqual({ itemId: 'q1', userId: 'u1', label: 'C', version: 1 }));
  });

  it('valida en el cliente (decimales y rango) y muestra el 422 del servidor en la celda', async () => {
    mockApi(grid(), (c) => (c.method === 'PUT' && c.url.endsWith('/gradebook/cells') ? problem(422, { code: 'VALIDATION', errors: [{ field: 'points', reason: 'above_max', max: 10 }] }) : undefined));
    show();
    await ready();
    cellAt(0, COL.exam).focus();
    await userEvent.keyboard('{Enter}');
    const input = screen.getByRole('textbox', { name: 'Examen — Ana Pérez' });
    await userEvent.clear(input);
    await userEvent.type(input, '8,555{Enter}');
    expect(screen.getByText('Usa como mucho 2 decimales.')).toBeInTheDocument();
    expect(input).toHaveAttribute('aria-invalid', 'true');
    await userEvent.clear(input);
    await userEvent.type(input, '11{Enter}');
    expect(screen.getByText('La nota máxima es 10,00.')).toBeInTheDocument();
    expect(puts('/gradebook/cells')).toHaveLength(0);
    await userEvent.clear(input);
    await userEvent.type(input, '9{Enter}');
    // El servidor responde 422 (p. ej. otro máximo): el error se queda en la celda
    expect(await screen.findByText('La nota máxima es 10,00.')).toBeInTheDocument();
    expect(puts('/gradebook/cells')).toHaveLength(1);
    expect(screen.getByRole('textbox', { name: 'Examen — Ana Pérez' })).toBeInTheDocument();
  });

  it('el 409 de conflicto muestra el valor actual y permite reintentar sobre la versión vigente', async () => {
    let n = 0;
    mockApi(grid(), (c) => {
      if (c.method !== 'PUT' || !c.url.endsWith('/gradebook/cells')) return undefined;
      n += 1;
      return n === 1 ? problem(409, { code: 'GRADEBOOK_CONFLICT', current: { ref: 'm1', userId: 'u1', points: 7, label: null, exempt: false, reason: null, version: 6 } }) : undefined;
    });
    show();
    await ready();
    cellAt(0, COL.exam).focus();
    await userEvent.keyboard('{Enter}');
    const input = screen.getByRole('textbox', { name: 'Examen — Ana Pérez' });
    await userEvent.clear(input);
    await userEvent.type(input, '8,5{Enter}');
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('Otra persona cambió la nota de Ana Pérez en «Examen»');
    expect(alert).toHaveTextContent('Ahora es 7,00');
    await userEvent.click(within(alert).getByRole('button', { name: 'Guardar 8,50 de todos modos' }));
    await waitFor(() => expect(puts('/gradebook/cells')).toHaveLength(2));
    expect(puts('/gradebook/cells')[1]!.body).toEqual({ itemId: 'm1', userId: 'u1', points: 8.5, version: 6 });
    await waitFor(() => expect(screen.queryByRole('alert')).toBeNull());
  });

  it('descartar el conflicto conserva el valor actual y vuelve a leer la cuadrícula', async () => {
    mockApi(grid(), (c) => (c.method === 'PUT' && c.url.endsWith('/gradebook/cells')
      ? problem(409, { code: 'GRADEBOOK_CONFLICT', current: { ref: 'm1', userId: 'u1', points: 7, label: null, exempt: false, reason: null, version: 6 } }) : undefined));
    show();
    await ready();
    cellAt(0, COL.exam).focus();
    await userEvent.keyboard('{Enter}');
    await userEvent.type(screen.getByRole('textbox', { name: 'Examen — Ana Pérez' }), '{Backspace}{Backspace}{Backspace}{Backspace}9{Enter}');
    const alert = await screen.findByRole('alert');
    const reads = calls.filter((c) => /\/gradebook(\?|$)/.test(c.url)).length;
    await userEvent.click(within(alert).getByRole('button', { name: 'Conservar el valor actual' }));
    await waitFor(() => expect(calls.filter((c) => /\/gradebook(\?|$)/.test(c.url)).length).toBeGreaterThan(reads));
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('un fallo de red deja el editor abierto con lo escrito para reintentar', async () => {
    let fail = true;
    mockApi(grid(), (c) => {
      if (c.method === 'PUT' && c.url.endsWith('/gradebook/cells') && fail) { fail = false; return Promise.reject(new TypeError('Failed to fetch')); }
      return undefined;
    });
    show();
    await ready();
    cellAt(0, COL.exam).focus();
    await userEvent.keyboard('{Enter}');
    const input = screen.getByRole('textbox', { name: 'Examen — Ana Pérez' });
    await userEvent.clear(input);
    await userEvent.type(input, '8,5{Enter}');
    expect(await screen.findByText('No se pudo guardar: revisa la conexión y vuelve a intentarlo.')).toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: 'Examen — Ana Pérez' })).toHaveValue('8,5');
    // reintentar con Intro escribe lo mismo
    await userEvent.type(screen.getByRole('textbox', { name: 'Examen — Ana Pérez' }), '{Enter}');
    await waitFor(() => expect(puts('/gradebook/cells')).toHaveLength(2));
    expect(puts('/gradebook/cells')[1]!.body).toEqual({ itemId: 'm1', userId: 'u1', points: 8.5, version: 3 });
    await waitFor(() => expect(screen.queryByRole('textbox')).toBeNull());
  });

  it('un 500 del servidor también conserva lo escrito', async () => {
    mockApi(grid(), (c) => (c.method === 'PUT' && c.url.endsWith('/gradebook/cells') ? problem(500, { code: 'INTERNAL_ERROR' }) : undefined));
    show();
    await ready();
    cellAt(0, COL.exam).focus();
    await userEvent.keyboard('{Enter}');
    const input = screen.getByRole('textbox', { name: 'Examen — Ana Pérez' });
    await userEvent.clear(input);
    await userEvent.type(input, '9{Enter}');
    expect(await screen.findByText('No se pudo guardar: revisa la conexión y vuelve a intentarlo.')).toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: 'Examen — Ana Pérez' })).toHaveValue('9');
  });

  it('el bloque cerrado entre medias cierra el editor y avisa', async () => {
    mockApi(grid(), (c) => (c.method === 'PUT' && c.url.endsWith('/gradebook/cells') ? problem(409, { code: 'GRADEBOOK_BLOCK_CLOSED' }) : undefined));
    show();
    await ready();
    cellAt(0, COL.exam).focus();
    await userEvent.keyboard('{Enter}');
    await userEvent.type(screen.getByRole('textbox', { name: 'Examen — Ana Pérez' }), '{Backspace}{Backspace}{Backspace}{Backspace}9{Enter}');
    expect(await screen.findByText('El bloque está cerrado: reábrelo para cambiar sus notas.')).toBeInTheDocument();
    expect(screen.queryByRole('textbox')).toBeNull();
  });

  it('tras guardar, la celda en caché ya lleva la versión nueva (una segunda edición rápida no choca)', async () => {
    let saved = false;
    mockApi(grid(), (c) => {
      if (c.method === 'PUT' && c.url.endsWith('/gradebook/cells')) { saved = true; return undefined; }
      // la relectura tras guardar no llega todavía
      if (saved && c.method === 'GET' && /\/gradebook(\?|$)/.test(c.url)) return new Promise<Response>(() => {});
      return undefined;
    });
    show();
    await ready();
    cellAt(0, COL.exam).focus();
    await userEvent.keyboard('{Enter}');
    const input = screen.getByRole('textbox', { name: 'Examen — Ana Pérez' });
    await userEvent.clear(input);
    await userEvent.type(input, '8,5{Enter}');
    await waitFor(() => expect(cellAt(0, COL.exam)).toHaveTextContent('8,50'));
    cellAt(0, COL.exam).focus();
    await userEvent.keyboard('{Enter}');
    const again = screen.getByRole('textbox', { name: 'Examen — Ana Pérez' });
    expect(again).toHaveValue('8,50');
    await userEvent.clear(again);
    await userEvent.type(again, '9{Enter}');
    await waitFor(() => expect(puts('/gradebook/cells')).toHaveLength(2));
    expect(puts('/gradebook/cells')[1]!.body).toEqual({ itemId: 'm1', userId: 'u1', points: 9, version: 4 });
  });

  it('«Guardar de todos modos» no manda dos veces con un doble clic', async () => {
    let n = 0;
    let release: (r: Response) => void = () => {};
    mockApi(grid(), (c) => {
      if (c.method !== 'PUT' || !c.url.endsWith('/gradebook/cells')) return undefined;
      n += 1;
      if (n === 1) return problem(409, { code: 'GRADEBOOK_CONFLICT', current: { ref: 'm1', userId: 'u1', points: 7, label: null, exempt: false, reason: null, version: 6 } });
      return new Promise<Response>((res) => { release = res; });
    });
    show();
    await ready();
    cellAt(0, COL.exam).focus();
    await userEvent.keyboard('{Enter}');
    await userEvent.type(screen.getByRole('textbox', { name: 'Examen — Ana Pérez' }), '{Backspace}{Backspace}{Backspace}{Backspace}8,5{Enter}');
    const button = await within(await screen.findByRole('alert')).findByRole('button', { name: 'Guardar 8,50 de todos modos' });
    await userEvent.dblClick(button);
    await waitFor(() => expect(puts('/gradebook/cells')).toHaveLength(2));
    expect(button).toBeDisabled();
    release(Response.json({ ref: 'm1', userId: 'u1', points: 8.5, label: null, exempt: false, reason: null, version: 7 }));
    await waitFor(() => expect(screen.queryByRole('alert')).toBeNull());
    expect(puts('/gradebook/cells')).toHaveLength(2);
  });

  it('las tareas son de solo lectura y enlazan a su calificación', async () => {
    mockApi();
    show();
    await ready();
    expect(screen.getByRole('link', { name: 'Ensayo' })).toHaveAttribute('href', '/courses/c1/assignments/a1');
    cellAt(0, COL.essay).focus();
    await userEvent.keyboard('{Enter}');
    expect(screen.queryByRole('textbox')).toBeNull();
    expect(cellAt(0, COL.essay)).toHaveAttribute('aria-readonly', 'true');
  });

  it('el teclado mueve el foco por la cuadrícula con un solo punto de tabulación', async () => {
    mockApi();
    show();
    await ready();
    expect(document.querySelectorAll('[data-r][tabindex="0"]')).toHaveLength(1);
    cellAt(0, 0).focus();
    await userEvent.keyboard('{ArrowRight}');
    expect(cellAt(0, 1)).toHaveFocus();
    await userEvent.keyboard('{ArrowDown}');
    expect(cellAt(1, 1)).toHaveFocus();
    await userEvent.tab();
    expect(cellAt(1, 2)).toHaveFocus();
    await userEvent.tab({ shift: true });
    expect(cellAt(1, 1)).toHaveFocus();
    await userEvent.keyboard('{ArrowLeft}{ArrowUp}');
    expect(cellAt(0, 0)).toHaveFocus();
    await userEvent.keyboard('{End}');
    expect(cellAt(0, COL.official)).toHaveFocus();
    await userEvent.keyboard('{Home}');
    expect(cellAt(0, 0)).toHaveFocus();
    expect(document.querySelectorAll('[data-r][tabindex="0"]')).toHaveLength(1);
    expect(cellAt(0, 0)).toHaveAttribute('tabindex', '0');
  });

  it('Esc cancela la edición sin escribir', async () => {
    mockApi();
    show();
    await ready();
    cellAt(0, COL.exam).focus();
    await userEvent.keyboard('{Enter}');
    await userEvent.type(screen.getByRole('textbox', { name: 'Examen — Ana Pérez' }), '5');
    await userEvent.keyboard('{Escape}');
    expect(screen.queryByRole('textbox')).toBeNull();
    expect(cellAt(0, COL.exam)).toHaveFocus();
    expect(puts('/gradebook/cells')).toHaveLength(0);
  });

  it('exonerar exige motivo y envía la versión', async () => {
    mockApi();
    show();
    await ready();
    await userEvent.click(cellAt(0, COL.exam));
    await userEvent.click(screen.getByRole('button', { name: 'Exonerar' }));
    const dialog = await screen.findByRole('dialog', { name: 'Exonerar a Ana Pérez en «Examen»' });
    await userEvent.click(within(dialog).getByRole('button', { name: 'Exonerar' }));
    expect(within(dialog).getByText('Escribe el motivo.')).toBeInTheDocument();
    expect(puts('/cells/exempt')).toHaveLength(0);
    await userEvent.type(within(dialog).getByLabelText('Motivo'), 'Viaje');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Exonerar' }));
    await waitFor(() => expect(puts('/cells/exempt')[0]?.body).toEqual({ itemId: 'm1', userId: 'u1', exempt: true, reason: 'Viaje', version: 3 }));
  });

  it('una tarea se exonera por su id de actividad', async () => {
    mockApi();
    show();
    await ready();
    await userEvent.click(cellAt(0, COL.essay));
    await userEvent.click(screen.getByRole('button', { name: 'Exonerar' }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.type(within(dialog).getByLabelText('Motivo'), 'Certificado médico');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Exonerar' }));
    await waitFor(() => expect(puts('/cells/exempt')[0]?.body).toEqual({ activityItemId: 'a1', userId: 'u1', exempt: true, reason: 'Certificado médico', version: 0 }));
  });

  it('el historial de una celda se pide por su referencia y la persona', async () => {
    mockApi(grid(), (c) => (c.url.includes('/cells/history') ? Response.json([
      { id: 'h1', at: '2026-11-10T15:00:00Z', source: 'GRID', reason: null, actorId: 'x', actorName: 'Profe Uno', before: null, after: { points: 8, label: null, exempt: false, reason: null } },
    ]) : undefined));
    show();
    await ready();
    await userEvent.click(cellAt(0, COL.exam));
    await userEvent.click(screen.getByRole('button', { name: 'Historial' }));
    const dialog = await screen.findByRole('dialog', { name: 'Historial: Ana Pérez en «Examen»' });
    expect(await within(dialog).findByText('Profe Uno')).toBeInTheDocument();
    expect(calls.some((c) => c.url.endsWith('/gradebook/cells/history?ref=m1&userId=u1'))).toBe(true);
  });

  it('publicar cambia el ícono', async () => {
    mockApi(grid(), (c) => {
      if (c.method !== 'PUT' || !c.url.endsWith('/items/m1/publication')) return undefined;
      view = grid({ columns: view.columns.map((col) => (col.ref === 'm1' ? { ...col, published: true } : col)) });
      return Response.json({});
    });
    show();
    await ready();
    const toggle = screen.getByRole('button', { name: 'Publicar «Examen»' });
    expect(toggle).toHaveAttribute('data-published', 'false');
    expect(toggle.querySelector('.lucide-eye-off')).not.toBeNull();
    await userEvent.click(toggle);
    const after = await screen.findByRole('button', { name: 'Ocultar «Examen»' });
    expect(puts('/items/m1/publication')[0]!.body).toEqual({ published: true });
    expect(after).toHaveAttribute('data-published', 'true');
    expect(after.querySelector('.lucide-eye')).not.toBeNull();
  });

  it('cerrar un bloque muestra la vista previa con las entregas sin calificar y no deja cerrar', async () => {
    mockApi(grid(), (c) => (c.url.endsWith('/blocks/b1/close-preview') ? Response.json({
      categoryId: 'b1', students: 2, zeroCells: [{ userId: 'u2', name: 'Beto Ríos', ref: 'm1', item: 'Examen' }],
      ungraded: [{ userId: 'u2', name: 'Beto Ríos', activityItemId: 'a1', title: 'Ensayo' }], weights: [], unweighted: [],
    }) : undefined));
    show();
    await ready();
    await userEvent.click(screen.getByRole('button', { name: 'Cerrar «Trimestre 1»' }));
    const dialog = await screen.findByRole('dialog', { name: 'Cerrar «Trimestre 1»' });
    expect(await within(dialog).findByText('Se guardará la nota de 2 estudiantes.')).toBeInTheDocument();
    const zero = within(dialog).getByRole('list', { name: 'Contarán 0 al cerrar' });
    expect(zero).toHaveTextContent('Beto Ríos — Examen');
    const ungraded = within(dialog).getByRole('list', { name: 'Entregas sin calificar' });
    expect(ungraded).toHaveTextContent('Beto Ríos — Ensayo');
    expect(within(dialog).getByRole('button', { name: 'Cerrar bloque' })).toBeDisabled();
  });

  it('si el servidor rechaza el cierre muestra quién y qué falta (entregas y porcentajes)', async () => {
    mockApi(grid(), (c) => {
      if (c.url.endsWith('/blocks/b1/close-preview')) return Response.json({ categoryId: 'b1', students: 2, zeroCells: [], ungraded: [], weights: [], unweighted: [{ categoryId: 'b1', name: 'Trimestre 1', sum: 0 }] });
      if (c.url.endsWith('/blocks/b1/close')) return problem(409, { code: 'GRADEBOOK_UNGRADED_SUBMISSIONS', ungraded: [{ userId: 'u1', name: 'Ana Pérez', activityItemId: 'a1', title: 'Ensayo' }], weights: [{ categoryId: 'b1', name: 'Trimestre 1', sum: 90 }] });
      return undefined;
    });
    show();
    await ready();
    await userEvent.click(screen.getByRole('button', { name: 'Cerrar «Trimestre 1»' }));
    const dialog = await screen.findByRole('dialog', { name: 'Cerrar «Trimestre 1»' });
    // `unweighted` solo informa: no impide cerrar
    expect(await within(dialog).findByText(/«Trimestre 1» no tiene porcentajes asignados/)).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cerrar bloque' }));
    expect(await within(dialog).findByRole('list', { name: 'Entregas sin calificar' })).toHaveTextContent('Ana Pérez — Ensayo');
    expect(within(dialog).getByRole('list', { name: 'Porcentajes que no suman 100 %' })).toHaveTextContent('Trimestre 1: 90 %');
    expect(calls.find((c) => c.url.endsWith('/blocks/b1/close'))!.body).toEqual({ version: 4 });
  });

  it('reabrir exige motivo y envía la versión del bloque', async () => {
    mockApi();
    show();
    await ready();
    await userEvent.click(screen.getByRole('button', { name: 'Reabrir «Trimestre 2»' }));
    const dialog = await screen.findByRole('dialog', { name: 'Reabrir «Trimestre 2»' });
    await userEvent.click(within(dialog).getByRole('button', { name: 'Reabrir' }));
    expect(within(dialog).getByText('Escribe el motivo.')).toBeInTheDocument();
    expect(calls.some((c) => c.url.endsWith('/reopen'))).toBe(false);
    await userEvent.type(within(dialog).getByLabelText('Motivo'), 'Corrección de una nota');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Reabrir' }));
    await waitFor(() => expect(calls.find((c) => c.url.endsWith('/blocks/b2/reopen'))?.body).toEqual({ reason: 'Corrección de una nota', version: 5 }));
  });

  it('un bloque cerrado bloquea sus celdas y marca lo cambiado y lo que llegó después del cierre', async () => {
    mockApi();
    show();
    await ready();
    const lesson = cellAt(0, COL.lesson);
    expect(lesson).toHaveAttribute('aria-readonly', 'true');
    expect(within(lesson).getByText('Bloque cerrado')).toBeInTheDocument();
    expect(within(lesson).getByText('Cambió después del cierre')).toBeInTheDocument();
    lesson.focus();
    await userEvent.keyboard('{Enter}');
    expect(screen.queryByRole('textbox')).toBeNull();
    expect(screen.getByRole('columnheader', { name: /Proyecto/ })).toHaveTextContent('No cuenta hasta reabrir el bloque');
    // ni publicar ni ocultar dentro del bloque cerrado
    expect(screen.queryByRole('button', { name: /«Lección»/ })).toBeNull();
  });

  it('quien solo ve todas las notas lee la cuadrícula sin editar, exonerar ni importar, pero exporta y ve el historial', async () => {
    mockApi();
    show({ canGrade: false, canViewAll: true, canUpdate: false });
    await ready();
    cellAt(0, COL.exam).focus();
    await userEvent.keyboard('{Enter}');
    expect(screen.queryByRole('textbox')).toBeNull();
    expect(cellAt(0, COL.exam)).toHaveAttribute('aria-readonly', 'true');
    await userEvent.click(cellAt(0, COL.exam));
    expect(screen.queryByRole('button', { name: 'Exonerar' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Historial' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Importar CSV' })).toBeNull();
    expect(screen.queryByRole('button', { name: /Publicar|Ocultar/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /Cerrar «|Reabrir «/ })).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Exportar CSV' }));
    expect(await screen.findByRole('menuitem', { name: 'Libro completo' })).toHaveAttribute('href', '/bff/tenant/courses/c1/gradebook/export.csv?view=full');
  });

  it('el curso de solo lectura no deja editar aunque se pueda calificar', async () => {
    mockApi();
    show({ readOnly: true, canUpdate: false });
    await ready();
    cellAt(0, COL.exam).focus();
    await userEvent.keyboard('{Enter}');
    expect(screen.queryByRole('textbox')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Importar CSV' })).toBeNull();
  });

  it('el CSV exportado lleva la vista y el paralelo elegidos', async () => {
    groups = [{ id: 'g1', name: 'Paralelo A', idNumber: null, description: '', students: 2, teachers: 1 }];
    mockApi();
    show();
    await ready();
    await userEvent.click(await screen.findByRole('combobox', { name: 'Paralelo' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Paralelo A' }));
    await waitFor(() => expect(calls.some((c) => c.url.endsWith('/gradebook?group=g1'))).toBe(true));
    await userEvent.click(screen.getByRole('button', { name: 'Exportar CSV' }));
    expect(await screen.findByRole('menuitem', { name: 'Notas oficiales' })).toHaveAttribute('href', '/bff/tenant/courses/c1/gradebook/export.csv?view=official&group=g1');
    expect(screen.getByRole('menuitem', { name: 'Libro completo' })).toHaveAttribute('href', '/bff/tenant/courses/c1/gradebook/export.csv?view=full&group=g1');
  });

  it('la búsqueda pide la cuadrícula con q y vuelve a la primera página', async () => {
    mockApi(grid({ totalRows: 120 }));
    show();
    await ready();
    await userEvent.click(screen.getByRole('button', { name: 'Siguiente' }));
    await waitFor(() => expect(calls.some((c) => c.url.endsWith('/gradebook?page=1'))).toBe(true));
    await userEvent.type(screen.getByRole('searchbox', { name: 'Buscar persona' }), 'ana');
    await waitFor(() => expect(calls.some((c) => c.url.endsWith('/gradebook?q=ana'))).toBe(true));
  });

  it('los porcentajes que no suman 100 son un error y «sin porcentaje» solo informa', async () => {
    mockApi(grid({ warnings: [{ categoryId: 'root', reason: 'weights_must_sum_100', sum: 90 }, { categoryId: 'b1', reason: 'unweighted', sum: 0 }] }));
    show();
    await ready();
    const error = screen.getByRole('alert');
    expect(error).toHaveTextContent('Los porcentajes de «Matemática» suman 90 %: deben sumar 100 %.');
    expect(screen.getByText(/«Trimestre 1» no tiene porcentajes asignados/).closest('[role="status"]')).not.toBeNull();
  });

  it('quien también administra el curso abre la estructura en otra pestaña', async () => {
    mockApi(grid(), ({ url }) => (url.endsWith('/gradebook/structure') ? Response.json(tree()) : url.endsWith('/gradebook/settings') ? Response.json(settings()) : undefined));
    show();
    await ready();
    const tabs = screen.getByRole('tablist', { name: 'Vistas del libro' });
    await userEvent.click(within(tabs).getByRole('tab', { name: 'Estructura' }));
    expect(await screen.findByRole('list', { name: 'Estructura del libro' })).toBeInTheDocument();
    expect(screen.queryByRole('grid')).not.toBeInTheDocument();
    expect(useRouter().replace).toHaveBeenLastCalledWith('/?tab=structure', { scroll: false });
    await userEvent.click(within(tabs).getByRole('tab', { name: 'Notas' }));
    expect(await screen.findByRole('grid', { name: 'Calificaciones' })).toBeInTheDocument();
    expect(useRouter().replace).toHaveBeenLastCalledWith('/', { scroll: false });
  });

  it('abre en la pestaña que trae la URL', async () => {
    mockApi(grid(), ({ url }) => (url.endsWith('/gradebook/structure') ? Response.json(tree()) : url.endsWith('/gradebook/settings') ? Response.json(settings()) : undefined));
    show({ initialTab: 'structure' });
    expect(await screen.findByRole('list', { name: 'Estructura del libro' })).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'Estructura' })).toHaveAttribute('aria-selected', 'true');
  });

  it('sin course:update no hay pestaña de estructura', async () => {
    mockApi();
    show({ canUpdate: false });
    await ready();
    expect(screen.queryByRole('tablist')).not.toBeInTheDocument();
  });

  it('no tiene violaciones de axe', async () => {
    mockApi(grid({ warnings: [{ categoryId: 'b1', reason: 'unweighted', sum: 0 }] }));
    const { container } = show();
    await ready();
    await userEvent.click(cellAt(0, COL.exam));
    await expectNoA11yViolations(container);
  });
});
