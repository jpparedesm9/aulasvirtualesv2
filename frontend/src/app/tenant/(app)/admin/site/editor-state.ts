import { MAX_BLOCKS } from '@/lib/site/schema';
import type { LocalizedText, SiteBlock, SiteBlockType, SiteContent } from '@/lib/site/types';

export { MAX_BLOCKS };
export const MAX_UNDO = 50;

export interface EditorState {
  content: SiteContent;
  selectedId: string | null;
  undo: SiteContent[];
  /** Pestaña de idioma que se está editando. */
  locale: string;
  /** Última edición de texto agrupable (clave y marca de tiempo): las ediciones seguidas con la misma clave comparten un paso de deshacer. */
  lastEdit: { key: string; at: number } | null;
}

/** Ediciones con la misma clave separadas por menos de esto (ms) forman una ráfaga: un único paso de deshacer. */
export const COALESCE_WINDOW_MS = 1000;

/** Parche profundo de `props`: los objetos se fusionan, los arrays se reemplazan y `undefined` (o null) borra la clave. */
export type DeepPatch = { [key: string]: unknown };

export type EditorAction =
  | { type: 'add'; block: SiteBlock; atIndex?: number }
  | { type: 'move'; id: string; toIndex: number }
  | { type: 'duplicate'; id: string; idFactory?: () => string }
  | { type: 'toggleHidden'; id: string }
  | { type: 'remove'; id: string }
  /** `coalesce` (`bloque:campo:idioma`) y `at` (el llamador pasa `Date.now()`) agrupan una ráfaga de escritura en un solo paso de deshacer. */
  | { type: 'update'; id: string; patch: DeepPatch; coalesce?: string; at?: number }
  | { type: 'select'; id: string | null }
  | { type: 'undo' }
  | { type: 'replace'; content: SiteContent }
  | { type: 'setLocale'; locale: string };

// ---------------------------------------------------------------- ids

export function randomBlockId(): string {
  const bytes = new Uint8Array(4);
  crypto.getRandomValues(bytes);
  return 'b_' + Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
}

// ---------------------------------------------------------------- helpers

function isPlainObject(v: unknown): v is Record<string, unknown> {
  return typeof v === 'object' && v !== null && !Array.isArray(v);
}

/** Claves que nunca se copian de un parche o bloque: asignarlas cambiaría el prototipo del objeto resultante. */
const FORBIDDEN_KEYS: ReadonlySet<string> = new Set(['__proto__', 'constructor', 'prototype']);

/** Copia profunda sin claves null/undefined (en arrays se descartan esos elementos) ni claves prohibidas. */
function clean(v: unknown): unknown {
  if (Array.isArray(v)) return v.filter((x) => x !== null && x !== undefined).map(clean);
  if (isPlainObject(v)) {
    const out: Record<string, unknown> = {};
    for (const [k, x] of Object.entries(v)) {
      if (FORBIDDEN_KEYS.has(k)) continue;
      if (x !== null && x !== undefined) out[k] = clean(x);
    }
    return out;
  }
  return v;
}

function mergePatch(target: Record<string, unknown>, patch: DeepPatch): Record<string, unknown> {
  const out: Record<string, unknown> = { ...target };
  for (const [k, v] of Object.entries(patch)) {
    if (FORBIDDEN_KEYS.has(k)) continue;
    if (v === undefined || v === null) delete out[k];
    else if (isPlainObject(v) && isPlainObject(out[k])) out[k] = mergePatch(out[k] as Record<string, unknown>, v);
    else out[k] = clean(v);
  }
  return out;
}

function deepEqual(a: unknown, b: unknown): boolean {
  if (a === b) return true;
  if (Array.isArray(a) || Array.isArray(b)) {
    return Array.isArray(a) && Array.isArray(b) && a.length === b.length && a.every((x, i) => deepEqual(x, b[i]));
  }
  if (isPlainObject(a) && isPlainObject(b)) {
    const ka = Object.keys(a);
    return ka.length === Object.keys(b).length && ka.every((k) => k in b && deepEqual(a[k], b[k]));
  }
  return false;
}

