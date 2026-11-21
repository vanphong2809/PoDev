---
id: art-redis-production-incidents
slug: redis-production-incidents
title: "Sự cố Redis trên production: post-mortem và cách sự cố lan rộng"
summary: "Vì sao sự cố Redis lan ra cả hệ thống: cache trống kéo sập database, Redis chậm giữ thread, dữ liệu mất lặng lẽ. Tám post-mortem với nguyên nhân gốc, hành động phòng ngừa và sai lầm khi xử lý."
topic: redis
subtopic: "Sự cố"
level: expert
readTimeMin: 31
tags: [redis, incident, post-mortem, cache-avalanche, failover, retry-storm, production]
updatedAt: 2026-11-14
relatedQuestions: [q-redis-35, q-redis-36]
relatedArticles: [redis-caching-patterns, redis-persistence, redis-replication-sentinel, redis-hot-key-big-key, redis-production-operations]
---

Các bài trước trong chủ đề này đều có mục sự cố gắn với một cơ chế. Bài này nhìn từ phía ngược lại: khi sự cố đã xảy ra trên production, nó lan ra sao, đội xử lý thế nào, và rút ra được gì. Phần lớn sự cố Redis nghiêm trọng không đến từ một lỗi duy nhất mà từ một chuỗi: một cấu hình mặc định, một giả định sai trong code, một hành động vội vàng lúc 2 giờ sáng. Hiểu chuỗi đó là thứ phân biệt Senior với người chỉ biết lệnh.

## 1. Tổng quan: sự cố Redis là gì và tại sao cần học từ post-mortem

Mục này giải thích vì sao Redis là điểm khởi đầu của nhiều sự cố lớn và post-mortem giúp gì.

### 1.1 Vấn đề cần giải quyết

Trong hai năm, ShopNow ghi nhận khoảng 20 sự cố mức nghiêm trọng có liên quan tới Redis. Khi xếp lại, chỉ 3 sự cố là Redis "chết" theo nghĩa đen. Còn lại là: Redis chậm vài giây làm treo thread của nhiều service; Redis trống sau khởi động lại làm database sập; dữ liệu mất hoặc sai mà không có lỗi nào được ghi lại; và vài sự cố do chính hành động khắc phục (chạy `FLUSHALL` để "làm sạch cache", khởi động lại Redis để "chữa chậm").

Mỗi sự cố được xử lý xong, nhưng cùng một kiểu sự cố lặp lại ở service khác vì bài học không được ghi lại và chia sẻ.

### 1.2 Post-mortem là gì

**Post-mortem** là tài liệu viết sau sự cố, trình bày **dòng thời gian**, **tác động**, **nguyên nhân gốc** và **các yếu tố góp phần**, **những gì làm tốt và chưa tốt**, và **hành động phòng ngừa** có người chịu trách nhiệm và hạn hoàn thành. Nguyên tắc **không đổ lỗi** (blameless): tìm điều kiện hệ thống cho phép lỗi xảy ra, không tìm người để trách, vì người trong cuộc chỉ kể thật khi không sợ bị phạt.

Phép so sánh: post-mortem giống **báo cáo điều tra tai nạn hàng không**: mục tiêu không phải tìm phi công có lỗi, mà tìm chuỗi điều kiện (thiết kế buồng lái, quy trình, thời tiết) để cả ngành không lặp lại.

### 1.3 Dùng để làm gì

- Biến một sự cố thành thay đổi cụ thể: cấu hình, code, cảnh báo, runbook.
- Phát hiện mẫu lặp lại giữa các đội (cùng kiểu sự cố ở service khác).
- Huấn luyện kỹ sư trực: đọc post-mortem cũ là cách học nhanh nhất về hệ thống.
- Trả lời câu hỏi phỏng vấn "kể một sự cố bạn từng xử lý" bằng một câu chuyện có cấu trúc.

### 1.4 Vì sao cần cấu trúc (và khi nào viết ngắn)

| Mức sự cố | Tài liệu | Ví dụ |
|---|---|---|
| Nghiêm trọng (người dùng bị ảnh hưởng rõ, mất tiền, mất dữ liệu) | Post-mortem đầy đủ, họp review | Database sập vì cache trống |
| Trung bình (ảnh hưởng ngắn, có đường lui) | Post-mortem rút gọn | Một shard chậm 2 phút |
| Nhỏ (phát hiện trước khi ảnh hưởng) | Ghi chú trong ticket | Cảnh báo bộ nhớ, đã xử lý |

Không cần post-mortem đầy đủ cho mọi cảnh báo; nhưng mọi sự cố ảnh hưởng người dùng nên có ít nhất dòng thời gian, nguyên nhân và một hành động.

### 1.5 Bài viết này đi qua những gì

