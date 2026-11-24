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
import { P, type GroupCode } from './lib/permissions';
import ExamRun from './pages/ExamRun';
import ExamResultPage from './pages/ExamResult';
import Saved from './pages/Saved';
import Settings from './pages/Settings';
import AuthPage from './pages/Auth';
import Onboarding from './pages/Onboarding';
import NotFound, { Forbidden } from './pages/NotFound';

const Loading = () => <div className="grid place-items-center py-24 text-brand-600"><Spinner size={28} /></div>;

/** Trang cần đăng nhập (không gắn quyền cụ thể, ví dụ Thiết lập ban đầu). */
function RequireAuth({ children }: { children: ReactElement }) {
  const { user, loading } = useAuth();
  const loc = useLocation();
  if (loading) return <Loading />;
  if (!user) return <Navigate to="/login" replace state={{ from: loc.pathname + loc.search }} />;
  return children;
}

/**
 * Trang theo ma trận phân quyền: cần quyền `perm` hoặc ít nhất một quyền trong nhóm `group`.
 * Khách thiếu quyền → đăng nhập; đã đăng nhập mà thiếu quyền → 403. Backend vẫn kiểm tra lại mọi API.
 */
function RequirePermission({ perm, group, children }: { perm?: string; group?: GroupCode; children: ReactElement }) {
  const { user, loading, permsReady, can, canGroup } = useAuth();
  const loc = useLocation();
  if (loading || !permsReady) return <Loading />;
  const allowed = (perm ? can(perm) : true) && (group ? canGroup(group) : true);
  if (allowed) return children;
  if (!user) return <Navigate to="/login" replace state={{ from: loc.pathname + loc.search }} />;
  return <Forbidden />;
}

export default function App() {
  return (
    <Routes>
      <Route element={<Layout />}>
        <Route index element={<Dashboard />} />
        <Route path="topics/:slug" element={<RequirePermission perm={P.ARTICLES_READ}><TopicHub /></RequirePermission>} />
        <Route path="topics/:slug/quiz" element={<RequirePermission perm={P.QUIZ_TAKE}><Quiz /></RequirePermission>} />
        <Route path="quiz" element={<RequirePermission perm={P.QUIZ_TAKE}><QuizHub /></RequirePermission>} />
        <Route path="articles" element={<RequirePermission perm={P.ARTICLES_READ}><Articles /></RequirePermission>} />
        <Route path="articles/:slug" element={<RequirePermission perm={P.ARTICLES_READ}><ArticleDetail /></RequirePermission>} />
        <Route path="questions" element={<RequirePermission perm={P.QUESTIONS_VIEW}><Questions /></RequirePermission>} />
        <Route path="questions/:id" element={<RequirePermission perm={P.QUESTIONS_VIEW}><QuestionDetail /></RequirePermission>} />
        <Route path="review" element={<RequirePermission perm={P.REVIEW_RUN}><Review /></RequirePermission>} />
        <Route path="mock" element={<RequirePermission perm={P.MOCK_RUN}><MockSetup /></RequirePermission>} />
        <Route path="mock/:id" element={<RequirePermission perm={P.MOCK_RUN}><MockRun /></RequirePermission>} />
        <Route path="mock/:id/result" element={<RequirePermission perm={P.MOCK_RUN}><MockResultPage /></RequirePermission>} />
        <Route path="exams" element={<RequirePermission perm={P.EXAMS_VIEW}><Exams /></RequirePermission>} />
        <Route path="tutor" element={<RequirePermission perm={P.TUTOR_CHAT}><TutorHome /></RequirePermission>} />
        <Route path="tutor/:id" element={<RequirePermission perm={P.TUTOR_CHAT}><TutorChat /></RequirePermission>} />
        <Route path="admin" element={<RequirePermission group="ADMIN"><Admin /></RequirePermission>} />
        <Route path="admin/:tab" element={<RequirePermission group="ADMIN"><Admin /></RequirePermission>} />
        <Route path="admin/users/:id" element={<RequirePermission perm={P.ADMIN_USERS_ACTIVITY}><Admin /></RequirePermission>} />
        <Route path="exams/attempts/:id" element={<RequirePermission perm={P.EXAMS_TAKE}><ExamRun /></RequirePermission>} />
        <Route path="exams/attempts/:id/result" element={<RequirePermission perm={P.EXAMS_VIEW}><ExamResultPage /></RequirePermission>} />
        <Route path="progress" element={<RequirePermission perm={P.PROGRESS_VIEW}><Progress /></RequirePermission>} />
        <Route path="saved" element={<RequirePermission perm={P.SAVED_VIEW}><Saved /></RequirePermission>} />
        <Route path="settings" element={<Settings />} />
        <Route path="onboarding" element={<RequireAuth><Onboarding /></RequireAuth>} />
        <Route path="login" element={<AuthPage mode="login" />} />
        <Route path="register" element={<AuthPage mode="register" />} />
        <Route path="*" element={<NotFound />} />
      </Route>
    </Routes>
  );
}
