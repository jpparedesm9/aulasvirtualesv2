import { renderHook, act } from '@testing-library/react';
import { clearUploads, hasActiveUploads, startVideoUpload, uploadForItem, useItemUpload, useUploadTaskState } from './video-uploads';

const { fakeTask } = vi.hoisted(() => ({
  fakeTask: () => {
    const listeners = new Set<(t: unknown) => void>();
    const t: Record<string, any> = {
      id: `t-${Math.random()}`, itemId: null, file: new File(['x'], 'a.mp4'), kind: 'video', state: 'queued', progress: 0, error: undefined,
      pause() {}, resume() {}, retry() {}, cancel() { t.emit({ state: 'canceled' }); },
      subscribe(l: (x: unknown) => void) { listeners.add(l); return () => listeners.delete(l); },
      emit(p: Record<string, unknown>) { Object.assign(t, p); listeners.forEach((l) => l(t)); },
    };
    return t;
  },
}));
vi.mock('./upload-task', () => ({ createVideoUploadTask: vi.fn(() => fakeTask()) }));

const args = { courseId: 'c1', sectionId: 's1', file: new File(['x'], 'a.mp4') };
const unload = () => { const e = new Event('beforeunload', { cancelable: true }); window.dispatchEvent(e); return e.defaultPrevented; };

describe('video uploads registry', () => {
  it('tracks uploads by item and guards the tab only while they run', () => {
    const task = startVideoUpload(args) as unknown as Record<string, any>;
    expect(hasActiveUploads()).toBe(true);
    task.emit({ itemId: 'i1', state: 'uploading' });
    expect(uploadForItem('i1')).toBe(task);
    expect(unload()).toBe(true);
    task.emit({ state: 'done' });
    expect(uploadForItem('i1')).toBeUndefined();
    expect(hasActiveUploads()).toBe(false);
    expect(unload()).toBe(false);
  });

  it('keeps failed uploads so the row can offer a retry, and re-renders on every change', () => {
    const task = startVideoUpload(args) as unknown as Record<string, any>;
    act(() => task.emit({ itemId: 'i2', state: 'uploading', progress: 0.25 }));
    const { result } = renderHook(() => useUploadTaskState(useItemUpload('i2')));
    expect(result.current).toEqual({ state: 'uploading', progress: 0.25, error: undefined });
    act(() => task.emit({ state: 'failed', error: 'UPLOAD_FAILED' }));
    expect(result.current).toEqual({ state: 'failed', progress: 0.25, error: 'UPLOAD_FAILED' });
    expect(uploadForItem('i2')).toBe(task);
    act(() => task.cancel());
    expect(uploadForItem('i2')).toBeUndefined();
  });

  it('drops failed uploads that never got an item, since no row could show them', () => {
    const task = startVideoUpload(args) as unknown as Record<string, any>;
    expect(hasActiveUploads()).toBe(true);
    task.emit({ state: 'failed', error: 'MEDIA_NOT_CONFIGURED' });
    expect(hasActiveUploads()).toBe(false);
    task.emit({ itemId: 'i9' });
    expect(uploadForItem('i9')).toBeUndefined();
  });

  it('clearUploads cancels everything not terminal (also processing, which only stops polling), empties the registry and removes the unload guard', () => {
    const running = startVideoUpload(args) as unknown as Record<string, any>;
    running.emit({ itemId: 'a', state: 'uploading' });
    const cancel = vi.spyOn(running, 'cancel');
    const processing = startVideoUpload(args) as unknown as Record<string, any>;
    processing.emit({ itemId: 'b', state: 'processing' });
    const cancelProcessing = vi.spyOn(processing, 'cancel');
    expect(unload()).toBe(true);
    clearUploads();
    expect(cancel).toHaveBeenCalled();
    expect(cancelProcessing).toHaveBeenCalled();
    expect(uploadForItem('a')).toBeUndefined();
    expect(uploadForItem('b')).toBeUndefined();
    expect(unload()).toBe(false);
  });
});
