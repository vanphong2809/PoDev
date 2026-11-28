# InterviewVault API (v0.1)

Base URL dev: `http://localhost:8080`. JSON, UTF-8. Thời gian ISO-8601 (UTC). Lỗi theo RFC 9457 `ProblemDetail`
(`{ "status": 400, "detail": "...", "fields": { "email": "..." } }`).

Giá trị enum dùng slug:

- `topic`: `java | design-pattern | solid-clean | system-design | security | kafka | redis | database | elasticsearch | aws`
- `level`: `basic | intermediate | advanced | expert`
- `grade`: `FORGOT | HARD | GOOD | EASY` (Quên / Mơ hồ / Nhớ / Thành thạo)
- `mastery`: `NEW | LEARNING | MASTERED`

## Xác thực

Access token JWT (15 phút) gửi qua `Authorization: Bearer <token>`. Refresh token xoay vòng mỗi lần dùng.

| Client | Refresh token nằm ở |
|---|---|
| Web | Cookie `iv_refresh` (HttpOnly, SameSite=Lax, path `/api/auth`) — body `refreshToken` = null. Fetch cần `credentials: "include"` |
| Mobile (header `X-Client-Type: mobile`) | Trong body `refreshToken`; gửi lại trong body khi `/auth/refresh` |

| Method & path | Body | Trả về |
|---|---|---|
| `POST /api/auth/register` | `{ email, password (8–72), displayName }` | `AuthResponse` (201) |
| `POST /api/auth/login` | `{ email, password }` | `AuthResponse` |
| `POST /api/auth/refresh` | `{ refreshToken? }` | `AuthResponse` |
| `POST /api/auth/logout` | `{ refreshToken? }` | 204 |
| `GET /api/me` | | `UserDto` |

`AuthResponse = { accessToken, tokenType: "Bearer", expiresIn (giây), refreshToken|null, user: { id, email, displayName, role } }`

## Nội dung (công khai; kèm Bearer để nhận `state` cá nhân)

| Endpoint | Ghi chú |
|---|---|
| `GET /api/topics` | `[{ slug, name, articleCount, questionCount, questionsByLevel, quizCount }]` |
| `GET /api/articles?topic&level&q&readTime&tag&sort&page&size` | `sort`: `level` (mặc định) \| `newest` \| `title` \| `readTime`. `readTime`: `short` (< 10 phút) \| `medium` (10–20) \| `long` (> 20), giá trị khác → 400. `tag`: khớp chính xác, không phân biệt hoa thường. `size` ≤ 100 |
| `GET /api/articles/tags?topic&limit` | Tag phổ biến (xuất hiện ≥ 2 bài), `[{ tag, count }]`, mặc định 12, tối đa 30; công khai |
| `GET /api/articles/{slug}` | `ArticleDetail`: `bodyMd` (Markdown + callout `:::tip|pitfall|interview`), `keyTakeaways`, `relatedQuestions`, `relatedArticles` |
| `GET /api/questions?topic&level&frequent&q&article(slug)&status&sort&page&size` | **Cần đăng nhập.** `status`: `NEW` (chưa ôn) \| `LEARNING` \| `MASTERED` (khoảng ôn ≥ 21 ngày), theo tiến độ của người gọi; giá trị khác → 400. `sort`: `frequent` (mặc định) \| `level` \| `title` \| `time` |
| `GET /api/questions/{id}` | `QuestionDetail`: `shortAnswer`, `detail` (Markdown), `code{language,text}\|null`, `followups`, `pitfalls`, `article{id,slug,title}\|null` |
| `GET /api/questions/{id}/position` | **Cần đăng nhập.** `{ position, total, nextId }`: vị trí câu trong chủ đề (sắp theo cấp độ rồi id), tổng số câu của chủ đề, id câu kế tiếp (null nếu là câu cuối). 404 nếu không có câu |
| `GET /api/quizzes?topic&level&type` | Công khai. Toàn bộ câu trắc nghiệm của chủ đề (`topic` bắt buộc; `type`: `single` \| `multiple`), sắp theo cấp độ rồi id: `[{ id, topic, subtopic, level, type, tags, question, code{language,text}\|null, options[4], answers[] (chỉ số 0–3), explanation, article{id,slug,title}\|null }]`. Client tự chấm |
| `GET /api/search?q=` | `{ articles[], questions[] }`, `q` ≥ 2 ký tự |

