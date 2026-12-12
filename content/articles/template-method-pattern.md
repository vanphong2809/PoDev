---
id: art-template-method-pattern
slug: template-method-pattern
title: "Template Method: cố định khung xử lý, để lớp con viết vài bước"
summary: "Cố định khung xử lý bằng Template Method (abstract step, hook, final) và so sánh với Strategy, JDK (AbstractList, HttpServlet) cùng bản callback hiện đại trong Spring (JdbcTemplate, TransactionTemplate)."
topic: design-pattern
subtopic: "Behavioral"
level: basic
readTimeMin: 19
tags: [template-method, behavioral, inheritance, hook, callback, hollywood-principle]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-13, q-design-pattern-35]
relatedArticles: [design-patterns-introduction, strategy-pattern, factory-method-pattern, design-patterns-in-spring]
---

Một trong những nguồn bug khó chịu nhất trong codebase doanh nghiệp là các class xuất báo cáo hoặc import dữ liệu "giống nhau 80%": cùng truy vấn, cùng lọc đơn huỷ, cùng đóng stream, chỉ khác đúng cách định dạng từng dòng. Bạn sửa một điều kiện lọc ở bản CSV rồi quên sửa ở bản Excel, và hai phòng ban đối chiếu lệch doanh thu cả tháng. **Template Method** gom khung quy trình bất biến về một nơi duy nhất — nhưng trong Java 21 và Spring Boot 3, bạn còn cần biết khi nào nên bỏ kế thừa để chuyển sang **callback (`JdbcTemplate`, `TransactionTemplate`)** hoặc **composition** cho gọn và dễ test hơn.

*(Đã nắm định nghĩa Template Method? Bạn có thể lướt nhanh Mục 1–2 rồi xuống thẳng Mục 3 để xem bản callback kiểu Spring, cách viết lại bằng composition và unit test cho lớp cha.)*

## 1. Bài toán thực tế và bản chất của Template Method

### 1.1 Nỗi đau trong codebase thực tế

Tại **ShopNow**, đội Tài chính cần xuất báo cáo đơn hàng ra CSV, còn đội Vận hành cần file Excel có thêm dòng tổng ở cuối. Ban đầu có người copy `CsvOrderReport` sang `ExcelOrderReport` rồi sửa phần ghi dòng. Vài tháng sau, đội Tài chính báo lỗi doanh thu tính nhầm cả đơn đã huỷ — dev sửa hàm truy vấn ở `CsvOrderReport` nhưng quên mất `ExcelOrderReport`:

```java
// TRƯỚC KHI GOM KHUNG: hai class copy-paste, logic chung bắt đầu lệch nhau
public class CsvOrderReport {
    private final OrderRepository orders;

    public void export(LocalDate from, LocalDate to, OutputStream out) throws IOException {
        List<Order> rows = orders.findDeliveredBetween(from, to); // đã sửa: loại đơn huỷ
        writeCsvHeader(out);
        for (Order o : rows) {
            writeCsvRow(o, out);
        }
    }
}

public class ExcelOrderReport {
    private final OrderRepository orders;

    public void export(LocalDate from, LocalDate to, OutputStream out) throws IOException {
        List<Order> rows = orders.findAllBetween(from, to);       // QUÊN SỬA: vẫn tính cả đơn huỷ!
        writeExcelHeader(out);
        for (Order o : rows) {
            writeExcelRow(o, out);
        }
        writeTotalRow(rows, out);
    }
}
```

Càng nhiều định dạng (PDF, JSON cho đối tác), mỗi lần đổi luật lọc dữ liệu, thêm log audit hay đo thời gian xuất báo cáo lại phải rà soát sửa lặp lại ở từng class.

### 1.2 Bản chất và mô hình tư duy

**Template Method** là pattern trong đó một lớp cha trừu tượng định nghĩa một method (luôn nên đánh dấu `final`) cố định **khung thứ tự các bước** của quy trình. Những bước dùng chung được viết một lần ở lớp cha; những bước thay đổi được khai báo là **abstract step** (lớp con bắt buộc cài đặt) hoặc **hook** (lớp cha có thân mặc định, lớp con chỉ override khi cần).

