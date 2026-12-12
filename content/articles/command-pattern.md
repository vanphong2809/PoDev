---
id: art-command-pattern
slug: command-pattern
title: "Command pattern: biến yêu cầu thành dữ liệu để xếp hàng, thử lại và hoàn tác"
summary: "Biến yêu cầu thành record dữ liệu bất biến với Command pattern trong Java 21 và Spring Boot 3: tách Handler/Dispatcher, hàng đợi DB dùng FOR UPDATE SKIP LOCKED, idempotency, hoàn tác có điều kiện và giới hạn của undo."
topic: design-pattern
subtopic: "Behavioral"
level: intermediate
readTimeMin: 21
tags: [command, behavioral, undo, queue, retry, idempotency, audit]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-19, q-design-pattern-47]
relatedArticles: [strategy-pattern, memento-pattern, state-pattern, chain-of-responsibility-pattern]
---

Một buổi sáng đợt sale lớn, nhân viên vận hành tải lên file Excel đổi giá 5.000 sản phẩm nhưng ghép nhầm cột giá gốc với cột giá khuyến mãi. Lệnh cập nhật chạy đồng bộ thẳng trong HTTP request: giữa chừng pod timeout làm 2.300 sản phẩm đổi sang giá sai, 2.700 sản phẩm giữ nguyên, không có nhật ký đối chiếu và cách duy nhất quay lại giá cũ là khôi phục bản backup đêm qua. **Command** biến "việc cần làm" từ một lời gọi hàm thoáng qua thành **một đối tượng dữ liệu** — nhờ vậy nó lưu được xuống DB, xếp hàng chạy nền, retry an toàn, ghi kiểm toán và hoàn tác được.

*(Đã biết vai trò Invoker/Receiver? Bạn có thể lướt nhanh Mục 1 rồi nhảy thẳng xuống Mục 2–3 để xem cách tách `record` Command khỏi Spring `CmdHandler`, thiết kế hàng đợi PostgreSQL `SKIP LOCKED`, xử lý idempotency và hoàn tác có điều kiện.)*

## 1. Bài toán thực tế và bản chất của Command

### 1.1 Nỗi đau trong codebase thực tế

Công cụ quản trị giá ban đầu của **ShopNow** duyệt từng dòng file Excel rồi gọi trực tiếp `catalog.setPrice(...)` ngay trong HTTP request của controller:

```java
// TRƯỚC KHI DÙNG COMMAND: lời gọi trực tiếp không bền, không kiểm toán, không hoàn tác được
@PostMapping("/admin/prices/bulk")
public ResponseEntity<Void> importPrices(@RequestBody List<PriceRow> rows) {
    for (PriceRow row : rows) {
        catalog.setPrice(row.sku(), row.newPrice()); // timeout ở dòng 2.300 -> dữ liệu dở dang!
    }
    return ResponseEntity.ok().build();
}
```

Một lời gọi method trực tiếp là **hành động tức thời**: thực thi xong là biến mất, không để lại giá cũ để quay lui, không biết ai đã gửi lệnh lúc nào, và nếu pod bị restart giữa chừng thì không thể biết phải chạy tiếp từ dòng nào.

### 1.2 Bản chất và mô hình tư duy

**Command** là pattern đóng gói một yêu cầu thành một **đối tượng dữ liệu** mang đủ tham số để thực thi (và đủ trạng thái cũ nếu cần hoàn tác). Thành phần điều phối (**invoker** — như batch runner hay worker đọc hàng đợi) chỉ kích hoạt lệnh mà không cần biết chi tiết nghiệp vụ; thành phần thực sự thay đổi dữ liệu là **receiver** (`ProductCatalog`); còn nơi tạo lệnh là **client** (màn hình admin).

```text
  Admin UI (Client) -> ChangePrice(sku, oldPrice, newPrice, actor)
                              |
                        Invoker (lưu DB, queue, retry, audit, undo)
                              |
                        Receiver (ProductCatalog.setPrice)
```

