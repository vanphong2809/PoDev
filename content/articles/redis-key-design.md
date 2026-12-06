---
id: art-redis-key-design
slug: redis-key-design
title: "Thiết kế key trong Redis: đặt tên, gom nhóm, chỉ mục phụ và thời hạn"
summary: "Mô hình hoá dữ liệu cho Redis: đặt tên key có cấu trúc, chi phí mỗi key, gom giá trị nhỏ vào Hash, chỉ mục phụ, xoá theo nhóm không cần SCAN, phiên bản dữ liệu, TTL và hash tag cho Cluster."
topic: redis
subtopic: "Nền tảng"
level: basic
readTimeMin: 30
tags: [redis, key-design, data-modeling, naming, secondary-index, memory]
updatedAt: 2026-12-05
relatedQuestions: [q-redis-53, q-redis-54]
relatedArticles: [redis-fundamentals, redis-memory-eviction]
---

Với database quan hệ, bạn thiết kế bảng rồi viết truy vấn; database lo phần tìm dữ liệu. Với Redis, **không có truy vấn**: chỉ có key. Mọi câu hỏi mà ứng dụng sẽ đặt ra ("giỏ hàng của khách 901", "mọi phiên của khách 901 để đăng xuất toàn bộ", "xoá mọi cache của danh mục điện thoại") phải được trả lời bằng cách **biết trước tên key**, hoặc bằng một cấu trúc phụ do bạn tự dựng. Thiết kế key vì thế là thiết kế cả mô hình dữ liệu lẫn cách truy cập, và nó quyết định bộ nhớ: cùng 100.000 giá trị, cách đặt key có thể tốn 9,5 MB hay 0,55 MB. Bài này đi qua các nguyên tắc với số đo thật trên Redis 8.2.

## 1. Tổng quan: thiết kế key là gì và vì sao quan trọng

Mục này trả lời: thiết kế key gồm những quyết định nào, những vấn đề nào xuất hiện khi không có thiết kế, và khi nào một yêu cầu không nên đưa vào Redis.

### 1.1 Vấn đề cần giải quyết

Redis của **ShopNow** do nhiều đội dùng chung. Sau hai năm, đội nền tảng thống kê được:

- **Tên key không theo quy ước**: `cart_901`, `Cart:901`, `shopnow.cart.901`, `c:901` cùng tồn tại; không biết key nào của service nào, không dọn được.
- **Đăng xuất mọi thiết bị phải dùng SCAN.** Phiên lưu ở `session:<token>`; muốn xoá mọi phiên của khách 901, service quét toàn bộ keyspace tìm phiên có `userId = 901`. Trên 30 triệu key, mỗi lần mất hàng chục giây.
- **Xoá cache danh mục bằng `KEYS cache:category:phone:*`** làm Redis đứng hình (bài [Redis cơ bản](redis-fundamentals), mục 5.1).
- **Bộ nhớ gấp đôi dự kiến.** 20 triệu bộ đếm điểm thưởng, mỗi bộ đếm một key tên dài `shopnow:loyalty-service:customer:<id>:points-balance`.
- **Deploy đổi định dạng dữ liệu, cache cũ làm lỗi.** Class sản phẩm đổi trường, các instance mới đọc dữ liệu cũ trong cache và ném lỗi deserialize.
- **Key không có TTL tích tụ mãi**; không ai biết key nào được phép tồn tại vĩnh viễn.
- **Lệnh nhiều key lỗi trên Redis Cluster** (`CROSSSLOT`) sau khi chuyển từ một node sang Cluster.

### 1.2 Thiết kế key là gì

Thiết kế key cho một tính năng là trả lời năm câu hỏi:

| Câu hỏi | Quyết định |
|---|---|
| Ứng dụng sẽ hỏi những gì? | Mỗi câu hỏi phải ánh xạ tới tên key tính được, hoặc một chỉ mục phụ |
| Key tên gì? | Quy ước có cấu trúc: tiền tố, thực thể, id, thuộc tính |
| Một key chứa gì, kiểu gì? | String, Hash, Set, Sorted set...; một thực thể một key hay gom nhiều thực thể |
| Sống bao lâu? | TTL, hoặc ghi rõ lý do không có TTL |
| Chạy trên Cluster thế nào? | Key nào cần cùng slot (hash tag), key nào phải phân tán |

Nguyên tắc nền: **thiết kế từ câu hỏi, không từ dữ liệu**. Trong database, bạn lưu dữ liệu chuẩn hoá rồi truy vấn theo nhiều cách; trong Redis, bạn lưu dữ liệu theo đúng cách nó sẽ được đọc, chấp nhận sao chép (phi chuẩn hoá) để mỗi câu hỏi là một hoặc vài lệnh O(1) hay O(log N).

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới một kho hàng không có máy tính, chỉ có kệ đánh số. Thủ kho chỉ lấy được hàng khi bạn nói đúng số kệ. Nếu muốn hỏi "mọi hàng của khách An", bạn phải chuẩn bị trước một tờ danh sách "kệ của khách An" và cập nhật nó mỗi khi đặt hàng mới; nếu không, thủ kho phải đi qua từng kệ. Đặt số kệ có quy tắc (khu – dãy – tầng) giúp mọi người tìm được và dọn được; nhét nhiều món nhỏ vào cùng một thùng thay vì mỗi món một kệ tiết kiệm chỗ rất nhiều.

