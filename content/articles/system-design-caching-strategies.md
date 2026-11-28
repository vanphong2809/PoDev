---
id: art-system-design-caching-strategies
slug: system-design-caching-strategies
title: "Chiến lược cache chuyên sâu: đọc ghi, nhất quán với database, invalidation và khoá nóng"
summary: "So sánh read-through, write-through, write-behind, write-around, refresh-ahead; race condition khiến cache giữ dữ liệu cũ mãi; xoá sau commit, phiên bản và CDC; cache âm, khoá nóng, cache nhiều tầng và làm nóng cache."
topic: system-design
subtopic: "Core"
level: intermediate
readTimeMin: 36
tags: [caching, write-through, write-behind, cache-invalidation, consistency, hot-key]
updatedAt: 2026-11-28
relatedQuestions: [q-system-design-63, q-system-design-64]
relatedArticles: [system-design-caching, system-design-data-storage, system-design-bloom-filter]
---

"Chỉ có hai việc khó trong khoa học máy tính: invalidation cache và đặt tên." Câu đùa nổi tiếng này (thường được gán cho Phil Karlton) đúng vì một lý do rất cụ thể: cache là một **bản sao** của dữ liệu, và mọi bản sao đều có thể lệch với bản gốc. Bài [Caching trong system design](system-design-caching) đã giới thiệu cache-aside, TTL và stampede; bài này đi sâu vào phần khó: các chiến lược đọc ghi khác nhau và đánh đổi của chúng, những race condition khiến cache giữ dữ liệu sai **mãi mãi** dù code trông đúng, và cách giữ cache nhất quán đủ dùng cho từng loại dữ liệu.

## 1. Tổng quan: chiến lược cache là gì và tại sao phải chọn có chủ đích

Mục này trả lời: các chiến lược cache khác nhau ở đâu, vì sao "đặt cache trước database" không đủ để có hệ thống đúng, và khi nào chiến lược đơn giản nhất là chiến lược tốt nhất.

### 1.1 Vấn đề cần giải quyết

**ShopNow** dùng Redis theo kiểu cache-aside cho trang sản phẩm: đọc cache, thiếu thì đọc database rồi ghi vào cache; khi admin sửa sản phẩm thì xoá khoá trong cache. Mọi thứ chạy tốt trong test. Trên production, bốn vấn đề xuất hiện:

- **Giá cũ sống mãi.** Sau khi admin đổi giá từ 199.000 lên 249.000 đồng, một số sản phẩm vẫn hiển thị giá cũ cho tới khi TTL 24 giờ hết, dù code đã xoá cache. Lỗi xảy ra ngẫu nhiên, khoảng một trên vài nghìn lần sửa, không tái hiện được trên máy dev.
- **Bộ đếm lượt xem mất số liệu.** Đội thử "write-behind": cộng lượt xem vào Redis rồi ghi xuống database mỗi phút. Một lần Redis khởi động lại, mất 40 phút lượt xem của mọi sản phẩm.
- **Mã sản phẩm không tồn tại làm database quá tải.** Một bot gọi `GET /products/{id}` với id ngẫu nhiên. Mọi request đều miss cache (vì sản phẩm không có), đều xuống database.
- **Một khoá nóng làm sập Redis.** Sản phẩm được quảng cáo trên trang chủ nhận 60.000 lượt đọc mỗi giây vào **một** khoá Redis; một node Redis đạt giới hạn CPU, mọi khoá khác trên node đó chậm theo.

### 1.2 Chiến lược cache là gì

**Chiến lược cache** trả lời ba câu hỏi:

1. **Đường đọc:** ai đọc database khi cache thiếu: ứng dụng (cache-aside) hay chính lớp cache (read-through)?
2. **Đường ghi:** khi dữ liệu đổi, ghi vào đâu trước và cache được cập nhật thế nào: xoá, ghi đè ngay (write-through), ghi cache trước rồi database sau (write-behind), hay bỏ qua cache (write-around)?
3. **Giữ mới:** dữ liệu trong cache hết hiệu lực lúc nào: TTL, xoá theo sự kiện, làm mới trước khi hết hạn (refresh-ahead), hay so phiên bản?

Năm chiến lược thường gặp:

| Chiến lược | Đọc | Ghi |
|---|---|---|
| **Cache-aside** (lazy loading) | App đọc cache; thiếu thì app đọc DB và ghi cache | App ghi DB, rồi xoá (hoặc ghi) cache |
| **Read-through** | App chỉ hỏi cache; cache tự nạp từ DB khi thiếu | (kết hợp với một chiến lược ghi) |
| **Write-through** | Như cache-aside/read-through | Ghi qua cache: cache và DB được ghi **cùng lúc** trong lời ghi |
| **Write-behind** (write-back) | Như trên | Ghi vào cache, trả lời ngay; DB được ghi **sau**, theo lô |
| **Write-around** | Như cache-aside | Ghi thẳng DB, không đụng cache; cache được nạp khi có lần đọc sau |
| **Refresh-ahead** | Cache tự làm mới mục sắp hết hạn trước khi có ai cần | (bổ sung cho các chiến lược trên) |

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới bảng giá viết tay ở quầy của một cửa hàng, còn giá chính thức nằm trong sổ của quản lý:

- **Cache-aside**: nhân viên nhìn bảng; không có thì lật sổ rồi chép lên bảng. Quản lý đổi giá thì xoá dòng trên bảng.
- **Write-through**: quản lý đổi giá thì sửa cả sổ lẫn bảng ngay lúc đó.
- **Write-behind**: quản lý sửa bảng trước, cuối ngày mới chép vào sổ. Nhanh, nhưng mất điện xoá bảng là mất thay đổi của cả ngày.
- **Write-around**: quản lý chỉ sửa sổ, không đụng bảng; bảng được chép lại lần sau có ai hỏi.

Phép so sánh đúng ở chỗ: luôn có một nơi là bản gốc (sổ), và mỗi chiến lược quyết định bảng được cập nhật lúc nào. Nó thiếu chi tiết quan trọng nhất của bài này: khi có **hai nhân viên** cùng lúc, một người vừa lật sổ đọc giá cũ, chưa kịp chép lên bảng thì quản lý đổi giá và xoá bảng, rồi người đó mới chép giá cũ lên. Bảng sai, và không ai xoá nữa. Đó chính là lỗi "giá cũ sống mãi" của ShopNow (mục 3.2).

