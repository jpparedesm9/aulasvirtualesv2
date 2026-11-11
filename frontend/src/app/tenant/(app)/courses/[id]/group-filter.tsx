'use client';
import { useTranslations } from 'next-intl';
import { Field, Select } from '@/components/ui';
import { useGroups } from '@/lib/groups/hooks';

/** Valor del `Select` para «todos» (Radix no admite el valor vacío); en la petición «todos» es no mandar `group`. */
const ALL = '__all';

/**
 * Filtro «Paralelo» de las pantallas de docentes (entregas, participación): todos, cada paralelo que ve quien pregunta y «Sin paralelo».
 * `value` es lo que viaja en `group` (id, `none`, o null = todos). No pinta nada en un curso sin paralelos.
 */
export function GroupFilter({ courseId, value, onChange }: { courseId: string; value: string | null; onChange: (group: string | null) => void }) {
  const t = useTranslations('groups');
  const groups = useGroups(courseId).data;
  if (!groups?.length) return null;
  return (
    <Field htmlFor="group-filter" label={t('group')} className="w-full sm:w-64">
      <Select id="group-filter" value={value ?? ALL} onValueChange={(v) => onChange(v === ALL ? null : v)}
        options={[{ value: ALL, label: t('allGroups') }, ...groups.map((g) => ({ value: g.id, label: g.name })), { value: 'none', label: t('noGroup') }]} />
    </Field>
  );
}
