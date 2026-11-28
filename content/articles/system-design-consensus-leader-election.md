---
id: art-system-design-consensus-leader-election
slug: system-design-consensus-leader-election
title: "Consensus và bầu leader: Raft, quorum, lease và chống split brain"
summary: "Làm sao nhiều máy thống nhất một giá trị khi mạng chập chờn: Raft bầu leader và nhân bản log, quorum đa số, lease phụ thuộc đồng hồ, fencing token; khi nào dùng etcd, ZooKeeper, Kubernetes Lease hay database."
topic: system-design
subtopic: "Nâng cao"
level: advanced
readTimeMin: 23
tags: [consensus, raft, leader-election, quorum, lease, fencing-token, etcd, zookeeper, split-brain]
updatedAt: 2026-11-22
relatedQuestions: [q-system-design-40]
relatedArticles: [system-design-consistency-cap, redis-distributed-lock, kafka-replication-isr, system-design-id-generation, system-design-two-phase-commit]
---

"Chỉ một instance được chạy job đối soát lúc 2 giờ sáng", "chỉ một node được nhận ghi", "worker id 17 chỉ thuộc về một pod": những yêu cầu nghe đơn giản này đều quy về một bài toán nổi tiếng khó của hệ phân tán, đó là làm cho nhiều máy **đồng ý** với nhau khi mạng có thể chậm, mất gói hoặc bị chia cắt, và máy có thể dừng bất kỳ lúc nào. Bài này giải thích consensus qua thuật toán Raft, cách bầu leader dựa trên lease và vì sao lease một mình không đủ an toàn, rồi đi tới câu hỏi thực tế quan trọng nhất: nên dùng công cụ nào thay vì tự viết.

## 1. Tổng quan: vì sao "chọn ra một người" lại khó

Phần này đặt bài toán, định nghĩa consensus và cho thấy ranh giới giữa những gì bạn nên tự làm và những gì nên giao cho hạ tầng.

### 1.1 Vấn đề cần giải quyết

ShopNow có job **đối soát thanh toán** chạy mỗi đêm: tải file giao dịch từ cổng thanh toán, so với sổ cái, tạo bút toán điều chỉnh. Service chạy 6 instance. Ba phương án đầu tiên của đội đều hỏng:

1. **Chạy trên mọi instance**: 6 lần đối soát, 6 bộ bút toán điều chỉnh trùng nhau.
2. **Chỉ chạy trên instance có biến môi trường `RUN_JOBS=true`**: instance đó bị Kubernetes dời sang node khác đúng lúc 2 giờ, job không chạy đêm đó; hoặc lúc deploy blue-green, cả bản cũ lẫn bản mới cùng có biến này.
3. **Khoá bằng Redis `SET NX` có TTL 5 phút**: một đêm GC dừng instance A 6 phút, khoá hết hạn, B giành được và chạy; A tỉnh lại không biết mình đã mất khoá, chạy tiếp. Hai bản đối soát ghi đè nhau.

Phương án 3 là kiểu lỗi nguy hiểm nhất: **split brain**, hai bên cùng tin mình là "người được chọn".

### 1.2 Consensus là gì

**Consensus** (đồng thuận) là bài toán làm cho một nhóm máy thống nhất về một giá trị (hoặc một chuỗi giá trị), sao cho: mọi máy còn sống quyết định **cùng** một giá trị, giá trị đó là một trong những giá trị được đề xuất, và một khi đã quyết thì không đổi, kể cả khi một số máy chết hoặc mạng chập chờn.

Hình dung một hội đồng 5 người phải chốt một quyết định qua điện thoại, đường dây có thể rớt bất kỳ lúc nào. Quy tắc: quyết định chỉ có hiệu lực khi **ít nhất 3 người** xác nhận. Vì hai nhóm 3 người bất kỳ luôn có ít nhất một người chung, không bao giờ có hai quyết định mâu thuẫn cùng có hiệu lực. Nếu chỉ liên lạc được 2 người, hội đồng **không quyết gì** thay vì quyết sai. Phép so sánh đúng ở cốt lõi (đa số giao nhau); nó bỏ qua phần khó là làm sao các thành viên biết quyết định nào mới nhất khi người chủ trì thay đổi giữa chừng, và đó là việc của thuật toán như Raft.

**Bầu leader** (*leader election*) là trường hợp đặc biệt: cả nhóm đồng thuận về "ai là leader trong nhiệm kỳ này".

