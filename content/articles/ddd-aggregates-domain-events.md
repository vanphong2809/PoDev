---
id: art-ddd-aggregates-domain-events
slug: ddd-aggregates-domain-events
title: "DDD tactical phần 2: aggregate, ranh giới nhất quán và domain event"
summary: "Chọn ranh giới aggregate theo bất biến, một transaction một aggregate, tham chiếu bằng id, optimistic locking trên root; domain event và nhất quán cuối cùng; bù trừ khi bước sau lỗi; case study flash sale."
topic: solid-clean
subtopic: "DDD"
level: expert
readTimeMin: 33
tags: [ddd, aggregate, domain-event, eventual-consistency, optimistic-locking, outbox, saga]
updatedAt: 2026-11-13
relatedQuestions: [q-solid-clean-06, q-solid-clean-28]
relatedArticles: [ddd-building-blocks, ddd-strategic-design, modular-monolith-spring-modulith, state-pattern, spring-data-jpa-relationships]
---

Aggregate là khái niệm quan trọng nhất và khó nhất của DDD tactical. Nó trả lời một câu hỏi tưởng đơn giản: **những dữ liệu nào phải luôn nhất quán với nhau ngay lập tức**, và vì vậy phải được thay đổi cùng nhau trong một transaction? Chọn ranh giới quá rộng, hệ thống nghẽn khoá dưới tải; quá hẹp, bất biến bị phá. Domain event là nửa còn lại: cách các aggregate phản ứng với nhau khi chúng không còn chung một transaction. Phỏng vấn Senior+ hay hỏi "anemic hay rich, aggregate là gì, ranh giới transaction ở đâu" và "cập nhật nhiều aggregate thế nào"; câu trả lời tốt có ví dụ về tranh chấp dữ liệu thật, không chỉ định nghĩa.

## 1. Tổng quan: aggregate và domain event là gì và tại sao cần

Mục này trả lời: ranh giới nhất quán sai gây ra những sự cố nào, và aggregate cùng domain event giải quyết chúng ra sao.

### 1.1 Vấn đề cần giải quyết

Ba sự cố ở **ShopNow** trong một quý:

- **Aggregate quá lớn**: `Customer` chứa danh sách đơn hàng, địa chỉ, danh sách yêu thích, điểm thưởng. Mỗi thao tác (thêm sản phẩm yêu thích, cộng điểm sau đơn) nạp và khoá cả cụm. Trong giờ cao điểm, khách đặt hàng trên app trong khi hệ thống cộng điểm cho đơn trước của chính khách đó: một trong hai thao tác thất bại vì xung đột phiên bản, khách nhận lỗi "vui lòng thử lại".
- **Một transaction sửa nhiều aggregate**: luồng đặt hàng trong cùng một transaction tạo đơn, trừ tồn kho của từng sản phẩm, cộng điểm cho khách, cập nhật thống kê của chiến dịch. Dưới tải, hai đơn có cùng hai sản phẩm theo thứ tự ngược nhau khoá chéo: PostgreSQL phát hiện deadlock và huỷ một transaction.
- **Bất biến bị phá qua đường vòng**: hai nhân viên cùng sửa một đơn trên trang quản trị, một người đổi số lượng dòng hàng, người kia áp mã giảm giá. Cả hai lưu thành công; giảm giá được tính trên số lượng cũ.

### 1.2 Aggregate và domain event là gì

- **Aggregate** là một cụm entity và value object được coi là **một đơn vị nhất quán**: mọi bất biến bên trong cụm luôn đúng sau mỗi transaction. Cụm có một **aggregate root**, entity duy nhất mà bên ngoài được tham chiếu tới và được gọi để thay đổi cụm. Aggregate là **ranh giới transaction**: một transaction thay đổi một aggregate.
- **Domain event** là một object ghi lại **điều đã xảy ra** trong nghiệp vụ mà các phần khác quan tâm: `OrderPlaced`, `PaymentCompleted`, `StockReserved`. Domain event là cách các aggregate phản ứng với nhau **ngoài** ranh giới transaction, theo kiểu **nhất quán cuối cùng**.

Hình dung một chuyến bay: **chuyến bay** là một aggregate (số ghế, danh sách hành khách đã đặt, luật "không bán quá số ghế" phải luôn đúng ngay lập tức). **Hành khách** là aggregate khác: đổi số điện thoại của hành khách không cần khoá chuyến bay. Khi vé được xác nhận, hệ thống **phát một sự kiện**, và chương trình khách hàng thân thiết cộng dặm bay sau đó vài phút; không ai đòi dặm bay phải được cộng trong cùng giây với lúc giữ ghế. Phép so sánh dừng ở chỗ: trong code, "vài phút sau" phải được bảo đảm là sẽ xảy ra, kể cả khi hệ thống khởi động lại giữa chừng.

```text
 Aggregate Order (một transaction)          Aggregate StockItem (transaction riêng)
  [Order] root                                [StockItem SKU-1] root
    +-- OrderLine x N                            available, reserved
  bất biến: tổng = tổng dòng; trạng thái hợp lệ  bất biến: reserved <= onHand
        |
        +-- OrderPlaced (domain event) ------> nhất quán cuối cùng: giữ hàng
  Tham chiếu sang aggregate khác bằng id: customerId, sku (không giữ object)
```

### 1.3 Dùng để làm gì

- Xác định **dữ liệu nào khoá cùng nhau**: ranh giới khoá và ranh giới transaction.
- Bảo vệ bất biến nghiệp vụ ở một chỗ, kể cả khi nhiều người cùng thao tác.
- Giữ transaction nhỏ để hệ thống mở rộng được dưới tải.
- Nối các aggregate (và các module, service) bằng sự kiện thay vì transaction lớn.

