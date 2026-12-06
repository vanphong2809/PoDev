---
id: art-redis-lists-sets
slug: redis-lists-sets
title: "List và Set trong Redis: hàng đợi tin cậy, danh sách giới hạn, phép toán tập hợp"
summary: "List và Set của Redis đi sâu: danh sách giới hạn bằng LTRIM, hàng đợi tin cậy với BLMOVE và danh sách đang xử lý, lệnh chặn và timeout, phép giao, hợp, hiệu tập hợp, lấy ngẫu nhiên, encoding và các bẫy."
topic: redis
subtopic: "Nền tảng"
level: basic
readTimeMin: 27
tags: [redis, list, set, queue, blmove, set-operations]
updatedAt: 2026-12-05
relatedQuestions: [q-redis-43, q-redis-44]
relatedArticles: [redis-data-structures, redis-pubsub-streams]
---

List và Set là hai kiểu tập hợp đơn giản nhất của Redis: List giữ phần tử theo thứ tự chèn, cho phép trùng; Set giữ phần tử không trùng, không thứ tự. Đằng sau sự đơn giản đó là những quyết định ảnh hưởng tới độ tin cậy: một hàng đợi `LPUSH`/`RPOP` mất việc khi worker chết giữa chừng; một lệnh chặn `BLPOP` trên kết nối dùng chung làm treo mọi lệnh khác; `SMEMBERS` trên tập vài triệu phần tử làm Redis đứng hình. Bài này đi qua List và Set với các bài toán của ShopNow: danh sách vừa xem, hàng đợi xuất hoá đơn, thẻ sản phẩm, chọn người trúng thưởng. Mọi hành vi đã chạy thử trên Redis 8.2.

## 1. Tổng quan: List và Set là gì và dùng vào việc gì

Mục này trả lời: List và Set khác nhau ở đâu, mỗi kiểu giải quyết loại bài toán nào, và khi nào nên dùng kiểu khác (Sorted set, Stream, Kafka).

### 1.1 Vấn đề cần giải quyết

Các service của **ShopNow** dùng List và Set ở nhiều chỗ, và gặp những vấn đề sau:

- **Danh sách "vừa xem" phình mãi và bị trùng.** Mỗi lần khách xem sản phẩm, service `LPUSH` id vào `recent:901`. Sau vài tháng, một khách có 40.000 phần tử, cùng sản phẩm lặp lại hàng trăm lần.
- **Hàng đợi xuất hoá đơn mất việc khi deploy.** Worker lấy việc bằng `RPOP` rồi gọi API xuất hoá đơn; pod bị kill giữa chừng thì việc đó biến mất, không ai xuất hoá đơn.
- **Worker chiếm CPU khi hàng đợi rỗng.** Worker gọi `RPOP` trong vòng lặp không nghỉ; mỗi worker gửi hàng nghìn lệnh mỗi giây chỉ để nhận `(nil)`.
- **Mọi lệnh Redis của service bỗng chậm 5 giây.** Một đoạn code gọi `BLPOP` với timeout 5 giây trên kết nối Lettuce dùng chung.
- **Tìm sản phẩm có cả thẻ "sale" và "new"** bằng cách tải hai danh sách về Java rồi giao, tốn băng thông.
- **Chọn ngẫu nhiên người trúng thưởng bị trùng người.** Dùng `SRANDMEMBER` với số âm, một người trúng hai lần.

### 1.2 List và Set là gì

**List** là danh sách các chuỗi theo thứ tự chèn, cho phép trùng. Thêm và lấy ở hai đầu là O(1); truy cập theo vị trí ở giữa là O(N). Hình dung như một hàng người: chen vào đầu hoặc cuối nhanh, tìm người thứ 5.000 phải đếm.

**Set** là tập hợp các chuỗi **không trùng, không thứ tự**. Thêm, xoá, kiểm tra phần tử là O(1); có phép giao, hợp, hiệu giữa các Set ngay trên Redis.

| | List | Set |
|---|---|---|
| Thứ tự | Theo chèn | Không |
| Trùng | Có | Không |
| Thao tác nhanh | Hai đầu (push, pop) | Thêm, xoá, kiểm tra thành viên |
| Thao tác chậm (O(N)) | Truy cập giữa, `LREM`, `LRANGE` lớn | `SMEMBERS`, phép toán trên tập lớn |
| Bài toán | Hàng đợi, danh sách gần đây, nhật ký ngắn | Thẻ, quan hệ, đánh dấu đã làm, chọn ngẫu nhiên |

**Một hình ảnh để dễ nhớ.** List giống một ống đựng bóng tennis: bỏ bóng vào đầu này, lấy ra đầu kia (hàng đợi), hoặc bỏ vào và lấy ra cùng một đầu (ngăn xếp); muốn lấy quả ở giữa phải đổ hết ra. Set giống một túi đựng thẻ tên không trùng: hỏi "có thẻ tên An không?" là thò tay vào biết ngay; đặt hai túi cạnh nhau tìm tên có trong cả hai túi (giao); nhưng không có khái niệm "thẻ đầu tiên".

Phép so sánh đúng ở chỗ: List mạnh ở hai đầu, Set mạnh ở câu hỏi thành viên. Nó thiếu một điểm: ống bóng của Redis có thể "chờ" (lệnh chặn): worker đứng ở đầu ống đợi, có bóng là nhận ngay.

