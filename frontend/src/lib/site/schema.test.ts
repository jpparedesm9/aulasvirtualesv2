import { describe, expect, it } from 'vitest';
import { createSiteContentSchema, siteContentSchema } from './schema';
import { localized } from './types';

// IMPORTANTE: fixtures/valid y fixtures/invalid deben ser IDÉNTICAS (nombres y contenido, incluidos los
// sidecars .expect.txt) a backend/src/test/resources/site/{valid,invalid}. El backend las usa en
// SiteContentValidatorTest; una tarea posterior añade una puerta `diff -r`. Edita ambas copias a la vez.
const valid = import.meta.glob('./fixtures/valid/*.json', { eager: true, import: 'default' }) as Record<string, unknown>;
const invalid = import.meta.glob('./fixtures/invalid/*.json', { eager: true, import: 'default' }) as Record<string, unknown>;
const expects = import.meta.glob('./fixtures/invalid/*.expect.txt', { eager: true, query: '?raw', import: 'default' }) as Record<string, string>;

const name = (p: string) => p.slice(p.lastIndexOf('/') + 1);
// "blocks[1].id" -> ['blocks','1','id']
const segments = (p: string) => p.replace(/\[(\d+)\]/g, '.$1').split('.');

describe('fixtures compartidas con el backend', () => {
  it('hay fixtures cargadas', () => {
    expect(Object.keys(valid).length).toBeGreaterThanOrEqual(7);
    expect(Object.keys(invalid).length).toBeGreaterThanOrEqual(30);
    expect(Object.keys(expects).length).toBe(Object.keys(invalid).length);
  });

  it.each(Object.entries(valid).map(([p, doc]) => [name(p), doc] as const))('valid/%s pasa el esquema', (_n, doc) => {
    const r = siteContentSchema.safeParse(doc);
    expect(r.success, JSON.stringify(r.error?.issues)).toBe(true);
  });

  it.each(Object.entries(invalid).map(([p, doc]) => [name(p), p, doc] as const))('invalid/%s falla el esquema en la ruta esperada', (_n, p, doc) => {
    const r = siteContentSchema.safeParse(doc);
    expect(r.success).toBe(false);
    const expected = segments(expects[p.replace(/\.json$/, '.expect.txt')]!.trim());
    const paths = (r.error?.issues ?? []).flatMap((i) => {
      const base = i.path.map(String);
      return i.code === 'unrecognized_keys' ? i.keys.map((k) => [...base, k]) : [base];
    });
    const hit = paths.some((path) => expected.every((seg, k) => path[path.length - expected.length + k] === seg));
    expect(hit, `esperaba ruta ...${expected.join('.')}; hay ${JSON.stringify(paths)}`).toBe(true);
  });
});

