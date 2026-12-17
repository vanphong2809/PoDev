---
id: art-java-exception-handling
slug: java-exception-handling
title: "Exception trong Java: checked, unchecked, try-with-resources và thiết kế lỗi cho service"
summary: "Cơ chế lan truyền exception, try-with-resources với suppressed exception, bẫy rollback @Transactional/UnexpectedRollbackException, thiết kế BusinessException + ProblemDetail trong Spring Boot 3 và checklist review PR."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 19
tags: [exception, checked, unchecked, try-with-resources, controlleradvice, transactional]
updatedAt: 2026-12-12
relatedQuestions: [q-java-09, q-java-29]
relatedArticles: [java-core-essentials, java-thread-basics, java-io-files]
---

Một khối `catch` viết ẩu hay một checked exception đặt nhầm chỗ trong method `@Transactional` có thể âm thầm trừ tiền khách dù đơn đã hết hàng, làm mất sạch stack trace gốc, hoặc biến một lỗi đơn giản thành 5 cụm log trùng nhau. Bài này đi từ cơ chế lan truyền exception và **try-with-resources** tới cách thiết kế cây exception, xử lý rollback đúng và chuẩn hoá phản hồi lỗi **`ProblemDetail`** trong Spring Boot 3.

*(Đã phân biệt rõ checked và unchecked? Bạn có thể lướt nhanh Mục 1 rồi đi thẳng xuống Mục 2–3 để xem sơ đồ `suppressed exception`, luồng `@Transactional`/`UnexpectedRollbackException`, xử lý lỗi async và Checklist review PR.)*

## 1. Bài toán thực tế và bản chất Exception trong Java

### 1.1 Nỗi đau trong luồng đặt hàng ShopNow

Đoạn code dưới đây gom đúng bốn lỗi xử lý exception từng gây sự cố thật trong luồng đặt hàng **ShopNow**:

```java
// TRƯỚC KHI SỬA: 4 lỗi kinh điển trong cùng một luồng đặt hàng
@Transactional
public OrderId placeOrder(Order cmd) throws LegacyStockException {
    walletService.debit(cmd.customerId(), cmd.totalVnd());
    inventoryClient.reserve(cmd.sku()); // ném checked exception -> tiền KHÔNG rollback!
    try {
        orderRepository.save(cmd);
    } catch (Exception e) {
        // 1) Nuốt lỗi -> API trả 200 OK dù không lưu được đơn!
    }
    return cmd.id();
}

// Ở tầng ngoài: log rồi ném lại (một lỗi nổ 5 cụm log) và đánh mất cause gốc
catch (IOException e) {
    log.error("Lỗi gọi cổng thanh toán", e);
    throw new PaymentGatewayException(e.getMessage()); // mất stack trace gốc!
}
```

Cộng thêm việc không có bộ xử lý lỗi tập trung ở tầng API, người dùng còn nhận HTTP 500 kèm nguyên stack trace làm lộ tên class và cấu trúc nội bộ.

### 1.2 Cây `Throwable`, Checked vs Unchecked và mô hình tư duy

Mọi thứ ném được (`throw`) đều kế thừa từ `Throwable`:

```text
                Throwable
               /         \
           Error         Exception
   (OOM, StackOverflow)   /        \
                 IOException      RuntimeException
                 SQLException     IllegalArgumentException
                  (checked)       NullPointerException
                                  (unchecked)
```

Phân biệt hai nhóm chỉ nằm ở **yêu cầu của compiler lúc biên dịch** (lúc chạy, JVM xử lý cả hai giống hệt nhau):
- **Checked exception** (con của `Exception`, trừ `RuntimeException`): compiler bắt buộc bạn `catch` hoặc khai báo `throws` để đẩy trách nhiệm lên nơi gọi.
- **Unchecked exception** (`RuntimeException`, `Error` và các lớp con): compiler không ép khai báo. Riêng **`Error`** (`OutOfMemoryError`, `StackOverflowError`) là lỗi nghiêm trọng của JVM — ứng dụng không nên bắt mà để tiến trình dừng và được khởi động lại.

**Mô hình tư duy trước khi viết `catch`:** luôn hỏi hai câu — *"Tầng này có cách xử lý khác thật sự (retry, fallback) không?"* và *"Ai là người ghi log lỗi này?"*. Chỉ bắt ở tầng biết cách xử lý khác, và chỉ ghi log lỗi ở **đúng một tầng** ngoài cùng.

