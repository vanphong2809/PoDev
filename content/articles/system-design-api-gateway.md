---
id: art-system-design-api-gateway
slug: system-design-api-gateway
title: "Reverse proxy, API gateway và BFF: cửa ngõ của hệ thống backend"
summary: "Reverse proxy, API gateway và Backend for Frontend khác nhau ở đâu, gateway nên làm gì (định tuyến, TLS, xác thực, rate limit) và không nên làm gì, header tin được, timeout, và khi nào gateway thành điểm nghẽn."
topic: system-design
subtopic: "Nền tảng"
level: basic
readTimeMin: 31
tags: [api-gateway, reverse-proxy, bff, nginx, spring-cloud-gateway, edge]
updatedAt: 2026-11-28
relatedQuestions: [q-system-design-47, q-system-design-48]
relatedArticles: [system-design-scaling-basics, system-design-monolith-microservices]
---

App mobile của bạn không nên biết hệ thống backend có 12 service, mỗi service ở địa chỉ nào, xác thực ra sao. Nó chỉ nên nói chuyện với một địa chỉ duy nhất. Thành phần đứng ở địa chỉ đó (reverse proxy, API gateway) quyết định request đi đâu, ai được vào, đi nhanh hay chậm. Đặt đúng việc vào gateway giúp các service gọn và an toàn hơn; đặt sai việc, gateway thành một monolith mới hoặc một điểm nghẽn mà cả hệ thống chết theo. Bài này giải thích ba khái niệm hay bị nhầm và cách dùng chúng đúng.

## 1. Tổng quan: reverse proxy, API gateway và BFF là gì và tại sao cần

Mục này trả lời: vì sao client không gọi thẳng các service, ba thành phần đứng ở cửa ngõ khác nhau ra sao, và khi nào không cần gateway.

### 1.1 Vấn đề cần giải quyết

Khi **ShopNow** tách vài service ra khỏi monolith, app mobile bắt đầu gọi thẳng từng service: `catalog.shopnow.vn`, `order.shopnow.vn`, `promo.shopnow.vn`. Ba vấn đề xuất hiện nhanh chóng:

- **Mỗi service tự làm lại những việc giống nhau**: kiểm tra token đăng nhập, giới hạn tần suất, ghi log truy cập, bật CORS. Service khuyến mãi quên kiểm tra token ở một endpoint mới, ai cũng tạo được mã giảm giá.
- **App bị buộc chặt vào cấu trúc backend.** Khi đội gộp hai service đánh giá và hỏi đáp thành một, mọi phiên bản app cũ gọi tới địa chỉ cũ bị lỗi; người dùng chưa cập nhật app không xem được đánh giá.
- **Màn hình chi tiết sản phẩm trên mobile gọi 6 API** (sản phẩm, giá, tồn kho, đánh giá, gợi ý, khuyến mãi) qua mạng 4G. Mỗi lần gọi tốn 150–300 ms do độ trễ mạng di động, màn hình mất hơn một giây mới hiển thị đủ.

### 1.2 Ba thành phần là gì

- **Reverse proxy** là máy chủ đứng trước các server backend, **nhận request thay cho chúng** rồi chuyển tiếp vào trong. Client chỉ thấy reverse proxy. Việc chính: chuyển tiếp, kết thúc TLS (giải mã HTTPS), phân tải, nén, cache tĩnh. Ví dụ: Nginx, HAProxy, Envoy.
- **API gateway** là reverse proxy **hiểu API**: định tuyến theo đường dẫn và phiên bản API, xác thực token, giới hạn tần suất theo client, gắn header, đo metric theo từng API. Ví dụ: Spring Cloud Gateway, Kong, AWS API Gateway, các gateway dựng trên Envoy.
- **Backend for Frontend (BFF)** là một service (thường mỏng) **dành riêng cho một loại client** (app mobile, web, đối tác), gộp nhiều lời gọi backend thành một API vừa vặn với màn hình của client đó.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới một khách sạn lớn:

- **Reverse proxy** giống người gác cửa: mở cửa, chỉ đường tới đúng thang máy, không hỏi bạn là ai.
- **API gateway** giống quầy lễ tân: kiểm tra giấy tờ, xem bạn có đặt phòng không, giới hạn số khách vào cùng lúc, rồi mới chỉ đường. Lễ tân **không** dọn phòng hay nấu ăn.
- **BFF** giống nhân viên chăm sóc khách VIP: thay vì để khách tự đi tới nhà hàng, quầy spa, quầy đổi tiền, nhân viên đi lấy hết và mang tới một lần, theo đúng thói quen của khách đó.

Phép so sánh đúng ở chỗ phân vai: gác cửa chỉ đường, lễ tân kiểm soát, nhân viên VIP phục vụ theo nhu cầu riêng. Nó chưa nói tới rủi ro: nếu lễ tân bắt đầu tự nấu ăn và dọn phòng (đặt logic nghiệp vụ vào gateway), quầy lễ tân thành chỗ tắc nghẽn của cả khách sạn.

**Vị trí trong hệ thống.**

```text
                   Internet
                      │ HTTPS
              ┌───────▼────────┐
              │ Load balancer   │  (L4/L7 của cloud)
              └───────┬────────┘
              ┌───────▼────────┐   TLS, xác thực token, rate limit,
              │  API gateway    │   định tuyến /api/v1/orders → order-service
              └──┬─────┬─────┬─┘
                 │     │     │
        ┌────────▼┐ ┌──▼───┐ ┌▼───────────┐
        │Mobile   │ │order │ │catalog ... │   service nội bộ: không mở ra Internet
        │BFF      │ │svc   │ │            │
        └─┬──┬──┬─┘ └──────┘ └────────────┘
          ▼  ▼  ▼  BFF gộp nhiều lời gọi nội bộ thành một response cho app
```

