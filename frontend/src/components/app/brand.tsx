import NextLink from 'next/link';
import { LinkPendingReporter } from '@/lib/nav/link-pending';
import { cn } from '@/lib/utils/cn';

export function Brand({ name, logoUrl, size = 28, href, className }: { name: string; logoUrl?: string | null; size?: number; href?: string; className?: string }) {
  const inner = (
    <span className={cn('inline-flex items-center gap-2.5', className)}>
      <img src={logoUrl ?? '/brand/logo-mark.svg'} alt="" width={size} height={size} className="shrink-0 rounded-md object-contain" />
      <span className="truncate text-sm font-semibold text-fg-primary">{name}</span>
    </span>
  );
  return href ? <NextLink href={href} className="rounded-sm focus-visible:focus-ring">{inner}<LinkPendingReporter /></NextLink> : inner;
}