Cơ chế điều khiển ở đây tuân theo **Hollywood principle** (*"Đừng gọi chúng tôi, chúng tôi sẽ gọi bạn"*): lớp cha nắm toàn quyền điều khiển trình tự và gọi ngược xuống các mảnh ghép của lớp con. Lớp con không bao giờ tự quyết định thứ tự thực thi:

```text
  OrderReportExporter.export() [public final ở lớp cha]
    1. loadOrders()            [private/final] chung mọi định dạng
    2. writeHeader()           [abstract]      lớp con bắt buộc viết
    3. writeRow() x N          [abstract]      lớp con bắt buộc viết
    4. writeFooter()           [hook]          tuỳ chọn, mặc định rỗng
```

## 2. Template Method cổ điển (Kế thừa): từ code lặp tới khung chuẩn

Mục này xây dựng bản Template Method chuẩn bằng kế thừa cho bài toán xuất báo cáo ShopNow, làm rõ vai trò của `final`, hook điều khiển luồng và cách viết unit test bảo vệ khung lớp cha.

### 2.1 Cấu trúc 4 loại method và luồng gọi giữa lớp cha — lớp con

Một lớp cha Template Method sạch luôn phân rạch ròi bốn loại method theo quyền của lớp con:

| Loại method | Khai báo chuẩn | Ý nghĩa |
|---|---|---|
| **Template method** | `public final` | Cố định thứ tự các bước; cấm lớp con override phá vỡ khung |
| **Abstract step** | `protected abstract` | Bước thay đổi bắt buộc lớp con phải điền |
| **Hook** | `protected` (có thân mặc định) | Điểm mở rộng tuỳ chọn (thân rỗng hoặc trả `boolean` mặc định an toàn) |
| **Concrete step** | `private` hoặc `protected final` | Bước dùng chung bất biến, lớp con không được đổi |

Sơ đồ dưới đây theo dõi luồng thực thi khi `ReportController` xuất báo cáo CSV:

```flow
title: Lớp cha nắm khung điều khiển, gọi xuống bước của lớp con
actors: ReportController, OrderReportExporter, CsvOrderExporter, OrderRepository
ReportController -> OrderReportExporter: export(from, to, out) | Controller chỉ biết kiểu lớp cha.
OrderReportExporter -> OrderRepository: findDeliveredBetween(from, to) | Bước chung: chỉ sửa 1 chỗ duy nhất.
OrderRepository --> OrderReportExporter: 1.250 đơn hợp lệ
OrderReportExporter -> CsvOrderExporter: writeHeader(out) | Hollywood principle: cha gọi xuống con.
OrderReportExporter -> CsvOrderExporter: writeRow(order, out) x 1.250
OrderReportExporter -> OrderReportExporter: writeFooter(rows, out) | Hook: CSV không override nên chạy thân rỗng.
OrderReportExporter --> ReportController: hoàn tất
```

### 2.2 Cài đặt lớp cha, hook điều khiển và Unit Test bảo vệ khung

Đặt `export()` là `final` và thêm một hook trả `boolean` (`includeCancelled()`) giúp báo cáo đối soát hoàn tiền có thể lấy cả đơn huỷ mà không phải copy lại khung:

```java
public abstract class OrderReportExporter {
    private final OrderRepository orders;

    protected OrderReportExporter(OrderRepository orders) {
        this.orders = orders;
    }

    public final void export(LocalDate from, LocalDate to, OutputStream out) throws IOException {
        List<Order> rows = includeCancelled()
            ? orders.findAllBetween(from, to)
            : orders.findDeliveredBetween(from, to); // mặc định an toàn: loại đơn huỷ
        writeHeader(out);
        for (Order o : rows) {
            writeRow(o, out);
        }
        writeFooter(rows, out);
    }

    protected boolean includeCancelled() { return false; }                      // hook điều khiển
    protected abstract void writeHeader(OutputStream out) throws IOException;   // abstract step
    protected abstract void writeRow(Order o, OutputStream out) throws IOException;
    protected void writeFooter(List<Order> rows, OutputStream out) throws IOException { } // hook rỗng
}
```

Lớp con lúc này cực gọn, chỉ chứa đúng logic đặc thù của định dạng đó:

```java
public class CsvOrderExporter extends OrderReportExporter {
    public CsvOrderExporter(OrderRepository orders) {
        super(orders);
    }

    @Override
    protected void writeHeader(OutputStream out) throws IOException {
        out.write("id,customer,total\n".getBytes(StandardCharsets.UTF_8));
    }

    @Override
    protected void writeRow(Order o, OutputStream out) throws IOException {
        String line = o.id() + "," + o.customerId() + "," + o.total() + "\n";
        out.write(line.getBytes(StandardCharsets.UTF_8));
    }
}

public class RefundReconciliationCsvExporter extends CsvOrderExporter {
    public RefundReconciliationCsvExporter(OrderRepository orders) {
        super(orders);
    }

    @Override
    protected boolean includeCancelled() {
        return true; // chỉ override đúng hook cần đổi
    }
}
```

Để tránh ai đó vô tình đổi thứ tự bước hay sửa giá trị mặc định của hook ở lớp cha (làm hỏng đồng loạt mọi lớp con), hãy viết một unit test dùng lớp con giả (`RecordingExporter`) ghi lại trình tự gọi:

```java
class OrderReportExporterTest {

    static class RecordingExporter extends OrderReportExporter {
        final List<String> calls = new ArrayList<>();

        RecordingExporter(OrderRepository repo) { super(repo); }

        @Override protected void writeHeader(OutputStream out) { calls.add("header"); }
        @Override protected void writeRow(Order o, OutputStream out) { calls.add("row:" + o.id()); }
        @Override protected void writeFooter(List<Order> rows, OutputStream out) { calls.add("footer"); }
    }

    @Test
    void callsStepsInOrderAndSkipsCancelledByDefault() throws IOException {
        OrderRepository repo = mock(OrderRepository.class);
        when(repo.findDeliveredBetween(any(), any())).thenReturn(List.of(order(1), order(2)));

        RecordingExporter exporter = new RecordingExporter(repo);
        exporter.export(DAY, DAY, OutputStream.nullOutputStream());

        assertThat(exporter.calls).containsExactly("header", "row:1", "row:2", "footer");
        verify(repo, never()).findAllBetween(any(), any());
    }
}
```

### 2.3 Template Method kinh điển trong JDK và Spring Framework

Bạn đã dùng Template Method cổ điển rất nhiều lần qua các thư viện nền:

- **`java.util.AbstractList`**: lớp con chỉ bắt buộc viết đúng 2 abstract step là `get(int)` và `size()` (thêm `set`/`add`/`remove` nếu muốn sửa được, mặc định các hook này ném `UnsupportedOperationException`). Đổi lại bạn nhận miễn phí `iterator()`, `listIterator()`, `indexOf()`, `contains()`, `subList()`, `equals()`, `hashCode()` và cơ chế fail-fast qua `modCount`.
- **`HttpServlet`**: `service(req, res)` là template method đọc HTTP method rồi điều hướng sang `doGet()`, `doPost()`, `doPut()`, `doDelete()`... Các method không được override mặc định trả về `405 Method Not Allowed`, còn `doHead()` có sẵn dựa trên `doGet()`.
- **`java.io.InputStream`**: các method `read(byte[], int, int)`, `skip()`, `transferTo()` được xây sẵn trên bước bắt buộc duy nhất `read()`.
- **Spring**: `OncePerRequestFilter` (cố định `doFilter()` để bảo đảm filter chỉ chạy một lần mỗi request, bạn chỉ viết `doFilterInternal()`) và `AbstractRoutingDataSource` (bạn chỉ viết `determineCurrentLookupKey()`).

## 3. Hiện đại hoá trong Java 21 / Spring Boot 3: Callback và Composition

Kế thừa có ba điểm yếu cố hữu khi áp vào code ứng dụng: gắn chặt lúc biên dịch (không đổi được định dạng lúc chạy trên cùng instance), Java chỉ hỗ trợ đơn kế thừa, và test lớp con luôn kéo theo constructor/dependency của lớp cha. Vì vậy, Spring hiện đại giữ nguyên ý tưởng "khung cố định" nhưng thay lớp con bằng **Callback (lambda)** hoặc **Composition**.

### 3.1 Bản Callback: cách `JdbcTemplate` và `TransactionTemplate` tránh kế thừa

