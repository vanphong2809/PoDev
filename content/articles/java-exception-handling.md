---
id: art-java-exception-handling
slug: java-exception-handling
title: "Exception trong Java: checked, unchecked, try-with-resources và thiết kế lỗi cho service"
summary: "Exception lan truyền thế nào, checked khác unchecked ra sao, try-with-resources giải quyết gì, và cách thiết kế exception nghiệp vụ, xử lý tập trung, rollback đúng trong Spring."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 27
tags: [exception, checked, unchecked, try-with-resources, controlleradvice, transactional]
updatedAt: 2026-11-27
relatedQuestions: [q-java-09, q-java-29]
relatedArticles: [java-core-essentials, java-thread-basics, java-io-files]
---

Exception là cách Java báo rằng "có chuyện không ổn". Cách bạn xử lý exception quyết định service sẽ trả về lỗi rõ ràng, hay âm thầm làm sai dữ liệu. Những lỗi quen thuộc như nuốt mất exception, mất stack trace gốc, hay transaction không rollback thường xuất phát từ việc chưa hiểu exception đi từ nơi phát sinh tới nơi xử lý như thế nào. Khi phỏng vấn, "checked khác unchecked ra sao" thường là câu cho Junior, còn "thiết kế exception cho một service" hay dành cho Middle và Senior.

## 1. Tổng quan: exception là gì và tại sao cần xử lý đúng

Mục này trả lời: exception giải quyết vấn đề gì, các loại exception khác nhau ở đâu, và vì sao xử lý sai gây lỗi dữ liệu.

### 1.1 Vấn đề cần giải quyết

Bốn sự cố trong luồng đặt hàng của **ShopNow**:

- `placeOrder()` ném một checked exception khi hết hàng, nhưng tiền vẫn bị trừ vì transaction **không rollback**.
- Một đoạn `catch (Exception e) {}` nuốt lỗi kết nối database. API trả "đặt hàng thành công" nhưng **không có đơn nào được lưu**.
- Cùng một lỗi thanh toán xuất hiện **5 lần** trong log vì mỗi tầng đều log rồi ném lại; khi điều tra, không ai biết lần nào là gốc.
- Người dùng nhận HTTP 500 kèm **cả stack trace** trong body, lộ tên class và cấu trúc bên trong hệ thống.

### 1.2 Exception là gì

**Exception** là một object mô tả một tình huống bất thường. Có hai hành động gắn với nó:

- **Ném** (`throw`): xảy ra ở nơi **phát hiện** lỗi.
- **Bắt** (`catch`): xảy ra ở nơi **biết cách xử lý** lỗi.

Hai nơi này thường khác nhau. Khi một exception được ném, method hiện tại dừng ngay. Exception đi ngược lên qua các method đã gọi nó, cho tới khi gặp một khối `catch` phù hợp.

**Một hình ảnh để dễ nhớ** là cách báo sự cố trong siêu thị:

| Trong siêu thị | Trong Java |
|---|---|
| Nhân viên quầy phát hiện hàng hỏng | Ném exception |
| Không tự xử lý được nên báo trưởng ca, trưởng ca báo quản lý | Exception đi ngược lên các method gọi |
| Người có thẩm quyền giải quyết | Khối `catch` bắt exception |
| Mọi người đều lờ đi, hàng hỏng vẫn được bán | **Nuốt exception**: bắt rồi không làm gì |

Phép so sánh này sai ở một điểm: trong Java, việc "báo lên cấp trên" diễn ra tự động. Việc của bạn là quyết định chỗ nào sẽ xử lý.

#### Hai nhóm exception

Mọi thứ ném được đều kế thừa từ `Throwable`:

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

Java chia chúng thành hai nhóm, khác nhau ở việc **compiler yêu cầu gì**:

| Nhóm | Gồm những class nào | Compiler yêu cầu gì |
|---|---|---|
| **Checked** | `Exception` và các class con, trừ `RuntimeException` và con của nó | Bắt buộc `catch`, hoặc khai báo `throws` để chuyển trách nhiệm cho nơi gọi |
| **Unchecked** | `RuntimeException`, `Error` và các class con | Không yêu cầu gì |

Riêng `Error` (như `OutOfMemoryError`, `StackOverflowError`) báo lỗi nghiêm trọng của JVM. Ứng dụng thường không nên bắt nó.

