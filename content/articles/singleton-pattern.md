---
id: art-singleton-pattern
slug: singleton-pattern
title: "Singleton pattern: một instance, thread-safe và khi nào để Spring lo"
summary: "Cách viết Singleton thread-safe trong Java (enum, holder idiom, DCL với volatile), cách Singleton bị phá bởi reflection/serialization/đa pod, và vì sao trong Spring Boot 3 nên dùng bean DI thay vì tự viết."
topic: design-pattern
subtopic: "Creational"
level: basic
readTimeMin: 21
tags: [singleton, creational, thread-safe, holder-idiom, enum, dependency-injection]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-01, q-design-pattern-16]
relatedArticles: [design-patterns-introduction, factory-method-pattern, flyweight-pattern]
---

Singleton là pattern bị hỏi nhiều nhất ở phỏng vấn Java nhưng cũng là pattern bị lạm dụng và viết sai nhiều nhất trong dự án thật. Viết một Singleton chạy đúng với 1 thread thì chỉ mất 5 dòng, nhưng viết nó **an toàn dưới tải đa luồng** đòi hỏi hiểu cơ chế khởi tạo class của JVM, còn biết **vì sao không nên tự viết nó trong Spring Boot** mới là điều giúp bạn ghi điểm Senior.

*(Đã thuộc cách cài `enum`, holder và DCL? Bạn có thể lướt nhanh Mục 1–2 rồi xuống thẳng Mục 3 để xem so sánh Spring bean singleton vs GoF Singleton, hot-reload bảng giá bất biến và cách dùng `ObjectProvider`.)*

## 1. Bài toán thực tế và bản chất của Singleton

### 1.1 Nỗi đau trong codebase thực tế

Trong module vận chuyển của **ShopNow**, class `ShippingRateTable` cần đọc bảng giá 20.000 dòng từ file vào bộ nhớ khi khởi tạo. Ban đầu, năm service khác nhau đều tự gọi `new ShippingRateTable()`: bảng giá bị đọc năm lần, tốn bộ nhớ gấp năm, và khi một service nạp lại giá mới thì bốn service còn lại vẫn tính theo bảng cũ.

Để sửa nhanh, một lập trình viên chuyển `ShippingRateTable` sang kiểu **lazy initialization** (chỉ khởi tạo ở lần dùng đầu tiên) nhưng quên đồng bộ đa luồng:

```java
// TRƯỚC KHI SỬA: Lazy Singleton ngây thơ, hỏng âm thầm dưới tải đa luồng
public final class ShippingRateTable {
    private static ShippingRateTable instance;

    private ShippingRateTable() {
        loadTwentyThousandRowsFromDisk(); // tốn ~400 ms và 40 MB heap
    }

    public static ShippingRateTable getInstance() {
        if (instance == null) {                // kiểm tra không đồng bộ!
            instance = new ShippingRateTable();
        }
        return instance;
    }
}
```

Đoạn code này vượt qua toàn bộ unit test đơn luồng. Nhưng ngay sáng đầu tiên chạy chiến dịch flash sale, hai request thanh toán đến cách nhau vài mili-giây cùng thấy `instance == null` và cùng nạp file. Tệ hơn, khi viết unit test cho `CheckoutService` (bên gọi `ShippingRateTable.getInstance()`), mọi ca test đều buộc phải đọc file bảng giá thật và làm bẩn trạng thái dùng chung của nhau.

### 1.2 Bản chất và mô hình tư duy

**Singleton** là pattern thuộc nhóm Creational mang theo đúng **hai lời hứa**:
1. Bảo đảm một class chỉ có **duy nhất một instance** trong phạm vi tồn tại của nó.
2. Cung cấp **một điểm truy cập toàn cục** tới instance đó.

Cấu trúc cổ điển của Singleton gồm ba phần bắt buộc: **constructor `private`** (chặn bên ngoài gọi `new`), một **field `static`** giữ instance duy nhất, và một **method `static getInstance()`** làm cửa truy cập chung:

```text
 +---------------------------------------+
 | ShippingRateTable                     |
 |---------------------------------------|
 | - static instance: ShippingRateTable  |  <- giữ instance duy nhất
 | - ShippingRateTable()   [private]     |  <- chặn new từ bên ngoài
 |---------------------------------------|
 | + static getInstance()                |  <- điểm truy cập toàn cục
 | + feeFor(from, to, weight)            |
 +---------------------------------------+
```

Trong JDK, `Runtime.getRuntime()` là ví dụ kinh điển cho tài nguyên vốn chỉ có đúng một trong mỗi tiến trình JVM.

**Mô hình tư duy quan trọng:** Lời hứa thứ nhất (*chỉ một instance*) là bài toán kỹ thuật về concurrency và vòng đời object. Lời hứa thứ hai (*điểm truy cập toàn cục*) lại là bài toán thiết kế — và chính nó sinh ra phần lớn rắc rối của Singleton: **trạng thái toàn cục (global state)** và **phụ thuộc ẩn** khiến code rất khó viết unit test.

## 2. Viết Singleton thread-safe đúng chuẩn trong Java thuần

Khi làm thư viện thuần Java không có DI container (như Spring), bạn phải giải quyết trọn vẹn bài toán **thread-safe** (chạy đúng khi nhiều thread gọi đồng thời) và chặn các đường phá vỡ tính duy nhất.

### 2.1 Vì sao lazy init ngây thơ tạo ra hai instance

Ở bản lỗi tại Mục 1.1, phép kiểm tra `instance == null` và phép gán `instance = new ...` là hai bước tách rời nhau, tạo ra **race condition** (kết quả phụ thuộc thứ tự chạy ngẫu nhiên của các thread):

```flow
title: Hai thread cùng tạo Singleton khi lazy init không đồng bộ
actors: Thread A, ShippingRateTable, Thread B
Thread A -> ShippingRateTable: getInstance() | Request thứ nhất cần bảng giá.
ShippingRateTable --> Thread A: instance == null (đúng) | A chuẩn bị khởi tạo.
Thread B -> ShippingRateTable: getInstance() | Request thứ hai tới trước khi A gán xong.
ShippingRateTable --> Thread B: instance == null (đúng) | B cũng thấy null.
Thread A -> ShippingRateTable: instance = new ShippingRateTable() | Đọc file 20.000 dòng lần 1.
Thread B -> ShippingRateTable: instance = new ShippingRateTable() | Đọc file lần 2 và ghi đè instance của A.
note: Hai instance tồn tại đồng thời; A và B giữ hai bảng giá khác nhau
```

Đặt `synchronized` lên cả method `getInstance()` sửa được race condition, nhưng buộc **mọi lần gọi về sau** — kể cả hàng triệu request sau khi instance đã khởi tạo xong — đều phải tranh khoá vô ích.

### 2.2 Ba cách viết thread-safe chuẩn: Enum, Holder idiom và DCL

Giải pháp tốt hơn tận dụng bảo đảm sẵn có trong đặc tả JVM (JLS §12.4.2): **class initialization** (bước JVM chạy khối `static` và gán field `static`) chỉ diễn ra **đúng một lần** cho mỗi class và được JVM đồng bộ sẵn.

Dựa trên cơ chế đó, **Initialization-on-demand Holder idiom** giấu instance vào một class lồng `static`. Class lồng chỉ được khởi tạo ở lần đầu tiên `getInstance()` chạm tới `Holder.INSTANCE`, nên vừa **lazy** vừa **không tốn khoá ở các lần đọc sau**:

```flow
title: Holder idiom: JVM khởi tạo class lồng đúng một lần
actors: Thread A, JVM, Holder, Thread B
Thread A -> JVM: getInstance() chạm Holder.INSTANCE | Lần gọi đầu tiên.
JVM -> Holder: khởi tạo class Holder | JVM tự giữ khoá khởi tạo class.
Thread B -> JVM: getInstance() chạm Holder.INSTANCE | B đến khi Holder đang khởi tạo.
note Thread B: chờ JVM khởi tạo xong, không tự tạo mới
Holder --> JVM: INSTANCE = new ShippingRateTable() | Chỉ đọc file đúng 1 lần.
JVM --> Thread A: trả về INSTANCE
JVM --> Thread B: trả về cùng INSTANCE | Nhận đúng object A đã khởi tạo.
note: Các lần gọi sau chỉ đọc field bình thường, không còn khoá
```

Dưới đây là ba cách viết chuẩn trong Java thuần (cộng thêm dạng **eager initialization** đơn giản nhất: `private static final INSTANCE = new ...` khi object nhẹ và chắc chắn sẽ dùng):

```java
// 1) ENUM SINGLETON (Effective Java khuyên dùng: ngắn nhất, chống reflection & serialization)
public enum Currencies {
    INSTANCE;

    private final Set<String> supported = Set.of("VND", "USD");

    public boolean isSupported(String code) {
        return supported.contains(code);
    }
}

// 2) HOLDER IDIOM (Lazy initialization, thread-safe, không cần synchronized)
public final class ShippingRateTable {
    private ShippingRateTable() {
        // đọc file bảng giá
    }

    private static final class Holder {
        static final ShippingRateTable INSTANCE = new ShippingRateTable();
    }

    public static ShippingRateTable getInstance() {
        return Holder.INSTANCE;
    }
}
```

Cách thứ ba là **Double-Checked Locking (DCL)** — chủ yếu cần biết để đọc và sửa legacy code hoặc khi cần truyền tham số lúc khởi tạo lười:

```java
// 3) DOUBLE-CHECKED LOCKING: BẮT BUỘC có từ khoá volatile
public final class ExchangeRates {
    private static volatile ExchangeRates instance;

    private ExchangeRates() {
        // tải tỉ giá ban đầu
    }

    public static ExchangeRates getInstance() {
        ExchangeRates local = instance; // đọc volatile đúng 1 lần trên đường nhanh
        if (local == null) {
            synchronized (ExchangeRates.class) {
                local = instance;
                if (local == null) {
                    instance = local = new ExchangeRates();
                }
            }
        }
        return local;
    }
}
```

Hai điểm kỹ thuật sống còn cần nhớ:
- **Tại sao DCL thiếu `volatile` là lỗi nghiêm trọng?** Không có `volatile`, JVM và CPU được phép sắp xếp lại lệnh (instruction reordering): tham chiếu `instance` có thể được gán *trước khi* constructor chạy xong. Thread khác kiểm tra `if (local == null)` thấy khác `null` và dùng ngay một object đang khởi tạo dở (xem chi tiết ở bài [Java Memory Model](java-memory-model)).
- **Vì sao `enum` an toàn nhất?** Ngoài việc thread-safe sẵn, `enum` miễn nhiễm với cả hai cách phá Singleton ngay trong cùng một JVM:
  1. **Reflection:** gọi `Constructor.setAccessible(true)` + `newInstance()` có thể gọi lén constructor `private` của class thường; nhưng với `enum`, JVM chặn cứng và ném `IllegalArgumentException: Cannot reflectively create enum objects`.
  2. **Serialization:** deserialize một class `Serializable` thông thường sẽ tạo ra object *mới* trừ khi bạn cài tay `private Object readResolve() { return getInstance(); }`; với `enum`, JVM tự bảo đảm trả về đúng hằng số đã có. Hạn chế duy nhất của `enum` là không thể `extends` class khác và khởi tạo theo kiểu eager.

### 2.3 Giới hạn phạm vi "duy nhất" của Singleton

Ngay cả khi viết chuẩn bằng `enum`, tính "một instance" chỉ đúng trong phạm vi rất cụ thể:

