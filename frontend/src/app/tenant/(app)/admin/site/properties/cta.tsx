'use client';
import { useTranslations } from 'next-intl';
import type { CtaBlock } from '@/lib/site/types';
import { usePanelLocale } from './context';
import { ButtonFieldset, localePatch, LocalizedTextArea, LocalizedTextField } from './fields';
import type { FormProps } from './form-types';

export function CtaForm({ block, change }: FormProps<CtaBlock>) {
  const t = useTranslations('admin.site.properties');
  const { defaultLocale } = usePanelLocale();
  const { title, text, button } = block.props;
  return (
    <div className="grid gap-6">
      <LocalizedTextField label={t('labels.title')} value={title} required onChange={(l, v) => change({ title: localePatch(l, v, defaultLocale) })} />
      <LocalizedTextArea label={t('labels.text')} value={text} required onChange={(l, v) => change({ text: localePatch(l, v, defaultLocale) })} />
      <ButtonFieldset legend={t('cta.button')} kind="button" value={button}
        onLabelChange={(l, v) => change({ button: { label: localePatch(l, v, defaultLocale) } })}
        onHrefChange={(href) => change({ button: { href } })} />
    </div>
  );
}
