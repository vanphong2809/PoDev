---
id: art-solid-lsp-isp
slug: solid-lsp-isp
title: "SOLID phần 2: Liskov Substitution và Interface Segregation"
summary: "LSP là hợp đồng hành vi giữa lớp cha và lớp con: tiền điều kiện, hậu điều kiện, bất biến; vi phạm điển hình trong JDK và nghiệp vụ; contract test; ISP tách interface theo client, áp dụng với Spring Data."
topic: solid-clean
subtopic: "SOLID"
level: intermediate
readTimeMin: 24
tags: [solid, lsp, isp, liskov, interface-segregation, contract-test, spring-data]
updatedAt: 2026-11-13
relatedQuestions: [q-solid-clean-03, q-solid-clean-14, q-solid-clean-15]
relatedArticles: [solid-srp-ocp, solid-dip-di-ioc, java-oop-fundamentals]
---

Compiler kiểm tra được chữ ký: lớp con có đủ method, kiểu trả về khớp. Compiler **không** kiểm tra được hành vi: lớp con có giữ đúng lời hứa của lớp cha không. Liskov Substitution nói về lời hứa đó; Interface Segregation nói về việc đừng bắt ai hứa những điều họ không làm được. Hai nguyên lý này là "nhóm hợp đồng" của SOLID, và vi phạm của chúng thường không lộ ra lúc biên dịch mà lúc chạy, ở một nhánh hiếm gặp, trên production. Phỏng vấn Middle hay hỏi "cho ví dụ vi phạm LSP"; câu trả lời được đánh giá cao vượt qua ví dụ hình vuông, hình chữ nhật để chỉ ra một vi phạm trong code thật.

## 1. Tổng quan: LSP và ISP là gì và tại sao cần

Mục này trả lời: đa hình có thể "lừa" người dùng thế nào, và hai nguyên lý giữ cho nó trung thực ra sao.

### 1.1 Vấn đề cần giải quyết

Hai sự cố ở **ShopNow**:

- **Hoàn tiền thất bại giữa chừng.** Interface `PaymentGateway` có ba method: `charge`, `refund`, `status`. Cổng thanh toán "trả sau" mới tích hợp không hỗ trợ hoàn tiền tự động, nên cài đặt `refund()` bằng `throw new UnsupportedOperationException()`. Luồng hoàn tiền vẫn gọi `gateway.refund()` cho mọi đơn, vì theo interface thì mọi cổng đều hoàn tiền được. Một đêm, job hoàn tiền cho 300 đơn huỷ dừng ở đơn đầu tiên dùng cổng trả sau; 299 đơn còn lại không được hoàn, khách phản ánh suốt sáng hôm sau.
- **Job báo cáo ghi nhầm dữ liệu.** Job tính doanh thu nhận `OrderRepository` đầy đủ (đọc, ghi, xoá) vì đó là interface duy nhất có sẵn. Một lập trình viên mới "tiện tay" gọi `save()` để lưu kết quả trung gian vào đơn hàng; job chạy trên dữ liệu thật và sửa 12.000 đơn.

Cả hai đều biên dịch được, đều qua review, vì kiểu dữ liệu không nói sai: chỉ có **hợp đồng** bị phá vỡ.

### 1.2 LSP và ISP là gì

- **Liskov Substitution Principle (LSP)**: nếu `S` là kiểu con của `T`, thì ở mọi nơi chương trình dùng `T`, thay bằng một object `S` không làm chương trình sai. Barbara Liskov phát biểu ý này năm 1987; cùng Jeannette Wing, bà đưa ra định nghĩa hình thức năm 1994 với tên gọi **behavioral subtyping** (kiểu con theo hành vi).
- **Interface Segregation Principle (ISP)**: client không nên bị buộc phụ thuộc vào method nó không dùng. Thay vì một interface "béo", có nhiều interface nhỏ theo nhu cầu của từng nhóm client.

Hình dung một hãng taxi cam kết "xe nào tới cũng chở được 4 khách và hành lý". Nếu hãng gửi tới một xe máy với lời xin lỗi "không chở được hành lý", cam kết đã bị phá, dù xe máy vẫn là phương tiện của hãng (vi phạm LSP). Ngược lại, khách chỉ cần đi một người không nên bị bắt ký hợp đồng thuê cả xe tải (vi phạm ISP). Phép so sánh dừng ở chỗ: trong code, "cam kết" thường không được viết ra ở đâu ngoài tên method và tài liệu, nên phải chủ động làm rõ.

