import { useRouter } from 'next/navigation';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { LocaleSwitcher } from '@/components/app/locale-switcher';

const fetchMock = vi.fn();
beforeEach(() => { fetchMock.mockReset(); vi.stubGlobal('fetch', fetchMock); });
afterEach(() => { vi.unstubAllGlobals(); });

async function pick() {
  await userEvent.click(screen.getByRole('button', { name: 'Idioma' }));
  await userEvent.click(await screen.findByRole('menuitem', { name: 'English' }));
}

describe('LocaleSwitcher', () => {
  it('stores the cookie, calls onChange and refreshes the router', async () => {
    fetchMock.mockResolvedValue(new Response(null, { status: 204 }));
    const onChange = vi.fn();
    render(<LocaleSwitcher onChange={onChange} />);
    await pick();
    await waitFor(() => expect(useRouter().refresh).toHaveBeenCalled());
    expect(fetchMock).toHaveBeenCalledWith('/bff/locale', expect.objectContaining({ method: 'POST', body: JSON.stringify({ locale: 'en' }) }));
    expect(onChange).toHaveBeenCalledWith('en');
  });
  it('shows an error toast and skips onChange/refresh when the endpoint answers 403', async () => {
    fetchMock.mockResolvedValue(new Response(null, { status: 403 }));
    const onChange = vi.fn();
    render(<LocaleSwitcher onChange={onChange} />);
    await pick();
    expect(await screen.findByText('Algo ha fallado. Inténtalo de nuevo.')).toBeInTheDocument();
    expect(onChange).not.toHaveBeenCalled();
    expect(useRouter().refresh).not.toHaveBeenCalled();
  });
  it('treats a network failure like an error', async () => {
    fetchMock.mockRejectedValue(new TypeError('offline'));
    const onChange = vi.fn();
    render(<LocaleSwitcher onChange={onChange} />);
    await pick();
    expect(await screen.findByText('Algo ha fallado. Inténtalo de nuevo.')).toBeInTheDocument();
    expect(onChange).not.toHaveBeenCalled();
  });
});
