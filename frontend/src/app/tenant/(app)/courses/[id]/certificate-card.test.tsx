import type { MyCertificate, MyCertificateStatus } from '@/lib/certificates/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, waitFor } from '@/test/render';
import { CertificateCard } from './certificate-card';

const status = (over: Partial<MyCertificateStatus> = {}): MyCertificateStatus => ({
  enabled: true, participation: 'IN_PROGRESS', approval: 'NOT_ENABLED', requiredDone: 2, requiredTotal: 5, pending: [],
  attendance: { held: 0, attended: 0, percent: null, minPercent: null }, grade: null, requireEndorsement: false, endorsed: false, ...over,
});
function serve(reply: MyCertificate | Response) {
  return vi.spyOn(globalThis, 'fetch').mockImplementation(async () => (reply instanceof Response ? reply : Response.json(reply)));
}
const show = () => render(<CertificateCard courseId="c1" />);

describe('CertificateCard', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('no pinta nada si enabled es false', async () => {
    const fetch = serve({ enabled: false });
    const { container } = show();
    await waitFor(() => expect(fetch).toHaveBeenCalled());
    await new Promise((r) => setTimeout(r, 20));
    expect(container).toBeEmptyDOMElement();
    expect(fetch.mock.calls[0]![0]).toBe('/bff/tenant/courses/c1/certificate/me');
  });

  it('no pinta nada si el servidor no responde bien', async () => {
    serve(new Response(JSON.stringify({ code: 'FORBIDDEN' }), { status: 403, headers: { 'content-type': 'application/problem+json' } }));
    const { container } = show();
    await new Promise((r) => setTimeout(r, 20));
    expect(container).toBeEmptyDOMElement();
  });

  it('participación en curso: barra y «Te falta completar: <título>» (como mucho 3 y «y N más»)', async () => {
    serve(status({ pending: [{ itemId: 'a', title: 'Lectura 1' }, { itemId: 'b', title: 'Video 2' }, { itemId: 'c', title: 'Tarea 3' }, { itemId: 'd', title: 'Foro 4' }, { itemId: 'e', title: 'Quiz 5' }] }));
    show();
    expect(await screen.findByRole('progressbar', { name: 'Ítems obligatorios completados' })).toHaveAttribute('aria-valuenow', '40');
    expect(screen.getByText('2 de 5 ítems obligatorios')).toBeInTheDocument();
    expect(screen.getByText('Te falta completar: Lectura 1, Video 2, Tarea 3 y 2 más')).toBeInTheDocument();
    expect(screen.queryByText(/Foro 4/)).toBeNull();
  });

  it('con un pendiente no añade «y N más»', async () => {
    serve(status({ pending: [{ itemId: 'a', title: 'Lectura 1' }] }));
    show();
    expect(await screen.findByText('Te falta completar: Lectura 1')).toBeInTheDocument();
  });

  it('aprobación pendiente de calificación', async () => {
    serve(status({ participation: 'NOT_ENABLED', approval: 'AWAITING_GRADING', requiredDone: 3, requiredTotal: 3, grade: { percent: null, minPercent: 70, ungraded: 2, awaitingSubmission: 0 } }));
    show();
    expect(await screen.findByText('Pendiente de calificación: hay entregas obligatorias sin calificar.')).toBeInTheDocument();
  });

  it('aprobación sin alcanzar la nota mínima', async () => {
    serve(status({ participation: 'NOT_ENABLED', approval: 'NOT_REACHED', grade: { percent: 55, minPercent: 70, ungraded: 0, awaitingSubmission: 0 } }));
    show();
    expect(await screen.findByText('Tu nota actual (55 %) no alcanza el mínimo de 70 %.')).toBeInTheDocument();
  });

  it('asistencia 3 de 5 sesiones (mínimo 80 %)', async () => {
    serve(status({ attendance: { held: 5, attended: 3, percent: 60, minPercent: 80 } }));
    show();
    expect(await screen.findByText('Asistencia: 3 de 5 sesiones (mínimo 80 %)')).toBeInTheDocument();
  });

  it('sin mínimo de asistencia no se menciona', async () => {
    serve(status({ attendance: { held: 5, attended: 3, percent: 60, minPercent: null } }));
    show();
    await screen.findByRole('progressbar');
    expect(screen.queryByText(/Asistencia/)).toBeNull();
  });

  it('cumple pero falta visto bueno', async () => {
    serve(status({ participation: 'AWAITING_ENDORSEMENT', requiredDone: 5, requiredTotal: 5, requireEndorsement: true }));
    show();
    expect(await screen.findByText('Cumples los requisitos; falta el visto bueno del instructor.')).toBeInTheDocument();
    expect(screen.queryByText(/Te falta completar/)).toBeNull();
  });

  it('cumple: «Ya cumples los requisitos del certificado de …»', async () => {
    serve(status({ participation: 'QUALIFIED', approval: 'QUALIFIED', requiredDone: 5, requiredTotal: 5 }));
    show();
    expect(await screen.findByText('Ya cumples los requisitos del certificado de participación.')).toBeInTheDocument();
    expect(screen.getByText('Ya cumples los requisitos del certificado de aprobación.')).toBeInTheDocument();
  });

  it('sin violaciones de axe', async () => {
    serve(status({ pending: [{ itemId: 'a', title: 'Lectura 1' }], attendance: { held: 5, attended: 3, percent: 60, minPercent: 80 } }));
    const { container } = show();
    await screen.findByText('Te falta completar: Lectura 1');
    await expectNoA11yViolations(container);
  });
});
