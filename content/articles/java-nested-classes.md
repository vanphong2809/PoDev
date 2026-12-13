---
id: art-java-nested-classes
slug: java-nested-classes
title: "Lớp lồng nhau trong Java: static nested, inner, local, anonymous và lambda"
summary: "Phân biệt 4 loại lớp lồng nhau và lambda qua chuỗi tham chiếu this$0, giải thích rò bộ nhớ với EventBus, quy tắc effectively final, lỗi Jackson DTO thiếu static, Nestmates Java 11 và checklist review PR."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 24
tags: [nested-class, inner-class, anonymous-class, lambda, effectively-final, memory-leak]
updatedAt: 2026-12-12
relatedQuestions: [q-java-44, q-java-45]
relatedArticles: [java-oop-fundamentals, jvm-gc-fundamentals]
---

Builder của một DTO, `Node` bên trong `HashMap`, hay một callback viết nhanh đẩy vào scheduler: gần như file Java nào cũng có lớp lồng nhau hoặc lambda. Nhưng chọn sai loại không chỉ là chuyện cú pháp — một inner/anonymous class đặt nhầm chỗ có thể giữ chặt cả 50 MB dữ liệu trên heap đến lúc `OutOfMemoryError`, còn quên chữ `static` trên DTO lồng nhau sẽ khiến Jackson từ chối parse JSON. Bài này phân tích rõ cơ chế bên dưới của 4 loại lớp lồng nhau và lambda trên Java 21 để bạn tránh sạch các bẫy bộ nhớ và ngữ nghĩa.

*(Đã phân biệt được `static nested` với `inner`? Bạn có thể lướt nhanh Mục 1 rồi xuống thẳng Mục 2–4 để xem chuỗi GC root `this$0`, sự khác biệt `this` giữa anonymous class và lambda, và Checklist Review PR.)*

## 1. Bài toán thực tế và bản chất của lớp lồng nhau

### 1.1 Nỗi đau trong codebase thực tế

Service báo cáo doanh thu của **ShopNow** chạy êm vài ngày rồi liên tục chết với `OutOfMemoryError`. Trong khi đó, một PR refactor gọn code sang lambda ở cùng module lại làm hỏng logic tự retry:

```java
// TRƯỚC KHI SỬA: rò 50 MB mỗi lần chạy báo cáo + bẫy DTO thiếu static
public class RevenueReportJob {
    private final List<OrderRow> rows;           // ~50 MB dữ liệu đơn hàng
    private volatile boolean cacheStale;

    public RevenueReportJob(DateRange range, EventBus globalBus) {
        this.rows = loadRows(range);
        // Lỗi 1: anonymous class đọc field cacheStale -> giữ ngầm this$0 tới cả job 50 MB!
        // globalBus sống suốt đời app và không bao giờ gọi unregister()
        globalBus.register(new DataChangedListener() {
            @Override
            public void onChange(DataChangedEvent e) {
                cacheStale = true;
            }
        });
    }

    // Lỗi 2: DTO lồng nhau quên 'static' -> Jackson báo lỗi không khởi tạo được từ JSON
    public class ReportFilterDto {
        public String region;
    }
}
```

Không một dòng nào ở trên báo lỗi biên dịch. Cả hai sự cố đều xuất phát từ việc chưa nhìn ra **object lồng nhau đang ngầm giữ tham chiếu tới những gì**.

### 1.2 Bản chất và mô hình tư duy: vẽ mũi tên "ai giữ ai"

**Lớp lồng nhau** (*nested class*) là class khai báo bên trong một class khác (*outer class*) hoặc bên trong method. Với JVM thì không tồn tại khái niệm lồng nhau — `javac` trải phẳng mọi class lồng thành file `.class` riêng (`Outer$Nested.class`, `Outer$Inner.class`, `Outer$1.class`, `Outer$1Step.class`). Riêng **lambda** (Java 8+) không phải lớp lồng nhau: thân lambda thành một method `private` trong lớp bao quanh và class cài đặt được sinh lúc chạy qua lệnh bytecode `invokedynamic` (`LambdaMetafactory`).

