import type { CourseMaterialDto, MaterialItemDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { MaterialViewer } from './material-viewer';

const base = { status: 'PUBLISHED', publishAt: '2026-01-01T00:00:00Z', visibleToStudents: true, file: null, link: null, video: null } as const;
const video: MaterialItemDto = { ...base, id: 'v1', sectionId: 's1', kind: 'VIDEO', title: 'Clase grabada', position: 0,
  video: { videoId: 'mv1', provider: 'YOUTUBE', externalId: 'dQw4w9WgXcQ', status: 'READY', durationSeconds: null, thumbnailUrl: null, embedUrl: 'https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ' } };
const pdf: MaterialItemDto = { ...base, id: 'f1', sectionId: 's1', kind: 'FILE', title: 'Guía', position: 1,
  file: { assetId: 'a1', filename: 'guia.pdf', contentType: 'application/pdf', sizeBytes: 2048 } };
const link: MaterialItemDto = { ...base, id: 'l1', sectionId: 's2', kind: 'LINK', title: 'Álgebra en línea', position: 0, link: { url: 'https://example.org/algebra' } };
const material: CourseMaterialDto = { courseId: 'c1', canEdit: false, sections: [
  { id: 's1', title: 'Unidad 1', summary: 'Lo esencial.', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [video, pdf] },
  { id: 's2', title: 'Unidad 2', summary: '', position: 1, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [link] },
] };

function mockApi(calls: string[]) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    calls.push(url);
    if (url.includes('/material?view=student')) return Response.json(material);
    if (url.includes('disposition=inline')) return Response.json({ url: 'https://s3.test/guia.pdf?inline' });
    if (url.includes('disposition=attachment')) return Response.json({ url: 'https://s3.test/guia.pdf?attachment' });
    return Response.json({});
  });
}