### 1.3 Dùng để làm gì

Trong một service, exception đảm nhận năm việc:

- **Báo lỗi nghiệp vụ:** hết hàng, voucher hết hạn, đơn đã bị huỷ.
- **Báo lỗi lập trình:** tham số `null`, trạng thái không hợp lệ.
- **Báo lỗi hạ tầng:** mất kết nối database, quá thời gian chờ khi gọi cổng thanh toán.
- **Điều khiển transaction:** trong Spring, exception ảnh hưởng tới việc transaction được commit (lưu lại) hay rollback (huỷ bỏ).
- **Quyết định response của API:** mỗi loại lỗi được chuyển thành một mã HTTP và một thông báo rõ ràng.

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

Giả sử method `InventoryClient.reserve()` phát hiện hết hàng và ném `OutOfStockException`. Sáu bước diễn ra:

1. JVM tạo object exception. **Stack trace** (danh sách các lời gọi dẫn tới đây) được ghi lại ngay lúc `new`.
2. Method `reserve()` dừng ngay tại dòng `throw`; các dòng phía sau không chạy.
3. JVM tìm khối `catch` phù hợp trong method hiện tại. Nếu không có, nó quay về method đã gọi (`OrderService.placeOrder()`) và tìm tiếp, cứ thế đi ngược lên.
4. Trên đường đi lên, mọi khối `finally` gặp phải **đều được chạy**.
5. Khi gặp một `catch` phù hợp (đúng kiểu của exception hoặc kiểu cha của nó), khối đó chạy. Sau đó chương trình chạy tiếp ở phía sau cấu trúc `try` đó.
6. Nếu không nơi nào bắt, thread kết thúc vì exception. Riêng trong Spring MVC, framework chặn exception ở tầng ngoài cùng và chuyển nó thành HTTP response.

```text
 Controller.create()        <-- @RestControllerAdvice bắt ở đây, trả HTTP 409
    OrderService.placeOrder()   (finally chạy, transaction rollback)
       InventoryClient.reserve()
          throw new OutOfStockException(sku)   <-- ném ở đây
```

Một điều cần biết: việc phân loại checked hay unchecked ở mục 1.2 **chỉ là quy tắc của compiler**. Lúc chạy, JVM đối xử với hai loại hoàn toàn giống nhau. Compiler bắt bạn xử lý checked exception để buộc nơi gọi phải nghĩ tới lỗi đó.

#### Khối `try` có làm chậm chương trình không

Khi không có lỗi thì gần như **không**. Compiler không chèn lệnh kiểm tra nào vào luồng chạy bình thường. Thay vào đó, nó tạo cho method một **bảng exception**. Mỗi dòng trong bảng có nội dung: "trong đoạn từ lệnh X tới lệnh Y, nếu có exception kiểu Z thì nhảy tới lệnh W".

JVM chỉ tra bảng này khi exception thật sự được ném (bước 3 ở trên). Nếu bảng không có dòng nào khớp, JVM rời method hiện tại và tra bảng của method gọi.

Vì vậy bọc code trong `try` không làm chậm đường chạy thành công. Phần tốn chi phí là **tạo** và **ném** exception (mục 3.4).

#### Exception không ai bắt trong thread chạy nền

Ở bước 6, kết cục phụ thuộc vào việc bạn chạy code bằng cách nào:

| Cách chạy code | Điều xảy ra khi không ai bắt exception |
|---|---|
| Thread tự tạo (`new Thread(...)`) | `UncaughtExceptionHandler` của thread được gọi; mặc định nó in stack trace ra `System.err`. Thread chết |
| `executor.execute(task)` | Giống trên; thread pool tạo thread mới để thay |
| `executor.submit(task)`, `CompletableFuture.supplyAsync` | Exception được **cất vào** `Future`. Không in gì cả; chỉ lộ ra khi có người gọi `get()` hoặc `join()` |

Dòng cuối cùng gây ra loại lỗi "job không chạy mà chẳng thấy báo gì": task được nộp bằng `submit` bị ném exception, không ai gọi `get()`, nên không có một dòng log nào (mục 4.5).

### 3.2 `finally` và try-with-resources

#### `finally` chạy khi nào

Khối `finally` chạy sau `try`, dù `try` kết thúc bình thường, kết thúc bằng `return`, hay ném exception.

