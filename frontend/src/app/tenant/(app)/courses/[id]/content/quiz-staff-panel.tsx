'use client';
import { Eye } from 'lucide-react';
import { useRouter } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { lazy, Suspense, useId, useRef, useState } from 'react';
import { ReadOnlyNotice } from '@/components/app/read-only-notice';
import { Alert, Badge, Button, Dialog, DialogContent, Skeleton, Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { quizErrorMessage } from '@/lib/quiz/errors';
import { usePreviewAttempt, useQuiz } from '@/lib/quiz/hooks';
import { attemptHref } from '@/lib/quiz/routes';
import { QuizSettingsForm } from './quiz-settings-form';

// Las pestañas que no se ven al abrir el panel van en su propio chunk: se descargan al elegirlas.
const QuizStructureEditor = lazy(() => import('./quiz-structure-editor').then((m) => ({ default: m.QuizStructureEditor })));
const QuizResults = lazy(() => import('./quiz-results').then((m) => ({ default: m.QuizResults })));
const QuizOverrides = lazy(() => import('./quiz-overrides').then((m) => ({ default: m.QuizOverrides })));

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;
const loading = <div className="grid gap-4" aria-busy="true"><Skeleton className="h-16" /><Skeleton className="h-16" /></div>;

/** Configurar el cuestionario desde la fila del editor del curso (un borrador aún no está en el aula). */
export function QuizEditorDialog({ open, onOpenChange, courseId, itemId, title }: { open: boolean; onOpenChange: (open: boolean) => void; courseId: string; itemId: string; title: string }) {
  const t = useTranslations('quiz.panel');
  const tc = useTranslations('common');
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('editorTitle', { title })} closeLabel={tc('close')} size="lg" className="max-w-4xl">
        <StaffQuizPanel courseId={courseId} itemId={itemId} />
      </DialogContent>
    </Dialog>
  );
}

type Tab = 'settings' | 'questions' | 'results';

/**
 * El cuestionario para el personal: «Configuración», «Preguntas» y «Resultados», y «Vista previa». `noAccessOnError`: viene de un 403 en `/me`
 * (quien no rinde); si la configuración tampoco se puede leer, no tiene acceso y no se ofrece «Reintentar».
 */
export function StaffQuizPanel({ courseId, itemId, noAccessOnError = false }: { courseId: string; itemId: string; noAccessOnError?: boolean }) {
  const t = useTranslations('quiz.panel');
  const te = useTranslations('quiz.errors');
  const tc = useTranslations('common');
  const router = useRouter();
  const q = useQuiz(courseId, itemId);
  const preview = usePreviewAttempt(courseId, itemId);
  const [tab, setTab] = useState<Tab>('settings');
  const [previewError, setPreviewError] = useState<string | null>(null);
  // Un intento real propio en curso (de cuando la persona rendía como estudiante) bloquea la vista previa: se ofrece abrirlo para enviarlo.
  const [openAttemptId, setOpenAttemptId] = useState<string | null>(null);
  const resultsTab = useRef<HTMLButtonElement>(null);
  const previewHelp = useId();
  if (q.isPending) return loading;
  if (!q.data && noAccessOnError) return <Alert tone="info">{t('noAccess')}</Alert>;
  if (!q.data) return <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void q.refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>;
  const quiz = q.data;

  const startPreview = async () => {
    setPreviewError(null);
    setOpenAttemptId(null);
    try {
      const { attemptId } = await preview.mutateAsync();
      router.push(attemptHref(courseId, itemId, attemptId));
    } catch (e) {
      const conflict = isApiError(e) && e.code === 'CONFLICT';
      const open = conflict ? e.problem?.attemptId : undefined;
      setOpenAttemptId(typeof open === 'string' ? open : null);
      setPreviewError(conflict ? t('previewConflict') : quizErrorMessage(e, te, 'quiz'));
    }
  };
  // «Ir a "Recalificar"»: abre «Resultados» y le lleva el foco.
  const goToResults = () => { setTab('results'); requestAnimationFrame(() => resultsTab.current?.focus()); };

  return (
    <div className="grid gap-6">
      {quiz.readOnly ? <ReadOnlyNotice /> : null}
      <div className="flex flex-wrap items-center gap-4">
        {quiz.status === 'DRAFT' ? <Badge tone="warning" size="sm">{t('draft')}</Badge> : null}
        <span className="text-sm text-fg-muted">{t('attemptsCount', { count: quiz.attemptsCount })}</span>
        <div className="ml-auto flex flex-wrap items-center gap-3">
          <span id={previewHelp} className="text-xs text-fg-muted">{t('previewHelp')}</span>
          <Button variant="secondary" size="sm" leading={<Eye {...ICON} />} loading={preview.isPending} onClick={() => void startPreview()} aria-describedby={previewHelp}>{t('preview')}</Button>
        </div>
      </div>
      {previewError ? (
        <Alert tone="danger" onDismiss={() => { setPreviewError(null); setOpenAttemptId(null); }} dismissLabel={tc('close')}
          action={openAttemptId ? <Button variant="secondary" size="sm" onClick={() => router.push(attemptHref(courseId, itemId, openAttemptId))}>{t('previewOpenAttempt')}</Button> : undefined}>
          {previewError}
        </Alert>
      ) : null}
      <Tabs value={tab} onValueChange={(v) => setTab(v as Tab)}>
        <TabsList aria-label={t('tabsLabel')}>
          <TabsTrigger value="settings">{t('tabs.settings')}</TabsTrigger>
          <TabsTrigger value="questions">{t('tabs.questions')}</TabsTrigger>
          <TabsTrigger ref={resultsTab} value="results">{t('tabs.results')}</TabsTrigger>
        </TabsList>
        <TabsContent value="settings"><QuizSettingsForm courseId={courseId} quiz={quiz} /></TabsContent>
        <TabsContent value="questions">
          <Suspense fallback={loading}><QuizStructureEditor courseId={courseId} quiz={quiz} onGoToResults={goToResults} /></Suspense>
        </TabsContent>
        <TabsContent value="results" className="grid gap-9">
          <Suspense fallback={loading}>
            <QuizResults courseId={courseId} quiz={quiz} />
            {quiz.canEdit ? <QuizOverrides courseId={courseId} quiz={quiz} /> : null}
          </Suspense>
        </TabsContent>
      </Tabs>
    </div>
  );
}