**Vị trí trong hệ thống.**

```text
 Đường đọc:   App ──get──▶ Redis ──miss──▶ (app hoặc lớp cache) ──▶ PostgreSQL (nguồn sự thật)
 Đường ghi:   App ──▶ PostgreSQL ──commit──▶ xoá/cập nhật Redis  (trực tiếp, sau commit)
                         │
                         └──WAL──▶ CDC (Debezium) ──▶ consumer ──▶ xoá Redis   (gián tiếp, bền)
```

### 1.3 Dùng để làm gì

- **Dữ liệu đọc nhiều, đổi ít:** chi tiết sản phẩm, danh mục, cấu hình (cache-aside, TTL vừa, xoá khi đổi).
- **Dữ liệu cần mới ngay sau khi ghi:** hồ sơ người dùng hiển thị lại sau khi sửa (write-through hoặc xoá sau commit có kiểm tra).
- **Bộ đếm ghi rất nhiều, chấp nhận sai số nhỏ:** lượt xem, lượt thích (ghi vào Redis bằng lệnh nguyên tử, đồng bộ xuống DB theo lô có giới hạn mất mát).
- **Dữ liệu tốn kém để tính, cần luôn có sẵn:** trang chủ, bảng xếp hạng (refresh-ahead, làm nóng cache).
- **Bảo vệ database khỏi request không có kết quả:** cache âm cho id không tồn tại.

### 1.4 Vì sao chọn chiến lược nào (và khi nào không cache)

| Chiến lược | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Cache-aside + xoá khi ghi | Đơn giản, cache chỉ chứa thứ được đọc, cache lỗi thì vẫn đọc DB được | Race condition (mục 3.2); lần đọc đầu sau khi xoá luôn chậm | Mặc định cho hầu hết dữ liệu đọc nhiều |
| Write-through | Cache luôn có dữ liệu mới sau khi ghi | Mỗi lần ghi chậm hơn; ghi vào cache cả dữ liệu không ai đọc; vẫn có race nếu ghi đồng thời | Dữ liệu vừa ghi thường được đọc lại ngay |
| Write-behind | Ghi cực nhanh, gộp nhiều lần ghi thành một | Mất dữ liệu khi cache lỗi; DB trễ hơn cache; khó đối soát | Dữ liệu chấp nhận mất một phần (lượt xem) |
| Write-around | Không làm bẩn cache bằng dữ liệu ghi một lần | Lần đọc đầu luôn miss | Dữ liệu ghi nhiều, đọc ít (log, lịch sử) |
| Refresh-ahead | Không ai phải chờ miss với khoá nóng | Làm mới cả mục không còn ai đọc; phức tạp hơn | Khoá nóng, tính toán tốn kém |

**Khi nào không cache:**

- **Dữ liệu dùng cho quyết định ghi:** tồn kho khi đặt hàng, số dư khi trừ tiền. Cache cũ ở đây là bán vượt hoặc trừ sai.
- **Truy vấn đã đủ nhanh hoặc tỉ lệ trúng thấp:** mỗi người dùng một kết quả khác nhau, xem một lần. Cache chỉ tốn bộ nhớ và thêm một nơi có thể sai.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Caching trong system design](system-design-caching) (cache-aside, TTL, stampede, CDN). Bài [Chọn kho dữ liệu](system-design-data-storage) giúp hiểu khái niệm nguồn sự thật và dữ liệu dẫn xuất.

- **Mục 2**: thuật ngữ và mô hình tư duy "cửa sổ không nhất quán".
- **Mục 3**: các chiến lược ghi hoạt động thế nào, race condition của cache-aside, xoá sau commit và xoá hai lần, ghi có phiên bản, invalidation bằng CDC, cache âm, khoá nóng và cache nhiều tầng.
- **Mục 4**: sửa lỗi giá cũ của ShopNow bằng xoá sau commit cùng phiên bản, bộ đếm lượt xem an toàn, cache âm, chia khoá nóng, cache hai tầng, làm nóng cache trước giờ sale.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được vì sao cache-aside đơn giản vẫn có thể giữ dữ liệu sai mãi mãi, chọn được chiến lược cho từng loại dữ liệu, và biết đo xem cache lệch database bao lâu.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy về độ lệch giữa cache và database.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Invalidation** | Làm cho mục cache hết hiệu lực (xoá hoặc đánh dấu cũ) | `DEL product:42` |
| **Inconsistency window** | Khoảng thời gian cache có thể khác database | Từ lúc commit tới lúc xoá cache |
| **Stale read** | Đọc ra dữ liệu cũ từ cache | Giá 199.000 sau khi đã đổi |
| **Race condition** | Kết quả phụ thuộc thứ tự xen kẽ của các thao tác đồng thời | Đọc cũ ghi vào cache sau khi đã xoá |
| **Versioned write** | Chỉ ghi vào cache nếu phiên bản mới hơn bản đang có | Lua script so `version` |
| **CDC** (change data capture) | Đọc log thay đổi của database và phát thành sự kiện | Debezium đọc WAL của PostgreSQL |
| **Negative caching** | Cache cả kết quả "không tồn tại" | `product:999999 → NOT_FOUND`, TTL 60 giây |
| **Cache penetration** | Request cho khoá không bao giờ có, luôn xuyên qua cache xuống DB | Bot gọi id ngẫu nhiên |
| **Hot key** | Một khoá nhận lượng truy cập cực lớn | Sản phẩm trên trang chủ |
| **L1 / L2** | Cache trong tiến trình (Caffeine) / cache dùng chung (Redis) | Hai tầng cache |
| **Cache warming** | Nạp sẵn dữ liệu vào cache trước khi có lưu lượng | Trước giờ mở bán |

**Mô hình tư duy: mọi chiến lược đều có cửa sổ không nhất quán; câu hỏi là nó dài bao lâu và có đóng lại không.**

```text
 Thời gian:   commit DB ─────────────────────────────▶ cache phản ánh giá trị mới
              │◀──────── cửa sổ không nhất quán ──────▶│

 Tốt:   cửa sổ ngắn (mili giây) và LUÔN đóng (xoá sau commit, CDC, phiên bản)
 Tạm:   cửa sổ dài nhưng có giới hạn (chỉ dựa vào TTL)
 Tệ:    cửa sổ không bao giờ đóng tới khi TTL hết (race condition, TTL dài hoặc không có)

 Quy tắc an toàn: luôn có TTL làm giới hạn trên của cửa sổ, kể cả khi đã có invalidation.
```

