import { Children, cloneElement, isValidElement, type ReactElement, type ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
import { FormMessage } from './form-message';

export interface FieldProps { htmlFor: string; label: ReactNode; help?: ReactNode; error?: ReactNode; required?: boolean; requiredLabel?: string; className?: string; children: ReactNode }

/** Label + control + ayuda + error, cableados con aria-describedby / aria-invalid / aria-required. */
export function Field({ htmlFor, label, help, error, required, requiredLabel = 'obligatorio', className, children }: FieldProps) {
  const helpId = help ? `${htmlFor}-help` : undefined;
  const errorId = error ? `${htmlFor}-error` : undefined;
  const describedBy = [helpId, errorId].filter(Boolean).join(' ') || undefined;
  const control = Children.map(children, (child) => {
    if (!isValidElement(child)) return child;
    const el = child as ReactElement<Record<string, unknown>>;
    return cloneElement(el, {
      'aria-describedby': [el.props['aria-describedby'], describedBy].filter(Boolean).join(' ') || undefined,
      'aria-invalid': error ? true : el.props['aria-invalid'],
      'aria-required': required || undefined,
    });
  });
  return (
    <div className={cn('grid gap-4', className)}>
      <label htmlFor={htmlFor} className="text-sm font-medium text-fg-default">
        {label}
        {required ? <span aria-label={requiredLabel} className="ml-2 text-status-danger">*</span> : null}
      </label>
      {control}
      {help ? <FormMessage id={helpId} tone="info">{help}</FormMessage> : null}
      {error ? <FormMessage id={errorId} tone="error">{error}</FormMessage> : null}
    </div>
  );
}
