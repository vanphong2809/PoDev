# InterviewVault

Ứng dụng ôn phỏng vấn **Senior Java Backend**: bài viết chuyên sâu, bộ câu hỏi, ôn tập ngắt quãng (SRS) và phỏng vấn thử.
Giao diện tiếng Việt, giữ nguyên thuật ngữ kỹ thuật tiếng Anh. 10 chủ đề × 4 cấp độ (Cơ bản → Chuyên gia).

| Thành phần | Công nghệ | Thư mục |
|---|---|---|
| Backend | Java 21, Spring Boot 3.3, PostgreSQL, Flyway, JPA, Spring Security (JWT) | `backend/` |
| Web | React 18 + TypeScript + Vite + Tailwind v4 (Indigo Ink, sáng/tối) | `web/` |
| Mobile | Expo (React Native) + TypeScript + React Navigation | `mobile/` |
| Nội dung | Markdown + YAML (nằm trong repo, import vào DB khi khởi động) | `content/` |

**Nội dung hiện có (bản pilot sâu):** 13 bài viết + 60 câu hỏi (6 câu/chủ đề), liên kết hai chiều: bài → "Câu hỏi liên quan", câu hỏi → "Đọc bài chuyên sâu".

## Chạy nhanh bằng Docker

```bash
cp .env.example .env          # đặt JWT_SECRET (>= 32 ký tự): openssl rand -base64 48
docker compose up --build
# Web:  http://localhost:8088     API: http://localhost:8080/actuator/health
```

Đăng ký tài khoản đầu tiên bằng email trùng `ADMIN_EMAIL` (nếu đặt) để có quyền ADMIN.

## Chạy khi phát triển

### 1) Backend
```bash
docker compose up -d db                 # chỉ chạy Postgres
cd backend
mvn test                                # chạy unit test (xem mục "Chưa kiểm chứng")
mvn spring-boot:run                     # cần Java 21; mặc định đọc ../content
```
Biến môi trường chính (xem `backend/src/main/resources/application.yml`): `DB_URL`, `DB_USER`, `DB_PASSWORD`, `JWT_SECRET`,
`CORS_ORIGINS`, `CONTENT_PATH`, `CONTENT_IMPORT_ON_STARTUP`, `REFRESH_COOKIE_SECURE`, `ADMIN_EMAIL`.

### 2) Web
```bash
cd web
npm install                # lần đầu sẽ sinh package-lock.json — nên commit
npm run dev                # http://localhost:5173, proxy /api → http://localhost:8080
npm run typecheck && npm test
```

### 3) Mobile
```bash
cd mobile
npm install
npx expo install --check   # để Expo chỉnh phiên bản các gói khớp SDK
npm run start              # quét QR bằng Expo Go, hoặc nhấn a / i để mở emulator
```
Địa chỉ API: Android emulator dùng `http://10.0.2.2:8080`, iOS simulator `http://localhost:8080` (mặc định).
Thiết bị thật: đặt `EXPO_PUBLIC_API_BASE=http://<IP-LAN-máy-chạy-backend>:8080` (xem `mobile/.env.example`).
Mobile gửi header `X-Client-Type: mobile` và lưu refresh token trong SecureStore (web dùng cookie HttpOnly).

Kiểu dữ liệu dùng chung nằm ở `web/src/api/types.ts`, `web/src/lib/labels.ts`, `web/src/lib/markdown.ts`.
Sau khi sửa, chạy `./scripts/sync-shared.sh` để sao sang `mobile/`.

## Viết / sửa nội dung

Nội dung là dữ liệu trong repo; đặc tả đầy đủ ở [`content/SPEC.md`](content/SPEC.md); quy tắc viết bài chuyên sâu ở [`docs/ARTICLE_WRITING_RULES.md`](docs/ARTICLE_WRITING_RULES.md).

```bash
python3 content/tools/validate_content.py --strict-counts   # kiểm tra trước khi commit
```
Sau khi sửa file: khởi động lại backend, hoặc gọi `POST /api/admin/content/reload` (ADMIN; có nút trong Cài đặt trên web).
Importer idempotent theo `id`, chạy trong một transaction, từ chối chạy khi thư mục nội dung rỗng và dọn các `id` đã bị xoá.

Quy tắc liên kết hai chiều (validator và importer đều kiểm tra): `question.article = X` ⇔ bài `X` liệt kê câu hỏi đó trong `relatedQuestions`.