### 1.3 Dùng để làm gì

- **Một địa chỉ duy nhất** cho client, ẩn cấu trúc backend: gộp, tách, đổi tên service mà không đổi app.
- **Việc chung ở cửa ngõ:** TLS, xác thực token, rate limit, CORS, log truy cập, request ID, chặn request quá lớn.
- **Định tuyến và chuyển đổi dần:** chuyển `/api/v1/promotions/**` sang service mới theo phần trăm lưu lượng (strangler fig), canary release.
- **API vừa với từng loại client:** BFF cho mobile trả gọn, ít trường, một lần gọi cho một màn hình; BFF cho web trả khác.
- **Bảo vệ backend:** chặn lưu lượng bất thường trước khi nó tới service.

### 1.4 Vì sao chọn (và khi nào không)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Client gọi thẳng từng service | Ít thành phần | Lặp lại xác thực, rate limit ở mọi nơi; client buộc chặt vào backend; lộ service nội bộ | Hệ thống một service |
| **Reverse proxy** (Nginx) | Nhẹ, nhanh, ổn định, cấu hình tĩnh | Ít hiểu API: xác thực, rate limit theo client làm được nhưng thô | Định tuyến đơn giản, TLS, tĩnh |
| **API gateway** | Xác thực, rate limit, định tuyến theo API, metric theo route, cấu hình động | Thêm một chặng và một thành phần cần vận hành; dễ bị nhồi logic | Nhiều service, nhiều loại client |
| **BFF** | API vừa với màn hình, giảm số lần gọi qua mạng di động | Thêm service cần duy trì cho mỗi loại client; dễ lặp logic giữa các BFF | Mobile và web cần dữ liệu rất khác nhau |

**Khi nào không cần API gateway:**

- **Hệ thống chỉ có một backend** (monolith): load balancer của cloud cộng với framework (Spring Security, filter) đã đủ. Một gateway riêng chỉ thêm một chặng.
- **Giao tiếp giữa các service nội bộ** (east-west): không đi vòng qua gateway ở cửa ngõ; dùng gọi trực tiếp qua service discovery hoặc service mesh.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Scale dọc, scale ngang và load balancer](system-design-scaling-basics) (load balancer L4/L7, health check).

- **Mục 2**: thuật ngữ và mô hình tư duy "cửa ngõ làm việc chung, service làm việc riêng".
- **Mục 3**: một request đi qua gateway thế nào, header nào tin được, timeout và retry ở gateway, BFF gộp lời gọi ra sao, gateway khác service mesh thế nào.
- **Mục 4**: reverse proxy Nginx cho ShopNow, gateway với Spring Cloud Gateway (định tuyến, xác thực, rate limit, request ID), BFF cho màn hình sản phẩm, chuyển lưu lượng dần.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn biết đặt việc gì ở gateway, việc gì ở service, và tránh được các lỗi bảo mật, timeout hay gặp nhất ở cửa ngõ.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy để quyết định một việc nên nằm ở gateway hay ở service.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Edge** | Biên của hệ thống, nơi lưu lượng từ Internet đi vào | Load balancer, gateway |
| **North-south / east-west** | Lưu lượng từ ngoài vào trong / giữa các service nội bộ | App → gateway / order → payment |
| **TLS termination** | Giải mã HTTPS tại proxy; phía sau có thể là HTTP hoặc TLS nội bộ | Gateway giữ chứng chỉ `api.shopnow.vn` |
| **Route** | Quy tắc "request khớp điều kiện này thì gửi tới đâu, qua bộ lọc nào" | `/api/v1/orders/**` → `order-service` |
| **Filter** | Bước xử lý trên request/response tại gateway | Thêm header, kiểm tra token, rate limit |
| **Upstream** | Service phía sau mà gateway chuyển request tới | `order-service:8080` |
| **`X-Forwarded-For`** | Header chứa chuỗi IP mà request đã đi qua | `203.0.113.7, 10.0.1.5` |
| **BFF** | Backend riêng cho một loại client | `mobile-bff`, `web-bff` |
| **Service mesh** | Lớp proxy cạnh mỗi service (sidecar) lo giao tiếp east-west | Istio, Linkerd |

**Mô hình tư duy: việc chung ở cửa ngõ, việc riêng ở service.**

```text
 Đặt ở gateway (giống nhau cho mọi API, không cần hiểu nghiệp vụ):
   TLS · định tuyến · xác thực token (chữ ký, hạn) · rate limit theo client
   · giới hạn kích thước request · CORS · request ID · log truy cập · metric theo route

 Đặt ở service (cần hiểu nghiệp vụ, dữ liệu):
   phân quyền chi tiết ("khách này có xem được đơn 42 không") · validation dữ liệu
   · quy tắc giá, khuyến mãi · gọi database · transaction

 Đặt ở BFF (riêng cho một loại client):
   gộp nhiều API cho một màn hình · cắt bớt trường · định dạng cho client đó
```

Quy tắc kiểm tra nhanh: nếu một việc ở gateway cần **đọc database nghiệp vụ** hoặc **đổi khi quy tắc kinh doanh đổi**, nó không thuộc về gateway.

