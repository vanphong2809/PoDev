---
id: art-distributed-rate-limiter
slug: distributed-rate-limiter
title: "Distributed rate limiter: thuật toán, Redis Lua, nhiều tầng và khi Redis lỗi"
summary: "Thiết kế rate limiter cho gateway nhiều node: fixed window, sliding window, token bucket, leaky bucket, GCRA; trạng thái chung nguyên tử bằng Lua trên Redis; kiểm tra cục bộ và toàn cục; fail-open hay fail-closed."
topic: system-design
subtopic: "Chuyên gia"
level: expert
readTimeMin: 31
tags: [rate-limiting, redis, lua, token-bucket, sliding-window, api-gateway, spring-cloud-gateway]
updatedAt: 2026-11-13
relatedQuestions: [q-system-design-06, q-system-design-31]
relatedArticles: [redis-cluster-hash-slots, redis-distributed-lock, system-design-resilience, system-design-flash-sale, redis-sorted-sets]
---

Rate limiter là câu hỏi system design kinh điển vì nhỏ gọn nhưng đụng đủ thứ: thuật toán, tính nguyên tử, độ trễ, chịu lỗi, và vận hành. Câu trả lời "dùng Redis `INCR`" đúng một phần; câu trả lời của Senior+ giải thích được vì sao `INCR` với cửa sổ cố định cho lọt gấp đôi giới hạn, vì sao đọc rồi ghi ở phía ứng dụng là sai, và hệ thống làm gì khi chính Redis chậm. Bài này dựng rate limiter cho API đối tác của ShopNow, từ thuật toán tới gateway nhiều node.

## 1. Tổng quan: rate limiter là gì và tại sao cần

Mục này trả lời: rate limiter giải quyết vấn đề gì, đặt ở đâu trong hệ thống, và khi nào nó không phải là công cụ đúng.

### 1.1 Vấn đề cần giải quyết

**ShopNow** mở API catalog và đặt hàng cho đối tác (sàn so sánh giá, ứng dụng bán hàng). Trong một quý có ba sự cố:

- Một đối tác triển khai bản lỗi, vòng lặp thử lại gửi 5.000 request mỗi giây vào `/partner/products`. Catalog service quá tải, mọi khách hàng khác của ShopNow bị chậm theo.
- Bot gửi yêu cầu OTP đăng nhập liên tục tới hàng nghìn số điện thoại; hoá đơn SMS tháng đó tăng gấp ba.
- Một đối tác gói miễn phí dùng nhiều tài nguyên hơn đối tác gói trả tiền, vì không có gì phân biệt hai bên.

Cả ba cần cùng một cơ chế: **giới hạn số thao tác** một đối tượng được làm trong một khoảng thời gian, và từ chối nhanh phần vượt.

### 1.2 Rate limiter là gì

**Rate limiter** quyết định cho mỗi request: **cho qua** hay **từ chối** (thường là HTTP `429 Too Many Requests`), dựa trên số lượng request mà cùng một **khoá** (API key, người dùng, IP, số điện thoại) đã gửi gần đây.

Hình dung cửa soát vé ở ga tàu điện giờ cao điểm. Nhân viên cho tối đa một số người lên sân ga mỗi phút; ai tới sau phải chờ ngoài cửa. Sân ga (hệ thống phía sau) không bao giờ quá tải, dù bên ngoài đông bao nhiêu. Với rate limiter **phân tán**, ga có nhiều cửa soát (nhiều node gateway): các cửa phải dùng **chung một bộ đếm**, nếu không mỗi cửa cho đủ hạn mức riêng và sân ga nhận gấp nhiều lần.

### 1.3 Dùng để làm gì

- **Bảo vệ tài nguyên**: một client lỗi không kéo sập hệ thống của mọi người.
- **Công bằng giữa các tenant**: mỗi đối tác có phần của mình.
- **Chống lạm dụng**: dò mật khẩu, spam OTP, cào dữ liệu.
- **Kiểm soát chi phí**: SMS, gọi API trả phí bên ngoài, gọi mô hình ngôn ngữ.
- **Gói dịch vụ**: gói miễn phí 10 request mỗi giây, gói doanh nghiệp 500.

### 1.4 Khi nào rate limiter không phải công cụ đúng

- **Bảo vệ khỏi quá tải tổng**: rate limiter giới hạn theo **từng khoá**; 10.000 client hợp lệ cùng tới vẫn làm quá tải. Cần thêm **load shedding** theo sức chứa (bài [Resilience](system-design-resilience), mục load shedding) và autoscaling.
- **DDoS quy mô lớn ở tầng mạng**: lưu lượng hàng trăm Gbps phải chặn ở CDN, WAF, nhà cung cấp mạng; rate limiter của ứng dụng chết trước khi kịp đếm.
- **Thứ tự và công bằng tuyệt đối** (ai tới trước mua trước trong flash sale): đó là bài toán hàng đợi (bài [Flash sale](system-design-flash-sale)).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Caching](system-design-caching) (Redis, TTL), [Resilience](system-design-resilience) (timeout, circuit breaker), [Redis Cluster và hash slot](redis-cluster-hash-slots).

