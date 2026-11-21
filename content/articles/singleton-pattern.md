---
id: art-singleton-pattern
slug: singleton-pattern
title: "Singleton pattern: một instance, thread-safe và khi nào để Spring lo"
summary: "Singleton giải quyết vấn đề gì, vì sao lazy init ngây thơ tạo ra hai instance, ba cách viết thread-safe (enum, holder, DCL), các cách Singleton bị phá, và vì sao trong Spring nên dùng bean thay cho Singleton tự viết."
topic: design-pattern
subtopic: "Creational"
level: basic
readTimeMin: 20
tags: [singleton, creational, thread-safe, holder-idiom, enum, dependency-injection]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-01, q-design-pattern-16]
relatedArticles: [design-patterns-introduction, factory-method-pattern, flyweight-pattern]
---

Singleton là pattern bị hỏi nhiều nhất ở phỏng vấn Junior và cũng bị dùng sai nhiều nhất trong code thật. Viết nó thì dễ, viết nó **đúng khi có nhiều thread** thì cần hiểu cách JVM khởi tạo class, còn biết **khi nào không nên tự viết nó** mới là điều người phỏng vấn muốn nghe. Bài này đi từ vấn đề, qua ba cách cài đặt an toàn, tới lý do ứng dụng Spring gần như không cần Singleton tự viết.

## 1. Tổng quan: Singleton là gì và tại sao cần

Mục này trả lời: vấn đề nào cần "chỉ một instance", và Singleton giải quyết nó ra sao.

### 1.1 Vấn đề cần giải quyết

Module vận chuyển của **ShopNow** có class `ShippingRateTable`: khi khởi tạo, nó đọc bảng giá vận chuyển 20.000 dòng từ file và giữ trong bộ nhớ. Năm chỗ trong code gọi `new ShippingRateTable()`, nên bảng bị đọc năm lần, tốn bộ nhớ gấp năm và làm chậm khởi động. Tệ hơn, một lần cập nhật giá chỉ được nạp lại ở một trong năm bản; hai request cùng lúc có thể tính ra hai mức phí khác nhau.

Thứ cần ở đây là: **đúng một** bảng giá, **mọi nơi** dùng chung bảng đó.

### 1.2 Singleton là gì

**Singleton** là pattern bảo đảm một class chỉ có **một instance** và cung cấp **một điểm truy cập chung** tới instance đó.

Hình dung con dấu của một công ty: cả công ty chỉ có một con dấu, ai cần đóng dấu đều phải tới cùng một chỗ, và không ai được tự khắc thêm con dấu thứ hai. Phép so sánh dừng ở chỗ: trong code, "tự khắc con dấu" có thể xảy ra vô tình (hai thread cùng tạo, hai class loader cùng nạp class), nên Singleton phải chặn cả những đường đó.

```text
 OrderService ----+
 CheckoutService -+--> ShippingRateTable.getInstance() --> [một instance duy nhất]
 PricingJob ------+
```

### 1.3 Dùng để làm gì

- Đối tượng **đắt để tạo** và **dùng chung được**: bảng tra cứu, cấu hình đã nạp, bộ cache.
- Đối tượng đại diện cho tài nguyên **chỉ có một** trong process: `Runtime.getRuntime()` của JDK.
- Điểm điều phối dùng chung: registry, bộ đếm metric trong một process.

### 1.4 Vì sao chọn Singleton (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| `new` ở mỗi nơi dùng | Đơn giản | Tạo trùng, tốn tài nguyên, dữ liệu lệch nhau | Object rẻ, không có trạng thái dùng chung |
| **Singleton tự viết** | Một instance, truy cập ở đâu cũng được | Trạng thái toàn cục, khó test, phụ thuộc bị giấu | Thư viện thuần Java, không có DI container |
| Bean singleton của Spring | Một instance, được inject, dễ thay khi test | Cần container | Hầu hết ứng dụng Spring |

