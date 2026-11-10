import type { ElementType, ReactNode } from 'react';
import { Link } from '@/components/ui/link';
import { safeAssetUrl, safeHref } from '@/lib/site/safe-url';
import type { SiteStyle } from '@/lib/site/styles';
import { localized, type Align, type LocalizedText, type SiteButton, type SiteImage } from '@/lib/site/types';
import { cn } from '@/lib/utils/cn';
import { SiteArt } from '../art';

// Utilidades comunes de los bloques. Todo el diseño adaptable usa variantes de contenedor (`@sm:`, `@md:`...), nunca de viewport:
// la vista previa del editor renderiza la portada en un marco estrecho dentro de una página ancha.

export type BlockContext = {
  locale: string; defaultLocale: string; assets: Record<string, string>;
  /** Estilo de portada del tema (composición, arte y formas); sin él, el del tema de referencia. */
  style?: SiteStyle;
  /** Ahorro de datos activo (lo rellena la página del servidor con `getDataSaver()`): las imágenes decorativas no se pintan y las demás dejan su texto alternativo. El editor nunca lo fija. */
  dataSaver?: boolean;
};

export const styleOf = (ctx: Pick<BlockContext, 'style'>): SiteStyle => ctx.style ?? 'aulas';
export type HeadingLevel = 1 | 2;

export function text(ctx: Pick<BlockContext, 'locale' | 'defaultLocale'>, value: LocalizedText | undefined | null): string {
  return localized(value, ctx.locale, ctx.defaultLocale);
}

export const ALIGN_CLASS: Record<Align, string> = { left: 'text-start', center: 'text-center', right: 'text-end' };
export const ALIGN_ITEMS: Record<Align, string> = { left: 'items-start', center: 'items-center', right: 'items-end' };

export function Heading({ level, className, children }: { level: HeadingLevel; className?: string; children: ReactNode }) {
  const Tag: ElementType = level === 1 ? 'h1' : 'h2';
  return <Tag className={className}>{children}</Tag>;
}

/** URL de un activo solo si existe y es segura (https, ruta interna o http hacia el propio equipo en desarrollo); si no, `null` y el llamador omite la imagen. */
export function assetUrl(ctx: BlockContext, image: SiteImage): string | null {
  const url = ctx.assets[image.assetId];
  return safeAssetUrl(url);
}

/** `<img>` de un activo: `alt` localizado, o `alt=""` + `aria-hidden` si es decorativa. `null` si falta la URL. */
export function SiteImg({ image, ctx, className, eager = false }: { image: SiteImage; ctx: BlockContext; className?: string; eager?: boolean }) {
  const src = assetUrl(ctx, image);
  if (!src) return null;
  const decorative = image.decorative === true;
  if (ctx.dataSaver) return decorative ? null : <div className={cn('flex items-center justify-center bg-fill-subtle p-4 text-center text-sm text-fg-muted', className)}>{text(ctx, image.alt)}</div>;
  // Limitación conocida: el modelo no guarda las dimensiones del activo, así que no se reservan width/height y la
  // imagen puede provocar un salto de maquetación al cargar. Perezosa salvo `eager` (imagen principal, probable LCP).
  return (
    <img
      src={src}
      alt={decorative ? '' : text(ctx, image.alt)}
      aria-hidden={decorative || undefined}
      loading={eager ? 'eager' : 'lazy'}
      fetchPriority={eager ? 'high' : undefined}
      decoding="async"
      referrerPolicy="no-referrer"
      className={className}
    />
  );
}

type ButtonVariant = 'primary' | 'secondary' | 'ghost' | 'strong';

/** Botón de la portada: enlace del design system con `safeHref`; si la URL no es segura, solo el texto (sin `href`). */
export function SiteLinkButton({ button, ctx, variant = 'primary', size = 'md', asButton = true, className }: {
  button: SiteButton; ctx: BlockContext; variant?: ButtonVariant; size?: 'sm' | 'md' | 'lg'; asButton?: boolean; className?: string;
}) {
  const label = text(ctx, button.label);
  if (!label) return null;
  const href = safeHref(button.href);
  if (href === null) return <span className={cn('font-medium text-fg-muted', className)}>{label}</span>;
  // safeHref solo admite `https://...` o una ruta con una única `/` inicial: lo que no empieza por `/` es externo.
  const external = !href.startsWith('/');
  return (
    <Link
      href={href}
      variant={asButton ? 'button' : 'inline'}
      buttonVariant={variant}
      size={size}
      rel={external ? 'noopener noreferrer' : undefined}
      className={className}
    >
      {label}
    </Link>
  );
}