- **Mục 2**: thuật ngữ.
- **Mục 3**: năm thuật toán (fixed window, sliding window log, sliding window counter, token bucket, leaky bucket và GCRA); trạng thái chung trên Redis bằng Lua; hành vi khi Redis chậm hoặc chết.
- **Mục 4**: rate limiter cho API đối tác của ShopNow: chọn khoá và thuật toán, script Lua, service Spring có timeout, circuit breaker và đường lui cục bộ, filter trả `429`, gateway nhiều tầng, token leasing, giới hạn theo chi phí.
- **Mục 5–7**: các bẫy; so sánh; vận hành.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn chọn được thuật toán theo yêu cầu, viết được script Redis nguyên tử, và thiết kế được limiter không trở thành điểm lỗi đơn lẻ.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Khoá giới hạn** | Đối tượng được đếm riêng | API key, user id, IP, số điện thoại |
| **Hạn mức (limit)** | Số thao tác cho phép trong một khoảng | 100 request mỗi phút |
| **Burst** | Số request dồn dập cho phép trong thời gian rất ngắn | Mở app bắn 20 request cùng lúc |
| **Token bucket** | Xô chứa tối đa B token, nạp r token mỗi giây, mỗi request lấy token | B = 100, r = 50/s |
| **Fail-open / fail-closed** | Khi limiter lỗi: cho qua / từ chối | API thường fail-open, OTP fail-closed |
| **Lua script trên Redis** | Đoạn mã chạy nguyên tử trong Redis | Đọc, tính, ghi trong một lệnh |
| **Token leasing** | Node xin trước một lô token từ kho chung, tiêu cục bộ | Xin 20 token mỗi lần |
| **`429` + `Retry-After`** | Mã từ chối và thời gian nên chờ | `Retry-After: 2` |

**Mô hình tư duy:** rate limiter là **một bộ đếm có quy tắc quên**. Các thuật toán khác nhau ở cách "quên" request cũ (cắt theo phút, trượt theo thời gian, nạp lại dần). Phiên bản phân tán thêm hai câu hỏi: bộ đếm đặt ở đâu để mọi node thấy chung, và làm gì khi không với tới nó.

## 3. Cơ chế hoạt động

Mục này đi qua từng thuật toán với cách lưu trạng thái và điểm yếu, rồi tới cách làm chúng nguyên tử trên Redis và cách xử lý khi Redis gặp sự cố.

### 3.1 Fixed window counter

Chia thời gian thành các cửa sổ cố định (mỗi phút), mỗi khoá một bộ đếm cho cửa sổ hiện tại:

```text
key = rl:partner-abc:202611132001       (phút 20:01)
INCR key                                -> 37
EXPIRE key 60   (chỉ đặt lần đầu)
37 <= 100 ? cho qua : từ chối
```

Ưu điểm: một số nguyên mỗi khoá, một lệnh `INCR` nguyên tử. Điểm yếu là **biên cửa sổ**: client gửi 100 request lúc 20:00:59,5 và 100 request lúc 20:01:00,1. Mỗi cửa sổ đều đúng hạn mức, nhưng hệ thống phía sau nhận **200 request trong 0,6 giây**, gấp đôi ý định. Thêm nữa, nhiều client cùng bị "mở khoá" đúng đầu phút tạo đỉnh tải đồng loạt.

Một chi tiết hay sai: `INCR` rồi `EXPIRE` là hai lệnh; ứng dụng chết giữa chừng thì khoá không bao giờ hết hạn và client bị chặn vĩnh viễn. Gộp vào một script hoặc dùng `SET key 0 EX 60 NX` trước `INCR`.

### 3.2 Sliding window log

Lưu **thời điểm của từng request** trong cửa sổ trượt (một sorted set mỗi khoá):

```text
ZREMRANGEBYSCORE key 0 (now - 60000)    xoá request cũ hơn 60 giây
ZCARD key                               đếm số còn lại
nếu < 100: ZADD key now <id duy nhất>, cho qua
```

Chính xác tuyệt đối: mọi khoảng 60 giây bất kỳ có không quá 100 request. Cái giá là **bộ nhớ tỉ lệ với số request**: hạn mức 1.000 mỗi phút cho 1 triệu khoá là tới 1 tỉ phần tử sorted set, mỗi phần tử vài chục byte, hàng chục GB. Chỉ hợp với hạn mức nhỏ (5 lần đăng nhập mỗi 15 phút).

### 3.3 Sliding window counter

Xấp xỉ cửa sổ trượt bằng hai bộ đếm cố định: cửa sổ hiện tại và cửa sổ trước, giả định request của cửa sổ trước phân bố đều:

```text
ước lượng = đếm_trước × (1 − thời_gian_đã_trôi_trong_cửa_sổ_hiện_tại / độ_dài_cửa_sổ) + đếm_hiện_tại
```

Ví dụ hạn mức 100 mỗi phút, phút trước có 80 request, phút này có 30 request, đang ở giây thứ 15 (25% cửa sổ): ước lượng `80 × 0,75 + 30 = 90`, cho qua. Bộ nhớ chỉ hai số mỗi khoá, không còn đỉnh gấp đôi ở biên. Sai số xuất hiện khi request của cửa sổ trước dồn vào cuối (ước lượng thấp hơn thực tế) hoặc đầu cửa sổ; với lưu lượng thông thường, sai số nhỏ. Đây là lựa chọn tốt khi hạn mức cần **dễ giải thích** cho khách hàng ("100 request mỗi phút").

### 3.4 Token bucket

Mỗi khoá có một xô chứa tối đa **B** token (dung lượng, quyết định burst), được nạp **r** token mỗi giây (tốc độ dài hạn). Mỗi request lấy một token (hoặc nhiều, nếu thao tác đắt); hết token thì từ chối.

Không cần tiến trình nạp token chạy nền: lưu hai giá trị **số token** và **thời điểm cập nhật cuối**, và nạp **lười** khi có request:

```text
tokens = min(B, tokens_cũ + (now − ts_cũ) × r)
nếu tokens >= cost: tokens -= cost, cho qua
ts = now
```

Ví dụ B = 100, r = 50/s. Đối tác im lặng 2 giây thì xô đầy 100 token, có thể bắn 100 request liền (burst), sau đó bị giới hạn ở 50 request mỗi giây. Trong mọi khoảng thời gian T, số request được cho qua không vượt quá `B + r × T`. Token bucket mô tả đúng hành vi của client thật (dồn dập ngắn rồi im) nên là thuật toán mặc định của nhiều gateway (Spring Cloud Gateway, Envoy, các API gateway của nhà cung cấp cloud).

### 3.5 Leaky bucket và GCRA

**Leaky bucket dạng hàng đợi**: request vào một hàng đợi dung lượng Q và được **xả ra với tốc độ cố định** r; hàng đợi đầy thì từ chối. Khác token bucket, leaky bucket **làm mượt đầu ra**: phía sau luôn nhận đều đặn r request mỗi giây, không có burst. Cái giá là request phải **chờ** trong hàng, tăng độ trễ. Hợp khi phía sau thật sự không chịu được burst: gửi SMS qua nhà cung cấp giới hạn 100 tin mỗi giây, gọi API bên thứ ba có hạn mức cứng.

**Leaky bucket dạng đo lường** (không xếp hàng, chỉ cho qua hoặc từ chối) tương đương token bucket. Một cách cài đặt gọn là **GCRA** (Generic Cell Rate Algorithm): chỉ lưu **một** giá trị, "thời điểm đến lý thuyết" TAT của request kế tiếp. Với khoảng cách giữa hai request `T = 1/r` và dung sai burst `τ`:

```text
nếu now < TAT − τ: từ chối (tới quá sớm)
ngược lại: TAT = max(TAT, now) + T, cho qua
```

GCRA được dùng trong module redis-cell (lệnh `CL.THROTTLE`) và một số thư viện; ưu điểm là một giá trị thay vì hai, và dễ tính `Retry-After` chính xác (`TAT − τ − now`).

### 3.6 Trạng thái chung trên Redis: vì sao phải nguyên tử

Nếu mỗi node gateway giữ bộ đếm trong bộ nhớ riêng, với N node, hạn mức thực tế thành **N lần**, và thay đổi khi autoscaling thêm bớt node. Cần một kho trạng thái chung: nhanh (dưới mili-giây trong cùng vùng), có thao tác nguyên tử, tự hết hạn khoá. Redis đáp ứng cả ba.

Cách làm sai phổ biến là đọc rồi ghi từ ứng dụng:

```text
Node A: HMGET bucket -> tokens = 1          Node B: HMGET bucket -> tokens = 1
Node A: tokens >= 1, HSET tokens = 0        Node B: tokens >= 1, HSET tokens = 0
        => cả hai cho qua, xô chỉ có 1 token
```

Redis thực thi lệnh **tuần tự trên một luồng**, và một script Lua chạy **trọn vẹn** trước khi lệnh khác được thực thi. Đặt toàn bộ "đọc, tính, ghi" vào một script là có tính nguyên tử mà không cần khoá:

```flow
title: Token bucket nguyên tử bằng Lua trên Redis
actors: Gateway node A, Gateway node B, Redis
Gateway node A -> Redis: EVALSHA token_bucket rl:partner-abc 100 50 1 | Gửi mã băm của script đã nạp, không gửi lại cả đoạn mã.
Gateway node B -> Redis: EVALSHA token_bucket rl:partner-abc 100 50 1 | Tới gần như cùng lúc, nhưng phải chờ script của A chạy xong.
Redis -> Redis: script của A: TIME, HMGET, nạp lười, còn 1 token, trừ còn 0, HSET, PEXPIRE | Toàn bộ chạy liền một mạch, không lệnh nào chen vào giữa.
Redis --> Gateway node A: {1, 0, 0}: cho qua, còn 0 token
Redis -> Redis: script của B: đọc thấy 0,4 token sau khi nạp lười, không đủ | B thấy kết quả đã ghi của A.
Redis --> Gateway node B: {0, 0, 12}: từ chối, thử lại sau 12 ms
Gateway node B -> Gateway node B: trả 429 với Retry-After | Retry-After tính tròn lên theo giây.
```

Ba chi tiết của script (mục 4.2):

1. **Thời gian lấy từ `TIME` của Redis**, không từ đồng hồ của node ứng dụng: các node gateway lệch giờ vài chục mili-giây sẽ làm phép nạp lười sai. Từ Redis 5, script được sao chép sang bản sao theo **hiệu ứng** (các lệnh ghi thực tế) thay vì chạy lại script, nên dùng lệnh không tất định như `TIME` trước lệnh ghi là hợp lệ; Redis 7 chỉ còn chế độ này.
2. **Khoá tự hết hạn** (`PEXPIRE`) sau khoảng thời gian đủ để xô đầy lại, để khoá của client ngừng gọi tự dọn.
3. **Một script chỉ đụng các khoá truyền qua `KEYS`**, và trên Redis Cluster các khoá đó phải cùng hash slot (dùng hash tag `{...}` khi script đụng nhiều khoá); script một khoá luôn hợp lệ.

