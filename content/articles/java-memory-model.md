---
id: art-java-memory-model
slug: java-memory-model
title: "Java Memory Model: happens-before, volatile, synchronized và Atomic"
summary: "Làm chủ Java Memory Model (JLS 17): vì sao code chạy đúng trên x86 lại vỡ trên ARM, quy tắc happens-before, volatile vs synchronized vs Atomic/LongAdder, vì sao DCL cần volatile, false sharing và kiểm chứng bằng jcstress."
topic: java
subtopic: "Concurrency/JMM"
level: advanced
readTimeMin: 26
tags: [jmm, happens-before, volatile, synchronized, atomic, cas, safe-publication]
updatedAt: 2026-12-12
relatedQuestions: [q-java-03, q-java-04]
relatedArticles: [java-collections-internals, java-concurrency-toolkit, java-thread-basics, java-lmax-disruptor]
---

Loại bug đa luồng khó chịu nhất trên production là đoạn code nhìn hoàn toàn hợp lý, qua sạch unit test trên laptop, nhưng thỉnh thoảng lại treo vòng lặp không dừng, bán vượt tồn kho hoặc ném `NullPointerException` trên một object vừa khởi tạo xong. Nguyên nhân nằm ở **Java Memory Model (JMM)** — hợp đồng quy định khi nào một thread chắc chắn nhìn thấy dữ liệu do thread khác ghi. Ở mức Senior, bạn không thể chỉ đoán bằng trực giác "ghi trước thì thấy trước", mà phải lập luận được tính đúng bằng **happens-before**, tách bạch rõ **visibility, ordering và atomicity**.

*(Đã quen sự khác nhau giữa `volatile` và `Atomic*`? Bạn có thể lướt nhanh Mục 1 rồi tập trung vào Mục 2–3 để xem sơ đồ happens-before, DCL reordering, VarHandle/false sharing và cách tái hiện bằng jcstress.)*

## 1. Tổng quan: bài toán và bản chất của Java Memory Model

### 1.1 Vấn đề thực tế

Trong đợt flash sale 1.000 chiếc điện thoại của **ShopNow** (chạy một instance giữ trạng thái trong RAM để giảm độ trễ), ba sự cố xảy ra cùng một đêm dù mọi bài test đơn vị đều xanh:

- Admin bấm đóng sale, đặt `boolean saleOpen = false`, nhưng worker đọc hàng đợi đơn **vẫn tiếp tục chạy thêm 20 phút** cho đến khi bị restart.
- Tồn kho `int remaining = 1000` trừ bằng `remaining--` từ 200 thread Tomcat; kết thúc sale hệ thống bán ra **1.037 đơn** (số liệu minh hoạ).
- Nạp lại nóng quy tắc giá qua `rules = new PricingRules(promos, vat)`; vài request đọc thấy `rules != null` nhưng danh sách `promotions` bên trong vẫn `null` và văng `NullPointerException`.

Cả ba lỗi đều bắt nguồn từ một giả định sai: nghĩ rằng bộ nhớ trong JVM là một biến dùng chung phẳng, hễ thread A ghi xong thì thread B lập tức đọc thấy đúng theo thứ tự dòng code.

### 1.2 JMM là gì và đứng ở đâu giữa code Java và phần cứng

**Java Memory Model** (đặc tả trong JLS Chương 17) là hợp đồng giữa lập trình viên và JVM, trả lời đúng hai câu hỏi: **(1) Khi nào** lần ghi của thread A chắc chắn hiện ra với thread B (**visibility**), và **(2) Compiler/JIT/CPU** được phép đảo thứ tự lệnh (**reordering**) tới mức nào?

```text
 Thread A (CPU 1)                       Thread B (CPU 2)
 +----------------+                     +----------------+
 | thanh ghi      |                     | thanh ghi      |
 | cache L1/L2    |                     | cache L1/L2    |
 | store buffer   |                     | store buffer   |
 +-------+--------+                     +--------+-------+
         |      bộ nhớ chính (RAM) + cache L3    |
         +---------------------------------------+
   + Compiler / JIT có thể hoist đọc ra ngoài vòng lặp và reorder lệnh
```

Mô hình tư duy cốt lõi để lập luận tính đúng của mọi đoạn code đa luồng: **đừng hỏi "thread B chạy sau thread A bao lâu?" — hãy hỏi "có chuỗi happens-before nối từ lần ghi ở A tới lần đọc ở B không?"** Nếu có chuỗi, B **chắc chắn** thấy dữ liệu A ghi trên mọi CPU; nếu không, B có thể thấy giá trị cũ, giá trị nửa vời hoặc không bao giờ thấy thay đổi dù đã qua hàng giờ.

Các tình huống thực tế đòi hỏi nắm chắc JMM: cờ bật/tắt giữa các thread, bộ đếm/tồn kho in-memory, nạp nóng cấu hình (safe publication), bảo vệ bất biến nhiều field, và đọc hiểu thư viện `java.util.concurrent`.

## 2. Kiến trúc và cơ chế hoạt động

