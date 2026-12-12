---
id: art-solid-lsp-isp
slug: solid-lsp-isp
title: "SOLID phần 2: Liskov Substitution và Interface Segregation"
summary: "Thực chiến LSP và ISP trong Java 21 / Spring Boot 3: giữ hợp đồng hành vi bằng contract test, xử lý UnsupportedOperationException, tách Spring Data repository chỉ đọc bằng projection và tránh tách interface quá vụn."
topic: solid-clean
subtopic: "SOLID"
level: intermediate
readTimeMin: 24
tags: [solid, lsp, isp, liskov, interface-segregation, contract-test, spring-data]
updatedAt: 2026-12-12
relatedQuestions: [q-solid-clean-03, q-solid-clean-14, q-solid-clean-15]
relatedArticles: [solid-srp-ocp, solid-dip-di-ioc, java-oop-fundamentals]
---

Compiler Java kiểm tra được chữ ký method, nhưng hoàn toàn mù trước **hành vi**: một cài đặt vẫn biên dịch xanh, qua PR review, rồi làm sập batch job lúc 2 giờ sáng vì ném `UnsupportedOperationException` ở một nhánh hiếm. **Liskov Substitution (LSP)** giữ cho lời hứa của đa hình luôn trung thực, còn **Interface Segregation (ISP)** đảm bảo bạn không ép class cài đặt hay bên gọi phải gánh những lời hứa thừa. Bài này đi thẳng vào các lỗi thật trên dự án Spring Boot, cách tách cổng thanh toán, tách Spring Data repository chỉ đọc và viết contract test để bắt vi phạm ngay trong CI.

*(Đã thuộc lý thuyết hình vuông – hình chữ nhật? Bạn có thể lướt nhanh Mục 1 rồi nhảy thẳng xuống Mục 2.3 và Mục 3.2 để xem cách refactor `PaymentGateway`, viết `PaymentGatewayContract` và khóa quyền đọc bằng `Repository<T, ID>` + ArchUnit.)*

## 1. Bài toán thực tế và bản chất của LSP và ISP

### 1.1 Nỗi đau trong codebase: biên dịch xanh nhưng vỡ trên production

Trong dự án thương mại điện tử **ShopNow**, hai sự cố production liên tiếp xảy ra dù cả hai PR đều biên dịch không một cảnh báo nào:

```java
// SỰ CỐ 1: Cổng trả sau không hỗ trợ hoàn tiền tự động nhưng vẫn bị ép cài refund()
public interface PaymentGateway {
    PaymentResult charge(PaymentRequest request);
    RefundResult refund(String txId, Money amount);
    PaymentStatus status(String txId);
}

@Component
class PayLaterGateway implements PaymentGateway {
    @Override
    public RefundResult refund(String txId, Money amount) {
        throw new UnsupportedOperationException("PayLater không hoàn tiền tự động");
    }
    // ... charge() và status()
}

// SỰ CỐ 2: Job báo cáo chỉ cần đọc nhưng nhận cả JpaRepository có save/delete
@Component
class RevenueReportJob {
    private final OrderRepository orders; // extends JpaRepository<Order, Long>

    void run(YearMonth month) {
        for (Order order : orders.findDeliveredIn(month)) {
            order.setTempCalcAmount(calcRevenue(order)); // tận dụng field tạm
            orders.save(order);                          // vô tình ghi đè 12.000 đơn thật!
        }
    }
}
```

Đêm đầu tháng, job hoàn tiền cho 300 đơn huỷ dừng ngay ở đơn thứ hai dùng `PayLaterGateway` vì gặp `UnsupportedOperationException` chưa được bắt — 298 đơn phía sau bị bỏ quên đến sáng. Vài tuần sau, một lập trình viên mới bảo trì `RevenueReportJob` "tiện tay" gọi `orders.save(order)` để lưu kết quả trung gian lên entity `Order` và làm sai lệch dữ liệu 12.000 đơn đã giao. Cả hai lỗi đều không phải lỗi cú pháp; cả hai đều xuất phát từ **hợp đồng interface bị thiết kế sai**.

### 1.2 Bản chất và mô hình tư duy

- **Liskov Substitution Principle (LSP)** — do Barbara Liskov đề xuất năm 1987 và cùng Jeannette Wing hình thức hoá năm 1994 dưới tên **behavioral subtyping** (kiểu con theo hành vi): ở mọi nơi chương trình dùng kiểu cha `T`, thay bằng kiểu con `S` đều phải chạy đúng mà bên gọi không cần biết `S` là gì. Nói gọn bằng ngôn ngữ đi làm: lớp con phải giữ đúng **hợp đồng (contract)** của kiểu cha.
- **Interface Segregation Principle (ISP)**: bên gọi (client) không nên bị ép phụ thuộc vào những method nó không dùng. Thay vì một **fat interface** (interface béo nhồi đủ mọi thao tác), hãy tách thành các **role interface** (interface nhỏ đại diện cho một vai trò hoặc khả năng cụ thể).

