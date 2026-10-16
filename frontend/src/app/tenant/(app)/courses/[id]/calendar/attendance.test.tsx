import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { AttendanceButtons } from './attendance';
import type { EventView } from '@/lib/calendar/types';
import { event, weeklyOccurrence } from './fixtures';

const calls: { url: string; method: string; body: unknown }[] = [];
let failWith: { status: number; code: string } | null = null;

beforeEach(() => {
  calls.length = 0; failWith = null;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    calls.push({ url: String(input), method: String(init?.method ?? 'GET'), body: init?.body ? JSON.parse(String(init.body)) : null });
    if (failWith) return Response.json({ status: failWith.status, code: failWith.code, title: 'x' }, { status: failWith.status });
    return init?.method === 'DELETE' ? new Response(null, { status: 204 }) : Response.json(event());
  });
});
afterEach(() => vi.restoreAllMocks());

const open = (over = {}) => ({ going: 0, notGoing: 0, mine: null, canRespond: true, ...over });

describe('AttendanceButtons', () => {
  it('answers «Asistiré» for this occurrence', async () => {
    render(<AttendanceButtons event={event({ attendance: open() })} />);
    const going = screen.getByRole('button', { name: 'Asistiré' });
    expect(going).toHaveAttribute('aria-pressed', 'false');
    await userEvent.click(going);
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]).toEqual({ url: '/bff/tenant/events/e1/attendance?scope=THIS', method: 'PUT', body: { status: 'GOING' } });
  });

  it('pressing the chosen answer withdraws it', async () => {
    render(<AttendanceButtons event={event({ attendance: open({ going: 3, notGoing: 1, mine: 'GOING' }) })} />);
    expect(screen.getByText('3 asistirán · 1 no')).toBeInTheDocument();
    const going = screen.getByRole('button', { name: 'Asistiré' });
    expect(going).toHaveAttribute('aria-pressed', 'true');
    await userEvent.click(going);
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]).toMatchObject({ url: '/bff/tenant/events/e1/attendance?scope=THIS', method: 'DELETE' });
  });

  it('a series occurrence offers «también las siguientes» and sends ALL', async () => {
    render(<AttendanceButtons event={weeklyOccurrence({ attendance: open() })} />);
    await userEvent.click(screen.getByRole('checkbox', { name: 'También para las siguientes de la serie' }));
    await userEvent.click(screen.getByRole('button', { name: 'No asistiré' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]).toEqual({ url: '/bff/tenant/events/e1/attendance?scope=ALL', method: 'PUT', body: { status: 'NOT_GOING' } });
  });

  it('a one-off event has no series checkbox', () => {
    render(<AttendanceButtons event={event({ attendance: open() })} />);
    expect(screen.queryByRole('checkbox')).toBeNull();
  });

  it('without canRespond (editor outside the audience, or the event ended) only the totals show', () => {
    render(<AttendanceButtons event={event({ attendance: { going: 2, notGoing: 0, mine: null, canRespond: false } })} />);
    expect(screen.getByText('2 asistirán · 0 no')).toBeInTheDocument();
    expect(screen.queryByRole('button')).toBeNull();
  });

  it('with no answers and no way to answer it renders nothing', () => {
    const { container } = render(<AttendanceButtons event={event()} />);
    expect(container).toBeEmptyDOMElement();
  });

  it('renders nothing (and does not throw) when the backend sent no attendance', () => {
    const { container } = render(<AttendanceButtons event={{ ...event(), attendance: undefined } as unknown as EventView} />);
    expect(container).toBeEmptyDOMElement();
  });

  it('keeps the keyboard focus on the button and ignores a second click while the answer is pending', async () => {
    let release: () => void = () => {};
    const gate = new Promise<void>((r) => { release = r; });
    vi.mocked(globalThis.fetch).mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: String(init?.method ?? 'GET'), body: init?.body ? JSON.parse(String(init.body)) : null });
      await gate;
      return Response.json(event());
    });
    render(<AttendanceButtons event={event({ attendance: open() })} />);
    const going = screen.getByRole('button', { name: 'Asistiré' });
    going.focus();
    await userEvent.click(going);
    await waitFor(() => expect(going).toHaveAttribute('aria-disabled', 'true'));
    expect(going).toHaveFocus();
    await userEvent.click(going);
    release();
    await waitFor(() => expect(going).toHaveAttribute('aria-disabled', 'false'));
    expect(calls).toHaveLength(1);
    expect(going).toHaveFocus();
  });

  it('unticks «también las siguientes» after a successful answer', async () => {
    render(<AttendanceButtons event={weeklyOccurrence({ attendance: open() })} />);
    const also = screen.getByRole('checkbox', { name: 'También para las siguientes de la serie' });
    await userEvent.click(also);
    expect(also).toBeChecked();
    await userEvent.click(screen.getByRole('button', { name: 'Asistiré' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    await waitFor(() => expect(also).not.toBeChecked());
  });

  it('tells that the event is over when the server closed attendance', async () => {
    failWith = { status: 422, code: 'EVENT_ATTENDANCE_CLOSED' };
    render(<AttendanceButtons event={event({ attendance: open() })} />);
    await userEvent.click(screen.getByRole('button', { name: 'Asistiré' }));
    expect(await screen.findByText('El evento ya terminó: la asistencia no se puede cambiar.')).toBeInTheDocument();
  });
});
