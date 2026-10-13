import type { CourseMaterialDto, MaterialItemDto } from '@/lib/api/types';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { CourseHome } from './course-home';

const push = vi.hoisted(() => vi.fn());
vi.mock('next/navigation', () => ({
  useRouter: () => ({ push, replace: vi.fn(), refresh: vi.fn(), back: vi.fn() }),
  usePathname: () => '/courses/c1',
  useSearchParams: () => new URLSearchParams(''),
  redirect: vi.fn(),
  notFound: vi.fn(),
}));

const base = { sectionId: 's1', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, file: null, video: null } as const;
const link = (id: string, title: string): MaterialItemDto => ({ ...base, id, kind: 'LINK', title, link: { url: 'https://example.org/' + id } });
const material: CourseMaterialDto = { courseId: 'c1', canEdit: false, sections: [
  { id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [link('a', 'Primero'), link('b', 'Segundo')] },
] };

function mockApi() {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    if (url.includes('/material?view=student')) return Response.json(material);
    if (url.endsWith('/progress')) return Response.json({ tracked: true, course: { done: 1, total: 2, percent: 50 }, sections: [{ sectionId: 's1', counts: { done: 1, total: 2, percent: 50 } }],
      items: [{ itemId: 'a', completed: true, position: 0 }] });
    return Response.json({});
  });
}

describe('CourseHome', () => {
  beforeEach(() => { vi.restoreAllMocks(); push.mockClear(); });

  it('Continuar abre el aula en el primer ítem pendiente', async () => {
    mockApi();
    render(<CourseHome courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Continuar' }));
    expect(push).toHaveBeenCalledWith('/courses/c1/learn?item=b');
  });

  it('tocar un ítem de la lista lo abre en el aula', async () => {
    mockApi();
    render(<CourseHome courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: /Primero/ }));
    expect(push).toHaveBeenCalledWith('/courses/c1/learn?item=a');
  });

  it('en vista previa los enlaces conservan preview=1', async () => {
    mockApi();
    render(<CourseHome courseId="c1" preview />);
    await userEvent.click(await screen.findByRole('button', { name: /Segundo/ }));
    expect(push).toHaveBeenCalledWith('/courses/c1/learn?item=b&preview=1');
  });
});
