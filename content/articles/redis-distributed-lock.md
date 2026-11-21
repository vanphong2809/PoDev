---
id: art-redis-distributed-lock
slug: redis-distributed-lock
title: "Distributed lock với Redis: từ SET NX đến Redlock và fencing token"
summary: "Distributed lock là gì và khi nào cần; lock Redis một node làm đúng cách; các tình huống hai instance cùng giữ lock; Redlock, fencing token và khi nào nên dùng database hoặc etcd."
topic: redis
subtopic: "Lock"
level: expert
readTimeMin: 38
tags: [redis, distributed-lock, redlock, fencing-token, redisson, etcd]
updatedAt: 2026-11-14
relatedQuestions: [q-redis-05, q-redis-37]
relatedArticles: [redis-atomicity-lua, redis-replication-sentinel, redis-cluster-hash-slots, distributed-rate-limiter, system-design-consensus-leader-election]
---

Khi ứng dụng chạy nhiều instance, `synchronized` hay `ReentrantLock` không còn ngăn được hai instance cùng làm một việc. Distributed lock giải quyết đúng vấn đề đó, và Redis là cách phổ biến nhất để làm nó. Nhưng lock dựa trên Redis có những giới hạn mà nếu không hiểu, bạn sẽ mất dữ liệu đúng vào lúc hệ thống gặp sự cố. Senior cần biết lock của mình bảo vệ điều gì, khi nào nó hỏng, và khi nào nên dùng thứ khác.

## 1. Tổng quan: distributed lock là gì và tại sao cần

Mục này giải thích bối cảnh: vấn đề nào cần distributed lock, nó là gì, dùng vào đâu, và vì sao Redis thường được chọn.

### 1.1 Vấn đề cần giải quyết

**ShopNow**, một sàn thương mại điện tử, có service đơn hàng chạy **6 instance** sau load balancer. Hai công việc trong service này gặp rắc rối ngay khi chuyển từ 1 lên 6 instance:

**Việc 1: job đối soát thanh toán lúc 2 giờ sáng.** Job tải giao dịch trong ngày từ cổng thanh toán, so với đơn hàng, rồi gửi báo cáo cho bộ phận kế toán. Với 6 instance, job chạy **6 lần cùng lúc**: gọi API cổng thanh toán gấp 6 lần (có thể bị chặn vì vượt hạn mức), và kế toán nhận 6 email giống nhau. Phiền, tốn tài nguyên, nhưng dữ liệu không sai.

**Việc 2: cấp số hoá đơn điện tử.** Theo quy định, số hoá đơn trong một kỳ phải **liên tục và không trùng**. Khi một đơn được thanh toán, service đọc số cuối cùng (ví dụ 1041), cộng 1, rồi ghi hoá đơn số 1042. Nếu hai instance cùng xử lý hai đơn trong cùng một khoảnh khắc, cả hai cùng đọc 1041 và **cùng cấp số 1042**. Đây là lỗi dữ liệu nghiêm trọng, có thể vi phạm quy định thuế.

```text
Instance A: đọc số cuối = 1041 ---------> ghi hoá đơn số 1042
Instance B:       đọc số cuối = 1041 ---------> ghi hoá đơn số 1042  (TRÙNG)
```

Trong một JVM, bạn bọc đoạn "đọc rồi ghi" bằng `synchronized` là xong. Nhưng 6 instance là 6 JVM trên 6 máy khác nhau; khoá trong JVM này không có tác dụng với JVM kia. Cần một khoá mà **mọi instance đều nhìn thấy**.

### 1.2 Distributed lock là gì

**Distributed lock** (khoá phân tán) là một khoá được lưu ở **một nơi chung** mà nhiều process trên nhiều máy cùng truy cập. Process nào giữ khoá thì được làm việc; các process khác phải chờ hoặc bỏ qua.

Hình dung **chìa khoá phòng họp ở quầy lễ tân**:

- Ai muốn dùng phòng thì ra quầy lấy chìa. Chìa đang có người mượn thì phải chờ.
- Để tránh người mượn quên trả, chìa chỉ được mượn **có thời hạn**, ví dụ 30 phút. Hết hạn, lễ tân coi như chìa đã được trả và có thể đưa cho người khác.

Phép so sánh này cũng cho thấy điểm yếu cốt lõi: người mượn có thể **ngủ quên** quá 30 phút, tỉnh dậy vẫn tưởng mình có phòng, trong khi lễ tân đã giao chìa cho người khác. Hai người cùng vào một phòng. Phần lớn bài viết này xoay quanh vấn đề đó.

Vị trí trong hệ thống ShopNow:

```text
  Instance 1   Instance 2   ...   Instance 6      (service đơn hàng)
       \            |               /
        \           |              /     "lấy khoá" / "trả khoá"
         v          v             v
        +---------------------------+
        |   Redis (nơi giữ khoá)    |
        +---------------------------+
                    |
        Tài nguyên được bảo vệ: bảng hoá đơn, API cổng thanh toán
```

### 1.3 Dùng để làm gì

- **Chỉ một instance chạy job định kỳ**: đối soát, tổng hợp báo cáo, dọn dữ liệu cũ.
- **Chống cache stampede**: khi cache hết hạn, chỉ một request được tải lại dữ liệu từ database, các request khác chờ.
- **Tuần tự hoá thao tác trên một đối tượng**: chỉ một instance xử lý một đơn hàng tại một thời điểm.
- **Cấp số tuần tự**: số hoá đơn, số phiếu, mã vận đơn liên tục.
- **Giới hạn truy cập tài nguyên ngoài**: chỉ một instance gọi một API bên thứ ba không chịu được gọi song song.

### 1.4 Vì sao chọn Redis (và khi nào không)

Có nhiều nơi có thể giữ khoá. Mỗi lựa chọn có đánh đổi:

| Cách | Ưu điểm | Nhược điểm | Phù hợp khi |
|---|---|---|---|
| **Redis** | Rất nhanh (dưới 1 ms), đa số hệ thống đã có Redis, thư viện sẵn (Redisson) | Không đảm bảo an toàn tuyệt đối khi có sự cố (mục 5) | Lock để tránh làm trùng việc |
| Database (PostgreSQL advisory lock, `SELECT ... FOR UPDATE`) | Khoá và dữ liệu nằm cùng một transaction | Tăng tải database, giới hạn trong một database | Dữ liệu cần bảo vệ nằm trong database đó |
| etcd / ZooKeeper | Dựa trên thuật toán đồng thuận, cung cấp số thứ tự an toàn | Phải vận hành thêm một hệ thống | Lock cần đảm bảo đúng đắn tuyệt đối |
| Không dùng lock (ràng buộc unique, cập nhật có điều kiện) | Đơn giản, an toàn nhất | Không áp dụng được cho mọi bài toán | Bài toán biểu diễn được bằng ràng buộc dữ liệu |

