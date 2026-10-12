'use client';
import dynamic from 'next/dynamic';
import { useState } from 'react';
import { useTranslations } from 'next-intl';
import { Alert, Button, Skeleton, useToast } from '@/components/ui';
import { communityErrorMessage } from '@/lib/community/errors';
import { useEditPost } from '@/lib/community/hooks';
import { BODY_PROBLEM_KEY, bodyProblem } from '@/lib/community/validate';

const Editor = dynamic(() => import('../editor').then((m) => m.Editor), { loading: () => <Skeleton className="h-40" /> });
const BODY_MAX = 10_000;

/** Edición del cuerpo de un mensaje propio. */
export function PostEditor({ courseId, topicId, postId, initial, onClose, spaceId }: { courseId: string; topicId: string; postId: string; initial: string; onClose: () => void; spaceId?: string }) {
  const t = useTranslations('community');
  const tErr = useTranslations('community.errors');
  const { toast } = useToast();
  const edit = useEditPost(courseId, topicId, spaceId);
  const [body, setBody] = useState(initial);
  const [error, setError] = useState<string | null>(null);
  const [formError, setFormError] = useState<string | null>(null);

  const submit = (e: React.FormEvent) => {
    e.preventDefault();
    if (edit.isPending) return;
    const clean = body.trim();
    const unsupported = bodyProblem(clean);
    const problem = !clean ? t('form.bodyRequired') : clean.length > BODY_MAX ? t('form.bodyTooLong', { max: BODY_MAX })
      : unsupported ? t(BODY_PROBLEM_KEY[unsupported]) : null;
    setError(problem);
    setFormError(null);
    if (problem) return;
    edit.mutate({ postId, body: clean }, {
      onSuccess: () => { toast({ title: t('form.saved'), tone: 'success' }); onClose(); },
      onError: (err) => setFormError(communityErrorMessage(err, tErr)),
    });
  };

  return (
    <form onSubmit={submit} noValidate className="grid gap-5">
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Editor id={`edit-${postId}`} label={t('form.body')} value={body} onChange={setBody} maxLength={BODY_MAX} invalid={!!error} disabled={edit.isPending} describedBy={error ? `edit-${postId}-error` : undefined} />
      {error ? <p id={`edit-${postId}-error`} className="text-sm text-status-danger-fg">{error}</p> : null}
      <div className="flex justify-end gap-4">
        <Button variant="ghost" onClick={onClose} disabled={edit.isPending}>{t('form.cancel')}</Button>
        <Button type="submit" loading={edit.isPending}>{t('form.save')}</Button>
      </div>
    </form>
  );
}
