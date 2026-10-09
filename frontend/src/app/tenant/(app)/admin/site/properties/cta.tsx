'use client';
import { useTranslations } from 'next-intl';
import type { CtaBlock } from '@/lib/site/types';
import { ButtonFieldset, LocalizedTextArea, LocalizedTextField, useLocalizedEdit } from './fields';
import type { FormProps } from './form-types';

export function CtaForm({ block, change }: FormProps<CtaBlock>) {
  const t = useTranslations('admin.site.properties');
  const ed = useLocalizedEdit();
  const { title, text, button } = block.props;
  return (
    <div className="grid gap-6">
      <LocalizedTextField label={t('labels.title')} value={title} path="title" required onChange={(l, v, c) => change({ title: ed.patch(title, l, v) }, c)} />
      <LocalizedTextArea label={t('labels.text')} value={text} path="text" required onChange={(l, v, c) => change({ text: ed.patch(text, l, v) }, c)} />
      <ButtonFieldset legend={t('cta.button')} kind="button" value={button} path="button"
        onLabelChange={(l, v, c) => change({ button: { label: ed.patch(button.label, l, v) } }, c)}
        onHrefChange={(href, c) => change({ button: { href } }, c)} />
    </div>
  );
}
