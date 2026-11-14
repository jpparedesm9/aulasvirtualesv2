import { expectNoA11yViolations } from '@/test/a11y';
import { act, renderWithProviders as render, screen } from '@/test/render';
import { Timer } from './timer';

const SERVER_NOW = Date.parse('2030-05-10T15:00:00Z');
const MIN = 60_000;
const iso = (ms: number) => new Date(ms).toISOString();
const tick = (ms: number) => act(() => { vi.advanceTimersByTime(ms); });

beforeEach(() => vi.useFakeTimers());
afterEach(() => vi.useRealTimers());

describe('Timer', () => {
  it.each([['adelantado', 10], ['atrasado', -10]])('con el reloj del dispositivo %s 10 minutos, muestra el tiempo real que queda', (_label, skew) => {
    vi.setSystemTime(SERVER_NOW + skew * MIN);
    render(<Timer serverNow={iso(SERVER_NOW)} deadlineAt={iso(SERVER_NOW + 30 * MIN)} onExpire={vi.fn()} />);
    expect(screen.getByRole('timer')).toHaveTextContent('30:00');
    tick(61_000);
    expect(screen.getByRole('timer')).toHaveTextContent('28:59');
  });

  it('con más de una hora muestra las horas', () => {
    vi.setSystemTime(SERVER_NOW);
    render(<Timer serverNow={iso(SERVER_NOW)} deadlineAt={iso(SERVER_NOW + 90 * MIN + 5_000)} onExpire={vi.fn()} />);
    expect(screen.getByRole('timer')).toHaveTextContent('1:30:05');
  });

  it('anuncia (sin desmontar la región) a los 5 minutos y a 1 minuto del final', async () => {
    vi.setSystemTime(SERVER_NOW);
    const { container } = render(<Timer serverNow={iso(SERVER_NOW)} deadlineAt={iso(SERVER_NOW + 6 * MIN)} onExpire={vi.fn()} />);
    const live = screen.getByTestId('timer-announcement');
    expect(live).toHaveAttribute('aria-live', 'polite');
    expect(live).toBeEmptyDOMElement();
    tick(59_000);
    expect(live).toBeEmptyDOMElement();
    tick(1_000);
    expect(screen.getByTestId('timer-announcement')).toBe(live);
    expect(live).toHaveTextContent('Quedan 5 minutos.');
    tick(4 * MIN);
    expect(live).toHaveTextContent('Queda 1 minuto.');
    vi.useRealTimers();
    await expectNoA11yViolations(container);
  });

  it('a 0 llama a enviar una sola vez y se queda en 0:00', () => {
    vi.setSystemTime(SERVER_NOW + 10 * MIN);
    const onExpire = vi.fn();
    render(<Timer serverNow={iso(SERVER_NOW)} deadlineAt={iso(SERVER_NOW + 3_000)} onExpire={onExpire} />);
    tick(2_000);
    expect(onExpire).not.toHaveBeenCalled();
    tick(1_000);
    expect(onExpire).toHaveBeenCalledTimes(1);
    tick(5_000);
    expect(onExpire).toHaveBeenCalledTimes(1);
    expect(screen.getByRole('timer')).toHaveTextContent('00:00');
  });

  it('si ya venció al cargar, llama a enviar enseguida', () => {
    vi.setSystemTime(SERVER_NOW);
    const onExpire = vi.fn();
    render(<Timer serverNow={iso(SERVER_NOW)} deadlineAt={iso(SERVER_NOW - 1_000)} onExpire={onExpire} />);
    tick(0);
    expect(onExpire).toHaveBeenCalledTimes(1);
  });
});
