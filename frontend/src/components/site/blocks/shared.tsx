import type { ElementType, ReactNode } from 'react';
import { Link } from '@/components/ui/link';
import { safeAssetUrl, safeHref } from '@/lib/site/safe-url';
import { localized, type Align, type LocalizedText, type SiteButton, type SiteImage } from '@/lib/site/types';
import { cn } from '@/lib/utils/cn';

// Utilidades comunes de los bloques. Todo el diseño adaptable usa variantes de contenedor (`@sm:`, `@md:`...), nunca de viewport:
// la vista previa del editor renderiza la portada en un marco estrecho dentro de una página ancha.

export type BlockContext = { locale: string; defaultLocale: string; assets: Record<string, string> };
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

type ButtonVariant = 'primary' | 'secondary' | 'ghost';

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