Hãy nhìn `JdbcTemplate.query()` của Spring: khung cố định lo việc lấy connection, tạo `PreparedStatement`, chạy SQL, dịch `SQLException` sang `DataAccessException` và đóng toàn bộ tài nguyên trong `finally`. Bước duy nhất bạn phải viết là ánh xạ một dòng kết quả — truyền thẳng qua lambda `RowMapper` (một **callback**, tức Strategy thu gọn):

```flow
title: JdbcTemplate: giữ khung cố định nhưng truyền bước thay đổi qua callback
actors: OrderReportDao, JdbcTemplate, DataSource, RowMapper (lambda)
OrderReportDao -> JdbcTemplate: query(sql, rowMapper, "DELIVERED") | Không cần tạo lớp con.
JdbcTemplate -> DataSource: lấy connection, tạo PreparedStatement | Khung lo toàn bộ tài nguyên.
JdbcTemplate -> RowMapper (lambda): mapRow(rs, rowNum) cho từng dòng | Bước duy nhất do bạn viết.
JdbcTemplate -> DataSource: đóng ResultSet, Statement, trả connection | Luôn chạy trong finally.
JdbcTemplate --> OrderReportDao: List<DailyRevenue> | SQLException tự dịch sang DataAccessException.
```

Áp dụng đúng tư duy đó vào dự án ShopNow: thay vì bắt mọi client gọi API đối tác vận chuyển phải kế thừa `AbstractPartnerClient`, bạn viết một bean `ExternalCallTemplate` nhận `Supplier<T>` lambda. Khung lo đo Micrometer timer và chuyển lỗi mạng thành exception thống nhất:

```java
@Component
public class ExternalCallTemplate {
    private final MeterRegistry registry;

    public ExternalCallTemplate(MeterRegistry registry) {
        this.registry = registry;
    }

    public <T> T execute(String partner, Supplier<T> call) {
        Timer.Sample sample = Timer.start(registry);
        String outcome = "success";
        try {
            return call.get(); // phần thay đổi truyền vào qua lambda
        } catch (ResourceAccessException ex) {
            outcome = "io_error";
            throw new PartnerUnavailableException(partner, ex);
        } finally {
            sample.stop(registry.timer("partner.call", "partner", partner, "outcome", outcome));
        }
    }
}

// Nơi dùng gọn một dòng, không đẻ thêm lớp con:
Quote quote = externalCalls.execute("ghn", () -> ghnClient.quote(from, to, weight));
```

Tương tự trong Spring Boot, `TransactionTemplate.execute(status -> ...)` giúp bạn khoanh vùng transaction đúng vài dòng cần ghi DB mà không phải tách class hay tạo proxy `@Transactional`.

### 3.2 Viết lại báo cáo bằng Composition (Khung + Interface)

Khi quy trình có **nhiều bước thay đổi liên quan nhau** (như `header` + `row` + `footer` của báo cáo, truyền 3 lambda sẽ rối mắt), bạn vẫn không bắt buộc phải kế thừa. Hãy để `OrderReportService` giữ khung cố định và inject interface `ReportFormat` (với method `default` đóng vai trò hook):

```java
public interface ReportFormat {
    String code();
    void header(OutputStream out) throws IOException;
    void row(Order o, OutputStream out) throws IOException;
    default void footer(List<Order> rows, OutputStream out) throws IOException { } // hook
}

@Service
public class OrderReportService {
    private final OrderRepository orders;
    private final Map<String, ReportFormat> formats;

    public OrderReportService(OrderRepository orders, List<ReportFormat> all) {
        this.orders = orders;
        this.formats = all.stream()
            .collect(Collectors.toUnmodifiableMap(ReportFormat::code, f -> f));
    }

    public void export(String formatCode, LocalDate from, LocalDate to, OutputStream out) throws IOException {
        ReportFormat format = Optional.ofNullable(formats.get(formatCode))
            .orElseThrow(() -> new UnsupportedFormatException(formatCode));
        List<Order> rows = orders.findDeliveredBetween(from, to);
        format.header(out);
        for (Order o : rows) {
            format.row(o, out);
        }
        format.footer(rows, out);
    }
}
```

Cách composition này thắng rõ ở code ứng dụng: chọn định dạng động lúc chạy theo tham số API, và bạn test riêng `CsvReportFormat` mà không cần mock `OrderRepository`. Template Method kế thừa chỉ còn lợi thế khi viết **framework/thư viện** muốn người dùng override vài method (như `OncePerRequestFilter`), hoặc khi các bước chia sẻ nhiều trạng thái protected nội bộ.