### 1.4 Vì sao chọn aggregate nhỏ và sự kiện (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Một transaction sửa mọi thứ liên quan | Nhất quán tức thì ở mọi nơi | Khoá rộng, deadlock, không mở rộng được, khó tách module | Tải thấp, ít người dùng đồng thời |
| Aggregate lớn (cả khách hàng và đơn) | Mọi luật trong một chỗ | Tranh chấp phiên bản, nạp nặng | Gần như không bao giờ |
| **Aggregate nhỏ + domain event** | Transaction nhỏ, ít tranh chấp, tách module dễ | Nhất quán cuối cùng, cần xử lý lỗi và bù trừ | Phần lớn hệ thống có tải thật |

**Khi nào không nên tách thành nhiều aggregate với nhất quán cuối cùng:** khi nghiệp vụ **thật sự** yêu cầu hai dữ liệu khớp nhau tức thì và việc vi phạm, dù trong vài trăm mili-giây, gây thiệt hại không chấp nhận được. Khi đó chúng thuộc cùng một aggregate, hoặc cần một cơ chế khoá cấp database có chủ đích.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [DDD building blocks](ddd-building-blocks); về khoá và isolation: [Locking trong database](database-locking).

- **Mục 2**: thuật ngữ.
- **Mục 3**: aggregate là ranh giới nhất quán; bốn quy tắc thiết kế; chọn ranh giới theo bất biến thật; một transaction một aggregate; optimistic locking trên root (có sơ đồ động); domain event; nhất quán cuối cùng và bù trừ (có sơ đồ động).
- **Mục 4**: thiết kế lại `Order`, `StockItem`, `Customer`; khoá phiên bản khi chỉ đổi entity con; phát domain event bằng Spring Data; xử lý sự kiện giữa aggregate, bù trừ, thử lại; collection không giới hạn; test tranh chấp.
- **Mục 5–6**: bẫy và cách chọn.
- **Mục 7**: vận hành production và case study tồn kho flash sale.
- **Mục 8**: trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Aggregate** | Cụm object nhất quán, thay đổi trong một transaction | `Order` cùng `OrderLine` |
| **Aggregate root** | Entity gốc, cửa duy nhất vào cụm | `Order` |
| **True invariant** | Luật phải đúng **ngay lập tức** sau mỗi transaction | Tổng tiền bằng tổng các dòng |
| **Transactional consistency** | Nhất quán trong một transaction | Bên trong một aggregate |
| **Eventual consistency** | Nhất quán sau một khoảng thời gian, thường qua sự kiện | Điểm thưởng cộng sau khi đơn hoàn tất |
| **Domain event** | Ghi nhận điều đã xảy ra trong nghiệp vụ, đặt tên ở thì quá khứ | `OrderPlaced` |
| **Optimistic locking** | Phát hiện ghi đồng thời bằng số phiên bản, không giữ khoá | `@Version` trên `Order` |
| **Compensation** | Hành động nghiệp vụ đảo lại một bước đã thành công khi bước sau thất bại | Huỷ đơn khi không giữ được hàng |
| **Process manager / saga** | Thành phần điều phối một quy trình nhiều bước qua nhiều aggregate | Quy trình đặt hàng: giữ hàng, thanh toán, xác nhận |

**Mô hình tư duy:** với mỗi luật nghiệp vụ, hỏi hai câu: **dữ liệu nào** luật này đụng tới, và **vi phạm trong vài giây có chấp nhận được không**. Không chấp nhận được thì dữ liệu đó cùng một aggregate; chấp nhận được thì tách và nối bằng sự kiện.

## 3. Cơ chế hoạt động

Mục này giải thích aggregate như ranh giới nhất quán, cách chọn ranh giới, cách aggregate chống ghi đồng thời, rồi tới domain event và nhất quán cuối cùng.

### 3.1 Aggregate là ranh giới nhất quán

Một aggregate hứa ba điều:

1. **Mọi bất biến bên trong luôn đúng** sau khi một transaction thay đổi nó commit. Không có trạng thái "nửa vời" nào được lưu xuống.
2. **Mọi thay đổi đi qua root**. Bên ngoài không giữ tham chiếu tới `OrderLine`; muốn đổi số lượng thì gọi `order.changeQuantity(lineId, qty)`, và root kiểm tra mọi luật liên quan tới cả cụm.
3. **Cả cụm được nạp và lưu cùng nhau** qua một repository của root (xem [DDD building blocks](ddd-building-blocks)).

Hệ quả kỹ thuật quan trọng nhất: aggregate cũng là **đơn vị khoá**. Hai người dùng sửa hai aggregate khác nhau không bao giờ chặn nhau; hai người sửa cùng một aggregate thì một trong hai phải chờ hoặc thử lại. Vì vậy **kích thước** của aggregate quyết định trực tiếp mức tranh chấp của hệ thống dưới tải.

**Hệ quả thực tế:** sự cố "đặt hàng thất bại vì đang cộng điểm" ở mục 1.1 là hệ quả trực tiếp của việc `Customer` và đơn hàng, điểm thưởng nằm trong cùng một aggregate.

### 3.2 Bốn quy tắc thiết kế aggregate

Vaughn Vernon tổng kết trong loạt bài "Effective Aggregate Design" (2011) bốn quy tắc, được dùng rộng rãi:

1. **Bảo vệ bất biến thật bên trong ranh giới nhất quán.** Chỉ đặt vào cùng aggregate những dữ liệu tham gia vào một luật phải đúng ngay lập tức.
2. **Thiết kế aggregate nhỏ.** Mặc định là root cùng vài value object; chỉ thêm entity con khi có bất biến thật cần chúng. Aggregate nhỏ nạp nhanh, ít tranh chấp, dễ hiểu.
3. **Tham chiếu aggregate khác bằng định danh.** `Order` giữ `CustomerId`, không giữ object `Customer`; giữ `Sku`, không giữ `Product`. Nhờ vậy nạp một đơn không kéo theo khách hàng và catalog, và không ai vô tình sửa khách hàng qua đơn hàng.
4. **Dùng nhất quán cuối cùng bên ngoài ranh giới.** Khi một thay đổi ở aggregate A cần dẫn tới thay đổi ở aggregate B, phát domain event từ A, xử lý ở B trong transaction riêng.

