# Deploy InterviewVault lên PoRender

Blueprint nằm ở [render.yaml](../render.yaml) (gốc repo). Đã kiểm tra bằng bộ đọc Blueprint của PoRender (nhánh `codex/session-9f3-artifacts`): hợp lệ, thứ tự tạo `interviewvault-db → api → web`.

## Kiến trúc trên PoRender

| Tài nguyên | Loại PoRender | Build | Ghi chú |
| --- | --- | --- | --- |
| `interviewvault-db` | Postgres 16 | — | Dữ liệu bền vững, 2 GB |
| `api` | Private Service, Docker | `backend/Dockerfile`, context = gốc repo | Cổng 10000, health `/actuator/health`, 1 GB RAM |
| `web` | Web Service, Docker | `web/Dockerfile`, context = `web/` | nginx: SPA + chuyển `/api/` sang `api`, URL công khai |

Code đã chỉnh để chạy được cả docker compose lẫn PoRender:

- `web/nginx.conf` là template: cổng nghe `PORT`, địa chỉ backend `API_UPSTREAM` (mặc định `http://backend:8080` cho compose). nginx phân giải backend lúc có request nên web vẫn khởi động khi backend chưa có.
- `application.yml`: nếu không có `DB_URL` thì ghép từ `DB_HOST`/`DB_PORT`/`DB_NAME` (PoRender cấp từng phần).

## Biến môi trường

| Biến | Service | Nguồn |
| --- | --- | --- |
| `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER`, `DB_PASSWORD` | api | Tự lấy từ `interviewvault-db` |
| `JWT_SECRET` | api | PoRender sinh 64 ký tự hex một lần |
| `ADMIN_EMAIL` | api | **Nhập khi apply**: email nhận vai trò Super Admin |
| `GEMINI_API_KEY` | api | **Nhập khi apply**: khoá Gemini (giống `.env`) |
| `TUTOR_AI_PROVIDERS`, `GEMINI_MODEL`, `TUTOR_DAILY_LIMIT` | api | Ghi sẵn: `gemini`, `gemini-3.5-flash`, `100` |
| `REFRESH_COOKIE_SECURE` | api | `false` vì gateway mặc định là HTTP; đổi `true` nếu chạy sau HTTPS |
| `API_UPSTREAM` | web | **Nhập khi apply**, xem bước 5 |

Không ghi khoá hay email vào `render.yaml`: file này nằm trên GitHub.

## Các bước

1. **Đưa PoDev lên GitHub.** Thư mục hiện chưa là git repo. `.gitignore` đã loại `.env`, `node_modules/`, `target/`, `dist/`. Trước khi push, chạy `git status` để chắc chắn `.env` không có trong danh sách.

   ```sh
   cd /Users/vanphong/Desktop/PoDev
   git init -b main
   git add .
   git status
   git commit -m "chore: initial import"
   git remote add origin https://github.com/YOUR_USERNAME/podev.git
   git push -u origin main
   ```

2. **PoRender → Integrations → GitHub**: kết nối repo. Repo private cần token đọc. Muốn tự deploy khi push thì cấu hình webhook theo hướng dẫn của PoRender (cần URL HTTPS công khai).
3. **Host**: agent phải Online và hỗ trợ loại `private` (agent từ Session 6a trở lên).
4. **Blueprints → New Blueprint**: chọn repo, branch `main`, path `render.yaml` → Create plan → Apply. Ở bước nhập giá trị:
   - `ADMIN_EMAIL`: email quản trị của bạn.
   - `GEMINI_API_KEY`: khoá Gemini.
   - `API_UPSTREAM`: tạm nhập `http://pending:10000` (chưa biết địa chỉ api).
5. **Nối web với api**: khi `api` đã Live, mở service `api` → copy **Internal address** (dạng `pr-svc-<id>:10000`). Mở service `web` → Environment → đặt `API_UPSTREAM` = `http://pr-svc-<id>:10000` → lưu và deploy lại `web`. Trước bước này trang web mở được nhưng mọi lời gọi `/api` trả 502.
6. Mở URL của `web` (mặc định `http://<service-id>.localhost:8080`), đăng ký bằng đúng `ADMIN_EMAIL` để nhận Super Admin.

Lần đầu `api` mất vài phút để build Maven, chạy Flyway và nạp thư mục `content/` (health timeout đặt 240 giây).

## Lưu ý

- `API_UPSTREAM` chỉ phải đặt một lần: địa chỉ nội bộ giữ nguyên qua các lần deploy. Nếu xoá và tạo lại service `api` thì phải đặt lại.
- Rollback trên PoRender không khôi phục dữ liệu Postgres.
- Đổi model AI: sửa `GEMINI_MODEL` trong `render.yaml` rồi push (hoặc sửa Environment của `api`).
- Kiểm tra nhanh tại máy: `docker compose up --build` vẫn chạy như trước (web 8088, `/api` qua nginx).
