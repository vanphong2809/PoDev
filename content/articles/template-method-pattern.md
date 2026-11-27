---
id: art-template-method-pattern
slug: template-method-pattern
title: "Template Method: cố định khung xử lý, để lớp con viết vài bước"
summary: "Template Method giữ thứ tự các bước ở lớp cha và để lớp con viết phần khác nhau: abstract step, hook, vì sao template method nên final, ví dụ trong JDK, và bản callback mà Spring dùng thay cho kế thừa."
topic: design-pattern
subtopic: "Behavioral"
level: basic
readTimeMin: 16
tags: [template-method, behavioral, inheritance, hook, callback, hollywood-principle]
updatedAt: 2026-11-25
relatedQuestions: [q-design-pattern-13, q-design-pattern-35]
relatedArticles: [design-patterns-introduction, strategy-pattern, factory-method-pattern, design-patterns-in-spring]
---

Hai class xuất báo cáo giống nhau 80%: cùng truy vấn, cùng mở file, cùng đóng file, chỉ khác cách ghi từng dòng. Sửa lỗi truy vấn ở một bên, quên bên kia, và báo cáo Excel sai số suốt một tháng. Template Method là pattern đặt **khung chung** ở một chỗ và chỉ để phần **thực sự khác nhau** cho lớp con. Phỏng vấn thường hỏi nó cùng câu "khác Strategy thế nào"; câu trả lời tốt nói được kế thừa và composition khác nhau ở đâu, và vì sao Spring chọn callback.

## 1. Tổng quan: Template Method là gì và tại sao cần

Mục này trả lời: code lặp lại "gần giống nhau" gây ra vấn đề gì, và Template Method gom nó lại ra sao.

### 1.1 Vấn đề cần giải quyết

**ShopNow** xuất báo cáo đơn hàng theo hai định dạng: CSV cho đội tài chính và Excel cho đội vận hành. Hai class `CsvReport` và `ExcelReport` đều làm: truy vấn đơn trong khoảng ngày, ghi dòng tiêu đề, ghi từng đơn, ghi dòng tổng, đóng file. Chúng được chép từ nhau; theo thời gian, bản CSV được sửa để loại đơn đã huỷ, bản Excel thì không. Hai đội báo cáo hai con số doanh thu khác nhau cho cùng một tháng.

### 1.2 Template Method là gì

**Template Method** là pattern trong đó lớp cha định nghĩa một method (thường `final`) cố định **thứ tự các bước** của một thuật toán; một số bước là **abstract** để lớp con bắt buộc viết, một số là **hook** có cài đặt mặc định để lớp con viết nếu muốn.

Hình dung công thức làm bánh: nhào bột, ủ, tạo hình, nướng là cố định; mỗi loại bánh chỉ đổi phần nhân và có thể thêm bước rắc mè (tuỳ chọn). Người làm bánh mới không được tự đảo thứ tự "nướng trước rồi mới ủ". Phép so sánh dừng ở chỗ: trong code, "không được đảo thứ tự" được compiler bảo đảm bằng từ khoá `final`.

```text
 OrderReportExporter.export():   (lớp cha, final)
   1. loadOrders()        chung
   2. writeHeader()       lớp con viết (abstract)
   3. writeRow() x N      lớp con viết (abstract)
   4. writeFooter()       tuỳ chọn (hook)
```

### 1.3 Dùng để làm gì

- Xuất và nhập dữ liệu nhiều định dạng có chung quy trình.
- Quy trình xử lý nhiều bước có vài bước tuỳ biến: import sản phẩm từ nhiều nhà cung cấp.
- Framework cho người dùng "điền vào chỗ trống". Trong JDK: `HttpServlet.service()` gọi `doGet()`/`doPost()`; `AbstractList` chỉ bắt bạn viết `get()` và `size()`, phần còn lại (iterator, `indexOf`, `equals`) có sẵn.

### 1.4 Vì sao chọn Template Method (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Chép code, sửa vài dòng | Nhanh lúc đầu | Lệch nhau theo thời gian, sửa lỗi phải nhớ sửa nhiều chỗ | Không bao giờ lâu dài |
| **Template Method** (kế thừa) | Khung viết một lần, lớp con chỉ viết phần khác | Lớp con gắn chặt với lớp cha; chọn lúc tạo | Chung quy trình, khác vài bước |
| Template với callback (Spring) | Không cần lớp con, dùng lambda | Khó khi có nhiều bước tuỳ biến liên quan | Một hai bước tuỳ biến |
| Strategy | Thay cả thuật toán, đổi lúc chạy | Không dùng lại được khung | Các cách làm khác nhau hoàn toàn |

