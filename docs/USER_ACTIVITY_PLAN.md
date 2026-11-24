# Kế hoạch: xem hoạt động học của từng người dùng (khu Quản trị)

Trạng thái: **đã chốt Q1–Q5 và đã code (2026-11-24).** Migration `V10__login_quiz_history.sql`; API ở `docs/API.md` mục "Hoạt động của một người dùng".

**Quyết định:** chỉ Super Admin xem mặc định (Q1); Admin không xem được Super Admin, xem được Admin khác theo quy tắc đang có (Q2); **không** ghi Nhật ký khi xem (Q3); nhật ký 90 ngày, phân trang (Q4); **làm luôn** lịch sử đăng nhập và lưu kết quả trắc nghiệm (Q5, mục 4.1 và 4.2).
Thiết kế (Subframe, canvas "Web – Quản trị"): trang `Web/Admin/Người dùng/Hoạt động`.

## 1. Mục tiêu

Người quản trị chọn một người dùng rồi xem **đúng những số liệu người đó thấy ở trang chủ của họ**, cộng thêm một **nhật ký hoạt động học** theo thời gian. Mục đích: hỗ trợ người học, phát hiện tài khoản bỏ dở hoặc dùng AI bất thường.

Chỉ xem: không làm thay người dùng và không đổi dữ liệu học của họ. Các nút Đổi vai trò, Đặt lại lượt AI, Khoá dùng lại chức năng đang có, theo đúng quyền trong ma trận.

## 2. Mở từ đâu

- Tab **Người dùng**: bấm vào tên một người (hoặc nút "Xem hoạt động" trên dòng) → trang `/admin/users/{id}`.
- Thanh breadcrumb "Người dùng / Tên" để quay lại danh sách; giữ nguyên bộ lọc và trang đang xem.

## 3. Nội dung màn hình và nguồn dữ liệu

Tất cả là dữ liệu thật, không có phần nào phải mock.

| Khối | Hiện gì | Lấy từ |
|---|---|---|
| Đầu trang | Tên, email, vai trò, trạng thái, ngày đăng ký, lần đăng nhập gần nhất, ngày phỏng vấn | `app_user`, `login_event` (mới) |
| Chuỗi ngày học | Hiện tại và dài nhất | `ProgressService` (đang dùng cho trang Tiến độ) |
| Học hôm nay | Phút đã học / mục tiêu ngày | `study_time`, `app_user.daily_goal_minutes` |
| Thẻ đến hạn | Số thẻ đến hạn, hàng đợi ôn hôm nay | `DashboardService` (đang dùng cho trang chủ) |
| Câu hỏi đã nắm chắc | Đã nắm / tổng, đang học, số bài viết đã đọc | `ProgressService` |
| Hoạt động 14 ngày | Cột phút học mỗi ngày; dòng dưới ghi số thẻ đã ôn hôm nay | `study_time` + `review_log` |
| Đang đọc dở | Bài, % đã đọc; phỏng vấn thử và bài thi gần nhất | `DashboardService.continueReading`, `mock_session`, `exam_attempt` |
| Tiến độ theo chủ đề | Đã nắm / tổng câu, số thẻ đến hạn theo chủ đề | `ProgressService.byTopic` |
| Nhật ký hoạt động học | Dòng thời gian 90 ngày gần nhất, lọc theo loại, phân trang | Bảng ở mục 4 |

**Múi giờ:** "hôm nay" và các cột ngày tính theo **giờ Việt Nam** (`Asia/Ho_Chi_Minh`), giống thống kê khu Quản trị. Hệ thống chưa lưu múi giờ riêng của từng người, nên số liệu có thể lệch một chút với trang chủ của người dùng ở nước ngoài.

## 4. Nhật ký hoạt động học

Mỗi dòng là một **phiên**, không phải từng thao tác lẻ (một buổi ôn 31 thẻ là một dòng).