TTL là **lưới an toàn cuối cùng**: mọi cơ chế invalidation đều có thể hỏng (mất message, bug, race), và TTL bảo đảm dữ liệu sai không sống quá một khoảng đã biết.

## 3. Cơ chế hoạt động

Mục này đi qua bảy cơ chế: các chiến lược ghi, race condition của cache-aside, xoá sau commit và xoá hai lần, ghi có phiên bản, invalidation bằng CDC, cache âm, và khoá nóng cùng cache nhiều tầng.

### 3.1 Các chiến lược ghi hoạt động thế nào

**Cache-aside, xoá khi ghi:**

1. Ghi vào database, commit.
2. Xoá khoá trong cache.
3. Lần đọc tiếp theo miss, đọc database, ghi giá trị mới vào cache.

Vì sao **xoá** thay vì **ghi đè** giá trị mới vào cache? Vì ghi đè có race giữa hai lần ghi đồng thời: lần ghi A commit giá 249.000, lần ghi B commit giá 259.000, nhưng B cập nhật cache trước A, rồi A ghi đè 249.000 lên cache: cache sai. Xoá là thao tác **giống nhau** bất kể thứ tự, nên hai lần xoá đồng thời không làm sai. Ngoài ra ghi đè buộc phải dựng lại giá trị cache (có thể gồm nhiều bảng) ở đường ghi.

**Write-through:**

1. Ứng dụng ghi qua một lớp cache (thư viện hoặc sản phẩm cache có chức năng này).
2. Lớp cache ghi database, rồi cập nhật mục cache, rồi mới trả lời.
3. Lần đọc sau luôn trúng cache.

Write-through giảm miss sau khi ghi nhưng không loại bỏ race giữa các lần ghi đồng thời nếu cập nhật cache không được tuần tự hoá theo khoá. Nó cũng ghi vào cache cả dữ liệu không ai đọc.

**Write-behind:**

1. Ứng dụng ghi vào cache, trả lời ngay.
2. Một tiến trình nền gom các thay đổi và ghi xuống database theo lô (mỗi vài giây/phút).
3. Đọc luôn từ cache (vì database có thể chưa có dữ liệu mới).

Sơ đồ dưới đây theo bộ đếm lượt xem của ShopNow với write-behind, và chuyện xảy ra khi Redis khởi động lại.

```flow
title: Write-behind cho lượt xem và lúc Redis mất dữ liệu
actors: Product API, Redis, Flusher (mỗi phút), PostgreSQL
Product API -> Redis: INCR views:42 | Mỗi lượt xem: một lệnh nguyên tử, rất nhanh.
Product API -> Redis: INCR views:42 (x 5.000 lần trong phút)
Flusher (mỗi phút) -> Redis: GETDEL views:42 = 5.001 | Lấy và xoá trong một lệnh: không đếm trùng.
Flusher (mỗi phút) -> PostgreSQL: UPDATE products SET views = views + 5001 | Gộp 5.001 lần ghi thành 1.
note: Phút tiếp theo, đã đếm được 3.200 lượt thì Redis khởi động lại (không có persistence)
Redis -x Flusher (mỗi phút): views:42 không còn | 3.200 lượt của phút đó mất hẳn.
Flusher (mỗi phút) -> PostgreSQL: không có gì để cộng
note: Mất tối đa một chu kỳ flush (+ dữ liệu chưa kịp ghi AOF) cho mỗi khoá; chỉ chấp nhận được với dữ liệu thống kê
```

Sơ đồ cho thấy write-behind đổi độ bền lấy tốc độ: lượng dữ liệu có thể mất bằng khoảng giữa hai lần flush. Với lượt xem, mất vài phút số liệu là chấp nhận được nếu được biết trước; với đơn hàng hay số dư, không bao giờ chấp nhận được. Đội ShopNow mất 40 phút số liệu vì chu kỳ flush được đặt 1 phút **nhưng** flusher đã bị lỗi âm thầm từ 39 phút trước: write-behind cần theo dõi độ trễ flush.

**Write-around:** ghi thẳng database, không đụng cache; nếu dữ liệu đó đang nằm trong cache thì vẫn phải xoá (nếu không thì đó là cache-aside có lỗi). Hợp với dữ liệu ghi mà hiếm khi đọc lại ngay (lịch sử đơn hàng cũ).

**Hệ quả thực tế:** mặc định là cache-aside với **xoá** sau khi ghi; write-through khi dữ liệu vừa ghi thường được đọc ngay; write-behind chỉ cho dữ liệu chấp nhận mất có giới hạn, kèm theo dõi.

### 3.2 Race condition khiến cache giữ dữ liệu cũ mãi

Đây là lỗi "giá cũ sống mãi" của ShopNow. Nó xảy ra khi một lần **đọc miss** và một lần **ghi** xen kẽ theo đúng thứ tự sau:

```flow
title: Cache-aside: lần đọc chậm ghi giá trị cũ vào cache sau khi đã xoá
actors: Request đọc (khách), PostgreSQL, Request ghi (admin), Redis
Request đọc (khách) -> Redis: GET product:42 | Miss (vừa hết TTL hoặc vừa bị xoá trước đó).
Request đọc (khách) -> PostgreSQL: SELECT ... price = 199.000 | Đọc giá trị CŨ. Thread bị chậm lại ngay sau đó (GC, CPU).
Request ghi (admin) -> PostgreSQL: UPDATE price = 249.000; COMMIT
Request ghi (admin) -> Redis: DEL product:42 | Xoá cache: lúc này cache đang trống, xoá không có tác dụng gì.
Request đọc (khách) -> Redis: SET product:42 = 199.000, TTL 24 h | Ghi giá trị cũ vừa đọc vào cache.
note: Cache giữ 199.000 cho tới khi TTL hết; không còn lần xoá nào nữa
Redis --> Request đọc (khách): mọi lần đọc sau trả 199.000 | Database đã là 249.000.
```

Các bước dẫn tới lỗi:

1. Request đọc miss và đọc database **trước** khi lần ghi commit: nó nhận giá trị cũ.
2. Request đọc bị chậm giữa lúc đọc database và lúc ghi cache (GC dừng, CPU bận, mạng chậm).
3. Request ghi commit và xoá cache **trong khoảng chậm đó**: lúc xoá, cache đang trống.
4. Request đọc ghi giá trị cũ vào cache.
5. Không có lần xoá nào sau đó; giá trị cũ sống tới hết TTL.

