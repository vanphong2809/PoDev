---
id: art-behavioral-patterns-basics
slug: behavioral-patterns-basics
title: "Behavioral pattern cơ bản: Strategy, Observer và Template Method"
summary: "Thay khối if-else chọn thuật toán bằng Strategy, tách các việc phụ sau khi đặt hàng bằng Observer, dùng lại khung xử lý bằng Template Method, và khi nào chọn kế thừa hay composition."
topic: design-pattern
subtopic: "Behavioral"
level: basic
readTimeMin: 16
tags: [behavioral, strategy, observer, template-method, open-closed]
updatedAt: 2026-11-12
relatedQuestions: [q-design-pattern-11, q-design-pattern-12, q-design-pattern-13]
relatedArticles: [design-patterns-introduction, creational-patterns-basics, behavioral-patterns-in-depth]
---

Phần lớn code nghiệp vụ "thối rữa" theo cùng một cách: một method ban đầu gọn gàng, rồi mỗi yêu cầu mới thêm một nhánh `if`, một lời gọi, một bản sao chép. Strategy, Observer và Template Method là ba pattern hành vi dùng nhiều nhất để chặn quá trình đó, và cũng là ba pattern bạn gặp hằng ngày trong Spring. Phỏng vấn hay hỏi "thay `if-else` bằng Strategy thế nào" và "Template Method khác Strategy ra sao"; câu trả lời tốt nói được **ai quyết định** và **cái giá** của mỗi cách.

## 1. Tổng quan: behavioral pattern là gì và tại sao cần

Mục này trả lời: ba pattern trong bài giải quyết những vấn đề nào của code nghiệp vụ, và khi nào nên dùng từng cái.

### 1.1 Vấn đề cần giải quyết

Method `placeOrder()` của **ShopNow** sau một năm có ba vấn đề:

- **Khối `if-else` giảm giá phình to.** Mỗi loại voucher (giảm theo phần trăm, giảm số tiền cố định, miễn phí vận chuyển, mua 2 tặng 1) là một nhánh mới. Đội marketing ra loại voucher mới mỗi tháng, mỗi lần là một lần sửa method trung tâm của luồng đặt hàng.
- **Đặt hàng gọi trực tiếp mọi việc phụ.** Sau khi lưu đơn, code gọi lần lượt: gửi email, cộng điểm thành viên, báo kho. Thêm gửi SMS phải sửa `OrderService`. Một hôm server email chậm 10 giây, cả API đặt hàng chậm theo.
- **Xuất báo cáo bị chép code.** Báo cáo đơn hàng dạng CSV và Excel có chung các bước (truy vấn, ghi tiêu đề, ghi từng dòng, đóng file), chỉ khác cách ghi. Hai class chép nhau 80%; sửa lỗi truy vấn ở một bên thì quên bên kia.

### 1.2 Behavioral pattern là gì

**Behavioral pattern** là nhóm pattern về **phân chia trách nhiệm** giữa các object và **cách chúng trao đổi** với nhau: ai quyết định thuật toán, ai được báo khi có chuyện xảy ra, ai giữ khung xử lý.

Ba phép so sánh đời thường cho ba pattern:

- **Strategy** giống chọn phương tiện đi làm: xe máy, xe buýt hay gọi xe. Điểm đến không đổi, bạn chọn cách đi theo hoàn cảnh hôm đó.
- **Observer** giống đăng ký nhận thông báo của một kênh video: kênh không cần biết ai đang theo dõi, cứ có video mới là mọi người đăng ký đều được báo.
- **Template Method** giống công thức làm bánh: các bước nhào bột, ủ, nướng cố định; mỗi loại bánh chỉ đổi phần nhân.

Các phép so sánh dừng ở chỗ: trong code, "phương tiện", "người theo dõi" và "phần nhân" đều là object có thể thêm mới mà không sửa phần còn lại.

### 1.3 Dùng để làm gì

- **Strategy**: chọn cách tính giảm giá, phí vận chuyển, cổng thanh toán, thuật toán xếp hạng sản phẩm.
- **Observer**: sau khi đặt hàng thì gửi thông báo, cộng điểm, ghi log kiểm toán; mỗi việc là một người nghe độc lập.
- **Template Method**: xuất báo cáo nhiều định dạng, quy trình import dữ liệu nhiều nguồn có chung các bước.
- Trong thư viện: `Comparator` là Strategy; `ApplicationEventPublisher` của Spring và các listener của Swing là Observer; `AbstractList` và `HttpServlet` (`service()` gọi `doGet()`/`doPost()`) là Template Method.

