import type { AttemptDto } from '@/lib/quiz/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { act, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { mockFetch, problem } from '../../../../questions/fixtures';
import { AttemptView } from './attempt-view';
import { attempt, q, SERVER_NOW, shortAnswer, trueFalse } from './fixtures';

const BASE = '/bff/tenant/courses/c1/quizzes/z1/attempts/at1';
const NOTHING = { marks: false, correctness: false, rightAnswer: false, feedback: false };

/** Tres preguntas en dos páginas. */
const threeQuestions = (over: Partial<AttemptDto> = {}) => attempt({
  pages: [[1, 2], [3]],
  questions: [q(), trueFalse({ position: 2 }), shortAnswer({ position: 3, page: 1 })],
  ...over,
});
const reviewOf = (a: AttemptDto, over: Partial<AttemptDto> = {}): AttemptDto => ({ ...a, state: 'GRADED', submittedAt: SERVER_NOW, review: NOTHING, ...over });

type Reply = (method: string, url: string, body: unknown) => Response | Promise<Response> | undefined;
/** `fetch` que falla como sin conexión. */
const offline = () => Promise.reject(new TypeError('Failed to fetch'));

function backend(view: AttemptDto, reply: Reply = () => undefined) {
  const views = [view];
  const calls = mockFetch((method, url, body) => {
    const custom = reply(method, url, body);
    // `mockFetch` devuelve lo que diga el manejador dentro de una función `async`: una promesa rechazada simula la red caída.
    if (custom) return custom as Response;
    if (method === 'GET' && url === BASE) return Response.json(views.at(-1));
    if (method === 'PUT') return new Response(null, { status: 204 });
    if (method === 'POST' && url === `${BASE}/submit`) return Response.json(reviewOf(view));
    return undefined;
  });
  return { calls, nextGet: (v: AttemptDto) => views.push(v) };
}

let user: ReturnType<typeof userEvent.setup>;
beforeEach(() => {
  vi.restoreAllMocks();
  vi.useFakeTimers({ shouldAdvanceTime: true });
  vi.setSystemTime(new Date(SERVER_NOW));
  user = userEvent.setup({ advanceTimers: vi.advanceTimersByTime });
  localStorage.clear();
});
afterEach(() => vi.useRealTimers());

const renderView = () => render(<AttemptView courseId="c1" itemId="z1" attemptId="at1" />);
const wait = (ms: number) => act(() => vi.advanceTimersByTimeAsync(ms));
const nav = () => screen.getByRole('navigation', { name: 'Preguntas del intento' });