- Cơ chế lan rộng: bốn kiểu hỏng của Redis, vòng phản hồi, vì sao chậm nguy hiểm hơn chết, dữ liệu mất lặng lẽ.
- Phương pháp viết post-mortem.
- Tám post-mortem của ShopNow (tình huống minh hoạ dựng từ các sự cố điển hình trong ngành).
- Những sai lầm hay gặp khi xử lý sự cố.
- Checklist phòng ngừa tổng hợp.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Post-mortem | Tài liệu phân tích sau sự cố | "Database sập ngày 12/3" |
| Blameless | Phân tích không đổ lỗi cá nhân | Tìm điều kiện hệ thống |
| Nguyên nhân gốc | Điều kiện mà nếu không có thì sự cố không xảy ra | Redis không có persistence |
| Yếu tố góp phần | Điều kiện làm sự cố nặng hơn hoặc kéo dài | Không có cảnh báo, retry không giới hạn |
| Blast radius | Phạm vi bị ảnh hưởng | Mọi service dùng chung một Redis |
| Vòng phản hồi (feedback loop) | Hậu quả làm nguyên nhân mạnh thêm | Timeout → retry → thêm tải |
| Retry storm | Nhiều client cùng thử lại, nhân tải | Database nhận gấp 3 lần truy vấn |
| Bulkhead | Giới hạn tài nguyên cho một phụ thuộc để lỗi không lan | Tối đa 50 truy vấn đồng thời tới database |
| MTTD / MTTR | Thời gian trung bình để phát hiện / khắc phục | 4 phút / 25 phút |
| Game day | Buổi diễn tập sự cố có kế hoạch | Tắt Redis trên staging |

Mô hình tư duy: **Redis hỏng theo bốn cách**: không truy cập được, chậm, trả dữ liệu sai, mất dữ liệu. Hai cách đầu ồn ào (có lỗi, có cảnh báo); hai cách sau lặng lẽ (người dùng phát hiện trước đội). Mỗi cách cần một loại phòng thủ khác nhau.

## 3. Cơ chế hoạt động

Mục này giải thích sự cố Redis lan ra hệ thống thế nào, rồi tới cách phân tích chúng.

### 3.1 Vì sao sự cố Redis có phạm vi lớn

1. **Phụ thuộc chung:** một Redis thường phục vụ nhiều service và nhiều tính năng (cache, session, rate limit, khoá). Một sự cố làm hỏng đồng thời những thứ tưởng không liên quan.
2. **Nằm trên đường đi nóng:** Redis được gọi ở gần như mọi request, nhiều lần mỗi request. Chậm 100 ms nhân với 10 lệnh mỗi request là chậm một giây.
3. **Che giấu năng lực thật của database:** khi cache hit 95%, database chỉ thấy 5% tải thật. Hệ thống "khoẻ" chỉ vì cache; năng lực thật của database chưa từng được thử.
4. **Tính năng an ninh phụ thuộc Redis:** rate limit, khoá idempotency, chống brute force. Redis lỗi thì phải chọn mở (mất bảo vệ) hay đóng (mất dịch vụ).

**Hệ quả thực tế:** đánh giá Redis như một phụ thuộc quan trọng ngang database: blast radius, đường lui cho từng tính năng, và năng lực của database khi không có cache.

### 3.2 Vòng phản hồi: cache trống kéo sập database

Khi Redis trống (khởi động lại không persistence, failover sang replica trống, `FLUSHALL` nhầm), chuỗi sự kiện điển hình:

1. Tỉ lệ hit từ 95% về 0%; database nhận gấp 20 lần tải bình thường.
2. Truy vấn chậm đi vì database quá tải; mỗi request giữ kết nối pool lâu hơn; pool cạn.
3. Request chờ pool, vượt timeout của client; client (app di động, service gọi tới) **thử lại**.
4. Mỗi lần thử lại là một truy vấn mới tới database đang quá tải; tải tăng thêm.
5. Request thành công hiếm hoi mới ghi lại vào cache; cache nóng lên rất chậm vì phần lớn request thất bại trước khi kịp ghi.
6. Hệ thống mắc kẹt ở trạng thái quá tải dù nguyên nhân ban đầu (Redis trống) đã qua.

Sơ đồ dưới cho thấy vòng lặp đó:

```flow
title: Redis trống sau khởi động lại: vòng phản hồi kéo sập database
actors: Client (app và service), Ứng dụng, Redis (trống), PostgreSQL
Client (app và service) -> Ứng dụng: 8.000 request mỗi giây | Bình thường hit 95%: database chỉ thấy 400 truy vấn mỗi giây.
Ứng dụng -> Redis (trống): GET ... | Miss 100%.
Ứng dụng -> PostgreSQL: 8.000 truy vấn mỗi giây | Gấp 20 lần bình thường.
PostgreSQL -> PostgreSQL: CPU 100%, truy vấn 40 ms thành 2 giây, pool cạn
Ứng dụng -x Client (app và service): timeout | Phần lớn request thất bại trước khi kịp ghi cache.
Client (app và service) -> Ứng dụng: thử lại ngay, 3 lần | Tải thật thành khoảng 20.000 request mỗi giây.
note PostgreSQL: Vòng lặp tự duy trì: cache không nóng lên được vì request không thành công
Ứng dụng -> Ứng dụng: bulkhead: tối đa 50 truy vấn đồng thời tới database, phần còn lại trả lỗi nhanh | Phá vòng lặp.
Ứng dụng -> Redis (trống): request thành công ghi cache, hit tăng dần 30%, 70%, 95% | Hệ thống hồi phục trong vài phút.
```

Phá vòng phản hồi cần can thiệp ở nhiều điểm: giới hạn số truy vấn đồng thời tới database (bulkhead), trả lỗi nhanh khi quá giới hạn (thay vì xếp hàng), retry có backoff và giới hạn ở client, gộp request trùng (mutex hoặc `sync = true`, bài 2.2), cache tầng một giữ một phần tải, và warm-up các key nóng trước khi mở lại toàn bộ lưu lượng.