### 1.4 Vì sao chọn các pattern này (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| `if-else` / `switch` | Ngắn, đọc một chỗ là hiểu | Mỗi biến thể mới là sửa code cũ | 2–3 nhánh, ổn định |
| **Strategy** (composition) | Thêm biến thể bằng class mới, đổi được lúc chạy | Nhiều class nhỏ | Biến thể nhiều và còn tăng |
| **Template Method** (kế thừa) | Dùng lại khung xử lý, lớp con chỉ viết phần khác | Ràng buộc chặt với lớp cha | Các biến thể chung hẳn một quy trình |
| Gọi trực tiếp các việc phụ | Dễ theo dõi luồng | Nơi phát phải biết mọi nơi nhận | Ít việc phụ, ổn định |
| **Observer** | Nơi phát không biết nơi nhận | Luồng khó theo dõi, thứ tự và lỗi khó kiểm soát | Nhiều việc phụ độc lập, hay thêm bớt |

**Khi nào không nên dùng:**

- Chỉ hai nhánh và không có dấu hiệu tăng: một `if` rõ ràng hơn interface với hai class.
- Việc phụ **bắt buộc thành công cùng** việc chính (trừ tồn kho khi đặt hàng): đừng giấu nó sau Observer, hãy gọi trực tiếp để thấy rõ luồng và lỗi.
- Các biến thể không thật sự chung một quy trình: ép vào Template Method sẽ sinh ra lớp cha đầy method rỗng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Design pattern là gì](design-patterns-introduction).

- **Mục 2**: thuật ngữ (context, subject, listener, hook method...).
- **Mục 3**: cấu trúc và luồng chạy của từng pattern.
- **Mục 4**: sửa ba vấn đề của `placeOrder()`.
- **Mục 5–6**: bẫy hay gặp; chọn Strategy hay Template Method, Observer hay gọi trực tiếp.
- **Mục 7**: trả lời phỏng vấn.

Đọc xong, bạn thay được một khối `if-else` bằng Strategy, tách được việc phụ bằng Observer, và giải thích được Template Method khác Strategy ở đâu.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các vai trò xuất hiện trong ba pattern.

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Strategy** | Interface cho một họ thuật toán thay thế được cho nhau | `DiscountStrategy` |
| **Context** | Object dùng strategy, giữ tham chiếu tới interface | `OrderService` |
| **Subject / Publisher** | Object phát sự kiện, giữ danh sách người nghe | `OrderEvents` |
| **Observer / Listener** | Object đăng ký nhận sự kiện | `LoyaltyPointListener` |
| **Push model** | Subject gửi kèm dữ liệu cần thiết trong sự kiện | Gửi `OrderPlaced(orderId, total)` |
| **Pull model** | Subject chỉ báo "có thay đổi", observer tự hỏi lại dữ liệu | Listener gọi `orderRepo.findById()` |
| **Template method** | Method của lớp cha cố định thứ tự các bước | `export()` |
| **Abstract step** | Bước bắt buộc lớp con phải viết | `writeRow()` |
| **Hook method** | Bước tuỳ chọn, lớp cha có cài đặt mặc định (thường rỗng) | `writeFooter()` |
| **Open/Closed principle** | Mở để mở rộng, đóng để sửa đổi: thêm tính năng bằng code mới, không sửa code cũ | Thêm voucher bằng class mới |

**Mô hình tư duy:** Strategy và Template Method cùng trả lời "phần nào của thuật toán thay đổi"; Strategy cắm phần đó vào **bằng composition**, Template Method để lớp con viết phần đó **bằng kế thừa**. Observer trả lời câu hỏi khác: "ai cần biết khi chuyện này xảy ra".

## 3. Cơ chế hoạt động

Mục này mô tả cấu trúc và luồng gọi của từng pattern, trước khi sang code.

### 3.1 Strategy

```text
 +----------------+        +---------------------------+
 | OrderService   |<>----->| <<interface>>             |
 | (context)      |        | DiscountStrategy          |
 +----------------+        | apply(cart): long         |
                           +---------------------------+
                              ^          ^          ^
                    +---------+   +------+----+   +-+----------+
                    | Percent |   | Fixed     |   | FreeShip   |
                    +---------+   +-----------+   +------------+
```

1. Mỗi cách giảm giá là một class cài đặt `DiscountStrategy`.
2. Ai đó **bên ngoài** context chọn strategy: cấu hình, loại voucher của khách, hoặc Spring inject sẵn.
3. Context gọi `strategy.apply(cart)` mà không biết đó là cách giảm nào.
4. Thêm loại voucher mới = thêm một class; `OrderService` không đổi.

