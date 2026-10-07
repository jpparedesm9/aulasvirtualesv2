'use client';
import { AlertTriangle, CheckCircle2, Info, X, XCircle } from 'lucide-react';
import type { HTMLAttributes, ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
import { IconButton } from './icon-button';

export interface AlertProps extends Omit<HTMLAttributes<HTMLDivElement>, 'title'> { tone?: 'info' | 'success' | 'warning' | 'danger'; title?: ReactNode; action?: ReactNode; onDismiss?: () => void; dismissLabel?: string }
const STYLE = {
  info: ['bg-status-info-soft text-status-info-fg', Info],
  success: ['bg-status-success-soft text-status-success-fg', CheckCircle2],
  warning: ['bg-status-warning-soft text-status-warning-fg', AlertTriangle],
  danger: ['bg-status-danger-soft text-status-danger-fg', XCircle],
} as const;

export function Alert({ tone = 'info', title, action, onDismiss, dismissLabel = 'Cerrar', className, children, ...props }: AlertProps) {
  const [classes, Icon] = STYLE[tone];
  return (
    <div role={tone === 'danger' ? 'alert' : 'status'} data-tone={tone} className={cn('flex items-start gap-5 rounded-lg p-6 text-sm', classes, className)} {...props}>
      <Icon className="mt-0.5 size-icon shrink-0" strokeWidth={1.75} aria-hidden />
      <div className="flex-1 text-fg-default">
        {title ? <p className="font-semibold text-fg-primary">{title}</p> : null}
        <div className={cn(title && 'mt-0.5')}>{children}</div>
        {action ? <div className="mt-5">{action}</div> : null}
      </div>
      {onDismiss ? <IconButton label={dismissLabel} variant="ghost" size="sm" onClick={onDismiss}><X className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton> : null}
    </div>
  );
}
