import type { CourseMaterialDto, MaterialItemDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { act, fireEvent, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { DataSaverProvider } from '@/components/app/data-saver';
import { lockedSection } from '../units/fixtures';
import { ClassroomView } from './classroom-view';

const nav = vi.hoisted(() => ({ query: '' }));
vi.mock('next/navigation', () => ({
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn(), back: vi.fn() }),
  usePathname: () => '/courses/c1/learn',
  useSearchParams: () => new URLSearchParams(nav.query),
  redirect: vi.fn(),
  notFound: vi.fn(),
}));

const base = { sectionId: 's1', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, block: 'RESOURCES', file: null, video: null } as const;
const link = (id: string, title: string, position: number): MaterialItemDto => ({ ...base, id, kind: 'LINK', title, position, link: { url: 'https://example.org/' + id } });
const material: CourseMaterialDto = { courseId: 'c1', canEdit: false, sections: [
  { id: 's1', title: 'Unidad 1', summary: 'Lo esencial.', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [link('a', 'Primero', 0), link('b', 'Segundo', 1), link('c', 'Tercero', 2)] },
] };
const progress = (over: object = {}) => ({ tracked: true, course: { done: 1, total: 3, percent: 33 },
  sections: [{ sectionId: 's1', counts: { done: 1, total: 3, percent: 33 } }],
  items: [{ itemId: 'a', completed: true, position: 0 }, { itemId: 'b', completed: false, position: 20 }], ...over });

function mockApi(opts: { material?: CourseMaterialDto; progress?: object | 'error' } = {}) {
  const calls: string[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    calls.push(`${init?.method ?? 'GET'} ${url}`);
    if (url.includes('/material?view=student')) return Response.json(opts.material ?? material);
    if (url.endsWith('/progress')) return opts.progress === 'error' ? new Response('{}', { status: 500 }) : Response.json(opts.progress ?? progress());
    if (url.includes('/complete')) return Response.json({ itemId: 'x', completed: true, position: 0 });
    return Response.json({});
  });
  return calls;
}