Mô hình tư duy giúp không bao giờ nhầm ba pattern hay đặt cạnh nhau: [Strategy](strategy-pattern) đóng gói **cách làm** (chọn và chạy ngay), **Command** đóng gói **việc cần làm** (lưu thành dữ liệu để chạy lúc khác, ở worker khác, hoặc đảo ngược), còn Event trong [Observer](observer-pattern) mô tả **điều đã xảy ra**. Ngay trong JDK, `Runnable` và `Callable` gửi vào `ExecutorService` chính là Command ở dạng tối giản nhất.

## 2. Đóng gói Command, hoàn tác ngược thứ tự và hoàn tác có điều kiện

Mục này bắt đầu từ bài toán undo một lô đổi giá, chỉ ra vì sao phải hoàn tác theo thứ tự ngược và cách chống lỗi "undo đè lên thay đổi mới hơn".

### 2.1 Luồng lưu, thực thi và hoàn tác cả lô

Khi mỗi dòng trong file Excel trở thành một command mang theo cả `oldPrice`, `newPrice` và `requestedBy`, invoker có thể lưu lịch sử theo `batchId` và đảo ngược khi phát hiện sai sót:

```flow
title: Lưu command, thực thi và hoàn tác theo thứ tự ngược
actors: Admin UI, PriceBatchRunner, CommandLog (DB), ProductCatalog
Admin UI -> PriceBatchRunner: submit(batchId, commands) | Mỗi command mang đủ sku, oldPrice, newPrice, requestedBy.
PriceBatchRunner -> CommandLog (DB): lưu danh sách command | Có sẵn nhật ký kiểm toán ai đổi gì lúc nào.
PriceBatchRunner -> ProductCatalog: setPrice(sku, newPrice) | Thực thi từng command.
Admin UI -> PriceBatchRunner: undoBatch(batchId) | Phát hiện file Excel sai cột!
PriceBatchRunner -> CommandLog (DB): đọc lịch sử của batchId
PriceBatchRunner -> ProductCatalog: setPriceIfCurrent(sku, newPrice, oldPrice) | Duyệt NGƯỢC thứ tự và kiểm tra xung đột.
ProductCatalog --> PriceBatchRunner: UndoReport(undone, conflicts)
```

Vì sao bắt buộc phải hoàn tác theo **thứ tự ngược (LIFO)**? Giả sử trong cùng một file Excel có 2 dòng chạm cùng một `SKU-1`: dòng 10 đổi `300 -> 400`, dòng 200 đổi `400 -> 450`. Nếu hoàn tác xuôi từ đầu đến cuối, dòng 10 đặt về `300`, rồi dòng 200 lại đặt về `400` — kết quả sai bét. Duyệt ngược từ dòng 200 về dòng 10 mới trả `SKU-1` về đúng `300`.

### 2.2 Hoàn tác có điều kiện (chống lost update) và Unit Test

Một lỗi cực kỳ nguy hiểm của `undo()` ngây thơ là đặt lại `oldPrice` vô điều kiện: nếu lô A đổi `SKU-1` từ `300 -> 400`, rồi 10 phút sau một quản lý khác đổi tay `SKU-1` sang `500`, bấm hoàn tác lô A sẽ âm thầm đè `500` về `300` (**lost update** ở mức nghiệp vụ).

Cách làm an toàn là thực hiện câu `UPDATE` có điều kiện nguyên tử trong DB (`UPDATE products SET price = :old WHERE sku = :sku AND price = :new`) và trả về danh sách những SKU bị xung đột để người vận hành tự xử lý:

```java
public record ChangePrice(
    String sku,
    long oldPrice,
    long newPrice,
    String requestedBy
) implements AdminCmd {}

public record UndoReport(List<String> undone, List<String> conflicts) {}

@Service
public class PriceUndoService {
    private final CommandLog commandLog;
    private final ProductCatalog catalog;

    public PriceUndoService(CommandLog commandLog, ProductCatalog catalog) {
        this.commandLog = commandLog;
        this.catalog = catalog;
    }

    @Transactional
    public UndoReport undoBatch(String batchId) {
        List<ChangePrice> executed = commandLog.findExecutedByBatch(batchId);
        List<String> undone = new ArrayList<>();
        List<String> conflicts = new ArrayList<>();

        for (int i = executed.size() - 1; i >= 0; i--) { // ngược thứ tự
            ChangePrice cmd = executed.get(i);
            // UPDATE products SET price = :old WHERE sku = :sku AND price = :new
            int updated = catalog.setPriceIfCurrent(cmd.sku(), cmd.newPrice(), cmd.oldPrice());
            (updated == 1 ? undone : conflicts).add(cmd.sku());
        }
        return new UndoReport(List.copyOf(undone), List.copyOf(conflicts));
    }
}
```