**Hệ quả thực tế:** câu hỏi bắt buộc cho mọi hệ thống có cache: "Redis trống 5 phút thì sao?". Nếu câu trả lời là "database sập", hệ thống cần bulkhead và kế hoạch warm-up, kiểm chứng bằng game day.

### 3.3 Chậm nguy hiểm hơn chết

Redis chết thì client nhận lỗi kết nối ngay (connection refused), đi đường lui ngay. Redis **chậm** (lệnh chặn, fork, mạng nghẽn, swap) thì mỗi lệnh chờ tới timeout:

1. Mỗi request giữ một thread trong suốt thời gian chờ.
2. Với timeout 60 giây (mặc định Lettuce khi không cấu hình), 200 thread Tomcat bị giữ chỉ sau vài giây ở tải bình thường.
3. Service ngừng trả lời mọi request, kể cả request không dùng Redis (health check, API khác).
4. Load balancer hoặc Kubernetes đánh dấu pod không khoẻ, khởi động lại pod; pod mới lại kẹt.

Phòng thủ: timeout ngắn (vài trăm ms); bulkhead riêng cho lời gọi Redis (giới hạn số request đồng thời chờ Redis); circuit breaker mở khi tỉ lệ lỗi cao để trả lỗi nhanh hoặc đi đường lui mà không gọi Redis; health check không phụ thuộc Redis cho những gì không cần Redis.

**Hệ quả thực tế:** diễn tập kịch bản "Redis chậm 2 giây" quan trọng hơn kịch bản "Redis chết", vì nó lộ ra mọi timeout chưa cấu hình.

### 3.4 Dữ liệu mất hoặc sai mà không ai thấy

Ba nguồn mất dữ liệu lặng lẽ, không có lỗi nào được ghi:

- **Eviction:** key quan trọng bị xoá vì bộ nhớ đầy; ứng dụng coi như "không có" (bài 3.3).
- **Failover:** các lệnh ghi đã trả `OK` chưa kịp sang replica bị mất (bài 3.1).
- **Cache sai:** cache chứa dữ liệu cũ hoặc sai (race, rollback deploy) và được phục vụ tới khi hết TTL (bài 2.2).

Sơ đồ dưới là dòng thời gian một failover mất dữ liệu checkout, như được dựng lại trong post-mortem:

```flow
title: Dòng thời gian dựng lại: failover mất ảnh chụp giỏ hàng khi đặt hàng
actors: Khách hàng, Service checkout, Redis master cũ, Redis master mới
Khách hàng -> Service checkout: 21:04:10.120 bấm đặt hàng
Service checkout -> Redis master cũ: 21:04:10.125 HSET checkout:{42}:c-9f1 ... | Trả OK.
Redis master cũ -x Redis master mới: 21:04:10.130 master cũ mất mạng, lệnh chưa sang replica
Service checkout --> Khách hàng: 21:04:10.140 chuyển sang trang thanh toán
note Redis master mới: 21:04:16 Sentinel nâng replica (down-after 5 giây)
Khách hàng -> Service checkout: 21:04:40 thanh toán xong, quay lại
Service checkout -> Redis master mới: HGETALL checkout:{42}:c-9f1 | Trả rỗng: ảnh chụp giỏ đã mất.
Service checkout -x Khách hàng: "Phiên đặt hàng hết hạn" dù đã trừ tiền | Phát hiện qua khiếu nại, không qua cảnh báo.
note: Bằng chứng để dựng dòng thời gian: log ứng dụng có thời điểm, log Sentinel, offset replication
```

Phòng thủ cho loại sự cố này không nằm ở Redis mà ở thiết kế: dữ liệu không được mất có nguồn sự thật ở database; đối soát định kỳ giữa Redis và database; metric nghiệp vụ (tỉ lệ "phiên hết hạn sau thanh toán") có cảnh báo, vì metric kỹ thuật không thấy được.

**Hệ quả thực tế:** với mỗi loại dữ liệu trong Redis, viết ra "nếu mất thì ai phát hiện, sau bao lâu"; câu trả lời "khách hàng, sau vài giờ" là một rủi ro cần xử lý.

### 3.5 Phương pháp phân tích một sự cố

Quy trình ShopNow dùng cho post-mortem:

1. **Thu thập bằng chứng ngay khi xử lý:** thời điểm từng hành động, lệnh đã chạy, ảnh chụp dashboard, `INFO` và `SLOWLOG` của Redis lúc sự cố (chúng bị ghi đè nhanh), log Sentinel.
2. **Dựng dòng thời gian** theo giờ, phút, giây: lúc bắt đầu, lúc phát hiện, lúc bắt đầu xử lý, từng hành động, lúc hồi phục.
3. **Đo tác động:** số người dùng, số request lỗi, doanh thu, dữ liệu mất.
4. **Tìm nguyên nhân gốc** bằng cách hỏi "vì sao" liên tiếp cho tới khi gặp điều kiện hệ thống có thể thay đổi (cấu hình, thiết kế, quy trình), không dừng ở "người X chạy nhầm lệnh".
5. **Liệt kê yếu tố góp phần:** cái gì làm sự cố nặng hơn, lâu hơn, phát hiện muộn hơn.
6. **Hành động:** mỗi hành động cụ thể, có người chịu trách nhiệm và hạn; phân loại phòng ngừa (không xảy ra lại), phát hiện (biết sớm hơn), giảm nhẹ (ảnh hưởng nhỏ hơn).