**Hệ quả thực tế:** quy tắc 3 là quy tắc dễ áp dụng nhất và có tác dụng lớn nhất; chỉ riêng việc thay quan hệ `@ManyToOne Customer` bằng một field `CustomerId` đã cắt rất nhiều tranh chấp và truy vấn thừa.

### 3.3 Chọn ranh giới theo bất biến thật

Cách xác định ranh giới, từng bước:

1. **Liệt kê luật nghiệp vụ** liên quan tới khái niệm, cùng chuyên gia nghiệp vụ. Ví dụ với đơn hàng: tổng tiền bằng tổng các dòng; tối đa 50 dòng; không sửa dòng khi đơn đã thanh toán; giảm giá không vượt tổng tiền; không bán quá tồn kho; khách VIP được cộng điểm gấp đôi.
2. **Với mỗi luật, ghi dữ liệu nó đụng tới**: luật 1 đụng đơn và các dòng; luật 5 đụng dòng hàng và tồn kho của từng sản phẩm; luật 6 đụng đơn và hạng khách.
3. **Với mỗi luật, hỏi "vi phạm trong vài giây có chấp nhận được không, và có cách bù trừ không?"**. Tổng tiền lệch dòng hàng: không bao giờ. Điểm thưởng cộng chậm 30 giây: chấp nhận được. Bán quá tồn kho: tuỳ chính sách (mục 7 bàn chi tiết).
4. **Gom các dữ liệu của luật "không chấp nhận được" vào một aggregate**; các luật "chấp nhận được" trở thành phản ứng qua sự kiện.
5. **Kiểm tra lại kích thước**: nếu aggregate kéo theo một collection không giới hạn (mọi đơn của khách) hay dữ liệu dùng chung bởi rất nhiều người (tồn kho của một sản phẩm hot), xem lại ranh giới hoặc cách lưu.

Kết quả cho ShopNow: `Order` (đơn và dòng hàng), `StockItem` (tồn kho của một SKU), `Customer` (thông tin khách), `LoyaltyAccount` (điểm thưởng) là bốn aggregate riêng.

**Hệ quả thực tế:** nhiều "bất biến" khi hỏi kỹ nghiệp vụ hoá ra chấp nhận được nhất quán cuối cùng; đó là tin tốt cho khả năng mở rộng.

### 3.4 Một transaction một aggregate

Quy tắc "mỗi transaction chỉ thay đổi một aggregate" là hệ quả của mục 3.1, với ba lý do kỹ thuật:

1. **Khoá**: transaction sửa nhiều aggregate giữ khoá trên nhiều dòng; hai transaction sửa cùng các aggregate theo thứ tự khác nhau dẫn tới deadlock (sự cố mục 1.1).
2. **Thời gian giữ khoá**: transaction lớn chạy lâu hơn, giữ connection lâu hơn, làm cạn connection pool dưới tải.
3. **Khả năng tách**: hai aggregate được sửa chung một transaction không thể nằm ở hai module có database riêng hay hai service sau này.

Quy tắc này có ngoại lệ hợp lý: thao tác hành chính hiếm (gộp hai tài khoản khách), hoặc khi chi phí của nhất quán cuối cùng cao hơn rủi ro tranh chấp và tải thấp. Ngoại lệ phải là quyết định có chủ đích, ghi lại lý do, không phải mặc định.

**Hệ quả thực tế:** application service đặt hàng giờ chỉ lưu `Order`; giữ hàng, cộng điểm, thống kê chiến dịch xảy ra trong các transaction riêng, phản ứng với sự kiện.

### 3.5 Chống ghi đồng thời: optimistic locking trên root

Aggregate root mang số phiên bản (`@Version` trong JPA). Mỗi lần lưu, câu `UPDATE` kèm điều kiện `WHERE version = ?`; nếu ai đó đã lưu trước, không dòng nào được cập nhật và Hibernate ném `OptimisticLockException` (Spring đổi thành `ObjectOptimisticLockingFailureException`). Sơ đồ dưới đây là sự cố hai nhân viên ở mục 1.1, sau khi có khoá phiên bản trên root:

```flow
title: Hai nhân viên cùng sửa một đơn: phiên bản trên root chặn người ghi sau
actors: Nhân viên A, Order #1001 (root v7), Nhân viên B, Database
Nhân viên A -> Order #1001 (root v7): nạp đơn, đổi số lượng dòng 2 | A đọc version 7.
Nhân viên B -> Order #1001 (root v7): nạp đơn, áp mã giảm 10% | B cũng đọc version 7, trên số lượng cũ.
Nhân viên A -> Database: UPDATE orders SET version = 8 ... WHERE id = 1001 AND version = 7 | Kèm cập nhật dòng hàng, cùng transaction.
Database --> Nhân viên A: 1 dòng: thành công
Nhân viên B -> Database: UPDATE orders SET version = 8 ... WHERE id = 1001 AND version = 7
Database -x Nhân viên B: 0 dòng: OptimisticLockException | Version đã là 8.
Nhân viên B -> Order #1001 (root v7): nạp lại (version 8), áp lại mã giảm trên số lượng mới | Giảm giá tính đúng.
```

Một chi tiết hay bị bỏ qua: nếu A chỉ đổi **dòng hàng** (entity con) mà không đổi field nào của root, Hibernate **không** tăng version của root trong cấu hình hai chiều thông thường (`@OneToMany(mappedBy = ...)`), vì collection đó không thuộc phía sở hữu của root. Khi đó khoá trên root không bảo vệ gì. Có hai cách sửa: buộc tăng version khi nạp aggregate để sửa (`LockModeType.OPTIMISTIC_FORCE_INCREMENT`), hoặc để root luôn có một field thay đổi trong mọi thao tác (ví dụ `updatedAt`, hoặc tổng tiền được lưu). Mục 4.2 có code.

**Hệ quả thực tế:** optimistic locking chỉ bảo vệ aggregate nếu **mọi** thay đổi trong cụm làm tăng version của root; kiểm tra điều này bằng test tranh chấp (mục 4.7).

