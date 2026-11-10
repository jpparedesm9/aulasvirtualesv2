import { cleanup } from '@testing-library/react';
import { MAX_BLOCKS } from './editor-state';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import type { SiteBlock, SiteHomeAdmin } from '@/lib/site/types';
import { SiteEditor } from './site-editor';
import { COURSES, mockCourses, uuid } from './properties/test-courses';
import { FakeXhr, mockSiteUploads, pngFile } from './properties/test-upload';

// El panel de propiedades es una pieza diferida: se precarga para que la primera selección no dependa de la transformación de Vite.
beforeAll(async () => { await import('./properties/block-panel'); });

const hero = (id: string, title: string): SiteBlock => ({ id, type: 'hero', props: { title: { es: title }, subtitle: { es: 'Sub' } } });
const text = (id: string, markdown: string): SiteBlock => ({ id, type: 'richText', props: { markdown: { es: markdown } } });
const footer = (id: string, t: string): SiteBlock => ({ id, type: 'footer', props: { text: { es: t }, links: [] } });
const BASE: SiteBlock[] = [hero('b1', 'Hola'), text('b2', 'Texto uno'), footer('b3', 'Pie')];

function renderEditor(blocks: SiteBlock[] = BASE, { inMain = false, assets = {} }: { inMain?: boolean; assets?: Record<string, string> } = {}) {
  // Ya se publicó alguna vez: un borrador vacío no arranca con la portada de ejemplo.
  const initial: SiteHomeAdmin = { draft: { schemaVersion: 1, blocks }, draftVersion: 1, publishedVersion: 1, publishedAt: null, dirty: false, showToSignedIn: false, assets };
  const editor = <SiteEditor initial={initial} defaultLocale="es" locales={['es', 'en']} tenantName="Instituto Demo" />;
  return render(inMain ? <main>{editor}</main> : editor);
}
const order = () => Array.from(document.querySelectorAll('[data-canvas-block]')).map((el) => el.getAttribute('data-canvas-block'));
const types = () => Array.from(document.querySelectorAll('[data-canvas-block]')).map((el) => el.getAttribute('data-type'));
const palette = () => within(screen.getByRole('region', { name: 'Añadir bloque' }));
const canvas = () => within(screen.getByRole('region', { name: 'Vista previa de la portada' }));
const row = (name: string) => screen.getByRole('button', { name });
const pick = (id: string) => document.querySelector(`[data-canvas-block="${id}"]`) as HTMLElement;