**Khi nào không nên dùng Redis lock:**

- Khi lock lọt (hai bên cùng giữ) gây **sai dữ liệu nghiêm trọng** mà tài nguyên không tự kiểm tra được. Ví dụ việc 2 của ShopNow: mục 4.3 sẽ chỉ ra cách tốt hơn.
- Khi thao tác cần bảo vệ **nằm trọn trong một database**: dùng cơ chế của chính database đó.
- Khi có thể thiết kế để **chỉ một nơi ghi** (ví dụ Kafka partition theo mã đơn hàng).

### 1.5 Bài viết này đi qua những gì

- **Mục 2**: thuật ngữ và một phân biệt quan trọng: lock vì **hiệu quả** khác lock vì **đúng đắn**.
- **Mục 3**: cơ chế của lock Redis một node, gia hạn khoá, thuật toán Redlock và fencing token.
- **Mục 4**: code cho hai việc của ShopNow, dùng Spring Data Redis, Redisson và PostgreSQL.
- **Mục 5**: các tình huống làm hai instance cùng giữ lock, và các lỗi cài đặt hay gặp.
- **Mục 6–8**: tranh luận về Redlock, vận hành production, cách trả lời phỏng vấn.

Đọc xong, bạn sẽ chọn được đúng loại lock cho từng bài toán, viết lock Redis không có lỗi cài đặt, và giải thích được vì sao lock một mình không đủ cho tính đúng đắn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Mutual exclusion** | Loại trừ tương hỗ: tại một thời điểm chỉ một bên được làm | Chỉ một instance cấp số hoá đơn |
| **Lease / TTL** | Khoá có thời hạn, tự hết hạn nếu không được trả | Khoá job đối soát hết hạn sau 10 phút |
| **Token chủ sở hữu** | Giá trị ngẫu nhiên định danh ai đang giữ khoá | UUID do instance 3 sinh ra khi lấy khoá |
| **Watchdog** | Tiến trình nền tự gia hạn khoá khi công việc còn đang chạy | Redisson gia hạn mỗi 10 giây |
| **Process pause** | Process bị dừng toàn bộ một lúc (GC, máy ảo bị tạm dừng) | JVM dừng 15 giây vì full GC |
| **Replication bất đồng bộ** | Master trả lời client trước khi dữ liệu kịp sang replica | Redis master chết, khoá chưa sang replica |
| **Failover** | Replica được đưa lên làm master khi master chết | Redis Sentinel promote replica |
| **Quorum (đa số)** | Hơn một nửa số node đồng ý | 3 trên 5 node Redis |
| **Redlock** | Thuật toán lấy khoá trên đa số N node Redis độc lập | 5 Redis riêng biệt |
| **Fencing token** | Số tăng dần cấp kèm khoá; tài nguyên từ chối số cũ | Khoá lần 34 kèm token 34 |
| **Consensus** | Thuật toán đồng thuận (Raft, ZAB) giữ dữ liệu nhất quán giữa nhiều node kể cả khi có node chết | etcd dùng Raft |
| **Compare-and-set (CAS)** | Chỉ ghi nếu giá trị hiện tại đúng như mong đợi | `UPDATE ... WHERE version = 7` |

**Mô hình tư duy: ba bên.** Mọi bài toán lock đều có ba bên: **client** (instance muốn làm việc), **dịch vụ lock** (Redis), và **tài nguyên được bảo vệ** (bảng hoá đơn, API thanh toán). Lock chỉ là lời hứa giữa client và Redis; tài nguyên không biết gì về nó. Nếu client hiểu sai rằng mình còn giữ khoá, tài nguyên vẫn nhận lệnh ghi. Giải pháp an toàn ở mục 3.5 đưa tài nguyên tham gia kiểm tra.

**Hai mục đích của lock.** Martin Kleppmann, tác giả cuốn *Designing Data-Intensive Applications*, phân biệt:

| | Lock vì **hiệu quả** | Lock vì **đúng đắn** |
|---|---|---|
| Mục đích | Tránh làm trùng việc tốn kém | Ngăn hai bên cùng sửa một tài nguyên |
| Ví dụ ShopNow | Job đối soát (việc 1) | Cấp số hoá đơn (việc 2) |
| Nếu lock lọt | Tốn tài nguyên, gửi trùng email | Sai dữ liệu, vi phạm quy định |
| Giải pháp đủ tốt | Redis một node | Lock kèm fencing token, hoặc ràng buộc trong database |

Phần lớn lock trong thực tế thuộc cột trái. Với cột phải, mọi giải pháp chỉ dựa vào thời hạn khoá đều có kẽ hở.

## 3. Cơ chế hoạt động

Mục này đi từ lock đơn giản nhất tới các cơ chế bổ sung, mỗi bước giải quyết một điểm yếu của bước trước.

### 3.1 Lấy khoá trên một node Redis

Lấy khoá là một lệnh duy nhất:

```text
SET lock:reconcile:2026-11-12 <token> NX PX 600000
```

| Phần | Ý nghĩa |
|---|---|
| `lock:reconcile:2026-11-12` | Tên khoá, mỗi tài nguyên một tên |
| `<token>` | Giá trị **ngẫu nhiên, duy nhất** mỗi lần lấy khoá (UUID) |
| `NX` | Chỉ đặt nếu key **chưa tồn tại**; kiểm tra và đặt diễn ra nguyên tử |
| `PX 600000` | Tự hết hạn sau 600.000 ms (10 phút) |

Redis xử lý lệnh trên một luồng, nên hai instance gửi lệnh cùng lúc thì chỉ một lệnh thành công, lệnh kia nhận `nil`. `PX` đảm bảo nếu instance giữ khoá bị chết, khoá tự giải phóng sau 10 phút thay vì kẹt mãi.

### 3.2 Trả khoá: phải kiểm tra chủ sở hữu, và phải nguyên tử

Trả khoá không thể chỉ là xoá key. Lý do: khoá có thể đã **hết hạn** và **thuộc về instance khác** lúc bạn xoá (mục 5.1). Vì vậy phải kiểm tra token trước khi xoá. Nhưng kiểm tra bằng `GET` rồi `DEL` là hai lệnh, ở giữa vẫn có khe hở. Giải pháp là **Lua script**: Redis chạy cả script nguyên tử, không xen lệnh nào khác vào giữa.