Kiểm chứng ngay bằng JUnit kịch bản xung đột giữa hai lần đổi giá:

```java
@Test
void undoReportsConflictWhenSkuWasModifiedLater() {
    ProductCatalog catalog = new InMemoryProductCatalog(Map.of("SKU-1", 400L, "SKU-2", 500L));
    CommandLog log = mock(CommandLog.class);
    when(log.findExecutedByBatch("B-1")).thenReturn(List.of(
        new ChangePrice("SKU-1", 300L, 400L, "an"),
        new ChangePrice("SKU-2", 200L, 350L, "an") // sau đó đã bị ai đó đổi thành 500
    ));

    UndoReport report = new PriceUndoService(log, catalog).undoBatch("B-1");

    assertThat(report.undone()).containsExactly("SKU-1");
    assertThat(report.conflicts()).containsExactly("SKU-2");
    assertThat(catalog.priceOf("SKU-1")).isEqualTo(300L);
    assertThat(catalog.priceOf("SKU-2")).isEqualTo(500L); // không bị ghi đè
}
```

## 3. Command hiện đại trong Java 21 / Spring Boot 3: Handler Bus và Hàng đợi DB

Ở sách GoF cổ điển, bản thân class `ChangePriceCommand` vừa giữ dữ liệu vừa có method `execute()`. Nhưng trong ứng dụng Spring Boot thực tế, logic thực thi cần repository, HTTP client hay cấu hình — những thứ **không thể tuần tự hoá (serialize) thành JSON** để lưu DB hay đẩy qua queue. Vì vậy, thiết kế chuẩn trong Java 21 và Spring Boot 3 tách làm hai nửa sạch sẽ: **Command là `record` dữ liệu thuần**, còn **Handler là Spring `@Component` stateless**.

### 3.1 Tách Command (`sealed interface` + `record`) khỏi `CmdHandler` và `CmdDispatcher`

Dùng `@JsonTypeInfo` với tên logic cố định (`"change-price"`) tách rời khỏi tên class Java để khi refactor đổi tên class hay chuyển package, các command cũ đang nằm trong hàng đợi vẫn đọc lên bình thường:

```java
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
    @JsonSubTypes.Type(value = ChangePrice.class, name = "change-price"),
    @JsonSubTypes.Type(value = HideProduct.class, name = "hide-product")
})
public sealed interface AdminCmd permits ChangePrice, HideProduct {}

public record HideProduct(String sku, String reason, String requestedBy) implements AdminCmd {}

public interface CmdHandler<C extends AdminCmd> {
    Class<C> commandType();
    void handle(C command);
}

@Component
class ChangePriceHandler implements CmdHandler<ChangePrice> {
    private final ProductCatalog catalog;

    ChangePriceHandler(ProductCatalog catalog) {
        this.catalog = catalog;
    }

    @Override
    public Class<ChangePrice> commandType() { return ChangePrice.class; }

    @Override
    public void handle(ChangePrice cmd) {
        catalog.setPrice(cmd.sku(), cmd.newPrice()); // đặt giá tuyệt đối -> idempotent
    }
}
```

`CmdDispatcher` (đóng vai trò Invoker / Command Bus) gom toàn bộ handler qua Spring DI và kiểm tra ngay lúc startup bằng `AdminCmd.class.getPermittedSubclasses()` để bảo đảm không có loại command nào bị quên viết handler:

```java
@Service
public class CmdDispatcher {
    private final Map<Class<?>, CmdHandler<?>> handlers;

    public CmdDispatcher(List<CmdHandler<?>> all) {
        this.handlers = all.stream()
            .collect(Collectors.toUnmodifiableMap(CmdHandler::commandType, h -> h));
        for (Class<?> permitted : AdminCmd.class.getPermittedSubclasses()) {
            if (!handlers.containsKey(permitted)) {
                throw new IllegalStateException("Thiếu CmdHandler cho " + permitted.getSimpleName());
            }
        }
    }

    @SuppressWarnings("unchecked")
    public <C extends AdminCmd> void dispatch(C cmd) {
        CmdHandler<C> handler = (CmdHandler<C>) handlers.get(cmd.getClass());
        handler.handle(cmd);
    }
}
```

Khi cần thêm trường mới vào `record` về sau, hãy giữ tương thích ngược với JSON cũ đang nằm trong bảng (chấp nhận `null`/giá trị mặc định trong compact constructor, hoặc thêm trường `schemaVersion`).

### 3.2 Hàng đợi Command trong PostgreSQL, `SKIP LOCKED` và Idempotency

Thay vì xử lý 5.000 dòng ngay trong HTTP request, endpoint chỉ ghi 5.000 bản ghi vào bảng `admin_commands` (`id`, `batch_id`, `type`, `payload` JSONB, `status` = `PENDING`, `attempts`, `locked_until`, `resource_key`) rồi trả ngay `202 Accepted` kèm `batchId`.

Nhiều pod worker cùng lấy việc song song mà không giẫm chân nhau nhờ câu truy vấn `FOR UPDATE SKIP LOCKED` (hỗ trợ tốt trên PostgreSQL 9.5+, MySQL 8.0+ và Oracle):

```sql
UPDATE admin_commands
SET status = 'RUNNING',
    locked_until = now() + interval '60 seconds',
    attempts = attempts + 1
WHERE id IN (
    SELECT id FROM admin_commands
    WHERE status = 'PENDING'
       OR (status = 'RUNNING' AND locked_until < now())
    ORDER BY id
    LIMIT 100
    FOR UPDATE SKIP LOCKED
)
RETURNING id, type, payload;
```

Chú ý kịch bản chết worker giữa chừng khiến một command **bắt buộc sẽ có lúc chạy hai lần (at-least-once delivery)**:

```flow
title: Worker A chết sau khi đổi giá: command idempotent chạy lại vô hại
actors: Worker A, Bảng admin_commands, ProductCatalog, Worker B
Worker A -> Bảng admin_commands: claim command #77 (locked_until = +60s)
Worker A -> ProductCatalog: setPrice("SKU-1", 450.000) | Lệnh đặt giá tuyệt đối.
note Worker A: pod OOM/restart trước khi kịp UPDATE status='DONE'
Worker B -> Bảng admin_commands: khoá #77 đã hết hạn -> claim lại #77
Worker B -> ProductCatalog: setPrice("SKU-1", 450.000) | Chạy lần 2 vẫn ra đúng 450.000.
Worker B -> Bảng admin_commands: đánh dấu #77 = DONE
note: Nếu command là "tăng thêm 50.000" thì lần chạy thứ 2 sẽ làm giá sai thành 500.000
```

Bốn nguyên tắc vận hành hàng đợi command trên production:

1. **Thiết kế Idempotent**: ưu tiên lệnh theo **giá trị đích tuyệt đối** (*"đặt giá = 450.000"* thay vì *"tăng thêm 50.000"*). Nếu nghiệp vụ bắt buộc mang tính tương đối (cộng/trừ số dư), hãy lưu `command_id` đã áp dụng vào bảng `applied_commands` trong cùng transaction với receiver và bỏ qua nếu gặp lại.
2. **Retry có giới hạn và trạng thái `FAILED`**: tăng `attempts` kết hợp exponential backoff (dùng thêm cột `next_run_at`); vượt ngưỡng (ví dụ 5 lần) phải chuyển sang `FAILED` và bắn alert để kỹ sư xem xét, không bao giờ retry vô hạn.
3. **Thứ tự theo key khi cần**: `SKIP LOCKED` không đảm bảo thứ tự toàn cục giữa nhiều worker. Nếu hai command chạm cùng `SKU-1` phải chạy đúng thứ tự, hãy giới hạn chỉ cho 1 command `RUNNING` trên mỗi `resource_key` (ví dụ partial unique index hoặc advisory lock theo key), hoặc chuyển sang Kafka partition theo `sku`.
4. **Giới hạn của `undo()` với tác dụng phụ đã lan ra ngoài**: `undo()` chỉ đảo được dữ liệu nội bộ command trực tiếp sửa. Nếu trong 20 phút giá sai đã có 40 khách đặt đơn và email khuyến mãi đã gửi đi, bạn phải dùng **compensating action** (hành động bù trừ nghiệp vụ như thông báo xin lỗi, giữ giá đã chốt hoặc tặng voucher).