function withContent(state: EditorState, blocks: SiteBlock[], selectedId: string | null = state.selectedId): EditorState {
  const undo = [...state.undo, state.content].slice(-MAX_UNDO);
  return { ...state, content: { ...state.content, blocks }, undo, selectedId, lastEdit: null };
}

function uniqueId(blocks: SiteBlock[], factory: () => string): string {
  const taken = new Set(blocks.map((b) => b.id));
  for (let i = 0; i < 100; i++) {
    const id = factory();
    if (!taken.has(id)) return id;
  }
  throw new Error('could not generate a unique block id');
}

function fixSelection(selectedId: string | null, content: SiteContent): string | null {
  return selectedId !== null && content.blocks.some((b) => b.id === selectedId) ? selectedId : null;
}

// ---------------------------------------------------------------- reducer

export function editorReducer(state: EditorState, action: EditorAction): EditorState {
  const blocks = state.content.blocks;
  const indexOf = (id: string) => blocks.findIndex((b) => b.id === id);

  switch (action.type) {
    case 'add': {
      if (blocks.length >= MAX_BLOCKS || indexOf(action.block.id) >= 0) return state;
      const requested = Number.isNaN(action.atIndex) ? undefined : action.atIndex;
      const at = Math.max(0, Math.min(requested ?? blocks.length, blocks.length));
      const next = [...blocks.slice(0, at), clean(action.block) as SiteBlock, ...blocks.slice(at)];
      return withContent(state, next, action.block.id);
    }
    case 'move': {
      const from = indexOf(action.id);
      if (from < 0 || Number.isNaN(action.toIndex)) return state;
      const to = Math.max(0, Math.min(action.toIndex, blocks.length - 1));
      if (to === from) return state;
      const next = [...blocks];
      const [item] = next.splice(from, 1);
      next.splice(to, 0, item!);
      return withContent(state, next);
    }
    case 'duplicate': {
      const from = indexOf(action.id);
      if (from < 0 || blocks.length >= MAX_BLOCKS) return state;
      const id = uniqueId(blocks, action.idFactory ?? randomBlockId);
      const copy = { ...(clean(blocks[from]!) as SiteBlock), id } as SiteBlock;
      const next = [...blocks.slice(0, from + 1), copy, ...blocks.slice(from + 1)];
      return withContent(state, next, id);
    }
    case 'toggleHidden': {
      const i = indexOf(action.id);
      if (i < 0) return state;
      const { hidden, ...rest } = blocks[i]!;
      const toggled = (hidden === true ? rest : { ...rest, hidden: true }) as SiteBlock;
      return withContent(state, blocks.map((b, j) => (j === i ? toggled : b)));
    }
    case 'remove': {
      const i = indexOf(action.id);
      if (i < 0) return state;
      return withContent(state, blocks.filter((_, j) => j !== i), state.selectedId === action.id ? null : state.selectedId);
    }
    case 'update': {
      const i = indexOf(action.id);
      if (i < 0) return state;
      const b = blocks[i]!;
      const updated = { ...b, props: mergePatch(b.props as Record<string, unknown>, action.patch) } as SiteBlock;
      if (deepEqual(updated.props, b.props)) return state;
      const next = blocks.map((x, j) => (j === i ? updated : x));
      const key = action.coalesce;
      const at = action.at;
      const edit = key !== undefined && at !== undefined && Number.isFinite(at) ? { key, at } : null;
      const last = state.lastEdit;
      if (edit && last && last.key === edit.key && edit.at >= last.at && edit.at - last.at < COALESCE_WINDOW_MS) {
        // Misma ráfaga: el paso de deshacer que queda arriba es el de antes de empezar a escribir.
        return { ...state, content: { ...state.content, blocks: next }, lastEdit: edit };
      }
      return { ...withContent(state, next), lastEdit: edit };
    }
    case 'select':
      return state.selectedId === action.id ? state : { ...state, selectedId: action.id, lastEdit: null };
    case 'undo': {
      if (state.undo.length === 0) return state;
      const content = state.undo[state.undo.length - 1]!;
      let selectedId = fixSelection(state.selectedId, content);
      if (selectedId === null) {
        // Deshacer un borrado: reselecciona el bloque que reaparece.
        const current = new Set(blocks.map((b) => b.id));
        selectedId = content.blocks.find((b) => !current.has(b.id))?.id ?? null;
      }
      return { ...state, content, undo: state.undo.slice(0, -1), selectedId, lastEdit: null };
    }
    case 'replace': {
      if (action.content.blocks.length > MAX_BLOCKS) return state;
      const undo = [...state.undo, state.content].slice(-MAX_UNDO);
      return { ...state, content: action.content, undo, selectedId: fixSelection(state.selectedId, action.content), lastEdit: null };
    }
    case 'setLocale':
      return state.locale === action.locale ? state : { ...state, locale: action.locale, lastEdit: null };
  }
}