Điều kiện có vẻ hiếm (phải có miss đúng lúc, và đọc phải chậm hơn cả một lần ghi), nhưng với hàng trăm nghìn lần đọc mỗi phút và các khoá nóng vừa hết hạn, nó xảy ra thường xuyên đủ để nhận khiếu nại. Lỗi này **không** sửa được bằng cách đổi thứ tự "xoá cache rồi mới ghi database": khi đó lần đọc chen vào giữa hai bước sẽ đọc giá trị cũ (chưa commit) và ghi lại vào cache, còn tệ hơn.

**Hệ quả thực tế:** cache-aside thuần với TTL dài có thể giữ dữ liệu sai suốt thời gian TTL; cần thêm một trong các cơ chế ở mục 3.3–3.5, và TTL phải đủ ngắn để giới hạn thiệt hại khi các cơ chế đó cũng trượt.

### 3.3 Xoá sau commit và xoá hai lần

Hai cải tiến đơn giản, dùng được ngay:

**Xoá sau commit, không phải trong transaction.** Nếu `DEL` chạy **bên trong** method `@Transactional` (trước commit), có khoảng thời gian cache đã trống mà database chưa commit giá trị mới: lần đọc chen vào đọc giá trị cũ từ database và ghi lại vào cache. Xoá trong `@TransactionalEventListener(phase = AFTER_COMMIT)` hoặc `TransactionSynchronization.afterCommit` bảo đảm lúc xoá, database đã có giá trị mới. Bài [Caching trong system design](system-design-caching) có ví dụ này.

**Xoá hai lần có độ trễ** (delayed double delete): xoá ngay sau commit, rồi **xoá thêm một lần** sau một khoảng ngắn (ví dụ 500 ms – 1 giây). Lần xoá thứ hai dọn giá trị cũ mà một lần đọc chậm có thể đã ghi vào cache như sơ đồ ở mục 3.2, miễn là lần đọc đó chậm ít hơn khoảng trễ. Đây là cách giảm xác suất, không phải bảo đảm: lần đọc chậm hơn khoảng trễ vẫn gây lỗi. Lần xoá thứ hai thường được gửi qua một hàng đợi có độ trễ hoặc một scheduler, để không giữ thread của request.

**Hệ quả thực tế:** xoá sau commit là bắt buộc; xoá hai lần có độ trễ là cải tiến rẻ cho dữ liệu nhạy; muốn bảo đảm chặt hơn thì dùng phiên bản (mục 3.4).

### 3.4 Ghi có phiên bản

Cách loại bỏ race ở mục 3.2 một cách có bảo đảm: cho mỗi bản ghi một **phiên bản** tăng dần ở database, và chỉ cho phép ghi vào cache khi phiên bản mới **lớn hơn** phiên bản đang có trong cache.

1. Bảng `products` có cột `version` (tăng mỗi lần sửa; JPA có sẵn `@Version` cho optimistic locking).
2. Đường đọc miss: đọc dữ liệu **cùng** `version` từ database.
3. Ghi vào cache bằng một thao tác nguyên tử "so rồi ghi": nếu cache đang có `version` lớn hơn hoặc bằng thì bỏ qua; nếu không thì ghi. Trên Redis làm bằng một Lua script (Redis chạy script nguyên tử).
4. Đường ghi: thay vì chỉ xoá, ghi giá trị mới kèm `version` mới vào cache bằng cùng script (hoặc ghi một "bia mộ" (tombstone) có phiên bản mới, để lần đọc mang phiên bản cũ không ghi đè được).

Đã chạy thử trên Redis 7.4 với script "chỉ ghi nếu mới hơn": ghi phiên bản 7 thành công (trả 1), rồi thử ghi phiên bản 6 (lần đọc chậm mang dữ liệu cũ) bị từ chối (trả 0); cache giữ đúng giá trị của phiên bản 7.

Trong sơ đồ ở mục 3.2, lần đọc chậm mang `version = 6` (giá cũ); lần ghi đặt `version = 7` (giá mới) vào cache; khi lần đọc chậm cố ghi, script thấy 7 ≥ 6 và từ chối. Cache không thể bị ghi lùi.

Đánh đổi: thêm một cột, đường ghi phải cập nhật cache (không chỉ xoá), mọi lần ghi cache phải qua script. Đổi lại, cửa sổ không nhất quán đóng lại ngay khi đường ghi cập nhật cache, và không bao giờ mở lại vì một lần đọc chậm.

**Hệ quả thực tế:** dùng ghi có phiên bản cho dữ liệu mà hiển thị sai gây hậu quả (giá, trạng thái đơn hàng hiển thị); với dữ liệu ít nhạy, xoá sau commit cộng TTL vừa phải là đủ.

### 3.5 Invalidation bằng CDC

Xoá cache trong code ứng dụng có một điểm yếu: **mọi** đường ghi phải nhớ xoá. Một script sửa dữ liệu chạy tay, một service khác ghi vào cùng bảng, một job batch: đều dễ quên. Và nếu tiến trình chết giữa lúc commit và lúc xoá, lần xoá mất hẳn.

**CDC** đặt invalidation ở chỗ không thể quên: log thay đổi của database.

1. Debezium (hoặc công cụ CDC khác) đọc WAL của PostgreSQL qua logical replication.
2. Mỗi dòng `products` thay đổi thành một sự kiện trên Kafka (`before`, `after`, phiên bản/LSN).
3. Một consumer nghe sự kiện và xoá (hoặc cập nhật có phiên bản) khoá cache tương ứng.
4. Consumer commit offset **sau** khi xoá cache thành công; lỗi thì thử lại. Không mất lần xoá nào, kể cả khi consumer khởi động lại.

Mọi thay đổi, từ bất kỳ đâu (ứng dụng, script, service khác), đều đi qua WAL nên đều được phản ánh. Đổi lại, cửa sổ không nhất quán bằng độ trễ của chuỗi CDC (thường từ vài trăm mili giây tới vài giây), dài hơn xoá trực tiếp; và cần vận hành Debezium, Kafka. Nhiều hệ thống kết hợp: xoá trực tiếp sau commit (nhanh) **và** CDC (bền, bắt mọi đường ghi).

