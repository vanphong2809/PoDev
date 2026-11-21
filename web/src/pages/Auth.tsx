import { useState, type FormEvent } from 'react';
import { Link, Navigate, useLocation } from 'react-router-dom';
import { ApiError } from '../api/client';
import { useAuth } from '../auth/AuthContext';
import { Button, Card } from '../components/ui';

const inputCls = 'h-11 w-full rounded-md border border-neutral-border bg-surface-card px-3 text-body text-default-font placeholder:text-tertiary-font';

export default function AuthPage({ mode }: { mode: 'login' | 'register' }) {
  const { user, login, register } = useAuth();
  const loc = useLocation();
  const from = (loc.state as { from?: string } | null)?.from ?? '/';
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [name, setName] = useState('');
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState<string | null>(null);
  const [fields, setFields] = useState<Record<string, string>>({});

  if (user) return <Navigate to={mode === 'register' ? '/onboarding' : from} replace />;
  const isLogin = mode === 'login';

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true); setErr(null); setFields({});
    try {
      if (isLogin) await login(email.trim(), password); else await register(email.trim(), password, name.trim());
    } catch (x) {
      if (x instanceof ApiError) { setErr(x.message); setFields(x.fields ?? {}); } else setErr('Không kết nối được máy chủ.');
    } finally { setBusy(false); }
  };

  return (
    <div className="mx-auto flex min-h-[70vh] max-w-md flex-col justify-center">
      <Card className="p-7">
        <h1 className="mb-1 text-header text-default-font">{isLogin ? 'Đăng nhập' : 'Tạo tài khoản'}</h1>
        <p className="mb-6 text-body text-subtext-color">{isLogin ? 'Tiếp tục việc ôn luyện của bạn.' : 'Lưu tiến độ, bài viết và lịch ôn tập.'}</p>
        <form onSubmit={submit} className="flex flex-col gap-4" noValidate>
          {!isLogin && (
            <label className="flex flex-col gap-1.5 text-body-bold text-default-font">Tên hiển thị
              <input className={inputCls} value={name} onChange={(e) => setName(e.target.value)} required maxLength={100} autoComplete="name" aria-invalid={!!fields.displayName} />
              {fields.displayName && <span className="text-caption font-normal text-error-600">{fields.displayName}</span>}
            </label>)}
          <label className="flex flex-col gap-1.5 text-body-bold text-default-font">Email
            <input className={inputCls} type="email" value={email} onChange={(e) => setEmail(e.target.value)} required autoComplete="email" aria-invalid={!!fields.email} />
            {fields.email && <span className="text-caption font-normal text-error-600">{fields.email}</span>}
          </label>
          <label className="flex flex-col gap-1.5 text-body-bold text-default-font">Mật khẩu
            <input className={inputCls} type="password" value={password} onChange={(e) => setPassword(e.target.value)} required minLength={isLogin ? undefined : 8} maxLength={72}
              autoComplete={isLogin ? 'current-password' : 'new-password'} aria-invalid={!!fields.password} />
            {!isLogin && <span className="text-caption font-normal text-tertiary-font">Từ 8 đến 72 ký tự.</span>}
            {fields.password && <span className="text-caption font-normal text-error-600">{fields.password}</span>}
          </label>
          {err && <div role="alert" className="rounded-md bg-error-50 px-3 py-2 text-body text-error-800">{err}</div>}
          <Button type="submit" variant="primary" size="lg" loading={busy}>{isLogin ? 'Đăng nhập' : 'Đăng ký'}</Button>
        </form>
        <p className="mt-5 text-center text-body text-subtext-color">
          {isLogin ? <>Chưa có tài khoản? <Link className="font-semibold text-brand-700 underline" to="/register">Đăng ký</Link></>
            : <>Đã có tài khoản? <Link className="font-semibold text-brand-700 underline" to="/login">Đăng nhập</Link></>}
        </p>
      </Card>
    </div>
  );
}