### 2.1 Ba nguồn tối ưu làm hỏng trực giác và khác biệt x86 vs ARM

Khi bạn không đặt ràng buộc JMM, cả phần mềm lẫn phần cứng đều được phép tối ưu miễn là kết quả trên **một thread đơn lẻ** không đổi:

1. **JIT bỏ bớt lần đọc (hoisting):** với `while (saleOpen) { processNextOrder(); }`, nếu JIT thấy trong vòng lặp không có ai ghi `saleOpen`, nó có thể đưa lệnh đọc `saleOpen` ra ngoài thành `if (saleOpen) while (true) ...` — đó là nguyên nhân worker không bao giờ dừng ở Mục 1.1.
2. **Store buffer của CPU:** core ghi dữ liệu vào bộ đệm cục bộ trước khi đẩy xuống cache dùng chung. Ngay cả trên **x86**, hai thread chạy đồng thời `x = 1; r1 = y;` và `y = 1; r2 = x;` (khởi đầu `x = y = 0`) vẫn có thể cho ra **`r1 == 0, r2 == 0`** vì mỗi core đọc biến kia trước khi store buffer kịp đẩy ra.
3. **Đảo thứ tự lệnh (reordering):** `rules = new PricingRules(...)` gồm 3 bước: (a) cấp phát bộ nhớ, (b) chạy constructor, (c) gán tham chiếu vào `rules`. Nếu (c) bị đảo lên trước (b), thread khác thấy `rules != null` nhưng object chưa khởi tạo xong.

Mức độ reordering phần cứng cho phép khác hẳn nhau giữa kiến trúc CPU:

| Kiểu đảo thứ tự (phần cứng) | x86 | ARM (AWS Graviton, Apple Silicon) |
|---|---|---|
| Ghi rồi đọc (Store–Load, biến khác nhau) | Có | Có |
| Ghi rồi ghi (Store–Store) | Không | **Có** |
| Đọc rồi đọc / Đọc rồi ghi (Load–Load, Load–Store) | Không | **Có** |

*(Lưu ý: JIT được phép đảo cả 4 kiểu trên mọi kiến trúc nếu không vi phạm JMM. Do đó code có data race chạy yên ổn trên laptop x86 rất dễ nổ bug khi deploy lên server AWS Graviton.)*

### 2.2 Các quy tắc Happens-Before và khái niệm Data Race

**Happens-before (hb)** không phải là "xảy ra trước theo đồng hồ" — nó là quan hệ bảo đảm **visibility và ordering**: nếu A `hb` B thì mọi hiệu ứng ghi bộ nhớ của A chắc chắn thấy được ở B.

| # | Quy tắc happens-before | Nội dung |
|---|---|---|
| 1 | **Program order** | Trong cùng 1 thread, hành động trước `hb` hành động sau |
| 2 | **Monitor lock** | `unlock` một monitor `hb` mọi lần `lock` sau đó trên **cùng monitor** |
| 3 | **`volatile`** | Ghi biến `volatile` `hb` mọi lần đọc sau đó của **chính biến đó** |
| 4 | **Thread `start()`** | `t.start()` `hb` mọi hành động bên trong thread `t` |
| 5 | **Thread `join()`** | Mọi hành động trong `t` `hb` thời điểm `t.join()` trả về |
| 6 | **Bắc cầu (transitivity)** | Nếu `A hb B` và `B hb C` thì `A hb C` |

Bên cạnh 6 quy tắc trên còn có **bảo đảm đặc biệt cho field `final`** (khi constructor kết thúc mà không để rò rỉ `this` ra ngoài, mọi thread nhìn thấy object đều thấy đúng giá trị khởi tạo của các field `final`) và các hiệu ứng bộ nhớ có sẵn trong `java.util.concurrent`: `BlockingQueue.put` `hb` `take`, `Executor.submit` `hb` thân task, thân task `hb` `Future.get()`/`CompletableFuture.join()`, `CountDownLatch.countDown` `hb` `await()`, `Lock.unlock` `hb` `lock()`, `Semaphore.release` `hb` `acquire()`.

**Sức mạnh của tính bắc cầu (piggybacking):** nhờ quy tắc số 6, một biến `volatile` duy nhất có thể công bố an toàn cả những field **không `volatile`** đã ghi trước đó:

```flow
title: Quy tắc bắc cầu happens-before qua biến volatile (piggybacking)
actors: Thread A (Writer), Memory / Fence, Thread B (Reader)
Thread A (Writer) -> Thread A (Writer): (1) config.discount = 10 | Ghi vào biến thường (chưa chắc thấy từ B).
Thread A (Writer) -> Memory / Fence: (2) config.ready = true (volatile write) | Ngữ nghĩa Release: đẩy toàn bộ ghi trước đó ra trước cờ ready.
note Memory / Fence: (1) hb (2) theo Program order
Thread B (Reader) -> Memory / Fence: (3) đọc config.ready (volatile read) | Ngữ nghĩa Acquire: thấy giá trị true do A ghi -> (2) hb (3).
Thread B (Reader) -> Thread B (Reader): (4) đọc config.discount | (3) hb (4) theo Program order.
note: Bắc cầu => (1) hb (4): B CHẮC CHẮN thấy discount = 10 dù discount không phải volatile
```

