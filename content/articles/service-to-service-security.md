---
id: art-service-to-service-security
slug: service-to-service-security
title: "Bảo mật service-to-service: zero trust, mTLS, SPIFFE và token exchange"
summary: "Bảo mật giữa các microservice: zero trust, danh tính workload bằng mTLS và SPIFFE/SPIRE, service mesh, client credentials, truyền danh tính người dùng bằng token exchange và kiểm tra token ở gateway lẫn từng service."
topic: security
subtopic: "Chuyên gia"
level: expert
readTimeMin: 34
tags: [zero-trust, mtls, spiffe, spire, service-mesh, istio, token-exchange, microservices]
updatedAt: 2026-11-13
relatedQuestions: [q-security-06, q-security-31, q-security-32]
relatedArticles: [oauth2-pkce, https-tls-basics, cryptography-secrets, threat-modeling-secure-sdlc]
---

Khi hệ thống còn là một khối, câu hỏi "ai đang gọi" chỉ đặt ra ở cửa vào. Khi nó thành hàng chục service gọi nhau qua mạng, mỗi lời gọi nội bộ là một cửa vào mới, và mô hình "bên trong mạng là đáng tin" sụp đổ ngay khi một service bị chiếm. Bài này đi qua cách các hệ thống hiện đại trả lời hai câu hỏi ở **mọi** lời gọi: service nào đang gọi, và nó gọi thay mặt người dùng nào, với các công cụ mTLS, SPIFFE, service mesh và token exchange.

## 1. Tổng quan: vì sao lời gọi nội bộ cần được bảo vệ

Mục này trả lời: mô hình tin tưởng theo mạng hỏng ở đâu, zero trust thay nó bằng gì, và hai loại danh tính cần mang theo mỗi lời gọi.

### 1.1 Vấn đề cần giải quyết

**ShopNow** chạy khoảng 30 service trên Kubernetes. Mô hình ban đầu: gateway kiểm tra token người dùng, mọi thứ phía sau tin nhau vì "đã ở trong cluster". Một sự cố cho thấy những gì sai:

- Service gửi email marketing dùng một thư viện có lỗ hổng thực thi lệnh từ xa. Kẻ tấn công chiếm được pod, rồi gọi thẳng `POST http://payout-service.payments/internal/payouts` để tạo lệnh chi trả: endpoint nội bộ không yêu cầu xác thực.
- Một số service dùng chung **một API key tĩnh** cho lời gọi nội bộ; key nằm trong biến môi trường của 12 deployment, và có trong pod bị chiếm.
- Gateway kiểm tra token rồi chuyển tiếp với header `X-User-Id: 42`; các service phía sau tin header này. Từ pod bị chiếm, kẻ tấn công gửi `X-User-Id` bất kỳ để hành động thay mọi người dùng.
- Order service chuyển nguyên access token đầy đủ quyền của người dùng cho service phân tích; service phân tích ghi token vào log, nơi nhiều đội đọc được.

### 1.2 Zero trust là gì

**Zero trust** là nguyên tắc: **vị trí mạng không cấp quyền gì cả**. Mỗi request, kể cả giữa hai service trong cùng cluster, phải:

1. **Xác thực** bên gọi bằng một danh tính mạnh, ngắn hạn, khó giả mạo.
2. **Phân quyền** theo chính sách cụ thể: service A được gọi endpoint X của service B.
3. **Mã hoá** đường truyền.
4. **Ghi nhận** để phát hiện và điều tra.

Hai loại danh tính đi cùng một lời gọi nội bộ:

- **Danh tính workload**: "đây là `order-service` trong namespace `orders`", chứng minh bằng chứng chỉ (mTLS) hoặc token của chính service.
- **Ngữ cảnh người dùng**: "đang hành động thay khách 42, với quyền đọc đơn hàng", chứng minh bằng một token người dùng có phạm vi phù hợp.

Hình dung một toà văn phòng thông minh. Mô hình cũ là bảo vệ ở cổng chính, vào được sảnh là đi đâu cũng được. Zero trust là mọi cửa phòng đều quẹt thẻ, thẻ do phòng nhân sự cấp và tự hết hạn mỗi ngày, mỗi thẻ chỉ mở đúng các phòng cần cho công việc, và khi một nhân viên mang hồ sơ của khách hàng sang phòng khác, họ mang theo **giấy uỷ quyền của khách** ghi rõ việc được làm, không phải bản sao chìa khoá nhà của khách.

### 1.3 Dùng để làm gì

- **Giới hạn thiệt hại khi một service bị chiếm**: nó chỉ gọi được những gì chính sách cho phép, với danh tính của chính nó.
- **Loại bỏ bí mật tĩnh dùng chung** giữa các service.
- **Truyền danh tính người dùng an toàn** qua nhiều tầng, đúng phạm vi cần thiết.
- **Đáp ứng yêu cầu tuân thủ**: mã hoá nội bộ, kiểm soát truy cập, nhật ký.

### 1.4 Khi nào chưa cần đầy đủ

Một ứng dụng khối với một database không có lời gọi nội bộ để bảo vệ. Vài service do một đội quản lý, trong mạng riêng được kiểm soát chặt: bắt đầu bằng TLS nội bộ và client credentials là hợp lý. Service mesh và SPIFFE đáng chi phí khi số service và số đội đủ lớn, hoặc khi có yêu cầu tuân thủ rõ ràng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [OAuth2 và PKCE](oauth2-pkce) (client credentials), [HTTPS và TLS](https-tls-basics), [Mã hoá và quản lý bí mật](cryptography-secrets), [Giao tiếp giữa các service](system-design-communication).