Có một cái bẫy: nếu bên trong `finally` có `return`, hoặc `finally` ném một exception khác, thì kết quả của `try` **bị thay thế**. Exception đang đi lên lúc đó biến mất, không để lại dấu vết.

`finally` chỉ **không** chạy được trong vài tình huống đặc biệt: code gọi `System.exit()`; tiến trình JVM bị giết đột ngột (`kill -9`, hoặc container bị hệ điều hành giết vì hết bộ nhớ); hoặc luồng chạy không bao giờ ra khỏi `try`. Vì vậy đừng dựa vào `finally` cho những việc **bắt buộc** phải xảy ra, như ghi nhận một khoản thanh toán. Những việc đó cần transaction hoặc mẫu outbox (ghi việc cần làm vào database rồi xử lý sau).

#### try-with-resources làm gì

**try-with-resources** là cú pháp tự đóng **tài nguyên** như file, kết nối, kết quả truy vấn. Compiler sinh code thực hiện các bước sau:

1. Mở các tài nguyên theo thứ tự khai báo.
2. Chạy phần thân `try`.
3. Đóng các tài nguyên theo **thứ tự ngược lại**, kể cả khi có exception.
4. Nếu phần thân ném exception A, rồi `close()` lại ném exception B, thì A vẫn là exception chính. B được đính kèm vào A (gọi là **suppressed exception**, thêm bằng `addSuppressed`). Lỗi gốc không bị che mất.

Đoạn code sau viết tay lại (đã rút gọn) những gì compiler làm với một tài nguyên:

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

Điểm mấu chốt nằm ở biến `primary`. Nó ghi nhớ rằng đã có lỗi, để lỗi từ `close()` được đính kèm thay vì đè lên.

Nếu bạn tự viết đơn giản là `finally { writer.close(); }`, bạn mắc đúng cái bẫy ở trên: khi `close()` ném exception, exception gốc từ `write` biến mất.

#### Điều kiện sử dụng

- Tài nguyên phải implement interface `AutoCloseable`.
- Từ Java 9, nếu biến đã được khai báo từ trước và không bị gán lại (là `final` hoặc "effectively final"), bạn có thể viết ngắn `try (writer) { ... }`.

### 3.3 Spring rollback dựa vào exception

Spring thực hiện `@Transactional` bằng một **proxy**: một object đứng bọc bên ngoài method thật. Khi có lời gọi:

1. Proxy mở transaction rồi gọi method thật.
2. Nếu method trả về bình thường, proxy **commit**.
3. Nếu method ném exception, proxy xem **rollback rule** để quyết định.

Rollback rule mặc định như sau:

| Method ném ra | Proxy làm gì |
|---|---|
| `RuntimeException` hoặc `Error` | **Rollback** |
| Checked exception | Vẫn **commit** |

Dòng thứ hai thường gây bất ngờ. Mặc định này theo quy ước có từ thời EJB: checked exception được xem là một kết quả nghiệp vụ đã lường trước, nơi gọi sẽ xử lý. Đây chính là sự cố "hết hàng nhưng tiền vẫn bị trừ" ở mục 1.1.

Cũng cần lưu ý: nếu bạn **bắt** exception ngay trong method `@Transactional` và không ném lại, proxy không biết đã có lỗi, và vẫn commit.

#### Lỗi `UnexpectedRollbackException`

Đây là tình huống khó hiểu nhất khi exception gặp transaction:

1. `OrderService.placeOrder()` có `@Transactional`. Nó gọi `VoucherService.apply()`, method này cũng có `@Transactional`. Mặc định là `REQUIRED`, nghĩa là `apply()` **dùng chung** transaction đang có, không mở transaction mới.
2. `apply()` ném `VoucherExpiredException`. Khi exception đi qua proxy của `apply()`, proxy này không tự rollback được vì transaction không phải do nó mở. Thay vào đó, nó **đánh dấu cả transaction là rollback-only** (chỉ được phép rollback).
3. `placeOrder()` bắt exception, với ý định "voucher hết hạn thì cứ đặt hàng không dùng voucher", rồi trả về bình thường.
4. Proxy của `placeOrder()` định commit, nhưng thấy dấu rollback-only. Nó rollback và ném `UnexpectedRollbackException`.

Kết quả là đơn hàng **không được tạo**, dù người viết code tưởng đã xử lý xong lỗi.

