'use client';
import { Field, Select } from '@/components/ui';
import type { GroupDto } from '@/lib/groups/types';

/** Valor del `Select` para «ninguno» (Radix no admite el valor vacío). */
export const NO_GROUP = '__none';

/** Selector de paralelo de los diálogos de matrícula y de métodos: «ninguno» más cada paralelo del curso. */
export function GroupSelect({ id, label, noneLabel, groups, value, onChange, help, error }: {
  id: string; label: string; noneLabel: string; groups: GroupDto[]; value: string; onChange: (v: string) => void; help?: string; error?: string | null;
}) {
  return (
    <Field htmlFor={id} label={label} help={help} error={error}>
      <Select id={id} value={value} onValueChange={onChange} options={[{ value: NO_GROUP, label: noneLabel }, ...groups.map((g) => ({ value: g.id, label: g.name }))]} />
    </Field>
  );
}