**Data race** xảy ra khi đủ 3 điều kiện: hai thread truy cập cùng một biến, ít nhất một lần là ghi, và **không có quan hệ happens-before** giữa chúng. JMM cam kết một chương trình **không có data race** sẽ hành xử theo **sequential consistency** (như thể các lệnh của mọi thread xen kẽ trên một trục thời gian duy nhất). Ngược lại, có data race thì mọi trực giác đều vô hiệu — thậm chí theo JLS 17.7, đọc/ghi một biến `long` hoặc `double` 64-bit không `volatile` còn có thể bị xé thành hai nửa 32-bit (word tearing) trên một số nền tảng.

### 2.3 So sánh cơ chế: `volatile`, `synchronized`, `Atomic*` (CAS) và `LongAdder`

Ba công cụ đồng bộ phổ biến khác hẳn nhau trên ba trục **Visibility — Ordering — Atomicity**:

- **`volatile`:** JIT chèn rào chắn bộ nhớ (**memory barrier/fence**): ghi `volatile` mang ngữ nghĩa **Release** (mọi ghi trước đó phải hiện ra trước), đọc `volatile` mang ngữ nghĩa **Acquire** (mọi đọc/ghi sau đó không được đẩy lên trước), đồng thời cấm JIT cache giá trị trong thanh ghi và bảo đảm đọc/ghi 64-bit `long`/`double` nguyên tử. Trên x86, đọc `volatile` gần như miễn phí còn ghi tốn lệnh tiền tố `lock`; trên ARM dùng lệnh load-acquire/store-release riêng. **Giới hạn:** `volatile` **không** làm thao tác ghép như `count++` hay `if (remaining > 0) remaining--` thành nguyên tử.
- **`synchronized`:** bảo đảm **cả hai** — **loại trừ tương hỗ (mutual exclusion)** và **visibility** (quy tắc Monitor lock: `unlock` `hb` `lock` kế tiếp trên **cùng một object monitor**), kèm tính tái nhập (reentrant). Dùng khi cần giữ nhất quán một **bất biến gồm nhiều field** cùng lúc.
- **`Atomic*` (`AtomicInteger`, `AtomicReference`):** giữ giá trị `volatile` bên trong và cập nhật nguyên tử **một biến không khoá** qua lệnh CPU **CAS (`cmpxchg`)** trong vòng lặp: đọc giá trị hiện tại `v` → tính `next` → gọi `compareAndSet(v, next)` → nếu thread khác vừa sửa làm CAS thất bại thì thử lại.
  - **Khi tranh chấp cao:** hàng trăm thread đua CAS trên cùng một biến sẽ làm cache line nảy liên tục giữa các core. **`LongAdder`** (Java 8+) giải quyết bằng cách tách bộ đếm ra nhiều ô đệm riêng (`Cell`), mỗi thread cộng vào ô của mình và `sum()` cộng dồn khi đọc (nhanh hơn nhiều cho đếm metric, đổi lại `sum()` chỉ là giá trị xấp xỉ khi đang ghi).
  - **Vấn đề ABA:** CAS chỉ so giá trị — nếu giá trị đổi `A → B → A`, CAS vẫn tưởng chưa có gì thay đổi. Với bộ đếm số thì vô hại, nhưng với cấu trúc liên kết lock-free (như stack/queue) có thể làm hỏng cấu trúc; giải quyết bằng **`AtomicStampedReference`** gắn thêm số phiên bản (stamp).

### 2.4 `VarHandle` (Java 9+) và False Sharing ở tầng phần cứng

Khi đọc mã nguồn JDK (`Atomic*`, `ConcurrentHashMap`, Disruptor 4), bạn sẽ gặp **`VarHandle`** (Java 9+), cho phép chọn mức bảo đảm bộ nhớ theo **từng lần truy cập** thay vì cố định ở khai báo field: từ yếu tới mạnh là **Plain** (như biến thường) → **Opaque** (chống JIT giữ giá trị cũ, không đảm bảo thứ tự với biến khác) → **Acquire / Release** (công bố một chiều giữa producer và consumer) → **Volatile** (đầy đủ mạnh nhất).

Ở tầng CPU, dữ liệu không đồng bộ theo từng biến mà theo từng **cache line** (thường **64 byte** trên x86). **False sharing** xảy ra khi hai biến độc lập bị các thread trên hai core khác nhau ghi liên tục nhưng tình cờ nằm chung một cache line — mỗi lần core 1 ghi biến A, cả cache line bị vô hiệu trên core 2 khiến core 2 phải nạp lại dù nó chỉ đụng biến B. Ví dụ điển hình là mảng `long[] counters = new long[8]` (8 × 8 = 64 byte nằm gọn 1 cache line). `LongAdder` và `ConcurrentHashMap` né false sharing bằng `@jdk.internal.vm.annotation.Contended` (chèn padding); trong code ứng dụng, cách sạch nhất là tích luỹ vào biến cục bộ rồi mới ghi một lần vào mảng ở cuối vòng lặp.

