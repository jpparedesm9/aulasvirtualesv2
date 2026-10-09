'use client';
import { useTranslations } from 'next-intl';
import { useId, useState } from 'react';
import { Field, Input } from '@/components/ui';
import type { VideoBlock } from '@/lib/site/types';
import { parseYoutubeId } from '../editor-state';
import { usePanelLocale } from './context';
import { localePatch, LocalizedTextField } from './fields';
import type { FormProps } from './form-types';

export function VideoForm({ block, change }: FormProps<VideoBlock>) {
  const t = useTranslations('admin.site.properties');
  const id = useId();
  const { defaultLocale } = usePanelLocale();
  const { youtubeId, title } = block.props;
  const [draft, setDraft] = useState(youtubeId);
  const [syncedId, setSyncedId] = useState(youtubeId);
  // Si el id cambia desde fuera (deshacer), el campo lo refleja.
  if (youtubeId !== syncedId) {
    setSyncedId(youtubeId);
    setDraft(youtubeId);
  }
  const parsed = parseYoutubeId(draft);
  return (
    <div className="grid gap-6">
      <Field htmlFor={id} label={t('labels.video')} required help={parsed ? t('video.parsed', { id: parsed }) : t('video.help')}
        error={parsed ? undefined : t('video.invalid')}>
        <Input id={id} inputMode="url" autoComplete="off" spellCheck={false} value={draft}
          onChange={(e) => {
            const next = e.target.value;
            setDraft(next);
            const found = parseYoutubeId(next);
            if (found !== null && found !== youtubeId) change({ youtubeId: found });
          }} />
      </Field>
      <LocalizedTextField label={t('labels.title')} value={title} required onChange={(l, v) => change({ title: localePatch(l, v, defaultLocale) })} />
    </div>
  );
}
