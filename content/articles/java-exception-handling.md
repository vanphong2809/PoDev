---
id: art-java-exception-handling
slug: java-exception-handling
title: "Exception trong Java: checked, unchecked, try-with-resources và thiết kế lỗi cho service"
summary: "Exception lan truyền thế nào, checked khác unchecked ra sao, try-with-resources giải quyết gì, và cách thiết kế exception nghiệp vụ, xử lý tập trung, rollback đúng trong Spring."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 20
tags: [exception, checked, unchecked, try-with-resources, controlleradvice, transactional]
updatedAt: 2026-11-12
relatedQuestions: [q-java-09, q-java-29]
relatedArticles: [java-core-essentials, java-thread-basics]
---

Exception là cách Java báo "có chuyện không ổn", và cách bạn xử lý chúng quyết định service có trả lỗi rõ ràng hay âm thầm làm sai dữ liệu. Những lỗi kinh điển như nuốt exception, mất stack trace gốc, hay transaction không rollback đều xuất phát từ việc chưa hiểu exception lan truyền thế nào. Câu "checked khác unchecked" là câu Junior; câu "thiết kế exception cho một service" là câu Middle và Senior.

## 1. Tổng quan: exception là gì và tại sao cần xử lý đúng

Mục này trả lời: exception giải quyết vấn đề gì, các loại exception khác nhau ở đâu, và vì sao xử lý sai gây lỗi dữ liệu.

### 1.1 Vấn đề cần giải quyết

Bốn sự cố trong luồng đặt hàng của **ShopNow**:

- `placeOrder()` ném một checked exception khi hết hàng, nhưng tiền vẫn bị trừ vì transaction **không rollback**.
- Một đoạn `catch (Exception e) {}` nuốt lỗi kết nối database. API trả "đặt hàng thành công" nhưng **không có đơn nào được lưu**.
- Cùng một lỗi thanh toán xuất hiện **5 lần** trong log vì mỗi tầng đều log rồi ném lại; khi điều tra, không ai biết lần nào là gốc.
- Người dùng nhận HTTP 500 kèm **cả stack trace** trong body, lộ tên class và cấu trúc bên trong hệ thống.

### 1.2 Exception là gì

**Exception** là một object mô tả một tình huống bất thường, được **ném** (`throw`) ở nơi phát hiện lỗi và **bắt** (`catch`) ở nơi có thể xử lý. Khi bị ném, exception làm method hiện tại dừng ngay và đi ngược lên chuỗi lời gọi cho tới khi gặp khối `catch` phù hợp.

Hình dung quy trình báo sự cố trong một siêu thị: nhân viên quầy phát hiện hàng hỏng (ném), không tự xử lý được thì báo lên trưởng ca, rồi quản lý cửa hàng (lan truyền lên trên). Ai có thẩm quyền xử lý thì xử lý (bắt). Nếu mọi người đều phớt lờ (nuốt exception), hàng hỏng vẫn được bán. Phép so sánh dừng ở chỗ: trong Java, việc "báo lên" diễn ra tự động, bạn chỉ quyết định ai xử lý.

Java chia exception thành hai nhóm theo cách compiler đối xử:

```text
              Throwable
             /         \
         Error        Exception
   (OOM, StackOverflow)   /        \
                 IOException     RuntimeException
                 SQLException    IllegalArgumentException
                 (checked)       NullPointerException
                                 (unchecked)
```

- **Checked exception** (con của `Exception` nhưng không phải `RuntimeException`): compiler **bắt buộc** phải `catch` hoặc khai báo `throws`.
- **Unchecked exception** (`RuntimeException` và con của nó, cùng `Error`): compiler không bắt buộc.

### 1.3 Dùng để làm gì

- **Báo lỗi nghiệp vụ**: hết hàng, voucher hết hạn, đơn đã huỷ.
- **Báo lỗi lập trình**: tham số `null`, trạng thái không hợp lệ.
- **Báo lỗi hạ tầng**: mất kết nối database, timeout khi gọi cổng thanh toán.
- **Điều khiển transaction**: trong Spring, exception quyết định commit hay rollback.
- **Chuyển thành response API**: mỗi loại lỗi thành một mã HTTP và thông báo rõ ràng.

### 1.4 Vì sao dùng exception (và khi nào không)

