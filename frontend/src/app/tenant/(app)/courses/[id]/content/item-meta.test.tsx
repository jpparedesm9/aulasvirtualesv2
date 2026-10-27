import type { MaterialItemDto } from '@/lib/api/types';
import { renderWithProviders as render, screen } from '@/test/render';
import { TranscribedBadge } from './item-meta';

const item = (hasKnowledge: boolean | undefined): MaterialItemDto => ({ id: 'i1', sectionId: 's1', kind: 'VIDEO', title: 'Clase', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, file: null, link: null,
  video: { videoId: 'm1', provider: 'VIDEO_SERVICE', externalId: 'x', status: 'READY', durationSeconds: 60, thumbnailUrl: null, embedUrl: null, hasKnowledge } });

describe('TranscribedBadge', () => {
  it('showsTranscritoOnlyWhenTheVideoHasKnowledge', () => {
    const { unmount } = render(<TranscribedBadge item={item(true)} />);
    expect(screen.getByText('Transcrito')).toBeInTheDocument();
    unmount();
    const { container } = render(<TranscribedBadge item={item(false)} />);
    expect(container).toBeEmptyDOMElement();
  });
});
