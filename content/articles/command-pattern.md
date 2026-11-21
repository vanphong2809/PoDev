---
id: art-command-pattern
slug: command-pattern
title: "Command pattern: biến yêu cầu thành dữ liệu để xếp hàng, thử lại và hoàn tác"
summary: "Command đóng gói một yêu cầu thành object đủ dữ liệu để thực hiện và hoàn tác: invoker, receiver, hàng đợi trong database, idempotency khi thử lại, undo theo thứ tự ngược, giới hạn của undo, và khác Strategy ra sao."
topic: design-pattern
subtopic: "Behavioral"
level: intermediate
readTimeMin: 16
tags: [command, behavioral, undo, queue, retry, idempotency, audit]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-19, q-design-pattern-47]
relatedArticles: [strategy-pattern, memento-pattern, state-pattern, chain-of-responsibility-pattern]
---

Một nhân viên tải lên file Excel đổi giá 5.000 sản phẩm, file sai cột, và không có cách nào quay lại giá cũ ngoài khôi phục bản sao lưu đêm trước. Thao tác đó lại chạy đồng bộ trong một request; timeout giữa chừng làm một nửa sản phẩm đổi giá, nửa kia giữ nguyên. Command là pattern biến "việc cần làm" thành **một object dữ liệu**: nhờ thế nó lưu được, xếp hàng được, chạy lại được và hoàn tác được. Phỏng vấn hay hỏi Command trong câu so sánh với Strategy; câu trả lời tốt nói rõ vì sao phải biến thao tác thành object.

## 1. Tổng quan: Command là gì và tại sao cần

Mục này trả lời: gọi method trực tiếp thiếu điều gì, và biến yêu cầu thành object mở ra những khả năng nào.

### 1.1 Vấn đề cần giải quyết

Công cụ quản trị của **ShopNow** gọi thẳng `catalog.setPrice(sku, newPrice)` cho từng dòng của file. Ba vấn đề:

- **Không hoàn tác được**: giá cũ không được lưu ở đâu.
- **Không bền**: chạy trong request; pod khởi động lại giữa chừng là mất phần còn lại, không biết đã xử lý tới đâu.
- **Không kiểm toán được**: không có nhật ký "ai đổi giá sản phẩm nào, lúc nào, từ bao nhiêu thành bao nhiêu".

Một lời gọi method là một **hành động tức thời**; nó không để lại dấu vết, không chờ được, không quay lại được.

### 1.2 Command là gì

**Command** là pattern đóng gói một yêu cầu thành **object** chứa đủ thông tin để thực hiện nó (và thường là để hoàn tác). Thành phần chạy command (**invoker**) chỉ biết interface `execute()`/`undo()`, không biết command làm gì; phần việc thật do **receiver** thực hiện.

Hình dung phiếu gọi món ở nhà hàng: yêu cầu "một phở tái, ít hành" được viết thành tờ phiếu, xếp vào hàng chờ của bếp, có thể huỷ trước khi nấu, và lưu lại để đối chiếu cuối ngày. Người phục vụ không cần biết nấu phở. Phép so sánh dừng ở chỗ: phiếu trong code còn ghi được cả "cách hoàn tác" (giá cũ), điều bếp thật không làm được với tô phở đã nấu.

```text
 Admin UI --tạo--> ChangePriceCommand(sku, oldPrice, newPrice, requestedBy)
                         |
                   Invoker: lưu, xếp hàng, chạy, ghi lịch sử, undo
                         |
                   Receiver: ProductCatalog.setPrice(...)
```

### 1.3 Dùng để làm gì

- Thao tác quản trị có hoàn tác: đổi giá, đổi trạng thái hàng loạt.
- Tác vụ nền xếp hàng trong database hoặc message broker; thử lại khi lỗi.
- Nhật ký kiểm toán: mỗi command là một bản ghi "ai làm gì".
- Trong Java: `Runnable` và `Callable` gửi vào `ExecutorService` là Command tối giản; message trong hàng đợi cũng là Command.