```text
 LSP: lớp con giữ đúng lời hứa của lớp cha      ISP: client chỉ thấy lời hứa nó cần
   PaymentGateway hứa: refund() hoàn tiền          ReportJob cần: đọc đơn hàng
   PayLaterGateway: refund() ném lỗi  -> phá hứa   OrderRepository: đọc + ghi + xoá -> thừa
```

### 1.3 Dùng để làm gì

- **LSP**: đánh giá một quan hệ kế thừa hoặc một cài đặt interface có đúng không; viết contract test chung cho mọi cài đặt; quyết định dùng kế thừa hay composition.
- **ISP**: thiết kế interface cho repository, gateway, API nội bộ; giảm phụ thuộc thừa; làm test gọn hơn vì chỉ phải giả lập ít method.
- **Cả hai**: giữ đa hình an toàn, để code gọi qua interface không phải `instanceof` hay `try/catch` cho từng loại cài đặt.

### 1.4 Vì sao áp dụng (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Một interface lớn cho mọi cài đặt | Ít interface | Cài đặt phải giả vờ hỗ trợ thứ không có; client thấy thứ không cần | Mọi cài đặt thật sự làm được mọi thứ |
| **Interface nhỏ theo khả năng và theo client** | Cài đặt chỉ hứa điều làm được; client phụ thuộc tối thiểu | Nhiều interface hơn | Khả năng khác nhau giữa các cài đặt; nhiều loại client |
| Kế thừa để dùng lại code | Ít code | Dễ phá hợp đồng của lớp cha | Quan hệ "là một" thật, lớp cha thiết kế để kế thừa |

**Khi nào không nên tách interface:** chỉ có một client và một cài đặt, interface nhỏ gọn sẵn; tách thêm chỉ tạo tầng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [SOLID phần 1: SRP và OCP](solid-srp-ocp), [OOP trong Java](java-oop-fundamentals) (overriding, kế thừa).

- **Mục 2**: thuật ngữ (hợp đồng, tiền điều kiện, hậu điều kiện, bất biến...).
- **Mục 3**: các quy tắc của LSP, những gì compiler kiểm tra và không kiểm tra, vi phạm điển hình trong JDK, cách phát hiện; ISP và quan hệ giữa hai nguyên lý (có sơ đồ động).
- **Mục 4**: tách khả năng hoàn tiền khỏi `PaymentGateway`, contract test cho mọi cổng, repository chỉ đọc với Spring Data, tách API đọc và ghi.
- **Mục 5–6**: bẫy và cách chọn.
- **Mục 7**: trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Hợp đồng (contract)** | Những gì một kiểu hứa với nơi dùng: điều kiện đầu vào, kết quả, bất biến | `refund()` hoàn tiền hoặc báo lỗi kỹ thuật |
| **Precondition** (tiền điều kiện) | Điều nơi gọi phải bảo đảm trước khi gọi | `amount > 0` |
| **Postcondition** (hậu điều kiện) | Điều method bảo đảm sau khi chạy xong | Trả về mã giao dịch hoàn tiền |
| **Invariant** (bất biến) | Điều luôn đúng với mọi object hợp lệ | Số tiền đã hoàn không vượt số đã thu |
| **Behavioral subtyping** | Kiểu con theo hành vi: giữ hợp đồng, không chỉ giữ chữ ký | Định nghĩa hình thức của LSP |
| **Fat interface** | Interface nhiều method phục vụ nhiều nhóm client khác nhau | `OrderRepository` vừa đọc vừa ghi vừa xoá |
| **Role interface** | Interface nhỏ mô tả một vai trò của client | `OrderReader`, `Refundable` |
| **Contract test** | Bộ test chung chạy trên mọi cài đặt của một interface | `PaymentGatewayContract` |

**Mô hình tư duy:** đa hình là lời hứa "gọi qua interface thì cài đặt nào cũng được". LSP giữ cho lời hứa đó **đúng**; ISP giữ cho lời hứa đó **nhỏ**, để dễ giữ.

## 3. Cơ chế hoạt động

Mục này đi qua các quy tắc cụ thể của LSP, những gì Java kiểm tra giúp bạn và những gì không, các vi phạm điển hình, cách phát hiện, rồi tới ISP.

### 3.1 Các quy tắc của LSP