```lua
-- KEYS[1] = tên khoá, ARGV[1] = token của mình
if redis.call('GET', KEYS[1]) == ARGV[1] then
  return redis.call('DEL', KEYS[1])   -- đúng là khoá của mình: xoá
end
return 0                              -- khoá đã hết hạn hoặc thuộc người khác
```

### 3.3 Chọn thời hạn và gia hạn khoá

Thời hạn (TTL) là một đánh đổi:

- **TTL ngắn**: instance chết thì hệ thống phục hồi nhanh, nhưng công việc chạy lâu hơn TTL sẽ làm khoá lọt.
- **TTL dài**: an toàn với công việc chậm, nhưng instance chết thì tài nguyên bị khoá lâu.

Cách phổ biến là **TTL ngắn kèm gia hạn định kỳ**. Một tiến trình nền (watchdog) cứ vài giây lại gia hạn khoá, miễn là công việc còn chạy. Script gia hạn cũng phải kiểm tra token:

```lua
-- Chỉ gia hạn nếu mình vẫn đang giữ khoá
if redis.call('GET', KEYS[1]) == ARGV[1] then
  return redis.call('PEXPIRE', KEYS[1], ARGV[2])
end
return 0
```

Thư viện **Redisson** làm sẵn việc này. Khi lấy khoá mà **không** chỉ định thời hạn, Redisson đặt TTL bằng `lockWatchdogTimeout` (mặc định 30 giây) và gia hạn mỗi 1/3 khoảng đó (10 giây). Khi bạn chỉ định thời hạn tường minh, watchdog **không** chạy.

Watchdog có giới hạn quan trọng: nó chạy **trong cùng process** với công việc. Nếu process bị dừng toàn bộ (GC pause), watchdog cũng dừng, khoá vẫn hết hạn (mục 5.3).

### 3.4 Redlock: lấy khoá trên nhiều node

Lock một node có điểm yếu khi Redis master chết (mục 5.4). **Redlock**, do antirez (tác giả Redis) đề xuất, dùng **N node Redis độc lập** (thường N = 5, không replication với nhau) và yêu cầu đa số đồng ý:

1. Ghi lại thời điểm bắt đầu.
2. Lần lượt gửi lệnh lấy khoá (cùng token, cùng TTL) tới cả 5 node, mỗi lệnh có timeout ngắn để node chết không làm treo quá trình.
3. Tính thời gian đã trôi qua.
4. Lấy khoá thành công nếu **ít nhất 3/5 node** đồng ý **và** thời gian hiệu lực còn lại dương:

```text
drift    = TTL × 0,01 + 2 ms     (bù sai lệch tốc độ đồng hồ giữa các node)
hiệu lực = TTL - thời gian lấy khoá - drift

Ví dụ: TTL = 10.000 ms, lấy khoá mất 120 ms
drift    = 100 + 2 = 102 ms
hiệu lực = 10.000 - 120 - 102 = 9.778 ms
=> client chỉ được coi là giữ khoá trong 9,778 giây
```

5. Nếu thất bại, gửi lệnh trả khoá tới **cả 5 node** (kể cả node tưởng là đã lỗi, vì có thể lệnh đã thành công nhưng phản hồi bị mất), rồi thử lại sau một khoảng chờ **ngẫu nhiên** để tránh nhiều client cùng chia phiếu mãi.

Yêu cầu vận hành thường bị bỏ qua: một node chết rồi khởi động lại mà **mất dữ liệu** có thể tạo ra đa số mới cho client khác. Đề xuất gốc yêu cầu bật ghi đĩa đồng bộ cho mỗi lệnh, hoặc cho node khởi động lại **đứng ngoài** ít nhất bằng TTL dài nhất. Năm node phải thực sự độc lập: không chung máy vật lý, và không phải 5 shard của cùng một Redis Cluster.

### 3.5 Fencing token: để tài nguyên tự bảo vệ

Mọi cơ chế ở trên đều dựa vào giả định "client biết mình còn giữ khoá". **Fencing token** bỏ giả định đó bằng cách chuyển việc kiểm tra sang tài nguyên:

1. Mỗi lần cấp khoá, dịch vụ lock trả kèm một **số tăng dần**.
2. Client gửi số này kèm mọi lệnh ghi tới tài nguyên.
3. Tài nguyên nhớ số lớn nhất đã thấy và **từ chối** lệnh mang số nhỏ hơn.

Sơ đồ dưới đi qua tình huống process pause và cho thấy lệnh ghi cũ bị chặn ở đâu:

```flow
title: Fencing token: instance A bị pause, lệnh ghi cũ bị database từ chối
actors: Instance A, Dịch vụ lock, Instance B, Database
Instance A -> Dịch vụ lock: lấy khoá | Nhận token 33.
note Instance A: GC pause 15 giây: khoá hết hạn trong lúc A không biết
Instance B -> Dịch vụ lock: lấy khoá | Nhận token 34.
Instance B -> Database: ghi hoá đơn kèm token 34 | max_token = 34: chấp nhận.
Instance A -> Database: tỉnh dậy, ghi hoá đơn kèm token 33 | A vẫn tưởng mình giữ khoá.
Database -x Instance A: 33 < 34: từ chối | Tài nguyên tự bảo vệ, không cần A biết gì về thời gian.
```

Quyết định cuối cùng không còn phụ thuộc vào việc client "nghĩ" gì về thời gian. Điều kiện bắt buộc: token phải **thực sự tăng dần** kể cả khi dịch vụ lock gặp sự cố. Redis không đảm bảo được điều này khi failover; etcd và ZooKeeper thì có, nhờ thuật toán đồng thuận.

### 3.6 Failover làm hai instance cùng giữ khoá

Replication của Redis là bất đồng bộ (bài `redis-replication-sentinel`): lệnh `SET ... NX` đã trả `OK` cho instance A có thể chưa kịp sang replica khi master chết. Các bước:

1. Instance A lấy khoá trên master, nhận `OK`, bắt đầu chạy job đối soát.
2. Master chết trong vài mili giây trước khi gửi lệnh sang replica.
3. Sentinel (hoặc Cluster) nâng replica lên làm master; trên master mới **không có** key khoá.
4. Instance B thử lấy khoá trên master mới và thành công.
5. A và B cùng chạy job, không ai biết có vấn đề.

