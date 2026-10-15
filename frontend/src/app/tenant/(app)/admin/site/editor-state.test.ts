import { describe, expect, it } from 'vitest';
import { createSiteContentSchema } from '@/lib/site/schema';
import type { SiteBlock, SiteBlockType, SiteContent } from '@/lib/site/types';
import {
  DEFAULT_TEXT_KEYS,
  MAX_BLOCKS,
  MAX_UNDO,
  editorReducer,
  newBlock,
  parseYoutubeId,
  type EditorState,
} from './editor-state';

const schema = createSiteContentSchema({ defaultLocale: 'es', locales: ['es', 'en'] });
const UUID = '123e4567-e89b-42d3-a456-426614174000';
const ALL_TYPES: SiteBlockType[] = ['hero', 'richText', 'image', 'features', 'stats', 'programs', 'split', 'testimonials', 'featuredCourses', 'announcement', 'faq', 'cta', 'video', 'loginCard', 'membership', 'footer', 'spacer'];

function deepFreeze<T>(o: T): T {
  if (o && typeof o === 'object' && !Object.isFrozen(o)) {
    Object.freeze(o);
    Object.values(o as object).forEach(deepFreeze);
  }
  return o;
}

let counter = 0;
const ctx = { defaultLocale: 'es', text: (k: string) => `t:${k}` };
const idFactory = () => `b_${String(++counter).padStart(8, '0')}`;
const spacer = (id: string): SiteBlock => ({ id, type: 'spacer', props: { size: 'M' } });
const seedFor = (t: SiteBlockType) =>
  t === 'image' ? { assetId: UUID } : t === 'featuredCourses' ? { courseIds: [UUID] } : t === 'video' ? { youtubeId: 'dQw4w9WgXcQ' } : undefined;

function state(ids: string[], extra: Partial<EditorState> = {}): EditorState {
  return deepFreeze({ content: { schemaVersion: 1, blocks: ids.map(spacer) }, selectedId: null, undo: [], lastEdit: null, locale: 'es', ...extra });
}
const ids = (s: EditorState) => s.content.blocks.map((b) => b.id);

function hasNull(v: unknown): boolean {
  if (v === null || v === undefined) return true;
  if (Array.isArray(v)) return v.some(hasNull);
  if (typeof v === 'object') return Object.values(v as object).some(hasNull);
  return false;
}

