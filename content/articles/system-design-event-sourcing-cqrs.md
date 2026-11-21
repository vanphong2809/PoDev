---
id: art-system-design-event-sourcing-cqrs
slug: system-design-event-sourcing-cqrs
title: "Event sourcing và CQRS: lưu sự kiện thay vì trạng thái, tách mô hình đọc và ghi"
summary: "Lưu chuỗi sự kiện làm nguồn sự thật: event store, ghi có kiểm tra phiên bản, dựng lại aggregate, snapshot, projection và checkpoint, tiến hoá schema sự kiện, độ trễ read model và khi nào không nên dùng."
topic: system-design
subtopic: "Nâng cao"
level: advanced
readTimeMin: 22
tags: [event-sourcing, cqrs, event-store, projection, snapshot, optimistic-concurrency, schema-evolution]
updatedAt: 2026-11-22
relatedQuestions: [q-system-design-42]
relatedArticles: [system-design-saga-outbox, kafka-event-design-schema, system-design-news-feed, system-design-payment-ledger]
---

Hầu hết hệ thống lưu **trạng thái hiện tại**: bảng `orders` có cột `status = 'SHIPPED'`, và lịch sử đơn hàng đã đi qua những bước nào thì mất, trừ khi ai đó nhớ ghi log. Event sourcing đảo ngược: lưu **mọi sự kiện đã xảy ra** làm nguồn sự thật, trạng thái hiện tại chỉ là kết quả tính ra từ chuỗi sự kiện. CQRS thường đi kèm, tách hẳn mô hình dùng để ghi khỏi mô hình dùng để đọc. Hai mẫu này mạnh khi đúng chỗ và rất đắt khi sai chỗ; bài này giải thích cơ chế đủ sâu để bạn tự quyết định, và chỉ ra những vấn đề chỉ lộ ra sau vài tháng chạy production.

## 1. Tổng quan

Phần này phân biệt hai khái niệm hay bị gộp làm một, và đặt chúng vào một bài toán cụ thể.

### 1.1 Vấn đề cần giải quyết

**Ví ShopNow Pay** lưu số dư khách trong bảng `wallets(customer_id, balance)`. Ba tình huống trong một quý:

- Khách khiếu nại số dư thiếu 200.000 đồng. Bảng chỉ có con số hiện tại; đội hỗ trợ phải ghép log của ba service để đoán chuyện gì đã xảy ra.
- Kiểm toán yêu cầu "số dư của mọi ví vào 23:59 ngày 30/9". Không có cách nào trả lời từ trạng thái hiện tại.
- Đội phân tích muốn biết "bao nhiêu khách nạp tiền rồi rút ngay trong 10 phút". Dữ liệu cần thiết đã bị ghi đè.

Cùng lúc, màn hình "lịch sử giao dịch" và trang quản trị cần truy vấn rất khác nhau (lọc theo loại, tìm theo mã đơn, tổng hợp theo ngày), trong khi mô hình ghi chỉ cần trả lời một câu: "ví này còn đủ tiền để trừ không?".

### 1.2 Hai khái niệm

**CQRS** (*Command Query Responsibility Segregation*) là tách **mô hình ghi** (nhận lệnh, kiểm tra luật nghiệp vụ) khỏi **mô hình đọc** (phục vụ truy vấn), mỗi bên có cấu trúc dữ liệu tối ưu cho việc của mình. CQRS **không** đòi hỏi event sourcing: bạn có thể ghi vào bảng chuẩn hoá và đồng bộ sang Elasticsearch để đọc, đó đã là CQRS.

**Event sourcing** là lưu trạng thái của mỗi thực thể dưới dạng **chuỗi sự kiện không đổi** (*append-only*), theo thứ tự. Muốn biết trạng thái hiện tại, đọc mọi sự kiện của thực thể và "phát lại" chúng.

Hình dung sổ tài khoản ngân hàng kiểu cũ: không ai tẩy xoá con số số dư rồi viết số mới; mỗi dòng là một giao dịch (gửi, rút, phí), số dư là tổng các dòng. Ghi nhầm thì thêm một dòng điều chỉnh, không xoá dòng cũ. Phép so sánh đúng ở bản chất append-only và trạng thái là kết quả tính ra; nó không nói gì về phần khó nhất của event sourcing trong phần mềm là đổi định dạng sự kiện theo thời gian.

