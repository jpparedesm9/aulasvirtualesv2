import type { AssignmentDto } from '@/lib/assignment/types';
import type { CourseMaterialDto, MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import { toIsoOrNull } from '@/lib/utils/datetime';
import { expectNoA11yViolations } from '@/test/a11y';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { AddAssignmentDialog } from './add-assignment-dialog';
import { ContentEditor } from './content-editor';
import { ItemRow } from './item-row';

type Call = { url: string; method: string; body?: Record<string, unknown> };
const section = (id: string, title: string, position: number, items: MaterialItemDto[]): MaterialSectionDto => ({ id, title, summary: '', position, status: 'DRAFT', publishAt: null, visibleToStudents: false, items });
const material: CourseMaterialDto = { courseId: 'c1', canEdit: true, sections: [section('s1', 'Unidad 1', 0, [])] };

const saved: AssignmentDto = {
  itemId: 'a9', sectionId: 's1', title: 'Ensayo', instructions: 'Escribe.', acceptFiles: true, acceptText: true, acceptLink: false, maxFiles: 2, maxFileBytes: 5 * 1024 * 1024,
  maxWords: 300, openAt: null, dueAt: null, cutoffAt: null, maxPoints: 10, window: 'OPEN', canEdit: true, canGrade: true, submission: null, pendingToGrade: 0, readOnly: false,
};
const problem = (status: number, body: Record<string, unknown>) => new Response(JSON.stringify({ status, ...body }), { status, headers: { 'content-type': 'application/problem+json' } });

function mockApi(calls: Call[], write: () => Response = () => Response.json(saved, { status: 201 }), limits: () => Response = () => Response.json({ maxFileBytes: 25 * 1024 * 1024 })) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = init?.method ?? 'GET';
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (method === 'GET' && url.endsWith('/material')) return Response.json(material);
    // El tope por archivo de la tarea sale de /assignments/limits; la cuota del material (200 MiB) NO debe usarse para el diálogo.
    if (method === 'GET' && url.endsWith('/material/quota')) return Response.json({ fileBytesUsed: 0, fileBytesLimit: 1e9, maxFileBytes: 200 * 1024 * 1024, maxVideoBytes: 1e9, videoProvider: 'S3' });
    if (method === 'GET' && url.endsWith('/assignments/limits')) return limits();
    if (method === 'POST' || method === 'PATCH') return write();
    return Response.json({});
  });
}

async function openDialog() {
  await userEvent.click(await screen.findByRole('button', { name: 'Agregar a «Unidad 1»' }));
  await userEvent.click(await screen.findByRole('menuitem', { name: 'Tarea' }));
  return screen.findByRole('dialog');
}
const field = (dialog: HTMLElement, label: RegExp | string) => within(dialog).getByLabelText(label);
const submit = (dialog: HTMLElement, name = 'Crear tarea') => userEvent.click(within(dialog).getByRole('button', { name }));