describe('editorReducer', () => {
  it('add inserts at index, selects and pushes undo', () => {
    const s = state(['a', 'b']);
    const n = editorReducer(s, { type: 'add', block: spacer('x'), atIndex: 1 });
    expect(ids(n)).toEqual(['a', 'x', 'b']);
    expect(n.selectedId).toBe('x');
    expect(n.undo).toHaveLength(1);
    expect(n.undo[0]).toBe(s.content);
    expect(ids(s)).toEqual(['a', 'b']);
  });

  it('add appends by default and clamps the index', () => {
    expect(ids(editorReducer(state(['a']), { type: 'add', block: spacer('x') }))).toEqual(['a', 'x']);
    expect(ids(editorReducer(state(['a']), { type: 'add', block: spacer('x'), atIndex: 99 }))).toEqual(['a', 'x']);
    expect(ids(editorReducer(state(['a']), { type: 'add', block: spacer('x'), atIndex: -5 }))).toEqual(['x', 'a']);
  });

  it('add and duplicate are no-ops beyond the cap', () => {
    const full = state(Array.from({ length: MAX_BLOCKS }, (_, i) => `b${i}`));
    expect(MAX_BLOCKS).toBe(40);
    expect(editorReducer(full, { type: 'add', block: spacer('x') })).toBe(full);
    expect(editorReducer(full, { type: 'duplicate', id: 'b0' })).toBe(full);
  });

  it('add ignores a block whose id already exists', () => {
    const s = state(['a']);
    expect(editorReducer(s, { type: 'add', block: spacer('a') })).toBe(s);
  });

  it('move places the block at its final position', () => {
    const s = state(['a', 'b', 'c', 'd']);
    expect(ids(editorReducer(s, { type: 'move', id: 'a', toIndex: 2 }))).toEqual(['b', 'c', 'a', 'd']);
    expect(ids(editorReducer(s, { type: 'move', id: 'd', toIndex: 0 }))).toEqual(['d', 'a', 'b', 'c']);
    expect(ids(editorReducer(s, { type: 'move', id: 'a', toIndex: 99 }))).toEqual(['b', 'c', 'd', 'a']);
    expect(editorReducer(s, { type: 'move', id: 'b', toIndex: 1 })).toBe(s);
    expect(editorReducer(s, { type: 'move', id: 'zzz', toIndex: 1 })).toBe(s);
    expect(editorReducer(s, { type: 'move', id: 'a', toIndex: 2 }).undo).toHaveLength(1);
  });

  it('duplicate copies with new id right after and selects it', () => {
    const s = state(['a', 'b']);
    const n = editorReducer(s, { type: 'duplicate', id: 'a', idFactory });
    expect(n.content.blocks).toHaveLength(3);
    expect(n.content.blocks[0]!.id).toBe('a');
    expect(n.content.blocks[1]!.id).not.toBe('a');
    expect(n.content.blocks[2]!.id).toBe('b');
    expect(n.content.blocks[1]!.props).toEqual(s.content.blocks[0]!.props);
    expect(n.content.blocks[1]!.props).not.toBe(s.content.blocks[0]!.props);
    expect(n.selectedId).toBe(n.content.blocks[1]!.id);
    expect(n.undo).toHaveLength(1);
    expect(editorReducer(s, { type: 'duplicate', id: 'nope' })).toBe(s);
  });

  it('ids stay unique after repeated duplicates', () => {
    let s = state(['a']);
    for (let i = 0; i < 30; i++) s = editorReducer(s, { type: 'duplicate', id: 'a' });
    const all = ids(s);
    expect(new Set(all).size).toBe(all.length);
    expect(all).toHaveLength(31);
    expect(schema.safeParse(s.content).success).toBe(true);
  });

  it('duplicate avoids collisions from a colliding idFactory', () => {
    const s = state(['a', 'b']);
    const queue = ['a', 'b', 'c'];
    const n = editorReducer(s, { type: 'duplicate', id: 'a', idFactory: () => queue.shift()! });
    expect(ids(n)).toEqual(['a', 'c', 'b']);
  });

  it('toggleHidden toggles and removes the key when visible again', () => {
    const s = state(['a']);
    const h = editorReducer(s, { type: 'toggleHidden', id: 'a' });
    expect(h.content.blocks[0]!.hidden).toBe(true);
    const v = editorReducer(h, { type: 'toggleHidden', id: 'a' });
    expect('hidden' in v.content.blocks[0]!).toBe(false);
    expect('hidden' in s.content.blocks[0]!).toBe(false);
    expect(v.undo).toHaveLength(2);
    expect(editorReducer(s, { type: 'toggleHidden', id: 'nope' })).toBe(s);
  });

  it('remove clears selection only if selected', () => {
    const s = state(['a', 'b'], { selectedId: 'a' });
    const n = editorReducer(s, { type: 'remove', id: 'a' });
    expect(ids(n)).toEqual(['b']);
    expect(n.selectedId).toBeNull();
    const m = editorReducer(s, { type: 'remove', id: 'b' });
    expect(m.selectedId).toBe('a');
    expect(editorReducer(s, { type: 'remove', id: 'nope' })).toBe(s);
  });

  it('undo after remove restores order and selection', () => {
    const s = state(['a', 'b', 'c'], { selectedId: 'b' });
    const removed = editorReducer(s, { type: 'remove', id: 'b' });
    const back = editorReducer(removed, { type: 'undo' });
    expect(ids(back)).toEqual(['a', 'b', 'c']);
    expect(back.selectedId).toBe('b');
    expect(back.undo).toHaveLength(0);
  });

  it('undo fixes the selection when the block no longer exists', () => {
    let s = state(['a']);
    s = editorReducer(s, { type: 'add', block: spacer('x') });
    expect(s.selectedId).toBe('x');
    const back = editorReducer(s, { type: 'undo' });
    expect(ids(back)).toEqual(['a']);
    expect(back.selectedId).toBeNull();
  });

  it('undo with empty stack is a no-op', () => {
    const s = state(['a']);
    expect(editorReducer(s, { type: 'undo' })).toBe(s);
  });

  it('undo stack is capped at 50 keeping the most recent', () => {
    let s = state(['a']);
    for (let i = 0; i < 60; i++) s = editorReducer(s, { type: 'toggleHidden', id: 'a' });
    expect(MAX_UNDO).toBe(50);
    expect(s.undo).toHaveLength(50);
    const back = editorReducer(s, { type: 'undo' });
    expect(back.content.blocks[0]!.hidden).toBe(true); // 59 toggles -> hidden
  });

  it('select and setLocale do not touch undo', () => {
    const s = state(['a']);
    const n = editorReducer(editorReducer(s, { type: 'select', id: 'a' }), { type: 'setLocale', locale: 'en' });
    expect(n.selectedId).toBe('a');
    expect(n.locale).toBe('en');
    expect(n.undo).toHaveLength(0);
    expect(editorReducer(n, { type: 'select', id: null }).selectedId).toBeNull();
  });

  it('replace swaps content, pushes undo, fixes selection', () => {
    const s = state(['a', 'b'], { selectedId: 'a' });
    const next: SiteContent = { schemaVersion: 1, blocks: [spacer('z')] };
    const n = editorReducer(s, { type: 'replace', content: next });
    expect(ids(n)).toEqual(['z']);
    expect(n.selectedId).toBeNull();
    expect(n.undo).toEqual([s.content]);
  });

  describe('update', () => {
    const hero = (): SiteBlock => ({
      id: 'h', type: 'hero',
      props: { title: { es: 'T' }, subtitle: { es: 'S' }, backgroundImage: { assetId: UUID, decorative: true }, primaryButton: { label: { es: 'Go' }, href: '/login' } },
    });
    const base = () => deepFreeze<EditorState>({ content: { schemaVersion: 1, blocks: [hero()] }, selectedId: null, undo: [], lastEdit: null, locale: 'es' });

    it('merges deeply without mutating', () => {
      const s = base();
      const n = editorReducer(s, { type: 'update', id: 'h', patch: { title: { en: 'Title' }, primaryButton: { href: '/x' } } });
      const p = n.content.blocks[0]!.props as Record<string, any>;
      expect(p.title).toEqual({ es: 'T', en: 'Title' });
      expect(p.primaryButton).toEqual({ label: { es: 'Go' }, href: '/x' });
      expect(p.subtitle).toBe((s.content.blocks[0]!.props as any).subtitle);
      expect(n.undo).toHaveLength(1);
    });

    it('undefined deletes keys', () => {
      const n = editorReducer(base(), { type: 'update', id: 'h', patch: { backgroundImage: undefined } });
      expect('backgroundImage' in n.content.blocks[0]!.props).toBe(false);
      expect(hasNull(n.content)).toBe(false);
    });

    it('undefined deletes nested keys', () => {
      const n = editorReducer(base(), { type: 'update', id: 'h', patch: { title: { es: 'T', en: undefined } as never, backgroundImage: { decorative: undefined } } });
      expect('decorative' in (n.content.blocks[0]!.props as any).backgroundImage).toBe(false);
      expect(hasNull(n.content)).toBe(false);
    });

    it('arrays are replaced, not merged', () => {
      const f: SiteBlock = { id: 'f', type: 'footer', props: { text: { es: 'x' }, links: [{ label: { es: 'a' }, href: '/a' }, { label: { es: 'b' }, href: '/b' }] } };
      const s = deepFreeze<EditorState>({ content: { schemaVersion: 1, blocks: [f] }, selectedId: null, undo: [], lastEdit: null, locale: 'es' });
      const n = editorReducer(s, { type: 'update', id: 'f', patch: { links: [{ label: { es: 'c' }, href: '/c' }] } });
      expect((n.content.blocks[0]!.props as any).links).toEqual([{ label: { es: 'c' }, href: '/c' }]);
    });

    it('unknown id is a no-op', () => {
      const s = base();
      expect(editorReducer(s, { type: 'update', id: 'q', patch: {} })).toBe(s);
    });

    it('null in a patch is treated as delete (never stored)', () => {
      const n = editorReducer(base(), { type: 'update', id: 'h', patch: { secondaryButton: null as never, primaryButton: null as never } });
      expect(hasNull(n.content)).toBe(false);
      expect('primaryButton' in n.content.blocks[0]!.props).toBe(false);
    });
  });

  it('never produces null/undefined values through a mixed sequence', () => {
    let s: EditorState = { content: { schemaVersion: 1, blocks: [] }, selectedId: null, undo: [], lastEdit: null, locale: 'es' };
    for (const t of ALL_TYPES) s = editorReducer(s, { type: 'add', block: newBlock(t, ctx, seedFor(t), idFactory) });
    const first = s.content.blocks[0]!.id;
    s = editorReducer(s, { type: 'toggleHidden', id: first });
    s = editorReducer(s, { type: 'toggleHidden', id: first });
    s = editorReducer(s, { type: 'duplicate', id: first });
    s = editorReducer(s, { type: 'update', id: first, patch: { align: undefined, primaryButton: undefined } });
    s = editorReducer(s, { type: 'move', id: first, toIndex: 5 });
    expect(hasNull(s.content)).toBe(false);
    expect(schema.safeParse(s.content).success).toBe(true);
  });
});

