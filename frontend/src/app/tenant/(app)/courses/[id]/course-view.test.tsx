import type { CourseAccess, CourseDto } from '@/lib/api/types';
import { renderWithProviders as render, screen } from '@/test/render';
import { CourseView } from './course-view';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }), useSearchParams: () => new URLSearchParams() }));

const course: CourseDto = { id: 'c1', categoryId: null, shortName: 'MAT', fullName: 'Matemática', idNumber: null, summary: '', visible: true, startAt: null, endAt: null };
const caps = (over: Partial<CourseAccess>): CourseAccess => ({ canUpdate: false, canDelete: false, canViewEnrolments: false, canManageEnrolments: false, canConfigureEnrolments: false, ...over });
const show = (c: CourseAccess, myRoles: string[]) => render(<CourseView course={course} caps={c} categories={[]} selfOptions={[]} myRoles={myRoles} />);

describe('CourseView tabs', () => {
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
