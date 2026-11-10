import { act, cleanup } from '@testing-library/react';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent as ue, waitFor, within } from '@/test/render';
import { siteStyleFor } from '@/lib/site/styles';
import { buildTemplate } from '@/lib/site/templates';
import type { SiteBlock, SiteContent, SiteHomeAdmin } from '@/lib/site/types';
import { NextIntlClientProvider } from 'next-intl';
import { useRouter } from 'next/navigation';
import es from '../../../../../../messages/es.json';
import { SiteEditor } from './site-editor';
import { uuid } from './properties/test-courses';

const hero = (id: string, title: string): SiteBlock => ({ id, type: 'hero', props: { title: { es: title }, subtitle: { es: 'Sub' } } });
const doc = (...blocks: SiteBlock[]): SiteContent => ({ schemaVersion: 1, blocks });
const cta = (href: string): SiteBlock => ({ id: 'c1', type: 'cta', props: { title: { es: 'Llamada' }, text: { es: 'x' }, button: { label: { es: 'Ir' }, href } } });
const view = (over: Partial<SiteHomeAdmin> = {}): SiteHomeAdmin => ({ draft: doc(hero('b1', 'Hola')), draftVersion: 1, publishedVersion: 0, publishedAt: null, dirty: false, showToSignedIn: false, assets: {}, ...over });
const problem = (status: number, code: string, detail = '') => Response.json({ type: 'about:blank', title: code, status, code, detail }, { status, headers: { 'content-type': 'application/problem+json' } });

interface Call { method: string; path: string; body: any }
type Handler = (body: any, calls: Call[]) => Response | Promise<Response>;
// Los módulos diferidos se cargan antes: con temporizadores falsos `waitFor` no espera lo bastante a la primera transformación de Vite.
beforeAll(async () => {
  await Promise.all([import('./publish-actions'), import('./publish-dialogs'), import('./conflict-dialog'), import('./properties/block-panel')]);
});

let calls: Call[];
let routes: Record<string, Handler>;
const count = (key: string) => calls.filter((c) => `${c.method} ${c.path}` === key).length;
const bodyOf = (key: string, n = 0) => calls.filter((c) => `${c.method} ${c.path}` === key)[n]?.body;
const DRAFT = 'PUT /bff/tenant/site/home/draft';
const PUBLISH = 'POST /bff/tenant/site/home/publish';
const DISCARD = 'POST /bff/tenant/site/home/discard';
const SETTINGS = 'PUT /bff/tenant/site/home/settings';
const HOME = 'GET /bff/tenant/site/home';
const REVALIDATE = 'POST /bff/revalidate';

function mockServer(extra: Record<string, Handler> = {}) {
  calls = [];
  routes = { [DRAFT]: (b) => Response.json({ draftVersion: (b as { expectedVersion: number }).expectedVersion + 1 }), [REVALIDATE]: () => new Response(null, { status: 204 }), ...extra };
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = new URL(String(input), 'http://x.test');
    const call: Call = { method: init?.method ?? 'GET', path: url.pathname, body: typeof init?.body === 'string' ? JSON.parse(init.body) : undefined };
    calls.push(call);
    const handler = routes[`${call.method} ${call.path}`];
    if (!handler) return problem(404, 'NOT_FOUND');
    return handler(call.body, calls);
  });
}

/** Testing Library solo avanza los temporizadores falsos si ve un `jest` global (si no, `userEvent` y `waitFor` se quedan esperando). */
function fakeTimers() {
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'Date'] });
  vi.stubGlobal('jest', { advanceTimersByTime: (ms: number) => vi.advanceTimersByTime(ms) });
}
function realTimers() {
  // Desmontar con los temporizadores falsos aún activos: el envío diferido de `leave` (un tick) sale ahora, dentro de esta prueba, y no en la siguiente.
  cleanup();
  if (vi.isFakeTimers()) vi.advanceTimersByTime(1);
  vi.unstubAllGlobals();
  vi.useRealTimers();
  vi.restoreAllMocks();
}
/** axe usa temporizadores propios: se audita con los reales. */
async function axeReal(el: Element, options: { iframes?: boolean } = {}) {
  vi.useRealTimers();
  await expectNoA11yViolations(el, options);
}
const user = () => ue.setup({ advanceTimers: vi.advanceTimersByTime });
/** Con un enlace del menú lateral al lado, para probar la salida de la página. */
async function renderEditor(initial: SiteHomeAdmin = view()) {
  return render(<><a href="/admin/users">Usuarios</a><SiteEditor initial={initial} defaultLocale="es" locales={['es', 'en']} tenantName="Instituto Demo" /></>);
}
const advance = (ms: number) => act(async () => { await vi.advanceTimersByTimeAsync(ms); });
const row = (name: string) => screen.getByRole('button', { name });
const titleField = () => screen.getByRole('textbox', { name: /^Título \(Español\)/ });
const publishButton = () => screen.getByRole('button', { name: 'Publicar' });
const discardButton = () => screen.getByRole('button', { name: 'Descartar cambios' });
const canvasHeading = (name: string) => within(screen.getByRole('region', { name: 'Vista previa de la portada' })).getByRole('heading', { name });
const statusLine = () => document.querySelector('[data-save-status]') as HTMLElement;

