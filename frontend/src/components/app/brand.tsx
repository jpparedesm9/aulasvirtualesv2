import { AppLink } from '@/components/ui/app-link';
import { LinkPendingReporter } from '@/lib/nav/link-pending';
import { cn } from '@/lib/utils/cn';

/** Con `href` la marca es el enlace a la página principal (de la institución o de la plataforma); `title` lo dice al pasar el puntero. */
export function Brand({ name, logoUrl, size = 28, href, title, compact, className }: { name: string; logoUrl?: string | null; size?: number; href?: string; title?: string; /** Solo el logotipo a la vista (el nombre queda para lectores de pantalla). */ compact?: boolean; className?: string }) {
  const inner = (
    <span className={cn('inline-flex max-w-full items-center gap-2.5', className)}>
      <img src={logoUrl ?? '/brand/logo-mark.svg'} alt="" width={size} height={size} className="shrink-0 rounded-md object-contain" />
      <span title={compact ? undefined : name} className={compact ? 'sr-only' : 'min-w-0 truncate text-sm font-semibold text-fg-primary'}>{name}</span>
    </span>
  );
  return href ? <AppLink href={href} title={title} className="inline-block max-w-full rounded-sm align-middle focus-visible:focus-ring">{inner}<LinkPendingReporter /></AppLink> : inner;
}
