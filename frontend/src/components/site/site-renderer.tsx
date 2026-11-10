import type { ReactNode } from 'react';
import type { PublicMembership } from '@/lib/membership/types';
import type { SiteStyle } from '@/lib/site/styles';
import type { SiteBlock, SiteBlockType, SiteContent, SiteCourse } from '@/lib/site/types';
import { Announcement } from './blocks/announcement';
import { Cta } from './blocks/cta';
import { Features } from './blocks/features';
import { Faq } from './blocks/faq';
import { FeaturedCourses, resolveFeatured } from './blocks/featured-courses';
import { Footer } from './blocks/footer';
import { Hero } from './blocks/hero';
import { SiteImageBlock } from './blocks/image';
import { LoginCard } from './blocks/login-card';
import { MembershipBlock } from './blocks/membership';
import { RichText } from './blocks/rich-text';
import type { BlockContext, HeadingLevel } from './blocks/shared';
import { Programs } from './blocks/programs';
import { Spacer } from './blocks/spacer';
import { Split } from './blocks/split';
import { Stats } from './blocks/stats';
import { Testimonials } from './blocks/testimonials';
import { Video, isYoutubeId } from './blocks/video';

export type SiteRendererProps = {
  content: SiteContent;
  locale: string;
  defaultLocale: string;
  assets: Record<string, string>;
  courses: SiteCourse[];
  signedIn: boolean;
  registrationOpen: boolean;
  /** Oferta pública de membresía: `undefined` en el editor (vista de ejemplo); `null` si la venta está cerrada o no se pudo leer (el bloque no se pinta). */
  membership?: PublicMembership | null;
  /** Estilo de portada del tema de la institución (`siteStyleFor(theme.themeCode)`); sin él, el del tema de referencia. */
  style?: SiteStyle;
  /** Título de la página: si ningún bloque visible aporta el h1 (hero/cta), se emite un h1 solo para lectores de pantalla. Sin él, la página queda sin h1 (a propósito). */
  pageTitle?: string;
  /** La página ya tiene su h1 (p. ej. la portada sobre el panel): ningún bloque lo toma, todos los títulos son h2 y no se añade h1 de respaldo. */
  demoteHeadings?: boolean;
  /**
   * Solo el editor (lienzo). Envuelve cada bloque ya pintado —también los que no pintan nada, con `node` nulo, para que sigan siendo
   * seleccionables— sin tocar el orden ni los encabezados. Sin él, la salida es la de producción.
   */
  wrapBlock?: (block: SiteBlock, node: ReactNode) => ReactNode;
  /** Solo el editor: incluye también los bloques ocultos (el editor los atenúa). No participan en el h1 ni en la prioridad de la primera imagen. */
  showHidden?: boolean;
  /** Ahorro de datos activo en esta petición (`getDataSaver().active`, solo en las páginas del servidor que pintan la portada); el editor no lo pasa y conserva las imágenes. */
  dataSaver?: boolean;
};

type RenderArgs<T extends SiteBlock = SiteBlock> = { block: T; ctx: BlockContext; headingLevel: HeadingLevel; priority: boolean; env: Pick<SiteRendererProps, 'courses' | 'signedIn' | 'registrationOpen' | 'membership'> };
type Renderers = { [K in SiteBlockType]: (args: RenderArgs<Extract<SiteBlock, { type: K }>>) => ReactNode };

export const BLOCK_RENDERERS: Renderers = {
  hero: ({ block, ctx, headingLevel, priority }) => <Hero block={block} ctx={ctx} headingLevel={headingLevel} priority={priority} />,
  richText: ({ block, ctx }) => <RichText block={block} ctx={ctx} />,
  image: ({ block, ctx }) => <SiteImageBlock block={block} ctx={ctx} />,
  features: ({ block, ctx }) => <Features block={block} ctx={ctx} />,
  announcement: ({ block, ctx }) => <Announcement block={block} ctx={ctx} />,
  cta: ({ block, ctx, headingLevel }) => <Cta block={block} ctx={ctx} headingLevel={headingLevel} />,
  spacer: ({ block }) => <Spacer block={block} />,
  footer: ({ block, ctx }) => <Footer block={block} ctx={ctx} />,
  // Los que no pintan nada devuelven null aquí (no dentro del componente) para no dejar un contenedor vacío que añada hueco.
  featuredCourses: ({ block, ctx, env }) => {
    const shown = resolveFeatured(block.props.courseIds, env.courses);
    return shown.length === 0 ? null : <FeaturedCourses courses={shown} ctx={ctx} />;
  },
  faq: ({ block, ctx }) => <Faq block={block} ctx={ctx} />,
  video: ({ block, ctx }) => !isYoutubeId(block.props.youtubeId) ? null : <Video block={block} ctx={ctx} />,
  stats: ({ block, ctx }) => <Stats block={block} ctx={ctx} />,
  programs: ({ block, ctx }) => <Programs block={block} ctx={ctx} />,
  split: ({ block, ctx }) => <Split block={block} ctx={ctx} />,
  testimonials: ({ block, ctx }) => <Testimonials block={block} ctx={ctx} />,
  loginCard: ({ block, ctx, env }) => env.signedIn ? null : <LoginCard block={block} ctx={ctx} signedIn={env.signedIn} registrationOpen={env.registrationOpen} />,
  membership: ({ block, ctx, env }) => env.signedIn || env.membership === null || env.membership?.enabled === false
    ? null : <MembershipBlock block={block} ctx={ctx} membership={env.membership} />,
};

/** Bloques cuyo título es el encabezado principal de la sección (el primero visible de ellos es el único h1). */
const TITLE_BEARING: ReadonlySet<SiteBlockType> = new Set<SiteBlockType>(['hero', 'cta']);

/** Ancla de la sección de un bloque (la cabecera pública enlaza a ellas). */
export const blockAnchor = (block: Pick<SiteBlock, 'id'>) => `s-${block.id}`;

export function SiteRenderer({ content, locale, defaultLocale, assets, courses, signedIn, registrationOpen, membership, style = 'aulas', pageTitle, demoteHeadings, wrapBlock, showHidden, dataSaver }: SiteRendererProps) {
  const ctx: BlockContext = { locale, defaultLocale, assets, style, dataSaver };
  const env = { courses, signedIn, registrationOpen, membership };
  const visible = content.blocks.filter((b) => !b.hidden);
  const firstTitleId = demoteHeadings ? undefined : visible.find((b) => TITLE_BEARING.has(b.type))?.id;
  return (
    // Las secciones van pegadas: cada bloque pone su ritmo vertical y su fondo a ancho completo.
    <div className="@container w-full" data-site-style={style}>
      {firstTitleId === undefined && pageTitle && !demoteHeadings ? <h1 className="sr-only">{pageTitle}</h1> : null}
      <div className="flex flex-col">
        {(showHidden ? content.blocks : visible).map((block) => {
          const render = BLOCK_RENDERERS[block.type] as (a: RenderArgs) => ReactNode;
          const node = render({ block, ctx, env, headingLevel: block.id === firstTitleId ? 1 : 2, priority: block.id === visible[0]?.id });
          if (wrapBlock) return <div key={block.id} data-block={block.type}>{wrapBlock(block, node)}</div>;
          return node === null ? null : <div key={block.id} id={blockAnchor(block)} data-block={block.type} className="scroll-mt-[5rem]">{node}</div>;
        })}
      </div>
    </div>
  );
}
