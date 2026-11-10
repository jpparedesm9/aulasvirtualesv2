import { DataSaverProvider } from '@/components/app/data-saver';
import { fireEvent, renderWithProviders as render, screen } from '@/test/render';
import { ForumMarkdown } from './forum-markdown';

describe('ForumMarkdown', () => {
  it('rendersBoldItalicListQuote', () => {
    const { container } = render(<ForumMarkdown source={'Hola **mundo** y *tú*\n\n- uno\n- dos\n\n> cita **fuerte**\n> segunda línea'} />);
    expect(container.querySelector('strong')?.textContent).toBe('mundo');
    expect(container.querySelector('em')?.textContent).toBe('tú');
    expect(container.querySelectorAll('ul > li')).toHaveLength(2);
    const quote = container.querySelector('blockquote');
    expect(quote?.textContent).toContain('cita fuerte');
    expect(quote?.textContent).toContain('segunda línea');
    expect(quote?.querySelector('strong')?.textContent).toBe('fuerte');
  });

  it('unsafeLinkRendersAsPlainText', () => {
    const { container } = render(<ForumMarkdown source={'[x](javascript:alert(1)) y [y](//evil.test)'} />);
    expect(container.querySelector('a')).toBeNull();
    expect(container.textContent).toBe('x y y');
  });

  it('keeps https and internal links', () => {
    const { container } = render(<ForumMarkdown source={'[a](https://ok.test/x) [b](/courses)'} />);
    const links = container.querySelectorAll('a');
    expect(links[0]).toHaveAttribute('href', 'https://ok.test/x');
    expect(links[0]).toHaveAttribute('rel', 'noopener noreferrer');
    expect(links[1]).toHaveAttribute('href', '/courses');
  });

  it('rawHtmlIsEscaped', () => {
    const { container } = render(<ForumMarkdown source={'<img src=x onerror=alert(1)>'} />);
    expect(container.querySelector('img')).toBeNull();
    expect(container.textContent).toBe('<img src=x onerror=alert(1)>');
  });

  it('youtubeOnlyLineBecomesEmbed', () => {
    const { container } = render(<ForumMarkdown source={'Mira esto\n\nhttps://www.youtube.com/watch?v=dQw4w9WgXcQ&autoplay=1\n\nfin'} />);
    const frame = container.querySelector('iframe')!;
    expect(frame).not.toBeNull();
    expect(frame.getAttribute('src')).toBe('https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ');
    expect(frame.getAttribute('src')).not.toMatch(/autoplay/);
    expect(frame.getAttribute('title')).toBe('Vídeo de YouTube');
    expect(container.querySelectorAll('p')).toHaveLength(2);
  });

  it('youtubeInsideSentenceStaysLink', () => {
    const { container } = render(<ForumMarkdown source={'Mira https://youtu.be/dQw4w9WgXcQ ahora'} />);
    expect(container.querySelector('iframe')).toBeNull();
    expect(container.textContent).toBe('Mira https://youtu.be/dQw4w9WgXcQ ahora');
  });

  it('nonYoutubeUrlLineStaysPlainText', () => {
    const { container } = render(<ForumMarkdown source={'https://example.com/video'} />);
    expect(container.querySelector('iframe')).toBeNull();
    expect(container.querySelector('a')).toBeNull();
    expect(container.textContent).toBe('https://example.com/video');
  });
});

describe('ForumMarkdown — ahorro de datos', () => {
  const YT = 'https://www.youtube.com/watch?v=dQw4w9WgXcQ';
  it('con el modo activo el vídeo de YouTube espera al clic', () => {
    const { container } = render(<DataSaverProvider initial={{ pref: 'on', active: true }}><ForumMarkdown source={YT} /></DataSaverProvider>);
    expect(container.querySelector('iframe')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Cargar vídeo' }));
    expect(container.querySelector('iframe')!.getAttribute('src')).toBe('https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ');
  });
  it('sin el modo el vídeo se incrusta de inmediato', () => {
    const { container } = render(<DataSaverProvider initial={{ pref: 'off', active: false }}><ForumMarkdown source={YT} /></DataSaverProvider>);
    expect(container.querySelector('iframe')).not.toBeNull();
    expect(screen.queryByRole('button', { name: 'Cargar vídeo' })).toBeNull();
  });
});