**Khi nào không nên dùng:**

- Các biến thể không thật sự chung quy trình: ép vào sẽ sinh ra lớp cha đầy hook rỗng.
- Cần thêm tầng kế thừa thứ hai, thứ ba: chuyển phần thay đổi sang Strategy.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Strategy pattern](strategy-pattern) (để so sánh composition với kế thừa).

- **Mục 2**: thuật ngữ (abstract step, hook, Hollywood principle).
- **Mục 3**: cấu trúc và luồng gọi giữa lớp cha và lớp con (có sơ đồ động); bản callback.
- **Mục 4**: xuất báo cáo của ShopNow; template callback cho lời gọi API ngoài.
- **Mục 5–6**: bẫy và so sánh với Strategy.
- **Mục 7**: trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Template method** | Method của lớp cha cố định thứ tự các bước | `export()` |
| **Abstract step** | Bước lớp con bắt buộc viết | `writeRow()` |
| **Hook** | Bước tuỳ chọn, lớp cha có mặc định (thường rỗng) | `writeFooter()` |
| **Concrete step** | Bước chung viết sẵn ở lớp cha | `loadOrders()` |
| **Hollywood principle** | "Đừng gọi chúng tôi, chúng tôi sẽ gọi bạn": lớp cha gọi xuống lớp con | `export()` gọi `writeRow()` |
| **Callback** | Hàm truyền vào để khung gọi ở bước thích hợp | `RowMapper` của `JdbcTemplate` |

**Mô hình tư duy:** lớp cha nắm **luồng điều khiển**, lớp con chỉ cung cấp **mảnh ghép**. Lớp con không bao giờ quyết định thứ tự.

## 3. Cơ chế hoạt động

Mục này theo dõi một lần xuất báo cáo để thấy lớp cha và lớp con gọi nhau thế nào.

### 3.1 Lớp cha gọi xuống lớp con

Trước khi theo luồng gọi, nhìn các thành phần và quan hệ giữa chúng. Lớp cha giữ template method và các bước chung; hai lớp con chỉ viết các bước được để trống; client chỉ biết kiểu lớp cha:

```text
 ReportController (client)
   | export(from, to, out): chỉ biết kiểu lớp cha
   v
 +----------------------------------------------+   dùng    +-----------------+
 | OrderReportExporter            <<abstract>>  |---------->| OrderRepository |
 |----------------------------------------------|           +-----------------+
 | + export(from, to, out)          [final]     |   export() chạy theo thứ tự:
 | # writeHeader(out)               [abstract]  |     1. orders.findPlacedBetween
 | # writeRow(order, out)           [abstract]  |     2. writeHeader
 | # writeFooter(rows, out)         [hook]      |     3. writeRow x N
 +----------------------------------------------+     4. writeFooter
            ^ kế thừa                   ^ kế thừa
            |                           |
 +--------------------------+  +-------------------------------+
 | CsvOrderExporter         |  | ExcelOrderExporter            |
 |--------------------------|  |-------------------------------|
 | # writeHeader     (viết) |  | # writeHeader     (viết)      |
 | # writeRow        (viết) |  | # writeRow        (viết)      |
 |   writeFooter: giữ mặc   |  | # writeFooter     (override:  |
 |   định, không ghi gì     |  |   thêm dòng tổng)             |
 +--------------------------+  +-------------------------------+

 + public   # protected   [final] lớp con không override được
 [abstract] lớp con bắt buộc viết   [hook] có mặc định, lớp con viết nếu cần
 Mũi tên ^ là kế thừa. Lớp cha gọi xuống lớp con theo thứ tự 1 -> 4:
 lớp con không tự gọi các bước của mình (Hollywood principle).
```

Bây giờ theo một lần xuất CSV, xem các thành phần trên gọi nhau theo thứ tự nào:

```flow
title: Template method ở lớp cha điều khiển, lớp con chỉ viết vài bước
actors: ReportController, OrderReportExporter (lớp cha), CsvOrderExporter (lớp con), OrderRepository
ReportController -> OrderReportExporter (lớp cha): export(from, to, out) | Controller chỉ biết kiểu OrderReportExporter.
OrderReportExporter (lớp cha) -> OrderRepository: findPlacedBetween(from, to) | Bước chung: truy vấn viết một lần, mọi định dạng dùng chung.
OrderRepository --> OrderReportExporter (lớp cha): 1.250 đơn
OrderReportExporter (lớp cha) -> CsvOrderExporter (lớp con): writeHeader(out) | Bước abstract: lớp cha gọi xuống lớp con (Hollywood principle).
OrderReportExporter (lớp cha) -> CsvOrderExporter (lớp con): writeRow(order, out) x 1.250
OrderReportExporter (lớp cha) -> OrderReportExporter (lớp cha): writeFooter(rows, out) | Hook: lớp CSV không override nên chạy bản mặc định rỗng.
OrderReportExporter (lớp cha) --> ReportController: xong
```

Lỗi "quên loại đơn đã huỷ" giờ chỉ có một chỗ để sửa: `findPlacedBetween()` ở lớp cha.

### 3.2 Bản callback: khung là một object, phần thay đổi là tham số

Spring giữ ý tưởng "khung cố định, phần thay đổi do bạn viết", nhưng nhận phần thay đổi qua **callback** thay vì lớp con. `JdbcTemplate.query()` là ví dụ quen thuộc nhất. So với sơ đồ ở mục 3.1, chỗ của lớp con được thay bằng một tham số:

```text
 OrderReportDao                     JdbcTemplate (khung, một object dùng chung)
   |                                +------------------------------------------+
   | query(sql, rowMapper, status)  | 1. lấy connection, tạo PreparedStatement |
   +------------------------------->| 2. chạy SQL                              |
   |                                | 3. với mỗi dòng: rowMapper.mapRow(rs, i) |---+
   |                                | 4. đóng tài nguyên (trong finally)       |   |
   |                                +------------------------------------------+   |
   |                                                                               v
   +-- truyền lambda (rs, i) -> new DailyRevenue(...) ---------------->  RowMapper (callback)

 Không có lớp con nào. Phần thay đổi đi vào qua tham số (composition),
 còn thứ tự 1 -> 4 vẫn do khung giữ, như template method ở mục 3.1.
```

Luồng gọi của một lần truy vấn:

```flow
title: JdbcTemplate: Template Method dạng callback
actors: OrderReportDao, JdbcTemplate (khung), DataSource, RowMapper (callback)
OrderReportDao -> JdbcTemplate (khung): query(sql, rowMapper, "DELIVERED") | Bạn chỉ viết câu SQL và cách đổi một dòng thành object.
JdbcTemplate (khung) -> DataSource: lấy connection, tạo PreparedStatement | Khung lo tài nguyên.
JdbcTemplate (khung) -> RowMapper (callback): mapRow(rs, i) cho mỗi dòng | Bước duy nhất do bạn viết, truyền vào dưới dạng lambda.
JdbcTemplate (khung) -> DataSource: đóng ResultSet, Statement, trả connection | Nằm trong finally: không thể quên, kể cả khi lỗi.
JdbcTemplate (khung) --> OrderReportDao: List<DailyRevenue> | SQLException được đổi thành DataAccessException.
```

Không cần lớp con nào; một `JdbcTemplate` dùng cho mọi câu truy vấn. Đây là Template Method kết hợp Strategy.

### 3.3 Bốn loại method trong lớp cha

Một lớp cha theo Template Method thường có bốn loại method, mỗi loại một quy ước về quyền của lớp con:

| Loại | Khai báo | Lớp con được làm gì |
|---|---|---|
| **Template method** | `public final` | Không được override: thứ tự các bước là bất biến |
| **Bước bắt buộc** (primitive operation) | `protected abstract` | Phải cài đặt |
| **Hook** | `protected` có thân mặc định (thường rỗng hoặc trả giá trị mặc định) | Override nếu cần |
| **Bước chung** | `private` hoặc `protected final` | Không override, chỉ dùng |

Quy ước "lớp cha gọi lớp con, không phải ngược lại" được gọi là **Hollywood principle** ("đừng gọi chúng tôi, chúng tôi sẽ gọi bạn"). Lớp con không tự quyết định khi nào bước của nó chạy; lớp cha quyết định.

Ba hệ quả của việc dùng kế thừa (khác với Strategy dùng composition):