Phép so sánh đúng ở chỗ: chỉ tìm được theo số kệ, mọi cách tìm khác là danh sách tự lập. Nó thiếu một điểm: kho Redis nằm trong RAM, nên "mỗi món một kệ" không chỉ tốn chỗ mà tốn tiền trực tiếp.

**Vị trí trong hệ thống.**

```text
 Câu hỏi của ứng dụng                       Key / cấu trúc trả lời
 ─────────────────────────────────────────  ─────────────────────────────────────────────
 Giỏ hàng của khách 901                     cart:{901}                  Hash
 Phiên theo token (token = 901.<ngẫu nhiên>)  session:{901}:<ngẫu nhiên>  String, TTL 30 phút
 Mọi phiên của khách 901 (đăng xuất hết)     user-sessions:{901}         Set các token  ← chỉ mục phụ
 Điểm của khách 901                          pts:9 (Hash), field 01      gom 100 khách mỗi Hash
 Cache danh mục điện thoại                   cache:v3:cat:phone:<trang>  có phiên bản → xoá theo nhóm
                                             bằng cách tăng phiên bản, không SCAN
```

### 1.3 Dùng để làm gì

- **Mọi truy cập là O(1) hoặc O(log N)**, không có quét keyspace trong đường nóng.
- **Bộ nhớ dự đoán được** và nhỏ: chọn cấu trúc gọn, tên ngắn vừa đủ.
- **Dọn được**: biết key thuộc service nào, sống bao lâu, xoá theo nhóm thế nào.
- **Thay đổi an toàn**: đổi định dạng dữ liệu không làm lỗi khi deploy.
- **Chạy được trên Cluster** khi cần mở rộng.

### 1.4 Khi nào không đưa vào Redis

| Yêu cầu | Lý do không hợp |
|---|---|
| Truy vấn theo nhiều điều kiện chưa biết trước (báo cáo tuỳ ý) | Phải dựng chỉ mục cho mọi điều kiện; dùng database hoặc search engine (hoặc Query Engine ở bài [JSON và Query Engine](redis-json-query-engine)) |
| Dữ liệu là nguồn sự thật, cần giao dịch nhiều thực thể | Persistence và replication có độ trễ; dùng database |
| Dữ liệu lớn hơn RAM có thể cấp | Chi phí; dùng kho trên đĩa |
| Quan hệ nhiều-nhiều phức tạp, cần join | Phải tự duy trì nhiều chỉ mục, dễ lệch |

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Redis cơ bản](redis-fundamentals), [Cấu trúc dữ liệu Redis](redis-data-structures), [Hash](redis-hashes).

- **Mục 2**: thuật ngữ và mô hình tư duy "thiết kế từ câu hỏi".
- **Mục 3**: quy ước tên, chi phí mỗi key, gom giá trị nhỏ vào Hash, chỉ mục phụ, xoá theo nhóm và phiên bản, TTL, hash tag cho Cluster.
- **Mục 4**: quy ước tên của ShopNow, điểm thưởng gom theo nhóm, phiên đăng nhập và đăng xuất mọi thiết bị, cache có phiên bản, kiểm kê key, chuẩn bị cho Cluster.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Namespace** | Tiền tố nhóm key theo service hoặc tính năng | `cart:`, `session:` |
| **Phi chuẩn hoá** | Lưu dữ liệu theo cách đọc, chấp nhận trùng lặp | Tên sản phẩm trong giỏ và trong danh mục |
| **Chỉ mục phụ** (secondary index) | Cấu trúc tự dựng để tìm theo thứ khác key | Set các token của một khách |
| **Bucketing** (gom nhóm) | Đặt nhiều giá trị nhỏ vào một Hash theo nhóm id | `pts:9` chứa khách 900–999 |
| **Hash tag** | Phần `{...}` trong key quyết định slot trong Cluster | `cart:{901}`, `user-sessions:{901}` |
| **Key versioning** | Phiên bản trong tên key hoặc trong giá trị | `cache:v3:...` |
| **Keyspace** | Toàn bộ key của một database Redis | |
| **`SCAN`** | Duyệt keyspace từng phần, không chặn nhưng vẫn duyệt hết | Chỉ cho công cụ, không cho đường nóng |

**Mô hình tư duy: mỗi câu hỏi phải biến thành tên key tính được.**

```text
 Câu hỏi                               Tên key tính được?          Nếu không → dựng gì
 "giỏ của khách 901"                   cart:{901}                   (có)
 "phiên có token 901.abc"              session:{901}:abc            (có: token mang id khách)
 "mọi phiên của khách 901"             không (token ngẫu nhiên)     Set user-sessions:{901} = {abc, def}
 "mọi cache của danh mục phone"        không (nhiều trang)          phiên bản trong tên: tăng v là "xoá" cả nhóm
 "top 10 khách điểm cao"               không                        Sorted set lb:<ngày>
 Mỗi chỉ mục phụ phải được cập nhật cùng lúc với dữ liệu chính (MULTI / Lua)
```

## 3. Cơ chế hoạt động

Mục này đi qua bảy cơ chế: quy ước tên, chi phí mỗi key, gom vào Hash, chỉ mục phụ, xoá theo nhóm và phiên bản, chiến lược TTL, và hash tag.

### 3.1 Quy ước tên key