Có ba cách sửa, chọn theo ý định:

| Cách sửa | Khi nào hợp |
|---|---|
| Kiểm tra voucher **trước**, không dùng exception cho trường hợp đoán trước được | Voucher hết hạn là chuyện bình thường |
| Cho `apply()` chạy trong transaction riêng (`REQUIRES_NEW`) | Việc của `apply()` độc lập với đơn hàng. Lưu ý cách này chiếm thêm một kết nối database |
| Khai báo `noRollbackFor = VoucherExpiredException.class` trên `apply()` | Exception này không làm dữ liệu sai |

Cách các transaction lồng nhau hoạt động (propagation) được giải thích kỹ ở bài `@Transactional` từ A–Z.

### 3.4 Tạo exception tốn gì

Phần tốn kém nhất của một exception là **ghi stack trace**. Mỗi lần bạn `new` một exception, JVM thu thập toàn bộ chuỗi lời gọi hiện tại (method `fillInStackTrace`). Trong ứng dụng Spring, chuỗi này thường rất dài. Nếu việc đó xảy ra hàng nghìn lần mỗi giây, chi phí trở nên đáng kể. Đây là lý do không dùng exception để điều khiển luồng xử lý bình thường.

Ngoài chi phí, có ba hành vi của JVM ảnh hưởng tới thông tin bạn đọc được từ exception.

#### Bạn có thể chủ động tắt stack trace

`Throwable` có một constructor `protected` với tham số `writableStackTrace`. Truyền `false` thì JVM bỏ qua việc ghi stack trace.

Cách này hợp với exception nghiệp vụ được ném rất thường xuyên, mà stack trace không cho thêm thông tin gì, ví dụ lỗi "voucher không hợp lệ" từ một API công khai chuyên để kiểm tra voucher. Đổi lại, khi cần điều tra bạn không biết exception được ném từ đâu.

#### JVM có thể tự bỏ stack trace

HotSpot có một tối ưu áp dụng cho vài exception do chính JVM ném ra, như `NullPointerException`, `ArithmeticException`, `ArrayIndexOutOfBoundsException`, `ClassCastException`. Nếu cùng một chỗ trong code (đã được JIT biên dịch) ném loại lỗi này quá nhiều lần, HotSpot chuyển sang ném một object tạo sẵn **không có stack trace**. Tối ưu này bật mặc định (`-XX:+OmitStackTraceInFastThrow`).

Triệu chứng là log production chỉ còn một dòng `java.lang.NullPointerException` trơ trọi. Có hai cách lấy lại thông tin:

- tìm lần xuất hiện **sớm nhất** trong log, khi đó stack trace vẫn đầy đủ;
- hoặc tắt tối ưu bằng `-XX:-OmitStackTraceInFastThrow`.

#### Thông báo `NullPointerException` chi tiết

Từ Java 14 (bật mặc định từ Java 15), thông báo NPE chỉ rõ cái gì bị `null`. Ví dụ: `Cannot invoke "Promotion.getDiscountPercent()" because "order.promotion" is null`. Thường chỉ cần đọc dòng này là biết nguyên nhân, không phải chạy lại để dò.

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây sửa bốn sự cố của ShopNow.

### 4.1 Cây exception nghiệp vụ

Đội ShopNow tạo một class cha chung cho mọi lỗi nghiệp vụ. Class này là unchecked, và mang một **mã lỗi** để API trả về theo một kiểu thống nhất. Mỗi lỗi cụ thể là một class con:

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

Thiết kế này mang lại hai điều, nhờ `BusinessException` kế thừa `RuntimeException`:

- `placeOrder()` không phải khai báo `throws`.
- Theo rollback rule mặc định, transaction tự rollback khi các lỗi này xảy ra. Sự cố tiền bị trừ được giải quyết.

Nếu thư viện cũ buộc bạn phải giữ một checked exception, hãy khai báo rõ `@Transactional(rollbackFor = LegacyStockException.class)`.

### 4.2 Bọc lỗi hạ tầng, giữ nguyên nguyên nhân

Tầng nghiệp vụ không nên phải hiểu lỗi kỹ thuật của tầng dưới, như `IOException` từ thư viện gọi HTTP. Ta **bọc** lỗi đó trong một exception mang ý nghĩa với tầng trên. Hãy để ý tham số thứ hai, `e`:

```java
public PaymentResult charge(Order order) {
    try {
        return httpClient.post("/charge", toRequest(order));
    } catch (IOException e) {
        throw new PaymentGatewayException("Không gọi được cổng thanh toán cho đơn " + order.id(), e);
    }
}
```

Tham số `e` được lưu làm **cause** (nguyên nhân) của exception mới, nên stack trace gốc không bị mất. Khi đọc log, bạn thấy cả hai tầng thông tin:

- dòng đầu cho biết **việc gì** thất bại (thanh toán đơn nào);
- phần `Caused by: java.net.SocketTimeoutException` cho biết **vì sao** (quá thời gian chờ ở tầng mạng).

### 4.3 Xử lý tập trung, log một lần

Thay vì mỗi tầng tự `catch` rồi ghi log, ta để exception đi lên tới **một nơi duy nhất**. Trong Spring, nơi đó là class có `@RestControllerAdvice`, chuyên xử lý exception cho mọi controller. Đoạn code dưới đây trả lỗi theo định dạng `ProblemDetail` (có từ Spring 6, Spring Boot 3) và không để lộ stack trace ra ngoài:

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

Hai method xử lý hai loại lỗi theo hai cách khác nhau:

| Loại lỗi | Có ghi log kèm stack trace? | Client nhận gì |
|---|---|---|
| Lỗi nghiệp vụ (`BusinessException`) | Không, vì đây là tình huống đã lường trước | Mã 409, thông báo lỗi và `errorCode` |
| Mọi lỗi khác | Có, ghi **một lần**, đủ stack trace và cause | Mã 500 và một câu chung chung |

Cách tổ chức này giải quyết cùng lúc hai sự cố "một lỗi bị log 5 lần" và "lộ stack trace cho người dùng": các tầng bên trong chỉ ném, còn tầng ngoài cùng quyết định ghi log gì và trả gì cho client.

Có một điểm cần cẩn thận khi dùng thật. Method bắt `Exception.class` cũng có thể bắt luôn những lỗi của Spring MVC vốn phải trả mã 4xx, như request sai định dạng, và biến chúng thành 500. Cách thường dùng là cho class advice kế thừa `ResponseEntityExceptionHandler`, class này đã xử lý sẵn các lỗi chuẩn của Spring MVC. Nếu dùng Spring Security, cũng cần kiểm tra các lỗi phân quyền không bị biến thành 500.

### 4.4 Đóng tài nguyên bằng try-with-resources

Xét chức năng xuất báo cáo đơn hàng ra file. Có hai tài nguyên phải được đóng là file đang ghi và kết quả truy vấn, kể cả khi có lỗi giữa chừng. Khai báo cả hai trong ngoặc của `try`:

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

Bạn không phải viết dòng `close()` nào:

- `rs` được đóng trước, rồi tới `writer`, tức ngược với thứ tự khai báo.
- Nếu cả `write` và `close` đều lỗi, lỗi của `write` là lỗi chính. Lỗi của `close` được giữ trong `getSuppressed()`.
- Cú pháp `catch (IOException | SQLException e)` gọi là **multi-catch**: một khối xử lý chung cho hai loại lỗi.

### 4.5 Exception trong code bất đồng bộ

Để API trả về nhanh, ShopNow gửi email xác nhận trong một thread chạy nền. Với phiên bản dưới đây, khi máy chủ email từ chối, lỗi biến mất hoàn toàn (xem bảng về thread chạy nền ở mục 3.1):

```java
executor.submit(() -> emailClient.sendConfirmation(order));     // exception cất trong Future, không ai đọc
```

Có hai cách sửa, tuỳ bạn có cần dùng kết quả gửi email hay không:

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

Bốn điểm cần làm đúng:

**1. Lấy lỗi gốc ra khỏi lớp bọc.** Khi exception đi qua các bước của `CompletableFuture`, nó thường bị bọc trong `CompletionException`. Gọi `getCause()` để lấy lỗi thật.

**2. Chọn method xử lý theo ý định.** Các method này khác nhau ở trạng thái của future sau đó:

| Method | Sau khi xử lý |
|---|---|
| `whenComplete` | Chỉ quan sát; future kết quả **vẫn ở trạng thái lỗi** |
| `exceptionally`, `handle` | Thay lỗi bằng một giá trị; các bước sau tiếp tục như bình thường |

