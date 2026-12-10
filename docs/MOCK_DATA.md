# Sổ theo dõi dữ liệu giả (mock)

Quy tắc: bất cứ chỗ nào dùng dữ liệu giả/cứng vì chưa có dữ liệu thật trong database thì **phải ghi vào đây**
theo từng màn hình và chức năng, để sau này thay bằng dữ liệu thật. Khi đã thay xong thì chuyển dòng sang mục "Đã thay bằng dữ liệu thật".

Trong code, chỗ mock đánh dấu bằng comment `// MOCK:` kèm tên mục ở đây để dễ tìm (`grep -rn "MOCK:" web/src backend/src mobile/src`).

## Đang mock

| Màn hình | Chức năng | Mock ở đâu (file) | Dữ liệu giả là gì | Cần dữ liệu thật từ | Trạng thái |
|---|---|---|---|---|---|
| Web/Questions/Detail (đáp án ẩn) | Đoạn dẫn dưới tiêu đề câu hỏi | `web/src/pages/QuestionDetail.tsx` (hằng `LEAD`, đánh dấu `// MOCK:`) | Một câu mẫu chung cho mọi câu hỏi ("Hãy trả lời như đang ở vòng phỏng vấn: nói to hoặc viết nhanh các ý chính trước…"). Thiết kế có gợi ý riêng từng câu (vd. "nêu cấu hình ở producer, broker và consumer") | Trường mới `hint` trong `content/questions/*.yml` → cột `question.hint` (migration Flyway) → trả trong `QuestionDetail`; nếu trống thì dùng câu chung | Đang mock |
| Ôn tập với AI (`/tutor`) | AI giả để chạy thử luồng khi chưa có khoá API | `backend/.../tutor/StubTutorAi.java` (đánh dấu `MOCK:`) | Câu hỏi "[Thử nghiệm n] …" và chấm theo từ khoá ("đúng" → đạt). **Chỉ bật khi đặt `TUTOR_AI_STUB=true`**, mặc định tắt; docker-compose không bật | Không cần thay: production gọi Gemini 4 Hydrogen thật (dự phòng 3.5 Flash-Lite) qua `GEMINI_API_KEY` | Chỉ dùng khi dev/test |
| Hỏi đáp AI theo bài viết (nút "Hỏi AI về bài này") | AI giả trả câu cố định | `backend/.../articlechat/StubArticleChatAi.java` (đánh dấu `MOCK:`) | "(AI giả — chế độ thử nghiệm) Bạn hỏi: …". **Chỉ bật khi `TUTOR_AI_STUB=true`** | Không cần thay: production gọi Gemini thật qua `GEMINI_API_KEY` | Chỉ dùng khi dev/test |

## Đã thay bằng dữ liệu thật

| Màn hình | Chức năng | Ngày | Ghi chú |
|---|---|---|---|
| Web/Dashboard | Toàn bộ (mục tiêu phút, hàng đợi ôn, tiếp tục đọc, tiến độ chủ đề, bản đồ điểm yếu, ngày phỏng vấn) | 2026-11-19 | Làm bằng dữ liệu thật ngay từ đầu, không có mock: `GET /api/me/dashboard` |
