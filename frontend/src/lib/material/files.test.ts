import { canShowInline, classifyUrl, contentTypeOf, hostOf, isAllowedMaterialType, isVideoFile, titleFromFilename, youTubeId } from './files';

describe('material files', () => {
  it('infers the content type from the extension when the browser gives none', () => {
    expect(contentTypeOf({ name: 'guia.PDF', type: '' })).toBe('application/pdf');
    expect(contentTypeOf({ name: 'notas.md', type: 'application/octet-stream' })).toBe('text/markdown');
    expect(contentTypeOf({ name: 'x.docx', type: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document' }))
      .toBe('application/vnd.openxmlformats-officedocument.wordprocessingml.document');
    expect(contentTypeOf({ name: 'raro.xyz', type: '' })).toBe('');
  });

  it('accepts the same types as the backend and spots videos', () => {
    expect(isAllowedMaterialType('application/pdf')).toBe(true);
    expect(isAllowedMaterialType('text/plain; charset=utf-8')).toBe(true);
    expect(isAllowedMaterialType('text/html')).toBe(false);
    expect(isAllowedMaterialType('video/mp4')).toBe(false);
    expect(isVideoFile({ name: 'clase.MOV', type: '' })).toBe(true);
    expect(isVideoFile({ name: 'clase.bin', type: 'video/webm' })).toBe(true);
    expect(isVideoFile({ name: 'guia.pdf', type: 'application/pdf' })).toBe(false);
    expect(canShowInline('application/pdf')).toBe(true);
    expect(canShowInline('image/svg+xml')).toBe(false);
  });

  it('builds titles from file names', () => {
    expect(titleFromFilename('Guía_de-estudio.v2.pdf')).toBe('Guía de estudio.v2');
    expect(titleFromFilename('.pdf')).toBe('.pdf');
  });

  it('recognises YouTube links exactly like the backend', () => {
    expect(youTubeId('https://youtu.be/dQw4w9WgXcQ?si=1')).toBe('dQw4w9WgXcQ');
    expect(youTubeId('https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=3')).toBe('dQw4w9WgXcQ');
    expect(youTubeId('https://m.youtube.com/shorts/dQw4w9WgXcQ')).toBe('dQw4w9WgXcQ');
    expect(youTubeId('https://www.youtube.com.evil.com/watch?v=dQw4w9WgXcQ')).toBeNull();
    expect(youTubeId('https://youtube.com:8443/watch?v=dQw4w9WgXcQ')).toBeNull();
    expect(classifyUrl('https://youtu.be/dQw4w9WgXcQ')).toBe('youtube');
    expect(classifyUrl('https://example.org/libro')).toBe('link');
    expect(classifyUrl('javascript:alert(1)')).toBe('invalid');
    expect(classifyUrl('no es url')).toBe('invalid');
    expect(classifyUrl('https://example.org:8443/libro')).toBe('invalid');
    expect(classifyUrl(`https://example.org/${'a'.repeat(2048)}`)).toBe('invalid');
    expect(classifyUrl(`https://example.org/${'a'.repeat(2000)}`)).toBe('link');
    expect(classifyUrl(`https://youtu.be/dQw4w9WgXcQ?x=${'a'.repeat(2048)}`)).toBe('invalid');
    expect(hostOf('https://www.example.org/a')).toBe('www.example.org');
  });
});