**Hệ quả thực tế:** CDC là cách bền nhất để giữ cache, search index và các kho dẫn xuất khác theo kịp database; bài [Transactional outbox](system-design-transactional-outbox) so sánh CDC với outbox.

### 3.6 Cache âm và cache penetration

Vấn đề thứ ba của ShopNow: request cho id không tồn tại **luôn** miss cache (vì không có gì để cache), nên luôn xuống database. Kẻ tấn công (hoặc bug của client) chỉ cần gửi id ngẫu nhiên là cache không bảo vệ được database.

Ba lớp phòng thủ:

1. **Cache âm** (negative caching): khi database trả "không có", vẫn ghi vào cache một giá trị đặc biệt (`NOT_FOUND`) với TTL **ngắn** (30–120 giây). Lần sau cùng id trúng cache. TTL ngắn để khi sản phẩm được tạo, nó xuất hiện sớm (hoặc đường tạo sản phẩm xoá khoá âm).
2. **Kiểm tra định dạng trước khi tra**: id ngoài khoảng hợp lệ, sai định dạng bị từ chối ngay ở API.
3. **Bloom filter** chứa mọi id tồn tại: nếu filter nói "chắc chắn không có", trả 404 mà không đụng cache hay database (bài [Bloom filter](system-design-bloom-filter)).

Cache âm có giới hạn: với id **ngẫu nhiên trên không gian rất lớn**, mỗi id chỉ được hỏi một lần, nên cache âm không giúp gì và còn làm đầy cache bằng các khoá vô ích. Trường hợp đó cần rate limit và Bloom filter.

**Hệ quả thực tế:** cache âm với TTL ngắn cho lỗi "không tìm thấy" lặp lại; Bloom filter và rate limit cho tấn công id ngẫu nhiên.

### 3.7 Khoá nóng và cache nhiều tầng

Một khoá Redis nằm trên **một** node (với Redis Cluster, một khoá thuộc đúng một slot của một node master). 60.000 lần đọc mỗi giây vào một khoá là 60.000 lệnh mỗi giây trên một node, cộng băng thông mạng nếu giá trị lớn (60.000 × 20 KB ≈ 1,2 GB/s). Thêm node không giúp gì cho một khoá.

Ba cách giảm tải cho khoá nóng:

1. **Cache trong tiến trình (L1)** trước Redis (L2): mỗi instance giữ bản sao trong bộ nhớ (Caffeine) với TTL rất ngắn (1–5 giây). 50 instance, mỗi instance chỉ hỏi Redis một lần mỗi vài giây cho khoá đó: từ 60.000 xuống khoảng 50 lần mỗi vài giây.
2. **Chia khoá** (key splitting): lưu N bản sao `product:42:r0` … `product:42:r7`, mỗi lần đọc chọn ngẫu nhiên một bản; tải chia cho 8 slot (nếu chúng rơi vào các node khác nhau). Đường ghi phải xoá/cập nhật cả N bản.
3. **Đọc từ replica** của Redis cho khoá nóng chỉ đọc.

L1 thêm một tầng có thể lệch: khi giá đổi, xoá ở Redis không xoá L1 của 50 instance. Có hai cách xử lý: chấp nhận độ cũ bằng TTL của L1 (vài giây), hoặc phát sự kiện invalidation qua Redis pub/sub để mọi instance xoá L1. Cửa sổ không nhất quán của hệ thống hai tầng là **tổng** của hai tầng.

**Hệ quả thực tế:** phát hiện khoá nóng bằng đo (`redis-cli --hotkeys` với chính sách LFU, hoặc thống kê phía client), xử lý bằng L1 TTL ngắn cho khoá đọc nhiều; không tối ưu sớm cho mọi khoá.

## 4. Sử dụng trong thực tế

Mục này sửa bốn vấn đề của ShopNow ở mục 1.1. Code dùng Java 21, Spring Boot 3.x, Spring Data Redis (`StringRedisTemplate`), Caffeine; script Lua đã chạy thử trên Redis 7.4.

### 4.1 Cache sản phẩm có phiên bản

Bối cảnh: vấn đề thứ nhất (giá cũ sống mãi). Bảng `products` đã có cột `version` (JPA `@Version`). Mọi lần ghi vào cache đi qua một script "chỉ ghi nếu mới hơn".

```text
-- set_if_newer.lua
-- KEYS[1] = khoá cache, ARGV[1] = version, ARGV[2] = JSON, ARGV[3] = TTL (giây)
local cur = redis.call('HGET', KEYS[1], 'v')
if cur and tonumber(cur) >= tonumber(ARGV[1]) then
  return 0                                    -- cache đang có bản mới hơn hoặc bằng: không ghi lùi
end
redis.call('HSET', KEYS[1], 'v', ARGV[1], 'data', ARGV[2])
redis.call('EXPIRE', KEYS[1], ARGV[3])
return 1
```

```java
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

@Component
class VersionedProductCache {
    private static final Duration BASE_TTL = Duration.ofMinutes(30);
    private final StringRedisTemplate redis;
    private final DefaultRedisScript<Long> setIfNewer;
    private final ObjectMapper json;

    VersionedProductCache(StringRedisTemplate redis, ObjectMapper json) {
        this.redis = redis;
        this.json = json;
        this.setIfNewer = new DefaultRedisScript<>();
        this.setIfNewer.setLocation(new ClassPathResource("redis/set_if_newer.lua"));
        this.setIfNewer.setResultType(Long.class);
    }

    Optional<ProductView> get(long id) {
        Object data = redis.opsForHash().get(key(id), "data");
        return Optional.ofNullable(data).map(d -> read((String) d));
    }

    void put(ProductView p) {                                    // dùng cho cả đường đọc miss và đường ghi
        long ttl = BASE_TTL.toSeconds() + ThreadLocalRandom.current().nextLong(0, 300);  // TTL có jitter
        redis.execute(setIfNewer, List.of(key(p.id())),
                String.valueOf(p.version()), write(p), String.valueOf(ttl));
    }

    private static String key(long id) { return "product:" + id; }
}
```

Dịch vụ đọc và ghi:

```java
@Service
class ProductReadService {
    ProductView get(long id) {
        return cache.get(id).orElseGet(() -> {
            ProductView fresh = repository.loadView(id);         // đọc cả version
            cache.put(fresh);                                   // không ghi đè được bản mới hơn
            return fresh;
        });
    }
}

@Service
class ProductWriteService {
    @Transactional
    public void updatePrice(long id, long priceVnd) {
        Product p = repository.findById(id).orElseThrow();
        p.setPriceVnd(priceVnd);                                // @Version tăng khi flush
        events.publishEvent(new ProductChanged(id));
    }
}

@Component
class ProductCacheUpdater {
    @TransactionalEventListener                                 // sau commit
    void on(ProductChanged e) {
        cache.put(repository.loadView(e.productId()));          // ghi bản mới (version mới) vào cache
    }
}
```

Các quyết định:

- **Đường ghi cập nhật cache thay vì xoá**, bằng cùng script có phiên bản: cửa sổ không nhất quán đóng ngay sau commit, và lần đọc chậm mang phiên bản cũ không ghi lùi được (sơ đồ mục 3.2 không còn xảy ra).
- **Cập nhật sau commit**: `loadView` đọc dữ liệu đã commit, nên phiên bản ghi vào cache là phiên bản thật.
- **TTL 30 phút cộng jitter tới 5 phút**: lưới an toàn nếu mọi cơ chế khác trượt; jitter để các khoá được nạp cùng lúc không hết hạn cùng lúc (giảm stampede).
- **Hash Redis có hai trường** `v` và `data` để script so phiên bản mà không phải giải mã JSON.

Nếu tiến trình chết sau commit mà trước khi `ProductCacheUpdater` chạy, cache giữ bản cũ tới hết TTL. Thêm CDC (mục 3.5) để bịt lỗ hổng này cho dữ liệu nhạy như giá.

**Cách kiểm chứng:** test tích hợp tái hiện race: chặn đường đọc sau khi đã đọc database (dùng `CountDownLatch` trong một bản test của repository), cho đường ghi commit và cập nhật cache, rồi thả đường đọc; khẳng định cache vẫn giữ giá mới. Trên production, một job lấy mẫu định kỳ so cache với database cho 1.000 sản phẩm ngẫu nhiên, đếm số lệch (mục 4.6).

### 4.2 Bộ đếm lượt xem không mất số liệu âm thầm

Bối cảnh: vấn đề thứ hai. Giữ write-behind (vì gộp hàng triệu lần ghi), nhưng giới hạn và **biết** được lượng có thể mất.

```java
import java.util.Set;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;

@Component
class ViewCounter {
    private final StringRedisTemplate redis;
    private final JdbcClient jdbc;

    void recordView(long productId) {
        redis.opsForValue().increment("views:" + productId);   // INCR: nguyên tử
        redis.opsForSet().add("views:dirty", String.valueOf(productId));
    }

    @Scheduled(fixedDelay = 15_000)                             // mỗi 15 giây
    void flush() {
        Set<String> dirty = redis.opsForSet().pop("views:dirty", 1_000);   // SPOP tối đa 1.000 khoá
        if (dirty == null) return;
        for (String id : dirty) {
            String count = redis.opsForValue().getAndDelete("views:" + id);   // GETDEL (Redis 6.2+)
            if (count == null) continue;
            jdbc.sql("update product_stats set views = views + :n where product_id = :id")
                .param("n", Long.parseLong(count)).param("id", Long.parseLong(id)).update();
        }
        metrics.lastFlushSucceededNow();                       // để cảnh báo khi flush ngừng chạy
    }
}
```

Các quyết định:

- **Chu kỳ 15 giây** thay vì 1 phút: lượng tối đa có thể mất khi Redis mất dữ liệu nhỏ hơn.
- **`GETDEL`** lấy và xoá trong một lệnh: lượt xem đến giữa hai bước không bị mất hay đếm trùng.
- **Redis có AOF** (`appendfsync everysec`): Redis khởi động lại thông thường chỉ mất tối đa khoảng 1 giây dữ liệu.
- **Metric "lần flush thành công gần nhất"** có cảnh báo khi quá 2 phút: sự cố 40 phút ở mục 1.1 là do flusher chết âm thầm.

Vẫn có một kẽ hở: `GETDEL` xong mà `UPDATE` lỗi thì số đã lấy ra bị mất. Với lượt xem, chấp nhận được và nên ghi log; với dữ liệu quan trọng hơn, dùng Redis Streams hoặc Kafka để có ack thay vì đếm trong một khoá. Đây đúng là giới hạn của write-behind: phù hợp với dữ liệu mà mất một phần nhỏ là chấp nhận được, và phải được ghi rõ trong thiết kế.

### 4.3 Cache âm cho sản phẩm không tồn tại

Bối cảnh: vấn đề thứ ba. Trả lời "không tồn tại" từ cache với TTL ngắn.

```java
private static final String NOT_FOUND = "__NF__";

Optional<ProductView> find(long id) {
    if (id <= 0 || id > maxKnownProductId.get()) return Optional.empty();   // ngoài khoảng: không tra

    Object data = redis.opsForHash().get("product:" + id, "data");
    if (NOT_FOUND.equals(data)) return Optional.empty();                    // cache âm trúng
    if (data != null) return Optional.of(read((String) data));

    Optional<ProductView> fresh = repository.findView(id);
    if (fresh.isPresent()) {
        cache.put(fresh.get());
    } else {
        redis.opsForHash().put("product:" + id, "data", NOT_FOUND);
        redis.expire("product:" + id, Duration.ofSeconds(60));               // ngắn: sản phẩm mới xuất hiện sớm
    }
    return fresh;
}
```

Khi tạo sản phẩm mới, đường ghi gọi `cache.put` với phiên bản đầu tiên, nên mục `NOT_FOUND` (không có trường `v`) bị ghi đè ngay. `maxKnownProductId` (cập nhật định kỳ từ `select max(id)`) chặn id quá lớn mà không đụng Redis. Với id ngẫu nhiên trong khoảng hợp lệ, kết hợp rate limit theo IP/người dùng ở gateway.

### 4.4 Khoá nóng: L1 Caffeine trước Redis

Bối cảnh: vấn đề thứ tư. Thêm cache trong tiến trình TTL 3 giây cho mọi đọc sản phẩm.