- **Mục 2**: thuật ngữ.
- **Mục 3**: hai câu hỏi của mỗi lời gọi; mTLS; SPIFFE và SPIRE; service mesh; xác thực service ở tầng ứng dụng; truyền danh tính người dùng và token exchange; kiểm tra ở gateway hay ở service.
- **Mục 4**: Istio với mTLS bắt buộc và chính sách phân quyền, mTLS trong Spring Boot khi không có mesh, token exchange với Spring Security, kiểm tra ở service phía sau, cấu hình gateway, kiểm chứng.
- **Mục 5–7**: bẫy; so sánh; vận hành.
- **Mục 8**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Zero trust** | Không tin theo vị trí mạng; xác thực, phân quyền mọi request | Mọi lời gọi nội bộ qua mTLS và chính sách |
| **Workload identity** | Danh tính của một tiến trình, service | `order-service` trong namespace `orders` |
| **mTLS** | TLS hai chiều: cả client và server xuất trình chứng chỉ | Sidecar Envoy với chứng chỉ ngắn hạn |
| **SPIFFE ID** | URI định danh workload | `spiffe://shopnow.vn/ns/orders/sa/order-service` |
| **SVID** | Tài liệu chứng minh SPIFFE ID: chứng chỉ X.509 hoặc JWT | X.509-SVID hạn 1 giờ |
| **Attestation** | Xác minh workload là ai dựa trên thuộc tính của nó | Namespace, service account Kubernetes |
| **Service mesh** | Lớp hạ tầng xử lý mTLS, định tuyến, chính sách giữa service | Istio, Linkerd |
| **Token exchange** | Đổi token người dùng lấy token mới hẹp hơn cho đích khác | RFC 8693 |
| **`act` claim** | Ghi bên đang hành động thay người dùng | `"act": {"sub": "order-service"}` |
| **Confused deputy** | Service có quyền rộng bị lợi dụng làm việc mà bên gọi không được làm | Service phân tích dùng token người dùng gọi API thanh toán |

**Mô hình tư duy:** mỗi lời gọi nội bộ mang **hai tấm thẻ**: thẻ của service (ai đang gõ cửa) và giấy uỷ quyền của người dùng (thay mặt ai, được làm gì). Bên nhận kiểm tra cả hai, và quyết định dựa trên **giao** của hai quyền: service được phép gọi endpoint này **và** người dùng được phép làm việc này với đối tượng này.

## 3. Cơ chế hoạt động

Mục này đi qua cách xác lập danh tính workload (mTLS, SPIFFE, mesh), cách xác thực ở tầng ứng dụng, rồi tới cách truyền danh tính người dùng và nơi đặt các bước kiểm tra.

### 3.1 Hai câu hỏi của mỗi lời gọi nội bộ

Với lời gọi `order-service → payout-service: tạo lệnh chi trả cho người bán 12`, `payout-service` cần trả lời:

1. **Ai đang gọi?** Có đúng là `order-service` không, hay một pod bất kỳ trong cluster? Trả lời bằng **danh tính workload** đã được xác thực mật mã.
2. **Service đó có được gọi endpoint này không?** Chính sách: chỉ `order-service` và `settlement-job` được gọi `POST /internal/payouts`.
3. **Thay mặt ai, với quyền gì?** Nếu lời gọi bắt nguồn từ hành động của người dùng (người bán bấm "rút tiền"), cần biết người dùng đó và quyền của họ. Nếu là tác vụ hệ thống (job đối soát), không có người dùng, chỉ có danh tính service.
4. **Người dùng đó có quyền với đối tượng này không?** Người bán 12 chỉ rút được tiền của cửa hàng 12 (bài [Mô hình phân quyền](authorization-models)).

Mô hình cũ ở mục 1.1 chỉ trả lời câu 3, và trả lời bằng một header ai cũng giả được. Các mục tiếp theo xây dần câu trả lời cho cả bốn câu.

Hệ quả thực tế: thiết kế mỗi endpoint nội bộ với hai danh sách: **service nào** được gọi, và **quyền người dùng nào** được yêu cầu (hoặc ghi rõ "chỉ tác vụ hệ thống").

### 3.2 mTLS: TLS hai chiều

TLS thông thường chỉ xác thực **server** (bài [HTTPS và TLS](https-tls-basics)). **mTLS** thêm xác thực **client** ngay trong bắt tay:

1. Server gửi thêm thông điệp `CertificateRequest`, kèm danh sách CA mà nó tin.
2. Client gửi chứng chỉ của mình (`Certificate`) và chứng minh giữ khoá riêng bằng chữ ký trên dữ liệu bắt tay (`CertificateVerify`).
3. Server kiểm tra chuỗi chứng chỉ của client tới CA tin cậy, thời hạn, và **danh tính** ghi trong chứng chỉ (thường là URI trong SAN).
4. Kết quả: hai bên đều biết chắc đầu kia là ai, và kênh được mã hoá.

mTLS mạnh vì danh tính gắn với **khoá riêng không rời khỏi workload**, không phải một chuỗi có thể sao chép như API key. Khó khăn nằm ở vận hành: cấp chứng chỉ cho hàng trăm pod sinh ra và mất đi liên tục, xoay chúng thường xuyên, và phân phối danh sách CA tin cậy. Làm thủ công với chứng chỉ hạn một năm là công thức cho sự cố hết hạn và cho chứng chỉ bị lộ sống quá lâu.

Hệ quả thực tế: mTLS nội bộ chỉ khả thi khi **cấp và xoay chứng chỉ được tự động hoá** hoàn toàn, với thời hạn ngắn (vài giờ); đó là việc của SPIFFE/SPIRE hoặc service mesh.

### 3.3 SPIFFE và SPIRE: danh tính workload tự động

**SPIFFE** (Secure Production Identity Framework for Everyone, dự án của CNCF) chuẩn hoá danh tính workload:

- **SPIFFE ID**: URI dạng `spiffe://<trust-domain>/<đường dẫn>`, ví dụ `spiffe://shopnow.vn/ns/orders/sa/order-service`.
- **SVID**: tài liệu chứng minh SPIFFE ID. **X.509-SVID** là chứng chỉ có SPIFFE ID trong trường URI SAN, dùng cho mTLS; **JWT-SVID** là JWT có `sub` là SPIFFE ID, dùng khi không có mTLS end-to-end (qua load balancer tầng 7).
- **Trust bundle**: tập CA của một trust domain; các trust domain khác nhau có thể **liên kết** (federation) bằng cách trao đổi bundle.
- **Workload API**: workload lấy SVID của mình qua một Unix socket cục bộ, không cần bí mật ban đầu nào.

