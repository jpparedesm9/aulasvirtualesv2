'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { Badge, Card, CardContent, KeyValue } from '@/components/ui';
import type { CourseDto, SelfOption } from '@/lib/api/types';
import { SelfEnrolCard } from './self-enrol-card';

export function Overview({ course, selfOptions, myRoles }: { course: CourseDto; selfOptions: SelfOption[]; myRoles: string[] }) {
  const t = useTranslations('courses');
  const f = useFormatter();
  const date = (iso: string | null) => (iso ? f.dateTime(new Date(iso), { dateStyle: 'medium' }) : null);
  return (
    <div className="flex flex-col gap-7">
      {myRoles.length > 0 ? <p className="text-sm text-fg-muted">{t('participantOf')} <Badge tone="accent">{myRoles.join(' · ')}</Badge></p> : null}
      {/* En un curso de solo lectura nadie se matricula ni se da de baja: la tarjeta no se ofrece. */}
      {course.readOnly ? null : <SelfEnrolCard courseId={course.id} initial={selfOptions} />}
      <Card>
        <CardContent className="grid gap-6">
          {course.summary ? <p className="whitespace-pre-line text-sm text-fg-default">{course.summary}</p> : null}
          {course.startAt || course.endAt ? (
            <KeyValue items={[{ label: t('startAt'), value: date(course.startAt) ?? '—' }, { label: t('endAt'), value: date(course.endAt) ?? '—' }]} />
          ) : null}
        </CardContent>
      </Card>
    </div>
  );
}