Java có bốn loại lớp lồng nhau cộng thêm lambda; cách nhớ nhanh nhất là nhìn **mũi tên tham chiếu trên heap** (xem thêm [Garbage Collection cơ bản](jvm-gc-fundamentals)):

```text
  Static nested:   [Builder] ───────────────────────────> (không giữ outer)

  Inner class:     [LineIterator] ── this$0 ────────────> [Cart] -> items[]

  Anonymous/Local: [Listener$1] ── this$0 (nếu dùng) ───> [ReportJob] -> 50 MB
                                ── val$x (biến cục bộ) ─> bản sao giá trị

  Lambda:          [lambda] ── chỉ giữ thứ thân lambda dùng (this nếu đọc field)
```

Câu hỏi duy nhất bạn cần đặt ra trước khi viết lớp lồng nhau: **object lồng nhau này sẽ sống bao lâu, và nó kéo theo cái gì?** Nếu nó chỉ sống trong một vòng `for` thì vô hại; nếu nó được giao cho một singleton, cache, thread pool hay scheduler, bất kỳ tham chiếu ngầm nào trỏ ngược về outer object đều trở thành nguồn rò bộ nhớ.

## 2. Static Nested vs Inner Class: `this$0`, Nestmates và lỗi rò bộ nhớ

Mục này giải thích cơ chế `this$0`, quyền truy cập `private` từ Java 11 (**Nestmates**), và xử lý tận gốc lỗi OOM của `RevenueReportJob`.

### 2.1 Compiler biến Inner Class thành gì?

Khi bạn viết một inner class (không có `static`), `javac` làm bốn việc sau lưng bạn:

1. Thêm **tham số ẩn kiểu `Outer`** vào đầu mọi constructor của inner class. Vì vậy bên ngoài phải khởi tạo bằng cú pháp `outer.new Inner()`, và **không thể** tạo từ method `static` nếu không truyền một object lớp ngoài.
2. Sinh field ẩn **`final Outer this$0`** khi thân class dùng tới thành phần của lớp ngoài (đến JDK 17 luôn sinh `this$0`; từ JDK 18 `javac` bỏ `this$0` nếu thân class hoàn toàn không chạm tới outer và không `Serializable`, nhưng constructor *vẫn nhận* tham số `Outer` — đừng bao giờ dựa vào tối ưu này để bỏ `static`).
3. Cho phép dùng `Outer.this.field` khi tên biến trong inner class trùng với lớp ngoài. (Từ Java 16 / JEP 395, inner class cũng được phép khai báo field, method `static` và record bên trong.)
4. **Quyền truy cập `private` (Nestmates):** Lớp ngoài và lớp lồng đọc được `private` của nhau. Trước Java 11, `javac` phải sinh method cầu nối ẩn `access$000`; từ **Java 11 (JEP 181)**, file `.class` ghi thuộc tính `NestHost`/`NestMembers` để JVM cho phép truy cập `private` trực tiếp không tốn overhead.

Sơ đồ dưới đây theo dõi chuỗi tham chiếu khiến `RevenueReportJob` 50 MB không bao giờ bị thu gom:

```flow
title: Anonymous listener giữ RevenueReportJob trong bộ nhớ qua this$0
actors: AdminController, RevenueReportJob, EventBus (static), Garbage collector
AdminController -> RevenueReportJob: new RevenueReportJob(range) | Nạp ~50 MB đơn hàng lên heap.
RevenueReportJob -> RevenueReportJob: new DataChangedListener() { ... } | Đọc cacheStale -> compiler sinh this$0 trỏ về job.
RevenueReportJob -> EventBus (static): register(listener) | EventBus là singleton sống suốt đời ứng dụng.
RevenueReportJob --> AdminController: trả báo cáo
AdminController -> AdminController: kết thúc request, bỏ tham chiếu job | Dev tưởng job đã thành rác.
Garbage collector -> EventBus (static): quét từ GC root (static)
EventBus (static) -> Garbage collector: listeners -> Listener$1 -> this$0 -> RevenueReportJob | Job vẫn tới được từ GC root.
note Garbage collector: không thu hồi được 50 MB; tích lũy sau mỗi lượt tạo báo cáo
Garbage collector -x AdminController: OutOfMemoryError sau vài trăm request
```

### 2.2 Refactor: `AutoCloseable`, Static Builder, Private Iterator và DTO Record

**1. Sửa triệt để lỗi rò bộ nhớ của `RevenueReportJob`:** Gắn chặt vòng đời listener với vòng đời job bằng `AutoCloseable` + `try-with-resources`. Lưu ý cực quan trọng: **đổi sang lambda `e -> cacheStale = true` KHÔNG tự sửa được rò bộ nhớ**, vì lambda đọc/ghi field của job nên vẫn bắt tham chiếu `this`! Thứ sửa lỗi là `bus.unregister(listener)` trong `close()`:

```java
public final class RevenueReportJob implements AutoCloseable {
    private final List<OrderRow> rows;
    private final EventBus bus;
    private final DataChangedListener listener;
    private volatile boolean cacheStale;

    public RevenueReportJob(DateRange range, EventBus bus) {
        this.bus = bus;
        this.rows = loadRows(range);
        this.listener = e -> cacheStale = true; // vẫn giữ this, nhưng sẽ được gỡ khi close()
        bus.register(listener);
    }

    @Override
    public void close() {
        bus.unregister(listener);               // cắt đứt mũi tên EventBus -> listener -> job
    }
}
```

Nơi gọi bọc trong `try-with-resources`:

```java
try (RevenueReportJob job = new RevenueReportJob(range, eventBus)) {
    return job.build(); // close() luôn chạy kể cả khi build() ném exception
}
```

Sơ đồ luồng sau khi sửa cho thấy chuỗi tham chiếu được cắt gọn ngay khi request kết thúc:

```flow
title: Cắt chuỗi tham chiếu bằng AutoCloseable và try-with-resources
actors: AdminController, RevenueReportJob, EventBus (static), Garbage collector
AdminController -> RevenueReportJob: mở trong try-with-resources
RevenueReportJob -> EventBus (static): register(listener)
RevenueReportJob --> AdminController: hoàn tất build()
AdminController -> RevenueReportJob: tự động gọi close() | Chạy kể cả khi có exception.
RevenueReportJob -> EventBus (static): unregister(listener) | Cắt đứt mũi tên từ GC root.
Garbage collector -> RevenueReportJob: không còn đường tới từ GC root | Thu hồi trọn vẹn 50 MB.
```

*(Nếu dùng thư viện bên thứ ba không có `unregister`, hãy tách cờ trạng thái ra một `AtomicBoolean` độc lập và dùng `private static final class StaleFlagListener` chỉ giữ `AtomicBoolean` — nhờ đó giảm thiệt hại từ 50 MB xuống vài chục byte.)*

**2. Khi nào dùng `static nested` (mặc định):** `Builder` phải là `static` vì nó tồn tại *trước* khi có instance `ProductSearchQuery`, đồng thời gọi thẳng constructor `private` nhờ Nestmates:

```java
public final class ProductSearchQuery {
    private final String keyword;
    private final long minPriceVnd;
    private final long maxPriceVnd;

    private ProductSearchQuery(Builder b) {
        this.keyword = b.keyword;
        this.minPriceVnd = b.minPriceVnd;
        this.maxPriceVnd = b.maxPriceVnd;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder { // static: không gắn với instance lớp ngoài
        private String keyword;
        private long minPriceVnd = 0;
        private long maxPriceVnd = Long.MAX_VALUE;

        public Builder keyword(String v) { this.keyword = v; return this; }
        public Builder priceBetween(long min, long max) {
            this.minPriceVnd = min;
            this.maxPriceVnd = max;
            return this;
        }
        public ProductSearchQuery build() {
            if (minPriceVnd > maxPriceVnd) {
                throw new IllegalArgumentException("Khoảng giá không hợp lệ");
            }
            return new ProductSearchQuery(this);
        }
    }
}
```

**3. DTO lồng trong Controller:** **`record`, `enum` và `interface` lồng nhau luôn ngầm định `static`** (kể cả khai báo cục bộ trong method từ Java 16). Vì vậy Jackson khởi tạo được `RefundRequest` mà không cần instance `AdminOrderController`, khắc phục hoàn toàn lỗi "non-static inner class":

```java
@RestController
@RequestMapping("/admin/orders")
public class AdminOrderController {
    public record RefundRequest(long amountVnd, Reason reason, String note) {
        public enum Reason { DAMAGED, WRONG_ITEM, LATE }
    }
    public record RefundResponse(long refundId, String status) {}
    // ...
}
```

**4. Khi nào inner class (không `static`) thật sự hợp lý:** Khi object lồng nhau **về bản chất là một phần của outer object** và **sống ngắn**, điển hình là iterator duyệt giỏ hàng `Cart` (xem thêm [OOP trong Java](java-oop-fundamentals)):

```java
public final class Cart implements Iterable<CartLine> {
    private final CartLine[] lines = new CartLine[50];
    private int size;
    private int modCount;

    public void add(CartLine line) {
        if (size == lines.length) throw new IllegalStateException("Giỏ hàng tối đa 50 dòng");
        lines[size++] = line;
        modCount++;
    }

    @Override
    public Iterator<CartLine> iterator() {
        return new LineIterator(); // sống ngắn trong vòng for, đọc thẳng lines/size/modCount
    }

    private final class LineIterator implements Iterator<CartLine> {
        private int cursor;
        private final int expectedModCount = modCount;

        @Override public boolean hasNext() { return cursor < size; }
        @Override public CartLine next() {
            if (modCount != expectedModCount) throw new ConcurrentModificationException();
            if (cursor >= size) throw new NoSuchElementException();
            return lines[cursor++];
        }
    }
}
```

## 3. Effectively Final và khác biệt `this` giữa Anonymous Class với Lambda

Mục này giải thích hai câu hỏi phỏng vấn rất hay xoáy vào cơ chế stack/heap của Java: tại sao biến cục bộ dùng trong lambda phải không đổi, và vì sao refactor anonymous class sang lambda đôi khi làm sai hành vi.

### 3.1 Vì sao biến cục bộ bị bắt phải `effectively final`?

Local class, anonymous class và lambda đều có thể dùng biến cục bộ của method bao quanh với điều kiện biến đó là `final` hoặc **effectively final** (không bị gán lại sau khi khởi tạo — Java 8+ cho bỏ từ khóa `final`). Lý do nằm ở vòng đời bộ nhớ:

1. Biến cục bộ nằm trên **stack frame** của lần gọi method và biến mất ngay khi method trả về.
2. Object tạo ra (callback, `Runnable`) có thể chạy rất lâu sau đó, thậm chí trên một thread khác.
3. Vì vậy compiler **chép giá trị** biến cục bộ vào object lúc khởi tạo (`val$orderId` trong anonymous/local class, hoặc đối số của `invokedynamic` trong lambda).
4. Nếu cho phép gán lại biến đó, sẽ tồn tại **hai bản sao khác giá trị** (một trên stack, một trong lambda) và gây race condition khi chạy đa luồng.