// ---------------------------------------------------------------- Maquetación de las secciones

/** Ancho de lectura de la portada con márgenes laterales; las secciones van a ancho completo y su contenido, dentro. */
export function Shell({ className, children }: { className?: string; children: ReactNode }) {
  return <div className={cn('mx-auto w-full max-w-[74rem] px-6 @md:px-9', className)}>{children}</div>;
}

export type SectionTone = 'plain' | 'sunken' | 'soft' | 'accent' | 'inverse';

const TONE: Record<SectionTone, string> = {
  plain: '',
  sunken: 'bg-bg-sunken',
  soft: 'bg-accent-soft',
  accent: 'bg-accent text-fg-on-brand',
  inverse: 'bg-bg-inverse text-fg-on-strong',
};

/** Sección a ancho completo con el ritmo vertical de la portada. */
export function Section({ tone = 'plain', className, shellClassName, children }: { tone?: SectionTone; className?: string; shellClassName?: string; children: ReactNode }) {
  return (
    <section data-tone={tone} className={cn('py-11 @3xl:py-13', TONE[tone], className)}>
      <Shell className={shellClassName}>{children}</Shell>
    </section>
  );
}

/** Familia y peso de los títulos de cada estilo (los tamaños los pone cada bloque). */
export const TITLE_FONT: Record<SiteStyle, string> = {
  aulas: 'font-serif font-medium tracking-tight',
  aurora: 'font-display font-bold tracking-tight',
  campus: 'font-display font-bold tracking-tight',
  slate: 'font-display font-semibold tracking-tighter',
  sunset: 'font-display font-extrabold tracking-tight',
};

/** Forma de las imágenes (y del arte que las sustituye) en cada estilo: hoja, foto institucional, arco, plano técnico, gota. */
export const MEDIA_SHAPE: Record<SiteStyle, string> = {
  aulas: 'rounded-[2rem]',
  aurora: 'rounded-lg',
  campus: 'rounded-t-[999px] rounded-b-md',
  slate: 'rounded-sm ring-1 ring-border-default',
  sunset: 'rounded-[42%_58%_55%_45%/48%_42%_58%_52%]',
};

/** Título (h2) y entradilla opcionales de una sección. Centrado en el estilo de claustro. */
export function SectionHeader({ ctx, title, intro, className, onColor = false }: { ctx: BlockContext; title?: LocalizedText; intro?: LocalizedText; className?: string; onColor?: boolean }) {
  const style = styleOf(ctx);
  const t = text(ctx, title);
  const i = text(ctx, intro);
  if (!t && !i) return null;
  return (
    <div className={cn('mb-9 flex max-w-[44rem] flex-col gap-5 @3xl:mb-11', style === 'campus' && 'mx-auto items-center text-center', className)}>
      {t ? <h2 className={cn('text-[clamp(1.75rem,3.6cqi,2.75rem)] leading-[1.1]', onColor ? 'text-current' : 'text-fg-primary', TITLE_FONT[style])}>{t}</h2> : null}
      {i ? <p className={cn('text-lg leading-relaxed', onColor ? 'text-current opacity-85' : 'text-fg-muted')}>{i}</p> : null}
    </div>
  );
}

/** Imagen del bloque si existe y es segura; si no, el arte del tema con la semilla dada. Llena el marco que la contiene. */
export function SiteMedia({ ctx, image, seed, eager = false }: { ctx: BlockContext; image?: SiteImage; seed: string; eager?: boolean }) {
  // Con el ahorro de datos una imagen decorativa cede su sitio al arte del tema (SVG, sin red).
  if (image && assetUrl(ctx, image) !== null && !(ctx.dataSaver && image.decorative === true)) return <SiteImg image={image} ctx={ctx} className="size-full object-cover" eager={eager} />;
  return <SiteArt style={styleOf(ctx)} seed={seed} />;
}