describe('MaterialViewer', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('lists published sections and filters by title ignoring accents', async () => {
    const calls: string[] = [];
    mockApi(calls);
    const { container } = render(<MaterialViewer courseId="c1" />);
    expect(await screen.findByRole('button', { name: 'Unidad 1' })).toHaveAttribute('aria-expanded', 'true');
    expect(screen.getByText('Lo esencial.')).toBeInTheDocument();
    await expectNoA11yViolations(container);
    await userEvent.type(screen.getByRole('searchbox', { name: 'Buscar en el contenido' }), 'algebra');
    expect(screen.getByRole('button', { name: /Álgebra en línea/ })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Clase grabada/ })).toBeNull();
    await userEvent.clear(screen.getByRole('searchbox', { name: 'Buscar en el contenido' }));
    await userEvent.type(screen.getByRole('searchbox', { name: 'Buscar en el contenido' }), 'zzz');
    expect(screen.getByText('Nada coincide con «zzz»')).toBeInTheDocument();
  });

  it('opens items with previous/next: YouTube without cookies, PDF inline, downloads signed', async () => {
    const calls: string[] = [];
    mockApi(calls);
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
    const { container } = render(<MaterialViewer courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: /Clase grabada/ }));
    expect(screen.getByRole('heading', { name: 'Clase grabada' })).toHaveFocus();
    const article = screen.getByRole('article');
    expect(article.className).toContain('animate-in');
    expect(article.className).toContain('motion-reduce:animate-none');
    expect(screen.getByTitle('Vídeo: Clase grabada')).toHaveAttribute('src', 'https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ');
    expect(screen.getByText('1 de 3')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Anterior' })).toBeDisabled();
    await expectNoA11yViolations(container, { iframes: false });

    await userEvent.click(screen.getByRole('button', { name: 'Siguiente' }));
    expect(await screen.findByTitle('Documento: Guía')).toHaveAttribute('src', 'https://s3.test/guia.pdf?inline');
    await userEvent.click(screen.getByRole('button', { name: 'Descargar' }));
    await waitFor(() => expect(click).toHaveBeenCalled());
    expect(calls.some((u) => u.endsWith('/bff/tenant/items/f1/file?disposition=attachment'))).toBe(true);

    await userEvent.click(screen.getByRole('button', { name: 'Siguiente' }));
    const open = screen.getByRole('link', { name: /Abrir enlace/ });
    expect(open).toHaveAttribute('href', 'https://example.org/algebra');
    expect(open).toHaveAttribute('rel', 'noopener noreferrer');
    expect(screen.getByRole('button', { name: 'Siguiente' })).toBeDisabled();

    await userEvent.click(screen.getByRole('button', { name: 'Volver al contenido' }));
    await waitFor(() => expect(screen.getByRole('button', { name: /Álgebra en línea/ })).toHaveFocus());
  });

  it('shows a friendly empty state', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ courseId: 'c1', canEdit: false, sections: [] }));
    render(<MaterialViewer courseId="c1" />);
    expect(await screen.findByText('Todavía no hay contenido')).toBeInTheDocument();
  });

  it('does not render an iframe for an embed URL outside youtube-nocookie', async () => {
    const evil = { ...material, sections: [{ ...material.sections[0]!, items: [{ ...video, video: { ...video.video!, embedUrl: 'https://evil.example/embed/x' } }] }] };
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(evil));
    render(<MaterialViewer courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: /Clase grabada/ }));
    expect(screen.queryByTitle('Vídeo: Clase grabada')).toBeNull();
    expect(screen.getByText(/no se puede mostrar aquí/)).toBeInTheDocument();
  });

  it('shows an alert when the signed inline URL fails to load', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/material?view=student')) return Response.json({ ...material, sections: [{ ...material.sections[0]!, items: [pdf] }] });
      return Response.json({ message: 'boom' }, { status: 500 });
    });
    render(<MaterialViewer courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: /Guía/ }));
    expect(await screen.findByText(/No se pudo cargar la vista previa/)).toBeInTheDocument();
    expect(screen.queryByTitle('Documento: Guía')).toBeNull();
  });

  const openItem = async (items: MaterialItemDto[], name: RegExp) => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/material?view=student')) return Response.json({ ...material, sections: [{ ...material.sections[0]!, items }] });
      if (url.includes('disposition=inline')) return Response.json({ url: 'https://s3.test/f?inline' });
      return Response.json({});
    });
    render(<MaterialViewer courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name }));
  };

  it('embeds YouTube with no-referrer', async () => {
    await openItem([video], /Clase grabada/);
    expect(screen.getByTitle('Vídeo: Clase grabada')).toHaveAttribute('referrerpolicy', 'no-referrer');
  });

  it('sandboxes the plain-text frame', async () => {
    const txt: MaterialItemDto = { ...pdf, id: 'f2', title: 'Notas', file: { ...pdf.file!, filename: 'n.txt', contentType: 'text/plain' } };
    await openItem([txt], /Notas/);
    expect(await screen.findByTitle('Documento: Notas')).toHaveAttribute('sandbox', '');
  });

  it('does not sandbox the PDF (the native viewer needs it)', async () => {
    await openItem([pdf], /Guía/);
    expect(await screen.findByTitle('Documento: Guía')).not.toHaveAttribute('sandbox');
  });

  it('never frames an SVG', async () => {
    const svg: MaterialItemDto = { ...pdf, id: 'f3', title: 'Dibujo', file: { ...pdf.file!, filename: 'd.svg', contentType: 'image/svg+xml' } };
    await openItem([svg], /Dibujo/);
    expect(screen.getByText(/no se puede mostrar aquí/)).toBeInTheDocument();
    expect(document.querySelector('iframe, img, object, embed')).toBeNull();
  });

  it('renders the external link only for http(s) URLs', async () => {
    const bad: MaterialItemDto = { ...link, link: { url: 'javascript:alert(1)' } };
    await openItem([bad], /Álgebra en línea/);
    expect(screen.queryByRole('link', { name: /Abrir enlace/ })).toBeNull();
    expect(screen.getByText(/no se puede mostrar aquí/)).toBeInTheDocument();
  });
});