Ngược lại, **field của object** (`this.counter`) đọc ghi tự do vì thứ được bắt là tham chiếu `this` (field nằm trên heap). Đừng dùng mẹo lách luật kiểu `long[] total = {0}; list.parallelStream().forEach(x -> total[0] += x);` — nó qua được compiler nhưng tạo race condition nghiêm trọng; hãy dùng `reduce()`, `sum()`, `Collectors` hoặc `LongAdder`/`AtomicLong`.

### 3.2 `this` trong Anonymous Class vs Lambda (bẫy refactor)

| Khía cạnh | Anonymous class | Lambda (Java 8+) |
|---|---|---|
| `this` trỏ tới đâu | **Chính anonymous object** | **Object của lớp bao quanh** |
| `toString()`, `equals()` gọi trực tiếp | Của anonymous object | Của lớp bao quanh |
| Khai báo field riêng / nhiều method | Có | Không |
| Cài đặt abstract class | Có | Không (chỉ **functional interface** có 1 abstract method) |
| Cấp phát object mỗi lần chạy | Luôn tạo object mới | Không bắt biến -> HotSpot tái sử dụng 1 instance |

Đoạn code retry sau **không thể** đổi máy móc sang lambda vì nó giữ trạng thái riêng (`attempts`) và tự lên lịch lại bằng `this`:

```java
// KHÔNG ĐỔI SANG LAMBDA ĐƯỢC: cần field attempts và 'this' phải là chính Runnable này
Runnable retryTask = new Runnable() {
    private int attempts = 0;

    @Override
    public void run() {
        attempts++;
        log.info("{} lần thử thứ {}", this, attempts);
        if (!paymentGateway.tryCapture(paymentId) && attempts < 3) {
            scheduler.schedule(this, 2, TimeUnit.SECONDS); // đổi sang lambda sẽ lỗi hoặc sai object!
        }
    }
};
```

Nếu logic dài hơn vài dòng như trên, cách sạch nhất không phải giữ anonymous class mà tách thành một `private static final class CaptureRetryTask implements Runnable` có tên rõ ràng để dễ đọc và viết unit test.

**Unit test kiểm chứng** `RevenueReportJob` không rò listener và `Cart.LineIterator` phát hiện sửa đổi khi duyệt:

```java
@Test
void reportJobUnregistersListenerAndCartIteratorIsFailFast() {
    EventBus bus = new EventBus();
    try (RevenueReportJob job = new RevenueReportJob(DateRange.today(), bus)) {
        assertThat(bus.listenerCount()).isEqualTo(1);
    }
    assertThat(bus.listenerCount()).isZero(); // Đã cắt đứt chuỗi tham chiếu

    Cart cart = new Cart();
    cart.add(new CartLine("SKU-1", 1));
    Iterator<CartLine> it = cart.iterator();
    cart.add(new CartLine("SKU-2", 2));
    assertThatThrownBy(it::next).isInstanceOf(ConcurrentModificationException.class);
}
```

## 4. Bẫy thường gặp và over-engineering

Bốn bẫy dưới đây đều biên dịch êm nhưng hay nổ trên production hoặc khi tích hợp Jackson/Spring.

### 4.1 Inner / anonymous object sống lâu hơn object lớp ngoài

- **Triệu chứng:** Heap sau mỗi đợt Full GC tăng đều theo thời gian; heap dump chứa hàng trăm object job/service lẽ ra đã hoàn tất.
- **Nguyên nhân:** Listener, task hay callback dạng inner/anonymous class (hoặc lambda đọc field của `this`) được đăng ký vào singleton, cache, scheduler và giữ chặt lớp ngoài qua `this$0`.
- **Cách phát hiện:** Lấy heap dump (`jcmd <pid> GC.heap_dump /tmp/heap.hprof`), mở Eclipse MAT xem *"Path to GC Roots"* và tìm field `this$0` trên chuỗi tham chiếu.
- **Cách sửa:** Gắn `unregister` vào `AutoCloseable` / `@PreDestroy`; hoặc dùng `static nested class` chỉ cầm dữ liệu tối thiểu cần thiết.

