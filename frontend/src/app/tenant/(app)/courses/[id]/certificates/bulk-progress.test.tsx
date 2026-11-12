import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { BulkProgress } from './bulk-progress';

const problem = () => new Response(JSON.stringify({ status: 500 }), { status: 500, headers: { 'content-type': 'application/problem+json' } });

describe('BulkProgress', () => {
  afterEach(() => vi.restoreAllMocks());

  it('si la consulta de la orden falla muestra el error con «Reintentar» en vez de «Preparando…»', async () => {
    let fail = true;
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => (fail ? problem() : Response.json({ status: 'DONE', done: 2, failed: 0, total: 2 })));
    render(<BulkProgress courseId="c1" orderIds={['o1']} />);
    expect(await screen.findByText(/No se pudo consultar el avance de la orden/)).toBeInTheDocument();
    expect(screen.queryByText('Preparando la orden…')).toBeNull();
    const n = spy.mock.calls.length;
    fail = false;
    await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
    expect(await screen.findByText('Terminada: 2 de 2.')).toBeInTheDocument();
    await waitFor(() => expect(spy.mock.calls.length).toBeGreaterThan(n));
  });
});
