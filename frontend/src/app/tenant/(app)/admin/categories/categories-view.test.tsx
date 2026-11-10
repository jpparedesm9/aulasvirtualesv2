import type { CategoryDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { CategoriesView } from './categories-view';

vi.mock('./lazy', async () => ({ LazyCategoryDialog: (await import('./category-dialog')).CategoryDialog }));
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }) }));

const cat = (id: string, parentId: string | null, name: string, visible = true): CategoryDto => ({ id, parentId, name, idNumber: null, description: '', visible, sortOrder: 0 });
const data = [cat('a', null, 'Ciencias'), cat('b', 'a', 'Física', false)];

describe('CategoriesView', () => {
  beforeEach(() => { vi.restoreAllMocks(); vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(data)); });

  it('shows the tree with visibility badges', async () => {
    const { container } = render(<CategoriesView initial={data} />);
    expect(screen.getByText('Ciencias')).toBeInTheDocument();
    expect(screen.getByText(/Física/)).toBeInTheDocument();
    expect(screen.getByText('Oculta')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('creates a subcategory under the chosen parent', async () => {
    const calls: { method?: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => {
      if (init?.method === 'POST') { calls.push({ method: 'POST', body: JSON.parse(String(init.body)) }); return Response.json(cat('n', 'a', 'Química')); }
      return Response.json(data);
    });
    render(<CategoriesView initial={data} />);
    await userEvent.click(screen.getByRole('button', { name: 'Nueva categoría' }));
    await userEvent.type(await screen.findByLabelText(/^Nombre/), 'Química');
    await userEvent.click(screen.getByRole('combobox', { name: 'Categoría superior' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Ciencias' }));
    await userEvent.click(screen.getByRole('button', { name: 'Crear' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]!.body).toMatchObject({ name: 'Química', parentId: 'a', visible: true });
  });

  it('explains when a category cannot be deleted because it has content', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => (init?.method === 'DELETE'
      ? new Response(JSON.stringify({ status: 409, code: 'CONFLICT' }), { status: 409, headers: { 'content-type': 'application/problem+json' } })
      : Response.json(data)));
    render(<CategoriesView initial={data} />);
    await userEvent.click(screen.getByRole('button', { name: 'Eliminar: Ciencias' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Eliminar' }));
    expect(await screen.findByText(/tiene categorías o cursos/)).toBeInTheDocument();
  });

  it('cada celda de datos lleva la etiqueta de su columna', () => {
    render(<CategoriesView initial={data} />);
    expectStackedLabels();
  });
});