## 2. Cơ chế lan truyền, `try-with-resources` và chi phí tạo Exception

### 2.1 Lan truyền exception, exception table và chi phí stack trace

Khi dòng `throw new OutOfStockException(sku)` chạy:
1. JVM tạo object exception và chụp **stack trace** (toàn bộ chuỗi lời gọi qua `fillInStackTrace()`).
2. Method hiện tại dừng ngay lập tức.
3. JVM tra **exception table** của method để tìm khối `catch` khớp kiểu; không thấy thì rút khỏi frame hiện tại và đi ngược lên method đã gọi.
4. Mọi khối `finally` gặp trên đường đi lên đều được thực thi.
5. Gặp `catch` khớp thì chạy khối đó; nếu đi tới đỉnh mà không ai bắt thì thread dừng (trong Spring MVC, tầng DispatcherServlet/advice chặn lại để trả HTTP response).

**Hai sự thật về hiệu năng thường bị hiểu nhầm:**
- **Bọc `try` không làm chậm nhánh chạy thành công:** compiler không chèn lệnh `if` vào luồng bình thường mà ghi bảng tra cứu ngoại lệ riêng; JVM chỉ tra bảng khi thực sự có `throw`.
- **Tạo exception mới là phần tốn kém:** chụp stack trace trong Spring có hàng chục tầng proxy rất đắt CPU, nên **không bao giờ dùng exception để điều khiển luồng bình thường**. Nếu một exception nghiệp vụ nổ hàng nghìn lần/giây và không cần stack trace, bạn có thể tắt nó bằng constructor `super(msg, null, false, false)` (`writableStackTrace = false`).
- **Tối ưu ngầm của HotSpot (`-XX:+OmitStackTraceInFastThrow`):** bật mặc định — nếu một chỗ code đã JIT biên dịch ném `NullPointerException`, `ArithmeticException`, `ArrayIndexOutOfBoundsException` hay `ClassCastException` quá nhiều lần, JVM sẽ ném một object dựng sẵn **không có stack trace**. Khi thấy log chỉ có một dòng `java.lang.NullPointerException` trơ trọi, hãy lội về **lần lỗi sớm nhất** trong log hoặc tắt cờ bằng `-XX:-OmitStackTraceInFastThrow`. Ngoài ra, từ **Java 14/15** thông báo NPE chi tiết chỉ rõ chính xác biến nào bị `null`.

### 2.2 `try-with-resources` và `suppressed exception` (Before → After)

Đóng file hay kết nối thủ công trong `finally` chứa một cái bẫy chết người: nếu thân `try` ném `IOException` và lệnh `writer.close()` trong `finally` cũng ném lỗi, **lỗi từ `close()` sẽ đè mất lỗi gốc**. (Tương tự, đặt `return` trong `finally` cũng nuốt luôn exception đang đi lên.)

**`try-with-resources`** (Java 7+, hỗ trợ biến `final` hoặc effectively final từ Java 9) giải quyết triệt để cho mọi tài nguyên cài `AutoCloseable`: đóng ngược thứ tự khai báo và giữ nguyên lỗi chính, đồng thời đính lỗi `close()` vào danh sách **suppressed exception** (`getSuppressed()`):

```flow
title: try-with-resources giữ lỗi gốc và gắn lỗi close() vào suppressed
actors: ReportExporter, BufferedWriter, ResultSet, Caller
ReportExporter -> BufferedWriter: mở tài nguyên #1 (Files.newBufferedWriter)
ReportExporter -> ResultSet: mở tài nguyên #2 (statement.executeQuery)
ReportExporter -x BufferedWriter: writer.write() lỗi (ví dụ hết đĩa -> IOException A) | Lưu A làm lỗi chính (primary).
ReportExporter -> ResultSet: tự đóng #2 trước (ngược thứ tự mở): rs.close()
ReportExporter -> BufferedWriter: tự đóng #1 sau: writer.close()
BufferedWriter -x ReportExporter: close() cũng ném IOException B | Compiler bọc catch(closeError) -> A.addSuppressed(B).
ReportExporter -x Caller: ném IOException A (kèm B trong A.getSuppressed()) | Không bao giờ làm mất nguyên nhân gốc!
note: Nếu tự viết finally { writer.close(); }, lỗi B sẽ đè mất hoàn toàn lỗi A
```

