---
id: art-system-design-transactional-outbox
slug: system-design-transactional-outbox
title: "Transactional outbox chuyên sâu: relay không bỏ sót, thứ tự theo aggregate, CDC và inbox"
summary: "Relay outbox viết sai vẫn mất sự kiện: lỗi con trỏ id khi commit đảo thứ tự, giữ thứ tự theo aggregate với nhiều relay, Debezium và replication slot, inbox phía consumer, dọn bảng, vận hành."
topic: system-design
subtopic: "Nâng cao"
level: advanced
readTimeMin: 37
tags: [transactional-outbox, cdc, debezium, inbox, kafka, ordering]
updatedAt: 2026-11-28
relatedQuestions: [q-system-design-73, q-system-design-74]
relatedArticles: [system-design-saga-outbox, system-design-event-driven-microservices]
---

"Lưu đơn hàng rồi gửi sự kiện lên Kafka" là hai dòng code và một giao dịch phân tán: tiến trình chết giữa hai dòng là có đơn mà không có sự kiện, hoặc có sự kiện cho một đơn không tồn tại. Transactional outbox giải quyết bằng một ý tưởng đơn giản: ghi sự kiện vào một bảng **trong cùng transaction** với dữ liệu, rồi một tiến trình khác chuyển nó đi. Ý tưởng đúng, nhưng phần "chuyển đi" (relay) là nơi các hệ thống thật mất sự kiện, đảo thứ tự, gửi trùng hàng triệu lần, hoặc làm đầy ổ đĩa database. Bài [Saga và transactional outbox](system-design-saga-outbox) đã giới thiệu outbox với relay polling và Debezium; bài này đi sâu vào những chi tiết làm relay đúng và vận hành được.

## 1. Tổng quan: transactional outbox là gì và tại sao relay khó

Mục này trả lời: outbox giải quyết vấn đề gì, những bảo đảm nó cho và không cho, và vì sao phần relay cần thiết kế cẩn thận.

### 1.1 Vấn đề cần giải quyết

**ShopNow** đã dùng outbox cho sự kiện đơn hàng: order service ghi `OrderPlaced`, `OrderConfirmed`, `OrderCancelled` vào bảng `outbox` trong cùng transaction với thay đổi đơn hàng; một relay polling mỗi giây đọc các dòng mới và gửi lên Kafka. Sau vài tháng, bốn loại vấn đề:

- **Sự kiện biến mất.** Đối soát thấy khoảng 0,02% đơn hàng có trong database mà không có sự kiện `OrderPlaced` trên Kafka; service kho không bao giờ biết các đơn đó. Relay không báo lỗi gì. Relay đọc `WHERE id > :lastId` và lưu `lastId` lớn nhất đã gửi.
- **Sự kiện đảo thứ tự.** Đội tăng relay lên 4 instance để theo kịp đợt sale. Service thông báo nhận `OrderCancelled` trước `OrderPlaced` của cùng một đơn, và gửi email "đơn đã đặt" cho một đơn đã huỷ.
- **Gửi trùng hàng loạt.** Một lần Kafka chậm, relay gửi được nhưng không kịp đánh dấu đã gửi; sau khi khởi động lại, relay gửi lại 200.000 sự kiện. Service điểm thưởng cộng điểm hai lần cho hàng nghìn khách.
- **Database gần đầy ổ đĩa.** Sau khi chuyển sang Debezium (CDC), connector bị dừng ba ngày do một lỗi cấu hình. PostgreSQL giữ lại toàn bộ WAL chưa được connector đọc; ổ đĩa của primary tăng từ 40% lên 92%.

### 1.2 Transactional outbox là gì

**Transactional outbox** là mẫu thiết kế trong đó service, thay vì gửi message thẳng lên broker, **ghi message vào một bảng outbox trong cùng transaction cục bộ** với thay đổi dữ liệu nghiệp vụ. Một thành phần riêng, **relay** (hoặc **message relay**), đọc các message từ bảng (hoặc từ log thay đổi của database) và gửi lên broker.

Outbox cho hai bảo đảm:

1. **Nguyên tử giữa dữ liệu và sự kiện**: hoặc cả đơn hàng lẫn sự kiện cùng tồn tại (commit), hoặc không gì cả (rollback). Không còn "có đơn mà không có sự kiện".
2. **Giao ít nhất một lần** (at-least-once): mọi sự kiện đã commit **sẽ** được gửi, có thể nhiều hơn một lần.

Outbox **không** cho:

- **Giao đúng một lần**: relay có thể gửi trùng (gửi xong, chết trước khi đánh dấu). Consumer phải idempotent, thường bằng **inbox** (mục 3.6).
- **Gửi ngay lập tức**: có độ trễ của relay (polling hoặc CDC).
- **Thứ tự toàn cục**: chỉ có thể giữ thứ tự trong phạm vi một aggregate (một đơn hàng), và chỉ khi relay được thiết kế đúng (mục 3.3).

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới hộp thư đi trong một văn phòng. Nhân viên viết hợp đồng và **cùng lúc** đặt thư thông báo vào hộp thư đi trên bàn (outbox), trong cùng một lần cất hồ sơ: hồ sơ vào tủ thì thư vào hộp, hồ sơ bị huỷ thì thư cũng bị huỷ. Người đưa thư (relay) đi qua định kỳ, lấy thư trong hộp và gửi đi, rồi đánh dấu "đã gửi". Người nhận có sổ ghi số thư đã nhận (inbox) để bỏ qua thư trùng.

Phép so sánh đúng ở chỗ "cất hồ sơ và đặt thư là một việc" và "đưa thư là việc của người khác". Nó cũng gợi ra các lỗi của relay: người đưa thư chỉ nhớ "đã lấy tới thư số 52" sẽ bỏ sót thư số 51 nếu thư 51 được đặt vào hộp **muộn hơn** thư 52 (mục 3.2); hai người đưa thư cùng lúc có thể giao thư của cùng một khách lộn thứ tự (mục 3.3).

**Vị trí trong hệ thống.**

```text
 Order service                                    Kafka                 Consumer (inventory)
 ┌─────────────────────────────────────┐                               ┌───────────────────────┐
 │ BEGIN                               │                               │ BEGIN                 │
 │  UPDATE orders ...                  │   relay (polling) hoặc        │  INSERT inbox(msg_id) │
 │  INSERT outbox(event) ──────────────┼──CDC (Debezium đọc WAL)──────▶│  (trùng → bỏ qua)     │
 │ COMMIT                              │   key = aggregate_id          │  áp dụng thay đổi     │
 └─────────────────────────────────────┘                               │ COMMIT                │
                                                                       └───────────────────────┘
```

### 1.3 Dùng để làm gì