### 1.3 Dùng để làm gì

- **Một node ghi duy nhất**: primary của database, controller của Kafka (KRaft), leader của từng partition.
- **Lưu cấu hình và trạng thái điều phối**: etcd là "bộ não" của Kubernetes, lưu toàn bộ trạng thái cụm.
- **Bầu một instance làm việc độc quyền**: scheduler, job đối soát, controller của Kubernetes.
- **Khoá phân tán và cấp tài nguyên duy nhất**: worker id, lease shard cho consumer.

### 1.4 Tự làm, dùng hạ tầng, hay dùng database

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Tự cài Raft/Paxos | Toàn quyền | Cực khó đúng, nhiều năm để trưởng thành | Gần như không bao giờ với đội ứng dụng |
| etcd / ZooKeeper / Consul | Đã được kiểm chứng, có watch, lease, transaction | Thêm một hệ thống phải vận hành | Cần điều phối nhiều, đã có sẵn (Kubernetes có etcd) |
| Kubernetes Lease API | Có sẵn trên cụm, thư viện client hỗ trợ | Chỉ trong Kubernetes | Bầu leader cho controller, job trên K8s |
| Database (row lease, advisory lock) | Không thêm hạ tầng, dùng được transaction | Database là điểm phụ thuộc, cần cẩn thận đồng hồ | Job định kỳ, độc quyền mức ứng dụng |
| Redis `SET NX` | Đơn giản, nhanh | Không có đảm bảo an toàn khi failover hay GC dừng lâu | Chỉ để **tối ưu** (giảm việc trùng), không để đảm bảo đúng |

**Khi nào không cần bầu leader:** khi việc có thể làm **idempotent** và chạy trùng không gây hại (chỉ tốn tài nguyên), hoặc khi chia được việc theo khoá để mỗi instance làm một phần (partition) thay vì một instance làm tất cả.

### 1.5 Bài viết đi qua những gì

Mục 2 là thuật ngữ. Mục 3 giải thích Raft: bầu leader, nhân bản log, an toàn. Mục 4 về lease và fencing token, vì sao "giữ khoá" không có nghĩa là "được phép ghi". Mục 5 là cách làm thực tế với database và Kubernetes. Mục 6–8 là bẫy, vận hành, so sánh. Đọc xong bạn giải thích được vì sao cụm có 3 hoặc 5 node, chọn được công cụ bầu leader phù hợp, và thiết kế được việc độc quyền an toàn trước GC dừng lâu.

## 2. Thuật ngữ và mô hình lỗi

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| **Quorum** | Số node tối thiểu phải đồng ý; thường là đa số ⌊N/2⌋ + 1 | 3 trong 5 |
| **Term / epoch** | Số nhiệm kỳ tăng dần; mỗi lần bầu mới tăng 1 | Leader term 7 |
| **Log replication** | Leader ghi lệnh vào log, gửi cho follower; lệnh được **commit** khi đa số đã ghi | `SET config.x=1` ở chỉ số 42 |
| **Split brain** | Hai node cùng tin mình là leader và cùng ghi | Hai primary database sau chia cắt mạng |
| **Lease** | Quyền có thời hạn; hết hạn mà không gia hạn thì mất | Leader lease 15 giây |
| **Fencing token** | Số tăng dần cấp kèm mỗi lần giành quyền; tài nguyên từ chối token cũ | Token 34 bị từ chối vì đã thấy 35 |
| **Heartbeat** | Tin định kỳ leader gửi để báo mình còn sống | Mỗi 50 ms |
| **Election timeout** | Follower không nghe heartbeat trong khoảng này thì tự ứng cử | Ngẫu nhiên 150–300 ms |

**Mô hình lỗi** mà các thuật toán consensus như Raft chịu được là **crash-recovery** trên mạng **bất đồng bộ**: node có thể dừng và khởi động lại, tin có thể chậm, mất, lặp, đến sai thứ tự, nhưng node không cố tình nói dối. Hệ chịu được node nói dối (*Byzantine*) là một lớp thuật toán khác, đắt hơn nhiều, dùng trong blockchain chứ không phải trong hạ tầng doanh nghiệp thông thường.

Một kết quả lý thuyết nên biết là **FLP** (1985): trong mạng hoàn toàn bất đồng bộ, không thuật toán tất định nào đảm bảo luôn đạt đồng thuận nếu dù chỉ một node có thể chết. Các hệ thực tế lách bằng cách dùng **timeout**: chúng luôn **an toàn** (không bao giờ quyết sai), còn **tiến triển** (quyết được) chỉ đảm bảo khi mạng đủ ổn định trong một khoảng thời gian.