Phân trang: `{ items, page, size, totalItems, totalPages }`.

`state` (chỉ khi đăng nhập): bài viết `{ read, bookmarked }`; câu hỏi `{ mastery, dueAt, bookmarked }`.

## Ôn tập SRS

| Endpoint | Ghi chú |
|---|---|
| `GET /api/review/queue?topic&limit=20&newLimit=10` | `{ dueCount, newCount, cards: [{ kind: "DUE"\|"NEW", dueAt, question: QuestionDetail }] }` |
| `POST /api/review/{questionId}` `{ grade, durationSeconds? }` | `{ questionId, nextDueAt, intervalDays, mastery }` |

Lịch ôn: Quên → 10 phút; Mơ hồ ×1,2; Nhớ 1 → 3 → ×ease ngày; Thành thạo 3 → 7 → ×ease×1,3; trần 365 ngày. "Thành thạo" khi khoảng ôn ≥ 21 ngày.

## Mock interview

| Endpoint | Ghi chú |
|---|---|
| `POST /api/mock` `{ topic?, level?, frequentOnly?, count? (1–30, mặc định 10) }` | 201 `MockSessionView` (câu hỏi trộn ngẫu nhiên, kèm đáp án để tự chấm) |
| `GET /api/mock?limit=` | lịch sử `MockSessionSummary[]` |
| `GET /api/mock/{id}` | `MockSessionView` |
| `POST /api/mock/{id}/answers` `{ questionId, grade, durationSeconds? }` | `GradeResult` (cũng cập nhật lịch SRS) |
| `POST /api/mock/{id}/finish` | `MockResult { scorePercent, averageSeconds, byTopic[], weakQuestions[] }` (idempotent) |

Điểm = tổng grade (0..3) / (3 × số câu) × 100; câu bỏ qua tính 0.

## Cá nhân

| Endpoint | Ghi chú |
|---|---|
| `GET /api/me/progress?tz=Asia/Ho_Chi_Minh` | tổng quan, streak, 14 ngày gần nhất, theo chủ đề (cũng nhận header `X-Timezone`) |
| `GET /api/me/bookmarks` | `[{ type, id, title, topic, level, slug?, createdAt }]` |
| `PUT /api/me/bookmarks/{article\|question}/{id}` | 204 (idempotent). Với article dùng **id** (`art-...`) |
| `DELETE /api/me/bookmarks/{type}/{id}` | 204 |
| `POST /api/articles/{slug}/read` | 204 — đánh dấu đã đọc |
| `GET /api/topics/{slug}/hub` | Trang chủ đề (công khai, 404 nếu slug lạ): `{ slug, name, articleCount, totalReadMinutes, questionCount, quizCount, user, nextArticle, frequentQuestions }`. `user` = `{ articlesRead, progressPercent, mastered, dueToday }` và `frequentQuestions` (3 câu hay gặp chưa thành thạo) **chỉ có khi đăng nhập**; khách nhận `user: null`, `frequentQuestions: []`. `nextArticle`: bài đang đọc dở → bài chưa đọc cấp thấp nhất (khách: bài cấp thấp nhất), null nếu đã đọc hết |
| `GET /api/me/dashboard?tz=` | Dashboard: `{ streakDays, longestStreakDays, dailyGoalMinutes, todaySeconds, interviewDate, interviewDaysLeft, dueCount, newCount, queueSize, queueMinutes, queue[3 QuestionSummary], continueReading{article,percent}\|null, topics[{topic,name,articlesRead,articlesTotal}], weakness[{topic,name,levels[{level,recallPercent\|null,reviewed}]}] }`. `recallPercent` = % câu có lần chấm gần nhất ≥ "Nhớ" |
| `POST /api/me/study-time` | body `{ seconds: 1..120 }` (header `X-Timezone`) — cộng thời gian học thực tế hôm nay; 204 |
| `PUT /api/me/goals` | body `{ dailyGoalMinutes: 5..480, interviewDate?: "YYYY-MM-DD" }`; 204 |
| `PUT /api/articles/{slug}/progress` | body `{ percent: 0..100 }` — % đã đọc (chỉ tăng), dùng cho "Tiếp tục đọc"; 204 |

