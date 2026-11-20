import type { CourseAccess, CourseDto } from '@/lib/api/types';
import { renderWithProviders as render, screen } from '@/test/render';
import CertificatesPage from './page';

vi.mock('server-only', () => ({}));
const m = vi.hoisted(() => ({ serverApiOrNull: vi.fn(), requireSession: vi.fn() }));
const caps = vi.hoisted(() => ({ list: [] as string[] }));
vi.mock('next/navigation', () => ({ redirect: (u: string) => { throw new Error(`NEXT_REDIRECT:${u}`); }, notFound: () => { throw new Error('NEXT_NOT_FOUND'); } }));
vi.mock('@/lib/auth/server', () => ({
  requireSession: (...a: unknown[]) => m.requireSession(...a),
  serverApiOrNull: (...a: unknown[]) => m.serverApiOrNull(...a),
  hasCapability: (me: { capabilities: string[] }, c: string) => me.capabilities.includes(c),
}));
vi.mock('./lazy', () => ({ LazyCertificatesView: ({ courseId, canIssue, canManage }: { courseId: string; canIssue: boolean; canManage: boolean }) => <p>certificados:{courseId}:{String(canIssue)}:{String(canManage)}</p> }));

const course = { id: 'c1', shortName: 'MAT', fullName: 'Matemática', groupMode: 'NONE' } as CourseDto;
const params = { params: Promise.resolve({ id: 'c1' }) };
const respond = (access: Partial<CourseAccess> | null, c: unknown = course) => m.serverApiOrNull.mockImplementation(async (path: string) => (path.endsWith('/access') ? access : c));

beforeEach(() => { m.serverApiOrNull.mockReset(); m.requireSession.mockReset(); m.requireSession.mockImplementation(session(caps.list)); caps.list = []; });
/** La guardia de verdad ejecuta la carga de la página (a la vez que /me) y la devuelve en `data`. */
const session = (capabilities: string[]) => async (_path: string, load: (access: string) => Promise<unknown>) => ({ access: 'tok', me: { capabilities }, data: await load('tok') });

describe('certificates page', () => {
  it('requiere sesión (con retorno aquí) y pasa si puede emitir', async () => {
    respond({ canIssueCertificates: true, canUpdate: false });
    render(await CertificatesPage(params));
    expect(m.requireSession).toHaveBeenCalledWith('/courses/c1/certificates', expect.any(Function));
    expect(m.serverApiOrNull).toHaveBeenCalledWith('/api/tenant/courses/c1/access', 'tok');
    expect(screen.getByText('certificados:c1:true:false')).toBeInTheDocument();
    expect(screen.getByRole('navigation', { name: 'Ruta de navegación' })).toBeInTheDocument();
  });

  it('pasa canManage cuando la persona tiene certificate:manage', async () => {
    respond({ canIssueCertificates: true, canUpdate: false });
    m.requireSession.mockImplementation(session(['certificate:manage']));
    render(await CertificatesPage(params));
    expect(screen.getByText('certificados:c1:true:true')).toBeInTheDocument();
  });

  it('quien solo configura (course:update) entra sin lista', async () => {
    respond({ canIssueCertificates: false, canUpdate: true });
    render(await CertificatesPage(params));
    expect(screen.getByText('certificados:c1:false:false')).toBeInTheDocument();
  });

  it('notFound sin permisos', async () => {
    respond({ canIssueCertificates: false, canUpdate: false });
    await expect(CertificatesPage(params)).rejects.toThrow('NEXT_NOT_FOUND');
  });

  it('es un 404 si el curso o el acceso no se pueden leer', async () => {
    respond({ canIssueCertificates: true }, null);
    await expect(CertificatesPage(params)).rejects.toThrow('NEXT_NOT_FOUND');
    respond(null);
    await expect(CertificatesPage(params)).rejects.toThrow('NEXT_NOT_FOUND');
  });
});