describe('AddAssignmentDialog', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('la opción «Tarea» del menú Agregar abre el diálogo', async () => {
    mockApi([]);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openDialog();
    expect(within(dialog).getByRole('heading', { name: 'Nueva tarea' })).toBeInTheDocument();
    expect(within(dialog).getByRole('checkbox', { name: 'Texto escrito' })).toBeChecked();
    await expectNoA11yViolations(dialog);
  });

  it('valida título, enunciado, tipo de entrega, fechas ordenadas y puntos', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openDialog();
    // Todo vacío, sin ningún tipo marcado.
    await userEvent.click(within(dialog).getByRole('checkbox', { name: 'Texto escrito' }));
    await submit(dialog);
    expect(await within(dialog).findByText('Escribe el título.')).toBeInTheDocument();
    expect(within(dialog).getByText('Escribe el enunciado.')).toBeInTheDocument();
    expect(within(dialog).getByText('Elige al menos un tipo de entrega.')).toBeInTheDocument();
    expect(within(dialog).getByText(/Escribe un número mayor que 0/)).toBeInTheDocument();
    // El primer campo con error recibe el foco.
    expect(field(dialog, /^Título/)).toHaveFocus();

    await userEvent.type(field(dialog, /^Título/), 'Ensayo');
    await userEvent.type(field(dialog, /^Enunciado/), 'Escribe.');
    await userEvent.click(within(dialog).getByRole('checkbox', { name: 'Texto escrito' }));
    // Fechas desordenadas: apertura posterior a la entrega.
    fireEvent.change(field(dialog, 'Abre'), { target: { value: '2030-05-12T10:00' } });
    fireEvent.change(field(dialog, 'Fecha de entrega'), { target: { value: '2030-05-10T10:00' } });
    // Puntos fuera de rango y con tres decimales.
    for (const bad of ['0', '1001', '1.234', 'abc']) {
      await userEvent.clear(field(dialog, /^Puntaje máximo/));
      await userEvent.type(field(dialog, /^Puntaje máximo/), bad);
      await submit(dialog);
      expect(await within(dialog).findByText(/Escribe un número mayor que 0 y hasta 1000/)).toBeInTheDocument();
    }
    await userEvent.clear(field(dialog, /^Puntaje máximo/));
    await userEvent.type(field(dialog, /^Puntaje máximo/), '10');
    await submit(dialog);
    expect(await within(dialog).findByText('La apertura, la fecha de entrega y el cierre deben ir en ese orden.')).toBeInTheDocument();
    expect(calls.some((c) => c.method === 'POST')).toBe(false);
  });

  it('valida los topes de archivos, tamaño y palabras', async () => {
    mockApi([]);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openDialog();
    await userEvent.type(field(dialog, /^Título/), 'Ensayo');
    await userEvent.type(field(dialog, /^Enunciado/), 'Escribe.');
    await userEvent.type(field(dialog, /^Puntaje máximo/), '10');
    await userEvent.click(within(dialog).getByRole('checkbox', { name: 'Archivos' }));
    await userEvent.clear(field(dialog, 'Máximo de archivos'));
    await userEvent.type(field(dialog, 'Máximo de archivos'), '11');
    await userEvent.type(field(dialog, /^Tamaño máximo por archivo/), '26');
    await userEvent.type(field(dialog, /^Máximo de palabras/), '0');
    await submit(dialog);
    expect(await within(dialog).findByText('Escribe un número entero entre 1 y 10.')).toBeInTheDocument();
    expect(within(dialog).getByText('Escribe un número entero de MB entre 1 y 25.')).toBeInTheDocument();
    expect(within(dialog).getByText(/Escribe un número entero entre 1 y 100000/)).toBeInTheDocument();
  });

  it('el tope por archivo sale de los límites de la tarea, no de la cuota del material', async () => {
    mockApi([], undefined, () => Response.json({ maxFileBytes: 10 * 1024 * 1024 }));
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openDialog();
    await userEvent.type(field(dialog, /^Título/), 'Ensayo');
    await userEvent.type(field(dialog, /^Enunciado/), 'Escribe.');
    await userEvent.type(field(dialog, /^Puntaje máximo/), '10');
    await userEvent.click(within(dialog).getByRole('checkbox', { name: 'Archivos' }));
    await waitFor(() => expect(within(dialog).getByText(/Hasta 10 MB/)).toBeInTheDocument());
    expect(field(dialog, /^Tamaño máximo por archivo/)).toHaveAttribute('max', '10');
    await userEvent.type(field(dialog, /^Tamaño máximo por archivo/), '11');
    await submit(dialog);
    expect(await within(dialog).findByText('Escribe un número entero de MB entre 1 y 10.')).toBeInTheDocument();
  });

  it('si la petición de límites falla se usa el tope de 25 MB', async () => {
    mockApi([], undefined, () => problem(500, { code: 'INTERNAL_ERROR' }));
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openDialog();
    await userEvent.click(within(dialog).getByRole('checkbox', { name: 'Archivos' }));
    expect(await within(dialog).findByText(/Hasta 25 MB/)).toBeInTheDocument();
    expect(field(dialog, /^Tamaño máximo por archivo/)).toHaveAttribute('max', '25');
  });

  it('el error de orden de fechas se marca y enfoca en el primer campo fuera de orden', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openDialog();
    await userEvent.type(field(dialog, /^Título/), 'Ensayo');
    await userEvent.type(field(dialog, /^Enunciado/), 'Escribe.');
    await userEvent.type(field(dialog, /^Puntaje máximo/), '10');
    fireEvent.change(field(dialog, 'Abre'), { target: { value: '2030-05-12T10:00' } });
    fireEvent.change(field(dialog, 'Fecha de entrega'), { target: { value: '2030-05-10T10:00' } });
    fireEvent.change(field(dialog, 'Cierre'), { target: { value: '2030-05-14T10:00' } });
    await submit(dialog);
    await waitFor(() => expect(field(dialog, 'Fecha de entrega')).toHaveFocus());
    expect(field(dialog, 'Fecha de entrega')).toBeInvalid();
    expect(field(dialog, 'Cierre')).not.toBeInvalid();
    expect(calls.some((c) => c.method === 'POST')).toBe(false);
  });

  it('crea la tarea en la sección y devuelve el foco a «Agregar»', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openDialog();
    await userEvent.type(field(dialog, /^Título/), '  Ensayo final ');
    await userEvent.type(field(dialog, /^Enunciado/), 'Escribe un ensayo.');
    await userEvent.click(within(dialog).getByRole('checkbox', { name: 'Archivos' }));
    await userEvent.clear(field(dialog, 'Máximo de archivos'));
    await userEvent.type(field(dialog, 'Máximo de archivos'), '2');
    await userEvent.type(field(dialog, /^Tamaño máximo por archivo/), '5');
    await userEvent.type(field(dialog, /^Máximo de palabras/), '300');
    fireEvent.change(field(dialog, 'Abre'), { target: { value: '2030-05-01T08:00' } });
    fireEvent.change(field(dialog, 'Fecha de entrega'), { target: { value: '2030-05-10T10:00' } });
    fireEvent.change(field(dialog, 'Cierre'), { target: { value: '2030-05-12T10:00' } });
    await userEvent.type(field(dialog, /^Puntaje máximo/), '10,5');
    await submit(dialog);
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(calls).toContainEqual({ url: '/bff/tenant/courses/c1/assignments/sections/s1', method: 'POST', body: {
      title: 'Ensayo final', instructions: 'Escribe un ensayo.', acceptFiles: true, acceptText: true, acceptLink: false, maxFiles: 2, maxFileBytes: 5 * 1024 * 1024, maxWords: 300,
      openAt: toIsoOrNull('2030-05-01T08:00'), dueAt: toIsoOrNull('2030-05-10T10:00'), cutoffAt: toIsoOrNull('2030-05-12T10:00'), maxPoints: 10.5, block: 'RESOURCES',
    } });
    expect(screen.getByRole('button', { name: 'Agregar a «Unidad 1»' })).toHaveFocus();
    await waitFor(() => expect(calls.filter((c) => c.method === 'GET' && c.url.endsWith('/material')).length).toBeGreaterThan(1));
  });

  it('en un 422 de un campo lo marca y le da el foco', async () => {
    mockApi([], () => problem(422, { code: 'VALIDATION', errors: [{ field: 'maxPoints', message: 'fuera de rango' }] }));
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openDialog();
    await userEvent.type(field(dialog, /^Título/), 'Ensayo');
    await userEvent.type(field(dialog, /^Enunciado/), 'Escribe.');
    await userEvent.type(field(dialog, /^Puntaje máximo/), '10');
    await submit(dialog);
    await waitFor(() => expect(field(dialog, /^Puntaje máximo/)).toHaveFocus());
    expect(field(dialog, /^Puntaje máximo/)).toBeInvalid();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });

  it('un 422 del tamaño máximo por archivo (campo maxFileBytes) marca ese campo', async () => {
    mockApi([], () => problem(422, { code: 'VALIDATION', errors: [{ field: 'maxFileBytes', message: 'El tamaño máximo por archivo no puede superar 25 MB.' }] }));
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openDialog();
    await userEvent.type(field(dialog, /^Título/), 'Ensayo');
    await userEvent.type(field(dialog, /^Enunciado/), 'Escribe.');
    await userEvent.type(field(dialog, /^Puntaje máximo/), '10');
    await userEvent.click(within(dialog).getByRole('checkbox', { name: 'Archivos' }));
    await userEvent.type(field(dialog, /^Tamaño máximo por archivo/), '5');
    await submit(dialog);
    await waitFor(() => expect(field(dialog, /^Tamaño máximo por archivo/)).toHaveFocus());
    expect(within(dialog).getByText('El tamaño máximo por archivo no puede superar 25 MB.')).toBeInTheDocument();
  });

  it('un 422 sin campo (error de servicio) se muestra en la alerta del formulario, sin marcar ningún campo', async () => {
    mockApi([], () => problem(422, { code: 'VALIDATION' }));
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openDialog();
    await userEvent.type(field(dialog, /^Título/), 'Ensayo');
    await userEvent.type(field(dialog, /^Enunciado/), 'Escribe.');
    await userEvent.type(field(dialog, /^Puntaje máximo/), '10');
    await submit(dialog);
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('Revisa los datos de la tarea.');
    expect(field(dialog, /^Título/)).not.toBeInvalid();
    expect(field(dialog, /^Puntaje máximo/)).not.toBeInvalid();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });

  it('un error sin campo se muestra traducido y deja el diálogo abierto', async () => {
    mockApi([], () => problem(403, { code: 'FORBIDDEN' }));
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openDialog();
    await userEvent.type(field(dialog, /^Título/), 'Ensayo');
    await userEvent.type(field(dialog, /^Enunciado/), 'Escribe.');
    await userEvent.type(field(dialog, /^Puntaje máximo/), '10');
    await submit(dialog);
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('No tienes permiso para hacer esto en la tarea.');
  });
});

