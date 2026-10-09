'use client';
import { useTranslations } from 'next-intl';
import { RadioGroup } from '@/components/ui';
import type { SpacerBlock } from '@/lib/site/types';
import type { FormProps } from './form-types';

export function SpacerForm({ block, change }: FormProps<SpacerBlock>) {
  const t = useTranslations('admin.site.properties.size');
  return (
    <RadioGroup orientation="horizontal" aria-label={t('label')} value={block.props.size} onValueChange={(size) => change({ size })}
      options={(['S', 'M', 'L'] as const).map((value) => ({ value, label: t(value) }))} />
  );
}
