import { act } from '@testing-library/react';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent as ue, waitFor, within } from '@/test/render';
import type { SiteBlock, SiteContent, SiteHomeAdmin } from '@/lib/site/types';
import { NextIntlClientProvider } from 'next-intl';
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
beforeAll(async () => {
  await Promise.all([import('./publish-actions'), import('./conflict-dialog'), import('./properties/block-panel'), import('./templates-dialog'), import('./history-dialog')]);
});

let calls: Call[];
let routes: Record<string, Handler>;
const count = (key: string) => calls.filter((c) => `${c.method} ${c.path}` === key).length;
const bodyOf = (key: string, n = 0) => calls.filter((c) => `${c.method} ${c.path}` === key)[n]?.body;
const DRAFT = 'PUT /bff/tenant/site/home/draft';
const HOME = 'GET /bff/tenant/site/home';
const REVISIONS = 'GET /bff/tenant/site/home/revisions';
const restorePath = (id: string) => `POST /bff/tenant/site/home/revisions/${id}/restore`;
const revisionPath = (id: string) => `GET /bff/tenant/site/home/revisions/${id}`;

function mockServer(extra: Record<string, Handler> = {}) {
  calls = [];
  routes = { [DRAFT]: (b) => Response.json({ draftVersion: (b as { expectedVersion: number }).expectedVersion + 1 }), ...extra };
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = new URL(String(input), 'http://x.test');
    const call: Call = { method: init?.method ?? 'GET', path: url.pathname, body: typeof init?.body === 'string' ? JSON.parse(init.body) : undefined };
    calls.push(call);
    const handler = routes[`${call.method} ${call.path}`];
    if (!handler) return problem(404, 'NOT_FOUND');
    return handler(call.body, calls);
  });
}
function fakeTimers() {
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'Date'] });
  vi.stubGlobal('jest', { advanceTimersByTime: (ms: number) => vi.advanceTimersByTime(ms) });
}
function realTimers() { vi.unstubAllGlobals(); vi.useRealTimers(); vi.restoreAllMocks(); }
async function axeReal(el: Element) { vi.useRealTimers(); await expectNoA11yViolations(el); }
const user = () => ue.setup({ advanceTimers: vi.advanceTimersByTime });
const renderEditor = (initial: SiteHomeAdmin = view()) => render(<SiteEditor initial={initial} defaultLocale="es" locales={['es', 'en']} tenantName="Instituto Demo" />);
const advance = (ms: number) => act(async () => { await vi.advanceTimersByTimeAsync(ms); });
const row = (name: string) => screen.getByRole('button', { name });
const titleField = () => screen.getByRole('textbox', { name: /^Título \(Español\)/ });
const canvasHeading = (name: string) => within(screen.getByRole('region', { name: 'Vista previa de la portada' })).getByRole('heading', { name });
const statusLine = () => document.querySelector('[data-save-status]') as HTMLElement;
async function edit(u: ReturnType<typeof user>, text: string) {
  await u.click(row('Héroe: Hola'));
  await screen.findByRole('heading', { name: /^Bloque:/ });
  await u.type(titleField(), text);
}