```flow
title: Failover làm mất khoá: hai instance cùng tin mình giữ khoá
actors: Instance A, Redis master cũ, Redis master mới, Instance B
Instance A -> Redis master cũ: SET lock:reconcile token-A NX PX 30000 | Trả OK.
Redis master cũ -x Redis master mới: master chết trước khi lệnh được replicate
Redis master mới -> Redis master mới: được Sentinel nâng lên, không có key lock:reconcile
Instance B -> Redis master mới: SET lock:reconcile token-B NX PX 30000 | Trả OK: B cũng giữ khoá.
Instance A -> Instance A: tiếp tục chạy đối soát
Instance B -> Instance B: cũng chạy đối soát | Hai instance làm cùng một việc.
note: WAIT 1 sau khi lấy khoá thu hẹp cửa sổ nhưng không loại bỏ được; cần fencing token hoặc ràng buộc ở tài nguyên
```

Hai biện pháp giảm rủi ro: gọi `WAIT 1 <ms>` ngay sau khi lấy khoá và coi như không lấy được nếu không có replica xác nhận (vẫn còn trường hợp Sentinel nâng một replica khác); và đặt thời hạn khoá ngắn để cửa sổ hai người cùng giữ khoá kết thúc sớm. Không biện pháp nào biến lock Redis thành lock an toàn tuyệt đối; đó là lý do mục 3.5 và 4.4 tồn tại.

**Hệ quả thực tế:** mỗi lần failover là một lần lock có thể bị vi phạm; nếu nghiệp vụ không chịu được, tài nguyên phải tự chặn ghi trùng. Ghi lại thời điểm failover trong log để khi điều tra dữ liệu trùng, đội biết cần nhìn vào khoảng thời gian nào.

### 3.7 Watchdog của Redisson gia hạn khoá thế nào

Khi gọi `lock()` hoặc `tryLock(waitTime, unit)` **không truyền** `leaseTime`, Redisson bật **watchdog**:

1. Khoá được tạo với thời hạn bằng `lockWatchdogTimeout` (mặc định 30 giây).
2. Một tác vụ hẹn giờ trong client chạy mỗi `lockWatchdogTimeout / 3` (10 giây), kiểm tra thread hiện tại còn giữ khoá, rồi gia hạn thời hạn về 30 giây bằng một script.
3. `unlock()` huỷ tác vụ gia hạn và xoá khoá. Instance chết thì tác vụ gia hạn chết theo, khoá tự hết hạn sau tối đa 30 giây.
4. Truyền `leaseTime` tường minh thì **không** có watchdog: khoá hết hạn đúng sau `leaseTime` dù công việc chưa xong.

Watchdog giải quyết bài toán "chọn thời hạn" (mục 3.3) cho công việc có thời gian khó đoán, nhưng **không** giải quyết process pause: tác vụ gia hạn chạy trong cùng JVM, GC pause 40 giây làm cả việc gia hạn dừng, khoá hết hạn như thường.

**Hệ quả thực tế:** dùng watchdog khi thời gian xử lý biến động; vẫn cần fencing token khi tài nguyên không được ghi trùng; và nhớ rằng mỗi khoá đang giữ tạo một lệnh Redis mỗi 10 giây.

### 3.8 Khoá trong Redis Cluster

Trên Cluster, khoá là một key bình thường, nằm ở một slot của một master. Hai hệ quả: khoá nóng (hàng nghìn instance tranh cùng một khoá) dồn tải lên một shard; và script trả khoá (mục 3.2) chỉ đụng một key nên không gặp `CROSSSLOT`, nhưng script nào đụng cả khoá lẫn dữ liệu được bảo vệ phải đặt chúng cùng hash tag (bài `redis-atomicity-lua`). Redlock không chạy trên một Cluster: nó cần N master **độc lập**, không phải N shard của cùng một cluster vốn có chung cơ chế failover.

**Hệ quả thực tế:** nếu cái bạn cần thực chất là "kiểm tra rồi ghi nguyên tử" trên dữ liệu trong Redis, một script Lua thay được cả khoá lẫn thao tác, nhanh và an toàn hơn. Khoá thật sự chỉ cần khi việc được bảo vệ nằm ngoài Redis (gọi API bên ngoài, ghi database, chạy job), và khi đó các giới hạn ở mục 3.5 và 3.6 luôn đi kèm.

## 4. Sử dụng trong thực tế

Phần này cài đặt lock cho hai việc của ShopNow. Việc 1 dùng lock Redis đơn giản; việc 2 cho thấy vì sao lock không phải lời giải tốt nhất.

### 4.1 Component lock dùng Spring Data Redis

Đoạn code dưới đây đóng gói mục 3.1 và 3.2 thành một component. Để ý giá trị trả về của `release`: `false` nghĩa là khoá **đã hết hạn trong lúc bạn đang làm việc**, một tín hiệu cần ghi log và đếm.

```java
@Component
public class RedisLock {
    private static final RedisScript<Long> RELEASE = RedisScript.of("""
        if redis.call('GET', KEYS[1]) == ARGV[1] then
          return redis.call('DEL', KEYS[1])
        end
        return 0
        """, Long.class);

    private final StringRedisTemplate redis;

    public RedisLock(StringRedisTemplate redis) { this.redis = redis; }

    /** Trả về token nếu lấy được khoá, rỗng nếu khoá đang bị giữ. */
    public Optional<String> tryAcquire(String key, Duration ttl) {
        String token = UUID.randomUUID().toString();
        Boolean ok = redis.opsForValue().setIfAbsent(key, token, ttl);  // SET NX PX
        return Boolean.TRUE.equals(ok) ? Optional.of(token) : Optional.empty();
    }

    /** true nếu trả khoá thành công; false nếu khoá đã hết hạn hoặc thuộc người khác. */
    public boolean release(String key, String token) {
        Long n = redis.execute(RELEASE, List.of(key), token);
        return n != null && n == 1L;
    }
}
```

`setIfAbsent(key, value, Duration)` được Spring Data Redis chuyển thành đúng một lệnh `SET ... NX PX`, nên kiểm tra và đặt thời hạn diễn ra nguyên tử.

### 4.2 Việc 1: job đối soát chỉ chạy trên một instance

Đây là lock vì **hiệu quả**: nếu hiếm khi lọt, hậu quả chỉ là một lần đối soát trùng. Redis một node là đủ.

```java
@Component
public class ReconciliationJob {
    private final RedisLock lock;
    private final ReconciliationService service;
    private final MeterRegistry metrics;

    // constructor bỏ qua cho gọn

    @Scheduled(cron = "0 0 2 * * *")   // 2 giờ sáng, chạy trên cả 6 instance
    public void run() {
        String key = "lock:reconcile:" + LocalDate.now();
        Optional<String> token = lock.tryAcquire(key, Duration.ofMinutes(30));
        if (token.isEmpty()) {
            return;                     // instance khác đã nhận việc, bỏ qua
        }
        try {
            service.reconcile(LocalDate.now().minusDays(1));
        } finally {
            if (!lock.release(key, token.get())) {
                metrics.counter("lock_release_not_owner_total", "lock", "reconcile").increment();
            }
        }
    }
}
```

