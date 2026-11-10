import { expectNoA11yViolations } from '@/test/a11y';
import { DataSaverProvider } from '@/components/app/data-saver';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { event } from '@/app/tenant/(app)/courses/[id]/calendar/fixtures';
import { MeetRoom } from './meet-room';

const kit = vi.hoisted(() => ({ props: vi.fn() }));
// El kit pesa y necesita WebRTC: se sustituye por un doble que anota las props y ofrece un botón para disparar «salí de la sala».
vi.mock('./rtk-meeting', () => ({
  default: (props: { authToken: string; onLeft: () => void; onError: () => void }) => {
    kit.props(props);
    return (
      <div data-testid="rtk-meeting">
        <button type="button" onClick={props.onLeft}>salir-sala</button>
        <button type="button" onClick={props.onError}>fallo-sala</button>
      </div>
    );
  },
}));

const TOKEN = 'tok-secret-123';
const join = { token: TOKEN, role: 'PARTICIPANT', expiresAt: '2026-11-03T18:00:00Z', title: 'Clase en vivo' };
const problem = (status: number, code: string, extra: Record<string, unknown> = {}) =>
  new Response(JSON.stringify({ status, code, title: code, ...extra }), { status, headers: { 'content-type': 'application/problem+json' } });
const router = async () => (await import('next/navigation')).useRouter();

/** fetch-spy: el POST de entrar responde `onJoin()` (una respuesta por llamada); el GET del evento, el evento del curso `c1`. */
function backend(onJoin: () => Response, ev: ReturnType<typeof event> = event()) {
  return vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    if (url.endsWith('/meeting/join') && init?.method === 'POST') return onJoin();
    if (url === '/bff/tenant/events/e1') return Response.json(ev);
    return new Response('not found', { status: 404 });
  });
}
const joinCalls = (spy: ReturnType<typeof backend>) => spy.mock.calls.filter(([u]) => String(u).endsWith('/meeting/join'));

afterEach(() => { vi.restoreAllMocks(); vi.useRealTimers(); kit.props.mockClear(); });