describe('SiteEditor — plantillas', () => {
  beforeEach(() => { fakeTimers(); mockServer(); });
  afterEach(realTimers);

  const open = async (u: ReturnType<typeof user>) => {
    await u.click(screen.getByRole('button', { name: 'Plantillas' }));
    return screen.findByRole('dialog', { name: 'Plantillas de arranque' });
  };

  it('lists the templates with their name, description and number of blocks, and passes axe', async () => {
    const u = user();
    await renderEditor();
    const dialog = await open(u);
    for (const name of ['Institución educativa', 'Academia de cursos', 'Mínima', 'Portada completa']) expect(within(dialog).getByText(name)).toBeInTheDocument();
    expect(within(dialog).getByText(/Solo cambia textos e imágenes\./, { selector: '[data-template="portada-completa"] *' })).toBeInTheDocument();
    expect(within(dialog).getByRole('list', { name: 'Plantillas de arranque disponibles' })).toBeInTheDocument();   // la clave `listLabel` existe en es.json (antes salía MISSING_MESSAGE)
    expect(within(dialog).getAllByRole('button', { name: /^Usar la plantilla/ })).toHaveLength(4);
    expect(within(dialog).getByText('6 bloques', { selector: '[data-template="institucion-educativa"] *' })).toBeInTheDocument();
    expect(within(dialog).getByText('3 bloques', { selector: '[data-template="minima"] *' })).toBeInTheDocument();
    await axeReal(dialog);
  });

  it('replaces an empty editor straight away, with the tenant name, and Undo brings the empty page back', async () => {
    const u = user();
    await renderEditor(view({ draft: doc(), publishedVersion: 1 }));
    const dialog = await open(u);
    await u.click(within(dialog).getByRole('button', { name: 'Usar la plantilla «Mínima»' }));
    expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole('dialog', { name: 'Plantillas de arranque' })).not.toBeInTheDocument());
    expect(canvasHeading('Instituto Demo')).toBeInTheDocument();
    await u.click(screen.getByRole('button', { name: 'Deshacer' }));
    expect(screen.getByText('La página está vacía. Añade un bloque desde la paleta.')).toBeInTheDocument();
  });

  it('asks for confirmation when there is content, can be cancelled, and Undo restores the previous content', async () => {
    const u = user();
    await renderEditor();
    let dialog = await open(u);
    await u.click(within(dialog).getByRole('button', { name: 'Usar la plantilla «Mínima»' }));
    const alert = await screen.findByRole('alertdialog', { name: '¿Reemplazar el contenido?' });
    expect(alert).toHaveTextContent('Se reemplazará el contenido actual. Podrás deshacerlo.');
    await u.click(within(alert).getByRole('button', { name: 'Cancelar' }));
    expect(document.querySelector('[data-canvas-block="b1"]')).toBeInTheDocument(); // sigue el contenido anterior
    dialog = screen.getByRole('dialog', { name: 'Plantillas de arranque' });
    await u.click(within(dialog).getByRole('button', { name: 'Usar la plantilla «Mínima»' }));
    await u.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Reemplazar' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(canvasHeading('Instituto Demo')).toBeInTheDocument();
    await u.click(screen.getByRole('button', { name: 'Deshacer' }));
    expect(canvasHeading('Hola')).toBeInTheDocument();
  });

  it('the replacement confirmation passes axe', async () => {
    const u = user();
    await renderEditor();
    const dialog = await open(u);
    await u.click(within(dialog).getByRole('button', { name: 'Usar la plantilla «Mínima»' }));
    await axeReal(await screen.findByRole('alertdialog', { name: '¿Reemplazar el contenido?' }));
  });

  it('the template is saved by the autosave like any other edit', async () => {
    const u = user();
    await renderEditor(view({ draft: doc(), publishedVersion: 1 }));
    const dialog = await open(u);
    await u.click(within(dialog).getByRole('button', { name: 'Usar la plantilla «Mínima»' }));
    await advance(1500);
    expect(count(DRAFT)).toBe(1);
    expect(bodyOf(DRAFT).content.blocks.map((b: SiteBlock) => b.type)).toEqual(['hero', 'loginCard', 'footer']);
  });

  it('returns the focus to the Plantillas button when the dialog closes', async () => {
    const u = user();
    await renderEditor();
    await open(u);
    await u.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    await waitFor(() => expect(screen.getByRole('button', { name: 'Plantillas' })).toHaveFocus());
  });

  it('returns the focus to the Plantillas button after applying a template', async () => {
    const u = user();
    await renderEditor();
    const dialog = await open(u);
    await u.click(within(dialog).getByRole('button', { name: 'Usar la plantilla «Mínima»' }));
    await u.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Reemplazar' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    await waitFor(() => expect(screen.getByRole('button', { name: 'Plantillas' })).toHaveFocus());
  });

  it('is disabled with a reason while there is a version conflict', async () => {
    routes[DRAFT] = () => problem(409, 'VERSION_CONFLICT', 'stale');
    routes[HOME] = () => Response.json(view({ draft: doc(hero('b1', 'Del servidor')), draftVersion: 7 }));
    const u = user();
    await renderEditor();
    await edit(u, '!');
    await advance(1500);
    await screen.findByRole('dialog', { name: 'Otra sesión guardó cambios en esta portada.' });
    await u.click(screen.getByRole('button', { name: 'Cancelar' }));
    const button = screen.getByRole('button', { name: 'Plantillas' });
    expect(button).toBeDisabled();
    expect(button).toHaveAccessibleDescription('Resuelve primero el conflicto de versiones.');
  });
});

