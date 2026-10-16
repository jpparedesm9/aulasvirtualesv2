import { renderWithProviders as render, screen } from '@/test/render';
import { AttendeesPanel } from './attendees-panel';

afterEach(() => vi.restoreAllMocks());

const reply = (body: unknown, status = 200) => vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(body, { status }));

describe('AttendeesPanel', () => {
  it('lists who is going, who is not and how many have not answered', async () => {
    const spy = reply({ going: [{ id: 'u1', name: 'Ana Pérez' }, { id: 'u2', name: 'Beto Ruiz' }], notGoing: [], noResponse: 3 });
    render(<AttendeesPanel eventId="e1" />);
    expect(await screen.findByRole('heading', { name: 'Asistirán (2)' })).toBeInTheDocument();
    expect(screen.getByText('Ana Pérez')).toBeInTheDocument();
    expect(screen.getByText('Beto Ruiz')).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'No asistirán (0)' })).toBeInTheDocument();
    expect(screen.getByText('Nadie todavía')).toBeInTheDocument();
    expect(screen.getByText('3 personas sin responder')).toBeInTheDocument();
    expect(String(spy.mock.calls[0]![0])).toBe('/bff/tenant/events/e1/attendees');
  });

  it('shows an error when the list cannot be loaded', async () => {
    reply({ status: 403, code: 'FORBIDDEN', title: 'x' }, 403);
    render(<AttendeesPanel eventId="e1" />);
    expect(await screen.findByText('No se pudo cargar la lista de asistentes.')).toBeInTheDocument();
  });
});
