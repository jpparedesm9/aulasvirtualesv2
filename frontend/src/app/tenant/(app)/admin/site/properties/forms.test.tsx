import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import type { SiteBlock } from '@/lib/site/types';
import type { EditorState } from '../editor-state';
import { Harness } from './test-harness';

let last: EditorState;
const onState = (s: EditorState) => { last = s; };
const props = (): any => last.content.blocks[0]!.props;
const show = (block: SiteBlock, extra: Partial<Parameters<typeof Harness>[0]> = {}) => render(<Harness block={block} onState={onState} {...extra} />);
// Un campo obligatorio añade « (obligatorio)» al nombre accesible.
const named = (name: RegExp | string): RegExp | string => typeof name === 'string' ? new RegExp(`^${name.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}( ?\\(obligatorio\\))?$`) : name;
const tb = (name: RegExp | string) => screen.getByRole('textbox', { name: named(name) });

const hero = (over: Record<string, unknown> = {}): SiteBlock => ({ id: 'h', type: 'hero', props: { title: { es: 'Hola', en: 'Hello' }, subtitle: { es: 'Sub', en: 'Sub en' }, ...over } }) as SiteBlock;

describe('hero form', () => {
  it('edits only the current locale and keeps the others', async () => {
    show(hero());
    await userEvent.type(tb('Título (Español)'), ' mundo');
    expect(props().title).toEqual({ es: 'Hola mundo', en: 'Hello' });
    await userEvent.click(screen.getByRole('tab', { name: /English/ }));
    await userEvent.type(tb('Título (English)'), '!');
    expect(props().title).toEqual({ es: 'Hola mundo', en: 'Hello!' });
  });

  it('removes the key when a non-default locale is cleared (no empty strings)', async () => {
    show(hero(), { initialLocale: 'en' });
    await userEvent.clear(tb('Título (English)'));
    expect(props().title).toEqual({ es: 'Hola' });
    expect('en' in props().title).toBe(false);
  });

  it('shows the required error when the default locale is cleared', async () => {
    show(hero());
    expect(screen.queryByText(/Este campo es obligatorio/)).toBeNull();
    await userEvent.clear(tb('Título (Español)'));
    expect(await screen.findByText(/Este campo es obligatorio/)).toBeInTheDocument();
    expect(tb('Título (Español)')).toBeInvalid();
    expect(props().title.es).toBe('');
    // El resumen del panel lo recoge.
    expect(screen.getByText(/Este bloque tiene 1 error/)).toBeInTheDocument();
  });

  it('shows a character counter near the limit', async () => {
    show(hero({ title: { es: 'a'.repeat(1900) } }), { locales: ['es'] });
    expect(screen.getByText('1900 de 2000 caracteres')).toBeInTheDocument();
  });

  it('counts code points, not UTF-16 units, and flags the excess', async () => {
    show(hero({ title: { es: '😀'.repeat(2001) } }), { locales: ['es'] });
    expect(screen.getByText('Máximo 2000 caracteres.')).toBeInTheDocument();
    expect(screen.getByText('2001 de 2000 caracteres')).toBeInTheDocument();
  });

  it.each([
    ['javascript:x', true],
    ['//evil.com', true],
    ['/courses', false],
    ['https://a.b/c', false],
  ])('validates the button href %s', async (href, bad) => {
    show(hero({ primaryButton: { label: { es: 'Ir' }, href: '/login' } }));
    const group = within(screen.getByRole('group', { name: 'Botón principal' }));
    const input = group.getByRole('textbox', { name: named('Enlace del botón') });
    await userEvent.clear(input);
    await userEvent.type(input, href);
    const msg = 'Introduce una ruta que empiece por / o una URL https://';
    if (bad) expect(group.getByText(msg)).toBeInTheDocument();
    else expect(group.queryByText(msg)).toBeNull();
    expect(props().primaryButton.href).toBe(href);
  });

  it('offers internal pages as suggestions', async () => {
    show(hero({ primaryButton: { label: { es: 'Ir' }, href: 'x' } }));
    const group = within(screen.getByRole('group', { name: 'Botón principal' }));
    await userEvent.click(group.getByRole('button', { name: /\/courses/ }));
    expect(props().primaryButton.href).toBe('/courses');
  });

  it('adds and removes the secondary button, omitting the key (never null)', async () => {
    show(hero());
    expect('secondaryButton' in props()).toBe(false);
    await userEvent.click(screen.getByRole('button', { name: 'Añadir botón secundario' }));
    expect(props().secondaryButton).toMatchObject({ href: '/' });
    expect(props().secondaryButton.label.es).toBeTruthy();
    await userEvent.click(screen.getByRole('button', { name: 'Quitar botón secundario' }));
    expect('secondaryButton' in props()).toBe(false);
    expect(JSON.stringify(last.content)).not.toContain('null');
  });

  it('has an optional background image field', () => {
    show(hero());
    expect(screen.getByRole('group', { name: 'Imagen de fondo' })).toBeInTheDocument();
  });

  it('changes the alignment', async () => {
    show(hero());
    await userEvent.click(screen.getByRole('combobox', { name: 'Alineación' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Derecha' }));
    expect(props().align).toBe('right');
  });

  it('has no axe violations (es)', async () => {
    const { container } = show(hero({ primaryButton: { label: { es: 'Ir' }, href: '/login' } }));
    await expectNoA11yViolations(container);
  });
});

describe('richText form', () => {
  const rt = (): SiteBlock => ({ id: 'r', type: 'richText', props: { markdown: { es: 'Hola' } } });
  it('edits markdown and shows the syntax hint', async () => {
    show(rt());
    expect(screen.getByText(/\*\*negrita\*\*/)).toBeInTheDocument();
    await userEvent.type(tb(/^Texto/), ' **x**');
    expect(props().markdown.es).toBe('Hola **x**');
  });
  it('flags an unsafe markdown link inline', async () => {
    show({ id: 'r', type: 'richText', props: { markdown: { es: '[a](javascript:alert(1))' } } });
    expect(screen.getAllByText(/no admitidos/).length).toBeGreaterThan(0);
  });
});

describe('announcement form', () => {
  const an = (extra = {}): SiteBlock => ({ id: 'a', type: 'announcement', props: { tone: 'info', text: { es: 'Aviso' }, ...extra } });
  it('changes the tone', async () => {
    show(an());
    await userEvent.click(screen.getByRole('combobox', { name: 'Tono' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Advertencia' }));
    expect(props().tone).toBe('warning');
  });
  it('adds and removes the optional link', async () => {
    show(an());
    await userEvent.click(screen.getByRole('button', { name: 'Añadir enlace' }));
    expect(props().link.href).toBe('/');
    await userEvent.click(screen.getByRole('button', { name: 'Quitar enlace' }));
    expect('link' in props()).toBe(false);
  });
});

describe('cta form', () => {
  it('edits title, text and button', async () => {
    show({ id: 'c', type: 'cta', props: { title: { es: 'T' }, text: { es: 'X' }, button: { label: { es: 'Ir' }, href: '/login' } } });
    await userEvent.type(tb('Título (Español)'), '2');
    await userEvent.type(tb('Texto (Español)'), '2');
    await userEvent.type(tb('Texto del botón (Español)'), '2');
    expect(props()).toMatchObject({ title: { es: 'T2' }, text: { es: 'X2' }, button: { label: { es: 'Ir2' }, href: '/login' } });
    expect(screen.queryByRole('button', { name: /Quitar botón/ })).toBeNull();
  });
});

describe('features form', () => {
  const col = (n: number) => ({ icon: 'star', title: { es: `T${n}` }, text: { es: `X${n}` } });
  const feats = (n: number): SiteBlock => ({ id: 'f', type: 'features', props: { columns: Array.from({ length: n }, (_, i) => col(i + 1)) } }) as SiteBlock;
  it('adds a column until 4 and then disables add', async () => {
    show(feats(3));
    await userEvent.click(screen.getByRole('button', { name: 'Añadir columna' }));
    expect(props().columns).toHaveLength(4);
    expect(screen.getByRole('button', { name: 'Añadir columna' })).toBeDisabled();
  });
  it('disables removal at the minimum of 2 and removes above it', async () => {
    show(feats(3));
    await userEvent.click(screen.getByRole('button', { name: 'Quitar columna 3' }));
    expect(props().columns).toHaveLength(2);
    for (const b of screen.getAllByRole('button', { name: /^Quitar columna/ })) expect(b).toBeDisabled();
  });
  it('edits a column text for the current locale only and reorders', async () => {
    show({ id: 'f', type: 'features', props: { columns: [{ icon: 'star', title: { es: 'A', en: 'Aen' }, text: { es: 'a' } }, col(2)] } } as SiteBlock);
    await userEvent.type(screen.getAllByRole('textbox', { name: named('Título (Español)') })[0]!, 'z');
    expect(props().columns[0].title).toEqual({ es: 'Az', en: 'Aen' });
    await userEvent.click(screen.getByRole('button', { name: 'Bajar columna 1' }));
    expect(props().columns[1].title.es).toBe('Az');
  });
  it('selects an icon from the catalogue', async () => {
    show(feats(2));
    await userEvent.click(screen.getAllByRole('combobox', { name: 'Icono' })[0]!);
    await userEvent.click(await screen.findByRole('option', { name: 'Corazón' }));
    expect(props().columns[0].icon).toBe('heart');
  });
  it('has no axe violations (es)', async () => {
    const { container } = show(feats(3));
    await expectNoA11yViolations(container);
  });
});

describe('faq form', () => {
  const item = (n: number) => ({ question: { es: `P${n}` }, answer: { es: `R${n}` } });
  const faq = (n: number): SiteBlock => ({ id: 'q', type: 'faq', props: { items: Array.from({ length: n }, (_, i) => item(i + 1)) } });
  it('cannot remove the last item', () => {
    show(faq(1));
    expect(screen.getByRole('button', { name: 'Quitar pregunta 1' })).toBeDisabled();
  });
  it('adds an item and edits the answer', async () => {
    show(faq(1));
    await userEvent.click(screen.getByRole('button', { name: 'Añadir pregunta' }));
    expect(props().items).toHaveLength(2);
    await userEvent.type(screen.getAllByRole('textbox', { name: named('Respuesta (Español)') })[0]!, '!');
    expect(props().items[0].answer.es).toBe('R1!');
  });
  it('disables add at 50 items', () => {
    show(faq(50));
    expect(screen.getByRole('button', { name: 'Añadir pregunta' })).toBeDisabled();
  });
});

describe('video form', () => {
  const vid = (): SiteBlock => ({ id: 'v', type: 'video', props: { youtubeId: 'dQw4w9WgXcQ', title: { es: 'Vídeo' } } });
  it('parses a YouTube URL into youtubeId and shows it', async () => {
    show(vid());
    const input = tb(/Dirección o identificador/);
    await userEvent.clear(input);
    await userEvent.type(input, 'https://youtu.be/abcdefghijk');
    expect(props().youtubeId).toBe('abcdefghijk');
    expect(screen.getByText('Identificador: abcdefghijk')).toBeInTheDocument();
  });
  it('rejects an invalid address and keeps the last valid id', async () => {
    show(vid());
    const input = tb(/Dirección o identificador/);
    await userEvent.clear(input);
    await userEvent.type(input, 'nope');
    expect(screen.getByText(/No reconocemos ese enlace/)).toBeInTheDocument();
    expect(props().youtubeId).toBe('dQw4w9WgXcQ');
  });
  it('edits the title', async () => {
    show(vid());
    await userEvent.type(tb('Título (Español)'), '2');
    expect(props().title.es).toBe('Vídeo2');
  });
});

describe('loginCard form', () => {
  it('sets and removes the optional title (key omitted)', async () => {
    show({ id: 'l', type: 'loginCard', props: {} });
    await userEvent.type(tb('Título (Español)'), 'Entra');
    expect(props().title).toEqual({ es: 'Entra' });
    await userEvent.clear(tb('Título (Español)'));
    expect('title' in props()).toBe(false);
  });
});

describe('membership form', () => {
  it('sets and removes the optional title (key omitted); price and benefits are not editable here', async () => {
    show({ id: 'm', type: 'membership', props: {} });
    await userEvent.type(tb('Título (Español)'), 'Únete');
    expect(props().title).toEqual({ es: 'Únete' });
    await userEvent.clear(tb('Título (Español)'));
    expect('title' in props()).toBe(false);
    expect(screen.getAllByRole('textbox')).toHaveLength(1);
  });
});

describe('footer form', () => {
  const link = (n: number) => ({ label: { es: `L${n}` }, href: '/' });
  const foot = (n: number): SiteBlock => ({ id: 'ft', type: 'footer', props: { text: { es: 'Pie' }, links: Array.from({ length: n }, (_, i) => link(i + 1)) } });
  it('adds links up to 20 and disables add at the max', async () => {
    show(foot(19));
    await userEvent.click(screen.getByRole('button', { name: 'Añadir enlace' }));
    expect(props().links).toHaveLength(20);
    expect(screen.getByRole('button', { name: 'Añadir enlace' })).toBeDisabled();
  });
  it('removes links down to zero', async () => {
    show(foot(1));
    await userEvent.click(screen.getByRole('button', { name: 'Quitar enlace 1' }));
    expect(props().links).toEqual([]);
  });
  it('sets and removes the optional contact', async () => {
    show(foot(0));
    await userEvent.type(tb('Contacto (Español)'), 'a@b.c');
    expect(props().contact).toEqual({ es: 'a@b.c' });
    await userEvent.clear(tb('Contacto (Español)'));
    expect('contact' in props()).toBe(false);
  });
  it('validates a link href', async () => {
    show(foot(1));
    await userEvent.clear(tb('Enlace'));
    await userEvent.type(tb('Enlace'), 'javascript:x');
    expect(screen.getByText('Introduce una ruta que empiece por / o una URL https://')).toBeInTheDocument();
  });
});

describe('spacer form', () => {
  it('changes the size', async () => {
    show({ id: 's', type: 'spacer', props: { size: 'M' } });
    await userEvent.click(screen.getByRole('radio', { name: 'Grande' }));
    expect(props().size).toBe('L');
  });
});

describe('error summary', () => {
  it('lists the block errors and is an alert only while the set changes', async () => {
    show({ id: 'c', type: 'cta', props: { title: { es: 'T' }, text: { es: 'X' }, button: { label: { es: 'Ir' }, href: '/login' } } });
    expect(screen.queryByText(/Este bloque tiene/)).toBeNull();
    await userEvent.clear(tb('Enlace del botón'));
    const summary = await screen.findByText(/Este bloque tiene 1 error/);
    expect(summary.closest('[role="alert"]')).not.toBeNull();
    await waitFor(() => expect(screen.getByText(/Este bloque tiene 1 error/).closest('[role="alert"]')).toBeNull(), { timeout: 3000 });
    expect(screen.getByText(/Este bloque tiene 1 error/).closest('[role="status"]')).not.toBeNull();
  });
});

describe('fix round: locale cleanup, whitespace, video blur, unsupported locale', () => {
  it('treats whitespace-only text as empty for a non-default locale (removes the key)', async () => {
    show(hero({ title: { es: 'Hola', en: 'x' } }), { initialLocale: 'en' });
    await userEvent.clear(tb('Título (English)'));
    await userEvent.type(tb('Título (English)'), ' ');
    expect(props().title).toEqual({ es: 'Hola' });
  });

  it('drops keys of locales the tenant no longer supports whenever the map is edited', async () => {
    show(hero({ title: { es: 'Hola', fr: 'Salut' } }), { locales: ['es', 'en'] });
    await userEvent.type(tb('Título (Español)'), '!');
    expect(props().title).toEqual({ es: 'Hola!' });
  });

  it('shows a readable message for an unsupported locale issue', () => {
    show(hero({ title: { es: 'Hola', fr: 'Salut' } }), { locales: ['es', 'en'] });
    expect(screen.getByText('Idioma no admitido: fr')).toBeInTheDocument();
  });

  it('reverts an invalid video draft on blur, keeps the error and says the current video is kept', async () => {
    show({ id: 'v', type: 'video', props: { youtubeId: 'dQw4w9WgXcQ', title: { es: 'Vídeo' } } });
    const input = tb(/Dirección o identificador/);
    await userEvent.clear(input);
    await userEvent.type(input, 'nope');
    await userEvent.tab();
    expect(input).toHaveValue('dQw4w9WgXcQ');
    expect(screen.getByText(/se mantiene el vídeo actual/)).toBeInTheDocument();
    await userEvent.clear(input);
    await userEvent.type(input, 'abcdefghijk');
    expect(screen.queryByText(/se mantiene el vídeo actual/)).toBeNull();
  });
});

describe('typing coalesces undo through the panel', () => {
  it('sends one undo entry for a burst of typing in a field', async () => {
    show(hero());
    await userEvent.type(tb('Título (Español)'), ' mundo cruel');
    expect(last.undo).toHaveLength(1);
  });
});

describe('stats form', () => {
  const stat = (n: number) => ({ value: { es: `${n}0` }, label: { es: `L${n}` } });
  const stats = (n: number, extra: Record<string, unknown> = {}): SiteBlock => ({ id: 's', type: 'stats', props: { items: Array.from({ length: n }, (_, i) => stat(i + 1)), ...extra } }) as SiteBlock;
  it('renders the optional title and each figure with its value and label', () => {
    show(stats(3, { title: { es: 'En cifras' } }));
    expect(tb('Título (Español)')).toHaveValue('En cifras');
    expect(screen.getAllByRole('textbox', { name: named('Cifra (Español)') })).toHaveLength(3);
    expect(screen.getAllByRole('textbox', { name: named('Descripción (Español)') })[1]).toHaveValue('L2');
  });
  it('edits a figure for the current locale only', async () => {
    show(stats(2));
    await userEvent.type(screen.getAllByRole('textbox', { name: named('Cifra (Español)') })[0]!, '+');
    expect(props().items[0]).toEqual({ value: { es: '10+' }, label: { es: 'L1' } });
  });
  it('sets and clears the optional title (the key disappears)', async () => {
    show(stats(2));
    expect('title' in props()).toBe(false);
    await userEvent.type(tb('Título (Español)'), 'Cifras');
    expect(props().title).toEqual({ es: 'Cifras' });
    await userEvent.clear(tb('Título (Español)'));
    expect('title' in props()).toBe(false);
  });
  it('adds up to 4 figures and keeps at least 2', async () => {
    show(stats(3));
    await userEvent.click(screen.getByRole('button', { name: 'Añadir cifra' }));
    expect(props().items).toHaveLength(4);
    expect(props().items[3].value.es).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Añadir cifra' })).toBeDisabled();
    await userEvent.click(screen.getByRole('button', { name: 'Quitar cifra 4' }));
    await userEvent.click(screen.getByRole('button', { name: 'Quitar cifra 3' }));
    expect(props().items).toHaveLength(2);
    for (const b of screen.getAllByRole('button', { name: /^Quitar cifra/ })) expect(b).toBeDisabled();
  });
  it('has no axe violations (es)', async () => {
    const { container } = show(stats(3, { title: { es: 'En cifras' } }));
    await expectNoA11yViolations(container);
  });
});

describe('testimonials form', () => {
  const quote = (n: number, extra: Record<string, unknown> = {}) => ({ quote: { es: `Cita ${n}` }, name: { es: `Nombre ${n}` }, ...extra });
  const testimonials = (n: number): SiteBlock => ({ id: 't', type: 'testimonials', props: { items: Array.from({ length: n }, (_, i) => quote(i + 1)) } }) as SiteBlock;
  it('edits the quote and the name', async () => {
    show(testimonials(1));
    await userEvent.type(tb('Testimonio (Español)'), '!');
    await userEvent.type(tb('Nombre (Español)'), 'a');
    expect(props().items[0]).toEqual({ quote: { es: 'Cita 1!' }, name: { es: 'Nombre 1a' } });
  });
  it('sets and clears the optional role per item (never an empty text)', async () => {
    show(testimonials(1));
    await userEvent.type(tb('Cargo o curso (Español)'), 'Egresada');
    expect(props().items[0].role).toEqual({ es: 'Egresada' });
    await userEvent.clear(tb('Cargo o curso (Español)'));
    expect('role' in props().items[0]).toBe(false);
  });
  it('cannot remove the last testimonial and stops adding at 6', async () => {
    show(testimonials(1));
    expect(screen.getByRole('button', { name: 'Quitar testimonio 1' })).toBeDisabled();
    for (let i = 0; i < 5; i++) await userEvent.click(screen.getByRole('button', { name: 'Añadir testimonio' }));
    expect(props().items).toHaveLength(6);
    expect(screen.getByRole('button', { name: 'Añadir testimonio' })).toBeDisabled();
  });
  it('the optional block title can be cleared', async () => {
    show({ id: 't', type: 'testimonials', props: { title: { es: 'Opiniones', en: 'Reviews' }, items: [quote(1)] } } as SiteBlock);
    await userEvent.clear(tb('Título (Español)'));
    expect(props().title).toEqual({ es: '', en: 'Reviews' }); // el idioma por defecto vacío con otro idioma lleno es un error visible
    expect(screen.getByText(/Este campo es obligatorio/)).toBeInTheDocument();
  });
});

describe('split form', () => {
  const split = (extra: Record<string, unknown> = {}): SiteBlock => ({ id: 'p', type: 'split', props: { title: { es: 'Quiénes somos' }, markdown: { es: 'Hola' }, ...extra } }) as SiteBlock;
  it('edits the title and the markdown text (with the syntax hint)', async () => {
    show(split());
    expect(screen.getByText(/\*\*negrita\*\*/)).toBeInTheDocument();
    await userEvent.type(tb('Título (Español)'), '!');
    await userEvent.type(tb(/^Texto/), ' **x**');
    expect(props()).toMatchObject({ title: { es: 'Quiénes somos!' }, markdown: { es: 'Hola **x**' } });
  });
  it('flags unsafe markdown inline', () => {
    show(split({ markdown: { es: '[a](javascript:alert(1))' } }));
    expect(screen.getAllByText(/no admitidos/).length).toBeGreaterThan(0);
  });
  it('changes the image side (default: end)', async () => {
    show(split());
    const side = screen.getByRole('combobox', { name: 'Posición de la imagen' });
    expect(side).toHaveTextContent('A la derecha');
    await userEvent.click(side);
    await userEvent.click(await screen.findByRole('option', { name: 'A la izquierda' }));
    expect(props().imageSide).toBe('start');
  });
  it('adds and removes the optional button', async () => {
    show(split());
    await userEvent.click(screen.getByRole('button', { name: 'Añadir botón' }));
    expect(props().button).toMatchObject({ href: '/' });
    await userEvent.type(within(screen.getByRole('group', { name: 'Botón' })).getByRole('textbox', { name: named('Texto del botón (Español)') }), '!');
    expect(props().button.label.es).toMatch(/!$/);
    await userEvent.click(screen.getByRole('button', { name: 'Quitar botón' }));
    expect('button' in props()).toBe(false);
  });
  it('has an optional image field', async () => {
    show(split());
    expect(await screen.findByRole('group', { name: 'Imagen' })).toBeInTheDocument();
    expect(screen.getByText('Sin imagen se muestra una ilustración del tema.')).toBeInTheDocument();
  });
});

describe('programs form', () => {
  const program = (n: number, extra: Record<string, unknown> = {}) => ({ title: { es: `P${n}` }, text: { es: `X${n}` }, ...extra });
  const programs = (n: number, extra: Record<string, unknown> = {}): SiteBlock => ({ id: 'g', type: 'programs', props: { items: Array.from({ length: n }, (_, i) => program(i + 1)), ...extra } }) as SiteBlock;
  it('edits the optional title and introduction and removes them when cleared', async () => {
    show(programs(1));
    await userEvent.type(screen.getAllByRole('textbox', { name: named('Título (Español)') })[0]!, 'Programas');
    await userEvent.type(tb('Introducción (Español)'), 'Elige');
    expect(props()).toMatchObject({ title: { es: 'Programas' }, text: { es: 'Elige' } });
    await userEvent.clear(tb('Introducción (Español)'));
    expect('text' in props()).toBe(false);
  });
  it('edits an item title and its optional tag', async () => {
    show(programs(2));
    await userEvent.type(screen.getAllByRole('textbox', { name: named('Título (Español)') })[2]!, '!');
    expect(props().items[1].title).toEqual({ es: 'P2!' });
    await userEvent.type(screen.getAllByRole('textbox', { name: named('Etiqueta (Español)') })[0]!, 'Nuevo');
    expect(props().items[0].tag).toEqual({ es: 'Nuevo' });
    await userEvent.clear(screen.getAllByRole('textbox', { name: named('Etiqueta (Español)') })[0]!);
    expect('tag' in props().items[0]).toBe(false);
  });
  it('adds and removes the optional link of an item', async () => {
    show(programs(1));
    await userEvent.click(screen.getByRole('button', { name: 'Añadir enlace' }));
    expect(props().items[0].link).toMatchObject({ href: '/' });
    const group = within(screen.getByRole('group', { name: 'Enlace' }));
    await userEvent.clear(group.getByRole('textbox', { name: named('Enlace') }));
    await userEvent.type(group.getByRole('textbox', { name: named('Enlace') }), '/courses');
    expect(props().items[0].link.href).toBe('/courses');
    await userEvent.click(screen.getByRole('button', { name: 'Quitar enlace' }));
    expect('link' in props().items[0]).toBe(false);
    expect(JSON.stringify(last.content)).not.toContain('null');
  });
  it('keeps between 1 and 8 programs', async () => {
    show(programs(7));
    await userEvent.click(screen.getByRole('button', { name: 'Añadir programa' }));
    expect(props().items).toHaveLength(8);
    expect(screen.getByRole('button', { name: 'Añadir programa' })).toBeDisabled();
    for (let i = 8; i > 1; i--) await userEvent.click(screen.getByRole('button', { name: `Quitar programa ${i}` }));
    expect(props().items).toHaveLength(1);
    expect(screen.getByRole('button', { name: 'Quitar programa 1' })).toBeDisabled();
  });
});