### 2.5 Vì sao Double-Checked Locking (DCL) hỏng nếu thiếu `volatile`

Mẫu **Double-Checked Locking** kiểm tra `instance == null` bên ngoài `synchronized` để tránh khoá ở mọi lần đọc sau khi khởi tạo. Nếu thiếu `volatile`, reordering của bước cấp phát–constructor–gán tham chiếu tạo ra lỗi nghiêm trọng:

```flow
title: Double-Checked Locking thiếu volatile: đọc phải object khởi tạo dở
actors: Thread A, Heap (Config), instance ref, Thread B
Thread A -> Thread A: vào synchronized(Config.class), thấy instance == null
Thread A -> Heap (Config): (1) cấp phát bộ nhớ cho Config | Các field bên trong vẫn là 0 / null.
Thread A -> instance ref: (3) gán instance = địa chỉ vừa cấp | Reordering: bước gán tham chiếu bị đẩy lên TRƯỚC constructor!
Thread B -> instance ref: kiểm tra ngoài khoá: if (instance == null) | Thấy instance != null nên bỏ qua synchronized!
Thread B -x Heap (Config): đọc instance.vatRate -> NullPointerException | Dùng object chưa chạy xong constructor.
Thread A -> Heap (Config): (2) giờ mới chạy xong constructor điền field
note: Thêm volatile vào instance chặn bước (3) vượt lên trước (2) và tạo happens-before đầy đủ
```

## 3. Triển khai thực tế và kiểm thử

Mục này sửa lần lượt ba sự cố flash sale của ShopNow, kèm các mẫu safe publication chuẩn và cách dùng `jcstress` kiểm chứng reordering.

### 3.1 Cờ dừng (`volatile`), tồn kho không xuống âm (`AtomicInteger` CAS) và bất biến nhiều field (`synchronized`)

**Sửa lỗi 1 (cờ đóng sale):** chỉ một luồng admin ghi, nhiều worker đọc, giá trị mới không phụ thuộc giá trị cũ → `volatile boolean` (hoặc `AtomicBoolean`) là chuẩn xác:

```java
public final class FlashSaleGate {
    private volatile boolean saleOpen = true; // cấm JIT đưa lệnh đọc ra ngoài vòng lặp

    public void close() {
        saleOpen = false;
    }

    public void runWorker() {
        while (saleOpen) {
            processNextOrder(); // nếu hàm này blocking, cần kết hợp interrupt()
        }
    }
}
```

**Sửa lỗi 2 (bán vượt 1.000 suất):** `volatile int remaining` vẫn sai vì khe hở giữa `if (remaining > 0)` và `remaining--`. Dùng vòng CAS (hoặc gọn hơn là `getAndUpdate`):

```java
public final class FlashSaleStock {
    private final AtomicInteger remaining;

    public FlashSaleStock(int initial) {
        this.remaining = new AtomicInteger(initial);
    }

    public boolean tryReserve() {
        // Kiểm tra > 0 và trừ 1 trong cùng một thao tác CAS nguyên tử
        return remaining.getAndUpdate(v -> v > 0 ? v - 1 : v) > 0;
    }
}
```

*(Nhớ giới hạn: `AtomicInteger` chỉ đúng cho **một JVM**; hệ thống nhiều instance bắt buộc đẩy xuống DB với `UPDATE stock SET remaining = remaining - 1 WHERE sku = ? AND remaining > 0` hoặc Redis Lua script nguyên tử.)*

**Bảo vệ bất biến nhiều field (`sold` và `revenue` luôn khớp):** dùng hai biến `AtomicLong` riêng là **sai** vì thread đọc có thể chen giữa hai lần tăng. Bắt buộc khoá cùng một monitor cho **cả ghi lẫn đọc**:

```java
public final class SaleStats {
    private final Object lock = new Object(); // khoá riêng, final, không lộ ra ngoài
    private long sold;
    private long revenue;

    public void record(long price) {
        synchronized (lock) {
            sold++;
            revenue += price;
        }
    }

    public Snapshot snapshot() {
        synchronized (lock) { // bỏ synchronized ở đây sẽ đọc lệch và mất visibility
            return new Snapshot(sold, revenue);
        }
    }

    public record Snapshot(long sold, long revenue) {}
}
```

### 3.2 Safe publication: nạp nóng cấu hình, DCL đúng và các mẫu thay thế gọn hơn

**Sửa lỗi 3 (NPE khi reload quy tắc giá):** kết hợp **object bất biến (`record` + `List.copyOf`)** và **công bố qua `volatile`** (copy-on-write snapshot):

