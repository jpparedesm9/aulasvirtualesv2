import type { ScormMe } from '@/lib/scorm/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, waitFor, within } from '@/test/render';
import { mockFetch, problem } from '../questions/fixtures';
import { activity, me, scormItem } from './scorm-fixtures';
import { ScormPanel } from './scorm-panel';

const BASE = '/bff/tenant/courses/c1/scorm/s9';
const attempt = (over: Partial<ScormMe['attempts'][number]> = {}) => ({ number: 1, startedAt: '2030-05-10T15:00:00Z', lastActivityAt: '2030-05-10T15:20:00Z', finished: false, ...over });

function student(view: ScormMe) {
  return mockFetch((method, url) => (method === 'GET' && url === `${BASE}/me` ? Response.json(view) : undefined));
}
const renderStudent = () => render(<ScormPanel courseId="c1" item={scormItem} />);
const unavailable = 'El contenido SCORM no está disponible';

describe('ScormPanel: estudiante', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('sin abrir: dice cuándo abre y no deja empezar', async () => {
    student(me({ window: 'NOT_OPEN', opensAt: '2030-05-10T15:00:00Z', canStartNew: false }));
    renderStudent();
    expect(await screen.findByText('Aún no está abierto')).toBeInTheDocument();
    expect(screen.getByText(/Abre el 10 de mayo de 2030/)).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Comenzar' })).toBeNull();
  });

  it('sin intentos: fechas, intentos y «Comenzar» hacia el reproductor', async () => {
    student(me({ closesAt: '2030-05-20T15:00:00Z', attemptsAllowed: 2 }));
    const { container } = renderStudent();
    expect(await screen.findByText('Abierto')).toBeInTheDocument();
    expect(screen.getByText(/Puedes abrirlo hasta el 20 de mayo de 2030/)).toBeInTheDocument();
    const details = screen.getByRole('list', { name: 'Datos de la actividad' });
    expect(within(details).getByText('0 de 2 usados')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Comenzar' })).toHaveAttribute('href', '/courses/c1/scorm/s9');
    await expectNoA11yViolations(container);
  });

  it('en curso: «Continuar» y nada de «Comenzar» ni «Nuevo intento»', async () => {
    student(me({ attemptsUsed: 1, inProgress: true, canStartNew: false, attempts: [attempt()] }));
    renderStudent();
    expect(await screen.findByText('Tienes un intento en curso')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Continuar' })).toHaveAttribute('href', '/courses/c1/scorm/s9');
    expect(screen.queryByRole('link', { name: 'Comenzar' })).toBeNull();
    expect(screen.queryByRole('link', { name: 'Nuevo intento' })).toBeNull();
    expect(within(screen.getByRole('list', { name: 'Tus intentos' })).getByText('En curso')).toBeInTheDocument();
  });

  it('terminado con intentos por usar: nota, «Nuevo intento» y «Revisar»', async () => {
    student(me({ attemptsUsed: 1, attemptsAllowed: 3, grade: 8.5, canStartNew: true, attempts: [attempt({ finished: true, grade: 8.5 })] }));
    const { container } = renderStudent();
    expect(await screen.findByText('Terminaste el contenido')).toBeInTheDocument();
    expect(screen.getAllByText('8,5 de 10').length).toBeGreaterThan(0);
    expect(screen.getByRole('link', { name: 'Nuevo intento' })).toHaveAttribute('href', '/courses/c1/scorm/s9?newAttempt=1');
    expect(screen.getByRole('link', { name: 'Revisar' })).toHaveAttribute('href', '/courses/c1/scorm/s9');
    expect(screen.queryByRole('link', { name: 'Comenzar' })).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('terminado sin intentos por usar: solo «Revisar»', async () => {
    student(me({ attemptsUsed: 1, attemptsAllowed: 1, grade: 10, canStartNew: false, attempts: [attempt({ finished: true, grade: 10 })] }));
    renderStudent();
    expect(await screen.findByText('Ya usaste todos tus intentos')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Revisar' })).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Nuevo intento' })).toBeNull();
  });

  it('cerrado: sin intentos no hay botón; con intentos, «Revisar»', async () => {
    student(me({ window: 'CLOSED', closesAt: '2030-05-01T00:00:00Z', canStartNew: false }));
    const first = renderStudent();
    expect(await screen.findByText('Cerrado')).toBeInTheDocument();
    expect(screen.queryByRole('link')).toBeNull();
    first.unmount();
    vi.restoreAllMocks();
    student(me({ window: 'CLOSED', canStartNew: false, attemptsUsed: 1, attempts: [attempt({ finished: true })] }));
    renderStudent();
    expect(await screen.findByRole('link', { name: 'Revisar' })).toBeInTheDocument();
  });

  it.each(['PROCESSING', 'FAILED', 'UNAVAILABLE', null] as const)('paquete no listo (%s): «%s»', async (packageStatus) => {
    student(me({ packageStatus, canStartNew: false }));
    renderStudent();
    expect(await screen.findByText(unavailable)).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Comenzar' })).toBeNull();
  });

  it('available=false: «El contenido SCORM no está disponible»', async () => {
    student(me({ available: false, canStartNew: false }));
    const { container } = renderStudent();
    expect(await screen.findByText(unavailable)).toBeInTheDocument();
    expect(screen.queryByRole('link')).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('un error al cargar ofrece reintentar', async () => {
    mockFetch(() => problem(500, { code: 'INTERNAL' }));
    renderStudent();
    expect(await screen.findByText('No se pudo cargar la actividad.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
  });

  it('cada vez que se monta relee la vista (no ofrece «Comenzar» sobre un intento ya empezado)', async () => {
    const calls = student(me());
    const first = renderStudent();
    await screen.findByText('Abierto');
    first.unmount();
    renderStudent();
    await screen.findByText('Abierto');
    await waitFor(() => expect(calls.filter((c) => c.url === `${BASE}/me`).length).toBeGreaterThanOrEqual(2));
  });
});

describe('ScormPanel: personal', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('quien edita el curso ve el panel del personal y no pide /me', async () => {
    const calls = mockFetch((method, url) => (method === 'GET' && url === BASE ? Response.json(activity()) : undefined));
    render(<ScormPanel courseId="c1" item={scormItem} canEdit />);
    expect(await screen.findByRole('tab', { name: 'Configuración' })).toBeInTheDocument();
    expect(calls.some((c) => c.url === `${BASE}/me`)).toBe(false);
    expect(screen.getByRole('link', { name: 'Vista previa' })).toHaveAttribute('href', '/courses/c1/scorm/s9?preview=1');
  });

  it('quien solo califica recibe 403 en /me y ve el panel del personal', async () => {
    mockFetch((method, url) => {
      if (url === `${BASE}/me`) return problem(403, { code: 'FORBIDDEN' });
      if (method === 'GET' && url === BASE) return Response.json(activity({ canEdit: false }));
      return undefined;
    });
    render(<ScormPanel courseId="c1" item={scormItem} />);
    expect(await screen.findByRole('tab', { name: 'Resultados' })).toBeInTheDocument();
  });

  it('el 403 sin acceso a la configuración dice que no tiene acceso, sin reintentar', async () => {
    mockFetch(() => problem(403, { code: 'FORBIDDEN' }));
    render(<ScormPanel courseId="c1" item={scormItem} />);
    expect(await screen.findByText('Solo quien edita el curso o califica ve la configuración de esta actividad.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Reintentar' })).toBeNull();
  });

  it('sin «Vista previa» activa mientras el paquete no está listo', async () => {
    mockFetch((method, url) => (method === 'GET' && url === BASE ? Response.json(activity({ current: { ...activity().current!, status: 'FAILED', failureReason: 'no-manifest', toc: [] } })) : undefined));
    render(<ScormPanel courseId="c1" item={scormItem} canEdit />);
    await screen.findByRole('tab', { name: 'Configuración' });
    expect(screen.queryByRole('link', { name: 'Vista previa' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Vista previa' })).toBeDisabled();
  });
});