| Cách báo lỗi | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Trả mã lỗi / `null` | Đơn giản | Dễ quên kiểm tra, lỗi lan âm thầm | Không nên dùng cho lỗi thật |
| `Optional` | Rõ ràng "có thể không có" | Không mang thông tin lỗi | Tìm kiếm không thấy là bình thường |
| **Exception** | Không thể bỏ qua, mang đủ ngữ cảnh và stack trace | Tạo exception tốn chi phí, dễ lạm dụng | Lỗi thật sự, vi phạm quy tắc |

**Khi nào không nên dùng exception:**

- Kết quả "không tìm thấy" là bình thường (tìm sản phẩm theo mã): trả `Optional`.
- Điều khiển luồng thông thường (dùng exception thay cho `if` để thoát vòng lặp): chậm và khó đọc.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [OOP trong Java](java-oop-fundamentals) (kế thừa, overriding).

- **Mục 2**: thuật ngữ (stack trace, cause, suppressed, `finally`...).
- **Mục 3**: exception lan truyền thế nào, `finally` và try-with-resources chạy khi nào, Spring rollback dựa vào đâu.
- **Mục 4**: thiết kế cây exception, xử lý tập trung bằng `@RestControllerAdvice` cho ShopNow.
- **Mục 5–6**: các bẫy kinh điển; checked hay unchecked.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn phân biệt được hai loại exception, đóng tài nguyên an toàn, và thiết kế được cách báo lỗi nhất quán cho một service Spring.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong cơ chế và code.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Throwable** | Gốc của mọi thứ ném được | `Exception`, `Error` |
| **Error** | Lỗi nghiêm trọng của JVM, ứng dụng không nên bắt | `OutOfMemoryError` |
| **Stack trace** | Danh sách lời gọi tại thời điểm tạo exception | `at OrderService.placeOrder(OrderService.java:42)` |
| **Propagation** | Exception đi ngược lên chuỗi lời gọi cho tới khi bị bắt | Từ repository lên controller |
| **Cause (chaining)** | Exception gốc được bọc bên trong exception mới | `new OrderException("...", e)` |
| **`finally`** | Khối luôn chạy dù có exception hay không | Đóng file, nhả khoá |
| **try-with-resources** | Cú pháp tự đóng tài nguyên `AutoCloseable` (Java 7+) | `try (var in = ...)` |
| **Suppressed exception** | Exception phụ (thường từ `close()`) được gắn vào exception chính | `e.getSuppressed()` |
| **Rollback rule** | Quy tắc Spring quyết định rollback transaction với exception nào | Mặc định: unchecked và `Error` |
| **ProblemDetail** | Định dạng JSON chuẩn cho lỗi HTTP (RFC 9457), có sẵn trong Spring 6 | `{"type":..., "title":..., "status":409}` |

**Mô hình tư duy:** với mỗi exception, hỏi hai câu: "**ai có thể làm gì đó khác đi khi gặp lỗi này?**" và "**ai sẽ ghi log nó?**". Chỉ bắt exception ở tầng có câu trả lời cho câu đầu; chỉ log ở **một** tầng (thường là tầng ngoài cùng).

## 3. Cơ chế hoạt động

Mục này đi theo đường đi của một exception trong luồng đặt hàng.

### 3.1 Exception lan truyền thế nào

Giả sử `InventoryClient.reserve()` ném `OutOfStockException`:

1. JVM tạo object exception và **chụp stack trace** tại chỗ `new`.
2. Method `reserve()` dừng ngay; các dòng phía sau không chạy.
3. JVM tìm khối `catch` phù hợp trong method hiện tại. Không có thì quay về method gọi nó (`OrderService.placeOrder()`), cứ thế đi lên.
4. Trên đường đi, mọi khối `finally` gặp phải **đều được chạy**.
5. Gặp `catch` phù hợp (kiểu khớp hoặc là kiểu cha): khối đó chạy, chương trình tiếp tục sau `try`.
6. Không ai bắt: thread kết thúc với exception. Trong Spring MVC, framework bắt ở tầng ngoài cùng và chuyển thành HTTP response.

