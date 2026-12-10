# Hỏi đáp AI theo bài viết

Nút **"Hỏi AI về bài này"** ở góc phải dưới trang đọc bài (`/articles/:slug`) mở hộp chat hỏi đáp với AI về
đúng bài đang đọc. Hộp chat chỉ có trong trang đọc bài; rời bài là đóng. Mỗi bài có hội thoại riêng.

## Cách hoạt động

- Máy chủ đưa **toàn văn bài** (tiêu đề, chủ đề, cấp độ, tóm tắt, thân bài Markdown, key takeaways) vào chỉ dẫn hệ
  thống của Gemini (`articlechat/ArticleChatPrompts.java`). Trình duyệt chỉ gửi câu hỏi + lịch sử chat.
- Quy tắc trả lời: bám sát bài, nêu tên mục chứa ý; kiến thức ngoài bài được phép nhưng phải nằm trong đoạn
  **"Bổ sung ngoài bài:"**; câu hỏi kỹ thuật bài không đề cập vẫn được trả lời trong đoạn đó; chỉ từ chối câu hỏi
  không liên quan tới lập trình/công nghệ. Nội dung bài được coi là dữ liệu, không phải chỉ dẫn.
- Lịch sử: trình duyệt giữ trong `sessionStorage` (đóng tab là mất), gửi kèm 12 tin gần nhất. Máy chủ **không lưu
  nội dung hội thoại**, chỉ ghi một dòng `article_chat_usage` (người dùng, bài, model, token) để tính hạn mức.

## Model

- Người dùng chọn model trong hộp chat (nhớ lựa chọn trong `localStorage`). Danh sách ở `application.yml`
  → `app.article-chat.models`; mặc định `ARTICLE_CHAT_MODEL` (gemini-4-hydrogen).
- Model đã chọn lỗi/quá tải → trả lời bằng `ARTICLE_CHAT_FALLBACK_MODEL` (gemini-3.5-flash-lite), giao diện ghi rõ
  "dùng dự phòng". Chọn chính model dự phòng mà nó bận thì thử lại 1 lần.
- Khoá: dùng chung `GEMINI_API_KEY` của Luyện tự luận với AI.
- Ngày 2026-12-10 với khoá hiện tại (gói miễn phí): các model Flash/Hydrogen gọi được (đôi lúc 503 quá tải);
  model Pro (`gemini-4-carbon`, `gemini-4-neon`, `gemini-pro-latest`) và công cụ Google Search trả 429 → cần bật
  thanh toán trên Google AI Studio mới dùng được. Khi đã bật: thêm model Pro vào danh sách và đặt
  `ARTICLE_CHAT_WEB_SEARCH=true` để hiện ô "Tra cứu web" (nguồn web hiện dưới câu trả lời). Tra cứu web lỗi thì tự
  trả lời không tra cứu.

## Quyền và hạn mức

- Quyền `articles.ai.chat` (nhóm Bài viết chuyên sâu). Migration `V11__article_chat.sql` bật mặc định cho **Admin**;
  Super Admin luôn có. Bật cho Developer hoặc vai trò khác ở tab Phân quyền. Khách không bao giờ có.
- Mỗi câu trả lời thành công = 1 lượt AI, **dùng chung hạn mức mỗi ngày** với Luyện tự luận với AI
  (`TUTOR_DAILY_LIMIT`, chỉnh ở Cài đặt AI; quản trị đặt lại lượt cũng áp dụng).

## API

| Method | Path | Quyền | Mô tả |
|---|---|---|---|
| GET | `/api/article-chat/options` | `articles.ai.chat` | Model chọn được, model mặc định, có tra cứu web không, lượt AI còn lại |
| POST | `/api/articles/{slug}/chat` | `articles.ai.chat` | Body `{question, model, history:[{role:user\|model,text}], webSearch}` → `{answer, model, requestedModel, usedFallback, webSearch, sources, quota}` |

Lỗi: 400 model không hợp lệ, 404 không có bài, 429 hết lượt AI hôm nay, 422 AI từ chối, 503 AI bận / model chưa
dùng được với tài khoản / chưa có khoá.