**Hệ quả thực tế:** post-mortem tốt kết thúc bằng thay đổi kiểm chứng được (một cảnh báo mới bắn trong game day, một test mới chạy trong CI), không phải bằng "cần cẩn thận hơn".

### 3.6 Tính năng bảo vệ khi Redis lỗi: mở hay đóng

Rate limit, khoá idempotency, chống dò mật khẩu, giới hạn gửi OTP đều đọc ghi Redis ở mỗi request. Khi Redis không trả lời, code phải chọn:

1. **Fail-open (cho qua):** coi như chưa vượt giới hạn, xử lý request bình thường. Dịch vụ không gián đoạn, nhưng mất bảo vệ trong thời gian Redis lỗi: kẻ dò mật khẩu không bị chặn, request trùng có thể tạo hai đơn.
2. **Fail-closed (từ chối):** trả lỗi cho mọi request cần kiểm tra. An toàn, nhưng một sự cố Redis biến thành sự cố toàn bộ đăng nhập, thanh toán.
3. **Hạ cấp có kiểm soát:** chuyển sang giới hạn cục bộ trong từng instance (kém chính xác nhưng còn bảo vệ), hoặc sang kiểm tra ở database cho thao tác quan trọng.

ShopNow quyết định theo rủi ro của từng tính năng và ghi vào tài liệu trước khi có sự cố:

| Tính năng | Khi Redis lỗi | Lý do |
|---|---|---|
| Rate limit API công khai | Hạ cấp: giới hạn cục bộ mỗi instance | Vẫn chặn được bot thô, không làm sập dịch vụ |
| Chống dò mật khẩu | Hạ cấp: giới hạn cục bộ + CAPTCHA cho mọi lần đăng nhập sai | Không được mất hẳn bảo vệ |
| Gửi OTP | Đóng | Mỗi SMS tốn tiền; tạm dừng vài phút ít hại hơn bị lạm dụng |
| Khoá idempotency thanh toán | Kiểm tra ở bảng idempotency trong database | Không được tạo giao dịch trùng |
| Khoá idempotency tạo đơn | Mở, kèm ràng buộc duy nhất ở database | Database chặn đơn trùng ở tầng cuối |

Ba điều rút ra từ các sự cố: quyết định này phải có **trước** sự cố, vì lúc 2 giờ sáng không ai cân nhắc kỹ được; mỗi quyết định phải có **metric** riêng (số request được cho qua hoặc bị từ chối vì Redis lỗi) để biết bảo vệ đã mất bao lâu; và lựa chọn mặc định của thư viện (thường là ném exception, tức fail-closed ngoài ý muốn) phải được kiểm tra trong game day.

**Hệ quả thực tế:** liệt kê mọi tính năng bảo vệ dựa trên Redis, viết rõ chế độ khi Redis lỗi, và kiểm chứng bằng game day "Redis chậm 2 giây".

## 4. Sử dụng trong thực tế

Mục này trình bày tám post-mortem rút gọn của ShopNow. Đây là tình huống minh hoạ, dựng từ các kiểu sự cố phổ biến trong ngành, không phải sự cố công khai của một công ty cụ thể.

### 4.1 Post-mortem: Redis trống, database sập 22 phút

*Tác động:* 22 phút trang sản phẩm và tìm kiếm lỗi hoặc rất chậm; tỉ lệ đặt hàng giảm 70%.

*Dòng thời gian:* 14:02 máy chủ `redis-cache` (một node, không persistence) bị nhà cung cấp khởi động lại. 14:03 Redis lên lại, trống. 14:03 PostgreSQL CPU 100%. 14:05 cảnh báo tỉ lệ lỗi API. 14:09 đội tăng số pod ứng dụng từ 20 lên 40 (tình hình xấu hơn). 14:15 nhận ra vòng phản hồi, giảm pod về 20, bật cờ tính năng tắt khối "sản phẩm liên quan" (truy vấn nặng nhất). 14:19 chạy script warm-up 5.000 sản phẩm phổ biến. 14:24 hit ratio 85%, hồi phục.

*Nguyên nhân gốc:* database không chịu được tải khi cache trống, và không có cơ chế giới hạn tải tới database.

*Yếu tố góp phần:* Redis một node không persistence; client retry 3 lần không backoff; tăng pod làm tăng số kết nối và truy vấn đồng thời; script warm-up có sẵn nhưng không nằm trong runbook.

*Hành động:* bulkhead (semaphore 50) cho truy vấn catalog; retry có backoff và jitter, tối đa 2 lần; `redis-cache` có replica và Sentinel; RDB thưa để khởi động ấm; runbook "cache trống" có bước warm-up và cấm tăng pod; game day "Redis trống" mỗi quý.

Đoạn bulkhead được thêm vào service catalog:

```java
private final Semaphore dbPermits = new Semaphore(50);

public ProductView loadFromDatabase(long id) {
    if (!dbPermits.tryAcquire()) throw new ServiceBusyException();   // trả 503 nhanh thay vì xếp hàng
    try {
        return repository.findView(id).orElseThrow(() -> new ProductNotFoundException(id));
    } finally {
        dbPermits.release();
    }
}
```