describe('ClassroomView', () => {
  beforeEach(() => { vi.restoreAllMocks(); nav.query = ''; });

  it('abre en el ítem «Continuar» y muestra el progreso del curso', async () => {
    mockApi();
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByRole('heading', { name: 'Segundo', level: 2 })).toBeInTheDocument();
    expect(screen.getByRole('progressbar', { name: /Progreso del curso/ })).toHaveAttribute('aria-valuenow', '33');
  });

  it('el título del curso es un bloque que se recorta por sí mismo, de al menos 24 px: un título largo no se sale de su caja (reflow a 320 px)', async () => {
    mockApi();
    render(<ClassroomView courseId="c1" courseTitle="Un curso con un nombre larguísimo que en una pantalla estrecha no cabe en una sola línea" />);
    await screen.findByRole('heading', { name: 'Segundo', level: 2 });
    const title = screen.getByRole('link', { name: /Un curso con un nombre larguísimo/ });
    expect(title).toHaveClass('block', 'truncate', 'py-1');
    expect(screen.getByRole('heading', { level: 1 })).not.toHaveClass('truncate');
  });

  it('con el ahorro de datos activo la cabecera del aula lleva la marca (sin AppShell no había ninguna)', async () => {
    mockApi();
    render(<DataSaverProvider initial={{ pref: 'on', active: true }}><ClassroomView courseId="c1" courseTitle="Curso Inicial" /></DataSaverProvider>);
    await screen.findByRole('heading', { name: 'Segundo', level: 2 });
    expect(screen.getAllByRole('banner')[0]).toContainElement(screen.getByText('Ahorro de datos activo'));
  });

  it('sin el modo activo la cabecera no lleva marca', async () => {
    mockApi();
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    await screen.findByRole('heading', { name: 'Segundo', level: 2 });
    expect(screen.queryByText('Ahorro de datos activo')).toBeNull();
  });

  it('el primer Tab enfoca el enlace de salto al contenido', async () => {
    mockApi();
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    await screen.findByRole('heading', { name: 'Segundo', level: 2 });
    await userEvent.tab();
    expect(screen.getByRole('link', { name: 'Saltar al contenido' })).toHaveFocus();
    expect(screen.getByRole('link', { name: 'Saltar al contenido' })).toHaveAttribute('href', '#main');
    expect(screen.getByRole('main')).toHaveAttribute('id', 'main');
  });

  it('la cabecera lleva la marca hacia la página principal, «Volver a la unidad» del ítem y el título del curso hacia la ficha', async () => {
    mockApi();
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" brand={{ name: 'Instituto Aurora' }} />);
    await screen.findByRole('heading', { name: 'Segundo', level: 2 });
    expect(screen.getByRole('link', { name: 'Instituto Aurora' })).toHaveAttribute('href', '/');
    // Se vuelve a la unidad del ítem que se ve, no a la portada del curso.
    expect(screen.getByRole('link', { name: /Volver a Unidad 1/ })).toHaveAttribute('href', '/courses/c1/units/s1');
    expect(screen.queryByRole('link', { name: /Volver al curso/ })).toBeNull();
    expect(within(screen.getByRole('heading', { level: 1 })).getByRole('link', { name: 'Curso Inicial' })).toHaveAttribute('href', '/courses/c1');
  });

  it('en la vista previa el regreso a la unidad y los enlaces del índice conservan ?preview=1', async () => {
    nav.query = 'preview=1';
    mockApi();
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    await screen.findByRole('heading', { name: 'Segundo', level: 2 });
    expect(screen.getByRole('link', { name: /Volver a Unidad 1/ })).toHaveAttribute('href', '/courses/c1/units/s1?preview=1');
    expect(within(screen.getByRole('navigation', { name: 'Contenido del curso' })).getByRole('link', { name: 'Abrir la página de Unidad 1' })).toHaveAttribute('href', '/courses/c1/units/s1?preview=1');
  });

  it('el índice de cada unidad enlaza a su página', async () => {
    mockApi();
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    await screen.findByRole('heading', { name: 'Segundo', level: 2 });
    expect(within(screen.getByRole('navigation', { name: 'Contenido del curso' })).getByRole('link', { name: 'Abrir la página de Unidad 1' })).toHaveAttribute('href', '/courses/c1/units/s1');
  });

  it('?item abre ese ítem y uno desconocido cae a «Continuar»', async () => {
    nav.query = 'item=c';
    mockApi();
    const { unmount } = render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByRole('heading', { name: 'Tercero', level: 2 })).toBeInTheDocument();
    unmount();
    nav.query = 'item=zzz';
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByRole('heading', { name: 'Segundo', level: 2 })).toBeInTheDocument();
  });

  it('cambia de ítem con Siguiente/Anterior sin recargar', async () => {
    mockApi();
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    await screen.findByRole('heading', { name: 'Segundo', level: 2 });
    await userEvent.click(screen.getByRole('button', { name: /Siguiente/ }));
    expect(await screen.findByRole('heading', { name: 'Tercero', level: 2 })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Siguiente/ })).toBeDisabled();
    await userEvent.click(screen.getByRole('button', { name: /Anterior/ }));
    expect(await screen.findByRole('heading', { name: 'Segundo', level: 2 })).toBeInTheDocument();
  });

  it('sin contenido publicado muestra el estado vacío', async () => {
    mockApi({ material: { ...material, sections: [] } });
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByText('Todavía no hay contenido')).toBeInTheDocument();
  });

  it('el antetítulo del artículo es «Unidad n · apartado»', async () => {
    // Título propio: el antetítulo lleva siempre el número («Unidad 2»), nunca el título de la unidad.
    const two = { ...material.sections[0]!, id: 's2', title: 'Funciones lineales', position: 1, items: [{ ...link('d', 'Cuarto', 0), sectionId: 's2', block: 'RESOURCES' as const }] };
    mockApi({ material: { ...material, sections: [material.sections[0]!, two] }, progress: progress({ items: [] }) });
    nav.query = 'item=d';
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByRole('heading', { name: 'Cuarto', level: 2 })).toBeInTheDocument();
    expect(screen.getByText('Unidad 2 · Recursos de aprendizaje', { selector: 'p' })).toBeInTheDocument();
    expect(screen.queryByText(/Funciones lineales · /)).toBeNull();
    // El título propio sigue en el índice.
    expect(screen.getAllByText('Funciones lineales').length).toBeGreaterThan(0);
  });

  it('«Siguiente» sigue el orden del índice por apartado y no entra en una unidad programada', async () => {
    const [first] = material.sections;
    const mixed = { ...first!, items: [link('a', 'Primero', 0), { ...link('x', 'Actividad', 1), block: 'ACTIVITIES' as const }, link('b', 'Segundo', 2)] };
    const locked = { ...lockedSection('s2', 'Unidad 2', 1, '2030-01-01T00:00:00Z'), items: [{ ...link('z', 'Oculto', 0), sectionId: 's2' }] };
    mockApi({ material: { ...material, sections: [mixed, locked] } });
    nav.query = 'item=a';
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByRole('heading', { name: 'Primero', level: 2 })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: /Siguiente/ }));
    expect(await screen.findByRole('heading', { name: 'Segundo', level: 2 })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: /Siguiente/ }));
    expect(await screen.findByRole('heading', { name: 'Actividad', level: 2 })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Siguiente/ })).toBeDisabled();
  });

  it('si falla el progreso el aula funciona sin barra', async () => {
    mockApi({ progress: 'error' });
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByRole('heading', { name: 'Primero', level: 2 })).toBeInTheDocument();
    expect(screen.queryByRole('progressbar')).toBeNull();
  });

  it('la vista previa muestra el banner y no registra nada', async () => {
    nav.query = 'preview=1';
    const calls = mockApi({ progress: progress({ tracked: false, items: [] }) });
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByText(/Vista previa/)).toBeInTheDocument();
    await screen.findByRole('heading', { name: 'Primero', level: 2 });
    await new Promise((r) => setTimeout(r, 50));
    expect(calls.some((c) => c.includes('/material?view=student'))).toBe(true);
    expect(calls.filter((c) => c.startsWith('PUT') || c.includes('/complete'))).toEqual([]);
  });

  it('con ?preview=1 y progreso registrado (estudiante) no muestra el aviso de que no se registra', async () => {
    nav.query = 'preview=1';
    mockApi();
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    await screen.findByRole('heading', { name: 'Segundo', level: 2 });
    expect(screen.queryByText(/Vista previa/)).toBeNull();
  });

  it('si el ítem mostrado desaparece del material, el aula pasa una vez al nuevo destino y no encadena finalizaciones', async () => {
    let ids = ['a', 'b', 'c', 'd', 'e'];
    const done = new Set<string>(['a']);
    const completes: string[] = [];
    const mat = (): CourseMaterialDto => ({ ...material, sections: [{ ...material.sections[0]!, items: ids.map((id, i) => link(id, id.toUpperCase(), i)) }] });
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      if (url.includes('/material?view=student')) return Response.json(mat());
      if (url.endsWith('/progress')) {
        return Response.json({ tracked: true, course: { done: done.size, total: ids.length, percent: 0 }, sections: [],
          items: [...done].map((itemId) => ({ itemId, completed: true, position: 0 })) });
      }
      const m = url.match(/items\/(\w+)\/progress\/complete/);
      if (m && init?.method === 'POST') { done.add(m[1]!); completes.push(m[1]!); return Response.json({ itemId: m[1], completed: true, position: 0 }); }
      return Response.json({});
    });
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByRole('heading', { name: 'B', level: 2 })).toBeInTheDocument();
    await waitFor(() => expect(completes).toEqual(['b']));
    await new Promise((r) => setTimeout(r, 100));
    ids = ['a', 'c', 'd', 'e'];
    await act(async () => { window.dispatchEvent(new Event('visibilitychange')); window.dispatchEvent(new Event('focus')); });
    expect(await screen.findByRole('heading', { name: 'C', level: 2 })).toBeInTheDocument();
    await waitFor(() => expect(completes).toEqual(['b', 'c']));
    await new Promise((r) => setTimeout(r, 400));
    expect(completes).toEqual(['b', 'c']);
    expect(screen.getByRole('heading', { name: 'C', level: 2 })).toBeInTheDocument();
  });

  it('al elegir un ítem desde el índice móvil el foco queda en el título, no en el botón del índice', async () => {
    mockApi();
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    await screen.findByRole('heading', { name: 'Segundo', level: 2 });
    const [trigger] = screen.getAllByRole('button', { name: 'Contenido del curso' });
    await userEvent.click(trigger!);
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(within(dialog).getByRole('button', { name: /Tercero/ }));
    await waitFor(() => expect(screen.getByRole('heading', { name: 'Tercero', level: 2 })).toHaveFocus());
  });

  it('no tiene violaciones de accesibilidad con progreso y un ítem actual', async () => {
    mockApi();
    const { container } = render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    await screen.findByRole('heading', { name: 'Segundo', level: 2 });
    await expectNoA11yViolations(container);
  });

  it('el progreso llega después del material: no se muestra el primer ítem antes del correcto', async () => {
    let release: () => void = () => undefined;
    const gate = new Promise<void>((r) => { release = r; });
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/material?view=student')) return Response.json(material);
      if (url.endsWith('/progress')) { await gate; return Response.json(progress()); }
      return Response.json({});
    });
    const { container } = render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    await waitFor(() => expect(container.querySelector('[aria-busy="true"]')).not.toBeNull());
    await new Promise((r) => setTimeout(r, 50));
    expect(screen.queryByRole('heading', { name: 'Primero', level: 2 })).toBeNull();
    release();
    expect(await screen.findByRole('heading', { name: 'Segundo', level: 2 })).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Primero', level: 2 })).toBeNull();
  });

  it('al completarse el ítem abierto no avanza solo al siguiente', async () => {
    let completed = false;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/material?view=student')) return Response.json(material);
      if (url.endsWith('/progress')) {
        return Response.json(completed
          ? progress({ items: [{ itemId: 'a', completed: true, position: 0 }, { itemId: 'b', completed: true, position: 0 }] })
          : progress({ items: [{ itemId: 'a', completed: true, position: 0 }] }));
      }
      if (url.includes('/complete')) { completed = true; return Response.json({ itemId: 'b', completed: true, position: 0 }); }
      return Response.json({});
    });
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByRole('heading', { name: 'Segundo', level: 2 })).toBeInTheDocument();
    await waitFor(() => expect(completed).toBe(true));
    await new Promise((r) => setTimeout(r, 100));
    expect(screen.getByRole('heading', { name: 'Segundo', level: 2 })).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Tercero', level: 2 })).toBeNull();
  });
});