1. **Gắn chặt lúc biên dịch.** Một `CsvOrderExporter` mãi là CSV; muốn đổi định dạng lúc chạy phải tạo object khác.
2. **Lớp con phụ thuộc chi tiết lớp cha.** Đổi thứ tự các bước hay thêm tham số cho bước abstract buộc sửa mọi lớp con. Lớp cha của Template Method vì vậy nên ổn định và ít bước.
3. **Lớp cha không được gọi method có thể override từ constructor**: bước của lớp con chạy khi field của lớp con chưa được gán (bài OOP, mục thứ tự tạo object). Template method chỉ nên được gọi sau khi object đã tạo xong.

Hook dạng trả giá trị (`protected boolean includeCancelled() { return false; }`) cho phép lớp con điều chỉnh luồng của lớp cha mà không sửa nó; nhưng mỗi hook là một điểm phức tạp thêm, nên chỉ thêm khi có ít nhất một lớp con thật sự cần.

### 3.4 Template Method trong JDK và Spring

Pattern này có mặt ở nhiều nơi quen thuộc:

- `java.io.InputStream`: các method `read(byte[], int, int)`, `skip`, `transferTo` được viết sẵn dựa trên bước bắt buộc duy nhất `read()` (đọc một byte); lớp con nên override thêm `read(byte[], int, int)` cho hiệu năng.
- `java.util.AbstractList`: chỉ cần cài `get(int)` và `size()` là có một `List` đọc được đầy đủ (`iterator`, `contains`, `indexOf`, `subList`...).
- Spring: `OncePerRequestFilter` (template `doFilter` đảm bảo filter chỉ chạy một lần mỗi request, bạn viết `doFilterInternal`), `AbstractRoutingDataSource` (bạn viết `determineCurrentLookupKey`, bài Replication), và các class `*Template` (`JdbcTemplate`, `TransactionTemplate`, `RestTemplate`) theo dạng callback ở mục 3.2.

Xu hướng của Spring hiện đại là dạng **callback** thay cho lớp con, vì callback ghép được với lambda và không buộc người dùng kế thừa class của framework.

## 4. Sử dụng trong thực tế

### 4.1 Lớp cha với abstract step và hook

Để ý `export()` là `final`, và `writeFooter()` có thân rỗng.

```java
public abstract class OrderReportExporter {
    private final OrderRepository orders;
    protected OrderReportExporter(OrderRepository orders) { this.orders = orders; }

    public final void export(LocalDate from, LocalDate to, OutputStream out) throws IOException {
        List<Order> rows = orders.findPlacedBetween(from, to);   // bước chung
        writeHeader(out);
        for (Order o : rows) writeRow(o, out);
        writeFooter(rows, out);                                    // hook
    }

    protected abstract void writeHeader(OutputStream out) throws IOException;
    protected abstract void writeRow(Order o, OutputStream out) throws IOException;
    protected void writeFooter(List<Order> rows, OutputStream out) throws IOException { }
}
```

### 4.2 Lớp con chỉ viết phần khác

```java
public class CsvOrderExporter extends OrderReportExporter {
    public CsvOrderExporter(OrderRepository orders) { super(orders); }

    @Override protected void writeHeader(OutputStream out) throws IOException {
        out.write("id,customer,total\n".getBytes(StandardCharsets.UTF_8));
    }
    @Override protected void writeRow(Order o, OutputStream out) throws IOException {
        out.write((o.id() + "," + o.customerId() + "," + o.total() + "\n").getBytes(StandardCharsets.UTF_8));
    }
}

public class ExcelOrderExporter extends OrderReportExporter {
    // writeHeader, writeRow ghi bằng thư viện bảng tính (lược bớt)
    @Override protected void writeFooter(List<Order> rows, OutputStream out) throws IOException {
        long sum = rows.stream().mapToLong(Order::total).sum();
        writeTotalRow(sum, out);                                   // chỉ Excel cần dòng tổng
    }
}
```

### 4.3 Template callback cho code của bạn

Cùng phong cách với `JdbcTemplate`, ShopNow viết một template cho mọi lời gọi API đối tác: khung đo thời gian và đổi lỗi mạng thành exception thống nhất, callback chỉ chứa lời gọi thật.

