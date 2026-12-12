'use client';
import { ClipboardPaste, X } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useId, useRef, useState } from 'react';
import { Alert, AlertDialog, AlertDialogContent, Button, IconButton } from '@/components/ui';
import { useDesign, useRemoveSource } from '@/lib/designer/hooks';
import { MAX_SOURCES, type DesignDraft, type DesignSource } from '@/lib/designer/types';
import { materialErrorMessage } from '@/lib/material/errors';
import { PasteTextDialog } from './paste-text-dialog';

/**
 * File: sources-field.tsx
 *
 * Sources area of the "Describe" step: one chip per pasted text, with a button to remove it (after confirming) and the
 * "Paste text" button. Sources are saved on the server as soon as they are added or removed, so they live outside the
 * form's unsaved-changes check.
 */

/** Interface: SourcesFieldProps - What the step hands to the sources area. */
export interface SourcesFieldProps {
  sectionId: string;
  /** Draft read by the server page; the list itself is read from the cache, where every add or remove lands. */
  draft: DesignDraft;
}

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

/**
 * Function: SourcesField
 *
 * Lists the sources of the cached draft. At `MAX_SOURCES` "Paste text" is `aria-disabled` (not `disabled`) so it stays focusable:
 * adding the fifth source disables it before the dialog hands focus back, and a natively disabled button would drop focus to the
 * page. The reason is visible help tied to the button with `aria-describedby`, and the click does nothing.
 */
export function SourcesField({ sectionId, draft }: SourcesFieldProps) {
  const t = useTranslations('designer.sources');
  const tc = useTranslations('common');
  const tm = useTranslations('material');
  const te = useTranslations('errors');
  const { sources } = useDesign(sectionId, draft);
  const remove = useRemoveSource(sectionId);
  const limitId = useId();
  const pasteRef = useRef<HTMLButtonElement>(null);
  const removedRef = useRef(false);
  const [pasting, setPasting] = useState(false);
  const [removing, setRemoving] = useState<DesignSource | null>(null);
  const [removeError, setRemoveError] = useState<string | null>(null);
  const full = sources.length >= MAX_SOURCES;

  const closeRemoval = () => { setRemoving(null); setRemoveError(null); };

  return (
    <div className="grid gap-4">
      <div className="flex flex-wrap items-center gap-4">
        {sources.length > 0 ? (
          <ul aria-label={t('list')} className="contents">
            {sources.map((source) => (
              <li key={source.id} className="inline-flex min-h-control-sm max-w-full items-center gap-2 rounded-full bg-fill-subtle py-1 pl-5 pr-2 text-sm text-fg-default ring-1 ring-inset ring-border-subtle">
                <span className="truncate">{t('chip', { title: source.title, words: source.words })}</span>
                <IconButton label={t('remove', { title: source.title })} variant="ghost" size="sm" className="size-control-sm min-h-0 shrink-0 rounded-full"
                  onClick={() => { removedRef.current = false; setRemoving(source); }}>
                  <X className="size-icon-sm" {...ICON} />
                </IconButton>
              </li>
            ))}
          </ul>
        ) : null}
        <Button ref={pasteRef} variant="secondary" size="sm" aria-disabled={full || undefined} aria-describedby={full ? limitId : undefined}
          className="aria-disabled:opacity-50 aria-disabled:hover:bg-fill-subtle aria-disabled:active:scale-100"
          leading={<ClipboardPaste className="size-icon-sm" {...ICON} />} onClick={() => { if (!full) setPasting(true); }}>
          {t('paste')}
        </Button>
      </div>
      {full ? <p id={limitId} className="text-xs leading-snug text-fg-muted">{t('limit')}</p> : null}

      <PasteTextDialog open={pasting} onOpenChange={setPasting} sectionId={sectionId} />

      <AlertDialog open={removing !== null} onOpenChange={(open) => { if (!open) closeRemoval(); }}>
        {removing ? (
          <AlertDialogContent tone="danger" title={t('removeConfirm', { title: removing.title })} description={t('removeConfirmBody')}
            body={removeError ? <Alert tone="danger">{removeError}</Alert> : undefined}
            confirmLabel={t('confirmRemove')} cancelLabel={tc('cancel')}
            // The removed chip takes its button along: focus goes to "Paste text" instead of falling to the page.
            onCloseAutoFocus={(e) => { if (removedRef.current) { e.preventDefault(); pasteRef.current?.focus(); } }}
            onError={(err) => setRemoveError(materialErrorMessage(err, tm, te('generic')))}
            onConfirm={async () => { setRemoveError(null); await remove.mutateAsync(removing.id); removedRef.current = true; closeRemoval(); }} />
        ) : null}
      </AlertDialog>
    </div>
  );
}
