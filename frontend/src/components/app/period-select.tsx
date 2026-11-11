'use client';
import { useTranslations } from 'next-intl';
import { Field, Select } from '@/components/ui';
import { usePeriods } from '@/lib/periods/hooks';

const NONE = '__none';

/** Selector de periodo con su etiqueta. `value` vacío = «Sin periodo». No se pinta si la institución no tiene periodos.
 *  Sin `allowClosed`, los periodos cerrados salen desactivados (un curso no se asigna a un periodo cerrado). */
export function PeriodSelect({ value, onChange, id, allowClosed = false }: { value: string; onChange: (value: string) => void; id: string; allowClosed?: boolean }) {
  const t = useTranslations('periods');
  const { data: periods = [] } = usePeriods();
  if (periods.length === 0) return null;
  return (
    <Field htmlFor={id} label={t('period')}>
      <Select id={id} value={value || NONE} onValueChange={(v) => onChange(v === NONE ? '' : v)}
        options={[{ value: NONE, label: t('none') }, ...periods.map((p) => ({ value: p.id, label: `${p.name} · ${t(`status.${p.status}`)}`, disabled: !allowClosed && p.status === 'CLOSED' }))]} />
    </Field>
  );
}