- **Phát sự kiện nghiệp vụ** sau mỗi thay đổi trạng thái: đơn hàng, thanh toán, tồn kho.
- **Gửi lệnh trong saga orchestration**: orchestrator ghi lệnh vào outbox cùng với cập nhật trạng thái saga (bài [Saga chuyên sâu](system-design-saga-deep-dive)).
- **Đồng bộ kho dẫn xuất**: search index, cache, data warehouse cập nhật theo sự kiện.
- **Gửi webhook, email, thông báo** một cách chắc chắn: ghi yêu cầu gửi vào outbox, worker gửi đi.
- **Tích hợp với hệ thống ngoài**: mọi tác động ra ngoài cần "đã quyết định trong DB thì chắc chắn sẽ làm".

### 1.4 Vì sao chọn outbox (và khi nào không)

| Cách | Nguyên tử dữ liệu + sự kiện | Độ trễ | Phức tạp | Hợp khi |
|---|---|---|---|---|
| Ghi DB rồi gửi broker trong code | **Không** | Thấp nhất | Thấp | Không nên dùng cho sự kiện quan trọng |
| Gửi broker rồi ghi DB | **Không** (sự kiện cho dữ liệu không tồn tại) | Thấp | Thấp | Không nên dùng |
| 2PC giữa DB và broker (XA) | Có | Cao | Cao; hầu hết broker hiện đại không hỗ trợ XA | Hệ thống JMS cũ có XA |
| **Outbox + relay polling** | Có | Bằng chu kỳ polling | Trung bình | Lưu lượng vừa, không muốn thêm hạ tầng CDC |
| **Outbox + CDC** (Debezium) | Có | Thấp (trăm mili giây) | Cao (Kafka Connect, replication slot) | Lưu lượng lớn, nhiều bảng, đã có Kafka Connect |
| Event sourcing (sự kiện là nguồn sự thật) | Có (chỉ có một nơi ghi) | Thấp | Rất cao | Domain thực sự cần lịch sử sự kiện |

**Khi nào không cần outbox:**

- **Sự kiện chỉ để thống kê, chấp nhận mất hiếm hoi**: gửi thẳng (best effort) đơn giản hơn.
- **Service không có database cục bộ** (chỉ xử lý message rồi gửi tiếp): dùng Kafka transactions (đọc-xử lý-ghi trong một transaction của Kafka) thay vì outbox.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Saga và transactional outbox](system-design-saga-outbox) (outbox, relay polling, Debezium ở mức giới thiệu), [Idempotency](system-design-idempotency).

- **Mục 2**: thuật ngữ và mô hình tư duy "commit order khác insert order".
- **Mục 3**: vì sao con trỏ id bỏ sót sự kiện, chọn dòng chưa gửi bằng `SKIP LOCKED`, giữ thứ tự theo aggregate khi có nhiều relay, gửi lên Kafka không mất và ít trùng, CDC đọc WAL theo thứ tự commit và rủi ro replication slot, inbox phía consumer.
- **Mục 4**: bảng outbox cho ShopNow, relay polling đúng, chia shard relay giữ thứ tự, cấu hình producer Kafka, Debezium outbox event router, consumer có inbox, dọn bảng bằng partition.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: metric, cảnh báo, giới hạn WAL, runbook.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn viết được relay không bỏ sót và không đảo thứ tự sự kiện của cùng một aggregate, vận hành được CDC mà không làm đầy ổ đĩa database, và giải thích được vì sao consumer vẫn phải chịu trùng lặp.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy quan trọng nhất của relay.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Outbox table** | Bảng lưu sự kiện chờ gửi, ghi cùng transaction với dữ liệu | `outbox(id, aggregate_id, type, payload, ...)` |
| **Relay** | Tiến trình đọc outbox và gửi lên broker | Polling relay, Debezium |
| **Aggregate** | Đơn vị nhất quán nghiệp vụ mà sự kiện thuộc về | Một đơn hàng |
| **Polling relay** | Relay truy vấn bảng định kỳ | `SELECT ... WHERE sent_at IS NULL` |
| **CDC** | Đọc log thay đổi của database (WAL) và phát thành sự kiện | Debezium PostgreSQL connector |
| **Replication slot** | Cơ chế của PostgreSQL giữ WAL cho tới khi consumer logical replication đọc xong | `debezium_slot` |
| **LSN** | Log sequence number: vị trí trong WAL, tăng theo thứ tự commit | `0/1A2B3C4D` |
| **Inbox** | Bảng ở consumer lưu id message đã xử lý | `inbox(message_id PRIMARY KEY)` |
| **Commit order** | Thứ tự các transaction commit, khác với thứ tự cấp id | id 1 commit sau id 2 |
| **Idempotent producer** | Tính năng Kafka loại trùng khi producer gửi lại do lỗi mạng | `enable.idempotence=true` |

**Mô hình tư duy: thứ tự cấp id không phải thứ tự commit.**

```text
 Thời gian ─────────────────────────────────────────────────────────────▶
 T1: BEGIN ── INSERT outbox → id = 1 ──────(đang làm việc khác)────────── COMMIT
 T2:          BEGIN ── INSERT outbox → id = 2 ── COMMIT
 Relay:                                           đọc thấy: {2}  ← id 1 chưa commit, chưa thấy
                                                                 relay ghi nhớ "đã tới id 2"
                                                                          T1 commit: id 1 xuất hiện
 Relay (lần sau): WHERE id > 2  → không bao giờ thấy id 1

 → Sequence/identity cấp id lúc INSERT, không lúc COMMIT. Mọi relay dựa trên "id lớn nhất đã thấy"
   đều có thể bỏ sót. CDC đọc WAL theo thứ tự COMMIT nên không gặp vấn đề này.
```

Đây là nguyên nhân của 0,02% sự kiện biến mất ở ShopNow, và là lỗi phổ biến nhất của relay polling tự viết.

## 3. Cơ chế hoạt động

Mục này đi qua sáu cơ chế: lỗi con trỏ id, chọn dòng chưa gửi đúng cách, thứ tự theo aggregate với nhiều relay, gửi lên Kafka, CDC và replication slot, và inbox phía consumer.

### 3.1 Toàn bộ đường đi của một sự kiện

Sơ đồ dưới đây theo sự kiện `OrderPlaced` của đơn 5001 từ lúc ghi tới lúc inventory xử lý, với relay polling đúng cách.