## 4. Bẫy thường gặp và over-engineering

### 4.1 Quên đánh dấu template method là `final`

- **Triệu chứng:** Một lớp con tự ý override luôn `export()`, bỏ qua bước lọc đơn huỷ hoặc bỏ qua bước ghi log/metric ở lớp cha; lỗi đã vá ở lớp cha vẫn âm thầm tồn tại ở lớp con đó.
- **Nguyên nhân:** Template method không có `final`, cho phép lớp con thay thế toàn bộ khung quy trình.
- **Cách phát hiện:** Rà các `abstract class` trong codebase có method điều phối quy trình mà thiếu từ khoá `final`, hoặc thấy `@Override` trên chính template method ở lớp con.
- **Cách sửa:** Luôn đặt `public final` cho template method; nếu một trường hợp mới thật sự cần bỏ qua bước nào đó, thiết kế một hook tường minh có kiểm soát hoặc tách sang composition.

### 4.2 Lớp cha phình to đầy hook và phân cấp kế thừa 3–4 tầng

- **Triệu chứng:** `AbstractOrderProcessor` có 10–12 hook `beforeX()`, `afterY()`, `shouldZ()`, kèm cây kế thừa 3 tầng (`Base -> Regional -> VipRegional`). Muốn hiểu một luồng chạy phải mở đồng thời 4 file nhảy lên xuống.
- **Nguyên nhân:** Cố ép các quy trình thực chất không giống nhau vào cùng một lớp cha, mỗi lần ngoại lệ lại khoét thêm một hook.
- **Cách phát hiện:** Lớp cha có quá 3–4 hook mà mỗi lớp con chỉ dùng 1–2 cái, hoặc xuất hiện tầng kế thừa thứ 2 trở lên.
- **Cách sửa:** Chuyển các trục thay đổi sang [Strategy](strategy-pattern) inject qua constructor (composition), hoặc tách thành các service riêng biệt cho từng quy trình.

### 4.3 Gọi method có thể override ngay trong constructor lớp cha

- **Triệu chứng:** Lớp con nổ `NullPointerException` kỳ lạ ở một field `final` rõ ràng đã được gán giá trị trong constructor của lớp con.
- **Nguyên nhân:** Constructor lớp cha gọi xuống một abstract step hoặc hook; theo thứ tự khởi tạo của JVM, constructor lớp cha chạy **trước** khi field của lớp con được khởi tạo.
- **Cách phát hiện:** Kiểm tra mọi constructor trong `abstract class` xem có gọi method không phải `private`/`final` hay không (SonarQube / IntelliJ cũng cảnh báo lỗi này).
- **Cách sửa:** Không bao giờ gọi method có thể bị override từ constructor; template method chỉ được gọi sau khi object đã khởi tạo hoàn chỉnh.

### 4.4 Lớp con gọi ngược bước chung làm phá luồng điều khiển

- **Triệu chứng:** Lớp con tiện tay gọi `super.loadOrders()` ngay bên trong `writeRow()` để lấy thêm thông tin, khiến 1.250 đơn hàng bắn ra 1.250 câu SQL (N+1).
- **Nguyên nhân:** Các bước chung ở lớp cha để `protected` không cần thiết, khiến lớp con tự ý gọi sai ngữ cảnh (phá vỡ Hollywood principle).
- **Cách phát hiện:** Thấy lời gọi `super.<step>()` nằm bên trong các bước abstract/hook của lớp con, hoặc thấy số câu truy vấn tăng tuyến tính theo số dòng xuất.
- **Cách sửa:** Để các bước chung là `private`; mọi dữ liệu lớp con cần phải được lớp cha truyền tường minh qua tham số của abstract step/hook.

:::pitfall Kế thừa chỉ để dùng lại vài hàm tiện ích
Nếu hai class không chia sẻ một **khung thứ tự các bước rõ ràng**, tuyệt đối không tạo `BaseService` cho chúng kế thừa chỉ để tái sử dụng vài hàm helper. Đó là coupling thừa không có lợi ích; hãy gom hàm tiện ích sang một component inject vào qua composition.
:::

## 5. Trade-off và khi nào không dùng

