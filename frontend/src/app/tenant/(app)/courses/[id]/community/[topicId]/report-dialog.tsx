'use client';
import { useState } from 'react';
import { useTranslations } from 'next-intl';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, Textarea, useToast } from '@/components/ui';
import { REPORT_REASON_MAX } from '@/lib/community/constants';
import { communityErrorMessage } from '@/lib/community/errors';
import { useReport } from '@/lib/community/hooks';

function ReportForm({ courseId, postId, onClose, spaceId }: { courseId: string; postId: string; onClose: () => void; spaceId?: string }) {
  const t = useTranslations('community');
  const tErr = useTranslations('community.errors');
  const { toast } = useToast();
  const report = useReport(courseId, spaceId);
  const [reason, setReason] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [formError, setFormError] = useState<string | null>(null);

  const submit = (e: React.FormEvent) => {
    e.preventDefault();
    if (report.isPending) return;
    const clean = reason.trim();
    const problem = !clean ? t('report.reasonRequired') : clean.length > REPORT_REASON_MAX ? t('report.reasonTooLong', { max: REPORT_REASON_MAX }) : null;
    setError(problem);
    setFormError(null);
    if (problem) return;
    report.mutate({ postId, reason: clean }, {
      onSuccess: () => { toast({ title: t('report.sent'), tone: 'success' }); onClose(); },
      onError: (err) => setFormError(communityErrorMessage(err, tErr)),
    });
  };

  return (
    <form onSubmit={submit} noValidate className="grid gap-6">
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Field htmlFor="report-reason" label={t('report.reason')} help={t('report.reasonHelp', { max: REPORT_REASON_MAX })} error={error ?? undefined} required>
        <Textarea id="report-reason" value={reason} maxLength={REPORT_REASON_MAX} onChange={(e) => setReason(e.target.value)} disabled={report.isPending} />
      </Field>
      <DialogFooter>
        <Button variant="ghost" onClick={onClose} disabled={report.isPending}>{t('form.cancel')}</Button>
        <Button type="submit" loading={report.isPending}>{t('report.send')}</Button>
      </DialogFooter>
    </form>
  );
}

/** Reportar un mensaje: motivo obligatorio de 1 a 500 caracteres; confirma con un aviso. El formulario se monta al abrir (empieza vacío cada vez). */
export function ReportDialog({ courseId, postId, open, onOpenChange, spaceId }: { courseId: string; postId: string; open: boolean; onOpenChange: (open: boolean) => void; spaceId?: string }) {
  const t = useTranslations('community.report');
  const tCommon = useTranslations('common');
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('title')} closeLabel={tCommon('close')} size="md">
        <ReportForm courseId={courseId} postId={postId} spaceId={spaceId} onClose={() => onOpenChange(false)} />
      </DialogContent>
    </Dialog>
  );
}
