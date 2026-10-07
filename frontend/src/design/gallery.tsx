'use client';
import { useTranslations } from 'next-intl';
import { Badge } from '@/components/ui';
import { PageHeader } from '@/components/app/page-header';
import { GALLERY } from './registry';
import { PreviewBridge } from './preview-bridge';

export function Gallery({ preview, nonce }: { preview: boolean; nonce: string }) {
  const t = useTranslations('design');
  const groups = [...new Set(GALLERY.map((g) => g.group))];
  return (
    <div className="flex flex-col gap-10">
      {preview ? <><PreviewBridge nonce={nonce} /><Badge tone="accent" className="self-start">{t('previewMode')}</Badge></> : <PageHeader title={t('title')} description={t('description')} />}
      {groups.map((group) => (
        <section key={group} className="flex flex-col gap-6">
          <h2 className="text-lg font-semibold tracking-tight text-fg-primary">{group}</h2>
          <div className="grid gap-6 lg:grid-cols-2">
            {GALLERY.filter((g) => g.group === group).map((g) => (
              <div key={g.name} className="rounded-xl bg-bg-surface p-8 ring-1 ring-inset ring-border-subtle">
                <p className="ds-overline mb-6">{g.name}</p>
                {g.render()}
              </div>
            ))}
          </div>
        </section>
      ))}
    </div>
  );
}