/** Selecciona un bloque y espera al panel de propiedades (pieza diferida). */
async function select(u: ReturnType<typeof user>, name: string) {
  await u.click(row(name));
  await screen.findByRole('heading', { name: /^Bloque:/ });
}
async function edit(u: ReturnType<typeof user>, text: string) {
  await select(u, 'Héroe: Hola');
  await u.type(titleField(), text);
}

describe('SiteEditor — autoguardado', () => {
  beforeEach(() => { fakeTimers(); mockServer(); });
  afterEach(realTimers);

  it('shows Guardado at start and sends a single PUT 1.5 s after a burst of typing, with the version and the content', async () => {
    const u = user();
    await renderEditor();
    expect(statusLine()).toHaveTextContent('Guardado');
    await edit(u, ' mundo');
    expect(statusLine()).toHaveTextContent('Cambios sin guardar');
    await advance(1400);
    expect(count(DRAFT)).toBe(0);
    await advance(200);
    expect(count(DRAFT)).toBe(1);
    expect(bodyOf(DRAFT).expectedVersion).toBe(1);
    expect(bodyOf(DRAFT).content.blocks[0].props.title.es).toBe('Hola mundo');
    expect(statusLine()).toHaveTextContent('Guardado');
  });

  it('uses the version returned by the previous save for the next one and keeps the undo stack', async () => {
    const u = user();
    await renderEditor();
    await edit(u, '1');
    await advance(1500);
    await u.type(titleField(), '2');
    await advance(1500);
    expect(bodyOf(DRAFT, 1).expectedVersion).toBe(2);
    expect(screen.getByRole('button', { name: 'Deshacer' })).toBeEnabled();
  });

  it('does not send an invalid document and says so', async () => {
    const u = user();
    await renderEditor(view({ draft: doc(cta('https://a.example')) }));
    await select(u, 'Llamada a la acción: Llamada');
    const href = screen.getByRole('textbox', { name: /^Enlace del botón/ });
    await u.clear(href);
    await u.paste('javascript:x');
    await advance(6000);
    expect(count(DRAFT)).toBe(0);
    expect(statusLine()).toHaveTextContent('Cambios sin guardar: corrige los campos marcados');
    expect(publishButton()).toBeDisabled();
  });

  it('shows the server detail of a 422', async () => {
    routes[DRAFT] = () => problem(422, 'VALIDATION_FAILED', 'El contenido no es válido');
    const u = user();
    await renderEditor();
    await edit(u, '!');
    await advance(1500);
    expect(statusLine()).toHaveTextContent('Error al guardar: El contenido no es válido');
    await advance(30000);
    expect(count(DRAFT)).toBe(1);
  });

  it('retries a network failure automatically and then on demand with Reintentar', async () => {
    routes[DRAFT] = () => { throw new TypeError('Failed to fetch'); };
    const u = user();
    await renderEditor();
    await edit(u, '!');
    await advance(1500);
    expect(statusLine()).toHaveTextContent('Error al guardar');
    await advance(2000 + 5000 + 15000);
    expect(count(DRAFT)).toBe(4);
    await advance(60000);
    expect(count(DRAFT)).toBe(4);
    routes[DRAFT] = () => Response.json({ draftVersion: 2 });
    await u.click(within(statusLine()).getByRole('button', { name: 'Reintentar' }));
    await advance(0);
    expect(count(DRAFT)).toBe(5);
    expect(statusLine()).toHaveTextContent('Guardado');
  });

  it('announces problems and recoveries but not the saving ticks', async () => {
    routes[DRAFT] = () => problem(422, 'X', 'No válido');
    const u = user();
    await renderEditor();
    await edit(u, '!');
    expect(within(statusLine()).getByRole('status')).toBeEmptyDOMElement();
    await advance(1500);
    expect(within(statusLine()).getByRole('status')).toHaveTextContent('Error al guardar: No válido');
  });
});

