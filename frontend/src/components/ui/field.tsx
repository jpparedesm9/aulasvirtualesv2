import { Children, cloneElement, isValidElement, type ReactElement, type ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
import { FormMessage } from './form-message';

export interface FieldProps { htmlFor: string; label: ReactNode; help?: ReactNode; error?: ReactNode; required?: boolean; requiredLabel?: string; className?: string; children: ReactNode }

/** Label + control + ayuda + error, cableados con aria-describedby / aria-invalid / aria-required.
 *  Espera UN único control como hijo (Input, Textarea, Select, ColorField…); solo el primer elemento se clona. */
export function Field({ htmlFor, label, help, error, required, requiredLabel = 'obligatorio', className, children }: FieldProps) {
  const helpId = help ? `${htmlFor}-help` : undefined;
  const errorId = error ? `${htmlFor}-error` : undefined;
  const describedBy = [helpId, errorId].filter(Boolean).join(' ') || undefined;
  // Solo se cablea el primer elemento hijo (el control); el resto se renderiza tal cual.
  const nodes = Children.toArray(children);
  const controlIndex = nodes.findIndex((child) => isValidElement(child));
  const control = nodes.map((child, i) => {
    if (i !== controlIndex) return child;
    const el = child as ReactElement<Record<string, unknown>>;
    const injected: Record<string, unknown> = {
      'aria-describedby': [el.props['aria-describedby'], describedBy].filter(Boolean).join(' ') || undefined,
    };
    // Solo se inyectan cuando aplican, para no pisar `invalid` / `aria-*` propios del control.
    if (error) injected['aria-invalid'] = true;
    if (required) injected['aria-required'] = true;
    return cloneElement(el, injected);
  });
  return (
    <div className={cn('grid gap-4', className)}>
      <label htmlFor={htmlFor} className="text-sm font-medium text-fg-default">
        {label}
        {required ? <><span aria-hidden className="ml-2 text-status-danger-fg">*</span><span className="sr-only"> ({requiredLabel})</span></> : null}
      </label>
      {control}
      {help ? <FormMessage id={helpId} tone="info">{help}</FormMessage> : null}
      {error ? <FormMessage id={errorId} tone="error">{error}</FormMessage> : null}
    </div>
  );
}