| Phạm vi | Khi nào vẫn xuất hiện nhiều instance? |
|---|---|
| **Một class loader** | Cùng class nạp bởi hai **class loader** khác nhau (2 webapp trên Tomcat, Spring DevTools restart, hệ thống plugin) tạo ra hai field `static` độc lập |
| **Một JVM** | Luôn duy nhất nếu chỉ có một class loader |
| **Một Spring `ApplicationContext`** | Bean `singleton` chỉ duy nhất trong 1 context; test tạo nhiều context hoặc kiến trúc parent/child context sẽ có nhiều bean |
| **Toàn hệ thống (cluster)** | **Không bao giờ** tự duy nhất: chạy 5 pod là 5 JVM và 5 instance tách biệt |

Mọi trạng thái cần duy nhất trên toàn hệ thống nhiều máy — như rate limiter gọi API đối tác, bộ đếm số đơn toàn sàn, hay khoá chống chạy trùng batch job (distributed lock có thời hạn lease) — đều phải đặt ở **Redis, database hoặc dịch vụ phối hợp**, tuyệt đối không đặt trong Singleton in-memory.

## 3. Trong Spring Boot 3: dùng Bean Singleton thay vì tự viết

Trong ứng dụng Spring Boot, tự viết Singleton với `getInstance()` gần như luôn là lựa chọn tệ. Hãy để Spring IoC container quản lý vòng đời bean.

### 3.1 Spring Bean Singleton vs GoF Singleton và bẫy Service Locator

Đánh dấu class bằng `@Component` hoặc `@Service`, Spring mặc định tạo đúng **một instance cho mỗi `ApplicationContext`** và truyền vào nơi cần qua **Dependency Injection (DI)** ở constructor:

| Tiêu chí | GoF Singleton tự viết | Spring Bean (`singleton` scope) |
|---|---|---|
| Ai bảo đảm tính duy nhất | Chính class (`private` constructor) | Spring container |
| Phạm vi duy nhất | Mỗi class loader | Mỗi `ApplicationContext` |
| Cách lấy sử dụng | Gọi toàn cục `X.getInstance()` | Inject tường minh qua constructor |
| Khả năng Unit Test | Khó mock, trạng thái rò rỉ giữa các test | `new CheckoutService(fakeRates)` cực gọn |
| Điểm giống nhau | Cả hai đều dùng chung giữa nhiều thread → **không giữ trạng thái theo request** |

Một biến thể cần tránh trong Spring là **Service Locator**: rải `applicationContext.getBean(ShippingRateTable.class)` khắp các method nghiệp vụ. Nó che giấu phụ thuộc y hệt `getInstance()`, đẩy lỗi thiếu bean sang lúc runtime và ép unit test phải dựng cả Spring context. Chỉ chấp nhận gọi `getBean()` ở tầng biên hạ tầng (ví dụ bridge với legacy code không được Spring quản lý).

**Tình huống hay bị hỏi ở Spring:** nếu một bean `singleton` cần tạo mới một bean scope `prototype` ở mỗi request thì làm sao? Đừng inject trực tiếp bean `prototype` vào constructor (vì Spring chỉ inject đúng 1 lần lúc khởi tạo singleton); hãy inject `ObjectProvider<T>` để lấy instance mới khi cần:

```java
@Service
public class InvoiceExportService {
    private final ObjectProvider<PdfReportBuilder> builderProvider;

    public InvoiceExportService(ObjectProvider<PdfReportBuilder> builderProvider) {
        this.builderProvider = builderProvider;
    }

    public byte[] export(Order order) {
        // Mỗi lần gọi getObject() trả về một instance prototype mới tinh
        PdfReportBuilder builder = builderProvider.getObject();
        return builder.render(order);
    }
}
```

### 3.2 Hot-reload dữ liệu bất biến và gỡ bỏ Singleton cũ kèm Unit Test

