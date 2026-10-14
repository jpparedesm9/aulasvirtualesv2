import { createSiteContentSchema } from './schema';
import { buildTemplate, TEMPLATE_IDS, type TemplateId } from './templates';

const CONFIGS = [
  { defaultLocale: 'es', locales: ['es', 'en'] },
  { defaultLocale: 'en', locales: ['en'] },
  { defaultLocale: 'fr', locales: ['fr', 'en'] },
  { defaultLocale: 'es', locales: ['es'] },
] as const;

const textLocales = (value: unknown, out = new Set<string>()): Set<string> => {
  if (Array.isArray(value)) value.forEach((v) => textLocales(v, out));
  else if (value && typeof value === 'object') {
    for (const [k, v] of Object.entries(value)) {
      if (typeof v === 'string' && k !== 'id' && /^[a-z]{2}$/.test(k)) out.add(k);
      else textLocales(v, out);
    }
  }
  return out;
};

describe('buildTemplate', () => {
  it('exposes the template ids, the full sample home first', () => {
    expect([...TEMPLATE_IDS]).toEqual(['portada-completa', 'institucion-educativa', 'academia-de-cursos', 'minima']);
  });

  describe.each(TEMPLATE_IDS.map((id) => [id]))('%s', (id: TemplateId) => {
    it.each(CONFIGS.map((c) => [`${c.defaultLocale} + [${c.locales.join(',')}]`, c] as const))('is valid for %s, only with supported locales and the default one', (_name, cfg) => {
      const content = buildTemplate(id, { ...cfg, locales: cfg.locales, tenantName: 'Instituto Demo' });
      const parsed = createSiteContentSchema({ defaultLocale: cfg.defaultLocale, locales: cfg.locales }).safeParse(content);
      expect(parsed.error?.issues).toBeUndefined();
      const ids = content.blocks.map((b) => b.id);
      expect(new Set(ids).size).toBe(ids.length);
      // El bloque de programas de la portada completa lleva un id fijo: el héroe y el pie enlazan a su ancla.
      ids.forEach((i) => expect(i).toMatch(/^(b_[0-9a-f]{8}|programas)$/));
      const used = textLocales(content);
      expect(used.has(cfg.defaultLocale)).toBe(true);
      for (const l of used) expect(cfg.locales).toContain(l);
    });
  });

  it('puts the tenant name in the hero title, in every locale', () => {
    const c = buildTemplate('institucion-educativa', { defaultLocale: 'es', locales: ['es', 'en'], tenantName: 'Instituto Demo' });
    expect(c.blocks[0]).toMatchObject({ type: 'hero', props: { title: { es: 'Instituto Demo', en: 'Instituto Demo' } } });
  });

  it('uses Spanish and English texts and English for a default locale that is neither', () => {
    const fr = buildTemplate('minima', { defaultLocale: 'fr', locales: ['fr', 'en'], tenantName: 'X' });
    const en = buildTemplate('minima', { defaultLocale: 'en', locales: ['en'], tenantName: 'X' });
    const es = buildTemplate('minima', { defaultLocale: 'es', locales: ['es'], tenantName: 'X' });
    const sub = (c: typeof fr) => (c.blocks[0] as { props: { subtitle: Record<string, string> } }).props.subtitle;
    expect(sub(fr).fr).toBe(sub(en).en);
    expect(sub(fr).en).toBe(sub(en).en);
    expect(sub(es).es).not.toBe(sub(en).en);
  });

  it('has the documented structure', () => {
    const o = { defaultLocale: 'es', locales: ['es', 'en'], tenantName: 'X' };
    const types = (id: TemplateId) => buildTemplate(id, o).blocks.map((b) => b.type);
    expect(types('institucion-educativa')).toEqual(['hero', 'features', 'richText', 'faq', 'cta', 'footer']);
    expect(types('academia-de-cursos')).toEqual(['hero', 'features', 'announcement', 'loginCard', 'cta', 'footer']);
    expect(types('minima')).toEqual(['hero', 'loginCard', 'footer']);
    const feats = (id: TemplateId) => (buildTemplate(id, o).blocks.find((b) => b.type === 'features') as { props: { columns: unknown[] } }).props.columns.length;
    expect(feats('institucion-educativa')).toBe(3);
    expect(feats('academia-de-cursos')).toBe(4);
    const faq = buildTemplate('institucion-educativa', o).blocks.find((b) => b.type === 'faq') as { props: { items: unknown[] } };
    expect(faq.props.items).toHaveLength(3);
  });

  it('uses the injected id factory and gives fresh ids each call', () => {
    let n = 0;
    const o = { defaultLocale: 'es', locales: ['es'], tenantName: 'X' };
    const a = buildTemplate('minima', o, () => `id${n++}`);
    expect(a.blocks.map((b) => b.id)).toEqual(['id0', 'id1', 'id2']);
    expect(buildTemplate('minima', o).blocks[0]!.id).not.toBe(buildTemplate('minima', o).blocks[0]!.id);
  });

  const LONE = /[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?<![\uD800-\uDBFF])[\uDC00-\uDFFF]/;
  const BAD = /[\u0000-\u0008\u000B-\u001F\u007F-\u009F\u00AD\u061C\u180E\u200B-\u200F\u202A-\u202E\u2060-\u206F\uFEFF\uFFF9-\uFFFB\u{E0000}-\u{E007F}]/u;
  const leaves = (v: unknown, out: string[] = []): string[] => {
    if (typeof v === 'string') out.push(v);
    else if (Array.isArray(v)) v.forEach((x) => leaves(x, out));
    else if (v && typeof v === 'object') Object.values(v).forEach((x) => leaves(x, out));
    return out;
  };
  const EMOJI_120 = 'a'.repeat(119) + '😀tail';
  const EMOJI_200 = 'a'.repeat(199) + '😀tail';
  const HOSTILE = ['Escuela <Arte>', 'A ][ B', 'x]: y', '*bold* _it_', 'a<b', '`code` \\ & [x](y)', 'N'.repeat(3000),
    'x\n\n- y', '- item', '1. x', '> q', '# t', '\t- a\r\n+ b', 'ab‮cd', 'a​b⁠c﻿d', 'x\u0007y\u0085z', '', '   ', '\n', '-', EMOJI_120, EMOJI_200, 'a\uD83Db', 'a\u061Cb', 'a\u00ADb', 'a\u180Eb', 'a\uFFF9b\uFFFBc', 'a\u{E0041}\u{E007F}b'];

  describe.each(HOSTILE.map((n) => [JSON.stringify(n).slice(0, 24), n]))('hostile tenant name %s', (_label, tenantName) => {
    it.each(TEMPLATE_IDS.flatMap((id) => CONFIGS.map((c) => [id, c] as const)))('%s stays schema-valid in %o, with a well-formed non-blank hero', (id, cfg) => {
      const content = buildTemplate(id, { ...cfg, locales: cfg.locales, tenantName, fallbackName: 'Nuestra institución' });
      const parsed = createSiteContentSchema({ defaultLocale: cfg.defaultLocale, locales: cfg.locales }).safeParse(content);
      expect(parsed.error?.issues).toBeUndefined();
      for (const s of leaves(content)) {
        expect(LONE.test(s)).toBe(false);
        expect(BAD.test(s)).toBe(false);
        expect(() => encodeURIComponent(s)).not.toThrow();
      }
      const hero = content.blocks[0] as unknown as { props: { title: Record<string, string> } };
      for (const v of Object.values(hero.props.title)) expect(v.trim()).not.toBe('');
    });
  });

  it('keeps one line and no list/quote/heading marker at the start of the Markdown name', () => {
    const o = { defaultLocale: 'es', locales: ['es'] as string[] };
    const md = (n: string) => ((buildTemplate('institucion-educativa', { ...o, tenantName: n }).blocks[2] as unknown as { props: { markdown: { es: string } } }).props.markdown.es);
    for (const n of ['x\n\n- y', '- item', '1. x', '> q', '# t']) {
      const lines = md(n).split('\n').filter((l) => l.trim() !== '');
      expect(lines).toHaveLength(2);
      expect(lines[1]).toMatch(/^[^-+>#\d]/);
    }
    expect(md('Escuela\nArte')).toContain('Escuela Arte es una');
  });

  it('uses a bold line instead of a heading and the neutral fallback for blank names', () => {
    const o = { defaultLocale: 'es', locales: ['es', 'en'] as string[], fallbackName: 'Nuestra institución' };
    const c = buildTemplate('institucion-educativa', { ...o, tenantName: '  \n ' });
    expect((c.blocks[0] as unknown as { props: { title: Record<string, string> } }).props.title.es).toBe('Nuestra institución');
    const md = (c.blocks[2] as unknown as { props: { markdown: Record<string, string> } }).props.markdown;
    expect(md.es).toMatch(/^\*\*Quiénes somos\*\*/);
    expect(md.en).toMatch(/^\*\*About us\*\*/);
  });

  it('keeps the original name in the hero title and cuts by code points', () => {
    const o = { defaultLocale: 'es', locales: ['es'] as string[] };
    const hero = (n: string) => (buildTemplate('minima', { ...o, tenantName: n }).blocks[0] as unknown as { props: { title: { es: string } } }).props.title.es;
    expect(hero('Escuela <Arte>')).toBe('Escuela <Arte>');
    expect(hero('N'.repeat(3000))).toHaveLength(200);
    expect(Array.from(hero(EMOJI_200))).toHaveLength(200);
    expect(hero(EMOJI_200).endsWith('😀')).toBe(true);
  });
});