**Vị trí trong hệ thống.**

```text
 catalog-service                    Redis                                    invoice-worker (3 pod)
 ┌──────────────────────┐         ┌───────────────────────────────────┐    ┌──────────────────────────┐
 │ khách xem sản phẩm    │──LPUSH─▶│ recent:901  [p4, p2, p3]  LTRIM 0 2 │    │                          │
 │ gắn thẻ               │──SADD──▶│ tags:p1001 {sale, new, hot}        │    │ BLMOVE q:invoice         │
 └──────────────────────┘         │ tag:sale   {p1001, p1002, ...}     │    │   → q:invoice:proc:w1    │
 order-service ──RPUSH────────────▶│ q:invoice  [job-2, job-3]          │◀───│ xử lý xong → LREM proc   │
                                   │ q:invoice:proc:w1 [job-1]          │    │ chết → job nằm lại ở proc│
                                   └───────────────────────────────────┘    └──────────────────────────┘
```

### 1.3 Dùng để làm gì

- **List:** danh sách N phần tử gần nhất (vừa xem, hoạt động gần đây), hàng đợi công việc đơn giản, ngăn xếp, nhật ký ngắn có giới hạn.
- **Set:** thẻ của một đối tượng, chỉ mục ngược (thẻ → đối tượng), đánh dấu "đã làm" (đã gửi email cho ai), danh sách cho phép hoặc chặn, chọn ngẫu nhiên không trùng.

### 1.4 List, Set hay kiểu khác

| Bài toán | List/Set | Lựa chọn tốt hơn khi |
|---|---|---|
| Hàng đợi việc nhỏ, một nhóm worker | List với `BLMOVE` | Cần nhiều nhóm đọc, phát lại, xác nhận theo message → Stream hoặc Kafka |
| Danh sách gần đây có trùng | List + `LREM` + `LTRIM` | Cần sắp theo thời gian và loại trùng tự nhiên → Sorted set với điểm là thời gian |
| Xếp hạng, theo điểm | Không | Sorted set |
| Đếm phần tử duy nhất rất lớn | Set tốn bộ nhớ | HyperLogLog (sai số nhỏ) |
| Hàng đợi hẹn giờ | Không | Sorted set với điểm là thời điểm chạy |

**Khi nào không dùng List làm hàng đợi:** khi mất một việc là không chấp nhận được mà Redis chưa có persistence phù hợp, khi cần nhiều consumer group đọc độc lập, khi cần phát lại lịch sử. Bài [Pub/Sub và Streams](redis-pubsub-streams) so sánh chi tiết.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Cấu trúc dữ liệu Redis](redis-data-structures).

- **Mục 2**: thuật ngữ và mô hình tư duy "lấy ra là mất, trừ khi chuyển đi".
- **Mục 3**: danh sách giới hạn, hàng đợi và lệnh chặn, hàng đợi tin cậy với `BLMOVE`, phép toán tập hợp, lấy ngẫu nhiên, encoding và độ phức tạp.
- **Mục 4**: danh sách vừa xem không trùng, worker xuất hoá đơn tin cậy, khôi phục việc của worker chết, tìm sản phẩm theo nhiều thẻ, chọn người trúng thưởng, đánh dấu đã gửi.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **LPUSH / RPUSH** | Thêm vào đầu (trái) / cuối (phải) List | `LPUSH recent:901 p4` |
| **LPOP / RPOP** | Lấy ra và xoá ở đầu / cuối | `RPOP q:invoice` |
| **Lệnh chặn** | Chờ tới khi có phần tử hoặc hết timeout | `BLPOP`, `BLMOVE`, `BLMPOP` |
| **LMOVE / BLMOVE** | Lấy từ List này, đẩy sang List khác, nguyên tử | Chuyển việc sang danh sách đang xử lý |
| **LTRIM** | Giữ một đoạn của List, bỏ phần còn lại | `LTRIM recent:901 0 19` |
| **SINTER / SUNION / SDIFF** | Giao / hợp / hiệu các Set | `SINTER tag:sale tag:new` |
| **SRANDMEMBER / SPOP** | Lấy ngẫu nhiên không xoá / có xoá | `SPOP lucky 3` |
| **intset** | Encoding cho Set toàn số nguyên nhỏ | `{1, 2, 3}` |
| **listpack** | Encoding gọn cho List, Set nhỏ | |

**Mô hình tư duy: lấy ra khỏi List là mất, trừ khi chuyển sang chỗ khác trong cùng lệnh.**

```text
 RPOP q:invoice           → việc rời Redis, chỉ còn trong bộ nhớ worker
                              worker chết = việc mất
 BLMOVE q:invoice q:invoice:proc:w1 LEFT RIGHT 5
                          → việc rời hàng đợi NHƯNG nằm trong danh sách đang xử lý
                              worker xong → LREM khỏi proc
                              worker chết → việc còn trong proc, có thể đưa lại
 Redis xử lý lệnh tuần tự: mỗi lệnh nguyên tử, việc không bao giờ ở hai nơi hay không ở đâu
```

## 3. Cơ chế hoạt động

Mục này đi qua sáu cơ chế: danh sách giới hạn, hàng đợi và lệnh chặn, hàng đợi tin cậy, phép toán tập hợp, lấy ngẫu nhiên, và encoding.