```java
public record PricingRules(List<Promotion> promotions, BigDecimal vatRate) {
    public PricingRules {
        promotions = List.copyOf(promotions); // bất biến sâu ở mức danh sách
    }
}

@Component
public class PricingRulesHolder {
    private volatile PricingRules current = new PricingRules(List.of(), BigDecimal.ZERO);

    public PricingRules current() {
        return current; // trong 1 request chỉ gọi 1 lần và giữ vào biến cục bộ
    }

    public void reload(List<Promotion> promos, BigDecimal vat) {
        current = new PricingRules(promos, vat); // ghi volatile: công bố an toàn
    }
}
```

*(Nếu bản mới tính dựa trên bản cũ — như thêm 1 khuyến mãi vào danh sách đang có — phải dùng `AtomicReference.updateAndGet` thay cho `volatile`.)*

Ngoài ra, bạn còn có thể truyền object mutable bình thường giữa các thread **mà không cần `volatile` hay `synchronized`** bằng cách giao quyền sở hữu qua `BlockingQueue`: thread A set hết các field rồi gọi `queue.put(order)`, thread B gọi `queue.take()` (nhờ happens-before của `BlockingQueue`, B thấy đủ mọi field miễn là A không đụng vào `order` sau `put`).

**Double-Checked Locking chuẩn và hai lựa chọn gọn hơn:**

```java
// 1. DCL chuẩn: BẮT BUỘC có volatile; biến local giúp chỉ đọc volatile 1 lần trên đường nóng
public final class TaxCalculatorDcl {
    private static volatile TaxCalculatorDcl instance;
    private TaxCalculatorDcl() {}

    public static TaxCalculatorDcl get() {
        TaxCalculatorDcl local = instance;
        if (local == null) {
            synchronized (TaxCalculatorDcl.class) {
                local = instance;
                if (local == null) {
                    instance = local = new TaxCalculatorDcl();
                }
            }
        }
        return local;
    }
}

// 2. Initialization-on-demand Holder (ưu tiên dùng: lazy, không tự khoá, dựa vào class init JVM)
public final class TaxCalculator {
    private TaxCalculator() {}
    private static final class Holder {
        static final TaxCalculator INSTANCE = new TaxCalculator();
    }
    public static TaxCalculator get() { return Holder.INSTANCE; }
}

// 3. Enum Singleton (ngắn nhất, an toàn cả với serialization)
public enum TaxCalculatorEnum { INSTANCE }
```

Trong dự án Spring Boot, container đã đảm bảo safe publication khi khởi tạo singleton bean, nên bạn hiếm khi cần tự viết DCL — nhưng nhớ rằng các field mutable *bên trong* bean vẫn phải tự đồng bộ.

### 3.3 Kiểm chứng reordering bằng `jcstress` và né false sharing

Để chứng minh thực nghiệm hiện tượng store buffer (`r1 == 0, r2 == 0` ngay trên x86), dùng công cụ **jcstress** của OpenJDK:

```java
@JCStressTest
@Outcome(id = "0, 0", expect = Expect.ACCEPTABLE_INTERESTING, desc = "Store buffer reordering")
@Outcome(id = {"0, 1", "1, 0", "1, 1"}, expect = Expect.ACCEPTABLE, desc = "Thứ tự bình thường")
@State
public class StoreBufferTest {
    int x;
    int y;

    @Actor
    public void thread1(II_Result r) {
        x = 1;
        r.r1 = y;
    }

    @Actor
    public void thread2(II_Result r) {
        y = 1;
        r.r2 = x;
    }
}
```

Chạy `StoreBufferTest` trên x86, bạn sẽ thấy kết quả `0, 0` xuất hiện thật. Đổi `x`, `y` thành `volatile` và đổi nhãn `0, 0` thành `Expect.FORBIDDEN` — bài test sẽ qua vì JMM cấm hoàn toàn kết quả này. (Chỉ cần viết jcstress cho cấu trúc đồng bộ tự chế, và nhớ chạy trên **cả ARM lẫn x86** nếu production dùng AWS Graviton.)

Còn khi tránh **false sharing** ở tác vụ đếm song song 8 vùng địa lý, đừng để 8 thread cùng tăng trực tiếp mảng `long[8]`:

```java
// TRƯỚC (chậm vì 8 phần tử long = 64 byte chung 1 cache line -> false sharing)
// for (Order o : partition(i)) countsByRegion[i]++;

// SAU: tích luỹ vào biến cục bộ, ghi vào mảng đúng 1 lần ở cuối
long localCount = 0;
for (Order o : partition(i)) {
    localCount++;
}
countsByRegion[i] = localCount;
```

## 4. Bẫy thường gặp và sự cố

### 4.1 Tin rằng `volatile` thay thế được khoá hoặc làm `count++` nguyên tử

- **Triệu chứng:** Bộ đếm luôn hụt dưới tải cao, hoặc tồn kho flash sale bị bán âm dù đã thêm `volatile`.
- **Nguyên nhân:** `volatile` chỉ cung cấp visibility và ordering; mọi thao tác đọc–sửa–ghi (`++`, `--`, `+=`, `if (x > 0) x--`) gồm nhiều bước nên thread khác vẫn chen vào giữa được.
- **Cách phát hiện:** Rà code hoặc bật SpotBugs/SonarQube bắt các phép `++`/`--` trên field `volatile`.
- **Cách sửa:** Đổi sang `AtomicInteger`/`LongAdder` (1 biến) hoặc `synchronized`/`ReentrantLock` (nhiều biến).