**SPIRE** là cài đặt tham chiếu: **SPIRE Server** là CA và nơi lưu quy tắc đăng ký; **SPIRE Agent** chạy trên mỗi node. Điểm then chốt là **attestation** (chứng thực) hai tầng:

```flow
title: Workload nhận X.509-SVID từ SPIRE và tự xoay trước khi hết hạn
actors: OrderService pod, SPIRE Agent, SPIRE Server
SPIRE Agent -> SPIRE Server: node attestation: token service account do Kubernetes ký (PSAT) | Chứng minh agent đang chạy trên node thật của cluster, nhận danh tính node.
OrderService pod -> SPIRE Agent: Workload API qua Unix socket: tôi cần SVID | Pod không mang bí mật nào; chỉ cần mount socket.
SPIRE Agent -> SPIRE Agent: workload attestation: hỏi kernel PID của bên gọi, hỏi kubelet pod đó thuộc namespace orders, service account order-service | Danh tính suy ra từ thuộc tính do hạ tầng xác nhận, không do pod tự khai.
SPIRE Agent -> SPIRE Agent: so với quy tắc đăng ký: ns=orders, sa=order-service ứng với spiffe://shopnow.vn/ns/orders/sa/order-service
SPIRE Agent -> SPIRE Server: xin ký chứng chỉ cho SPIFFE ID này (khoá riêng sinh tại node)
SPIRE Server --> SPIRE Agent: X.509-SVID hạn 1 giờ + trust bundle
SPIRE Agent --> OrderService pod: SVID, khoá riêng, bundle qua Workload API | Ứng dụng hoặc sidecar dùng ngay cho mTLS.
SPIRE Agent -> OrderService pod: khoảng nửa thời hạn: tự đẩy SVID mới qua luồng Workload API | Xoay liên tục, không ai phải nhớ gia hạn.
note: Pod bị xoá hoặc quy tắc đăng ký bị gỡ: không nhận SVID mới, SVID cũ hết hạn trong vòng 1 giờ
```

Vì sao cách này tốt hơn API key dùng chung:

1. **Không có bí mật ban đầu** nằm trong cấu hình: danh tính đến từ việc hạ tầng xác nhận "pod này thuộc service account này".
2. **Thời hạn ngắn và tự xoay**: lộ khoá riêng chỉ có tác dụng trong tối đa một giờ.
3. **Mỗi workload một danh tính**: chính sách và nhật ký nói đúng service nào làm gì; pod bị chiếm chỉ có danh tính của chính nó.

Hệ quả thực tế: danh tính của service gắn với **service account Kubernetes**; đặt mỗi service một service account riêng (không dùng `default`) là bước nền tảng, kể cả trước khi có SPIRE hay mesh.

### 3.4 Service mesh: mTLS và chính sách ở tầng hạ tầng

**Service mesh** (Istio, Linkerd) đặt một proxy cạnh mỗi workload (sidecar Envoy, hoặc proxy theo node trong chế độ ambient của Istio). Proxy chặn mọi lưu lượng vào và ra của pod, và:

1. **Lấy chứng chỉ danh tính** cho workload (Istio cấp chứng chỉ theo định dạng SPIFFE, `spiffe://cluster.local/ns/orders/sa/order-service`, xoay tự động, mặc định thời hạn 24 giờ), có thể tích hợp SPIRE làm nguồn cấp.
2. **Thiết lập mTLS** giữa các proxy; ứng dụng vẫn nói HTTP thường với proxy cục bộ của nó.
3. **Thực thi chính sách phân quyền** theo danh tính nguồn (*principal*), method, đường dẫn, và cả claim của JWT người dùng.
4. **Ghi metric và trace** cho mọi lời gọi, kể cả request bị từ chối.

Ưu điểm: ứng dụng không cần sửa code để có mTLS; chính sách tập trung, review được như code; áp dụng đồng đều cho mọi ngôn ngữ. Nhược điểm: thêm độ trễ (thường dưới vài mili-giây mỗi chặng), thêm tài nguyên cho proxy, thêm một hệ thống phức tạp phải vận hành và nâng cấp; và **ứng dụng không tự kiểm tra danh tính**, nên nếu mesh bị cấu hình sai (chế độ cho phép cả lưu lượng không mã hoá), lớp bảo vệ biến mất mà ứng dụng không biết.

Hệ quả thực tế: dùng mesh cho lớp **danh tính workload và chính sách service-tới-service**; vẫn để ứng dụng kiểm tra **token người dùng** và phân quyền theo đối tượng, vì mesh không biết đơn 7001 thuộc ai.

### 3.5 Xác thực service ở tầng ứng dụng

Khi không có mesh, hoặc khi lời gọi đi qua thành phần kết thúc TLS (load balancer tầng 7, hàng đợi), danh tính service được mang trong **token**:

1. **Client credentials** (bài [OAuth2](oauth2-pkce)): service xin access token từ authorization server, `sub` là client id của service, `aud` là service đích, scope hẹp. Xác thực client bằng **`private_key_jwt`** (service ký một JWT ngắn hạn bằng khoá riêng của nó) hoặc **mTLS** (RFC 8705) thay vì `client_secret` dùng chung, để không có bí mật tĩnh.
2. **JWT-SVID**: service lấy JWT-SVID từ SPIRE với `aud` là service đích; bên nhận kiểm tra bằng trust bundle. Không cần authorization server.
3. **Token có ràng buộc với chứng chỉ** (*certificate-bound token*, RFC 8705): access token chứa thumbprint của chứng chỉ client (`cnf.x5t#S256`); token bị đánh cắp không dùng được nếu không có khoá riêng của chứng chỉ đó.

Hệ quả thực tế: tránh API key tĩnh dùng chung cho lời gọi nội bộ (sự cố thứ hai ở mục 1.1). Mỗi service một danh tính, xin token ngắn hạn cho từng đích, và bên nhận kiểm tra `aud`.

### 3.6 Truyền danh tính người dùng: từ chuyển tiếp token tới token exchange

Khi người bán bấm "rút tiền", `order-service` cần gọi `payout-service` **thay mặt người bán đó**. Bốn cách, từ kém an toàn tới an toàn:

1. **Header tin cậy** (`X-User-Id`): gateway đặt, service phía sau tin. Bất kỳ ai gửi được request tới service đều giả được header (sự cố thứ ba ở mục 1.1). Chỉ chấp nhận được khi có mTLS **và** chính sách chỉ cho gateway gọi tới, **và** gateway xoá mọi header cùng tên từ request bên ngoài; vẫn yếu vì không có chữ ký.
2. **Chuyển tiếp nguyên access token** của người dùng: service phía sau kiểm tra chữ ký nên không giả được. Nhưng token có `aud` của API ban đầu (hoặc nhiều `aud`), có scope rộng, và đi qua mọi service trên đường; một service bị chiếm hay ghi log nhầm (sự cố thứ tư) là token dùng được cho **mọi** API mà token đó mở. Đây là tiền đề của tấn công **confused deputy**.
3. **Token nội bộ do gateway phát** (đôi khi gọi là "passport"): gateway kiểm tra token bên ngoài, phát một JWT nội bộ ngắn hạn có chữ ký của gateway, chứa danh tính người dùng và quyền; service phía sau kiểm tra chữ ký. Tốt hơn hẳn header, nhưng một token vẫn đi qua nhiều chặng.
4. **Token exchange** (RFC 8693): ở mỗi chặng cần thiết, service **đổi** token người dùng nhận được lấy một token **mới**, có `aud` là đúng service đích, scope thu hẹp, và claim **`act`** ghi service đang hành động thay người dùng.

```flow
title: Order service đổi token người dùng lấy token hẹp quyền cho payout service
actors: Gateway, OrderService, AuthServer, PayoutService
Gateway -> OrderService: POST /api/payouts/request, token người bán: aud=orders-api, scope=orders:read orders:write payouts:request | Gateway đã kiểm tra token và rate limit; mesh mTLS bảo vệ chặng này.
OrderService -> OrderService: kiểm tra token: aud=orders-api, scope payouts:request, người bán 12 sở hữu cửa hàng 12
OrderService -> AuthServer: token exchange: subject_token=token người bán, audience=payout-api, scope=payouts:create, xác thực bằng danh tính của OrderService | Client của OrderService chỉ được đổi lấy đúng audience và scope đã đăng ký.
AuthServer -> AuthServer: kiểm tra token gốc còn hạn, scope xin nằm trong scope gốc và chính sách của client | Không thể đổi lấy quyền mà người dùng không có.
AuthServer --> OrderService: token mới: sub=người bán 12, aud=payout-api, scope=payouts:create, act={sub: order-service}, hạn 5 phút
OrderService -> PayoutService: POST /internal/payouts kèm token mới, qua mTLS | Token này không dùng được ở API nào khác.
PayoutService -> PayoutService: mTLS: nguồn là order-service; token: aud=payout-api, act.sub=order-service, scope=payouts:create | Kiểm tra cả danh tính service lẫn danh tính người dùng.
PayoutService --> OrderService: 201, lệnh chi trả cho cửa hàng 12 | Nhật ký ghi: người bán 12, thông qua order-service.
```

Giá trị của token exchange:

- **Thu hẹp dần quyền** qua từng chặng: token tới `payout-service` chỉ làm được một việc, ở một nơi, trong 5 phút.
- **`aud` riêng cho mỗi đích**: token lộ ở một service không dùng được ở service khác.
- **Chuỗi trách nhiệm**: `act` (có thể lồng nhau qua nhiều chặng) cho biết người dùng nào, qua service nào; nhật ký và chính sách dùng được thông tin này ("chỉ chấp nhận khi `act.sub` là `order-service`").
- **Authorization server là điểm chính sách**: nó quyết định client nào được đổi lấy audience nào.

Cái giá: thêm một lời gọi tới authorization server ở mỗi chặng cần đổi (cache được theo token gốc và đích cho tới khi token mới gần hết hạn), và authorization server trở thành phụ thuộc trên đường đi của request.

Hệ quả thực tế: không phải lời gọi nào cũng cần token exchange. ShopNow dùng nó cho các lời gọi tới service nhạy cảm (thanh toán, chi trả, dữ liệu cá nhân); các lời gọi đọc dữ liệu công khai chỉ cần danh tính service.

### 3.7 Kiểm tra ở gateway hay ở từng service

Câu trả lời là **cả hai, với vai trò khác nhau**:

| Lớp | Kiểm tra | Lý do |
|---|---|---|
| Gateway / edge | Xác thực token từ bên ngoài (chữ ký, hạn, issuer), rate limit, kích thước request, xoá header nội bộ giả mạo | Chặn sớm lưu lượng rác, một chỗ cấu hình cho mọi API |
| Mesh / mTLS | Danh tính workload, service nào được gọi service nào | Chặn di chuyển ngang khi một service bị chiếm |
| Từng service | Kiểm tra lại token (đặc biệt `aud` của chính nó), scope cho từng endpoint, phân quyền theo đối tượng, quy tắc nghiệp vụ | Chỉ service biết dữ liệu và nghiệp vụ của mình; không tin rằng request chỉ có thể đến từ gateway |

Lý do service vẫn kiểm tra token dù gateway đã kiểm tra: (1) có những đường vào không qua gateway (service khác, job, công cụ gỡ lỗi); (2) cấu hình gateway có thể sai; (3) phân quyền theo đối tượng chỉ làm được ở service. Chi phí kiểm tra JWT tại chỗ rất nhỏ (kiểm tra chữ ký với khoá công khai đã cache, không gọi mạng).

Hệ quả thực tế: gateway là lớp **lọc thô**, không phải lớp **quyết định**. Mỗi service tự cấu hình resource server với `aud` của chính nó (bài [JWT](jwt-token-auth)), và chính sách mesh mặc định từ chối.

## 4. Sử dụng trong thực tế

Phần này dựng bảo mật nội bộ cho ShopNow: Istio với mTLS bắt buộc và chính sách theo danh tính, mTLS trong Spring Boot cho các service ngoài mesh, token exchange cho lời gọi chi trả, kiểm tra ở service đích, cấu hình gateway, và kiểm chứng.

### 4.1 Istio: mTLS bắt buộc và chính sách theo danh tính