```text
 Lưu trạng thái:      wallets: cus_42 | balance = 350.000

 Event sourcing:      stream wallet-cus_42
                      v1 WalletOpened
                      v2 MoneyDeposited   500.000
                      v3 MoneyWithdrawn   200.000
                      v4 MoneyDeposited    50.000
                      -> phát lại: 0 + 500 − 200 + 50 = 350.000
```

### 1.3 Dùng để làm gì

- **Lĩnh vực cần lịch sử và kiểm toán**: tài chính, ví, bảo hiểm, y tế, đấu giá.
- **Truy vấn theo thời điểm** (*temporal query*): trạng thái vào một ngày trong quá khứ, dựng lại để điều tra sự cố.
- **Nhiều mô hình đọc từ cùng một nguồn**: lịch sử giao dịch, báo cáo, tìm kiếm, phân tích, mỗi cái là một projection riêng, thêm mới bất kỳ lúc nào bằng cách phát lại từ đầu.
- **Tích hợp hướng sự kiện**: sự kiện vốn đã là dữ liệu chính, phát ra cho service khác mà không cần outbox riêng.

### 1.4 Khi nào không nên dùng

| Tình huống | Vì sao không |
|---|---|
| CRUD đơn giản (danh mục sản phẩm, cấu hình) | Không ai cần lịch sử; chi phí phức tạp không được bù |
| Đội chưa quen hệ hướng sự kiện, thời hạn gấp | Sai lầm thiết kế sự kiện rất khó sửa sau này |
| Cần truy vấn tức thì trên dữ liệu vừa ghi ở mọi màn hình | Read model luôn trễ; phải thiết kế UI quanh độ trễ |
| Dữ liệu cá nhân cần xoá hẳn theo luật | Append-only xung đột với quyền được xoá; cần kỹ thuật riêng (mục 5.4) |
| Chỉ muốn "có log thay đổi" | Một bảng audit hoặc CDC rẻ hơn nhiều |

Event sourcing là lựa chọn **theo từng bounded context**, không phải cho cả hệ thống. Ví và sổ cái có thể dùng; catalog sản phẩm thì không.

### 1.5 Bài viết đi qua những gì

Mục 2 là thuật ngữ. Mục 3 là phía ghi: event store, ghi có kiểm tra phiên bản, dựng lại aggregate, snapshot. Mục 4 là phía đọc: projection, checkpoint, độ trễ. Mục 5 là những vấn đề vận hành dài hạn: tiến hoá schema, phát lại, xoá dữ liệu cá nhân. Mục 6–8 là bẫy, vận hành, so sánh. Đọc xong bạn cài được một event store tối giản trên PostgreSQL và biết những gì sẽ hỏng trước khi nó hỏng.

## 2. Thuật ngữ và mô hình

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| **Event** | Sự thật đã xảy ra, đặt tên ở thì quá khứ, không đổi | `MoneyWithdrawn` |
| **Command** | Yêu cầu làm một việc, có thể bị từ chối | `WithdrawMoney` |
| **Aggregate** | Cụm đối tượng có ranh giới nhất quán, nhận command, sinh event | Ví của một khách |
| **Stream** | Chuỗi event của một aggregate, có số phiên bản tăng dần | `wallet-cus_42`, v1..v4 |
| **Event store** | Kho lưu stream, chỉ thêm vào, đọc theo stream hoặc theo thứ tự toàn cục | Bảng `events` trên PostgreSQL |
| **Projection** | Bộ xử lý đọc event và dựng một read model | Bảng `transaction_history` |
| **Read model** | Dữ liệu tối ưu cho truy vấn, dẫn xuất từ event | Chỉ mục tìm kiếm, bảng tổng hợp |
| **Snapshot** | Trạng thái aggregate tại một phiên bản, để không phải phát lại từ đầu | Snapshot ở v1.000 |
| **Checkpoint** | Vị trí cuối cùng một projection đã xử lý | `global_position = 98.211` |
| **Upcasting** | Chuyển event định dạng cũ sang định dạng mới khi đọc | `MoneyWithdrawnV1` → V2 |

Mô hình tổng thể:

```text
  Command ----> Aggregate (dựng từ event) ----> Event mới
                     ^                              |
                     | đọc stream                   v  append (kiểm tra version)
                 +---+------------------------------+---+
                 |              EVENT STORE              |  <- nguồn sự thật
                 +---+---------------+---------------+---+
                     | đọc theo thứ tự toàn cục, từ checkpoint
             +-------+------+  +-----+------+  +-----+------+
             | Projection:  |  | Projection:|  | Projection:|
             | lịch sử GD   |  | số dư (đọc)|  | phát Kafka |
             +-------+------+  +-----+------+  +-----+------+
                     v               v               v
                PostgreSQL         Redis       service khác
               (read model)    (read model)
```

## 3. Phía ghi

Phần này giải thích cách một command trở thành event được lưu bền, và hai cơ chế giữ cho phía ghi đúng và nhanh.

### 3.1 Vòng xử lý một command

1. Nhận command `WithdrawMoney(cus_42, 100.000)`.
2. Đọc mọi event của stream `wallet-cus_42` (hoặc snapshot gần nhất cộng các event sau nó), **phát lại** để dựng trạng thái: số dư 350.000, phiên bản 4.
3. Aggregate kiểm tra luật: 350.000 ≥ 100.000, ví không bị khoá. Hợp lệ → sinh event `MoneyWithdrawn(100.000)`.
4. Ghi event vào stream **với điều kiện phiên bản hiện tại vẫn là 4**. Event mới có phiên bản 5.
5. Nếu có ai đã ghi phiên bản 5 trước (command khác chạy song song), lệnh ghi thất bại → đọc lại và thử lại từ bước 2.

Bước 4 là **optimistic concurrency** (khoá lạc quan): không khoá trong lúc xử lý, chỉ kiểm tra lúc ghi. Đây là cơ chế duy nhất ngăn hai lệnh rút tiền song song cùng thấy số dư 350.000 và cùng được duyệt.

### 3.2 Event store trên PostgreSQL

Không bắt buộc dùng database chuyên dụng. Một bảng PostgreSQL với ràng buộc unique trên `(stream_id, version)` đã cho đủ hai đảm bảo cần thiết: thứ tự trong stream và phát hiện ghi đồng thời.

```sql
CREATE TABLE events (
  global_position bigserial PRIMARY KEY,          -- thứ tự toàn cục cho projection
  stream_id       text        NOT NULL,           -- wallet-cus_42
  version         int         NOT NULL,           -- 1, 2, 3... trong stream
  event_type      text        NOT NULL,           -- MoneyWithdrawn
  schema_version  int         NOT NULL DEFAULT 1,
  payload         jsonb       NOT NULL,
  metadata        jsonb       NOT NULL,           -- correlationId, causationId, userId
  created_at      timestamptz NOT NULL DEFAULT now(),
  UNIQUE (stream_id, version)                     -- hai lệnh cùng ghi v5: một bên thất bại
);
```

`global_position` cho projection đọc mọi event theo một thứ tự duy nhất. Cẩn thận: `bigserial` cấp số **khi insert**, không phải khi commit; một transaction cấp số 101 có thể commit **sau** transaction cấp số 102. Projection đọc "mọi event có position > 100" đúng lúc 102 đã commit còn 101 chưa sẽ nhảy qua 101 mãi mãi. Mục 6.2 giải thích cách xử lý.

Các lựa chọn chuyên dụng: **EventStoreDB** (nay đổi tên là KurrentDB), **Axon Server** đi cùng Axon Framework cho Java. Kafka thường được nhắc tới nhưng **không** phải event store tốt cho phía ghi: Kafka không có thao tác "ghi nếu phiên bản của stream này vẫn là 4", và đọc toàn bộ event của một aggregate trong partition chứa hàng triệu aggregate khác không hiệu quả. Kafka hợp làm kênh **phân phối** event tới service khác.

### 3.3 Aggregate trong Java

Aggregate là một hàm thuần: nhận trạng thái và command, trả về event; và một hàm `apply` nhận trạng thái và event, trả về trạng thái mới. Code dưới đây dùng `sealed interface` và `switch` theo pattern của Java 21; để ý `apply` **không** kiểm tra luật (event là sự thật đã xảy ra, không được từ chối khi phát lại), còn `decide` mới kiểm tra.