## 4. Bẫy thường gặp và over-engineering

### 4.1 Thiết kế Command tương đối (không idempotent) trên hàng đợi có retry

- **Triệu chứng:** Sau một đợt deploy rolling restart pod, một số sản phẩm bị tăng giá gấp đôi hoặc số dư điểm thưởng bị cộng hai lần.
- **Nguyên nhân:** Command có ngữ nghĩa tương đối (`AdjustPriceCommand(sku, +50_000)`), worker chạy xong nhưng crash trước khi đánh dấu `DONE`, worker khác nhận lại chạy lần hai.
- **Cách phát hiện:** Rà các `record` command trong codebase tìm động từ tương đối (`Increase`, `Add`, `Increment`, `Adjust`) mà không kèm bảng kiểm tra `command_id` ở phía receiver.
- **Cách sửa:** Đổi sang ngữ nghĩa tuyệt đối (`newPrice = 450_000`), hoặc bắt buộc receiver lưu `command_id` với unique constraint trong cùng DB transaction.

### 4.2 Undo mù quáng và kỳ vọng undo xoá được tác dụng phụ ngoài hệ thống

- **Triệu chứng:** Hoàn tác lô đổi giá cũ vô tình xoá mất giá mới do người khác vừa cập nhật tay; hoặc đội kinh doanh tưởng bấm nút Undo là tự huỷ luôn các đơn hàng khách đã mua với giá lỗi.
- **Nguyên nhân:** `undo()` đặt lại `oldPrice` không kiểm tra trạng thái hiện tại, và không phân tách rõ phạm vi đảo ngược dữ liệu cục bộ với tác dụng phụ đã phát sinh ra ngoài.
- **Cách phát hiện:** Review hàm `undo` thấy gọi `setPrice(sku, oldPrice)` thẳng mà không có điều kiện `WHERE price = :newPrice`; tài liệu vận hành không có quy trình bù trừ.
- **Cách sửa:** Dùng câu `UPDATE` có điều kiện trả về `UndoReport(undone, conflicts)`, chạy thử (dry-run / preview) trước khi áp dụng lô lớn, và xây dựng **compensating action** riêng cho các hậu quả đã lan ra ngoài.

### 4.3 Nhét đối tượng sống vào trong Command

- **Triệu chứng:** Jackson nổ lỗi `StackOverflowError` / `InvalidDefinitionException` khi serialize command xuống JSON; hoặc worker chạy lại command đọc trúng dữ liệu cũ (stale entity).
- **Nguyên nhân:** Đưa JPA `@Entity`, `HttpServletRequest`, Spring `@Service` bean hay kết nối mạng vào field của Command thay vì chỉ giữ ID và giá trị thuần.
- **Cách phát hiện:** Kiểm tra các field trong `record` Command xem có kiểu dữ liệu phức tạp, mutable hay phụ thuộc hạ tầng nào không.
- **Cách sửa:** Command chỉ chứa dữ liệu nguyên thuỷ / value object bất biến (`sku`, `long`, `Instant`, `String`); mọi dependency nằm ở `CmdHandler` (Spring bean) và receiver đọc trạng thái mới nhất từ DB lúc thực thi.

### 4.4 Bọc Command cho mọi thao tác CRUD bình thường (Over-engineering)

