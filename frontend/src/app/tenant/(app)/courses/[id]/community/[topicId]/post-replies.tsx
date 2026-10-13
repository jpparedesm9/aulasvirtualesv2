'use client';
import type { PostView } from '@/lib/community/types';
import { PostItem, type PostCaps } from './post-item';

/** Los mensajes de un tema en dos niveles: respuestas de nivel 1 con las de nivel 2 sangradas debajo (la raíz no se incluye). Sin mensajes no pinta nada. */
export function PostReplies({ courseId, topicId, spaceId, posts, caps, noAttachments, flat }: {
  courseId: string; topicId: string; spaceId?: string; posts: PostView[]; caps: PostCaps; noAttachments?: boolean; /** Presentación del diálogo del tema (sin tarjetas). */ flat?: boolean;
}) {
  const level1 = posts.filter((p) => p.depth === 1);
  if (level1.length === 0) return null;
  const childrenOf = (id: string): PostView[] => posts.filter((p) => p.depth === 2 && p.parentId === id);
  const item = (post: PostView) => <PostItem courseId={courseId} topicId={topicId} spaceId={spaceId} post={post} caps={caps} noAttachments={noAttachments} flat={flat} />;
  return (
    <ul className="grid gap-5">
      {level1.map((reply) => {
        const nested = childrenOf(reply.id);
        return (
          <li key={reply.id} className="grid gap-4">
            {item(reply)}
            {nested.length > 0 ? (
              <ul className="grid gap-4 border-s-2 border-border-subtle ps-6 ms-5">
                {nested.map((n) => <li key={n.id}>{item(n)}</li>)}
              </ul>
            ) : null}
          </li>
        );
      })}
    </ul>
  );
}
