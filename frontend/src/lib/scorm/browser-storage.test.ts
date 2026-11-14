import { clearAllScormStorage, clearAttemptScormStorage, pruneScormStorage, readScormCopies, SCORM_STORAGE_MAX_AGE_MS } from './browser-storage';

const NOW = Date.parse('2030-05-10T12:00:00Z');
const copy = (over: Record<string, unknown> = {}) => JSON.stringify({ courseId: 'c1', itemId: 'i1', seq: 3, changes: { 'cmi.suspend_data': 'x' }, terminate: false, at: NOW, ...over });

beforeEach(() => localStorage.clear());

describe('scorm browser storage', () => {
  it('pruneDropsCopiesOlderThan24HoursOrUnreadable', () => {
    localStorage.setItem('scorm:a1:s1', copy());
    localStorage.setItem('scorm:a1:s2', copy({ at: NOW - SCORM_STORAGE_MAX_AGE_MS - 1 }));
    localStorage.setItem('scorm:a2:s1', copy({ at: NOW - SCORM_STORAGE_MAX_AGE_MS + 1 }));
    localStorage.setItem('scorm:a3:s1', 'basura');
    localStorage.setItem('scorm:a4:s1', copy({ at: undefined }));
    localStorage.setItem('quiz:a1:1', JSON.stringify({ response: null, at: 0 }));
    pruneScormStorage(localStorage, NOW);
    expect(localStorage.getItem('scorm:a1:s1')).not.toBeNull();
    expect(localStorage.getItem('scorm:a2:s1')).not.toBeNull();
    expect(localStorage.getItem('scorm:a1:s2')).toBeNull();
    expect(localStorage.getItem('scorm:a3:s1')).toBeNull();
    expect(localStorage.getItem('scorm:a4:s1')).toBeNull();
    expect(localStorage.getItem('quiz:a1:1')).not.toBeNull();   // no es suya
  });

  it('clearAllRemovesEveryScormCopyAndNothingElse', () => {
    localStorage.setItem('scorm:a1:s1', copy());
    localStorage.setItem('scorm:a2:s9', copy());
    localStorage.setItem('nav-open', '{}');
    clearAllScormStorage(localStorage);
    expect(localStorage.getItem('scorm:a1:s1')).toBeNull();
    expect(localStorage.getItem('scorm:a2:s9')).toBeNull();
    expect(localStorage.getItem('nav-open')).toBe('{}');
  });

  it('clearAttemptRemovesOnlyThatAttempt', () => {
    localStorage.setItem('scorm:a1:s1', copy());
    localStorage.setItem('scorm:a1:s2', copy());
    localStorage.setItem('scorm:a10:s1', copy());
    clearAttemptScormStorage(localStorage, 'a1');
    expect(localStorage.getItem('scorm:a1:s1')).toBeNull();
    expect(localStorage.getItem('scorm:a1:s2')).toBeNull();
    expect(localStorage.getItem('scorm:a10:s1')).not.toBeNull();
  });

  it('readsTheFreshCopiesOfAnItem', () => {
    localStorage.setItem('scorm:a1:s1', copy());
    localStorage.setItem('scorm:a1:s2', copy({ itemId: 'otro' }));
    localStorage.setItem('scorm:a2:s1', copy({ at: NOW - SCORM_STORAGE_MAX_AGE_MS - 1 }));
    expect(readScormCopies(localStorage, NOW, (c) => c.courseId === 'c1' && c.itemId === 'i1')).toEqual([
      { attemptId: 'a1', scoId: 's1', copy: { courseId: 'c1', itemId: 'i1', seq: 3, changes: { 'cmi.suspend_data': 'x' }, terminate: false, at: NOW } },
    ]);
  });

  it('toleratesAMissingStorage', () => {
    expect(() => { pruneScormStorage(null, NOW); clearAllScormStorage(null); clearAttemptScormStorage(undefined, 'a1'); }).not.toThrow();
  });
});