### 3.6 Domain event: ghi nhận điều đã xảy ra

Domain event là một object bất biến mô tả một sự việc nghiệp vụ đã hoàn tất. Các nguyên tắc:

1. **Tên ở thì quá khứ, theo ngôn ngữ chung**: `OrderPlaced`, `OrderCancelled`, `StockReserved`. Không phải `OrderUpdated` (quá chung) hay `SendEmailEvent` (là lệnh, không phải sự việc).
2. **Phát từ aggregate** khi hành vi tạo ra sự việc: `Order.place()` ghi nhận `OrderPlaced`. Aggregate không gửi sự kiện đi (không biết hạ tầng); nó **thu thập** sự kiện, và tầng ứng dụng hoặc repository phát chúng khi lưu.
3. **Payload đủ cho phần lớn người nghe**: id của aggregate, các giá trị quan trọng (tổng tiền, danh sách SKU và số lượng), thời điểm. Không đưa cả object entity (sẽ đổi sau đó, và kéo theo lazy loading).
4. **Phát sau khi trạng thái đã thực sự thay đổi**: listener làm việc quan trọng chỉ chạy sau commit (`@TransactionalEventListener`), hoặc sự kiện được ghi vào outbox cùng transaction.
5. **Người nghe idempotent**: sự kiện có thể được giao nhiều lần (thử lại, phát lại).

Spring Data cung cấp `AbstractAggregateRoot<A>`: aggregate gọi `registerEvent(event)` trong method nghiệp vụ, và khi repository `save()` aggregate đó, Spring Data phát các sự kiện đã thu thập qua `ApplicationEventPublisher` rồi xoá danh sách. Việc phát diễn ra trong transaction đang mở, nên listener `@TransactionalEventListener` sẽ chạy sau commit.

**Hệ quả thực tế:** sự kiện là **hợp đồng** giữa aggregate (và giữa module); đổi nghĩa một trường của sự kiện là thay đổi phá vỡ, như đổi API.

### 3.7 Nhất quán cuối cùng giữa aggregate và bù trừ

Khi đặt hàng không còn trừ tồn kho trong cùng transaction, giữ hàng trở thành phản ứng với `OrderPlaced`. Phản ứng đó có thể thất bại (hết hàng), và khi đó cần một **hành động bù trừ** ở phía đơn hàng:

```flow
title: Đặt hàng và giữ hàng ở hai transaction, có bù trừ khi hết hàng
actors: Order (aggregate), Outbox / sự kiện, StockItem (aggregate), Process đặt hàng
Order (aggregate) -> Outbox / sự kiện: commit đơn PENDING_STOCK + OrderPlaced | Transaction 1: chỉ đơn hàng.
Outbox / sự kiện -> StockItem (aggregate): OrderPlaced: giữ 2 x SKU-1, 1 x SKU-2 | Transaction 2: chỉ tồn kho.
StockItem (aggregate) -> StockItem (aggregate): SKU-2 còn 0: không giữ được | Bất biến reserved <= onHand được bảo vệ.
StockItem (aggregate) -> Outbox / sự kiện: StockReservationFailed(order, SKU-2) | Giữ được SKU-1 thì nhả lại trong cùng transaction.
Outbox / sự kiện -> Process đặt hàng: StockReservationFailed
Process đặt hàng -> Order (aggregate): cancel(OUT_OF_STOCK) | Transaction 3: bù trừ ở phía đơn.
Order (aggregate) -> Outbox / sự kiện: OrderCancelled | Thông báo khách, hoàn tiền nếu đã thu.
note: Trường hợp thường: StockReserved -> đơn chuyển sang CONFIRMED trong vài trăm mili-giây
```

Ba hệ quả phải thiết kế từ đầu:

1. **Trạng thái trung gian là thật**: đơn có trạng thái `PENDING_STOCK`; giao diện hiển thị "đang xác nhận", và mọi luồng (huỷ đơn, thanh toán) phải biết xử lý trạng thái này.
2. **Bù trừ là nghiệp vụ, không phải rollback**: huỷ đơn có lý do, có thông báo, có thể có hoàn tiền; nó được ghi lại, không biến mất như transaction bị rollback.
3. **Ai điều phối**: với quy trình ngắn (hai, ba bước), các aggregate phản ứng với sự kiện của nhau (choreography) là đủ; với quy trình dài (giữ hàng, thanh toán, đặt vận chuyển, mỗi bước có bù trừ), một **process manager** (saga) giữ trạng thái quy trình rõ ràng dễ theo dõi hơn.

**Hệ quả thực tế:** nhất quán cuối cùng không miễn phí; cái giá là trạng thái trung gian, bù trừ và giám sát. Nó đáng khi lợi ích về tranh chấp và khả năng tách lớn hơn cái giá đó.

## 4. Sử dụng trong thực tế

Mục này thiết kế lại các aggregate của ShopNow, viết khoá phiên bản đúng, phát và xử lý domain event, xử lý thử lại, và kiểm chứng bằng test tranh chấp.

### 4.1 Thiết kế lại: bốn aggregate nhỏ, tham chiếu bằng id

```java
@Entity @Table(name = "orders")
public class Order extends AbstractAggregateRoot<Order> {
    @Id private UUID id;
    @Embedded private CustomerRef customer;                 // chỉ id (và tên hiển thị chụp lại lúc đặt), không @ManyToOne Customer
    @Enumerated(EnumType.STRING) private OrderStatus status;
    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<OrderLine> lines = new ArrayList<>();
    private long totalAmount;                               // lưu để truy vấn; luôn được tính lại từ dòng
    @Version private long version;

    protected Order() {}
}

@Entity @Table(name = "stock_items")
public class StockItem {                                    // một aggregate cho mỗi SKU
    @Id private String sku;
    private int onHand;
    private int reserved;
    @Version private long version;
}

@Entity @Table(name = "loyalty_accounts")
public class LoyaltyAccount {                               // tách khỏi Customer: cộng điểm không khoá thông tin khách
    @Id private UUID customerId;
    private long points;
    @Version private long version;
}
```

