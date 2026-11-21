import { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import type { LevelSlug, TopicSlug } from '../api/types';
import { api } from '../api/client';
import { usePrefs, useTopicOptions } from '../lib/hooks';
import { LEVELS } from '../lib/labels';
import { Button, Card, ProgressBar, cx } from '../components/ui';

const GOALS = [15, 30, 45, 60];
const LEVEL_HINT: Record<LevelSlug, string> = {
  basic: 'Mới làm quen, cần nền tảng', intermediate: '2–4 năm kinh nghiệm', advanced: 'Senior, cần đào sâu', expert: 'Staff/Lead, thiết kế hệ thống lớn',
};

export default function Onboarding() {
  const nav = useNavigate();
  const [prefs, setPrefs] = usePrefs();
  const [step, setStep] = useState(0);
  const [level, setLevel] = useState<LevelSlug>(prefs.level);
  const [topics, setTopics] = useState<TopicSlug[]>(prefs.topics);
  const [goal, setGoal] = useState(30);
  const topicOptions = useTopicOptions();

  const finish = async () => {
    setPrefs({ onboarded: true, level, topics });
    try { await api.saveGoals(goal, null); } catch { /* chỉnh lại được trong Cài đặt */ }
    nav('/', { replace: true });
  };
  const toggle = (t: TopicSlug) => setTopics((cur) => cur.includes(t) ? cur.filter((x) => x !== t) : [...cur, t]);

  return (
    <div className="mx-auto max-w-2xl">
      <div className="mb-6"><div className="mb-2 text-caption text-tertiary-font">Bước {step + 1}/3</div><ProgressBar value={step + 1} max={3} label="Tiến độ thiết lập" /></div>
      <Card className="p-6">
        {step === 0 && <>
          <h1 className="mb-1 text-header text-default-font">Trình độ hiện tại của bạn?</h1>
          <p className="mb-5 text-body text-subtext-color">Dùng để gợi ý mức câu hỏi phù hợp. Có thể đổi sau trong Cài đặt.</p>
          <div className="grid gap-3 sm:grid-cols-2">{LEVELS.map((l) => (
            <button key={l.slug} onClick={() => setLevel(l.slug)} aria-pressed={level === l.slug}
              className={cx('rounded-lg border p-4 text-left', level === l.slug ? 'border-brand-600 bg-brand-50' : 'border-neutral-border hover:border-neutral-300')}>
              <div className="text-body-bold text-default-font">{l.name}</div><div className="text-caption text-subtext-color">{LEVEL_HINT[l.slug]}</div></button>))}</div>
        </>}
        {step === 1 && <>
          <h1 className="mb-1 text-header text-default-font">Chủ đề muốn ưu tiên</h1>
          <p className="mb-5 text-body text-subtext-color">Chọn một hoặc nhiều chủ đề (có thể bỏ trống).</p>
          <div className="grid gap-2 sm:grid-cols-2">{topicOptions.map((t) => (
            <button key={t.slug} onClick={() => toggle(t.slug)} aria-pressed={topics.includes(t.slug)}
              className={cx('rounded-lg border p-3 text-left', topics.includes(t.slug) ? 'border-brand-600 bg-brand-50' : 'border-neutral-border hover:border-neutral-300')}>
              <div className="text-body-bold text-default-font">{t.name}</div></button>))}</div>
        </>}
        {step === 2 && <>
          <h1 className="mb-1 text-header text-default-font">Mục tiêu mỗi ngày</h1>
          <p className="mb-5 text-body text-subtext-color">Số phút học mỗi ngày (đọc bài, ôn tập, trắc nghiệm). Đều đặn quan trọng hơn số lượng.</p>
          <div className="flex flex-wrap gap-2">{GOALS.map((g) => (
            <button key={g} onClick={() => setGoal(g)} aria-pressed={goal === g}
              className={cx('h-12 rounded-lg border px-5 text-body-bold', goal === g ? 'border-brand-600 bg-brand-50 text-brand-700' : 'border-neutral-border text-default-font')}>{g} phút</button>))}</div>
        </>}
        <div className="mt-8 flex justify-between">
          <Button variant="ghost" onClick={() => (step === 0 ? finish() : setStep(step - 1))}>{step === 0 ? 'Bỏ qua' : 'Quay lại'}</Button>
          {step < 2 ? <Button variant="primary" onClick={() => setStep(step + 1)}>Tiếp tục</Button> : <Button variant="primary" onClick={finish}>Hoàn tất</Button>}
        </div>
      </Card>
    </div>
  );
}
