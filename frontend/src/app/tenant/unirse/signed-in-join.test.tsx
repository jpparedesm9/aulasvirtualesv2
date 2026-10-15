import { useRouter } from 'next/navigation';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { SignedInJoin } from './signed-in-join';

describe('SignedInJoin', () => {
  afterEach(() => vi.restoreAllMocks());

  it('goes to PayPal for a paid membership', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ subscriptionId: 's1', approvalUrl: 'https://paypal.test/approve/2', confirmationSent: false }));
    const navigate = vi.fn();
    render(<SignedInJoin name="Ana" free={false} navigate={navigate} />);
    expect(screen.getByText('Estás conectado como Ana.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Continuar a PayPal' }));
    await vi.waitFor(() => expect(navigate).toHaveBeenCalledWith('https://paypal.test/approve/2'));
  });

  it('a free membership is active at once and opens my membership', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ subscriptionId: 's1', approvalUrl: null, confirmationSent: false }));
    render(<SignedInJoin name="Ana" free />);
    await userEvent.click(screen.getByRole('button', { name: 'Crear mi cuenta' }));
    await vi.waitFor(() => expect(useRouter().push).toHaveBeenCalledWith('/profile/membership'));
  });
});
