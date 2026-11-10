import { fireEvent, renderWithProviders as render, screen } from '@/test/render';
import { DataSaverProvider } from '@/components/app/data-saver';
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

  it('says when the last comment arrived once there are replies', () => {
    render(<ul><TopicCard courseId="c1" topic={topic({ replyCount: 2, lastActivityAt: new Date(Date.now() - 3_600_000).toISOString() })} /></ul>);
    expect(screen.getByText('Nuevo comentario hace 1 hora')).toBeInTheDocument();
  });

  it('says nothing about comments on a topic nobody answered', () => {
    render(<ul><TopicCard courseId="c1" topic={topic({ replyCount: 0 })} /></ul>);
    expect(screen.queryByText(/Nuevo comentario/)).not.toBeInTheDocument();
  });

  it('shows the avatars of the last participants', () => {
    render(<ul><TopicCard courseId="c1" topic={topic({ participants: [{ id: 'u2', name: 'Luis Peña' }, { id: 'u3', name: 'Eva Ruiz' }] })} /></ul>);
    expect(screen.getByRole('img', { name: 'Luis Peña' })).toBeInTheDocument();
    expect(screen.getByRole('img', { name: 'Eva Ruiz' })).toBeInTheDocument();
  });

  it('shows the thumbnail of the first image of the root post, decorative', () => {
    const { container } = render(<ul><TopicCard courseId="c1" topic={topic({ thumbnail: 'https://files.test/foto.png' })} /></ul>);
    const img = container.querySelector('img[src="https://files.test/foto.png"]');
    expect(img).not.toBeNull();
    expect(img).toHaveAttribute('alt', '');
  });

  it('drops the thumbnail when the signed URL no longer loads', () => {
    const { container } = render(<ul><TopicCard courseId="c1" topic={topic({ thumbnail: 'https://files.test/caducada.png' })} /></ul>);
    fireEvent.error(container.querySelector('img')!);
    expect(container.querySelector('img')).toBeNull();
  });

  it('has no thumbnail without an image', () => {
    const { container } = render(<ul><TopicCard courseId="c1" topic={topic()} /></ul>);
    expect(container.querySelector('img')).toBeNull();
  });

  it('marks a pinned topic with the warm border and the pin', () => {
    render(<ul><TopicCard courseId="c1" topic={topic({ pinned: true })} /></ul>);
    expect(screen.getByRole('listitem')).toHaveClass('border-status-warning');
    expect(screen.getByText('Fijado')).toBeInTheDocument();
  });

  it('keeps the plain border on an ordinary topic', () => {
    render(<ul><TopicCard courseId="c1" topic={topic()} /></ul>);
    expect(screen.getByRole('listitem')).not.toHaveClass('border-status-warning');
  });
});

describe('TopicCard con ahorro de datos', () => {
  it('con ahorro de datos la miniatura decorativa no se pinta', () => {
    const { container } = render(<DataSaverProvider initial={{ pref: 'on', active: true }}><ul><TopicCard courseId="c1" topic={topic({ thumbnail: 'https://files.test/foto.png' })} /></ul></DataSaverProvider>);
    expect(container.querySelector('img')).toBeNull();
  });
});
