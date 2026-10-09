import type { SpacerBlock } from '@/lib/site/types';
import { cn } from '@/lib/utils/cn';

const HEIGHT = { S: 'h-6', M: 'h-9', L: 'h-12' } as const;

export function Spacer({ block }: { block: SpacerBlock }) {
  return <div aria-hidden className={cn('w-full', HEIGHT[block.props.size])} />;
}