**Khi nào không nên dùng Singleton tự viết:**

- Trong ứng dụng Spring: mọi `@Component` mặc định đã là singleton của container.
- Khi object giữ **trạng thái theo request** (khách hàng hiện tại, giỏ hàng): dùng chung giữa các thread là sai về bản chất.
- Khi "một instance" thực ra phải đúng trên **toàn hệ thống nhiều máy**: Singleton chỉ có tác dụng trong một JVM.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Design pattern là gì](design-patterns-introduction), [OOP trong Java](java-oop-fundamentals).

- **Mục 2**: thuật ngữ (lazy, eager, class initialization...).
- **Mục 3**: cấu trúc, vì sao bản lazy ngây thơ sai khi có nhiều thread, và JVM bảo đảm gì khi khởi tạo class (có sơ đồ động).
- **Mục 4**: ba cách viết thread-safe và cách làm trong Spring.
- **Mục 5–6**: các cách Singleton bị phá, bẫy trạng thái dùng chung, khi nào dùng gì.
- **Mục 7**: trả lời phỏng vấn.

Đọc xong, bạn viết được Singleton thread-safe, giải thích được vì sao nó đúng, và biết lúc nào nên để container lo.

## 2. Khái niệm nền và thuật ngữ

Các thuật ngữ dưới đây xuất hiện xuyên suốt bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Instance** | Một object cụ thể được tạo từ class | Bảng giá đang nằm trong bộ nhớ |
| **Eager initialization** | Tạo instance ngay khi class được khởi tạo | `static final INSTANCE = new ...` |
| **Lazy initialization** | Chỉ tạo khi có người dùng lần đầu | Tạo ở lần gọi `getInstance()` đầu tiên |
| **Thread-safe** | Chạy đúng khi nhiều thread gọi đồng thời | Hai request cùng lúc vẫn chỉ có một bảng |
| **Race condition** | Kết quả phụ thuộc thứ tự chạy của các thread | Hai thread cùng thấy `instance == null` |
| **Class initialization** | Bước JVM chạy khối `static` và gán field `static` của một class, đúng một lần | Gán `Holder.INSTANCE` |
| **Class loader** | Thành phần JVM nạp class; cùng một class nạp bởi hai class loader là hai class khác nhau | Plugin có class loader riêng |
| **Dependency injection (DI)** | Phụ thuộc được đưa vào từ ngoài, thường qua constructor | Spring inject `ShippingRateTable` |

**Mô hình tư duy:** Singleton gồm hai lời hứa: "chỉ một instance" và "ai cũng lấy được". Lời hứa thứ nhất là kỹ thuật (phải đúng khi có nhiều thread). Lời hứa thứ hai là thiết kế, và chính nó gây ra phần lớn tác hại (trạng thái toàn cục, phụ thuộc bị giấu).

## 3. Cơ chế hoạt động

Mục này mô tả cấu trúc của Singleton, rồi xem điều gì xảy ra khi nhiều thread cùng gọi nó.

### 3.1 Cấu trúc

```text
 +---------------------------------------+
 | ShippingRateTable                     |
 |---------------------------------------|
 | - static instance: ShippingRateTable  |  <- giữ instance duy nhất
 | - ShippingRateTable()   [private]     |  <- bên ngoài không gọi new được
 |---------------------------------------|
 | + static getInstance()                |  <- điểm truy cập chung
 | + feeFor(from, to, weight)            |
 +---------------------------------------+
```

1. Constructor `private`: code bên ngoài không tạo thêm được.
2. Field `static` giữ instance.
3. Method `static getInstance()` trả về instance đó, tạo nó nếu cần.

### 3.2 Lazy init ngây thơ và race condition

Cách lazy đơn giản nhất là `if (instance == null) instance = new ShippingRateTable();`. Với một thread, nó đúng. Với nhiều thread, phép kiểm tra và phép gán là **hai bước tách rời**, và một thread khác có thể chen vào giữa. Bấm Phát để xem:

```flow
title: Hai thread cùng tạo Singleton khi lazy init không đồng bộ
actors: Thread A, ShippingRateTable, Thread B
Thread A -> ShippingRateTable: getInstance() | Request thứ nhất cần bảng giá.
ShippingRateTable --> Thread A: instance == null? đúng | A thấy chưa có instance và chuẩn bị tạo.
Thread B -> ShippingRateTable: getInstance() | Request thứ hai tới trước khi A tạo xong.
ShippingRateTable --> Thread B: instance == null? đúng | B cũng thấy null vì A chưa gán xong.
Thread A -> ShippingRateTable: instance = new ShippingRateTable() | A đọc file 20.000 dòng rồi gán instance.
Thread B -> ShippingRateTable: instance = new ShippingRateTable() | B đọc file lần nữa và ghi đè instance của A.
note: Hai instance tồn tại; A và B giữ hai bảng giá khác nhau
```

Lỗi này hiếm khi lộ ra trong test (chỉ một thread) và xuất hiện ngẫu nhiên dưới tải. Đặt `synchronized` lên cả `getInstance()` thì sửa được, nhưng mọi lần gọi đều phải tranh khoá, kể cả hàng triệu lần sau khi instance đã có.

### 3.3 JVM bảo đảm gì khi khởi tạo class

Cách sửa tốt hơn dựa vào một bảo đảm có sẵn của JVM: **mỗi class chỉ được khởi tạo một lần**, và nếu nhiều thread cùng chạm vào một class chưa khởi tạo, JVM để một thread khởi tạo và bắt các thread khác **chờ** tới khi xong (đặc tả Java, mục 12.4.2). Nếu instance được gán trong bước khởi tạo class, bạn có thread-safe mà không phải viết khoá nào.

**Holder idiom** đặt instance vào một class lồng; class lồng chỉ được khởi tạo khi `getInstance()` chạm tới nó lần đầu, nên vừa lazy vừa an toàn:

```flow
title: Holder idiom: JVM khởi tạo class lồng đúng một lần
actors: Thread A, JVM, Holder, Thread B
Thread A -> JVM: getInstance() chạm Holder.INSTANCE | Lần đầu tiên có người dùng bảng giá.
JVM -> Holder: khởi tạo class Holder | JVM giữ khoá khởi tạo của class Holder.
Thread B -> JVM: getInstance() chạm Holder.INSTANCE | B tới khi Holder đang được khởi tạo.
note Thread B: chờ, không tự tạo instance
Holder --> JVM: INSTANCE = new ShippingRateTable() | Chỉ một lần đọc file.
JVM --> Thread A: trả về INSTANCE
JVM --> Thread B: trả về cùng INSTANCE | B nhận đúng object A đã tạo.
note: Các lần gọi sau chỉ đọc field, không còn khoá
```

### 3.4 Double-checked locking

Cách thứ ba là kiểm tra `null` hai lần, khoá ở giữa: lần một không khoá (nhanh), lần hai trong `synchronized` (an toàn). Cách này **chỉ đúng khi field được khai báo `volatile`**. Không có `volatile`, JVM được phép sắp xếp lại các lệnh, và một thread có thể thấy tham chiếu tới object **chưa chạy xong constructor**. Lý do chi tiết nằm ở bài [Java Memory Model](java-memory-model). Vì dài và dễ sai, DCL ít khi là lựa chọn đầu tiên.

### 3.5 "Duy nhất" trong phạm vi nào

Singleton đảm bảo một instance trong một phạm vi cụ thể, và phạm vi đó hẹp hơn nhiều người nghĩ:

| Phạm vi | Có thể có nhiều instance khi |
|---|---|
| Một class loader | Cùng class được nạp bởi hai class loader (Spring DevTools khởi động lại, webapp trong Tomcat, plugin): mỗi loader một field `static` riêng, tức hai instance |
| Một JVM | Luôn đúng trong một JVM, nếu chỉ một class loader |
| Một container Spring | Bean singleton là duy nhất **trong một context**; test tạo nhiều context, hoặc ứng dụng có context cha và con, thì có nhiều bean |
| Cả hệ thống | **Không bao giờ** tự đúng: 6 pod là 6 JVM, 6 instance |

Hệ quả thực tế: Singleton không phải công cụ để phối hợp giữa các instance của dịch vụ. Bộ đếm "số đơn hôm nay" trong một singleton chỉ đếm đơn của pod đó; khoá trong singleton chỉ chặn được thread của cùng pod. Trạng thái dùng chung giữa các pod phải nằm ở database, Redis hoặc dịch vụ phối hợp.

Hai cách phá vỡ tính duy nhất ngay trong một JVM, và cách chặn:

1. **Reflection**: `Constructor.setAccessible(true)` rồi `newInstance()` gọi được constructor `private`. Có thể ném exception trong constructor nếu instance đã tồn tại, nhưng không chặn được trường hợp reflection chạy **trước** lần khởi tạo bình thường. Riêng `enum` được JVM bảo vệ: tạo instance enum bằng reflection luôn ném `IllegalArgumentException: Cannot reflectively create enum objects`.
2. **Serialization**: đọc lại một object đã serialize tạo object **mới**. Class phải cài `readResolve()` trả về instance duy nhất; `enum` được JVM xử lý tự động.

Đây là lý do *Effective Java* khuyên dùng enum một phần tử khi thật sự cần Singleton viết tay (mục 4.3).

### 3.6 Vì sao Singleton toàn cục làm khó test

Vấn đề lớn nhất của Singleton không nằm ở thread-safety mà ở **phụ thuộc ẩn**. Một method gọi `ShippingRateTable.getInstance()` bên trong thân của nó:

1. **Chữ ký không cho biết phụ thuộc**: đọc constructor và tham số của `CheckoutService` không thấy nó cần bảng giá vận chuyển.
2. **Không thay được trong test**: test muốn dùng bảng giá giả phải sửa trạng thái `static`, ảnh hưởng mọi test khác chạy cùng JVM.
3. **Thứ tự test quyết định kết quả**: test A nạp bảng giá thật, test B giả định bảng rỗng; chạy riêng thì qua, chạy cùng bộ thì hỏng tuỳ thứ tự.
4. **Trạng thái sống suốt tiến trình**: Singleton có trạng thái thay đổi được là biến toàn cục mang tên khác.

Dependency injection giải quyết cả bốn: một instance vẫn là một instance (bean singleton), nhưng được **truyền vào** qua constructor, nên phụ thuộc hiện rõ và test truyền được bản giả (mục 4.5, 4.7).

## 4. Sử dụng trong thực tế

Mục này viết ba phiên bản đúng cho `ShippingRateTable`, rồi phiên bản nên dùng trong ứng dụng Spring.

### 4.1 Eager: đơn giản nhất

Khi việc tạo instance không quá đắt hoặc chắc chắn sẽ dùng tới, tạo ngay khi class được khởi tạo:

```java
public final class ShippingRateTable {
    private static final ShippingRateTable INSTANCE = new ShippingRateTable();

    private ShippingRateTable() { /* đọc file bảng giá */ }

    public static ShippingRateTable getInstance() { return INSTANCE; }
}
```

An toàn nhờ bảo đảm khởi tạo class ở mục 3.3. Nhược điểm: bảng giá được đọc ngay khi class bị chạm tới lần đầu, kể cả khi chỉ dùng một hằng số `static` khác của class.

### 4.2 Holder idiom: lazy, không khoá

```java
public final class ShippingRateTable {
    private ShippingRateTable() { /* đọc file bảng giá */ }

    private static final class Holder {               // chỉ khởi tạo khi getInstance() chạy
        static final ShippingRateTable INSTANCE = new ShippingRateTable();
    }

    public static ShippingRateTable getInstance() { return Holder.INSTANCE; }
}
```

