import { renderWithProviders as render, screen } from '@/test/render';
import { topic } from './fixtures';
import { TopicCard } from './topic-card';

describe('TopicCard', () => {
  it('resolvedBadgeOnCard', () => {
    render(<ul><TopicCard courseId="c1" topic={topic({ resolved: true })} /></ul>);
    expect(screen.getByText('Resuelto')).toBeInTheDocument();
  });

  it('has no resolved badge for an open topic', () => {
    render(<ul><TopicCard courseId="c1" topic={topic()} /></ul>);
    expect(screen.queryByText('Resuelto')).not.toBeInTheDocument();
  });
});