Định nghĩa của Liskov và Wing quy về một số quy tắc kiểm tra được khi viết lớp con hoặc cài đặt interface:

1. **Tiền điều kiện không được mạnh hơn.** Nếu `PaymentGateway.charge()` chấp nhận mọi số tiền dương, một cài đặt không được từ chối số tiền dưới 10.000 (trừ khi hợp đồng của interface đã nói "có thể từ chối vì hạn mức" và nơi gọi đã xử lý trường hợp đó).
2. **Hậu điều kiện không được yếu hơn.** Nếu interface hứa `charge()` trả về mã giao dịch khác `null` khi thành công, một cài đặt không được trả `null` "khi không cần".
3. **Bất biến của kiểu cha phải được giữ.** Nếu mọi `Account` bảo đảm số dư không âm, lớp con `CreditAccount` cho phép âm là phá bất biến; người dùng `Account` sẽ tính sai.
4. **Không ném loại lỗi mới mà nơi gọi không thể lường trước.** Lớp con ném `UnsupportedOperationException` từ một method mà hợp đồng không nói là tuỳ chọn là vi phạm điển hình.
5. **Ràng buộc lịch sử (history constraint).** Lớp con không được cho phép những thay đổi trạng thái mà lớp cha không cho phép. Ví dụ, lớp cha là bất biến (không đổi sau khi tạo) thì lớp con không được thêm setter.

Quy tắc chung: lớp con được phép **chấp nhận nhiều hơn** và **hứa nhiều hơn**, không được **đòi hỏi nhiều hơn** hay **hứa ít hơn**.

**Hệ quả thực tế:** viết hợp đồng ra (Javadoc của interface: đầu vào hợp lệ, kết quả, các exception có thể có) là bước đầu tiên để giữ LSP; không có hợp đồng viết ra thì mỗi cài đặt tự hiểu một kiểu.

### 3.2 Java kiểm tra gì, không kiểm tra gì

Java bảo đảm một phần của LSP **ở mức chữ ký**:

| Quy tắc | Java kiểm tra? | Cách |
|---|---|---|
| Kiểu trả về của method override cùng kiểu hoặc kiểu con (covariant return) | Có | Lỗi biên dịch nếu sai |
| Không ném **checked exception** rộng hơn | Có | Lỗi biên dịch |
| Không thu hẹp phạm vi truy cập (`public` thành `protected`) | Có | Lỗi biên dịch |
| Không ném **unchecked exception** mới | Không | `RuntimeException` không bị kiểm tra |
| Tiền điều kiện, hậu điều kiện, bất biến | Không | Chỉ test và review mới bắt được |
| Hiệu năng, tác dụng phụ (gọi mạng, ghi đĩa) | Không | Phải ghi vào hợp đồng |

Phần quan trọng nhất (hành vi) nằm ở cột "Không". Đó là lý do vi phạm LSP thường chỉ lộ ra khi chạy.

**Hệ quả thực tế:** đừng coi "biên dịch được" là "thay thế được". Một cài đặt mới của interface cần được test bằng **cùng** bộ test hành vi như các cài đặt cũ (mục 4.2).

### 3.3 Vi phạm điển hình: từ sách giáo khoa tới JDK và code nghiệp vụ

1. **Hình vuông và hình chữ nhật.** `Square extends Rectangle` và ghi đè `setWidth()` để đổi luôn chiều cao. Code dùng `Rectangle` đặt rộng 5, cao 4 và kỳ vọng diện tích 20, nhận được 16. Bất biến "đặt chiều rộng không đổi chiều cao" của `Rectangle` bị phá.
2. **`java.util.Stack extends Vector`** (JDK 1.0): stack lẽ ra chỉ cho thêm, lấy ở đỉnh, nhưng vì kế thừa `Vector` nên có cả `add(index, e)` và `remove(index)`: một "stack" có thể bị chèn vào giữa. Tài liệu Java hiện khuyên dùng `Deque` (`ArrayDeque`) thay cho `Stack`.
3. **`java.sql.Timestamp extends java.util.Date`**: `Timestamp` thêm phần nano giây; tài liệu của chính nó ghi rõ `Timestamp.equals(Object)` không đối xứng với `Date.equals`, và khuyên không coi `Timestamp` là một `Date` thông thường. Đặt lẫn hai loại vào `HashSet` cho kết quả khó đoán.
4. **Collection không sửa được.** `Collections.unmodifiableList(list).add(x)` ném `UnsupportedOperationException`. Về hình thức, tài liệu `List` đánh dấu `add` là "optional operation" nên đây là hành vi được phép theo hợp đồng; về thiết kế, nó cho thấy cái giá của một interface lớn: nơi nhận `List` không biết trước nó có sửa được không.
5. **Code nghiệp vụ**: cổng thanh toán không hỗ trợ hoàn tiền mà vẫn cài `refund()` bằng cách ném lỗi. Sơ đồ dưới đây là sự cố ở mục 1.1:

```flow
title: Job hoàn tiền dừng giữa chừng vì một cài đặt phá hợp đồng
actors: RefundJob, PaymentGateway (interface), MomoGateway, PayLaterGateway
RefundJob -> PaymentGateway (interface): refund(đơn #1, 450.000) | Job tin mọi cổng đều hoàn tiền được, vì interface hứa vậy.
PaymentGateway (interface) -> MomoGateway: refund(...)
MomoGateway --> RefundJob: hoàn tiền thành công
RefundJob -> PaymentGateway (interface): refund(đơn #2, 1.200.000) | Đơn này dùng cổng trả sau.
PaymentGateway (interface) -> PayLaterGateway: refund(...)
PayLaterGateway -x RefundJob: UnsupportedOperationException | Lớp cài đặt hứa ít hơn interface: vi phạm LSP.
RefundJob -> RefundJob: exception không được bắt, job dừng | 298 đơn phía sau không được xử lý.
note: Sửa đúng: tách khả năng hoàn tiền thành interface riêng, chỉ cổng làm được mới cài (mục 4.1)
```

**Hệ quả thực tế:** mỗi lần thấy `throw new UnsupportedOperationException()` trong một cài đặt interface của chính bạn, hỏi: "interface này có đang hứa nhiều hơn mức mọi cài đặt làm được không?". Thường câu trả lời dẫn tới ISP.

### 3.4 Phát hiện vi phạm LSP

Ba tín hiệu đáng tin cậy:

1. **`instanceof` hoặc kiểm tra loại ở nơi gọi.** Code `if (gateway instanceof PayLaterGateway) skip(); else gateway.refund(...)` là nơi gọi đang bù đắp cho một cài đặt không thay thế được. Mỗi cài đặt mới có thể cần thêm một nhánh như vậy.
2. **Method ném `UnsupportedOperationException` hoặc thân rỗng** trong cài đặt của interface do chính đội viết.
3. **Test của lớp cha thất bại khi chạy với lớp con.** Đây là phép thử trực tiếp nhất, và là ý tưởng của **contract test**: viết một bộ test cho hợp đồng của interface (dạng abstract test class), mỗi cài đặt kế thừa bộ test đó và cung cấp instance của mình. Một cài đặt không qua được bộ test chung là không thay thế được.

**Hệ quả thực tế:** contract test biến LSP từ "nguyên lý trên giấy" thành kiểm tra tự động; thêm cổng thanh toán mới mà quên một phần hợp đồng thì build đỏ.

### 3.5 Interface Segregation: interface theo nhu cầu client

ISP nhìn từ phía **client**: mỗi client nên phụ thuộc vào interface nhỏ nhất đủ cho nó. Một interface "béo" gây bốn vấn đề:

1. **Quyền thừa.** Client chỉ cần đọc nhưng có quyền ghi và xoá; một lời gọi nhầm là đủ gây sự cố (job báo cáo ở mục 1.1).
2. **Phụ thuộc thừa.** Đổi chữ ký một method mà client không dùng vẫn buộc client biên dịch lại, và trong hệ nhiều module, phát hành lại.
3. **Test nặng.** Giả lập (mock) một interface 20 method để test một client chỉ dùng 2 method.
4. **Cài đặt bị ép.** Cài đặt phải "giả vờ" hỗ trợ mọi method, dẫn thẳng tới vi phạm LSP như mục 3.3.

Sơ đồ dưới đây là sự cố job báo cáo, khi client nhận một interface có nhiều quyền hơn mức nó cần:

```flow
title: Job báo cáo nhận repository đầy đủ và vô tình ghi dữ liệu
actors: RevenueReportJob, OrderRepository (đọc + ghi + xoá), Database
RevenueReportJob -> OrderRepository (đọc + ghi + xoá): findDeliveredIn(tháng 10) | Việc job thực sự cần: đọc.
OrderRepository (đọc + ghi + xoá) --> RevenueReportJob: 12.000 đơn
RevenueReportJob -> RevenueReportJob: tính doanh thu, gán kết quả trung gian vào từng đơn | Lập trình viên mới tái dùng field của entity cho tiện.
RevenueReportJob -> OrderRepository (đọc + ghi + xoá): save(order) x 12.000 | Interface cho phép, compiler không phản đối.
OrderRepository (đọc + ghi + xoá) -> Database: UPDATE orders ... | Job báo cáo vừa sửa dữ liệu thật.
note: Với interface chỉ đọc (OrderReader), dòng save() không biên dịch được
```

ISP và LSP liên quan chặt chẽ: tách interface theo khả năng thật của cài đặt (ISP) loại bỏ nhu cầu "ném lỗi cho method không hỗ trợ" (nguồn vi phạm LSP). Tách interface theo nhu cầu của client (ISP) giới hạn những gì client có thể làm sai.

**Hệ quả thực tế:** khi thiết kế interface, bắt đầu từ câu hỏi "client này cần làm gì?", không từ câu hỏi "cài đặt này làm được gì?". Một cài đặt có thể cài nhiều role interface cùng lúc.

## 4. Sử dụng trong thực tế

Mục này sửa hai sự cố ở mục 1.1 và áp dụng hai nguyên lý cho API nội bộ.

### 4.1 Tách khả năng hoàn tiền khỏi `PaymentGateway`

Interface chung chỉ chứa những gì **mọi** cổng làm được; hoàn tiền là một khả năng riêng. Để ý Javadoc ghi rõ hợp đồng.

```java
/** Mọi cổng thanh toán. Hợp đồng: amount > 0; trả về Success, Declined hoặc Pending, không trả null;
 *  lỗi kỹ thuật (timeout, mạng) ném PaymentUnavailableException. */
public interface PaymentGateway {
    String providerId();
    PaymentResult charge(PaymentRequest request);
    PaymentStatus status(String transactionId);
}

/** Chỉ cổng hỗ trợ hoàn tiền tự động mới cài. Hợp đồng: amount <= số đã thu của giao dịch. */
public interface RefundCapable {
    RefundResult refund(String transactionId, Money amount, String idempotencyKey);
}

@Component
class MomoGateway implements PaymentGateway, RefundCapable { /* cài đủ cả hai */ }

@Component
class PayLaterGateway implements PaymentGateway { /* không có refund(): không phải hứa điều không làm được */ }
```

Luồng hoàn tiền quyết định **một lần**, ở chỗ chọn cổng, thay vì gọi rồi bắt lỗi:

```java
@Service
public class RefundService {
    private final Map<String, PaymentGateway> gateways;
    private final ManualRefundQueue manualQueue;

    public RefundOutcome refund(Order order) {
        PaymentGateway gateway = gateways.get(order.paymentProvider());
        if (gateway instanceof RefundCapable refundable) {
            RefundResult r = refundable.refund(order.transactionId(), order.paidAmount(), "refund-" + order.id());
            return RefundOutcome.automatic(r);
        }
        manualQueue.enqueue(order);                    // cổng không hỗ trợ: chuyển xử lý tay, có chủ đích
        return RefundOutcome.manual();
    }
}
```

Ba điểm quyết định:

- **`instanceof` ở đây khác `instanceof` ở mục 3.4.** Nó kiểm tra một **khả năng** được khai báo bằng kiểu (`RefundCapable`), không kiểm tra một **cài đặt cụ thể** (`PayLaterGateway`). Thêm cổng mới hỗ trợ hoàn tiền chỉ cần cài `RefundCapable`; luồng hoàn tiền không đổi.
- **Nhánh không hỗ trợ có đường đi rõ ràng** (hàng đợi xử lý tay) thay vì exception làm dừng cả job.
- **`idempotencyKey`** trong hợp đồng của `refund()`: job chạy lại không hoàn tiền hai lần. Đây là một hậu điều kiện quan trọng mà mọi cài đặt phải giữ, và contract test ở mục 4.2 kiểm tra nó.

Cách kiểm chứng: chạy lại job hoàn tiền trên môi trường test với danh sách đơn trộn lẫn các cổng; khẳng định đơn của cổng trả sau vào hàng đợi xử lý tay và **mọi** đơn còn lại đều được xử lý. Metric `refund.outcome{type=automatic|manual}` cho biết tỉ lệ trên production.

### 4.2 Contract test cho mọi cổng thanh toán

