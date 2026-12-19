# Deploy InterviewVault (PoDev) lên PoRender

Blueprint nằm ở [render.yaml](../render.yaml) (gốc repo), tạo theo thứ tự `interviewvault-db → api → web`.

## Bản đang chạy

| Mục | Giá trị |
| --- | --- |
| Địa chỉ | <https://porender-server.tail7c6a6a.ts.net:8443> (chỉ máy trong tailnet mở được) |
| Máy chủ | `porender-server` (Ubuntu, 6 CPU, 31 GB RAM), host PoRender `ubuntu-server` |
| Repo | `vanphong2809/PoDev` (private), branch `main` |
| Blueprint | `podev`, ID `8564cf54-171e-4244-9b82-56796d9252bf`, Manual Sync |
| `podev-api` | Private Service, ID `da5c0828-4ab3-4d56-9e19-779c4489d446`, Internal address `pr-svc-da5c0828-4ab3-4d56-9e19-779c4489d446:10000` |
| `podev-web` | Web Service, ID `5a73eb5f-57a0-4640-8318-9c9c3b6abde8` |
| `interviewvault-db` | Postgres 16, container `pr-db-317deb8e-ee1e-4d9e-846d-3b6147030136` |

### Tên trên dashboard khác tên trong `render.yaml`

Trên dashboard hai service tên là `podev-api` và `podev-web`. Trong `render.yaml` chúng vẫn là `api` và `web`. Hai tên này khác nhau là có chủ đích.

- PoRender nhận ra tài nguyên của Blueprint qua khoá `<loại>:<name>` trong `render.yaml` (`web:api`, `web:web`, `postgres:interviewvault-db`). **Đổi `name` trong file thì lần sync sau sẽ tạo tài nguyên mới**, còn bản cũ bị bỏ lại ở trạng thái "unmanaged". Với service, bản mới có địa chỉ nội bộ khác (web trả 502), có `JWT_SECRET` mới (mọi người bị đăng xuất), và cần thêm CPU mà host không còn đủ. Với database, bản mới là database rỗng.
- Tên hiển thị đổi trong **Service → Settings → Name → Save changes**. Đổi tên không cần deploy lại, và Blueprint sync không đổi tên về như cũ: sync chỉ cập nhật cấu hình và biến môi trường. Mục "Inspect drift" sẽ báo "Resource name", cứ để vậy.
- Tên Blueprint đổi trong **Blueprint → Settings → Blueprint name** và cũng chỉ là tên hiển thị.

## Kiến trúc

```
Trình duyệt (trong tailnet)
  └─ https://porender-server.tail7c6a6a.ts.net:8443   Tailscale serve (cấp chứng chỉ HTTPS)
       └─ 127.0.0.1:18090   podev-https-proxy (Caddy, đặt Host = <id web>.localhost)
            └─ 127.0.0.1:8085   gateway của PoRender (chọn service theo Host)
                 └─ podev-web :10000   nginx: trả SPA, chuyển /api/ sang podev-api
                      └─ podev-api :10000   Spring Boot
                           └─ interviewvault-db :5432
```

| Tài nguyên | Loại | Build | Tài nguyên cấp |
| --- | --- | --- | --- |
| `interviewvault-db` | Postgres 16 | — | 2 GB disk; PoRender giữ 0,5 CPU / 512 MiB |
| `api` | Private Service, Docker | `backend/Dockerfile`, context = gốc repo | 0,5 CPU, 1024 MiB, health `/actuator/health`, timeout 240 s |
| `web` | Web Service, Docker | `web/Dockerfile`, context = `web/` | 0,25 CPU, 128 MiB, health `/` |

Code chạy được cả với docker compose lẫn trên PoRender:

- `web/Dockerfile` dùng `nginxinc/nginx-unprivileged` vì PoRender chạy container với `CapDrop ALL` và `no-new-privileges`. Image nginx chính thức chết ngay lúc khởi động khi `chown /var/cache/nginx` và health check không bao giờ qua. Image mặc định nghe cổng 8080 (compose map `8088:8080`); trên PoRender thì nghe theo `PORT=10000`.
- `web/nginx.conf` là template. Cổng lấy từ `PORT`, địa chỉ backend lấy từ `API_UPSTREAM`. nginx chỉ phân giải tên backend khi có request, nên web vẫn khởi động được khi api chưa sẵn sàng.
- `application.yml` tự ghép URL database từ `DB_HOST`, `DB_PORT`, `DB_NAME` khi không có `DB_URL` (PoRender cấp từng phần riêng).
- Thống kê ôn tập gom lượt ôn theo ngày bằng Java (`ProgressService.countPerDay`), không dùng `at time zone` trong SQL. Lý do: macOS gửi tên múi giờ cũ `Asia/Saigon`, mà Postgres (bản Debian) không có tên này nên trang chủ báo lỗi.

## Biến môi trường

| Biến | Service | Giá trị / nguồn |
| --- | --- | --- |
| `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER`, `DB_PASSWORD` | api | Tự lấy từ `interviewvault-db` |
| `JWT_SECRET` | api | PoRender sinh 64 ký tự hex một lần, lúc apply |
| `ADMIN_EMAIL` | api | **Nhập khi apply** (`sync: false`): email nhận vai trò Super Admin |
| `GEMINI_API_KEY` | api | **Nhập khi apply** (`sync: false`) |
| `TUTOR_AI_PROVIDERS`, `GEMINI_MODEL`, `GEMINI_FALLBACK_MODEL` | api | `gemini`, `gemini-4-hydrogen`, `gemini-3.5-flash-lite` |
| `GEMINI_THINKING_BUDGET`, `TUTOR_DAILY_LIMIT` | api | `512`, `100` |
| `REFRESH_COOKIE_SECURE` | api | `true`, vì web chạy sau HTTPS. Chỉ mở web qua HTTP thì đặt `false`, nếu không trình duyệt không lưu cookie refresh |
| `CORS_ORIGINS` | api | `https://porender-server.tail7c6a6a.ts.net:8443`. **Phải có**: thiếu biến này thì đăng nhập và đăng ký (mọi POST) bị Spring trả 403. Nhiều địa chỉ thì ngăn cách bằng dấu phẩy |
| `JAVA_OPTS` | api | `-XX:MaxRAMPercentage=75` |
| `API_UPSTREAM` | web | `http://pr-svc-da5c0828-4ab3-4d56-9e19-779c4489d446:10000`, ghi thẳng trong `render.yaml` (xem bên dưới) |

Không ghi khoá hay email vào `render.yaml`, vì file này nằm trên GitHub. Hai giá trị `sync: false` được lưu mã hoá trong Blueprint; mỗi lần sync, PoRender áp lại đúng giá trị đã nhập lúc apply.

**Vì sao `API_UPSTREAM` ghi thẳng giá trị:** lúc tạo lần đầu, chưa biết địa chỉ của api. Nếu để `sync: false`, mỗi lần sync Blueprint lại áp giá trị tạm đã nhập lúc apply (`http://pending:10000`) và web trả 502. Địa chỉ nội bộ giữ nguyên qua các lần deploy. Chỉ khi xoá rồi tạo lại service api mới phải sửa dòng này.

## CPU và giới hạn của host

PoRender chỉ nhận một bản deploy mới nếu sau khi cộng thêm, tổng CPU vẫn không vượt quá số CPU của host:

```
CPU các service đang chạy + CPU bản mới (+0,1 nếu là private service)
  + 1 (build/control plane) + 0,5 × số Postgres  ≤  số CPU của host (6)
```

RAM được kiểm tra theo cách tương tự: dành sẵn 2048 MiB cho hệ thống và 512 MiB cho mỗi Postgres. Trong lúc deploy, bản cũ vẫn chạy song song với bản mới, nên **api đặt 0,5 CPU**: đặt 1 CPU thì không deploy lại được vì vượt giới hạn. Khi bị từ chối vì thiếu tài nguyên, lỗi trong Blueprint sync chỉ hiện chung chung là "Unable to queue this resource" (thật ra là `CAPACITY_EXCEEDED`). Lúc đó hãy giảm CPU của service, hoặc tạm dừng service khác trên cùng host.

Ô "Observed CPU" trên trang Usage làm tròn tới 2 chữ số thập phân. Khi không có người dùng, PoDev chỉ dùng khoảng 0,003 CPU nên ô này hiện `0 CPU`. Đó không phải lỗi đo.