### 4.2 Class DTO lồng nhau quên từ khóa `static`

- **Triệu chứng:** Jackson ném lỗi `Cannot construct instance of ... (can only instantiate non-static inner class by using default, no-argument constructor)`; Hibernate báo lỗi khởi tạo; Java serialization kéo theo cả lớp ngoài.
- **Nguyên nhân:** Inner class luôn có tham số ẩn kiểu `Outer` trong constructor nên reflection không tự tạo được.
- **Cách phát hiện:** Đọc thông báo lỗi `"non-static inner class"` hoặc chạy `javap -p Outer$Dto` thấy tham số constructor ẩn.
- **Cách sửa:** Thêm từ khóa `static`, hoặc dùng `record` (luôn ngầm định `static`).

### 4.3 Chuyển anonymous class sang lambda làm đổi nghĩa `this`

- **Triệu chứng:** Log in tên class bao quanh thay vì tên task; `equals`/`hashCode` hoặc `scheduler.schedule(this, ...)` hành xử sai hoặc không biên dịch.
- **Nguyên nhân:** Trong lambda, `this` là object của lớp bao quanh, không phải bản thân callback.
- **Cách phát hiện:** Khi review PR refactor anonymous → lambda, rà toàn bộ từ khóa `this`, `toString()`, `equals()`, `hashCode()` trong thân hàm.
- **Cách sửa:** Giữ anonymous class hoặc tách thành `static nested class` có tên khi cần trạng thái/định danh riêng.

### 4.4 Lách quy tắc `effectively final` bằng mảng 1 phần tử trong code song song

- **Triệu chứng:** Tổng doanh thu tính trong `forEach` của `parallelStream` hoặc callback bất đồng bộ thỉnh thoảng bị hụt giá trị ngẫu nhiên.
- **Nguyên nhân:** Bọc biến vào mảng `long[] total = {0};` để lừa compiler cho phép `total[0] += ...`, tạo ra data race khi nhiều thread ghi đồng thời.
- **Cách phát hiện:** Grep các mẫu `new int[]{0}`, `new long[]{0}` đi kèm lambda.
- **Cách sửa:** Dùng `stream().mapToLong(...).sum()`, `reduce`, `Collectors`, hoặc `LongAdder`/`AtomicLong`.

:::tip Mặc định luôn gõ `static` (Effective Java, mục 24)
Bất cứ khi nào khai báo một class lồng bên trong class khác, hãy mặc định thêm `static`. Chỉ bỏ `static` khi bạn chỉ ra được chính xác field nào của outer instance mà nó cần đọc và đảm bảo nó không sống lâu hơn outer object.
:::

## 5. Trade-off và khi nào không dùng

**Khi nào KHÔNG nên lồng class:**

- **Class được dùng chung ở nhiều module/layer khác nhau:** Ví dụ `RefundRequest.Reason` mà cả controller lẫn `RefundService` cùng dùng thì hãy tách ra file riêng ở tầng domain thay vì giữ `AdminOrderController.RefundRequest.Reason`.
- **Lồng quá 2 tầng (`A.B.C.D`):** Làm tên kiểu dài, khó tìm file và tăng coupling nội bộ — hãy tổ chức thành một package riêng.

| Tiêu chí | Static nested | Inner | Local | Anonymous | Lambda |
|---|---|---|---|---|---|
| Giữ tham chiếu outer (`this$0`) | **Không** | Có (nếu dùng) | Có (nếu non-static) | Có (nếu dùng) | Chỉ khi dùng `this`/field |
| Dùng biến cục bộ | Không | Không | Effectively final | Effectively final | Effectively final |
| Field riêng / nhiều method | Có | Có | Có | Có | Không |
| Tạo được từ method `static` | Có | Cần outer instance | Có | Có | Có |
| Chọn khi | **Mặc định** (Builder, DTO, Node) | Phần gắn chặt outer, sống ngắn | Phụ trợ lặp trong 1 method | Callback có state / abstract class | Callback functional interface |

