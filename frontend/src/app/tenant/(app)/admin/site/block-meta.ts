import { BookMarked, ChartNoAxesColumn, CircleHelp, Columns2, GraduationCap, Image as ImageIcon, LayoutGrid, LogIn, Megaphone, MousePointerClick, MoveVertical, PanelBottom, PanelTop, Play, Quote, Type, UserPlus, type LucideIcon } from 'lucide-react';
import { localized, type SiteBlock, type SiteBlockType } from '@/lib/site/types';

/** Orden de la paleta. */
export const BLOCK_TYPES: readonly SiteBlockType[] = ['hero', 'richText', 'image', 'features', 'stats', 'programs', 'split', 'testimonials', 'featuredCourses', 'announcement', 'faq', 'cta', 'video', 'loginCard', 'membership', 'footer', 'spacer'];

export const BLOCK_ICONS: Record<SiteBlockType, LucideIcon> = {
  hero: PanelTop, richText: Type, image: ImageIcon, features: LayoutGrid, stats: ChartNoAxesColumn, programs: BookMarked, split: Columns2, testimonials: Quote, featuredCourses: GraduationCap, announcement: Megaphone,
  faq: CircleHelp, cta: MousePointerClick, video: Play, loginCard: LogIn, membership: UserPlus, footer: PanelBottom, spacer: MoveVertical,
};

/** Tipos que no se pueden crear sin un dato previo (imagen, cursos, vídeo): la paleta los ofrece solo si hay un diálogo en `SEED_DIALOGS`. */
export const NEEDS_SEED: ReadonlySet<SiteBlockType> = new Set<SiteBlockType>(['image', 'featuredCourses', 'video']);

const SNIPPET_MAX = 48;

/** Texto corto que identifica al bloque en la lista (su primer título o texto en el idioma activo); vacío si no tiene. */
export function blockSnippet(block: SiteBlock, locale: string, fallbackLocale: string): string {
  const pick = (text: Record<string, string> | undefined): string => localized(text, locale, fallbackLocale);
  let raw = '';
  switch (block.type) {
    case 'hero': case 'cta': case 'split': raw = pick(block.props.title); break;
    case 'stats': raw = pick(block.props.title) || [block.props.items[0]?.value, block.props.items[0]?.label].map(pick).filter(Boolean).join(' '); break;
    case 'programs': raw = pick(block.props.title) || pick(block.props.items[0]?.title); break;
    case 'testimonials': raw = pick(block.props.title) || pick(block.props.items[0]?.quote); break;
    case 'richText': raw = pick(block.props.markdown); break;
    case 'image': raw = pick(block.props.caption) || pick(block.props.image.alt); break;
    case 'features': raw = pick(block.props.columns[0]?.title); break;
    case 'announcement': case 'footer': raw = pick(block.props.text); break;
    case 'faq': raw = pick(block.props.items[0]?.question); break;
    case 'video': raw = pick(block.props.title); break;
    case 'loginCard': case 'membership': raw = pick(block.props.title); break;
    case 'featuredCourses': case 'spacer': raw = ''; break;
  }
  // Primera línea con contenido, sin marcas de Markdown al principio.
  const line = raw.split('\n').map((l) => l.replace(/^[\s#>*_`\-+\d.]+/, '').trim()).find((l) => l.length > 0) ?? '';
  return line.length > SNIPPET_MAX ? `${line.slice(0, SNIPPET_MAX - 1).trimEnd()}…` : line;
}