### 3.1 Danh sách giới hạn và loại trùng

Mẫu "N phần tử gần nhất" dùng ba lệnh:

1. `LREM key 0 value`: xoá mọi lần xuất hiện của phần tử (để không trùng). Độ phức tạp O(N), chấp nhận được khi N nhỏ (vài chục).
2. `LPUSH key value`: đưa lên đầu.
3. `LTRIM key 0 N-1`: chỉ giữ N phần tử đầu.

Đã thử với N = 3, xem lần lượt `p1, p2, p3, p2, p4`: kết quả `[p4, p2, p3]`: `p2` xem lại được đưa lên trước và không trùng, `p1` cũ nhất bị cắt. `LPOS recent:901 p3` trả `2` (vị trí của phần tử, từ Redis 6.0.6).

Ba lệnh rời nhau không nguyên tử; giữa chúng một request khác có thể chen vào, nhưng hậu quả tệ nhất là danh sách tạm thời có N+1 phần tử hoặc thứ tự lệch nhẹ: chấp nhận được với "vừa xem". Gửi ba lệnh trong một pipeline để tiết kiệm vòng mạng; cần nguyên tử thì dùng `MULTI` hoặc Lua.

Khi N lớn (hàng trăm) và cần loại trùng, `LREM` O(N) trở nên đắt; dùng Sorted set với điểm là thời gian (bài [Sorted set](redis-sorted-sets)): thêm lại phần tử chỉ cập nhật điểm, không trùng, và `ZREMRANGEBYRANK` để giới hạn.

**Hệ quả thực tế:** mọi List "gần đây" phải có `LTRIM`; không có giới hạn là một big key đang lớn dần.

### 3.2 Hàng đợi và lệnh chặn

Hàng đợi FIFO đơn giản: producer `RPUSH`, consumer `LPOP` (hoặc `LPUSH` và `RPOP`). Vấn đề là consumer làm gì khi hàng đợi rỗng:

- **Gọi `LPOP` liên tục**: tốn CPU và mạng cho cả worker lẫn Redis (sự cố "worker chiếm CPU").
- **Ngủ rồi gọi lại**: thêm độ trễ bằng thời gian ngủ.
- **Lệnh chặn** (`BLPOP`, `BRPOP`, `BLMOVE`, `BLMPOP`): kết nối chờ trên Redis tới khi có phần tử hoặc hết timeout. Không tốn CPU, nhận việc ngay khi có.

Đã thử: `BLPOP q:empty 1` trên hàng đợi rỗng chờ khoảng 1 giây rồi trả `(nil)`. Timeout `0` nghĩa là chờ vô hạn.

Hai điều cần biết về lệnh chặn:

1. **Lệnh chặn chiếm cả kết nối.** Redis không trả lời lệnh khác trên cùng kết nối cho tới khi lệnh chặn xong. Với Lettuce, nơi mọi thread dùng chung một kết nối (bài [Client Java](redis-java-clients)), một `BLPOP 5` làm **mọi** lệnh khác của ứng dụng chờ tới 5 giây: đó là sự cố "mọi lệnh chậm 5 giây". Lệnh chặn phải chạy trên kết nối riêng.
2. **Nhiều hàng đợi một lệnh.** `BLPOP qhigh qlow 5` lấy từ `qhigh` trước nếu có, nếu không thì `qlow`: hàng đợi ưu tiên đơn giản. `LMPOP`/`BLMPOP` (Redis 7.0) lấy nhiều phần tử một lần. Đã thử: `LMPOP 2 qhigh qa LEFT COUNT 5` khi `qhigh` rỗng trả tên `qa` và cả hai phần tử `a1`, `a2`.

**Hệ quả thực tế:** worker dùng lệnh chặn với timeout vài giây (để còn kiểm tra cờ dừng), trên kết nối riêng không dùng chung với phần còn lại của ứng dụng.

### 3.3 Hàng đợi tin cậy với BLMOVE

`RPOP`/`BLPOP` xoá việc khỏi Redis ngay khi worker nhận. Worker chết trước khi làm xong thì việc mất. Mẫu **hàng đợi tin cậy** dùng `LMOVE`/`BLMOVE` (Redis 6.2, thay cho `RPOPLPUSH` cũ): lấy việc ra khỏi hàng đợi và đẩy vào **danh sách đang xử lý** của worker trong một lệnh nguyên tử.

Đã chạy thử từng bước:

```text
RPUSH q:invoice job-1 job-2 job-3                          → 3
BLMOVE q:invoice q:invoice:processing:w1 LEFT RIGHT 1      → job-1
LRANGE q:invoice 0 -1                                      → job-2 job-3
LRANGE q:invoice:processing:w1 0 -1                        → job-1
(worker w1 chết, không xoá job-1)
LMOVE q:invoice:processing:w1 q:invoice RIGHT LEFT         → job-1   (đưa lại đầu hàng đợi)
LRANGE q:invoice 0 -1                                      → job-1 job-2 job-3
BLMOVE q:invoice q:invoice:processing:w2 LEFT RIGHT 1      → job-1   (worker w2 nhận)
LREM q:invoice:processing:w2 1 job-1                       → 1       (w2 làm xong, xoá)
```

Các quyết định trong mẫu này:

1. **Mỗi worker một danh sách đang xử lý** (`...:processing:<worker-id>`), để biết việc nào của ai.
2. **Làm xong thì `LREM`** việc khỏi danh sách của mình.
3. **Một tiến trình dọn dẹp** định kỳ kiểm tra danh sách của worker không còn sống (không gửi heartbeat) và chuyển việc về hàng đợi chính.
4. **Việc phải idempotent**: worker có thể làm xong việc rồi chết trước khi `LREM`, việc được đưa lại và làm lần hai (at-least-once).
5. **Giới hạn số lần thử**: việc lỗi mãi (poison) cần được đếm và chuyển sang hàng đợi lỗi thay vì quay vòng vô hạn.

Mẫu này chạy được nhưng phải tự viết heartbeat, dọn dẹp, đếm số lần thử. Redis Streams với consumer group có sẵn những thứ đó (pending list, `XCLAIM`/`XAUTOCLAIM`, số lần giao), nên với hàng đợi quan trọng, Streams thường là lựa chọn tốt hơn List (bài [Pub/Sub và Streams](redis-pubsub-streams)).

**Hệ quả thực tế:** hàng đợi List chỉ tin cậy khi dùng `BLMOVE` kèm danh sách đang xử lý, worker idempotent và tiến trình dọn dẹp; nếu cần những thứ đó, cân nhắc Streams.

### 3.4 Phép toán tập hợp

Set có phép giao, hợp, hiệu ngay trên Redis, tránh tải dữ liệu về ứng dụng:

| Lệnh | Kết quả | Ghi chú |
|---|---|---|
| `SINTER a b` | Phần tử có trong mọi Set | `SINTERSTORE` ghi kết quả vào key |
| `SUNION a b` | Phần tử có trong ít nhất một Set | `SUNIONSTORE` |
| `SDIFF a b` | Có trong `a` mà không có trong các Set sau | `SDIFFSTORE` |
| `SINTERCARD n a b [LIMIT k]` | Chỉ **đếm** giao (Redis 7.0) | Dừng sớm khi đạt `LIMIT` |
| `SISMEMBER a x`, `SMISMEMBER a x y` | Kiểm tra một / nhiều phần tử | O(1) mỗi phần tử |

Đã thử với `tags:p1 = {sale, new, hot}`, `tags:p2 = {sale, cheap}`: `SINTER` trả `sale`; `SUNION` trả `cheap hot new sale`; `SDIFF tags:p1 tags:p2` trả `hot new`; `SMISMEMBER tags:p1 hot cheap` trả `1 0`; `SINTERCARD 2 tags:p1 tags:p2` trả `1`.

Chi phí: `SINTER` khoảng O(N × M) với N là kích thước Set nhỏ nhất, M là số Set; `SUNION`/`SDIFF` O(tổng số phần tử). Trên các Set hàng triệu phần tử, đó là thao tác chặn Redis lâu. Khi Set lớn, giao trên tập nhỏ trước, dùng `SINTERCARD ... LIMIT` nếu chỉ cần biết "có ít nhất k", hoặc chuyển bài toán sang Query Engine (bài [JSON và Query Engine](redis-json-query-engine)).

**Hệ quả thực tế:** phép toán tập hợp trên Redis tốt cho tập vừa phải; đặt kết quả tạm (`...STORE`) có TTL nếu tái sử dụng.

### 3.5 Lấy ngẫu nhiên: SRANDMEMBER và SPOP

- `SRANDMEMBER key n` với **n dương**: tối đa n phần tử **khác nhau**, không xoá.
- `SRANDMEMBER key n` với **n âm**: đúng |n| phần tử, **có thể trùng**. Đã thử `SRANDMEMBER lucky -5` trên Set 3 phần tử: `u2 u2 u2 u1 u1`. Đây là sự cố "một người trúng hai lần".
- `SPOP key n`: lấy và **xoá** n phần tử khác nhau, nguyên tử. Đã thử `SPOP lucky 2` trên Set 3 phần tử: trả 2 phần tử, `SCARD` còn 1.

Cho bốc thăm trúng thưởng (mỗi người trúng tối đa một lần, nhiều đợt quay): `SPOP` là đúng, vì người đã trúng bị loại khỏi Set; nhiều instance cùng quay cũng không trúng trùng.

**Hệ quả thực tế:** cần phần tử không trùng thì dùng n dương hoặc `SPOP`; n âm chỉ cho lấy mẫu có hoàn lại.

### 3.6 Encoding, độ phức tạp và các hành vi chung

Encoding (đã thử trên Redis 8.2):

- Set toàn số nguyên nhỏ: `intset`. Đã thử `SADD ints 1 2 3`: `intset`; thêm `x`: chuyển `listpack`.
- Set nhỏ có chuỗi: `listpack` (tối đa `set-max-listpack-entries` 128 phần tử, mỗi phần tử ≤ 64 byte); 130 phần tử: `hashtable`.
- List: `listpack` khi nhỏ, `quicklist` (danh sách các listpack) khi lớn.

Độ phức tạp cần nhớ:

| O(1) | O(N) – nguy hiểm trên tập lớn |
|---|---|
| `LPUSH`, `RPUSH`, `LPOP`, `RPOP`, `LLEN` | `LRANGE 0 -1`, `LINDEX` giữa, `LREM`, `LPOS`, `LINSERT` |
| `SADD`, `SREM`, `SISMEMBER`, `SCARD` | `SMEMBERS`, `SINTER`/`SUNION`/`SDIFF` trên tập lớn |