Con số 50 tính từ năng lực đo được: PostgreSQL xử lý ổn định khoảng 50 truy vấn catalog đồng thời; vượt mức đó độ trễ tăng vọt. Trả 503 nhanh để client (có backoff) thử lại sau, trong khi các request được phép chạy kịp ghi cache.

### 4.2 Post-mortem: `KEYS *` trong job dọn dẹp

*Tác động:* 3 giây timeout toàn hệ thống mỗi đêm trong hai tuần, tới khi trùng giờ một đợt khuyến mãi đêm và gây 90 giây lỗi thanh toán.

*Nguyên nhân gốc:* job dọn session cũ dùng `KEYS session:*` trên Redis 25 triệu key; lệnh O(N) chặn luồng chính.

*Yếu tố góp phần:* lỗi 3 giây mỗi đêm không vượt ngưỡng cảnh báo (tỉ lệ lỗi tính trung bình 5 phút); không có cảnh báo trên `SLOWLOG`; ACL cho phép ứng dụng chạy `KEYS`.

*Hành động:* xoá job (session đã có TTL, job không cần thiết); ACL bỏ `@dangerous` cho mọi user ứng dụng; thu thập `SLOWLOG` mỗi phút và cảnh báo khi có lệnh trên 500 ms; cảnh báo tỉ lệ lỗi theo cửa sổ 1 phút cho các API quan trọng.

### 4.3 Post-mortem: fork bị OOM killer giết, master khởi động lại trống, replica bị xoá

*Tác động:* mất toàn bộ giỏ hàng (khoảng 180.000 giỏ) và hàng đợi hẹn giờ; 2 giờ khôi phục một phần từ bản sao lưu 6 giờ trước.

*Dòng thời gian:* 03:00 `redis-cart` (master 11 GB trên máy 16 GB, RDB bật) bắt đầu `BGSAVE` đúng lúc job nhập giá chạy, ghi nhiều. 03:01 copy-on-write đẩy bộ nhớ vượt RAM, OOM killer giết process Redis. 03:01:05 systemd khởi động lại Redis. Persistence của master vừa bị đổi sang tắt tuần trước "để giảm độ trễ fork", nên master lên lại trống. 03:01:08 replica kết nối lại, full sync theo master trống, xoá dữ liệu của mình. Sentinel không failover vì master chỉ vắng 5 giây.

*Nguyên nhân gốc:* master không persistence nhưng được tự khởi động lại, cấu hình được tài liệu Redis cảnh báo rõ là nguy hiểm.

*Yếu tố góp phần:* `maxmemory` quá sát RAM; `vm.overcommit_memory` mặc định; THP bật; job ghi nặng trùng giờ lưu RDB; thay đổi cấu hình persistence không qua review.

*Hành động:* bật lại AOF trên master; tắt tự khởi động lại của master (để Sentinel failover trước); `maxmemory` 10 GB, cấu hình kernel chuẩn; mọi thay đổi cấu hình Redis qua Git và review với checklist có mục "master không persistence + tự khởi động lại"; sao lưu RDB mỗi giờ từ replica; game day khôi phục từ bản sao lưu.

### 4.4 Post-mortem: failover mất ảnh chụp giỏ hàng khi đặt hàng

*Tác động:* 37 khách bị trừ tiền nhưng thấy "phiên đặt hàng hết hạn"; hoàn tiền thủ công, khiếu nại trên mạng xã hội.

*Nguyên nhân gốc:* ảnh chụp giỏ hàng khi đặt hàng (dữ liệu không được mất) chỉ lưu trong Redis; replication bất đồng bộ làm mất các ghi cuối khi failover (dòng thời gian ở mục 3.4).

*Yếu tố góp phần:* không có metric nghiệp vụ cho "phiên hết hạn sau thanh toán"; luồng thanh toán không kiểm tra lại với database.

*Hành động:* ảnh chụp checkout ghi vào PostgreSQL (nguồn sự thật), Redis chỉ làm bản đọc nhanh; `WAIT 1 200` cho các ghi còn ở Redis với đường lui ghi database (bài 3.1); metric và cảnh báo cho trạng thái "đã trả tiền nhưng không tìm thấy phiên"; job đối soát giao dịch thanh toán với đơn hàng mỗi 5 phút.

### 4.5 Post-mortem: eviction xoá session giữa lúc thanh toán

*Tác động:* khoảng 4.000 người bị đăng xuất trong 40 phút buổi tối chạy chiến dịch.

*Nguyên nhân gốc:* session và cache chung một instance `allkeys-lru`; chiến dịch làm cache tăng nhanh, eviction xoá session ít hoạt động.

*Yếu tố góp phần:* cảnh báo `evicted_keys` chỉ ở mức thông tin vì "cache evict là bình thường"; không ai biết instance còn chứa session.

*Hành động:* tách `redis-session` riêng (`volatile-lru`, cảnh báo key không TTL); cảnh báo `evicted_keys` mức nghiêm trọng cho instance không phải cache; tài liệu liệt kê loại dữ liệu trên từng instance, cập nhật khi thêm tính năng (bài 3.3).

### 4.6 Post-mortem: script Lua chạy 40 giây sau một sự cố khác