describe('MeetRoom', () => {
  it('el primer Tab enfoca el enlace de salto y el main es su destino', async () => {
    backend(() => Response.json(join));
    render(<MeetRoom eventId="e1" />);
    await screen.findByTestId('rtk-meeting');
    await userEvent.tab();
    const skip = screen.getByRole('link', { name: 'Saltar al contenido' });
    expect(skip).toHaveFocus();
    expect(skip).toHaveAttribute('href', '#main');
    expect(screen.getByRole('main')).toHaveAttribute('id', 'main');
    expect(screen.getByRole('main')).toHaveAttribute('tabindex', '-1');
    await expectNoA11yViolations(document.body);
  });

  it('renders closed state with opening time on 409 MEETING_CLOSED', async () => {
    vi.useFakeTimers({ toFake: ['Date'], now: new Date('2026-11-03T14:00:00Z') });
    backend(() => problem(409, 'MEETING_CLOSED', { opensAt: '2026-11-03T15:00:00Z', closesAt: '2026-11-03T17:00:00Z' }));
    render(<MeetRoom eventId="e1" />);
    const heading = await screen.findByRole('heading', { name: 'La reunión se abre a las 15:00' });
    expect(heading).toHaveFocus();
    expect(screen.queryByTestId('rtk-meeting')).toBeNull();
    expect(screen.getByRole('link', { name: 'Volver' })).toBeInTheDocument();
  });

  it('says the meeting is over when MEETING_CLOSED arrives after closesAt', async () => {
    vi.useFakeTimers({ toFake: ['Date'], now: new Date('2026-11-03T18:00:00Z') });
    backend(() => problem(409, 'MEETING_CLOSED', { opensAt: '2026-11-03T15:00:00Z', closesAt: '2026-11-03T17:00:00Z' }));
    render(<MeetRoom eventId="e1" />);
    expect(await screen.findByRole('heading', { name: 'La reunión ya terminó' })).toBeInTheDocument();
  });

  it('initialises the room with the token and shows the recording notice', async () => {
    const spy = backend(() => Response.json(join));
    render(<MeetRoom eventId="e1" />);
    expect(await screen.findByTestId('rtk-meeting')).toBeInTheDocument();
    expect(kit.props).toHaveBeenCalledWith(expect.objectContaining({ authToken: TOKEN }));
    expect(screen.getByText('Esta reunión se graba')).toBeInTheDocument();
    expect(screen.getByRole('heading', { level: 1, name: 'Clase en vivo' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Volver' })).toBeInTheDocument();
    expect(joinCalls(spy)[0]![0]).toBe('/bff/tenant/events/e1/meeting/join');
  });

  it('does not request the token twice', async () => {
    const spy = backend(() => Response.json(join));
    const { rerender } = render(<MeetRoom eventId="e1" />);
    await screen.findByTestId('rtk-meeting');
    rerender(<MeetRoom eventId="e1" />);
    expect(joinCalls(spy)).toHaveLength(1);
  });

  it('shows loading with a status region while the token is requested', async () => {
    backend(() => Response.json(join));
    render(<MeetRoom eventId="e1" />);
    expect(screen.getByRole('status', { name: 'Entrando a la reunión…' })).toBeInTheDocument();
    await screen.findByTestId('rtk-meeting');
    expect(screen.queryByRole('status', { name: 'Entrando a la reunión…' })).toBeNull();
  });

  it.each([
    ['MEETING_NOT_AVAILABLE'], ['MEETINGS_NOT_ENABLED'], ['MEETINGS_NOT_CONFIGURED'],
  ])('shows not-available for 409 %s', async (code) => {
    backend(() => problem(409, code));
    render(<MeetRoom eventId="e1" />);
    expect(await screen.findByRole('heading', { name: 'Esta reunión no está disponible' })).toHaveFocus();
    expect(screen.getByRole('link', { name: 'Volver' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Reintentar' })).toBeNull();
  });

  it('shows forbidden for 403 and not-found for 404', async () => {
    backend(() => problem(403, 'FORBIDDEN'));
    const first = render(<MeetRoom eventId="e1" />);
    expect(await screen.findByRole('heading', { name: 'No tienes permiso para entrar a esta reunión' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Volver' })).toBeInTheDocument();
    first.unmount();
    vi.restoreAllMocks();
    backend(() => problem(404, 'NOT_FOUND'));
    render(<MeetRoom eventId="e1" />);
    expect(await screen.findByRole('heading', { name: 'No encontramos esta reunión' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Volver' })).toBeInTheDocument();
  });

  it('retry refetches after a provider error', async () => {
    const answers = [() => problem(502, 'MEETING_PROVIDER_ERROR'), () => Response.json(join)];
    const spy = backend(() => answers.shift()!());
    render(<MeetRoom eventId="e1" />);
    expect(await screen.findByRole('heading', { name: 'No pudimos conectar con el servicio de reuniones. Inténtalo de nuevo.' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Volver' })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
    expect(await screen.findByTestId('rtk-meeting')).toBeInTheDocument();
    expect(joinCalls(spy)).toHaveLength(2);
  });

  it('an unknown error (network) is a provider error with retry', async () => {
    vi.spyOn(globalThis, 'fetch').mockRejectedValue(new TypeError('network'));
    render(<MeetRoom eventId="e1" />);
    expect(await screen.findByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
  });

  it('a failure while starting the room shows the provider error with retry', async () => {
    backend(() => Response.json(join));
    render(<MeetRoom eventId="e1" />);
    await userEvent.click(await screen.findByRole('button', { name: 'fallo-sala' }));
    expect(await screen.findByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
    expect(screen.queryByTestId('rtk-meeting')).toBeNull();
  });

  it('leaving the room goes back to the course calendar', async () => {
    backend(() => Response.json(join), event({ courseId: 'c1' }));
    render(<MeetRoom eventId="e1" />);
    // el curso llega con el evento (su propia petición): se espera a que el enlace ya lo use
    await waitFor(() => expect(screen.getByRole('link', { name: 'Volver' })).toHaveAttribute('href', '/courses/c1?tab=calendar'));
    await userEvent.click(await screen.findByRole('button', { name: 'salir-sala' }));
    const r = await router();
    expect(r.push).toHaveBeenCalledWith('/courses/c1?tab=calendar');
    expect(r.push).toHaveBeenCalledTimes(1);
  });

  it('the Volver link points at the course calendar, or the institution calendar for institution events', async () => {
    backend(() => Response.json(join), event({ courseId: 'c1' }));
    const first = render(<MeetRoom eventId="e1" />);
    await screen.findByTestId('rtk-meeting');
    await waitFor(() => expect(screen.getByRole('link', { name: 'Volver' })).toHaveAttribute('href', '/courses/c1?tab=calendar'));
    first.unmount();
    vi.restoreAllMocks();
    backend(() => Response.json(join), event({ courseId: null, courseName: null }));
    render(<MeetRoom eventId="e1" />);
    await screen.findByTestId('rtk-meeting');
    expect(screen.getByRole('link', { name: 'Volver' })).toHaveAttribute('href', '/calendar');
  });

  it('leaving before the event is known falls back to the institution calendar', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      if (String(input).endsWith('/meeting/join')) return Response.json(join);
      return new Promise<Response>(() => undefined); // el evento nunca llega
    });
    render(<MeetRoom eventId="e1" />);
    await userEvent.click(await screen.findByRole('button', { name: 'salir-sala' }));
    expect((await router()).push).toHaveBeenCalledWith('/calendar');
  });

  it('token never appears in the DOM text or the URL', async () => {
    backend(() => Response.json(join));
    const { container } = render(<MeetRoom eventId="e1" />);
    await screen.findByTestId('rtk-meeting');
    expect(container.innerHTML).not.toContain(TOKEN);
    expect(document.body.innerHTML).not.toContain(TOKEN);
    expect(window.location.href).not.toContain(TOKEN);
    expect(JSON.stringify(Object.entries(localStorage))).not.toContain(TOKEN);
    expect(JSON.stringify(Object.entries(sessionStorage))).not.toContain(TOKEN);
  });
});

describe('MeetRoom — ahorro de datos', () => {
  const NOTICE = 'Con el ahorro de datos activo: una reunión consume muchos datos.';
  it('con el modo activo avisa en la cabecera con role="status"', async () => {
    backend(() => Response.json(join));
    render(<DataSaverProvider initial={{ pref: 'on', active: true }}><MeetRoom eventId="e1" /></DataSaverProvider>);
    await screen.findByTestId('rtk-meeting');
    expect(screen.getByRole('status')).toHaveTextContent(NOTICE);
  });
  it('sin el modo no hay aviso', async () => {
    backend(() => Response.json(join));
    render(<MeetRoom eventId="e1" />);
    await screen.findByTestId('rtk-meeting');
    expect(screen.queryByText(NOTICE)).toBeNull();
  });
});
