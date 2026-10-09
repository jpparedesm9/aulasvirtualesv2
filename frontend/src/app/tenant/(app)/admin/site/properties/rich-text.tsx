'use client';
import { useTranslations } from 'next-intl';
import type { RichTextBlock } from '@/lib/site/types';
import { usePanelLocale } from './context';
import { localePatch, LocalizedTextArea, SelectField } from './fields';
import type { FormProps } from './form-types';
import { useAlignOptions } from './options';

export function RichTextForm({ block, change }: FormProps<RichTextBlock>) {
  const t = useTranslations('admin.site.properties');
  const { defaultLocale } = usePanelLocale();
  const alignOptions = useAlignOptions();
  return (
    <div className="grid gap-6">
      <LocalizedTextArea label={t('labels.text')} value={block.props.markdown} required markdown hint={t('markdownHint')}
        onChange={(l, v) => change({ markdown: localePatch(l, v, defaultLocale) })} />
      <SelectField label={t('labels.align')} value={block.props.align ?? 'left'} options={alignOptions} onChange={(v) => change({ align: v })} />
    </div>
  );
}