describe('newBlock', () => {
  it.each(ALL_TYPES)('%s is schema-valid in a one-block document', (type) => {
    const b = newBlock(type, ctx, seedFor(type), idFactory);
    expect(b.type).toBe(type);
    const r = schema.safeParse({ schemaVersion: 1, blocks: [b] });
    expect(r.success, JSON.stringify(r.error?.issues)).toBe(true);
    expect(hasNull(b)).toBe(false);
  });

  it('uses fresh ids b_<8 hex> by default', () => {
    const a = newBlock('spacer', ctx);
    const b = newBlock('spacer', ctx);
    expect(a.id).toMatch(/^b_[0-9a-f]{8}$/);
    expect(a.id).not.toBe(b.id);
  });

  it('requires a seed for image, featuredCourses and video', () => {
    expect(() => newBlock('image', ctx)).toThrow(/image/);
    expect(() => newBlock('featuredCourses', ctx)).toThrow(/featuredCourses/);
    expect(() => newBlock('video', ctx)).toThrow(/video/);
  });

  it('image is decorative by default and honors alt', () => {
    const d = newBlock('image', ctx, { assetId: UUID });
    expect((d.props as any).image).toEqual({ assetId: UUID, decorative: true });
    expect((d.props as any).width).toBe('content');
    const a = newBlock('image', ctx, { assetId: UUID, alt: { es: 'Foto' } });
    expect((a.props as any).image.alt).toEqual({ es: 'Foto' });
    expect('decorative' in (a.props as any).image).toBe(false);
  });

  it('applies the documented defaults', () => {
    const hero = newBlock('hero', ctx).props as any;
    expect(hero.title).toEqual({ es: 't:hero.title' });
    expect(hero.primaryButton).toEqual({ label: { es: 't:hero.primaryButton' }, href: '/login' });
    expect(hero.align).toBe('center');
    const f = newBlock('features', ctx).props as any;
    expect(f.columns.map((c: any) => c.icon)).toEqual(['book-open', 'users', 'award']);
    expect(f.columns[0].title).toEqual({ es: 't:features.1.title' });
    expect((newBlock('announcement', ctx).props as any).tone).toBe('info');
    expect((newBlock('faq', ctx).props as any).items).toHaveLength(1);
    expect((newBlock('cta', ctx).props as any).button.href).toBe('/login');
    expect(newBlock('loginCard', ctx).props).toEqual({});
    expect((newBlock('footer', ctx).props as any).links).toEqual([]);
    expect((newBlock('spacer', ctx).props as any).size).toBe('M');
    expect((newBlock('video', ctx, { youtubeId: 'dQw4w9WgXcQ' }).props as any).title).toEqual({ es: 't:video.title' });
    const stats = newBlock('stats', ctx).props as any;
    expect(stats.items).toHaveLength(3);
    expect(stats.items[0]).toEqual({ value: { es: 't:stats.1.value' }, label: { es: 't:stats.1.label' } });
    const programs = newBlock('programs', ctx).props as any;
    expect(programs.items).toHaveLength(3);
    expect(programs.items.some((i: any) => 'image' in i || 'link' in i)).toBe(false);
    expect(newBlock('split', ctx).props).toEqual({ title: { es: 't:split.title' }, markdown: { es: 't:split.markdown' }, imageSide: 'end' });
    expect((newBlock('testimonials', ctx).props as any).items).toHaveLength(2);
  });

  it('only asks ctx.text for keys listed in DEFAULT_TEXT_KEYS', () => {
    const asked = new Set<string>();
    const spy = { defaultLocale: 'es', text: (k: string) => (asked.add(k), 'x') };
    for (const t of ALL_TYPES) newBlock(t, spy, seedFor(t), idFactory);
    expect(asked.size).toBeGreaterThan(10);
    for (const k of asked) expect(DEFAULT_TEXT_KEYS).toContain(k);
    for (const k of DEFAULT_TEXT_KEYS) expect(asked.has(k)).toBe(true);
  });
});