```java
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;

@Component
class TwoTierProductCache {
    private final Cache<Long, ProductView> l1 = Caffeine.newBuilder()
            .maximumSize(20_000)
            .expireAfterWrite(Duration.ofSeconds(3))             // độ cũ tối đa thêm 3 giây
            .build();
    private final VersionedProductCache l2;
    private final ProductRepository repository;

    ProductView get(long id) {
        return l1.get(id, k -> l2.get(k).orElseGet(() -> {      // Caffeine gom các lời gọi cùng khoá
            ProductView fresh = repository.loadView(k);
            l2.put(fresh);
            return fresh;
        }));
    }

    void evictLocal(long id) { l1.invalidate(id); }             // gọi khi nhận sự kiện qua pub/sub
}
```

Với 50 instance và TTL 3 giây, khoá nóng nhận tối đa khoảng 17 lần đọc mỗi giây ở Redis (50 / 3) thay vì 60.000. `l1.get(key, loader)` của Caffeine bảo đảm trong một instance chỉ một thread gọi loader cho một khoá tại một thời điểm, các thread khác chờ kết quả: chống stampede ở tầng L1.

Độ cũ tối đa giờ là độ cũ của Redis cộng 3 giây. Với giá sản phẩm, đội ShopNow chấp nhận được khi **hiển thị** (giá khi đặt hàng luôn tính lại từ database). Để giảm thêm, `ProductCacheUpdater` publish id lên kênh `product-invalidate`, mỗi instance gọi `evictLocal`; pub/sub có thể mất message, nên TTL 3 giây vẫn là giới hạn trên.

### 4.5 Làm nóng cache trước giờ sale

Bối cảnh: 20 giờ ngày 11/11, 500 sản phẩm khuyến mãi lên trang chủ cùng lúc. Nếu cache trống, lần mở đầu tiên của mỗi sản phẩm từ hàng nghìn người cùng lúc đổ xuống database.

```java
@Scheduled(cron = "0 50 19 11 11 *", zone = "Asia/Ho_Chi_Minh")     // 10 phút trước giờ mở bán
void warmUpFlashSaleProducts() {
    List<Long> ids = campaigns.productIdsStartingAt(flashSaleStart());
    for (List<Long> batch : partition(ids, 50)) {
        repository.loadViews(batch).forEach(l2::put);                  // nạp theo lô, không dồn database
        sleepQuietly(Duration.ofMillis(100));
    }
}
```

Làm nóng chạy **một lần** (job định kỳ có chống trùng như bài job nền), nạp theo lô có nghỉ để không tự tạo đợt tải. TTL của các khoá được làm nóng phải kéo qua hết giờ cao điểm (ví dụ 2 giờ cộng jitter), hoặc dùng refresh-ahead: một job làm mới các khoá này mỗi 10 phút trong suốt sự kiện, để chúng không bao giờ hết hạn đúng lúc đông người.

### 4.6 Đo độ lệch giữa cache và database

Bối cảnh: lỗi giá cũ ở mục 1.1 chỉ được phát hiện qua khiếu nại. Một job lấy mẫu biến nó thành metric.

```java
@Scheduled(fixedDelay = 300_000)                                   // mỗi 5 phút
void sampleConsistency() {
    List<Long> ids = repository.randomProductIds(1_000);
    int stale = 0;
    for (long id : ids) {
        var cached = l2.get(id);
        if (cached.isEmpty()) continue;                            // không có trong cache: không lệch
        var db = repository.loadView(id);
        if (cached.get().version() < db.version()) stale++;        // cache cũ hơn database
    }
    metrics.gauge("cache_stale_ratio", stale / (double) ids.size());
}
```

Cảnh báo khi tỉ lệ lệch vượt một ngưỡng nhỏ (ví dụ 0,1%) kéo dài: nghĩa là có đường ghi quên cập nhật cache, CDC bị trễ, hoặc race chưa được xử lý. Lưu ý một mẫu có thể lệch hợp lệ trong cửa sổ không nhất quán bình thường (vài trăm mili giây); ngưỡng và tần suất lấy mẫu phải tính tới điều đó. Chạy job trên replica và với số lượng mẫu vừa phải để không tạo tải.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều là code trông đúng, chạy đúng trong test, và sai trên production.

### 5.1 Ghi đè cache thay vì xoá khi có ghi đồng thời

- **Triệu chứng:** sau hai lần sửa liên tiếp gần nhau, cache giữ giá trị của lần sửa **trước**.
- **Nguyên nhân:** hai đường ghi cập nhật cache không theo thứ tự commit (mục 3.1).
- **Cách phát hiện:** so `version` trong cache với database sau các đợt sửa hàng loạt.
- **Cách sửa:** xoá thay vì ghi đè; hoặc ghi có phiên bản bằng script nguyên tử.

### 5.2 Đọc chậm ghi lại giá trị cũ sau khi đã xoá

- **Triệu chứng:** thỉnh thoảng (tỉ lệ rất nhỏ) dữ liệu cũ sống tới hết TTL dù code xoá cache đúng.
- **Nguyên nhân:** race giữa đọc miss và ghi (mục 3.2).
- **Cách phát hiện:** job lấy mẫu độ lệch (mục 4.6); log cho thấy khoá được `SET` sau `DEL` với dữ liệu cũ.
- **Cách sửa:** ghi có phiên bản; xoá hai lần có độ trễ; TTL vừa phải làm giới hạn trên.

### 5.3 Xoá cache bên trong transaction

- **Triệu chứng:** ngay sau khi sửa, cache bị nạp lại giá trị cũ; lỗi xảy ra thường xuyên hơn race ở 5.2.
- **Nguyên nhân:** `DEL` chạy trước commit; lần đọc chen vào đọc giá trị chưa commit (tức giá trị cũ) và ghi vào cache.
- **Cách phát hiện:** xem vị trí của lệnh xoá cache so với ranh giới `@Transactional`.
- **Cách sửa:** xoá trong `@TransactionalEventListener(AFTER_COMMIT)` hoặc `afterCommit`.

### 5.4 Write-behind cho dữ liệu không được mất

- **Triệu chứng:** sau sự cố Redis, đơn hàng, điểm thưởng, số dư thiếu; không đối soát được vì database không bao giờ nhận dữ liệu đó.
- **Nguyên nhân:** cache được dùng làm nơi ghi chính cho dữ liệu cần bền.
- **Cách phát hiện:** rà các luồng ghi vào Redis mà không có ghi tương ứng vào database trong cùng thao tác.
- **Cách sửa:** dữ liệu quan trọng ghi database trước (nguồn sự thật); write-behind chỉ cho thống kê, kèm theo dõi độ trễ flush.