| Loại | Nguồn | Nội dung | Kết quả |
|---|---|---|---|
| Ôn thẻ | `review_session` (theo `started_at`) | Chủ đề, số thẻ, thời lượng | Số thẻ Quên / Mơ hồ / Nhớ / Thành thạo |
| Ôn thẻ lẻ | `review_log` không thuộc phiên nào, gom theo ngày | "Tự chấm N câu ở trang câu hỏi" | Như trên |
| Đọc bài | `article_read` (đọc xong), `article_progress` (đang đọc dở) | Tên bài | "Đã đọc xong" hoặc "Đọc tới x%" |
| Bài thi | `exam_attempt` đã nộp | Tên đề | Số câu đúng / tổng, thời gian làm, đạt/không |
| Phỏng vấn thử | `mock_session` đã xong | Chủ đề, số câu | Điểm %, thời lượng |
| Ôn với AI | `tutor_session` | Số câu | Số câu đạt, số lượt AI đã dùng |
| Trắc nghiệm | `quiz_attempt` (**mới**, mục 4.2) | Chủ đề, số câu | Đúng / tổng, %, thời gian làm |
| Đăng nhập | `login_event` (**mới**, mục 4.1) | Web hoặc mobile, trình duyệt và hệ điều hành | — |

**Vẫn chưa có:** từng lần mở một bài viết. Hệ thống chỉ lưu trạng thái mới nhất (đọc tới bao nhiêu %, đọc xong lúc nào); việc này không nằm trong Q5 nên giữ nguyên.

### 4.1 Lịch sử đăng nhập (mới)

- Bảng `login_event (id, user_id, at, client, user_agent)`. Ghi khi **đăng nhập bằng email + mật khẩu thành công**. Không ghi khi trình duyệt tự gia hạn phiên (refresh token), vì việc đó chạy ngầm và sẽ làm đầy bảng.
- `client`: `web` hoặc `mobile` (header `X-Client-Type`). `user_agent` cắt tối đa 300 ký tự; giao diện chỉ hiện tóm tắt kiểu "Chrome · macOS".
- **Không lưu địa chỉ IP**, để giữ ít dữ liệu cá nhân nhất có thể. Nếu sau này cần IP để điều tra bảo mật thì làm thành việc riêng.
- Giữ **90 ngày**: bản ghi cũ hơn bị xoá khi backend khởi động và khi chính người đó đăng nhập lại (dự án chưa bật lịch chạy định kỳ). `app_user.last_login_at` vẫn giữ như cũ.
- Lần đăng nhập thất bại không ghi vào bảng này.

### 4.2 Kết quả trắc nghiệm (mới)

- Bảng `quiz_attempt (id, user_id, topic, level, total, correct, duration_seconds, finished_at)`.
- API mới `POST /api/quizzes/attempts` (quyền `quiz.take`, **cần đăng nhập**). Trang Trắc nghiệm gọi một lần khi người học bấm xem kết quả. Khách vẫn làm trắc nghiệm như cũ nhưng không lưu kết quả.
- Backend kiểm tra số liệu hợp lệ (`0 ≤ correct ≤ total ≤ 200`, chủ đề có thật). Không lưu từng đáp án, vì chấm vẫn ở trình duyệt; điểm chỉ để theo dõi, không dùng để xếp hạng.
- "Điểm cao nhất" trên trang Trắc nghiệm vẫn lưu trong trình duyệt như hiện tại; không bắt buộc đổi.

## 5. Phân quyền

- Mã quyền mới **`admin.users.activity`** ("Xem hoạt động học của người dùng"), thuộc nhóm Quản trị hệ thống.
- Mặc định **chỉ Super Admin** có (Q1). Migration không cấp cho vai trò nào khác; muốn cho Admin xem thì bật trên tab Phân quyền.
- Xem được ai: theo quy tắc đang có ở `AdminPolicy`. Không ai xem được hoạt động của Super Admin, kể cả chính Super Admin qua trang này (họ xem trang chủ của mình). Xem được Admin khác nếu không thiếu quyền nhạy cảm nào của người đó (Q2).
- **Không** ghi Nhật ký quản trị khi mở trang (Q3).