```java
// SAU KHI SỬA: tự đóng ngược thứ tự (rs trước, writer sau), giữ nguyên lỗi gốc + suppressed
try (var writer = Files.newBufferedWriter(path);
     var rs = statement.executeQuery(sql)) {
    while (rs.next()) {
        writer.write(rs.getString("id"));
        writer.newLine();
    }
} catch (IOException | SQLException e) { // multi-catch (Java 7+)
    throw new ReportException("Không xuất được báo cáo " + path, e);
}
```

Lưu ý: khối `finally` (và `try-with-resources`) sẽ **không** chạy nếu tiến trình gọi `System.exit()` hoặc bị OS giết đột ngột (`SIGKILL` / OOMKiller). Không bao giờ dựa vào `finally` cho thao tác bắt buộc phải hoàn tất như ghi nhận thanh toán — hãy dùng DB transaction hoặc Transactional Outbox.

## 3. Thiết kế Exception cho Spring Boot Service và `@Transactional`

### 3.1 Quy tắc rollback và bẫy `UnexpectedRollbackException`

Spring thực thi `@Transactional` qua một **proxy** bọc quanh method:
- Method ném **`RuntimeException` hoặc `Error`** → proxy **rollback**.
- Method ném **checked exception** → proxy mặc định vẫn **commit** (trừ khi khai báo `@Transactional(rollbackFor = ...)`).
- Bạn `catch` exception ngay trong method `@Transactional` mà không ném lại → proxy thấy method trả về bình thường nên **commit**.

Sơ đồ dưới đây cho thấy luồng chuẩn khi dùng unchecked `BusinessException` đi cùng bẫy **`UnexpectedRollbackException`** khi hai method `@Transactional` lồng nhau (`Propagation.REQUIRED`):

```flow
title: Exception qua @Transactional proxy và @RestControllerAdvice
actors: ControllerAdvice, OrderProxy (@Transactional), OrderService, VoucherProxy (@Transactional)
ControllerAdvice -> OrderProxy (@Transactional): POST /api/orders -> mở TX #1
OrderProxy (@Transactional) -> OrderService: placeOrder()
OrderService -> VoucherProxy (@Transactional): applyVoucher() (dùng chung TX #1)
VoucherProxy (@Transactional) -x OrderService: ném VoucherExpiredException (unchecked) | VoucherProxy đánh dấu TX #1 là rollback-only!
OrderService -> OrderService: catch VoucherExpiredException rồi chạy tiếp! | Tưởng đã xử lý xong để tạo đơn không voucher.
OrderService --> OrderProxy (@Transactional): trả OrderId bình thường
OrderProxy (@Transactional) -x ControllerAdvice: commit TX #1 -> UnexpectedRollbackException! | TX đã bị đánh dấu rollback-only nên huỷ toàn bộ đơn.
ControllerAdvice --> ControllerAdvice: log 1 lần và trả ProblemDetail HTTP 500
note: Nếu placeOrder() không nuốt mà để OutOfStockException đi qua, TX #1 rollback sạch và trả 409 Conflict
```

Ba cách xử lý đúng khi muốn "voucher hết hạn vẫn cho đặt đơn": *(1) kiểm tra điều kiện trước (không dùng exception cho tình huống bình thường)*, *(2) tách `apply()` sang `REQUIRES_NEW` (lưu ý tốn thêm 1 connection DB)*, hoặc *(3) khai báo `noRollbackFor = VoucherExpiredException.class`* trên `apply()` (xem sâu hơn ở bài [`@Transactional` từ A–Z](spring-transactional)).

### 3.2 Cây `BusinessException`, bọc `cause` và `@RestControllerAdvice`

Xây cây exception nghiệp vụ kế thừa `RuntimeException` kèm `errorCode` ổn định để Spring tự rollback và API trả lỗi nhất quán:

```java
public abstract class BusinessException extends RuntimeException {
    private final String errorCode;

    protected BusinessException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public String errorCode() {
        return errorCode;
    }
}

public class OutOfStockException extends BusinessException {
    public OutOfStockException(String sku) {
        super("OUT_OF_STOCK", "Sản phẩm " + sku + " đã hết hàng");
    }
}
```

Khi gọi tầng hạ tầng (HTTP, DB, file), bọc lỗi kỹ thuật thành exception mang nghĩa nghiệp vụ và **luôn truyền `e` làm tham số `cause`** để giữ nguyên phần `Caused by:` trong stack trace:

```java
public PaymentResult charge(Order order) {
    try {
        return httpClient.post("/charge", toRequest(order));
    } catch (IOException e) {
        throw new PaymentGatewayException("Lỗi gọi cổng thanh toán cho đơn " + order.id(), e);
    }
}
```

Tập trung chuyển đổi sang chuẩn **RFC 9457 `ProblemDetail`** (Spring 6 / Spring Boot 3) tại `@RestControllerAdvice`. Cho class kế thừa `ResponseEntityExceptionHandler` để các lỗi chuẩn 4xx của Spring MVC (như `@Valid` validation fail, sai JSON) không bị khối `@ExceptionHandler(Exception.class)` nuốt thành 500 (và đảm bảo Spring Security vẫn trả 401/403 đúng):

```java
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    ProblemDetail handleBusiness(BusinessException e) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        pd.setProperty("errorCode", e.errorCode());
        return pd; // lỗi nghiệp vụ đã lường trước: không log mức ERROR kèm stack trace
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail handleUnexpected(Exception e) {
        log.error("Lỗi hệ thống không mong đợi", e); // log ĐÚNG 1 LẦN đủ cause và stack trace
        return ProblemDetail.forStatusAndDetail(
            HttpStatus.INTERNAL_SERVER_ERROR,
            "Có lỗi xảy ra, vui lòng thử lại sau"    // không lộ stack trace ra client
        );
    }
}
```

### 3.3 Exception trong code bất đồng bộ và bộ Test 3 tầng

Trong thread chạy nền, `executor.submit(() -> ...)` **cất exception vào trong `Future`** và hoàn toàn im lặng nếu không ai gọi `get()` — nguyên nhân phổ biến của lỗi "job chết mà không có dòng log nào". Hãy xử lý lỗi tường minh hoặc dùng `CompletableFuture` kèm gỡ bọc `CompletionException`:

```java
CompletableFuture
    .supplyAsync(() -> emailClient.sendConfirmation(order), executor)
    .whenComplete((receipt, error) -> {
        if (error != null) {
            Throwable cause = (error instanceof CompletionException ce) ? ce.getCause() : error;
            log.warn("Gửi email thất bại cho đơn {}", order.id(), cause);
        }
    });
```

Phân biệt nhanh: `whenComplete` chỉ quan sát (future vẫn ở trạng thái lỗi), còn `exceptionally`/`handle` biến lỗi thành giá trị thay thế để chuỗi chạy tiếp. Với `@Async` trả `void` trong Spring, lỗi đi qua `AsyncUncaughtExceptionHandler` (mặc định chỉ log ERROR). Và với tác vụ không được phép mất khi pod tắt (email xác nhận, đối soát), hãy ghi vào bảng **Transactional Outbox** trong cùng transaction đặt hàng thay vì chỉ đẩy vào thread pool trong RAM.

Cuối cùng, khoá chặt hợp đồng báo lỗi bằng test ở cả 3 tầng (kèm 1 integration test cố ý gây lỗi bước cuối `placeOrder()` để khẳng định số dư ví được rollback nguyên vẹn):

```java
// 1. Tầng service: đúng loại exception và errorCode
assertThatThrownBy(() -> orderService.placeOrder(soldOutCart))
    .isInstanceOf(OutOfStockException.class)
    .extracting("errorCode").isEqualTo("OUT_OF_STOCK");

// 2. Tầng bọc lỗi: giữ nguyên cause gốc
assertThatThrownBy(() -> gateway.charge(order))
    .isInstanceOf(PaymentGatewayException.class)
    .hasCauseInstanceOf(SocketTimeoutException.class);

// 3. Tầng web: trả ProblemDetail 409 và không lộ stack trace
mockMvc.perform(post("/api/orders").contentType(APPLICATION_JSON).content(soldOutCartJson))
    .andExpect(status().isConflict())
    .andExpect(jsonPath("$.errorCode").value("OUT_OF_STOCK"))
    .andExpect(jsonPath("$.trace").doesNotExist());
```

## 4. Bẫy thường gặp và over-engineering

### 4.1 Nuốt exception (`catch` rỗng hoặc chỉ `printStackTrace()`)