describe('límites', () => {
  const block = (id: string) => ({ id, type: 'spacer', props: { size: 'S' } });
  const doc = (blocks: unknown[]) => ({ schemaVersion: 1, blocks });

  it('máximo 40 bloques', () => {
    const ok = Array.from({ length: 40 }, (_, i) => block(`b${i}`));
    expect(siteContentSchema.safeParse(doc(ok)).success).toBe(true);
    expect(siteContentSchema.safeParse(doc([...ok, block('b40')])).success).toBe(false);
  });

  it('máximo 2000 puntos de código por texto', () => {
    const text = (s: string) => doc([{ id: 'h', type: 'announcement', props: { tone: 'info', text: { es: s } } }]);
    expect(siteContentSchema.safeParse(text('a'.repeat(2000))).success).toBe(true);
    expect(siteContentSchema.safeParse(text('a'.repeat(2001))).success).toBe(false);
    expect(siteContentSchema.safeParse(text('😀'.repeat(2000))).success).toBe(true); // 4000 unidades UTF-16, 2000 puntos de código
    expect(siteContentSchema.safeParse(text('😀'.repeat(2001))).success).toBe(false);
  });

  it('el idioma por defecto no puede ser blanco', () => {
    const text = (s: string) => doc([{ id: 'h', type: 'announcement', props: { tone: 'info', text: { es: s } } }]);
    expect(siteContentSchema.safeParse(text('   ')).success).toBe(false);
  });

  it('documento de hasta 200 KB', () => {
    const faq = (n: number) => doc([{ id: 'f', type: 'faq', props: { items: Array.from({ length: n }, () => ({ question: { es: 'q'.repeat(2000) }, answer: { es: 'a'.repeat(2000) } })) } }]);
    expect(siteContentSchema.safeParse(faq(40)).success).toBe(true); // ~160 KB
    const big = doc(Array.from({ length: 3 }, (_, i) => ({ id: `f${i}`, type: 'faq', props: { items: Array.from({ length: 20 }, () => ({ question: { es: 'q'.repeat(2000) }, answer: { es: 'a'.repeat(2000) } })) } })));
    expect(siteContentSchema.safeParse(big).success).toBe(false); // ~240 KB
  });

  it('ids de bloque: formato y longitud', () => {
    expect(siteContentSchema.safeParse(doc([block('a'.repeat(64))])).success).toBe(true);
    expect(siteContentSchema.safeParse(doc([block('a'.repeat(65))])).success).toBe(false);
    expect(siteContentSchema.safeParse(doc([block('a b')])).success).toBe(false);
    expect(siteContentSchema.safeParse(doc([block('')])).success).toBe(false);
  });

  it('listas: features 2-4, faq 1-50, cursos 1-12, enlaces del pie hasta 20', () => {
    const col = { icon: 'star', title: { es: 't' }, text: { es: 'x' } };
    const features = (n: number) => doc([{ id: 'f', type: 'features', props: { columns: Array.from({ length: n }, () => col) } }]);
    expect(siteContentSchema.safeParse(features(4)).success).toBe(true);
    expect(siteContentSchema.safeParse(features(5)).success).toBe(false);
    const uuid = '22222222-2222-4222-8222-222222222222';
    const courses = (n: number) => doc([{ id: 'c', type: 'featuredCourses', props: { courseIds: Array.from({ length: n }, () => uuid) } }]);
    expect(siteContentSchema.safeParse(courses(12)).success).toBe(true);
    expect(siteContentSchema.safeParse(courses(13)).success).toBe(false);
    const faq = (n: number) => doc([{ id: 'q', type: 'faq', props: { items: Array.from({ length: n }, () => ({ question: { es: 'q' }, answer: { es: 'a' } })) } }]);
    expect(siteContentSchema.safeParse(faq(50)).success).toBe(true);
    expect(siteContentSchema.safeParse(faq(51)).success).toBe(false);
    const footer = (n: number) => doc([{ id: 'p', type: 'footer', props: { text: { es: 't' }, links: Array.from({ length: n }, () => ({ label: { es: 'l' }, href: '/x' })) } }]);
    expect(siteContentSchema.safeParse(footer(20)).success).toBe(true);
    expect(siteContentSchema.safeParse(footer(21)).success).toBe(false);
  });

  it('hrefs de hasta 2048 caracteres', () => {
    const cta = (href: string) => doc([{ id: 'c', type: 'cta', props: { title: { es: 't' }, text: { es: 'x' }, button: { label: { es: 'l' }, href } } }]);
    expect(siteContentSchema.safeParse(cta('/' + 'a'.repeat(2047))).success).toBe(true);
    expect(siteContentSchema.safeParse(cta('/' + 'a'.repeat(2048))).success).toBe(false);
  });

  it('imagen decorativa sin alt pasa; con alt no localizado en un idioma no soportado falla', () => {
    const img = (image: unknown) => doc([{ id: 'i', type: 'image', props: { image } }]);
    const assetId = '11111111-1111-4111-8111-111111111111';
    expect(siteContentSchema.safeParse(img({ assetId, decorative: true })).success).toBe(true);
    expect(siteContentSchema.safeParse(img({ assetId, alt: { es: 'x' } })).success).toBe(true);
    expect(siteContentSchema.safeParse(img({ assetId, alt: { fr: 'x' } })).success).toBe(false);
    expect(siteContentSchema.safeParse(img({ assetId })).success).toBe(false);
    expect(siteContentSchema.safeParse(img({ assetId, decorative: 'yes' })).success).toBe(false);
  });
});

describe('createSiteContentSchema', () => {
  it('respeta idiomas y por defecto configurables', () => {
    const only = createSiteContentSchema({ defaultLocale: 'en', locales: ['en'] });
    const d = (t: Record<string, string>) => ({ schemaVersion: 1, blocks: [{ id: 'a', type: 'announcement', props: { tone: 'info', text: t } }] });
    expect(only.safeParse(d({ en: 'x' })).success).toBe(true);
    expect(only.safeParse(d({ es: 'x' })).success).toBe(false);
    expect(only.safeParse(d({ en: 'x', es: 'y' })).success).toBe(false);
  });
});

describe('localized', () => {
  it('idioma pedido, si no el de reserva, si no vacío', () => {
    expect(localized({ es: 'hola', en: 'hi' }, 'en', 'es')).toBe('hi');
    expect(localized({ es: 'hola' }, 'en', 'es')).toBe('hola');
    expect(localized({ fr: 'x' }, 'en', 'es')).toBe('');
    expect(localized({ es: 'hola', en: '   ' }, 'en', 'es')).toBe('hola');
    expect(localized({ es: 'hola', en: '' }, 'en', 'es')).toBe('hola');
    expect(localized({ es: '  ', en: ' ' }, 'en', 'es')).toBe('');
    expect(localized(undefined, 'en', 'es')).toBe('');
    expect(localized({ es: '', en: 'hi' }, 'es', 'en')).toBe('hi');
  });

  it('solo lee claves propias (nunca el prototipo)', () => {
    expect(localized({ es: 'hola' }, 'constructor', 'es')).toBe('hola');
    expect(localized({ es: 'hola' }, '__proto__', 'es')).toBe('hola');
    expect(localized({ es: 'hola' }, 'toString', 'es')).toBe('hola');
    expect(localized({}, 'constructor', 'hasOwnProperty')).toBe('');
  });
});