- **Triệu chứng:** Mọi API đơn giản như đổi tên hiển thị user hay lấy chi tiết sản phẩm đều phải tạo thêm 3 file `UpdateNameCmd`, `UpdateNameHandler`, `CmdDispatcher` dù không hề cần xếp hàng, retry, audit riêng hay undo.
- **Nguyên nhân:** Áp dụng kiến trúc Command Bus/CQRS máy móc cho toàn bộ dự án.
- **Cách phát hiện:** Đếm tỉ lệ command trong codebase thực sự đi qua queue/undo/retry/audit bus; nếu 80% chỉ là `dispatcher.dispatch(new FooCmd(...))` gọi đồng bộ 1-1 tới đúng 1 service thì lớp bus đó đang là chi phí thừa.
- **Cách sửa:** Chỉ dùng Command ở đúng các miền nghiệp vụ cần chạy nền, retry, hoàn tác hoặc kiểm toán tập trung; phần CRUD thường cứ gọi thẳng `@Service`.

:::pitfall Hàng đợi DB thiếu trạng thái `FAILED` (Poison Pill)
Một command có dữ liệu hỏng luôn ném exception nhưng worker cứ trả nó về `PENDING` mà không giới hạn `attempts`: toàn bộ worker sẽ mắc kẹt chạy đi chạy lại đúng mấy dòng hỏng đó, đốt CPU và nghẽn sạch hàng đợi cho các lô hợp lệ phía sau.
:::

## 5. Trade-off và khi nào không dùng

So sánh ba pattern dễ nhầm nhất khi thiết kế hành vi trong hệ thống backend:

| Tiêu chí | Strategy | Command | Event (Observer) |
|---|---|---|---|
| Thứ được đóng gói | **Cách làm** một việc | **Việc cần làm** | **Điều đã xảy ra** |
| Thời điểm thực thi | Ngay lập tức | Ngay hoặc xếp hàng chạy sau | Ngay hoặc sau commit / async |
| Số bên xử lý | Đúng 1 strategy được chọn | Đúng 1 handler / receiver | 0 hoặc nhiều listener |
| Hỗ trợ hoàn tác (Undo) | Không | Có thể (nếu lưu trạng thái cũ) | Không |
| Quy ước đặt tên | Danh từ (`ExpressFeePolicy`) | Mệnh lệnh (`ChangePrice`) | Thì quá khứ (`PriceChanged`) |

Với câu hỏi **"Khi nào nâng cấp từ bảng hàng đợi PostgreSQL (`SKIP LOCKED`) sang Message Broker (Kafka/RabbitMQ)?"**: bảng DB cực kỳ lý tưởng khi thông lượng ở mức vừa phải (vài chục tới vài trăm command/giây), muốn ghi command chung transaction với nghiệp vụ chính và không muốn gánh thêm hạ tầng broker. Khi thông lượng lên hàng nghìn msg/giây, cần nhiều consumer group độc lập, hoặc cần chia partition chặt theo key xuyên nhiều microservice, hãy chuyển sang broker.

**Khi nào KHÔNG dùng Command pattern:**

- Thao tác đơn giản, chạy nhanh trong 1 request, không cần xếp hàng, không cần retry tự động và không cần hoàn tác → gọi method `@Service` trực tiếp.
- Bạn chỉ muốn báo cho nhiều module khác biết một sự kiện đã hoàn tất → dùng [Observer / Event](observer-pattern).

Cây quyết định nhanh:

```text
Thao tác cần lưu bền, xếp hàng chạy nền, retry hoặc audit?
  |-- Chỉ chọn 1 thuật toán chạy ngay?   -> Strategy
  |-- Chỉ báo nhiều bên là việc đã xong? -> Event (Observer)
  |-- CRUD đơn giản gọi thẳng?           -> Gọi thẳng @Service
  +-- Có                                 -> Command (record + Handler)
       |-- Cần hoàn tác (undo)?        -> oldValue + undo có điều kiện
       |-- Tải vừa, chung DB tx?       -> Bảng DB (SKIP LOCKED)
       +-- Tải cao / liên service?     -> Message Broker (Kafka)
```

## 6. Checklist khi Review PR