## Deploy lần đầu (làm lại từ đầu)

1. **Host:** agent của PoRender phải Online và hỗ trợ loại `private`.
2. **Integrations → GitHub:** kết nối repo `vanphong2809/PoDev`. Repo private nên cần token có quyền đọc (bạn tự nhập trên dashboard).
3. **Blueprints → New Blueprint:** chọn repo, branch `main`, path `render.yaml` → Create plan → Apply, rồi nhập `ADMIN_EMAIL` và `GEMINI_API_KEY`.
4. **Nối web với api:** khi api đã tạo xong, mở service api và copy **Internal address**. Sửa `API_UPSTREAM` trong `render.yaml` thành `http://<Internal address>`, commit, push, rồi sync Blueprint. Trước bước này web vẫn mở được nhưng mọi lời gọi `/api` trả 502.
5. **Chuyển dữ liệu từ máy local** (nếu cần), xem mục bên dưới.
6. **Mở qua HTTPS**, xem mục bên dưới. Sửa `CORS_ORIGINS` cho đúng địa chỉ HTTPS rồi sync.
7. Đăng nhập bằng tài khoản cũ, hoặc đăng ký bằng đúng `ADMIN_EMAIL` để nhận Super Admin.

Lần đầu api mất vài phút để build Maven, chạy Flyway và nạp thư mục `content/`; health timeout đặt 240 giây.

## Chuyển dữ liệu từ docker compose lên server

Cách đã làm: chỉ khôi phục vào **database còn rỗng**, trước khi api chạy Flyway lần đầu. Nếu api đã tạo bảng rồi, phải tạm dừng api và làm rỗng schema `public` trước khi khôi phục. Đây là thao tác xoá dữ liệu, nên kiểm tra kỹ trước khi chạy.

1. Dump ở máy local. Không lấy dữ liệu bảng `refresh_token`, vì server dùng `JWT_SECRET` khác nên các phiên đăng nhập cũ đằng nào cũng hết hiệu lực:

   ```sh
   docker compose exec -T db sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc --no-owner --no-privileges --exclude-table-data=refresh_token' > interviewvault.dump
   ```

2. Chép lên server, khôi phục, rồi xoá file dump. Thay `porender-server` bằng địa chỉ SSH của máy chủ trong tailnet:

   ```sh
   scp interviewvault.dump porender-server:/tmp/podev-iv.dump
   ssh porender-server 'chmod 600 /tmp/podev-iv.dump
     docker exec -i pr-db-317deb8e-ee1e-4d9e-846d-3b6147030136 \
       pg_restore -U interviewvault -d interviewvault --no-owner --no-privileges --exit-on-error < /tmp/podev-iv.dump
     rm -f /tmp/podev-iv.dump'
   ```

3. Đếm số dòng của từng bảng rồi so với bản local. Lần chuyển đầu tiên có 23 bảng, 14 người dùng, 223 bài viết và 510 câu hỏi.

## HTTPS qua Tailscale

Hai lý do khiến cần thêm một proxy riêng:

- Gateway của PoRender chỉ nghe HTTP ở `127.0.0.1:8085` và chọn service theo header `Host: <service-id>.localhost`.
- Custom domain của PoRender chưa dùng được.

Vì vậy trên server có thêm một container Caddy nhỏ đứng giữa Tailscale và gateway.

`~/podev-proxy/Caddyfile`:

```
{
	admin off
	auto_https off
}
:18090 {
	bind 127.0.0.1
	reverse_proxy 127.0.0.1:8085 {
		header_up Host 5a73eb5f-57a0-4640-8318-9c9c3b6abde8.localhost
	}
}
```

Chạy container. Image lấy đúng bản Caddy mà gateway đang dùng, để khỏi phải tải image mới:

```sh
IMG=$(docker inspect pr-gateway-07225e84-2ed1-4a3d-a72b-5806a91750c0 --format "{{.Config.Image}}")
docker run -d --name podev-https-proxy --restart unless-stopped --network host \
  --user $(id -u):$(id -g) --read-only --cap-drop ALL --cap-add NET_BIND_SERVICE \
  --security-opt no-new-privileges --memory 64m \
  --tmpfs /data:uid=$(id -u) --tmpfs /config:uid=$(id -u) \
  -v $HOME/podev-proxy/Caddyfile:/etc/caddy/Caddyfile:ro \
  "$IMG" caddy run --config /etc/caddy/Caddyfile --adapter caddyfile
tailscale serve --bg --https=8443 http://127.0.0.1:18090
```

Phải có `--cap-add NET_BIND_SERVICE`. File chạy `caddy` trong image được gắn sẵn capability này, nên nếu thiếu, container không khởi động được và báo `exec ... operation not permitted`.

Nếu xoá và tạo lại service web, ID của nó sẽ đổi: sửa dòng `header_up Host` rồi `docker restart podev-https-proxy`.

## Vận hành hằng ngày

- **Đưa code mới lên:** GitHub không gửi được webhook vào tailnet, nên push lên GitHub **không** tự deploy. Sau khi push, vào service cần cập nhật → **Manual Deploy → Deploy latest commit**. Đổi backend thì deploy `podev-api`; đổi `web/` thì deploy `podev-web`.
- **Đổi `render.yaml`** (biến môi trường, CPU, RAM): push, rồi vào Blueprint `podev` → Review source plan → kiểm tra plan → Sync. Plan nào có hành động `create` cho api hoặc web là dấu hiệu đã đổi `name`, đừng apply.
- **Đổi model AI:** sửa `GEMINI_MODEL` hoặc `GEMINI_FALLBACK_MODEL` trong `render.yaml` rồi sync. Hỏi chủ dự án trước khi đổi model.
- **Xem log:** Service → Logs, hoặc `docker logs pr-app-<deployment-id>` trên server.
- **Rollback** chỉ đưa code và cấu hình về bản cũ, không khôi phục dữ liệu Postgres. Một service đang ghim bản rollback (pin) sẽ chặn Blueprint sync cho tới khi bỏ ghim.
- **Kiểm tra ở máy local:** `docker compose up --build`, mở web ở cổng 8088, `/api` đi qua nginx.

## Lỗi đã gặp

| Triệu chứng | Nguyên nhân | Cách sửa |
| --- | --- | --- |
| Web không bao giờ qua health check | Image nginx chính thức cần quyền `chown`, mà PoRender bỏ hết capability | Dùng `nginx-unprivileged` |
| Đăng nhập hoặc đăng ký trả 403 | `CORS_ORIGINS` không có địa chỉ HTTPS của web | Thêm địa chỉ đó vào `CORS_ORIGINS` rồi sync |
| `/api` trả 502 ngay sau khi sync Blueprint | `API_UPSTREAM` để `sync: false` nên bị áp lại giá trị tạm | Ghi thẳng Internal address vào `render.yaml` |
| Sync báo "Unable to queue this resource" | Vượt giới hạn CPU/RAM của host (`CAPACITY_EXCEEDED`) | Giảm CPU, hoặc tạm dừng service khác |
| Trang chủ báo lỗi dữ liệu với người dùng macOS | Postgres không biết múi giờ `Asia/Saigon` | Đã sửa: gom ngày bằng Java (commit `8dd7829`) |
| Deploy api báo `Docker operation failed (exit 1):` (stderr rỗng) sau khoảng 4 phút ở bước "Checking private HTTP readiness" | Probe chờ hết 240 giây mà `/actuator/health` không trả 2xx. Lần 2026-12-17: nội dung bài viết sai quy tắc (`summary` dài hơn 220 ký tự), `ContentImporter` ném `ContentException` lúc khởi động nên app chết và khởi động lại liên tục | Xem log của candidate (Service → Logs, hoặc bảng `delivery_logs` của PoRender). Chạy `python3 content/tools/validate_content.py` trước khi push. Lưu ý backend dừng ở file lỗi đầu tiên |
| Mở web qua HTTP thì cookie refresh không được lưu, F5 là bị đăng xuất | `REFRESH_COOKIE_SECURE=true` nên cookie chỉ được gửi qua HTTPS | Mở web qua HTTPS (8443); nếu bắt buộc dùng HTTP thì đặt `false` |