Tên khoá gắn với ngày, nên mỗi ngày là một khoá riêng. TTL 30 phút lớn hơn nhiều so với thời gian chạy bình thường (khoảng 5 phút), nên không cần watchdog.

### 4.3 Việc 2: cấp số hoá đơn, không cần distributed lock

Đây là lock vì **đúng đắn**. Thay vì "lấy khoá Redis, đọc số, cộng 1, ghi", hãy để **database tự đảm bảo**. Câu lệnh dưới đây tăng số và trả về số mới trong **một thao tác nguyên tử**; PostgreSQL tự khoá dòng trong lúc cập nhật:

```sql
-- Bảng lưu số hiện tại theo kỳ
CREATE TABLE invoice_sequence (
    period      text PRIMARY KEY,      -- ví dụ '2026-11'
    last_number bigint NOT NULL
);

-- Cấp số mới: nguyên tử, không có khe hở giữa đọc và ghi
UPDATE invoice_sequence
SET    last_number = last_number + 1
WHERE  period = '2026-11'
RETURNING last_number;
```

Nếu câu lệnh này nằm **cùng transaction** với lệnh tạo hoá đơn, số chỉ được "tiêu" khi hoá đơn thực sự được ghi; transaction rollback thì số cũng được hoàn lại, giữ dãy số liên tục. Cái giá phải trả: dòng của kỳ bị khoá tới khi transaction commit, nên các lần cấp số trong cùng kỳ chạy **tuần tự**. Hãy giữ transaction này ngắn (không gọi API bên ngoài bên trong). Với vài trăm hoá đơn mỗi giây, cách này vẫn đủ nhanh. Thêm ràng buộc `UNIQUE (period, invoice_number)` trên bảng hoá đơn làm lớp bảo vệ cuối cùng. Không cần Redis, không có kẽ hở nào ở mục 5.

### 4.4 Khi buộc phải dùng lock: thêm fencing token

Giả sử tài nguyên không nằm trong database của bạn, ví dụ một hệ thống lưu file chứng từ chỉ hỗ trợ ghi có điều kiện. Script dưới đây lấy khoá và cấp fencing token trong **một thao tác nguyên tử**:

```lua
-- KEYS[1] = tên khoá, KEYS[2] = bộ đếm fencing
-- ARGV[1] = token chủ sở hữu, ARGV[2] = TTL (ms)
if redis.call('SET', KEYS[1], ARGV[1], 'NX', 'PX', ARGV[2]) then
  return redis.call('INCR', KEYS[2])   -- trả về fencing token mới
end
return 0                               -- không lấy được khoá
```

Trong Redis Cluster, hai key phải nằm cùng slot thì script mới chạy được. Dùng **hash tag**: `lock:{doc-8812}` và `fence:{doc-8812}` (phần trong ngoặc nhọn quyết định slot).

Phía tài nguyên phải kiểm tra token. Nếu tài nguyên là một bảng SQL, kiểm tra có dạng:

```sql
UPDATE documents
SET    content = :content, fencing_token = :token
WHERE  id = :id
  AND  fencing_token < :token;   -- 0 dòng bị ảnh hưởng: lệnh đến từ chủ khoá cũ, huỷ bỏ
```

Giới hạn cần nói rõ: bộ đếm trong Redis có thể **lùi lại** khi failover mất các lệnh `INCR` gần nhất. Nếu cần đảm bảo nghiêm ngặt, token phải đến từ etcd (dùng `create_revision` của key, tăng dần toàn cluster nhờ Raft) hoặc ZooKeeper (số thứ tự của znode).

### 4.5 Dùng Redisson

Redisson đóng gói sẵn lock, watchdog và cơ chế chờ. Đoạn code dưới đây chờ tối đa 2 giây để lấy khoá và để watchdog tự gia hạn (không truyền thời hạn):

```java
RLock lock = redisson.getLock("lock:order:" + orderId);
if (lock.tryLock(2, TimeUnit.SECONDS)) {       // không truyền leaseTime => bật watchdog
    try {
        orderService.recalculate(orderId);
    } finally {
        lock.unlock();
    }
} else {
    throw new ConflictException("Đơn hàng đang được xử lý");
}
```

Bên trong, `RLock` lưu khoá dạng hash với field là `<id client>:<id thread>` và giá trị là số lần lấy lại (cho phép reentrant). Client đang chờ nhận thông báo qua pub/sub khi khoá được trả, thay vì hỏi liên tục.

### 4.6 PostgreSQL advisory lock cho job định kỳ

Nếu không muốn phụ thuộc Redis cho việc 1, PostgreSQL có **advisory lock**: khoá theo một số nguyên do ứng dụng tự đặt nghĩa. Loại mức transaction tự giải phóng khi transaction kết thúc, nên không thể quên trả:

```sql
-- Trả về true nếu lấy được khoá; tự giải phóng khi COMMIT/ROLLBACK
SELECT pg_try_advisory_xact_lock(hashtext('reconcile:2026-11-12'));
```

Lợi thế lớn: nếu thao tác cần bảo vệ cũng nằm trong database này, khoá và dữ liệu cùng một transaction. Lưu ý về PgBouncer ở mục 5.6.

### 4.7 Cấu hình Redisson trong Spring Boot

ShopNow dùng `redisson-spring-boot-starter`, khai báo cấu hình trong file riêng để chỉnh watchdog và timeout:

```yaml
# redisson.yaml (tham chiếu bằng spring.redis.redisson.file: classpath:redisson.yaml)
singleServerConfig:
  address: "rediss://redis-lock.shopnow.internal:6379"
  username: "lock-service"
  password: "${REDIS_PASSWORD}"
  timeout: 500              # ms, timeout lệnh
  connectTimeout: 1000
  retryAttempts: 2
lockWatchdogTimeout: 30000  # ms, thời hạn khoá khi dùng watchdog
```