```text
 Controller.create()        <-- @RestControllerAdvice bắt ở đây, trả HTTP 409
    OrderService.placeOrder()   (finally chạy, transaction rollback)
       InventoryClient.reserve()
          throw new OutOfStockException(sku)   <-- ném ở đây
```

**Checked hay unchecked chỉ là quy tắc của compiler.** Lúc chạy, JVM đối xử hai loại như nhau. Compiler ép bạn xử lý checked exception để buộc nơi gọi nghĩ tới lỗi đó.

Cây kế thừa quyết định loại nào là checked:

```text
 Throwable
 ├── Error                    (unchecked) OutOfMemoryError, StackOverflowError: lỗi của JVM, thường không xử lý
 └── Exception                (checked)   IOException, SQLException: compiler bắt buộc catch hoặc khai báo throws
     └── RuntimeException     (unchecked) IllegalArgumentException, NullPointerException, lỗi nghiệp vụ tự định nghĩa
```

**Khối `try`/`catch` không tốn gì khi không có lỗi.** Compiler không sinh lệnh kiểm tra nào trong luồng bình thường; nó sinh một **bảng exception** cho method, mỗi dòng ghi "từ lệnh bytecode X tới Y, nếu có exception kiểu Z thì nhảy tới lệnh W". Chỉ khi exception thật sự được ném, JVM mới tra bảng này (bước 3 ở trên), và nếu không khớp thì bỏ frame hiện tại, tra bảng của method gọi. Vì vậy bọc code trong `try` không làm chậm đường đi thành công; cái tốn là **tạo** và **ném** exception (mục 3.4).

**Exception không ai bắt ở thread khác đi đâu.** Bước 6 có ba kết cục khác nhau tuỳ nơi code chạy:

| Nơi chạy | Exception không được bắt thì |
|---|---|
| Thread tự tạo (`new Thread(...)`) | Gọi `UncaughtExceptionHandler` của thread; mặc định in stack trace ra `System.err`, thread chết |
| `executor.execute(task)` | Như trên, thread của pool chết và được thay mới |
| `executor.submit(task)`, `CompletableFuture.supplyAsync` | Exception được **cất vào** `Future`; không in gì cả, chỉ lộ ra khi ai đó gọi `get()`/`join()` |

Dòng cuối là nguồn của các lỗi "job âm thầm không chạy": task nộp bằng `submit` ném exception, không ai gọi `get()`, không có dòng log nào (mục 4.5).

### 3.2 `finally` và try-with-resources

`finally` luôn chạy, kể cả khi `try` có `return`. Nếu chính `finally` có `return` hoặc ném exception khác, kết quả của `try` (kể cả exception đang lan truyền) **bị ghi đè và mất**.

Try-with-resources là cú pháp ngắn cho việc đóng tài nguyên. Compiler sinh code tương đương:

1. Mở tài nguyên theo thứ tự khai báo.
2. Chạy thân `try`.
3. Đóng tài nguyên theo **thứ tự ngược lại**, kể cả khi có exception.
4. Nếu thân `try` ném exception A và `close()` ném exception B: A là exception chính, B được gắn vào A qua `addSuppressed`. Lỗi gốc không bị che mất.

Viết tay tương đương (rút gọn) cho một tài nguyên cho thấy vì sao nó an toàn hơn `finally` tự viết:

```java
var writer = Files.newBufferedWriter(path);
Throwable primary = null;
try {
    writer.write("...");
} catch (Throwable t) {
    primary = t;
    throw t;
} finally {
    if (primary != null) {
        try { writer.close(); } catch (Throwable closeError) { primary.addSuppressed(closeError); }
    } else {
        writer.close();
    }
}
```

`finally` tự viết theo kiểu `finally { writer.close(); }` mắc đúng lỗi ở đoạn đầu mục này: `close()` ném exception thì exception gốc của `write` biến mất. Tài nguyên dùng được với try-with-resources khi cài interface `AutoCloseable`; nếu biến tài nguyên đã được khai báo trước và là `final` (hoặc thực chất không bị gán lại), từ Java 9 có thể viết `try (writer) { ... }`.

`finally` chỉ **không** chạy khi tiến trình kết thúc đột ngột: `System.exit()`, JVM bị kill (`kill -9`, container bị OOM killer), hoặc thread chạy mãi trong `try`. Vì vậy `finally` không phải chỗ cho việc bắt buộc phải xảy ra như ghi nhận thanh toán; việc đó cần transaction hoặc outbox.

