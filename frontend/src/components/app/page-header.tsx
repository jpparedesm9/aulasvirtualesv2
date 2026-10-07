import type { ReactNode } from 'react';

export function PageHeader({ title, description, actions, breadcrumbs }: { title: ReactNode; description?: ReactNode; actions?: ReactNode; breadcrumbs?: ReactNode }) {
  return (
    <div className="mb-[1.75rem] flex flex-col gap-5">
      {breadcrumbs}
      <div className="flex flex-col gap-6 sm:flex-row sm:items-start sm:justify-between">
        <div><h1 className="text-2xl font-semibold tracking-tight text-fg-primary">{title}</h1>{description ? <p className="mt-2 text-sm text-fg-muted">{description}</p> : null}</div>
        {actions ? <div className="flex shrink-0 items-center gap-4">{actions}</div> : null}
      </div>
    </div>
  );
}