describe('AddAssignmentDialog en modo edición', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('parte de los valores actuales y envía el PATCH con las tres fechas', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    const current: AssignmentDto = { ...saved, itemId: 'a9', title: 'Ensayo', dueAt: '2030-05-10T15:00:00Z', maxFiles: 3, maxFileBytes: 10 * 1024 * 1024, maxWords: null, maxPoints: 20 };
    const onOpenChange = vi.fn();
    render(<AddAssignmentDialog open onOpenChange={onOpenChange} courseId="c1" assignment={current} />);
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByRole('heading', { name: 'Editar tarea' })).toBeInTheDocument();
    expect(field(dialog, /^Título/)).toHaveValue('Ensayo');
    expect(field(dialog, /^Puntaje máximo/)).toHaveValue('20');
    expect(field(dialog, /^Tamaño máximo por archivo/)).toHaveValue(10);
    await userEvent.clear(field(dialog, /^Título/));
    await userEvent.type(field(dialog, /^Título/), 'Ensayo corregido');
    await submit(dialog, 'Guardar cambios');
    await waitFor(() => expect(onOpenChange).toHaveBeenCalledWith(false));
    const patch = calls.find((c) => c.method === 'PATCH')!;
    expect(patch.url).toBe('/bff/tenant/courses/c1/assignments/a9');
    expect(patch.body).toMatchObject({ title: 'Ensayo corregido', maxPoints: 20, openAt: null, dueAt: '2030-05-10T15:00:00.000Z', cutoffAt: null });
    expect(patch.body).not.toHaveProperty('maxFileBytes');
  });
});