describe('ClassroomView — contenido real de cada tipo', () => {
  beforeEach(() => { vi.restoreAllMocks(); nav.query = ''; });

  const full = (id: string, over: Partial<MaterialItemDto>): MaterialItemDto => ({ ...base, id, kind: 'LINK', title: id, link: null, ...over } as MaterialItemDto);
  const yt = full('v1', { kind: 'VIDEO', title: 'Clase grabada', position: 0,
    video: { videoId: 'mv1', provider: 'YOUTUBE', externalId: 'abc', status: 'READY', durationSeconds: null, thumbnailUrl: null, embedUrl: 'https://www.youtube-nocookie.com/embed/abc' } });
  const pdf = full('f1', { kind: 'FILE', title: 'Guía', position: 1, file: { assetId: 'a1', filename: 'guia.pdf', contentType: 'application/pdf', sizeBytes: 2048 } });
  const lnk = full('l1', { kind: 'LINK', title: 'Álgebra en línea', position: 2, link: { url: 'https://example.org/algebra' } });
  const forum = full('fo1', { kind: 'FORUM', title: 'Debate semanal', position: 3 });
  const s3 = full('v2', { kind: 'VIDEO', title: 'Clase S3', position: 4,
    video: { videoId: 'mv2', provider: 'S3', externalId: 'k', status: 'READY', durationSeconds: 600, thumbnailUrl: null, embedUrl: null } });
  const mixed: CourseMaterialDto = { courseId: 'c1', canEdit: false, sections: [
    { id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [yt, pdf, lnk, forum, s3] },
  ] };
  const noProgress = { tracked: false, course: { done: 0, total: 5, percent: 0 }, sections: [], items: [] };

  function mockMixed(calls: string[] = []) {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      calls.push(url);
      if (url.includes('/material?view=student')) return Response.json(mixed);
      if (url.endsWith('/progress')) return Response.json(noProgress);
      if (url.includes('disposition=inline')) return Response.json({ url: 'https://s3.test/guia.pdf?inline' });
      if (url.includes('disposition=attachment')) return Response.json({ url: 'https://s3.test/guia.pdf?attachment' });
      if (url.endsWith('/items/v2/playback')) return Response.json({ type: 'file', url: 'https://s3.test/clase.mp4?sig', embedUrl: null, expiresAt: null });
      if (url.includes('/forum/video/by-item/')) return new Response(JSON.stringify({ status: 404, code: 'NOT_FOUND' }), { status: 404, headers: { 'content-type': 'application/problem+json' } });
      return Response.json({});
    });
  }

  it('recorre YouTube, PDF en línea con descarga, enlace externo y foro con Siguiente', async () => {
    const calls: string[] = [];
    mockMixed(calls);
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByRole('heading', { name: 'Clase grabada', level: 2 })).toBeInTheDocument();
    expect(screen.getByTitle('Vídeo: Clase grabada')).toHaveAttribute('src', 'https://www.youtube-nocookie.com/embed/abc');
    expect(screen.getByText('1 de 5')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Anterior/ })).toBeDisabled();

    await userEvent.click(screen.getByRole('button', { name: /Siguiente/ }));
    expect(await screen.findByTitle('Documento: Guía')).toHaveAttribute('src', 'https://s3.test/guia.pdf?inline');
    await userEvent.click(screen.getByRole('button', { name: 'Descargar' }));
    await waitFor(() => expect(click).toHaveBeenCalled());
    expect(calls.some((u) => u.endsWith('/bff/tenant/items/f1/file?disposition=attachment'))).toBe(true);

    await userEvent.click(screen.getByRole('button', { name: /Siguiente/ }));
    const open = await screen.findByRole('link', { name: /Abrir enlace/ });
    expect(open).toHaveAttribute('href', 'https://example.org/algebra');
    expect(open).toHaveAttribute('rel', 'noopener noreferrer');

    await userEvent.click(screen.getByRole('button', { name: /Siguiente/ }));
    expect(await screen.findByRole('link', { name: 'Ir al foro' })).toHaveAttribute('href', '/courses/c1/community/activities/fo1');
  });

  it('?item=&t= abre el vídeo S3 en el segundo indicado', async () => {
    nav.query = 'item=v2&t=222';
    mockMixed();
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByRole('heading', { name: 'Clase S3', level: 2 })).toBeInTheDocument();
    const el = (await screen.findByLabelText('Vídeo: Clase S3')) as HTMLVideoElement;
    expect(el.currentTime).toBe(0);
    fireEvent.loadedMetadata(el);
    expect(el.currentTime).toBe(222);
  });

  it('un t no válido se ignora y el vídeo empieza en 0', async () => {
    nav.query = 'item=v2&t=-5';
    mockMixed();
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    const el = (await screen.findByLabelText('Vídeo: Clase S3')) as HTMLVideoElement;
    fireEvent.loadedMetadata(el);
    expect(el.currentTime).toBe(0);
  });

  it('el t solo aplica al ítem del enlace: otro ítem del aula no hereda el segundo', async () => {
    nav.query = 'item=f1&t=222';
    mockMixed();
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByRole('heading', { name: 'Guía', level: 2 })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: /Clase S3/ }));
    const el = (await screen.findByLabelText('Vídeo: Clase S3')) as HTMLVideoElement;
    fireEvent.loadedMetadata(el);
    expect(el.currentTime).toBe(0);
  });
});

