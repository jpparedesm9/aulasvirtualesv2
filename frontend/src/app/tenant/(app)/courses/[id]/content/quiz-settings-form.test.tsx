import { toIsoOrNull } from '@/lib/utils/datetime';
import { expectNoA11yViolations } from '@/test/a11y';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { mockFetch, problem } from '../questions/fixtures';
import { quiz } from './quiz-fixtures';
import { QuizSettingsForm } from './quiz-settings-form';

const api = (write: () => Response = () => Response.json(quiz())) => mockFetch((method) => (method === 'PATCH' ? write() : undefined));
const save = () => userEvent.click(screen.getByRole('button', { name: 'Guardar configuración' }));
const onlyAfterClose = () => screen.getByRole('checkbox', { name: 'Nota solo después del cierre' });

describe('QuizSettingsForm', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('parte de la configuración y guarda toda la configuración con PATCH', async () => {
    const calls = api();
    const { container } = render(<QuizSettingsForm courseId="c1" quiz={quiz()} />);
    expect(screen.getByLabelText(/^Título/)).toHaveValue('Prueba 1');
    expect(screen.getByLabelText(/^Nota máxima/)).toHaveValue('10');
    await expectNoA11yViolations(container);

    await userEvent.clear(screen.getByLabelText(/^Límite de tiempo/));
    await userEvent.type(screen.getByLabelText(/^Límite de tiempo/), '45');
    await userEvent.click(screen.getByRole('combobox', { name: 'Intentos permitidos' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Ilimitados' }));
    await userEvent.click(screen.getByRole('combobox', { name: 'Nota con varios intentos' }));
    await userEvent.click(await screen.findByRole('option', { name: 'El promedio' }));
    await userEvent.clear(screen.getByLabelText(/^Nota máxima/));
    await userEvent.type(screen.getByLabelText(/^Nota máxima/), '20,5');
    await userEvent.type(screen.getByLabelText(/^Clave de acceso/), ' tigre ');
    await userEvent.click(screen.getByRole('checkbox', { name: 'El orden de las preguntas' }));
    await userEvent.click(within(screen.getByRole('group', { name: /^Al terminar el intento/ })).getByRole('checkbox', { name: 'Qué respondió bien o mal' }));
    await save();
    await waitFor(() => expect(calls.some((c) => c.method === 'PATCH')).toBe(true));
    const patch = calls.find((c) => c.method === 'PATCH')!;
    expect(patch.url).toBe('/bff/tenant/courses/c1/quizzes/z1');
    expect(patch.body).toEqual({
      title: 'Prueba 1', openAt: null, closeAt: null, timeLimitMinutes: 45, maxAttempts: null, gradeMethod: 'AVERAGE', maxPoints: 20.5, password: 'tigre',
      shuffleQuestions: true, shuffleOptions: false, paging: 'ALL',
      review: { afterAttempt: { marks: true, correctness: true, rightAnswer: false, feedback: false }, afterClose: { marks: true, correctness: true, rightAnswer: true, feedback: true } },
    });
    expect(await screen.findByText('Configuración guardada.')).toBeInTheDocument();
  });

  it('«Nota solo después del cierre» queda desactivada sin fecha de cierre y lo explica', async () => {
    const calls = api();
    render(<QuizSettingsForm courseId="c1" quiz={quiz()} />);
    expect(onlyAfterClose()).toBeDisabled();
    expect(onlyAfterClose()).toHaveAccessibleDescription(/Necesita una fecha de cierre/);

    fireEvent.change(screen.getByLabelText(/^Cierra/), { target: { value: '2030-05-10T10:00' } });
    expect(onlyAfterClose()).toBeEnabled();
    await userEvent.click(onlyAfterClose());
    expect(onlyAfterClose()).toHaveAccessibleDescription(/la ve al cerrar el cuestionario/);
    await save();
    await waitFor(() => expect(calls.some((c) => c.method === 'PATCH')).toBe(true));
    expect(calls.find((c) => c.method === 'PATCH')!.body).toMatchObject({
      closeAt: toIsoOrNull('2030-05-10T10:00'), review: { afterAttempt: { marks: false }, afterClose: { marks: true } },
    });
  });

  it('marcada y sin fecha de cierre, no guarda y explica por qué junto a la casilla', async () => {
    const calls = api();
    render(<QuizSettingsForm courseId="c1" quiz={quiz({ closeAt: '2030-05-10T15:00:00Z', review: { ...quiz().review, afterAttempt: { ...quiz().review.afterAttempt, marks: false } } })} />);
    expect(onlyAfterClose()).toBeChecked();
    fireEvent.change(screen.getByLabelText(/^Cierra/), { target: { value: '' } });
    // Sigue activa mientras está marcada: si no, no se podría desmarcar.
    expect(onlyAfterClose()).toBeEnabled();
    await save();
    await waitFor(() => expect(onlyAfterClose()).toHaveFocus());
    expect(onlyAfterClose()).toBeInvalid();
    expect(onlyAfterClose()).toHaveAccessibleDescription(/necesita una fecha de cierre/);
    expect(calls.some((c) => c.method === 'PATCH')).toBe(false);
  });

  it('el 422 review=needsCloseDate del servidor se muestra en la casilla', async () => {
    api(() => problem(422, { code: 'VALIDATION', errors: [{ field: 'review', reason: 'needsCloseDate' }] }));
    render(<QuizSettingsForm courseId="c1" quiz={quiz({ closeAt: '2030-05-10T15:00:00Z' })} />);
    await userEvent.click(onlyAfterClose());
    await save();
    await waitFor(() => expect(onlyAfterClose()).toBeInvalid());
    expect(onlyAfterClose()).toHaveAccessibleDescription(/necesita una fecha de cierre/);
  });

  it('las fechas invertidas: el cierre antes de la apertura se marca y no se envía', async () => {
    const calls = api();
    render(<QuizSettingsForm courseId="c1" quiz={quiz()} />);
    fireEvent.change(screen.getByLabelText(/^Abre/), { target: { value: '2030-05-12T10:00' } });
    fireEvent.change(screen.getByLabelText(/^Cierra/), { target: { value: '2030-05-10T10:00' } });
    await save();
    await waitFor(() => expect(screen.getByLabelText(/^Cierra/)).toHaveFocus());
    expect(screen.getByLabelText(/^Cierra/)).toBeInvalid();
    expect(screen.getByLabelText(/^Cierra/)).toHaveAccessibleDescription(/El cierre debe ser posterior a la apertura/);
    expect(screen.getByLabelText(/^Abre/)).not.toBeInvalid();
    expect(calls.some((c) => c.method === 'PATCH')).toBe(false);
  });

  it('el 422 closeAt=beforeOpen del servidor (p. ej. con una excepción) marca el cierre', async () => {
    api(() => problem(422, { code: 'VALIDATION', errors: [{ field: 'closeAt', reason: 'beforeOpen' }] }));
    render(<QuizSettingsForm courseId="c1" quiz={quiz()} />);
    await save();
    await waitFor(() => expect(screen.getByLabelText(/^Cierra/)).toBeInvalid());
    expect(screen.getByLabelText(/^Cierra/)).toHaveAccessibleDescription(/El cierre debe ser posterior a la apertura/);
  });

  it('valida el tiempo, la nota máxima y el título', async () => {
    const calls = api();
    render(<QuizSettingsForm courseId="c1" quiz={quiz()} />);
    await userEvent.clear(screen.getByLabelText(/^Título/));
    await userEvent.type(screen.getByLabelText(/^Límite de tiempo/), '601');
    await userEvent.clear(screen.getByLabelText(/^Nota máxima/));
    await userEvent.type(screen.getByLabelText(/^Nota máxima/), '1000.001');
    await save();
    expect(await screen.findByText('Entre 1 y 255 caracteres.')).toBeInTheDocument();
    expect(screen.getByText('Un número entero de 1 a 600, o vacío.')).toBeInTheDocument();
    expect(screen.getByText('Mayor que 0 y hasta 1000, con 2 decimales como máximo.')).toBeInTheDocument();
    expect(screen.getByLabelText(/^Título/)).toHaveFocus();
    expect(calls.some((c) => c.method === 'PATCH')).toBe(false);
  });

  it('sin permiso de edición todo queda en solo lectura', () => {
    render(<QuizSettingsForm courseId="c1" quiz={quiz({ canEdit: false })} />);
    expect(screen.getByLabelText(/^Título/)).toBeDisabled();
    expect(screen.queryByRole('button', { name: 'Guardar configuración' })).toBeNull();
  });
});