### 1.4 Vì sao chọn Command (và khi nào không)

| Cách làm | Lưu được | Thử lại | Hoàn tác | Kiểm toán |
|---|---|---|---|---|
| Gọi method trực tiếp | Không | Phải tự viết | Không | Phải tự viết |
| **Command** | Có (là dữ liệu) | Invoker lo | Có (lưu trạng thái cũ) | Tự nhiên (mỗi command một bản ghi) |
| Event (Observer) | Có thể | Tuỳ | Không | Có |

**Khi nào không nên dùng:** thao tác không bao giờ cần lưu, xếp hàng, thử lại hay hoàn tác; gọi method bình thường gọn hơn.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Strategy pattern](strategy-pattern).

- **Mục 2**: thuật ngữ (invoker, receiver, idempotent...).
- **Mục 3**: command được lưu, chạy, hoàn tác; thử lại an toàn khi worker chết giữa chừng (có sơ đồ động).
- **Mục 4**: `ChangePriceCommand`, invoker, hàng đợi trong database.
- **Mục 5**: bẫy: undo không thật sự hoàn tác, command không idempotent, command chứa object sống.
- **Mục 6–7**: so sánh và trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Command** | Object đóng gói một yêu cầu và tham số | `ChangePriceCommand` |
| **Invoker** | Thành phần nhận và chạy command, không biết command làm gì | `PriceBatchRunner`, worker đọc hàng đợi |
| **Receiver** | Object thật sự thực hiện việc | `ProductCatalog` |
| **Client** | Nơi tạo command | Màn hình tải file Excel |
| **Idempotent** | Chạy nhiều lần cho cùng kết quả như chạy một lần | "Đặt giá = 450.000" |
| **Compensating action** | Hành động nghiệp vụ bù trừ cho việc không đảo ngược được | Gửi voucher xin lỗi khách mua giá sai |

**Mô hình tư duy:** Strategy đóng gói **cách làm**, Command đóng gói **việc cần làm**. Một khi việc cần làm là dữ liệu, nó có thể đi qua thời gian (chạy sau), qua không gian (chạy ở worker khác), và quay ngược (undo).

## 3. Cơ chế hoạt động

### 3.1 Lưu, chạy, hoàn tác

```flow
title: Command: yêu cầu được lưu lại, chạy sau và hoàn tác được
actors: Admin UI, CommandRunner, Bảng commands, ProductCatalog
Admin UI -> CommandRunner: submit(ChangePriceCommand) | Yêu cầu là một object chứa sku, giá cũ và giá mới.
CommandRunner -> Bảng commands: lưu command | Command là dữ liệu nên lưu được và chạy nền được.
CommandRunner -> ProductCatalog: cmd.execute(): setPrice(newPrice) | Worker lấy command ra và thực hiện.
CommandRunner -> Bảng commands: ghi lịch sử đã chạy | Lịch sử dùng cho kiểm toán và hoàn tác.
Admin UI -> CommandRunner: undo(batchId) | File Excel sai: yêu cầu hoàn tác cả lô.
CommandRunner -> Bảng commands: đọc lịch sử của lô
CommandRunner -> ProductCatalog: cmd.undo(): setPrice(oldPrice) | Hoàn tác theo thứ tự ngược, nhờ giá cũ đã lưu trong command.
```

### 3.2 Thử lại an toàn khi worker chết giữa chừng

Command chạy qua hàng đợi sẽ có lúc chạy **hai lần**: worker thực hiện xong nhưng chết trước khi kịp đánh dấu "đã xong", worker khác nhận lại command. Command phải được thiết kế để chạy lại vô hại:

```flow
title: Worker chết sau execute: command idempotent chạy lại vô hại
actors: Worker A, Bảng commands, ProductCatalog, Worker B
Worker A -> Bảng commands: nhận command #77 (khoá, hết hạn sau 60 giây)
Worker A -> ProductCatalog: setPrice(SKU-1, 450.000) | Đặt giá tuyệt đối, không phải "tăng thêm".
note Worker A: pod bị dừng trước khi đánh dấu DONE
Worker B -> Bảng commands: khoá của #77 hết hạn: nhận lại #77
Worker B -> ProductCatalog: setPrice(SKU-1, 450.000) | Chạy lần hai cho cùng kết quả: giá vẫn là 450.000.
Worker B -> Bảng commands: đánh dấu #77 DONE
note: Nếu command là "tăng giá 50.000" thì lần chạy thứ hai làm giá sai
```

### 3.3 Bốn vai trò và những gì command phải mang theo

GoF đặt tên bốn vai trò: **Command** (object yêu cầu, `ChangePriceCommand`), **Receiver** (thứ thật sự làm việc, `ProductCatalog`), **Invoker** (thứ chạy command mà không cần biết nó làm gì, `CommandRunner`), và **Client** (tạo command, màn hình quản trị). Điều làm Command khác một lời gọi method bình thường là yêu cầu trở thành **dữ liệu**: lưu được, xếp hàng được, chạy lại được, ghi lịch sử được.

Để làm được những việc đó, một command cần mang theo đủ thông tin:

1. **Mọi tham số** để chạy mà không cần ngữ cảnh lúc tạo (không giữ tham chiếu tới request HTTP hay session).
2. **Trạng thái trước** nếu cần hoàn tác (`oldPrice`).
3. **Ai và khi nào** để kiểm toán.
4. **Mã định danh** để chống chạy trùng và để tra cứu.
5. **Phiên bản định dạng** khi command được lưu lâu: command lưu tháng trước phải đọc được bằng code tháng này, kể cả khi record đã thêm trường.

**Hoàn tác không phải lúc nào cũng đúng.** `undo()` ở mục 4.1 đặt lại giá cũ vô điều kiện. Nếu giữa lúc chạy và lúc hoàn tác, một người khác đã đổi giá SKU-1 sang 500.000, hoàn tác sẽ **ghi đè** thay đổi đó (lost update ở mức nghiệp vụ). Hai cách xử lý: hoàn tác **có điều kiện** (chỉ đặt lại khi giá hiện tại vẫn bằng `newPrice`, nếu không thì báo xung đột, mục 4.5), hoặc thay hoàn tác bằng một command **bù trừ** mới được người dùng xác nhận.

### 3.4 Tách dữ liệu của command khỏi phần thực thi

Trong ứng dụng Spring, cách viết ở mục 4.1 (record vừa chứa dữ liệu vừa có `execute`) gặp một giới hạn: phần thực thi thường cần phụ thuộc (repository, client, cấu hình), mà record lưu xuống database thì không nên mang theo bean. Kiểu phổ biến hiện nay chia command làm hai:

- **Command là dữ liệu thuần** (record, không có logic), dễ lưu JSON và gửi qua hàng đợi.
- **Handler là bean**, mỗi loại command một handler, nhận dữ liệu và làm việc với các phụ thuộc đã được inject.

Invoker tra handler theo kiểu của command (mục 4.4). Đây cũng là hình dạng của "command bus" trong các kiến trúc CQRS. Trong JDK, `Runnable` và `Callable` là command ở dạng tối giản nhất: một hành động đóng gói để executor (invoker) chạy sau, không cần biết nó làm gì.

## 4. Sử dụng trong thực tế

### 4.1 Command là một `record` dữ liệu

Để ý command lưu cả giá cũ (để hoàn tác) và người yêu cầu (để kiểm toán).