So sánh ba cách cài đặt phổ biến nhất khi gặp quy trình lặp lại trong Java/Spring:

| Tiêu chí | Template Method (Kế thừa) | Template Callback (Spring) | Khung + Interface (Composition / Strategy) |
|---|---|---|---|
| Cơ chế | Kế thừa (`extends`) | Composition + lambda (`Supplier`, `RowMapper`) | Composition + bean inject |
| Phần thay đổi | Vài bước trong khung cố định | 1–2 bước đơn giản | Nhiều bước hoặc cả thuật toán |
| Đổi hành vi lúc chạy | Không (cố định lúc tạo object) | Có (truyền lambda khác mỗi lần gọi) | Có (tra `Map` theo key) |
| Mức độ dễ test | Trung bình (phải tạo lớp con + dependency cha) | Rất dễ (truyền lambda ngắn) | Rất dễ (test interface độc lập) |
| Ví dụ tiêu biểu | `AbstractList`, `HttpServlet`, `OncePerRequestFilter` | `JdbcTemplate`, `TransactionTemplate` | `OrderReportService` + `ReportFormat` |

**Khi nào KHÔNG dùng Template Method (kế thừa):**

- Các biến thể khác nhau hoàn toàn về thuật toán, không có khung thứ tự chung → dùng [Strategy](strategy-pattern).
- Chỉ có 1 bước thay đổi và khung chủ yếu lo quản lý tài nguyên, retry, transaction, metric → dùng **Template Callback** nhận lambda để không phải đẻ thêm class.
- Bạn đã thấy mình sắp tạo tầng kế thừa thứ 2 (`A -> B -> C`) → dừng ngay và chuyển phần biến thiên sang composition.

Cây quyết định nhanh:

```text
Có khung quy trình chung với thứ tự các bước cố định?
  |-- Không (thuật toán khác hẳn nhau)     -> Strategy
  +-- Có
       |-- Khung lo tài nguyên, đổi 1 bước -> Template Callback
       |-- Code ứng dụng, cần đổi lúc chạy -> Composition + Interface
       |-- Viết framework cho dev extends  -> Template Method (final)
       +-- Sắp có tầng kế thừa thứ 2?      -> Chuyển sang Strategy
```

## 6. Checklist khi Review PR

- **Template method ở lớp cha đã có từ khoá `final` chưa?** Thiếu `final` nghĩa là bất kỳ lớp con nào cũng có thể override và làm lệch quy trình chung.
- **Constructor lớp cha có gọi method `abstract` hoặc `protected` không?** Nếu có, yêu cầu sửa ngay để tránh bug `NullPointerException` do thứ tự khởi tạo của JVM.
- **Lớp cha có đang phình lên hơn 3–4 hook hoặc xuất hiện tầng kế thừa thứ 2 không?** Đây là tín hiệu đỏ báo hiệu kế thừa đã quá cứng và cần chuyển sang composition/Strategy.
- **Lớp con có gọi ngược `super` vào bước chung hoặc bước khác không?** Mọi dữ liệu cần thiết nên đi qua tham số; các bước chung ở lớp cha nên giữ `private`.
- **Với code ứng dụng Spring Boot, bài toán có gọn hơn nếu dùng callback (`Supplier`/`Function`) hay `ReportFormat` bean thay vì `abstract class` không?** Ưu tiên composition trừ khi kế thừa thực sự rõ ràng hơn.

## 7. Góc phỏng vấn

:::interview "Template Method là gì? Khác Strategy thế nào (kế thừa và composition)?"
**Trả lời mẫu:** **Template Method** định nghĩa một method (thường `final`) ở lớp cha để cố định **thứ tự các bước** của quy trình, còn vài bước cụ thể để `abstract` (bắt buộc) hoặc **hook** (tuỳ chọn) cho lớp con cài đặt — tuân theo Hollywood principle (lớp cha gọi xuống lớp con).

Khác biệt cốt lõi với **Strategy**: Template Method dùng **kế thừa**, chỉ thay vài bước trong một khung chung và cố định biến thể từ lúc khởi tạo object; còn Strategy dùng **composition**, thay thế **toàn bộ thuật toán**, đổi được linh hoạt lúc chạy và test từng biến thể độc lập dễ hơn. Thực tế Spring hiện đại kết hợp cả hai bằng **callback** (`JdbcTemplate.query(sql, rowMapper)`): khung cố định lo connection/exception, còn phần thay đổi truyền vào qua lambda.

