'use client';
import { useTranslations } from 'next-intl';
import type { LoginCardBlock } from '@/lib/site/types';
import { usePanelLocale } from './context';
import { isAllBlank, localePatch, LocalizedTextField, withLocale } from './fields';
import type { FormProps } from './form-types';

export function LoginCardForm({ block, change }: FormProps<LoginCardBlock>) {
  const t = useTranslations('admin.site.properties');
  const { defaultLocale } = usePanelLocale();
  const { title } = block.props;
  return (
    <LocalizedTextField label={t('labels.title')} value={title}
      onChange={(l, v) => change({ title: isAllBlank(withLocale(title, l, v, defaultLocale)) ? undefined : localePatch(l, v, defaultLocale) })} />
  );
}