Một quy ước phổ biến dùng dấu `:` phân tầng, từ rộng tới hẹp:

```text
 <namespace>:<thực thể>:<id>[:<thuộc tính>]
 cart:901                    giỏ hàng của khách 901
 session:9f2c1a...           phiên theo token
 cache:v3:product:1001       cache sản phẩm, định dạng phiên bản 3
 lb:2026-12-05               bảng xếp hạng ngày
 rl:search:1.2.3.4:29371     giới hạn tần suất theo IP theo phút
```

Quy tắc đi kèm:

- **Tiền tố theo service hoặc tính năng**, đăng ký trong một bảng chung (ai sở hữu, kiểu dữ liệu, TTL). Nhìn tên là biết của ai.
- **Chữ thường, không khoảng trắng**, một ký tự phân cách duy nhất (`:`). Công cụ quản trị (RedisInsight) hiển thị theo cây dựa trên `:`.
- **Ngắn vừa đủ**: tên dài tốn bộ nhớ ở **mỗi** key (mục 3.2), nhưng tên quá ngắn (`c:901`) không ai hiểu. Viết tắt có quy ước (`lb` cho leaderboard, `rl` cho rate limit) ghi trong bảng chung.
- **Id ở cuối** hoặc trong hash tag, để thiết kế Cluster sau này đơn giản.
- **Không đưa dữ liệu nhạy cảm vào tên** (email, số điện thoại): tên key xuất hiện trong log, `SLOWLOG`, công cụ giám sát.

Khi nhiều môi trường hay nhiều tenant dùng chung một Redis (nên tránh), thêm tiền tố môi trường hoặc tenant ở đầu; tốt hơn là tách instance hoặc ít nhất tách ACL theo tiền tố (bài [Vận hành Redis production](redis-production-operations)).

**Hệ quả thực tế:** quy ước tên là tài liệu sống của Redis; không có nó, không dọn, không phân quyền, không ước lượng bộ nhớ được.

### 3.2 Chi phí mỗi key

Mỗi key tốn bộ nhớ ngoài giá trị: một mục trong bảng băm toàn cục, object chứa giá trị, chuỗi tên key, và nếu có TTL, một mục trong bảng thời hạn. Đã đo trên Redis 8.2 bằng chênh lệch `used_memory` khi nạp 100.000 bộ đếm (giá trị là số nhỏ):

| Cách lưu 100.000 giá trị | Bộ nhớ | Byte mỗi giá trị |
|---|---|---|
| `SET u:{id}:pts <số>` (tên ngắn) | 4.714 KB | khoảng 47 |
| `SET shopnow:loyalty-service:customer:{id}:points-balance <số>` (tên dài) | 9.533 KB | khoảng 95 |
| `SET u:{id}:pts <số> EX 86400` (tên ngắn, có TTL) | 7.062 KB | khoảng 71 |
| `HSET pts:{id/100} {id%100} <số>` (1.000 Hash × 100 trường) | 554 KB | khoảng 5,5 |

Ba bài học:

1. **Tên dài gấp đôi bộ nhớ** khi giá trị nhỏ: phần lớn bộ nhớ là tên key, không phải dữ liệu. Đó là sự cố "bộ nhớ gấp đôi dự kiến" của ShopNow.
2. **TTL thêm khoảng 24 byte mỗi key**: vẫn đáng với dữ liệu cần hết hạn, nhưng tính vào ước lượng.
3. **Gom vào Hash nhỏ hơn khoảng 8,5 lần** so với tên ngắn: nhờ encoding listpack của Hash nhỏ (mục 3.3).

**Hệ quả thực tế:** với hàng triệu giá trị nhỏ, chi phí mỗi key chiếm phần lớn bộ nhớ; tên ngắn có quy ước và gom nhóm là hai đòn bẩy lớn nhất.

### 3.3 Gom giá trị nhỏ vào Hash (bucketing)

Thay vì một key mỗi khách, đặt khách vào Hash theo nhóm id:

```text
 khách 901 → key pts:9 (901 / 100), trường 01 (901 % 100)
 khách 902 → key pts:9, trường 02
 ...
 HINCRBY pts:9 01 120       cộng điểm cho khách 901
 HGET pts:9 01              đọc điểm khách 901
```

Mỗi Hash 100 trường nằm trong ngưỡng listpack (mặc định tối đa 512 trường, giá trị ≤ 64 byte; bài [Hash](redis-hashes), mục 3.5), nên các trường nằm liền nhau trong một khối nhớ, không có chi phí của từng key. Kích thước nhóm chọn sao cho Hash luôn ở listpack (100–500 trường).

Đánh đổi:

- **Không có TTL riêng cho từng giá trị** trên Redis dưới 7.4 (từ 7.4 có `HEXPIRE` theo trường, nhưng thêm chi phí).
- **Không dùng được lệnh của kiểu khác** cho từng giá trị (không thể có một Sorted set cho mỗi khách trong một Hash).
- **Thao tác trên Hash listpack là O(N) theo số trường** (duyệt tuần tự), nên nhóm quá lớn (hàng nghìn trường) chậm dần; giữ trong ngưỡng.
- **Code phức tạp hơn một chút**: hàm tính key và trường từ id.