### 3.2 Observer

```flow
title: Observer: OrderService không biết ai đang nghe
actors: OrderService, OrderEvents, EmailListener, LoyaltyListener
OrderService -> OrderEvents: publish(OrderPlaced) | Đặt hàng xong, OrderService chỉ phát một sự kiện.
OrderEvents -> EmailListener: onOrderPlaced(e) | Subject gọi listener thứ nhất, cùng thread với OrderService.
EmailListener --> OrderEvents: xong | Listener này chậm bao lâu thì OrderService phải chờ bấy lâu.
OrderEvents -> LoyaltyListener: onOrderPlaced(e) | Sau đó mới tới listener thứ hai.
LoyaltyListener --> OrderEvents: xong
OrderEvents --> OrderService: publish() trả về | Mọi listener chạy xong thì OrderService mới chạy tiếp.
```

1. Mỗi listener **đăng ký** với subject khi khởi động (trong Spring: container tự đăng ký các bean listener).
2. Khi đặt hàng xong, `OrderService` gọi `publish(new OrderPlaced(...))`.
3. Subject duyệt danh sách và gọi từng listener. Ở dạng đơn giản nhất, việc này **đồng bộ, cùng thread**: listener chậm làm chậm người phát.
4. `OrderService` không biết có bao nhiêu listener; thêm SMS là thêm một listener.

### 3.3 Template Method

```text
 abstract OrderReportExporter
   final export(from, to):          <- template method, không override
     1. orders = loadOrders(from, to)   (chung)
     2. writeHeader()                   (abstract)
     3. for each order: writeRow(o)     (abstract)
     4. writeFooter()                   (hook, mặc định rỗng)
            ^                      ^
   CsvOrderExporter         ExcelOrderExporter
```

1. Lớp cha viết method `export()` cố định **thứ tự** các bước và đánh dấu `final` để lớp con không phá thứ tự.
2. Bước chung (truy vấn) viết ở lớp cha; bước khác nhau để `abstract`.
3. Lớp con chỉ cài đặt các bước được giao. Lớp cha gọi xuống lớp con, chứ không phải ngược lại; nguyên tắc này hay được gọi là **Hollywood principle**: "đừng gọi chúng tôi, chúng tôi sẽ gọi bạn".

## 4. Sử dụng trong thực tế

Mục này sửa lần lượt ba vấn đề của `placeOrder()`.

### 4.1 Strategy cho giảm giá

Đoạn code dưới đây khai báo interface và hai cài đặt. Để ý method `type()`: nó cho phép chọn strategy theo loại voucher mà không cần `if`.

```java
public interface DiscountStrategy {
    VoucherType type();
    long apply(Cart cart, Voucher voucher);
}

@Component
class PercentDiscount implements DiscountStrategy {
    public VoucherType type() { return VoucherType.PERCENT; }
    public long apply(Cart cart, Voucher v) {
        long amount = cart.total() * v.percent() / 100;
        return Math.min(amount, v.maxAmount());          // giảm tối đa theo voucher
    }
}

@Component
class FixedDiscount implements DiscountStrategy {
    public VoucherType type() { return VoucherType.FIXED; }
    public long apply(Cart cart, Voucher v) { return Math.min(v.amount(), cart.total()); }
}
```

Context nhận tất cả strategy từ Spring và tra theo loại voucher:

```java
@Service
public class DiscountService {
    private final Map<VoucherType, DiscountStrategy> strategies;

    public DiscountService(List<DiscountStrategy> all) {
        this.strategies = all.stream()
            .collect(Collectors.toUnmodifiableMap(DiscountStrategy::type, s -> s));
    }

    public long discountFor(Cart cart, Voucher voucher) {
        DiscountStrategy s = strategies.get(voucher.type());
        if (s == null) throw new UnsupportedVoucherException(voucher.type());
        return s.apply(cart, voucher);
    }
}
```

Loại voucher "mua 2 tặng 1" giờ chỉ là một class `@Component` mới. `toUnmodifiableMap` còn có lợi phụ: nếu hai strategy khai báo trùng `type()`, ứng dụng báo lỗi ngay khi khởi động thay vì chọn ngẫu nhiên. Với strategy chỉ có một method, Java cho phép viết bằng lambda; bài [Behavioral chuyên sâu](behavioral-patterns-in-depth) bàn về điều này.

### 4.2 Observer cho các việc sau khi đặt hàng

Phiên bản thuần Java dưới đây cho thấy bản chất của pattern. Để ý `OrderEvents` chỉ biết interface `OrderPlacedListener`.