Hai hành vi chung với mọi kiểu tập hợp:

- **Key rỗng tự biến mất.** Đã thử: `RPUSH tmp a`, `LPOP tmp`, `EXISTS tmp` trả `0`. Không cần xoá key khi hết phần tử, và `LLEN` trên key không tồn tại trả 0.
- **Sai kiểu báo lỗi.** Đã thử `LPUSH` lên key String: `WRONGTYPE Operation against a key holding the wrong kind of value`. Quy ước tên key theo kiểu (bài [Thiết kế key](redis-key-design)) tránh lỗi này.

Sơ đồ dưới đây theo một việc xuất hoá đơn khi worker chết giữa chừng, với hàng đợi tin cậy.

```flow
title: Worker chết giữa chừng: việc không mất nhờ danh sách đang xử lý
actors: order-service, Redis, Worker w1, Tiến trình dọn dẹp
order-service -> Redis: RPUSH q:invoice job-1
Worker w1 -> Redis: BLMOVE q:invoice q:invoice:processing:w1 LEFT RIGHT 5
Redis --> Worker w1: job-1 | job-1 rời hàng đợi nhưng nằm trong processing:w1.
Worker w1 -x Worker w1: pod bị kill khi đang gọi API xuất hoá đơn
Tiến trình dọn dẹp -> Redis: heartbeat của w1 đã quá hạn? có
Tiến trình dọn dẹp -> Redis: LMOVE q:invoice:processing:w1 q:invoice RIGHT LEFT (lặp tới khi rỗng) | Đưa job-1 về đầu hàng đợi.
Redis --> Tiến trình dọn dẹp: job-1
note: Worker khác nhận lại job-1; API xuất hoá đơn phải idempotent theo mã đơn vì job-1 có thể đã xuất một nửa
```

**Hệ quả thực tế:** giữ List và Set nhỏ hoặc truy cập ở hai đầu; tập lớn duyệt bằng `SSCAN`, không `SMEMBERS`.

## 4. Sử dụng trong thực tế

Mục này sửa sáu vấn đề của ShopNow ở mục 1.1. Lệnh đã chạy trên Redis 8.2; code Java dùng Spring Data Redis (`StringRedisTemplate`).

### 4.1 Danh sách vừa xem không trùng, có giới hạn

Bối cảnh: sửa sự cố "danh sách phình mãi và bị trùng".

```java
@Service
class RecentlyViewed {
    private static final int LIMIT = 20;
    private final StringRedisTemplate redis;

    void record(long customerId, String productId) {
        String key = "recent:" + customerId;
        redis.executePipelined((RedisCallback<Object>) c -> {
            byte[] k = key.getBytes(StandardCharsets.UTF_8), v = productId.getBytes(StandardCharsets.UTF_8);
            c.listCommands().lRem(k, 0, v);                  // bỏ lần xem cũ: không trùng
            c.listCommands().lPush(k, v);                    // đưa lên đầu
            c.listCommands().lTrim(k, 0, LIMIT - 1);         // giữ 20 phần tử
            c.keyCommands().expire(k, Duration.ofDays(30).toSeconds());
            return null;
        });
    }

    List<String> recent(long customerId) {
        return redis.opsForList().range("recent:" + customerId, 0, LIMIT - 1);   // tối đa 20: an toàn
    }
}
```

Với dữ liệu cũ đã phình, một job một lần chạy `LTRIM recent:* 0 19` qua `SCAN` (không `KEYS`). Từ đó mỗi key tối đa 20 phần tử.

### 4.2 Worker xuất hoá đơn tin cậy

Bối cảnh: sửa sự cố "mất việc khi deploy" và "worker chiếm CPU".

```java
@Component
class InvoiceWorker implements SmartLifecycle {
    private final String workerId = "w-" + hostname();
    private final StringRedisTemplate blockingRedis;   // template trên connection factory RIÊNG cho lệnh chặn
    private final StringRedisTemplate redis;
    private volatile boolean running;

    private void loop() {
        String processing = "q:invoice:processing:" + workerId;
        while (running) {
            String job = blockingRedis.opsForList().move(                 // BLMOVE ... LEFT RIGHT 5
                    "q:invoice", RedisListCommands.Direction.LEFT,
                    processing, RedisListCommands.Direction.RIGHT,
                    Duration.ofSeconds(5));
            redis.opsForValue().set("worker:alive:" + workerId, "1", Duration.ofSeconds(30));   // heartbeat
            if (job == null) continue;                                   // hết 5 giây chưa có việc
            try {
                invoiceApi.export(job);                                  // idempotent theo mã đơn
                redis.opsForList().remove(processing, 1, job);           // LREM khi xong
            } catch (Exception e) {
                handleFailure(job, processing, e);                       // đếm số lần thử, chuyển sang q:invoice:dead khi quá ngưỡng
            }
        }
    }
}
```

Hai chi tiết quan trọng:

- **`blockingRedis` dùng connection factory riêng** (một `LettuceConnectionFactory` thứ hai với `shareNativeConnection=false`). Spring Data Redis vốn chạy lệnh chặn như `BLMOVE` trên kết nối riêng (dedicated) ngay cả với template mặc định, nhưng tách hẳn factory làm điều đó rõ ràng, cho phép đặt timeout lệnh lớn hơn timeout của `BLMOVE`, và an toàn cả khi ai đó gọi lệnh chặn bằng lệnh thô hoặc Lettuce trực tiếp, trường hợp lệnh chặn sẽ giữ kết nối dùng chung và mọi lệnh khác của service chờ theo.
- **Timeout 5 giây** cho lệnh chặn: đủ dài để không tốn CPU, đủ ngắn để vòng lặp kiểm tra `running` và dừng sạch khi deploy.

### 4.3 Khôi phục việc của worker đã chết

Bối cảnh: hoàn thiện hàng đợi tin cậy.

```java
@Scheduled(fixedDelay = 30_000)
void recoverOrphans() {
    ScanOptions opts = ScanOptions.scanOptions().match("q:invoice:processing:*").count(100).build();
    try (Cursor<String> keys = redis.scan(opts)) {
        while (keys.hasNext()) {
            String processing = keys.next();
            String workerId = processing.substring("q:invoice:processing:".length());
            if (Boolean.TRUE.equals(redis.hasKey("worker:alive:" + workerId))) continue;   // worker còn sống
            String job;
            while ((job = redis.opsForList().move(processing, RedisListCommands.Direction.RIGHT,
                    "q:invoice", RedisListCommands.Direction.LEFT)) != null) {           // LMOVE về đầu hàng đợi
                log.warn("Đưa lại việc {} của worker {}", job, workerId);
            }
        }
    }
}
```

Chạy trên nhiều instance cũng an toàn: `LMOVE` nguyên tử nên một việc chỉ được chuyển một lần. Việc được đưa về **đầu** hàng đợi để không phải chờ sau các việc mới.

### 4.4 Tìm sản phẩm theo nhiều thẻ

Bối cảnh: sửa sự cố "tải hai danh sách về Java rồi giao".

Chỉ mục ngược: mỗi thẻ một Set chứa id sản phẩm.

```text
SADD tag:sale p1001 p1002 p1005
SADD tag:new  p1001 p1003
SINTER tag:sale tag:new                     → p1001
SINTERCARD 2 tag:sale tag:new LIMIT 1       → 1   (chỉ cần biết "có ít nhất một")
```

Khi gắn hoặc bỏ thẻ, cập nhật cả hai chiều (`tags:p1001` và `tag:sale`) trong một `MULTI` để không lệch. Với tập lớn (thẻ "sale" có 2 triệu sản phẩm), `SINTER` trên Redis sẽ chặn lâu; khi đó chuyển việc lọc sang search engine hoặc Query Engine, Redis chỉ giữ chỉ mục cho thẻ nhỏ.

### 4.5 Chọn người trúng thưởng không trùng

Bối cảnh: sửa sự cố "một người trúng hai lần".

```text
SADD lucky:2026-12 u901 u902 u903 ...          # người đủ điều kiện
SPOP lucky:2026-12 3                           # 3 người trúng, đồng thời bị loại khỏi Set
```

```java
List<String> winners = redis.opsForSet().pop("lucky:2026-12", 3);   // SPOP key 3
```

Kết quả `SPOP` cần lưu bền ngay (database), vì Set đã mất những người đó. Nếu cần quay lại hoặc kiểm toán, sao chép Set trước khi quay (`SUNIONSTORE lucky:2026-12:snapshot lucky:2026-12`).

### 4.6 Đánh dấu "đã gửi" để không gửi trùng

Bối cảnh: job gửi email khuyến mãi chạy lại sau lỗi không được gửi trùng.

```java
boolean firstTime = redis.opsForSet().add("sent:promo-1205", customerId) == 1;   // SADD trả 1 nếu mới
if (firstTime) mailer.send(customerId);
```

`SADD` trả số phần tử **mới** được thêm, nên nó vừa đánh dấu vừa cho biết lần đầu hay không, nguyên tử. Set có TTL theo đợt (`EXPIRE sent:promo-1205 604800`). Thứ tự `SADD` trước rồi gửi sau nghĩa là gửi lỗi thì không gửi lại (at-most-once); muốn at-least-once thì gửi trước rồi `SADD`, chấp nhận khả năng gửi trùng khi chết giữa hai bước. Với 10 triệu khách, Set này tốn hàng trăm MB; khi chỉ cần "gần đúng" có thể dùng Bloom filter (bài [Bitmap, HyperLogLog và Bloom](redis-bitmaps-hyperloglog)).


### 4.7 Kiểm chứng bằng test

Bối cảnh: hàng đợi tin cậy và danh sách giới hạn là những chỗ sai lệch chỉ lộ ra khi có sự cố; test tái hiện sự cố đó một cách có chủ đích. Test tích hợp với `redis:8.2` trong Testcontainers:

```java
@Test
void recentlyViewedIsBoundedAndUnique() {
    for (String p : List.of("p1", "p2", "p3", "p2", "p4")) recent.record(901, p);
    for (int i = 0; i < 100; i++) recent.record(901, "x" + i);
    assertThat(redis.opsForList().size("recent:901")).isEqualTo(20);
    assertThat(recent.recent(901)).doesNotHaveDuplicates();
}

@Test
void jobOfDeadWorkerIsRecovered() {
    redis.opsForList().rightPush("q:invoice", "job-1");
    // worker w1 nhận việc rồi "chết": không LREM, không gia hạn heartbeat
    redis.opsForList().move("q:invoice", RedisListCommands.Direction.LEFT,
            "q:invoice:processing:w1", RedisListCommands.Direction.RIGHT);
    recovery.recoverOrphans();                                   // w1 không có worker:alive
    assertThat(redis.opsForList().range("q:invoice", 0, -1)).containsExactly("job-1");
    assertThat(redis.hasKey("q:invoice:processing:w1")).isFalse();
}

@Test
void winnersAreDistinct() {
    redis.opsForSet().add("lucky:test", "u1", "u2", "u3", "u4");
    List<String> winners = redis.opsForSet().pop("lucky:test", 3);
    assertThat(winners).hasSize(3).doesNotHaveDuplicates();
    assertThat(redis.opsForSet().size("lucky:test")).isEqualTo(1);
}

@Test
void blockingWorkerDoesNotSlowOtherCommands() throws Exception {
    var worker = CompletableFuture.runAsync(() -> blockingRedis.opsForList()
            .leftPop("q:empty", Duration.ofSeconds(2)));
    Thread.sleep(100);
    long t0 = System.nanoTime();
    redis.opsForValue().get("any");                              // template chung
    assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofMillis(200));
    worker.get();
}
```

Test cuối là hàng rào cho sự cố "mọi lệnh chậm 5 giây": nếu ai đó cho worker dùng chung kết nối với phần còn lại theo cách khiến lệnh chặn giữ kết nối chung, `get` phải chờ gần 2 giây và test đỏ. Test thứ hai cho thấy tại sao mẫu hàng đợi tin cậy cần tiến trình dọn dẹp: không có `recoverOrphans`, `job-1` nằm mãi trong danh sách của worker đã chết.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đến từ việc quên rằng List và Set không tự giới hạn và lệnh lấy ra là xoá.

### 5.1 List không giới hạn

- **Triệu chứng:** bộ nhớ Redis tăng đều; một số key List có hàng chục nghìn phần tử; `LRANGE 0 -1` chậm.
- **Nguyên nhân:** `LPUSH` mà không `LTRIM` (mục 3.1).
- **Cách phát hiện:** `redis-cli --bigkeys`, `LLEN` trên mẫu key.
- **Cách sửa:** `LTRIM` sau mỗi `LPUSH`; dọn dữ liệu cũ một lần bằng `SCAN`.

### 5.2 Hàng đợi RPOP mất việc

- **Triệu chứng:** một số việc không bao giờ được xử lý, nhất là sau deploy hoặc OOM.
- **Nguyên nhân:** `RPOP`/`BLPOP` xoá việc khỏi Redis trước khi worker làm xong (mục 3.3).
- **Cách phát hiện:** đối soát việc tạo ra với việc hoàn tất.
- **Cách sửa:** `BLMOVE` sang danh sách đang xử lý, worker idempotent, tiến trình dọn dẹp; hoặc Streams.

### 5.3 Lệnh chặn trên kết nối dùng chung

- **Triệu chứng:** mọi lệnh Redis của service chậm đúng bằng timeout của lệnh chặn.
- **Nguyên nhân:** `BLPOP`/`BLMOVE` trên kết nối Lettuce dùng chung; Redis không trả lời lệnh khác trên kết nối đó tới khi lệnh chặn xong (mục 3.2; đo được ở bài [Client Java](redis-java-clients): `GET` chờ gần 2 giây sau một `BLPOP 2`).
- **Cách phát hiện:** độ trễ lệnh tăng đều đặn bằng một con số cố định; `CLIENT LIST` thấy kết nối ở trạng thái `blocked`.
- **Cách sửa:** connection factory riêng cho lệnh chặn.

### 5.4 SMEMBERS và phép toán trên Set lớn

- **Triệu chứng:** Redis đứng hình vài trăm mili giây; `SLOWLOG` có `SMEMBERS` hoặc `SINTER`.
- **Nguyên nhân:** lệnh O(N) trên Set hàng triệu phần tử (mục 3.4, 3.6).
- **Cách phát hiện:** `SLOWLOG GET`, `--bigkeys`.
- **Cách sửa:** `SSCAN`; `SINTERCARD ... LIMIT`; chia nhỏ Set; chuyển lọc sang search engine.

### 5.5 SRANDMEMBER với số âm

- **Triệu chứng:** một người trúng thưởng hai lần.
- **Nguyên nhân:** n âm cho phép trùng (mục 3.5).
- **Cách phát hiện:** kết quả có phần tử lặp.
- **Cách sửa:** `SPOP` khi cần loại người đã trúng; n dương khi chỉ cần mẫu không trùng.

:::pitfall Hàng đợi List làm thay Kafka
List thiếu những thứ hàng đợi quan trọng cần: nhiều nhóm consumer đọc độc lập, phát lại lịch sử, xác nhận theo message, đếm số lần giao. Tự viết chúng trên List nhanh chóng thành một hệ thống khó đúng. Việc nhỏ, một nhóm worker: List với `BLMOVE`; cần xác nhận và phục hồi: Redis Streams; cần nhiều nhóm, giữ lịch sử lâu, phát lại: Kafka.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn khi dùng List và Set.

**Hàng đợi trên Redis:**