describe('parseYoutubeId', () => {
  const ID = 'dQw4w9WgXcQ';
  it.each([
    [ID, ID],
    [`  ${ID}  `, ID],
    [`https://www.youtube.com/watch?v=${ID}`, ID],
    [`https://www.youtube.com/watch?feature=share&v=${ID}&t=42s`, ID],
    [`https://youtube.com/watch?v=${ID}`, ID],
    [`https://m.youtube.com/watch?v=${ID}`, ID],
    [`https://youtu.be/${ID}`, ID],
    [`https://youtu.be/${ID}?t=30`, ID],
    [`https://www.youtube.com/embed/${ID}`, ID],
    [`https://www.youtube.com/embed/${ID}?start=10`, ID],
    [`https://www.youtube-nocookie.com/embed/${ID}`, ID],
    [`https://www.youtube.com/shorts/${ID}`, ID],
    [`https://www.youtube.com/shorts/${ID}?feature=share`, ID],
  ])('accepts %s', (input, out) => expect(parseYoutubeId(input)).toBe(out));

  it.each([
    '',
    'short',
    'dQw4w9WgXcQQ',
    'dQw4w9WgXc!',
    `javascript:alert(1)//${ID}`,
    `http://www.youtube.com/watch?v=${ID}`,
    `https://evil.example/watch?v=${ID}`,
    `https://www.youtube.com.evil.example/watch?v=${ID}`,
    `https://evil.example/youtu.be/${ID}`,
    `https://user@evil.example/embed/${ID}`,
    `data:text/html,${ID}`,
    `//www.youtube.com/watch?v=${ID}`,
    'https://www.youtube.com/watch?v=short',
    `https://www.youtube.com/watch?v=${ID}extra`,
    'https://www.youtube.com/',
    `https://youtu.be/${ID}x`,
    `https://www.youtube.com/playlist?list=${ID}`,
  ])('rejects %j', (input) => expect(parseYoutubeId(input)).toBeNull());
});

