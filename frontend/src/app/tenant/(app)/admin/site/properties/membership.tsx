'use client';
import { useTranslations } from 'next-intl';
import type { MembershipBlock } from '@/lib/site/types';
import { LocalizedTextField, useLocalizedEdit } from './fields';
import type { FormProps } from './form-types';

/** Solo el título: el precio y los beneficios se editan en «Membresía» (administración). */
export function MembershipForm({ block, change }: FormProps<MembershipBlock>) {
  const t = useTranslations('admin.site.properties');
  const ed = useLocalizedEdit();
  const { title } = block.props;
  return (
    <LocalizedTextField label={t('labels.title')} value={title} path="title"
      onChange={(l, v, c) => change({ title: ed.optional(title, l, v) }, c)} />
  );
}