Quay lại bài toán ShopNow: bảng giá vận chuyển được cập nhật mỗi tuần. Thay vì Singleton nạp 1 lần rồi phải restart service, ta dùng một bean Spring giữ **ảnh chụp bất biến (immutable snapshot)** và thay nguyên khối qua tham chiếu `volatile`:

```java
public record RateTable(long version, Map<String, Long> fees) {
    public RateTable {
        fees = Map.copyOf(fees); // bất biến hoàn toàn sau khi công bố
    }

    public long feeFor(String routeKey) {
        return fees.getOrDefault(routeKey, 30_000L);
    }
}

@Component
public class ShippingRates {
    private final RateSource source;
    private volatile RateTable current; // thay nguyên khối, đọc không cần khoá

    public ShippingRates(RateSource source) {
        this.source = source;
        this.current = source.load();
    }

    public long feeFor(String routeKey) {
        return current.feeFor(routeKey);
    }

    @Scheduled(fixedDelay = 600_000)
    void reload() {
        try {
            RateTable fresh = source.load();
            if (fresh.version() != current.version()) {
                current = fresh; // ghi volatile: mọi thread thấy trọn vẹn bảng mới
            }
        } catch (RuntimeException ex) {
            log.warn("Nạp bảng giá thất bại, giữ nguyên bản version {}", current.version(), ex);
        }
    }
}
```

Vì `RateTable` là Java `record` bất biến (`Map.copyOf`), mọi thread đang tính phí sẽ thấy *hoặc* toàn bộ bảng cũ *hoặc* toàn bộ bảng mới — không bao giờ thấy trạng thái nửa chừng, và đường đọc hoàn toàn không cần khoá. Nếu nạp lỗi, service vẫn chạy ổn bằng bảng cũ.

Nếu codebase cũ của bạn đang gọi `ShippingRateTable.getInstance()` ở 14 nơi, đừng sửa một phát 14 file cùng lúc. Hãy tách làm 3 bước an toàn (mỗi bước deploy được độc lập):
1. Thêm constructor nhận `ShippingRates` cho `CheckoutService`, giữ lại constructor không tham số gọi tạm `ShippingRateTable.getInstance()` để mọi chỗ gọi cũ chưa gãy.
2. Đăng ký bean Spring và chuyển dần nơi gọi sang inject qua constructor.
3. Khi không còn chỗ nào gọi `getInstance()`, xoá method `static` và constructor tạm.

Phần thưởng thấy rõ ngay ở unit test — kiểm tra `ShippingRates` lẫn `CheckoutService` chạy song song thoải mái mà không cần khởi động Spring:

```java
class ShippingRatesTest {

    @Test
    void keepsPreviousTableWhenReloadFails() {
        RateSource source = mock(RateSource.class);
        when(source.load())
            .thenReturn(new RateTable(1, Map.of("HN-HCM", 35_000L)))
            .thenThrow(new IllegalStateException("S3 timeout"));

        ShippingRates rates = new ShippingRates(source);
        rates.reload(); // nạp lần 2 gặp lỗi

        assertThat(rates.feeFor("HN-HCM")).isEqualTo(35_000L);
    }
}
```

## 4. Bẫy thường gặp và over-engineering

Các lỗi dưới đây đều biên dịch trơn tru và thường chỉ nổ khi hệ thống gặp tải thật trên production.

### 4.1 Singleton giữ trạng thái mutable theo request

- **Triệu chứng:** Đơn hàng hoặc thông tin của khách A bất ngờ hiển thị sang màn hình của khách B khi traffic tăng cao.
- **Nguyên nhân:** Khai báo field mutable như `private Customer currentCustomer;` hay `private SimpleDateFormat formatter;` bên trong GoF Singleton hoặc `@Service` của Spring. Vì nhiều thread phục vụ nhiều request dùng chung đúng 1 instance, các thread ghi đè lên nhau.
- **Cách phát hiện:** Quét toàn bộ field không `final` trong `@Service`/`@Component` (có thể bật rule SonarQube/ArchUnit); chạy load test với nhiều request đồng thời.
- **Cách sửa:** Giữ bean singleton **stateless** (chỉ chứa dependency `final` và cấu hình/ảnh chụp bất biến); truyền dữ liệu theo request qua tham số method, hoặc dùng `DateTimeFormatter` bất biến thay `SimpleDateFormat`.