```java
@Component
public class ExternalCallTemplate {
    private final MeterRegistry registry;
    public ExternalCallTemplate(MeterRegistry registry) { this.registry = registry; }

    public <T> T execute(String partner, Supplier<T> call) {
        Timer.Sample sample = Timer.start(registry);
        String outcome = "success";
        try {
            return call.get();                                     // phần của người dùng
        } catch (ResourceAccessException e) {
            outcome = "io_error";
            throw new PartnerUnavailableException(partner, e);
        } finally {
            sample.stop(registry.timer("partner.call", "partner", partner, "outcome", outcome));
        }
    }
}

// Nơi dùng:
Quote q = externalCalls.execute("ghn", () -> ghnClient.quote(from, to, weight));
```

### 4.4 Cùng bài toán bằng composition: so sánh hai cách

Phiên bản lớp cha ở mục 4.1 có thể viết lại bằng composition: khung là một class bình thường, phần thay đổi là một interface:

```java
public interface ReportFormat {
    void header(OutputStream out) throws IOException;
    void row(Order o, OutputStream out) throws IOException;
    default void footer(List<Order> rows, OutputStream out) throws IOException { }
}

@Service
public class OrderReportService {
    private final OrderRepository orders;
    private final Map<String, ReportFormat> formats;          // "csv", "excel": bean theo tên

    public OrderReportService(OrderRepository orders, Map<String, ReportFormat> formats) {
        this.orders = orders;
        this.formats = formats;
    }

    public void export(String format, LocalDate from, LocalDate to, OutputStream out) throws IOException {
        ReportFormat f = Optional.ofNullable(formats.get(format))
                .orElseThrow(() -> new UnsupportedFormatException(format));
        List<Order> rows = orders.findPlacedBetween(from, to);
        f.header(out);
        for (Order o : rows) f.row(o, out);
        f.footer(rows, out);
    }
}
```

| Tiêu chí | Template Method (kế thừa) | Khung + interface (composition) |
|---|---|---|
| Chọn định dạng lúc chạy | Phải chọn object lớp con | Tra theo tên, một service dùng cho mọi định dạng |
| Test riêng phần định dạng | Cần dựng lớp con kèm repository | `ReportFormat` test độc lập, không cần repository |
| Ràng buộc thứ tự bước | `final` ở lớp cha | Nằm trong service; định dạng không thể đổi thứ tự |
| Chia sẻ code giữa các bước | Dễ: method `protected` dùng chung | Cần class phụ trợ hoặc method `default` |

Với code ứng dụng, cách composition thường linh hoạt và dễ test hơn; Template Method hợp khi khung là một **framework** mà người dùng mở rộng bằng cách kế thừa, hoặc khi các bước chia sẻ nhiều trạng thái nội bộ khó tách qua interface.

### 4.5 Hook điều khiển luồng và test cho lớp cha

Bộ phận tài chính cần báo cáo **có cả** đơn đã huỷ để đối soát hoàn tiền. Thêm một hook trả giá trị thay vì sao chép cả lớp cha:

```java
public abstract class OrderReportExporter {
    public final void export(LocalDate from, LocalDate to, OutputStream out) throws IOException {
        List<Order> rows = includeCancelled()
                ? orders.findAllPlacedBetween(from, to)
                : orders.findPlacedBetween(from, to);          // mặc định: bỏ đơn huỷ
        writeHeader(out);
        for (Order o : rows) writeRow(o, out);
        writeFooter(rows, out);
    }

    protected boolean includeCancelled() { return false; }    // hook: mặc định an toàn
    // ... các bước abstract như mục 4.1
}

public class RefundReconciliationExporter extends CsvOrderExporter {
    public RefundReconciliationExporter(OrderRepository orders) { super(orders); }
    @Override protected boolean includeCancelled() { return true; }
}
```