Hai nguyên lý này đi thành một cặp không tách rời trong nhóm "hợp đồng" của SOLID (nối tiếp phần tách trách nhiệm ở [SOLID phần 1: SRP và OCP](solid-srp-ocp)):

```text
  LSP: giữ lời hứa ĐÚNG            ISP: giữ lời hứa NHỎ
  +----------------------------+   +------------------------------+
  | PaymentGateway hứa refund()|   | ReportJob chỉ cần đọc đơn    |
  | PayLater ném lỗi -> VỠ     |   | OrderRepository có save/del  |
  |                            |   | -> thừa quyền, dễ gọi nhầm   |
  +----------------------------+   +------------------------------+
                 \                              /
                  v                            v
       Tách interface theo năng lực & client (ISP) => giữ LSP
```

## 2. Liskov Substitution (LSP): giữ hợp đồng hành vi, không chỉ chữ ký

Đa hình chỉ an toàn khi mọi bản cài đặt tuân thủ cùng một bộ luật hành vi. Mục này làm rõ những gì compiler bỏ qua, các vi phạm kinh điển từ JDK tới nghiệp vụ, và cách dùng contract test để biến LSP thành hàng rào tự động trong CI.

### 2.1 Năm quy tắc hợp đồng và khoảng mù của compiler Java

Một **hợp đồng** của kiểu cha gồm ba thành phần: **precondition** (tiền điều kiện — điều bên gọi phải đảm bảo trước khi gọi, ví dụ `amount > 0`), **postcondition** (hậu điều kiện — điều method cam kết sau khi chạy, ví dụ trả mã giao dịch khác `null`), và **invariant** (bất biến — tính chất luôn đúng suốt vòng đời object, ví dụ số tiền hoàn không vượt số đã thu).

Để `S` thay thế được `T` theo LSP, `S` phải giữ 5 quy tắc:

1. **Tiền điều kiện không mạnh hơn:** `PaymentGateway.charge()` nhận mọi số tiền dương thì cài đặt con không được tự ý từ chối đơn dưới `10.000` (trừ khi hợp đồng interface đã khai báo lỗi hạn mức để bên gọi xử lý).
2. **Hậu điều kiện không yếu hơn:** interface hứa trả kết quả khác `null` khi thành công thì cài đặt con không được trả `null` ở trường hợp biên.
3. **Giữ nguyên bất biến:** `Account` cam kết số dư không âm thì lớp con `CreditAccount` cho số dư âm sẽ làm vỡ mọi hàm tính toán tin vào `Account`.
4. **Không ném exception bất ngờ:** ném `UnsupportedOperationException` hay exception riêng của SDK không có trong hợp đồng khiến bên gọi không kịp trở tay.
5. **Giữ ràng buộc lịch sử (history constraint):** kiểu cha bất biến sau khi khởi tạo thì lớp con không được thêm setter làm thay đổi trạng thái.

Nói ngắn gọn: **lớp con được quyền nhận đầu vào rộng hơn và cam kết đầu ra chặt hơn, tuyệt đối không đòi hỏi nhiều hơn hay hứa ít hơn**.

Java compiler chỉ kiểm tra giúp bạn phần chữ ký (xem thêm [OOP trong Java](java-oop-fundamentals)), còn toàn bộ phần hành vi nằm ngoài tầm mắt của nó:

| Quy tắc LSP | Compiler kiểm tra? | Cơ chế thực tế |
|---|---|---|
| Kiểu trả về cùng kiểu hoặc kiểu con (covariant return) | Có | Lỗi biên dịch ngay |
| Không ném **checked exception** rộng hơn | Có | Lỗi biên dịch ngay |
| Không thu hẹp phạm vi truy cập (`public` → `protected`) | Có | Lỗi biên dịch ngay |
| Không ném **unchecked exception** mới (`RuntimeException`) | **Không** | Chỉ lộ lúc chạy |
| Precondition, postcondition, invariant | **Không** | Phải khóa bằng Javadoc + contract test |
| Tác dụng phụ (gọi mạng, ghi DB, thay đổi state ngầm) | **Không** | Phải kiểm chứng qua review & test |

### 2.2 Vi phạm kinh điển: từ JDK đến cổng thanh toán ShopNow

Đi phỏng vấn, ví dụ sách giáo khoa `Square extends Rectangle` chỉ là điểm khởi đầu: `Square` ghi đè `setWidth()` để đổi luôn `height`, phá vỡ bất biến "đổi chiều rộng không ảnh hưởng chiều cao" khiến code gọi `setWidth(5); setHeight(4)` kỳ vọng diện tích `20` lại nhận `16`. Nhưng trong thực tế Java backend, bạn gặp những ví dụ đắt giá hơn nhiều:

- **`java.util.Stack extends Vector` (từ JDK 1.0):** vì kế thừa `Vector` để tái dùng code mảng động, `Stack` bị lộ cả `add(index, e)` và `remove(index)`, cho phép chèn phần tử vào giữa ngăn xếp. Chính Javadoc hiện đại khuyên dùng `Deque` (`ArrayDeque`) thay thế.
- **`java.sql.Timestamp extends java.util.Date`:** `Timestamp` thêm phần nano giây và ghi đè `equals` khiến `date.equals(timestamp)` có thể khác `timestamp.equals(date)` — phá tính đối xứng của `Object.equals`. Đưa lẫn hai kiểu vào `HashSet` tạo ra bug phụ thuộc thứ tự cực khó lần.
- **`Collections.unmodifiableList` và `List.of` (Java 9+):** gọi `add()` ném `UnsupportedOperationException`. Vậy JDK có vi phạm LSP không? Xét nghiêm theo hợp đồng thì **không**: Javadoc của `java.util.List` ghi rõ các thao tác chỉnh sửa là *"optional operation"* được phép ném `UnsupportedOperationException`. Nhưng đó là một **đánh đổi có chủ đích** của JDK để tránh nhân đôi số interface (trái với Kotlin tách hẳn `List` chỉ đọc và `MutableList`), cái giá là lỗi chỉ nổ lúc chạy thay vì lúc biên dịch.
- **Cổng thanh toán ShopNow:** khác với `List` của JDK, `PaymentGateway.refund()` hứa hoàn tiền được với mọi cổng. Sơ đồ dưới đây tái hiện chính xác cách một cài đặt phá hợp đồng làm sập cả batch job:

```flow
title: Một cài đặt phá hợp đồng làm dừng cả batch hoàn tiền
actors: RefundJob, PaymentGateway, MomoGateway, PayLaterGateway
RefundJob -> PaymentGateway: refund(đơn #1, 450.000) | Job tin mọi cổng đều hoàn tiền được.
PaymentGateway -> MomoGateway: refund(...)
MomoGateway --> RefundJob: RefundResult.Success
RefundJob -> PaymentGateway: refund(đơn #2, 1.200.000) | Đơn dùng cổng trả sau.
PaymentGateway -> PayLaterGateway: refund(...)
PayLaterGateway -x RefundJob: UnsupportedOperationException | Phá hợp đồng: hứa ít hơn interface.
RefundJob -> RefundJob: exception không được bắt, job dừng | 298 đơn còn lại bị bỏ lửng.
note: Tách hoàn tiền sang RefundCapable để compiler và routing xử lý minh bạch
```

Mỗi khi thấy `throw new UnsupportedOperationException()` hoặc thân method override rỗng trong code do chính team viết, đó gần như chắc chắn là báo động đỏ: interface đang hứa quá nhiều.

### 2.3 Refactor cổng thanh toán và khóa LSP bằng Contract Test

**Sau khi refactor**, `PaymentGateway` chỉ giữ đúng những thao tác mà **100% cổng thanh toán** đều hỗ trợ, kèm Javadoc nêu rõ hợp đồng. Hoàn tiền tự động được tách thành khả năng riêng `RefundCapable`:

```java
/** Hợp đồng: amount > 0; trả Success/Declined/Pending (không bao giờ null);
 *  lỗi mạng/timeout phải dịch sang PaymentUnavailableException. */
public interface PaymentGateway {
    String providerId();
    PaymentResult charge(PaymentRequest request);
    PaymentStatus status(String transactionId);
}

/** Chỉ cổng hỗ trợ hoàn tiền tự động mới cài. Hợp đồng: idempotent theo key. */
public interface RefundCapable {
    RefundResult refund(String transactionId, Money amount, String idempotencyKey);
}

@Component
class MomoGateway implements PaymentGateway, RefundCapable { /* cài đủ cả hai */ }

@Component
class PayLaterGateway implements PaymentGateway { /* không hứa điều không làm được */ }
```

`RefundService` định tuyến rõ ràng một lần duy nhất theo **khả năng** (`RefundCapable`), không bắt exception và không kiểm tra tên class cụ thể (`PayLaterGateway`):

