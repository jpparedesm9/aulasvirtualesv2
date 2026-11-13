import type { CourseSettings, StructureView } from '@/lib/gradebook/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { course, problem, settings, tree } from './fixtures';
import { StructurePanel } from './structure-panel';

interface Call { method: string; url: string; body: unknown }
const calls: Call[] = [];
type Handler = (call: Call) => Response | undefined;
function mockApi({ view = tree(), scheme = settings(), write = () => undefined }: { view?: StructureView; scheme?: CourseSettings; write?: Handler } = {}) {
  calls.length = 0;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const call = { method: String(init?.method ?? 'GET'), url: String(input), body: init?.body ? JSON.parse(String(init.body)) : undefined };
    calls.push(call);
    if (call.method !== 'GET') return write(call) ?? Response.json(view);
    if (call.url.endsWith('/gradebook/settings')) return Response.json(scheme);
    return Response.json(view);
  });
}
const writes = () => calls.filter((c) => c.method !== 'GET');
const show = (over: { canManage?: boolean; standalone?: boolean } = {}) =>
  render(<StructurePanel courseId="c1" course={course()} canManage={over.canManage ?? true} standalone={over.standalone ?? false} />);
const ready = () => screen.findByRole('list', { name: 'Estructura del libro' });
const node = (name: string) => {
  const el = screen.getAllByRole('listitem').find((li) => li.getAttribute('data-node-name') === name);
  if (!el) throw new Error(`no hay nodo ${name}`);
  return el;
};
const header = (name: string) => within(node(name)).getAllByRole('group')[0]!;
async function openMenu(name: string) {
  await userEvent.click(screen.getByRole('button', { name: `Acciones de «${name}»` }));
  return screen.findByRole('menu');
}