## 3. Raft hoạt động thế nào

Phần này giải thích Raft (Ongaro và Ousterhout, 2014), thuật toán được thiết kế để dễ hiểu và là nền của etcd, Consul, CockroachDB, TiKV và KRaft của Kafka. ZooKeeper dùng một giao thức cùng họ tên là ZAB, các ý tưởng chính tương tự.

### 3.1 Ba vai trò và nhiệm kỳ

Mỗi node ở một trong ba trạng thái: **follower** (mặc định, nghe leader), **candidate** (đang ứng cử), **leader** (nhận mọi yêu cầu ghi, gửi heartbeat). Thời gian chia thành các **term** đánh số tăng dần; mỗi term có tối đa một leader. Mọi tin nhắn mang theo term của người gửi; node thấy term lớn hơn term của mình thì cập nhật và lùi về follower. Đây là cơ chế làm leader cũ "tỉnh ngộ".

### 3.2 Bầu leader

```flow
title: Raft bầu leader mới khi leader cũ mất liên lạc
actors: NodeA, NodeB, NodeC
note: Term 3, NodeA là leader và gửi heartbeat mỗi 50 ms
note NodeA: NodeA dừng (crash hoặc mất mạng) | Không còn heartbeat.
note NodeB: hết election timeout (ngẫu nhiên 210 ms) | NodeC có timeout 280 ms nên còn chờ.
NodeB -> NodeB: term = 4, chuyển sang candidate, tự bỏ phiếu cho mình
NodeB -> NodeC: RequestVote(term 4, lastLogIndex 42, lastLogTerm 3)
NodeC -> NodeC: log của NodeB không cũ hơn log của mình, chưa bầu ai ở term 4 | Điều kiện an toàn khi bỏ phiếu.
NodeC --> NodeB: voteGranted
note NodeB: 2 phiếu / 3 node = đa số, trở thành leader term 4
NodeB -> NodeC: AppendEntries rỗng (heartbeat, term 4) | Khẳng định quyền, ngăn bầu cử khác.
```

Ba chi tiết làm việc bầu cử đúng và nhanh:

1. **Mỗi node bỏ tối đa một phiếu trong mỗi term**, nên không thể có hai leader cùng term (cần đa số, hai đa số giao nhau).
2. **Election timeout ngẫu nhiên** (bài báo gợi ý 150–300 ms): node hết giờ trước thường thắng trước khi node khác kịp ứng cử, tránh chia phiếu kéo dài.
3. **Hạn chế khi bỏ phiếu**: node chỉ bầu cho candidate có log **ít nhất mới bằng** log của mình (so term của mục cuối, rồi tới độ dài). Nhờ đó leader mới luôn có đủ mọi mục đã commit.

### 3.3 Nhân bản log và commit

Mọi yêu cầu ghi đi qua leader:

1. Leader thêm lệnh vào log của mình ở chỉ số tiếp theo, kèm term hiện tại.
2. Leader gửi `AppendEntries` cho các follower, kèm chỉ số và term của mục **ngay trước**; follower chỉ chấp nhận nếu mục trước khớp (đảm bảo hai log giống nhau tới điểm đó).
3. Khi **đa số** (tính cả leader) đã ghi bền mục đó xuống đĩa, leader coi mục là **committed**, áp dụng vào trạng thái, trả lời client.
4. Các follower biết chỉ số commit qua tin tiếp theo và áp dụng theo.

```text
 Chỉ số:      40   41   42   43
 Leader B:   [t3] [t3] [t4] [t4]   commitIndex = 42
 Node C:     [t3] [t3] [t4]        (đã ghi 42: cùng B là đa số 2/3)
 Node A:     [t3] [t3]             (đang tỉnh lại, sẽ được gửi bù)
```

Hệ quả quan trọng cho người thiết kế: **mỗi lần ghi tốn ít nhất một vòng mạng từ leader tới đa số cộng một lần fsync xuống đĩa**. Cụm etcd đặt ở ba region cách nhau 80 ms thì mỗi lần ghi mất cỡ 80 ms trở lên. Consensus không miễn phí, và đó là lý do chỉ dùng nó cho **dữ liệu điều phối nhỏ**, không phải cho dữ liệu nghiệp vụ khối lượng lớn.

