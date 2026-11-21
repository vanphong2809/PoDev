import type { ReactElement } from 'react';
import { Navigate, Route, Routes, useLocation } from 'react-router-dom';
import { useAuth } from './auth/AuthContext';
import { Layout } from './components/Layout';
import { Spinner } from './components/ui';
import Dashboard from './pages/Dashboard';
import TopicHub from './pages/TopicHub';
import Quiz from './pages/Quiz';
import QuizHub from './pages/QuizHub';
import Articles from './pages/Articles';
import ArticleDetail from './pages/ArticleDetail';
import Questions from './pages/Questions';
import QuestionDetail from './pages/QuestionDetail';
import Review from './pages/Review';
import { MockResultPage, MockRun, MockSetup } from './pages/Mock';
import Progress from './pages/Progress';
import Exams from './pages/Exams';
import TutorHome from './pages/TutorHome';
import TutorChat from './pages/TutorChat';
import Admin from './pages/Admin';
import { isStaff } from './lib/roles';
import ExamRun from './pages/ExamRun';
import ExamResultPage from './pages/ExamResult';
import Saved from './pages/Saved';
import Settings from './pages/Settings';
import AuthPage from './pages/Auth';
import Onboarding from './pages/Onboarding';
import NotFound from './pages/NotFound';

/** Trang cần đăng nhập: chờ khôi phục phiên (cookie refresh) trước khi quyết định chuyển hướng. */
function RequireAuth({ children }: { children: ReactElement }) {
  const { user, loading } = useAuth();
  const loc = useLocation();
  if (loading) return <div className="grid place-items-center py-24 text-brand-600"><Spinner size={28} /></div>;
  if (!user) return <Navigate to="/login" replace state={{ from: loc.pathname + loc.search }} />;
  return children;
}

/** Khu Quản trị: chỉ Super Admin và Admin (backend kiểm tra lại mọi thao tác). */
function RequireStaff({ children }: { children: ReactElement }) {
  const { user, loading } = useAuth();
  const loc = useLocation();
  if (loading) return <div className="grid place-items-center py-24 text-brand-600"><Spinner size={28} /></div>;
  if (!user) return <Navigate to="/login" replace state={{ from: loc.pathname + loc.search }} />;
  if (!isStaff(user.role)) return <NotFound what="trang" />;
  return children;
}

export default function App() {
  return (
    <Routes>
      <Route element={<Layout />}>
        <Route index element={<Dashboard />} />
        <Route path="topics/:slug" element={<TopicHub />} />
        <Route path="topics/:slug/quiz" element={<Quiz />} />
        <Route path="quiz" element={<QuizHub />} />
        <Route path="articles" element={<Articles />} />
        <Route path="articles/:slug" element={<ArticleDetail />} />
        <Route path="questions" element={<RequireAuth><Questions /></RequireAuth>} />
        <Route path="questions/:id" element={<RequireAuth><QuestionDetail /></RequireAuth>} />
        <Route path="review" element={<RequireAuth><Review /></RequireAuth>} />
        <Route path="mock" element={<RequireAuth><MockSetup /></RequireAuth>} />
        <Route path="mock/:id" element={<RequireAuth><MockRun /></RequireAuth>} />
        <Route path="mock/:id/result" element={<RequireAuth><MockResultPage /></RequireAuth>} />
        <Route path="exams" element={<RequireAuth><Exams /></RequireAuth>} />
        <Route path="tutor" element={<RequireAuth><TutorHome /></RequireAuth>} />
        <Route path="tutor/:id" element={<RequireAuth><TutorChat /></RequireAuth>} />
        <Route path="admin" element={<RequireStaff><Admin /></RequireStaff>} />
        <Route path="admin/:tab" element={<RequireStaff><Admin /></RequireStaff>} />
        <Route path="exams/attempts/:id" element={<RequireAuth><ExamRun /></RequireAuth>} />
        <Route path="exams/attempts/:id/result" element={<RequireAuth><ExamResultPage /></RequireAuth>} />
        <Route path="progress" element={<RequireAuth><Progress /></RequireAuth>} />
        <Route path="saved" element={<RequireAuth><Saved /></RequireAuth>} />
        <Route path="settings" element={<Settings />} />
        <Route path="onboarding" element={<RequireAuth><Onboarding /></RequireAuth>} />
        <Route path="login" element={<AuthPage mode="login" />} />
        <Route path="register" element={<AuthPage mode="register" />} />
        <Route path="*" element={<NotFound />} />
      </Route>
    </Routes>
  );
}