```flow
title: Đường đi của một sự kiện qua outbox, relay và inbox
actors: Order service, PostgreSQL (orders + outbox), Relay, Inventory consumer
Order service -> PostgreSQL (orders + outbox): BEGIN; UPDATE orders 5001; INSERT outbox(OrderPlaced, agg 5001); COMMIT | Một transaction: không thể có cái này mà thiếu cái kia.
Relay -> PostgreSQL (orders + outbox): SELECT ... WHERE sent_at IS NULL ORDER BY id LIMIT 500 FOR UPDATE SKIP LOCKED | Chọn theo trạng thái, không theo con trỏ id.
Relay -> Relay: gửi lên Kafka, key = 5001, header message_id | Cùng key = cùng partition = giữ thứ tự của đơn.
Relay -> PostgreSQL (orders + outbox): UPDATE outbox SET sent_at = now() WHERE id IN (...); COMMIT | Chỉ sau khi Kafka xác nhận (acks=all).
note: Relay chết sau khi gửi, trước khi đánh dấu: lần sau gửi lại, consumer nhận trùng
Inventory consumer -> Inventory consumer: BEGIN; INSERT inbox(message_id) | Trùng khoá: đã xử lý, bỏ qua.
Inventory consumer -> Inventory consumer: giữ hàng cho đơn 5001; COMMIT; commit offset Kafka
```

Ba nơi cần đúng: **cách relay chọn dòng** (mục 3.2), **cách relay gửi và đánh dấu** (mục 3.4), và **cách consumer chịu trùng** (mục 3.6). Thiếu một trong ba là mất, đảo thứ tự, hoặc xử lý lặp.

### 3.2 Vì sao con trỏ id bỏ sót sự kiện, và cách chọn dòng đúng

Relay cũ của ShopNow làm như sau:

1. Đọc `lastId` đã lưu.
2. `SELECT * FROM outbox WHERE id > :lastId ORDER BY id LIMIT 500`.
3. Gửi các dòng đọc được, lưu `lastId` = id lớn nhất trong lô.

Bước 2 chỉ thấy các dòng **đã commit** tại thời điểm truy vấn. Id được cấp từ sequence lúc `INSERT`, không phải lúc commit. Nếu transaction T1 lấy id 1 nhưng commit chậm (đang làm việc khác, chờ khoá, GC dừng), còn T2 lấy id 2 và commit ngay, relay có thể thấy id 2 trước, đẩy `lastId` lên 2, và **không bao giờ** đọc lại id 1.

Sơ đồ dưới đây theo đúng chuỗi thời gian đó.

```flow
title: Con trỏ id bỏ sót sự kiện khi transaction commit không theo thứ tự id
actors: Transaction T1, Transaction T2, Bảng outbox, Relay
Transaction T1 -> Bảng outbox: INSERT, nhận id 1 (chưa commit) | T1 còn làm việc khác: chờ khoá, gọi hàm chậm.
Transaction T2 -> Bảng outbox: INSERT, nhận id 2, COMMIT | Id cấp lúc INSERT, không theo thứ tự commit.
Relay -> Bảng outbox: SELECT ... WHERE id > 0
Bảng outbox --> Relay: chỉ thấy id 2 | Dòng id 1 chưa commit nên chưa nhìn thấy.
Relay -> Relay: gửi id 2, lưu lastId = 2
Transaction T1 -> Bảng outbox: COMMIT | Dòng id 1 giờ mới hiện ra.
Relay -> Bảng outbox: SELECT ... WHERE id > 2
Bảng outbox --> Relay: rỗng | Id 1 nằm dưới con trỏ: bị bỏ sót vĩnh viễn.
note: Sửa: chọn theo trạng thái WHERE sent_at IS NULL, hoặc đọc WAL theo thứ tự commit
```

Đã tái hiện trên PostgreSQL 16: T1 chèn dòng nhận id 1 rồi giữ transaction 3 giây; T2 chèn dòng nhận id 2 và commit ngay; truy vấn `id > 0` lúc đó chỉ trả `2`; sau khi T1 commit, truy vấn `id > 2` trả rỗng, trong khi bảng có cả hai dòng. Sự kiện id 1 bị bỏ sót vĩnh viễn.

Ba cách sửa:

| Cách | Ý tưởng | Đánh đổi |
|---|---|---|
| **Chọn theo trạng thái** | `WHERE sent_at IS NULL`, đánh dấu sau khi gửi (hoặc xoá dòng) | Cần index partial; mỗi dòng hai lần ghi (insert, update/delete) |
| Con trỏ có khoảng an toàn | `WHERE id > :lastId AND created_at < now() - 5s` | Vẫn bỏ sót transaction dài hơn 5 giây; chỉ giảm xác suất |
| Thứ tự commit (CDC) | Đọc WAL, thứ tự theo LSN | Hạ tầng CDC (mục 3.5) |

Cách thứ nhất là mặc định cho polling relay. Với nhiều relay chạy song song, thêm `FOR UPDATE SKIP LOCKED` để mỗi relay nhận một phần khác nhau mà không chờ nhau (cùng cơ chế với hàng đợi job). Một partial index `CREATE INDEX ON outbox (id) WHERE sent_at IS NULL` giữ truy vấn nhanh dù bảng có hàng triệu dòng đã gửi.

**Hệ quả thực tế:** không bao giờ dùng "id lớn nhất đã thấy" làm con trỏ cho dữ liệu do nhiều transaction đồng thời ghi; chọn theo trạng thái hoặc dùng thứ tự commit của WAL.

### 3.3 Giữ thứ tự theo aggregate khi có nhiều relay

Consumer thường cần sự kiện của **cùng một aggregate** theo đúng thứ tự (`OrderPlaced` trước `OrderCancelled`); thứ tự giữa các aggregate khác nhau không quan trọng. Ba điều kiện cùng phải đúng:

1. **Thứ tự ghi vào outbox đúng với thứ tự nghiệp vụ.** Hai transaction cùng sửa đơn 5001 phải được tuần tự hoá: transaction nào cũng `UPDATE orders WHERE id = 5001` (khoá dòng) **trước** khi `INSERT outbox`. Transaction sau phải chờ transaction trước commit mới lấy được khoá, nên dòng outbox của nó có id lớn hơn **và** commit sau. Nếu `INSERT outbox` xảy ra trước khi khoá aggregate, thứ tự id có thể không khớp thứ tự nghiệp vụ.
2. **Relay gửi sự kiện của cùng aggregate theo thứ tự id, không song song.** Bốn relay dùng `SKIP LOCKED` có thể nhận hai dòng của đơn 5001 ở hai relay khác nhau, và relay nhận dòng sau gửi trước. Đây là sự cố đảo thứ tự của ShopNow.
3. **Broker giữ thứ tự trong cùng khoá**: Kafka giữ thứ tự trong một partition; dùng `aggregate_id` làm key để mọi sự kiện của một đơn vào cùng partition.

Cách thoả điều kiện 2 với nhiều relay:

- **Chia shard relay theo aggregate**: relay thứ i chỉ xử lý các dòng có `hash(aggregate_id) % N = i`. Mỗi aggregate luôn thuộc một relay, và relay đó gửi theo thứ tự id. Thêm cột `shard` tính sẵn lúc insert để truy vấn dùng được index.
- **Bỏ qua aggregate đang được xử lý**: relay chọn dòng cũ nhất của mỗi aggregate chưa bị relay khác giữ (phức tạp hơn, dùng khi số relay thay đổi động).

Với Kafka producer, thứ tự trong một partition còn phụ thuộc cấu hình: producer idempotent (mặc định từ Kafka 3.0) giữ thứ tự kể cả khi gửi lại với tối đa 5 request đang bay mỗi kết nối (`max.in.flight.requests.per.connection ≤ 5`).

**Hệ quả thực tế:** "nhiều relay để nhanh hơn" phải đi kèm phân chia theo aggregate; số relay tối đa có ý nghĩa bị giới hạn bởi số shard, giống như số consumer bị giới hạn bởi số partition.

### 3.4 Gửi lên Kafka: không mất, ít trùng

Relay lấy một lô dòng và phải gửi chúng sao cho không mất dòng nào. Các bước:

1. Trong transaction của relay, chọn và khoá lô dòng chưa gửi (mục 3.2).
2. Gửi từng dòng lên Kafka (bất đồng bộ), key = `aggregate_id`, header `message_id` = id của dòng (hoặc một UUID lưu sẵn), header trace context.
3. **Chờ mọi lần gửi được xác nhận** với `acks=all` (mọi bản sao đồng bộ đã ghi).
4. Đánh dấu `sent_at = now()` cho cả lô, commit transaction của relay.
5. Nếu một lần gửi thất bại: rollback (không đánh dấu dòng nào), lô được chọn lại ở lần sau.

Trùng lặp xảy ra khi bước 3 thành công nhưng bước 4 không (relay chết, database chậm, mất kết nối): lô được gửi lại. Đó là sự cố 200.000 sự kiện trùng của ShopNow, khi lô quá lớn và đánh dấu bị timeout. Giảm thiểu:

- **Lô vừa phải** (vài trăm dòng): mỗi lần lỗi chỉ gửi lại một lô nhỏ.
- **Transaction của relay ngắn**: không giữ khoá dòng trong lúc Kafka chậm quá lâu; đặt timeout gửi.
- **Producer idempotent** (`enable.idempotence=true`) loại trùng do **producer tự gửi lại** trong một phiên; nó **không** loại trùng khi relay khởi động lại và gửi lô cũ lần nữa (phiên producer mới).

Kafka transactions có thể làm cho "gửi lên Kafka" nguyên tử, nhưng không thể gộp với transaction của PostgreSQL; nên trùng lặp ở ranh giới database–broker là không tránh được với polling relay. Consumer phải idempotent (mục 3.6).

**Hệ quả thực tế:** relay đúng cho at-least-once; mục tiêu thực tế là trùng **hiếm và nhỏ**, còn chịu trùng là việc của consumer.

### 3.5 CDC: đọc WAL theo thứ tự commit

**Debezium** (PostgreSQL connector) đọc thay đổi qua **logical replication**:

1. PostgreSQL cấu hình `wal_level = logical`; connector tạo một **replication slot** và một publication cho bảng outbox.
2. Mỗi transaction commit ghi các thay đổi vào WAL; plugin `pgoutput` giải mã thành sự kiện theo **thứ tự commit** (LSN tăng dần).
3. Connector đọc sự kiện `INSERT` vào `outbox`, áp dụng **Outbox Event Router** (một SMT của Debezium) để biến mỗi dòng thành một message: topic theo loại aggregate, key = `aggregateid`, value = `payload`.
4. Connector ghi message lên Kafka, rồi xác nhận LSN đã xử lý với PostgreSQL (qua offset lưu trong Kafka Connect và vị trí `confirmed_flush_lsn` của slot).
5. PostgreSQL giữ WAL từ vị trí `confirmed_flush_lsn` của slot trở đi; WAL cũ hơn được giải phóng.

Vì đọc theo thứ tự commit, CDC **không** gặp lỗi bỏ sót ở mục 3.2, và thứ tự theo aggregate được giữ nếu điều kiện 1 ở mục 3.3 đúng. Độ trễ thường từ vài chục tới vài trăm mili giây. Dòng outbox có thể được **xoá ngay** sau khi chèn (trong cùng transaction hoặc bằng job), vì CDC đọc từ WAL chứ không đọc bảng: bảng không phình.

Rủi ro lớn nhất là **replication slot**: khi connector dừng (lỗi, cấu hình sai, Kafka Connect hỏng), slot **vẫn giữ** WAL kể từ vị trí cuối đã xác nhận. WAL tích luỹ không giới hạn, và ổ đĩa của primary đầy: đó là sự cố 92% ổ đĩa của ShopNow. PostgreSQL 13+ có `max_slot_wal_keep_size` để giới hạn lượng WAL một slot được giữ; vượt giới hạn, slot bị vô hiệu hoá (connector phải chụp lại dữ liệu từ đầu), nhưng database không chết.

CDC vẫn là at-least-once: connector có thể gửi lại một đoạn sự kiện sau khi khởi động lại (offset chưa kịp lưu). Consumer vẫn phải idempotent.

**Hệ quả thực tế:** CDC đúng thứ tự và độ trễ thấp hơn polling, đổi lại là một hệ thống phải vận hành với một rủi ro chết người (slot giữ WAL) cần cảnh báo và giới hạn ngay từ ngày đầu.

### 3.6 Inbox phía consumer

Cả polling lẫn CDC đều có thể giao trùng; broker cũng có thể giao lại khi consumer chết trước khi commit offset. Consumer chịu trùng bằng **inbox**:

1. Mỗi message có một `message_id` ổn định (id của dòng outbox, hoặc UUID sinh lúc ghi outbox), mang trong header.
2. Consumer mở transaction cục bộ, `INSERT INTO inbox(message_id, ...)`.
3. Vi phạm khoá chính: message đã xử lý; rollback (hoặc bỏ qua) và commit offset.
4. Chèn thành công: áp dụng thay đổi nghiệp vụ **trong cùng transaction**, commit.
5. Commit offset Kafka **sau** khi transaction commit.

Bước 4 trong cùng transaction với bước 2 là điều kiện then chốt: nếu ghi inbox và áp dụng thay đổi ở hai transaction riêng, consumer chết giữa hai bước sẽ làm mất thay đổi (inbox nói đã xử lý) hoặc xử lý lặp.

Khi thay đổi nghiệp vụ vốn idempotent (đặt giá trị tuyệt đối, upsert theo khoá tự nhiên kèm phiên bản), không cần bảng inbox riêng: ví dụ "cập nhật trạng thái đơn trong read model nếu `version` mới hơn". Inbox cần thiết với thao tác cộng dồn (cộng điểm, trừ tồn kho), chính là thao tác bị nhân đôi trong sự cố của ShopNow.