## 6. Backend

| Endpoint | Quyền | Trả về |
|---|---|---|
| `GET /api/admin/users/{id}` | `admin.users.view` | Thông tin tài khoản (như một dòng ở danh sách, thêm ngày phỏng vấn, mục tiêu ngày) |
| `GET /api/admin/users/{id}/overview` | `admin.users.activity` | Số liệu như trang chủ + tiến độ + 14 ngày + đọc dở + bài thi/phỏng vấn thử gần nhất |
| `GET /api/admin/users/{id}/activity?type=&page=&size=` | `admin.users.activity` | Trang nhật ký hoạt động (mục 4), mới nhất trước, 90 ngày |

- Dùng lại `DashboardService` và `ProgressService` với `userId` của người được xem, không viết lại phép tính.
- Nhật ký ghép từ 8 nguồn (thêm `quiz_attempt`, `login_event`) bằng một câu SQL `UNION ALL` có `order by` + `limit/offset`. Tất cả các cột lọc theo `user_id` và thời gian đã có index; nếu chạy chậm thì thêm index sau khi đo.
- Thêm mã `admin.users.activity` vào `Permission` (không cần seed vì chỉ Super Admin có). `PermissionCatalogTest` sẽ bắt nếu thiếu.
- Migration V10: bảng `login_event`, `quiz_attempt` kèm index `(user_id, at desc)` và `(user_id, finished_at desc)`.
- `AuthService.login`/`register` ghi `login_event`; bản ghi quá 90 ngày bị xoá lúc khởi động và lúc người đó đăng nhập lại.
- `POST /api/quizzes/attempts` (`quiz.take`, cần đăng nhập) như mục 4.2.

## 7. Web

- Route `/admin/users/:id`, bọc `RequirePermission perm="admin.users.activity"`.
- Ở tab Người dùng, tên người dùng thành liên kết (chỉ khi có quyền).
- Trang mới làm theo thiết kế Subframe: đầu trang, 4 ô số liệu, biểu đồ 14 ngày, đang đọc dở, tiến độ theo chủ đề, nhật ký có lọc và phân trang.
- Nút trên đầu trang hiện theo quyền giống từng dòng ở danh sách (`canManage`, `canChangeRole`).

## 8. Các bước

| Bước | Nội dung | Kiểm tra |
|---|---|---|
| 1 | V10 (`login_event`, `quiz_attempt`); ghi đăng nhập; API lưu kết quả trắc nghiệm; trang Trắc nghiệm gửi kết quả | Đăng nhập tạo 1 bản ghi, refresh không tạo; trắc nghiệm của khách không lưu, của người đăng nhập lưu đúng số liệu |
| 2 | Mã quyền `admin.users.activity`; 3 endpoint xem hoạt động | Test quyền (401/403, Admin mặc định bị 403), test ghép nhật ký đúng thứ tự, test chặn xem Super Admin |
| 3 | Web: liên kết ở danh sách, trang chi tiết theo thiết kế | So với Subframe ở 1440px; thử trên dữ liệu local |
| 4 | Cập nhật `AUTH_ACCESS.md`, `API.md`; deploy (sao lưu database trước) | Kiểm tra trên server |

## 9. Câu trả lời đã chốt

| | Câu hỏi | Trả lời |
|---|---|---|
| Q1 | Ai mặc định được xem? | **Chỉ Super Admin** |
| Q2 | Admin xem Super Admin / Admin khác? | Không / Có, theo quy tắc đang có |
| Q3 | Ghi Nhật ký khi xem? | **Không** |
| Q4 | Nhật ký hoạt động lấy bao lâu? | 90 ngày, phân trang |
| Q5 | Lịch sử đăng nhập, lưu kết quả trắc nghiệm? | **Làm luôn** (mục 4.1, 4.2) |