```yaml
# Bắt buộc mTLS cho toàn mesh: từ chối lưu lượng không mã hoá
apiVersion: security.istio.io/v1
kind: PeerAuthentication
metadata:
  name: default
  namespace: istio-system
spec:
  mtls:
    mode: STRICT
---
# Mặc định từ chối trong namespace payments: policy ALLOW rỗng không khớp request nào
apiVersion: security.istio.io/v1
kind: AuthorizationPolicy
metadata:
  name: deny-by-default
  namespace: payments
spec: {}
---
# Chỉ order-service và settlement-job được tạo lệnh chi trả
apiVersion: security.istio.io/v1
kind: AuthorizationPolicy
metadata:
  name: payout-create
  namespace: payments
spec:
  selector:
    matchLabels:
      app: payout-service
  action: ALLOW
  rules:
  - from:
    - source:
        principals:
        - cluster.local/ns/orders/sa/order-service
        - cluster.local/ns/payments/sa/settlement-job
    to:
    - operation:
        methods: ["POST"]
        paths: ["/internal/payouts", "/internal/payouts/*"]
```

Các điểm quyết định:

1. **`STRICT` ở cấp mesh** (namespace `istio-system`): mọi workload chỉ nhận lưu lượng mTLS. Chuyển từ `PERMISSIVE` sang `STRICT` theo từng namespace, sau khi metric cho thấy không còn lưu lượng thường.
2. **Policy `spec: {}`** trong namespace là "từ chối mặc định": khi có ít nhất một policy ALLOW áp dụng cho workload, request không khớp quy tắc nào bị từ chối; policy rỗng bảo đảm điều đó cho mọi workload trong namespace.
3. **`principals`** là danh tính SPIFFE dạng rút gọn (trust domain `cluster.local`, namespace, service account); chỉ có ý nghĩa khi mTLS bắt buộc, vì danh tính đến từ chứng chỉ client.
4. **Pod marketing bị chiếm** (sự cố đầu tiên ở mục 1.1) giờ có danh tính `cluster.local/ns/marketing/sa/email-sender`, không nằm trong danh sách, nhận `403 RBAC: access denied` từ proxy trước khi request tới ứng dụng.
5. **Kiểm thử chính sách trước khi áp dụng**: Istio hỗ trợ `action: AUDIT` và chế độ thử qua công cụ; ShopNow áp dụng policy mới ở staging, theo dõi metric từ chối một ngày, rồi mới lên production.

### 4.2 mTLS trong Spring Boot cho service ngoài mesh

Vài service (job chạy trên máy ảo, service cũ) không nằm trong mesh. Chúng dùng X.509-SVID do SPIRE cấp, ghi ra file bởi `spiffe-helper`:

```yaml
# payout-service (phía server): yêu cầu chứng chỉ client
spring:
  ssl:
    bundle:
      pem:
        spiffe:
          reload-on-update: true
          keystore:
            certificate: file:/run/spiffe/svid.pem         # SVID của chính service, xoay mỗi giờ
            private-key: file:/run/spiffe/svid_key.pem
          truststore:
            certificate: file:/run/spiffe/bundle.pem       # trust bundle của shopnow.vn
server:
  port: 8443
  ssl:
    bundle: spiffe
    client-auth: need                                      # bắt buộc chứng chỉ client
```

```java
@Bean
SecurityFilterChain internal(HttpSecurity http) throws Exception {
    http.securityMatcher("/internal/**")
        .x509(x -> x.x509PrincipalExtractor(SpiffeIds::fromCertificate))     // lấy SPIFFE ID từ URI SAN
        .userDetailsService(id -> User.withUsername(id).password("").authorities(servicesAllowed(id)).build())
        .authorizeHttpRequests(a -> a
            .requestMatchers(HttpMethod.POST, "/internal/payouts/**").hasAuthority("SERVICE_PAYOUT_CREATE")
            .anyRequest().denyAll());
    return http.build();
}

final class SpiffeIds {
    static Object fromCertificate(X509Certificate cert) {
        try {
            for (List<?> san : cert.getSubjectAlternativeNames()) {
                if ((Integer) san.get(0) == 6 && ((String) san.get(1)).startsWith("spiffe://shopnow.vn/")) {
                    return san.get(1);                                         // loại 6 = URI
                }
            }
        } catch (CertificateParsingException ignored) { }
        throw new BadCredentialsException("Chứng chỉ không có SPIFFE ID hợp lệ");
    }
}
```

Các điểm quyết định:

1. **`client-auth: need`**: bắt tay thất bại nếu client không có chứng chỉ do trust bundle ký; request không tới được Spring.
2. **Danh tính lấy từ URI SAN**, không từ CN: SPIFFE quy định ID nằm trong URI SAN; trust domain được kiểm tra để chứng chỉ từ trust domain liên kết khác không được coi là service nội bộ.
3. **`servicesAllowed(id)`** ánh xạ SPIFFE ID sang authority theo một bảng cấu hình được review (ví dụ `spiffe://shopnow.vn/ns/orders/sa/order-service` có `SERVICE_PAYOUT_CREATE`).
4. **`reload-on-update`** nạp SVID mới mỗi giờ mà không khởi động lại (Spring Boot 3.2+). Phía client, `RestClient` dùng cùng bundle qua `RestClientSsl` (bài [HTTPS và TLS](https-tls-basics)).

### 4.3 Token exchange với Spring Security

`order-service` là client của authorization server với quyền token exchange (Spring Authorization Server hỗ trợ grant này từ bản 1.3, Spring Security phía client từ 6.3):

```yaml
spring:
  security:
    oauth2:
      client:
        registration:
          payout-exchange:
            provider: shopnow
            client-id: order-service
            client-authentication-method: private_key_jwt        # không có client_secret dùng chung
            authorization-grant-type: urn:ietf:params:oauth:grant-type:token-exchange
            scope: payouts:create
        provider:
          shopnow:
            issuer-uri: https://auth.shopnow.vn
```