**Hệ quả thực tế:** outbox ở phía gửi và inbox (hoặc thao tác idempotent) ở phía nhận là một cặp; thiếu một nửa thì "chắc chắn gửi" trở thành "chắc chắn xử lý ít nhất một lần, có thể nhiều lần".

## 4. Sử dụng trong thực tế

Mục này sửa bốn vấn đề của ShopNow ở mục 1.1. Code dùng Java 21, Spring Boot 3.x, `JdbcClient`, Spring for Apache Kafka, PostgreSQL 16; lỗi con trỏ id đã tái hiện trên PostgreSQL 16.

### 4.1 Bảng outbox và ghi sự kiện

Bối cảnh: thiết kế lại bảng để hỗ trợ chọn theo trạng thái, chia shard và dọn dẹp.

```sql
CREATE TABLE outbox (
    id              bigserial    NOT NULL,
    message_id      uuid         NOT NULL,                 -- ổn định, đi theo message tới consumer
    aggregate_type  varchar(50)  NOT NULL,                 -- 'order'
    aggregate_id    varchar(50)  NOT NULL,                 -- '5001'
    shard           smallint     NOT NULL,                 -- hash(aggregate_id) % 16
    type            varchar(100) NOT NULL,                 -- 'OrderPlaced'
    payload         jsonb        NOT NULL,
    headers         jsonb        NOT NULL DEFAULT '{}',    -- trace context, schema version
    created_at      timestamptz  NOT NULL DEFAULT now(),
    sent_at         timestamptz,
    PRIMARY KEY (id, created_at)
) PARTITION BY RANGE (created_at);                          -- dọn bằng cách bỏ partition cũ (mục 4.6)

CREATE INDEX ON outbox (shard, id) WHERE sent_at IS NULL;   -- chỉ gồm dòng chưa gửi
```

Ghi sự kiện cùng transaction, **sau** khi đã khoá aggregate (điều kiện 1 ở mục 3.3):

```java
import java.util.UUID;

@Component
class Outbox {
    private static final int SHARDS = 16;
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    void append(String aggregateType, String aggregateId, String type, Object payload) {
        int shard = Math.floorMod(aggregateId.hashCode(), SHARDS);
        jdbc.sql("""
                insert into outbox(message_id, aggregate_type, aggregate_id, shard, type, payload, headers)
                values (:mid, :at, :aid, :shard, :type, cast(:payload as jsonb), cast(:headers as jsonb))
                """)
            .param("mid", UUID.randomUUID()).param("at", aggregateType).param("aid", aggregateId)
            .param("shard", shard).param("type", type).param("payload", write(payload))
            .param("headers", write(currentTraceHeaders())).update();
    }
}

@Transactional
public void cancel(long orderId, String reason) {
    Order o = orders.findByIdForUpdate(orderId);            // SELECT ... FOR UPDATE: khoá aggregate trước
    o.cancel(reason);
    outbox.append("order", String.valueOf(orderId), "OrderCancelled", new OrderCancelled(orderId, reason));
}
```

`String.hashCode()` ổn định giữa các tiến trình Java (đặc tả cố định công thức), nên mọi instance tính cùng shard cho cùng aggregate. Nếu nhiều ngôn ngữ cùng ghi outbox, dùng một hàm băm được định nghĩa rõ (ví dụ CRC32 trên UTF-8).

### 4.2 Relay polling đúng: theo trạng thái, theo shard

Bối cảnh: sửa sự cố bỏ sót (con trỏ id) và đảo thứ tự (4 relay). Mỗi instance relay được gán một tập shard; trong một shard, gửi tuần tự theo id.

```java
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.annotation.Transactional;

class OutboxRelay {
    private final JdbcClient jdbc;
    private final KafkaTemplate<String, String> kafka;

    record Row(long id, java.time.OffsetDateTime createdAt, String messageId, String aggregateType,
               String aggregateId, String type, String payload, String headers) {}

    @Transactional                                                    // một lô = một transaction ngắn
    int relayOnce(int shard) throws Exception {
        List<Row> rows = jdbc.sql("""
                select id, created_at, message_id::text, aggregate_type, aggregate_id, type, payload::text, headers::text
                from outbox
                where shard = :shard and sent_at is null
                order by id
                limit 200
                for update skip locked
                """).param("shard", shard).query(Row.class).list();
        if (rows.isEmpty()) return 0;

        List<CompletableFuture<?>> acks = rows.stream().map(r -> {
            var rec = new ProducerRecord<>(r.aggregateType() + "-events", r.aggregateId(), r.payload());
            rec.headers().add("message_id", r.messageId().getBytes());
            rec.headers().add("event_type", r.type().getBytes());
            return kafka.send(rec);                                   // bất đồng bộ, giữ thứ tự trong partition
        }).toList();
        CompletableFuture.allOf(acks.toArray(CompletableFuture[]::new)).get(10, TimeUnit.SECONDS);  // chờ acks=all

        jdbc.sql("update outbox set sent_at = now() where id = any(:ids)")
            .param("ids", rows.stream().map(Row::id).toArray(Long[]::new)).update();
        return rows.size();
    }
}
```

Các quyết định:

- **`sent_at is null` + `order by id`**: dòng có id nhỏ commit muộn vẫn được chọn ở lần sau, vì điều kiện là trạng thái chứ không phải con trỏ. Sự kiện không bao giờ bị bỏ sót.
- **Một shard chỉ do một relay xử lý tại một thời điểm**: gán shard tĩnh theo instance (relay i nhận shard i, i+4, i+8...), hoặc dùng `pg_try_advisory_lock(shard)` để relay lấy quyền xử lý một shard. Trong shard, `SKIP LOCKED` chỉ là lớp bảo vệ thêm; thứ tự đến từ việc một shard một relay.
- **Lô 200 dòng, chờ ack tối đa 10 giây**: Kafka chậm thì transaction rollback, khoá được nhả, lô được thử lại; số sự kiện gửi lại khi lỗi tối đa 200.
- **Topic theo loại aggregate, key = aggregate id**: mọi sự kiện của đơn 5001 vào cùng partition của `order-events`.

Một chi tiết về thứ tự: nếu một dòng trong lô thất bại khi gửi (ví dụ message quá lớn), cả lô rollback và **chặn** shard đó. Đó là hành vi đúng cho thứ tự (không gửi sự kiện sau khi sự kiện trước chưa gửi được), nhưng cần cảnh báo khi một shard không tiến triển (mục 7), và một quy trình chuyển dòng hỏng sang bảng lỗi.