- **Triệu chứng:** API trả 200 OK nhưng dữ liệu không lưu xuống DB, log hệ thống sạch bóng không có dấu vết lỗi.
- **Nguyên nhân:** Viết `catch (Exception e) {}`, hoặc dùng `e.printStackTrace()` ghi thẳng ra `System.err` ngoài hệ thống log tập trung, hoặc nộp task bằng `executor.submit()` mà không đọc `Future`.
- **Cách phát hiện:** Bật rule SonarQube *"empty catch blocks"* và rà mọi chỗ `catch (Exception` hoặc `executor.submit` khi review.
- **Cách sửa:** Hoặc xử lý có chủ đích (retry, fallback có log rõ), hoặc bọc lại kèm `cause` rồi ném tiếp; không giữ `catch` rỗng.

### 4.2 Log rồi ném lại ở nhiều tầng và đánh mất `cause` gốc

- **Triệu chứng:** Một sự cố timeout tạo ra 4–5 stack trace trùng nhau trên Kibana; hoặc log chỉ hiện `"Lỗi gọi cổng thanh toán"` mà không có dòng `Caused by:`.
- **Nguyên nhân:** Cả Repository, Service và Controller đều gọi `log.error` trước khi `throw`; và lúc bọc exception chỉ truyền `e.getMessage()` thay vì truyền object `e`.
- **Cách phát hiện:** Tìm các khối `catch` vừa có `log.error` vừa có `throw`; tìm constructor custom exception không nhận `Throwable cause`.
- **Cách sửa:** Ở mỗi tầng chọn đúng một việc (hoặc xử lý + log, hoặc bọc kèm `e` rồi ném tiếp không log); dồn việc ghi log lỗi hệ thống về `@RestControllerAdvice` hoặc điểm đầu của job nền.

### 4.3 `return` hoặc `throw` đè trong `finally`

- **Triệu chứng:** Method lẽ ra phải báo lỗi nhưng lại trả về giá trị thành công; hoặc lỗi `IOException` lúc ghi file biến mất, chỉ thấy lỗi phụ lúc đóng stream.
- **Nguyên nhân:** Đặt `return` trong `finally` hoặc đóng tài nguyên thủ công bằng `finally { writer.close(); }`.
- **Cách phát hiện:** Bật cờ compiler `-Xlint:finally` hoặc cảnh báo SonarQube; kiểm tra mọi khối `finally` có đóng stream thủ công không.
- **Cách sửa:** Chỉ dùng `finally` để dọn dẹp không ném lỗi và không `return`; luôn dùng `try-with-resources` cho mọi `AutoCloseable`.

### 4.4 Dùng exception điều khiển luồng bình thường hoặc tạo quá nhiều checked exception

- **Triệu chứng:** CPU tăng vọt khi tìm sản phẩm không thấy hoặc kiểm tra voucher sai vì ném exception liên tục; code Stream/lambda ngập `try-catch` lồng nhau chỉ để bọc checked exception.
- **Nguyên nhân:** Ném `NotFoundException` cho truy vấn mà "không thấy" là chuyện thường, hoặc thiết kế mọi lỗi nghiệp vụ là checked exception.
- **Cách phát hiện:** Flamegraph cho thấy `Throwable.fillInStackTrace` chiếm nhiều CPU; nhiều khối `try-catch` vô nghĩa trong lambda.
- **Cách sửa:** Dùng `Optional` cho kết quả có thể vắng mặt, dùng `if` kiểm tra điều kiện bình thường, và dùng unchecked `BusinessException` cho lỗi nghiệp vụ.

:::pitfall Tuyệt đối không nuốt `InterruptedException`
**Interrupt** là tín hiệu yêu cầu thread dừng sạch (ví dụ khi pod tắt theo `SIGTERM`). Nếu bạn viết `catch (InterruptedException e) {}` rồi bỏ qua, tín hiệu dừng bị mất và thread treo mãi khiến shutdown thất bại. Khi bắt `InterruptedException` mà không ném tiếp, **bắt buộc** gọi `Thread.currentThread().interrupt()` để khôi phục cờ interrupt rồi thoát sớm (xem [Thread cơ bản](java-thread-basics)).
:::

## 5. Trade-off và khi nào không dùng

**Chọn cơ chế báo kết quả bất thường:**