const REV2 = { id: 'r2', version: 2, note: 'Cambio de lema', createdAt: '2026-10-09T15:30:00Z', createdBy: 'Ana Paredes' };
const REV1 = { id: 'r1', version: 1, note: null, createdAt: '2026-10-01T09:00:00Z', createdBy: null };
const IMG = uuid(3);
const RESTORED = doc(hero('h1', 'Lema antiguo'), { id: 'i1', type: 'image', props: { image: { assetId: IMG, alt: { es: 'Fachada' } } } } as SiteBlock);

describe('SiteEditor — historial', () => {
  beforeEach(() => {
    fakeTimers();
    mockServer({
      [REVISIONS]: () => Response.json([REV2, REV1]),
      [revisionPath('r2')]: () => Response.json({ content: RESTORED }),
      [revisionPath('r1')]: () => Response.json({ content: doc(hero('x', 'Primera versión'), { ...hero('hid', 'Oculto'), hidden: true }) }),
      [restorePath('r2')]: () => Response.json(view({ draft: RESTORED, draftVersion: 9, publishedVersion: 2, publishedAt: '2026-10-09T15:30:00Z', dirty: true, assets: { [IMG]: 'https://cdn.test/fachada.png' } })),
    });
  });
  afterEach(realTimers);

  const open = async (u: ReturnType<typeof user>) => {
    await u.click(screen.getByRole('button', { name: 'Historial' }));
    return screen.findByRole('dialog', { name: 'Historial de versiones' });
  };
  const pick = async (u: ReturnType<typeof user>, dialog: HTMLElement, version: number) => u.click(await within(dialog).findByRole('radio', { name: new RegExp(`^Versión ${version}`) }));

  it('shows a loading state and then the revisions with version, date, note and author (when present); passes axe', async () => {
    let release: () => void = () => {};
    routes[REVISIONS] = () => new Promise<Response>((r) => { release = () => r(Response.json([REV2, REV1])); });
    const u = user();
    await renderEditor();
    const dialog = await open(u);
    expect(within(dialog).getByText('Cargando versiones…')).toBeInTheDocument();
    release();
    const v2 = await within(dialog).findByRole('radio', { name: /^Versión 2/ });
    expect(v2).toHaveAccessibleName(expect.stringContaining('Cambio de lema'));
    expect(v2).toHaveAccessibleName(expect.stringContaining('Ana Paredes'));
    expect(v2).toHaveAccessibleName(expect.stringContaining('9 oct 2026'));
    const v1 = within(dialog).getByRole('radio', { name: /^Versión 1/ });
    expect(v1).not.toHaveAccessibleName(expect.stringContaining('por'));
    await axeReal(dialog);
  });

  it('formats the revision dates in the zone of the user, not the one of the browser', async () => {
    const u = user();
    // 2026-10-09T15:30Z en Tokio es el 10 de octubre a las 0:30.
    render(<NextIntlClientProvider locale="es" messages={es} timeZone="Asia/Tokyo">
      <SiteEditor initial={view()} defaultLocale="es" locales={['es', 'en']} tenantName="Instituto Demo" />
    </NextIntlClientProvider>);
    const dialog = await open(u);
    expect(await within(dialog).findByRole('radio', { name: /^Versión 2/ })).toHaveAccessibleName(expect.stringContaining('10 oct 2026, 0:30'));
  });

  it('shows the empty state and the error state with a retry', async () => {
    routes[REVISIONS] = () => Response.json([]);
    const u = user();
    await renderEditor();
    const dialog = await open(u);
    expect(await within(dialog).findByText('Aún no hay versiones publicadas.')).toBeInTheDocument();
    await u.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    routes[REVISIONS] = () => problem(500, 'X');
    const again = await open(u);
    expect(await within(again).findByText('No se pudo cargar el historial.')).toBeInTheDocument();
    routes[REVISIONS] = () => Response.json([REV1]);
    await u.click(within(again).getByRole('button', { name: 'Reintentar' }));
    expect(await within(again).findByRole('radio', { name: /^Versión 1/ })).toBeInTheDocument();
  });

  it('says so on a 403', async () => {
    routes[REVISIONS] = () => problem(403, 'FORBIDDEN');
    const u = user();
    await renderEditor();
    const dialog = await open(u);
    expect(await within(dialog).findByText('No tienes permiso para ver el historial.')).toBeInTheDocument();
  });

  it('previews the selected revision read-only (hidden blocks omitted, headings demoted) in a scroll region', async () => {
    const u = user();
    await renderEditor();
    const dialog = await open(u);
    expect(within(dialog).getByText('Selecciona una versión para ver cómo era.')).toBeInTheDocument();
    expect(within(dialog).getByRole('button', { name: 'Restaurar al borrador' })).toBeDisabled();
    await pick(u, dialog, 1);
    const preview = await within(dialog).findByRole('region', { name: 'Vista previa de la versión 1' });
    expect(await within(preview).findByText('Primera versión')).toBeInTheDocument();
    expect(within(preview).queryByText('Oculto')).not.toBeInTheDocument();
    expect(preview.querySelector('h1')).toBeNull();
    expect(count(revisionPath('r1'))).toBe(1);
    await axeReal(dialog);
  });

  it('restores into the draft: POST with the id, adopts the HomeView, no PUT afterwards, undo, announcement and focus', async () => {
    const u = user();
    await renderEditor();
    const dialog = await open(u);
    await pick(u, dialog, 2);
    await within(dialog).findByRole('region', { name: 'Vista previa de la versión 2' });
    await u.click(within(dialog).getByRole('button', { name: 'Restaurar al borrador' }));
    expect(dialog).toHaveTextContent('El borrador actual se sustituirá por esta versión; lo publicado no cambia. Podrás deshacerlo.');
    expect(count(restorePath('r2'))).toBe(0);
    await u.click(within(dialog).getByRole('button', { name: 'Restaurar' }));
    await waitFor(() => expect(count(restorePath('r2'))).toBe(1));
    expect(bodyOf(restorePath('r2'))).toEqual({ expectedVersion: 1 });
    expect(await screen.findByText('Versión 2 restaurada en el borrador')).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(canvasHeading('Lema antiguo')).toBeInTheDocument();
    expect(document.querySelector('[data-canvas-block="i1"] img')).toHaveAttribute('src', expect.stringContaining('fachada.png'));
    expect(statusLine()).toHaveTextContent('Guardado');
    expect(screen.getByRole('button', { name: 'Publicar' })).toBeEnabled(); // dirty = true
    await advance(5000);
    expect(count(DRAFT)).toBe(0);
    await waitFor(() => expect(screen.getByRole('button', { name: 'Historial' })).toHaveFocus());
    // Deshacer vuelve al contenido anterior y se guarda sobre la versión re-basada (9).
    await u.click(screen.getByRole('button', { name: 'Deshacer' }));
    expect(canvasHeading('Hola')).toBeInTheDocument();
    await advance(1500);
    expect(count(DRAFT)).toBe(1);
    expect(bodyOf(DRAFT).expectedVersion).toBe(9);
  });

  it('with pending edits it warns, saves them first and still does not save the restored content', async () => {
    const u = user();
    await renderEditor();
    await edit(u, '!');
    expect(statusLine()).toHaveTextContent('Cambios sin guardar');
    const dialog = await open(u);
    await pick(u, dialog, 2);
    await within(dialog).findByRole('region', { name: 'Vista previa de la versión 2' });
    await u.click(within(dialog).getByRole('button', { name: 'Restaurar al borrador' }));
    expect(dialog).toHaveTextContent('Tienes cambios sin guardar: se sustituirán también.');
    await u.click(within(dialog).getByRole('button', { name: 'Restaurar' }));
    await waitFor(() => expect(count(restorePath('r2'))).toBe(1));
    expect(bodyOf(restorePath('r2'))).toEqual({ expectedVersion: 2 }); // la versión que devolvió el guardado previo
    expect(count(DRAFT)).toBe(1); // flush antes de restaurar
    expect(calls.findIndex((c) => c.method === 'PUT')).toBeLessThan(calls.findIndex((c) => c.method === 'POST'));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    await advance(5000);
    expect(count(DRAFT)).toBe(1);
    expect(canvasHeading('Lema antiguo')).toBeInTheDocument();
  });

  it('a VERSION_CONFLICT on restore closes the history and opens the conflict dialog, keeping the local draft', async () => {
    routes[restorePath('r2')] = () => problem(409, 'VERSION_CONFLICT', 'stale');
    const u = user();
    await renderEditor();
    const dialog = await open(u);
    await pick(u, dialog, 2);
    await within(dialog).findByRole('region', { name: 'Vista previa de la versión 2' });
    await u.click(within(dialog).getByRole('button', { name: 'Restaurar al borrador' }));
    await u.click(within(dialog).getByRole('button', { name: 'Restaurar' }));
    expect(await screen.findByRole('dialog', { name: 'Otra sesión guardó cambios en esta portada.' })).toBeInTheDocument();
    expect(statusLine()).toHaveTextContent('Conflicto');
    expect(document.querySelector('[data-canvas-block="b1"]')).toHaveTextContent('Hola'); // el borrador local no cambió
  });

  it('shows a failure in the dialog, keeps it open and can retry', async () => {
    routes[restorePath('r2')] = () => problem(404, 'NOT_FOUND');
    const u = user();
    await renderEditor();
    const dialog = await open(u);
    await pick(u, dialog, 2);
    await within(dialog).findByRole('region', { name: 'Vista previa de la versión 2' });
    await u.click(within(dialog).getByRole('button', { name: 'Restaurar al borrador' }));
    await u.click(within(dialog).getByRole('button', { name: 'Restaurar' }));
    expect(await within(dialog).findByText('Esa versión ya no existe.')).toBeInTheDocument();
    expect(document.querySelector('[data-canvas-block="b1"]')).toBeInTheDocument(); // el borrador no cambió
    routes[restorePath('r2')] = () => Response.json(view({ draft: RESTORED, draftVersion: 9, dirty: true }));
    await u.click(within(dialog).getByRole('button', { name: 'Restaurar' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(canvasHeading('Lema antiguo')).toBeInTheDocument();
  });

  it('disables the restore with a reason while the document is invalid', async () => {
    const u = user();
    await renderEditor(view({ draft: doc(cta('https://a.example')) }));
    await u.click(row('Llamada a la acción: Llamada'));
    await screen.findByRole('heading', { name: /^Bloque:/ });
    const href = screen.getByRole('textbox', { name: /^Enlace del botón/ });
    await u.clear(href);
    await u.paste('javascript:x');
    const dialog = await open(u);
    await pick(u, dialog, 2);
    await within(dialog).findByRole('region', { name: 'Vista previa de la versión 2' });
    const button = within(dialog).getByRole('button', { name: 'Restaurar al borrador' });
    expect(button).toBeDisabled();
    expect(button).toHaveAccessibleDescription('Corrige los campos marcados antes de restaurar.');
  });

  it('disables the restore with a reason while there is a version conflict', async () => {
    routes[DRAFT] = () => problem(409, 'VERSION_CONFLICT', 'stale');
    routes[HOME] = () => Response.json(view({ draft: doc(hero('b1', 'Del servidor')), draftVersion: 7 }));
    const u = user();
    await renderEditor();
    await edit(u, '!');
    await advance(1500);
    await screen.findByRole('dialog', { name: 'Otra sesión guardó cambios en esta portada.' });
    await u.click(screen.getByRole('button', { name: 'Cancelar' }));
    const dialog = await open(u);
    await pick(u, dialog, 2);
    await within(dialog).findByRole('region', { name: 'Vista previa de la versión 2' });
    const button = within(dialog).getByRole('button', { name: 'Restaurar al borrador' });
    expect(button).toBeDisabled();
    expect(button).toHaveAccessibleDescription('Resuelve primero el conflicto de versiones.');
  });

  it('does not throw on a malformed date', async () => {
    routes[REVISIONS] = () => Response.json([{ ...REV1, createdAt: 'no-es-fecha' }]);
    const u = user();
    await renderEditor();
    const dialog = await open(u);
    expect(await within(dialog).findByRole('radio', { name: /^Versión 1/ })).toHaveAccessibleName(expect.stringContaining('Publicada el no-es-fecha'));
  });

  it('ignores changes of revision while a restore is in flight without dropping the focus', async () => {
    let release: () => void = () => {};
    routes[restorePath('r2')] = () => new Promise<Response>((r) => { release = () => r(Response.json(view({ draft: RESTORED, draftVersion: 9, dirty: true }))); });
    const u = user();
    await renderEditor();
    const dialog = await open(u);
    await pick(u, dialog, 2);
    await within(dialog).findByRole('region', { name: 'Vista previa de la versión 2' });
    await u.click(within(dialog).getByRole('button', { name: 'Restaurar al borrador' }));
    await u.click(within(dialog).getByRole('button', { name: 'Restaurar' }));
    await waitFor(() => expect(count(restorePath('r2'))).toBe(1));
    const other = within(dialog).getByRole('radio', { name: /^Versión 1/ });
    expect(other).not.toBeDisabled();
    act(() => other.focus());
    await u.click(other);
    expect(other).toHaveFocus();
    expect(within(dialog).getByRole('region', { name: 'Vista previa de la versión 2' })).toBeInTheDocument();
    await act(async () => { release(); });
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  });

  it('ignores the arrow keys on the revision list while a restore is in flight', async () => {
    let release: () => void = () => {};
    routes[restorePath('r2')] = () => new Promise<Response>((r) => { release = () => r(Response.json(view({ draft: RESTORED, draftVersion: 9, dirty: true }))); });
    const u = user();
    await renderEditor();
    const dialog = await open(u);
    await pick(u, dialog, 2);
    await within(dialog).findByRole('region', { name: 'Vista previa de la versión 2' });
    await u.click(within(dialog).getByRole('button', { name: 'Restaurar al borrador' }));
    await u.click(within(dialog).getByRole('button', { name: 'Restaurar' }));
    await waitFor(() => expect(count(restorePath('r2'))).toBe(1));
    const selected = within(dialog).getByRole('radio', { name: /^Versión 2/ });
    act(() => selected.focus());
    await u.keyboard('{ArrowDown}');
    await u.keyboard('{ArrowUp}');
    expect(within(dialog).getByRole('radio', { name: /^Versión 2/ })).toBeChecked();
    expect(within(dialog).getByRole('radio', { name: /^Versión 2/ })).toHaveFocus();
    expect(within(dialog).getByRole('region', { name: 'Vista previa de la versión 2' })).toBeInTheDocument();
    await act(async () => { release(); });
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  });

  it('a restore that leaves the draft equal to the published one is clean, and the baseline is the restored draft', async () => {
    routes[restorePath('r2')] = () => Response.json(view({ draft: RESTORED, draftVersion: 9, publishedVersion: 2, publishedAt: '2026-10-09T15:30:00Z', dirty: false, assets: { [IMG]: 'https://cdn.test/fachada.png' } }));
    const u = user();
    await renderEditor(view({ dirty: true }));
    const dialog = await open(u);
    await pick(u, dialog, 2);
    await within(dialog).findByRole('region', { name: 'Vista previa de la versión 2' });
    await u.click(within(dialog).getByRole('button', { name: 'Restaurar al borrador' }));
    await u.click(within(dialog).getByRole('button', { name: 'Restaurar' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(screen.getByRole('button', { name: 'Publicar' })).toBeDisabled();
    await u.click(row('Héroe: Lema antiguo'));
    await screen.findByRole('heading', { name: /^Bloque:/ });
    await u.type(titleField(), '!');
    expect(screen.getByRole('button', { name: 'Publicar' })).toBeEnabled();
    await u.type(titleField(), '{Backspace}');
    expect(screen.getByRole('button', { name: 'Publicar' })).toBeDisabled();
  });

  it('returns the focus to the Historial button when closed with Escape', async () => {
    const u = user();
    await renderEditor();
    await open(u);
    await u.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    await waitFor(() => expect(screen.getByRole('button', { name: 'Historial' })).toHaveFocus());
  });
});
