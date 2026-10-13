'use client';
import type { SpaceInfo } from '@/lib/community/types';
import { TopicView } from './[topicId]/topic-view';

/** El contenido del diálogo de un tema del muro: el mismo `TopicView`, en su presentación de diálogo. */
export function TopicModalBody({ courseId, topicId, initialSpace, onClose }: { courseId: string; topicId: string; initialSpace?: SpaceInfo; onClose: () => void }) {
  return <TopicView modal courseId={courseId} topicId={topicId} initialSpace={initialSpace} onClose={onClose} />;
}