## 3. Cơ chế hoạt động

Mục này đi qua năm cơ chế: một request đi qua gateway những bước nào, header nào tin được, timeout và retry ở gateway hoạt động ra sao, BFF gộp lời gọi thế nào, và gateway khác service mesh ở đâu.

### 3.1 Một request đi qua gateway

Sơ đồ dưới đây theo một request xem danh sách đơn hàng từ app ShopNow, qua gateway tới service đơn hàng, kèm nhánh bị chặn do vượt tần suất.

```flow
title: Request đi qua API gateway
actors: App mobile, API gateway, Identity (JWKS), order-service
App mobile -> API gateway: GET /api/v1/orders (Authorization: Bearer eyJ...) | HTTPS tới một địa chỉ duy nhất api.shopnow.vn.
API gateway -> API gateway: kết thúc TLS, gán X-Request-Id, xoá header nội bộ client tự gửi | Không tin X-User-Id do client gửi lên.
API gateway -> Identity (JWKS): lấy khoá công khai (cache, làm mới định kỳ) | Không gọi mỗi request; chỉ khi khoá chưa có hoặc hết hạn cache.
API gateway -> API gateway: kiểm tra chữ ký, hạn, audience của JWT | Sai thì trả 401 ngay, service không bị chạm tới.
API gateway -> API gateway: rate limit theo userId: còn 57/60 request phút này
API gateway -> order-service: GET /orders + X-User-Id: 42 + X-Request-Id | Bỏ tiền tố /api/v1; header danh tính do gateway đặt.
order-service -> order-service: phân quyền: chỉ trả đơn của user 42 | Việc nghiệp vụ nằm ở service, không ở gateway.
order-service --> API gateway: 200 [ ... ]
API gateway --> App mobile: 200 + log truy cập, metric theo route
note: Nhánh vượt tần suất: request thứ 61 trong phút
API gateway -x App mobile: 429 Too Many Requests + Retry-After | order-service không nhận request này.
```

Các bước của một route tại gateway:

1. **Nhận kết nối và kết thúc TLS.** Gateway giữ chứng chỉ; phía sau dùng HTTP trong mạng riêng hoặc TLS nội bộ (mTLS) nếu yêu cầu bảo mật cao.
2. **Khớp route** theo đường dẫn, host, method, header (ví dụ `Path=/api/v1/orders/**`).
3. **Chạy các filter "trước"** theo thứ tự: gán request ID, xoá header nội bộ client không được gửi, xác thực token, rate limit, giới hạn kích thước.
4. **Chọn instance upstream** (qua service discovery hoặc DNS của Kubernetes) và chuyển request, có timeout.
5. **Chạy các filter "sau"** trên response: thêm header bảo mật, đổi định dạng lỗi cho thống nhất.
6. **Ghi log và metric** theo route: số request, độ trễ, mã trạng thái.

Mỗi bước tốn thời gian rất nhỏ (cỡ dưới mili giây với gateway được cấu hình tốt), nhưng gateway là **chặng mà mọi request đều đi qua**. Gateway chậm hoặc chết thì toàn bộ hệ thống chậm hoặc chết theo, nên nó phải được chạy nhiều instance, có health check và được theo dõi như một hệ thống quan trọng nhất.

**Hệ quả thực tế:** gateway càng làm ít việc, càng nhanh và càng ít lỗi; mỗi filter thêm vào phải là việc chung cho mọi API.

### 3.2 Header nào tin được

Service phía sau thường đọc danh tính người dùng từ header do gateway đặt (`X-User-Id`), để không phải tự giải mã token. Cách này an toàn **chỉ khi** hai điều kiện đúng:

1. **Gateway xoá mọi header nội bộ mà client tự gửi lên** trước khi đặt giá trị của mình. Nếu không, một client gửi `X-User-Id: 1` (tài khoản admin) và gateway chuyển nguyên header đó vào trong: service tin là admin.
2. **Service không nhận request từ đâu khác ngoài gateway** (mạng riêng, network policy của Kubernetes, hoặc mTLS). Nếu service mở ra ngoài, ai cũng gửi được `X-User-Id`.

Tương tự với IP của client. Header `X-Forwarded-For` chứa chuỗi IP, mỗi proxy **nối thêm** IP nó thấy vào cuối:

```text
 Client thật (203.0.113.7) gửi kèm X-Forwarded-For: 1.2.3.4   ← client tự bịa
 Load balancer nối thêm:      X-Forwarded-For: 1.2.3.4, 203.0.113.7
 Gateway nối thêm:            X-Forwarded-For: 1.2.3.4, 203.0.113.7, 10.0.1.5
```

Giá trị đầu tiên do client tự ghi, **không tin được**. IP thật của client là giá trị do **proxy tin cậy đầu tiên** (load balancer của bạn) nối vào, tức là đếm từ phải sang trái, bỏ qua các proxy nội bộ đã biết. Rate limit theo IP mà đọc giá trị đầu tiên của `X-Forwarded-For` thì kẻ tấn công chỉ cần đổi header mỗi request là vượt được giới hạn.

**Hệ quả thực tế:** ở gateway, luôn xoá rồi đặt lại các header danh tính; cấu hình rõ danh sách proxy tin cậy khi lấy IP client (Spring Boot: `server.forward-headers-strategy` cùng cấu hình proxy tin cậy của Tomcat/Nginx); service nội bộ không mở ra Internet.

### 3.3 Timeout và retry ở gateway

Gateway đứng giữa client và service, nên timeout của nó phải nằm **giữa** hai đầu:

```text
 App mobile timeout 10 s  >  Gateway timeout tới order-service 5 s  >  order-service gọi DB 2 s
```

Các bước khi upstream chậm:

1. Gateway chuyển request và bắt đầu đếm thời gian **response timeout** cho route.
2. Hết thời gian mà upstream chưa trả lời: gateway huỷ kết nối tới upstream, trả **504 Gateway Timeout** cho client.
3. Upstream có thể **vẫn đang xử lý** request đó (gateway không dừng được code bên trong service). Nếu request là "tạo đơn", đơn có thể vẫn được tạo dù client nhận 504.

Ba lỗi cấu hình hay gặp:

- **Timeout ở gateway dài hơn timeout của client:** client đã bỏ đi nhưng gateway vẫn giữ kết nối và thread/bộ nhớ chờ upstream, phí tài nguyên lúc hệ thống đang quá tải.
- **Không có timeout:** mặc định của nhiều gateway là chờ rất lâu; một service treo làm cạn kết nối của gateway và kéo theo mọi route khác.
- **Gateway tự retry mọi request:** retry `POST /orders` sau một timeout có thể tạo đơn thứ hai. Chỉ retry tự động cho request **idempotent** (`GET`, hoặc request có idempotency key), và chỉ với lỗi kết nối hoặc 503 rõ ràng.

**Hệ quả thực tế:** đặt timeout theo từng route, ngắn hơn timeout của client; tắt retry mặc định cho method không idempotent; bài [Giao tiếp giữa các service](system-design-communication) đi chi tiết về chia ngân sách timeout.

### 3.4 BFF gộp lời gọi thế nào

Màn hình chi tiết sản phẩm cần 6 nguồn dữ liệu. Gọi 6 lần qua mạng di động (độ trễ mỗi lần đi về 100–300 ms, số liệu minh hoạ) chậm hơn rất nhiều so với gọi 6 lần trong datacenter (dưới 1 ms mỗi lần đi về).

BFF chuyển việc "gọi nhiều lần" vào trong datacenter:

1. App gọi **một** API: `GET /mobile/products/42/screen`.
2. BFF gọi **song song** 6 service nội bộ, mỗi lời gọi có timeout riêng.
3. Với phần **bắt buộc** (thông tin sản phẩm, giá): lỗi thì trả lỗi cho cả màn hình.
4. Với phần **phụ** (gợi ý, đánh giá): lỗi hoặc quá thời gian thì bỏ trống phần đó, màn hình vẫn hiển thị.
5. BFF ghép kết quả thành **đúng** những trường màn hình mobile cần, cắt bớt mô tả dài, ảnh độ phân giải phù hợp điện thoại.

Thời gian của màn hình bằng **lời gọi chậm nhất** trong nhóm song song (cộng một chặng mạng di động), thay vì **tổng** 6 lần đi về qua mạng di động.

BFF khác API gateway ở chỗ BFF **có hiểu biết về màn hình và dữ liệu**: nó biết phần nào bắt buộc, phần nào bỏ được, cần trường nào. Đây chính là thứ không được đặt vào gateway dùng chung. Nguyên tắc phổ biến: **mỗi loại client (hoặc mỗi đội làm client) sở hữu BFF của mình**, để thay đổi màn hình mobile không phải chờ đội backend.

**Hệ quả thực tế:** dùng BFF khi client có độ trễ mạng cao hoặc cần dữ liệu rất khác các client khác; giữ BFF mỏng: gộp và định dạng, không chứa quy tắc nghiệp vụ (giá, khuyến mãi tính ở service gốc).

### 3.5 Gateway và service mesh khác nhau thế nào

Cả hai đều là proxy, nhưng đứng ở vị trí khác nhau:

| | API gateway | Service mesh (sidecar) |
|---|---|---|
| Lưu lượng | North-south (từ ngoài vào) | East-west (giữa các service) |
| Vị trí | Một cụm proxy ở biên | Một proxy cạnh mỗi instance service |
| Việc chính | Xác thực người dùng, rate limit theo client, định tuyến API công khai | mTLS giữa service, retry/timeout, phân tải, quan sát lưu lượng nội bộ |
| Ai cấu hình | Đội platform + đội API | Đội platform |

Hệ thống lớn thường có cả hai: gateway ở biên, mesh cho giao tiếp nội bộ. Hệ thống vừa và nhỏ thường chỉ cần gateway; giao tiếp nội bộ dùng client HTTP có timeout và retry trong code (Spring `RestClient`, Resilience4j).

**Hệ quả thực tế:** đừng bắt service nội bộ gọi nhau vòng qua gateway ở biên chỉ để "dùng chung xác thực": thêm một chặng, thêm một điểm nghẽn, và trộn lẫn lưu lượng công khai với nội bộ.

## 4. Sử dụng trong thực tế

Mục này dựng cửa ngõ cho ShopNow từng bước: reverse proxy Nginx, rồi API gateway với Spring Cloud Gateway, BFF cho màn hình sản phẩm, và chuyển lưu lượng dần. Cấu hình dùng Nginx 1.2x và Spring Cloud Gateway 4.x (Spring Boot 3.x).

### 4.1 Reverse proxy Nginx: TLS và định tuyến

Bối cảnh: giai đoạn đầu, ShopNow chỉ cần một địa chỉ `api.shopnow.vn`, HTTPS, và chia đường dẫn cho monolith và service catalog mới.