*Tác động:* 40 giây Redis trả `BUSY` cho mọi lệnh, ngay sau khi một sự cố database 2 giờ vừa được khắc phục.

*Dòng thời gian:* database bảo trì kéo dài 2 giờ, worker hàng đợi hẹn giờ tạm dừng; 1,8 triệu job tồn đọng trong sorted set. Khi worker chạy lại, script "dọn job quá hạn" lặp qua mọi phần tử quá hạn không giới hạn, chạy 40 giây trên luồng chính, không `SCRIPT KILL` được vì đã ghi.

*Nguyên nhân gốc:* vòng lặp trong script không có `LIMIT`, chỉ được test với vài trăm job.

*Hành động:* mọi `ZRANGEBYSCORE` trong script có `LIMIT 0 100` (bài 3.4); test hiệu năng script với 2 triệu phần tử tồn đọng; review script Lua có mục "độ phức tạp trường hợp xấu nhất"; cảnh báo kích thước hàng đợi tồn đọng.

### 4.7 Post-mortem: full resync lặp vô hạn, cụm chạy không replica 6 giờ

*Tác động:* không trực tiếp ảnh hưởng người dùng, nhưng 6 giờ `redis-cart` không có replica dùng được; nếu master chết lúc đó, mất toàn bộ dữ liệu từ bản sao lưu cuối.

*Nguyên nhân gốc:* dataset tăng lên 9 GB, tốc độ ghi giờ cao điểm 4 MB/s; full resync mất khoảng 3 phút, output buffer replica vượt giới hạn mặc định 256 MB, master ngắt, replica xin full resync lại, lặp mãi.

*Yếu tố góp phần:* không có cảnh báo cho `connected_slaves` (chỉ có cảnh báo master up); `repl-backlog-size` mặc định 1 MB làm mọi lần mất kết nối ngắn cũng thành full resync.

*Hành động:* `client-output-buffer-limit replica 1gb 256mb 120` và `repl-backlog-size 256mb` theo tính toán; cảnh báo `connected_slaves < 1` trong 2 phút và `sync_full` tăng; thêm vào checklist dung lượng: thời gian full resync phải nhỏ hơn thời gian output buffer chịu được.

### 4.8 Post-mortem: cache bẩn sau khi rollback deploy

*Tác động:* 35 phút trang sản phẩm lỗi 500 với khoảng 30% sản phẩm sau khi rollback một bản deploy.

*Dòng thời gian:* 10:00 deploy bản mới đổi cấu trúc `ProductView` (đổi `price` từ số thành object `{amount, currency}`), cùng tiền tố cache `catalog:v1:`. 10:12 phát hiện lỗi khác, rollback. Bản cũ đọc các key do bản mới ghi trong 12 phút, lỗi deserialization. 10:47 hết lỗi khi các key đó hết TTL.

*Nguyên nhân gốc:* thay đổi không tương thích của định dạng cache dùng chung tiền tố với phiên bản cũ; rollback không tính tới dữ liệu cache.

*Hành động:* quy tắc: thay đổi định dạng cache không tương thích thì đổi tiền tố phiên bản (`catalog:v2:`), để bản cũ và bản mới không bao giờ đọc key của nhau (bài 1.3); checklist rollback có mục "dữ liệu Redis do bản mới ghi"; test tương thích hai chiều cho định dạng cache trong CI (bản cũ đọc dữ liệu bản mới ghi và ngược lại).

### 4.9 Checklist phòng ngừa rút ra từ tám sự cố

| Nhóm | Mục | Từ sự cố |
|---|---|---|
| Thiết kế | Dữ liệu không được mất có nguồn sự thật ở database | 4.3, 4.4 |
| Thiết kế | Tách instance theo loại dữ liệu | 4.5 |
| Thiết kế | Tiền tố phiên bản cho định dạng cache | 4.8 |
| Bảo vệ | Bulkhead tới database, retry có backoff | 4.1 |
| Bảo vệ | ACL bỏ lệnh nguy hiểm; vòng lặp Lua có giới hạn | 4.2, 4.6 |
| Cấu hình | Persistence, kernel, `maxmemory` chừa RAM; không để master trống tự khởi động lại | 4.3 |
| Cấu hình | Backlog và output buffer replica theo tốc độ ghi | 4.7 |
| Phát hiện | Cảnh báo `SLOWLOG`, replica, eviction theo vai trò, metric nghiệp vụ | 4.2, 4.4, 4.5, 4.7 |
| Quy trình | Runbook cache trống, review thay đổi cấu hình, game day | 4.1, 4.3 |

### 4.10 Mẫu post-mortem

Mẫu ShopNow dùng cho mọi sự cố Redis, đủ ngắn để được viết thật:

```text
Tiêu đề: <một câu mô tả tác động>          Mức: nghiêm trọng / trung bình
Tác động: ai, bao nhiêu, bao lâu, tiền/dữ liệu mất
Dòng thời gian (giờ:phút:giây): bắt đầu, phát hiện, từng hành động, hồi phục
Phát hiện bằng: cảnh báo nào / khách hàng / tình cờ
Nguyên nhân gốc: điều kiện hệ thống (cấu hình, thiết kế, quy trình)
Yếu tố góp phần: điều làm sự cố nặng hơn, lâu hơn, phát hiện muộn hơn
Làm tốt: ...            Chưa tốt: ...            May mắn: ...
Hành động: [phòng ngừa | phát hiện | giảm nhẹ] mô tả, người phụ trách, hạn, cách kiểm chứng
```

