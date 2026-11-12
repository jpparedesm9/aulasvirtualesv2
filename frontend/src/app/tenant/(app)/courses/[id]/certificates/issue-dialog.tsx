'use client';
import { useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, Select, Textarea, useToast } from '@/components/ui';
import { certificateErrorMessage } from '@/lib/certificates/errors';
import { useIssueCertificate } from '@/lib/certificates/hooks';
import type { CertificateKind, Outcome } from '@/lib/certificates/types';

/** Emitir a mano: tipo (entre los que se pueden emitir a esta persona), nota interna opcional y aviso si aún no cumple. Emitir no exige cumplir. */
export function IssueDialog({ courseId, userId, name, options, onClose }: {
  courseId: string; userId: string; name: string; options: Array<{ type: CertificateKind; outcome: Outcome }>; onClose: () => void;
}) {
  const t = useTranslations('certificates.issue');
  const tt = useTranslations('certificates.admin.issued.types');
  const te = useTranslations('certificates.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const issue = useIssueCertificate(courseId);
  const [type, setType] = useState<CertificateKind>(options[0]!.type);
  const [note, setNote] = useState('');
  const [error, setError] = useState<string | null>(null);
  const qualified = options.find((o) => o.type === type)?.outcome === 'QUALIFIED';

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    setError(null);
    try {
      await issue.mutateAsync({ userId, type, ...(note.trim() ? { note: note.trim() } : {}) });
      toast({ title: t('done', { name }), tone: 'success' });
      onClose();
    } catch (e) {
      setError(certificateErrorMessage(e, te, te('generic')));
    }
  };

  return (
    <Dialog open onOpenChange={(o) => { if (!o) onClose(); }}>
      <DialogContent title={t('title', { name })} description={t('body')} closeLabel={tc('close')}>
        <form onSubmit={submit} noValidate className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          <Field htmlFor="is-type" label={t('type')}>
            <Select id="is-type" value={type} onValueChange={(v) => setType(v as CertificateKind)} options={options.map((o) => ({ value: o.type, label: tt(o.type) }))} />
          </Field>
          {qualified ? null : <Alert tone="warning">{t('notQualified')}</Alert>}
          <Field htmlFor="is-note" label={t('note')} help={t('noteHelp')}>
            <Textarea id="is-note" value={note} onChange={(e) => setNote(e.target.value)} maxLength={500} />
          </Field>
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
            <Button type="submit" loading={issue.isPending}>{t('submit')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