describe('SiteEditor — paleta y lienzo', () => {
  // La columna izquierda se desplaza por su cuenta (`overflow-y-auto` recorta también en horizontal): sin holgura a los cuatro lados el anillo de foco
  // (contorno de 2 px + separación de 2 px) de los controles de los bordes, como el asa «Reordenar» del primer bloque, queda cortado.
  it('la columna con la paleta y el esquema deja holgura para el anillo de foco en sus cuatro lados, también al desplazarse hasta un control', () => {
    renderEditor();
    const column = screen.getByRole('region', { name: 'Añadir bloque' }).parentElement!;
    expect(column).toHaveClass('lg:-m-2', 'lg:p-2', 'lg:scroll-p-2');
  });

  it('adding a hero selects it and shows it in the canvas', async () => {
    renderEditor([]);
    expect(canvas().getByText('La página está vacía. Añade un bloque desde la paleta.')).toBeInTheDocument();
    await userEvent.click(palette().getByRole('button', { name: /^Héroe/ }));
    expect(canvas().getByRole('heading', { name: 'Bienvenido a tu aula virtual' })).toBeInTheDocument();
    expect(row('Héroe: Bienvenido a tu aula virtual')).toHaveAttribute('aria-current', 'true');
    expect(types()).toEqual(['hero']);
    expect(document.querySelector('[data-canvas-block][aria-current="true"]')).not.toBeNull();
    expect(screen.getByText('Se añadió «Héroe: Bienvenido a tu aula virtual» en la posición 1 de 1.')).toBeInTheDocument();
  });

  it('inserts after the selected block, or at the end when nothing is selected', async () => {
    renderEditor();
    await userEvent.click(palette().getByRole('button', { name: /^Aviso/ }));
    expect(types()).toEqual(['hero', 'richText', 'footer', 'announcement']);
    await userEvent.click(row('Héroe: Hola'));
    await userEvent.click(palette().getByRole('button', { name: /^Preguntas frecuentes/ }));
    expect(types()).toEqual(['hero', 'faq', 'richText', 'footer', 'announcement']);
  });

  it.each([['Cifras', 'stats'], ['Programas', 'programs'], ['Texto e imagen', 'split'], ['Testimonios', 'testimonials']])('adds a %s block without a seed dialog, valid and selected', async (name, type) => {
    renderEditor([]);
    await userEvent.click(palette().getByRole('button', { name: new RegExp(`^${name}`) }));
    expect(types()).toEqual([type]);
    expect(document.querySelector('[data-canvas-block][aria-current="true"]')).not.toBeNull();
    expect(screen.queryByText('tiene errores')).toBeNull();
  });

  it('lists every type: image and featured courses now have their seed dialog', () => {
    renderEditor();
    const names = palette().getAllByRole('button').map((b) => b.textContent ?? '');
    expect(names.some((n) => n.startsWith('Vídeo'))).toBe(true);
    expect(names.some((n) => n.startsWith('Imagen'))).toBe(true);
    expect(names.some((n) => n.startsWith('Cursos destacados'))).toBe(true);
    for (const name of ['Cifras', 'Programas', 'Texto e imagen', 'Testimonios']) expect(names.some((n) => n.startsWith(name)), name).toBe(true);
    expect(names).toHaveLength(17);
  });

  describe('video seed dialog', () => {
    it('rejects an invalid address, then accepts a YouTube URL and adds the block', async () => {
      renderEditor();
      await userEvent.click(palette().getByRole('button', { name: /^Vídeo/ }));
      const dialog = await screen.findByRole('dialog', { name: 'Añadir vídeo' });
      await userEvent.type(within(dialog).getByRole('textbox', { name: /Dirección o identificador/ }), 'esto no es un enlace');
      await userEvent.click(within(dialog).getByRole('button', { name: 'Añadir vídeo' }));
      expect(within(dialog).getByText(/No reconocemos ese enlace/)).toBeInTheDocument();
      expect(types()).toEqual(['hero', 'richText', 'footer']);

      const input = within(dialog).getByRole('textbox', { name: /Dirección o identificador/ });
      await userEvent.clear(input);
      await userEvent.type(input, 'https://youtu.be/dQw4w9WgXcQ');
      await userEvent.click(within(dialog).getByRole('button', { name: 'Añadir vídeo' }));
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      expect(types()).toEqual(['hero', 'richText', 'footer', 'video']);
      expect(document.querySelector('iframe[src*="dQw4w9WgXcQ"]')).not.toBeNull();
      await waitFor(() => expect(row('Vídeo: Vídeo de presentación')).toHaveFocus());
    });

    it('accepts a bare 11-character id and cancelling adds nothing', async () => {
      renderEditor([]);
      await userEvent.click(palette().getByRole('button', { name: /^Vídeo/ }));
      let dialog = await screen.findByRole('dialog');
      await userEvent.click(within(dialog).getByRole('button', { name: 'Cerrar' }));
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      expect(types()).toEqual([]);
      await userEvent.click(palette().getByRole('button', { name: /^Vídeo/ }));
      dialog = await screen.findByRole('dialog');
      await userEvent.type(within(dialog).getByRole('textbox'), 'dQw4w9WgXcQ{Enter}');
      await waitFor(() => expect(types()).toEqual(['video']));
    });
  });

  describe('reordering', () => {
    it('Subir/Bajar buttons announce the new position and reorder the canvas', async () => {
      renderEditor();
      await userEvent.click(screen.getByRole('button', { name: 'Bajar «Héroe: Hola»' }));
      expect(screen.getByText('«Héroe: Hola»: posición 2 de 3.')).toBeInTheDocument();
      expect(order()).toEqual(['b2', 'b1', 'b3']);
      expect(screen.getByRole('button', { name: 'Bajar «Héroe: Hola»' })).toHaveFocus();
      await userEvent.click(screen.getByRole('button', { name: 'Subir «Pie de página: Pie»' }));
      expect(order()).toEqual(['b2', 'b3', 'b1']);
    });

    it('the keyboard handle announces and reorders too', async () => {
      renderEditor();
      screen.getByRole('button', { name: 'Reordenar «Héroe: Hola»' }).focus();
      await userEvent.keyboard(' {ArrowDown} ');
      expect(screen.getByText('«Héroe: Hola» soltado en la posición 2 de 3.')).toBeInTheDocument();
      expect(order()).toEqual(['b2', 'b1', 'b3']);
      expect(screen.getByRole('button', { name: 'Reordenar «Héroe: Hola»' })).toHaveFocus();
    });
  });

  describe('block actions', () => {
    it('shows a hint when nothing is selected and the actions when a block is', async () => {
      renderEditor();
      const aside = screen.getByRole('region', { name: 'Propiedades del bloque' });
      expect(within(aside).getByText(/Selecciona un bloque/)).toBeInTheDocument();
      expect(within(aside).queryByRole('button', { name: 'Duplicar' })).toBeNull();
      await userEvent.click(row('Texto: Texto uno'));
      expect(within(aside).getByText('Bloque: Texto')).toBeInTheDocument();
      for (const name of ['Duplicar', 'Ocultar', 'Eliminar']) expect(within(aside).getByRole('button', { name })).toBeInTheDocument();
    });

    it('selects from the canvas with the mouse and with the keyboard', async () => {
      renderEditor();
      await userEvent.click(pick('b2'));
      expect(row('Texto: Texto uno')).toHaveAttribute('aria-current', 'true');
      pick('b3').focus();
      await userEvent.keyboard('{Enter}');
      expect(row('Pie de página: Pie')).toHaveAttribute('aria-current', 'true');
      await userEvent.keyboard(' ');
      expect(row('Pie de página: Pie')).toHaveAttribute('aria-current', 'true');
    });

    it('wraps block content in an inert subtree (jsdom cannot prove non-tabbability; this checks the markup contract)', () => {
      renderEditor([hero('h', 'Con botón')].map((b) => ({ ...b, props: { ...b.props, primaryButton: { label: { es: 'Entrar' }, href: '/login' } } }) as SiteBlock));
      const content = within(pick('h')).getByRole('link', { name: 'Entrar' }).closest('[inert]');
      expect(content).not.toBeNull();
    });

    it('duplicates the selected block and selects the copy', async () => {
      renderEditor();
      await userEvent.click(row('Texto: Texto uno'));
      await userEvent.click(screen.getByRole('button', { name: 'Duplicar' }));
      expect(types()).toEqual(['hero', 'richText', 'richText', 'footer']);
      expect(order()[1]).toBe('b2');
      expect(order()[2]).not.toBe('b2');
      expect(screen.getByText('Se duplicó «Texto: Texto uno». La copia está en la posición 3 de 4.')).toBeInTheDocument();
      await waitFor(() => expect(document.activeElement).toBe(screen.getAllByRole('button', { name: 'Texto: Texto uno' })[1]));
    });

    it('hiding keeps the block in the outline and dims it in the canvas; showing restores it', async () => {
      renderEditor();
      await userEvent.click(row('Texto: Texto uno'));
      await userEvent.click(screen.getByRole('button', { name: 'Ocultar' }));
      expect(screen.getByText('«Texto: Texto uno» queda oculto en la página pública.')).toBeInTheDocument();
      expect(row('Texto: Texto uno')).toBeInTheDocument();
      expect(pick('b2')).toHaveAttribute('data-hidden', 'true');
      expect(pick('b2')).toHaveAccessibleName('Seleccionar bloque «Texto: Texto uno» (oculto)');
      expect(pick('b2').className).toContain('opacity-');
      expect(within(pick('b2')).getByText('Oculto')).toBeInTheDocument();
      expect(within(screen.getByRole('list', { name: 'Bloques de la página' })).getByText('Oculto')).toBeInTheDocument();
      await userEvent.click(screen.getByRole('button', { name: 'Mostrar' }));
      expect(pick('b2')).not.toHaveAttribute('data-hidden');
      expect(screen.getByText('«Texto: Texto uno» vuelve a ser visible.')).toBeInTheDocument();
    });

    it('deleting removes the block, moves focus to the next row and can be undone from the toolbar', async () => {
      renderEditor();
      const undo = screen.getByRole('button', { name: 'Deshacer' });
      expect(undo).toBeDisabled();
      await userEvent.click(row('Texto: Texto uno'));
      await userEvent.click(screen.getByRole('button', { name: 'Eliminar' }));
      expect(order()).toEqual(['b1', 'b3']);
      expect(screen.queryByText('Bloque eliminado')).toBeNull(); // sin toast: el anuncio lo da la región aria-live
      expect(screen.getByText('Se eliminó «Texto: Texto uno». Puedes deshacerlo.')).toBeInTheDocument();
      await waitFor(() => expect(row('Pie de página: Pie')).toHaveFocus());
      expect(undo).toBeEnabled();
      await userEvent.click(undo);
      expect(order()).toEqual(['b1', 'b2', 'b3']);
      expect(row('Texto: Texto uno')).toHaveAttribute('aria-current', 'true');
      expect(undo).toBeDisabled();
      await waitFor(() => expect(row('Texto: Texto uno')).toHaveFocus());
    });

    it('Ctrl+Z undoes inside the editor; deleting the last block focuses the previous row; deleting the only block focuses the palette', async () => {
      renderEditor([hero('a', 'Uno'), hero('b', 'Dos')]);
      await userEvent.click(row('Héroe: Dos'));
      await userEvent.click(screen.getByRole('button', { name: 'Eliminar' }));
      await waitFor(() => expect(row('Héroe: Uno')).toHaveFocus());
      await userEvent.keyboard('{Control>}z{/Control}');
      expect(order()).toEqual(['a', 'b']);
      await userEvent.click(row('Héroe: Uno'));
      await userEvent.click(screen.getByRole('button', { name: 'Eliminar' }));
      await userEvent.click(row('Héroe: Dos'));
      await userEvent.click(screen.getByRole('button', { name: 'Eliminar' }));
      expect(order()).toEqual([]);
      await waitFor(() => expect(palette().getAllByRole('button')[0]).toHaveFocus());
    });
  });

  it('disables adding at the block cap, with a message the buttons point to', async () => {
    renderEditor(Array.from({ length: MAX_BLOCKS }, (_, i) => ({ id: `s${i}`, type: 'spacer', props: { size: 'M' } }) as SiteBlock));
    expect(palette().getByText(`Has llegado al máximo de ${MAX_BLOCKS} bloques.`)).toBeInTheDocument();
    for (const b of palette().getAllByRole('button')) expect(b).toBeDisabled();
    await userEvent.click(screen.getAllByRole('button', { name: 'Espacio' })[0]!);
    expect(screen.getByRole('button', { name: 'Duplicar' })).toBeDisabled();
    expect(order()).toHaveLength(MAX_BLOCKS);
  });

  it('switches the preview width with an accessible segmented control (nominal widths, scaled to fit)', async () => {
    renderEditor();
    const frame = screen.getByTestId('device-frame');
    expect(frame.style.width).toBe('75rem');
    const group = screen.getByRole('radiogroup', { name: 'Ancho de la vista previa' });
    expect(within(group).getByRole('radio', { name: 'Escritorio' })).toBeChecked();
    await userEvent.click(within(group).getByRole('radio', { name: 'Tableta' }));
    expect(frame.style.width).toBe('48rem');
    await userEvent.click(within(group).getByRole('radio', { name: 'Móvil' }));
    expect(frame.style.width).toBe('24rem');
    expect(within(group).getByRole('radio', { name: 'Móvil' })).toBeChecked();
  });

  it('repeating a live message is announced again (new node), e.g. two undos in a row', async () => {
    renderEditor();
    await userEvent.click(row('Texto: Texto uno'));
    await userEvent.click(screen.getByRole('button', { name: 'Ocultar' }));
    await userEvent.click(screen.getByRole('button', { name: 'Mostrar' }));
    await userEvent.click(screen.getByRole('button', { name: 'Deshacer' }));
    const first = screen.getByText('Cambio deshecho.');
    await userEvent.click(screen.getByRole('button', { name: 'Deshacer' }));
    const second = screen.getByText('Cambio deshecho.');
    expect(second).not.toBe(first);
  });

  it('after an undo that leaves nothing selected, focus falls back to the palette (not the disabled Undo button)', async () => {
    renderEditor([]);
    await userEvent.click(palette().getByRole('button', { name: /^Héroe/ }));
    await userEvent.click(screen.getByRole('button', { name: 'Deshacer' }));
    expect(order()).toEqual([]);
    await waitFor(() => expect(palette().getAllByRole('button')[0]).toHaveFocus());
  });

  it('ignores Ctrl+Z typed in a dialog that is not the editor panel (seed dialog)', async () => {
    renderEditor();
    await userEvent.click(row('Texto: Texto uno'));
    await userEvent.click(screen.getByRole('button', { name: 'Eliminar' }));
    expect(order()).toEqual(['b1', 'b3']);
    await userEvent.click(palette().getByRole('button', { name: /^Vídeo/ }));
    const input = within(await screen.findByRole('dialog')).getByRole('textbox');
    await userEvent.type(input, 'x');
    await userEvent.keyboard('{Control>}z{/Control}');
    expect(order()).toEqual(['b1', 'b3']);
  });

  it('on a narrow screen the block actions open in a NON-modal bottom sheet: live region and focus keep working', async () => {
    const original = window.matchMedia;
    window.matchMedia = ((query: string) => ({ matches: false, media: query, addEventListener: () => undefined, removeEventListener: () => undefined, addListener: () => undefined, removeListener: () => undefined, onchange: null, dispatchEvent: () => false })) as typeof window.matchMedia;
    try {
      renderEditor();
      expect(screen.queryByRole('region', { name: 'Propiedades del bloque' })).toBeNull();
      await userEvent.click(row('Texto: Texto uno'));
      const dialog = await screen.findByRole('dialog', { name: 'Bloque seleccionado' });
      // La hoja inferior (75dvh) tapa el final de la página: el editor reserva ese espacio para poder desplazar los últimos bloques por encima.
      const reserved = document.querySelector('[data-bottom-sheet="open"]');
      expect(reserved).not.toBeNull();
      expect(reserved!.className).toContain('data-[bottom-sheet=open]:pb-[75dvh]');
      expect(row('Texto: Texto uno')).toBeInTheDocument(); // la lista sigue en el árbol de accesibilidad (sin aria-hidden)
      await userEvent.click(within(dialog).getByRole('button', { name: 'Duplicar' }));
      expect(types()).toEqual(['hero', 'richText', 'richText', 'footer']);
      const live = screen.getByText('Se duplicó «Texto: Texto uno». La copia está en la posición 3 de 4.');
      expect(live.closest('[aria-hidden="true"]')).toBeNull();
      expect(document.querySelector('[data-aria-hidden]')).toBeNull();
      const copy = screen.getAllByRole('button', { name: 'Texto: Texto uno' })[1]!;
      await waitFor(() => expect(copy).toHaveFocus());
      await userEvent.keyboard('{Escape}');
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      expect(document.querySelector('[data-bottom-sheet="open"]')).toBeNull();
    } finally {
      window.matchMedia = original;
    }
  });

  it('the canvas focus/selection ring compensates the frame scale so it stays ~2 px on screen', async () => {
    renderEditor();
    await userEvent.click(row('Héroe: Hola'));
    const wrapper = document.querySelector<HTMLElement>('[data-canvas-block][aria-current="true"]')!;
    expect(wrapper.className).toContain('ring-[length:calc(0.125rem/var(--canvas-scale,1))]');
    expect(wrapper.className).toContain('focus-visible:ring-[length:calc(0.125rem/var(--canvas-scale,1))]');
    expect(wrapper.className).not.toMatch(/(^|\s)ring-2(\s|$)/);
  });

  it('has no axe violations (empty selection, selected block, hidden block, mobile frame)', async () => {
    const { container } = renderEditor(BASE, { inMain: true }); // dentro de <main>, como en el shell: el aside no debe romper las reglas de landmarks
    await expectNoA11yViolations(container);
    await userEvent.click(row('Héroe: Hola'));
    await userEvent.click(screen.getByRole('button', { name: 'Ocultar' }));
    await userEvent.click(screen.getByRole('radio', { name: 'Móvil' }));
    await expectNoA11yViolations(container);
  });
});

