import type { HTMLAttributes, ReactNode, TdHTMLAttributes, ThHTMLAttributes } from 'react';
import { cn } from '@/lib/utils/cn';

export function Table({ className, ...p }: HTMLAttributes<HTMLTableElement>) {
  return <div className="w-full overflow-x-auto rounded-xl ring-1 ring-inset ring-border-subtle"><table className={cn('w-full border-collapse text-sm', className)} {...p} /></div>;
}
export function TableHeader({ className, ...p }: HTMLAttributes<HTMLTableSectionElement>) { return <thead className={cn('sticky top-0 bg-bg-sunken', className)} {...p} />; }
export function TableBody({ className, ...p }: HTMLAttributes<HTMLTableSectionElement>) { return <tbody className={cn('divide-y divide-border-subtle bg-bg-surface', className)} {...p} />; }
export function TableRow({ className, interactive, selected, ...p }: HTMLAttributes<HTMLTableRowElement> & { interactive?: boolean; selected?: boolean }) {
  return <tr data-interactive={interactive || undefined} aria-selected={selected} className={cn(interactive && 'cursor-pointer transition-colors duration-150 hover:bg-fill-subtle', selected && 'bg-accent-soft', className)} {...p} />;
}
export function TableHead({ className, ...p }: ThHTMLAttributes<HTMLTableCellElement>) { return <th scope="col" className={cn('ds-overline px-6 py-5 text-left', className)} {...p} />; }
export function TableCell({ className, ...p }: TdHTMLAttributes<HTMLTableCellElement>) { return <td className={cn('px-6 py-5 align-middle text-fg-default', className)} {...p} />; }
export function TableEmpty({ colSpan, children }: { colSpan: number; children: ReactNode }) {
  return <tr><td colSpan={colSpan} className="px-6 py-11 text-center text-sm text-fg-muted">{children}</td></tr>;
}
