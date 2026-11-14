'use client';
import { FileText, ListChecks, Package } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import { createContext, useContext, useId, type ReactNode } from 'react';
import { Alert, Badge, Button, EmptyState, Skeleton, Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui';
import { AppLink } from '@/components/ui/app-link';
import { formatDecimal, formatPercent, formatPoints, NO_GRADE } from '@/lib/gradebook/format';
import { useMyGrades } from '@/lib/gradebook/hooks';
import type { Grade, MyCategory, MyGrades, MyItem } from '@/lib/gradebook/types';
import { learnHref } from '@/lib/material/classroom';

/** El curso de «Mis notas»: las actividades enlazan a su ítem del aula. */
const CourseContext = createContext('');

/** Centésimas de un porcentaje redondeado a 2 decimales (como se muestra). */
const cents = (pct: number) => Math.round(pct * 100);

/**
 * Lo que vale un nodo en todo el curso, en %: su peso efectivo en el padre (ya repartido lo que aún no cuenta) por lo que vale el padre.
 * Nulo si falta algún eslabón (los ítems de un bloque cerrado no traen peso: la foto guarda el total del bloque, no el de cada ítem).
 */
const shareOf = (parentPct: number | null, effectiveWeight: number | null) =>
  parentPct === null || effectiveWeight === null ? null : (parentPct * effectiveWeight) / 100;

/**
 * «Mis notas» del estudiante en un curso (spec frente E §8): la nota oficial (solo lo publicado; nunca la vista previa del docente), al día o
 * definitiva, la mínima, si la alcanza y la equivalencia (solo si el servidor la manda); y por bloque/categoría los ítems con su estado y
 * «cómo se compone»: el peso efectivo multiplicado por el camino. Dentro de un bloque cerrado el servidor ya manda las columnas que se
 * veían al cerrar y los pesos de su foto (Ruling 29). «Sin nota» es «—», nunca 0.
 */
export function MyGradesView({ courseId, initial }: { courseId: string; initial?: MyGrades }) {
  const t = useTranslations('gradebook.mine');
  const tc = useTranslations('common');
  const { data, isError, refetch } = useMyGrades(courseId, initial);
  if (!data) {
    return isError
      ? <Alert tone="danger" action={<Button size="sm" variant="secondary" onClick={() => void refetch()}>{tc('retry')}</Button>}>{t('loadFailed')}</Alert>
      : <div className="grid gap-5" aria-hidden><Skeleton className="h-10 w-64" /><Skeleton className="h-40" /></div>;
  }
  const { root } = data;
  const empty = root.categories.length === 0 && root.items.length === 0;
  return (
    <div className="grid gap-8">
      <div>
        <h1 className="text-2xl font-semibold tracking-tight text-fg-primary">{t('title')}</h1>
        <p className="mt-2 text-sm text-fg-muted">{data.fullName}</p>
      </div>
      <Summary data={data} />
      {empty ? <EmptyState title={t('empty')} /> : <CourseContext.Provider value={courseId}><Composition data={data} /></CourseContext.Provider>}
    </div>
  );
}

/**
 * Lo que dice una nota del curso: al día o definitiva (`showKind`), si alcanza la mínima y la equivalencia (solo con nota; la etiqueta solo
 * si el servidor la manda: un curso con escala propia no tiene bandas) y lo pendiente. También la usa la lista de todos los cursos.
 */
export function GradeFacts({ grade, ungraded = 0, showKind = true }: { grade: Grade; ungraded?: number; showKind?: boolean }) {
  const t = useTranslations('gradebook.mine');
  const graded = grade.value !== null;
  return (
    <div className="flex flex-wrap items-center gap-3">
      {showKind ? <Badge tone={grade.definitive ? 'neutral' : 'info'}>{grade.definitive ? t('final') : t('current')}</Badge> : null}
      {graded && grade.passed !== null ? <Badge tone={grade.passed ? 'success' : 'warning'}>{grade.passed ? t('passed') : t('notPassed')}</Badge> : null}
      {/* La etiqueta llega a 40 caracteres: la insignia parte líneas para caber en 320 px. */}
      {graded && grade.label ? <Badge tone="accent" className="h-auto min-h-8 whitespace-normal py-1">{t('equivalence', { label: grade.label })}</Badge> : null}
      {grade.pending > 0 ? <span className="text-sm text-fg-muted">{t('pending', { count: grade.pending })}</span> : null}
      {ungraded > 0 ? <span className="text-sm text-fg-muted">{t('ungraded', { count: ungraded })}</span> : null}
    </div>
  );
}

function Summary({ data }: { data: MyGrades }) {
  const t = useTranslations('gradebook.mine');
  const locale = useLocale();
  const id = useId();
  const { official } = data;
  const graded = official.value !== null;
  return (
    <section aria-labelledby={id} className="grid gap-5 rounded-lg border border-border-subtle bg-bg-surface p-7">
      <h2 id={id} className="text-sm font-semibold text-fg-muted">{official.definitive ? t('final') : t('current')}</h2>
      <p className="flex flex-wrap items-baseline gap-x-3">
        <span className="text-4xl font-semibold tabular-nums text-fg-primary">{graded ? formatPoints(official.value, locale) : NO_GRADE}</span>
        <span className="text-sm text-fg-muted">{graded ? t('outOf', { scale: data.scale }) : t('noGrade')}</span>
      </p>
      {/* «Al día»/«Definitiva» ya es el título. */}
      <GradeFacts grade={official} ungraded={data.ungradedSubmissions} showKind={false} />
      <p className="text-sm text-fg-default">{t('passing', { passing: formatPoints(data.passing, locale) })}</p>
      <p className="text-sm text-fg-muted">{official.definitive ? t('finalHelp') : t('currentHelp')}</p>
    </section>
  );
}

function Composition({ data }: { data: MyGrades }) {
  const t = useTranslations('gradebook.mine');
  const tg = useTranslations('gradebook');
  const id = useId();
  const { root } = data;
  // La raíz vale el 100 % del curso; sus hijos, su peso efectivo en ella.
  return (
    <section aria-labelledby={id} className="grid gap-7">
      <h2 id={id} className="text-lg font-semibold text-fg-primary">{t('compose')}</h2>
      {root.categories.map((c) => <CategoryPart key={c.id} category={c} parent={null} parentPct={100} level={3} />)}
      {root.items.length > 0 ? <Part title={tg('looseItems')} level={3}><ItemsTable items={root.items} parentPct={100} /></Part> : null}
      {/* Sin nota en el curso, la raíz vale 0 y nada cuenta todavía: no hay reparto que cuadrar. */}
      <RoundingNote parts={[...root.categories.map((c) => shareOf(100, c.effectiveWeight)), ...root.items.filter(counts).map((i) => shareOf(100, i.effectiveWeight))]}
        total={root.effectiveWeight ?? 100} />
    </section>
  );
}

/** Los cualitativos no entran en ningún total. */
const counts = (i: MyItem) => i.source !== 'QUALITATIVE';

function Part({ title, level, badge, children }: { title: string; level: 3 | 4; badge?: ReactNode; children: ReactNode }) {
  const id = useId();
  const H = level === 3 ? 'h3' : 'h4';
  return (
    <section aria-labelledby={id} className={level === 3 ? 'grid gap-5 rounded-lg border border-border-subtle p-6' : 'grid gap-4 border-l-2 border-border-subtle pl-5'}>
      <div className="flex flex-wrap items-center gap-3">
        <H id={id} className="text-base font-semibold text-fg-primary">{title}</H>
        {badge}
      </div>
      {children}
    </section>
  );
}

function CategoryPart({ category: c, parent, parentPct, level }: { category: MyCategory; parent: MyCategory | null; parentPct: number | null; level: 3 | 4 }) {
  const t = useTranslations('gradebook.mine');
  const tg = useTranslations('gradebook');
  const locale = useLocale();
  const pct = shareOf(parentPct, c.effectiveWeight);
  const pctText = (v: number) => formatPercent(v, locale);
  const worth = pct === null ? null : pct === 0 ? t('notCounting')
    : parent ? t('worthNested', { local: pctText(c.effectiveWeight ?? 0), parent: parent.name, share: pctText(pct) }) : t('worth', { share: pctText(pct) });
  const parts = [...c.categories.map((k) => shareOf(pct, k.effectiveWeight)), ...c.items.filter(counts).map((i) => shareOf(pct, i.effectiveWeight))];
  return (
    <Part title={c.name} level={level} badge={c.closed ? <Badge tone="neutral">{tg('closed')}</Badge> : null}>
      <div className="flex flex-wrap gap-x-6 gap-y-1 text-sm">
        {worth ? <span className="text-fg-default">{worth}</span> : null}
        {c.total ? <span className="font-medium tabular-nums text-fg-primary">{t('total', { grade: c.total.value === null ? NO_GRADE : formatPoints(c.total.value, locale) })}</span> : null}
      </div>
      {c.items.length > 0 ? <ItemsTable items={c.items} parentPct={pct} /> : null}
      {c.categories.map((k) => <CategoryPart key={k.id} category={k} parent={c} parentPct={pct} level={4} />)}
      <RoundingNote parts={parts} total={pct} />
    </Part>
  );
}

/**
 * Las partes se muestran redondeadas a 2 decimales y pueden no sumar lo que vale su padre (33,33 × 3 = 99,99): se avisa con la suma exacta
 * de lo mostrado. Solo si todas las partes que cuentan traen su peso y el padre vale algo.
 */
function RoundingNote({ parts, total }: { parts: (number | null)[]; total: number | null }) {
  const t = useTranslations('gradebook.mine');
  const locale = useLocale();
  if (total === null || total === 0 || parts.length === 0 || parts.some((p) => p === null)) return null;
  const sum = parts.reduce<number>((s, p) => s + cents(p ?? 0), 0);
  if (sum === cents(total)) return null;
  return <p className="text-xs text-fg-muted">{t('rounding', { sum: formatPercent(sum / 100, locale), total: formatPercent(cents(total) / 100, locale) })}</p>;
}

function ItemsTable({ items, parentPct }: { items: MyItem[]; parentPct: number | null }) {
  const t = useTranslations('gradebook.mine');
  return (
    <Table stack>
      <TableHeader><TableRow>
        <TableHead>{t('item')}</TableHead><TableHead>{t('grade')}</TableHead><TableHead>{t('status')}</TableHead><TableHead>{t('weight')}</TableHead>
      </TableRow></TableHeader>
      <TableBody>{items.map((i) => <ItemRow key={i.ref} item={i} parentPct={parentPct} />)}</TableBody>
    </Table>
  );
}

function ItemRow({ item: i, parentPct }: { item: MyItem; parentPct: number | null }) {
  const t = useTranslations('gradebook.mine');
  const tg = useTranslations('gradebook');
  const locale = useLocale();
  const courseId = useContext(CourseContext);
  const qualitative = i.source === 'QUALITATIVE';
  const activity = i.source === 'ACTIVITY';
  const KindIcon = i.kind === 'QUIZ' ? ListChecks : i.kind === 'SCORM' ? Package : FileText;
  // MISSED: cerrada sin entrega, vale 0 (no es «sin nota»).
  const points = i.state === 'MISSED' ? (i.points ?? 0) : i.state === 'GRADED' ? i.points : null;
  const value = qualitative ? (i.label ?? NO_GRADE)
    : points === null ? NO_GRADE : i.maxPoints === null ? formatPoints(points, locale) : t('pointsOf', { points: formatPoints(points, locale), max: formatDecimal(i.maxPoints, locale) });
  const status = i.state === 'EXEMPT' && i.exemptReason ? t('exemptWith', { reason: i.exemptReason }) : t(`states.${i.state}`);
  const pct = shareOf(parentPct, i.effectiveWeight);
  const weight = qualitative ? tg('qualitative') : pct === null ? NO_GRADE : pct === 0 ? t('notCounting') : formatPercent(pct, locale);
  return (
    <TableRow>
      <TableCell primary rowHeader>
        {activity ? (
          <>
            <KindIcon className="mr-2 inline size-icon-sm align-[-0.125em] text-fg-muted" aria-hidden strokeWidth={1.75} />
            <AppLink href={learnHref(courseId, { item: i.ref })} className="font-medium text-fg-link underline-offset-2 hover:underline">{i.name}</AppLink>
            <span className="ml-3 text-xs text-fg-muted">{tg(i.kind === 'QUIZ' ? 'quiz' : i.kind === 'SCORM' ? 'scorm' : 'task')}</span>
          </>
        ) : <span className="font-medium text-fg-primary">{i.name}</span>}
        {i.feedback ? <span className="mt-1 block text-xs font-normal text-fg-muted">{t('feedback', { text: i.feedback })}</span> : null}
      </TableCell>
      <TableCell label={t('grade')} className="tabular-nums">{value}</TableCell>
      <TableCell label={t('status')}>{status}</TableCell>
      <TableCell label={t('weight')} className="tabular-nums">{weight}</TableCell>
    </TableRow>
  );
}