```java
@Service
public class RefundService {
    private final Map<String, PaymentGateway> gateways;
    private final ManualRefundQueue manualQueue;

    public RefundService(List<PaymentGateway> gatewayList, ManualRefundQueue manualQueue) {
        this.gateways = gatewayList.stream()
            .collect(Collectors.toUnmodifiableMap(PaymentGateway::providerId, g -> g));
        this.manualQueue = manualQueue;
    }

    public RefundOutcome refund(Order order) {
        PaymentGateway gateway = gateways.get(order.paymentProvider());
        if (gateway instanceof RefundCapable refundable) {
            RefundResult result = refundable.refund(
                order.transactionId(), order.paidAmount(), "refund-" + order.id());
            return RefundOutcome.automatic(result);
        }
        manualQueue.enqueue(order); // đường đi chủ đích cho cổng không hỗ trợ tự động
        return RefundOutcome.manual();
    }
}
```

Điểm cần chú ý ở đây là `instanceof RefundCapable` **không** phải dấu hiệu xấu như `instanceof PayLaterGateway`: nó kiểm tra một **khả năng** khai báo bằng kiểu, nên sau này thêm `CodGateway` hay `BankTransferGateway`, `RefundService` không phải sửa một dòng nào. Tham số `idempotencyKey` cũng là một hậu điều kiện cốt lõi để batch job chạy lại không hoàn tiền hai lần.

Để không ai vô tình phá hợp đồng khi thêm cổng mới (hay khi viết in-memory fake cho test), hãy viết **contract test** — một lớp test trừu tượng mô tả hợp đồng của interface và bắt buộc mọi cài đặt đều kế thừa chạy lại:

```java
public abstract class PaymentGatewayContract {
    protected abstract PaymentGateway gateway();
    protected abstract void simulateTimeout();

    @Test
    void successfulChargeReturnsNonBlankTransactionId() {
        PaymentResult result = gateway().charge(PaymentRequest.of(UUID.randomUUID(), Money.vnd(450_000)));
        assertThat(result).isInstanceOf(PaymentResult.Success.class);
        assertThat(((PaymentResult.Success) result).transactionId()).isNotBlank();
    }

    @Test
    void timeoutAlwaysTranslatesToPaymentUnavailable() {
        simulateTimeout();
        assertThatThrownBy(() -> gateway().charge(PaymentRequest.of(UUID.randomUUID(), Money.vnd(1_000))))
            .isInstanceOf(PaymentUnavailableException.class);
    }
}

class MomoGatewayContractTest extends PaymentGatewayContract {
    @RegisterExtension
    static WireMockExtension momo = WireMockExtension.newInstance().build();

    @Override
    protected PaymentGateway gateway() {
        return new MomoGateway(new MomoClient(momo.baseUrl(), "test-key"));
    }

    @Override
    protected void simulateTimeout() {
        momo.stubFor(any(anyUrl()).willReturn(ok().withFixedDelay(10_000)));
    }
}
```

`RefundCapable` cũng có bộ `RefundCapableContract` riêng (hoàn đủ, hoàn một phần, gọi lại cùng `idempotencyKey` không hoàn hai lần, hoàn vượt số đã thu bị từ chối). Khi dự án có cả `PostgresOrderRepository` và `InMemoryOrderRepository`, chạy chung một `OrderRepositoryContract` đảm bảo bản fake hành xử giống hệt DB thật.

Một bẫy LSP tinh vi nữa trong Java là **kế thừa class cụ thể rồi thêm field vào `equals`**: `DiscountedPrice extends Price` thêm `discountCode` sẽ làm `price.equals(discounted)` khác `discounted.equals(price)`. Cách phòng gọn nhất trong Java 21 theo thứ tự ưu tiên: dùng **composition** (`DiscountedPrice` chứa `Price` thay vì `extends`), dùng **`record`** cho value object (`record` mặc định `final` và sinh `equals` đủ field), hoặc đánh dấu class **`final`** nếu không chủ đích cho kế thừa. Kiểm chứng nhanh bằng 1 dòng `EqualsVerifier.forClass(Price.class).verify()` trong JUnit. *(Ngoại lệ: với entity JPA dùng Hibernate proxy, cách viết `equals` cần xử lý proxy riêng — xem [Proxy pattern](proxy-pattern)).*

## 3. Interface Segregation (ISP): thiết kế interface theo nhu cầu client

Nếu LSP nhìn từ phía **bản cài đặt** (đừng phá lời hứa), thì ISP nhìn từ phía **bên gọi** (chỉ đưa cho client đúng lời hứa nó cần).

### 3.1 Bốn cái giá của fat interface và sự cố job báo cáo

Nhồi mọi thao tác vào một interface lớn như `OrderRepository extends JpaRepository<Order, Long>` hoặc `OrderApi` 18 method tạo ra bốn vấn đề rõ rệt:

1. **Quyền thừa:** job chỉ cần đọc doanh thu lại cầm sẵn `save()`, `delete()`, `deleteAllInBatch()` trong tay.
2. **Phụ thuộc thừa:** sửa chữ ký một method ghi vẫn buộc các module chỉ đọc phải biên dịch và kiểm thử lại.
3. **Unit test cồng kềnh:** mock một interface 20 method chỉ để kiểm tra một service gọi đúng 2 method.
4. **Ép cài đặt giả vờ:** cài đặt không làm được hết mọi method đành ném `UnsupportedOperationException` → đẩy thẳng sang vi phạm LSP.

Sơ đồ dưới đây minh hoạ lại sự cố 12.000 đơn hàng ở Mục 1.1 khi `RevenueReportJob` nhận `OrderRepository` đầy đủ:

```flow
title: Fat repository cho phép job chỉ đọc vô tình ghi đè dữ liệu thật
actors: RevenueReportJob, OrderRepository, Database
RevenueReportJob -> OrderRepository: findDeliveredIn(tháng 10) | Nhu cầu thật của job: chỉ đọc.
OrderRepository --> RevenueReportJob: 12.000 thực thể Order
RevenueReportJob -> RevenueReportJob: gán kết quả tính tạm vào field của Order | Tái dùng field trên entity.
RevenueReportJob -> OrderRepository: save(order) x 12.000 | Fat interface mở sẵn save(), compiler không chặn.
OrderRepository -> Database: UPDATE orders ... | Sửa hỏng dữ liệu thật trên production.
note: Dùng OrderReader chỉ có hàm đọc và trả projection record: dòng save() không biên dịch nổi
```

### 3.2 Refactor Spring Data Repository chỉ đọc và API nội bộ

Spring Data JPA cho phép bạn kế thừa marker interface `org.springframework.data.repository.Repository<T, ID>` thay vì `JpaRepository`. Khi đó repository **chỉ tồn tại đúng những method bạn tự khai báo** — không hề có `save()` hay `delete()`:

```java
// Projection record: chỉ chứa đúng cột cần tính doanh thu, không phải @Entity
public record OrderRevenueRow(Long orderId, Instant deliveredAt, BigDecimal totalAmount) {}

// Role interface chỉ đọc cho báo cáo
public interface OrderReader extends Repository<Order, Long> {
    @Query("""
        select new vn.shopnow.order.OrderRevenueRow(o.id, o.deliveredAt, o.totalAmount)
        from Order o
        where o.status = :status and o.deliveredAt between :from and :to
        """)
    List<OrderRevenueRow> findDeliveredRows(OrderStatus status, Instant from, Instant to);
}

@Component
class RevenueReportJob {
    private final OrderReader orders; // không có save() hay delete() trên kiểu này

    RevenueReportJob(OrderReader orders) {
        this.orders = orders;
    }

    @Transactional(readOnly = true)
    public RevenueReport run(YearMonth month) {
        Instant from = month.atDay(1).atStartOfDay(VN).toInstant();
        Instant to = month.plusMonths(1).atDay(1).atStartOfDay(VN).toInstant();
        return RevenueReport.from(month, orders.findDeliveredRows(OrderStatus.DELIVERED, from, to));
    }
}
```

Ba lớp bảo vệ phối hợp với nhau trong đoạn code trên:

- **Lớp 1 — Kiểu biên dịch (`OrderReader`):** compiler loại bỏ hoàn toàn khả năng gọi `save()` hay `delete()`.
- **Lớp 2 — Projection (`OrderRevenueRow`):** job không cầm JPA entity managed trong tay nên kể cả dirty checking của Hibernate cũng không có gì để ghi ngược xuống DB.
- **Lớp 3 — `@Transactional(readOnly = true)`:** Hibernate chuyển flush mode sang `MANUAL` và mở đường định tuyến sang read replica ở tầng datasource.

Khóa cứng quy tắc này trong CI bằng một bài test ArchUnit để không ai trong package `report` vô tình inject nhầm `OrderRepository` đầy đủ:

```java
@AnalyzeClasses(packages = "vn.shopnow")
class ReportIsolationArchTest {
    @ArchTest
    static final ArchRule reportOnlyUsesReadOnlyRepository = noClasses()
        .that().resideInAPackage("..report..")
        .should().dependOnClassesThat().haveSimpleName("OrderRepository");
}
```

Tư duy tương tự áp dụng cho **API nội bộ giữa các module**: thay vì một `OrderApi` 18 method dùng chung, tách theo **nhóm client** (một `@Service` duy nhất vẫn có thể cài đặt cả ba role interface):

```java
public interface OrderQueries {
    OrderView getOrder(OrderId id);
    List<OrderSummary> ordersOf(CustomerId customer, Pageable page);
}

public interface CustomerOrderCommands {
    OrderId place(PlaceOrderCommand command);
    void cancelOwnOrder(OrderId id, CustomerId requester);
}

public interface SupportOrderCommands {
    void cancelByStaff(OrderId id, String reason, StaffId staff);
    void changeShippingAddress(OrderId id, Address address, StaffId staff);
}

@Service
class OrderFacade implements OrderQueries, CustomerOrderCommands, SupportOrderCommands {
    // Điều phối các service bên trong; controller khách không thể gọi nhầm hàm của CSKH
}
```