Quyết định: Redis dành riêng cho khoá (`redis-lock`) để eviction hay big key của cache không ảnh hưởng tới khoá; `lockWatchdogTimeout` 30 giây là mức cân bằng giữa "instance chết thì khoá được trả nhanh" và "GC pause vài giây không làm mất khoá". Với job ngắn và có giới hạn thời gian rõ ràng, truyền `leaseTime` gấp 3 lần thời gian xử lý p99 thay vì dùng watchdog, để khoá luôn có giới hạn trên. Kiểm tra phiên bản starter tương thích với Spring Boot đang dùng, vì starter phụ thuộc chặt vào phiên bản Spring Data Redis; tên thuộc tính trỏ tới file cấu hình cũng có thể khác giữa các phiên bản starter, nên đối chiếu tài liệu của đúng phiên bản. Khi starter tự tạo `RedisConnectionFactory` của Redisson, nó có thể thay thế factory Lettuce mà các phần khác của ứng dụng đang dùng; ShopNow tách service khoá riêng để tránh hai thư viện tranh nhau cấu hình.

### 4.8 Test lock bằng cách giả lập pause và failover

Hai test ShopNow chạy trên Redis thật (Testcontainers):

```java
@Test
void stale_holder_is_rejected_by_fencing_token() throws Exception {
    LockHandle a = locks.acquire("lock:invoice:42", Duration.ofMillis(300));   // token 33
    Thread.sleep(500);                                                          // giả lập pause dài hơn thời hạn
    LockHandle b = locks.acquire("lock:invoice:42", Duration.ofSeconds(5));    // token 34
    invoices.write(42, "B", b.fencingToken());

    assertThatThrownBy(() -> invoices.write(42, "A", a.fencingToken()))
        .isInstanceOf(StaleFencingTokenException.class);
    assertThat(locks.release(a)).isFalse();                                     // không xoá được khoá của B
}
```

Test thứ nhất chứng minh hai điều: tài nguyên từ chối token cũ, và trả khoá bằng script kiểm tra chủ sở hữu không xoá nhầm khoá của B. Test thứ hai giả lập failover bằng cách lấy khoá, `DEBUG SLEEP` hoặc dừng container master trước khi replica kịp đồng bộ trong môi trường có Sentinel, rồi xác nhận hệ thống vẫn không ghi trùng nhờ fencing token. Test thứ hai chậm và phức tạp hơn, ShopNow chạy nó hằng đêm thay vì mỗi lần commit. Cả hai test đều kiểm tra kết quả ở **tài nguyên** (hoá đơn được ghi đúng một lần với đúng nội dung), không chỉ kiểm tra trạng thái khoá, vì mục tiêu của lock là bảo vệ tài nguyên chứ không phải tồn tại một key trong Redis.

### 4.9 Khi nào không cần lock: ba câu hỏi trước khi viết

Phần lớn yêu cầu "cần distributed lock" ở ShopNow hoá ra không cần. Đội hỏi ba câu trước:

1. **Thao tác có nằm trọn trong Redis không?** Trừ tồn kho, giữ chỗ, tăng bộ đếm có điều kiện: dùng một script Lua (bài `redis-atomicity-lua`), không cần khoá.
2. **Thao tác có nằm trọn trong database không?** Cập nhật số dư, cấp số thứ tự: dùng `UPDATE ... WHERE` có điều kiện, ràng buộc duy nhất, sequence, hoặc `SELECT ... FOR UPDATE` (mục 4.3).
3. **Chạy trùng có thực sự gây hại không?** Job gửi báo cáo chạy hai lần thì người nhận thấy hai email: khó chịu nhưng không mất tiền; đặt khoá Redis đơn giản (mục 4.2) là đủ, không cần fencing.

Chỉ khi câu trả lời là "thao tác trải trên nhiều hệ thống và chạy trùng gây hại" mới cần lock cộng fencing token, hoặc chuyển sang dịch vụ đồng thuận như etcd.

Bảng quyết định ShopNow rút ra sau một năm review các yêu cầu:

| Yêu cầu | Giải pháp đã chọn | Lý do |
|---|---|---|
| Giữ chỗ flash sale | Lua trên Redis | Dữ liệu nằm trọn trong Redis |
| Cấp số hoá đơn liên tục | Sequence/ràng buộc trong PostgreSQL | Nguồn sự thật ở database |
| Job đối soát hằng đêm | Khoá Redis đơn giản hoặc advisory lock | Chạy trùng chỉ tốn tài nguyên |
| Đồng bộ tồn kho sang hệ thống kho bên ngoài | Khoá + fencing token, API kho nhận số phiên bản | Ghi trùng làm lệch tồn kho thật |
| Bầu một instance làm leader | etcd hoặc Kubernetes Lease | Cần bảo đảm đồng thuận |

Bảng này được đưa vào hướng dẫn thiết kế; yêu cầu mới dùng lock phải chỉ ra mình thuộc dòng nào, kèm lý do không chọn các dòng phía trên.

## 5. Bẫy thường gặp và sự cố

Mục 5.1–5.2 là lỗi cài đặt, sửa được hoàn toàn. Mục 5.3–5.5 là giới hạn **bản chất** của lock dựa trên thời hạn, không cài đặt nào loại bỏ được.

### 5.1 Trả khoá bằng DEL thẳng

- **Triệu chứng**: thỉnh thoảng hai instance cùng chạy job, dù đã có lock; không tái hiện được khi test.
- **Nguyên nhân**: khoá hết hạn trong lúc instance A còn làm việc, B lấy được khoá, rồi A xong việc và `DEL` xoá **khoá của B**. Instance C lấy khoá, B và C cùng chạy.

```text
t=0     A lấy khoá (TTL 30 giây)
t=30    khoá hết hạn (A chạy chậm)
t=31    B lấy khoá
t=35    A xong, DEL  -> xoá khoá của B
t=36    C lấy khoá   -> B và C cùng chạy
```

- **Cách phát hiện**: tìm `DEL` hoặc `redisTemplate.delete(lockKey)` trong code trả khoá.
- **Cách sửa**: dùng token ngẫu nhiên và Lua script kiểm tra token như mục 3.2.

### 5.2 Lấy khoá và đặt thời hạn bằng hai lệnh

- **Triệu chứng**: một khoá tồn tại mãi không hết hạn, job không bao giờ chạy lại cho tới khi có người xoá tay.
- **Nguyên nhân**: code dùng `SETNX` rồi `EXPIRE` (cách viết cũ trước Redis 2.6.12). Instance chết giữa hai lệnh, khoá không có thời hạn.
- **Cách phát hiện**: lệnh `TTL <key>` trả về `-1` (key không có thời hạn).
- **Cách sửa**: một lệnh duy nhất `SET key token NX PX ttl`, hoặc `setIfAbsent(key, value, Duration)` trong Spring.

### 5.3 Process pause: khoá hết hạn khi đang làm việc