## Một số quyết định thiết kế

- **Ôn tập (SRS, biến thể SM-2, 4 mức tự chấm):** Quên → ôn lại sau 10 phút; Mơ hồ ×1,2; Nhớ 1 → 3 → ×ease ngày; Thành thạo 3 → 7 → ×ease×1,3. Ease 1,3–3,0; trần 365 ngày; "Thành thạo" khi khoảng ôn ≥ 21 ngày.
- **Điểm phỏng vấn thử** = tổng grade (0..3) / (3 × số câu) × 100; câu bỏ qua tính 0.
- **Xác thực:** access token JWT 15 phút; refresh token ngẫu nhiên, lưu SHA-256, xoay vòng mỗi lần dùng, phát hiện dùng lại thì thu hồi cả họ token.
- **Thanh tự chấm** hiện ngay sau khi xem "Trả lời ngắn" (các phần chi tiết/code/câu hỏi nối tiếp/cạm bẫy là tuỳ chọn mở thêm).
- Hợp đồng API: [`docs/API.md`](docs/API.md).

## Chưa kiểm chứng — đọc trước khi tin

Môi trường viết code **không có mạng** (không tải được Maven/npm), nên **chưa từng build hay chạy** backend, web hay mobile. Đã làm được:

| Đã kiểm tra | Cách |
|---|---|
| Nội dung: 10 bài, 60 câu, liên kết hai chiều, schema | `validate_content.py` (0 lỗi, 0 cảnh báo) |
| Logic thuần (SRS, parser nội dung, tính điểm, streak) | Biên dịch bằng `javac` và chạy trên nội dung thật |
| Parser Markdown của web & mobile, mục lục, callout | Chạy bằng Node trên cả 10 bài (callout, mục lục, số heading khớp) |
| Cột entity JPA ↔ `V1__init.sql` | Script đối chiếu (khớp 100%) |
| TypeScript web/mobile | `tsc` với khai báo kiểu giả cho react/react-query/react-native → không còn lỗi thật; **chưa** chạy với thư viện thật |
| Import tương đối, export tên | Script kiểm tra (0 lỗi) |

**Chưa chạy được — bạn cần thử khi build lần đầu:**

1. `mvn test`: các test JUnit (`SrsSchedulerTest`, `ContentParserTest`, `ServiceLogicTest`) chưa chạy (JUnit không có offline); logic tương đương đã chạy bằng Java thuần.
2. **Khởi động Spring**: cấu hình bảo mật (`SecurityConfig`), mapping Hibernate với `ddl-auto: validate` (đặc biệt cột `jsonb` qua `@JdbcTypeCode`), JPQL/native query (`dayCounts`, `ReviewQueueRepository`, `findIdsForMock`), và Flyway chưa được thực thi với Postgres thật. Lỗi nếu có sẽ hiện ngay lúc khởi động.
3. **Không có integration test** (Testcontainers) cho luồng auth + review + mock.
4. `npm run build` / `tsc` với `@types/react` thật; Tailwind v4 chưa biên dịch (tên class tuỳ biến như `text-body`, `bg-surface-card`, variant `mobile:` dựa vào `@theme` trong `web/src/index.css`).
5. **Mobile chưa chạy trên emulator/thiết bị**: phiên bản gói theo Expo SDK 52 — chạy `npx expo install --check`. Mobile hiển thị code không tô màu cú pháp và **chưa có màn hình Onboarding** (web có).
6. Đã bỏ qua bước test trong `docker build` backend (`-DskipTests`) để image build không phụ thuộc test chưa từng chạy.
7. Prototype Subframe (3 luồng) chưa tạo được qua MCP; các màn hình thiết kế nằm trong project Subframe.

## Hạn chế đã biết (v0.1)

- Chưa giới hạn tốc độ đăng nhập (login rate limiting) — nên thêm trước khi public.
- Tìm kiếm là `ILIKE` trên tiêu đề/tóm tắt/chủ đề con (không tìm theo tag, không bỏ dấu tiếng Việt); `lower()` của Postgres phụ thuộc locale DB.
- Sở thích onboarding (trình độ, chủ đề, mục tiêu ngày) lưu cục bộ trên thiết bị, chưa đồng bộ lên server.
- Nội dung mới ở mức pilot (60 câu); mở rộng theo `content/SPEC.md`.
