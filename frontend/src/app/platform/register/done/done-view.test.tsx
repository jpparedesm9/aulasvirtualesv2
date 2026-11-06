import { useRouter } from 'next/navigation';
import type { TenantRegistrationResult } from '@/lib/api/types';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { DoneView } from './done-view';

const base: TenantRegistrationResult = { tenantId: 't1', slug: 'demo2', loginUrl: 'https://demo2.aulasvirtuales.cloud/login', customDomain: null };
const store = (r: TenantRegistrationResult) => sessionStorage.setItem('av_registration', JSON.stringify(r));

describe('DoneView', () => {
  beforeEach(() => { sessionStorage.clear(); vi.restoreAllMocks(); });

  it('sends the user back to /register when there is nothing to show', async () => {
    render(<DoneView />);
    await waitFor(() => expect(useRouter().replace).toHaveBeenCalledWith('/register'));
    expect(screen.queryByText('Tu institución está lista')).toBeNull();
  });

  it('on a localhost host it builds the dev login URL with the current port', async () => {
    store(base);
    render(<DoneView />);
    expect(await screen.findByText('Tu institución está lista')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Ir a mi aula' })).toHaveAttribute('href', `http://demo2.localhost:${window.location.port}/login`);
    expect(screen.queryByText('Verifica tu dominio')).toBeNull();
    expect(useRouter().replace).not.toHaveBeenCalled();
  });

  it('shows the TXT record with copy buttons when a custom domain was requested', async () => {
    store({ ...base, customDomain: { hostname: 'aulas.demo.edu', status: 'PENDING', txtRecordName: '_av-verify.aulas.demo.edu', txtRecordValue: 'av-token-123' } });
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
    render(<DoneView />);
    expect(await screen.findByText('Verifica tu dominio')).toBeInTheDocument();
    expect(screen.getByText('_av-verify.aulas.demo.edu')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Copiar: Valor' }));
    expect(writeText).toHaveBeenCalledWith('av-token-123');
    expect(await screen.findByText('Copiado')).toBeInTheDocument();
    expect(screen.getByText('Hasta que verifiques el dominio, usa el subdominio.')).toBeInTheDocument();
  });

  it('confirms the trial plan activated by the invitation code', async () => {
    store({ ...base, coupon: { planCode: 'BASIC', planName: 'Básico', until: '2026-12-06T10:00:00Z' } });
    render(<DoneView />);
    expect(await screen.findByText(/Tu plan Básico está activo hasta el/)).toBeInTheDocument();
  });

  it('warns when the invitation code could not be applied', async () => {
    sessionStorage.setItem('av_registration', JSON.stringify({ ...base, coupon: null, couponTried: true }));
    render(<DoneView />);
    expect(await screen.findByText(/No pudimos aplicar el código de invitación/)).toBeInTheDocument();
  });
});