Mỗi lần gọi là một round trip mạng, khoảng 0,2–1 ms trong cùng vùng. Một node Redis xử lý được khoảng 100.000 lần gọi script đơn giản mỗi giây; vượt mức đó thì phân khoá ra nhiều shard của Cluster, hoặc giảm số lần gọi bằng token leasing (mục 4.5).

### 3.7 Khi Redis chậm hoặc chết

Rate limiter nằm trên đường đi của **mọi** request. Nếu nó chờ Redis vô thời hạn, lúc Redis chậm thì chính limiter làm sập hệ thống nó được thiết kế để bảo vệ. Ba quyết định:

1. **Timeout rất ngắn** cho lời gọi limiter: 20–50 ms, so với p99 bình thường dưới 2 ms. Quá thời gian là coi như Redis không trả lời.
2. **Circuit breaker** quanh lời gọi Redis: khi tỉ lệ lỗi cao, mở mạch và không gọi nữa trong một khoảng, để không tốn 50 ms timeout ở mỗi request (bài [Resilience](system-design-resilience)).
3. **Hành vi khi không có Redis**, quyết định theo **từng loại hạn mức**:
   - **Fail-open** (cho qua): API catalog, tìm kiếm. Mất giới hạn vài phút ít hại hơn từ chối mọi khách hàng.
   - **Fail-closed** (từ chối): gửi OTP, đăng nhập, thao tác tốn tiền. Mất giới hạn vài phút là cửa cho kẻ tấn công.
   - **Đường lui cục bộ**: mỗi node dùng một token bucket trong bộ nhớ với hạn mức `limit / số_node` (cộng một chút dư). Không chính xác toàn cục, nhưng vẫn chặn được client lỗi gửi hàng nghìn request mỗi giây. Đây thường là lựa chọn tốt nhất cho API đối tác.

Hệ quả thực tế: phải **đo tỉ lệ request đi qua đường lui** và cảnh báo khi nó khác 0 trong thời gian dài; "limiter đang fail-open" là trạng thái mà không ai biết nếu không đo.

### 3.8 Cùng một chuỗi request, năm kết quả khác nhau

Để thấy khác biệt, cho một client gửi theo mẫu sau với hạn mức "10 request mỗi giây": im lặng 5 giây, rồi gửi 30 request trong 200 ms cuối của giây thứ 5, rồi 30 request trong 200 ms đầu của giây thứ 6.

- **Fixed window** (cửa sổ 1 giây, hạn mức 10): cho qua 10 request cuối giây 5 và 10 request đầu giây 6, tức **20 request trong 0,4 giây**, hệ thống phía sau nhận gấp 5 lần tốc độ dự định trong khoảnh khắc đó.
- **Sliding window log**: trong bất kỳ khoảng 1 giây nào cũng chỉ 10 request; đợt thứ hai bị từ chối gần hết vì 10 request của đợt đầu vẫn nằm trong cửa sổ.
- **Sliding window counter**: gần với log; ở đầu giây 6, ước lượng gần bằng toàn bộ đếm của giây 5, nên đợt thứ hai cũng bị từ chối gần hết.
- **Token bucket** (B = 20, r = 10/s): sau 5 giây im lặng xô đầy 20 token, cho qua 20 request của đợt đầu, đợt thứ hai chỉ có thêm khoảng 2–4 token nạp lại trong 0,2–0,4 giây. Burst 20 là **chủ ý** khi chọn B = 20.
- **Leaky bucket hàng đợi** (Q = 20, xả 10/s): nhận 20 request vào hàng đợi, từ chối phần còn lại, nhưng phía sau nhận **đều** 10 request mỗi giây; request cuối hàng chờ tới 2 giây.

Không thuật toán nào "đúng" hơn; chúng khác nhau ở điều bạn muốn bảo đảm cho phía sau: không bao giờ vượt tốc độ (log, leaky bucket), hay cho phép đợt ngắn có giới hạn (token bucket). Trong phỏng vấn, mô tả một kịch bản như thế này là cách nhanh nhất để chứng tỏ hiểu khác biệt thay vì đọc thuộc bảng.

## 4. Sử dụng trong thực tế

Phần này dựng rate limiter cho ShopNow: chọn khoá và thuật toán, viết script và service, gắn vào filter và gateway, thêm tầng cục bộ, token leasing, và giới hạn theo chi phí thao tác.

### 4.1 Yêu cầu, khoá giới hạn và thuật toán

| Hạn mức | Khoá | Thuật toán | Tham số | Khi Redis lỗi |
|---|---|---|---|---|
| API đối tác, gói miễn phí | API key | Token bucket | B = 20, r = 10/s | Đường lui cục bộ |
| API đối tác, gói doanh nghiệp | API key | Token bucket | B = 1.000, r = 500/s | Đường lui cục bộ |
| Chặn thô theo IP ở gateway | IP sau khi xác định đúng IP thật | Token bucket cục bộ | B = 200, r = 100/s mỗi node | Không cần Redis |
| Gửi OTP | Số điện thoại | Sliding window log | 3 lần mỗi 15 phút | Fail-closed |
| Đăng nhập sai | Tài khoản và IP | Sliding window counter | 10 lần mỗi 15 phút | Fail-closed |

Quyết định chính:

1. **Khoá theo danh tính đã xác thực** (API key, user id) khi có; IP chỉ là lớp thô cho request chưa xác thực, vì nhiều người dùng chung một IP (NAT của nhà mạng, văn phòng) và kẻ tấn công đổi IP dễ dàng.
2. **Token bucket cho API** vì client thật dồn dập theo đợt; **sliding window log cho OTP** vì hạn mức rất nhỏ và phải chính xác.
3. **Hạn mức là cấu hình**, đọc từ kho cấu hình theo gói của đối tác, cache vài chục giây; đổi gói không cần deploy.