Mục "May mắn" quan trọng hơn vẻ ngoài: nó ghi lại những điều đã giúp sự cố không tệ hơn mà không do thiết kế (sự cố xảy ra giờ thấp điểm, có người tình cờ đang trực), tức là những rủi ro vẫn còn nguyên. Mỗi hành động có cột "cách kiểm chứng" để tránh hành động mơ hồ.

## 5. Bẫy thường gặp và sự cố

Mục này nói về sai lầm **khi xử lý** sự cố, vì nhiều sự cố nặng thêm do chính hành động khắc phục.

### 5.1 Tăng số pod khi database đang quá tải

- **Triệu chứng:** sau khi tăng pod, tỉ lệ lỗi và độ trễ tăng thêm.
- **Nguyên nhân:** mỗi pod mới thêm kết nối và truy vấn đồng thời tới database đang là nút cổ chai.
- **Phát hiện:** số kết nối database và truy vấn đang chạy tăng theo số pod.
- **Khắc phục:** giảm pod về mức cũ, giới hạn tải bằng bulkhead hoặc rate limit.
- **Phòng ngừa:** runbook ghi rõ: tăng pod chỉ khi nút cổ chai là CPU ứng dụng; autoscaling không dựa trên độ trễ khi nút cổ chai ở phía sau.

### 5.2 `FLUSHALL` để "làm sạch cache bẩn"

- **Triệu chứng:** sau lệnh, database sập theo đúng kịch bản mục 3.2; session và dữ liệu không phải cache cũng mất.
- **Nguyên nhân:** xoá toàn bộ thay vì đúng tập key bẩn; instance còn chứa dữ liệu khác cache.
- **Phát hiện:** hit ratio về 0; `INFO keyspace` trống.
- **Khắc phục:** như sự cố 4.1.
- **Phòng ngừa:** ACL chặn `FLUSHALL`/`FLUSHDB`; xoá theo tiền tố bằng `SCAN` + `UNLINK`, hoặc đổi tiền tố phiên bản; runbook "cache bẩn" mô tả cách xoá có chọn lọc.

### 5.3 Khởi động lại Redis để chữa chậm

- **Triệu chứng:** Redis chậm vì một lệnh chặn hoặc fork; kỹ sư khởi động lại; Redis lên lại trống (hoặc mất vài phút nạp dữ liệu), sự cố chuyển thành "cache trống".
- **Nguyên nhân:** chưa xác định nguyên nhân chậm; khởi động lại không chữa nguyên nhân mà thêm hậu quả.
- **Phát hiện:** sau khởi động lại, nguồn gây chậm (job, client) quay lại.
- **Khắc phục:** tìm và dừng nguồn (`CLIENT KILL`, tắt job).
- **Phòng ngừa:** runbook bắt buộc chạy `SLOWLOG`, `LATENCY LATEST`, `CLIENT LIST` trước mọi hành động phá huỷ.

### 5.4 Chạy công cụ nặng trên master đang có sự cố

- **Triệu chứng:** trong lúc điều tra, `redis-cli --bigkeys` hoặc `MONITOR` trên master làm độ trễ tăng thêm.
- **Nguyên nhân:** công cụ quét toàn keyspace hoặc phát lại mọi lệnh, tạo tải trên chính node đang quá tải.
- **Phát hiện:** `CLIENT LIST` thấy client `scan` hoặc `monitor` của chính đội.
- **Khắc phục:** dừng công cụ; chạy trên replica.
- **Phòng ngừa:** runbook ghi rõ lệnh nào an toàn trên master đang quá tải (`INFO`, `SLOWLOG GET`, `LATENCY LATEST`, `CLIENT LIST`) và lệnh nào chỉ chạy trên replica.

### 5.5 Failover thủ công khi replica chưa đồng bộ xong

- **Triệu chứng:** sau `SENTINEL FAILOVER` để "chuyển khỏi master có vấn đề", dữ liệu thiếu nhiều hơn dự kiến.
- **Nguyên nhân:** replica đang full resync hoặc tụt xa; Sentinel vẫn nâng nó (hoặc lệnh `REPLICAOF NO ONE` được chạy tay).
- **Phát hiện:** `INFO replication` của replica trước khi failover: `master_link_status`, offset.
- **Khắc phục:** khôi phục phần thiếu từ nguồn khác nếu có.
- **Phòng ngừa:** runbook failover thủ công có bước kiểm tra offset và trạng thái replica.

### 5.6 Tắt persistence để giảm trễ mà quên hệ quả

- **Triệu chứng:** sau thay đổi, độ trễ tốt hơn; vài tuần sau master khởi động lại và xoá replica (sự cố 4.3).
- **Nguyên nhân:** giải quyết triệu chứng (trễ do fork) bằng thay đổi có rủi ro lớn hơn, không qua review.
- **Phát hiện:** chỉ khi sự cố xảy ra.
- **Khắc phục:** khôi phục từ bản sao lưu.
- **Phòng ngừa:** mọi thay đổi cấu hình Redis qua review với checklist hệ quả; giải quyết trễ fork bằng kernel, kích thước instance, persistence trên replica có điều kiện (bài 2.4).