describe('SiteEditor — propiedades', () => {
  it('Ctrl+Z inside a properties field does not trigger the editor undo', async () => {
    renderEditor();
    await userEvent.click(row('Héroe: Hola'));
    const title = screen.getByRole('textbox', { name: /^Título \(Español\)/ });
    await userEvent.type(title, '!');
    expect(canvas().getByRole('heading', { name: 'Hola!' })).toBeInTheDocument();
    await userEvent.keyboard('{Control>}z{/Control}');
    expect(canvas().getByRole('heading', { name: 'Hola!' })).toBeInTheDocument();
    expect(screen.queryByText('Cambio deshecho.')).toBeNull();
  });

  it('editing a field updates the canvas and the outline row', async () => {
    renderEditor();
    await userEvent.click(row('Héroe: Hola'));
    await userEvent.type(screen.getByRole('textbox', { name: /^Título \(Español\)/ }), ' mundo');
    expect(canvas().getByRole('heading', { name: 'Hola mundo' })).toBeInTheDocument();
    expect(row('Héroe: Hola mundo')).toBeInTheDocument();
  });

  it('marks outline rows of blocks with errors and clears the mark when fixed', async () => {
    const bad: SiteBlock = { id: 'c1', type: 'cta', props: { title: { es: 'Llamada' }, text: { es: 'x' }, button: { label: { es: 'Ir' }, href: 'javascript:x' } } };
    renderEditor([hero('b1', 'Hola'), bad]);
    const outline = within(screen.getByRole('region', { name: 'Bloques de la página' }));
    expect(outline.getAllByText('tiene errores')).toHaveLength(1);
    await userEvent.click(row('Llamada a la acción: Llamada'));
    const input = screen.getByRole('textbox', { name: /^Enlace del botón/ });
    await userEvent.clear(input);
    await userEvent.type(input, '/login');
    expect(outline.queryByText('tiene errores')).toBeNull();
  });

  it('wires the locale tabs to the canvas language', async () => {
    renderEditor();
    await userEvent.click(row('Héroe: Hola'));
    await userEvent.click(screen.getByRole('tab', { name: /English/ }));
    expect(screen.getByRole('tab', { name: /English/ })).toHaveAttribute('aria-selected', 'true');
    await userEvent.type(screen.getByRole('textbox', { name: /^Título \(English\)/ }), 'Hi');
    await waitFor(() => expect(canvas().getByRole('heading', { name: 'Hi' })).toBeInTheDocument());
  });

  it('shows a visible status line when the whole document cannot be saved', () => {
    const many: SiteBlock[] = Array.from({ length: 41 }, (_, i) => ({ id: `s${i}`, type: 'spacer', props: { size: 'M' } }));
    renderEditor(many);
    expect(screen.getByText(/demasiados bloques/)).toBeInTheDocument();
  });
});