```java
sealed interface WalletEvent permits WalletOpened, MoneyDeposited, MoneyWithdrawn {}
record WalletOpened(String customerId) implements WalletEvent {}
record MoneyDeposited(long amount, String reference) implements WalletEvent {}
record MoneyWithdrawn(long amount, String reference) implements WalletEvent {}

record Wallet(String customerId, long balance, int version) {
    static final Wallet EMPTY = new Wallet(null, 0, 0);

    Wallet apply(WalletEvent e) {                         // phát lại: không kiểm tra luật
        return switch (e) {
            case WalletOpened o   -> new Wallet(o.customerId(), 0, version + 1);
            case MoneyDeposited d -> new Wallet(customerId, balance + d.amount(), version + 1);
            case MoneyWithdrawn w -> new Wallet(customerId, balance - w.amount(), version + 1);
        };
    }

    List<WalletEvent> decide(WithdrawMoney cmd) {         // command: kiểm tra luật
        if (cmd.amount() <= 0) throw new IllegalArgumentException("amount");
        if (balance < cmd.amount()) throw new InsufficientFundsException(customerId, balance);
        return List.of(new MoneyWithdrawn(cmd.amount(), cmd.reference()));
    }

    static Wallet replay(List<WalletEvent> events) {
        Wallet w = EMPTY;
        for (WalletEvent e : events) w = w.apply(e);
        return w;
    }
}
```

Thêm một loại event mới mà quên xử lý trong `apply` sẽ là lỗi biên dịch nhờ `sealed`: một lợi thế thật của Java hiện đại cho event sourcing.

Service ghép các mảnh: đọc stream, quyết định, ghi có điều kiện, thử lại khi xung đột.

```java
@Transactional
public void withdraw(WithdrawMoney cmd) {
    String stream = "wallet-" + cmd.customerId();
    for (int attempt = 1; ; attempt++) {
        List<WalletEvent> history = eventStore.read(stream);
        Wallet wallet = Wallet.replay(history);
        List<WalletEvent> newEvents = wallet.decide(cmd);
        try {
            eventStore.append(stream, wallet.version(), newEvents, Metadata.from(cmd));  // INSERT, version+1...
            return;
        } catch (DuplicateKeyException conflict) {         // ai đó đã ghi cùng version
            if (attempt == 3) throw new ConcurrentModificationException(stream);
        }
    }
}
```

Trong thực tế vòng thử lại nên nằm ngoài transaction (mỗi lần thử là một transaction mới), vì PostgreSQL huỷ cả transaction khi một câu lệnh vi phạm ràng buộc. Đoạn trên giữ gọn để thấy luồng.

### 3.4 Snapshot

Stream có vài chục event thì phát lại mất dưới một mili giây. Ví của một cửa hàng có 2 triệu giao dịch thì mỗi command đọc 2 triệu dòng. **Snapshot** lưu trạng thái tại một phiên bản (ví dụ mỗi 500 event); dựng aggregate bằng snapshot mới nhất cộng các event sau nó.

Snapshot là **tối ưu hoá**, không phải nguồn sự thật: xoá hết snapshot hệ thống vẫn đúng, chỉ chậm hơn. Khi đổi cấu trúc class aggregate, snapshot cũ có thể không đọc được nữa; cách an toàn là gắn phiên bản cho snapshot và bỏ qua snapshot khác phiên bản (dựng lại từ event).

Nếu một stream cần snapshot thường xuyên, hãy tự hỏi aggregate có quá lớn không. Ví của cửa hàng có thể tách theo tháng ("đóng sổ" cuối kỳ bằng một event mang số dư chuyển sang stream mới), giống cách kế toán khoá sổ.

## 4. Phía đọc: projection

Phần này giải thích cách read model được dựng từ event và vì sao độ trễ của nó là chuyện bạn phải thiết kế, không phải chuyện để mặc.

### 4.1 Projection chạy thế nào

Một projection là vòng lặp:

1. Đọc checkpoint của mình (ví dụ `global_position = 98.211`).
2. Lấy một lô event có position lớn hơn checkpoint, theo thứ tự.
3. Với mỗi event, cập nhật read model (`INSERT INTO transaction_history ...`, cộng số dư vào bảng `wallet_balance_view`).
4. Lưu checkpoint mới **trong cùng transaction** với cập nhật read model nếu chúng cùng database; nếu khác database, cập nhật read model phải **idempotent** vì có thể bị áp dụng lại.
5. Lặp lại.