## Quản trị

Xem mục "Quản trị" và "Phân quyền theo chức năng" bên dưới. Tài khoản đăng ký bằng email trùng `ADMIN_EMAIL` có vai trò Super Admin.

| `POST /api/review/sessions` | **Cần đăng nhập.** body `{ topic? }`. Bắt đầu hoặc tiếp tục phiên ôn tập (cùng chủ đề, chưa xong, trong 6 giờ): `{ id, total, answered, forgot, hard, good, easy, cards[] }` với `cards` là các thẻ còn lại (tối đa 20, tối đa 10 câu mới). Không có thẻ nào → `id: null, total: 0` |
| `GET /api/review/{questionId}/preview` | **Cần đăng nhập.** `{ forgotSeconds, hardSeconds, goodSeconds, easySeconds }`: khoảng ôn dự kiến (giây) nếu chấm từng mức ngay bây giờ, theo trạng thái SRS hiện tại |

## Bài thi trắc nghiệm tổng hợp (cần đăng nhập)

Nội dung: `content/exams/exam-01..10.yml` (sinh bằng `python3 content/tools/build_exams.py` từ `content/exam_src/`), nạp khi khởi động vào bảng `exam`, `exam_question`. Kết quả lưu ở `exam_attempt`.

| Endpoint | Ghi chú |
|---|---|
| `GET /api/exams` | Danh sách đề kèm thành tích: `{ id, title, description, questionCount, attempts, bestCorrect, passedBefore, inProgressAttemptId }` |
| `POST /api/exams/{examId}/attempts` | Bắt đầu (hoặc tiếp tục lượt đang làm dở): câu hỏi **không kèm đáp án đúng**, không lộ câu nền tảng; kèm `passMark` (46) và `answers` đã lưu |
| `GET /api/exam-attempts/{id}` | Lấy lại lượt đang làm (409 nếu đã nộp) |
| `PUT /api/exam-attempts/{id}/answers` | Lưu tạm `{ answers: { questionId: [chỉ số] } }`; 204 |
| `POST /api/exam-attempts/{id}/submit` | Nộp và chấm: `{ correct, total, passed, failedMustKnow, mustKnowTotal, mustKnowWrong, durationSeconds, review[] }` (review có đáp án đúng và giải thích) |
| `GET /api/exam-attempts/{id}/result` | Xem lại kết quả đã nộp |
| `GET /api/exam-attempts?limit=` | Lịch sử các lần nộp bài |

Luật chấm (`ExamGrader`): câu chọn nhiều đúng khi chọn đủ và đúng tập đáp án; bỏ trống là sai; **đạt** khi đúng ≥ 46/50 ("trên 45") **và** đúng cả 5 câu `must_know`.

## Ôn tập với AI (bắt buộc đăng nhập)

AI tự soạn câu hỏi tự luận ngẫu nhiên (mọi chủ đề), chấm, gợi ý tối đa 2 lần rồi đưa đáp án. Hiện chỉ dùng Gemini: model chính Gemini 4 Hydrogen, dự phòng Gemini 3.5 Flash-Lite (`TUTOR_AI_PROVIDERS=gemini`); có thể bật OpenAI làm model chính kèm Gemini dự phòng bằng `TUTOR_AI_PROVIDERS=openai,gemini`. Kế hoạch: `docs/AI_TUTOR_PLAN.md`. Mọi endpoint trả `SessionView` trừ khi ghi khác.

