import { z } from 'zod';
import { unsafeMarkdownLinks, isSafeUrl, MAX_URL_LENGTH } from './safe-url';
import type { SiteContent } from './types';

// Espejo de SiteBlockTypes / SiteContentValidator / SiteContent (backend). Las fixtures compartidas
// (src/lib/site/fixtures) fijan que ambos validadores acepten y rechacen lo mismo.

export const SCHEMA_VERSION = 1;
export const MAX_BLOCKS = 40;
export const MAX_TEXT_LENGTH = 2000;
export const MAX_DOCUMENT_BYTES = 200 * 1024;
export const MAX_BLOCK_ID_LENGTH = 64;
export const MAX_FAQ_ITEMS = 50;
export const MAX_FOOTER_LINKS = 20;
export const MAX_STATS = 4;
export const MAX_PROGRAMS = 8;
export const MAX_TESTIMONIALS = 6;

export const SITE_ICONS = ['book-open', 'users', 'award', 'clock', 'shield-check', 'video', 'message-circle', 'globe', 'laptop',
  'calendar', 'star', 'heart', 'lightbulb', 'graduation-cap', 'file-text', 'check-circle'] as const;

const BLOCK_ID = /^[A-Za-z0-9_-]{1,64}$/;
const YOUTUBE_ID = /^[A-Za-z0-9_-]{11}$/;
const UUID_FORMAT = /^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/;

export type SiteSchemaOptions = { defaultLocale: string; locales: readonly string[] };

function codePoints(s: string): number {
  let n = 0;
  for (const _ of s) n++;
  return n;
}

export function createSiteContentSchema({ defaultLocale, locales }: SiteSchemaOptions) {
  if (!locales.includes(defaultLocale)) throw new Error('defaultLocale must be one of locales');

  const localizedText = (markdown: boolean) =>
    z.record(z.string(), z.string()).superRefine((value, ctx) => {
      for (const [locale, text] of Object.entries(value)) {
        if (!locales.includes(locale)) {
          ctx.addIssue({ code: 'custom', path: [locale], message: 'unsupported locale' });
          continue;
        }
        if (codePoints(text) > MAX_TEXT_LENGTH) {
          ctx.addIssue({ code: 'custom', path: [locale], message: `at most ${MAX_TEXT_LENGTH} characters (code points)` });
        }
        if (locale === defaultLocale && text.trim() === '') {
          ctx.addIssue({ code: 'custom', path: [locale], message: 'default locale text must not be blank' });
        }
        if (markdown && unsafeMarkdownLinks(text).length > 0) {
          ctx.addIssue({ code: 'custom', path: [locale], message: 'contains an unsafe or unsupported link or markup (only inline [text](url) links with https or internal URLs; no reference links or raw HTML)' });
        }
      }
      if (!(defaultLocale in value)) {
        ctx.addIssue({ code: 'custom', message: `must include the default locale '${defaultLocale}'` });
      }
    });

  const loc = localizedText(false);
  const md = localizedText(true);
  const url = z.string().refine(isSafeUrl, { message: `must be an https URL or an internal path starting with / (at most ${MAX_URL_LENGTH} characters)` });
  const uuid = z.string().regex(UUID_FORMAT, 'must be a UUID');
  const align = z.enum(['left', 'center', 'right']);
  const button = z.strictObject({ label: loc, href: url });

  const image = z.strictObject({ assetId: uuid, alt: loc.optional(), decorative: z.boolean().optional() }).superRefine((v, ctx) => {
    if (v.alt === undefined && v.decorative !== true) {
      ctx.addIssue({ code: 'custom', path: ['alt'], message: 'alt text is required unless decorative is true' });
    }
  });

  const block = <T extends string, P extends z.ZodRawShape>(type: T, props: P) =>
    z.strictObject({
      id: z.string().regex(BLOCK_ID, 'invalid block id'),
      type: z.literal(type),
      hidden: z.boolean().optional(),
      props: z.strictObject(props),
    });

  const blockSchema = z.discriminatedUnion('type', [
    block('hero', { title: loc, subtitle: loc, backgroundImage: image.optional(), align: align.optional(), primaryButton: button.optional(), secondaryButton: button.optional() }),
    block('richText', { markdown: md, align: align.optional() }),
    block('image', { image, caption: loc.optional(), width: z.enum(['content', 'full']).optional() }),
    block('features', { columns: z.array(z.strictObject({ icon: z.enum(SITE_ICONS), title: loc, text: loc })).min(2).max(4) }),
    block('featuredCourses', { courseIds: z.array(uuid).min(1).max(12) }),
    block('announcement', { tone: z.enum(['info', 'success', 'warning']), text: loc, link: button.optional() }),
    block('faq', { items: z.array(z.strictObject({ question: loc, answer: loc })).min(1).max(MAX_FAQ_ITEMS) }),
    block('cta', { title: loc, text: loc, button }),
    block('video', { youtubeId: z.string().regex(YOUTUBE_ID, 'must be an 11-character YouTube id'), title: loc }),
    block('loginCard', { title: loc.optional() }),
    block('membership', { title: loc.optional() }),
    block('footer', { text: loc, links: z.array(button).max(MAX_FOOTER_LINKS), contact: loc.optional() }),
    block('spacer', { size: z.enum(['S', 'M', 'L']) }),
    block('stats', { title: loc.optional(), items: z.array(z.strictObject({ value: loc, label: loc })).min(2).max(MAX_STATS) }),
    block('programs', {
      title: loc.optional(), text: loc.optional(),
      items: z.array(z.strictObject({ title: loc, text: loc, tag: loc.optional(), image: image.optional(), link: button.optional() })).min(1).max(MAX_PROGRAMS),
    }),
    block('split', { title: loc, markdown: md, image: image.optional(), imageSide: z.enum(['start', 'end']).optional(), button: button.optional() }),
    block('testimonials', { title: loc.optional(), items: z.array(z.strictObject({ quote: loc, name: loc, role: loc.optional() })).min(1).max(MAX_TESTIMONIALS) }),
  ]);

  return z
    .strictObject({
      schemaVersion: z.literal(SCHEMA_VERSION),
      blocks: z.array(blockSchema).max(MAX_BLOCKS),
    })
    .superRefine((doc, ctx) => {
      const seen = new Set<string>();
      doc.blocks.forEach((b, i) => {
        if (seen.has(b.id)) ctx.addIssue({ code: 'custom', path: ['blocks', i, 'id'], message: 'duplicate block id' });
        seen.add(b.id);
      });
      if (new TextEncoder().encode(JSON.stringify(doc)).length > MAX_DOCUMENT_BYTES) {
        ctx.addIssue({ code: 'custom', message: `document exceeds ${MAX_DOCUMENT_BYTES / 1024} KB` });
      }
    }) as unknown as z.ZodType<SiteContent, unknown>;
}

/** Esquema con los idiomas de la plataforma (es por defecto; es y en admitidos). */
export const siteContentSchema = createSiteContentSchema({ defaultLocale: 'es', locales: ['es', 'en'] });