Bộ test chung cho hợp đồng của `PaymentGateway`, viết một lần; mỗi cài đặt cung cấp instance và môi trường giả (sandbox hoặc WireMock):

```java
public abstract class PaymentGatewayContract {
    protected abstract PaymentGateway gateway();
    protected abstract void simulateTimeout();       // mỗi cài đặt tự giả lập theo cách của nó

    @Test
    void successfulChargeReturnsTransactionId() {
        PaymentResult r = gateway().charge(PaymentRequest.of(UUID.randomUUID(), Money.vnd(450_000)));
        assertThat(r).isInstanceOf(PaymentResult.Success.class);
        assertThat(((PaymentResult.Success) r).transactionId()).isNotBlank();
    }

    @Test
    void neverReturnsNull() {
        assertThat(gateway().charge(PaymentRequest.of(UUID.randomUUID(), Money.vnd(1_000)))).isNotNull();
    }

    @Test
    void timeoutIsReportedAsUnavailable() {
        simulateTimeout();
        assertThatThrownBy(() -> gateway().charge(PaymentRequest.of(UUID.randomUUID(), Money.vnd(1_000))))
            .isInstanceOf(PaymentUnavailableException.class);   // không lọt exception riêng của SDK
    }
}

class MomoGatewayContractTest extends PaymentGatewayContract {
    @RegisterExtension static WireMockExtension momo = WireMockExtension.newInstance().build();
    protected PaymentGateway gateway() { return new MomoGateway(new MomoClient(momo.baseUrl(), "test-key")); }
    protected void simulateTimeout() { momo.stubFor(any(anyUrl()).willReturn(ok().withFixedDelay(10_000))); }
}
```

`RefundCapable` có bộ contract test riêng (`RefundCapableContract`) với các ca: hoàn đủ, hoàn một phần, gọi lại với cùng `idempotencyKey` không hoàn hai lần, hoàn vượt số đã thu bị từ chối. Mỗi cổng hỗ trợ hoàn tiền kế thừa cả hai bộ. Biến thể: với cổng có môi trường sandbox thật, chạy bộ contract test đó định kỳ (hằng đêm) trên sandbox để phát hiện khi nhà cung cấp đổi hành vi.

### 4.3 Repository chỉ đọc với Spring Data

Spring Data cho phép khai báo repository chỉ với những method cần thiết, bằng cách kế thừa interface đánh dấu `Repository<T, ID>` thay vì `JpaRepository` (vốn có hàng chục method, gồm cả `save`, `delete`, `deleteAll`):

```java
public interface OrderReader extends Repository<Order, Long> {
    List<OrderRevenueRow> findByStatusAndDeliveredAtBetween(OrderStatus status, Instant from, Instant to);
    Optional<Order> findById(Long id);
}

@Component
class RevenueReportJob {
    private final OrderReader orders;                 // chỉ đọc: save() không tồn tại trên kiểu này
    RevenueReportJob(OrderReader orders) { this.orders = orders; }

    @Transactional(readOnly = true)
    public RevenueReport run(YearMonth month) {
        var rows = orders.findByStatusAndDeliveredAtBetween(OrderStatus.DELIVERED,
            month.atDay(1).atStartOfDay(VN).toInstant(), month.plusMonths(1).atDay(1).atStartOfDay(VN).toInstant());
        return RevenueReport.from(month, rows);       // kết quả là object riêng, không gán vào entity
    }
}
```

Ba điểm quyết định:

- **`OrderRevenueRow` là projection** (interface hoặc `record` chỉ có các cột cần): job không còn nhận entity để "tiện tay" sửa.
- **`@Transactional(readOnly = true)`**: với Hibernate, Spring đặt chế độ flush thủ công cho session, nên kể cả khi có entity bị đổi trong bộ nhớ cũng không tự động ghi xuống; với một số driver và cấu hình, transaction còn được đánh dấu chỉ đọc ở mức database. Đây là lớp bảo vệ thứ hai, không thay thế lớp thứ nhất (kiểu không có `save`).
- **Cùng một entity có thể có nhiều role interface**: `OrderReader` cho báo cáo, `OrderRepository extends JpaRepository<Order, Long>` cho luồng đặt hàng. Spring Data tạo cài đặt cho cả hai.

