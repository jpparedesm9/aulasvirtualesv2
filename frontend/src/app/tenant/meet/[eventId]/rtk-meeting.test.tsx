import { renderWithProviders as render, screen, waitFor } from '@/test/render';
import RtkMeetingRoom from './rtk-meeting';

type Handler = (p: { state: string }) => void;
const kit = vi.hoisted(() => ({
  handlers: new Map<string, Handler>(),
  initMeeting: vi.fn(),
  meeting: undefined as undefined | { self: { on: (e: string, h: unknown) => void; removeListener: (e: string, h: unknown) => void } },
  ui: vi.fn(),
}));

// Los paquetes del kit (componentes web + WebRTC) no corren en jsdom: se sustituyen por dobles con la misma forma de la API.
vi.mock('@cloudflare/realtimekit-react', () => ({
  useRealtimeKitClient: () => [kit.meeting, kit.initMeeting],
  RealtimeKitProvider: ({ value, children, fallback }: { value: unknown; children: React.ReactNode; fallback?: React.ReactNode }) => (value ? children : fallback),
}));
vi.mock('@cloudflare/realtimekit-react-ui', () => ({
  RtkMeeting: (props: Record<string, unknown>) => { kit.ui(props); return <div data-testid="rtk-ui" />; },
}));

const meeting = () => ({
  self: {
    on: (e: string, h: unknown) => { kit.handlers.set(e, h as Handler); },
    removeListener: (e: string) => { kit.handlers.delete(e); },
  },
});

beforeEach(() => { kit.handlers.clear(); kit.initMeeting.mockReset().mockResolvedValue(undefined); kit.ui.mockClear(); kit.meeting = undefined; });

describe('RtkMeetingRoom', () => {
  it('initialises the client with the auth token and shows loading until the client exists', () => {
    render(<RtkMeetingRoom authToken="tok" onLeft={vi.fn()} onError={vi.fn()} />);
    expect(kit.initMeeting).toHaveBeenCalledWith({ authToken: 'tok' });
    expect(screen.getByRole('status', { name: 'Entrando a la reunión…' })).toBeInTheDocument();
    expect(screen.queryByTestId('rtk-ui')).toBeNull();
  });

  it('renders the kit in fill mode with the setup screen once the client is ready', () => {
    kit.meeting = meeting();
    render(<RtkMeetingRoom authToken="tok" onLeft={vi.fn()} onError={vi.fn()} />);
    expect(screen.getByTestId('rtk-ui')).toBeInTheDocument();
    expect(kit.ui).toHaveBeenCalledWith(expect.objectContaining({ mode: 'fill', showSetupScreen: true, meeting: kit.meeting, leaveOnUnmount: true }));
  });

  it.each(['left', 'ended', 'kicked', 'rejected'])('calls onLeft when the room is left with state %s', (state) => {
    kit.meeting = meeting();
    const onLeft = vi.fn();
    render(<RtkMeetingRoom authToken="tok" onLeft={onLeft} onError={vi.fn()} />);
    kit.handlers.get('roomLeft')!({ state });
    expect(onLeft).toHaveBeenCalledTimes(1);
  });

  it.each(['connected-meeting', 'disconnected', 'failed', 'stageLeft'])('does not leave the page for the non-final state %s', (state) => {
    kit.meeting = meeting();
    const onLeft = vi.fn();
    render(<RtkMeetingRoom authToken="tok" onLeft={onLeft} onError={vi.fn()} />);
    kit.handlers.get('roomLeft')!({ state });
    expect(onLeft).not.toHaveBeenCalled();
  });

  it('stops listening on unmount', () => {
    kit.meeting = meeting();
    const { unmount } = render(<RtkMeetingRoom authToken="tok" onLeft={vi.fn()} onError={vi.fn()} />);
    expect(kit.handlers.has('roomLeft')).toBe(true);
    unmount();
    expect(kit.handlers.has('roomLeft')).toBe(false);
  });

  it('reports onError, without logging, when the client fails to start', async () => {
    const log = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    kit.initMeeting.mockRejectedValue(new Error('bad token tok'));
    const onError = vi.fn();
    render(<RtkMeetingRoom authToken="tok" onLeft={vi.fn()} onError={onError} />);
    await waitFor(() => expect(onError).toHaveBeenCalledTimes(1));
    expect(log).not.toHaveBeenCalled();
    log.mockRestore();
  });
});