```text
upstream monolith    { server monolith-1:8080; server monolith-2:8080; keepalive 64; }
upstream catalog_svc { server catalog-1:8080;  server catalog-2:8080;  keepalive 64; }

server {
    listen 443 ssl;
    http2 on;
    server_name api.shopnow.vn;
    ssl_certificate     /etc/nginx/tls/api.crt;
    ssl_certificate_key /etc/nginx/tls/api.key;

    client_max_body_size 10m;                      # chặn request quá lớn ngay ở cửa
    proxy_set_header Host $host;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;
    proxy_set_header X-Request-Id $request_id;     # mỗi request một id, đi theo vào service
    proxy_set_header X-User-Id "";                 # xoá header nội bộ client tự gửi
    proxy_http_version 1.1;
    proxy_set_header Connection "";                # giữ kết nối tới upstream (keepalive)

    location /api/v1/catalog/ {
        proxy_pass http://catalog_svc/;            # dấu / cuối: bỏ tiền tố /api/v1/catalog/
        proxy_connect_timeout 1s;
        proxy_read_timeout 3s;
    }

    location /api/ {
        proxy_pass http://monolith;
        proxy_read_timeout 10s;
    }
}
```

Các quyết định:

- **`client_max_body_size 10m`**: request lớn hơn bị trả 413 ngay ở Nginx, không tốn tài nguyên của service.
- **`X-Request-Id $request_id`**: Nginx sinh id ngẫu nhiên cho mỗi request; service ghi id này vào log (MDC), nên lần theo được một request qua mọi tầng.
- **`X-User-Id ""`**: header rỗng thì Nginx không gửi header đó, tức là xoá giá trị client tự gửi (mục 3.2).
- **Timeout theo `location`**: catalog đọc nhanh nên 3 giây; monolith có thao tác nặng hơn nên 10 giây. Không để mặc định 60 giây của `proxy_read_timeout`.
- **`keepalive`**: giữ kết nối tới upstream, không mở kết nối TCP mới cho mỗi request.

Nginx làm tốt những việc này với cấu hình tĩnh. Khi cần kiểm tra JWT, rate limit theo người dùng, đổi route mà không reload, ShopNow chuyển sang API gateway.

### 4.2 API gateway với Spring Cloud Gateway

Bối cảnh: ShopNow có 5 service, cần xác thực JWT một chỗ, rate limit theo người dùng, và định tuyến theo phiên bản API.

```xml
<dependency>
  <groupId>org.springframework.cloud</groupId>
  <artifactId>spring-cloud-starter-gateway</artifactId>       <!-- bản reactive, chạy trên Netty -->
</dependency>
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-oauth2-resource-server</artifactId>
</dependency>
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-data-redis-reactive</artifactId>   <!-- cho rate limiter -->
</dependency>
```

```yaml
spring:
  cloud:
    gateway:
      httpclient:
        connect-timeout: 1000                  # ms
        response-timeout: 5s                   # mặc định cho mọi route
      default-filters:
        - RemoveRequestHeader=X-User-Id        # không tin header danh tính từ client
        - name: RequestRateLimiter
          args:
            redis-rate-limiter.replenishRate: 1      # 1 token mỗi giây = 60 request/phút
            redis-rate-limiter.burstCapacity: 60
            key-resolver: "#{@userKeyResolver}"
      routes:
        - id: orders-v1
          uri: http://order-service:8080
          predicates:
            - Path=/api/v1/orders/**
          filters:
            - StripPrefix=2                    # /api/v1/orders/42 -> /orders/42
        - id: catalog-v1
          uri: http://catalog-service:8080
          predicates:
            - Path=/api/v1/catalog/**
          filters:
            - StripPrefix=2
          metadata:
            response-timeout: 2000             # route đọc nhanh: timeout ngắn hơn (ms)
  security:
    oauth2:
      resourceserver:
        jwt:
          issuer-uri: https://id.shopnow.vn    # tự tải JWKS để kiểm tra chữ ký
```

Spring Cloud Gateway 4.0–4.2 dùng tiền tố `spring.cloud.gateway.*` như trên. Từ Spring Cloud Gateway 4.3 (Spring Cloud 2025.0), các thuộc tính của bản reactive chuyển sang tiền tố `spring.cloud.gateway.server.webflux.*`; tiền tố cũ còn được hỗ trợ kèm cảnh báo deprecated. Kiểm tra đúng phiên bản trước khi sao chép cấu hình.

Phần code: gắn danh tính từ JWT đã kiểm tra vào header nội bộ, và chọn khoá rate limit.

```java
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.web.server.SecurityWebFilterChain;
import reactor.core.publisher.Mono;

@Configuration
class GatewayConfig {

    @Bean
    SecurityWebFilterChain security(ServerHttpSecurity http) {
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)                 // API dùng token, không dùng cookie
                .authorizeExchange(ex -> ex
                        .pathMatchers("/api/v1/catalog/**").permitAll()      // xem sản phẩm không cần đăng nhập
                        .anyExchange().authenticated())
                .oauth2ResourceServer(o -> o.jwt(jwt -> {}))
                .build();
    }

    @Bean
    GlobalFilter userIdHeader() {
        GlobalFilter f = (exchange, chain) -> ReactiveSecurityContextHolder.getContext()
                .map(ctx -> ctx.getAuthentication().getPrincipal())
                .filter(Jwt.class::isInstance).cast(Jwt.class)
                .map(jwt -> exchange.mutate().request(r -> r.header("X-User-Id", jwt.getSubject())).build())
                .defaultIfEmpty(exchange)
                .flatMap(chain::filter);
        return new OrderedFilter(f, Ordered.LOWEST_PRECEDENCE - 10);
    }

    @Bean
    KeyResolver userKeyResolver() {                                         // rate limit theo user, khách lạ theo IP
        return exchange -> ReactiveSecurityContextHolder.getContext()
                .map(ctx -> ctx.getAuthentication().getName())
                .switchIfEmpty(Mono.justOrEmpty(exchange.getRequest().getRemoteAddress())
                        .map(a -> "ip:" + a.getAddress().getHostAddress()));
    }
}
```

