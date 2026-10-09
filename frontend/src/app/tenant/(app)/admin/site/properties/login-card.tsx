'use client';
import { useTranslations } from 'next-intl';
import type { LoginCardBlock } from '@/lib/site/types';
import { LocalizedTextField, useLocalizedEdit } from './fields';
import type { FormProps } from './form-types';

export function LoginCardForm({ block, change }: FormProps<LoginCardBlock>) {
  const t = useTranslations('admin.site.properties');
  const ed = useLocalizedEdit();
  const { title } = block.props;
  return (
    <LocalizedTextField label={t('labels.title')} value={title} path="title"
      onChange={(l, v, c) => change({ title: ed.optional(title, l, v) }, c)} />
  );
}