| Cơ chế | Ưu điểm | Đánh đổi | Phù hợp khi |
|---|---|---|---|
| **Trả mã lỗi / `null`** | Không tốn chi phí stack trace | Dễ quên kiểm tra, lỗi lan âm thầm thành NPE | Tránh dùng cho lỗi thật |
| **`Optional<T>`** | Rõ ràng "có thể không có", nhẹ | Không mang mã lỗi hay chi tiết lý do | Tìm kiếm không thấy là bình thường (`findBySku`) |
| **Unchecked Exception** | Không thể bỏ qua, Spring tự rollback, sạch trong Stream | Tốn chi phí `fillInStackTrace` nếu nổ liên tục | **Mặc định** cho lỗi nghiệp vụ & lỗi hạ tầng đã bọc |
| **Checked Exception** | Ép nơi gọi xử lý ngay lúc biên dịch | Phá chữ ký Stream/lambda, Spring không tự rollback | Lỗi cục bộ nơi gọi gần nhất khôi phục được ngay |

**Phân vai xử lý exception theo tầng trong Spring Boot:**

| Tầng | Trách nhiệm |
|---|---|
| **Repository / HTTP Client** | Bọc lỗi hạ tầng (`IOException`, `SQLException`) thành exception rõ nghĩa, **giữ `cause`** |
| **Service** | Ném `BusinessException` (unchecked); chỉ `catch` khi thực sự retry hoặc fallback |
| **`@RestControllerAdvice`** | Chuyển sang `ProblemDetail` (4xx/5xx), giấu stack trace, **log lỗi hệ thống đúng 1 lần** |

```text
"Không tìm thấy" là kết quả bình thường? -> trả Optional<T>
Lỗi lập trình (null, tham số sai)?       -> IllegalArgument/State
Lỗi nghiệp vụ trong Spring?              -> unchecked BusinessException
Tài nguyên AutoCloseable (file, JDBC)?   -> try-with-resources
Task nền chạy bằng Executor?             -> catch/CompletableFuture/Outbox
```

## 6. Checklist khi Review PR

- **Có method `@Transactional` nào ném checked exception mà thiếu `rollbackFor`, hoặc tự `catch` lỗi rồi không ném lại không?** Rủi ro lớn nhất làm lệch dữ liệu tiền và đơn hàng.
- **Có chỗ nào `throw new CustomException(e.getMessage())` làm mất `cause`, hay vừa `log.error` vừa `throw` không?** Bắt buộc truyền `e` và bỏ log thừa ở tầng giữa.
- **Mọi file, `InputStream`, `ResultSet`, `Connection` đã nằm trong `try-with-resources` chưa?** Không chấp nhận đóng thủ công trong `finally`.
- **`@RestControllerAdvice` có kế thừa `ResponseEntityExceptionHandler` và đảm bảo không lộ stack trace trong response JSON chưa?** Kiểm tra bằng test `MockMvc` (`$.trace` không tồn tại).
- **Có chỗ nào nuốt `InterruptedException` hay gọi `executor.submit(...)` mà bỏ quên `Future` không?** Yêu cầu khôi phục `Thread.currentThread().interrupt()` và gắn nhánh xử lý lỗi tường minh.

## 7. Góc phỏng vấn

:::interview "Checked và unchecked exception khác nhau thế nào? `try-with-resources` giải quyết vấn đề gì?"
- **Checked exception** (con của `Exception` nhưng không phải `RuntimeException`, như `IOException`) bị **compiler** bắt buộc phải `catch` hoặc khai báo `throws`. **Unchecked exception** (`RuntimeException`, `Error`) không bị ép. Lưu ý đây chỉ là luật lúc biên dịch; lúc chạy JVM đối xử cả hai như nhau.
- **`try-with-resources`** (Java 7+) tự động đóng mọi tài nguyên cài `AutoCloseable` theo **thứ tự ngược với lúc mở**, kể cả khi có exception. Quan trọng nhất: nếu cả thân `try` và `close()` cùng ném lỗi, nó **giữ lỗi chính** và gắn lỗi của `close()` vào `getSuppressed()` thay vì để `close()` đè mất lỗi gốc như khi viết `finally` thủ công.

**Follow-up hay gặp:**
- *"Spring `@Transactional` có rollback khi gặp checked exception không? Xử lý thế nào?"* → Không, mặc định Spring chỉ rollback với `RuntimeException` và `Error`; checked exception vẫn **commit**. Để sửa: dùng unchecked exception cho lỗi nghiệp vụ, hoặc khai báo tường minh `@Transactional(rollbackFor = ...)` nếu phải giữ checked exception từ thư viện cũ.
- *"Vì sao nhiều framework hiện đại (Spring, Hibernate) chuyển sang dùng unchecked exception?"* → Vì phần lớn lỗi hạ tầng (mất DB, timeout mạng) không thể khắc phục tại chỗ gọi trực tiếp; dùng checked buộc hàng loạt tầng trung gian phải khai báo `throws` thừa, phá vỡ tính đóng gói và không tương thích trực tiếp với functional interface (`Function`, `Predicate`) trong Java Stream/lambda.

