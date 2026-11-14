import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { BankView } from './bank-view';
import { category, mockFetch, problem, summary, type Call } from './fixtures';

const BASE = '/bff/tenant/courses/c1/question-bank';

function api({ archived = true, deleteCategory = () => new Response(null, { status: 204 }) }: { archived?: boolean; deleteCategory?: () => Response } = {}): Call[] {
  return mockFetch((method, url) => {
    if (method === 'GET' && url === `${BASE}/categories`) return Response.json([category({ questionCount: 2 }), category({ id: 'k2', name: 'Unidad 1', position: 1, questionCount: 1 })]);
    if (method === 'GET' && url.startsWith(`${BASE}/questions`)) {
      const q = new URL(url, 'http://x').searchParams;
      if (q.get('type') === 'ESSAY') return Response.json({ items: [summary({ id: 'q2', type: 'ESSAY', name: 'Ensayo final', defaultPoints: 5 })], nextCursor: null });
      if (q.get('category') === 'k2') return Response.json({ items: [summary({ id: 'q3', categoryId: 'k2', name: 'Fracciones', origin: 'IMPORT' })], nextCursor: null });
      return Response.json({ items: [summary(), summary({ id: 'q2', type: 'ESSAY', name: 'Ensayo final', defaultPoints: 5 })], nextCursor: null });
    }
    if (method === 'DELETE' && url === `${BASE}/questions/q1`) return Response.json({ archived });
    if (method === 'DELETE' && url === `${BASE}/categories/k2`) return deleteCategory();
    return undefined;
  });
}

const show = (canManage = true) => render(<BankView courseId="c1" canManage={canManage} readOnly={!canManage} />);
const list = () => screen.findByRole('list', { name: 'Preguntas' });