**3. Nhớ trường hợp `@Async`.** Với method `@Async` của Spring trả về `void`, exception được chuyển tới `AsyncUncaughtExceptionHandler`. Mặc định handler này chỉ ghi log mức ERROR. Muốn làm thêm việc gì thì cấu hình handler riêng.

**4. Việc bắt buộc phải xảy ra thì đừng chỉ giữ trong bộ nhớ.** Email xác nhận đơn là một ví dụ: nếu pod chết, task đang chờ trong bộ nhớ mất theo. Cách an toàn hơn là mẫu **outbox**: ghi yêu cầu gửi email vào một bảng, trong cùng transaction với đơn hàng, rồi một job đọc bảng đó để gửi và thử lại khi lỗi (xem bài Khoá trong database, mục job queue).

### 4.6 Test lỗi và phản hồi lỗi của API

Cách API báo lỗi cũng là một phần cam kết với client, nên cần được test kỹ như trường hợp thành công. Đoạn code dưới đây kiểm tra ở ba tầng: service ném đúng exception; lớp bọc lỗi giữ lại nguyên nhân; và API trả đúng định dạng mà không lộ thông tin nội bộ.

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

Nên thêm một test tích hợp cho sự cố "tiền vẫn bị trừ" ở mục 1.1:

1. Cố ý gây lỗi ở bước cuối của `placeOrder()`.
2. Kiểm tra số dư ví **không đổi**.

Nếu sau này có người đổi một exception nghiệp vụ thành checked mà quên `rollbackFor`, test này sẽ hỏng ngay.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều biên dịch được và gây hậu quả lúc chạy.

### 5.1 Nuốt exception

- **Triệu chứng:** API báo đặt hàng "thành công" nhưng database không có đơn, log không có dòng nào về lỗi.
- **Nguyên nhân:** code viết `catch (Exception e) {}`, hoặc chỉ gọi `e.printStackTrace()` rồi chạy tiếp như không có gì.
- **Cách phát hiện:** bật quy tắc "empty catch block" trong công cụ phân tích code như Sonar; khi review, xem kỹ mọi chỗ `catch (Exception`.
- **Cách sửa:** chọn một trong hai. Hoặc xử lý thật sự (thử lại, dùng giá trị thay thế có chủ đích), hoặc bọc lại và ném tiếp, kèm cause.

### 5.2 Log rồi ném lại

- **Triệu chứng:** một lỗi xuất hiện nhiều lần trong log, với các stack trace gần giống nhau.
- **Nguyên nhân:** mỗi tầng đều bắt exception, gọi `log.error`, rồi ném lại.
- **Cách phát hiện:** tìm trong code các khối `catch` vừa ghi log vừa `throw`.
- **Cách sửa:** ở mỗi chỗ chỉ chọn **một** việc: hoặc xử lý và ghi log, hoặc ném tiếp mà không ghi. Việc ghi log tập trung ở `@RestControllerAdvice`, hoặc ở điểm bắt đầu của job chạy nền.

### 5.3 Mất nguyên nhân gốc

- **Triệu chứng:** log chỉ ghi "Không gọi được cổng thanh toán", không biết do quá thời gian chờ hay do sai chứng chỉ.
- **Nguyên nhân:** viết `throw new PaymentGatewayException(e.getMessage())`, tức chỉ chép thông báo mà không truyền `e` làm cause.
- **Cách phát hiện:** stack trace trong log không có phần `Caused by` ở chỗ lẽ ra phải có.
- **Cách sửa:** luôn dùng constructor có tham số `cause` và truyền `e` vào đó.

### 5.4 `return` trong `finally`

- **Triệu chứng:** đáng lẽ có exception, nhưng method lại trả về một giá trị như bình thường.
- **Nguyên nhân:** lệnh `return` trong `finally` thay thế exception đang đi lên.
- **Cách phát hiện:** compiler với tuỳ chọn `-Xlint:finally`, hoặc công cụ phân tích code, sẽ cảnh báo.
- **Cách sửa:** chỉ dùng `finally` để dọn dẹp; với việc đóng tài nguyên, ưu tiên try-with-resources.

:::pitfall Bắt InterruptedException rồi bỏ qua
**Interrupt** là tín hiệu "hãy dừng lại" gửi tới một thread. Khối `catch (InterruptedException e) {}` làm mất tín hiệu này, nên thread có thể không chịu dừng khi service tắt.