- **Command có phải là dữ liệu thuần bất biến (`record`) không?** Đảm bảo không chứa JPA Entity, Spring bean hay object gắn với HTTP request.
- **Command chạy qua hàng đợi có idempotent chưa?** Kiểm tra xem chạy lại 2 lần liên tiếp (do worker crash) có gây nhân đôi số liệu không; nếu thao tác tương đối thì đã kiểm tra `command_id` ở receiver chưa.
- **Tên kiểu tuần tự hoá JSON (`@JsonSubTypes`) đã tách khỏi tên class Java chưa?** Tránh dùng `JsonTypeInfo.Id.CLASS` vì đổi tên class hay package sẽ làm hỏng toàn bộ bản ghi cũ trong hàng đợi.
- **Logic retry có giới hạn `attempts`, backoff và trạng thái `FAILED` chưa?** Tuyệt đối không để một bản ghi lỗi lặp vô hạn làm tắc worker.
- **Logic `undo()` có duyệt ngược thứ tự và kiểm tra xung đột (`WHERE current = expected`) chưa?** Đồng thời xác nhận rõ với nghiệp vụ những tác dụng phụ đã lan ra ngoài được xử lý bù trừ thế nào.

## 7. Góc phỏng vấn

:::interview "Command pattern là gì? Dùng cho undo, hàng đợi tác vụ, retry thế nào? Khác Strategy ra sao?"
**Trả lời mẫu:** **Command** đóng gói một yêu cầu thành một **object dữ liệu** chứa đủ tham số để thực thi (và trạng thái cũ để hoàn tác). **Invoker** kích hoạt lệnh mà không biết chi tiết nghiệp vụ, còn **receiver** thực hiện công việc thật. Vì yêu cầu đã biến thành dữ liệu:

- **Undo:** Command lưu thêm trạng thái trước đó (`oldPrice`), invoker ghi lịch sử và hoàn tác lô theo **thứ tự ngược** kèm kiểm tra xung đột.
- **Hàng đợi & chạy nền:** Command là `record` tuần tự hoá JSON lưu bảng DB hoặc đẩy qua broker để worker lấy chạy dần thay vì làm timeout HTTP request.
- **Retry & Kiểm toán:** Invoker tự động chạy lại command lỗi (yêu cầu command phải **idempotent**) và mỗi bản ghi command tự nhiên là nhật ký *"ai làm gì lúc nào"*.

Khác với **Strategy**: Strategy đóng gói *cách làm* và được chọn dùng ngay lúc gọi; Command đóng gói *việc cần làm* để có thể chạy lúc khác, ở máy khác hoặc hoàn tác. Trong Java, `Runnable` và `Callable` gửi vào `ExecutorService` là ví dụ Command tối giản.

**Follow-up hay gặp:**
- *"Vì sao command chạy qua hàng đợi bắt buộc phải idempotent?"* → Vì trong hệ thống phân tán luôn có cửa sổ lỗi (worker đổi giá xong nhưng pod chết trước khi kịp đánh dấu `DONE`), worker khác sẽ nhận lại lệnh khi hết khoá và chạy lần thứ hai. Đặt giá tuyệt đối (`setPrice = 450.000`) chạy hai lần vô hại, còn tăng tương đối (`+50.000`) sẽ làm sai dữ liệu trừ khi receiver lưu `command_id` đã áp dụng.
- *"Undo xử lý thế nào khi command đã gây tác dụng phụ ra hệ thống khác (khách đã đặt hàng giá sai, email đã gửi)?"* → `undo()` chỉ đảo được dữ liệu nội bộ command trực tiếp sửa; với tác dụng phụ đã phát sinh ra ngoài phải thiết kế **compensating action** (hành động bù trừ nghiệp vụ như phát voucher, gửi email đính chính) và dùng cơ chế preview/duyệt trước với thao tác rủi ro cao.
- *"Command khác Event (Observer) ở điểm nào?"* → Command là mệnh lệnh hướng tới **đúng 1 đích** (*"Hãy đổi giá"*), có thể bị từ chối hoặc hoàn tác; Event là thông báo thì quá khứ (*"Giá đã đổi"*) gửi tới **nhiều listener** độc lập không thể từ chối sự việc đã xảy ra.

