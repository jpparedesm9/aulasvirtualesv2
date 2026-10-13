import type { CourseAccess, CourseDto } from '@/lib/api/types';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { CourseView } from './course-view';

const q = vi.hoisted(() => ({ search: '' }));
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }), useSearchParams: () => new URLSearchParams(q.search) }));

const course: CourseDto = { id: 'c1', categoryId: null, shortName: 'MAT', fullName: 'Matemática', idNumber: null, summary: '', visible: true, startAt: null, endAt: null };
const caps = (over: Partial<CourseAccess>): CourseAccess => ({ canUpdate: false, canDelete: false, canViewEnrolments: false, canManageEnrolments: false, canConfigureEnrolments: false, ...over });
const show = (c: CourseAccess, myRoles: string[]) => render(<CourseView course={course} caps={c} categories={[]} selfOptions={[]} myRoles={myRoles} />);

describe('CourseView tabs', () => {
  afterEach(() => { q.search = ''; window.history.replaceState(null, '', '/'); });

  it('opens the tab named in the address and writes the chosen one back (without a new history entry)', async () => {
    q.search = 'tab=overview';
    // El resumen pide sus listas (métodos de matrícula, etc.): vacías; el material, sin secciones.
    vi.mocked(globalThis.fetch).mockImplementation(async (u) => Response.json(String(u).includes('/material') ? { courseId: 'c1', canEdit: false, sections: [] } : []));
    const before = window.history.length;
    show(caps({}), ['student']);
    expect(screen.getByRole('tab', { name: 'Resumen' })).toHaveAttribute('aria-selected', 'true');
    await userEvent.click(screen.getByRole('tab', { name: 'Contenido' }));
    expect(new URL(window.location.href).searchParams.has('tab')).toBe(false);
    await userEvent.click(screen.getByRole('tab', { name: 'Resumen' }));
    expect(new URL(window.location.href).searchParams.get('tab')).toBe('overview');
    expect(window.history.length).toBe(before);
  });

  it('ignores a tab the user cannot see', () => {
    q.search = 'tab=settings';
    show(caps({}), ['student']);
    expect(screen.queryByRole('tab', { name: 'Ajustes' })).toBeNull();
    expect(screen.getByRole('tab', { name: 'Contenido' })).toHaveAttribute('aria-selected', 'true');
  });

  beforeEach(() => vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ courseId: 'c1', canEdit: false, sections: [] })));
  afterEach(() => vi.restoreAllMocks());

  it('opens on Contenido for editors', () => {
    show(caps({ canUpdate: true }), []);
    expect(screen.getByRole('tab', { name: 'Contenido' })).toHaveAttribute('aria-selected', 'true');
  });

  it('opens on Contenido for enrolled users', () => {
    show(caps({}), ['student']);
    expect(screen.getByRole('tab', { name: 'Contenido' })).toHaveAttribute('aria-selected', 'true');
  });

  it('has no Contenido tab without roles or edit rights', () => {
    show(caps({}), []);
    expect(screen.queryByRole('tab', { name: 'Contenido' })).toBeNull();
    expect(screen.getByRole('tab', { name: 'Resumen' })).toHaveAttribute('aria-selected', 'true');
  });

  it('courseViewShowsCommunityEntryForEnrolled', () => {
    show(caps({}), ['student']);
    expect(screen.getByRole('link', { name: 'Comunidad' })).toHaveAttribute('href', '/courses/c1/community');
  });

  it('shows the Comunidad entry to editors without enrolment', () => {
    show(caps({ canUpdate: true }), []);
    expect(screen.getByRole('link', { name: 'Comunidad' })).toHaveAttribute('href', '/courses/c1/community');
  });

  it('courseViewHidesCommunityEntryForOutsider', () => {
    show(caps({}), []);
    expect(screen.queryByRole('link', { name: 'Comunidad' })).toBeNull();
  });
});
