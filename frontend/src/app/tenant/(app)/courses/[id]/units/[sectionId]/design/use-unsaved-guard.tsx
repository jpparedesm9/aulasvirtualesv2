'use client';
import { useRouter } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { useCallback, useEffect, useState, type ReactNode } from 'react';
import { AlertDialog, AlertDialogContent } from '@/components/ui';

/**
 * File: use-unsaved-guard.tsx
 *
 * Unsaved-changes guard of the class designer. Closing or reloading the tab asks the browser for confirmation (as
 * `admin/site/use-autosave.ts` does); the screen's own links (the breadcrumbs) go through `confirmLeave`, which asks with a
 * dialog. Known limit: the app's main menu and the browser's Back button are not guarded.
 */

/** Interface: UnsavedGuard - What the guard hands to the view. */
export interface UnsavedGuard {
  /** Goes to `href` right away without changes; with changes, opens the confirmation dialog first. */
  confirmLeave: (href: string) => void;
  /** The confirmation dialog, to be mounted once in the view. */
  dialog: ReactNode;
}

/**
 * Function: useUnsavedGuard
 *
 * Guards a form with pending changes against leaving the page.
 *
 * Parameters:
 *
 *    dirty - Whether the form has changes the server does not have; `beforeunload` is only listened to while true.
 *
 * Returns:
 *
 *    The <UnsavedGuard>.
 */
export function useUnsavedGuard(dirty: boolean): UnsavedGuard {
  const t = useTranslations('designer.describe.leave');
  const router = useRouter();
  // Where the teacher wanted to go; the dialog is open while it is set.
  const [target, setTarget] = useState<string | null>(null);

  useEffect(() => {
    if (!dirty) return;
    const warn = (e: BeforeUnloadEvent) => { e.preventDefault(); e.returnValue = ''; };
    window.addEventListener('beforeunload', warn);
    return () => window.removeEventListener('beforeunload', warn);
  }, [dirty]);

  const confirmLeave = useCallback((href: string) => {
    if (dirty) setTarget(href);
    else router.push(href);
  }, [dirty, router]);

  const dialog = (
    <AlertDialog open={target !== null} onOpenChange={(open) => { if (!open) setTarget(null); }}>
      <AlertDialogContent title={t('title')} description={t('body')} confirmLabel={t('confirm')} cancelLabel={t('cancel')}
        onConfirm={() => { if (target !== null) router.push(target); setTarget(null); }} />
    </AlertDialog>
  );

  return { confirmLeave, dialog };
}