Controller phía khách hàng chỉ inject `OrderQueries` và `CustomerOrderCommands`; cổng CSKH nội bộ inject `OrderQueries` và `SupportOrderCommands`. Đây cũng là bước đệm nhẹ nhàng cho việc tách đọc/ghi (CQRS) mà chưa cần hạ tầng phức tạp.

:::tip Bắt đầu thiết kế interface từ câu hỏi nào?
Đừng bắt đầu từ câu hỏi *"Class cài đặt này làm được những gì?"*. Hãy hỏi **"Bên gọi cụ thể này cần làm đúng những việc gì?"**. Một implementation class cài 2–3 role interface là hoàn toàn bình thường trong Java.
:::

## 4. Bẫy thường gặp và over-engineering

### 4.1 Tin rằng "biên dịch xanh là thay thế được"

- **Triệu chứng:** Thêm một cài đặt mới cho `PaymentGateway` hoặc `OrderRepository`, PR qua build xanh nhưng nổ lỗi bất ngờ trên production hoặc staging ở nhánh timeout/dữ liệu rỗng.
- **Nguyên nhân:** Chỉ dựa vào compiler kiểm tra chữ ký, bỏ qua các cam kết hành vi (giá trị `null`, dịch exception, tính idempotent).
- **Cách phát hiện:** Rà các interface có từ 2 cài đặt trở lên nhưng mỗi cài đặt lại viết một bộ unit test rời rạc, không có lớp test chung.
- **Cách sửa:** Ghi rõ hợp đồng trên Javadoc của interface và gom toàn bộ ca kiểm thử hành vi cốt lõi vào một lớp abstract contract test.

### 4.2 Rải `instanceof` theo cài đặt cụ thể khắp service

- **Triệu chứng:** Khắp codebase xuất hiện `if (gateway instanceof PayLaterGateway) { ... } else if (gateway instanceof CodGateway) { ... }`. Mỗi lần thêm cổng mới phải đi tìm và sửa 4–5 chỗ.
- **Nguyên nhân:** Interface ban đầu hứa những thao tác không phải cổng nào cũng làm được, buộc bên gọi phải tự kiểm tra kiểu cụ thể để né lỗi.
- **Cách phát hiện:** Tìm `instanceof` trỏ vào tên class cụ thể (thay vì interface khả năng) ở tầng service.
- **Cách sửa:** Tách khả năng tuỳ chọn thành role interface (`RefundCapable`), hoặc để một registry trả về `Optional<RefundCapable>` thay vì ép service đoán kiểu.

### 4.3 Tách interface quá vụn — mỗi method một interface

- **Triệu chứng:** Codebase mọc ra `FindOrderByIdPort`, `FindOrderByCodePort`, `SaveOrderPort`, `DeleteOrderPort`; một service đơn giản phải inject 7–8 interface nhỏ chỉ để làm việc với cùng một bảng `orders`.
- **Nguyên nhân:** Hiểu máy móc ISP là "mỗi interface chỉ có 1 method" thay vì gom theo vai trò của nhóm client.
- **Cách phát hiện:** Nhiều interface nhỏ luôn luôn được inject đi kèm cùng nhau trong cùng một constructor của các service.
- **Cách sửa:** Gom lại theo vai trò gắn kết của bên gọi (`OrderQueries`, `OrderRepository`) — chỉ tách khi thực sự có hai nhóm client với nhu cầu hoặc quyền khác nhau.

:::pitfall Kế thừa class cụ thể để "tái dùng" một phần
Viết `CachedOrderRepository extends JpaOrderRepository` rồi chỉ override vài hàm `find*` để gắn cache là một bẫy LSP rất phổ biến: các method khác không override vẫn đọc DB mới nhất trong khi hàm có cache trả dữ liệu cũ, phá hậu điều kiện "đọc thấy dữ liệu vừa ghi". Hãy dùng **composition / Decorator** cùng cài một interface và ghi rõ độ trễ dữ liệu trong hợp đồng.
:::

## 5. Trade-off và khi nào không dùng

Tách interface và viết contract test giúp đa hình an toàn và thu hẹp bán kính ảnh hưởng, nhưng cũng tăng số lượng kiểu cần quản lý. Bảng dưới giúp bạn giữ điểm cân bằng thực dụng:

| Nguyên lý | Không áp dụng | Áp dụng vừa đủ (mục tiêu) | Áp dụng quá đà (over-engineering) |
|---|---|---|---|
| **LSP** | Override ném `UnsupportedOperationException`, kế thừa bừa bãi để tái dùng code | Tách khả năng tuỳ chọn, ưu tiên composition/`record`, chạy contract test chung | Cấm tuyệt đối mọi kế thừa kể cả nơi framework/domain thực sự cần |
| **ISP** | Một fat interface cho mọi client (báo cáo dùng chung `JpaRepository` ghi/xoá) | Tách role interface theo nhóm client (`OrderReader`, `RefundCapable`, `OrderQueries`) | Mỗi method một interface, constructor inject 8 port cho cùng một bảng |

**Khi nào KHÔNG cần tách thêm interface:**
- Module chỉ có **duy nhất một nhóm client** và interface hiện tại đã nhỏ gọn (3–5 method cùng phục vụ một vai trò).
- Toàn bộ các bản cài đặt đều hỗ trợ đầy đủ 100% method trong interface mà không có ngoại lệ nào.

Cây quyết định nhanh khi thiết kế hoặc refactor interface:

```text
Cài đặt ném UnsupportedOperation?     -> tách thành role interface
Client chỉ đọc thấy save()/delete()?  -> OrderReader + projection
Muốn tái dùng code của class khác?    -> composition, không extends
Interface có >= 2 cài đặt (+ fake)?   -> viết contract test chung
1 client, 1 cài đặt, interface gọn?   -> giữ nguyên, không tách thêm
```

## 6. Checklist khi Review PR

Dùng nhanh 5 dấu hiệu sau khi review PR có liên quan đến kế thừa hoặc interface:

- **Có `throw new UnsupportedOperationException()` hay thân method override rỗng không?** Nếu có trong code nội bộ của team, đề nghị tách khả năng đó sang role interface riêng.
- **Có `instanceof` kiểm tra class cụ thể ở tầng service không?** Đây là triệu chứng LSP bị vỡ; kiểm tra xem có thay được bằng đa hình hoặc role interface không.
- **Job báo cáo hoặc màn hình chỉ đọc có đang inject `JpaRepository` không?** Đề nghị chuyển sang interface kế thừa `Repository<T, ID>` trả projection `record` kèm `@Transactional(readOnly = true)`.
- **PR thêm bản cài đặt mới cho một interface quan trọng (gateway, repository) có chạy qua contract test chung chưa?** Nếu chưa có contract test, đây là lúc tốt nhất để tạo.
- **PR có dùng `extends` một class cụ thể chứa state/logic chỉ để dùng ké vài hàm tiện ích không?** Đề nghị đổi sang composition hoặc `record`/`final` để tránh bẫy `equals` và bất biến.

## 7. Góc phỏng vấn

:::interview "Nguyên lý Liskov (LSP) là gì? Cho ví dụ vi phạm LSP thực tế và cách phát hiện."
LSP yêu cầu ở mọi nơi dùng kiểu cha `T`, thay bằng kiểu con `S` chương trình vẫn chạy đúng — nghĩa là `S` phải giữ trọn **hợp đồng hành vi**: không đòi tiền điều kiện mạnh hơn, không hứa hậu điều kiện yếu hơn, giữ nguyên bất biến và không ném exception ngoài hợp đồng.

- **Ví dụ thực tế:** `PaymentGateway` khai báo `refund()`, cổng `PayLaterGateway` cài bằng `throw new UnsupportedOperationException()`, khiến batch hoàn tiền dừng giữa chừng. Trong JDK: `Stack extends Vector` lộ `add(index, e)` phá bất biến ngăn xếp; `Timestamp extends Date` phá tính đối xứng của `equals`.
- **Cách phát hiện:** `instanceof` theo class cụ thể rải ở nơi gọi, method override rỗng hoặc ném unsupported, và bộ **contract test** chung fail khi chạy với cài đặt con.
- **Cách sửa:** tách khả năng tuỳ chọn sang role interface (`RefundCapable`), ưu tiên composition thay kế thừa.

**Follow-up hay gặp:**
- *"Contract test cho một interface repository viết ra sao?"* → Tạo lớp `abstract class OrderRepositoryContract` chứa các test hành vi (`saveThenFindById`, `findMissingReturnsEmpty`, `optimisticLockRejectsStaleUpdate`) với abstract method `protected abstract OrderRepository repository()`. Cả `PostgresOrderRepositoryTest` (Testcontainers) và `InMemoryOrderRepositoryTest` đều kế thừa để đảm bảo bản fake hành xử giống hệt DB thật.
- *"Vì sao ưu tiên composition hơn inheritance?"* → Kế thừa ràng buộc chặt vào cấu trúc nội bộ lớp cha (phá đóng gói, dễ vỡ `equals` và bất biến khi lớp cha đổi), còn composition chỉ phụ thuộc vào hợp đồng công khai và thay đổi hành vi linh hoạt lúc runtime.