Cây quyết định nhanh khi cần class phụ trợ hoặc callback:

```text
Cần một class phụ trợ / callback?
├─ Dùng ở nhiều nơi hoặc lồng > 2 tầng      -> Tách ra file riêng
└─ Chỉ thuộc phạm vi một class
   ├─ DTO, Builder, Node, Enum              -> static nested (record/enum tự static)
   ├─ Là một phần của outer & sống ngắn     -> private inner class (vd: Iterator)
   └─ Callback cài đặt tại chỗ
      ├─ Functional interface, không state  -> Lambda
      └─ Có field riêng / abstract class    -> Anonymous hoặc static class có tên
Object giao cho singleton / cache / pool?   -> KHÔNG giữ outer + nhớ unregister
```

## 6. Checklist khi Review PR

Năm điểm soi nhanh khi PR có lớp lồng nhau, anonymous class hoặc lambda:

- **Class lồng bên trong class khác đã có `static` (hoặc là `record`/`enum`) chưa?** Đặc biệt cảnh giác với DTO request/response dùng cho Jackson hoặc Hibernate.
- **Có listener/callback/task đăng ký vào singleton, cache hay scheduler mà thiếu bước `unregister` hoặc giữ ngầm `this$0` không?** Nhớ kiểm tra cả lambda có đọc/ghi field của lớp ngoài.
- **Có mẹo `int[] count = {0}` hay `AtomicReference` lách `effectively final` trong Stream/lambda không?** Yêu cầu đổi sang `reduce`, `Collectors` hoặc `LongAdder`.
- **PR chuyển anonymous class sang lambda có chạm tới `this`, `toString()`, `equals()` không?** Đảm bảo không vô tình đổi đối tượng đích sang lớp bao quanh.
- **Có class lồng nhau đang bị import chéo từ package khác hoặc lồng sâu tới 3 tầng không?** Đề xuất tách ra file riêng cho sạch ranh giới.

## 7. Góc phỏng vấn

Phỏng vấn Java Core thường bắt đầu bằng phân loại 4 kiểu lớp lồng nhau rồi xoáy thẳng vào **memory leak qua `this$0`** và **effectively final**.

:::interview "Static nested class, inner class, local class và anonymous class khác nhau thế nào? Khi nào dùng loại nào?"
**Trả lời thực chiến:**
- **Static nested class** không gắn với object lớp ngoài (`new Outer.Nested()`), không đọc được field instance của outer; là lựa chọn **mặc định** cho Builder, `HashMap.Node`, DTO.
- **Inner class** (không `static`) gắn với một enclosing instance (`outer.new Inner()`), compiler thêm tham số `Outer` vào constructor và field ẩn `this$0` khi truy cập outer; chỉ dùng khi nó thật sự là một phần của outer object và sống ngắn (như `Iterator`).
- **Local class** khai báo trong method; **anonymous class** khai báo ngay trong `new X() { ... }`, cài được nhiều method hoặc abstract class, dùng khi cần trạng thái riêng; còn callback 1 method ưu tiên **lambda**.
- Lưu ý: `record`, `enum`, `interface` lồng nhau luôn ngầm định `static`; và từ Java 11 (**Nestmates**, JEP 181), outer và nested truy cập `private` của nhau trực tiếp không còn cần method cầu nối `access$000`.

**Follow-up hay gặp:**
- *"Vì sao `Builder` bắt buộc phải là static nested class?"* → Vì `Builder` cần được khởi tạo *trước* khi có bất kỳ instance nào của outer class (`ProductSearchQuery.builder()` là method `static`); nếu thiếu `static` thì không có `this` để truyền vào constructor ẩn của inner class.
- *"Một `record` khai báo lồng trong `@RestController` có giữ tham chiếu tới controller không?"* → Không. `record`, `enum` và `interface` lồng nhau luôn ngầm định `static`, nên không giữ `this$0` và Jackson khởi tạo trực tiếp được từ JSON.