// ---------------------------------------------------------------- newBlock

/** Claves de texto por defecto que pide `newBlock`; el llamador las traduce (messages `admin.site.defaults.*`). */
export const DEFAULT_TEXT_KEYS = [
  'hero.title', 'hero.subtitle', 'hero.primaryButton',
  'richText.markdown',
  'features.1.title', 'features.1.text', 'features.2.title', 'features.2.text', 'features.3.title', 'features.3.text',
  'stats.title', 'stats.1.value', 'stats.1.label', 'stats.2.value', 'stats.2.label', 'stats.3.value', 'stats.3.label',
  'programs.title', 'programs.1.title', 'programs.1.text', 'programs.2.title', 'programs.2.text', 'programs.3.title', 'programs.3.text',
  'split.title', 'split.markdown',
  'testimonials.title', 'testimonials.1.quote', 'testimonials.1.name', 'testimonials.1.role', 'testimonials.2.quote', 'testimonials.2.name', 'testimonials.2.role',
  'announcement.text',
  'faq.question', 'faq.answer',
  'cta.title', 'cta.text', 'cta.button',
  'video.title',
  'footer.text',
] as const;

export type DefaultTextKey = (typeof DEFAULT_TEXT_KEYS)[number];

export interface NewBlockContext {
  defaultLocale: string;
  text: (key: DefaultTextKey) => string;
}

export type NewBlockSeed =
  | { assetId: string; alt?: LocalizedText }
  | { courseIds: string[] }
  | { youtubeId: string };