```java
@Configuration
public class PayoutClientConfig {

    @Bean
    OAuth2AuthorizedClientManager authorizedClientManager(ClientRegistrationRepository registrations,
                                                          OAuth2AuthorizedClientRepository clients) {
        TokenExchangeOAuth2AuthorizedClientProvider exchange = new TokenExchangeOAuth2AuthorizedClientProvider();
        // mặc định lấy subject_token từ Authentication hiện tại (JwtAuthenticationToken của người bán)
        OAuth2AuthorizedClientProvider provider = OAuth2AuthorizedClientProviderBuilder.builder()
                .provider(exchange)
                .clientCredentials()
                .build();
        DefaultOAuth2AuthorizedClientManager manager = new DefaultOAuth2AuthorizedClientManager(registrations, clients);
        manager.setAuthorizedClientProvider(provider);
        return manager;
    }

    @Bean
    RestClient payoutClient(RestClient.Builder builder, OAuth2AuthorizedClientManager manager) {
        return builder.baseUrl("https://payout-service.payments.svc:8443")
                .requestInterceptor(new OAuth2ClientHttpRequestInterceptor(manager))
                .defaultRequest(r -> r.attributes(clientRegistrationId("payout-exchange")))
                .build();
    }
}
```

Các điểm quyết định:

1. **Subject token là token người bán** mà `order-service` đã nhận và kiểm tra; provider gửi nó trong `subject_token`, client tự xác thực bằng `private_key_jwt` (khoá riêng của `order-service` trong KMS hoặc kho bí mật).
2. **Audience của token mới**: Spring Authorization Server xác định từ tham số `audience` hoặc `resource` trong request, hoặc từ cấu hình của client; ShopNow cấu hình phía server để client `order-service` chỉ được đổi lấy audience `payout-api` và scope `payouts:create` (rút gọn: phần cấu hình chính sách trên authorization server được viết bằng một `OAuth2TokenCustomizer` và kiểm tra trong provider tuỳ chỉnh).
3. **Token mới được cache** theo người dùng và đích bởi `OAuth2AuthorizedClientRepository`, không đổi lại ở mỗi request trong 5 phút.
4. **Không có người dùng** (job đối soát): dùng registration `client_credentials` riêng, token có `sub` là service, và `payout-service` áp dụng chính sách khác cho trường hợp này.

### 4.4 Kiểm tra ở payout service

```java
@Bean
SecurityFilterChain payoutApi(HttpSecurity http) throws Exception {
    http.securityMatcher("/internal/payouts/**")
        .oauth2ResourceServer(rs -> rs.jwt(j -> j.decoder(payoutJwtDecoder())))
        .authorizeHttpRequests(a -> a
            .requestMatchers(HttpMethod.POST, "/internal/payouts/**")
                .access(AuthorizationManagers.allOf(
                    AuthorityAuthorizationManager.hasAuthority("SCOPE_payouts:create"),
                    actorIs("order-service", "settlement-job"))))
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
    return http.build();
}

private AuthorizationManager<RequestAuthorizationContext> actorIs(String... allowed) {
    Set<String> ok = Set.of(allowed);
    return (auth, ctx) -> {
        if (!(auth.get() instanceof JwtAuthenticationToken t)) return new AuthorizationDecision(false);
        Map<String, Object> act = t.getToken().getClaimAsMap("act");
        String actor = act != null ? (String) act.get("sub") : t.getToken().getSubject();   // không có act: service tự gọi
        return new AuthorizationDecision(ok.contains(actor));
    };
}
```

Các điểm quyết định:

1. **`payoutJwtDecoder()`** kiểm tra `aud = payout-api` (bài [JWT](jwt-token-auth)); token gốc của người bán (aud `orders-api`) bị từ chối ở đây, nên chuyển tiếp nguyên token là không thể.
2. **Hai điều kiện cùng lúc**: scope đúng **và** bên hành động là service được phép. Pod khác dù lấy được token người dùng ở đâu đó cũng không đổi được lấy token `payout-api` có `act` hợp lệ.
3. **Phân quyền theo đối tượng vẫn ở service**: số tiền, cửa hàng của người bán (`sub`), số dư khả dụng được kiểm tra trong logic nghiệp vụ.
4. **Nhật ký kiểm toán ghi cả `sub` và `act.sub`**: "người bán 12 yêu cầu chi trả 15 triệu, thông qua `order-service`".
5. **Lớp mTLS của mesh** vẫn chạy song song: kể cả khi token bị lộ, request chỉ tới được từ workload trong danh sách `principals`.

### 4.5 Gateway: lọc thô và xoá header nội bộ

```yaml
spring:
  cloud:
    gateway:
      default-filters:
        - RemoveRequestHeader=X-User-Id                 # không bao giờ tin header nội bộ từ bên ngoài
        - RemoveRequestHeader=X-Internal-Token
        - name: RequestSize
          args:
            maxSize: 1MB
      routes:
        - id: orders
          uri: lb://order-service
          predicates: [ "Path=/api/orders/**", "Path=/api/payouts/**" ]
          filters:
            - TokenRelay=                                 # chuyển tiếp token người dùng tới service đầu tiên
```

Các điểm quyết định:

1. **Xoá header nội bộ** ở mọi request từ ngoài vào, dù các service đã chuyển sang token: bất kỳ code cũ nào còn đọc `X-User-Id` sẽ không bị giả mạo từ internet.
2. **Gateway vẫn kiểm tra token** (resource server hoặc `oauth2Login` với BFF) và rate limit (bài [Distributed rate limiter](distributed-rate-limiter)); chỉ token hợp lệ đi tiếp.
3. **Chỉ chặng gateway → service đầu tiên** dùng token gốc của người dùng; mọi chặng sâu hơn tới service nhạy cảm dùng token exchange.
4. Từ phiên bản 2025.0 của Spring Cloud, cấu hình route của gateway WebFlux dùng tiền tố `spring.cloud.gateway.server.webflux`.

### 4.6 Kiểm chứng

1. **Di chuyển ngang bị chặn**: từ một pod debug trong namespace `marketing`, `curl -sk https://payout-service.payments.svc:8443/internal/payouts` phải nhận `403 RBAC: access denied` (có mesh) hoặc lỗi bắt tay TLS (không có chứng chỉ client).
2. **Token sai audience bị từ chối**: gửi token người bán gốc trực tiếp tới `payout-service`, kỳ vọng 401 `invalid_token`.
3. **Header giả bị xoá**: gửi `X-User-Id: 1` qua gateway, kiểm tra log của service phía sau không thấy header này.
4. **Xoay chứng chỉ**: theo dõi metric thời hạn còn lại của SVID trên mọi workload (không được giảm dưới nửa thời hạn), và thử dừng SPIRE Agent trên một node ở staging để thấy workload báo động trước khi chứng chỉ hết hạn.
5. **Chính sách như code**: các `AuthorizationPolicy` nằm trong repository, có test bằng công cụ phân tích cấu hình (`istioctl analyze`) trong CI, và mỗi thay đổi được review bởi đội sở hữu service đích.