- **Triệu chứng**: dữ liệu bị ghi đè hoặc trùng dù lock đúng cài đặt; trùng thời điểm với log GC dài hoặc sự cố hạ tầng.
- **Nguyên nhân**: process giữ khoá bị dừng toàn bộ (full GC 15 giây, máy ảo bị hypervisor tạm dừng). Khoá hết hạn, instance khác lấy khoá. Process cũ tỉnh dậy và tiếp tục ghi, không hề biết đã mất khoá.

```text
Instance A          Redis                Instance B
lấy khoá TTL 10s -> OK
kiểm tra: còn khoá
... GC pause 15s ...
                    (10s) hết hạn
                                     <-  lấy khoá: OK
                                         ghi dữ liệu
(tỉnh dậy)
ghi dữ liệu   ==>   DỮ LIỆU HỎNG
```

Kiểm tra "còn khoá không" ngay trước khi ghi cũng không giúp được, vì pause có thể xảy ra **giữa** lần kiểm tra và lần ghi. Watchdog cũng không giúp, vì nó dừng cùng process.

- **Cách phát hiện**: metric `lock_release_not_owner_total` tăng (mục 7); đối chiếu với log GC.
- **Cách sửa**: không có cách sửa ở phía client. Dùng fencing token (mục 4.4) hoặc ràng buộc trong database (mục 4.3) để tài nguyên tự từ chối lệnh cũ.

### 5.4 Failover làm mất khoá

- **Triệu chứng**: hai instance cùng giữ khoá, xảy ra đúng lúc Redis master bị thay thế.
- **Nguyên nhân**: replication của Redis là bất đồng bộ. Master trả lời "OK" cho A rồi chết trước khi khoá kịp sang replica. Replica được đưa lên làm master, không có khoá, B lấy khoá thành công.
- **Cách phát hiện**: đối chiếu thời điểm sự cố với log failover của Sentinel hoặc Redis Cluster.
- **Cách sửa**: lệnh `WAIT` (chờ replica xác nhận) chỉ giảm cửa sổ rủi ro, không loại bỏ được. Với lock vì đúng đắn, cần fencing token từ hệ thống đồng thuận hoặc ràng buộc trong database.

### 5.5 Đồng hồ nhảy và gói tin bị trễ

- **Triệu chứng**: lock lọt mà không có GC pause hay failover nào.
- **Nguyên nhân**: hai trường hợp. (1) Redis lưu thời điểm hết hạn theo giờ tuyệt đối; nếu đồng hồ server bị chỉnh nhảy tới trước (NTP chỉnh đột ngột), khoá hết hạn sớm. (2) Lệnh ghi của A bị kẹt trong mạng 20 giây; khi tới nơi, khoá đã thuộc về B và B đã ghi xong, nhưng lệnh của A vẫn được áp dụng.
- **Cách phát hiện**: log NTP trên server Redis; log độ trễ mạng.
- **Cách sửa**: cấu hình NTP chỉnh giờ từ từ thay vì nhảy; với trường hợp (2), chỉ fencing token mới chặn được, vì chỉ tài nguyên biết lệnh tới lúc nào.

### 5.6 Advisory lock mức session qua PgBouncer

- **Triệu chứng**: khoá advisory "không bao giờ được trả" hoặc instance khác lấy được khoá đang bị giữ.
- **Nguyên nhân**: PgBouncer ở chế độ transaction pooling gán mỗi transaction một kết nối server bất kỳ. Khoá mức session (`pg_advisory_lock`) gắn với kết nối server, nên lệnh lấy và lệnh trả có thể chạy trên hai kết nối khác nhau.
- **Cách phát hiện**: truy vấn `pg_locks` với `locktype = 'advisory'` thấy khoá treo trên kết nối không còn ai dùng.
- **Cách sửa**: dùng khoá mức transaction (`pg_advisory_xact_lock`) khi đi qua PgBouncer transaction pooling.

### 5.7 Trả khoá Redisson từ thread khác

- **Triệu chứng**: `IllegalMonitorStateException: attempt to unlock lock, not locked by current thread`.
- **Nguyên nhân**: `RLock` gắn khoá với id thread đã lấy nó. Code bất đồng bộ (`CompletableFuture`, callback) trả khoá trên thread khác.
- **Cách phát hiện**: stack trace của exception trên.
- **Cách sửa**: lấy và trả khoá trên cùng một thread, hoặc dùng API bất đồng bộ của Redisson (`lockAsync`, `unlockAsync` với id thread tường minh).

## 6. Trade-off, so sánh và khi nào không dùng

Mục này trả lời câu hỏi "Redlock có an toàn không", rồi tổng hợp thành cây quyết định cho việc chọn lock.

### 6.1 Tranh luận Kleppmann và antirez về Redlock

Năm 2016, Martin Kleppmann viết bài "How to do distributed locking" phê bình Redlock; antirez phản hồi bằng bài "Is Redlock safe?". Nắm được lập luận của cả hai bên là dấu hiệu của Senior.

**Kleppmann cho rằng:**

- Redlock dựa vào **giả định thời gian**: độ trễ mạng, thời gian process bị dừng và sai lệch đồng hồ đều có giới hạn. Hệ thống thực vi phạm cả ba.
- Vì vậy Redlock không đủ an toàn cho lock vì đúng đắn, nhưng lại quá nặng cho lock vì hiệu quả (một Redis là đủ).
- Lock vì đúng đắn cần fencing token, mà 5 node Redis độc lập không thể cùng sinh ra một dãy số tăng dần.

**antirez phản hồi:**

- Bước tính thời gian hiệu lực sau khi lấy khoá đã xử lý được độ trễ xảy ra **trong lúc** lấy khoá.
- Process dừng **sau** khi lấy khoá là vấn đề của **mọi** hệ lock có thời hạn, kể cả ZooKeeper hay etcd.
- Giả định về đồng hồ chấp nhận được nếu vận hành đúng (không cho đồng hồ nhảy đột ngột).

**Đồng thuận thực tế:**

1. Lock có thời hạn, dù dùng Redis, ZooKeeper hay etcd, **không đủ** cho tính đúng đắn nếu tài nguyên không tự bảo vệ.
2. An toàn thực sự đến từ việc **tài nguyên từ chối thao tác cũ**: fencing token, compare-and-set, ràng buộc unique, cột version.
3. Khi đã có điểm 2, lock chỉ còn vai trò giảm tranh chấp, và Redis một node là đủ.

Thư viện Redisson cũng đã đánh dấu lớp `RedissonRedLock` là deprecated.

### 6.2 So sánh các lựa chọn