`OrderedFilter` ở đây là một lớp bọc nhỏ implement `GlobalFilter` và `Ordered` (rút gọn, không in ra). Thứ tự quan trọng: header `X-User-Id` của client đã bị `RemoveRequestHeader` xoá ở `default-filters`, rồi mới được đặt lại từ JWT đã được Spring Security kiểm tra chữ ký, hạn và issuer.

Rate limiter dùng thuật toán token bucket trên Redis: mỗi khoá (user) có một "xô" chứa tối đa `burstCapacity` token, được nạp `replenishRate` token mỗi giây; mỗi request lấy một token, hết thì 429. Dùng Redis để mọi instance gateway chia sẻ cùng một bộ đếm. Bài rate limiter phân tán (chủ đề này) đi sâu vào thuật toán và xử lý khi Redis lỗi.

**Cách kiểm chứng:** gửi request với `X-User-Id: 1` tự đặt và một JWT của user 42, khẳng định service nhận `X-User-Id: 42`; gửi 61 request trong một phút, khẳng định request thứ 61 nhận 429; dừng `catalog-service` và khẳng định gateway trả 503/504 trong khoảng timeout đã đặt, các route khác vẫn chạy bình thường.

### 4.3 BFF cho màn hình chi tiết sản phẩm

Bối cảnh: sự cố thứ ba ở mục 1.1. Màn hình sản phẩm trên mobile gọi 6 API. Ta viết `mobile-bff` gộp chúng thành một, với Spring Boot 3.2+ và virtual thread để gọi song song mà code vẫn tuần tự, dễ đọc.

```java
import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;
import org.springframework.web.bind.annotation.*;

public record ProductScreen(ProductInfo product, PriceInfo price, StockInfo stock,
                            List<ReviewSnippet> reviews, List<ProductCard> recommended) {}

@RestController
class ProductScreenController {
    private final CatalogClient catalog;
    private final PricingClient pricing;
    private final StockClient stock;
    private final ReviewClient reviews;
    private final RecommendClient recommend;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    ProductScreenController(CatalogClient c, PricingClient p, StockClient s, ReviewClient r, RecommendClient rc) {
        this.catalog = c; this.pricing = p; this.stock = s; this.reviews = r; this.recommend = rc;
    }

    @GetMapping("/mobile/products/{id}/screen")
    ProductScreen screen(@PathVariable long id) throws Exception {
        var productF   = executor.submit(() -> catalog.summary(id));                 // bắt buộc
        var priceF     = executor.submit(() -> pricing.price(id));                   // bắt buộc
        var stockF     = executor.submit(() -> stock.forDisplay(id));
        var reviewsF   = executor.submit(() -> reviews.top(id, 3));
        var recommendF = executor.submit(() -> recommend.forProduct(id, 6));

        return new ProductScreen(
                productF.get(800, TimeUnit.MILLISECONDS),                             // lỗi: cả màn hình lỗi
                priceF.get(800, TimeUnit.MILLISECONDS),
                optional(stockF, null),
                optional(reviewsF, List.of()),                                        // lỗi: bỏ trống phần này
                optional(recommendF, List.of()));
    }

    private static <T> T optional(Future<T> f, T fallback) {
        try {
            return f.get(300, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            f.cancel(true);
            return fallback;
        }
    }
}
```

Các quyết định:

- **Phân loại bắt buộc / phụ**: thiếu sản phẩm hoặc giá thì màn hình vô nghĩa; thiếu gợi ý hay đánh giá thì vẫn mua được hàng.
- **Timeout riêng**: phần phụ chỉ được chờ thêm 300 ms; dịch vụ gợi ý chậm không làm màn hình chậm theo. Lưu ý `get(300)` được gọi **sau** khi đã chờ các phần bắt buộc, nên thời gian chờ thực tế của phần phụ tính từ lúc bắt đầu là cộng dồn; với yêu cầu chặt hơn, tính hạn chót tuyệt đối một lần và dùng thời gian còn lại cho mỗi `get`.
- **Virtual thread**: mỗi lời gọi chờ mạng không giữ thread hệ điều hành; code đọc như tuần tự.
- **`ProductScreen` chỉ chứa trường màn hình cần**: mô tả rút gọn, ảnh cỡ điện thoại; web có BFF riêng với trường khác.

Các client (`CatalogClient`...) là HTTP interface hoặc `RestClient` có timeout kết nối và đọc riêng (xem bài gọi API bên ngoài trong chủ đề Spring); timeout của client nên ngắn hơn hoặc bằng thời gian chờ ở `get`, để lời gọi bị huỷ thật thay vì chạy tiếp vô ích.

**Cách kiểm chứng:** test với dịch vụ gợi ý giả chậm 2 giây, khẳng định màn hình trả trong dưới 1 giây với `recommended` rỗng; đo p99 của màn hình trên app trước và sau khi có BFF.