Vòng chạy: mỗi relay lặp `relayOnce` cho các shard của mình; khi lô đầy (200 dòng) thì chạy tiếp ngay, khi rỗng thì nghỉ 200–500 ms. PostgreSQL `LISTEN/NOTIFY` có thể đánh thức relay ngay khi có dòng mới để giảm độ trễ.

### 4.3 Cấu hình producer Kafka cho relay

Bối cảnh: bảo đảm không mất sau khi Kafka xác nhận và giữ thứ tự khi producer tự gửi lại.

```yaml
spring:
  kafka:
    producer:
      acks: all                                  # mọi bản sao đồng bộ đã ghi
      properties:
        enable.idempotence: true                 # mặc định từ Kafka 3.0; ghi rõ để không ai tắt
        max.in.flight.requests.per.connection: 5 # ≤ 5 để idempotence giữ thứ tự
        delivery.timeout.ms: 30000
        linger.ms: 5                             # gom lô nhỏ, giảm số request
        compression.type: lz4
```

Topic cần `min.insync.replicas=2` với `replication.factor=3`, để `acks=all` thật sự nghĩa là "ít nhất hai bản sao đã ghi". Producer idempotent bảo đảm khi producer **tự** gửi lại (do timeout mạng), broker không ghi trùng và thứ tự không đổi; nó không chống trùng khi relay gửi lại cả lô sau khi khởi động lại (mục 3.4). Chủ đề Kafka có bài chi tiết về các bảo đảm giao nhận của producer.

### 4.4 Debezium với Outbox Event Router

Bối cảnh: khi lưu lượng sự kiện tăng lên hàng nghìn mỗi giây, ShopNow chuyển sang CDC để giảm độ trễ và tải polling. Bảng outbox dùng tên cột mặc định của router.

```sql
-- Bảng cho CDC: cột theo quy ước mặc định của Debezium Outbox Event Router
CREATE TABLE outbox_cdc (
    id             uuid PRIMARY KEY,
    aggregatetype  varchar(50) NOT NULL,
    aggregateid    varchar(50) NOT NULL,
    type           varchar(100) NOT NULL,
    payload        jsonb NOT NULL
);
```

```json
{
  "name": "order-outbox-connector",
  "config": {
    "connector.class": "io.debezium.connector.postgresql.PostgresConnector",
    "plugin.name": "pgoutput",
    "database.hostname": "pg-order-primary",
    "database.port": "5432",
    "database.user": "debezium",
    "database.dbname": "orders",
    "topic.prefix": "orders",
    "slot.name": "order_outbox_slot",
    "publication.name": "order_outbox_pub",
    "table.include.list": "public.outbox_cdc",
    "tombstones.on.delete": "false",
    "transforms": "outbox",
    "transforms.outbox.type": "io.debezium.transforms.outbox.EventRouter",
    "transforms.outbox.route.by.field": "aggregatetype",
    "transforms.outbox.route.topic.replacement": "${routedByValue}-events",
    "transforms.outbox.table.expand.json.payload": "true"
  }
}
```

Router đọc các dòng `INSERT` của `outbox_cdc`, tạo message trên topic `order-events` (theo `aggregatetype`), key = `aggregateid`, value = `payload`, và đưa `id` vào header làm định danh message. Với CDC, ứng dụng có thể **xoá** dòng outbox ngay trong cùng transaction sau khi chèn (`INSERT` rồi `DELETE`): WAL vẫn chứa lệnh `INSERT`, connector vẫn thấy, còn bảng luôn gần như rỗng. Nhờ `tombstones.on.delete=false`, lệnh `DELETE` không sinh message.

Cấu hình PostgreSQL đi kèm:

```text
wal_level = logical
max_replication_slots = 10
max_wal_senders = 10
max_slot_wal_keep_size = 50GB      # PostgreSQL 13+: slot không được giữ WAL quá 50 GB
```

`max_slot_wal_keep_size` là bài học trực tiếp từ sự cố ổ đĩa 92%: vượt ngưỡng, slot bị vô hiệu hoá, connector phải chụp lại (snapshot) dữ liệu, nhưng primary không đầy ổ đĩa. Đặt giá trị theo dung lượng trống thực tế và tốc độ sinh WAL, kèm cảnh báo trước khi chạm ngưỡng (mục 7).

### 4.5 Consumer có inbox

Bối cảnh: sửa sự cố cộng điểm hai lần. Service loyalty xử lý `OrderConfirmed` với inbox trong cùng transaction.

```java
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class LoyaltyConsumer {
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    @KafkaListener(topics = "order-events", groupId = "loyalty")
    void on(ConsumerRecord<String, String> rec, Acknowledgment ack) {
        String messageId = header(rec, "message_id");
        if (!"OrderConfirmed".equals(header(rec, "event_type"))) { ack.acknowledge(); return; }
        OrderConfirmed e = read(rec.value());

        tx.executeWithoutResult(status -> {
            int inserted = jdbc.sql("""
                    insert into inbox(message_id, consumer, received_at)
                    values (cast(:id as uuid), 'loyalty', now())
                    on conflict do nothing
                    """).param("id", messageId).update();
            if (inserted == 0) return;                               // đã xử lý: không cộng lại
            jdbc.sql("update loyalty_accounts set points = points + :p where customer_id = :c")
                .param("p", e.totalVnd() / 10_000).param("c", e.customerId()).update();
        });
        ack.acknowledge();                                           // commit offset SAU khi transaction commit
    }
}
```

`ON CONFLICT DO NOTHING` trả 0 dòng khi `message_id` đã có, nên trùng lặp được nhận ra mà không có lỗi SQL. Không dùng cách bắt `DuplicateKeyException` rồi tiếp tục trong cùng transaction: trên PostgreSQL, một câu lệnh lỗi làm hỏng cả transaction hiện tại, mọi câu lệnh sau đó đều bị từ chối. `ack.acknowledge()` với chế độ ack thủ công (`spring.kafka.listener.ack-mode=manual`) chỉ commit offset khi thay đổi đã bền; consumer chết trước đó thì message được giao lại và inbox loại trùng.

Inbox được dọn theo tuổi, giữ lâu hơn khoảng thời gian một message có thể bị giao lại (retention của topic cộng biên an toàn).

### 4.6 Dọn bảng outbox bằng partition

Bối cảnh: bảng outbox của ShopNow nhận 3 triệu dòng mỗi ngày. `DELETE` hàng triệu dòng đã gửi làm bảng và index phình, `VACUUM` vất vả.

Với bảng partition theo ngày (mục 4.1), dọn dẹp là bỏ cả partition cũ:

```sql
-- Tạo trước partition cho các ngày tới (job hằng ngày, hoặc extension pg_partman)
CREATE TABLE outbox_2026_11_29 PARTITION OF outbox
    FOR VALUES FROM ('2026-11-29') TO ('2026-11-30');

-- Bỏ partition cũ sau khi chắc chắn mọi dòng đã gửi
SELECT count(*) FROM outbox_2026_11_21 WHERE sent_at IS NULL;   -- phải là 0
DROP TABLE outbox_2026_11_21;                                    -- tức thì, không VACUUM
```

Chỉ bỏ partition khi không còn dòng chưa gửi (dòng kẹt do lỗi phải được xử lý trước). Giữ vài ngày dữ liệu đã gửi giúp điều tra sự cố ("sự kiện của đơn 5001 đã được gửi lúc nào"). Với CDC và xoá ngay sau chèn, không cần bước này.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều làm outbox, công cụ để "không bao giờ mất sự kiện", tự nó mất, đảo thứ tự hoặc nhân đôi sự kiện.

### 5.1 Relay dùng con trỏ id

- **Triệu chứng:** một tỉ lệ rất nhỏ sự kiện không bao giờ được gửi; không có lỗi; tỉ lệ tăng khi tải cao (nhiều transaction đồng thời, transaction dài).
- **Nguyên nhân:** id được cấp lúc insert, transaction commit không theo thứ tự id; relay đẩy con trỏ qua id chưa commit (mục 3.2, đã tái hiện).
- **Cách phát hiện:** đối soát: dòng outbox có `sent_at is null` cũ hơn vài phút; hoặc so số sự kiện trên Kafka với số dòng outbox theo ngày.
- **Cách sửa:** chọn theo trạng thái (`sent_at is null`) với `SKIP LOCKED`; hoặc CDC đọc theo thứ tự commit.

### 5.2 Nhiều relay đảo thứ tự sự kiện của cùng aggregate

- **Triệu chứng:** consumer nhận `OrderCancelled` trước `OrderPlaced`, `PaymentRefunded` trước `PaymentCaptured`.
- **Nguyên nhân:** nhiều relay cùng nhận dòng của một aggregate; hoặc key Kafka không phải aggregate id; hoặc ghi outbox trước khi khoá aggregate (mục 3.3).
- **Cách phát hiện:** consumer kiểm tra phiên bản/sequence trong sự kiện và đếm lần nhận sự kiện "cũ hơn" trạng thái hiện tại.
- **Cách sửa:** một shard một relay; key = aggregate id; khoá aggregate trước khi ghi outbox; consumer vẫn nên bỏ qua sự kiện có phiên bản cũ hơn.

### 5.3 Consumer không chịu trùng

- **Triệu chứng:** điểm, tiền, tồn kho bị cộng/trừ hai lần sau mỗi lần relay hoặc consumer khởi động lại.
- **Nguyên nhân:** thao tác cộng dồn không có inbox; hoặc ghi inbox và áp dụng thay đổi ở hai transaction (mục 3.6).
- **Cách phát hiện:** đếm `message_id` được xử lý hơn một lần (log); đối soát số dư.
- **Cách sửa:** inbox trong cùng transaction với thay đổi; commit offset sau commit transaction; hoặc thao tác idempotent theo phiên bản.

### 5.4 Replication slot giữ WAL làm đầy ổ đĩa

- **Triệu chứng:** dung lượng ổ đĩa của primary tăng đều khi connector CDC dừng; có thể làm database ngừng nhận ghi.
- **Nguyên nhân:** slot không được tiêu thụ vẫn giữ toàn bộ WAL từ vị trí cuối đã xác nhận (mục 3.5).
- **Cách phát hiện:** `select slot_name, active, pg_size_pretty(pg_wal_lsn_diff(pg_current_wal_lsn(), restart_lsn)) from pg_replication_slots`; cảnh báo theo kích thước WAL bị giữ.
- **Cách sửa:** `max_slot_wal_keep_size`; cảnh báo sớm; xoá slot không còn dùng (`pg_drop_replication_slot`); khôi phục connector và chụp lại dữ liệu nếu slot bị vô hiệu.

:::pitfall Gửi Kafka bên trong transaction của nghiệp vụ "cho chắc"
Gọi `kafkaTemplate.send()` ngay trong method `@Transactional` cùng với ghi outbox (để "gửi nhanh, outbox làm dự phòng") khiến sự kiện có thể được gửi rồi transaction rollback: consumer xử lý một đơn không tồn tại. Outbox chỉ đúng khi **chỉ** relay gửi, và chỉ gửi những gì đã commit.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này so sánh các cách cài relay và các lựa chọn liên quan.

**Polling hay CDC:**

| Tiêu chí | Polling relay (theo trạng thái) | CDC (Debezium) |
|---|---|---|
| Thứ tự | Theo id trong shard; cần khoá aggregate khi ghi | Theo commit (LSN) |
| Bỏ sót | Không, nếu chọn theo trạng thái | Không |
| Độ trễ | Chu kỳ polling (trăm ms – giây) | Chục – trăm ms |
| Tải lên database | Truy vấn định kỳ, update `sent_at` | Đọc WAL; bảng có thể rỗng |
| Hạ tầng | Không thêm | Kafka Connect, replication slot |
| Rủi ro riêng | Bảng phình, `VACUUM` | Slot giữ WAL làm đầy ổ đĩa |
| Hợp khi | Vừa và nhỏ, muốn đơn giản | Lưu lượng lớn, nhiều bảng, đội vận hành được Kafka Connect |

**Outbox và các lựa chọn khác:**

| Nhu cầu | Lựa chọn |
|---|---|
| Ghi DB + phát sự kiện, nguyên tử | Outbox (polling hoặc CDC) |
| Đọc Kafka, xử lý, ghi Kafka, không có DB riêng | Kafka transactions (exactly-once trong Kafka) |
| Sự kiện là nguồn sự thật | Event sourcing |
| Thống kê, chấp nhận mất hiếm hoi | Gửi thẳng, best effort |

**Cây quyết định nhanh:**

```text
Cần ghi DB và phát sự kiện cùng nhau?
├─ Không quan trọng nếu mất hiếm hoi → gửi thẳng
└─ Quan trọng → outbox
    ├─ Lưu lượng vừa, không có Kafka Connect → polling relay:
    │     chọn theo sent_at IS NULL (KHÔNG con trỏ id) · SKIP LOCKED · một shard một relay
    │     · key = aggregate id · acks=all + idempotent producer · lô nhỏ · partition để dọn
    └─ Lưu lượng lớn hoặc nhiều bảng → CDC (Debezium + Outbox Event Router):
          max_slot_wal_keep_size · cảnh báo WAL bị giữ · xoá dòng ngay sau chèn
   Luôn: khoá aggregate trước khi ghi outbox; consumer inbox trong cùng transaction
```

## 7. Vận hành production

Mục này nêu metric, cảnh báo và quy trình cho outbox ở cả hai cách cài.

