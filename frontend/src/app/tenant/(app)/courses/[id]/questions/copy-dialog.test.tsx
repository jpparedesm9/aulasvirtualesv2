import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { category, mockFetch, problem, summary, type Call } from './fixtures';
import { CopyDialog } from './copy-dialog';

const BASE = '/bff/tenant/courses/c1/question-bank';
const SOURCE = '/bff/tenant/courses/c2/question-bank';

function api({ sources = [{ id: 'c2', shortName: 'FIS', fullName: 'Física' }], copy = () => Response.json({ copied: 4 }) }: { sources?: unknown[]; copy?: () => Response } = {}): Call[] {
  return mockFetch((method, url) => {
    if (url === `${BASE}/categories`) return Response.json([category(), category({ id: 'k2', name: 'Unidad 1', position: 1 })]);
    if (url === `${BASE}/copy-sources`) return Response.json(sources);
    if (url === `${SOURCE}/categories`) return Response.json([category({ id: 's1', name: 'Vectores', questionCount: 3 }), category({ id: 's2', name: 'Fuerzas', questionCount: 2 })]);
    if (url === `${SOURCE}/questions?category=s2`) return Response.json({ items: [summary({ id: 'x1', name: 'Segunda ley' }), summary({ id: 'x2', name: 'Tercera ley' })], nextCursor: null });
    if (method === 'POST' && url === `${BASE}/copy`) return copy();
    return undefined;
  });
}

function show(targetCategoryId: string | null = null) {
  const onDone = vi.fn();
  render(<CopyDialog courseId="c1" open onOpenChange={vi.fn()} onDone={onDone} targetCategoryId={targetCategoryId} />);
  return { onDone };
}

async function pickSource() {
  const dialog = await screen.findByRole('dialog', { name: 'Copiar desde otro curso' });
  await userEvent.click(await within(dialog).findByRole('combobox', { name: 'Curso de origen' }));
  await userEvent.click(await screen.findByRole('option', { name: 'FIS · Física' }));
  return dialog;
}

describe('CopyDialog', () => {
  afterEach(() => vi.restoreAllMocks());

  it('copia categorías enteras y preguntas sueltas del curso elegido a la categoría de destino', async () => {
    const calls = api();
    const { onDone } = show('k2');
    const dialog = await pickSource();
    await userEvent.click(await within(dialog).findByRole('checkbox', { name: 'Toda la categoría Vectores (3 preguntas)' }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Elegir preguntas de Fuerzas' }));
    await userEvent.click(await within(dialog).findByRole('checkbox', { name: 'Segunda ley' }));
    expect(within(dialog).getByRole('combobox', { name: 'Copiar en la categoría' })).toHaveTextContent('Unidad 1');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Copiar 4 preguntas' }));
    await waitFor(() => expect(onDone).toHaveBeenCalled());
    expect(calls.find((c) => c.method === 'POST')).toEqual({ method: 'POST', url: `${BASE}/copy`, body: { fromCourseId: 'c2', questionIds: ['x1'], categoryIds: ['s1'], targetCategoryId: 'k2' } });
    expect(await screen.findByText('Se copiaron 4 preguntas.')).toBeInTheDocument();
  });

  it('una pregunta suelta de una categoría ya elegida entera no cuenta dos veces', async () => {
    api();
    show();
    const dialog = await pickSource();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Elegir preguntas de Fuerzas' }));
    await userEvent.click(await within(dialog).findByRole('checkbox', { name: 'Segunda ley' }));
    await userEvent.click(within(dialog).getByRole('checkbox', { name: 'Toda la categoría Fuerzas (2 preguntas)' }));
    expect(within(dialog).getByRole('checkbox', { name: 'Segunda ley' })).toBeDisabled();
    expect(within(dialog).getByRole('button', { name: 'Copiar 2 preguntas' })).toBeEnabled();
    expect(within(dialog).getByRole('combobox', { name: 'Copiar en la categoría' })).toHaveTextContent('General');
  });

  it('sin selección no se puede copiar; sin otros cursos lo explica', async () => {
    api({ sources: [] });
    show();
    const dialog = await screen.findByRole('dialog');
    expect(await within(dialog).findByText('No administras otros cursos de los que copiar preguntas.')).toBeInTheDocument();
    expect(within(dialog).getByRole('button', { name: 'Copiar 0 preguntas' })).toBeDisabled();
  });

  it('un error del servidor se muestra sin cerrar', async () => {
    api({ copy: () => problem(409, { code: 'COURSE_READ_ONLY' }) });
    const { onDone } = show();
    const dialog = await pickSource();
    await userEvent.click(await within(dialog).findByRole('checkbox', { name: 'Toda la categoría Vectores (3 preguntas)' }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Copiar 3 preguntas' }));
    expect(await within(dialog).findByText('El periodo de este curso está cerrado: es de solo lectura y no admite cambios.')).toBeInTheDocument();
    expect(onDone).not.toHaveBeenCalled();
  });

  it('no tiene violaciones de axe', async () => {
    api();
    show();
    const dialog = await pickSource();
    await userEvent.click(await within(dialog).findByRole('button', { name: 'Elegir preguntas de Fuerzas' }));
    await within(dialog).findByRole('checkbox', { name: 'Segunda ley' });
    await expectNoA11yViolations(document.body);
  });
});