**Hệ quả thực tế:** gom nhóm khi có hàng triệu giá trị nhỏ cùng loại không cần TTL riêng; không gom khi mỗi giá trị lớn hoặc cần kiểu dữ liệu riêng.

### 3.4 Chỉ mục phụ

Khi câu hỏi không biến được thành tên key, dựng một cấu trúc phụ:

| Câu hỏi | Chỉ mục phụ |
|---|---|
| Mọi phiên của khách | Set `user-sessions:{id}` chứa token |
| Mọi sản phẩm có thẻ X | Set `tag:X` chứa id sản phẩm |
| Sản phẩm theo khoảng giá | Sorted set `idx:price` (điểm = giá) |
| Đơn của khách theo thời gian | Sorted set `user-orders:{id}` (điểm = thời điểm) |

Chỉ mục phụ có hai vấn đề cố hữu:

1. **Phải cập nhật cùng lúc với dữ liệu chính**, nếu không sẽ lệch. Tạo phiên mà quên `SADD` vào `user-sessions` là phiên đó không bao giờ bị đăng xuất cùng nhóm. Dùng `MULTI`/`EXEC` hoặc Lua để ghi cả hai trong một bước.
2. **Dữ liệu chính hết hạn, chỉ mục thì không**: token hết hạn bị Redis xoá nhưng vẫn nằm trong Set `user-sessions`. Cần dọn: khi đọc chỉ mục thì bỏ qua và xoá phần tử trỏ tới key không còn (`SREM`), và đặt TTL cho chính Set chỉ mục (gia hạn mỗi lần thêm).

Khi cần nhiều chỉ mục trên cùng dữ liệu, Query Engine của Redis 8 tự duy trì chỉ mục và tránh được cả hai vấn đề (bài [JSON và Query Engine](redis-json-query-engine)).

**Hệ quả thực tế:** mỗi chỉ mục phụ là một hợp đồng phải giữ ở mọi đường ghi; viết chúng trong một chỗ (repository) và ghi nguyên tử.

### 3.5 Xoá theo nhóm và phiên bản trong tên key

"Xoá mọi cache của danh mục phone" là câu hỏi Redis không trả lời được bằng tên key, vì có nhiều trang, nhiều bộ lọc. Ba cách:

1. **`SCAN MATCH` rồi `UNLINK`**: đúng nhưng chậm và tốn. Đã đo trên Redis 8.2 với 201.000 key, tìm 1.000 key `order:*` bằng `--scan --pattern` mất 223 ms, vì `SCAN` vẫn duyệt **toàn bộ** keyspace và lọc `MATCH` sau khi lấy mỗi trang. Một lần `SCAN 0 MATCH order:* COUNT 100` có thể trả trang **rỗng** kèm cursor tiếp theo (đã thấy: chỉ trả cursor `238592`, không có key nào). Dùng được cho công cụ và job thỉnh thoảng, không cho đường xử lý request.
2. **Chỉ mục phụ của nhóm**: Set `cache-keys:cat:phone` chứa tên các key cache; xoá nhóm là đọc Set rồi `UNLINK` các key trong đó. Phải duy trì Set như mục 3.4.
3. **Phiên bản trong tên key**: key cache gồm số phiên bản của nhóm, ví dụ `cache:cat:phone:v17:page:1`. Số phiên bản hiện tại lưu ở `cache-ver:cat:phone`. "Xoá" cả nhóm là `INCR cache-ver:cat:phone`: mọi đọc sau đó dùng `v18`, trượt cache và nạp mới; key `v17` không ai đọc nữa và tự hết hạn theo TTL.

Cách 3 là O(1), không quét, không phải duy trì danh sách; đổi lại key cũ chiếm bộ nhớ tới khi hết TTL (nên TTL phải có). Đây là cách sửa sự cố "xoá cache danh mục bằng KEYS".

Phiên bản cũng giải quyết **thay đổi định dạng dữ liệu** khi deploy: đặt phiên bản định dạng vào tên key (`cache:v3:product:1001`). Bản deploy mới đọc ghi `v4`, không bao giờ đọc dữ liệu `v3` do bản cũ ghi; trong lúc deploy cuốn chiếu, bản cũ và bản mới mỗi bên dùng key của mình. Đó là cách sửa sự cố "deploy đổi định dạng, cache cũ làm lỗi".

**Hệ quả thực tế:** thiết kế khả năng "xoá theo nhóm" ngay từ đầu bằng phiên bản trong tên key; `SCAN` chỉ dành cho công cụ.

### 3.6 Chiến lược TTL

Mọi key phải thuộc một trong hai loại, ghi rõ trong bảng quy ước:

| Loại | TTL | Ví dụ |
|---|---|---|
| **Dữ liệu tạm hoặc dẫn xuất** | Có, theo vòng đời | Cache, phiên, OTP, giới hạn tần suất, bảng xếp hạng ngày |
| **Dữ liệu chủ đích lưu lâu** | Không, kèm lý do và cách dọn | Cấu hình, bộ đếm được gom về database định kỳ |

Nguyên tắc:

- **Mặc định có TTL**; key không TTL là ngoại lệ có lý do.
- **TTL có độ ngẫu nhiên** cho cache được nạp cùng lúc (ví dụ 3600 ± 300 giây) để không hết hạn đồng loạt (avalanche, bài [Cache với Redis](redis-caching-patterns)).
- **Chỉ mục phụ có TTL dài hơn** dữ liệu nó trỏ tới, gia hạn khi thêm phần tử.
- **Ghi đè giữ hoặc đặt lại TTL** (`KEEPTTL`, bài [String và bộ đếm](redis-strings-counters), mục 3.2).
- **Giới hạn bộ nhớ và chính sách loại** phù hợp (`maxmemory-policy`): `volatile-*` chỉ loại key có TTL, nên dữ liệu không TTL được bảo vệ; `allkeys-*` cho Redis chỉ làm cache (bài [Bộ nhớ và eviction](redis-memory-eviction)).

**Hệ quả thực tế:** kiểm kê định kỳ tỉ lệ key không TTL theo tiền tố; tiền tố "lẽ ra có hạn" mà có key không TTL là có lỗi ở đường ghi.

### 3.7 Hash tag cho Redis Cluster

Redis Cluster chia key vào 16.384 slot theo `CRC16(key) mod 16384`. Lệnh nhiều key (`MGET`, `SINTER`, `MULTI` trên nhiều key, Lua với nhiều `KEYS`) chỉ chạy khi mọi key cùng slot, nếu không báo `CROSSSLOT`. **Hash tag** là phần trong cặp `{...}` đầu tiên của tên key: nếu có, chỉ phần đó được băm.

```text
 cart:{901}            → slot theo "901"
 user-sessions:{901}   → slot theo "901"   (cùng slot với cart:{901})
 session:9f2c...       → slot theo cả tên (token ngẫu nhiên: phân tán đều)
```

Đặt hash tag theo **thực thể sở hữu** cho những key cần thao tác cùng nhau (phiên và chỉ mục phiên của cùng khách). Không đặt hash tag chung cho quá nhiều key (ví dụ `{shopnow}` cho mọi thứ): tất cả dồn vào một slot, một node, thành hot spot. Chi tiết ở bài [Redis Cluster](redis-cluster-hash-slots).

Thiết kế hash tag **từ đầu** dù đang chạy một node: chuyển sang Cluster sau này không phải đổi tên key, chỉ cần đổi client. Đó là cách tránh sự cố `CROSSSLOT` của ShopNow.

Sơ đồ dưới đây theo luồng "đăng xuất mọi thiết bị" với chỉ mục phụ và hash tag.

```flow
title: Đăng xuất mọi thiết bị của khách 901 bằng chỉ mục phụ cùng slot
actors: auth-service, Redis
auth-service -> Redis: SMEMBERS user-sessions:{901} | Chỉ mục phụ: Set các token của khách, cùng slot nhờ hash tag {901}.
Redis --> auth-service: tok-a, tok-b, tok-c
auth-service -> Redis: MULTI; UNLINK session:{901}:tok-a session:{901}:tok-b session:{901}:tok-c user-sessions:{901}; EXEC | Mọi key cùng slot: chạy được trên Cluster.
Redis --> auth-service: 4 | Xoá phiên và chỉ mục trong một bước.
note: Không có chỉ mục phụ: phải SCAN cả keyspace (đo được 223 ms cho 201.000 key, tăng theo số key)
```

**Hệ quả thực tế:** quyết định key nào phải đi cùng nhau ngay khi thiết kế, và đưa id sở hữu vào hash tag của chúng.

## 4. Sử dụng trong thực tế

Mục này sửa bảy vấn đề của ShopNow ở mục 1.1. Lệnh và số đo trên Redis 8.2; code Java dùng Spring Data Redis.

### 4.1 Quy ước tên và bảng đăng ký

Bối cảnh: sửa sự cố "tên key không theo quy ước, không dọn được".

Bảng đăng ký (một file trong repo của đội nền tảng, review khi thêm tiền tố):

| Tiền tố | Service | Kiểu | Key mẫu | TTL | Ghi chú |
|---|---|---|---|---|---|
| `cart:` | cart-service | Hash | `cart:{901}` | 30 ngày, gia hạn khi sửa | |
| `session:` | auth-service | String | `session:{901}:<token>` | 30 phút trượt | Chỉ mục: `user-sessions:{901}` |
| `pts:` | loyalty-service | Hash (gom 100) | `pts:9` | Không | Gom về database mỗi giờ |
| `cache:` | catalog-service | String | `cache:v4:cat:phone:v17:p1` | 1 giờ ± 5 phút | Phiên bản định dạng và phiên bản nhóm |
| `rl:` | api-gateway | String/Sorted set | `rl:search:<ip>` | ≤ 2 phút | |

Một hàm sinh key cho mỗi tiền tố, không ghép chuỗi rải rác trong code:

```java
final class Keys {
    static String cart(long customerId)               { return "cart:{" + customerId + "}"; }
    static String session(long customerId, String t)  { return "session:{" + customerId + "}:" + t; }
    static String userSessions(long customerId)       { return "user-sessions:{" + customerId + "}"; }
    static String pointsBucket(long customerId)       { return "pts:" + (customerId / 100); }
    static String pointsField(long customerId)        { return String.format("%02d", customerId % 100); }
}
```

Với Redis dùng chung, ACL giới hạn mỗi service vào tiền tố của mình (`~cart:* ~user-sessions:*`), nên một service không thể xoá nhầm key của service khác.

### 4.2 Điểm thưởng gom theo nhóm

Bối cảnh: sửa sự cố "bộ nhớ gấp đôi dự kiến" cho 20 triệu khách.