### 4.2 Che giấu phụ thuộc làm gãy khả năng kiểm thử

- **Triệu chứng:** Unit test chạy lẻ thì xanh, chạy cả suite thì đỏ tuỳ thứ tự; test một logic nhỏ vẫn buộc phải đọc file thật hoặc kết nối Redis thật.
- **Nguyên nhân:** Gọi `X.getInstance()` hoặc `applicationContext.getBean(...)` trực tiếp bên trong method, tạo phụ thuộc ẩn và giữ trạng thái tồn tại xuyên suốt vòng đời JVM.
- **Cách phát hiện:** Đọc chữ ký constructor của class không thấy dependency nào, nhưng thân method lại chạm vào bảng giá, đồng hồ hệ thống hay cấu hình toàn cục.
- **Cách sửa:** Đưa mọi phụ thuộc ra constructor (kể cả `Clock` để test thời gian), để Spring quản lý singleton và truyền fake/mock trực tiếp trong unit test.

### 4.3 Nhầm lẫn phạm vi "một instance" khi scale nhiều pod hoặc có nhiều class loader

- **Triệu chứng:** Đã viết Singleton chống trùng job hoặc đếm quota gọi API, nhưng khi scale lên 5 pod Kubernetes thì job chạy trùng 5 lần và quota vượt gấp 5.
- **Nguyên nhân:** Hiểu nhầm Singleton là duy nhất toàn hệ thống phân tán, hoặc không để ý hai ứng dụng web / plugin nạp cùng class bằng hai class loader riêng.
- **Cách phát hiện:** Rà soát các `Map`, `AtomicLong`, `Set` nằm trong `@Service` dùng cho rate limit, lock hay cache cần đồng bộ giữa các node.
- **Cách sửa:** Chuyển trạng thái dùng chung liên-node sang Redis (ví dụ distributed lock kèm TTL/lease, token bucket trên Redis) hoặc database; không dùng biến in-memory làm nguồn chân lý chung của cluster.

:::pitfall Một instance chỉ đúng trong một JVM (và một class loader)
Mỗi pod trên Kubernetes là một tiến trình JVM độc lập. Bộ đếm quota, khoá chống xử lý trùng đơn hay cache cần nhất quán giữa các request đi qua load balancer không bao giờ giải quyết được bằng Singleton trong bộ nhớ.
:::

## 5. Trade-off và khi nào không dùng

Dưới đây là bảng so sánh tổng hợp một lần duy nhất các cách cài đặt Singleton trong Java và Spring:

| Cách cài đặt | Lazy | Thread-safe | Chống reflection & serialization | Nhận xét thực chiến |
|---|---|---|---|---|
| Lazy không đồng bộ | Có | **Không** | Không | Lỗi race condition — tuyệt đối không dùng |
| `synchronized` cả method | Có | Có | Không | Chậm vì khoá mọi lần đọc về sau |
| Eager `static final` | Không | Có | Không | Đơn giản, dùng cho object nhẹ trong lib thuần Java |
| **Holder idiom** | Có | Có (không khoá) | Không | Tốt nhất khi cần lazy trong lib thuần Java |
| Double-checked locking | Có | Có (bắt buộc `volatile`) | Không | Dài, dễ viết sai — chủ yếu gặp trong code cũ |
| **`enum` singleton** | Không | Có | **Có** | An toàn nhất trong Java thuần (*Effective Java*) |
| **Spring bean `singleton`** | Tuỳ (`@Lazy`) | Có (container tạo) | Không áp dụng | Mặc định cho mọi ứng dụng Spring Boot |