**Bị trừ điểm:** Nói "static nested class chỉ được chứa method static" (sai hoàn toàn — nó có field và method instance bình thường), hoặc quên rủi ro Jackson không khởi tạo được non-static inner DTO.
:::

:::interview "Inner/anonymous class gây rò bộ nhớ thế nào? Vì sao biến dùng trong lambda phải `effectively final` và `this` khác anonymous class ra sao?"
**Trả lời thực chiến:**
- **Rò bộ nhớ:** Khi một inner/anonymous class (hoặc lambda đọc field của outer) được đăng ký vào thành phần sống lâu (singleton `EventBus`, cache, scheduler) mà không hủy đăng ký, chuỗi `GC root (static) -> EventBus -> Listener$1 -> this$0 -> RevenueReportJob -> 50 MB` khiến GC không bao giờ thu hồi được outer object. Phát hiện bằng heap dump + *"Path to GC Roots"* trong Eclipse MAT; sửa bằng `AutoCloseable` + `unregister` hoặc tách sang `static nested class`.
- **Effectively final:** Biến cục bộ nằm trên stack và biến mất khi method kết thúc, trong khi lambda có thể chạy sau đó ở thread khác. Compiler phải **chép giá trị** biến vào lambda; nếu cho gán lại sẽ có hai bản sao lệch nhau và gây race condition.
- **Khác biệt `this`:** Trong anonymous class, `this` là chính anonymous object; trong lambda, `this` là object của lớp bao quanh.

**Follow-up hay gặp:**
- *"Đổi anonymous listener sang lambda có tự hết rò bộ nhớ không? Làm sao kiểm tra chắc một inner class có giữ `this$0` không?"* → Không tự hết nếu lambda vẫn đọc/ghi field của outer (nó vẫn bắt `this` trong method instance sinh ra). Có thể kiểm tra chắc chắn bằng lệnh `javap -p Outer$Inner.class` để xem có field `this$0` (hay method lambda không phải `static`) hay không.
- *"Cộng dồn bằng `long[] sum = {0}` bên trong `parallelStream().forEach(...)` sai ở đâu?"* → Dù mảng `sum` là effectively final nên qua được compiler, nhiều thread cùng thực hiện `sum[0] += x` (không nguyên tử) gây race condition và mất kết quả; phải dùng `mapToLong(...).sum()`, `reduce` hoặc `LongAdder`.

**Bị trừ điểm:** Giải thích `effectively final` là "để compiler tối ưu tốc độ" mà không nhắc tới việc chép giá trị từ stack, hoặc cho rằng đổi sang lambda là tự hết memory leak.
:::

## Key takeaways

- Bốn loại lớp lồng nhau gồm static nested, inner, local và anonymous; chỉ static nested (cùng `record`, `enum`, `interface` lồng nhau) không giữ tham chiếu lớp ngoài.
- Inner/anonymous class hoặc lambda đọc field của outer sẽ giữ chặt outer qua `this$0`; giao chúng cho singleton/cache/scheduler mà không hủy đăng ký sẽ gây rò bộ nhớ.
- Mặc định luôn thêm `static` cho class lồng nhau (Builder, DTO cho Jackson); chỉ dùng inner class khi gắn chặt với outer và sống ngắn như `Iterator`.
- Biến cục bộ dùng trong lambda phải `effectively final` vì compiler chép giá trị từ stack; tuyệt đối không dùng mảng `long[]` để lách luật trong code song song.
- Trong anonymous class, `this` là chính nó; trong lambda, `this` là object lớp bao quanh — luôn kiểm tra kỹ trước khi refactor sang lambda.