### 4.2 Script Lua token bucket

```lua
-- token_bucket.lua
-- KEYS[1] = khoá xô    ARGV[1] = capacity    ARGV[2] = refill_per_sec    ARGV[3] = cost
local capacity = tonumber(ARGV[1])
local refill   = tonumber(ARGV[2])
local cost     = tonumber(ARGV[3])

local t   = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)   -- mili-giây theo đồng hồ Redis

local state  = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
local tokens = tonumber(state[1])
local ts     = tonumber(state[2])
if tokens == nil then
  tokens = capacity
  ts = now
end

tokens = math.min(capacity, tokens + math.max(0, now - ts) * refill / 1000)

local allowed = 0
local retry_after_ms = 0
if tokens >= cost then
  tokens = tokens - cost
  allowed = 1
else
  retry_after_ms = math.ceil((cost - tokens) * 1000 / refill)
end

redis.call('HSET', KEYS[1], 'tokens', tostring(tokens), 'ts', now)
redis.call('PEXPIRE', KEYS[1], math.ceil(capacity * 1000 / refill) + 1000)
return { allowed, math.floor(tokens), retry_after_ms }
```

Các điểm quyết định:

1. **`tostring(tokens)`** khi ghi: số token là số thực (nạp theo mili-giây); Redis lưu chuỗi. Giá trị trả về từ Lua bị Redis chuyển số thực thành số nguyên, nên trả `math.floor(tokens)` cho rõ ý.
2. **Trả cả `retry_after_ms`** để filter đặt `Retry-After` chính xác thay vì một hằng số; client tuân thủ sẽ thử lại đúng lúc thay vì bắn liên tục.
3. **Thời hạn khoá** bằng thời gian xô từ rỗng tới đầy cộng một giây: sau đó trạng thái "không có khoá" tương đương "xô đầy", xoá đi không đổi kết quả.
4. **`cost` là tham số**: thao tác đắt tốn nhiều token (mục 4.6).

### 4.3 Service gọi Redis với timeout, circuit breaker và đường lui

```java
@Component
public class DistributedRateLimiter {
    private final StringRedisTemplate redis;
    private final RedisScript<List> script =
            RedisScript.of(new ClassPathResource("lua/token_bucket.lua"), List.class);
    private final CircuitBreaker breaker;                 // Resilience4j, mở khi > 50% lỗi trong 20 lần gọi
    private final LocalLimiters local;                    // token bucket trong bộ nhớ, mỗi khoá một xô
    private final Counter fallbackCounter;

    public Decision tryAcquire(LimitRule rule, String subject, int cost) {
        String key = "rl:" + rule.name() + ":" + subject;
        try {
            return breaker.executeSupplier(() -> remote(key, rule, cost));
        } catch (Exception e) {                           // timeout, mất kết nối, mạch đang mở
            fallbackCounter.increment();
            return switch (rule.onFailure()) {
                case FAIL_OPEN   -> Decision.allow();
                case FAIL_CLOSED -> Decision.deny(Duration.ofSeconds(1));
                case LOCAL       -> local.tryAcquire(key, rule.perNode(), cost);
            };
        }
    }

    @SuppressWarnings("unchecked")
    private Decision remote(String key, LimitRule rule, int cost) {
        List<Long> r = redis.execute(script, List.of(key),
                String.valueOf(rule.capacity()), String.valueOf(rule.refillPerSecond()), String.valueOf(cost));
        return new Decision(r.get(0) == 1L, r.get(1), Duration.ofMillis(r.get(2)));
    }
}
```

```yaml
spring:
  data:
    redis:
      timeout: 50ms            # timeout của mỗi lệnh; limiter không được chờ lâu hơn thế
      connect-timeout: 200ms
resilience4j:
  circuitbreaker:
    instances:
      rateLimiterRedis:
        sliding-window-size: 20
        failure-rate-threshold: 50
        wait-duration-in-open-state: 10s
```

Các điểm quyết định:

1. **Spring Data Redis gửi `EVALSHA`** với mã băm của script và tự gửi lại `EVAL` khi Redis báo chưa có script (sau khi Redis khởi động lại); không cần tự quản lý `SCRIPT LOAD`.
2. **Timeout 50 ms áp cho cả kết nối dùng chung**: nếu ứng dụng còn dùng Redis cho việc khác cần timeout dài hơn, tạo một connection factory riêng cho limiter.
3. **`rule.perNode()`** là hạn mức chia cho số node hiện tại (đọc từ cấu hình hoặc từ số instance đăng ký), cộng dư 20% để tránh chặn oan khi tải phân bố không đều.
4. **`fallbackCounter`** là metric để cảnh báo khi limiter rơi vào đường lui (mục 7).

### 4.4 Filter trả `429` và header

```java
@Component
public class PartnerRateLimitFilter extends OncePerRequestFilter {
    private final DistributedRateLimiter limiter;
    private final PlanRules rules;                               // hạn mức theo gói, cache 30 giây

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String apiKey = (String) req.getAttribute("partner.apiKey");   // đã xác thực ở filter trước
        LimitRule rule = rules.forPartner(apiKey);
        Decision d = limiter.tryAcquire(rule, apiKey, costOf(req));

        res.setHeader("RateLimit-Limit", String.valueOf(rule.capacity()));
        res.setHeader("RateLimit-Remaining", String.valueOf(Math.max(0, d.remaining())));
        if (!d.allowed()) {
            long seconds = Math.max(1, (d.retryAfter().toMillis() + 999) / 1000);
            res.setHeader("Retry-After", String.valueOf(seconds));
            res.setStatus(429);
            res.setContentType("application/problem+json");
            res.getWriter().write("{\"type\":\"about:blank\",\"title\":\"Too Many Requests\",\"status\":429}");
            return;
        }
        chain.doFilter(req, res);
    }
}
```