Ba điểm quyết định:

- **`CustomerRef` là embeddable chứa id** (và có thể tên chụp lại tại thời điểm đặt): đơn hàng không bao giờ nạp hay khoá `Customer`. Hoá đơn hiển thị tên khách tại lúc đặt, đó cũng là đúng nghiệp vụ.
- **`StockItem` theo SKU**: giữ hàng cho hai sản phẩm khác nhau không chặn nhau.
- **`LoyaltyAccount` tách khỏi `Customer`**: cộng điểm sau đơn không tranh chấp với việc khách sửa địa chỉ hay đặt đơn mới.

Cách kiểm chứng: sau khi thay đổi, tỉ lệ `OptimisticLockException` trên `Customer` (metric theo loại aggregate) giảm từ vài trăm mỗi giờ cao điểm xuống gần 0 (số liệu minh hoạ); deadlock trong log PostgreSQL (`deadlock detected`) biến mất vì không còn transaction khoá nhiều SKU cùng lúc với đơn.

### 4.2 Tăng phiên bản root khi chỉ đổi entity con

Như mục 3.5, đổi số lượng một `OrderLine` không làm Hibernate tăng `version` của `Order`. Cách thứ nhất: nạp aggregate để sửa với khoá `OPTIMISTIC_FORCE_INCREMENT`:

```java
public interface OrderRepository extends Repository<Order, UUID> {
    @Lock(LockModeType.OPTIMISTIC_FORCE_INCREMENT)
    @EntityGraph(attributePaths = "lines")
    @Query("select o from Order o where o.id = :id")
    Optional<Order> findForUpdate(UUID id);                 // dùng trong mọi use case sửa đơn

    @EntityGraph(attributePaths = "lines")
    Optional<Order> findById(UUID id);                      // chỉ đọc

    Order save(Order order);
}
```

Với khoá này, Hibernate tăng `version` của root khi transaction commit dù root không đổi field nào, nên mọi thay đổi trong cụm đều xung đột đúng với nhau. Cách thứ hai, không cần chế độ khoá: root có field luôn đổi theo thao tác. Ở `Order` của ShopNow, `totalAmount` được tính lại mỗi khi dòng hàng đổi:

```java
public void changeQuantity(UUID lineId, Quantity quantity) {
    requireStatus(OrderStatus.PLACED);
    line(lineId).changeQuantity(quantity);
    this.totalAmount = computeTotal();                      // root đổi field: Hibernate tăng version
}
```

Cách thứ hai chỉ đúng khi **mọi** thao tác trên con đều đổi một field của root; khi không chắc, dùng cách thứ nhất. Cách kiểm chứng: test tranh chấp ở mục 4.7 với hai thao tác chỉ đổi dòng hàng.

### 4.3 Phát domain event từ aggregate

`Order` thu thập sự kiện trong method nghiệp vụ; Spring Data phát khi `save()`:

```java
public static Order place(CustomerRef customer, List<NewLine> newLines, Clock clock) {
    if (newLines.isEmpty()) throw new EmptyOrderException();
    Order order = new Order(UUID.randomUUID(), customer, OrderStatus.PENDING_STOCK);
    newLines.forEach(order::addLineInternal);
    order.totalAmount = order.computeTotal();
    order.registerEvent(new OrderPlaced(order.id, customer.id(), order.lineSnapshots(), order.totalAmount, clock.instant()));
    return order;
}

public void confirmStock() {
    requireStatus(OrderStatus.PENDING_STOCK);
    status = OrderStatus.CONFIRMED;
    registerEvent(new OrderConfirmed(id, Instant.now()));
}

public void cancel(CancellationReason reason) {
    if (status == OrderStatus.SHIPPED || status == OrderStatus.CANCELLED) throw new IllegalOrderStateException(id, status, "cancel");
    status = OrderStatus.CANCELLED;
    registerEvent(new OrderCancelled(id, reason, lineSnapshots()));
}
```

```java
public record OrderPlaced(UUID orderId, UUID customerId, List<LineSnapshot> lines, long total, Instant at) {}
public record LineSnapshot(String sku, int quantity) {}
```

Application service chỉ lưu; sự kiện tự đi theo:

```java
@Transactional
public UUID place(PlaceOrderCommand command) {
    Order order = Order.place(command.customer(), command.lines(), clock);
    orders.save(order);                                     // Spring Data phát OrderPlaced trong transaction này
    return order.id();
}
```

Điểm quyết định: `LineSnapshot` là bản chụp giá trị (SKU, số lượng), không phải entity `OrderLine`; listener không bao giờ chạm vào persistence context của transaction đã đóng. Khi sự kiện phải sang module có database riêng hoặc service khác, listener trong cùng ứng dụng ghi sự kiện vào **outbox** trong cùng transaction (hoặc dùng event publication registry của Spring Modulith, xem [Modular monolith](modular-monolith-spring-modulith)).

### 4.4 Xử lý sự kiện ở aggregate khác: giữ hàng và bù trừ

Listener giữ hàng chạy sau commit, trong transaction riêng, và idempotent theo đơn:

```java
@Component
class ReserveStockOnOrderPlaced {
    private final StockItemRepository stock; private final ReservationLog log;
    private final ApplicationEventPublisher events;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void on(OrderPlaced event) {
        if (log.alreadyHandled(event.orderId())) return;                    // idempotent
        List<String> skus = event.lines().stream().map(LineSnapshot::sku).sorted().toList();   // thứ tự cố định: tránh deadlock
        Map<String, StockItem> items = stock.findAllForUpdateBySkuIn(skus);
        Optional<String> missing = event.lines().stream()
            .filter(l -> !items.get(l.sku()).canReserve(l.quantity())).map(LineSnapshot::sku).findFirst();
        if (missing.isPresent()) {
            events.publishEvent(new StockReservationFailed(event.orderId(), missing.get()));
        } else {
            event.lines().forEach(l -> items.get(l.sku()).reserve(l.quantity(), event.orderId()));
            events.publishEvent(new StockReserved(event.orderId()));
        }
        log.markHandled(event.orderId());
    }
}
```