### 4.2 Đồng bộ lệch khoá hoặc bỏ `synchronized` ở hàm đọc

- **Triệu chứng:** Hàm ghi đã `synchronized` nhưng thread đọc vẫn thấy dữ liệu cũ hoặc hai field lệch nhau (như `sold` mới ghép `revenue` cũ).
- **Nguyên nhân:** Hàm đọc không khoá (mất luôn cả visibility lẫn tính nguyên tử của snapshot), hoặc một hàm là `synchronized` (khoá `this`) còn hàm kia là `static synchronized` (khoá `Class`).
- **Cách phát hiện:** Bật cảnh báo `IS2_INCONSISTENT_SYNC` của SpotBugs và gắn `@GuardedBy("lock")` kiểm tra bằng Error Prone.
- **Cách sửa:** Mọi đường đọc và ghi chạm vào cùng nhóm trạng thái phải khoá trên **cùng một** object `private final Object lock = new Object()`.

### 4.3 Làm rò rỉ `this` ngay bên trong constructor

- **Triệu chứng:** Một listener hoặc worker thread đọc field `final` của object mới tạo lại thấy `null` hoặc giá trị `0` mặc định.
- **Nguyên nhân:** Constructor đăng ký `this` vào `EventBus` hoặc khởi động thread dùng `this` (kể cả ẩn qua lambda) **trước khi** constructor kết thúc, phá vỡ bảo đảm freeze của field `final`.
- **Cách phát hiện:** Kiểm tra trong constructor có lệnh truyền `this`, đăng ký listener, hay gọi `thread.start()` không.
- **Cách sửa:** Dùng static factory method (tạo xong object mới đăng ký) hoặc đăng ký ở `@PostConstruct` với Spring bean.

### 4.4 Khoá trên object dùng chung hoặc field không `final` bị gán lại

- **Triệu chứng:** Hai tính năng không liên quan chặn đứng nhau; hoặc khoá `synchronized` hoàn toàn mất tác dụng.
- **Nguyên nhân:** Khoá trên chuỗi literal `synchronized ("LOCK")` (dùng chung trong String pool toàn JVM) hoặc `Integer.valueOf(1)` (cache -128..127); hoặc khoá trên field mutable rồi gán `lock = new Object()` khiến các thread khoá trên hai object khác nhau.
- **Cách phát hiện:** Review mọi biểu thức bên trong `synchronized (...)`; bật SpotBugs bắt `DL_SYNCHRONIZATION_ON_BOXED_PRIMITIVE` / `DL_SYNCHRONIZATION_ON_SHARED_CONSTANT`.
- **Cách sửa:** Luôn khai báo khoá riêng `private final Object lock = new Object()`.

:::pitfall "Chạy trên máy tôi vẫn đúng" khi chuyển từ x86 sang ARM (AWS Graviton)
Laptop x86 có mô hình bộ nhớ phần cứng mạnh hơn ARM rất nhiều (x86 không tự đảo Store–Store hay Load–Load), nên một bug data race có thể chạy êm suốt nhiều tháng trên máy dev hoặc server Intel nhưng lập tức nổ NPE hay sai dữ liệu khi chuyển sang AWS Graviton (ARM) hoặc sau khi JIT tối ưu C2 nóng lên. Chương trình có data race không có bất kỳ bảo đảm nào từ JMM.
:::

## 5. Trade-off, so sánh và khi nào không dùng

| Hình dạng trạng thái dùng chung | Công cụ nên chọn | Lý do cốt lõi |
|---|---|---|
| Cờ bật/tắt (1 writer, nhiều reader) | `volatile boolean` / `AtomicBoolean` | Chỉ cần visibility & ordering, rẻ nhất |
| Một bộ đếm, tranh chấp vừa phải | `AtomicInteger` / `AtomicLong` | CAS nguyên tử không khoá + visibility |
| Metric đếm tranh chấp cực cao, ít đọc | `LongAdder` | Phân tán nhiều ô đệm chống false sharing |
| Cấu hình đọc nhiều, ghi hiếm | Object bất biến (`record`) + `volatile` | Safe publication, đọc hoàn toàn không khoá |
| Bất biến gồm ≥ 2 field phải khớp nhau | `synchronized` / `ReentrantLock` | Cần mutual exclusion + visibility trọn khối |
| Cấu trúc dữ liệu chia sẻ | `ConcurrentHashMap`, `BlockingQueue` | Thư viện đã đóng gói chuẩn JMM |
| Trạng thái chia sẻ **nhiều instance** | PostgreSQL / Redis (atomic SQL / Lua) | JMM chỉ có hiệu lực bên trong **một JVM** |