```java
long addPoints(long customerId, long delta) {
    return redis.opsForHash().increment(Keys.pointsBucket(customerId), Keys.pointsField(customerId), delta);
}

Long points(long customerId) {
    Object v = redis.opsForHash().get(Keys.pointsBucket(customerId), Keys.pointsField(customerId));
    return v == null ? null : Long.parseLong((String) v);
}
```

Ước lượng theo số đo ở mục 3.2: 20 triệu khách × khoảng 5,5 byte là khoảng 110 MB, so với khoảng 1,9 GB khi mỗi khách một key tên dài. Kiểm tra trên dữ liệu thật: `OBJECT ENCODING pts:9` phải là `listpack`; giá trị điểm là số nhỏ nên luôn dưới ngưỡng 64 byte.

Điểm thật vẫn nằm ở database; Redis giữ số dư nóng và một job gom định kỳ thay đổi về database.

### 4.3 Phiên đăng nhập và đăng xuất mọi thiết bị

Bối cảnh: sửa sự cố "đăng xuất mọi thiết bị phải SCAN".

Token phát cho client có dạng `<id khách>.<chuỗi ngẫu nhiên>` (ví dụ `901.9f2c1a...`, chuỗi ngẫu nhiên ít nhất 128 bit), nên từ token tính được key `session:{901}:9f2c1a...`; id khách trong token không phải bí mật, phần ngẫu nhiên mới là. Nhờ đó phiên và chỉ mục cùng slot mà request chỉ cần token để tra phiên.

Tạo phiên: ghi phiên và chỉ mục trong một bước.

```java
void createSession(long customerId, String token, String json) {
    redis.execute(new SessionCallback<List<Object>>() {
        public List<Object> execute(RedisOperations ops) {
            ops.multi();
            ops.opsForValue().set(Keys.session(customerId, token), json, Duration.ofMinutes(30));
            ops.opsForSet().add(Keys.userSessions(customerId), token);
            ops.expire(Keys.userSessions(customerId), Duration.ofDays(31));   // dài hơn phiên dài nhất
            return ops.exec();
        }
    });
}
```

Đăng xuất mọi thiết bị:

```java
void logoutEverywhere(long customerId) {
    Set<String> tokens = redis.opsForSet().members(Keys.userSessions(customerId));   // nhỏ: vài chục phần tử
    List<String> keys = new ArrayList<>();
    if (tokens != null) tokens.forEach(t -> keys.add(Keys.session(customerId, t)));
    keys.add(Keys.userSessions(customerId));
    redis.unlink(keys);                                     // cùng slot {customerId}: chạy được trên Cluster
}
```

Token đã hết hạn tự nhiên vẫn nằm trong Set: `UNLINK` key không tồn tại không lỗi, và Set bị xoá cùng. Với khách đăng nhập rất nhiều lần mà không bao giờ đăng xuất, thêm bước dọn khi tạo phiên: nếu `SCARD` vượt 50, bỏ các token không còn key tương ứng.

`SMEMBERS` ở đây an toàn vì Set nhỏ (một khách); không áp dụng cho Set lớn.

### 4.4 Cache có phiên bản: xoá theo nhóm và đổi định dạng

Bối cảnh: sửa sự cố "xoá cache bằng KEYS" và "deploy đổi định dạng".

```java
private static final String FORMAT = "v4";          // tăng khi đổi class được cache

String categoryPageKey(String category, int page) {
    String ver = Optional.ofNullable(redis.opsForValue().get("cache-ver:cat:" + category)).orElse("0");
    return "cache:" + FORMAT + ":cat:" + category + ":v" + ver + ":p" + page;
}

void invalidateCategory(String category) {
    redis.opsForValue().increment("cache-ver:cat:" + category);        // O(1): mọi trang cũ thành "vô hình"
}
```

Mỗi lần đọc trang danh mục cần thêm một `GET` cho số phiên bản (có thể cache trong JVM vài giây). Key cũ tự hết hạn theo TTL 1 giờ. `FORMAT` đổi khi class thay đổi không tương thích: bản deploy mới đọc ghi `v5`, bản cũ vẫn dùng `v4` trong lúc deploy cuốn chiếu; cache `v5` khởi đầu lạnh, nên tăng `FORMAT` vào giờ thấp điểm hoặc làm nóng trước.

### 4.5 Kiểm kê key định kỳ

Bối cảnh: sửa sự cố "key không TTL tích tụ" và đo theo tiền tố.

Một job chạy trên replica (không ảnh hưởng master) mỗi đêm:

```bash
redis-cli -h redis-replica --scan --count 1000 | awk -F: '{print $1}' | sort | uniq -c | sort -rn | head -20
redis-cli -h redis-replica --memkeys --memkeys-samples 0     # kích thước theo kiểu và key lớn nhất (Redis 7+)
```

Bằng code, lấy mẫu để có tỉ lệ key không TTL theo tiền tố:

```java
Map<String, long[]> stats = new HashMap<>();          // tiền tố → {tổng, không TTL}
try (Cursor<String> c = replicaRedis.scan(ScanOptions.scanOptions().count(1000).build())) {
    while (c.hasNext()) {
        String key = c.next();
        String prefix = key.substring(0, Math.max(key.indexOf(':'), 0));
        long ttl = replicaRedis.getExpire(key);
        long[] s = stats.computeIfAbsent(prefix, p -> new long[2]);
        s[0]++; if (ttl == -1) s[1]++;
    }
}
```