### 4.7 Danh tính trên message bus: Kafka

Không phải mọi lời gọi giữa service là HTTP. Sự kiện `OrderPaid` đi qua Kafka tới `payout-service`; nếu bất kỳ ai ghi được vào topic `order-paid`, họ tạo được lệnh chi trả mà không cần gọi API nào. Zero trust áp dụng cả ở đây:

```properties
# server.properties của broker (rút gọn): chỉ nhận kết nối mTLS, phân quyền bằng ACL
listeners=SSL://0.0.0.0:9093
ssl.client.auth=required
ssl.truststore.location=/etc/kafka/spiffe-bundle.jks
authorizer.class.name=org.apache.kafka.metadata.authorizer.StandardAuthorizer
allow.everyone.if.no.acl.found=false
principal.builder.class=vn.shopnow.kafka.SpiffePrincipalBuilder
```

```bash
# chỉ order-service được ghi topic order-paid; chỉ consumer group của payout-service được đọc
kafka-acls.sh --bootstrap-server kafka:9093 --command-config admin.properties --add \
  --allow-principal "User:spiffe://shopnow.vn/ns/orders/sa/order-service" \
  --operation Write --topic order-paid
kafka-acls.sh --bootstrap-server kafka:9093 --command-config admin.properties --add \
  --allow-principal "User:spiffe://shopnow.vn/ns/payments/sa/payout-service" \
  --operation Read --topic order-paid --group payout-service
```

Các điểm quyết định:

1. **mTLS tới broker với SVID**, và một `KafkaPrincipalBuilder` tự viết lấy SPIFFE ID từ URI SAN làm tên principal (mặc định Kafka dùng DN của chứng chỉ). Thay thế được bằng SASL/OAUTHBEARER với token client credentials.
2. **`allow.everyone.if.no.acl.found=false`**: topic chưa có ACL thì không ai đọc ghi được, đúng nguyên tắc từ chối mặc định.
3. **ACL theo topic và theo hành động**: pod marketing bị chiếm không ghi được vào `order-paid`, dù vào được mạng của Kafka.
4. **Ngữ cảnh người dùng trong sự kiện là dữ liệu, không phải quyền**: `OrderPaid` chứa `sellerId`, `amount`, `orderId`; `payout-service` không tin "người gửi đã kiểm tra rồi" mà **tự kiểm tra lại** quy tắc nghiệp vụ (đơn có thật, đã thanh toán, số tiền khớp database của chính nó) trước khi tạo lệnh chi trả.
5. **Không đặt access token của người dùng vào message**: message được lưu lâu và đọc bởi nhiều consumer; token trong đó vừa hết hạn trước khi được xử lý, vừa là bí mật bị phát tán.

Kiểm chứng: từ một client có SVID của service không có ACL, ghi thử vào `order-paid`, kỳ vọng lỗi `TopicAuthorizationException`; metric số lần từ chối của authorizer được đưa vào cùng dashboard với từ chối của mesh ở mục 4.1.

## 5. Bẫy thường gặp và sự cố

### 5.1 Tin mạng nội bộ

- **Triệu chứng:** endpoint `/internal/**` không xác thực; một pod bị chiếm gọi được mọi thứ.
- **Cách phát hiện:** từ một pod bất kỳ thử gọi endpoint nội bộ của service khác.
- **Cách sửa:** mTLS bắt buộc, chính sách từ chối mặc định theo danh tính.

### 5.2 Header danh tính không có chữ ký

- **Triệu chứng:** service phía sau đọc `X-User-Id`, `X-Roles`.
- **Cách sửa:** token có chữ ký (token nội bộ hoặc token exchange); gateway xoá header từ bên ngoài.

### 5.3 Chuyển tiếp token đầy đủ quyền qua mọi chặng

- **Triệu chứng:** token người dùng xuất hiện trong log của service không liên quan; một service dùng nó gọi API khác.
- **Cách sửa:** `aud` riêng cho từng API, token exchange thu hẹp quyền, không ghi header `Authorization` vào log.

### 5.4 Mesh ở chế độ cho phép

- **Triệu chứng:** dashboard ghi "mTLS đã bật", nhưng một số lưu lượng vẫn đi dạng thường.
- **Nguyên nhân:** `PERMISSIVE` được để lại sau giai đoạn chuyển đổi; workload ngoài mesh vẫn gọi được.
- **Cách sửa:** `STRICT`, cảnh báo khi có lưu lượng không mã hoá, service tự kiểm tra token người dùng.

:::pitfall Một service account cho nhiều service
Nhiều deployment dùng chung service account `default` thì có chung danh tính; chính sách theo danh tính không phân biệt được chúng, và chiếm một là có quyền của tất cả. Mỗi service một service account riêng, không tự gắn token API của Kubernetes khi không cần (`automountServiceAccountToken: false`).
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cách xác thực service | Bí mật tĩnh | Vận hành | Ghi chú |
|---|---|---|---|
| API key dùng chung | Có | Thấp | Không phân biệt service, khó xoay; tránh |
| Client credentials với `client_secret` | Có, mỗi service một | Trung bình | Tốt hơn API key, vẫn phải xoay bí mật |
| Client credentials với `private_key_jwt` hoặc mTLS | Không | Trung bình | Khoá riêng trong KMS hoặc SVID |
| mTLS tự quản trong ứng dụng | Không (nếu có SPIRE) | Cao | Hợp với service ngoài mesh |
| Service mesh | Không | Cao (vận hành mesh) | Đồng đều, không sửa code; ứng dụng không tự kiểm tra danh tính |