### 3.3 Spring rollback dựa vào exception

`@Transactional` hoạt động qua một proxy bao quanh method:

1. Proxy mở transaction rồi gọi method thật.
2. Method trả về bình thường: proxy **commit**.
3. Method ném exception: proxy kiểm tra rollback rule. Mặc định, **`RuntimeException` và `Error` thì rollback; checked exception thì vẫn commit**.

Spring chọn mặc định này vì coi checked exception là "kết quả nghiệp vụ có chủ đích" mà nơi gọi sẽ xử lý. Đây chính là sự cố tiền bị trừ ở mục 1.1. Lưu ý thêm: nếu bạn **bắt** exception bên trong method `@Transactional` và không ném lại, proxy không biết có lỗi và vẫn commit.

Tình huống khó hiểu nhất liên quan tới exception và transaction là **`UnexpectedRollbackException`**:

1. `OrderService.placeOrder()` có `@Transactional`, gọi `VoucherService.apply()` cũng có `@Transactional` (mặc định `REQUIRED`: tham gia transaction đang có, không mở transaction mới).
2. `apply()` ném `VoucherExpiredException`. Khi exception đi qua proxy của `apply()`, proxy không commit hay rollback (vì nó không sở hữu transaction), mà **đánh dấu cả transaction là rollback-only**.
3. `placeOrder()` bắt exception đó với ý định "voucher hết hạn thì đặt hàng không voucher", rồi trả về bình thường.
4. Proxy của `placeOrder()` cố commit, thấy dấu rollback-only, thực hiện rollback và ném `UnexpectedRollbackException`: đơn hàng không được tạo, dù code tưởng đã xử lý xong lỗi.

Cách sửa tuỳ ý định: kiểm tra voucher **trước** (không dùng exception cho trường hợp dự kiến được), cho `apply()` chạy trong transaction riêng (`REQUIRES_NEW`), hoặc khai báo `noRollbackFor = VoucherExpiredException.class` trên `apply()`. Chi tiết về propagation nằm ở bài `@Transactional` từ A–Z.

### 3.4 Tạo exception tốn gì

Mỗi lần `new` một exception, JVM chụp toàn bộ stack trace (method `fillInStackTrace`). Với call stack sâu (thường gặp trong Spring), việc này tốn đáng kể nếu xảy ra hàng nghìn lần mỗi giây. Đó là lý do không dùng exception cho luồng điều khiển bình thường.

Ba hành vi của JVM liên quan tới chi phí và thông tin của exception:

1. **Tắt stack trace có chủ đích.** Constructor `protected Throwable(String message, Throwable cause, boolean enableSuppression, boolean writableStackTrace)` với `writableStackTrace = false` bỏ qua việc chụp stack trace. Hợp với exception nghiệp vụ được ném rất thường xuyên mà stack trace không mang thông tin (ví dụ "voucher không hợp lệ" từ một API kiểm tra công khai). Đổi lại, khi cần điều tra sẽ không biết nó được ném từ đâu.
2. **JVM tự bỏ stack trace của exception "nóng".** Khi cùng một chỗ trong code đã biên dịch bởi JIT ném đi ném lại `NullPointerException`, `ArithmeticException`, `ArrayIndexOutOfBoundsException`, `ClassCastException` rất nhiều lần, HotSpot thay bằng một object exception dựng sẵn **không có stack trace** để tiết kiệm (`-XX:+OmitStackTraceInFastThrow`, bật mặc định). Log production chỉ còn dòng `java.lang.NullPointerException` trơ trọi. Muốn có stack trace, tìm lần xuất hiện **đầu tiên** trong log (lúc đó stack trace còn đầy đủ), hoặc tắt tối ưu này bằng `-XX:-OmitStackTraceInFastThrow`.
3. **Thông báo NPE chi tiết** (Java 14, bật mặc định từ 15): thay vì chỉ `NullPointerException`, thông báo ghi rõ biểu thức nào là `null`, ví dụ `Cannot invoke "Promotion.getDiscountPercent()" because "order.promotion" is null`. Đủ để biết nguyên nhân mà không cần chạy lại.

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây sửa bốn sự cố của ShopNow.

