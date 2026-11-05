import type { CourseMaterialDto, MaterialItemDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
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

const base = { sectionId: 's1', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, block: 'RESOURCES', file: null, video: null } as const;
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

  it('Continuar sin progreso resuelto abre el aula sin ítem y deja que ella decida', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/material?view=student')) return Response.json(material);
      if (url.endsWith('/progress')) return new Promise<Response>(() => undefined);
      return Response.json({});
    });
    render(<CourseHome courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Continuar' }));
    expect(push).toHaveBeenCalledWith('/courses/c1/learn');
  });

  it('buscar filtra por título ignorando acentos y despliega las coincidencias', async () => {
    const accented: CourseMaterialDto = { ...material, sections: [
      { ...material.sections[0]!, items: [link('a', 'Introducción'), link('b', 'Segundo')] },
      { id: 's2', title: 'Unidad 2', summary: '', position: 1, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [{ ...link('c', 'Álgebra lineal'), sectionId: 's2' }] },
    ] };
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/material?view=student')) return Response.json(accented);
      return Response.json({ tracked: false, course: { done: 0, total: 3, percent: 0 }, sections: [], items: [] });
    });
    render(<CourseHome courseId="c1" />);
    const box = await screen.findByRole('searchbox', { name: 'Buscar en el contenido' });
    await userEvent.type(box, 'algebra');
    expect(screen.getByRole('button', { name: /Álgebra lineal/ })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Segundo/ })).toBeNull();
    expect(screen.getByRole('button', { name: /Unidad 2/ })).toHaveAttribute('aria-expanded', 'true');
    await userEvent.clear(box);
    expect(screen.getByRole('button', { name: /Introducción/ })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Unidad 1/ })).toBeInTheDocument();
  });

  it('una búsqueda sin coincidencias muestra el mensaje y al borrarla vuelve la lista', async () => {
    mockApi();
    render(<CourseHome courseId="c1" />);
    const box = await screen.findByRole('searchbox', { name: 'Buscar en el contenido' });
    await userEvent.type(box, 'zzz');
    expect(screen.getByText('Nada coincide con «zzz»')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Primero/ })).toBeNull();
    await userEvent.clear(box);
    expect(screen.getByRole('button', { name: /Primero/ })).toBeInTheDocument();
  });

  it('no tiene violaciones de accesibilidad con progreso', async () => {
    mockApi();
    const { container } = render(<CourseHome courseId="c1" />);
    await screen.findByRole('button', { name: 'Continuar' });
    await expectNoA11yViolations(container);
  });

  it('en vista previa los enlaces conservan preview=1', async () => {
    mockApi();
    render(<CourseHome courseId="c1" preview />);
    await userEvent.click(await screen.findByRole('button', { name: /Segundo/ }));
    expect(push).toHaveBeenCalledWith('/courses/c1/learn?item=b&preview=1');
  });

  it('la búsqueda en los vídeos solo aparece si algún vídeo visible está transcrito', async () => {
    const video = (id: string, hasKnowledge: boolean): MaterialItemDto => ({ ...base, id, kind: 'VIDEO', title: 'Vídeo ' + id, link: null,
      video: { videoId: 'm' + id, provider: 'VIDEO_SERVICE', externalId: 'x', status: 'READY', durationSeconds: 60, thumbnailUrl: null, embedUrl: null, hasKnowledge } });
    let current: CourseMaterialDto = { ...material, sections: [{ ...material.sections[0]!, items: [video('v1', false)] }] };
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/material?view=student')) return Response.json(current);
      return Response.json({ tracked: false, course: { done: 0, total: 1, percent: 0 }, sections: [], items: [] });
    });
    const first = render(<CourseHome courseId="c1" />);
    await screen.findByRole('searchbox', { name: 'Buscar en el contenido' });
    expect(screen.queryByRole('searchbox', { name: 'Buscar en los vídeos' })).toBeNull();
    first.unmount();
    current = { ...material, sections: [{ ...material.sections[0]!, items: [video('v1', false), video('v2', true)] }] };
    render(<CourseHome courseId="c1" />);
    expect(await screen.findByRole('searchbox', { name: 'Buscar en los vídeos' })).toBeInTheDocument();
  });
});
