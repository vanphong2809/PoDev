import { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { useQueryClient } from '@tanstack/react-query';
import { ApiError, api } from '../api/client';
import { Async, Button, Card, PageHeader } from '../components/ui';
import { useTutorQuota, useTutorSessions } from '../lib/hooks';

const fmt = (s: string) => new Date(s).toLocaleString('vi-VN', { dateStyle: 'short', timeStyle: 'short' });

/** Màn mở đầu Ôn tập với AI: luật chơi, hạn mức, nút bắt đầu và các buổi gần đây. */
export default function TutorHome() {
  const nav = useNavigate();
  const qc = useQueryClient();
  const sessions = useTutorSessions();
  const quota = useTutorQuota();
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState<string | null>(null);

  const start = async () => {
    setBusy(true); setErr(null);
    try {
      const s = await api.tutorStart();
      qc.setQueryData(['tutor-session', s.id], s);
      qc.invalidateQueries({ queryKey: ['tutor-sessions'] });
      nav(`/tutor/${s.id}`);
    } catch (e) {
      setErr(e instanceof ApiError ? e.message : 'Không bắt đầu được buổi ôn.');
      setBusy(false);
    }
  };

  const active = sessions.data?.find((s) => s.status === 'ACTIVE');

  return (
    <div className="mx-auto flex w-full max-w-3xl flex-col gap-6">
      <PageHeader title="Luyện tự luận với AI" subtitle="AI hỏi ngẫu nhiên câu tự luận ở mọi chủ đề, chấm câu trả lời và gợi ý khi bạn chưa trả lời được." />

      <Card className="flex flex-col gap-4 p-5">
        <ul className="list-disc space-y-1 pl-5 text-body text-default-font">
          <li>Mỗi câu hỏi do AI soạn mới, không lặp lại câu trong Bộ câu hỏi phỏng vấn. Chủ đề và độ khó được chọn ngẫu nhiên.</li>
          <li>Trả lời bằng chữ hoặc bấm <b>micro</b> để nói (trình duyệt Chrome/Edge), sửa lại rồi gửi.</li>
          <li>Chưa đạt: AI chỉ ra chỗ thiếu và gợi ý, tối đa 2 lần. Sau đó AI đưa đáp án rồi chuyển câu.</li>
          <li>Bấm <b>Tôi không biết</b> để nhận gợi ý ngay, <b>Bỏ qua</b> để sang câu khác, <b>Kết thúc</b> để xem tổng kết.</li>
        </ul>
        <div className="flex flex-wrap items-center gap-3">
          <Button variant="primary" loading={busy} onClick={start} disabled={quota.data?.remaining === 0}>
            {busy ? 'Đang tạo buổi ôn…' : 'Bắt đầu'}
          </Button>
          {active && <Link to={`/tutor/${active.id}`} className="text-body-bold text-brand-700 hover:underline">Tiếp tục buổi đang dở</Link>}
          {quota.data && (
            <span className="ml-auto text-caption text-subtext-color">
              Còn {quota.data.remaining}/{quota.data.limit} lượt AI hôm nay
            </span>
          )}
        </div>
        {quota.data?.remaining === 0 && <p className="text-caption text-warning-800">Bạn đã dùng hết lượt AI hôm nay. Hạn mức được làm mới lúc 0 giờ.</p>}
        {err && <div role="alert" className="rounded-md bg-error-50 px-3 py-2 text-body text-error-800">{err}</div>}
      </Card>

      <section aria-labelledby="tutor-hist">
        <h2 id="tutor-hist" className="mb-3 text-subheader text-default-font">Các buổi gần đây</h2>
        <Async q={sessions} rows={2} empty={(d) => d.length === 0 ? <p className="text-body text-tertiary-font">Bạn chưa có buổi ôn nào.</p> : null}>
          {(list) => (
            <div className="flex flex-col gap-2">
              {list.map((s) => (
                <Link key={s.id} to={`/tutor/${s.id}`}
                  className="flex flex-wrap items-center gap-3 rounded-lg border border-neutral-border bg-default-background px-4 py-3 hover:bg-subtle-background">
                  <span className="text-body-bold text-default-font">{fmt(s.startedAt)}</span>
                  <span className="text-body text-subtext-color">{s.questionCount} câu · đạt {s.passedCount}</span>
                  <span className={s.status === 'ACTIVE'
                    ? 'ml-auto rounded-md bg-brand-50 px-2 py-0.5 text-caption-bold text-brand-700'
                    : 'ml-auto rounded-md bg-neutral-100 px-2 py-0.5 text-caption-bold text-neutral-700'}>
                    {s.status === 'ACTIVE' ? 'Đang dở' : 'Đã kết thúc'}
                  </span>
                </Link>
              ))}
            </div>
          )}
        </Async>
      </section>
    </div>
  );
}
