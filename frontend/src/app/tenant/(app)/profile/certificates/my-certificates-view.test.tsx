import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { MyIssuedCertificate } from '@/lib/certificates/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { MyCertificatesView } from './my-certificates-view';

const cert = (over: Partial<MyIssuedCertificate> = {}): MyIssuedCertificate => ({
  id: 'i1', code: 'ABCD-1234-EF56', type: 'APPROVAL', status: 'VALID', courseName: 'Álgebra', hours: 40,
  issuedAt: '2026-03-09T12:00:00Z', issuedOn: '2026-03-09', verificationUrl: 'https://inst.test/verificar/ABCD-1234-EF56', ...over,
});
const answer = (body: unknown, status = 200) => vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(JSON.stringify(body), { status }));
const view = () => render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}><MyCertificatesView institution="Instituto Demo" /></QueryClientProvider>);

afterEach(() => vi.restoreAllMocks());

describe('MyCertificatesView', () => {
  it('lista curso, tipo, horas y fecha, con descarga, copiar y LinkedIn', async () => {
    const spy = answer([cert()]);
    const { container } = view();
    const item = within(await screen.findByRole('listitem'));
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/me/certificates');
    expect(item.getByText('Álgebra')).toBeInTheDocument();
    expect(item.getByText('Aprobación')).toBeInTheDocument();
    expect(item.getByText('40 horas')).toBeInTheDocument();
    expect(item.getByText(/9 mar 2026/)).toBeInTheDocument();
    expect(item.getByText('Código ABCD-1234-EF56')).toBeInTheDocument();
    expect(item.getByRole('link', { name: /Descargar PDF/ })).toHaveAttribute('href', '/bff/tenant/certificates/i1/pdf');
    const li = item.getByRole('link', { name: /Añadir a LinkedIn/ });
    const url = new URL(li.getAttribute('href')!);
    expect(url.origin + url.pathname).toBe('https://www.linkedin.com/profile/add');
    expect(Object.fromEntries(url.searchParams)).toEqual({
      startTask: 'CERTIFICATION_NAME', name: 'Certificado (Aprobación): Álgebra', organizationName: 'Instituto Demo',
      issueYear: '2026', issueMonth: '3', certUrl: 'https://inst.test/verificar/ABCD-1234-EF56', certId: 'ABCD-1234-EF56',
    });
    expect(li).toHaveAttribute('target', '_blank');
    expect(li).toHaveAttribute('rel', expect.stringContaining('noopener'));
    await expectNoA11yViolations(container);
  });

  it('muestra el día impreso, no el instante convertido (03:00Z del 1 de dic. es el 30 de nov.)', async () => {
    answer([cert({ issuedAt: '2026-12-01T03:00:00Z', issuedOn: '2026-11-30' })]);
    view();
    const item = within(await screen.findByRole('listitem'));
    expect(item.getByText(/30 nov 2026/)).toBeInTheDocument();
    const url = new URL(item.getByRole('link', { name: /LinkedIn/ }).getAttribute('href')!);
    expect([url.searchParams.get('issueYear'), url.searchParams.get('issueMonth')]).toEqual(['2026', '11']);
  });

  it('copia el enlace de verificación y lo anuncia', async () => {
    answer([cert()]);
    const user = userEvent.setup();
    const writeText = vi.spyOn(navigator.clipboard, 'writeText').mockResolvedValue(undefined);
    view();
    await user.click(await screen.findByRole('button', { name: /Copiar enlace de verificación/ }));
    expect(writeText).toHaveBeenCalledWith('https://inst.test/verificar/ABCD-1234-EF56');
    expect(await screen.findByRole('status')).toHaveTextContent('Enlace copiado');
  });

  it('un revocado se marca y no ofrece descarga ni LinkedIn', async () => {
    answer([cert({ status: 'REVOKED' })]);
    const { container } = view();
    const item = within(await screen.findByRole('listitem'));
    expect(item.getByText('Revocado')).toBeInTheDocument();
    expect(item.queryByRole('link', { name: /Descargar/ })).not.toBeInTheDocument();
    expect(item.queryByRole('link', { name: /LinkedIn/ })).not.toBeInTheDocument();
    expect(item.queryByRole('button', { name: /Copiar/ })).not.toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('sin horas no las inventa', async () => {
    answer([cert({ hours: null })]);
    view();
    expect(within(await screen.findByRole('listitem')).queryByText(/horas/)).not.toBeInTheDocument();
  });

  it('vacío: «Aún no tienes certificados»', async () => {
    answer([]);
    view();
    expect(await screen.findByText('Aún no tienes certificados')).toBeInTheDocument();
  });

  it('un fallo de carga se avisa y se puede reintentar', async () => {
    const spy = answer({ status: 500 }, 500);
    view();
    const retry = await screen.findByRole('button', { name: 'Reintentar' });
    spy.mockResolvedValue(new Response('[]', { status: 200 }));
    await userEvent.click(retry);
    await waitFor(() => expect(screen.getByText('Aún no tienes certificados')).toBeInTheDocument());
  });
});