Hai điểm quyết định:

- **Giữ hàng cho mọi SKU của một đơn trong một transaction** là ngoại lệ có chủ đích của quy tắc "một transaction một aggregate": nghiệp vụ không muốn giữ được một nửa đơn. Để giảm deadlock, khoá các `StockItem` theo **thứ tự SKU cố định**.
- **Kết quả là sự kiện**, không phải lời gọi vào `Order`: phía đơn hàng phản ứng với `StockReserved` (xác nhận) hoặc `StockReservationFailed` (huỷ với lý do hết hàng), mỗi phản ứng trong transaction riêng của `Order`.

`@TransactionalEventListener` mặc định không chạy nếu không có transaction đang mở khi sự kiện được phát; trong luồng này sự kiện luôn được phát trong transaction của `save()`, nên điều kiện thoả. Sự kiện trong bộ nhớ vẫn có thể mất nếu ứng dụng tắt ngay sau commit; vì vậy ShopNow dùng registry của Spring Modulith cho các listener quan trọng, cộng một job đối soát tìm đơn `PENDING_STOCK` quá 2 phút để phát lại.

### 4.5 Thử lại khi xung đột phiên bản

Xung đột phiên bản là bình thường dưới tải; cách xử lý tuỳ người gây ra thao tác:

- **Người dùng trên giao diện** (nhân viên sửa đơn): trả 409 kèm phiên bản mới, giao diện tải lại và cho người dùng quyết định; không tự thử lại, vì người dùng có thể không muốn áp thay đổi của mình lên dữ liệu mới.
- **Hệ thống** (listener, job): thử lại tự động vài lần với độ trễ ngẫu nhiên, vì thao tác có thể áp lại an toàn.

```java
@Retryable(retryFor = ObjectOptimisticLockingFailureException.class, maxAttempts = 4,
           backoff = @Backoff(delay = 50, multiplier = 2, random = true))
@Transactional
public void addLoyaltyPoints(UUID customerId, long points, UUID sourceOrderId) {
    LoyaltyAccount account = accounts.findById(customerId).orElseThrow();
    account.add(points, sourceOrderId);                     // idempotent theo sourceOrderId
}
```

`@Retryable` (thư viện Spring Retry, cần `@EnableRetry`) phải bọc **ngoài** `@Transactional` để mỗi lần thử là một transaction mới với dữ liệu mới; đặt hai annotation trên cùng method chỉ đúng khi proxy retry nằm ngoài proxy transaction, nên cách rõ ràng hơn là để retry ở một bean gọi vào method có `@Transactional`.

### 4.6 Collection không giới hạn: đừng để aggregate phình

`Customer` cũ có `List<Order> orders`. Một khách mua 3.000 đơn trong 5 năm làm mỗi thao tác trên khách nạp 3.000 đơn (hoặc nổ lazy loading). Quy tắc: aggregate không chứa collection **không giới hạn**. Thay vào đó:

1. Đơn tham chiếu khách bằng id (mục 4.1); "các đơn của khách" là một **truy vấn** (`OrderQueries.ordersOf(customerId, page)`), không phải field.
2. Nếu có bất biến cần số lượng (khách chỉ được có tối đa 5 đơn đang chờ thanh toán), giữ một **bộ đếm** trong aggregate phù hợp và cập nhật qua sự kiện, hoặc kiểm tra bằng truy vấn trong use case và chấp nhận vượt tạm thời nếu nghiệp vụ cho phép.

Cách kiểm chứng: liệt kê mọi `@OneToMany` trong các aggregate và hỏi "số phần tử có giới hạn nghiệp vụ không?"; `Order.lines` có giới hạn 50, `Customer.orders` thì không.

### 4.7 Test tranh chấp

Bất biến dưới đồng thời phải được test bằng đồng thời thật, với database thật (Testcontainers):

```java
@Test
void concurrentLineChangesOnSameOrderConflict() throws Exception {
    UUID orderId = givenPlacedOrderWithTwoLines();
    CyclicBarrier barrier = new CyclicBarrier(2);
    Callable<Boolean> changeLine1 = () -> { barrier.await(); return tryChange(orderId, 0, 3); };
    Callable<Boolean> changeLine2 = () -> { barrier.await(); return tryChange(orderId, 1, 5); };

    List<Future<Boolean>> results = Executors.newFixedThreadPool(2).invokeAll(List.of(changeLine1, changeLine2));

    long succeeded = results.stream().filter(f -> uncheckedGet(f)).count();
    assertThat(succeeded).isEqualTo(1);                     // thao tác thứ hai phải xung đột
}
```

`tryChange` mở transaction, nạp đơn bằng `findForUpdate`, đổi số lượng một dòng, commit, và trả `false` nếu gặp `ObjectOptimisticLockingFailureException`. Nếu test này cho ra 2 thành công, version của root không được tăng khi chỉ đổi dòng hàng (mục 4.2), và bất biến cấp aggregate không được bảo vệ. Chạy test vài chục lần trong CI (`@RepeatedTest`) để giảm khả năng hai luồng không thật sự chạy chồng nhau.

### 4.8 Màn hình cần dữ liệu của nhiều aggregate: read model

Trang "chi tiết đơn hàng" cho nhân viên hiển thị đơn, tên và hạng khách, trạng thái giữ hàng của từng dòng, điểm thưởng dự kiến. Nạp bốn aggregate rồi ghép trong code là lãng phí và dễ sinh N+1; nạp chúng để **sửa** thì càng sai. Quy tắc "nạp cả aggregate" chỉ áp dụng cho đường **ghi**.

Hai cách cho đường đọc:

1. **Truy vấn trực tiếp** bằng projection, join các bảng cần thiết trong một câu SQL, trả về một `record` phục vụ đúng màn hình đó. Đây là cách đơn giản nhất khi các aggregate cùng một database (cùng module, hoặc module trong cùng monolith mà đội chấp nhận đọc chéo bằng view chỉ đọc).
2. **Read model dựng từ sự kiện**: một bảng `order_admin_view` được cập nhật bởi listener của `OrderPlaced`, `StockReserved`, `OrderCancelled`, `LoyaltyPointsAdded`. Mỗi listener cập nhật đúng phần của nó. Cách này dùng khi dữ liệu nằm ở nhiều module có schema riêng, hoặc khi truy vấn join quá đắt.

```java
@Component
class OrderAdminViewProjector {
    private final OrderAdminViewRepository views;

    @ApplicationModuleListener
    void on(OrderPlaced e) {
        views.upsert(e.orderId(), view -> view.placed(e.customerId(), e.total(), e.at()));
    }

    @ApplicationModuleListener
    void on(StockReserved e) {
        views.upsert(e.orderId(), view -> view.stockStatus("RESERVED"));
    }
}
```

Hai điểm quyết định: **`upsert` theo id đơn** làm projector idempotent và chịu được sự kiện đến không theo thứ tự (một dòng của view được tạo ra dù `StockReserved` đến trước `OrderPlaced`); và read model **có thể trễ** vài trăm mili-giây so với aggregate, nên màn hình hiển thị thời điểm cập nhật cuối, và mọi thao tác **sửa** từ màn hình đó vẫn đi qua aggregate với kiểm tra phiên bản.

Cách kiểm chứng: test tích hợp phát các sự kiện theo thứ tự đảo ngược và lặp lại, khẳng định bảng view cuối cùng đúng; trên production, đo độ trễ giữa thời điểm sự kiện và thời điểm view được cập nhật.

## 5. Bẫy thường gặp và sự cố

### 5.1 Aggregate theo quan hệ trong database

- **Triệu chứng:** aggregate `Customer` có mọi thứ có khoá ngoại tới bảng `customers`; nạp chậm, tranh chấp cao.
- **Nguyên nhân:** vẽ aggregate theo sơ đồ quan hệ thay vì theo bất biến.
- **Cách sửa:** chọn ranh giới theo luật phải đúng ngay lập tức (mục 3.3); quan hệ khác thành tham chiếu bằng id.

### 5.2 Khoá phiên bản không bảo vệ entity con

- **Triệu chứng:** hai thay đổi đồng thời trên dòng hàng cùng thành công, bất biến cấp đơn bị phá.
- **Nguyên nhân:** Hibernate không tăng version của root khi chỉ entity con (phía `mappedBy`) thay đổi.
- **Cách sửa:** `OPTIMISTIC_FORCE_INCREMENT` khi nạp để sửa, hoặc root luôn đổi một field; xác nhận bằng test tranh chấp.

### 5.3 Listener sự kiện không idempotent

- **Triệu chứng:** tồn kho bị giữ hai lần cho một đơn sau khi sự kiện được phát lại.
- **Nguyên nhân:** giả định sự kiện được giao đúng một lần.
- **Cách sửa:** ghi nhận đã xử lý theo id đơn (hoặc id sự kiện) trong cùng transaction với thay đổi.

:::pitfall Sự kiện chứa entity
Đưa nguyên `Order` (entity JPA) vào sự kiện làm listener chạy sau commit chạm quan hệ lazy của một persistence context đã đóng, hoặc đọc dữ liệu đã bị transaction khác thay đổi. Sự kiện chỉ chứa id và bản chụp giá trị.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Một aggregate lớn | Nhiều aggregate nhỏ + sự kiện |
|---|---|---|
| Nhất quán | Tức thì trong cả cụm | Tức thì trong từng aggregate, cuối cùng giữa chúng |
| Tranh chấp dưới tải | Cao | Thấp |
| Độ phức tạp | Thấp ở code, cao ở vận hành khi tải lớn | Trạng thái trung gian, bù trừ, idempotency |
| Tách module hay service | Khó | Dễ |

| Cách nối aggregate | Hợp khi |
|---|---|
| Sự kiện trong process sau commit | Phản ứng chấp nhận mất khi tắt máy đột ngột (email) |
| Sự kiện có registry hoặc outbox | Phản ứng phải xảy ra (giữ hàng, cộng điểm) |
| Process manager / saga | Quy trình nhiều bước, nhiều bù trừ, cần theo dõi trạng thái |
| Cùng transaction (ngoại lệ) | Thao tác hiếm, tải thấp, nghiệp vụ không chấp nhận trạng thái trung gian |

```text
Luật phải đúng ngay lập tức?                       -> dữ liệu của nó cùng một aggregate
Vi phạm vài giây chấp nhận được, có bù trừ?          -> aggregate riêng, nối bằng domain event
Collection không giới hạn trong aggregate?          -> thay bằng truy vấn và tham chiếu bằng id
Quy trình nhiều bước có bù trừ?                     -> process manager / saga
```

## 7. Vận hành production

### 7.1 Tín hiệu cần theo dõi

- **Xung đột phiên bản theo loại aggregate**: metric đếm `OptimisticLockException` theo aggregate và use case. Tăng đột biến trên một loại aggregate là dấu hiệu ranh giới quá rộng hoặc có điểm nóng.
- **Số lần thử lại và tỉ lệ thất bại sau khi hết lượt thử**: thử lại che giấu tranh chấp cho tới khi không che nổi.
- **Độ trễ nhất quán cuối cùng**: thời gian từ `OrderPlaced` tới `StockReserved` (phân vị 50, 95, 99); số đơn ở trạng thái trung gian quá ngưỡng (`PENDING_STOCK` quá 2 phút).
- **Sự kiện chưa xử lý**: bảng outbox hoặc registry: số bản ghi chưa xử lý, tuổi bản ghi cũ nhất.
- **Deadlock**: PostgreSQL ghi `deadlock detected` vào log; đếm theo thời gian, kèm câu lệnh liên quan.

### 7.2 Case study: tồn kho flash sale và điểm nóng trên một aggregate

Đây là một tình huống minh hoạ, gộp các lỗi điển hình khi aggregate trở thành điểm nóng; số liệu là số minh hoạ.

