import { describe, expect, it } from 'vitest';
import { bunnyListenMessages, parseBunnyMessage, parseYouTubeMessage, youtubeEmbedUrl, youtubeListenMessage } from './iframe-protocols';

describe('YouTube', () => {
  it('añade enablejsapi sin romper la URL', () => {
    expect(youtubeEmbedUrl('https://www.youtube-nocookie.com/embed/abc')).toBe('https://www.youtube-nocookie.com/embed/abc?enablejsapi=1');
    expect(youtubeEmbedUrl('https://www.youtube-nocookie.com/embed/abc?start=5')).toContain('enablejsapi=1');
  });
  it('pide eventos con el mensaje listening', () => {
    expect(JSON.parse(youtubeListenMessage())).toMatchObject({ event: 'listening' });
  });
  it('convierte infoDelivery y onStateChange', () => {
    const o = 'https://www.youtube-nocookie.com';
    expect(parseYouTubeMessage(JSON.stringify({ event: 'infoDelivery', info: { currentTime: 12.4, duration: 200, playerState: 1 } }), o))
      .toEqual({ type: 'tick', time: 12.4, duration: 200 });
    expect(parseYouTubeMessage(JSON.stringify({ event: 'onStateChange', info: 2 }), o)).toEqual({ type: 'stop' });
    expect(parseYouTubeMessage(JSON.stringify({ event: 'onStateChange', info: 0 }), o)).toEqual({ type: 'stop' });
  });
  it('acepta infoDelivery sin playerState pero rechaza un estado explícito distinto de 1', () => {
    const o = 'https://www.youtube-nocookie.com';
    expect(parseYouTubeMessage(JSON.stringify({ event: 'infoDelivery', info: { currentTime: 4, duration: 50 } }), o))
      .toEqual({ type: 'tick', time: 4, duration: 50 });
    expect(parseYouTubeMessage(JSON.stringify({ event: 'infoDelivery', info: { currentTime: 4, playerState: 2 } }), o)).toBeNull();
    expect(parseYouTubeMessage(JSON.stringify({ event: 'infoDelivery', info: { duration: 50 } }), o)).toBeNull();
  });
  it('descarta mensajes de otro origen o malformados', () => {
    expect(parseYouTubeMessage('{"event":"infoDelivery","info":{"currentTime":1}}', 'https://evil.example')).toBeNull();
    expect(parseYouTubeMessage('no es json', 'https://www.youtube-nocookie.com')).toBeNull();
  });
});

describe('Bunny (player.js)', () => {
  it('se suscribe a timeupdate, pause y ended', () => {
    const msgs = bunnyListenMessages().map((m) => JSON.parse(m));
    expect(msgs.map((m) => m.value)).toEqual(['timeupdate', 'pause', 'ended']);
    expect(msgs.every((m) => m.context === 'player.js' && m.method === 'addEventListener')).toBe(true);
  });
  it('convierte los eventos', () => {
    expect(parseBunnyMessage(JSON.stringify({ context: 'player.js', event: 'timeupdate', value: { seconds: 5, duration: 60 } }))).toEqual({ type: 'tick', time: 5, duration: 60 });
    expect(parseBunnyMessage(JSON.stringify({ context: 'player.js', event: 'pause' }))).toEqual({ type: 'stop' });
    expect(parseBunnyMessage(JSON.stringify({ context: 'otro', event: 'pause' }))).toBeNull();
  });
});