export function newBlock(
  type: SiteBlockType,
  ctx: NewBlockContext,
  seed?: NewBlockSeed,
  idFactory: () => string = randomBlockId,
): SiteBlock {
  // El idioma por defecto no admite texto en blanco (esquema): si la traducción llega vacía, se usa la propia clave.
  const t = (key: DefaultTextKey): LocalizedText => {
    const text = ctx.text(key);
    return { [ctx.defaultLocale]: typeof text === 'string' && text.trim() !== '' ? text : key };
  };
  const id = idFactory();
  const need = <K extends string>(key: K, valid: (v: unknown) => boolean): Record<string, unknown> => {
    const value = seed ? (seed as Record<string, unknown>)[key] : undefined;
    if (!seed || !(key in seed) || !valid(value)) throw new Error(`newBlock('${type}') requires a seed with a valid '${key}'`);
    return seed as Record<string, unknown>;
  };
  const isString = (v: unknown) => typeof v === 'string' && v !== '';
  const isStringArray = (v: unknown) => Array.isArray(v) && v.every((x) => typeof x === 'string');

  switch (type) {
    case 'hero':
      return { id, type, props: { title: t('hero.title'), subtitle: t('hero.subtitle'), align: 'center', primaryButton: { label: t('hero.primaryButton'), href: '/login' } } };
    case 'richText':
      return { id, type, props: { markdown: t('richText.markdown') } };
    case 'image': {
      const s = need('assetId', isString) as { assetId: string; alt?: LocalizedText };
      const image = s.alt ? { assetId: s.assetId, alt: clean(s.alt) as LocalizedText } : { assetId: s.assetId, decorative: true };
      return { id, type, props: { image, width: 'content' } };
    }
    case 'features':
      return {
        id, type,
        props: {
          columns: [
            { icon: 'book-open', title: t('features.1.title'), text: t('features.1.text') },
            { icon: 'users', title: t('features.2.title'), text: t('features.2.text') },
            { icon: 'award', title: t('features.3.title'), text: t('features.3.text') },
          ],
        },
      };
    case 'stats':
      return { id, type, props: { title: t('stats.title'), items: ([1, 2, 3] as const).map((n) => ({ value: t(`stats.${n}.value`), label: t(`stats.${n}.label`) })) } };
    case 'programs':
      return { id, type, props: { title: t('programs.title'), items: ([1, 2, 3] as const).map((n) => ({ title: t(`programs.${n}.title`), text: t(`programs.${n}.text`) })) } };
    case 'split':
      return { id, type, props: { title: t('split.title'), markdown: t('split.markdown'), imageSide: 'end' } };
    case 'testimonials':
      return {
        id, type,
        props: { title: t('testimonials.title'), items: ([1, 2] as const).map((n) => ({ quote: t(`testimonials.${n}.quote`), name: t(`testimonials.${n}.name`), role: t(`testimonials.${n}.role`) })) },
      };
    case 'featuredCourses': {
      const s = need('courseIds', isStringArray) as { courseIds: string[] };
      return { id, type, props: { courseIds: [...s.courseIds] } };
    }
    case 'announcement':
      return { id, type, props: { tone: 'info', text: t('announcement.text') } };
    case 'faq':
      return { id, type, props: { items: [{ question: t('faq.question'), answer: t('faq.answer') }] } };
    case 'cta':
      return { id, type, props: { title: t('cta.title'), text: t('cta.text'), button: { label: t('cta.button'), href: '/login' } } };
    case 'video': {
      const s = need('youtubeId', isString) as { youtubeId: string };
      return { id, type, props: { youtubeId: s.youtubeId, title: t('video.title') } };
    }
    case 'loginCard':
    case 'membership':
      return { id, type, props: {} };
    case 'footer':
      return { id, type, props: { text: t('footer.text'), links: [] } };
    case 'spacer':
      return { id, type, props: { size: 'M' } };
  }
}

// ---------------------------------------------------------------- YouTube

const YOUTUBE_ID = /^[A-Za-z0-9_-]{11}$/;
const YOUTUBE_HOSTS = new Set(['youtube.com', 'www.youtube.com', 'm.youtube.com', 'music.youtube.com', 'youtube-nocookie.com', 'www.youtube-nocookie.com']);

/** Extrae el id de 11 caracteres de un id suelto o de una URL https de YouTube; si no, null. */
export function parseYoutubeId(input: string): string | null {
  const raw = input.trim();
  if (YOUTUBE_ID.test(raw)) return raw;
  let url: URL;
  try {
    url = new URL(raw);
  } catch {
    return null;
  }
  if (url.protocol !== 'https:' || url.username || url.password) return null;
  const host = url.hostname.toLowerCase();
  let candidate: string | null = null;
  if (host === 'youtu.be') {
    candidate = url.pathname.split('/')[1] ?? null;
  } else if (YOUTUBE_HOSTS.has(host)) {
    const parts = url.pathname.split('/').filter(Boolean);
    if (parts[0] === 'watch' && parts.length === 1) candidate = url.searchParams.get('v');
    else if ((parts[0] === 'embed' || parts[0] === 'shorts') && parts.length === 2) candidate = parts[1] ?? null;
  }
  return candidate !== null && YOUTUBE_ID.test(candidate) ? candidate : null;
}