| Tiêu chí | Redis một node | Redlock (5 node) | etcd / ZooKeeper | Ràng buộc trong database |
|---|---|---|---|---|
| Độ trễ lấy khoá | Dưới 1 ms | 5 round trip | Vài ms (qua đồng thuận) | Theo transaction |
| An toàn khi failover | Không | Tốt hơn, phụ thuộc giả định thời gian | Có | Có |
| Fencing token tăng dần | Không đảm bảo | Không | Có | Không cần (CAS trực tiếp) |
| Chi phí vận hành | Thấp | Cao (5 Redis riêng) | Trung bình đến cao | Không thêm gì |
| Phù hợp | Lock vì hiệu quả | Hiếm khi là lựa chọn tốt nhất | Lock vì đúng đắn, tài nguyên ngoài | Dữ liệu nằm trong database |

### 6.3 Cây quyết định

```text
Lock bảo vệ điều gì?
├─ Hiệu quả (trùng việc chỉ tốn tài nguyên)
│    └─ Redis một node: SET NX PX + Lua trả khoá (+ watchdog nếu việc dài)
└─ Đúng đắn (trùng việc gây sai dữ liệu)
     ├─ Dữ liệu nằm trong một database?
     │    └─ Có: ràng buộc unique / UPDATE có điều kiện / version / advisory lock
     └─ Tài nguyên ngoài, kiểm tra được token?
          ├─ Có: etcd hoặc ZooKeeper + fencing token
          └─ Không: thiết kế lại (idempotency, một nơi ghi duy nhất qua partition)
```

## 7. Vận hành production

Lock là thành phần ít được quan sát nhất trong nhiều hệ thống, cho tới khi nó lọt. Các thực hành dưới đây giúp phát hiện sớm.

**Đặt tên và phạm vi**: dùng mẫu `lock:<miền>:<id tài nguyên>`. Khoá càng hẹp càng ít tranh chấp: khoá theo `orderId` thay vì khoá cả bảng đơn hàng.

**Chờ khoá có kỷ luật**:

- Luôn có thời gian chờ tối đa, không chờ vô hạn.
- Thử lại với **backoff có jitter** (ví dụ 50 ms × 2^n cộng một khoảng ngẫu nhiên) để hàng trăm instance không cùng lao vào một khoá ngay khi nó được trả.
- Khi tranh chấp cao kéo dài, cân nhắc xử lý tuần tự qua hàng đợi thay vì để các instance tranh khoá.

**Metric cần có**:

| Metric | Ý nghĩa khi tăng |
|---|---|
| `lock_acquire_latency` (p50, p99) | Tranh chấp tăng hoặc Redis chậm |
| `lock_acquire_failed_total` | Nhiều instance tranh một tài nguyên; xem lại phạm vi khoá |
| `lock_held_duration` (p99) so với TTL | p99 tiến gần TTL: sắp có khoá lọt |
| `lock_release_not_owner_total` | Khoá **đã hết hạn khi đang dùng**: tín hiệu nghiêm trọng, phải điều tra |
| `lock_renew_failed_total` | Watchdog không gia hạn được; công việc đang chạy mà không còn khoá |

**Redis Cluster**: một khoá là một key, nằm trên một master duy nhất. Failover của master đó chính là tình huống 5.4. "Chạy trên cluster" không có nghĩa là "an toàn khi failover".

**Kiểm thử**: viết test cho công việc chạy lâu hơn TTL và khẳng định rằng lệnh ghi của instance cũ bị từ chối (nếu có fencing token), hoặc ít nhất `release` trả `false` và metric được ghi nhận.

## 8. Góc phỏng vấn

Distributed lock là câu hỏi kinh điển để phân biệt Mid và Senior: Mid biết `SET NX`, Senior biết khi nào nó không đủ.

**Các câu hỏi hay gặp:**

- Cài đặt distributed lock bằng Redis thế nào? Vì sao cần token và Lua script khi trả khoá?
- Chọn TTL thế nào? Công việc chạy lâu hơn TTL thì sao?
- Redis master chết thì lock còn an toàn không?
- Redlock là gì? Có an toàn không?
- Fencing token là gì? Lấy nó ở đâu?
- Cấp số tuần tự không trùng cho nhiều instance thì làm thế nào?

:::interview "Redlock có an toàn không?"
Tránh trả lời "có" hoặc "không" trơn. Câu trả lời tốt: "Tuỳ mục đích. Redlock dựa vào giả định thời gian, nên không chống được GC pause hay gói tin trễ xảy ra sau khi lấy khoá; đó cũng là giới hạn của mọi lock có thời hạn. Nếu lock bảo vệ tính đúng đắn, tôi cần fencing token mà tài nguyên kiểm tra, hoặc ràng buộc ngay trong database. Nếu lock chỉ để tránh làm trùng việc, một Redis với `SET NX PX` và Lua script là đủ, Redlock là chi phí thừa." Nhắc tới tranh luận Kleppmann và antirez cho thấy bạn đã đọc nguồn gốc.
:::

:::interview "Cấp số hoá đơn liên tục cho 6 instance?"
Câu trả lời mạnh nhất không dùng distributed lock: một câu `UPDATE ... SET last_number = last_number + 1 ... RETURNING` trong cùng transaction với lệnh tạo hoá đơn, cộng ràng buộc unique làm lớp bảo vệ cuối. Database tự khoá dòng, không có kẽ hở do GC pause hay failover Redis.
:::

**Câu trả lời bị trừ điểm:**

- Trả khoá bằng `DEL` không kiểm tra chủ sở hữu.
- Dùng `SETNX` rồi `EXPIRE` bằng hai lệnh.
- Cho rằng watchdog giải quyết được GC pause.
- Cho rằng Redis Cluster hoặc Sentinel làm lock an toàn khi failover.
- Đề xuất Redlock cho mọi trường hợp mà không phân biệt lock vì hiệu quả và vì đúng đắn.

## Key takeaways

- Xác định lock vì hiệu quả hay vì đúng đắn; lock vì hiệu quả chỉ cần Redis một node với `SET NX PX` và Lua script trả khoá.
- Trả khoá phải kiểm tra token và nguyên tử bằng Lua; `DEL` thẳng có thể xoá khoá của instance khác.
- GC pause, failover, đồng hồ nhảy và gói tin trễ đều làm hai bên cùng giữ khoá; watchdog không chặn được.
- Redlock dựa vào giả định thời gian, cần 5 node độc lập; không đủ cho tính đúng đắn, quá nặng cho mục đích hiệu quả.
- An toàn thực sự đến từ tài nguyên từ chối thao tác cũ: fencing token tăng dần (etcd, ZooKeeper), CAS, cột version.
- Nếu dữ liệu nằm trong database, ưu tiên UPDATE nguyên tử, ràng buộc unique hoặc advisory lock trong cùng transaction.