```java
public record OrderPlaced(long orderId, long customerId, long total) {}

public interface OrderPlacedListener { void onOrderPlaced(OrderPlaced event); }

public class OrderEvents {
    private final List<OrderPlacedListener> listeners = new CopyOnWriteArrayList<>();

    public void subscribe(OrderPlacedListener l) { listeners.add(l); }
    public void unsubscribe(OrderPlacedListener l) { listeners.remove(l); }

    public void publish(OrderPlaced event) {
        for (OrderPlacedListener l : listeners) {
            try {
                l.onOrderPlaced(event);
            } catch (RuntimeException ex) {             // một listener lỗi không chặn các listener khác
                log.warn("Listener {} lỗi với đơn {}", l, event.orderId(), ex);
            }
        }
    }
}
```

`OrderPlaced` mang sẵn dữ liệu cần thiết (push model), nên listener cộng điểm không phải truy vấn lại đơn hàng. `CopyOnWriteArrayList` cho phép đăng ký thêm listener trong lúc đang phát sự kiện mà không gặp `ConcurrentModificationException`.

Trong Spring bạn không cần tự viết `OrderEvents`: dùng `ApplicationEventPublisher.publishEvent()` và đánh dấu method listener bằng `@EventListener`. Cách Spring phát sự kiện, chạy đồng bộ hay bất đồng bộ, được phân tích ở bài [Design pattern trong JDK và Spring](design-patterns-in-spring).

### 4.3 Template Method cho xuất báo cáo

Lớp cha giữ khung, lớp con chỉ viết phần định dạng. Để ý `export()` là `final`.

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

public class CsvOrderExporter extends OrderReportExporter {
    public CsvOrderExporter(OrderRepository orders) { super(orders); }
    protected void writeHeader(OutputStream out) throws IOException {
        out.write("id,customer,total\n".getBytes(StandardCharsets.UTF_8));
    }
    protected void writeRow(Order o, OutputStream out) throws IOException {
        out.write((o.id() + "," + o.customerId() + "," + o.total() + "\n").getBytes(StandardCharsets.UTF_8));
    }
}
```

Lỗi truy vấn giờ chỉ sửa một chỗ ở lớp cha. Định dạng Excel chỉ cần viết `writeHeader()`, `writeRow()` và nếu muốn thì override hook `writeFooter()` để ghi dòng tổng.

## 5. Bẫy thường gặp và sự cố

Ba pattern này dễ dùng "nửa vời", giữ nguyên vấn đề cũ dưới vỏ pattern.

### 5.1 Strategy nhưng vẫn chọn bằng `if-else`

- **Triệu chứng:** đã có interface `DiscountStrategy`, nhưng thêm voucher mới vẫn phải sửa một method `if (type == PERCENT) return new PercentDiscount() ...`.
- **Nguyên nhân:** chỉ tách thuật toán, chưa tách việc **chọn** thuật toán.
- **Cách phát hiện:** đếm số file phải sửa khi thêm một biến thể; lớn hơn một là chưa đạt.
- **Cách sửa:** để mỗi strategy tự khai báo key (`type()`), dựng `Map` một lần, hoặc để Spring inject.

### 5.2 Listener chậm hoặc lỗi kéo theo người phát

- **Triệu chứng:** API đặt hàng chậm hoặc lỗi 500 vì server email có vấn đề, dù đơn đã lưu.
- **Nguyên nhân:** Observer đơn giản chạy đồng bộ, cùng thread; exception của listener bay ngược lên người phát.
- **Cách phát hiện:** trace của request đặt hàng có span gửi email; log lỗi email đi kèm lỗi đặt hàng.
- **Cách sửa:** bắt lỗi từng listener như mục 4.2; với việc chậm, chạy bất đồng bộ; với việc không được mất (gửi sang hệ thống khác), dùng cơ chế bền vững như outbox thay vì sự kiện trong bộ nhớ.

### 5.3 Listener không bao giờ được huỷ đăng ký

- **Triệu chứng:** bộ nhớ tăng dần, cùng một sự kiện được xử lý nhiều lần.
- **Nguyên nhân:** object ngắn hạn đăng ký listener vào subject sống lâu nhưng không gọi `unsubscribe()`; subject giữ tham chiếu nên GC không thu hồi được (hay gọi là *lapsed listener*).
- **Cách phát hiện:** heap dump cho thấy danh sách listener rất dài.
- **Cách sửa:** gắn đăng ký với vòng đời object (huỷ khi đóng); trong Spring, để container quản lý listener là bean.

### 5.4 Lớp con phá thứ tự của Template Method

- **Triệu chứng:** một exporter bỏ qua bước truy vấn chung và tự viết lại, lỗi đã sửa ở lớp cha vẫn còn ở đó.
- **Nguyên nhân:** template method không `final`, lớp con override cả khung.
- **Cách sửa:** đánh dấu template method `final`; chỉ mở các bước được thiết kế để thay đổi.

:::pitfall Template Method nhiều tầng kế thừa
Khi lớp cha có quá nhiều hook và lớp con lại có lớp con, người đọc phải nhảy qua ba file để biết một bước làm gì. Nếu thấy cần tầng kế thừa thứ hai, đó là dấu hiệu nên chuyển phần thay đổi sang Strategy (composition).
:::

## 6. Trade-off, so sánh và khi nào không dùng

Strategy và Template Method giải cùng một bài toán bằng hai công cụ khác nhau; Observer là lựa chọn so với gọi trực tiếp.

| | Strategy | Template Method |
|---|---|---|
| Cơ chế | Composition: context giữ interface | Kế thừa: lớp con override bước |
| Phần thay đổi | Toàn bộ thuật toán | Một vài bước trong khung cố định |
| Đổi lúc chạy | Có (inject strategy khác) | Không (chọn lớp con lúc tạo) |
| Test | Test từng strategy độc lập | Phải tạo lớp con để test |
| Hợp khi | Các cách làm khác nhau hoàn toàn | Quy trình chung, khác ở vài bước |

```text
Có nhiều cách làm cùng một việc, sẽ còn thêm?
  - Cả thuật toán khác nhau                 -> Strategy
  - Chung quy trình, khác vài bước           -> Template Method (hoặc Strategy cho các bước)
  - Chỉ 2 nhánh, ổn định                     -> if/switch