Mỗi projection có checkpoint riêng, chạy độc lập. Thêm một read model mới (ví dụ báo cáo "nạp rồi rút trong 10 phút") là viết projection mới và cho nó chạy từ position 0: dữ liệu lịch sử có đủ, đây là lợi thế lớn nhất của event sourcing so với lưu trạng thái.

### 4.2 Read model luôn trễ

Giữa lúc event được ghi và lúc projection cập nhật read model có một khoảng trễ, thường vài chục tới vài trăm mili giây, có thể vài phút khi projection bị nghẽn. Khách vừa rút tiền, chuyển sang màn hình lịch sử và không thấy giao dịch vừa làm: đây là câu hỏi hỗ trợ khách hàng số một của mọi hệ CQRS.

Các cách xử lý, từ đơn giản tới phức tạp:

- **Trả kết quả từ phía ghi**: response của lệnh rút tiền đã chứa số dư mới và giao dịch mới; UI hiển thị ngay mà không cần đọc lại.
- **Chờ theo phiên bản**: lệnh ghi trả về `global_position` của event; truy vấn tiếp theo gửi kèm position đó, phía đọc chờ (có giới hạn) tới khi projection vượt qua position này rồi mới trả lời. Đây là cách đạt **read-your-writes** (xem bài [CAP và các mô hình nhất quán](system-design-consistency-cap)).
- **Đọc trạng thái quan trọng từ phía ghi**: số dư dùng để quyết định cho phép rút luôn tính từ aggregate, không bao giờ từ read model.

:::pitfall Kiểm tra luật nghiệp vụ trên read model
Kiểm tra "đủ số dư" bằng bảng `wallet_balance_view` thay vì aggregate là mở cửa cho rút tiền vượt số dư: hai lệnh rút liên tiếp cùng đọc số dư cũ trước khi projection kịp cập nhật. Mọi quyết định có ràng buộc nhất quán phải nằm ở phía ghi, nơi có kiểm tra phiên bản.
:::

## 5. Sống với event sourcing nhiều năm

Phần này gom những vấn đề không xuất hiện trong demo nhưng chắc chắn xuất hiện trên production: event cũ không đổi được, read model phải dựng lại, và luật về dữ liệu cá nhân.

### 5.1 Tiến hoá schema của event

Event đã ghi **không được sửa**. Nhưng nghiệp vụ thay đổi: `MoneyWithdrawn` cần thêm trường `channel` (ATM, app, quầy). Các cách xử lý:

- **Thêm trường tuỳ chọn có mặc định**: event cũ không có `channel` được hiểu là `UNKNOWN`. Đơn giản nhất, ưu tiên dùng.
- **Upcasting**: khi đọc, một lớp chuyển đổi biến event schema 1 thành schema 2 trước khi tới aggregate và projection. Code nghiệp vụ chỉ biết phiên bản mới nhất.
- **Event mới**: thay đổi ý nghĩa thì tạo loại event mới (`MoneyWithdrawnViaChannel`), giữ cả hai trong `apply`.
- **Viết lại kho** (*copy-transform*): sao chép toàn bộ stream sang kho mới với định dạng mới. Đắt và rủi ro, chỉ khi thật cần.

Nguyên tắc thiết kế event để giảm đau sau này: đặt tên theo **ý nghĩa nghiệp vụ** chứ không theo thao tác dữ liệu (`MoneyWithdrawn` chứ không phải `WalletUpdated`), chứa đủ thông tin để hiểu mà không cần tra trạng thái khác, và không nhúng đối tượng nội bộ sẽ đổi cấu trúc. Bài [Thiết kế sự kiện Kafka và tiến hoá schema](kafka-event-design-schema) đi sâu phần tương thích schema.

### 5.2 Phát lại và dựng lại read model

Sửa bug trong projection, hoặc đổi cấu trúc read model, nghĩa là **dựng lại từ đầu**. Với 500 triệu event, tốc độ 20.000 event/giây, mất gần 7 giờ. Cách làm không gián đoạn:

1. Tạo read model mới song song (bảng `transaction_history_v2`) và projection mới bắt đầu từ position 0.
2. Đợi projection mới đuổi kịp gần hiện tại.
3. Chuyển truy vấn sang bảng mới, dừng projection cũ, xoá bảng cũ.