**Khi nào KHÔNG dùng GoF Singleton tự viết:**
- Ứng dụng đang chạy trên Spring Boot, Micronaut, Quarkus hoặc bất kỳ DI container nào.
- Object giữ trạng thái thay đổi theo từng request hoặc từng người dùng.
- Bài toán đòi hỏi tính duy nhất trên toàn bộ cluster nhiều node.

Cây quyết định nhanh:

```text
Đang dùng Spring / DI container?        -> bean DI, không tự viết
Object giữ trạng thái theo request?     -> KHÔNG dùng Singleton
Cần duy nhất trên nhiều pod / cluster?  -> Redis / Database
Thư viện thuần Java không có DI?
  - Không cần lazy, không cần kế thừa   -> enum singleton
  - Cần lazy, không tốn khoá khi đọc    -> Holder idiom
```

## 6. Checklist khi Review PR

Trước khi approve một PR đụng tới Singleton hoặc Spring bean scope, rà nhanh 5 điểm sau:

- **Có ai tự viết `private static ... instance` + `getInstance()` trong project Spring Boot không?** Yêu cầu chuyển sang `@Component` / `@Bean` và constructor injection trừ khi có lý do hạ tầng đặc biệt.
- **Bean `@Service` / `@Component` có field không `final` nào không?** Kiểm tra kỹ: nếu là trạng thái theo request thì chặn ngay; nếu là cache/snapshot cần hot-reload thì phải là object bất biến gắn `volatile` hoặc dùng `ConcurrentHashMap`.
- **Có lời gọi `applicationContext.getBean(...)` trong code nghiệp vụ không?** Đó là anti-pattern Service Locator; thay bằng constructor injection hoặc `ObjectProvider<T>` (nếu cần bean `prototype`).
- **Nếu bắt buộc phải review DCL trong legacy code, field `instance` có `volatile` chưa?** Thiếu `volatile` là bug concurrency thực sự trên JVM.
- **Cache/counter/lock trong singleton có đang giả định hệ thống chỉ chạy 1 pod không?** Kiểm tra ngay kịch bản deploy từ 2 replica trở lên.

## 7. Góc phỏng vấn

Câu hỏi Singleton ở buổi phỏng vấn Java thường đi theo hai lớp: viết đúng thread-safe ở tầng JVM, và chứng minh bạn hiểu kiến trúc DI trong Spring.

:::interview "Viết Singleton thread-safe trong Java. Có những cách nào và cách nào tốt nhất?"
Trả lời đi từ bản lỗi tới ba cách chuẩn rồi chốt góc nhìn Spring:

1. **Chỉ ra bản sai:** `if (instance == null) instance = new ...` không đồng bộ sẽ bị race condition khi 2 thread cùng thấy `null`. Đặt `synchronized` lên cả method thì an toàn nhưng gây nghẽn khoá ở mọi lần đọc sau.
2. **Ba cách đúng chuẩn:**
   - **`enum` singleton** (*tốt nhất trong Java thuần*): JVM bảo đảm khởi tạo 1 lần thread-safe, miễn nhiễm với reflection và serialization; nhược điểm là eager và không `extends` được class khác.
   - **Holder idiom**: đặt `static final INSTANCE` trong class lồng `private static class Holder`; vừa lazy vừa không cần khoá nhờ bảo đảm class initialization của JVM.
   - **Double-Checked Locking (DCL)**: kiểm tra `null` hai lần, khoá ở giữa, và **bắt buộc dùng `volatile`** để chặn sắp xếp lại lệnh khiến thread khác thấy object khởi tạo dở.
3. **Chốt thực chiến:** Trong dự án Spring Boot, không tự viết Singleton mà dùng bean scope mặc định kết hợp constructor injection để lộ rõ phụ thuộc và dễ viết unit test.