describe('AddAssignmentDialog con un tamaño guardado mayor que el tope', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('muestra y envía el tope en vez del valor que lo excede', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    const current: AssignmentDto = { ...saved, maxFileBytes: 30 * 1024 * 1024 };
    const onOpenChange = vi.fn();
    render(<AddAssignmentDialog open onOpenChange={onOpenChange} courseId="c1" assignment={current} />);
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(field(dialog, /^Tamaño máximo por archivo/)).toHaveValue(25));
    await submit(dialog, 'Guardar cambios');
    await waitFor(() => expect(onOpenChange).toHaveBeenCalledWith(false));
    expect(calls.find((c) => c.method === 'PATCH')!.body).toMatchObject({ maxFileBytes: 25 * 1024 * 1024 });
  });
});

describe('ASSIGNMENT items in the editor', () => {
  beforeEach(() => vi.restoreAllMocks());
  const item: MaterialItemDto = { id: 'a1', sectionId: 's1', kind: 'ASSIGNMENT', block: 'ACTIVITIES', title: 'Ensayo final', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, file: null, link: null, video: null };

  it('la fila del editor enlaza a las entregas', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => Response.json(String(input).endsWith('/material') ? { ...material, sections: [section('s1', 'Unidad 1', 0, [item])] } : {}));
    const { container } = render(<ContentEditor courseId="c1" timezone="UTC" />);
    const link = await screen.findByRole('link', { name: 'Ver entregas de «Ensayo final»' });
    expect(link).toHaveAttribute('href', '/courses/c1/assignments/a1');
    expect(link).toHaveTextContent('Ver entregas');
    await expectNoA11yViolations(container);
  });

  it('en solo lectura la fila conserva el título como texto, sin enlace', () => {
    render(<ul><li><ItemRow courseId="c1" item={item} section={section('s1', 'Unidad 1', 0, [item])} sections={[]} handle={null} actions={{} as never} onError={() => undefined} readOnly /></li></ul>);
    expect(screen.getByText('Ensayo final')).toBeInTheDocument();
    expect(screen.queryByRole('link')).toBeNull();
  });
});