describe('SiteEditor — imágenes y cursos destacados', () => {
  beforeEach(() => vi.restoreAllMocks());
  // El envío al desmontar (`leave`) va diferido un tick: se deja salir aquí, hacia el `fetch` de esta prueba, y no hacia el de la siguiente.
  afterEach(async () => { cleanup(); await new Promise((r) => setTimeout(r, 0)); vi.unstubAllGlobals(); });

  it('the canvas renders an image block from the assets map of the page', () => {
    renderEditor([{ id: 'i1', type: 'image', props: { image: { assetId: uuid(7), alt: { es: 'Fachada' } } } } as SiteBlock], { assets: { [uuid(7)]: 'https://cdn.test/fachada.png' } });
    const img = canvas().getByRole('img', { name: 'Fachada' });
    expect(img).toHaveAttribute('src', expect.stringContaining('fachada.png'));
  });

  describe('image seed dialog', () => {
    it('uploads, creates a decorative image block after the selection and shows it in the canvas', async () => {
      mockSiteUploads();
      renderEditor();
      await userEvent.click(palette().getByRole('button', { name: /^Imagen/ }));
      const dialog = await screen.findByRole('dialog', { name: 'Añadir imagen' });
      await userEvent.upload(await within(dialog).findByLabelText(/^Subir imagen/), pngFile());
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      expect(types()).toEqual(['hero', 'richText', 'footer', 'image']);
      const imageEl = document.querySelector('[data-canvas-block][data-type="image"] img');
      expect(imageEl).toHaveAttribute('src', expect.stringContaining('new.png'));
      // El bloque nace decorativo: el panel lo muestra activado y no pide alt.
      expect(await screen.findByRole('switch', { name: 'Imagen decorativa' })).toBeChecked();
      expect(screen.getByText('Imagen actual')).toBeInTheDocument();
    });

    it('shows a wrong type inside the dialog without any request, and cancel closes without creating a block', async () => {
      const mock = mockSiteUploads();
      const user = userEvent.setup({ applyAccept: false });
      renderEditor();
      await user.click(palette().getByRole('button', { name: /^Imagen/ }));
      const dialog = await screen.findByRole('dialog', { name: 'Añadir imagen' });
      await user.upload(await within(dialog).findByLabelText(/^Subir imagen/), pngFile(3, 'image/gif', 'a.gif'));
      expect(await within(dialog).findByText(/Formato no admitido/)).toBeInTheDocument();
      expect(mock.calls).toHaveLength(0);
      await user.click(within(dialog).getByRole('button', { name: 'Cancelar' }));
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      expect(types()).toEqual(['hero', 'richText', 'footer']);
    });

    it('cancelling while the upload is in flight leaves no block behind', async () => {
      mockSiteUploads();
      FakeXhr.hang = true;
      renderEditor();
      await userEvent.click(palette().getByRole('button', { name: /^Imagen/ }));
      const dialog = await screen.findByRole('dialog', { name: 'Añadir imagen' });
      await userEvent.upload(await within(dialog).findByLabelText(/^Subir imagen/), pngFile());
      await within(dialog).findByRole('progressbar');
      await userEvent.click(within(dialog).getByRole('button', { name: 'Cancelar' }));
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      expect(types()).toEqual(['hero', 'richText', 'footer']);
    });
  });

  describe('featured courses seed dialog', () => {
    it('requires at least one course, then creates the block and the canvas shows the course', async () => {
      mockCourses(COURSES);
      renderEditor();
      await userEvent.click(palette().getByRole('button', { name: /^Cursos destacados/ }));
      const dialog = await screen.findByRole('dialog', { name: 'Añadir cursos destacados' });
      await userEvent.click(within(dialog).getByRole('button', { name: 'Añadir cursos' }));
      expect(await within(dialog).findByText('Elige al menos un curso para continuar.')).toBeInTheDocument();
      expect(types()).toEqual(['hero', 'richText', 'footer']);
      await userEvent.click(await within(dialog).findByRole('checkbox', { name: /Cálculo/ }));
      await userEvent.click(within(dialog).getByRole('checkbox', { name: /Álgebra/ }));
      await userEvent.click(within(dialog).getByRole('button', { name: 'Añadir cursos' }));
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      expect(types()).toEqual(['hero', 'richText', 'footer', 'featuredCourses']);
      const block = canvas().getByText('Cálculo').closest('[data-canvas-block]')!;
      expect(within(block as HTMLElement).getAllByRole('link').map((a) => a.textContent)).toEqual([expect.stringContaining('Cálculo'), expect.stringContaining('Álgebra')]);
    });

    it('limits the choice to 12 inside the dialog', async () => {
      const many = Array.from({ length: 14 }, (_, i) => ({ ...COURSES[0]!, id: uuid(i + 1), fullName: `Curso ${i + 1}`, shortName: `C${i + 1}` }));
      mockCourses(many);
      renderEditor();
      await userEvent.click(palette().getByRole('button', { name: /^Cursos destacados/ }));
      const dialog = await screen.findByRole('dialog', { name: 'Añadir cursos destacados' });
      for (let i = 1; i <= 12; i++) await userEvent.click(await within(dialog).findByRole('checkbox', { name: new RegExp(`Curso ${i} `) }));
      expect(within(dialog).getByRole('checkbox', { name: /Curso 13 / })).toBeDisabled();
      expect(within(dialog).getByText(/Máximo 12 cursos/)).toBeInTheDocument();
    });
  });

  it('the canvas resolves featured courses from the course query: unknown and hidden ids are omitted like the public page', async () => {
    mockCourses(COURSES);
    renderEditor([{ id: 'f1', type: 'featuredCourses', props: { courseIds: [uuid(3), uuid(99), uuid(2), uuid(1)] } } as SiteBlock]);
    const block = () => document.querySelector('[data-canvas-block="f1"]') as HTMLElement;
    await waitFor(() => expect(within(block()).getByText('Cálculo')).toBeInTheDocument());
    expect(within(block()).getAllByRole('link').map((a) => a.textContent)).toEqual([expect.stringContaining('Cálculo'), expect.stringContaining('Álgebra')]);
    expect(within(block()).queryByText('Biología')).toBeNull();
  });

  it('the canvas resolves courses outside the first page by id (visible ones only; 404 and hidden omitted)', async () => {
    const all = [...COURSES, { ...COURSES[0]!, id: uuid(5), fullName: 'Química', shortName: 'QUI' }, { ...COURSES[0]!, id: uuid(6), fullName: 'Retórica', shortName: 'RET', visible: false }];
    mockCourses(all, { cap: 2 });
    renderEditor([{ id: 'f1', type: 'featuredCourses', props: { courseIds: [uuid(5), uuid(6), uuid(99)] } } as SiteBlock]);
    const block = () => document.querySelector('[data-canvas-block="f1"]') as HTMLElement;
    await waitFor(() => expect(within(block()).getByText('Química')).toBeInTheDocument());
    expect(within(block()).getAllByRole('link')).toHaveLength(1);
  });

  it('Enter in the course search of the seed dialog does not submit the form; the explicit button still does', async () => {
    mockCourses(COURSES);
    renderEditor();
    await userEvent.click(palette().getByRole('button', { name: /^Cursos destacados/ }));
    const dialog = await screen.findByRole('dialog', { name: 'Añadir cursos destacados' });
    await within(dialog).findByRole('checkbox', { name: /Álgebra/ });
    await userEvent.type(within(dialog).getByRole('searchbox', { name: 'Buscar cursos' }), 'cál{Enter}');
    expect(within(dialog).queryByText('Elige al menos un curso para continuar.')).toBeNull();
    expect(types()).toEqual(['hero', 'richText', 'footer']);
    await userEvent.click(await within(dialog).findByRole('checkbox', { name: /Cálculo/ }));
    await userEvent.type(within(dialog).getByRole('searchbox', { name: 'Buscar cursos' }), '{Enter}');
    expect(types()).toEqual(['hero', 'richText', 'footer']);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Añadir cursos' }));
    await waitFor(() => expect(types()).toEqual(['hero', 'richText', 'footer', 'featuredCourses']));
  });

  it('cancelling the image dialog after the PUT finished (complete still pending) creates no block', async () => {
    const mock = mockSiteUploads({ holdComplete: true });
    renderEditor();
    await userEvent.click(palette().getByRole('button', { name: /^Imagen/ }));
    const dialog = await screen.findByRole('dialog', { name: 'Añadir imagen' });
    await userEvent.upload(await within(dialog).findByLabelText(/^Subir imagen/), pngFile());
    await waitFor(() => expect(mock.calls.some((c) => c.url.endsWith('/complete'))).toBe(true));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cancelar subida' }));
    mock.releaseComplete();
    await new Promise((r) => setTimeout(r, 50));
    expect(types()).toEqual(['hero', 'richText', 'footer']);
  });

  it('has no accessibility violations with an image and featured courses in the page', async () => {
    mockCourses(COURSES);
    const { container } = renderEditor([
      { id: 'i1', type: 'image', props: { image: { assetId: uuid(7), alt: { es: 'Fachada' } } } } as SiteBlock,
      { id: 'f1', type: 'featuredCourses', props: { courseIds: [uuid(1)] } } as SiteBlock,
    ], { inMain: true, assets: { [uuid(7)]: 'https://cdn.test/fachada.png' } });
    await waitFor(() => expect(canvas().getByText('Álgebra')).toBeInTheDocument());
    await expectNoA11yViolations(container, { iframes: false });
  });
});