**Follow-up hay gặp:**
- *"Reflection và serialization phá vỡ Singleton thế nào, `enum` chống bằng cách nào?"* → Reflection dùng `setAccessible(true)` gọi constructor `private`; serialization tạo object mới khi deserialize nếu class thiếu `readResolve()`. JVM đặc biệt cấm tạo `enum` bằng reflection (ném `IllegalArgumentException`) và deserialize `enum` bằng cách tra tên hằng có sẵn.
- *"Vì sao Singleton thường bị coi là anti-pattern?"* → Vì lời hứa "điểm truy cập toàn cục" tạo ra phụ thuộc ẩn và global mutable state, khiến unit test không thể thay thế phụ thuộc và dễ ảnh hưởng chéo giữa các test.

**Bị trừ điểm:** viết lazy init không đồng bộ; viết DCL nhưng quên `volatile`; hoặc không biết rằng Singleton giữ trạng thái mutable bên trong vẫn phải tự đồng bộ.
:::

:::interview "Bean singleton của Spring khác Singleton GoF thế nào? Vì sao DI tốt hơn Singleton và Service Locator?"
So sánh trực diện theo 4 trục rồi phân tích lợi ích của DI:

1. **Khác biệt cốt lõi:** GoF Singleton tự cưỡng chế 1 instance **mỗi class loader** bằng constructor `private` và truy cập toàn cục qua `getInstance()`. Spring bean `singleton` do **container** quản lý 1 instance **mỗi `ApplicationContext`**; bản thân class vẫn là class thường có constructor `public` (nếu thích vẫn `new` được ngoài container) và được inject qua constructor.
2. **Vì sao DI thắng Singleton và Service Locator:** Cả `X.getInstance()` lẫn `context.getBean(...)` (Service Locator) đều giấu phụ thuộc trong thân method, đẩy lỗi thiếu bean sang runtime và buộc test phải dựng môi trường phức tạp. Constructor injection làm mọi phụ thuộc lộ rõ ngay ở chữ ký, dễ đổi cài đặt bằng cấu hình và test nhanh bằng `new Service(fakeDep)`.

**Follow-up hay gặp:**
- *"Bean singleton của Spring có tự động thread-safe không?"* → **Không.** Spring chỉ đảm bảo tạo 1 instance cho context; khi hàng trăm HTTP request đồng thời gọi vào bean đó, nếu bean có field mutable không đồng bộ thì vẫn xảy ra race condition. Hãy giữ bean stateless hoặc chỉ giữ dữ liệu bất biến.
- *"Làm sao inject một bean `prototype` vào trong bean `singleton`?"* → Không inject trực tiếp vào constructor (sẽ bị ghim chết đúng 1 instance); hãy inject `ObjectProvider<T>` (hoặc `@Lookup`) rồi gọi `getObject()` mỗi khi cần instance mới.

**Bị trừ điểm:** nói bean singleton của Spring là "một instance mỗi JVM", hoặc khuyên dùng `ApplicationContext.getBean()` rải rác trong tầng service.
:::

## Key takeaways

- Singleton gồm hai lời hứa: chỉ một instance (bài toán kỹ thuật) và điểm truy cập toàn cục (nguồn gốc của phụ thuộc ẩn và khó test).
- Lazy init không đồng bộ gây race condition dưới tải; trong Java thuần, ưu tiên enum (chống reflection/serialization) hoặc Holder idiom (lazy, không khoá).
- Double-checked locking bắt buộc phải khai báo field là volatile để tránh thread khác nhìn thấy object chưa khởi tạo xong.
- Trong Spring Boot, dùng bean singleton + constructor injection thay GoF Singleton hay Service Locator; cần prototype bên trong thì dùng ObjectProvider.
- Cả GoF Singleton lẫn Spring bean singleton đều dùng chung giữa các thread (không giữ trạng thái theo request) và không duy nhất trên nhiều pod.