Projection phải đủ nhanh để đuổi kịp; xử lý theo lô, ghi theo lô, tắt index phụ trong lúc dựng rồi tạo lại là các kỹ thuật quen thuộc. Một lưu ý quan trọng: projection có **tác dụng phụ ra bên ngoài** (gửi email, gọi API) **không được** chạy lại khi phát lại, nếu không khách nhận lại email của ba năm trước. Tách projection dựng dữ liệu khỏi bộ xử lý gây tác dụng phụ, và bộ xử lý tác dụng phụ chỉ chạy từ hiện tại trở đi.

### 5.3 Event store lớn dần

Event không bao giờ bị xoá, nên kho lớn mãi. Phân vùng bảng `events` theo thời gian, chuyển phân vùng cũ sang lưu trữ rẻ hơn, và dùng "đóng sổ" (mục 3.4) để stream đang hoạt động không phải đọc lại quá khứ xa.

### 5.4 Quyền được xoá dữ liệu cá nhân

Luật bảo vệ dữ liệu (như GDPR ở châu Âu) cho người dùng quyền yêu cầu xoá dữ liệu cá nhân, xung đột trực tiếp với kho append-only. Hai kỹ thuật thường dùng:

- **Không đặt dữ liệu cá nhân vào event**: event chỉ chứa id; tên, địa chỉ, số điện thoại nằm ở kho riêng xoá được.
- **Crypto-shredding**: mã hoá dữ liệu cá nhân trong event bằng một khoá riêng cho mỗi người; xoá khoá là dữ liệu trở thành không đọc được, event vẫn nguyên vẹn về cấu trúc.

Cả hai cần quyết định từ đầu; áp dụng sau khi đã có hàng trăm triệu event chứa thông tin cá nhân dạng rõ là một dự án lớn.

## 6. Bẫy và sự cố

### 6.1 Event quá thô hoặc quá mịn

- **Triệu chứng:** projection phải đoán ý nghĩa ("trường `status` đổi từ A sang B nghĩa là gì?"), hoặc một thao tác người dùng sinh ra 15 event nhỏ khó hiểu.
- **Nguyên nhân:** event thiết kế theo thay đổi dữ liệu (`WalletUpdated` chứa cả bản ghi) thay vì theo sự kiện nghiệp vụ.
- **Cách sửa:** một event cho một sự việc có ý nghĩa với chuyên gia nghiệp vụ; đặt tên ở thì quá khứ bằng ngôn ngữ của họ.

### 6.2 Projection bỏ sót event

- **Triệu chứng:** một số giao dịch không bao giờ xuất hiện trong lịch sử, dù có trong bảng `events`; không có lỗi nào được ghi lại.
- **Nguyên nhân:** khoảng hở của `bigserial` ở mục 3.2: transaction cấp position nhỏ hơn commit muộn hơn, projection đã đọc qua.
- **Cách phát hiện:** job đối chiếu định kỳ số event theo khoảng position giữa kho và read model; phát hiện "lỗ" trong dãy position còn tồn tại lâu.
- **Cách sửa:** projection không đọc tới sát đầu kho mà chừa một khoảng an toàn (chỉ đọc event cũ hơn vài giây), hoặc chỉ đọc event có transaction id nhỏ hơn transaction đang mở cũ nhất (dùng `pg_snapshot_xmin(pg_current_snapshot())` trên PostgreSQL 13+); hoặc tuần tự hoá việc ghi bằng một khoá để position được cấp theo đúng thứ tự commit (đổi lại giảm thông lượng ghi).

### 6.3 Xung đột phiên bản liên tục

- **Triệu chứng:** tỉ lệ `DuplicateKeyException` cao, lệnh thất bại sau 3 lần thử.
- **Nguyên nhân:** aggregate quá lớn nhận quá nhiều command đồng thời (ví của một cửa hàng lớn nhận hàng trăm giao dịch mỗi giây).
- **Cách sửa:** chia aggregate (ví theo kỳ, ví con), hoặc đưa command của cùng aggregate vào hàng đợi xử lý tuần tự theo khoá. Bài [Sổ cái thanh toán](system-design-payment-ledger) bàn kỹ bài toán tài khoản nóng.

## 7. Vận hành production