describe('update coalescing (undo por ráfagas)', () => {
  const hero = (): SiteBlock => ({ id: 'h', type: 'hero', props: { title: { es: 'A' }, subtitle: { es: 'S' } } });
  const base = (): EditorState => state([], { content: { schemaVersion: 1, blocks: [hero(), spacer('s')] } });
  const type = (s: EditorState, text: string, at: number, key: string | null = 'h:title:es') =>
    editorReducer(s, { type: 'update', id: 'h', patch: { title: { es: text } }, coalesce: key ?? undefined, at });
  const title = (s: EditorState) => (s.content.blocks[0] as unknown as { props: { title: { es: string } } }).props.title.es;

  it('10 quick updates with the same key make one undo entry and one Undo restores the text before the burst', () => {
    let s = base();
    for (let i = 1; i <= 10; i++) s = type(s, 'A' + 'x'.repeat(i), 1000 + i * 50);
    expect(s.undo).toHaveLength(1);
    expect(title(s)).toBe('Axxxxxxxxxx');
    s = editorReducer(s, { type: 'undo' });
    expect(title(s)).toBe('A');
    expect(s.undo).toHaveLength(0);
  });

  it('a different key, a gap of 1 s or more, or a structural action starts a new entry', () => {
    let s = type(base(), 'A1', 1000);
    s = type(s, 'A2', 1100, 'h:title:en');
    expect(s.undo).toHaveLength(2);
    s = type(s, 'A3', 1200, 'h:title:en');
    expect(s.undo).toHaveLength(2);
    s = type(s, 'A4', 2200, 'h:title:en');
    expect(s.undo).toHaveLength(3);
    s = editorReducer(s, { type: 'toggleHidden', id: 's' });
    s = type(s, 'A5', 2250, 'h:title:en');
    expect(s.undo).toHaveLength(5);
    s = type(s, 'A6', 2260);
    s = editorReducer(s, { type: 'select', id: 'h' });
    s = type(s, 'A7', 2270);
    expect(s.undo).toHaveLength(7);
  });

  it('updates without a key are each their own step', () => {
    let s = type(base(), 'A1', 1000, null);
    s = type(s, 'A2', 1001, null);
    expect(s.undo).toHaveLength(2);
    expect(s.lastEdit).toBeNull();
  });

  it('an update that leaves the content unchanged returns the same state and pushes nothing', () => {
    const s = type(base(), 'A1', 1000);
    expect(type(s, 'A1', 1100)).toBe(s);
    expect(editorReducer(s, { type: 'update', id: 'h', patch: { title: { en: undefined } } })).toBe(s);
  });

  it('a delete followed by a 60-char typing burst stays undoable: one Undo for the typing, one for the delete', () => {
    let s = base();
    s = editorReducer(s, { type: 'remove', id: 's' });
    for (let i = 1; i <= 60; i++) s = type(s, 'A' + 'y'.repeat(i), 5000 + i * 20);
    expect(s.undo).toHaveLength(2);
    s = editorReducer(s, { type: 'undo' });
    expect(title(s)).toBe('A');
    expect(ids(s)).toEqual(['h']);
    s = editorReducer(s, { type: 'undo' });
    expect(ids(s)).toEqual(['h', 's']);
  });
});

