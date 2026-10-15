import { NextIntlClientProvider } from 'next-intl';
import { renderToString } from 'react-dom/server';
import es from '../../../../../messages/es.json';
import { TimezoneField } from './timezone-field';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';

const field = (onUseDevice = vi.fn()) => <TimezoneField input={{ name: 'timezone' }} onUseDevice={onUseDevice} />;

describe('TimezoneField', () => {
  beforeEach(() => { vi.restoreAllMocks(); });

  it('renders no suggestions on the server (the browser list differs: they would break hydration)', () => {
    const html = renderToString(<NextIntlClientProvider locale="es" messages={es} timeZone="UTC">{field()}</NextIntlClientProvider>);
    expect(html).toContain('<datalist id="timezone-options"></datalist>');
    expect(html).toContain('list="timezone-options"');
  });

  it('suggests IANA zones once mounted in the browser', () => {
    render(field());
    const list = document.getElementById(screen.getByLabelText(/^Zona horaria/).getAttribute('list')!);
    expect(list?.querySelector('option[value="America/Guayaquil"]')).not.toBeNull();
  });

  it('hands over the zone of this device', async () => {
    vi.spyOn(Intl.DateTimeFormat.prototype, 'resolvedOptions').mockReturnValue({ timeZone: 'Europe/Madrid' } as Intl.ResolvedDateTimeFormatOptions);
    const onUseDevice = vi.fn();
    render(field(onUseDevice));
    await userEvent.click(screen.getByRole('button', { name: 'Usar la de este dispositivo' }));
    expect(onUseDevice).toHaveBeenCalledWith('Europe/Madrid');
  });
});
