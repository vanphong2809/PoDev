import { describe, expect, it } from 'vitest';
import { formatInterval, formatMinutes } from './labels';

describe('formatMinutes', () => {
  it('định dạng giờ và phút', () => {
    expect(formatMinutes(160)).toBe('2h 40p');
    expect(formatMinutes(45)).toBe('45p');
    expect(formatMinutes(120)).toBe('2h');
    expect(formatMinutes(0)).toBe('0p');
  });
});

describe('formatInterval', () => {
  it('đổi giây sang phút/giờ/ngày', () => {
    expect(formatInterval(600)).toBe('10 phút');
    expect(formatInterval(7200)).toBe('2 giờ');
    expect(formatInterval(86400)).toBe('1 ngày');
    expect(formatInterval(4 * 86400)).toBe('4 ngày');
    expect(formatInterval(10)).toBe('1 phút');
  });
});