describe('endurecimiento del reductor (deudas menores)', () => {
  const heroBlock = (): SiteBlock => ({ id: 'h', type: 'hero', props: { title: { es: 'T' }, subtitle: { es: 'S' } } });
  const base = () => deepFreeze<EditorState>({ content: { schemaVersion: 1, blocks: [heroBlock()] }, selectedId: null, undo: [], lastEdit: null, locale: 'es' });
  const hostile = (json: string) => JSON.parse(json) as Record<string, unknown>;

  it('un parche con __proto__ propio no contamina el prototipo ni el bloque', () => {
    const n = editorReducer(base(), { type: 'update', id: 'h', patch: hostile('{"__proto__":{"polluted":true},"align":"left"}') });
    const props = n.content.blocks[0]!.props as Record<string, unknown>;
    expect(Object.getPrototypeOf(props)).toBe(Object.prototype);
    expect(props.polluted).toBeUndefined();
    expect(props.align).toBe('left');
    expect(({} as Record<string, unknown>).polluted).toBeUndefined();
  });

  it('constructor y prototype se descartan, también anidados', () => {
    const n = editorReducer(base(), {
      type: 'update', id: 'h',
      patch: hostile('{"constructor":{"x":1},"prototype":{"y":2},"title":{"en":"Hi","__proto__":{"z":3},"constructor":"c"}}'),
    });
    const props = n.content.blocks[0]!.props as Record<string, any>;
    expect(Object.hasOwn(props, 'constructor')).toBe(false);
    expect(Object.hasOwn(props, 'prototype')).toBe(false);
    expect(props.title).toEqual({ es: 'T', en: 'Hi' });
    expect(Object.getPrototypeOf(props.title)).toBe(Object.prototype);
  });

  it('add limpia las claves peligrosas del bloque', () => {
    const block = JSON.parse('{"id":"x","type":"spacer","props":{"size":"M","__proto__":{"p":1},"constructor":{"c":1}}}') as SiteBlock;
    const n = editorReducer(state(['a']), { type: 'add', block });
    const props = n.content.blocks[1]!.props as Record<string, unknown>;
    expect(Object.getPrototypeOf(props)).toBe(Object.prototype);
    expect(Object.keys(props)).toEqual(['size']);
  });

  it('move con toIndex NaN es un no-op', () => {
    const s = state(['a', 'b', 'c']);
    expect(editorReducer(s, { type: 'move', id: 'a', toIndex: Number.NaN })).toBe(s);
  });

  it('add con atIndex NaN se comporta como sin índice (al final)', () => {
    const n = editorReducer(state(['a', 'b']), { type: 'add', block: spacer('x'), atIndex: Number.NaN });
    expect(ids(n)).toEqual(['a', 'b', 'x']);
  });

  it('replace con más de MAX_BLOCKS es un no-op; con exactamente MAX_BLOCKS se aplica', () => {
    const s = state(['a']);
    const many = (n: number): SiteContent => ({ schemaVersion: 1, blocks: Array.from({ length: n }, (_, i) => spacer(`z${i}`)) });
    expect(editorReducer(s, { type: 'replace', content: many(MAX_BLOCKS + 1) })).toBe(s);
    expect(editorReducer(s, { type: 'replace', content: many(MAX_BLOCKS) }).content.blocks).toHaveLength(MAX_BLOCKS);
  });

  it('newBlock rechaza una semilla de tipo equivocado', () => {
    expect(() => newBlock('image', ctx, { assetId: 42 } as never)).toThrow(/image/);
    expect(() => newBlock('featuredCourses', ctx, { courseIds: 'abc' } as never)).toThrow(/featuredCourses/);
    expect(() => newBlock('featuredCourses', ctx, { courseIds: [1] } as never)).toThrow(/featuredCourses/);
    expect(() => newBlock('video', ctx, { youtubeId: null } as never)).toThrow(/video/);
  });

  it('newBlock no deja textos en blanco aunque ctx.text devuelva vacío', () => {
    const blank = { defaultLocale: 'es', text: () => '   ' };
    for (const t of ALL_TYPES) {
      const b = newBlock(t, blank, seedFor(t), idFactory);
      const r = schema.safeParse({ schemaVersion: 1, blocks: [b] });
      expect(r.success, `${t}: ${JSON.stringify(r.error?.issues)}`).toBe(true);
    }
  });

  it('update con `at` ausente o NaN no agrupa ráfagas (cada edición es su paso)', () => {
    let s: EditorState = base();
    const patch = (en: string) => ({ title: { en } });
    s = editorReducer(s, { type: 'update', id: 'h', patch: patch('a'), coalesce: 'k', at: Number.NaN });
    expect(s.lastEdit).toBeNull();
    s = editorReducer(s, { type: 'update', id: 'h', patch: patch('ab'), coalesce: 'k', at: Number.NaN });
    expect(s.undo).toHaveLength(2);
    s = editorReducer(s, { type: 'update', id: 'h', patch: patch('abc'), coalesce: 'k' });
    expect(s.lastEdit).toBeNull();
    expect(s.undo).toHaveLength(3);
  });
});
