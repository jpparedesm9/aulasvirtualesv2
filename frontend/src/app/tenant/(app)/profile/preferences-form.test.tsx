import { useRouter } from 'next/navigation';
import { PreferencesForm } from './preferences-form';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';

const locales = [{ value: 'es', label: 'Español' }, { value: 'en', label: 'English' }];
const props = { locale: 'es' as const, timezone: 'UTC', locales };
const body = (spy: ReturnType<typeof vi.spyOn>, i = 0) => JSON.parse(String((spy.mock.calls[i]![1] as RequestInit | undefined)?.body));

describe('PreferencesForm', () => {
  beforeEach(() => { vi.restoreAllMocks(); });

  it('PATCHes the own preferences (not the admin route), toasts and refreshes', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ locale: 'es', timezone: 'America/Guayaquil' }));
    render(<PreferencesForm {...props} />);
    const tz = screen.getByLabelText(/^Zona horaria/);
    await userEvent.clear(tz);
    await userEvent.type(tz, 'America/Guayaquil');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Preferencias guardadas')).toBeInTheDocument();
    expect(useRouter().refresh).toHaveBeenCalled();
    expect(spy).toHaveBeenCalledTimes(1);
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/me/preferences');
    expect(spy.mock.calls[0]![1]?.method).toBe('PATCH');
    expect(body(spy)).toEqual({ locale: 'es', timezone: 'America/Guayaquil' });
  });

  it('fills the zone of this device with one click', async () => {
    vi.spyOn(Intl.DateTimeFormat.prototype, 'resolvedOptions').mockReturnValue({ timeZone: 'Europe/Madrid' } as Intl.ResolvedDateTimeFormatOptions);
    render(<PreferencesForm {...props} />);
    await userEvent.click(screen.getByRole('button', { name: 'Usar la de este dispositivo' }));
    expect(screen.getByLabelText(/^Zona horaria/)).toHaveValue('Europe/Madrid');
  });

  it('suggests IANA zones while typing', () => {
    render(<PreferencesForm {...props} />);
    const tz = screen.getByLabelText(/^Zona horaria/);
    const list = document.getElementById(tz.getAttribute('list')!);
    expect(list?.querySelector('option[value="America/Guayaquil"]')).not.toBeNull();
  });

  it('changing the language also updates the UI cookie through /bff/locale', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ locale: 'en', timezone: 'UTC' }));
    render(<PreferencesForm {...props} />);
    await userEvent.click(screen.getByRole('combobox', { name: /Idioma/ }));
    await userEvent.click(await screen.findByRole('option', { name: 'English' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(spy).toHaveBeenCalledTimes(2));
    expect(spy.mock.calls[1]![0]).toBe('/bff/locale');
    expect(body(spy, 1)).toEqual({ locale: 'en' });
  });

  it('rejects an invalid time zone without calling the server', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    render(<PreferencesForm {...props} />);
    const tz = screen.getByLabelText(/^Zona horaria/);
    await userEvent.clear(tz);
    await userEvent.type(tz, 'Marte/Olympus');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Zona horaria no válida')).toBeInTheDocument();
    expect(spy).not.toHaveBeenCalled();
  });

  it('shows the server rejection of a zone Intl accepts but the backend does not', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(JSON.stringify({ status: 422, code: 'VALIDATION', detail: 'Datos no válidos' }), { status: 422, headers: { 'content-type': 'application/problem+json' } }));
    render(<PreferencesForm {...props} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByRole('alert')).toBeInTheDocument();
  });
});
