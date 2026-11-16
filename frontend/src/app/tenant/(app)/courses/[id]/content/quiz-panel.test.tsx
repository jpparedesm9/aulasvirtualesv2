import { useRouter } from 'next/navigation';
import type { QuizMe } from '@/lib/quiz/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { mockFetch, problem } from '../questions/fixtures';
import { me, quiz, quizItem, structure } from './quiz-fixtures';
import { QuizPanel } from './quiz-panel';

const BASE = '/bff/tenant/courses/c1/quizzes/z1';
const attemptHref = (id: string) => `/courses/c1/quizzes/z1/attempt/${id}`;

function student(view: QuizMe, start: (body: unknown) => Response = () => Response.json({ attemptId: 'at1' }, { status: 201 })) {
  return mockFetch((method, url, body) => {
    if (method === 'GET' && url === `${BASE}/me`) return Response.json(view);
    if (method === 'POST' && url === `${BASE}/attempts`) return start(body);
    return undefined;
  });
}
const renderStudent = () => render(<QuizPanel courseId="c1" item={quizItem} />);
const startButton = () => screen.getByRole('button', { name: 'Comenzar' });

describe('QuizPanel: estudiante', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('sin abrir: dice cuándo abre y no deja empezar', async () => {
    student(me({ window: 'NOT_OPEN', opensAt: '2030-05-10T15:00:00Z' }));
    renderStudent();
    expect(await screen.findByText('Aún no está abierto')).toBeInTheDocument();
    expect(screen.getByText(/Abre el 10 de mayo de 2030/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Comenzar' })).toBeNull();
  });

  it('abierto: muestra fechas, tiempo, intentos y método, y «Comenzar» lleva al intento', async () => {
    const calls = student(me({ closesAt: '2030-05-20T15:00:00Z', attemptsAllowed: 2, gradeMethod: 'AVERAGE' }));
    const { container } = renderStudent();
    expect(await screen.findByText('Abierto')).toBeInTheDocument();
    expect(screen.getByText(/Puedes rendirlo hasta el 20 de mayo de 2030/)).toBeInTheDocument();
    const details = screen.getByRole('list', { name: 'Datos del cuestionario' });
    expect(within(details).getByText('0 de 2 usados')).toBeInTheDocument();
    expect(within(details).getByText('El promedio')).toBeInTheDocument();
    expect(within(details).getByText('Sin límite')).toBeInTheDocument();
    await expectNoA11yViolations(container);
    await userEvent.click(startButton());
    await waitFor(() => expect(useRouter().push).toHaveBeenCalledWith(attemptHref('at1')));
    expect(calls.find((c) => c.method === 'POST')!.body).toEqual({});
  });

  it('en curso: «Continuar» lleva al intento abierto sin volver a empezar', async () => {
    const calls = student(me({ attemptsUsed: 1, inProgressAttemptId: 'at9', timeLimitMinutes: 30, attempts: [{ id: 'at9', number: 1, state: 'IN_PROGRESS', startedAt: '2030-05-10T15:00:00Z' }] }));
    renderStudent();
    expect(await screen.findByText('Tienes un intento en curso')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Continuar' })).toHaveAttribute('href', attemptHref('at9'));
    expect(screen.queryByRole('button', { name: 'Comenzar' })).toBeNull();
    expect(calls.some((c) => c.method === 'POST')).toBe(false);
  });

  it('sin intentos: lo dice, muestra la nota y enlaza a la revisión de cada intento', async () => {
    student(me({ attemptsUsed: 1, attemptsAllowed: 1, bestGrade: 8.5, attempts: [{ id: 'at1', number: 1, state: 'GRADED', startedAt: '2030-05-10T15:00:00Z', submittedAt: '2030-05-10T15:20:00Z', grade: 8.5 }] }));
    const { container } = renderStudent();
    expect(await screen.findByText('Ya usaste todos tus intentos')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Comenzar' })).toBeNull();
    expect(within(screen.getByRole('list', { name: 'Datos del cuestionario' })).getByText('8,5 de 10')).toBeInTheDocument();
    const attempts = screen.getByRole('list', { name: 'Tus intentos' });
    expect(within(attempts).getByText('Calificado')).toBeInTheDocument();
    expect(within(attempts).getByRole('link', { name: 'Ver la revisión del intento 1' })).toHaveAttribute('href', attemptHref('at1'));
    await expectNoA11yViolations(container);
  });

  it('cerrado: lo dice y no deja empezar', async () => {
    student(me({ window: 'CLOSED', closesAt: '2030-05-01T15:00:00Z' }));
    renderStudent();
    expect(await screen.findByText('Cerrado')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Comenzar' })).toBeNull();
  });

  it('con límite de tiempo pide confirmación: «El tiempo corre aunque cierres la ventana»', async () => {
    const calls = student(me({ timeLimitMinutes: 30 }));
    renderStudent();
    await userEvent.click(await screen.findByRole('button', { name: 'Comenzar' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Tienes 30 minutos' });
    expect(dialog).toHaveTextContent('El tiempo corre aunque cierres la ventana');
    await expectNoA11yViolations(dialog);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(startButton()).toHaveFocus();
    expect(calls.some((c) => c.method === 'POST')).toBe(false);

    await userEvent.click(startButton());
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Comenzar ahora' }));
    await waitFor(() => expect(useRouter().push).toHaveBeenCalledWith(attemptHref('at1')));
  });

  it('con clave: la pide, la envía y explica si no es correcta', async () => {
    const calls = student(me({ passwordRequired: true }), (body) => ((body as { password?: string }).password === 'tigre'
      ? Response.json({ attemptId: 'at2' }, { status: 201 }) : problem(403, { code: 'QUIZ_PASSWORD' })));
    renderStudent();
    const password = await screen.findByLabelText(/^Clave de acceso/);
    await userEvent.click(startButton());
    expect(password).toBeInvalid();
    expect(password).toHaveFocus();
    expect(password).toHaveAccessibleDescription(/Escribe la clave de acceso/);
    expect(calls.some((c) => c.method === 'POST')).toBe(false);

    await userEvent.type(password, 'leon');
    await userEvent.click(startButton());
    await waitFor(() => expect(password).toHaveAccessibleDescription(/La clave de acceso no es correcta/));
    expect(password).toHaveFocus();

    await userEvent.clear(password);
    await userEvent.type(password, 'tigre');
    await userEvent.click(startButton());
    await waitFor(() => expect(useRouter().push).toHaveBeenCalledWith(attemptHref('at2')));
    expect(calls.filter((c) => c.method === 'POST').map((c) => c.body)).toEqual([{ password: 'leon' }, { password: 'tigre' }]);
  });

  it('con clave y límite de tiempo, una clave incorrecta deja el foco en la clave al cerrarse el aviso', async () => {
    student(me({ passwordRequired: true, timeLimitMinutes: 20 }), () => problem(403, { code: 'QUIZ_PASSWORD' }));
    renderStudent();
    const password = await screen.findByLabelText(/^Clave de acceso/);
    await userEvent.type(password, 'leon');
    await userEvent.click(startButton());
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Comenzar ahora' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    await waitFor(() => expect(password).toHaveFocus());
    expect(password).toHaveAccessibleDescription(/La clave de acceso no es correcta/);
  });

  it('demasiadas claves equivocadas: 429 con la espera del cuerpo, sin marcar la clave como incorrecta', async () => {
    student(me({ passwordRequired: true }), () => problem(429, { code: 'RATE_LIMITED', retryAfterSeconds: 42 }));
    renderStudent();
    const password = await screen.findByLabelText(/^Clave de acceso/);
    await userEvent.type(password, 'tigre');
    await userEvent.click(startButton());
    expect(await screen.findByRole('alert')).toHaveTextContent('Demasiados intentos; espera 42 segundos y vuelve a intentarlo.');
    expect(password).not.toBeInvalid();
  });

  it('el techo por IP (solo la cabecera Retry-After) también dice cuánto esperar; sin ella, «un minuto»', async () => {
    let retryAfter: string | null = '60';
    student(me(), () => new Response(JSON.stringify({ status: 429, code: 'RATE_LIMITED' }),
      { status: 429, headers: { 'content-type': 'application/problem+json', ...(retryAfter ? { 'retry-after': retryAfter } : {}) } }));
    renderStudent();
    await userEvent.click(await screen.findByRole('button', { name: 'Comenzar' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Demasiados intentos; espera 60 segundos y vuelve a intentarlo.');
    retryAfter = null;
    await userEvent.click(startButton());
    await waitFor(() => expect(screen.getByRole('alert')).toHaveTextContent('Demasiados intentos; espera un minuto y vuelve a intentarlo.'));
  });

  it('un 403 al empezar habla del cuestionario, no del banco', async () => {
    student(me(), () => problem(403, { code: 'FORBIDDEN' }));
    renderStudent();
    await userEvent.click(await screen.findByRole('button', { name: 'Comenzar' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('No tienes permiso para hacer esto en el cuestionario.');
  });

  it('si ya no quedan intentos al empezar, lo explica y relee la vista', async () => {
    const calls = student(me(), () => problem(409, { code: 'QUIZ_NO_ATTEMPTS_LEFT' }));
    renderStudent();
    await userEvent.click(await screen.findByRole('button', { name: 'Comenzar' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('No te quedan intentos en este cuestionario.');
    await waitFor(() => expect(calls.filter((c) => c.url === `${BASE}/me`).length).toBeGreaterThan(1));
  });
});

describe('QuizPanel: personal', () => {
  beforeEach(() => vi.restoreAllMocks());

  const staff = () => mockFetch((method, url) => {
    if (method === 'GET' && url === BASE) return Response.json(quiz());
    if (method === 'GET' && url === `${BASE}/structure`) return Response.json(structure());
    if (method === 'GET' && url === `${BASE}/overrides`) return Response.json([]);
    if (method === 'GET' && url === `${BASE}/results/attempts`) return Response.json({ items: [], nextCursor: null });
    if (method === 'GET' && url === `${BASE}/results/stats`) return Response.json([]);
    if (method === 'GET' && url === '/bff/tenant/courses/c1/groups') return Response.json([]);
    if (method === 'POST' && url === `${BASE}/preview`) return Response.json({ attemptId: 'pv1' }, { status: 201 });
    if (method === 'GET' && url === `${BASE}/me`) return problem(403, { code: 'FORBIDDEN' });
    return undefined;
  });

  it('tres pestañas: «Configuración», «Preguntas» y «Resultados», y «Vista previa» lleva al intento', async () => {
    const calls = staff();
    const { container } = render(<QuizPanel courseId="c1" item={quizItem} canEdit />);
    expect(await screen.findByRole('tab', { name: 'Configuración', selected: true })).toBeInTheDocument();
    expect(screen.getByLabelText(/^Título/)).toHaveValue('Prueba 1');
    await expectNoA11yViolations(container);

    await userEvent.click(screen.getByRole('tab', { name: 'Preguntas' }));
    expect(await screen.findByText(/Aún no hay preguntas/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('tab', { name: 'Resultados' }));
    expect(await screen.findByText('Aún no hay intentos.')).toBeInTheDocument();
    expect(await screen.findByText('Aún no hay respuestas enviadas.')).toBeInTheDocument();
    expect(await screen.findByRole('heading', { name: 'Excepciones por estudiante' })).toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: 'Vista previa' }));
    await waitFor(() => expect(useRouter().push).toHaveBeenCalledWith(attemptHref('pv1')));
    // Quien edita no pide la vista del estudiante.
    expect(calls.some((c) => c.url === `${BASE}/me`)).toBe(false);
  });

  it('un intento real propio en curso bloquea la vista previa: el aviso ofrece abrirlo para enviarlo', async () => {
    mockFetch((method, url) => {
      if (method === 'GET' && url === BASE) return Response.json(quiz());
      if (method === 'POST' && url === `${BASE}/preview`) return problem(409, { code: 'CONFLICT', attemptId: 'real1' });
      if (method === 'GET' && url === `${BASE}/me`) return problem(403, { code: 'FORBIDDEN' });
      return undefined;
    });
    render(<QuizPanel courseId="c1" item={quizItem} canEdit />);
    await userEvent.click(await screen.findByRole('button', { name: 'Vista previa' }));
    expect(await screen.findByText(/ábrelo y envíalo antes de usar la vista previa/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Abrir mi intento' }));
    expect(useRouter().push).toHaveBeenCalledWith(attemptHref('real1'));
  });

  it('un 409 sin intento identificado (respuesta antigua) avisa sin el botón', async () => {
    mockFetch((method, url) => {
      if (method === 'GET' && url === BASE) return Response.json(quiz());
      if (method === 'POST' && url === `${BASE}/preview`) return problem(409, { code: 'CONFLICT' });
      if (method === 'GET' && url === `${BASE}/me`) return problem(403, { code: 'FORBIDDEN' });
      return undefined;
    });
    render(<QuizPanel courseId="c1" item={quizItem} canEdit />);
    await userEvent.click(await screen.findByRole('button', { name: 'Vista previa' }));
    expect(await screen.findByText(/ábrelo y envíalo/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Abrir mi intento' })).toBeNull();
  });

  it('sin acceso ni como estudiante ni como personal: un aviso simple, sin «Reintentar»', async () => {
    mockFetch((method, url) => {
      if (url === `${BASE}/me`) return problem(403, { code: 'FORBIDDEN' });
      if (url === BASE) return problem(404, { code: 'NOT_FOUND' });
      return undefined;
    });
    render(<QuizPanel courseId="c1" item={quizItem} />);
    expect(await screen.findByText('No tienes acceso a este cuestionario.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Reintentar' })).toBeNull();
    expect(screen.queryByRole('tab')).toBeNull();
  });

  it('quien solo califica (sin editar el curso) ve el panel del personal', async () => {
    mockFetch((method, url) => {
      if (url === `${BASE}/me`) return problem(403, { code: 'FORBIDDEN' });
      if (url === BASE) return Response.json(quiz({ canEdit: false }));
      return undefined;
    });
    render(<QuizPanel courseId="c1" item={quizItem} />);
    expect(await screen.findByRole('tab', { name: 'Resultados' })).toBeInTheDocument();
    expect(screen.getByLabelText(/^Título/)).toBeDisabled();
  });
});
