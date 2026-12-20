import { useEffect, useRef } from 'react';
import { useLocation } from 'react-router-dom';
import { useQueryClient } from '@tanstack/react-query';
import { api } from '../api/client';
import { useAuth } from '../auth/AuthContext';
import { P } from '../lib/permissions';

/** Trang tính là "đang học": đọc bài, câu hỏi, ôn tập, phỏng vấn thử, trắc nghiệm, đề thi, ôn tập với AI. */
const LEARNING = [/^\/articles\/[^/]+$/, /^\/questions\/[^/]+$/, /^\/review$/, /^\/mock\/[^/]+$/, /^\/topics\/[^/]+\/quiz$/, /^\/exams\/attempts\/[^/]+$/, /^\/tutor\/[^/]+$/];
const IDLE_MS = 60_000; // không thao tác quá 60 giây thì ngừng tính
const FLUSH_SECONDS = 30; // gửi lên máy chủ mỗi 30 giây học thực tế

/**
 * Đếm thời gian học thực tế: chỉ cộng giây khi tab đang hiển thị, đang ở trang học và vừa có thao tác
 * (chuột/bàn phím/cuộn) trong 60 giây gần nhất. Chỉ chạy khi đã đăng nhập.
 */
export function StudyTimeTracker() {
  const { user: signedIn, can } = useAuth();
  // Thời gian học thuộc chức năng "Đặt mục tiêu, ghi thời gian học" (dashboard.goal).
  const user = signedIn && can(P.DASHBOARD_GOAL) ? signedIn : null;
  const { pathname } = useLocation();
  const qc = useQueryClient();
  const learning = LEARNING.some((r) => r.test(pathname));
  const pending = useRef(0);
  const lastActive = useRef(Date.now());

  useEffect(() => {
    if (!user) return;
    const touch = () => { lastActive.current = Date.now(); };
    const events = ['mousemove', 'keydown', 'scroll', 'click', 'touchstart'] as const;
    events.forEach((e) => window.addEventListener(e, touch, { passive: true }));
    return () => events.forEach((e) => window.removeEventListener(e, touch));
  }, [user]);

  useEffect(() => {
    if (!user) return;
    const flush = () => {
      const s = Math.min(120, Math.floor(pending.current));
      if (s < 1) return;
      pending.current -= s;
      api.studyTime(s).then(() => {
        qc.invalidateQueries({ queryKey: ['dashboard'] });
        qc.invalidateQueries({ queryKey: ['progress'] });
      }).catch(() => { pending.current += s; });
    };
    const tick = setInterval(() => {
      if (learning && document.visibilityState === 'visible' && Date.now() - lastActive.current < IDLE_MS) {
        pending.current += 1;
        if (pending.current >= FLUSH_SECONDS) flush();
      }
    }, 1000);
    const onHide = () => { if (document.visibilityState === 'hidden') flush(); };
    document.addEventListener('visibilitychange', onHide);
    return () => { clearInterval(tick); document.removeEventListener('visibilitychange', onHide); flush(); };
  }, [user, learning, qc]);

  return null;
}