```java
public interface AdminCommand {
    void execute(ProductCatalog catalog);
    void undo(ProductCatalog catalog);
    String describe();
}

public record ChangePriceCommand(String sku, long oldPrice, long newPrice, String requestedBy)
        implements AdminCommand {
    public void execute(ProductCatalog c) { c.setPrice(sku, newPrice); }     // idempotent: đặt giá tuyệt đối
    public void undo(ProductCatalog c)    { c.setPrice(sku, oldPrice); }
    public String describe() {
        return requestedBy + " đổi giá " + sku + ": " + oldPrice + " -> " + newPrice;
    }
}
```

### 4.2 Invoker: chạy, ghi lịch sử, hoàn tác theo thứ tự ngược

```java
@Service
public class PriceBatchRunner {
    private final ProductCatalog catalog;
    private final CommandLog commandLog;                 // bảng lưu command theo batchId

    @Transactional
    public void run(String batchId, List<ChangePriceCommand> commands) {
        for (ChangePriceCommand cmd : commands) {
            cmd.execute(catalog);
            commandLog.append(batchId, cmd);
        }
    }

    @Transactional
    public void undoBatch(String batchId) {
        List<AdminCommand> done = commandLog.findByBatch(batchId);
        for (int i = done.size() - 1; i >= 0; i--) {     // ngược thứ tự: lệnh sau hoàn tác trước
            done.get(i).undo(catalog);
        }
        commandLog.markUndone(batchId);
    }
}
```

Hoàn tác ngược thứ tự quan trọng khi các command chạm cùng một dữ liệu: nếu SKU-1 bị đổi hai lần trong lô (300 → 400 → 450), hoàn tác xuôi sẽ để lại 400 thay vì 300.

### 4.3 Hàng đợi trong database

Vì command là `record` thuần dữ liệu, có thể lưu dạng JSON và để worker chạy nền theo từng lô nhỏ. Câu truy vấn dưới đây (PostgreSQL) cho nhiều worker lấy việc mà không giẫm chân nhau:

```sql
UPDATE admin_commands
SET status = 'RUNNING', locked_until = now() + interval '60 seconds', attempts = attempts + 1
WHERE id IN (
    SELECT id FROM admin_commands
    WHERE status = 'PENDING' OR (status = 'RUNNING' AND locked_until < now())
    ORDER BY id
    LIMIT 100
    FOR UPDATE SKIP LOCKED
)
RETURNING id, type, payload;
```

`FOR UPDATE SKIP LOCKED` cho mỗi worker bỏ qua các dòng worker khác đang giữ; `locked_until` cho phép nhận lại command của worker đã chết (đúng tình huống ở mục 3.2). Command vượt quá số lần thử thì chuyển sang trạng thái `FAILED` để người xem xét.

### 4.4 Command dạng dữ liệu, handler dạng bean, lưu bằng JSON

Hàng đợi ở mục 4.3 lưu `type` và `payload`. Để Jackson đọc lại đúng loại command, khai báo tập command đóng và tên của từng loại:

```java
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
    @JsonSubTypes.Type(value = ChangePrice.class, name = "change-price"),
    @JsonSubTypes.Type(value = HideProduct.class, name = "hide-product")
})
public sealed interface AdminCmd permits ChangePrice, HideProduct {}

public record ChangePrice(String sku, long oldPrice, long newPrice, String requestedBy) implements AdminCmd {}
public record HideProduct(String sku, String reason, String requestedBy) implements AdminCmd {}

public interface CmdHandler<C extends AdminCmd> {
    Class<C> type();
    void handle(C cmd);
}

@Component
class ChangePriceHandler implements CmdHandler<ChangePrice> {
    private final ProductCatalog catalog;
    ChangePriceHandler(ProductCatalog catalog) { this.catalog = catalog; }
    public Class<ChangePrice> type() { return ChangePrice.class; }
    public void handle(ChangePrice c) { catalog.setPrice(c.sku(), c.newPrice()); }
}

@Service
class CmdDispatcher {
    private final Map<Class<?>, CmdHandler<?>> handlers;
    CmdDispatcher(List<CmdHandler<?>> all) {
        this.handlers = all.stream().collect(Collectors.toUnmodifiableMap(CmdHandler::type, h -> h));
    }
    @SuppressWarnings("unchecked")
    <C extends AdminCmd> void dispatch(C cmd) {
        CmdHandler<C> h = (CmdHandler<C>) handlers.get(cmd.getClass());
        if (h == null) throw new IllegalStateException("Không có handler cho " + cmd.getClass().getSimpleName());
        h.handle(cmd);
    }
}
```