### 3.4 Kích thước cụm

| Số node N | Quorum | Chịu được bao nhiêu node chết |
|---|---|---|
| 1 | 1 | 0 |
| 2 | 2 | 0 (tệ hơn 1 node: hai điểm lỗi) |
| 3 | 2 | 1 |
| 4 | 3 | 1 (không hơn 3, ghi chậm hơn) |
| 5 | 3 | 2 |
| 7 | 4 | 3 (ghi chậm, hiếm khi cần) |

Số node **chẵn** không tăng khả năng chịu lỗi so với số lẻ ngay dưới nó mà còn làm quorum lớn hơn. Đặt 3 node ở 3 vùng sẵn sàng (AZ) khác nhau: mất một AZ vẫn còn đa số. Đặt 3 node ở 2 AZ (2 + 1): mất AZ có 2 node là cụm ngừng nhận ghi.

### 3.5 Đọc có đảm bảo

Đọc từ leader chưa chắc đã mới nhất: một leader cũ bị chia cắt có thể **tưởng** mình vẫn là leader trong một khoảnh khắc. Để đọc **linearizable** (luôn thấy giá trị mới nhất đã commit), leader phải xác nhận mình vẫn có đa số trước khi trả lời (gửi heartbeat và chờ đa số đáp, gọi là *ReadIndex*), hoặc dựa vào **leader lease** (giả định đồng hồ lệch có giới hạn). etcd mặc định đọc linearizable; có tuỳ chọn đọc *serializable* nhanh hơn từ bất kỳ node nào, chấp nhận có thể cũ.

## 4. Lease và fencing token: giữ quyền không có nghĩa là được ghi

Phần này giải thích lỗi của phương án 3 ở mục 1.1, lỗi tồn tại ngay cả khi bạn dùng etcd hay ZooKeeper hoàn hảo.

### 4.1 Lease là gì và vì sao vẫn hỏng

Hầu hết cơ chế bầu leader ở tầng ứng dụng là **lease**: client giành quyền trong T giây và phải gia hạn trước khi hết. Nếu client chết, quyền tự hết hạn, client khác giành được. Không có lease, một leader chết sẽ giữ quyền mãi.

Vấn đề là client **không thể biết chắc** quyền của mình còn hay không tại thời điểm nó thực sự ghi dữ liệu:

```text
 Instance A                       Lease store             Database
 giành lease (15 s) ---------->   owner=A
 kiểm tra: "mình là leader" OK
 [GC dừng 20 giây ...........]    lease hết hạn
                                  B giành: owner=B
                                  B ghi dữ liệu  ------->  ghi của B
 tỉnh lại, ghi tiếp  ---------------------------------->  ghi của A (đè!)
 (A không hề biết mình đã mất quyền giữa lúc kiểm tra và lúc ghi)
```

Khoảng hở giữa "kiểm tra quyền" và "dùng quyền" không thể đóng bằng cách kiểm tra lại thường xuyên hơn: GC dừng, hệ điều hành treo tiến trình, gói tin bị trễ trong mạng đều có thể chen vào giữa hai dòng code bất kỳ. Lease còn phụ thuộc **đồng hồ**: client đo 15 giây bằng đồng hồ của nó, lease store đo bằng đồng hồ của nó; nếu đồng hồ client chạy chậm, client tưởng còn quyền khi store đã coi là hết hạn.

### 4.2 Fencing token

Cách sửa là để **tài nguyên được bảo vệ** (database, storage) tự kiểm tra, thay vì tin client:

1. Mỗi lần giành lease thành công, lease store cấp một **fencing token** tăng dần (etcd có `revision`, ZooKeeper có `zxid`, hoặc một cột số tự tăng).
2. Client gửi token kèm mọi lệnh ghi.
3. Tài nguyên nhớ token lớn nhất đã thấy và **từ chối** mọi lệnh mang token nhỏ hơn.

Trong ví dụ trên, B giành được với token 35 và ghi; A tỉnh lại ghi với token 34, bị từ chối. Bài [Distributed lock với Redis](redis-distributed-lock) phân tích kỹ điểm này trong tranh luận về Redlock. Điều kiện để fencing hoạt động: tài nguyên phải có khả năng kiểm tra token một cách nguyên tử. Database làm được bằng một câu `UPDATE ... WHERE token <= ?`; API của bên thứ ba (gửi email, gọi cổng thanh toán) thì không, và khi đó bạn cần idempotency ở phía họ.