`Retry-After` là header chuẩn của HTTP; các header `RateLimit-*` đang được chuẩn hoá ở IETF (bản nháp) và nhiều API dùng tiền tố `X-RateLimit-*`. Điều quan trọng là **tài liệu cho đối tác** nói rõ cách đọc chúng, và SDK của đối tác thử lại theo `Retry-After` thay vì thử ngay.

### 4.5 Gateway nhiều node: cục bộ trước, toàn cục sau

API đối tác đi qua gateway của ShopNow (Spring Cloud Gateway, 6 node). Spring Cloud Gateway có sẵn bộ lọc `RequestRateLimiter` với `RedisRateLimiter` cài đặt token bucket bằng một script Lua tương tự mục 4.2:

```yaml
spring:
  cloud:
    gateway:
      routes:
        - id: partner-catalog
          uri: lb://catalog-service
          predicates:
            - Path=/partner/**
          filters:
            - name: RequestRateLimiter
              args:
                redis-rate-limiter.replenishRate: 10      # r: token mỗi giây
                redis-rate-limiter.burstCapacity: 20      # B: dung lượng xô
                redis-rate-limiter.requestedTokens: 1     # cost
                key-resolver: "#{@apiKeyResolver}"
```

```java
@Bean
KeyResolver apiKeyResolver() {
    return exchange -> Mono.justOrEmpty(exchange.getRequest().getHeaders().getFirst("X-Api-Key"));
}
```

(Từ phiên bản 2025.0 của Spring Cloud, cấu hình route của gateway WebFlux chuyển sang tiền tố `spring.cloud.gateway.server.webflux`.) Hai hành vi mặc định cần biết: khoá rỗng bị từ chối (`deny-empty-key`), và khi Redis lỗi, `RedisRateLimiter` **cho qua** (fail-open) và ghi log lỗi.

Với đối tác lớn, mỗi request một lần gọi Redis là chấp nhận được; nhưng ShopNow thêm hai lớp để bảo vệ chính Redis và giảm độ trễ:

```flow
title: Gateway nhiều node: chặn thô cục bộ, rồi kiểm tra hạn mức toàn cục có token leasing
actors: Client, Gateway node, Redis, CatalogService
Client -> Gateway node: GET /partner/products, X-Api-Key: abc
Gateway node -> Gateway node: xô cục bộ theo IP: còn token | Chặn bot gửi hàng nghìn request mỗi giây mà không tốn một lần gọi Redis.
Gateway node -> Gateway node: lease cục bộ của khoá abc: hết token
Gateway node -> Redis: EVALSHA token_bucket rl:partner:abc cost=5 | Xin trước 5 token cho khoá abc; Redis trả số token thật sự cấp được.
Redis --> Gateway node: cấp 5 token
Gateway node -> Gateway node: dùng 1, giữ 4 trong bộ nhớ tối đa 1 giây | 4 request tiếp theo của abc trên node này không cần gọi Redis.
Gateway node -> CatalogService: chuyển tiếp request
note Redis: Redis quá 30 ms hoặc mạch mở: dùng xô cục bộ với hạn mức chia cho 6 node | Đếm và cảnh báo mọi lần rơi vào đường lui.
```

**Token leasing** đổi độ chính xác lấy số lần gọi Redis: với lô 5 token, số lần gọi giảm khoảng 5 lần. Cái giá: token nằm trong bộ nhớ một node có thể không được dùng trong khi node khác đang thiếu, nên hạn mức thực tế có thể **thấp hơn** một chút; và token đã cấp mà không dùng thì phải hết hạn (1 giây) để không bị giữ mãi. Kích thước lô hợp lý là vài phần trăm hạn mức mỗi giây: với r = 500/s, lô 10–20; với hạn mức nhỏ (r = 10/s, OTP), **không** dùng leasing.

Script cấp lô là biến thể của mục 4.2: thay vì "đủ `cost` thì trừ, không đủ thì từ chối", script cấp `min(cost, floor(tokens))` token và trả về số đã cấp.

### 4.6 Giới hạn theo chi phí và khoá nóng

Không phải request nào cũng tốn như nhau: `GET /partner/products/{id}` đọc từ cache, còn `POST /partner/reports/export` quét hàng triệu dòng. ShopNow gán **cost** theo endpoint (1 cho đọc thường, 5 cho tìm kiếm, 50 cho xuất báo cáo) và trừ token tương ứng; một đối tác gói miễn phí vẫn gọi đọc được 10 lần mỗi giây nhưng chỉ xuất được một báo cáo mỗi 5 giây. Cách này cũng dùng cho chi phí biến đổi theo nội dung (số token của lời gọi mô hình ngôn ngữ): trừ ước lượng trước, điều chỉnh sau khi biết chi phí thật.

**Khoá nóng**: mọi request của một đối tác cực lớn (50.000 request mỗi giây) rơi vào **một** khoá, nằm trên **một** shard Redis. Một shard xử lý được khoảng 100.000 lần gọi script mỗi giây, nên 50.000 vẫn ổn nhưng đã chiếm nửa sức chứa. Hai cách giảm:

1. **Token leasing** (mục 4.5) với lô lớn hơn cho riêng đối tác này.
2. **Chia khoá**: `rl:partner:big:0` → `rl:partner:big:7`, mỗi khoá nhận `1/8` hạn mức, node gateway chọn khoá theo `hash(request id) mod 8`. Các khoá nằm ở các slot khác nhau nên tải trải ra nhiều shard; sai số xuất hiện khi lưu lượng giữa các phần không đều.

### 4.7 Kiểm thử rate limiter

Rate limiter sai thường chỉ lộ ra dưới tải đồng thời, nên kiểm thử đơn vị với một luồng là không đủ. ShopNow có ba loại test:

1. **Test script với Redis thật** (Testcontainers): gọi script nhiều lần với cùng khoá, kiểm tra số lần được cho qua đúng bằng B khi gọi dồn, và nạp lại đúng tốc độ sau khi chờ.
2. **Test đồng thời**: 32 luồng cùng gọi `tryAcquire` cho một khoá trong 2 giây; số lần được cho qua không được vượt `B + r × 2`. Đây là test bắt được lỗi đọc rồi ghi ở mục 5.1.
3. **Test lỗi**: dừng container Redis giữa chừng, kiểm tra limiter trả kết quả trong thời gian timeout, theo đúng chính sách fail-open, fail-closed hay cục bộ của từng hạn mức, và metric đường lui tăng.

```java
@Test
void neverAllowsMoreThanCapacityPlusRefill() throws Exception {
    LimitRule rule = LimitRule.tokenBucket("test", 20, 10);            // B = 20, r = 10/s
    AtomicInteger allowed = new AtomicInteger();
    long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
    try (ExecutorService pool = Executors.newFixedThreadPool(32)) {
        for (int i = 0; i < 32; i++) {
            pool.submit(() -> {
                while (System.nanoTime() < deadline) {
                    if (limiter.tryAcquire(rule, "k1", 1).allowed()) allowed.incrementAndGet();
                }
            });
        }
    }                                                                   // close() chờ mọi tác vụ xong
    assertThat(allowed.get()).isLessThanOrEqualTo(20 + 10 * 2 + 1);   // +1 cho sai số đồng hồ
}
```

`ExecutorService` dùng được trong `try-with-resources` từ Java 19; với phiên bản cũ hơn, gọi `shutdown()` và `awaitTermination()`.

## 5. Bẫy thường gặp và sự cố

### 5.1 Đọc rồi ghi từ ứng dụng

- **Triệu chứng:** dưới tải cao, số request được cho qua vượt hạn mức đáng kể.
- **Nguyên nhân:** `GET` rồi `SET` từ ứng dụng, các node chen nhau giữa hai lệnh (mục 3.6).
- **Cách phát hiện:** test tải với nhiều luồng cùng một khoá, so số request được cho qua với `B + r × T`.
- **Cách sửa:** toàn bộ logic trong một script Lua, hoặc chỉ dùng lệnh nguyên tử đơn (`INCR` cho fixed window).

### 5.2 Đếm trong bộ nhớ từng node

- **Triệu chứng:** đối tác gói 10 request mỗi giây thực tế gọi được 60; con số thay đổi khi autoscaling.
- **Nguyên nhân:** mỗi node một bộ đếm riêng, hạn mức nhân với số node.
- **Cách sửa:** trạng thái chung trên Redis; bộ đếm cục bộ chỉ làm lớp thô hoặc đường lui, với hạn mức đã chia.

### 5.3 Khoá theo IP sai

- **Triệu chứng:** cả một văn phòng hoặc khách của một nhà mạng bị chặn; hoặc kẻ tấn công vượt giới hạn dễ dàng.
- **Nguyên nhân:** lấy IP của load balancer làm khoá (mọi request cùng một IP), hoặc tin header `X-Forwarded-For` do client tự đặt.
- **Cách sửa:** chỉ đọc IP từ header được ghi bởi proxy tin cậy (cấu hình danh sách proxy tin cậy); ưu tiên khoá theo danh tính đã xác thực.

### 5.4 Limiter thành điểm lỗi đơn lẻ

- **Triệu chứng:** Redis chậm 2 giây, toàn bộ API chậm 2 giây.
- **Nguyên nhân:** không có timeout ngắn, không có circuit breaker, không có đường lui.
- **Cách sửa:** mục 3.7 và 4.3; diễn tập tắt Redis của limiter ở môi trường staging.

### 5.5 Client thử lại ngay khi bị `429`

- **Triệu chứng:** sau khi bị chặn, lưu lượng của đối tác **tăng** thay vì giảm.
- **Nguyên nhân:** SDK coi `429` như lỗi tạm thời và thử lại ngay, không đọc `Retry-After`.
- **Cách sửa:** luôn trả `Retry-After`; tài liệu và SDK chính thức thử lại theo nó, có backoff và jitter.

