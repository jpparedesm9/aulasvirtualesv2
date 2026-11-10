import { ChevronRight } from 'lucide-react';
import { AppLink } from './app-link';
import { LinkPendingReporter } from '@/lib/nav/link-pending';
import { Fragment } from 'react';

/** La última miga sin `href` es la página actual (`aria-current`); con `href` la ruta solo lista antecesores y todas son enlaces. */
export function Breadcrumbs({ items, ariaLabel }: { items: { label: string; href?: string }[]; ariaLabel: string }) {
  return (
    <nav aria-label={ariaLabel}>
      <ol className="flex flex-wrap items-center gap-2 text-sm text-fg-muted">
        {items.map((item, i) => {
          const last = i === items.length - 1;
          return (
            <Fragment key={`${item.label}-${i}`}>
              <li>{item.href ? <AppLink href={item.href} className="rounded-sm hover:text-fg-primary focus-visible:focus-ring">{item.label}<LinkPendingReporter /></AppLink> : <span aria-current={last ? 'page' : undefined} className={last ? 'font-medium text-fg-primary' : undefined}>{item.label}</span>}</li>
              {!last ? <li aria-hidden><ChevronRight className="size-icon-sm" strokeWidth={1.75} /></li> : null}
            </Fragment>
          );
        })}
      </ol>
    </nav>
  );
}
