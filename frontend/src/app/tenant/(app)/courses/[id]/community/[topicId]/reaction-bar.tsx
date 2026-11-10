'use client';
import { useTranslations } from 'next-intl';
import { useToast } from '@/components/ui';
import { REACTION_KINDS } from '@/lib/community/constants';
import { communityErrorMessage } from '@/lib/community/errors';
import { useReact } from '@/lib/community/hooks';
import type { PostView } from '@/lib/community/types';
import { cn } from '@/lib/utils/cn';

/** Tres botones de alternancia (`aria-pressed`): tocar la propia la quita, tocar otra la cambia. Optimista con reversión exacta si falla. */
export function ReactionBar({ courseId, topicId, post, disabled, spaceId }: { courseId: string; topicId: string; post: PostView; disabled?: boolean; spaceId?: string }) {
  const t = useTranslations('community.reactions');
  const tErr = useTranslations('community.errors');
  const { toast } = useToast();
  const react = useReact(courseId, topicId, post.id, spaceId);
  const { counts, mine } = post.reactions;
  return (
    <div role="group" aria-label={t('label')} className="flex flex-wrap items-center gap-3">
      {REACTION_KINDS.map((kind) => {
        const pressed = mine === kind;
        const count = counts[kind] ?? 0;
        return (
          <button key={kind} type="button" aria-pressed={pressed} disabled={disabled}
            onClick={() => react.mutate({ postId: post.id, kind, mine }, { onError: (e) => toast({ title: communityErrorMessage(e, tErr), tone: 'danger' }) })}
            className={cn('inline-flex min-h-control-sm items-center gap-3 rounded-full px-5 text-sm ring-1 ring-inset transition-colors duration-150 focus-visible:focus-ring disabled:pointer-events-none disabled:opacity-50',
              pressed ? 'bg-accent-soft font-medium text-fg-link ring-border-default' : 'bg-transparent text-fg-muted ring-border-subtle hover:bg-fill-subtle')}>
            <span>{t(kind)}</span>
            {count > 0 ? <span className="tabular-nums">{count}</span> : null}
          </button>
        );
      })}
    </div>
  );
}