Sau một sự kiện có nhiều việc phụ độc lập?
  - Việc phụ có thể chậm/lỗi mà không ảnh hưởng việc chính -> Observer
  - Việc phụ phải thành công cùng việc chính                -> gọi trực tiếp
  - Việc phụ ở service khác, không được mất                 -> outbox + message broker
```

Hướng chung của Java hiện đại và Spring là **ưu tiên Strategy (composition)**: `JdbcTemplate` nhận callback thay vì bắt bạn kế thừa, `Comparator` truyền vào thay vì override `compareTo()`.

## 7. Góc phỏng vấn

Câu hỏi về ba pattern này kiểm tra bạn biết vấn đề chúng giải quyết và cái giá đi kèm.

:::interview "Thay khối if-else chọn cách tính phí bằng Strategy thế nào?"
Tạo interface (`ShippingFeePolicy`), mỗi nhánh thành một class, context giữ tham chiếu interface. Quan trọng là tách cả việc chọn: mỗi strategy khai báo key, dựng `Map` một lần (Spring inject `List<T>`), xử lý key không tồn tại. Kết quả: thêm cách mới không sửa code cũ (Open/Closed), test từng cách độc lập. Điểm cộng: nói khi nào giữ `if` (2–3 nhánh ổn định) và rằng strategy một method có thể là lambda. Bị trừ điểm: vẫn chọn strategy bằng `if-else`.
:::

:::interview "Template Method khác Strategy thế nào? Observer có nhược điểm gì?"
Template Method dùng kế thừa: lớp cha cố định khung, lớp con viết vài bước; chọn lúc tạo object. Strategy dùng composition: thay cả thuật toán, đổi được lúc chạy, dễ test hơn. Observer tách người phát khỏi người nghe, nhưng ở dạng đơn giản chạy đồng bộ: listener chậm hoặc lỗi ảnh hưởng người phát, thứ tự khó kiểm soát, luồng khó theo dõi, quên huỷ đăng ký gây rò rỉ bộ nhớ. Bị trừ điểm: nói Observer "tự động bất đồng bộ".
:::

## Key takeaways

- Strategy cắm thuật toán vào bằng composition; tách cả việc chọn strategy (Map, Spring inject) mới thật sự bỏ được if-else.
- Template Method cố định khung bằng method final ở lớp cha; lớp con chỉ viết các bước được mở.
- Ưu tiên Strategy khi các cách làm khác nhau hoàn toàn hoặc cần đổi lúc chạy; Template Method khi chung một quy trình.
- Observer tách người phát khỏi người nghe nhưng mặc định đồng bộ: listener chậm hoặc lỗi ảnh hưởng người phát.
- Việc phụ bắt buộc thành công cùng việc chính thì gọi trực tiếp; đừng giấu sau sự kiện.