Cách kiểm chứng: test ArchUnit cấm package `report` phụ thuộc vào `OrderRepository` (chỉ được dùng `OrderReader`); và trên database, chạy job báo cáo bằng một user database chỉ có quyền `SELECT` trên môi trường staging. Biến thể: nếu báo cáo chạy trên replica đọc, repository chỉ đọc cũng là điều kiện để định tuyến an toàn.

### 4.4 Tách API nội bộ theo nhóm client

Module đơn hàng phục vụ ba nhóm client: giao diện khách (đọc đơn của mình, đặt đơn), công cụ chăm sóc khách hàng (đọc mọi đơn, huỷ, đổi địa chỉ), job báo cáo (chỉ đọc số liệu tổng hợp). Một interface `OrderApi` 18 method buộc mọi nhóm phụ thuộc vào cả 18. Tách theo vai trò:

```java
public interface OrderQueries {                       // ai cũng cần đọc
    OrderView getOrder(OrderId id);
    List<OrderSummary> ordersOf(CustomerId customer, Page page);
}

public interface CustomerOrderCommands {              // khách hàng
    OrderId place(PlaceOrderCommand command);
    void cancelOwnOrder(OrderId id, CustomerId requester);
}

public interface SupportOrderCommands {               // chăm sóc khách hàng
    void cancel(OrderId id, String reason, StaffId staff);
    void changeShippingAddress(OrderId id, Address address, StaffId staff);
}

@Service
class OrderModule implements OrderQueries, CustomerOrderCommands, SupportOrderCommands { /* ... */ }
```

Controller của khách inject `OrderQueries` và `CustomerOrderCommands`; công cụ nội bộ inject `OrderQueries` và `SupportOrderCommands`. Không có đường biên dịch nào để controller của khách gọi nhầm `changeShippingAddress()` của nhân viên. Đây cũng là bước đầu của cách tách đọc và ghi (CQRS ở mức nhẹ): interface đọc và ghi thay đổi vì lý do khác nhau, nên tách chúng làm thay đổi ít lan hơn.

### 4.5 Kế thừa và `equals`: giữ LSP khi viết lớp con

Một vi phạm LSP tinh vi trong code nghiệp vụ: lớp con thêm field vào `equals`. `DiscountedPrice extends Price` thêm `discountCode` và ghi đè `equals` để so cả field mới. Kết quả: `price.equals(discounted)` là `true` (theo `Price.equals`) nhưng `discounted.equals(price)` là `false`, phá tính đối xứng mà hợp đồng của `Object.equals` yêu cầu; `HashSet` và `List.contains` trả về kết quả phụ thuộc thứ tự.

Cách tránh, theo thứ tự ưu tiên:

1. **Composition thay vì kế thừa**: `DiscountedPrice` chứa một `Price` và một `discountCode`, không kế thừa.
2. **`record`** cho value object: `record` là `final` và có `equals` dựa trên mọi thành phần, nên không có lớp con nào phá được.
3. **Đánh dấu class `final`** nếu nó không được thiết kế để kế thừa.

Cách kiểm chứng: thư viện EqualsVerifier kiểm tra tự động các tính chất của `equals` và `hashCode` (phản xạ, đối xứng, bắc cầu, nhất quán với `hashCode`, xử lý lớp con) chỉ với một dòng `EqualsVerifier.forClass(Price.class).verify()` trong unit test; nó báo lỗi ngay khi một lớp con có thể phá tính đối xứng.

**Biến thể khi điều kiện khác đi:** nếu bắt buộc phải có cây kế thừa (framework yêu cầu), viết `equals` dùng `getClass() != o.getClass()` thay vì `instanceof` để giữ đối xứng; với entity JPA thì ngược lại (xem bài [Proxy pattern](proxy-pattern) về proxy của Hibernate).

## 5. Bẫy thường gặp và sự cố

### 5.1 "Biên dịch được nên thay được"

- **Triệu chứng:** cài đặt mới qua build, lỗi ở production trong một nhánh hiếm.
- **Nguyên nhân:** chỉ kiểm tra chữ ký, không kiểm tra hành vi.
- **Cách phát hiện:** chạy contract test chung trên mọi cài đặt.
- **Cách sửa:** viết hợp đồng ra Javadoc, thêm contract test, review cài đặt mới theo hợp đồng.

### 5.2 `instanceof` theo cài đặt cụ thể ở khắp nơi