## 6. Trade-off, so sánh và khi nào không dùng

| Biện pháp | Ngăn được | Chi phí |
|---|---|---|
| Bulkhead tới database | Database sập khi cache trống | Một phần request bị từ chối nhanh trong sự cố |
| Persistence + replica + Sentinel | Cache trống, mất dữ liệu khi máy chết | Tài nguyên, độ phức tạp, vẫn mất ghi cuối |
| Nguồn sự thật ở database | Mất dữ liệu nghiệp vụ | Thêm ghi database, độ trễ |
| Tách instance theo loại dữ liệu | Eviction xoá nhầm, blast radius lớn | Nhiều instance phải vận hành |
| ACL chặn lệnh nguy hiểm | `KEYS`, `FLUSHALL` do người hoặc code | Cấu hình, quản lý user |
| Game day | Mọi giả định chưa kiểm chứng | Thời gian đội, rủi ro nhỏ trên staging |

Không có biện pháp nào miễn phí; post-mortem giúp chọn biện pháp theo sự cố thật đã xảy ra thay vì theo nỗi lo chung chung.

## 7. Vận hành production

**Quy trình xử lý sự cố Redis tại ShopNow:**

1. **Phát hiện:** cảnh báo kỹ thuật (bài 4.2) và cảnh báo nghiệp vụ (tỉ lệ đăng nhập lỗi, tỉ lệ đặt hàng giảm, phiên hết hạn sau thanh toán).
2. **Phân vai:** một người chỉ huy (quyết định, không gõ lệnh), một người điều tra, một người liên lạc (thông báo nội bộ và khách hàng).
3. **Giảm tác động trước, tìm nguyên nhân sau:** cờ tính năng, đường lui, rate limit, chuyển đọc sang replica.
4. **Ghi lại mọi hành động** kèm thời điểm trong kênh sự cố; chụp `INFO`, `SLOWLOG`, `LATENCY LATEST`, `CLIENT LIST` ngay khi có thể.
5. **Hồi phục và theo dõi** ít nhất 30 phút sau khi chỉ số trở lại bình thường.
6. **Post-mortem** trong 3 ngày làm việc, review với các đội liên quan, theo dõi hành động tới khi xong.

**Game day hằng quý:** mỗi lần chọn một kịch bản từ các post-mortem cũ (cache trống, Redis chậm 2 giây, failover, bộ nhớ đầy), chạy trên staging với tải giả lập, đo MTTD và MTTR, kiểm tra runbook có đúng không. Kịch bản đã chạy trơn tru nhiều lần có thể chuyển lên production giờ thấp điểm.

**Chỉ số theo dõi chất lượng vận hành:** số sự cố liên quan Redis mỗi quý, MTTD, MTTR, tỉ lệ hành động post-mortem hoàn thành đúng hạn, số sự cố lặp lại cùng nguyên nhân (mục tiêu bằng 0).

## 8. Góc phỏng vấn

:::interview "Redis restart mất toàn bộ cache, database sập theo: phân tích và thiết kế lại thế nào?"
Phân tích vòng phản hồi: hit ratio về 0, database nhận gấp nhiều lần tải, truy vấn chậm, pool cạn, request timeout và bị retry, tải tăng thêm, cache không nóng lên được vì request thất bại trước khi ghi. Xử lý tức thời: giới hạn tải tới database (bulkhead, rate limit), tắt tính năng nặng, warm-up key nóng, không tăng pod. Thiết kế lại: Redis có replica và Sentinel, persistence để khởi động ấm, bulkhead và retry có backoff, gộp request trùng, cache tầng một, runbook và game day "cache trống" định kỳ để biết database chịu được bao nhiêu.
:::

:::interview "Kể một sự cố Redis trên production bạn từng gặp hoặc biết: nguyên nhân và cách phòng tránh."
Trả lời theo cấu trúc post-mortem: bối cảnh và tác động (bao nhiêu người, bao lâu), dòng thời gian ngắn, nguyên nhân gốc (điều kiện hệ thống, không phải "ai đó gõ nhầm"), yếu tố góp phần (thiếu cảnh báo, cấu hình mặc định), hành động phòng ngừa cụ thể và cách kiểm chứng. Ví dụ tốt: master không persistence tự khởi động lại xoá sạch replica; `KEYS *` trong job; failover mất ghi dữ liệu checkout. Điểm cộng: nói được mình đã học gì và thay đổi quy trình ra sao. Điểm trừ: câu chuyện không có số liệu hoặc kết thúc ở "cần cẩn thận hơn".
:::

## Key takeaways

- Redis hỏng theo bốn cách: không truy cập được, chậm, dữ liệu sai, dữ liệu mất; hai cách sau lặng lẽ và cần metric nghiệp vụ.
- Cache trống tạo vòng phản hồi kéo sập database; phá bằng bulkhead, retry có backoff, warm-up, không tăng pod.
- Chậm nguy hiểm hơn chết: timeout ngắn, bulkhead và circuit breaker cho lời gọi Redis.
- Nhiều sự cố nặng thêm do hành động khắc phục: `FLUSHALL`, khởi động lại, công cụ nặng trên master.
- Post-mortem không đổ lỗi, kết thúc bằng hành động kiểm chứng được; game day định kỳ từ chính các sự cố cũ.