**Metric cho polling relay:**

| Metric | Cách đo | Cảnh báo |
|---|---|---|
| Tuổi dòng chưa gửi cũ nhất theo shard | `select shard, now() - min(created_at) from outbox where sent_at is null group by shard` | > 1 phút: shard kẹt |
| Số dòng chưa gửi | Đếm theo shard | Tăng liên tục: relay không theo kịp |
| Tốc độ gửi (dòng/giây) | Metric của relay | Giảm đột ngột |
| Số lần rollback lô | Metric của relay | Tăng: Kafka chậm hoặc message lỗi |
| Kích thước bảng và index | `pg_total_relation_size` | Phình bất thường: dọn không chạy |

**Metric cho CDC:**

| Metric | Cách đo | Cảnh báo |
|---|---|---|
| WAL bị slot giữ | `pg_wal_lsn_diff(pg_current_wal_lsn(), restart_lsn)` theo slot | > 10 GB, và theo tốc độ tăng |
| Slot có `active = false` | `pg_replication_slots` | Bất kỳ slot không hoạt động quá vài phút |
| Độ trễ của connector | Metric JMX `MilliSecondsBehindSource` của Debezium | > vài giây kéo dài |
| Trạng thái connector/task | Kafka Connect REST API | `FAILED` |

**Phía consumer:** consumer lag theo partition; số message bị inbox loại (trùng) mỗi phút (tăng vọt sau một lần relay khởi động lại là bình thường, kéo dài là bất thường); số sự kiện "cũ hơn trạng thái hiện tại" bị bỏ qua.

**Đối soát định kỳ:** đếm số dòng outbox theo ngày và loại sự kiện, so với số message tương ứng mà consumer quan trọng nhận được (qua inbox). Chênh lệch là dấu hiệu mất hoặc trùng.

**Runbook: một shard của relay không tiến triển.**

1. Tìm dòng chưa gửi cũ nhất của shard: `select id, type, length(payload::text) from outbox where shard = :s and sent_at is null order by id limit 1`.
2. Xem log relay cho lỗi gửi dòng đó (message quá lớn, schema bị registry từ chối, topic không tồn tại).
3. Sửa nguyên nhân (tăng `max.message.bytes`, tạo topic, sửa schema) để dòng gửi được.
4. Nếu dòng không thể gửi (dữ liệu hỏng): chuyển sang bảng `outbox_failed` kèm lý do, đánh dấu để shard tiếp tục, và xử lý dòng hỏng bằng tay. Lưu ý điều này phá thứ tự cho aggregate đó: báo cho đội consumer.

**Runbook: WAL bị giữ tăng nhanh (CDC).**

1. Kiểm tra connector: trạng thái qua Kafka Connect REST API, log của task.
2. Connector lỗi tạm: khởi động lại task; theo dõi WAL bị giữ giảm.
3. Không khôi phục kịp trước `max_slot_wal_keep_size`: chấp nhận slot bị vô hiệu, lên kế hoạch snapshot lại; với outbox, snapshot bảng outbox (gần như rỗng nếu xoá ngay sau chèn) có nghĩa là các sự kiện sinh ra trong lúc slot mất có thể bị lỡ: cần đối soát và phát lại từ dữ liệu nghiệp vụ.
4. Slot không còn dùng (connector đã bị gỡ): `select pg_drop_replication_slot('order_outbox_slot')`.

## 8. Góc phỏng vấn

Outbox thường được hỏi sau câu "làm sao lưu đơn và gửi sự kiện cho chắc". Người phỏng vấn ở mức senior sẽ hỏi tiếp về relay.

:::interview "Transactional outbox hoạt động thế nào? Relay có thể làm mất sự kiện không?"
**Ý chính:**

1. Ghi sự kiện vào bảng outbox trong cùng transaction với dữ liệu; relay đọc và gửi lên broker; cho nguyên tử giữa dữ liệu và sự kiện, giao ít nhất một lần.
2. Relay dùng con trỏ "id lớn nhất đã thấy" có thể bỏ sót: id cấp lúc insert, transaction commit không theo thứ tự id. Sửa: chọn theo trạng thái (`sent_at is null`) với `SKIP LOCKED`, hoặc CDC đọc WAL theo thứ tự commit.
3. Đánh dấu đã gửi chỉ sau khi broker xác nhận (`acks=all`); chết giữa hai bước gây trùng, nên consumer phải idempotent (inbox trong cùng transaction).
4. Thứ tự theo aggregate: khoá aggregate trước khi ghi outbox, một shard một relay, key = aggregate id.

**Điểm cộng:** rủi ro replication slot giữ WAL với CDC và `max_slot_wal_keep_size`; dọn bảng bằng partition; producer idempotent không chống trùng khi relay khởi động lại.

**Câu trả lời bị trừ điểm:** "outbox cho exactly-once".
:::

:::interview "Bạn chạy 4 relay để tăng thông lượng và consumer bắt đầu thấy sự kiện đảo thứ tự. Vì sao, sửa thế nào?"
**Trả lời:** với `SKIP LOCKED`, các relay chia nhau dòng theo bất kỳ cách nào, nên hai sự kiện của cùng một đơn có thể ở hai relay, và relay nhận sự kiện sau gửi trước. Sửa: chia outbox thành shard theo `hash(aggregate_id)`, mỗi shard chỉ một relay xử lý tại một thời điểm (gán tĩnh hoặc advisory lock), gửi theo id trong shard; key Kafka là aggregate id để vào cùng partition; producer idempotent với `max.in.flight ≤ 5`. Kiểm tra thêm: ghi outbox sau khi khoá aggregate để thứ tự id khớp thứ tự nghiệp vụ; consumer bỏ qua sự kiện có phiên bản cũ.

**Câu trả lời bị trừ điểm:** "quay về một relay" mà không nói tới phân chia theo aggregate.
:::

## Key takeaways

- Outbox cho nguyên tử giữa dữ liệu và sự kiện cùng giao ít nhất một lần; không cho exactly-once hay thứ tự toàn cục.
- Không dùng con trỏ "id lớn nhất đã thấy": id cấp lúc insert, commit đảo thứ tự làm sự kiện bị bỏ sót vĩnh viễn.
- Chọn theo `sent_at is null` với `SKIP LOCKED`, đánh dấu sau khi Kafka xác nhận với `acks=all`, lô nhỏ.
- Thứ tự theo aggregate cần khoá aggregate trước khi ghi outbox, một shard một relay, và key Kafka là aggregate id.
- CDC đọc WAL theo thứ tự commit nhưng replication slot có thể làm đầy ổ đĩa: đặt `max_slot_wal_keep_size` và cảnh báo.
- Consumer chịu trùng bằng inbox trong cùng transaction với thay đổi, commit offset sau khi commit.