**Khi nào KHÔNG cần tự lập luận tầng thấp JMM:**
- **Biến cục bộ hoặc dữ liệu thread-confined (request-scoped):** không chia sẻ giữa các thread nên hoàn toàn không có data race.
- **Trạng thái phải nhất quán trên nhiều pod Kubernetes:** đừng giữ tồn kho hay quota trong `AtomicInteger` trên từng pod; đẩy ngay xuống Database (transaction / conditional `UPDATE`) hoặc Redis (Lua script).
- **Có sẵn cấu trúc trong `java.util.concurrent`:** luôn ưu tiên `ConcurrentHashMap`, `BlockingQueue`, `CompletableFuture` thay vì tự viết lock-free bằng `VarHandle` hay CAS thủ công.

Cây quyết định nhanh khi gặp trạng thái dùng chung trong một JVM:

```text
Có nhiều thread cùng truy cập trạng thái này không?
├─ Không -> Biến thường (không cần đồng bộ)
└─ Có -> Có thể làm bất biến (record / copy-on-write)?
   ├─ Có -> Object bất biến + công bố qua volatile / final / container
   └─ Không -> Chỉ 1 biến độc lập?
      ├─ Có: 1 writer, không đọc-sửa-ghi -> volatile
      ├─ Có: đếm tranh chấp cao          -> LongAdder
      ├─ Có: cần check-then-act / CAS    -> Atomic*
      └─ Nhiều biến phải nhất quán chung -> synchronized / ReentrantLock
```

## 6. Vận hành production

Bug JMM gần như không thể debug bằng breakpoint trên IDE (dừng một thread sẽ thay đổi toàn bộ lịch xen kẽ và làm bug "biến mất"). Trên production cần kết hợp phòng ngừa tĩnh và quan sát hành vi runtime:

- **Phân tích tĩnh ngay trong CI:** bật **SpotBugs** (nhóm `MT_CORRECTNESS`: `IS2_INCONSISTENT_SYNC`, `VO_VOLATILE_INCREMENT`, `DC_DOUBLECHECK`) và **Error Prone** với annotation `@GuardedBy("lock")` để chặn data race từ lúc mở PR.
- **Chạy `jcstress` trên đúng kiến trúc CPU production:** nếu chạy AWS Graviton (ARM64), bắt buộc có job CI chạy `jcstress` trên runner ARM cho mọi class đồng bộ tự viết.
- **Chẩn đoán vòng lặp treo bằng Thread Dump:** nếu nhận cảnh báo một worker không phản hồi shutdown hoặc không nhận cờ đóng sale, chụp 3 thread dump cách nhau 5 giây (`jcmd <pid> Thread.print`). Nếu cùng một thread luôn ở trạng thái `RUNNABLE` ngay dòng `while (flag)` dù giá trị đã đổi trên admin API, khả năng rất cao `flag` thiếu `volatile` và bị JIT hoist ra ngoài vòng lặp.
- **Đối soát số liệu nghiệp vụ định kỳ:** với mọi bộ đếm in-memory (tồn kho flash sale, doanh thu tạm), luôn có job đối chiếu định kỳ với nguồn sự thật (database) và cảnh báo ngay khi xuất hiện sai lệch dù nhỏ.

## 7. Checklist khi Review PR

- **Mọi field mutable trong Spring `@Service` / `@Component` (singleton) đã trả lời được câu hỏi: "được bảo vệ bởi khoá nào, hay `Atomic*` / `volatile`?" chưa?**
- **Có phép `++`, `--`, `+=` hoặc `if (x > 0) x--` nào chạy trên biến `volatile` không?** Bắt buộc chuyển sang `Atomic*` hoặc khoá.
- **Cả hàm đọc lẫn hàm ghi trên trạng thái có khoá cùng một `private final Object` monitor không?** Không khoá trên `String` literal, boxed primitive, hay field có thể bị gán lại.
- **Constructor có truyền `this` ra ngoài (đăng ký listener, tạo thread) trước khi khởi tạo xong các field `final` không?**
- **Khi hot-reload cấu hình bằng `volatile`, object mới có thực sự bất biến (kể cả collection bên trong bằng `List.copyOf`/`Map.copyOf`) và nơi gọi có đọc `current()` 1 lần duy nhất cho mỗi request không?**

## 8. Góc phỏng vấn

:::interview "`volatile`, `synchronized` và `Atomic*` khác nhau thế nào? Khi nào chọn cái nào?"
Phân biệt rõ theo 3 tính chất **visibility**, **ordering** và **atomicity**:
- **`volatile`**: bảo đảm visibility và ordering (chống JIT hoist và reordering quanh biến), nhưng **không nguyên tử** cho thao tác ghép như `count++`. Phù hợp cho cờ trạng thái (1 writer) hoặc công bố object bất biến.
- **`Atomic*` (`AtomicInteger`, `AtomicReference`)**: dùng lệnh CPU **CAS** trên biến `volatile` nên nguyên tử + visibility cho **một biến** không cần khoá. Khi tranh chấp rất cao (đếm metric), đổi sang **`LongAdder`** (chia nhỏ ô đếm chống tranh chấp và false sharing).
- **`synchronized` / `ReentrantLock`**: bảo đảm **loại trừ tương hỗ + visibility** trên cùng monitor; bắt buộc dùng khi cần giữ nhất quán **nhiều biến cùng lúc** (như `sold` và `revenue` hay chuyển tiền hai ví).

