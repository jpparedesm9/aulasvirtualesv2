import { api } from '@/lib/api/client';
import { ApiError } from '@/lib/api/problem';
import type { DocumentsSettings } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { DocumentsSection } from './documents-section';

const refresh = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }) }));

const PATH = 'platform/settings/video-service/documents';
const empty: DocumentsSettings = {
  configured: false, apiKeySet: false, projectId: '', webhookReady: false, webhookRegistered: false,
  webhookUrl: 'https://api.aulasvirtuales.cloud/api/webhooks/video-service', ocr: true,
};
const connected: DocumentsSettings = {
  ...empty, configured: true, apiKeySet: true, projectId: 'prj_01HZX0000000000000000000AA', webhookReady: true, webhookRegistered: true,
};

describe('DocumentsSection', () => {
  beforeEach(() => { vi.restoreAllMocks(); refresh.mockClear(); });

  it('has OCR on by default, a masked key field and no link to the tests until connected', async () => {
    const { container } = render(<DocumentsSection initial={empty} />);
    expect(screen.getByRole('switch', { name: 'Leer páginas escaneadas (OCR)' })).toBeChecked();
    expect(screen.getByLabelText(/^Clave de documentos/)).toHaveAttribute('type', 'password');
    expect(screen.getByText('Documentos sin conectar')).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Probar OCR' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Desconectar documentos' })).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('saves only the typed key and shows the connection', async () => {
    const put = vi.spyOn(api, 'put').mockResolvedValue(connected);
    render(<DocumentsSection initial={empty} />);
    await userEvent.type(screen.getByLabelText(/^Clave de documentos/), '  vp_clave_de_prueba  ');
    await userEvent.click(screen.getByRole('button', { name: 'Conectar documentos' }));

    expect(put).toHaveBeenCalledWith(PATH, { apiKey: 'vp_clave_de_prueba' });
    expect(await screen.findByText('Documentos conectado')).toBeInTheDocument();
    expect(screen.getByText('Proyecto prj_01HZX0000000000000000000AA')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Probar OCR' })).toHaveAttribute('href', '/console/settings/ocr-test');
    expect(screen.getByLabelText(/^Clave de documentos/)).toHaveValue('');
  });

  it('turning OCR off is saved on its own', async () => {
    const put = vi.spyOn(api, 'put').mockResolvedValue({ ...connected, ocr: false });
    render(<DocumentsSection initial={connected} />);
    await userEvent.click(screen.getByRole('switch', { name: 'Leer páginas escaneadas (OCR)' }));

    expect(put).toHaveBeenCalledWith(PATH, { ocr: 'off' });
    await waitFor(() => expect(screen.getByRole('switch', { name: 'Leer páginas escaneadas (OCR)' })).not.toBeChecked());
  });

  it('says when the webhook is not registered', () => {
    render(<DocumentsSection initial={{ ...connected, webhookRegistered: false }} />);
    expect(screen.getByText(/Webhook sin registrar/)).toBeInTheDocument();
  });

  it('shows the message of a rejected key', async () => {
    vi.spyOn(api, 'put').mockRejectedValue(new ApiError(422, 'VALIDATION', 'Esta clave no es del servicio de documentos.'));
    render(<DocumentsSection initial={empty} />);
    await userEvent.type(screen.getByLabelText(/^Clave de documentos/), 'vp_otra');
    await userEvent.click(screen.getByRole('button', { name: 'Conectar documentos' }));

    expect(await screen.findByText('Esta clave no es del servicio de documentos.')).toBeInTheDocument();
  });

  it('disconnects after confirming', async () => {
    const del = vi.spyOn(api, 'delete').mockResolvedValue(empty);
    render(<DocumentsSection initial={connected} />);
    await userEvent.click(screen.getByRole('button', { name: 'Desconectar documentos' }));
    expect(del).not.toHaveBeenCalled();
    await userEvent.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Desconectar' }));

    expect(del).toHaveBeenCalledWith(`${PATH}/connection`);
    expect(await screen.findByText('Documentos sin conectar')).toBeInTheDocument();
  });
});
