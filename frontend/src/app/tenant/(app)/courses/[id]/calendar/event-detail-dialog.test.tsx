import type { EventView } from '@/lib/calendar/types';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { EventDetailDialog } from './event-detail-dialog';
import { event, platformMeeting } from './fixtures';

vi.setConfig({ testTimeout: 20_000 });

let one: EventView;
let calls: string[];

beforeEach(() => {
  vi.restoreAllMocks();
  calls = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    calls.push(url);
    if (url.endsWith('/tenant/events/e1/recordings')) return Response.json([]);
    if (url.endsWith('/tenant/events/e1')) return Response.json(one);
    return Response.json({ title: 'not found' }, { status: 404 });
  });
});

const open = () => render(<EventDetailDialog id="e1" timezone="America/Guayaquil" now={Date.parse('2026-11-03T14:00:00Z')} showCourseName={false} onClose={() => {}} />);

describe('EventDetailDialog recordings', () => {
  it('offers recordings only to editors of platform meetings, and fetches them only when expanded', async () => {
    one = event({ canEdit: true, meeting: platformMeeting() });
    open();
    const toggle = await screen.findByRole('button', { name: 'Ver grabaciones' });
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    expect(calls.some((u) => u.endsWith('/recordings'))).toBe(false);
    await userEvent.click(toggle);
    expect(await screen.findByText(/Aún no hay grabaciones/)).toBeInTheDocument();
    expect(calls.filter((u) => u.endsWith('/recordings'))).toHaveLength(1);
    expect(screen.getByRole('button', { name: 'Ocultar grabaciones' })).toHaveAttribute('aria-expanded', 'true');
  });

  it('does not offer recordings to editors of events without a platform meeting', async () => {
    one = event({ canEdit: true, meeting: null });
    open();
    await screen.findByRole('button', { name: 'Ver asistentes' });
    expect(screen.queryByRole('button', { name: /grabaciones/ })).toBeNull();
  });

  it('does not offer recordings to people who cannot edit the event', async () => {
    one = event({ canEdit: false, meeting: platformMeeting() });
    open();
    await screen.findByRole('heading', { name: 'Clase en vivo' });
    expect(screen.queryByRole('button', { name: /grabaciones/ })).toBeNull();
  });
});