### 4.3 Thiết lập thời gian

Kubernetes dùng bộ ba giá trị mặc định cho leader election của controller (ví dụ `kube-controller-manager`): **lease 15 giây, hạn gia hạn 10 giây, chu kỳ thử lại 2 giây**. Ý nghĩa: leader cố gia hạn mỗi 2 giây; nếu 10 giây không gia hạn được thì **tự từ bỏ** và dừng làm việc; các ứng viên khác chỉ giành được sau khi lease 15 giây hết hạn. Khoảng 5 giây giữa 10 và 15 là **vùng đệm** cho độ lệch đồng hồ và độ trễ dừng việc. Quy tắc chung: leader phải dừng trước khi người khác có thể bắt đầu, với khoảng đệm lớn hơn độ lệch đồng hồ tối đa bạn chấp nhận.

## 5. Làm trong thực tế

Phần này cho hai cách triển khai mà đội ứng dụng thực sự dùng: lease trên PostgreSQL có fencing token, và Kubernetes Lease.

### 5.1 Lease trên PostgreSQL có fencing token

Bảng `leader_lease` có một dòng cho mỗi "vai trò" cần leader. Câu lệnh giành hoặc gia hạn dùng **đồng hồ của database** (`now()`) cho mọi so sánh, nên các instance không phụ thuộc đồng hồ của nhau; token tăng mỗi khi chủ sở hữu thay đổi.

```sql
CREATE TABLE leader_lease (
  role        text PRIMARY KEY,
  owner       text NOT NULL,
  token       bigint NOT NULL,
  expires_at  timestamptz NOT NULL
);

-- Giành (nếu hết hạn) hoặc gia hạn (nếu đang là chủ). Trả về token nếu thành công.
UPDATE leader_lease
SET    owner      = :me,
       token      = CASE WHEN owner = :me THEN token ELSE token + 1 END,
       expires_at = now() + interval '15 seconds'
WHERE  role = 'reconciliation'
  AND (owner = :me OR expires_at < now())
RETURNING token;
```

Câu `UPDATE` khoá dòng, nên hai instance cùng thử giành sẽ được PostgreSQL xếp hàng: người sau thấy điều kiện `expires_at < now()` không còn đúng và không cập nhật dòng nào. Phần Java dưới đây chạy vòng gia hạn và chỉ làm việc khi còn quyền **trong vùng an toàn**: dừng nếu lần gia hạn thành công gần nhất đã cũ hơn 10 giây.

```java
@Component
class ReconciliationLeader {
    private final LeaseRepository leases;
    private final String me = System.getenv("HOSTNAME");
    private volatile long token = -1;
    private volatile long lastRenewNanos = 0;

    @Scheduled(fixedDelay = 2_000)                       // chu kỳ thử lại 2 giây
    void renew() {
        try {
            OptionalLong t = leases.acquireOrRenew("reconciliation", me);
            if (t.isPresent()) { token = t.getAsLong(); lastRenewNanos = System.nanoTime(); }
            else token = -1;                              // người khác đang giữ
        } catch (DataAccessException e) {
            // mất database: không gia hạn được, isLeader() sẽ tự trả false sau 10 giây
        }
    }

    boolean isLeader() {                                 // đồng hồ đơn điệu, không bị NTP chỉnh
        return token > 0 && System.nanoTime() - lastRenewNanos < Duration.ofSeconds(10).toNanos();
    }

    long fencingToken() { return token; }
}
```

`System.nanoTime()` là đồng hồ đơn điệu, không nhảy khi NTP chỉnh giờ, nên phù hợp để đo khoảng thời gian cục bộ. `isLeader()` chỉ là bộ lọc để **không bắt đầu** việc khi đã mất quyền; nó không chặn được trường hợp GC dừng ngay sau khi kiểm tra. Lớp bảo vệ thật nằm ở lệnh ghi, nơi token được kiểm tra:

```sql
-- Mỗi bút toán điều chỉnh ghi kèm token; bảng run_guard giữ token lớn nhất đã thấy
UPDATE run_guard SET last_token = :token
WHERE  job = 'reconciliation' AND last_token <= :token;
-- 0 dòng được cập nhật  -> có leader mới hơn, huỷ transaction
```

Đặt câu lệnh này **trong cùng transaction** với các bút toán điều chỉnh: nếu một leader mới với token lớn hơn đã ghi, transaction của leader cũ không cập nhật được dòng nào và bị rollback.