Các điểm quyết định:

1. **Tên loại trong JSON (`"change-price"`) tách khỏi tên class Java**: đổi tên hay chuyển package của record không làm hỏng command đã lưu.
2. **Thêm trường mới vào record phải tương thích ngược**: JSON cũ thiếu trường thì Jackson điền `null`/`0`; trường bắt buộc mới cần giá trị mặc định trong compact constructor.
3. **Kiểm tra đủ handler lúc khởi động**: duyệt `AdminCmd.class.getPermittedSubclasses()` và báo lỗi nếu loại nào chưa có handler, để lỗi lộ ra lúc deploy chứ không phải lúc worker gặp command đầu tiên loại đó.

### 4.5 Hoàn tác có điều kiện

Áp dụng mục 3.3: chỉ hoàn tác khi giá hiện tại vẫn là giá mà command đã đặt, và báo lại những SKU bị xung đột thay vì ghi đè:

```java
public record UndoReport(List<String> undone, List<String> conflicts) {}

@Transactional
public UndoReport undoBatch(String batchId) {
    List<ChangePrice> done = commandLog.findByBatch(batchId);
    List<String> undone = new ArrayList<>(), conflicts = new ArrayList<>();
    for (int i = done.size() - 1; i >= 0; i--) {
        ChangePrice c = done.get(i);
        int updated = catalog.setPriceIfCurrent(c.sku(), c.newPrice(), c.oldPrice());
        // UPDATE products SET price = :old WHERE sku = :sku AND price = :new
        (updated == 1 ? undone : conflicts).add(c.sku());
    }
    return new UndoReport(undone, conflicts);
}
```

Câu `UPDATE ... WHERE price = :new` vừa kiểm tra vừa ghi trong một bước nguyên tử (bài Khoá trong database), nên không có khoảng trống giữa "đọc giá hiện tại" và "đặt lại giá cũ". Test khẳng định hành vi: chạy lô đổi giá, sau đó đổi tay giá của một SKU, rồi hoàn tác lô; SKU đó phải nằm trong `conflicts` với giá giữ nguyên, các SKU còn lại trở về giá cũ.

## 5. Bẫy thường gặp và sự cố

### 5.1 Undo không thật sự hoàn tác được

- **Triệu chứng:** đã hoàn tác lô đổi giá, nhưng khách đã đặt hàng với giá sai trong 20 phút đó, và email khuyến mãi đã gửi đi.
- **Nguyên nhân:** `undo()` chỉ đảo được trạng thái mà command trực tiếp thay đổi; tác dụng phụ đã lan ra ngoài (đơn hàng, email, hệ thống khác) không quay lại được.
- **Cách sửa:** nói rõ phạm vi của undo; với việc đã lan ra ngoài, dùng **compensating action** có nghiệp vụ riêng; với thao tác rủi ro, cho chạy thử và duyệt trước khi áp dụng.

### 5.2 Command không idempotent

- **Triệu chứng:** sau một lần pod khởi động lại, một số sản phẩm bị tăng giá hai lần.
- **Nguyên nhân:** command dạng "tăng thêm 50.000"; bị chạy lại (mục 3.2).
- **Cách sửa:** thiết kế command theo giá trị đích ("đặt giá = X"); nếu bắt buộc là thao tác tương đối, lưu id command đã áp dụng và bỏ qua nếu gặp lại.

### 5.3 Command chứa object sống