So kết quả với bảng đăng ký: tiền tố lạ là key không theo quy ước; tiền tố "có TTL" mà có key không TTL là lỗi ở một đường ghi. Job này dùng `SCAN` vì là công cụ chạy thỉnh thoảng, đúng chỗ của nó.

### 4.6 Chuẩn bị cho Cluster

Bối cảnh: sửa sự cố `CROSSSLOT` khi chuyển sang Cluster.

Rà các thao tác nhiều key trong code:

| Thao tác | Key | Cùng slot? |
|---|---|---|
| Tạo phiên + chỉ mục (`MULTI`) | `session:{901}:t`, `user-sessions:{901}` | Có (hash tag) |
| Đăng xuất mọi thiết bị (`UNLINK` nhiều key) | như trên | Có |
| Bảng tuần `ZUNIONSTORE` từ 7 bảng ngày | `lb:2026-12-01` ... | **Không**: đổi thành `lb:{2026-w49}:01` ... hoặc tính ở một node riêng |
| `MGET` giá 50 sản phẩm | `price:1001` ... | Không cần: client tách lệnh theo slot (Lettuce làm tự động với `MGET` trên Cluster) hoặc dùng pipeline |

Với bảng tuần, đặt hash tag theo tuần cho các bảng ngày cùng tuần để `ZUNIONSTORE` chạy được; đổi lại mọi cập nhật trong tuần dồn vào một slot, nên chỉ làm khi lưu lượng một bảng chịu được trên một node.

Kiểm tra trước khi chuyển: chạy test tích hợp trên một Redis Cluster nhỏ (Testcontainers có image Cluster) để mọi `CROSSSLOT` lộ ra trong CI.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đến từ việc thiết kế Redis như một database hay không thiết kế gì cả.

### 5.1 Dùng SCAN hoặc KEYS như truy vấn

- **Triệu chứng:** một thao tác người dùng (đăng xuất, xoá cache) mất hàng giây; Redis chậm khi thao tác chạy; `KEYS` làm Redis đứng hình.
- **Nguyên nhân:** câu hỏi không có tên key hay chỉ mục tương ứng; phải duyệt keyspace (mục 3.5).
- **Cách phát hiện:** tìm `KEYS`, `scan(` trong code đường xử lý request; `SLOWLOG`.
- **Cách sửa:** chỉ mục phụ, phiên bản trong tên key; `SCAN` chỉ cho công cụ.

### 5.2 Mỗi giá trị nhỏ một key tên dài

- **Triệu chứng:** bộ nhớ Redis gấp nhiều lần ước lượng theo kích thước dữ liệu.
- **Nguyên nhân:** chi phí mỗi key và tên key chiếm phần lớn (mục 3.2; đo được 95 byte mỗi giá trị với tên dài, 5,5 byte khi gom).
- **Cách phát hiện:** `MEMORY USAGE` trên key mẫu so với độ dài giá trị; `INFO keyspace` số key.
- **Cách sửa:** tên ngắn có quy ước; gom vào Hash theo nhóm.

### 5.3 Chỉ mục phụ lệch với dữ liệu

- **Triệu chứng:** đăng xuất mọi thiết bị mà vẫn còn một phiên hoạt động; danh sách theo thẻ có sản phẩm đã bỏ thẻ.
- **Nguyên nhân:** một đường ghi cập nhật dữ liệu mà quên chỉ mục; ghi không nguyên tử (mục 3.4).
- **Cách phát hiện:** đối soát định kỳ chỉ mục với dữ liệu.
- **Cách sửa:** một repository duy nhất ghi cả hai trong `MULTI` hoặc Lua; hoặc Query Engine tự duy trì chỉ mục.

### 5.4 Đổi định dạng dữ liệu mà không đổi key

- **Triệu chứng:** sau deploy, lỗi deserialize hàng loạt khi đọc cache; deploy cuốn chiếu làm bản cũ và mới đọc dữ liệu của nhau.
- **Nguyên nhân:** cùng key cho hai định dạng (mục 3.5).
- **Cách phát hiện:** lỗi deserialize tăng đúng lúc deploy.
- **Cách sửa:** phiên bản định dạng trong tên key (`cache:v4:...`).

### 5.5 Thiết kế không tính tới Cluster

- **Triệu chứng:** `CROSSSLOT Keys in request don't hash to the same slot` sau khi chuyển sang Cluster.
- **Nguyên nhân:** lệnh nhiều key không có hash tag chung (mục 3.7).
- **Cách phát hiện:** test tích hợp trên Cluster.
- **Cách sửa:** hash tag theo thực thể sở hữu cho key đi cùng nhau; tách lệnh cho key không cần cùng slot.

:::pitfall Hash tag chung cho mọi key
Đặt `{shopnow}` vào mọi key để "khỏi lo CROSSSLOT" dồn toàn bộ dữ liệu vào một slot, một node: Cluster mất ý nghĩa, node đó quá tải và hết bộ nhớ trong khi các node khác trống. Hash tag chỉ dùng cho nhóm nhỏ key thuộc cùng một thực thể và thật sự cần thao tác cùng nhau.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn.