describe('AttemptView', () => {
  it('muestra la página actual, pasa de página con «Siguiente» y «Anterior» y lleva el foco a la primera pregunta', async () => {
    backend(threeQuestions());
    const { container } = renderView();
    expect(await screen.findByRole('heading', { level: 1, name: 'Intento 1' })).toBeInTheDocument();
    expect(screen.getByText('Página 1 de 2')).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Pregunta 1' })).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Pregunta 2' })).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Pregunta 3' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Anterior' })).toBeNull();
    await user.click(screen.getByRole('button', { name: 'Siguiente' }));
    expect(screen.getByRole('heading', { name: 'Pregunta 3' })).toHaveFocus();
    expect(screen.getByText('Página 2 de 2')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Siguiente' })).toBeNull();
    await user.click(screen.getByRole('button', { name: 'Anterior' }));
    expect(screen.getByRole('heading', { name: 'Pregunta 1' })).toHaveFocus();
    // El panel lleva a cualquier pregunta: cambia de página y enfoca la pregunta.
    await user.click(within(nav()).getByRole('button', { name: /^Pregunta 3/ }));
    expect(screen.getByRole('heading', { name: 'Pregunta 3' })).toHaveFocus();
    vi.useRealTimers();
    await expectNoA11yViolations(container);
  });

  it('el panel dice con texto (no solo con color) qué está respondido, sin responder y marcado; marcar avisa al servidor', async () => {
    const { calls } = backend(threeQuestions({ questions: [q({ response: { type: 'chosen', optionIds: ['o1'] }, seq: 1 }), trueFalse({ position: 2 }), shortAnswer({ position: 3, page: 1 })] }));
    renderView();
    await screen.findByRole('heading', { level: 1, name: 'Intento 1' });
    expect(within(nav()).getByRole('button', { name: 'Pregunta 1: respondida' })).toBeInTheDocument();
    expect(within(nav()).getByRole('button', { name: 'Pregunta 2: sin responder' })).toBeInTheDocument();
    const flag = within(screen.getByRole('region', { name: 'Pregunta 2' })).getByRole('button', { name: 'Marcar para revisar' });
    expect(flag).toHaveAttribute('aria-pressed', 'false');
    await user.click(flag);
    expect(flag).toHaveAttribute('aria-pressed', 'true');
    expect(within(nav()).getByRole('button', { name: 'Pregunta 2: sin responder, marcada' })).toBeInTheDocument();
    await waitFor(() => expect(calls).toContainEqual({ method: 'PUT', url: `${BASE}/flags/2`, body: { flagged: true } }));
  });

  it('responder guarda solo tras 800 ms con el seq siguiente; «Terminar intento» resume lo que falta, guarda y envía', async () => {
    const { calls } = backend(threeQuestions());
    renderView();
    await user.click(await screen.findByRole('radio', { name: 'Quito' }));
    expect(calls.filter((c) => c.method === 'PUT')).toEqual([]);
    expect(screen.getByText('Guardando…')).toBeInTheDocument();
    await wait(800);
    expect(calls).toContainEqual({ method: 'PUT', url: `${BASE}/answers/1`, body: { response: { type: 'chosen', optionIds: ['o1'] }, seq: 1 } });
    expect(await screen.findByText('Guardado')).toBeInTheDocument();
    await user.click(screen.getByRole('radio', { name: 'Verdadero' }));
    await user.click(screen.getAllByRole('button', { name: 'Terminar intento' })[0]!);
    const dialog = await screen.findByRole('alertdialog', { name: '¿Terminar el intento?' });
    expect(dialog).toHaveTextContent('Respondiste 2 de 3 preguntas.');
    expect(dialog).toHaveTextContent('Sin responder: pregunta 3.');
    await user.click(within(dialog).getByRole('button', { name: 'Enviar y terminar' }));
    const heading = await screen.findByRole('heading', { level: 1, name: 'Revisión del intento 1' });
    await waitFor(() => expect(heading).toHaveFocus());
    expect(screen.getByText('Enviaste el intento.')).toBeInTheDocument();
    // La respuesta pendiente sale antes del envío.
    const order = calls.filter((c) => c.method !== 'GET').map((c) => `${c.method} ${c.url.replace(BASE, '')}`);
    expect(order).toEqual(['PUT /answers/1', 'PUT /answers/2', 'POST /submit']);
  });

  it('sin conexión avisa «Sin guardar», lo deja en el navegador y lo reenvía al volver la conexión', async () => {
    let online = false;
    backend(threeQuestions(), (method) => (method === 'PUT' && !online ? offline() : undefined));
    renderView();
    await user.click(await screen.findByRole('radio', { name: 'Guayaquil' }));
    await wait(800);
    expect(await screen.findByText('Sin guardar')).toBeInTheDocument();
    expect(JSON.parse(localStorage.getItem('quiz:at1:1')!)).toMatchObject({ response: { type: 'chosen', optionIds: ['o2'] } });
    // «Terminar» avisa de lo que no se guardó.
    await user.click(screen.getAllByRole('button', { name: 'Terminar intento' })[0]!);
    expect(await screen.findByRole('alertdialog')).toHaveTextContent('Hay respuestas sin guardar');
    await user.click(screen.getByRole('button', { name: 'Cancelar' }));
    online = true;
    act(() => { window.dispatchEvent(new Event('online')); });
    // Si justo había un reintento en vuelo (aún sin red), sale el siguiente de la espera creciente.
    await wait(2_000);
    expect(await screen.findByText('Guardado')).toBeInTheDocument();
    expect(localStorage.getItem('quiz:at1:1')).toBeNull();
  });

  it('otra ventana guardó una respuesta más nueva: carga la del servidor y lo avisa (Review Focus 1)', async () => {
    backend(threeQuestions(), (method, url) => (method === 'PUT' && url.endsWith('/answers/1')
      ? problem(409, { code: 'QUIZ_STALE_ANSWER', response: { type: 'chosen', optionIds: ['o3'] }, seq: 7 }) : undefined));
    renderView();
    await user.click(await screen.findByRole('radio', { name: 'Quito' }));
    await wait(800);
    const one = screen.getByRole('region', { name: 'Pregunta 1' });
    expect(await within(one).findByText('Esta respuesta cambió en otra ventana: se cargó la última versión.')).toBeInTheDocument();
    expect(within(one).getByRole('radio', { name: 'Cuenca' })).toBeChecked();
    expect(within(one).getByRole('radio', { name: 'Quito' })).not.toBeChecked();
  });

  it('al acabarse el tiempo envía solo y explica que se envió con lo guardado', async () => {
    const view = threeQuestions({ deadlineAt: new Date(Date.parse(SERVER_NOW) + 5_000).toISOString() });
    const { calls } = backend(view);
    renderView();
    expect(await screen.findByRole('timer')).toHaveTextContent('00:05');
    await wait(5_000);
    expect(await screen.findByRole('heading', { level: 1, name: 'Revisión del intento 1' })).toBeInTheDocument();
    expect(screen.getByText('Se acabó el tiempo: el intento se envió con lo que estaba guardado.')).toBeInTheDocument();
    expect(calls.filter((c) => c.method === 'POST')).toHaveLength(1);
  });

  it('venció sin conexión: al volver, el servidor rechaza lo encolado, se descarta y se muestra la revisión (Review Focus 3)', async () => {
    let online = false;
    const view = threeQuestions();
    const { nextGet } = backend(view, (method) => {
      if (method !== 'PUT') return undefined;
      return online ? problem(409, { code: 'QUIZ_ATTEMPT_CLOSED' }) : offline();
    });
    renderView();
    await user.click(await screen.findByRole('button', { name: 'Siguiente' }));
    await user.type(screen.getByRole('textbox', { name: 'Pregunta 3 Tu respuesta' }), 'Lima');
    await wait(800);
    expect(await screen.findByText('Sin guardar')).toBeInTheDocument();
    nextGet(reviewOf(view));
    online = true;
    act(() => { window.dispatchEvent(new Event('online')); });
    await wait(2_000);
    expect(await screen.findByRole('heading', { level: 1, name: 'Revisión del intento 1' })).toBeInTheDocument();
    expect(screen.getByText(/El intento ya se había enviado con lo que estaba guardado/)).toHaveTextContent('Las respuestas que no se llegaron a guardar se descartaron.');
    expect(localStorage.getItem('quiz:at1:3')).toBeNull();
  });

  it('al volver a la pantalla (p. ej. «Aula» y luego «Continuar») relee el intento: contador, respuestas y seq salen de la lectura nueva', async () => {
    const MIN = 60_000;
    const first = threeQuestions({ deadlineAt: new Date(Date.parse(SERVER_NOW) + 30 * MIN).toISOString(), questions: [q({ response: { type: 'chosen', optionIds: ['o1'] }, seq: 2 }), trueFalse({ position: 2 }), shortAnswer({ position: 3, page: 1 })] });
    const { calls, nextGet } = backend(first);
    const Host = ({ show }: { show: boolean }) => (show ? <AttemptView courseId="c1" itemId="z1" attemptId="at1" /> : null);
    const { rerender } = render(<Host show />);
    expect(await screen.findByRole('timer')).toHaveTextContent('30:00');
    rerender(<Host show={false} />);
    // Diez minutos después, y otra pestaña cambió la respuesta 1 (seq 5).
    vi.setSystemTime(Date.parse(SERVER_NOW) + 10 * MIN);
    nextGet({ ...first, serverNow: new Date(Date.parse(SERVER_NOW) + 10 * MIN).toISOString(), questions: [q({ response: { type: 'chosen', optionIds: ['o3'] }, seq: 5 }), trueFalse({ position: 2 }), shortAnswer({ position: 3, page: 1 })] });
    rerender(<Host show />);
    // Mientras llega la lectura nueva no se pinta la copia en caché.
    expect(screen.queryByRole('timer')).toBeNull();
    expect(await screen.findByRole('timer')).toHaveTextContent('20:00');
    expect(screen.getByRole('radio', { name: 'Cuenca' })).toBeChecked();
    expect(calls.filter((c) => c.method === 'GET')).toHaveLength(2);
    await user.click(screen.getByRole('radio', { name: 'Guayaquil' }));
    await wait(800);
    expect(calls.filter((c) => c.method === 'PUT').at(-1)).toEqual({ method: 'PUT', url: `${BASE}/answers/1`, body: { response: { type: 'chosen', optionIds: ['o2'] }, seq: 6 } });
    expect(screen.queryByText(/cambió en otra ventana/)).toBeNull();
  });

  it('al salir sin conexión, lo pendiente queda en el navegador y el autoguardado se apaga (sin reintentos huérfanos); la pantalla siguiente lo reenvía', async () => {
    let online = false;
    const { calls } = backend(threeQuestions(), (method) => (method === 'PUT' && !online ? offline() : undefined));
    const Host = ({ show }: { show: boolean }) => (show ? <AttemptView courseId="c1" itemId="z1" attemptId="at1" /> : null);
    const { rerender } = render(<Host show />);
    await user.click(await screen.findByRole('radio', { name: 'Guayaquil' }));
    rerender(<Host show={false} />);
    await wait(0);
    const puts = () => calls.filter((c) => c.method === 'PUT');
    expect(puts()).toHaveLength(1);
    await wait(60_000);
    expect(puts()).toHaveLength(1);
    expect(JSON.parse(localStorage.getItem('quiz:at1:1')!)).toMatchObject({ response: { type: 'chosen', optionIds: ['o2'] }, seq: 1 });
    online = true;
    rerender(<Host show />);
    expect(await screen.findByRole('radio', { name: 'Guayaquil' })).toBeChecked();
    expect(await screen.findByText('Guardado')).toBeInTheDocument();
    expect(puts().at(-1)!.body).toEqual({ response: { type: 'chosen', optionIds: ['o2'] }, seq: 1 });
    expect(localStorage.getItem('quiz:at1:1')).toBeNull();
  });

  it('al abrir un intento que ya no está en curso (lo envió el servidor sin nadie delante) borra sus respuestas del navegador', async () => {
    localStorage.setItem('quiz:at1:1', JSON.stringify({ response: { type: 'chosen', optionIds: ['o2'] }, seq: 1, at: Date.now() }));
    localStorage.setItem('quiz:otro:1', JSON.stringify({ response: null, at: Date.now() }));
    backend(reviewOf(threeQuestions()));
    renderView();
    expect(await screen.findByRole('heading', { level: 1, name: 'Revisión del intento 1' })).toBeInTheDocument();
    await waitFor(() => expect(localStorage.getItem('quiz:at1:1')).toBeNull());
    expect(localStorage.getItem('quiz:otro:1')).not.toBeNull();
  });

  it('al abrir la pantalla barre las respuestas guardadas hace más de 24 h (de cualquier intento) y no recupera las viejas', async () => {
    const old = Date.now() - 25 * 60 * 60 * 1000;
    localStorage.setItem('quiz:at1:1', JSON.stringify({ response: { type: 'chosen', optionIds: ['o2'] }, seq: 1, at: old }));
    localStorage.setItem('quiz:otro:1', JSON.stringify({ response: null, at: old }));
    localStorage.setItem('quiz:otro:2', JSON.stringify({ response: null, at: Date.now() }));
    backend(threeQuestions());
    renderView();
    expect(await screen.findByRole('radio', { name: 'Guayaquil' })).not.toBeChecked();
    expect(localStorage.getItem('quiz:at1:1')).toBeNull();
    expect(localStorage.getItem('quiz:otro:1')).toBeNull();
    expect(localStorage.getItem('quiz:otro:2')).not.toBeNull();
  });

  it('con la sesión caída avisa que vuelva a entrar y conserva la respuesta en el navegador', async () => {
    backend(threeQuestions(), (method) => (method === 'PUT' ? problem(403, { code: 'FORBIDDEN' }) : undefined));
    renderView();
    await user.click(await screen.findByRole('radio', { name: 'Quito' }));
    await wait(800);
    expect(await screen.findByText(/Tu sesión expiró: vuelve a entrar/, { selector: 'p:not([role])' })).toBeInTheDocument();
    expect(screen.getByText('Sin guardar')).toBeInTheDocument();
    expect(JSON.parse(localStorage.getItem('quiz:at1:1')!)).toMatchObject({ response: { type: 'chosen', optionIds: ['o1'] } });
  });

  it('si el envío al acabarse el tiempo falla en el servidor, lo vuelve a pedir y muestra la revisión', async () => {
    let fails = 1;
    const view = threeQuestions({ deadlineAt: new Date(Date.parse(SERVER_NOW) + 2_000).toISOString() });
    const { calls } = backend(view, (method, url) => (method === 'POST' && url.endsWith('/submit') && fails-- > 0 ? problem(503, { code: 'UNAVAILABLE' }) : undefined));
    renderView();
    await screen.findByRole('timer');
    await wait(2_000);
    expect(await screen.findByText(/no se pudo confirmar el envío/)).toBeInTheDocument();
    await wait(2_000);
    expect(await screen.findByRole('heading', { level: 1, name: 'Revisión del intento 1' })).toBeInTheDocument();
    expect(screen.getByText('Se acabó el tiempo: el intento se envió con lo que estaba guardado.')).toBeInTheDocument();
    expect(calls.filter((c) => c.method === 'POST')).toHaveLength(2);
  });

  it('un intento ya enviado (o vencido, que el servidor envía al leerlo) abre la revisión', async () => {
    backend(reviewOf(threeQuestions(), { deadlineAt: SERVER_NOW, submittedAt: SERVER_NOW }));
    renderView();
    expect(await screen.findByRole('heading', { level: 1, name: 'Revisión del intento 1' })).toBeInTheDocument();
    expect(screen.getByText('Se acabó el tiempo: el intento se envió con lo que estaba guardado.')).toBeInTheDocument();
  });

  it('la vista previa del personal lo dice', async () => {
    backend(threeQuestions({ preview: true }));
    renderView();
    expect(await screen.findByRole('heading', { level: 1, name: 'Vista previa del cuestionario' })).toBeInTheDocument();
  });

  it('si no se puede leer el intento, lo dice y deja reintentar', async () => {
    mockFetch(() => problem(404, { code: 'NOT_FOUND' }));
    renderView();
    expect(await screen.findByRole('alert')).toHaveTextContent('Este cuestionario ya no existe o no está disponible.');
    expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
  });
});