- **Triệu chứng:** không tuần tự hoá được command; hoặc chạy lại thấy dữ liệu cũ.
- **Nguyên nhân:** command giữ tham chiếu tới entity JPA, bean Spring, kết nối.
- **Cách sửa:** command chỉ chứa dữ liệu (id, giá trị); receiver được truyền vào khi `execute()`.

:::pitfall Undo cho lệnh đã bị lệnh khác ghi đè
Lô A đổi giá SKU-1 thành 400, lô B sau đó đổi thành 500. Hoàn tác lô A đặt lại 300, xoá luôn thay đổi của lô B. Trước khi hoàn tác, kiểm tra giá hiện tại có còn bằng `newPrice` của command không; nếu không, dừng và báo xung đột.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Strategy | Command | Event (Observer) |
|---|---|---|---|
| Đóng gói | Cách làm | Việc cần làm | Điều đã xảy ra |
| Thời điểm chạy | Ngay | Ngay hoặc sau | Ngay hoặc sau |
| Người nhận | Một, được chọn | Một receiver | Nhiều listener |
| Undo | Không | Có thể | Không |
| Đặt tên | Danh từ (`ExpressFeePolicy`) | Mệnh lệnh (`ChangePrice`) | Quá khứ (`PriceChanged`) |

```text
Thao tác cần lưu, xếp hàng, chạy nền, thử lại?   -> Command (idempotent)
Cần hoàn tác?                                     -> Command lưu trạng thái cũ (hoặc Memento)
Cần kiểm toán "ai làm gì"?                        -> Command là bản ghi tự nhiên
Chỉ chọn một cách làm ngay lúc gọi?               -> Strategy
Báo cho nhiều bên rằng việc đã xong?              -> Event
```

## 7. Góc phỏng vấn

:::interview "Command pattern là gì? Dùng cho undo, hàng đợi, retry thế nào? Khác Strategy ra sao?"
Command đóng gói một yêu cầu thành object chứa đủ dữ liệu để thực hiện (và hoàn tác); invoker chạy nó qua interface chung. Vì là dữ liệu: lưu được, xếp hàng được, chạy nền, thử lại, ghi kiểm toán; undo bằng cách lưu trạng thái cũ và hoàn tác theo thứ tự ngược. Strategy đóng gói cách làm và dùng ngay; Command đóng gói việc cần làm và có thể chạy lúc khác, ở nơi khác. Điểm cộng: `Runnable`/message trong hàng đợi là Command; undo không xoá được tác dụng phụ đã lan ra. Bị trừ điểm: chỉ nói "tách code".
:::

:::interview "Thiết kế hàng đợi command trong database: idempotency, retry, thứ tự và undo?"
Command là `record` lưu dạng JSON, có trạng thái (`PENDING/RUNNING/DONE/FAILED`), số lần thử, `locked_until`. Worker lấy việc bằng `FOR UPDATE SKIP LOCKED`; khoá hết hạn thì worker khác nhận lại, nên command phải idempotent (đặt giá trị đích, hoặc lưu id đã áp dụng). Quá số lần thử thì `FAILED` để người xem. Thứ tự: xử lý tuần tự theo key (cùng SKU) nếu cần. Undo: lưu giá trị cũ, hoàn tác ngược thứ tự, kiểm tra xung đột với thay đổi sau đó; việc đã lan ra ngoài thì dùng compensating action.
:::

## Key takeaways

- Command biến yêu cầu thành dữ liệu: lưu được, xếp hàng được, chạy nền, thử lại, kiểm toán và hoàn tác.
- Command chạy qua hàng đợi sẽ có lúc chạy hai lần; thiết kế idempotent (đặt giá trị đích).
- Hoàn tác theo thứ tự ngược và kiểm tra xung đột với thay đổi xảy ra sau.
- Undo không xoá được tác dụng phụ đã lan ra ngoài; khi đó cần compensating action.
- Strategy là cách làm, dùng ngay; Command là việc cần làm, chạy lúc khác được.
