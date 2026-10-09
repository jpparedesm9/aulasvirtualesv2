'use client';
import { useTranslations } from 'next-intl';
import type { FaqBlock } from '@/lib/site/types';
import { usePanelLocale } from './context';
import { ListEditor, LocalizedTextArea, LocalizedTextField, useLocalizedEdit } from './fields';
import type { FormProps } from './form-types';

export function FaqForm({ block, change }: FormProps<FaqBlock>) {
  const t = useTranslations('admin.site.properties');
  const { defaultLocale } = usePanelLocale();
  const ed = useLocalizedEdit();
  return (
    <ListEditor legend={t('faq.legend')} items={block.props.items} min={1} max={50} itemName={(n) => t('faq.item', { n })} addLabel={t('faq.add')}
      newItem={() => ({ question: { [defaultLocale]: t('faq.newQuestion') }, answer: { [defaultLocale]: t('faq.newAnswer') } })}
      onChange={(items, c) => change({ items }, c)}
      renderItem={(item, i, update) => (
        <>
          <LocalizedTextField label={t('labels.question')} value={item.question} path={`items.${i}.question`} required onChange={(l, v, c) => update({ ...item, question: ed.merge(item.question, l, v) }, c)} />
          <LocalizedTextArea label={t('labels.answer')} value={item.answer} path={`items.${i}.answer`} required markdown hint={t('markdownHint')}
            onChange={(l, v, c) => update({ ...item, answer: ed.merge(item.answer, l, v) }, c)} />
        </>
      )} />
  );
}