- **Triệu chứng:** nhiều chỗ có `if (x instanceof PayLaterGateway)`; thêm cổng mới phải tìm và sửa từng chỗ.
- **Nguyên nhân:** interface hứa nhiều hơn mức mọi cài đặt làm được, nơi gọi phải bù.
- **Cách sửa:** tách khả năng thành role interface; kiểm tra khả năng (`instanceof RefundCapable`) ở một chỗ, hoặc cho registry trả về danh sách cổng theo khả năng.

### 5.3 Tách interface quá vụn

- **Triệu chứng:** mỗi method một interface; một service inject tám interface của cùng một module.
- **Nguyên nhân:** áp ISP theo method thay vì theo nhóm client.
- **Cách sửa:** gom theo vai trò của client (đọc, lệnh của khách, lệnh của nhân viên), không theo từng method.

:::pitfall Kế thừa class cụ thể để "tái dùng" một phần
`CachedOrderRepository extends JpaOrderRepository` để thêm cache cho vài method thường dẫn tới lớp con trả dữ liệu cũ ở những method khác mà lớp cha vẫn trả dữ liệu mới, phá hậu điều kiện "đọc thấy dữ liệu đã ghi". Bọc bằng Decorator cùng interface, và ghi rõ trong hợp đồng mức độ "mới" của dữ liệu.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Interface lớn | Role interface theo client/khả năng |
|---|---|---|
| Số interface | Ít | Nhiều hơn |
| Cài đặt không hỗ trợ một method | Phải ném lỗi (vi phạm LSP) | Không cài interface đó |
| Client | Thấy và gọi được mọi thứ | Chỉ thấy thứ cần |
| Test | Mock nhiều method | Mock ít method |
| Thay đổi một method | Ảnh hưởng mọi client | Chỉ client dùng nó |

```text
Một cài đặt phải ném UnsupportedOperationException?   -> tách khả năng đó ra interface riêng
Client chỉ đọc nhưng nhận interface có ghi/xoá?       -> role interface chỉ đọc
Lớp con thêm field vào equals, hoặc đổi bất biến?     -> composition thay kế thừa, record, final
Nhiều cài đặt của cùng một interface?                 -> contract test chung
Một client, một cài đặt, interface đã nhỏ?            -> không cần tách thêm
```

## 7. Góc phỏng vấn

:::interview "Nguyên lý Liskov: cho ví dụ vi phạm LSP và cách phát hiện."
LSP: thay object kiểu cha bằng object kiểu con không làm chương trình sai; nghĩa là lớp con giữ hợp đồng: không đòi tiền điều kiện mạnh hơn, không hứa hậu điều kiện yếu hơn, giữ bất biến, không ném lỗi bất ngờ. Ví dụ: cổng thanh toán trả sau cài `refund()` bằng cách ném `UnsupportedOperationException`, job hoàn tiền dừng giữa chừng; trong JDK: `Stack extends Vector`, `Timestamp` và `Date.equals` không đối xứng. Phát hiện: `instanceof` theo cài đặt ở nơi gọi, method ném unsupported, contract test chung thất bại. Sửa: tách khả năng ra interface riêng, composition thay kế thừa. Bị trừ điểm: chỉ nói hình vuông, hình chữ nhật.
:::

:::interview "Interface Segregation: interface 'béo' gây hại gì? Tách interface repository hay gateway thế nào?"
Interface béo cho client quyền và phụ thuộc thừa (job báo cáo gọi được `save`), làm test phải mock nhiều method, và ép cài đặt giả vờ hỗ trợ mọi thứ (dẫn tới vi phạm LSP). Tách theo nhu cầu client: repository chỉ đọc bằng `Repository<T, ID>` của Spring Data với đúng method cần, projection thay entity; gateway tách khả năng tuỳ chọn (`RefundCapable`). Một class có thể cài nhiều role interface. Bị trừ điểm: tách mỗi method một interface.
:::

## Key takeaways

- LSP là hợp đồng hành vi: lớp con không đòi hỏi nhiều hơn, không hứa ít hơn, giữ bất biến, không ném lỗi bất ngờ.
- Compiler chỉ kiểm tra chữ ký; hành vi phải được kiểm tra bằng contract test chạy trên mọi cài đặt.
- Cài đặt ném UnsupportedOperationException là dấu hiệu interface hứa quá nhiều; tách khả năng thành interface riêng.
- ISP: client phụ thuộc vào interface nhỏ nhất đủ cho nó; Spring Data cho phép repository chỉ đọc với đúng method cần.
- Ưu tiên composition, record và class final thay vì kế thừa class cụ thể để tái dùng code.
