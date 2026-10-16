import { COVER_MAX_WIDTH, cropAt, initialCrop, outputSize } from './crop';
describe('cover crop', () => {
  it('takes the largest centred 3:1 rectangle', () => {
    expect(initialCrop(3000, 2000)).toEqual({ x: 0, y: 500, width: 3000, height: 1000 });
    expect(initialCrop(1200, 200)).toEqual({ x: 300, y: 0, width: 600, height: 200 });
  });
  it('zooms around a point and stays inside the image', () => {
    expect(cropAt(3000, 2000, 2, 1500, 1000)).toEqual({ x: 750, y: 750, width: 1500, height: 500 });
    expect(cropAt(3000, 2000, 2, 0, 0)).toEqual({ x: 0, y: 0, width: 1500, height: 500 });
    expect(cropAt(3000, 2000, 2, 3000, 2000)).toEqual({ x: 1500, y: 1500, width: 1500, height: 500 });
  });
  it('never upscales and caps the output width', () => {
    expect(outputSize({ x: 0, y: 0, width: 3000, height: 1000 })).toEqual({ width: COVER_MAX_WIDTH, height: 533 });
    expect(outputSize({ x: 0, y: 0, width: 600, height: 200 })).toEqual({ width: 600, height: 200 });
  });
});