Spring Integration có `LockRegistryLeaderInitiator` dùng `JdbcLockRegistry` theo cùng ý tưởng; thư viện **ShedLock** phổ biến cho job `@Scheduled` nhưng chỉ đảm bảo "không chạy trùng trong điều kiện bình thường", không có fencing token, nên chỉ phù hợp cho job idempotent.

### 5.2 Kubernetes Lease

Trên Kubernetes, tài nguyên `Lease` (nhóm `coordination.k8s.io`) lưu trong etcd, ghi có điều kiện theo `resourceVersion`. Thư viện client (client-go, Kubernetes Java client, Fabric8) có sẵn vòng bầu leader với ba tham số ở mục 4.3. Ưu điểm là không thêm hạ tầng và có sẵn công cụ quan sát (`kubectl get lease`). Lưu ý `resourceVersion` không được thiết kế làm fencing token cho tài nguyên bên ngoài: nếu việc độc quyền ghi vào database, vẫn cần token riêng như mục 5.1.

### 5.3 etcd và ZooKeeper trực tiếp

Khi cần điều phối phong phú hơn (nhiều khoá, watch thay đổi cấu hình, bầu leader cho nhiều shard), dùng etcd (lease gắn với key, `revision` tăng toàn cục dùng làm fencing token, API `election`) hoặc ZooKeeper (node tạm *ephemeral* gắn với phiên kết nối, node tuần tự *sequential*; công thức bầu leader: mỗi ứng viên tạo node tạm tuần tự, node số nhỏ nhất là leader, các node khác chỉ theo dõi node đứng ngay trước mình để tránh "đàn bò" khi leader đổi). Thư viện Apache Curator gói sẵn các công thức này cho Java.

## 6. Bẫy thường gặp

### 6.1 Leader cũ vẫn làm việc

- **Triệu chứng:** dữ liệu bị ghi hai lần hoặc ghi đè trong một khoảng ngắn quanh thời điểm đổi leader; log cho thấy hai instance cùng chạy job.
- **Nguyên nhân:** chỉ kiểm tra "mình có phải leader" lúc bắt đầu; GC dừng lâu hoặc mất kết nối tới lease store trong lúc làm.
- **Cách phát hiện:** log mỗi lần giành và mất quyền kèm token; so khoảng thời gian làm việc của các instance.
- **Cách sửa:** fencing token kiểm tra ở nơi ghi; leader tự dừng khi quá hạn gia hạn; chia việc dài thành các bước ngắn, kiểm tra token ở mỗi bước.

### 6.2 Cụm consensus đặt sai chỗ

- **Triệu chứng:** mất một AZ là cụm etcd/ZooKeeper ngừng nhận ghi; hoặc mọi thao tác ghi chậm 100 ms.
- **Nguyên nhân:** 3 node đặt ở 2 AZ; hoặc trải cụm qua nhiều region xa nhau.
- **Cách sửa:** 3 hoặc 5 node trải đều trên 3 AZ trong cùng một region; giữa các region dùng cụm riêng và nhân bản bất đồng bộ.

### 6.3 Đĩa chậm làm leader liên tục đổi

- **Triệu chứng:** etcd đổi leader nhiều lần mỗi giờ, Kubernetes API chập chờn.
- **Nguyên nhân:** fsync của WAL chậm (đĩa mạng dùng chung, bị hàng xóm chiếm I/O) làm heartbeat trễ quá election timeout.
- **Cách phát hiện:** metric `etcd_disk_wal_fsync_duration_seconds` (p99 nên dưới khoảng 10 ms), `etcd_server_leader_changes_seen_total`.
- **Cách sửa:** đĩa SSD riêng, không đặt etcd chung đĩa với workload ghi nhiều; tinh chỉnh heartbeat và election timeout theo độ trễ mạng thực tế.

### 6.4 Dùng Redis lock như đảm bảo an toàn

- **Triệu chứng:** thỉnh thoảng hai instance cùng giữ "khoá", đặc biệt sau failover Redis.
- **Nguyên nhân:** Redis nhân bản bất đồng bộ; khoá vừa ghi ở master chưa sang replica thì master chết, replica lên thay không có khoá.
- **Cách sửa:** dùng Redis lock chỉ để giảm việc trùng; với yêu cầu đúng đắn, dùng hệ có consensus hoặc database kèm fencing token.

