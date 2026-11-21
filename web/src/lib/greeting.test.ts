import { describe, expect, it } from 'vitest';
import { callName, greeting, initials } from './greeting';

describe('greeting', () => {
  it('chọn lời chào theo giờ', () => {
    expect(greeting(6)).toBe('Chào buổi sáng');
    expect(greeting(12)).toBe('Chào buổi trưa');
    expect(greeting(15)).toBe('Chào buổi chiều');
    expect(greeting(21)).toBe('Chào buổi tối');
  });
  it('lấy từ cuối làm tên gọi', () => {
    expect(callName('Nguyễn Văn Nam')).toBe('Nam');
    expect(callName('  Nam ')).toBe('Nam');
  });
  it('tạo chữ viết tắt cho avatar', () => {
    expect(initials('Nguyễn Văn Nam')).toBe('NN');
    expect(initials('Test')).toBe('TE');
    expect(initials('  ')).toBe('?');
  });
});
