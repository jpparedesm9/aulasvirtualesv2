'use client';
import { ChevronDown } from 'lucide-react';
import { useId, useState, type ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

export interface CollapsibleSectionProps {
  title: ReactNode;
  meta?: ReactNode;
  actions?: ReactNode;
  defaultOpen?: boolean;
  open?: boolean;
  onOpenChange?: (open: boolean) => void;
  headingLevel?: 2 | 3;
  children: ReactNode;
  className?: string;
}

/** Sección plegable (patrón acordeón: botón dentro del encabezado + región). Cerrada, su contenido queda `inert`. */
export function CollapsibleSection({ title, meta, actions, defaultOpen = true, open: controlled, onOpenChange, headingLevel = 3, children, className }: CollapsibleSectionProps) {
  const [inner, setInner] = useState(defaultOpen);
  const open = controlled ?? inner;
  const id = useId();
  const Heading = headingLevel === 2 ? 'h2' : 'h3';
  const toggle = () => {
    const next = !open;
    if (controlled === undefined) setInner(next);
    onOpenChange?.(next);
  };
  return (
    <section className={cn('rounded-xl border border-border-subtle bg-bg-surface', className)}>
      <div className="flex items-center gap-4 px-6 py-4">
        <Heading className="min-w-0 flex-1 text-base font-semibold tracking-tight text-fg-primary">
          <button type="button" id={`${id}-title`} aria-expanded={open} aria-controls={`${id}-panel`} onClick={toggle}
            className="flex h-control w-full items-center gap-4 rounded-md text-left focus-visible:focus-ring">
            <ChevronDown aria-hidden strokeWidth={1.75}
              className={cn('size-icon shrink-0 text-fg-muted transition-transform duration-200 ease-out motion-reduce:transition-none', open ? 'rotate-0' : '-rotate-90')} />
            <span className="min-w-0 flex-1 truncate">{title}</span>
          </button>
        </Heading>
        {meta ? <div className="shrink-0 text-sm text-fg-muted">{meta}</div> : null}
        {actions ? <div className="flex shrink-0 items-center gap-2">{actions}</div> : null}
      </div>
      <div id={`${id}-panel`} role="region" aria-labelledby={`${id}-title`} inert={!open}
        className={cn('grid transition-[grid-template-rows] duration-200 ease-out motion-reduce:transition-none', open ? 'grid-rows-[1fr]' : 'grid-rows-[0fr]')}>
        <div className="min-h-0 overflow-hidden"><div className="px-6 pb-6">{children}</div></div>
      </div>
    </section>
  );
}