**Bị trừ điểm:** Chỉ trả lời chung chung "Command giúp tách code cho sạch"; quên lưu trạng thái cũ cho undo; hoặc thiết kế command dạng "tăng thêm X" rồi để worker retry tự do.
:::

:::interview "Thiết kế hàng đợi command lưu trong database: idempotency, retry, thứ tự và undo xử lý thế nào?"
**Trả lời mẫu:** Lưu mỗi command là một `record` tuần tự hoá thành JSON trong bảng `admin_commands` có các cột `status` (`PENDING/RUNNING/DONE/FAILED`), `attempts`, `locked_until`, `resource_key`.

- **Lấy việc an toàn nhiều worker:** Dùng `UPDATE ... WHERE id IN (SELECT id ... WHERE status='PENDING' OR (status='RUNNING' AND locked_until < now()) ORDER BY id LIMIT 100 FOR UPDATE SKIP LOCKED) RETURNING ...` để các worker không giẫm chân nhau và tự thu hồi việc của worker chết.
- **Idempotency & Retry:** Thiết kế command theo giá trị đích (hoặc lưu `command_id` ở receiver), tăng `attempts` kèm backoff, vượt ngưỡng chuyển `FAILED` kèm alert để tránh poison pill.
- **Thứ tự:** Vì `SKIP LOCKED` không bảo đảm thứ tự toàn cục, nếu các lệnh cùng một SKU cần tuần tự thì khoá mức `resource_key` (mỗi SKU tối đa 1 lệnh `RUNNING`) hoặc chuyển sang broker có partition theo key.
- **Undo:** Lưu `oldPrice`, hoàn tác ngược thứ tự bằng `UPDATE ... WHERE price = :newPrice` để phát hiện xung đột thay vì ghi đè thay đổi mới hơn; tác dụng phụ đã lan ra ngoài xử lý bằng compensating action.

**Follow-up hay gặp:**
- *"`FOR UPDATE SKIP LOCKED` hoạt động thế nào và database nào hỗ trợ?"* → Khi Transaction A đang khoá (row lock) 100 dòng để xử lý, Transaction B chạy `SELECT ... FOR UPDATE SKIP LOCKED` sẽ **bỏ qua ngay** các dòng đang bị khoá thay vì đứng chờ (block), lấy luôn 100 dòng tiếp theo — được hỗ trợ trên PostgreSQL 9.5+, MySQL 8.0+ và Oracle.
- *"Khi nào nên chuyển từ bảng hàng đợi DB sang Kafka / RabbitMQ?"* → Khi tải tăng lên hàng nghìn command/giây làm DB chịu áp lực ghi/VACUUM nặng, khi cần nhiều consumer group độc lập cùng đọc, hoặc khi cần đảm bảo thứ tự chặt theo partition key xuyên nhiều microservice.

**Bị trừ điểm:** Không có trạng thái `FAILED` khiến command lỗi retry mãi; quên rằng `SKIP LOCKED` không giữ thứ tự theo key; hoặc quên kiểm tra xung đột khi hoàn tác.
:::

## Key takeaways

- Command biến lời gọi hàm tức thời thành `record` dữ liệu bất biến: nhờ đó xếp hàng chạy nền, retry, ghi kiểm toán và hoàn tác được.
- Trong Spring Boot 3 / Java 21, tách Command thuần dữ liệu (`sealed interface` + `record` + JSON type ổn định) khỏi `CmdHandler` bean stateless.
- Hàng đợi DB dùng `FOR UPDATE SKIP LOCKED` + `locked_until` + trạng thái `FAILED`; vì lệnh có thể chạy lại khi worker chết, command bắt buộc phải idempotent.
- Hoàn tác cả lô luôn duyệt ngược thứ tự và dùng `UPDATE` có điều kiện để chống ghi đè thay đổi mới hơn; tác dụng phụ đã lan ra ngoài cần compensating action.
- Phân biệt rõ: Strategy là *cách làm* (dùng ngay), Command là *việc cần làm* (chạy sau/undo được), còn Event là *điều đã xảy ra*.