Nếu bạn không tự xử lý được, hãy gọi `Thread.currentThread().interrupt()` để khôi phục cờ interrupt, rồi kết thúc công việc. Bài Thread cơ bản giải thích kỹ cơ chế này.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này trả lời hai câu hỏi thiết kế: nên dùng loại exception nào, và nên bắt ở tầng nào.

### 6.1 Checked hay unchecked

| Tình huống | Gợi ý |
|---|---|
| Lỗi nghiệp vụ (hết hàng, đơn sai trạng thái) | Unchecked, xử lý tập trung ở `@RestControllerAdvice` |
| Lỗi lập trình (tham số sai, `null`) | Unchecked có sẵn: `IllegalArgumentException`, `IllegalStateException` |
| Lỗi mà nơi gọi gần nhất có thể khắc phục (thiếu một file cấu hình không bắt buộc) | Checked có thể hợp lý |
| Code dùng lambda hoặc Stream | Tránh checked: các interface như `Function` không khai báo `throws`, nên lambda phải tự `try`/`catch` bên trong |
| Lỗi nghiêm trọng của JVM (`Error`) | Không bắt; để tiến trình dừng và được khởi động lại |

Phần lớn framework hiện nay, như Spring và Hibernate, dùng unchecked. Điều đó không có nghĩa checked là sai. Nhưng checked chỉ đáng dùng khi nơi gọi thật sự làm được điều gì đó ngoài việc ném tiếp.

### 6.2 Bắt exception ở tầng nào

| Tầng | Nên làm |
|---|---|
| Repository hoặc client gọi ra ngoài | Bọc lỗi kỹ thuật thành exception có ý nghĩa, giữ cause |
| Service | Ném exception nghiệp vụ; chỉ bắt khi có cách xử lý khác (thử lại, phương án dự phòng) |
| Controller advice | Chuyển thành HTTP response; ghi log lỗi không mong đợi đúng một lần |

## 7. Góc phỏng vấn

Câu Junior hỏi định nghĩa; câu Middle hỏi bạn thiết kế việc xử lý lỗi cho cả service ra sao.

:::interview "Checked và unchecked exception khác nhau thế nào?"
**Khác biệt:**

- **Checked** (con của `Exception` nhưng không phải `RuntimeException`): compiler bắt buộc `catch` hoặc khai báo `throws`.
- **Unchecked** (`RuntimeException`, `Error` và con của chúng): compiler không bắt buộc.

**Điểm cần nhấn mạnh:** đây chỉ là quy tắc lúc biên dịch; lúc chạy JVM đối xử như nhau.

**Nối với thực tế:** mặc định Spring không rollback khi gặp checked exception. Vì vậy lỗi nghiệp vụ nên là unchecked và được xử lý tập trung.

**Câu trả lời bị trừ điểm:** nói "checked là lỗi nghiêm trọng hơn".
:::

:::interview "Bạn thiết kế exception cho một service Spring thế nào?"
**Trình bày theo năm ý:**

1. Một class cha unchecked cho lỗi nghiệp vụ, có mã lỗi.
2. Lỗi hạ tầng được bọc lại và luôn giữ cause.
3. `@RestControllerAdvice` chuyển exception thành `ProblemDetail`, không lộ stack trace.
4. Mỗi lỗi chỉ ghi log một lần, ở tầng ngoài cùng.
5. Rollback: dùng unchecked hoặc khai báo `rollbackFor`; không nuốt exception trong method `@Transactional`.

**Điểm cộng:** nhắc tới chi phí tạo exception, và không dùng exception cho luồng xử lý bình thường.
:::

## Key takeaways

- Exception dừng method hiện tại và đi ngược lên chuỗi lời gọi tới `catch` phù hợp; `finally` luôn chạy.
- Checked/unchecked chỉ là quy tắc của compiler; Spring mặc định chỉ rollback với unchecked và `Error`.
- Bọc lỗi luôn truyền cause; không nuốt exception; không `return` trong `finally`.
- Dùng try-with-resources để đóng tài nguyên; lỗi từ `close()` nằm trong suppressed.
- Xử lý tập trung bằng `@RestControllerAdvice`, log một lần, không lộ stack trace cho client.
