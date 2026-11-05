import type { CourseMaterialDto, MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { ContentEditor } from './content-editor';

type Call = { url: string; method: string; body?: unknown };
const forum = (over: Partial<MaterialItemDto> = {}): MaterialItemDto => ({ id: 'f1', sectionId: 's1', kind: 'FORUM', block: 'ACTIVITIES', title: 'Debate del módulo', position: 0, status: 'PUBLISHED', publishAt: null,
  visibleToStudents: true, file: null, link: null, video: null, ...over });
const section = (id: string, title: string, position: number, items: MaterialItemDto[]): MaterialSectionDto => ({ id, title, summary: '', position, status: 'DRAFT', publishAt: null, visibleToStudents: false, items });
const material = (items: MaterialItemDto[] = []): CourseMaterialDto => ({ courseId: 'c1', canEdit: true, sections: [section('s1', 'Unidad 1', 0, items)] });

function mockApi(calls: Call[], data: CourseMaterialDto = material(), post: () => Response = () => Response.json({ spaceId: 'sp1', itemId: 'f9' }, { status: 201 })) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = init?.method ?? 'GET';
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (method === 'GET' && url.endsWith('/material')) return Response.json(data);
    if (method === 'GET' && url.endsWith('/material/quota')) return Response.json({ fileBytesUsed: 0, fileBytesLimit: 100, maxFileBytes: 50 });
    if (method === 'POST' && url.endsWith('/forum/activities')) return post();
    return Response.json({});
  });
}

async function openForum() {
  await userEvent.click(await screen.findByRole('button', { name: 'Agregar a «Unidad 1»' }));
  await userEvent.click(await screen.findByRole('menuitem', { name: 'Foro' }));
  return screen.findByRole('dialog');
}

describe('AddForumDialog', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('addMenuOffersForum', async () => {
    mockApi([]);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Agregar a «Unidad 1»' }));
    expect(await screen.findByRole('menuitem', { name: 'Foro' })).toBeInTheDocument();
  });

  it('forumDialogValidatesDatesAndPrompt', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openForum();
    await userEvent.type(within(dialog).getByRole('textbox', { name: /Título/ }), 'Debate');
    // Consigna vacía.
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear foro' }));
    expect(await within(dialog).findByText('Escribe la consigna.')).toBeInTheDocument();
    // Consigna con HTML crudo (misma regla que el servidor).
    await userEvent.type(await within(dialog).findByRole('textbox', { name: 'Consigna' }), 'hola <script>');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear foro' }));
    expect(await within(dialog).findByText(/no admite «<» seguido de una letra/)).toBeInTheDocument();
    // Cierre anterior a la fecha límite.
    await userEvent.clear(within(dialog).getByRole('textbox', { name: 'Consigna' }));
    await userEvent.type(within(dialog).getByRole('textbox', { name: 'Consigna' }), 'Discutan');
    fireEvent.change(within(dialog).getByLabelText('Fecha límite'), { target: { value: '2030-05-10T10:00' } });
    fireEvent.change(within(dialog).getByLabelText('Cierre'), { target: { value: '2030-05-09T10:00' } });
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear foro' }));
    expect(await within(dialog).findByText('El cierre no puede ser anterior a la fecha límite.')).toBeInTheDocument();
    expect(calls.some((c) => c.method === 'POST')).toBe(false);
    // Cierre igual a la fecha límite: válido.
    fireEvent.change(within(dialog).getByLabelText('Cierre'), { target: { value: '2030-05-10T10:00' } });
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear foro' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'POST')).toBe(true));
  });

  it('describes every policy and passes axe', async () => {
    mockApi([]);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openForum();
    for (const text of ['Como el muro del curso', 'solo responden, no abren temas', 'exactamente un tema', 'solo después de publicar la suya']) {
      expect(within(dialog).getByText(new RegExp(text))).toBeInTheDocument();
    }
    expect(within(dialog).getByRole('radio', { name: /Abierto/ })).toBeChecked();
    await screen.findByRole('textbox', { name: 'Consigna' });
    await expectNoA11yViolations(dialog);
  });

  it('forumDialogCreatesActivityAndClosesWithFocusBack', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openForum();
    await userEvent.type(within(dialog).getByRole('textbox', { name: /Título/ }), '  Debate del módulo ');
    await userEvent.type(await within(dialog).findByRole('textbox', { name: 'Consigna' }), 'Discutan **el caso**');
    await userEvent.click(within(dialog).getByRole('radio', { name: /Responde primero/ }));
    await userEvent.click(within(dialog).getByRole('checkbox', { name: /Permitir aceptar respuestas/ }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear foro' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(calls).toContainEqual({ url: '/bff/tenant/courses/c1/forum/activities', method: 'POST',
      body: { sectionId: 's1', title: 'Debate del módulo', prompt: 'Discutan **el caso**', policy: 'RESPOND_FIRST', acceptAnswers: true, dueAt: null, closeAt: null, block: 'RESOURCES' } });
    expect(screen.getByRole('button', { name: 'Agregar a «Unidad 1»' })).toHaveFocus();
    // La lista del material se vuelve a pedir.
    await waitFor(() => expect(calls.filter((c) => c.method === 'GET' && c.url.endsWith('/material')).length).toBeGreaterThan(1));
  });

  it('shows the translated policy error and keeps the dialog open', async () => {
    mockApi([], material(), () => Response.json({ type: 'about:blank', title: 'x', status: 409, code: 'FORUM_POLICY' }, { status: 409, headers: { 'content-type': 'application/problem+json' } }));
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openForum();
    await userEvent.type(within(dialog).getByRole('textbox', { name: /Título/ }), 'Debate');
    await userEvent.type(await within(dialog).findByRole('textbox', { name: 'Consigna' }), 'Consigna');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear foro' }));
    expect(await within(dialog).findByRole('alert')).toHaveTextContent(/reglas de este foro/);
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });
});

describe('FORUM items in the editor', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('forumItemShowsBadgeAndLinksToActivity', async () => {
    mockApi([], material([forum()]));
    const { container } = render(<ContentEditor courseId="c1" timezone="UTC" />);
    const link = await screen.findByRole('link', { name: 'Abrir el foro «Debate del módulo»' });
    expect(link).toHaveAttribute('href', '/courses/c1/community/activities/f1');
    expect(screen.getByText('Foro', { selector: '.sr-only' })).toBeInTheDocument();
    expect(screen.getAllByText('Publicado').length).toBeGreaterThan(0);
    await expectNoA11yViolations(container);
  });
});
