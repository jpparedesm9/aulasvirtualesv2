import type { CourseAccess, CourseDto } from '@/lib/api/types';
import { renderWithProviders as render, screen } from '@/test/render';
import CertificatesPage from './page';

vi.mock('server-only', () => ({}));
const m = vi.hoisted(() => ({ serverApiOrNull: vi.fn(), requireSession: vi.fn() }));
vi.mock('next/navigation', () => ({ redirect: (u: string) => { throw new Error(`NEXT_REDIRECT:${u}`); }, notFound: () => { throw new Error('NEXT_NOT_FOUND'); } }));
vi.mock('@/lib/auth/server', () => ({
  requireSession: (...a: unknown[]) => m.requireSession(...a),
  serverApiOrNull: (...a: unknown[]) => m.serverApiOrNull(...a),
}));
vi.mock('./lazy', () => ({ LazyCertificatesView: ({ courseId, canIssue }: { courseId: string; canIssue: boolean }) => <p>certificados:{courseId}:{String(canIssue)}</p> }));

const course = { id: 'c1', shortName: 'MAT', fullName: 'Matemática', groupMode: 'NONE' } as CourseDto;
const params = { params: Promise.resolve({ id: 'c1' }) };
const respond = (access: Partial<CourseAccess> | null, c: unknown = course) => m.serverApiOrNull.mockImplementation(async (path: string) => (path.endsWith('/access') ? access : c));

beforeEach(() => { m.serverApiOrNull.mockReset(); m.requireSession.mockReset(); m.requireSession.mockResolvedValue({ access: 'tok' }); });

describe('certificates page', () => {
  it('requiere sesión (con retorno aquí) y pasa si puede emitir', async () => {
    respond({ canIssueCertificates: true, canUpdate: false });
    render(await CertificatesPage(params));
    expect(m.requireSession).toHaveBeenCalledWith('/courses/c1/certificates');
    expect(m.serverApiOrNull).toHaveBeenCalledWith('/api/tenant/courses/c1/access', 'tok');
    expect(screen.getByText('certificados:c1:true')).toBeInTheDocument();
    expect(screen.getByRole('navigation', { name: 'Ruta de navegación' })).toBeInTheDocument();
  });

  it('quien solo configura (course:update) entra sin lista', async () => {
    respond({ canIssueCertificates: false, canUpdate: true });
    render(await CertificatesPage(params));
    expect(screen.getByText('certificados:c1:false')).toBeInTheDocument();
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
