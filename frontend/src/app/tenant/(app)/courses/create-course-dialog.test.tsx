import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { CreateCourseDialog } from './create-course-dialog';

const push = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push, replace: vi.fn() }) }));
const problem = (status: number, code: string) => new Response(JSON.stringify({ status, code }), { status, headers: { 'content-type': 'application/problem+json' } });

describe('CreateCourseDialog', () => {
  beforeEach(() => { vi.restoreAllMocks(); push.mockClear(); });

  it('requires code and name before calling the API', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    render(<CreateCourseDialog open onOpenChange={vi.fn()} categories={[]} />);
    await userEvent.click(screen.getByRole('button', { name: 'Crear' }));
    expect(await screen.findAllByText('Este campo es obligatorio')).toHaveLength(2);
    expect(spy).not.toHaveBeenCalled();
  });

  it('creates the course and opens it', async () => {
    const bodies: unknown[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body))); return Response.json({ id: 'new1' }); });
    const onOpenChange = vi.fn();
    render(<CreateCourseDialog open onOpenChange={onOpenChange} categories={[]} />);
    await userEvent.type(screen.getByLabelText(/^Código/), 'FIS1');
    await userEvent.type(screen.getByLabelText(/^Nombre completo/), 'Física I');
    await userEvent.click(screen.getByRole('button', { name: 'Crear' }));
    await waitFor(() => expect(push).toHaveBeenCalledWith('/courses/new1'));
    expect(bodies[0]).toMatchObject({ shortName: 'FIS1', fullName: 'Física I', visible: true, categoryId: null });
    expect(onOpenChange).toHaveBeenCalledWith(false);
  });

  it('shows a duplicate-code message on 409', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => problem(409, 'CONFLICT'));
    render(<CreateCourseDialog open onOpenChange={vi.fn()} categories={[]} />);
    await userEvent.type(screen.getByLabelText(/^Código/), 'FIS1');
    await userEvent.type(screen.getByLabelText(/^Nombre completo/), 'Física I');
    await userEvent.click(screen.getByRole('button', { name: 'Crear' }));
    expect(await screen.findByText('Ya existe un curso con ese código.')).toBeInTheDocument();
  });
});