### 4.4 Chuyển lưu lượng dần sang service mới ở gateway

Bối cảnh: service khuyến mãi mới thay thế module cũ trong monolith (strangler fig, bài monolith và microservices trong chủ đề này). Ta chuyển 10% lưu lượng API khuyến mãi sang service mới, phần còn lại vẫn tới monolith.

```yaml
spring:
  cloud:
    gateway:
      routes:
        - id: promotions-new
          uri: http://promotion-service:8080
          predicates:
            - Path=/api/v1/promotions/**
            - Weight=promotions, 10            # 10% của nhóm "promotions"
          filters:
            - StripPrefix=2
        - id: promotions-legacy
          uri: http://monolith:8080
          predicates:
            - Path=/api/v1/promotions/**
            - Weight=promotions, 90
```

Predicate `Weight` chia lưu lượng giữa các route cùng nhóm theo tỉ lệ. Tăng dần 10 → 50 → 100 khi tỉ lệ lỗi và độ trễ của route mới tốt bằng route cũ (xem metric theo route ở mục 4.5). Chia theo phần trăm ngẫu nhiên nghĩa là một người dùng có thể lúc gọi bản mới, lúc gọi bản cũ; nếu hai bản cho kết quả khác nhau một chút, người dùng sẽ thấy. Muốn mỗi người dùng cố định một bản, định tuyến theo header hoặc theo hash của user id thay cho `Weight`.

### 4.5 Quan sát gateway

Bối cảnh: gateway là chặng mọi request đi qua, nên nó là nơi tốt nhất để có cái nhìn tổng thể, và cũng là nơi cần theo dõi kỹ nhất.

Spring Cloud Gateway xuất metric `spring.cloud.gateway.requests` (qua Micrometer) với tag `routeId`, `status`, `outcome`. Các chỉ số nên có dashboard và cảnh báo:

| Chỉ số | Ý nghĩa |
|---|---|
| Tỉ lệ 5xx theo route | Service phía sau lỗi; route nào |
| Tỉ lệ 504 theo route | Upstream chậm hơn timeout |
| Tỉ lệ 429 | Rate limit đang chặn: tấn công, hay giới hạn đặt quá thấp |
| Tỉ lệ 401 tăng đột ngột | Khoá ký token đổi, hoặc client lỗi |
| Độ trễ p99 của chính gateway | Gateway có đang thành nút cổ chai không |
| CPU, bộ nhớ, số kết nối mở | Sức chứa của gateway |

So sánh độ trễ gateway đo được với độ trễ service tự đo: chênh lệch lớn nghĩa là thời gian bị mất ở gateway hoặc ở mạng giữa gateway và service.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều làm cửa ngõ, nơi mọi request đi qua, thành điểm yếu của cả hệ thống.

### 5.1 Tin header danh tính do client gửi

- **Triệu chứng:** người dùng xem được dữ liệu của người khác hoặc gọi được API quản trị bằng cách tự thêm header.
- **Nguyên nhân:** gateway chuyển nguyên `X-User-Id`, `X-Roles` client tự gửi; hoặc service mở ra ngoài, nhận request không qua gateway (mục 3.2).
- **Cách phát hiện:** test bảo mật gửi header giả qua gateway và gọi thẳng service từ ngoài mạng nội bộ; rà cấu hình network policy.
- **Cách sửa:** xoá rồi đặt lại mọi header danh tính ở gateway; service chỉ nhận lưu lượng từ gateway (mạng riêng, mTLS); service vẫn tự kiểm tra quyền trên dữ liệu.

### 5.2 Nhồi logic nghiệp vụ vào gateway

- **Triệu chứng:** gateway có hàng trăm route với filter tuỳ chỉnh đọc database, tính giá, gộp dữ liệu; mọi đội phải xếp hàng sửa gateway; một lỗi ở gateway làm sập mọi API.
- **Nguyên nhân:** gateway là chỗ "tiện" vì mọi request đều đi qua; dần dần thành monolith mới ở biên.
- **Cách phát hiện:** filter của gateway gọi database hoặc service nghiệp vụ; gateway được deploy nhiều hơn mọi service khác.
- **Cách sửa:** chuyển logic nghiệp vụ về service, logic gộp theo màn hình về BFF; gateway chỉ giữ việc chung (mục 2).

### 5.3 Timeout và retry sai ở gateway

- **Triệu chứng:** đơn hàng bị tạo hai lần dù khách chỉ bấm một lần; khi một service treo, mọi route khác cũng chậm.
- **Nguyên nhân:** gateway retry `POST` sau timeout; không đặt timeout (hoặc dùng mặc định rất dài) nên kết nối dồn ứ (mục 3.3).
- **Cách phát hiện:** log upstream có hai request cùng nội dung cách nhau đúng bằng timeout; số kết nối mở của gateway tăng vọt khi một service chậm.
- **Cách sửa:** timeout theo route ngắn hơn timeout client; chỉ retry method idempotent hoặc có idempotency key; giới hạn kết nối theo upstream.

### 5.4 Gateway là điểm hỏng duy nhất

- **Triệu chứng:** một lần deploy cấu hình gateway sai làm toàn bộ app không dùng được; gateway hết CPU trong đợt sale.
- **Nguyên nhân:** chỉ chạy một hoặc hai instance; cấu hình thay đổi không qua test; không theo dõi sức chứa.
- **Cách phát hiện:** load test qua gateway; diễn tập tắt một instance gateway lúc có tải.
- **Cách sửa:** nhiều instance trên nhiều vùng sẵn sàng (availability zone) sau load balancer; cấu hình route lưu trong Git, có test và rollout dần; autoscaling theo CPU và số kết nối.

