import NextLink from 'next/link';
import { LinkPendingReporter } from '@/lib/nav/link-pending';
import { cn } from '@/lib/utils/cn';
import { ProgressBar, type ProgressBarProps } from './progress-bar';

const COVERS = { iris: 'from-iris-300 to-iris-500', sunset: 'from-citrus-300 to-coral-500', sky: 'from-sky-300 to-sky-500', leaf: 'from-leaf-300 to-leaf-500', coral: 'from-coral-300 to-coral-500' } as const;
const TAG_TONE = { iris: 'text-iris-700', sunset: 'text-coral-600', sky: 'text-sky-700', leaf: 'text-leaf-700', coral: 'text-coral-600' } as const;

export interface CourseCardProps { title: string; meta?: string; tag: string; cover: keyof typeof COVERS; progress?: number; progressTone?: ProgressBarProps['tone']; progressLabel?: string; streak?: string; href?: string; className?: string }

export function CourseCard({ title, meta, tag, cover, progress, progressTone = 'accent', progressLabel, streak, href, className }: CourseCardProps) {
  const body = (
    <>
      <div className={cn('relative h-20 bg-gradient-to-br', COVERS[cover])}>
        <span className={cn('absolute left-5 top-5 rounded-full bg-white/95 px-4 py-0.5 text-2xs font-semibold uppercase tracking-wide', TAG_TONE[cover])}>{tag}</span>
        {streak ? <span className="absolute right-5 top-5 rounded-full bg-bg-inverse/60 px-4 py-0.5 text-2xs font-semibold text-fg-on-strong">{streak}</span> : null}
      </div>
      <div className="p-6">
        <h3 className="text-sm font-semibold tracking-tight text-fg-primary">{title}</h3>
        {meta ? <p className="mt-0.5 text-xs text-fg-muted">{meta}</p> : null}
        {typeof progress === 'number' ? <ProgressBar className="mt-6" value={progress} tone={progressTone} label={progressLabel ?? title} showValue /> : null}
      </div>
    </>
  );
  const classes = cn('block overflow-hidden rounded-xl bg-bg-surface shadow-xs ring-1 ring-inset ring-border-subtle transition-[transform,box-shadow] duration-150 hover:-translate-y-0.5 hover:shadow-lg focus-visible:focus-ring motion-reduce:hover:translate-y-0', className);
  return href ? <NextLink href={href} className={classes}>{body}<LinkPendingReporter /></NextLink> : <article className={classes}>{body}</article>;
}