Test cho **lớp cha** dùng một lớp con tối giản chỉ ghi lại thứ tự các bước được gọi, để khẳng định khung đúng mà không phụ thuộc định dạng thật:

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
        when(repo.findPlacedBetween(any(), any())).thenReturn(List.of(order(1), order(2)));

        RecordingExporter exporter = new RecordingExporter(repo);
        exporter.export(DAY, DAY, OutputStream.nullOutputStream());

        assertThat(exporter.calls).containsExactly("header", "row:1", "row:2", "footer");
        verify(repo, never()).findAllPlacedBetween(any(), any());
    }
}
```

Test này hỏng nếu ai đó đổi thứ tự bước hay đổi mặc định của hook, hai thay đổi ảnh hưởng tới **mọi** lớp con cùng lúc.

## 5. Bẫy thường gặp và sự cố

### 5.1 Template method không `final`

- **Triệu chứng:** một exporter override cả `export()`, bỏ qua bước truy vấn chung; lỗi đã sửa ở lớp cha vẫn còn ở lớp con đó.
- **Nguyên nhân:** lớp con được phép thay cả khung.
- **Cách sửa:** đánh dấu template method `final`; chỉ mở các bước được thiết kế để thay đổi.

### 5.2 Lớp cha đầy hook, nhiều tầng kế thừa

- **Triệu chứng:** lớp cha có 12 hook rỗng, lớp con lại có lớp con; đọc một bước phải nhảy ba file.
- **Nguyên nhân:** cố nhét các biến thể không chung quy trình vào cùng một khung.
- **Cách sửa:** tách phần thay đổi thành Strategy (inject vào lớp cha) hoặc chuyển sang template callback.

### 5.3 Lớp con gọi ngược lên lớp cha sai thứ tự

- **Triệu chứng:** lớp con gọi `super.loadOrders()` trong `writeRow()` để "lấy thêm dữ liệu", truy vấn chạy 1.250 lần.
- **Nguyên nhân:** lớp con tự điều khiển luồng thay vì để lớp cha điều khiển.
- **Cách sửa:** dữ liệu lớp con cần được lớp cha truyền qua tham số; các bước chung để `private`.

:::pitfall Kế thừa để dùng lại code không có quy trình chung
Kế thừa một lớp cha chỉ để lấy vài method tiện ích không phải Template Method; đó là ràng buộc chặt không có lợi ích. Nếu không có "khung các bước" rõ ràng, dùng composition.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Template Method | Template callback | Strategy |
|---|---|---|---|
| Cơ chế | Kế thừa | Composition + lambda | Composition |
| Phần thay đổi | Vài bước trong khung | Một hai bước | Cả thuật toán |
| Số lớp | Một lớp con mỗi biến thể | Không lớp con | Một class mỗi biến thể |
| Đổi lúc chạy | Không | Có (truyền callback khác) | Có |
| Test | Phải tạo lớp con | Truyền lambda | Test từng strategy |

```text
Chung một quy trình, khác vài bước liên quan nhau?   -> Template Method
Khung lo tài nguyên/lỗi, chỉ một bước thay đổi?       -> template callback (kiểu JdbcTemplate)
Các cách làm khác nhau hoàn toàn?                     -> Strategy
Đã có tầng kế thừa thứ hai?                           -> chuyển phần thay đổi sang Strategy
```

## 7. Góc phỏng vấn

:::interview "Template Method là gì? Khác Strategy thế nào?"
Template Method: lớp cha có method `final` cố định thứ tự các bước, lớp con viết các bước abstract và tuỳ chọn override hook; lớp cha gọi xuống lớp con. Khác Strategy: Template Method dùng kế thừa, chỉ thay vài bước, chọn lúc tạo object; Strategy dùng composition, thay cả thuật toán, đổi được lúc chạy, test dễ hơn. Điểm cộng: nhắc `JdbcTemplate` là bản callback kết hợp hai ý tưởng. Bị trừ điểm: không nói được khác biệt kế thừa và composition.
:::

:::interview "Template Method trong JDK: AbstractList, HttpServlet — lớp con phải viết gì và được gì miễn phí?"
`AbstractList`: lớp con chỉ viết `get(int)` và `size()` (thêm `set`/`add`/`remove` nếu cần sửa được); `iterator()`, `indexOf()`, `contains()`, `equals()`, `hashCode()` có sẵn, dựa trên hai method đó. `HttpServlet`: `service()` là template đọc method HTTP rồi gọi `doGet()`, `doPost()`...; lớp con override method tương ứng, các method không override trả về 405. Bị trừ điểm: nói phải viết lại iterator.
:::

## Key takeaways

- Template Method: lớp cha cố định thứ tự các bước trong một method final, lớp con viết abstract step và tuỳ chọn hook.
- Lớp cha điều khiển luồng và gọi xuống lớp con; lớp con không quyết định thứ tự.
- Spring dùng bản callback (JdbcTemplate, TransactionTemplate): khung lo tài nguyên và lỗi, phần thay đổi là lambda.
- Kế thừa nhiều tầng hoặc lớp cha đầy hook rỗng là dấu hiệu nên chuyển sang Strategy.
- Không có quy trình chung thì đừng kế thừa chỉ để dùng lại code.