:::pitfall Không có TTL vì "đã có invalidation"
Mọi cơ chế invalidation đều có lúc trượt: message bị mất, consumer lỗi, một script quên xoá, race condition. Không có TTL, dữ liệu sai sống mãi mãi tới khi ai đó phát hiện. Luôn đặt TTL làm giới hạn trên của độ cũ, kể cả khi đã có xoá theo sự kiện, CDC hay phiên bản.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại cách chọn chiến lược cho từng loại dữ liệu.

**Chiến lược ghi theo loại dữ liệu:**

| Dữ liệu | Chiến lược | Giữ mới | Độ cũ tối đa |
|---|---|---|---|
| Chi tiết sản phẩm, giá hiển thị | Cache-aside, ghi có phiên bản sau commit | + CDC, TTL 30 phút | Mili giây (thường), TTL (tệ nhất) |
| Danh mục, cấu hình | Cache-aside, xoá sau commit | TTL 10 phút | TTL |
| Hồ sơ người dùng (đọc lại ngay sau sửa) | Write-through có phiên bản | TTL | Gần 0 |
| Lượt xem, lượt thích | Write-behind (INCR + flush) | Flush 15 giây | Chấp nhận mất tới một chu kỳ |
| Lịch sử đơn cũ | Write-around | TTL | TTL |
| Tồn kho khi đặt hàng, số dư | **Không cache** | — | — |

**Cơ chế giữ cache mới:**

| Cơ chế | Bắt được mọi đường ghi | Độ trễ | Chống race đọc-ghi | Chi phí |
|---|---|---|---|---|
| Chỉ TTL | Có (theo thời gian) | Bằng TTL | Không | Thấp nhất |
| Xoá sau commit trong code | Chỉ đường ghi có code xoá | Mili giây | Không | Thấp |
| Xoá hai lần có độ trễ | Như trên | Mili giây + độ trễ | Giảm xác suất | Thấp |
| Ghi có phiên bản | Như trên | Mili giây | Có | Trung bình |
| CDC | Có (mọi thay đổi trong DB) | Trăm ms tới giây | Có nếu kết hợp phiên bản | Cao (Debezium, Kafka) |

**Cây quyết định nhanh:**

```text
Dữ liệu này có nên cache không?
├─ Dùng cho quyết định ghi (tồn kho, số dư)?   → không
└─ Có
    ├─ Mất một phần chấp nhận được và ghi rất nhiều? → write-behind có giới hạn + theo dõi flush
    ├─ Thường đọc lại ngay sau ghi?                  → write-through có phiên bản
    └─ Còn lại                                       → cache-aside
         ├─ Hiển thị sai gây hậu quả?               → ghi có phiên bản sau commit (+ CDC)
         └─ Không                                    → xoá sau commit
   Luôn: TTL có jitter làm giới hạn trên · cache âm TTL ngắn · L1 TTL ngắn cho khoá nóng ·
         đo độ lệch bằng lấy mẫu
```

## 7. Góc phỏng vấn

Câu hỏi về chiến lược cache thường bắt đầu bằng "cache-aside khác write-through thế nào" rồi đi vào nhất quán. Người phỏng vấn muốn nghe về race condition và cách đóng cửa sổ không nhất quán.

:::interview "So sánh cache-aside, write-through, write-behind. Bạn chọn gì cho giá sản phẩm và cho lượt xem?"
**Ý chính:**

1. Cache-aside: app đọc cache, miss thì đọc DB rồi ghi cache; ghi thì ghi DB rồi xoá cache. Đơn giản, cache lỗi vẫn đọc DB được.
2. Write-through: ghi DB và cache cùng lúc trong lời ghi; cache luôn mới sau ghi, ghi chậm hơn.
3. Write-behind: ghi cache rồi DB sau theo lô; ghi rất nhanh, nhưng mất dữ liệu khi cache lỗi.
4. Giá sản phẩm: cache-aside với cập nhật có phiên bản sau commit, TTL làm lưới an toàn; giá khi đặt hàng luôn tính từ DB. Lượt xem: write-behind với `INCR` và flush định kỳ, chấp nhận mất tối đa một chu kỳ, có theo dõi.

**Điểm cộng:** nêu vì sao xoá tốt hơn ghi đè; race đọc chậm ghi giá trị cũ sau khi đã xoá và cách chặn bằng phiên bản; CDC bắt mọi đường ghi.

**Câu trả lời bị trừ điểm:** "write-through luôn nhất quán" (vẫn có race giữa các lần ghi đồng thời nếu không tuần tự hoá).
:::

:::interview "Admin đổi giá nhưng thỉnh thoảng khách vẫn thấy giá cũ suốt nhiều giờ, dù code đã xoá cache. Vì sao?"
**Trả lời:** có thể do (1) xoá cache trong transaction trước commit, lần đọc chen vào nạp lại giá cũ; (2) race đọc-ghi: lần đọc miss đọc giá cũ từ DB, bị chậm, lần ghi commit và xoá cache trong lúc đó, rồi lần đọc ghi giá cũ vào cache; (3) có đường ghi khác (script, service khác) không xoá cache; (4) cache trong tiến trình (L1) không được xoá. Sửa: xoá/cập nhật sau commit, ghi có phiên bản bằng script nguyên tử, CDC cho mọi đường ghi, TTL vừa phải, và job lấy mẫu đo độ lệch.

**Câu trả lời bị trừ điểm:** "giảm TTL xuống 1 phút" như giải pháp duy nhất.
:::

## Key takeaways

- Mọi chiến lược cache đều có cửa sổ không nhất quán; thiết kế để nó ngắn, luôn đóng lại, và có TTL làm giới hạn trên.
- Xoá tốt hơn ghi đè; xoá phải chạy sau commit, không phải trong transaction.
- Race đọc chậm có thể ghi giá trị cũ sau khi đã xoá; chặn bằng ghi có phiên bản qua script nguyên tử.
- CDC bắt mọi đường ghi vào database; write-behind chỉ dùng cho dữ liệu chấp nhận mất có giới hạn.
- Cache âm TTL ngắn cho "không tồn tại"; L1 TTL ngắn cho khoá nóng; làm nóng cache trước giờ cao điểm.
- Đo độ lệch cache và database bằng lấy mẫu định kỳ thay vì chờ khiếu nại.