## 7. Vận hành production

| Chỉ số / việc | Ngưỡng hoặc hành động |
|---|---|
| Số lần đổi leader | Vài lần mỗi ngày là bất thường; liên tục là sự cố |
| Thời gian không có leader | Cảnh báo nếu vượt vài lần election timeout |
| fsync WAL p99 (etcd) | Dưới khoảng 10 ms |
| Độ trễ commit (proposal) | Theo dõi xu hướng; tăng đột ngột thường do đĩa hoặc mạng |
| Đề xuất thất bại (`etcd_server_proposals_failed_total`) | Tăng nghĩa là mất quorum hoặc đổi leader |
| Kích thước database etcd | Mặc định giới hạn 2 GB; cần compaction và defrag định kỳ |
| Sao lưu | Snapshot định kỳ; luyện khôi phục |
| Độ lệch đồng hồ | NTP/chrony trên mọi node, cảnh báo khi lệch quá ngưỡng |

Ở tầng ứng dụng, log và metric cho mỗi lần giành, gia hạn thất bại, từ bỏ quyền, kèm token. Khi sự cố xảy ra, câu hỏi đầu tiên luôn là "lúc đó ai nghĩ mình là leader, với token nào".

## 8. So sánh và khi nào không dùng

```text
 Việc có idempotent, chạy trùng chỉ tốn tài nguyên?
        có  -> không cần bầu leader (hoặc khoá Redis để giảm trùng)
        không
 Chia được việc theo khoá cho nhiều instance?
        có  -> partition (consumer group, shard lease) thay vì một leader
        không
 Chạy trên Kubernetes, việc đơn giản?   -> Kubernetes Lease + fencing token ở nơi ghi
 Đã có PostgreSQL, việc định kỳ?        -> row lease + fencing token (mục 5.1)
 Cần điều phối phong phú, nhiều khoá?   -> etcd / ZooKeeper (Curator)
 Muốn tự cài Raft?                      -> dùng thư viện đã kiểm chứng, đừng tự viết
```

Một leader cũng là một điểm nghẽn: mọi việc dồn vào một instance. Khi việc lớn dần, thay "một leader làm tất cả" bằng "nhiều leader, mỗi người một phần" (mỗi shard một lease), giống cách Kafka có một leader cho mỗi partition chứ không phải một leader cho cả cụm.

## 9. Góc phỏng vấn

:::interview "Làm sao đảm bảo chỉ một instance chạy job đối soát mỗi đêm, kể cả khi instance bị treo?"
**Trả lời tốt:** Hỏi lại job có idempotent không; nếu có, khoá đơn giản là đủ. Nếu không: dùng lease có thời hạn (row lease trên PostgreSQL dùng `now()` của database, hoặc Kubernetes Lease), leader gia hạn định kỳ và tự dừng khi quá hạn gia hạn, với vùng đệm trước khi người khác giành được. Chỉ ra rằng lease một mình không đủ vì GC dừng hay mạng trễ có thể chen giữa kiểm tra và ghi; cần **fencing token** tăng dần kiểm tra trong cùng transaction với lệnh ghi. Nếu được hỏi sâu: giải thích quorum đa số, vì sao cụm 3 hoặc 5 node, Raft bầu leader bằng term và phiếu.

**Bị trừ điểm:** `SET NX` trên Redis là xong; tin rằng TTL ngắn giải quyết được split brain; cụm 2 hoặc 4 node "cho dự phòng"; không biết consensus tốn một vòng mạng tới đa số cho mỗi lần ghi.
:::

## Key takeaways

- Consensus dựa trên quorum đa số: hai đa số luôn giao nhau nên không có hai quyết định mâu thuẫn; thiếu đa số thì ngừng thay vì sai.
- Raft bầu leader theo term với một phiếu mỗi node mỗi term; mục log commit khi đa số đã ghi bền, tốn một vòng mạng và fsync.
- Cụm 3 node chịu 1 lỗi, 5 node chịu 2; số chẵn không giúp gì; trải đều trên 3 AZ trong một region.
- Lease không đủ an toàn: GC dừng hay mạng trễ chen giữa kiểm tra và ghi. Fencing token kiểm tra ở nơi ghi mới chặn được leader cũ.
- Đừng tự viết consensus: dùng etcd, ZooKeeper, Kubernetes Lease hoặc row lease trên database, và ưu tiên việc idempotent hoặc chia shard.