Đây là luồng ở sơ đồ thứ hai: lần gọi đầu kích hoạt khởi tạo `Holder`, các lần sau chỉ là một lần đọc field.

### 4.3 Enum: ngắn nhất và chống được reflection, serialization

```java
public enum Currencies {
    INSTANCE;

    private final Set<String> supported = Set.of("VND", "USD");
    public boolean isSupported(String code) { return supported.contains(code); }
}
// Dùng: Currencies.INSTANCE.isSupported("VND")
```

JVM bảo đảm mỗi hằng `enum` có đúng một instance; reflection không gọi được constructor của `enum`, và deserialization trả về hằng có sẵn thay vì tạo mới. Sách *Effective Java* khuyên dùng cách này khi cần Singleton thuần Java. Hạn chế: không kế thừa được class khác, và khởi tạo theo kiểu eager.

### 4.4 Double-checked locking (biết để đọc code cũ)

```java
public final class ExchangeRates {
    private static volatile ExchangeRates instance;     // BẮT BUỘC volatile

    private ExchangeRates() { /* gọi API tỉ giá */ }

    public static ExchangeRates getInstance() {
        ExchangeRates local = instance;                  // đọc volatile một lần
        if (local == null) {
            synchronized (ExchangeRates.class) {
                local = instance;
                if (local == null) instance = local = new ExchangeRates();
            }
        }
        return local;
    }
}
```

Biến `local` giúp chỉ đọc field `volatile` một lần ở đường nhanh. Nếu bạn gặp DCL thiếu `volatile` trong code cũ, đó là lỗi cần sửa.

### 4.5 Trong ứng dụng Spring: dùng bean

Trong Spring, không viết ba phiên bản trên cho service. Đánh dấu class là bean, container tạo **một instance cho mỗi `ApplicationContext`** và inject vào nơi cần:

```java
@Component
public class ShippingRateTable {                      // scope mặc định: singleton
    public ShippingRateTable(RateFileLoader loader) { /* đọc file một lần */ }
    public long feeFor(String from, String to, int weightGram) { /* ... */ return 0; }
}

@Service
public class CheckoutService {
    private final ShippingRateTable rates;
    public CheckoutService(ShippingRateTable rates) { this.rates = rates; }   // phụ thuộc lộ rõ
}
```

Class là class thường: constructor `public`, không có `static`. Unit test tạo `new CheckoutService(fakeRates)` mà không phải "reset Singleton". So sánh đầy đủ giữa bean singleton và Singleton GoF nằm ở mục 7.

### 4.6 Nạp lại bảng giá mà không dừng dịch vụ

Bảng giá vận chuyển đổi mỗi tuần. Singleton nạp một lần lúc khởi động buộc phải khởi động lại ứng dụng. Với bean Spring, giữ bảng giá dưới dạng một **ảnh chụp bất biến** và thay cả ảnh chụp khi nạp lại:

```java
@Component
public class ShippingRates {
    private final RateSource source;
    private volatile RateTable current;                       // ảnh chụp bất biến, thay nguyên khối

    public ShippingRates(RateSource source) {
        this.source = source;
        this.current = source.load();                         // nạp lần đầu khi tạo bean
    }

    public long feeFor(String from, String to, int weightGram) {
        return current.feeFor(from, to, weightGram);          // đọc một tham chiếu, không khoá
    }

    @Scheduled(fixedDelay = 600_000)                          // kiểm tra mỗi 10 phút
    void reload() {
        RateTable fresh = source.load();
        if (fresh.version() != current.version()) {
            current = fresh;                                  // ghi volatile: mọi thread thấy bảng mới trọn vẹn
            log.info("Đã nạp bảng giá phiên bản {}", fresh.version());
        }
    }
}
```

Các điểm quyết định:

1. **`RateTable` bất biến** (record với `Map.copyOf` bên trong): thread đang tính phí thấy hoặc toàn bộ bảng cũ, hoặc toàn bộ bảng mới, không bao giờ nửa nọ nửa kia (bài Java Memory Model, mục công bố object).
2. **Nạp bảng mới ở ngoài** rồi mới thay tham chiếu: nạp lỗi thì bảng cũ vẫn phục vụ bình thường; nên bắt exception trong `reload()` và ghi metric.
3. **Mỗi pod tự nạp**, nên trong vài phút các pod có thể dùng hai phiên bản khác nhau (mục 3.5). Nếu điều này không chấp nhận được, ghi `version` vào đơn hàng để biết đơn tính theo bảng nào.

### 4.7 Gỡ Singleton cũ khỏi code đang chạy

Code cũ của ShopNow gọi `ShippingRateTable.getInstance()` ở 14 chỗ. Viết lại một lần là rủi ro; làm từng bước:

```java
// Bước 1: thêm constructor nhận phụ thuộc, constructor cũ dùng singleton làm mặc định
public class CheckoutService {
    private final ShippingRateTable rates;

    public CheckoutService() { this(ShippingRateTable.getInstance()); }   // giữ chỗ gọi cũ chạy được
    public CheckoutService(ShippingRateTable rates) { this.rates = rates; } // test và Spring dùng cái này

    public long shippingFee(Order o) { return rates.feeFor(o.from(), o.to(), o.weightGram()); }
}
```

1. **Bước 1** tạo một "đường nối" để test truyền bảng giá giả mà không đụng trạng thái `static`; mọi chỗ gọi cũ vẫn chạy.
2. **Bước 2**: đăng ký `ShippingRateTable` thành bean (`@Bean ShippingRateTable rates() { return ShippingRateTable.getInstance(); }`) và để Spring tạo `CheckoutService` qua constructor có tham số.
3. **Bước 3**: khi không còn ai gọi constructor không tham số và `getInstance()`, xoá chúng; `ShippingRateTable` trở thành class bình thường với constructor public, và Spring đảm bảo chỉ có một instance.

Mỗi bước là một thay đổi nhỏ, deploy được độc lập, có test đi kèm. Kiểm chứng sau bước 3: tìm trong mã nguồn không còn lời gọi `getInstance()`, và test của `CheckoutService` chạy song song (JUnit parallel) không còn ảnh hưởng lẫn nhau.

## 5. Bẫy thường gặp và sự cố

Mỗi bẫy dưới đây đều biên dịch được và chỉ lộ ra khi chạy thật.

### 5.1 Singleton giữ trạng thái theo request

- **Triệu chứng:** dữ liệu của khách này lẫn sang khách khác; chỉ xảy ra dưới tải.
- **Nguyên nhân:** field thay đổi theo request trong Singleton hoặc bean singleton, ví dụ `private Customer currentCustomer`. Mọi thread dùng chung một object nên ghi đè lên nhau.
- **Cách phát hiện:** tìm field không `final` trong class singleton; test tải nhiều request đồng thời.
- **Cách sửa:** singleton chỉ giữ phụ thuộc và dữ liệu bất biến; dữ liệu theo request truyền qua tham số.

### 5.2 Singleton che giấu phụ thuộc

- **Triệu chứng:** unit test của `CheckoutService` phải đọc file bảng giá thật; test chạy riêng thì qua, chạy cả bộ thì lỗi vì trạng thái còn lại từ test trước.
- **Nguyên nhân:** gọi `ShippingRateTable.getInstance()` bên trong method; phụ thuộc không hiện ở constructor và không thay được.
- **Cách sửa:** nhận phụ thuộc qua constructor; trong Spring dùng bean.

### 5.3 Singleton bị nhân đôi

- **Triệu chứng:** hai instance tồn tại dù code "đúng".
- **Nguyên nhân và cách chặn:**