**Bị trừ điểm:** chỉ kể ví dụ `Square extends Rectangle` mà không nêu được dấu hiệu nhận biết hay ví dụ thực tế trong dự án Java/Spring.
:::

:::interview "Lớp con ném `UnsupportedOperationException` có luôn vi phạm LSP không? So sánh `Collections.unmodifiableList` với cổng thanh toán."
Phải xét theo **hợp đồng của kiểu cha**:

- **Cổng thanh toán `PayLaterGateway`:** nếu `PaymentGateway.refund()` hứa hoàn tiền được mà cài đặt con ném `UnsupportedOperationException`, đó là **vi phạm LSP**. Cách sửa đúng là tách `RefundCapable` để compiler chặn lời gọi sai và luồng hoàn tiền có nhánh xử lý tay rõ ràng.
- **`Collections.unmodifiableList` / `List.of` trong JDK:** Javadoc của `java.util.List` ghi rõ `add`/`remove` là **"optional operation"** được phép ném `UnsupportedOperationException`, nên về hình thức không phá hợp đồng đã viết. Tuy nhiên cái giá là lỗi chỉ lộ lúc chạy vì kiểu `List` không phân biệt đọc/ghi (khác với Kotlin tách `List` và `MutableList`).

**Follow-up hay gặp:**
- *"Nếu `RefundService` dùng `if (gateway instanceof RefundCapable)` thì có vi phạm LSP/OCP không?"* → Không, miễn là kiểm tra **khả năng** (role interface) đúng một lần tại điểm định tuyến và có nhánh nghiệp vụ rõ (chuyển hàng đợi xử lý tay), thay vì kiểm tra class cụ thể (`PayLaterGateway`).

**Bị trừ điểm:** kết luận máy móc mọi `UnsupportedOperationException` đều vi phạm LSP mà không xét hợp đồng, hoặc sửa bằng `instanceof` rải khắp nơi.
:::

:::interview "Interface 'béo' (fat interface) gây hại gì? Bạn áp dụng ISP cho Spring Data repository và gateway thế nào?"
Interface béo gây bốn tác hại: trao **quyền thừa** (job báo cáo gọi nhầm `save`), tạo **phụ thuộc thừa** (đổi hàm ghi ảnh hưởng bên đọc), làm **test nặng** vì phải mock nhiều method không dùng, và **ép cài đặt giả vờ hỗ trợ** mọi thứ dẫn tới vi phạm LSP.

- **Với Spring Data:** thay vì inject `JpaRepository` cho job báo cáo, tạo `interface OrderReader extends Repository<Order, Long>` chỉ khai báo đúng query cần thiết, trả projection `record` và gắn `@Transactional(readOnly = true)`.
- **Với Gateway / API nội bộ:** tách khả năng tuỳ chọn (`RefundCapable`) và tách API theo vai trò client (`OrderQueries`, `CustomerOrderCommands`, `SupportOrderCommands`); một `@Service` có thể cài nhiều role interface cùng lúc.

**Follow-up hay gặp:**
- *"Làm sao đảm bảo trong team không ai ở package báo cáo vô tình inject lại `OrderRepository`?"* → Viết test ArchUnit chặn `..report..` phụ thuộc `OrderRepository` chạy trong CI, kết hợp dùng DB user chỉ có quyền `SELECT` cho job báo cáo ở staging/production.
- *"ISP liên quan trực tiếp gì tới LSP?"* → Khi tách interface theo khả năng thật và nhu cầu client (ISP), bản cài đặt không còn bị ép cài những method nó không hỗ trợ, loại bỏ nguyên nhân phổ biến nhất gây vi phạm LSP.

**Bị trừ điểm:** tách vụn mỗi method thành một interface riêng khiến constructor inject tràn lan.
:::

## Key takeaways

- LSP là hợp đồng hành vi: lớp con không đòi tiền điều kiện mạnh hơn, không hứa hậu điều kiện yếu hơn, giữ bất biến và không ném lỗi ngoài hợp đồng.
- Compiler Java chỉ kiểm tra chữ ký; hành vi phải được khóa tự động bằng contract test chạy chung cho mọi cài đặt và cả bản fake.
- Ném `UnsupportedOperationException` trong code nội bộ là tín hiệu interface hứa quá nhiều; hãy tách khả năng tuỳ chọn thành role interface.
- ISP bảo vệ bên gọi khỏi quyền và phụ thuộc thừa; trong Spring Data, dùng `Repository<T, ID>` kèm projection `record` cho luồng chỉ đọc.
- Ưu tiên composition, `record` và class `final` thay vì kế thừa class cụ thể để tái dùng code; tránh tách vụn mỗi method một interface.