**Bối cảnh.** Sau khi thiết kế lại (mục 4.1), `StockItem` là một aggregate cho mỗi SKU với `@Version`. Đợt flash sale bán 5.000 chiếc tai nghe giá 99.000 đồng lúc 12:00. Mọi đơn của đợt sale đều giữ hàng trên **cùng một** dòng `StockItem`.

```text
 12:00:00  Mở bán; khoảng 3.000 đơn mỗi giây cùng giữ hàng SKU-TAI-NGHE
 12:00:01  Mỗi giây chỉ vài chục transaction thành công; còn lại OptimisticLockException
 12:00:02  Listener tự thử lại 4 lần với backoff: lượng ghi lên dòng đó tăng gấp nhiều lần
 12:00:05  Connection pool cạn: luồng đặt hàng các sản phẩm khác cũng chờ connection
 12:00:30  Hàng nghìn đơn ở PENDING_STOCK; một phần bị huỷ sau khi hết lượt thử dù vẫn còn hàng
 12:02:00  Đội trực tắt thử lại tự động cho SKU flash sale; hệ thống ổn định dần
```

**Nguyên nhân gốc.** Thiết kế aggregate đúng về bất biến (`reserved <= onHand` cho một SKU) nhưng không phù hợp với **mẫu truy cập**: hàng nghìn người cùng ghi một aggregate trong một giây. Optimistic locking với thử lại biến tranh chấp thành **khuếch đại tải**: mỗi lần thất bại tạo thêm lần ghi. Ba yếu tố cộng hưởng: (1) không phân biệt SKU thường với SKU flash sale; (2) thử lại tự động không giới hạn tổng lượng; (3) giữ hàng dùng chung connection pool với luồng đặt hàng chính.

**Khắc phục.**

1. **Trừ tồn kho bằng câu lệnh có điều kiện** cho SKU nóng, thay vì nạp aggregate rồi lưu với version: `UPDATE stock_items SET reserved = reserved + :q WHERE sku = :sku AND on_hand - reserved >= :q`. Database thực hiện kiểm tra và cập nhật trong một bước nguyên tử trên dòng; không cần thử lại, kết quả "0 dòng" nghĩa là hết hàng. Bất biến vẫn được bảo vệ, chỉ là bởi database thay vì bởi object trong bộ nhớ.
2. **Chia tồn kho thành nhiều "ngăn"** (ví dụ 20 dòng `stock_bucket` mỗi dòng 250 chiếc) cho SKU dự kiến cực nóng, giữ hàng ở ngăn chọn ngẫu nhiên: tranh chấp chia cho 20.
3. **Giới hạn thử lại** bằng tổng ngân sách (circuit breaker trên số lần thử lại mỗi giây), và tách connection pool cho luồng giữ hàng.
4. **Hàng đợi vào cửa** cho đợt sale: nhận yêu cầu vào hàng đợi, xử lý theo tốc độ database chịu được, trả kết quả bất đồng bộ cho khách.
5. **Test tải trước đợt sale** với kịch bản một SKU, đo xung đột phiên bản và độ trễ giữ hàng.

Bài học chung: ranh giới aggregate phải đúng về **bất biến** và phù hợp với **mẫu truy cập**. Khi một aggregate là điểm nóng, giải pháp không phải là bỏ bất biến, mà là đổi cách bảo vệ nó (câu lệnh nguyên tử, chia nhỏ, xếp hàng).

## 8. Góc phỏng vấn

:::interview "Anemic domain model khác rich domain model thế nào? Giải thích aggregate và ranh giới transaction trong DDD."
Anemic: entity chỉ có dữ liệu, luật nằm rải ở service, mọi service phải nhớ kiểm tra; rich: luật nằm trong entity, value object, aggregate, object không thể ở trạng thái sai. Aggregate là cụm object có bất biến phải đúng ngay lập tức, thay đổi qua root, nạp và lưu cùng nhau, và là ranh giới transaction: một transaction một aggregate. Bốn quy tắc: bảo vệ bất biến thật, aggregate nhỏ, tham chiếu aggregate khác bằng id, nhất quán cuối cùng bên ngoài. Điểm cộng: nêu optimistic locking trên root và bẫy entity con không tăng version. Bị trừ điểm: aggregate theo quan hệ khoá ngoại.
:::

:::interview "Chọn ranh giới aggregate thế nào? Vì sao 'một transaction chỉ sửa một aggregate', và cập nhật nhiều aggregate ra sao?"
Liệt kê luật, ghi dữ liệu mỗi luật đụng tới, hỏi vi phạm vài giây có chấp nhận được và bù trừ được không; dữ liệu của luật không chấp nhận được gom vào một aggregate. Một transaction một aggregate để khoá hẹp, tránh deadlock, transaction ngắn, và tách module được. Nhiều aggregate: aggregate phát domain event, aggregate khác phản ứng trong transaction riêng (sau commit, qua outbox hoặc registry nếu không được mất), listener idempotent, có trạng thái trung gian và bù trừ; quy trình dài thì process manager. Điểm cộng: nói về điểm nóng (một SKU flash sale) và cách bảo vệ bất biến bằng câu lệnh nguyên tử.
:::

## Key takeaways

- Aggregate là cụm object có bất biến phải đúng ngay lập tức; nó là ranh giới transaction và đơn vị khoá.
- Thiết kế aggregate nhỏ, tham chiếu aggregate khác bằng id, không chứa collection không giới hạn.
- Optimistic locking chỉ bảo vệ cả cụm khi mọi thay đổi tăng version của root; dùng OPTIMISTIC_FORCE_INCREMENT khi chỉ đổi entity con.
- Domain event đặt tên ở thì quá khứ, chứa id và bản chụp giá trị, được phát sau commit; listener phải idempotent.
- Nhất quán cuối cùng cần trạng thái trung gian, bù trừ và giám sát; aggregate là điểm nóng thì đổi cách bảo vệ bất biến, không bỏ bất biến.
