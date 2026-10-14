'use client';
import { useTranslations } from 'next-intl';
import { useMemo, useState } from 'react';
import { AlertDialog, AlertDialogContent, Button, Dialog, DialogContent } from '@/components/ui';
import { buildTemplate, TEMPLATE_IDS, type TemplateId, type TemplateOptions } from '@/lib/site/templates';
import type { SiteContent } from '@/lib/site/types';

export interface TemplatesDialogProps {
  /** Bloques que tiene ahora el editor: con alguno, aplicar una plantilla pide confirmación. */
  blockCount: number;
  options: TemplateOptions;
  /** Aplica el contenido (el editor lo reemplaza como una edición más, deshacible) y recibe el nombre mostrado de la plantilla. */
  onApply: (content: SiteContent, name: string) => void;
  onClose: () => void;
  onCloseFocus: (e: Event) => void;
}

/** Plantillas de arranque. Se descarga al abrirla junto con los textos de las plantillas. */
export function TemplatesDialog({ blockCount, options, onApply, onClose, onCloseFocus }: TemplatesDialogProps) {
  const t = useTranslations('admin.site.templates');
  const tc = useTranslations('common');
  const [pending, setPending] = useState<TemplateId | null>(null);
  const fallbackName = t('fallbackName');
  const { defaultLocale, tenantName, style } = options;
  const locales = options.locales.join(',');
  const sizes = useMemo(
    () => Object.fromEntries(TEMPLATE_IDS.map((id) => [id, buildTemplate(id, { defaultLocale, locales: locales.split(','), tenantName, fallbackName, style }).blocks.length])) as Record<TemplateId, number>,
    [defaultLocale, locales, tenantName, fallbackName, style],
  );
  const apply = (id: TemplateId) => {
    onApply(buildTemplate(id, { ...options, fallbackName }), t(`items.${id}.name`));
    onClose();
  };
  const choose = (id: TemplateId) => (blockCount > 0 ? setPending(id) : apply(id));

  return (
    <Dialog open onOpenChange={(open) => { if (!open) onClose(); }}>
      <DialogContent title={t('title')} description={t('description')} closeLabel={tc('close')} size="lg" onCloseAutoFocus={onCloseFocus}>
        <ul aria-label={t('listLabel')} className="grid gap-5">
          {TEMPLATE_IDS.map((id) => (
            <li key={id} data-template={id} className="flex flex-wrap items-center justify-between gap-5 rounded-lg border border-border-subtle bg-bg-surface p-6">
              <div className="grid gap-1">
                <h3 className="text-sm font-medium text-fg-primary">{t(`items.${id}.name`)}</h3>
                <p className="text-xs text-fg-muted">{t(`items.${id}.description`)}</p>
                <p className="text-xs text-fg-muted">{t('blocks', { count: sizes[id] })}</p>
              </div>
              <Button size="sm" variant="secondary" aria-label={t('use', { name: t(`items.${id}.name`) })} onClick={() => choose(id)}>{t('useShort')}</Button>
            </li>
          ))}
        </ul>
        <AlertDialog open={pending !== null} onOpenChange={(open) => { if (!open) setPending(null); }}>
          <AlertDialogContent title={t('confirm.title')} description={t('confirm.description')} confirmLabel={t('confirm.action')} cancelLabel={tc('cancel')} tone="danger"
            onConfirm={() => { if (pending) apply(pending); }} />
        </AlertDialog>
      </DialogContent>
    </Dialog>
  );
}