**Lưu nhiều giá trị nhỏ (100.000 giá trị, đo trên Redis 8.2):**

| Cách | Bộ nhớ | TTL riêng | Kiểu riêng mỗi giá trị |
|---|---|---|---|
| Một key mỗi giá trị, tên dài | 9.533 KB | Có | Có |
| Một key mỗi giá trị, tên ngắn | 4.714 KB | Có | Có |
| Như trên, có TTL | 7.062 KB | Có | Có |
| Gom vào Hash 100 trường | 554 KB | Từ 7.4 (`HEXPIRE`) | Không |

**Xoá theo nhóm:**

| Cách | Chi phí | Đánh đổi |
|---|---|---|
| `SCAN MATCH` + `UNLINK` | O(toàn bộ keyspace) | Chỉ cho công cụ |
| Set chỉ mục các key | O(số key trong nhóm) | Phải duy trì Set |
| Phiên bản trong tên key | O(1) | Key cũ chiếm bộ nhớ tới khi hết TTL |

**Cây quyết định nhanh:**

```text
Thiết kế key cho tính năng mới?
├─ Liệt kê mọi câu hỏi ứng dụng sẽ đặt ra
│    ├─ tính được tên key → dùng trực tiếp
│    └─ không → chỉ mục phụ (Set/Sorted set, ghi nguyên tử) hoặc Query Engine
├─ Tên: <namespace>:<thực thể>:<id>, đăng ký tiền tố, không dữ liệu nhạy cảm
├─ Hàng triệu giá trị nhỏ cùng loại → gom vào Hash theo nhóm (giữ listpack)
├─ Cần xoá theo nhóm hoặc đổi định dạng → phiên bản trong tên key
├─ TTL mặc định có, có độ ngẫu nhiên; không TTL thì ghi lý do
└─ Key cần đi cùng nhau → hash tag theo thực thể sở hữu, ngay từ đầu
```

## 7. Góc phỏng vấn

Câu hỏi về thiết kế key thường ẩn trong "lưu X bằng Redis thế nào" hoặc "Redis hết bộ nhớ, tối ưu ra sao". Người phỏng vấn muốn thấy bạn thiết kế từ câu hỏi và biết chi phí mỗi key.

:::interview "Đăng xuất một người dùng khỏi mọi thiết bị khi phiên lưu trong Redis theo token. Thiết kế key thế nào?"
**Cấu trúc câu trả lời:**

1. Token ngẫu nhiên nên "mọi phiên của user X" không tính được thành tên key; quét keyspace là sai.
2. Chỉ mục phụ: Set `user-sessions:{id}` chứa token; tạo phiên ghi cả phiên và `SADD` trong `MULTI`.
3. Đăng xuất: đọc Set (nhỏ), `UNLINK` mọi key phiên và chính Set.
4. Hash tag `{id}` cho cả phiên và Set để chạy được trên Cluster.
5. Phiên hết hạn tự nhiên nhưng token vẫn trong Set: Set có TTL dài hơn phiên, dọn token mồ côi khi Set lớn.

**Điểm cộng:** đặt tên key có quy ước; ACL theo tiền tố; không đưa dữ liệu nhạy cảm vào tên key.

**Câu trả lời bị trừ điểm:** "SCAN tìm mọi session có userId đó".
:::

:::interview "Redis tốn bộ nhớ gấp nhiều lần dữ liệu thật. Bạn tối ưu thế nào?"
**Trả lời:** với nhiều giá trị nhỏ, chi phí mỗi key (mục trong bảng băm, object, tên key, mục TTL) lớn hơn giá trị. Đo bằng `MEMORY USAGE` và chênh lệch `used_memory`: 100.000 bộ đếm tốn khoảng 4,7 MB với tên ngắn, 9,5 MB với tên dài, 7,1 MB khi có TTL. Tối ưu: tên key ngắn có quy ước; gom giá trị nhỏ vào Hash theo nhóm id để dùng encoding listpack (cùng 100.000 giá trị còn khoảng 0,55 MB); kiểm tra encoding không bị chuyển sang hashtable vì giá trị dài; bỏ key không cần, đặt TTL cho dữ liệu tạm; với đếm phần tử duy nhất hay thành viên trên tập rất lớn, cân nhắc HyperLogLog, bitmap, Bloom.

**Câu trả lời bị trừ điểm:** "nén JSON bằng gzip" như biện pháp đầu tiên khi giá trị vốn chỉ vài byte.
:::

## Key takeaways

- Redis không có truy vấn: thiết kế từ câu hỏi, mỗi câu hỏi phải thành tên key tính được hoặc một chỉ mục phụ.
- Tên key có quy ước `<namespace>:<thực thể>:<id>`, đăng ký tiền tố, không chứa dữ liệu nhạy cảm.
- Chi phí mỗi key lớn hơn giá trị nhỏ: tên dài gấp đôi bộ nhớ, gom vào Hash giảm khoảng 8 lần (đo được).
- Chỉ mục phụ phải ghi nguyên tử cùng dữ liệu và được dọn; xoá theo nhóm bằng phiên bản trong tên key, không bằng SCAN.
- Mặc định có TTL; phiên bản định dạng trong tên key để deploy đổi class an toàn.
- Hash tag theo thực thể sở hữu cho key cần đi cùng nhau, đặt ngay từ đầu để sẵn sàng cho Cluster.