describe('SiteEditor — conflicto de versiones', () => {
  const SERVER = view({ draft: doc(hero('b1', 'Del servidor'), { id: 'i1', type: 'image', props: { image: { assetId: uuid(7), alt: { es: 'Fachada' } } } } as SiteBlock), draftVersion: 7, dirty: true, assets: { [uuid(7)]: 'https://cdn.test/nueva.png' } });
  beforeEach(() => {
    fakeTimers();
    mockServer({ [DRAFT]: (b) => (b.expectedVersion === 1 ? problem(409, 'VERSION_CONFLICT', 'stale') : Response.json({ draftVersion: b.expectedVersion + 1 })), [HOME]: () => Response.json(SERVER) });
  });
  afterEach(realTimers);

  async function conflict(u: ReturnType<typeof user>) {
    await edit(u, '!');
    await advance(1500);
    return screen.findByRole('dialog', { name: 'Otra sesión guardó cambios en esta portada.' });
  }

  it('opens the dialog on a 409, stops autosaving and passes axe', async () => {
    const u = user();
    await renderEditor();
    const dialog = await conflict(u);
    expect(statusLine()).toHaveTextContent('Conflicto');
    await advance(20000);
    expect(count(DRAFT)).toBe(1);
    await axeReal(dialog);
  });

  it('Recargar replaces content, version and image URLs, resets undo and saves the next edit on the new version', async () => {
    const u = user();
    await renderEditor();
    const dialog = await conflict(u);
    expect(within(dialog).getByText(/tus cambios locales se perderán/)).toBeInTheDocument();
    await u.click(within(dialog).getByRole('button', { name: 'Recargar la versión del servidor' }));
    // hay cambios locales sin guardar: pide confirmar antes de tirarlos
    expect(count(HOME)).toBe(0);
    expect(within(dialog).getByText('Se perderán tus cambios locales sin guardar. ¿Recargar de todos modos?')).toBeInTheDocument();
    await u.click(within(dialog).getByRole('button', { name: 'Sí, recargar y perder mis cambios' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(screen.getByText('Se cargó la versión del servidor.')).toBeInTheDocument();
    expect(canvasHeading('Del servidor')).toBeInTheDocument();
    expect(document.querySelector('img[src="https://cdn.test/nueva.png"]')).not.toBeNull();
    expect(screen.getByRole('button', { name: 'Deshacer' })).toBeDisabled();
    await advance(5000);
    expect(count(DRAFT)).toBe(1);
    expect(statusLine()).toHaveTextContent('Guardado');
    await select(u, 'Héroe: Del servidor');
    await u.type(titleField(), '!');
    await advance(1500);
    expect(bodyOf(DRAFT, 1).expectedVersion).toBe(7);
  });

  it('Sobrescribir fetches the current version and re-sends the local content with it', async () => {
    const u = user();
    await renderEditor();
    const dialog = await conflict(u);
    await u.click(within(dialog).getByRole('button', { name: 'Sobrescribir con mis cambios' }));
    await advance(10);
    await waitFor(() => expect(count(DRAFT)).toBe(2));
    expect(bodyOf(DRAFT, 1).expectedVersion).toBe(7);
    expect(bodyOf(DRAFT, 1).content.blocks[0].props.title.es).toBe('Hola!');
    expect(canvasHeading('Hola!')).toBeInTheDocument();
    await waitFor(() => expect(statusLine()).toHaveTextContent('Guardado'));
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('cancelling keeps editing with autosave paused, and the status line reopens the dialog', async () => {
    const u = user();
    await renderEditor();
    const dialog = await conflict(u);
    await u.click(within(dialog).getByRole('button', { name: 'Cancelar' }));
    expect(screen.queryByRole('dialog')).toBeNull();
    await u.type(titleField(), '?');
    await advance(10000);
    expect(count(DRAFT)).toBe(1);
    expect(statusLine()).toHaveTextContent('Conflicto');
    expect(publishButton()).toBeDisabled();
    await u.click(within(statusLine()).getByRole('button', { name: 'Resolver' }));
    expect(await screen.findByRole('dialog', { name: 'Otra sesión guardó cambios en esta portada.' })).toBeInTheDocument();
  });

  it('shows an error and stays open when the server version cannot be fetched', async () => {
    routes[HOME] = () => problem(500, 'INTERNAL');
    const u = user();
    await renderEditor();
    const dialog = await conflict(u);
    await u.click(within(dialog).getByRole('button', { name: 'Recargar la versión del servidor' }));
    await u.click(within(dialog).getByRole('button', { name: 'Sí, recargar y perder mis cambios' }));
    expect(await within(dialog).findByText('No se pudo consultar la versión del servidor.')).toBeInTheDocument();
  });
});

describe('SiteEditor — publicar', () => {
  beforeEach(() => { fakeTimers(); mockServer(); });
  afterEach(realTimers);
  const PUBLISHED = view({ draft: doc(hero('b1', 'Hola')), draftVersion: 3, publishedVersion: 2, publishedAt: '2026-10-09T15:30:00Z', dirty: false });

  it('is disabled when the draft equals the published one and shows the publication state', async () => {
    await renderEditor();
    expect(publishButton()).toBeDisabled();
    expect(discardButton()).toBeDisabled();
    expect(screen.getByText('Sin publicar')).toBeInTheDocument();
  });

  it('shows the publication date', async () => {
    await renderEditor(PUBLISHED);
    expect(screen.getByText(/^Publicado el /)).toHaveTextContent(/2026/);
  });

  it('formats the publication date in the zone of the user, not the one of the browser', async () => {
    // 2026-10-09T15:30Z en Tokio es el 10 de octubre a las 0:30.
    render(<NextIntlClientProvider locale="es" messages={es} timeZone="Asia/Tokyo">
      <SiteEditor initial={PUBLISHED} defaultLocale="es" locales={['es', 'en']} tenantName="Instituto Demo" />
    </NextIntlClientProvider>);
    expect(screen.getByText(/^Publicado el /)).toHaveTextContent(/10 oct 2026, 0:30/);
  });

  it('is enabled when the server says dirty or after a local change', async () => {
    const u = user();
    const { unmount } = await renderEditor(view({ dirty: true }));
    expect(publishButton()).toBeEnabled();
    unmount();
    await renderEditor();
    await edit(u, '!');
    expect(publishButton()).toBeEnabled();
  });

  it('saves what is pending first, then publishes with the note, revalidates and updates the state', async () => {
    routes[PUBLISH] = () => Response.json(view({ draft: doc(hero('b1', 'Hola!')), draftVersion: 3, publishedVersion: 1, publishedAt: '2026-10-09T15:30:00Z', dirty: false }));
    const u = user();
    await renderEditor();
    await edit(u, '!');
    await u.click(publishButton());
    const dialog = await screen.findByRole('dialog', { name: 'Publicar portada' });
    await u.type(within(dialog).getByRole('textbox', { name: /Nota de la publicación/ }), 'Primera versión');
    await u.click(within(dialog).getByRole('button', { name: 'Publicar' }));
    await waitFor(() => expect(count(PUBLISH)).toBe(1));
    expect(calls.filter((c) => [DRAFT, PUBLISH, REVALIDATE].includes(`${c.method} ${c.path}`)).map((c) => `${c.method} ${c.path}`)).toEqual([DRAFT, PUBLISH, REVALIDATE]);
    expect(bodyOf(PUBLISH)).toEqual({ note: 'Primera versión', expectedVersion: 2 }); // la versión que devolvió el guardado previo
    expect(await screen.findByText('Portada publicada')).toBeInTheDocument();
    await waitFor(() => expect(publishButton()).toBeDisabled());
    expect(screen.getByText(/^Publicado el /)).toBeInTheDocument();
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('omits an empty note', async () => {
    routes[PUBLISH] = () => Response.json(PUBLISHED);
    const u = user();
    await renderEditor(view({ dirty: true }));
    await u.click(publishButton());
    const dialog = await screen.findByRole('dialog', { name: 'Publicar portada' });
    await u.click(within(dialog).getByRole('button', { name: 'Publicar' }));
    await waitFor(() => expect(count(PUBLISH)).toBe(1));
    expect(bodyOf(PUBLISH)).toEqual({ expectedVersion: 1 });
    expect(count(DRAFT)).toBe(0);
  });

  it('a VERSION_CONFLICT on publish opens the conflict dialog, keeps the local work and stops autosaving', async () => {
    routes[PUBLISH] = () => problem(409, 'VERSION_CONFLICT', 'stale');
    const u = user();
    await renderEditor();
    await edit(u, '!');
    await u.click(publishButton());
    const dialog = await screen.findByRole('dialog', { name: 'Publicar portada' });
    await u.click(within(dialog).getByRole('button', { name: 'Publicar' }));
    expect(await screen.findByRole('dialog', { name: 'Otra sesión guardó cambios en esta portada.' })).toBeInTheDocument();
    expect(screen.queryByRole('dialog', { name: 'Publicar portada' })).toBeNull();
    expect(statusLine()).toHaveTextContent('Conflicto');
    expect(document.querySelector('[data-canvas-block="b1"]')).toHaveTextContent('Hola!'); // el contenido local sigue ahí
    expect(count(REVALIDATE)).toBe(0);
    await advance(20000);
    expect(count(DRAFT)).toBe(1);
  });

  it('shows the server detail when publishing is rejected and keeps the dialog open', async () => {
    routes[PUBLISH] = () => problem(422, 'VALIDATION_FAILED', 'La portada no es válida');
    const u = user();
    await renderEditor(view({ dirty: true }));
    await u.click(publishButton());
    const dialog = await screen.findByRole('dialog', { name: 'Publicar portada' });
    await u.click(within(dialog).getByRole('button', { name: 'Publicar' }));
    expect(await within(dialog).findByText('La portada no es válida')).toBeInTheDocument();
    expect(count(REVALIDATE)).toBe(0);
  });

  it('does not publish when the pending changes cannot be saved', async () => {
    routes[DRAFT] = () => problem(422, 'X', 'No válido');
    const u = user();
    await renderEditor();
    await edit(u, '!');
    await u.click(publishButton());
    const dialog = await screen.findByRole('dialog', { name: 'Publicar portada' });
    await u.click(within(dialog).getByRole('button', { name: 'Publicar' }));
    expect(await within(dialog).findByText(/Espera a que se guarden los cambios/)).toBeInTheDocument();
    expect(count(PUBLISH)).toBe(0);
  });

  it('the dialog passes axe', async () => {
    const u = user();
    await renderEditor(view({ dirty: true }));
    await u.click(publishButton());
    await axeReal(await screen.findByRole('dialog', { name: 'Publicar portada' }));
  });
});

describe('SiteEditor — descartar', () => {
  beforeEach(() => { fakeTimers(); mockServer(); });
  afterEach(realTimers);

  it('asks for confirmation, replaces the content (undoable) and does not save the result back', async () => {
    routes[DISCARD] = () => Response.json(view({ draft: doc(hero('b1', 'Publicado')), draftVersion: 5, publishedVersion: 2, publishedAt: '2026-10-09T15:30:00Z', dirty: false }));
    const u = user();
    await renderEditor(view({ dirty: true }));
    await edit(u, '!');
    await advance(1500);
    expect(count(DRAFT)).toBe(1);
    await u.click(discardButton());
    const dialog = await screen.findByRole('alertdialog', { name: '¿Descartar los cambios?' });
    await u.click(within(dialog).getByRole('button', { name: 'Descartar' }));
    await waitFor(() => expect(count(DISCARD)).toBe(1));
    expect(await screen.findByText(/Cambios descartados/)).toBeInTheDocument();
    expect(canvasHeading('Publicado')).toBeInTheDocument();
    await advance(5000);
    expect(count(DRAFT)).toBe(1);
    expect(count(REVALIDATE)).toBe(0);
    expect(discardButton()).toBeDisabled();
    expect(publishButton()).toBeDisabled();
    // Deshacer lo descartado
    await u.click(screen.getByRole('button', { name: 'Deshacer' }));
    expect(canvasHeading('Hola!')).toBeInTheDocument();
    await advance(1500);
    expect(count(DRAFT)).toBe(2);
    expect(bodyOf(DRAFT, 1).expectedVersion).toBe(5);
  });

  it('the confirmation passes axe', async () => {
    const u = user();
    await renderEditor(view({ dirty: true }));
    await u.click(discardButton());
    await axeReal(await screen.findByRole('alertdialog', { name: '¿Descartar los cambios?' }));
  });

  it('sends the known draft version and a VERSION_CONFLICT opens the conflict dialog without losing the local work', async () => {
    routes[DISCARD] = () => problem(409, 'VERSION_CONFLICT', 'stale');
    const u = user();
    await renderEditor(view({ dirty: true }));
    await edit(u, '!');
    await u.click(discardButton());
    const dialog = await screen.findByRole('alertdialog', { name: '¿Descartar los cambios?' });
    await u.click(within(dialog).getByRole('button', { name: 'Descartar' }));
    expect(await screen.findByRole('dialog', { name: 'Otra sesión guardó cambios en esta portada.' })).toBeInTheDocument();
    expect(bodyOf(DISCARD)).toEqual({ expectedVersion: 1 });
    expect(screen.queryByRole('alertdialog')).toBeNull();
    expect(statusLine()).toHaveTextContent('Conflicto');
    expect(document.querySelector('[data-canvas-block="b1"]')).toHaveTextContent('Hola!');
    await advance(5000);
    expect(count(DRAFT)).toBe(0); // `settle` retuvo el guardado y el conflicto impide reanudarlo con la versión vieja
  });

  it('keeps the dialog open and reports a failure', async () => {
    routes[DISCARD] = () => problem(500, 'X');
    const u = user();
    await renderEditor(view({ dirty: true }));
    await u.click(discardButton());
    const dialog = await screen.findByRole('alertdialog');
    await u.click(within(dialog).getByRole('button', { name: 'Descartar' }));
    expect(await screen.findByText('No se pudieron descartar los cambios.')).toBeInTheDocument();
  });
});

describe('SiteEditor — mostrar a quien ya ingresó', () => {
  beforeEach(() => { fakeTimers(); mockServer(); });
  afterEach(realTimers);
  const toggle = () => screen.getByRole('switch', { name: 'Mostrar la portada también a quien ya ingresó' });
  const toggleReady = () => screen.findByRole('switch', { name: 'Mostrar la portada también a quien ya ingresó' });

  it('flips at once, saves the setting and revalidates', async () => {
    let release!: () => void;
    routes[SETTINGS] = (b) => new Promise((r) => { release = () => r(Response.json(view({ showToSignedIn: b.showToSignedIn }))); });
    const u = user();
    await renderEditor();
    await toggleReady();
    expect(toggle()).not.toBeChecked();
    await u.click(toggle());
    expect(toggle()).toBeChecked();
    await waitFor(() => expect(bodyOf(SETTINGS)).toEqual({ showToSignedIn: true }));
    expect(count(REVALIDATE)).toBe(0);
    await act(async () => { release(); });
    await waitFor(() => expect(count(REVALIDATE)).toBe(1));
    expect(toggle()).toBeChecked();
  });

  it('reverts and reports an error when the server rejects it', async () => {
    routes[SETTINGS] = () => problem(500, 'X');
    const u = user();
    await renderEditor();
    await toggleReady();
    await u.click(toggle());
    expect(await screen.findByText('No se pudo cambiar el ajuste.')).toBeInTheDocument();
    expect(toggle()).not.toBeChecked();
    expect(count(REVALIDATE)).toBe(0);
  });
});

describe('SiteEditor — accesibilidad de la barra', () => {
  beforeEach(() => mockServer());
  afterEach(() => vi.restoreAllMocks());
  it('has no axe violations', async () => {
    const { container } = await renderEditor(view({ dirty: true, publishedAt: '2026-10-09T15:30:00Z' }));
    await screen.findByRole('switch');
    await expectNoA11yViolations(container, { iframes: false });
  });
});

describe('SiteEditor — salir de la página', () => {
  beforeEach(() => { fakeTimers(); mockServer(); });
  afterEach(realTimers);
  const usersLink = () => screen.getByRole('link', { name: 'Usuarios' });
  const clickLink = (init: MouseEventInit = {}) => {
    let prevented = false;
    const probe = (e: Event) => { prevented = e.defaultPrevented; e.preventDefault(); };
    document.addEventListener('click', probe, true);
    act(() => { usersLink().dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, button: 0, ...init })); });
    document.removeEventListener('click', probe, true);
    return prevented;
  };
  const breakDoc = async (u: ReturnType<typeof user>) => {
    await select(u, 'Llamada a la acción: Llamada');
    await u.clear(screen.getByRole('textbox', { name: /^Enlace del botón/ }));
    await u.paste('javascript:x');
  };
  const invalidInitial = () => view({ draft: doc(cta('https://a.example')) });

  it('sends the pending edits with keepalive when the editor unmounts before the debounce fires', async () => {
    const u = user();
    const { unmount } = await renderEditor();
    await edit(u, '!');
    expect(count(DRAFT)).toBe(0);
    unmount();
    await advance(0);
    expect(count(DRAFT)).toBe(1);
    const sent = vi.mocked(globalThis.fetch).mock.calls.find(([, init]) => init?.method === 'PUT')!;
    expect(sent[1]).toMatchObject({ keepalive: true });
    expect(bodyOf(DRAFT).expectedVersion).toBe(1);
    expect(bodyOf(DRAFT).content.blocks[0].props.title.es).toBe('Hola!');
  });

  it('does not send an invalid document on unmount', async () => {
    const u = user();
    const { unmount } = await renderEditor(invalidInitial());
    await breakDoc(u);
    unmount();
    await advance(0);
    expect(count(DRAFT)).toBe(0);
  });

  it('asks before following a link while the changes cannot be saved, and leaves only after confirming', async () => {
    const u = user();
    await renderEditor(invalidInitial());
    expect(clickLink()).toBe(false);
    await breakDoc(u);
    expect(clickLink()).toBe(true);
    const dialog = await screen.findByRole('alertdialog', { name: 'Tienes cambios sin guardar. ¿Salir igualmente?' });
    await u.click(within(dialog).getByRole('button', { name: 'Seguir editando' }));
    expect(screen.queryByRole('alertdialog')).toBeNull();
    expect(vi.mocked(useRouter)().push).not.toHaveBeenCalled();
    clickLink();
    await u.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Salir y descartar' }));
    expect(vi.mocked(useRouter)().push).toHaveBeenCalledWith('/admin/users');
  });

  it('does not intercept links while everything is saved', async () => {
    await renderEditor();
    expect(clickLink()).toBe(false);
  });

  it('the leave confirmation passes axe', async () => {
    const u = user();
    await renderEditor(invalidInitial());
    await breakDoc(u);
    clickLink();
    await axeReal(await screen.findByRole('alertdialog'));
  });
});

describe('SiteEditor — barra: detalles', () => {
  beforeEach(() => { fakeTimers(); mockServer(); });
  afterEach(realTimers);

  it('typing the original text back makes the draft clean again', async () => {
    const u = user();
    await renderEditor();
    await edit(u, 'x');
    expect(publishButton()).toBeEnabled();
    await u.type(titleField(), '{Backspace}');
    expect(publishButton()).toBeDisabled();
  });

  it('explains why Publish and Discard are disabled', async () => {
    const u = user();
    await renderEditor(view({ draft: doc(cta('https://a.example')) }));
    expect(publishButton()).toHaveAccessibleDescription('No hay cambios sin publicar.');
    expect(discardButton()).toHaveAccessibleDescription('No hay cambios sin publicar.');
    await select(u, 'Llamada a la acción: Llamada');
    await u.clear(screen.getByRole('textbox', { name: /^Enlace del botón/ }));
    await u.paste('javascript:x');
    expect(publishButton()).toHaveAccessibleDescription('Corrige los campos marcados antes de publicar.');
  });

  it('disables Publish while a save is in flight and says why', async () => {
    let release!: () => void;
    routes[DRAFT] = () => new Promise((r) => { release = () => r(Response.json({ draftVersion: 2 })); });
    const u = user();
    await renderEditor();
    await edit(u, '!');
    await advance(1500);
    expect(statusLine()).toHaveTextContent('Guardando');
    expect(publishButton()).toBeDisabled();
    expect(publishButton()).toHaveAccessibleDescription('Espera a que termine el guardado.');
    await act(async () => { release(); });
    await waitFor(() => expect(publishButton()).toBeEnabled());
  });

  it('moves focus to the publication line after publishing instead of losing it', async () => {
    routes[PUBLISH] = () => Response.json(view({ publishedAt: '2026-10-09T15:30:00Z', publishedVersion: 1 }));
    const u = user();
    await renderEditor(view({ dirty: true }));
    await u.click(publishButton());
    const dialog = await screen.findByRole('dialog', { name: 'Publicar portada' });
    await u.click(within(dialog).getByRole('button', { name: 'Publicar' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    await waitFor(() => expect(screen.getByText(/^Publicado el /)).toHaveFocus());
  });

  it('the toolbar is a labelled group', async () => {
    await renderEditor();
    expect(screen.getByRole('group', { name: 'Herramientas del editor' })).toBeInTheDocument();
  });

  it('a discard waits for the save in flight and nothing is saved back afterwards', async () => {
    let release!: () => void;
    routes[DRAFT] = () => new Promise((r) => { release = () => r(Response.json({ draftVersion: 2 })); });
    routes[DISCARD] = () => Response.json(view({ draft: doc(hero('b1', 'Publicado')), draftVersion: 3, dirty: false }));
    const u = user();
    await renderEditor(view({ dirty: true }));
    await edit(u, '!');
    await advance(1500);
    await u.type(titleField(), '?');
    await u.click(discardButton());
    await u.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Descartar' }));
    await advance(10);
    expect(count(DISCARD)).toBe(0);
    await act(async () => { release(); });
    await waitFor(() => expect(count(DISCARD)).toBe(1));
    await advance(10000);
    expect(count(DRAFT)).toBe(1);
    expect(canvasHeading('Publicado')).toBeInTheDocument();
  });
});

describe('SiteEditor — salir, anuncios y precarga', () => {
  beforeEach(() => { fakeTimers(); mockServer(); });
  afterEach(realTimers);
  const clickLink = () => {
    let prevented = false;
    const probe = (e: Event) => { prevented = e.defaultPrevented; e.preventDefault(); };
    document.addEventListener('click', probe, true);
    act(() => { screen.getByRole('link', { name: 'Usuarios' }).dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, button: 0 })); });
    document.removeEventListener('click', probe, true);
    return prevented;
  };

  it('asks before leaving when the document becomes invalid while a save is still in flight', async () => {
    routes[DRAFT] = () => new Promise(() => {});
    const u = user();
    await renderEditor(view({ draft: doc(cta('https://a.example')) }));
    await select(u, 'Llamada a la acción: Llamada');
    await u.type(screen.getByRole('textbox', { name: /^Título \(Español\)/ }), '!');
    await advance(1500);
    expect(statusLine()).toHaveTextContent('Guardando');
    expect(clickLink()).toBe(false);
    await u.clear(screen.getByRole('textbox', { name: /^Enlace del botón/ }));
    await u.paste('javascript:x');
    expect(statusLine()).toHaveTextContent('Guardando');
    expect(clickLink()).toBe(true);
  });

  it('announces every reload, also the second one', async () => {
    const SERVER = view({ draft: doc(hero('b1', 'Del servidor')), draftVersion: 7, dirty: true });
    routes[DRAFT] = (b) => (b.expectedVersion === 1 || b.expectedVersion === 7 ? problem(409, 'VERSION_CONFLICT', 'stale') : Response.json({ draftVersion: b.expectedVersion + 1 }));
    routes[HOME] = () => Response.json(SERVER);
    const u = user();
    await renderEditor();
    const reload = async (title: string) => {
      await select(u, title);
      await u.type(titleField(), '!');
      await advance(1500);
      const dialog = await screen.findByRole('dialog', { name: 'Otra sesión guardó cambios en esta portada.' });
      await u.click(within(dialog).getByRole('button', { name: 'Recargar la versión del servidor' }));
      await u.click(within(dialog).getByRole('button', { name: 'Sí, recargar y perder mis cambios' }));
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      return screen.getByText('Se cargó la versión del servidor.');
    };
    const first = await reload('Héroe: Hola');
    const second = await reload('Héroe: Del servidor');
    expect(second).not.toBe(first);
  });

  it('shows the conflict dialog again after the status left conflict and came back (a dismissed dialog does not stay dismissed)', async () => {
    routes[DRAFT] = (b) => (b.expectedVersion === 1 ? problem(409, 'VERSION_CONFLICT', 'stale') : Response.json({ draftVersion: b.expectedVersion + 1 }));
    routes[DISCARD] = () => Response.json(view({ draft: doc(hero('b1', 'Publicado')), draftVersion: 1, dirty: false }));
    const u = user();
    await renderEditor(view({ dirty: true }));
    await edit(u, '!');
    await advance(1500);
    await u.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Cancelar' }));
    expect(screen.queryByRole('dialog')).toBeNull();
    // se sale del conflicto descartando (reset); después, otro 409 debe abrir el diálogo de nuevo
    await u.click(discardButton());
    await u.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Descartar' }));
    await waitFor(() => expect(statusLine()).toHaveTextContent('Guardado'));
    await select(u, 'Héroe: Publicado');
    await u.type(titleField(), '?');
    await advance(1500);
    expect(await screen.findByRole('dialog', { name: 'Otra sesión guardó cambios en esta portada.' })).toBeInTheDocument();
  });

  it('preloads the properties panel when the browser is idle, once, and on hovering the editor', async () => {
    const { panelLoader, __resetPanelPreloadForTests } = await import('./properties');
    __resetPanelPreloadForTests();
    const load = vi.spyOn(panelLoader, 'load');
    let idle: (() => void) | undefined;
    const ric = vi.fn((cb: () => void) => { idle = cb; return 1; });
    vi.stubGlobal('requestIdleCallback', ric);
    vi.stubGlobal('cancelIdleCallback', vi.fn());
    const u = user();
    await renderEditor();
    expect(ric).toHaveBeenCalledTimes(1);
    expect(load).not.toHaveBeenCalled();
    act(() => idle!());
    expect(load).toHaveBeenCalledTimes(1);
    await u.hover(row('Héroe: Hola'));
    act(() => idle!());
    expect(load).toHaveBeenCalledTimes(1);
  });

  it('preloads on hover when the browser never goes idle', async () => {
    const { panelLoader, __resetPanelPreloadForTests } = await import('./properties');
    __resetPanelPreloadForTests();
    const load = vi.spyOn(panelLoader, 'load');
    vi.stubGlobal('requestIdleCallback', vi.fn(() => 1));
    vi.stubGlobal('cancelIdleCallback', vi.fn());
    const u = user();
    await renderEditor();
    expect(load).not.toHaveBeenCalled();
    await u.hover(row('Héroe: Hola'));
    expect(load).toHaveBeenCalledTimes(1);
  });
});

describe('SiteEditor — portada de ejemplo para una institución nueva', () => {
  beforeEach(() => { fakeTimers(); mockServer(); });
  afterEach(realTimers);
  const sample = () => buildTemplate('portada-completa', { defaultLocale: 'es', locales: ['es', 'en'], tenantName: 'Instituto Demo', style: siteStyleFor('aurora') });

  it('starts from the complete sample home and autosaves it as the draft, without publishing', async () => {
    render(<SiteEditor initial={view({ draft: doc(), draftVersion: 0, publishedVersion: 0 })} defaultLocale="es" locales={['es', 'en']} tenantName="Instituto Demo" themeCode="aurora" startContent={sample()} />);
    const types = sample().blocks.map((b) => b.type);
    expect(Array.from(document.querySelectorAll('[data-canvas-block]')).map((el) => el.getAttribute('data-type'))).toEqual(types);
    expect(screen.queryByText('La página está vacía. Añade un bloque desde la paleta.')).toBeNull();
    await advance(1500);
    expect(count(DRAFT)).toBe(1);
    expect(bodyOf(DRAFT).expectedVersion).toBe(0);
    expect(bodyOf(DRAFT).content.blocks.map((b: SiteBlock) => b.type)).toEqual(types);
    await waitFor(() => expect(statusLine()).toHaveAttribute('data-save-status', 'saved'));
    expect(count(PUBLISH)).toBe(0);
    // Deshacer no vuelve a la página vacía: la portada de ejemplo es el punto de partida.
    expect(screen.getByRole('button', { name: 'Deshacer' })).toBeDisabled();
  });

  it('keeps an empty draft empty (and unsaved) once something was published', async () => {
    render(<SiteEditor initial={view({ draft: doc(), publishedVersion: 1 })} defaultLocale="es" locales={['es', 'en']} tenantName="Instituto Demo" startContent={sample()} />);
    expect(screen.getByText('La página está vacía. Añade un bloque desde la paleta.')).toBeInTheDocument();
    await advance(1500);
    expect(count(DRAFT)).toBe(0);
  });
});