### 4.1 Cây exception nghiệp vụ

Đội thiết kế một class gốc unchecked cho mọi lỗi nghiệp vụ, mang mã lỗi để API trả về nhất quán:

```java
public abstract class BusinessException extends RuntimeException {   // unchecked: Spring rollback
    private final String errorCode;

    protected BusinessException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }
    public String errorCode() { return errorCode; }
}

public class OutOfStockException extends BusinessException {
    public OutOfStockException(Sku sku) {
        super("OUT_OF_STOCK", "Sản phẩm " + sku.value() + " đã hết hàng");
    }
}

public class VoucherExpiredException extends BusinessException {
    public VoucherExpiredException(String code) {
        super("VOUCHER_EXPIRED", "Voucher " + code + " đã hết hạn");
    }
}
```

Vì kế thừa `RuntimeException`, `placeOrder()` không cần khai báo `throws` và transaction tự rollback khi có lỗi. Nếu buộc phải giữ một checked exception từ thư viện cũ, khai báo rõ `@Transactional(rollbackFor = LegacyStockException.class)`.

### 4.2 Bọc lỗi hạ tầng, giữ nguyên nguyên nhân

Lỗi kỹ thuật từ tầng dưới (`IOException` của client HTTP) được bọc thành exception có ý nghĩa với tầng trên. Để ý tham số thứ hai: **cause** giữ stack trace gốc.

```java
public PaymentResult charge(Order order) {
    try {
        return httpClient.post("/charge", toRequest(order));
    } catch (IOException e) {
        throw new PaymentGatewayException("Không gọi được cổng thanh toán cho đơn " + order.id(), e);
    }
}
```

Khi đọc log, phần `Caused by: java.net.SocketTimeoutException` cho biết chính xác chuyện gì đã xảy ra ở tầng mạng.

### 4.3 Xử lý tập trung, log một lần

Thay vì mỗi tầng tự `catch` rồi log, mọi exception đi tới một nơi duy nhất: `@RestControllerAdvice`. Đoạn code dưới đây trả lỗi theo định dạng `ProblemDetail` (Spring 6 / Spring Boot 3), không lộ stack trace ra ngoài:

```java
@RestControllerAdvice
public class ApiExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    ProblemDetail handleBusiness(BusinessException e) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        pd.setProperty("errorCode", e.errorCode());
        return pd;                                           // lỗi nghiệp vụ: không cần stack trace
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail handleUnexpected(Exception e) {
        log.error("Lỗi không mong đợi", e);                  // log MỘT lần, đủ stack trace và cause
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
                "Có lỗi xảy ra, vui lòng thử lại sau");     // không lộ chi tiết nội bộ ra client
    }
}
```

Hai sự cố "log 5 lần" và "lộ stack trace" được giải quyết cùng lúc: các tầng bên trong chỉ ném, tầng ngoài cùng quyết định log và trả gì cho client.

### 4.4 Đóng tài nguyên bằng try-with-resources

Xuất báo cáo đơn hàng ra file: cả file và kết quả truy vấn đều phải được đóng, kể cả khi có lỗi giữa chừng.

```java
try (var writer = Files.newBufferedWriter(path);
     var rs = statement.executeQuery(sql)) {
    while (rs.next()) {
        writer.write(rs.getString("id"));
        writer.newLine();
    }
} catch (IOException | SQLException e) {                    // multi-catch, Java 7+
    throw new ReportException("Không xuất được báo cáo " + path, e);
}
```

`rs` được đóng trước, rồi tới `writer`. Nếu `write` lỗi và `close` cũng lỗi, lỗi của `write` là chính, lỗi của `close` nằm trong `getSuppressed()`.

### 4.5 Exception trong code bất đồng bộ

Gửi email xác nhận được chạy bất đồng bộ để API trả về nhanh. Phiên bản dưới đây mất lỗi hoàn toàn khi máy chủ email từ chối (mục 3.1, bảng về thread):

```java
executor.submit(() -> emailClient.sendConfirmation(order));     // exception cất trong Future, không ai đọc
```

Hai cách sửa, tuỳ có cần kết quả hay không:

```java
// Không cần kết quả: xử lý lỗi ngay trong task
executor.execute(() -> {
    try {
        emailClient.sendConfirmation(order);
    } catch (Exception e) {
        log.warn("Gửi email xác nhận thất bại cho đơn {}", order.id(), e);
        retryQueue.add(order.id());                              // quyết định rõ việc gì xảy ra tiếp
    }
});

// Có chuỗi xử lý tiếp: CompletableFuture với nhánh lỗi tường minh
CompletableFuture
        .supplyAsync(() -> emailClient.sendConfirmation(order), executor)
        .whenComplete((receipt, error) -> {
            if (error != null) {
                Throwable cause = (error instanceof CompletionException ce) ? ce.getCause() : error;
                log.warn("Gửi email thất bại cho đơn {}", order.id(), cause);
            }
        });
```

Các điểm cần đúng:

1. **`CompletableFuture` bọc exception** trong `CompletionException` khi truyền qua các bước; lấy `getCause()` để thấy lỗi gốc.
2. **`whenComplete` không "nuốt" lỗi**: future kết quả vẫn ở trạng thái lỗi; `exceptionally`/`handle` thì thay lỗi bằng giá trị. Chọn theo ý định.
3. Với `@Async` của Spring trên method trả `void`, lỗi đi tới `AsyncUncaughtExceptionHandler`; mặc định chỉ ghi log ở mức ERROR. Cấu hình handler riêng nếu cần xử lý thêm.
4. Việc **phải** xảy ra (email xác nhận đơn) không nên chỉ dựa vào task trong bộ nhớ: pod chết là mất. Ghi vào bảng outbox trong cùng transaction với đơn hàng, rồi job gửi và thử lại (bài Khoá trong database, mục job queue).

### 4.6 Test lỗi và phản hồi lỗi của API

Lỗi là một phần của hợp đồng API, nên được test như đường thành công. Ba tầng kiểm tra:

```java
// 1. Tầng service: đúng loại exception, đúng thông tin
assertThatThrownBy(() -> orderService.placeOrder(cartWithSoldOutItem))
        .isInstanceOf(OutOfStockException.class)
        .hasMessageContaining("PHONE-X")
        .extracting("errorCode").isEqualTo("OUT_OF_STOCK");

// 2. Tầng bọc lỗi: cause được giữ lại
assertThatThrownBy(() -> gateway.charge(order))
        .isInstanceOf(PaymentGatewayException.class)
        .hasCauseInstanceOf(SocketTimeoutException.class);

// 3. Tầng web: định dạng ProblemDetail, không lộ chi tiết nội bộ
mockMvc.perform(post("/api/orders").contentType(APPLICATION_JSON).content(soldOutCartJson))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("OUT_OF_STOCK"))
        .andExpect(jsonPath("$.trace").doesNotExist());
```

Thêm một test tích hợp cho sự cố tiền bị trừ ở mục 1.1: gây lỗi ở bước cuối của `placeOrder()` rồi khẳng định số dư ví **không đổi**. Test này hỏng ngay nếu ai đó đổi một exception nghiệp vụ thành checked mà quên `rollbackFor`.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều biên dịch được và gây hậu quả lúc chạy.

### 5.1 Nuốt exception

- **Triệu chứng:** đơn hàng "thành công" nhưng không có trong DB; log không có gì.
- **Nguyên nhân:** `catch (Exception e) {}` hoặc chỉ `e.printStackTrace()` rồi đi tiếp.
- **Cách phát hiện:** Sonar rule "empty catch block"; review mọi chỗ `catch (Exception`.
- **Cách sửa:** hoặc xử lý thật (retry, giá trị thay thế có chủ đích), hoặc bọc lại và ném tiếp kèm cause.

### 5.2 Log rồi ném lại

- **Triệu chứng:** một lỗi xuất hiện nhiều lần trong log với stack trace gần giống nhau.
- **Nguyên nhân:** mỗi tầng `catch` → `log.error` → `throw`.
- **Cách sửa:** chọn một: hoặc xử lý và log, hoặc ném tiếp không log. Log tập trung ở `@RestControllerAdvice` hoặc ở điểm vào của job.

### 5.3 Mất nguyên nhân gốc