:::pitfall Xác thực ở gateway không thay cho phân quyền ở service
Gateway kiểm tra được "token hợp lệ, của user 42", nhưng không biết "đơn hàng 1001 có thuộc user 42 không". Bỏ kiểm tra quyền trên dữ liệu ở service vì "gateway đã xác thực rồi" là nguồn gốc của lỗi IDOR: đổi id trong URL là xem được đơn của người khác.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại khi nào dùng từng thành phần ở cửa ngõ và chọn loại gateway nào.

**Chọn thành phần theo nhu cầu:**

| Nhu cầu | Thành phần |
|---|---|
| HTTPS, một địa chỉ, chia đường dẫn tĩnh | Reverse proxy (Nginx) hoặc load balancer L7 của cloud |
| Xác thực token, rate limit theo client, định tuyến động, canary | API gateway |
| Một API cho một màn hình, giảm số lần gọi từ mobile | BFF |
| mTLS, retry, quan sát giữa các service nội bộ | Service mesh hoặc thư viện trong service |

**Chọn loại gateway:**

| Loại | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Spring Cloud Gateway | Viết filter bằng Java, cùng hệ sinh thái Spring | Tự vận hành; filter phức tạp dễ thành logic nghiệp vụ | Đội Java, cần tuỳ biến |
| Gateway dựa trên Nginx/Envoy (Kong, Envoy Gateway...) | Hiệu năng cao, nhiều plugin sẵn | Tuỳ biến cần Lua/WASM hoặc plugin | Lưu lượng lớn, nhiều ngôn ngữ backend |
| Gateway quản lý của cloud (AWS API Gateway...) | Không vận hành, tích hợp IAM, WAF | Giới hạn kích thước/thời gian, chi phí theo request, phụ thuộc nhà cung cấp | Đội nhỏ, serverless |

**Cây quyết định nhanh:**

```text
Hệ thống có mấy backend công khai?
├─ Một (monolith)                 → load balancer/reverse proxy là đủ, xác thực trong ứng dụng
└─ Nhiều service
    ├─ Cần xác thực, rate limit, định tuyến theo API một chỗ → API gateway
    ├─ Mobile và web cần dữ liệu khác nhau, mạng chậm          → thêm BFF cho từng loại client
    └─ Giao tiếp nội bộ                                        → gọi trực tiếp (+ mesh nếu lớn), không vòng qua gateway
Luôn: xoá rồi đặt lại header danh tính, timeout theo route, không retry POST, nhiều instance
```

## 7. Góc phỏng vấn

Gateway thường xuất hiện trong sơ đồ của mọi bài system design. Người phỏng vấn muốn biết bạn đặt việc gì ở đó và vì sao.

:::interview "API gateway làm gì? Khác reverse proxy và load balancer thế nào?"
**Ý chính:**

1. Load balancer chia lưu lượng giữa các instance; reverse proxy nhận request thay backend (TLS, chuyển tiếp, cache tĩnh); API gateway là reverse proxy hiểu API.
2. Gateway làm việc chung cho mọi API: định tuyến theo đường dẫn/phiên bản, kết thúc TLS, xác thực token, rate limit theo client, giới hạn kích thước, request ID, log và metric theo route.
3. Gateway không làm logic nghiệp vụ và không thay phân quyền trên dữ liệu ở service.

**Điểm cộng:** nêu BFF cho mobile để giảm số lần gọi qua mạng chậm; xoá header danh tính client gửi; timeout theo route và không retry `POST`; gateway phải chạy nhiều instance vì là điểm hỏng chung.

**Câu trả lời bị trừ điểm:** "gateway là nơi đặt mọi logic chung, kể cả tính giá và gộp dữ liệu".
:::

:::interview "Màn hình chi tiết sản phẩm trên app cần dữ liệu từ 6 service. Bạn thiết kế API thế nào?"
**Trả lời:**

- Một BFF cho mobile cung cấp một API cho màn hình; BFF gọi song song 6 service trong datacenter.
- Phân phần bắt buộc (sản phẩm, giá) và phần phụ (gợi ý, đánh giá); phần phụ có timeout ngắn, lỗi thì bỏ trống.
- Trả đúng trường màn hình cần, ảnh cỡ điện thoại; có thể cache phần ít đổi.

**Lý do:** độ trễ mỗi lần đi về qua 4G lớn hơn trong datacenter hàng trăm lần; thời gian màn hình thành lời gọi chậm nhất thay vì tổng các lời gọi.

**Câu trả lời bị trừ điểm:** để app gọi 6 API tuần tự, hoặc nhồi việc gộp vào gateway dùng chung.
:::

## Key takeaways

- Reverse proxy chuyển tiếp và kết thúc TLS; API gateway thêm định tuyến theo API, xác thực, rate limit; BFF gộp API cho một loại client.
- Gateway chỉ làm việc chung cho mọi API; logic nghiệp vụ và phân quyền trên dữ liệu ở service.
- Luôn xoá rồi đặt lại header danh tính; chỉ tin IP do proxy tin cậy nối vào `X-Forwarded-For`.
- Timeout theo route, ngắn hơn timeout của client; không tự retry request không idempotent.
- Gateway là điểm hỏng chung: nhiều instance, cấu hình qua Git có test, theo dõi 5xx, 504, 429 theo route.
