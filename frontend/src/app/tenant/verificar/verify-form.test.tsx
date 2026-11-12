import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { VerifyForm } from './verify-form';

const push = vi.fn();
vi.mock('next/navigation', async (orig) => ({ ...(await orig<typeof import('next/navigation')>()), useRouter: () => ({ push, replace: vi.fn(), refresh: vi.fn(), prefetch: vi.fn() }) }));
beforeEach(() => push.mockReset());

describe('VerifyForm', () => {
  it('normaliza el código y navega a su verificación', async () => {
    const { container } = render(<VerifyForm />);
    await userEvent.type(screen.getByLabelText(/Código de verificación/), ' abcd1234ef56 ');
    await userEvent.click(screen.getByRole('button', { name: 'Verificar' }));
    expect(push).toHaveBeenCalledWith('/verificar/ABCD-1234-EF56');
    await expectNoA11yViolations(container);
  });
  it('un código imposible no navega y lo explica', async () => {
    render(<VerifyForm />);
    await userEvent.type(screen.getByLabelText(/Código de verificación/), 'ABCD-12');
    await userEvent.click(screen.getByRole('button', { name: 'Verificar' }));
    expect(push).not.toHaveBeenCalled();
    expect(await screen.findByText(/12 letras y números/)).toBeInTheDocument();
  });
});