| Cách | Mất việc khi worker chết | Phục hồi | Nhiều nhóm đọc | Độ phức tạp |
|---|---|---|---|---|
| `LPUSH` + `RPOP` | Có | Không | Không | Thấp |
| `BLMOVE` + danh sách đang xử lý | Không | Tự viết (heartbeat, dọn dẹp) | Không | Trung bình |
| Streams + consumer group | Không | Có sẵn (`XAUTOCLAIM`) | Có | Trung bình |

**Danh sách gần đây:**

| | List + LREM + LTRIM | Sorted set (điểm = thời gian) |
|---|---|---|
| Loại trùng | `LREM` O(N) | Tự nhiên (cập nhật điểm) |
| Giới hạn | `LTRIM` | `ZREMRANGEBYRANK` |
| Hợp với | N nhỏ (≤ vài chục) | N lớn hơn, cần thời gian |

**Lấy ngẫu nhiên:**

| Lệnh | Xoá | Trùng |
|---|---|---|
| `SRANDMEMBER k n` (n > 0) | Không | Không |
| `SRANDMEMBER k -n` | Không | Có thể |
| `SPOP k n` | Có | Không |

**Cây quyết định nhanh:**

```text
Cần một tập phần tử?
├─ Theo thứ tự chèn, thao tác ở hai đầu  → List
│    ├─ "N gần nhất"             → LPUSH + LTRIM (+ LREM nếu loại trùng, N nhỏ)
│    └─ hàng đợi việc            → BLMOVE sang processing, kết nối riêng, idempotent
│                                   cần xác nhận/phục hồi có sẵn → Streams; nhiều nhóm, lịch sử → Kafka
├─ Không trùng, hỏi "có trong tập?"     → Set
│    ├─ thẻ, chỉ mục ngược        → SINTER/SUNION trên tập vừa phải
│    ├─ chọn ngẫu nhiên không trùng → SPOP
│    └─ rất lớn, chấp nhận gần đúng → Bloom filter / HyperLogLog
└─ Cần theo điểm hoặc thời gian         → Sorted set
```

## 7. Góc phỏng vấn

Câu hỏi về List và Set thường xuất hiện dưới dạng "làm hàng đợi bằng Redis" và "lưu thẻ/quan hệ". Người phỏng vấn muốn thấy bạn biết lấy ra là xoá và cách làm hàng đợi tin cậy.

:::interview "Làm hàng đợi công việc bằng Redis List thế nào để không mất việc khi worker chết?"
**Cấu trúc câu trả lời:**

1. `LPUSH`/`RPOP` mất việc: việc rời Redis ngay khi worker nhận.
2. Dùng `BLMOVE` (hoặc `RPOPLPUSH` cũ) chuyển việc sang danh sách đang xử lý của worker trong một lệnh nguyên tử; làm xong thì `LREM`.
3. Worker gửi heartbeat; tiến trình dọn dẹp chuyển việc của worker chết về hàng đợi bằng `LMOVE`.
4. Việc phải idempotent (at-least-once); đếm số lần thử, quá ngưỡng thì chuyển sang hàng đợi lỗi.
5. Lệnh chặn chạy trên kết nối riêng, timeout ngắn để dừng sạch.

**Điểm cộng:** khi cần xác nhận, phục hồi có sẵn, nhiều nhóm đọc thì dùng Streams hoặc Kafka; lệnh chặn trên kết nối Lettuce dùng chung làm chậm mọi lệnh.

**Câu trả lời bị trừ điểm:** "dùng BLPOP là đủ".
:::

:::interview "Tìm sản phẩm có cả thẻ sale và new bằng Redis. Có rủi ro gì?"
**Trả lời:** chỉ mục ngược mỗi thẻ một Set id sản phẩm, rồi `SINTER tag:sale tag:new` chạy trên Redis, không tải dữ liệu về ứng dụng; cần đếm thì `SINTERCARD` với `LIMIT`. Khi gắn hoặc bỏ thẻ, cập nhật cả Set theo sản phẩm và Set theo thẻ trong `MULTI`. Rủi ro: phép giao khoảng O(N × M) với N là Set nhỏ nhất, nên với thẻ có hàng triệu sản phẩm thì chặn Redis; khi đó chuyển lọc sang search engine hoặc Query Engine, và không bao giờ dùng `SMEMBERS` trên Set lớn.

**Câu trả lời bị trừ điểm:** "lấy SMEMBERS hai thẻ về rồi giao trong Java".
:::

## Key takeaways

- List giữ thứ tự chèn và cho phép trùng, nhanh ở hai đầu; Set không trùng, kiểm tra thành viên O(1), có giao, hợp, hiệu.
- Mọi List "gần đây" cần LTRIM; không giới hạn là big key đang lớn dần.
- `RPOP` làm mất việc khi worker chết; hàng đợi tin cậy dùng `BLMOVE` sang danh sách đang xử lý, worker idempotent và dọn dẹp.
- Lệnh chặn chiếm cả kết nối: chạy trên kết nối riêng, timeout ngắn.
- `SPOP` lấy ngẫu nhiên không trùng; `SRANDMEMBER` với số âm có thể trùng.
- Lệnh O(N) như SMEMBERS, LRANGE 0 -1, SINTER trên tập lớn chặn Redis; dùng SSCAN và giữ tập nhỏ.