| Endpoint | Mô tả |
|---|---|
| `POST /api/tutor/sessions` | 201 — tạo buổi ôn và hỏi câu đầu tiên |
| `GET /api/tutor/sessions?limit=` | Danh sách buổi gần đây `[{id,status,startedAt,endedAt,questionCount,passedCount}]` |
| `GET /api/tutor/sessions/{id}` | Trạng thái buổi và toàn bộ hội thoại |
| `POST /api/tutor/sessions/{id}/answer` | body `{ text (≤4000), inputMode: TEXT\|VOICE }` — AI chấm; đạt → câu mới, chưa đạt → gợi ý / đáp án |
| `POST /api/tutor/sessions/{id}/dont-know` | "Tôi không biết" (không gọi AI) |
| `POST /api/tutor/sessions/{id}/skip` | Bỏ qua câu đang hỏi |
| `POST /api/tutor/sessions/{id}/next` | Hỏi câu tiếp khi lần sinh câu trước bị lỗi (`waitingNextQuestion=true`) |
| `POST /api/tutor/sessions/{id}/end` | Kết thúc buổi (tổng kết trong `SessionView`) |
| `POST /api/tutor/questions/{id}/report` | body `{ reason }` — báo câu hỏi/đáp án sai; 204 |
| `GET /api/tutor/quota` | `{ used, limit, remaining }` — lượt gọi AI hôm nay (giờ Việt Nam) |

`SessionView`: `{ id, status, questionCount, passedCount, passedFirstTry, passedWithHint, revealed, skipped, currentQuestionId, waitingNextQuestion, questions[], topics[{topic,topicName,asked,passed}], quota }`. Mỗi câu: `{ id, seq, topic, level, angle, question, status: ASKED|HINT1|HINT2|DONE, outcome: PASSED|PASSED_WITH_HINT|REVEALED|SKIPPED|null, hintsShown[], answers[{attemptNo,text,inputMode,verdict,score,covered,missing,misconceptions,feedback,passed}], reference }`. `reference` (đáp án mẫu) **chỉ có khi câu đã kết thúc**.

Lỗi: 401 khách; 404 buổi của người khác; 409 buổi đã kết thúc / đang xử lý yêu cầu trước; 429 hết lượt AI trong ngày; 503 AI chưa cấu hình khoá hoặc model lỗi/quá tải sau 3 lần thử.

## Phân quyền theo chức năng

Mỗi endpoint cần một mã chức năng trong ma trận phân quyền (`docs/AUTH_ACCESS.md`). Thiếu quyền: khách nhận 401, người đã đăng nhập nhận 403.
Riêng `GET /api/questions/{id}`: thiếu `questions.answer` thì vẫn trả 200 nhưng `shortAnswer`, `detail`, `code` là `null`, `followups`, `pitfalls` rỗng.

| Endpoint | Quyền | Mô tả |
|---|---|---|
| `GET /api/permissions` | Ai cũng gọi được (khách: vai trò Khách) | `{ role, roleName, signedIn, permissions[], groups[] }`; `groups` là danh mục nhóm (mục menu) kèm chức năng, để web dựng menu |
| `GET /api/admin/permission-matrix` | `admin.roles.view` | `{ groups[], roles[] }`; mỗi vai trò `{ code, name, description, system, editable, version, userCount, permissions[] }` |
| `GET /api/admin/roles` | `admin.users.view` hoặc `admin.roles.view` | Danh sách vai trò (cho bộ lọc, ô đổi vai trò) |
| `PUT /api/admin/roles/{code}/permissions` | `admin.roles.manage` | body `{ version, add[], remove[] }`; 409 nếu `version` cũ; 400 nếu sửa Super Admin hoặc cấp cho Khách quyền cần đăng nhập; 403 nếu cấp/thu quyền mình không có |
| `POST /api/admin/roles` | `admin.roles.manage` | body `{ name, description?, copyFrom? }`; mã vai trò tự sinh từ tên; 201 |
| `PATCH /api/admin/roles/{code}` | `admin.roles.manage` | body `{ version, name, description? }`; vai trò hệ thống không đổi tên được |
| `DELETE /api/admin/roles/{code}` | `admin.roles.manage` | 204; 400 vai trò hệ thống; 409 còn người dùng |

## Quản trị

Quy tắc ai được thao tác với ai: `docs/AUTH_ACCESS.md`. Mọi thao tác thay đổi được ghi nhật ký.