describe('BankView', () => {
  afterEach(() => vi.restoreAllMocks());

  it('lista las preguntas con su tipo y puntaje, y las categorías con su número de preguntas', async () => {
    api();
    show();
    expect(screen.getByRole('heading', { level: 1, name: 'Banco de preguntas' })).toBeInTheDocument();
    const rows = within(await list()).findAllByRole('listitem');
    expect((await rows).map((r) => r.textContent)).toEqual([
      expect.stringContaining('Capital de Ecuador'), expect.stringContaining('Ensayo final'),
    ]);
    expect((await rows)[1]).toHaveTextContent('Ensayo');
    expect((await rows)[1]).toHaveTextContent('5 puntos');
    const cats = screen.getByRole('navigation', { name: 'Categorías' });
    expect(await within(cats).findByRole('button', { name: 'Unidad 1 1 pregunta' })).toBeInTheDocument();
    expect(within(cats).getByRole('button', { name: 'Todas las preguntas 3 preguntas' })).toHaveAttribute('aria-pressed', 'true');
  });

  it('filtra por tipo', async () => {
    const calls = api();
    show();
    await within(await list()).findByText('Capital de Ecuador');
    await userEvent.click(screen.getByRole('combobox', { name: 'Tipo' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Ensayo' }));
    await waitFor(() => expect(within(screen.getByRole('list', { name: 'Preguntas' })).queryByText('Capital de Ecuador')).toBeNull());
    expect(within(screen.getByRole('list', { name: 'Preguntas' })).getByText('Ensayo final')).toBeInTheDocument();
    expect(calls.some((c) => c.url === `${BASE}/questions?type=ESSAY`)).toBe(true);
  });

  it('filtra por categoría', async () => {
    const calls = api();
    show();
    await userEvent.click(await within(screen.getByRole('navigation', { name: 'Categorías' })).findByRole('button', { name: 'Unidad 1 1 pregunta' }));
    expect(await within(await list()).findByText('Fracciones')).toBeInTheDocument();
    expect(calls.some((c) => c.url === `${BASE}/questions?category=k2`)).toBe(true);
    expect(screen.getByRole('button', { name: 'Unidad 1 1 pregunta' })).toHaveAttribute('aria-pressed', 'true');
  });

  it('el borrado que archiva lo explica', async () => {
    const calls = api({ archived: true });
    show();
    await userEvent.click(await within(await list()).findByRole('button', { name: 'Eliminar «Capital de Ecuador»' }));
    const confirm = await screen.findByRole('alertdialog', { name: '¿Eliminar la pregunta «Capital de Ecuador»?' });
    await userEvent.click(within(confirm).getByRole('button', { name: 'Eliminar' }));
    expect(await screen.findByText('Se archivó porque la usa un cuestionario')).toBeInTheDocument();
    expect(calls.some((c) => c.method === 'DELETE' && c.url === `${BASE}/questions/q1`)).toBe(true);
  });

  it('el borrado sin uso la elimina', async () => {
    api({ archived: false });
    show();
    await userEvent.click(await within(await list()).findByRole('button', { name: 'Eliminar «Capital de Ecuador»' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Eliminar' }));
    expect(await screen.findByText('Pregunta eliminada')).toBeInTheDocument();
  });

  describe('el foco tras eliminar no se pierde en el documento', () => {
    /** Banco con estado: lo borrado deja de listarse. */
    function statefulApi(questions = [summary(), summary({ id: 'q2', type: 'ESSAY', name: 'Ensayo final', defaultPoints: 5 })]) {
      let qs = questions;
      let cats = [category({ questionCount: 0 }), category({ id: 'k2', name: 'Unidad 1', position: 1, questionCount: 0 }), category({ id: 'k3', name: 'Unidad 2', position: 2, questionCount: 0 })];
      return mockFetch((method, url) => {
        if (method === 'GET' && url === `${BASE}/categories`) return Response.json(cats);
        if (method === 'GET' && url.startsWith(`${BASE}/questions`)) return Response.json({ items: qs, nextCursor: null });
        const dq = url.match(/questions\/(\w+)$/);
        if (method === 'DELETE' && dq) { qs = qs.filter((q) => q.id !== dq[1]); return Response.json({ archived: false }); }
        const dc = url.match(/categories\/(\w+)$/);
        if (method === 'DELETE' && dc) { cats = cats.filter((c) => c.id !== dc[1]); return new Response(null, { status: 204 }); }
        return undefined;
      });
    }

    it('al eliminar una pregunta va a la fila siguiente', async () => {
      statefulApi();
      show();
      await userEvent.click(await within(await list()).findByRole('button', { name: 'Eliminar «Capital de Ecuador»' }));
      await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Eliminar' }));
      await waitFor(() => expect(screen.getByRole('button', { name: 'Editar «Ensayo final»' })).toHaveFocus());
    });

    it('al eliminar la última pregunta que queda va al título del banco', async () => {
      statefulApi([summary()]);
      show();
      await userEvent.click(await within(await list()).findByRole('button', { name: 'Eliminar «Capital de Ecuador»' }));
      await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Eliminar' }));
      await waitFor(() => expect(screen.getByRole('heading', { level: 1, name: 'Banco de preguntas' })).toHaveFocus());
    });

    it('al eliminar una categoría va a la siguiente (o, si no queda ninguna después ni antes, a «Todas las preguntas»)', async () => {
      statefulApi();
      show();
      const cats = screen.getByRole('navigation', { name: 'Categorías' });
      await userEvent.click(await within(cats).findByRole('button', { name: 'Acciones de Unidad 1' }));
      await userEvent.click(await screen.findByRole('menuitem', { name: 'Eliminar' }));
      await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Eliminar' }));
      await waitFor(() => expect(within(cats).getByRole('button', { name: /^Unidad 2/ })).toHaveFocus());
    });
  });

  it('una categoría con preguntas no se puede eliminar y se explica', async () => {
    api({ deleteCategory: () => problem(422, { code: 'VALIDATION', errors: [{ field: 'category', reason: 'notEmpty' }] }) });
    show();
    const cats = screen.getByRole('navigation', { name: 'Categorías' });
    await userEvent.click(await within(cats).findByRole('button', { name: 'Acciones de Unidad 1' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Eliminar' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Eliminar' }));
    expect(await screen.findByText('La categoría tiene preguntas: muévelas o elimínalas antes.')).toBeInTheDocument();
  });

  it('en un curso de solo lectura no ofrece escribir', async () => {
    api();
    show(false);
    await within(await list()).findByText('Capital de Ecuador');
    expect(screen.queryByRole('button', { name: 'Nueva pregunta' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Importar' })).toBeNull();
    expect(screen.queryByRole('button', { name: /^Eliminar/ })).toBeNull();
    expect(screen.getByRole('button', { name: 'Ver «Capital de Ecuador»' })).toBeInTheDocument();
  });

  it('no tiene violaciones de axe', async () => {
    api();
    // Como el resto de las vistas: la página la monta dentro del `<main>` del shell (la regla `region` es de la página entera).
    const { container } = show();
    await within(await list()).findByText('Capital de Ecuador');
    await expectNoA11yViolations(container);
  });
});
