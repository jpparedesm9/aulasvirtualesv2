'use client';
import { zodResolver } from '@hookform/resolvers/zod';
import { useState } from 'react';
import { useForm, type DefaultValues, type FieldValues, type Path, type Resolver } from 'react-hook-form';
import type * as z from 'zod/mini';
import { isApiError } from '@/lib/api/problem';

/** react-hook-form + zod + errores del backend: los `fieldErrors` del problem+json se vuelcan a los campos; el resto va a `formError`. */
export function useApiForm<S extends z.ZodMiniType<FieldValues, FieldValues>>(opts: { schema: S; defaultValues: DefaultValues<z.input<S>>; mutate: (values: z.output<S>) => Promise<unknown>; onSuccess?: () => void | Promise<void>; fallbackError?: string }) {
  const form = useForm<z.input<S>, unknown, z.output<S>>({ // zodResolver infiere FieldValues genérico a partir de un esquema genérico; el esquema concreto fija los tipos reales.
    resolver: zodResolver(opts.schema) as unknown as Resolver<z.input<S>, unknown, z.output<S>>, defaultValues: opts.defaultValues, mode: 'onBlur' });
  const [formError, setFormError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const onSubmit = form.handleSubmit(async (values) => {
    setFormError(null); setPending(true);
    try {
      await opts.mutate(values);
      await opts.onSuccess?.();
    } catch (e) {
      if (isApiError(e)) {
        const fields = Object.entries(e.fieldErrors);
        for (const [field, message] of fields) form.setError(field as Path<z.input<S>>, { message });
        // Errores de campos que este formulario no tiene (p. ej. `timezone` en un form sin ese campo) no se verían en ninguna parte.
        const known = new Set(Object.keys(form.getValues()));
        const visible = fields.some(([field]) => known.has(field.split('.')[0]!));
        if (!visible) setFormError(e.message || opts.fallbackError || e.code);
      } else {
        setFormError(opts.fallbackError ?? (e as Error).message);
      }
    } finally { setPending(false); }
  });
  return { form, onSubmit, formError, pending, clearFormError: () => setFormError(null) };
}