describe('StructurePanel', () => {
  afterEach(() => vi.restoreAllMocks());

  it('pinta el árbol como listas: método, porcentaje, fechas, estado y «sin porcentaje»', async () => {
    mockApi();
    show();
    await ready();
    expect(header('Matemática')).toHaveTextContent('Porcentajes');
    expect(header('Matemática')).toHaveTextContent('Los porcentajes suman 100 %');
    expect(header('Trimestre 1')).toHaveTextContent('Bloque de evaluación');
    expect(header('Trimestre 1')).toHaveTextContent('60 %');
    expect(header('Trimestre 1')).toHaveTextContent('1/1/2026 – 31/3/2026');
    expect(header('Formativa')).toHaveTextContent('Suma de puntos');
    expect(header('Trimestre 2')).toHaveTextContent('Cerrado');
    expect(within(node('Proyecto final')).getByText('sin porcentaje')).toBeInTheDocument();
    expect(node('Proyecto final')).toHaveTextContent('aún no visible');
    expect(node('Examen')).toHaveTextContent('Oculto para estudiantes');
    expect(node('Examen')).toHaveTextContent('sobre 10,00');
    expect(node('Actitud')).toHaveTextContent('A · B · C');
    // la tarea pertenece a la lista de su categoría
    expect(within(node('Formativa')).getByRole('list', { name: 'Contenido de «Formativa»' })).toHaveTextContent('Ensayo');
  });

  it('una categoría «Suma de puntos» no ofrece añadir categorías; una de «Porcentajes» sí', async () => {
    mockApi();
    show();
    await ready();
    let menu = await openMenu('Formativa');
    expect(within(menu).queryByRole('menuitem', { name: 'Añadir categoría' })).not.toBeInTheDocument();
    expect(within(menu).getByRole('menuitem', { name: 'Añadir ítem' })).toBeInTheDocument();
    await userEvent.keyboard('{Escape}');
    menu = await openMenu('Trimestre 1');
    expect(within(menu).getByRole('menuitem', { name: 'Añadir categoría' })).not.toHaveAttribute('data-disabled');
    expect(within(menu).getByRole('menuitem', { name: 'Porcentajes' })).toBeInTheDocument();
    await userEvent.click(within(menu).getByRole('menuitem', { name: 'Añadir categoría' }));
    expect(await screen.findByRole('dialog', { name: 'Nueva categoría en «Trimestre 1»' })).toBeInTheDocument();
  });

  it('la suma en vivo de cada «Porcentajes» avisa si no es 100; «sin porcentajes» solo informa', async () => {
    const view = tree();
    view.root.categories[0]!.weightsSum = 90;
    view.root.categories[0]!.categories[1]!.weight = 20;
    view.root.categories[0]!.categories[0]!.method = 'PERCENT';
    view.root.categories[0]!.categories[0]!.weightsSum = 0;
    view.root.categories[0]!.categories[0]!.items = [{ ...view.root.categories[0]!.categories[0]!.items[1]!, weight: 0, unweighted: true }];
    mockApi({ view });
    show();
    await ready();
    expect(within(header('Trimestre 1')).getByRole('alert')).toHaveTextContent('Los porcentajes suman 90 %: deben sumar 100 %.');
    expect(header('Formativa')).toHaveTextContent('Sin porcentajes asignados: sus tareas no cuentan hasta que les asignes uno.');
    expect(within(header('Formativa')).queryByRole('alert')).not.toBeInTheDocument();
  });

  it('con una plantilla fija lo prohibido está deshabilitado y se explica', async () => {
    mockApi({ view: tree({ locked: true }) });
    show();
    await ready();
    expect(screen.getByText(/La institución fijó la estructura de su plantilla/)).toBeInTheDocument();
    expect(header('Trimestre 1')).toHaveTextContent('Plantilla fija');
    const actions = screen.getByRole('button', { name: 'Acciones de «Trimestre 1»' });
    expect(actions).toHaveAccessibleDescription(/no se puede renombrar, cambiar su método ni sus fechas, moverla ni borrarla/);
    let menu = await openMenu('Trimestre 1');
    for (const name of ['Editar', 'Mover', 'Eliminar', 'Añadir categoría']) {
      expect(within(menu).getByRole('menuitem', { name })).toHaveAttribute('data-disabled');
    }
    // sus ítems sí: se añaden y se reparten (los porcentajes de las categorías de la plantilla quedan fijos en el editor)
    expect(within(menu).getByRole('menuitem', { name: 'Añadir ítem' })).not.toHaveAttribute('data-disabled');
    expect(within(menu).getByRole('menuitem', { name: 'Porcentajes' })).not.toHaveAttribute('data-disabled');
    await userEvent.keyboard('{Escape}');
    // en la raíz tampoco se añaden bloques junto a los de la plantilla
    menu = await openMenu('Matemática');
    expect(within(menu).getByRole('menuitem', { name: 'Añadir categoría' })).toHaveAttribute('data-disabled');
  });

  it('en un bloque cerrado no se edita, publica, mueve ni borra', async () => {
    mockApi();
    show();
    await ready();
    expect(screen.getByRole('button', { name: 'Acciones de «Lección»' })).toHaveAccessibleDescription(/El bloque está cerrado/);
    const menu = await openMenu('Lección');
    for (const name of ['Editar', 'Ocultar', 'Mover', 'Eliminar']) expect(within(menu).getByRole('menuitem', { name })).toHaveAttribute('data-disabled');
  });

  it('publica un ítem; si su bloque se cerró mientras tanto (409) se explica', async () => {
    mockApi({ write: (c) => (c.url.endsWith('/items/q1/publication') ? problem(409, { code: 'GRADEBOOK_BLOCK_CLOSED' }) : undefined) });
    show();
    await ready();
    let menu = await openMenu('Examen');
    await userEvent.click(within(menu).getByRole('menuitem', { name: 'Publicar' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({ method: 'PUT', url: '/bff/tenant/courses/c1/gradebook/structure/items/m1/publication', body: { published: true } });
    menu = await openMenu('Actitud');
    await userEvent.click(within(menu).getByRole('menuitem', { name: 'Publicar' }));
    expect(await screen.findByText('El bloque está cerrado: reábrelo para cambiar sus notas.')).toBeInTheDocument();
  });

  it('aplica la plantilla tras confirmar y explica por qué no se puede', async () => {
    let n = 0;
    mockApi({ write: () => { n += 1; return n === 1 ? problem(409, { code: 'GRADEBOOK_TEMPLATE_NOT_APPLICABLE' }) : n === 2 ? problem(409, { code: 'GRADEBOOK_CATEGORY_IN_USE' }) : undefined; } });
    show();
    await ready();
    const apply = async () => {
      await userEvent.click(screen.getByRole('button', { name: 'Aplicar la plantilla de la institución' }));
      const confirm = await screen.findByRole('alertdialog', { name: 'Aplicar la plantilla de la institución' });
      await userEvent.click(within(confirm).getByRole('button', { name: 'Aplicar la plantilla' }));
    };
    await apply();
    expect(await screen.findByText('Solo se aplica a un libro sin ítems manuales, sin notas y sin bloques cerrados.')).toBeInTheDocument();
    expect(writes()[0]).toEqual({ method: 'POST', url: '/bff/tenant/courses/c1/gradebook/structure/template/apply', body: undefined });
    await apply();
    expect(await screen.findByText('Hay notas o fotos de un cierre que se perderían: no se puede cambiar así.')).toBeInTheDocument();
    await apply();
    expect(await screen.findByText('Plantilla aplicada.')).toBeInTheDocument();
  });

  it('incluye la escala y nota mínima del curso cuando la institución lo permite', async () => {
    mockApi();
    show();
    await ready();
    expect(await screen.findByRole('region', { name: 'Escala y nota mínima del curso' })).toBeInTheDocument();
  });

  it('sin permiso de edición (o curso de solo lectura) el árbol solo se lee', async () => {
    mockApi();
    show({ canManage: false });
    await ready();
    expect(screen.queryByRole('button', { name: /^Acciones de/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Aplicar la plantilla de la institución' })).not.toBeInTheDocument();
  });

  it('a solas (quien solo administra el curso) lleva el título de la página', async () => {
    mockApi();
    show({ standalone: true });
    expect(await screen.findByRole('heading', { level: 1, name: 'Calificaciones' })).toBeInTheDocument();
    await ready();
  });

  it('no tiene violaciones de axe', async () => {
    mockApi({ view: tree({ locked: true }) });
    show();
    await ready();
    await screen.findByRole('region', { name: 'Escala y nota mínima del curso' });
    await expectNoA11yViolations(document.body);
  });
});