| Chỉ số | Ý nghĩa |
|---|---|
| Độ trễ projection (position mới nhất − checkpoint, quy ra giây) | Read model trễ bao lâu; cảnh báo theo từng projection |
| Tốc độ xử lý projection (event/giây) | Có đuổi kịp không, dựng lại mất bao lâu |
| Tỉ lệ xung đột phiên bản theo loại aggregate | Phát hiện aggregate nóng |
| Độ dài stream p99 và thời gian dựng aggregate | Khi nào cần snapshot hoặc đóng sổ |
| Kích thước kho và tốc độ tăng | Lập kế hoạch phân vùng, lưu trữ |
| Projection bị dừng vì event không xử lý được | Một event lỗi làm cả projection đứng: cần cảnh báo ngay |

Kiểm thử event sourcing có một lợi thế: test có dạng "cho các event đã xảy ra, khi nhận command này, thì sinh ra các event này" (given–when–then), không cần database. Hãy giữ một bộ test phát lại event production đã ẩn danh qua mọi phiên bản code mới, để phát hiện sớm việc phá vỡ khả năng đọc event cũ.

## 8. So sánh và lựa chọn

| | CRUD + bảng audit | CQRS không event sourcing | Event sourcing + CQRS |
|---|---|---|---|
| Nguồn sự thật | Bảng trạng thái | Bảng trạng thái | Chuỗi event |
| Lịch sử đầy đủ | Tuỳ mức audit | Tuỳ mức audit | Có, theo định nghĩa |
| Thêm read model mới với dữ liệu quá khứ | Khó | Khó | Phát lại từ đầu |
| Độ phức tạp | Thấp | Vừa | Cao |
| Đội cần kỹ năng | Phổ biến | Vừa | Ít phổ biến |
| Hợp với | Đa số chức năng | Đọc và ghi khác nhau nhiều | Lĩnh vực cần lịch sử, kiểm toán, truy vấn theo thời điểm |

```text
 Cần trả lời "trạng thái vào thời điểm T" hoặc kiểm toán từng thay đổi?
      không -> CRUD (+ CQRS nếu đọc và ghi khác nhau nhiều)
      có
 Lịch sử chỉ để xem, không dùng để tính lại trạng thái?
      có    -> CRUD + bảng audit/CDC
      không
 Đội sẵn sàng đầu tư thiết kế event, projection, vận hành?
      có    -> event sourcing cho bounded context đó
      không -> bắt đầu bằng CRUD + outbox phát event, xem lại sau
```

## 9. Góc phỏng vấn

:::interview "Event sourcing là gì? Bạn có dùng nó cho toàn bộ hệ thống thương mại điện tử không?"
**Trả lời tốt:** Định nghĩa: lưu chuỗi event không đổi làm nguồn sự thật, trạng thái là kết quả phát lại; phân biệt với CQRS (tách mô hình đọc và ghi, không bắt buộc event sourcing). Giải thích phía ghi: đọc stream, quyết định, ghi có kiểm tra phiên bản bằng ràng buộc unique `(stream_id, version)`; snapshot cho stream dài. Phía đọc: projection có checkpoint, read model luôn trễ, xử lý bằng trả kết quả từ phía ghi hoặc chờ theo position. Trả lời câu hỏi chính: không dùng cho toàn hệ thống; chỉ cho bounded context cần lịch sử như ví, sổ cái; catalog và giỏ hàng dùng CRUD. Nêu cái giá: tiến hoá schema event, dựng lại projection, xoá dữ liệu cá nhân.

**Bị trừ điểm:** đồng nhất event sourcing với "dùng Kafka"; không biết ghi đồng thời được xử lý thế nào; kiểm tra luật nghiệp vụ trên read model; đề xuất event sourcing cho mọi service.
:::

## Key takeaways

- CQRS tách mô hình đọc và ghi; event sourcing lưu chuỗi event làm nguồn sự thật. Hai mẫu độc lập, thường đi cùng nhau.
- Ghi có kiểm tra phiên bản (unique stream_id, version) là thứ ngăn hai command đồng thời cùng thắng; snapshot chỉ là tối ưu.
- Read model luôn trễ: trả kết quả từ phía ghi, chờ theo position cho read-your-writes, và không kiểm tra luật trên read model.
- Event không sửa được: thiết kế theo ý nghĩa nghiệp vụ, tiến hoá bằng trường tuỳ chọn hoặc upcasting, tách dữ liệu cá nhân ra.
- Dùng cho bounded context cần lịch sử và kiểm toán; đa số chức năng CRUD không cần và không nên chịu chi phí này.