| Truyền danh tính người dùng | Giả mạo được | Phạm vi nếu lộ | Chi phí |
|---|---|---|---|
| Header tin cậy | Có (nếu đường vào không bị khoá chặt) | Mọi người dùng | Thấp |
| Chuyển tiếp token gốc | Không | Mọi API mà token mở | Thấp |
| Token nội bộ của gateway | Không | API nội bộ trong thời hạn token | Trung bình |
| Token exchange | Không | Một API, một việc, vài phút | Thêm lời gọi tới authorization server |

Khi nào không đáng: hệ thống vài service do một đội vận hành, không có dữ liệu cực nhạy cảm; TLS nội bộ, mỗi service một client credentials, và resource server kiểm tra `aud` đã là bước tiến lớn so với "tin mạng nội bộ". Bổ sung mesh, SPIRE, token exchange theo mức rủi ro và quy mô.

## 7. Vận hành production

- **Giám sát danh tính**: thời hạn còn lại của chứng chỉ workload, tỉ lệ lỗi bắt tay mTLS, số request bị chính sách từ chối theo cặp nguồn và đích; đột biến từ chối có thể là tấn công hoặc một bản deploy làm sai chính sách.
- **SPIRE và control plane của mesh sẵn sàng cao**: chúng là nguồn cấp danh tính; sự cố kéo dài hơn thời hạn chứng chỉ là toàn hệ thống mất khả năng giao tiếp. Thời hạn SVID là cân bằng giữa rủi ro lộ khoá và khả năng chịu sự cố của SPIRE.
- **Xoay trust bundle (CA)**: thêm CA mới vào bundle trước, ký bằng CA mới sau, gỡ CA cũ khi mọi chứng chỉ cũ đã hết hạn; diễn tập ở staging.
- **Chính sách như code**: review bởi đội sở hữu service đích, chạy ở chế độ kiểm toán trước khi thực thi, có kế hoạch quay lại.
- **Ứng phó khi một workload bị chiếm**: gỡ quy tắc đăng ký SPIRE hoặc cô lập service account (không nhận chứng chỉ mới), thu hồi refresh token và client của service đó ở authorization server, thêm chính sách từ chối khẩn cấp, rồi điều tra bằng nhật ký có danh tính rõ ràng.
- **Độ trễ và tài nguyên**: đo chi phí sidecar (CPU, bộ nhớ, độ trễ p99 mỗi chặng); với service có lượng gọi rất lớn, cân nhắc chế độ ambient hoặc mTLS trong ứng dụng.

## 8. Góc phỏng vấn

:::interview "Bảo mật service-to-service: mTLS và workload identity (SPIFFE) hoạt động thế nào?"
mTLS là TLS hai chiều: server gửi `CertificateRequest`, client xuất trình chứng chỉ và ký dữ liệu bắt tay; hai bên xác thực lẫn nhau và mã hoá kênh. Khó khăn là cấp và xoay chứng chỉ cho workload thay đổi liên tục; SPIFFE chuẩn hoá danh tính (`spiffe://trust-domain/...`, X.509-SVID với ID trong URI SAN, JWT-SVID, trust bundle), SPIRE cài đặt: agent trên node được chứng thực bằng hạ tầng (token service account do Kubernetes ký), workload lấy SVID qua Workload API sau khi agent chứng thực nó bằng thuộc tính (namespace, service account), chứng chỉ hạn ngắn và tự xoay, không có bí mật ban đầu. Service mesh (Istio) dùng danh tính dạng SPIFFE để tự động mTLS và thực thi `AuthorizationPolicy` theo principal; ứng dụng vẫn phải kiểm tra token người dùng và phân quyền theo đối tượng.
:::

:::interview "Zero trust là gì? Truyền danh tính người dùng qua nhiều service thế nào (token exchange)?"
Zero trust: vị trí mạng không cấp quyền; mọi request được xác thực bằng danh tính mạnh và ngắn hạn, phân quyền theo chính sách, mã hoá, ghi nhận. Mỗi lời gọi nội bộ mang danh tính service và ngữ cảnh người dùng. Truyền người dùng: header không chữ ký giả được; chuyển tiếp token gốc làm lộ quyền rộng và gây confused deputy; token exchange (RFC 8693) đổi token người dùng lấy token mới với `aud` là đúng service đích, scope thu hẹp, hạn ngắn, claim `act` ghi service đang hành động; authorization server kiểm soát client nào được đổi lấy gì. Service đích kiểm tra `aud`, scope, `act`, cộng mTLS và phân quyền theo đối tượng.
:::

:::interview "Kiểm tra token ở API gateway hay ở từng service? Thiết kế xác thực cho hệ thống microservice."
Cả hai, vai trò khác nhau: gateway lọc thô (xác thực token bên ngoài, rate limit, kích thước, xoá header nội bộ giả); mesh hoặc mTLS kiểm soát service nào gọi service nào (chặn di chuyển ngang); từng service kiểm tra lại token với `aud` của chính nó, scope theo endpoint, phân quyền theo đối tượng, vì có đường vào không qua gateway và chỉ service biết dữ liệu của mình. Thiết kế: IdP và authorization server trung tâm, mỗi service một danh tính (service account, SVID, client riêng với `private_key_jwt`), token người dùng ngắn hạn, token exchange cho lời gọi tới service nhạy cảm, chính sách từ chối mặc định như code, nhật ký có cả `sub` và `act`.
:::

## Key takeaways

- Zero trust: không tin vị trí mạng; mỗi lời gọi nội bộ được xác thực, phân quyền, mã hoá và ghi nhận.
- Mỗi lời gọi mang hai danh tính: service đang gọi và người dùng được đại diện; quyết định dựa trên cả hai.
- mTLS với chứng chỉ ngắn hạn tự xoay (SPIFFE/SPIRE hoặc service mesh) thay cho API key tĩnh dùng chung.
- Không tin header danh tính và không chuyển tiếp token đầy đủ quyền; token exchange thu hẹp `aud`, scope, thời hạn và ghi `act`.
- Gateway lọc thô, mesh chặn di chuyển ngang, từng service kiểm tra `aud`, scope và quyền trên đối tượng.
- Chính sách từ chối mặc định, quản lý như code, có giám sát từ chối và quy trình cô lập workload bị chiếm.