**Bị trừ điểm:** nói "checked exception nghiêm trọng hơn unchecked", quên quy tắc rollback mặc định của Spring, hoặc chỉ nói `try-with-resources` "cho ngắn code" mà quên `suppressed exception`.
:::

:::interview "Bạn thiết kế xử lý exception cho một Spring Boot service như thế nào?"
Trình bày gọn theo 5 trục thực chiến:

1. **Cây `BusinessException` unchecked có `errorCode`:** mỗi lỗi nghiệp vụ là một lớp con (`OutOfStockException`, `VoucherExpiredException`), giúp `@Transactional` tự rollback và API thống nhất mã lỗi.
2. **Bọc lỗi hạ tầng giữ `cause`:** ở tầng client/repository, bọc `IOException`/`SQLException` thành exception rõ ngữ cảnh và luôn truyền `e` để giữ `Caused by:`.
3. **Xử lý tập trung tại `@RestControllerAdvice`:** kế thừa `ResponseEntityExceptionHandler`, trả chuẩn RFC 9457 `ProblemDetail` (`409`/`422` cho lỗi nghiệp vụ, `400` cho `@Valid`, `500` kèm câu thông báo chung cho lỗi không mong đợi — tuyệt đối không lộ stack trace).
4. **Log đúng một lần:** các tầng trong chỉ ném; tầng ngoài cùng (hoặc entry point của job/consumer) log một lần duy nhất cho lỗi 5xx.
5. **Tránh bẫy transaction & hiệu năng:** không nuốt lỗi trong `@Transactional`, cẩn thận `UnexpectedRollbackException` với `REQUIRED` lồng nhau, không dùng exception để điều khiển luồng thường (do chi phí `fillInStackTrace`).

**Follow-up hay gặp:**
- *"Nếu một method `@Transactional` gọi một method `@Transactional` khác (mặc định `REQUIRED`), bên trong ném unchecked exception rồi bên ngoài `catch` lại thì chuyện gì xảy ra?"* → Proxy bên trong đã đánh dấu transaction dùng chung là **rollback-only**. Khi method ngoài trả về bình thường và proxy ngoài cố commit, Spring sẽ rollback toàn bộ và ném **`UnexpectedRollbackException`**. Cần kiểm tra điều kiện trước, hoặc dùng `REQUIRES_NEW` / `noRollbackFor` tuỳ nghiệp vụ.
- *"Làm sao trả lỗi validation (`@Valid`) cùng định dạng `ProblemDetail`?"* → Cho `@RestControllerAdvice` kế thừa `ResponseEntityExceptionHandler` (từ Spring Boot 3 đã mặc định trả `ProblemDetail` cho `MethodArgumentNotValidException`), và override `handleMethodArgumentNotValid` để gắn thêm danh sách lỗi từng field vào `pd.setProperty("errors", ...)`.

**Bị trừ điểm:** để mỗi tầng tự `log.error` rồi `throw`, trả stack trace ra response, hoặc bọc exception mà chỉ truyền `e.getMessage()` làm mất `cause`.
:::

## Key takeaways

- Checked vs unchecked chỉ là quy tắc của compiler; Spring `@Transactional` mặc định chỉ rollback với unchecked exception và `Error`.
- Dùng `try-with-resources` cho mọi `AutoCloseable` để đóng ngược thứ tự và giữ lỗi chính cùng `suppressed exception`; không `return` trong `finally`.
- Thiết kế cây `BusinessException` unchecked có `errorCode`, bọc lỗi hạ tầng luôn truyền `cause`, và không dùng exception cho luồng bình thường.
- Xử lý tập trung qua `@RestControllerAdvice` kế thừa `ResponseEntityExceptionHandler`, trả `ProblemDetail`, log lỗi hệ thống đúng 1 lần và giấu stack trace.
- Không nuốt exception (đặc biệt `InterruptedException` và `executor.submit()`); tránh `UnexpectedRollbackException` khi catch lỗi transaction lồng nhau.