| Endpoint | Quyền | Mô tả |
|---|---|---|
| `GET /api/admin/stats` | `admin.overview` | Người dùng theo vai trò, bị khoá, đăng ký mới 7 ngày, đăng nhập hôm nay/7 ngày, lượt AI hôm nay/7 ngày, token AI hôm nay, buổi ôn AI hôm nay, bài thi đã nộp 7 ngày, báo cáo chờ xử lý |
| `GET /api/admin/users?q=&role=&locked=&page=&size=` | `admin.users.view` | Trang người dùng; mỗi dòng có `role`, `roleName`, `canManage`, `canChangeRole` theo người đang xem, `aiUsedToday` |
| `POST /api/admin/users/{id}/lock` | `admin.users.lock` | body `{ reason }`: khoá, thu hồi phiên |
| `POST /api/admin/users/{id}/unlock` | `admin.users.lock` | Mở khoá |
| `POST /api/admin/users/{id}/reset-ai-quota` | `admin.users.quota` | Đặt lại lượt AI trong ngày |
| `PUT /api/admin/users/{id}/role` | `admin.users.role` | body `{ role: <mã vai trò> }` (không nhận `GUEST`); thu hồi phiên của người đó |
| `GET /api/admin/content` | `admin.overview` | Số bài viết/câu hỏi/trắc nghiệm/bài thi và lần nạp gần nhất |
| `POST /api/admin/content/reload` | `admin.content.reload` | Nạp lại nội dung và bài thi từ `content/` |
| `GET /api/admin/tutor-reports?status=OPEN\|RESOLVED\|DISMISSED\|ALL` | `admin.reports.resolve` | Báo cáo câu hỏi AI sai kèm câu hỏi và đáp án mẫu |
| `POST /api/admin/tutor-reports/{id}/resolve` | `admin.reports.resolve` | body `{ status: RESOLVED\|DISMISSED, note }`; 204 |
| `GET /api/admin/settings/ai` | `admin.ai.view` | `{ enabled, dailyLimit, providers, primaryModel, editable }` |
| `PUT /api/admin/settings/ai` | `admin.ai.edit` | body `{ enabled, dailyLimit: 0..10000 }` |
| `GET /api/admin/audit?page=` | `admin.audit.own` (của mình) hoặc `admin.audit.all` (tất cả) | Nhật ký thao tác quản trị |

## Hoạt động của một người dùng (docs/USER_ACTIVITY_PLAN.md)

Chỉ đọc, không ghi Nhật ký quản trị. Không ai xem được hoạt động của Super Admin; người không phải Super Admin chỉ xem được tài khoản không có quyền nhạy cảm nào mà mình không có (403). Số liệu tính theo giờ Việt Nam.

| Endpoint | Quyền | Mô tả |
|---|---|---|
| `GET /api/admin/users/{id}` | `admin.users.view` | `{ user: <dòng người dùng>, dailyGoalMinutes, interviewDate, canViewActivity }` |
| `GET /api/admin/users/{id}/overview` | `admin.users.activity` | `{ dashboard, progress, last14Days: [{ date, studySeconds, reviews }], lastExam, lastMock }`; `dashboard`, `progress` giống `/me/dashboard`, `/me/progress` của người đó |
| `GET /api/admin/users/{id}/activity?type=&page=&size=` | `admin.users.activity` | Trang `{ type, at, title, result }`, mới nhất trước, 90 ngày. `type`: `REVIEW\|ARTICLE\|EXAM\|MOCK\|TUTOR\|QUIZ\|LOGIN`, bỏ trống = tất cả; loại khác → 400 |
| `POST /api/quizzes/attempts` | `quiz.take`, **cần đăng nhập** | body `{ topic, level?, total: 1..200, correct: 0..total, durationSeconds? }`; lưu kết quả trắc nghiệm; 204 |

Đăng nhập (`/api/auth/login`, `/api/auth/register`) ghi một dòng lịch sử đăng nhập (web/mobile, trình duyệt, không lưu IP, giữ 90 ngày); gia hạn phiên bằng `/api/auth/refresh` thì không ghi.

Lỗi: 403 thiếu quyền hoặc thao tác trên chính mình; 409 khoá Super Admin cuối cùng / tài khoản đã khoá. Đăng nhập tài khoản bị khoá: 403.