**Follow-up hay gặp:**
- *"Vì sao `count++` trên biến `volatile` vẫn sai? Mô tả kịch bản xen kẽ."* → `count++` là 3 bước đọc–cộng–ghi: Thread A đọc `10`, Thread B cũng đọc `10` (thấy đúng giá trị mới nhất), cả hai cùng cộng thành `11` và cùng ghi `11` → mất 1 lần tăng.
- *"Vấn đề ABA trong CAS là gì và giải quyết thế nào?"* → CAS chỉ so giá trị hiện tại; nếu Thread 2 đổi `A → B → A` trong lúc Thread 1 tạm dừng, CAS của Thread 1 vẫn thấy `A` và thành công dù cấu trúc bên dưới (ví dụ lock-free stack) đã thay đổi. Xử lý bằng **`AtomicStampedReference`** so đồng thời cả tham chiếu lẫn số phiên bản (stamp).

**Bị trừ điểm:** gọi `volatile` là "`synchronized` phiên bản nhẹ"; dùng hai biến `AtomicLong` riêng cho hai field phụ thuộc nhau rồi tưởng cả nhóm nguyên tử; hoặc khoá trên `"LOCK"` / `Integer`.
:::

:::interview "Happens-before trong JMM là gì? Vì sao Double-Checked Locking bắt buộc phải có `volatile`?"
**Happens-before** là quan hệ của JMM (không phải thứ tự đồng hồ thực tế): nếu `A happens-before B` thì mọi ghi bộ nhớ của `A` **chắc chắn thấy được** ở `B`. Các quy tắc chính gồm: **program order**, **monitor lock** (`unlock` hb `lock` cùng monitor), **`volatile`** (write hb read), **`Thread.start`/`join`**, **bắc cầu**, cộng bảo đảm đặc biệt cho **field `final`** khi constructor không rò rỉ `this`.

**Vì sao DCL cần `volatile`:** `instance = new Config()` gồm 3 bước (1) cấp phát bộ nhớ, (2) chạy constructor, (3) gán tham chiếu. Thiếu `volatile`, bước (3) có thể bị reorder lên trước bước (2); thread khác chạy lần kiểm tra đầu **ngoài khối `synchronized`** thấy `instance != null` và dùng ngay một object **chưa khởi tạo xong** → NPE hoặc dữ liệu sai. `volatile` chặn reordering đó và thiết lập happens-before. Thực tế nên ưu tiên **Initialization-on-demand Holder**, **Enum singleton**, hoặc để Spring container quản lý.

**Follow-up hay gặp:**
- *"Data race là gì? JMM bảo đảm gì khi chương trình có data race?"* → Data race là hai thread truy cập cùng biến (ít nhất 1 ghi) mà không có quan hệ happens-before. Chương trình không có data race được đảm bảo sequential consistency; ngược lại có data race thì không còn bảo đảm visibility/ordering (thậm chí non-volatile `long`/`double` có thể bị word tearing).
- *"Safe publication có những cách nào?"* → 5 cách chuẩn: khởi tạo trong static initializer (Holder/enum), qua field `final` (không rò rỉ `this`), ghi vào field `volatile`, bảo vệ bởi `synchronized`/`Lock`, hoặc đưa qua cấu trúc concurrent (`BlockingQueue`, `ConcurrentHashMap`).

**Bị trừ điểm:** giải thích happens-before là "chạy trước theo thời gian thực"; quên vai trò visibility của `synchronized`; hoặc không nhắc đến bẫy rò rỉ `this` trong constructor làm hỏng bảo đảm `final`.
:::

## Key takeaways

- Không có quan hệ happens-before thì không có bảo đảm thread khác thấy dữ liệu, dù đã trôi qua bao lâu hay chạy đúng bao nhiêu lần trên x86.
- `volatile` đảm bảo visibility và ordering nhưng không làm `count++` hay check-then-act nguyên tử; dùng `Atomic*` / `LongAdder` cho bộ đếm đơn biến.
- Bất biến nhiều field bắt buộc dùng `synchronized` / `ReentrantLock` trên **cùng một** khoá `final` cho cả thao tác đọc lẫn ghi.
- Safe publication sạch nhất cho cấu hình đọc nhiều–ghi hiếm là object bất biến (`record` + `List.copyOf`) gán vào tham chiếu `volatile`.
- Double-Checked Locking bắt buộc cần `volatile` để chặn reordering bước gán tham chiếu trước constructor; thực tế ưu tiên Holder class, Enum hoặc Spring bean.
- Né false sharing bằng biến cục bộ / `LongAdder`, kiểm chứng cấu trúc đồng bộ tự viết bằng `jcstress` trên cả x86 và ARM, và đẩy trạng thái đa instance sang DB/Redis.
