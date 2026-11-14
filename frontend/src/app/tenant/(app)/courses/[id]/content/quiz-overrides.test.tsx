import type { QuizOverride } from '@/lib/quiz/types';
import { toIsoOrNull } from '@/lib/utils/datetime';
import { expectNoA11yViolations } from '@/test/a11y';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { mockFetch, problem } from '../questions/fixtures';
import { quiz } from './quiz-fixtures';
import { QuizOverrides } from './quiz-overrides';

const BASE = '/bff/tenant/courses/c1/quizzes/z1/overrides';
const ana: QuizOverride = { userId: 'u1', displayName: 'Ana Pérez', openAt: null, closeAt: '2030-05-20T15:00:00Z', timeLimitMinutes: 60, maxAttempts: null };
const participant = (id: string, name: string) => ({
  enrollmentId: `e-${id}`, user: { id, displayName: name, username: id, email: `${id}@x.ec` }, roleCode: 'student', status: 'ACTIVE', effective: true,
  startsAt: null, endsAt: null, methodId: 'm1', methodType: 'MANUAL', methodName: null, createdAt: '2030-01-01T00:00:00Z', groups: [],
});

function api(list: QuizOverride[], put: () => Response = () => Response.json(ana)) {
  return mockFetch((method, url) => {
    if (method === 'GET' && url === BASE) return Response.json(list);
    if (method === 'PUT' && url.startsWith(`${BASE}/`)) return put();
    if (method === 'DELETE') return new Response(null, { status: 204 });
    if (url.includes('/participants?')) return Response.json({ content: [participant('u2', 'Bruno Díaz'), participant('u3', 'Carla Ruiz')], totalElements: 2, page: 0, size: 20 });
    return undefined;
  });
}

describe('QuizOverrides', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('lista las excepciones; lo que no cambia se hereda del cuestionario', async () => {
    api([ana]);
    const { container } = render(<QuizOverrides courseId="c1" quiz={quiz()} />);
    const row = (await screen.findByText('Ana Pérez')).closest('tr')!;
    expect(row).toHaveTextContent('20 de mayo de 2030');
    expect(row).toHaveTextContent('60 min');
    expect(within(row).getAllByText('Como el cuestionario')).toHaveLength(2);
    await expectNoA11yViolations(container);
  });

  it('sin excepciones lo dice', async () => {
    api([]);
    render(<QuizOverrides courseId="c1" quiz={quiz()} />);
    expect(await screen.findByText('Nadie tiene excepciones.')).toBeInTheDocument();
  });

  it('añade una excepción a un estudiante buscado y la guarda con PUT', async () => {
    const calls = api([]);
    render(<QuizOverrides courseId="c1" quiz={quiz()} />);
    const add = await screen.findByRole('button', { name: 'Añadir excepción' });
    await userEvent.click(add);
    const dialog = await screen.findByRole('dialog', { name: 'Nueva excepción' });
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar excepción' }));
    expect(await within(dialog).findByText('Elige a un estudiante.')).toBeInTheDocument();

    await userEvent.type(within(dialog).getByLabelText(/^Buscar estudiante/), 'Bru');
    await userEvent.click(await within(dialog).findByRole('radio', { name: /Bruno Díaz/ }));
    expect(calls.some((c) => c.url.includes('/participants?') && c.url.includes('role=student') && c.url.includes('query=Bru'))).toBe(true);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar excepción' }));
    expect(await within(dialog).findByText('Indica al menos una fecha, el tiempo o los intentos.')).toBeInTheDocument();

    fireEvent.change(within(dialog).getByLabelText(/^Cierra/), { target: { value: '2030-05-25T10:00' } });
    await userEvent.type(within(dialog).getByLabelText(/^Intentos permitidos/), '2');
    await expectNoA11yViolations(dialog);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar excepción' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(calls).toContainEqual({ method: 'PUT', url: `${BASE}/u2`, body: { closeAt: toIsoOrNull('2030-05-25T10:00'), maxAttempts: 2 } });
    expect(add).toHaveFocus();
  });

  it('edita una excepción partiendo de sus valores; el 422 de fechas se marca en el cierre', async () => {
    const calls = api([ana], () => problem(422, { code: 'VALIDATION', errors: [{ field: 'closeAt', reason: 'beforeOpen' }] }));
    render(<QuizOverrides courseId="c1" quiz={quiz()} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Editar la excepción de Ana Pérez' }));
    const dialog = await screen.findByRole('dialog', { name: 'Excepción de Ana Pérez' });
    expect(within(dialog).getByLabelText(/^Límite de tiempo/)).toHaveValue(60);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar excepción' }));
    await waitFor(() => expect(within(dialog).getByLabelText(/^Cierra/)).toBeInvalid());
    expect(within(dialog).getByLabelText(/^Cierra/)).toHaveAccessibleDescription(/El cierre debe ser posterior a la apertura/);
    expect(calls.find((c) => c.method === 'PUT')).toMatchObject({ url: `${BASE}/u1`, body: { closeAt: '2030-05-20T15:00:00.000Z', timeLimitMinutes: 60 } });
  });

  it('quita una excepción tras confirmar', async () => {
    const calls = api([ana]);
    render(<QuizOverrides courseId="c1" quiz={quiz()} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Quitar la excepción de Ana Pérez' }));
    const confirm = await screen.findByRole('alertdialog', { name: '¿Quitar la excepción de Ana Pérez?' });
    await userEvent.click(within(confirm).getByRole('button', { name: 'Quitar' }));
    await waitFor(() => expect(calls).toContainEqual({ method: 'DELETE', url: `${BASE}/u1`, body: undefined }));
    expect(await screen.findByText('Excepción quitada.')).toBeInTheDocument();
  });

  it('en solo lectura no ofrece cambios', async () => {
    api([ana]);
    render(<QuizOverrides courseId="c1" quiz={quiz({ readOnly: true })} />);
    expect(await screen.findByText('Ana Pérez')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Añadir excepción' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Editar la excepción de Ana Pérez' })).toBeNull();
  });
});