:::pitfall INCR và EXPIRE tách rời
Với fixed window, `INCR` rồi `EXPIRE` là hai lệnh: node chết giữa hai lệnh để lại khoá không hết hạn, client bị chặn vĩnh viễn. Gộp trong script, hoặc đặt TTL bằng `SET ... EX ... NX` trước khi `INCR`.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Thuật toán | Bộ nhớ mỗi khoá | Chính xác | Burst | Hợp với |
|---|---|---|---|---|
| Fixed window | 1 số | Kém ở biên (tới 2 lần) | Không kiểm soát | Hạn mức thô, thống kê |
| Sliding window log | Tỉ lệ với số request | Tuyệt đối | Không | Hạn mức nhỏ: OTP, đăng nhập |
| Sliding window counter | 2 số | Xấp xỉ tốt | Không | "N request mỗi phút" dễ giải thích |
| Token bucket | 2 số | Tốt | Có, tới B | API công khai (mặc định) |
| Leaky bucket (hàng đợi) | Hàng đợi | Tốt | Không, đầu ra đều | Phía sau không chịu burst |
| GCRA | 1 số | Tốt | Có, theo τ | Như token bucket, gọn hơn |

| Đặt limiter ở | Ưu | Nhược |
|---|---|---|
| Edge, CDN, WAF | Chặn sớm nhất, chịu lưu lượng lớn | Ít ngữ cảnh nghiệp vụ |
| API gateway | Một chỗ cho mọi service, biết API key | Không biết chi phí nghiệp vụ chi tiết |
| Trong service | Biết người dùng, gói, chi phí thao tác | Mỗi service phải tự làm |
| Client | Giảm tải thiện chí | Không bao giờ tin được |

Thực tế dùng **nhiều tầng**: edge chặn theo IP với hạn mức rộng, gateway chặn theo API key, service chặn theo nghiệp vụ (OTP, xuất báo cáo). Không dùng rate limiter thay cho load shedding hay autoscaling (mục 1.4).

## 7. Vận hành production

- **Metric**: số request cho qua và bị từ chối theo hạn mức và gói (không theo từng khoá, tránh cardinality cao, bài [Observability](system-design-observability)); độ trễ p99 của lời gọi limiter; số lần rơi vào đường lui; top khoá bị từ chối nhiều nhất (từ log, không từ metric).
- **Cảnh báo**: đường lui khác 0 quá 5 phút; tỉ lệ từ chối của một gói tăng đột biến (có thể là lỗi cấu hình hạn mức chứ không phải đối tác xấu).
- **Chế độ thử (shadow)**: hạn mức mới chạy ở chế độ chỉ ghi log "lẽ ra đã chặn" một tuần, rồi mới bật chặn thật; tránh chặn oan đối tác lớn vì đặt số sai.
- **Cấu hình động**: hạn mức theo gói lưu ở kho cấu hình, cache vài chục giây; danh sách miễn trừ (đối tác nội bộ, kiểm thử tải) có thời hạn.
- **Redis cho limiter**: tách khỏi Redis cache nếu tải lớn, để một sự cố đầy bộ nhớ cache không kéo theo limiter; `maxmemory-policy` hợp lý (khoá limiter đều có TTL, `volatile-ttl` hoặc `allkeys-lru` đều chấp nhận được vì mất khoá chỉ là "xô đầy").
- **Nhiều vùng**: mỗi vùng giữ limiter riêng với phần hạn mức chia sẵn theo lưu lượng; chỉ hạn mức cần chính xác toàn cầu (quota thanh toán theo tháng) mới đi qua một vùng chủ, chấp nhận thêm độ trễ.

## 8. Góc phỏng vấn

:::interview "Thiết kế distributed rate limiter cho API gateway nhiều node."
Làm rõ: khoá giới hạn (API key, user, IP), hạn mức và burst, độ chính xác cần thiết, hành vi khi limiter lỗi. Chọn token bucket; trạng thái chung trên Redis, toàn bộ đọc-tính-ghi trong một script Lua nguyên tử, thời gian lấy từ `TIME` của Redis, khoá có TTL. Trả `429` kèm `Retry-After`. Chống lỗi: timeout 20–50 ms, circuit breaker, fail-open, fail-closed hoặc đường lui cục bộ theo từng loại hạn mức. Mở rộng: chặn thô cục bộ trước, token leasing, chia khoá nóng, nhiều tầng (edge, gateway, service), mỗi vùng một limiter.
:::

:::interview "So sánh fixed window, sliding window, token bucket, leaky bucket: chọn thuật toán nào cho API công khai?"
Fixed window rẻ nhất nhưng cho lọt tới gấp đôi ở biên cửa sổ; sliding window log chính xác nhưng tốn bộ nhớ theo số request; sliding window counter xấp xỉ tốt với hai số; token bucket cho burst có kiểm soát `B + r × T`; leaky bucket làm mượt đầu ra nhưng thêm độ trễ. Cho API công khai chọn token bucket (hoặc GCRA), vì client thật gửi theo đợt và burst có giới hạn là hợp lý; sliding window log cho hạn mức nhỏ cần chính xác như OTP.
:::

## Key takeaways

- Rate limiter là bộ đếm có quy tắc quên; thuật toán khác nhau ở cách quên, phiên bản phân tán cần bộ đếm chung.
- Token bucket là mặc định cho API: burst tới B, tốc độ dài hạn r; sliding window log cho hạn mức nhỏ cần chính xác.
- Đọc-tính-ghi phải nguyên tử: một script Lua trên Redis, thời gian lấy từ `TIME` của Redis, khoá có TTL.
- Limiter không được là điểm lỗi đơn lẻ: timeout ngắn, circuit breaker, chọn fail-open, fail-closed hoặc cục bộ theo từng hạn mức.
- Chặn thô cục bộ trước, toàn cục sau; token leasing và chia khoá giảm tải cho Redis với khoá nóng.
- Luôn trả `Retry-After`, đo tỉ lệ rơi vào đường lui, và chạy hạn mức mới ở chế độ thử trước khi chặn thật.
