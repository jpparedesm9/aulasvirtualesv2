import type { MaterialItemDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { ContentSearch } from './content-search';
import type { MaterialSectionDto } from '@/lib/api/types';
import { item, lockedSection, material, progress, section } from './fixtures';

const push = vi.hoisted(() => vi.fn());
vi.mock('next/navigation', () => ({
  useRouter: () => ({ push, replace: vi.fn(), refresh: vi.fn(), back: vi.fn() }),
  usePathname: () => '/courses/c1',
  useSearchParams: () => new URLSearchParams(''),
}));

const video = (id: string, hasKnowledge: boolean): MaterialItemDto => item(id, 's1', 'RESOURCES', { kind: 'VIDEO', title: 'Vídeo ' + id, link: null,
  video: { videoId: 'm' + id, provider: 'VIDEO_SERVICE', externalId: 'x', status: 'READY', durationSeconds: 60, thumbnailUrl: null, embedUrl: null, hasKnowledge } });
const sections = [
  section('s1', 'Unidad 1', 0, [item('a', 's1', 'RESOURCES', { title: 'Introducción' }), item('b', 's1', 'ACTIVITIES', { title: 'Segundo' })]),
  section('s2', 'Unidad 2', 1, [item('c', 's2', 'RESOURCES', { title: 'Álgebra lineal' })]),
  lockedSection('s3', 'Matrices', 2, '2026-11-24T15:00:00Z'),
];

// Material de la vista de estudiante que devuelve el servidor (lo único que se busca).
let student: MaterialSectionDto[] = sections;

describe('ContentSearch', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    push.mockClear();
    student = sections;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) =>
      Response.json(String(input).includes('/material?view=student') ? material(student) : { posters: {} }));
  });

  it('stays folded until opened (nothing of the body is mounted nor fetched)', () => {
    const fetchSpy = vi.mocked(globalThis.fetch);
    render(<ContentSearch courseId="c1" progress={undefined} preview={false} />);
    expect(screen.getByRole('button', { name: 'Buscar en el contenido' })).toHaveAttribute('aria-expanded', 'false');
    expect(screen.queryByRole('searchbox')).toBeNull();
    expect(screen.queryByRole('button', { name: /Introducción/ })).toBeNull();
    expect(fetchSpy).not.toHaveBeenCalled();
  });

  it('filters by title ignoring accents, unfolds the matches and opens the item in the classroom', async () => {
    render(<ContentSearch courseId="c1" progress={progress({}, false)} preview={false} />);
    await userEvent.click(screen.getByRole('button', { name: 'Buscar en el contenido' }));
    const box = await screen.findByRole('searchbox', { name: 'Buscar en el contenido' });
    await userEvent.type(box, 'algebra');
    expect(screen.queryByRole('button', { name: /Segundo/ })).toBeNull();
    expect(screen.getByRole('button', { name: /Unidad 2/ })).toHaveAttribute('aria-expanded', 'true');
    await userEvent.click(screen.getByRole('button', { name: /Álgebra lineal/ }));
    expect(push).toHaveBeenCalledWith('/courses/c1/learn?item=c');
  });

  it('leaves locked placeholders out and says when nothing matches', async () => {
    render(<ContentSearch courseId="c1" progress={undefined} preview={false} />);
    await userEvent.click(screen.getByRole('button', { name: 'Buscar en el contenido' }));
    await screen.findByRole('searchbox', { name: 'Buscar en el contenido' });
    expect(screen.queryByRole('button', { name: /Matrices/ })).toBeNull();
    await userEvent.type(await screen.findByRole('searchbox', { name: 'Buscar en el contenido' }), 'zzz');
    expect(screen.getByText('Nada coincide con «zzz»')).toBeInTheDocument();
  });

  it('keeps preview=1 in the preview of the editor', async () => {
    render(<ContentSearch courseId="c1" progress={undefined} preview />);
    await userEvent.click(screen.getByRole('button', { name: 'Buscar en el contenido' }));
    await userEvent.click(await screen.findByRole('button', { name: /Introducción/ }));
    expect(push).toHaveBeenCalledWith('/courses/c1/learn?item=a&preview=1');
  });

  it('offers the video search only when some visible video is transcribed', async () => {
    student = [section('s1', 'Unidad 1', 0, [video('v1', false)])];
    const first = render(<ContentSearch courseId="c1" progress={undefined} preview={false} />);
    await userEvent.click(screen.getByRole('button', { name: 'Buscar en el contenido' }));
    await screen.findByRole('searchbox', { name: 'Buscar en el contenido' });
    expect(screen.queryByRole('searchbox', { name: 'Buscar en los vídeos' })).toBeNull();
    first.unmount();
    student = [section('s1', 'Unidad 1', 0, [video('v1', false), video('v2', true)])];
    render(<ContentSearch courseId="c1" progress={undefined} preview={false} />);
    await userEvent.click(screen.getByRole('button', { name: 'Buscar en el contenido' }));
    expect(await screen.findByRole('searchbox', { name: 'Buscar en los vídeos' })).toBeInTheDocument();
  });

  it('has no axe violations when open', async () => {
    const { container } = render(<ContentSearch courseId="c1" progress={undefined} preview={false} />);
    await userEvent.click(screen.getByRole('button', { name: 'Buscar en el contenido' }));
    await screen.findByRole('searchbox', { name: 'Buscar en el contenido' });
    await expectNoA11yViolations(container);
  });
});