| Cách phá | Cơ chế | Cách chặn |
|---|---|---|
| Reflection | `setAccessible(true)` rồi gọi constructor `private` | Dùng `enum`, hoặc constructor ném lỗi nếu đã có instance |
| Serialization | Deserialize tạo object mới | Dùng `enum`, hoặc cài `readResolve()` trả về instance có sẵn |
| Nhiều class loader | Mỗi class loader một bản class, mỗi bản một field `static` | Đặt class ở class loader cha dùng chung |
| Nhiều JVM | Mỗi pod một instance | Trạng thái chung đặt ở Redis hoặc database |

:::pitfall "Một instance" chỉ đúng trong một JVM
Service chạy 5 pod thì Singleton có 5 bản. Bộ đếm hạn mức gọi API đối tác, khoá chống trùng, cache cần nhất quán đều không thể dựa vào Singleton trong bộ nhớ; trạng thái đó phải nằm ở một kho dùng chung.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cách | Lazy | Thread-safe | Chống reflection/serialization | Độ dài |
|---|---|---|---|---|
| Lazy không đồng bộ | Có | **Không** | Không | Ngắn |
| `synchronized` cả method | Có | Có, nhưng khoá mọi lần gọi | Không | Ngắn |
| Eager | Không | Có | Không | Ngắn |
| Holder idiom | Có | Có, không khoá | Không | Ngắn |
| Double-checked locking | Có | Có (cần `volatile`) | Không | Dài, dễ sai |
| `enum` | Không | Có | **Có** | Ngắn nhất |
| Bean singleton (Spring) | Tuỳ cấu hình | Có (container tạo) | Không áp dụng | Không phải viết |

```text
Ứng dụng có Spring (hoặc DI container khác)?   -> bean, không tự viết
Thư viện thuần Java, cần một instance?
  - Không cần lazy                              -> enum
  - Cần lazy                                    -> holder idiom
Object giữ trạng thái theo request?            -> KHÔNG dùng Singleton
Trạng thái phải chung giữa nhiều máy?          -> Redis / database, không phải Singleton
```

## 7. Góc phỏng vấn

Câu Singleton có hai tầng: viết đúng, và biết khi nào không nên viết.

:::interview "Viết Singleton thread-safe. Cách nào tốt nhất?"
Chỉ ra lỗi của bản lazy không đồng bộ (hai thread cùng thấy `null`). Nêu ba cách đúng: `enum` (ngắn nhất, chống reflection và serialization), holder idiom (lazy, không khoá, dựa vào việc JVM khởi tạo class đúng một lần), double-checked locking với `volatile` (dài, dễ sai). Điểm cộng: trong Spring không tự viết mà dùng bean, singleton không giữ trạng thái theo request, và "một instance" chỉ trong một JVM. Bị trừ điểm: quên `volatile` trong DCL, hoặc không biết cái giá của `synchronized` cả method.
:::

:::interview "Bean singleton của Spring khác Singleton GoF thế nào?"
GoF: class tự bảo đảm một instance cho mỗi class loader, truy cập toàn cục qua `getInstance()`, constructor `private`. Spring: container bảo đảm một instance cho mỗi `ApplicationContext`; class là class thường, được inject qua constructor, test được bằng `new` với phụ thuộc giả. Cả hai đều dùng chung giữa các thread, nên không giữ trạng thái theo request. Bị trừ điểm: nói bean singleton là "một instance mỗi JVM".
:::

## Key takeaways

- Singleton bảo đảm một instance và một điểm truy cập; lời hứa thứ hai (truy cập toàn cục) gây ra phần lớn tác hại.
- Lazy init không đồng bộ tạo ra hai instance dưới tải; holder idiom và enum an toàn nhờ JVM khởi tạo class đúng một lần.
- Double-checked locking chỉ đúng khi field là volatile.
- Trong Spring, dùng bean singleton được inject thay cho Singleton tự viết.
- Singleton không giữ trạng thái theo request, và chỉ là một instance trong một JVM, không phải trong cả hệ thống.