- **Triệu chứng:** log chỉ có "Không gọi được cổng thanh toán", không biết vì timeout hay vì sai chứng chỉ.
- **Nguyên nhân:** `throw new PaymentGatewayException(e.getMessage())`, không truyền `e` làm cause.
- **Cách sửa:** luôn dùng constructor có tham số `cause`.

### 5.4 `return` trong `finally`

- **Triệu chứng:** exception biến mất, method trả giá trị bình thường.
- **Nguyên nhân:** `return` trong `finally` ghi đè exception đang lan truyền.
- **Cách sửa:** `finally` chỉ để dọn dẹp; ưu tiên try-with-resources.

:::pitfall Bắt InterruptedException rồi bỏ qua
`catch (InterruptedException e) {}` xoá mất tín hiệu "hãy dừng lại" gửi tới thread, khiến thread không bao giờ dừng khi service shutdown. Nếu không xử lý được, khôi phục cờ bằng `Thread.currentThread().interrupt()` rồi thoát. Bài Thread cơ bản giải thích cơ chế interrupt.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Checked hay unchecked:**

| Tình huống | Gợi ý |
|---|---|
| Lỗi nghiệp vụ (hết hàng, sai trạng thái đơn) | Unchecked, xử lý tập trung ở `@RestControllerAdvice` |
| Lỗi lập trình (tham số sai, `null`) | Unchecked có sẵn (`IllegalArgumentException`, `IllegalStateException`) |
| Lỗi mà nơi gọi gần nhất có thể khôi phục (file cấu hình tuỳ chọn không có) | Checked có thể hợp lý |
| Code dùng lambda / Stream | Tránh checked: chúng không đi qua `Function` được |
| Lỗi nghiêm trọng của JVM (`Error`) | Không bắt, để tiến trình chết và khởi động lại |

Hầu hết framework hiện đại (Spring, Hibernate) đã chuyển sang unchecked. Checked exception không sai, nhưng chỉ có giá trị khi nơi gọi thật sự làm được gì đó ngoài ném tiếp.

**Nơi bắt exception:**

| Tầng | Nên làm |
|---|---|
| Repository / client | Bọc lỗi kỹ thuật thành exception có ý nghĩa, giữ cause |
| Service | Ném exception nghiệp vụ; chỉ bắt khi có cách xử lý thay thế (retry, fallback) |
| Controller advice | Chuyển thành HTTP response, log lỗi không mong đợi một lần |

## 7. Góc phỏng vấn

Câu Junior hỏi định nghĩa; câu Middle hỏi bạn thiết kế việc xử lý lỗi cho cả service ra sao.

:::interview "Checked và unchecked exception khác nhau thế nào?"
Checked (con của `Exception`, không phải `RuntimeException`) bị compiler bắt buộc `catch` hoặc `throws`; unchecked (`RuntimeException`, `Error`) thì không. Lúc chạy JVM đối xử như nhau, đây chỉ là quy tắc biên dịch. Nối vào thực tế: Spring chỉ rollback mặc định với unchecked; lỗi nghiệp vụ nên là unchecked và xử lý tập trung. Bị trừ điểm: nói "checked là lỗi nghiêm trọng hơn".
:::

:::interview "Bạn thiết kế exception cho một service Spring thế nào?"
Trả lời theo cấu trúc: (1) cây exception nghiệp vụ unchecked có mã lỗi; (2) bọc lỗi hạ tầng và luôn giữ cause; (3) `@RestControllerAdvice` chuyển thành `ProblemDetail`, không lộ stack trace; (4) log một lần ở tầng ngoài; (5) rollback: unchecked hoặc `rollbackFor`, không nuốt exception trong method `@Transactional`. Điểm cộng: nhắc chi phí tạo exception và không dùng exception cho luồng thông thường.
:::

## Key takeaways

- Exception dừng method hiện tại và đi ngược lên chuỗi lời gọi tới `catch` phù hợp; `finally` luôn chạy.
- Checked/unchecked chỉ là quy tắc của compiler; Spring mặc định chỉ rollback với unchecked và `Error`.
- Bọc lỗi luôn truyền cause; không nuốt exception; không `return` trong `finally`.
- Dùng try-with-resources để đóng tài nguyên; lỗi từ `close()` nằm trong suppressed.
- Xử lý tập trung bằng `@RestControllerAdvice`, log một lần, không lộ stack trace cho client.