**Follow-up hay gặp:**
- *"Hook method khác abstract method thế nào, và vì sao template method nên để `final`?"* → Abstract method không có thân nên lớp con bắt buộc phải cài đặt; hook có cài đặt mặc định (thân rỗng hoặc trả `boolean` mặc định) để lớp con chỉ override khi cần mở rộng. Đánh dấu `final` cho template method giúp compiler ngăn lớp con override phá vỡ thứ tự các bước bất biến của khung.
- *"Vì sao Spring chọn `JdbcTemplate` / `TransactionTemplate` dạng callback thay vì bắt lập trình viên kế thừa?"* → Vì Java chỉ có đơn kế thừa, tạo lớp con cho mỗi câu SQL sẽ bùng nổ số class; callback ghép gọn với lambda Java 8+, một bean `JdbcTemplate` singleton tái sử dụng cho hàng trăm câu truy vấn và dễ mock/test hơn nhiều.

**Bị trừ điểm:** Không phân biệt được cơ chế kế thừa (Template Method) với composition (Strategy); quên nói template method cần `final`; hoặc không biết lý do Spring ưu tiên bản callback.
:::

:::interview "Template Method trong JDK: AbstractList, HttpServlet — lớp con phải viết gì và được gì miễn phí?"
**Trả lời mẫu:**
- **`java.util.AbstractList`:** Lớp con chỉ bắt buộc cài đúng hai abstract step là `get(int index)` và `size()` (nếu muốn danh sách sửa được thì override thêm các hook `set`, `add(int, E)`, `remove(int)` — mặc định chúng ném `UnsupportedOperationException`). Đổi lại, bạn nhận miễn phí toàn bộ `iterator()`, `listIterator()`, `indexOf()`, `contains()`, `subList()`, `equals()`, `hashCode()` cùng cơ chế fail-fast qua `modCount`.
- **`HttpServlet`:** `service(HttpServletRequest, HttpServletResponse)` là template method đọc `req.getMethod()` rồi gọi `doGet()`, `doPost()`, `doPut()`, `doDelete()`... Lớp con chỉ cần override HTTP method mình hỗ trợ; các method không override mặc định trả về `405 Method Not Allowed`, còn `doHead()` được xây sẵn dựa trên `doGet()`.

**Follow-up hay gặp:**
- *"Nếu bạn kế thừa `AbstractList` chỉ override `get()` và `size()` cho một `ReadOnlyOrders`, chuyện gì xảy ra khi caller gọi `add()`?"* → Ném `UnsupportedOperationException` ngay lập tức, vì cài đặt hook mặc định của `AbstractList.add(int, E)` là ném exception đó.
- *"Trong Spring Web có lớp cha Template Method nào bạn hay kế thừa không?"* → `OncePerRequestFilter`: template `doFilter()` đảm bảo filter chỉ thực thi đúng một lần cho mỗi HTTP request (kể cả khi forward/error dispatch), bạn chỉ cần cài đặt `doFilterInternal()`.

**Bị trừ điểm:** Nghĩ rằng kế thừa `AbstractList` vẫn phải tự viết lại `iterator()`; hoặc nhầm `doGet()` là template method thay vì `service()`.
:::

## Key takeaways

- Template Method dùng lớp cha với method `final` để cố định thứ tự các bước; lớp con chỉ điền bước `abstract` và tuỳ chọn override `hook`.
- Lớp cha nắm toàn quyền điều khiển (Hollywood principle); giữ bước chung là `private` và không bao giờ gọi method có thể override từ constructor.
- `AbstractList`, `HttpServlet` và `OncePerRequestFilter` là các ví dụ Template Method kinh điển; lớp con viết ít nhưng hưởng sẵn phần khung dùng chung.
- Trong Spring Boot 3 / Java 21, ưu tiên bản callback (`JdbcTemplate`, `TransactionTemplate`, lambda) hoặc composition thay kế thừa để dễ test hơn.
- Lớp cha nhiều hơn 3–4 hook hoặc xuất hiện tầng kế thừa thứ 2 là dấu hiệu rõ ràng cần refactor sang Strategy / composition.
