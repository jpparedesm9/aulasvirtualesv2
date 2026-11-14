import * as uploadModule from '@/lib/scorm/upload';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { mockFetch } from '../questions/fixtures';
import { activity } from './scorm-fixtures';
import { StaffScormPanel } from './scorm-staff-panel';

const BASE = '/bff/tenant/courses/c1/scorm/s9';
const QUOTA = '/bff/tenant/courses/c1/material/quota';

describe('StaffScormPanel', () => {
  afterEach(() => vi.restoreAllMocks());

  it('cambiar de pestaña a mitad de un reemplazo no cancela la subida', async () => {
    mockFetch((method, url) => {
      if (method === 'GET' && url === BASE) return Response.json(activity());
      if (url === QUOTA) return Response.json({ fileBytesUsed: 0, fileBytesLimit: 1e12, maxFileBytes: 5 * 1024 * 1024 });
      return undefined;
    });
    let signal: AbortSignal | undefined;
    let report: ((p: number) => void) | undefined;
    vi.spyOn(uploadModule, 'uploadScormPackage').mockImplementation((_c, _i, _f, o) => {
      signal = o?.signal;
      report = o?.onProgress;
      return new Promise(() => undefined);
    });
    const user = userEvent.setup();
    render(<StaffScormPanel courseId="c1" itemId="s9" />);
    await user.click(await screen.findByRole('tab', { name: 'Paquete' }));
    await screen.findByText('Listo');
    await user.upload(document.querySelector('input[type="file"]') as HTMLInputElement, new File(['x'], 'nuevo.zip', { type: 'application/zip' }));
    await waitFor(() => expect(signal).toBeDefined());
    report?.(40);

    await user.click(screen.getByRole('tab', { name: 'Configuración' }));
    expect(screen.getByRole('tab', { name: 'Configuración' })).toHaveAttribute('aria-selected', 'true');
    expect(signal!.aborted).toBe(false);
    // La pestaña «Paquete» sigue montada, pero inactiva (oculta por `data-[state=inactive]:hidden`), con la subida en curso.
    const panel = screen.getByRole('progressbar', { hidden: true }).closest('[role="tabpanel"]');
    expect(panel).toHaveAttribute('data-state', 'inactive');
    expect(panel).toHaveClass('data-[state=inactive]:hidden');

    await user.click(screen.getByRole('tab', { name: 'Paquete' }));
    expect(await screen.findByRole('progressbar')).toHaveAttribute('aria-valuenow', '40');
    expect(signal!.aborted).toBe(false);
  });
});
