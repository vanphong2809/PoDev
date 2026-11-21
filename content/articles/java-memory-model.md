---
id: art-java-memory-model
slug: java-memory-model
title: "Java Memory Model: happens-before, volatile, synchronized và Atomic"
summary: "Vì sao thread này không thấy thay đổi của thread kia, happens-before là gì, khi nào dùng volatile, synchronized hay Atomic, và vì sao double-checked locking cần volatile."
topic: java
subtopic: "Concurrency/JMM"
level: advanced
readTimeMin: 30
tags: [jmm, happens-before, volatile, synchronized, atomic, cas, safe-publication]
updatedAt: 2026-11-12
relatedQuestions: [q-java-03, q-java-04]
relatedArticles: [java-collections-internals, java-concurrency-toolkit, java-thread-basics]
---

Bug đa luồng khó nhất không phải là deadlock, mà là code **trông đúng**, chạy đúng trên máy bạn, rồi thỉnh thoảng sai trên production: một vòng lặp không bao giờ dừng, một bộ đếm thiếu vài phần trăm, một object được dùng khi chưa khởi tạo xong. Nguyên nhân nằm ở **Java Memory Model** (JMM): bộ quy tắc quyết định khi nào một thread chắc chắn thấy được dữ liệu do thread khác ghi. Senior cần giải thích được các quy tắc này bằng ví dụ, không chỉ thuộc từ khoá.

## 1. Tổng quan: Java Memory Model là gì và tại sao cần

Mục này cho thấy vì sao "ghi rồi thì thread khác phải thấy" là một giả định sai, và JMM giải quyết điều đó thế nào.

### 1.1 Vấn đề cần giải quyết

Đợt flash sale của **ShopNow** bán 1.000 chiếc điện thoại giá sốc. Service flash sale chạy một instance, giữ trạng thái trong bộ nhớ để phản hồi nhanh. Ba lỗi xuất hiện trong đêm mở bán:

- Admin bấm "đóng sale" lúc 0h30. Field `boolean saleOpen` được đặt thành `false`, nhưng một worker xử lý hàng đợi đơn **vẫn tiếp tục nhận đơn** thêm 20 phút, cho tới khi được khởi động lại.
- Bộ đếm `int remaining = 1000` giảm bằng `remaining--` từ 200 thread. Sale kết thúc với **1.037 đơn thành công** cho 1.000 chiếc.
- Quy tắc giá được nạp lại nóng (hot reload) bằng cách gán `rules = new PricingRules(...)`. Một vài request đọc thấy `rules` khác `null` nhưng danh sách khuyến mãi bên trong lại `null`, ném `NullPointerException`.

Không dòng code nào sai cú pháp. Cả ba đều qua test đơn vị. Chúng sai vì **không có bảo đảm nào** rằng thread khác thấy được những gì một thread đã ghi, theo đúng thứ tự đã ghi.

### 1.2 Java Memory Model là gì

**Java Memory Model** là phần của đặc tả ngôn ngữ Java (JLS chương 17) định nghĩa **khi nào một lần ghi vào bộ nhớ của thread này chắc chắn được thread khác nhìn thấy**, và những lần sắp xếp lại thứ tự (reordering) nào được phép. Nó là một **hợp đồng** giữa lập trình viên và JVM: nếu code của bạn tạo đủ các quan hệ mà JMM yêu cầu, JVM bảo đảm kết quả đúng trên mọi CPU; nếu không, JVM được phép tối ưu theo cách làm thread khác thấy dữ liệu cũ hoặc dở dang.

Hình dung một văn phòng nhiều người, mỗi người có cuốn sổ tay riêng và một tấm bảng chung trên tường. Mỗi người ghi chép vào sổ tay cho nhanh, thỉnh thoảng mới chép lên bảng chung, và có thể chép không theo đúng thứ tự đã ghi. Người khác nhìn bảng có thể thấy thông tin cũ. JMM là quy tắc "khi nào bắt buộc phải chép lên bảng và đọc lại từ bảng". Phép so sánh dừng ở chỗ: ngoài phần cứng (cache CPU), chính **compiler và JIT** cũng có thể đổi thứ tự hoặc bỏ bớt lần đọc.

```text
 Thread A (CPU 1)                       Thread B (CPU 2)
 +----------------+                     +----------------+
 | thanh ghi      |                     | thanh ghi      |
 | cache L1/L2    |                     | cache L1/L2    |
 | store buffer   |                     |                |
 +-------+--------+                     +--------+-------+
         |      bộ nhớ chính (RAM) + cache L3    |
         +---------------------------------------+
   + JIT có thể sắp xếp lại lệnh, giữ giá trị trong thanh ghi
```

### 1.3 Dùng để làm gì

Hiểu JMM giúp bạn viết đúng và review đúng các đoạn code:

- **Cờ dừng / bật tắt** giữa các thread (đóng sale, dừng worker, shutdown).
- **Bộ đếm và sinh số** dùng chung (tồn kho trong bộ nhớ, số request, id tăng dần).
- **Công bố (publish) object** cho nhiều thread đọc: cấu hình nạp lại nóng, cache, singleton.
- **Bảo vệ bất biến gồm nhiều biến** (số dư hai ví khi chuyển tiền).
- **Hiểu thư viện**: vì sao `ConcurrentHashMap`, `AtomicLong`, `CompletableFuture` an toàn.

### 1.4 Vì sao cần (và khi nào không cần tự lo)

| Công cụ | Bảo đảm | Không bảo đảm | Hợp khi |
|---|---|---|---|
| Không làm gì | Không gì cả giữa các thread | Visibility, thứ tự, nguyên tử | Dữ liệu chỉ một thread dùng |
| `volatile` | Visibility và thứ tự | Nguyên tử cho thao tác ghép (`x++`) | Cờ, công bố object bất biến |
| `Atomic*` (CAS) | Nguyên tử cho một biến | Nhất quán giữa nhiều biến | Bộ đếm, cập nhật một tham chiếu |
| `synchronized` / `Lock` | Loại trừ tương hỗ + visibility | Hiệu năng khi tranh chấp cao | Bất biến nhiều biến |
| Object bất biến (`final`) | An toàn khi công bố đúng cách | Thay đổi sau khi tạo | Cấu hình, value object |

**Khi nào không cần tự lo JMM:**

- Dữ liệu nằm trong bean request-scope hoặc biến cục bộ: chỉ một thread chạm vào.
- Trạng thái chung nằm trong **database** hoặc **Redis** với transaction/lệnh nguyên tử: đồng bộ do hệ thống đó đảm nhận. Service chạy nhiều instance thì đằng nào cũng phải đưa trạng thái ra ngoài.
- Dùng cấu trúc của `java.util.concurrent` đúng cách: thư viện đã tạo sẵn các quan hệ cần thiết.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Thread cơ bản](java-thread-basics) và [Concurrency toolkit](java-concurrency-toolkit).

- **Mục 2**: thuật ngữ (visibility, data race, happens-before, CAS...).
- **Mục 3**: vì sao reordering xảy ra, các quy tắc happens-before, `volatile`/`synchronized`/CAS hoạt động ra sao.
- **Mục 4**: sửa ba lỗi flash sale của ShopNow, viết DCL và singleton đúng.
- **Mục 5–6**: bẫy kinh điển và bảng chọn công cụ.
- **Mục 7–8**: kiểm thử code đa luồng và cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được vì sao mỗi lỗi ở mục 1.1 xảy ra, chọn đúng giữa `volatile`, `Atomic` và `synchronized`, và lập luận được tính đúng của một đoạn code đa luồng bằng happens-before.

## 2. Khái niệm nền và thuật ngữ

Các thuật ngữ dưới đây có nghĩa rất chính xác trong JMM; dùng lẫn lộn là nguồn gốc của nhiều câu trả lời phỏng vấn sai.

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Visibility** | Thread khác có thấy giá trị mới ghi hay không | Worker thấy `saleOpen = false` |
| **Atomicity** | Thao tác diễn ra trọn vẹn, không thread nào thấy trạng thái giữa chừng | `remaining--` gồm đọc, trừ, ghi: **không** nguyên tử |
| **Ordering** | Thứ tự các lần ghi mà thread khác quan sát được | Thấy `rules` mới trước khi thấy nội dung của nó |
| **Reordering** | Compiler, JIT hoặc CPU đổi thứ tự lệnh miễn kết quả trong **một** thread không đổi | Gán tham chiếu trước khi chạy xong constructor |
| **Data race** | Hai thread truy cập cùng biến, ít nhất một ghi, không có happens-before giữa chúng | `remaining--` từ 200 thread |
| **Happens-before** | Quan hệ JMM: nếu A happens-before B thì mọi hiệu ứng của A thấy được ở B | Ghi `volatile` happens-before lần đọc sau đó |
| **Memory barrier (fence)** | Lệnh ngăn reordering qua một điểm và đẩy/làm mới dữ liệu | JIT chèn khi gặp `volatile` |
| **CAS** | Compare-And-Swap: ghi giá trị mới chỉ khi giá trị hiện tại đúng như kỳ vọng, nguyên tử ở mức CPU | `AtomicInteger.compareAndSet` |
| **Safe publication** | Công bố object sao cho thread khác thấy nó đã khởi tạo đầy đủ | Gán vào field `volatile` |
| **Monitor** | Khoá gắn với mỗi object, dùng bởi `synchronized` | `synchronized (wallet)` |

**Mô hình tư duy:** đừng hỏi "thread B chạy sau thread A chưa". Hãy hỏi "**có chuỗi happens-before nào** từ lần ghi ở A tới lần đọc ở B không". Có chuỗi đó thì B chắc chắn thấy. Không có thì B **có thể** thấy giá trị cũ, giá trị mới, hoặc trạng thái nửa vời, bất kể thời gian thực trôi qua bao lâu.

## 3. Cơ chế hoạt động

Mục này giải thích nguồn gốc của vấn đề (reordering và cache), các quy tắc JMM đưa ra, và mỗi công cụ thực hiện quy tắc đó thế nào.

### 3.1 Vì sao thread không thấy dữ liệu của nhau

Ba tầng tối ưu đều có quyền làm "sai" nếu không có ràng buộc:

1. **Compiler và JIT**: có thể đưa lần đọc một biến ra ngoài vòng lặp nếu thấy trong vòng lặp không ai ghi vào nó. Vòng lặp của worker:

   ```text
   while (saleOpen) { processNextOrder(); }
   ```

   có thể được JIT biến thành "đọc `saleOpen` một lần; nếu `true` thì lặp mãi". Đây là lỗi 20 phút ở mục 1.1: worker không bao giờ đọc lại biến.
2. **CPU**: ghi vào store buffer và cache riêng của core trước khi tới bộ nhớ chung; có CPU (ARM) cho phép nhiều kiểu đổi thứ tự hơn x86. Code chạy đúng trên laptop x86 có thể sai trên server ARM (AWS Graviton, Apple Silicon).
3. **Đổi thứ tự lệnh**: `rules = new PricingRules(list)` gồm ba bước: cấp bộ nhớ, chạy constructor, gán tham chiếu vào `rules`. Không có ràng buộc, bước gán có thể được thread khác **thấy trước** bước constructor. Đó là lỗi `NullPointerException` ở mục 1.1.

Mọi tối ưu này **hợp lệ** vì trong phạm vi một thread, kết quả không đổi. JMM chỉ cấm chúng khi bạn đánh dấu điểm đồng bộ.

Ví dụ kinh điển cho thấy ngay cả x86, kiến trúc "ngoan" nhất, cũng đổi thứ tự. Hai biến `x = 0`, `y = 0`, hai thread chạy đồng thời:

```text
 Thread 1          Thread 2
 x = 1;            y = 1;
 r1 = y;           r2 = x;
```

Theo trực giác, ít nhất một thread phải thấy giá trị 1 của thread kia, nên `r1 == 0 && r2 == 0` là không thể. Thực tế kết quả đó **xảy ra** trên x86: mỗi core đặt lần ghi của mình vào **store buffer** riêng và đọc biến kia từ cache trước khi lần ghi kịp hiện ra cho core khác. Với code trong một thread, store buffer vô hình (core luôn thấy lần ghi của chính nó); với hai thread, thứ tự "ghi rồi đọc" bị đảo. Mục 4.7 dùng công cụ jcstress để tái hiện chính kết quả này.

Bảng tóm tắt kiểu đổi thứ tự mà phần cứng cho phép (rút gọn):

| Kiểu đổi thứ tự | x86 | ARM (Graviton, Apple Silicon) |
|---|---|---|
| Ghi rồi đọc (biến khác nhau) | Có | Có |
| Ghi rồi ghi | Không | Có |
| Đọc rồi đọc, đọc rồi ghi | Không | Có |

JIT có thể đổi thứ tự **mọi** kiểu trên cả hai kiến trúc. Vì vậy chương trình Java chỉ đúng khi đúng theo JMM, không phải "đúng trên máy tôi".

### 3.2 Các quy tắc happens-before

JMM định nghĩa một số quy tắc tạo ra quan hệ happens-before. Các quy tắc hay dùng:

1. **Program order**: trong một thread, mỗi hành động happens-before hành động đứng sau nó trong code.
2. **Monitor lock**: `unlock` một monitor happens-before mọi `lock` **sau đó trên cùng monitor**.
3. **Volatile**: ghi một biến `volatile` happens-before mọi lần đọc **sau đó của cùng biến**.
4. **Thread start**: `t.start()` happens-before mọi hành động trong thread `t`.
5. **Thread join**: mọi hành động trong `t` happens-before `t.join()` trả về.
6. **Final field**: khi constructor kết thúc, giá trị các field `final` được mọi thread thấy đúng, **với điều kiện** `this` không rò rỉ ra ngoài trong constructor.
7. **Bắc cầu**: A hb B và B hb C thì A hb C.

Quy tắc bắc cầu là thứ làm `volatile` mạnh hơn bạn nghĩ:

```text
 Thread A                               Thread B
 config.discount = 10;    (1)
 config.ready = true;     (2) ghi volatile
                                        if (config.ready)     (3) đọc volatile thấy true
                                            use(config.discount) (4)

 (1) hb (2)  : program order
 (2) hb (3)  : quy tắc volatile
 (3) hb (4)  : program order
 => (1) hb (4): B chắc chắn thấy discount = 10, dù discount không volatile
```

Happens-before **không** có nghĩa "chạy trước theo đồng hồ". Nó là bảo đảm về những gì **nhìn thấy được**. Hai hành động có thể xảy ra theo thứ tự thời gian A rồi B mà vẫn không có happens-before, và khi đó B không được bảo đảm thấy A.

**Data race và bảo đảm lớn nhất của JMM.** Hai lần truy cập cùng một biến từ hai thread, ít nhất một lần là ghi, và không có quan hệ happens-before giữa chúng, tạo thành một **data race**. JMM cam kết: chương trình **không có data race** (*correctly synchronized*) chạy như thể mọi thao tác của mọi thread được xếp xen kẽ thành một thứ tự duy nhất (sequential consistency). Nói cách khác, chỉ cần loại bỏ data race bằng các quy tắc trên, bạn được phép suy luận về chương trình bằng trực giác "thread này chạy rồi thread kia chạy". Chương trình có data race thì có thể thấy giá trị cũ, thấy object dở dang, thấy các lần ghi theo thứ tự khác nhau ở các thread khác nhau; JMM chỉ cam kết không có giá trị "từ hư không".

**Thư viện `java.util.concurrent` cũng tạo happens-before.** Tài liệu của từng class ghi rõ bảo đảm này (mục "Memory consistency effects"); những bảo đảm hay dùng:

| Hành động ở thread A | happens-before | Hành động ở thread B |
|---|---|---|
| Đưa object vào `BlockingQueue`, `ConcurrentHashMap` | | Lấy chính object đó ra |
| Nộp task cho `Executor` | | Task bắt đầu chạy |
| Code trong task (`Future`, `CompletableFuture`) | | `get()`/`join()` trả kết quả |
| `countDown()` của `CountDownLatch` | | `await()` trả về |
| `release()` của `Semaphore`, `unlock()` của `Lock` | | `acquire()`, `lock()` thành công sau đó |

Nhờ vậy, object được chuẩn bị ở thread A rồi gửi qua hàng đợi sang thread B không cần `volatile` hay `synchronized` riêng: thread B thấy đúng mọi field mà A đã ghi trước khi đưa vào hàng đợi (mục 4.6).

### 3.3 `volatile` hoạt động thế nào

Khi một field được khai báo `volatile`, JIT chèn các rào chắn bộ nhớ quanh mỗi lần đọc/ghi:

- **Ghi volatile** có ngữ nghĩa **release**: mọi lần ghi đứng trước nó trong code (kể cả vào biến thường) phải hoàn tất và hiện ra trước khi lần ghi volatile hiện ra.
- **Đọc volatile** có ngữ nghĩa **acquire**: mọi lần đọc đứng sau nó không được đưa lên trước nó, và luôn đọc giá trị mới nhất.
- JIT không được giữ biến volatile trong thanh ghi hay đưa lần đọc ra khỏi vòng lặp.

`volatile` **không** biến `remaining--` thành nguyên tử. Thao tác này vẫn là ba bước đọc, trừ, ghi; hai thread có thể cùng đọc 500, cùng ghi 499: mất một lần trừ. Đó là lý do bán vượt 37 chiếc ở mục 1.1.

Biến `long` và `double` không `volatile` còn có thể bị ghi thành hai nửa 32-bit theo đặc tả (JLS 17.7), dù JVM 64-bit hiện nay thường ghi nguyên một lần. Khai báo `volatile` bảo đảm đọc/ghi chúng là nguyên tử.

**Chi phí của `volatile` theo phần cứng** (rút gọn): trên x86, **đọc** volatile gần như rẻ như đọc thường, vì x86 vốn không đổi thứ tự đọc; **ghi** volatile cần một rào chắn "ghi rồi đọc" (thường là một lệnh có tiền tố `lock`), tốn vài chục chu kỳ CPU vì phải xả store buffer. Trên ARM, JIT dùng các lệnh đọc acquire và ghi release chuyên dụng. Vì vậy mẫu "một thread ghi hiếm, nhiều thread đọc liên tục" (cờ, cấu hình) với `volatile` gần như không tốn gì.

### 3.4 `synchronized` hoạt động thế nào

`synchronized` cho hai bảo đảm cùng lúc:

1. **Loại trừ tương hỗ**: tại một thời điểm chỉ một thread giữ monitor của một object.
2. **Visibility**: theo quy tắc monitor lock, mọi thay đổi trước khi thread A thoát khối `synchronized` đều thấy được bởi thread B khi B vào khối `synchronized` **trên cùng object**.

Điều kiện "cùng object" rất quan trọng: hai khối `synchronized` trên hai object khác nhau không tạo quan hệ gì với nhau. `synchronized` cũng là **reentrant**: thread đang giữ monitor có thể vào lại.

### 3.5 Atomic và CAS

`AtomicInteger.decrementAndGet()` không dùng khoá. Nó dùng lệnh **CAS** của CPU (`lock cmpxchg` trên x86) trong một vòng thử lại:

1. Đọc giá trị hiện tại, ví dụ 500.
2. Tính giá trị mới: 499.
3. CAS: "nếu giá trị vẫn là 500 thì ghi 499". CPU bảo đảm bước so sánh và ghi là một khối không thể xen vào.
4. Thất bại (thread khác vừa đổi thành 499) thì quay lại bước 1.

Biến bên trong `Atomic*` là `volatile`, nên ngoài tính nguyên tử còn có visibility. Khi **rất nhiều** thread cùng cập nhật một biến, vòng thử lại tăng và cache line bị chuyển qua lại giữa các core. `LongAdder` (Java 8) giải quyết bằng cách chia thành nhiều ô đếm, mỗi thread cộng vào ô của mình, `sum()` cộng tất cả lại khi đọc. Đổi lại, `sum()` không phải ảnh chụp chính xác tại một thời điểm.

**Vấn đề ABA**: giá trị đổi từ A sang B rồi về A; CAS thấy vẫn là A và tưởng không có gì thay đổi. Với số đếm thì vô hại; với cấu trúc liên kết (stack lock-free) thì có thể hỏng dữ liệu. `AtomicStampedReference` gắn thêm số phiên bản để phân biệt.

### 3.6 VarHandle, các mức truy cập và false sharing

Từ Java 9, **`VarHandle`** cho phép chọn mức bảo đảm cho **từng lần** truy cập một field, thay vì cố định theo khai báo:

| Mức | Bảo đảm | Dùng khi |
|---|---|---|
| Plain | Như biến thường | Không chia sẻ giữa thread |
| Opaque | Giá trị không bị JIT "cache" mãi; không bảo đảm thứ tự với biến khác | Cờ tiến độ, số liệu thống kê gần đúng |
| Acquire / Release | Một chiều: ghi release công bố mọi ghi trước nó; đọc acquire thấy chúng | Công bố dữ liệu từ một thread sang thread khác |
| Volatile | Đầy đủ như `volatile` | Mặc định an toàn |

Các class `Atomic*` và `ConcurrentHashMap` được cài bằng các mức này. Code nghiệp vụ hầu như không cần dùng `VarHandle` trực tiếp; biết chúng tồn tại giúp đọc hiểu mã nguồn thư viện và các bài phân tích hiệu năng.

**False sharing.** CPU không đồng bộ từng biến mà từng **cache line** (thường 64 byte). Hai biến độc lập nằm chung một cache line, mỗi biến bị một thread ghi liên tục, khiến cache line bị chuyển qua lại giữa hai core ở mỗi lần ghi, dù hai thread không hề dùng chung dữ liệu. Ví dụ: mảng `long[] counters` với mỗi thread tăng một phần tử riêng; các phần tử liền nhau, 8 phần tử chung một cache line. Hiệu năng có thể giảm nhiều lần so với khi mỗi bộ đếm nằm riêng. `LongAdder` và `ConcurrentHashMap` tránh vấn đề này bằng cách đệm các ô đếm cách xa nhau (chú thích nội bộ `@Contended`); trong code ứng dụng, cách đơn giản là để mỗi thread giữ bộ đếm cục bộ rồi cộng dồn ở cuối.

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây sửa lần lượt ba lỗi của flash sale, rồi đi qua các mẫu công bố object an toàn.

### 4.1 Cờ đóng sale: `volatile`

Một thread ghi, nhiều thread đọc, giá trị mới không phụ thuộc giá trị cũ: đây đúng là trường hợp của `volatile`.

```java
public class FlashSaleGate {
    private volatile boolean saleOpen = true;     // mọi lần đọc thấy giá trị mới nhất

    public void close() { saleOpen = false; }      // thread admin

    public void runWorker() {                      // thread worker
        while (saleOpen) {                         // JIT không được đưa lần đọc ra ngoài vòng
            processNextOrder();
        }
    }
}
```

Không cần khoá vì không có thao tác ghép. Trong thực tế có thể dùng `AtomicBoolean` cho rõ ý, hoặc cơ chế interrupt của thread.

### 4.2 Bộ đếm tồn kho: CAS, không cho xuống dưới 0

Phiên bản sai, kể cả khi khai báo `volatile`:

```java
private volatile int remaining = 1000;

boolean tryReserve() {
    if (remaining > 0) {          // check
        remaining--;              // then act: hai thread cùng thấy 1, cùng trừ
        return true;
    }
    return false;
}
```

Phiên bản đúng: kiểm tra và trừ trong cùng một thao tác CAS.

```java
private final AtomicInteger remaining = new AtomicInteger(1000);

boolean tryReserve() {
    while (true) {
        int current = remaining.get();
        if (current == 0) return false;                       // hết hàng
        if (remaining.compareAndSet(current, current - 1)) {  // chỉ thành công nếu chưa ai đổi
            return true;
        }
        // thất bại: thread khác vừa trừ, đọc lại và thử tiếp
    }
}
```

Có thể viết gọn bằng `remaining.getAndUpdate(v -> v > 0 ? v - 1 : v) > 0`. Lưu ý: cách này chỉ đúng với **một instance**. Khi chạy nhiều instance, tồn kho phải nằm ở Redis (`DECR` + kiểm tra) hoặc database (`UPDATE ... SET remaining = remaining - 1 WHERE remaining > 0`).

### 4.3 Bất biến nhiều biến: `synchronized`

Khi cần cập nhật **đồng thời** số đã bán và doanh thu để báo cáo luôn khớp, một biến atomic không đủ:

```java
public class SaleStats {
    private long sold;          // được bảo vệ bởi this
    private long revenue;       // được bảo vệ bởi this

    public synchronized void record(long price) {
        sold++;
        revenue += price;       // hai field đổi cùng nhau
    }

    public synchronized Snapshot snapshot() {   // đọc cũng phải synchronized
        return new Snapshot(sold, revenue);
    }
}
```

Nếu `snapshot()` không `synchronized`, thread đọc có thể thấy `sold` mới với `revenue` cũ, và còn không được bảo đảm thấy giá trị mới nào cả.

### 4.4 Nạp lại cấu hình: công bố object bất biến qua `volatile`

Cách sửa lỗi `NullPointerException` ở mục 1.1: object cấu hình **bất biến** (mọi field `final`, collection đã sao chép), và tham chiếu được công bố qua `volatile`. Thread đọc luôn thấy hoặc bản cũ trọn vẹn, hoặc bản mới trọn vẹn.

```java
public record PricingRules(List<Promotion> promotions, BigDecimal vatRate) {
    public PricingRules {
        promotions = List.copyOf(promotions);   // sao chép, không ai sửa được nữa
    }
}

@Component
public class PricingRulesHolder {
    private volatile PricingRules current = PricingRules.empty();

    public PricingRules current() { return current; }

    public void reload(List<Promotion> promos, BigDecimal vat) {
        current = new PricingRules(promos, vat);  // ghi volatile: công bố an toàn
    }
}
```

Mẫu này (copy-on-write snapshot) là cách đơn giản và nhanh nhất cho dữ liệu đọc nhiều, ghi hiếm. Khi cần cập nhật dựa trên giá trị cũ (thêm một khuyến mãi vào danh sách hiện có), dùng `AtomicReference.updateAndGet`.

### 4.5 Double-checked locking và các lựa chọn thay thế

Mẫu **double-checked locking** (DCL) muốn tạo object lười mà không phải khoá mỗi lần đọc. Thiếu `volatile`, thread khác có thể thấy tham chiếu khác `null` nhưng trỏ tới object chưa chạy xong constructor (mục 3.1, ý 3).

```java
public final class TaxCalculator {
    private static volatile TaxCalculator instance;   // bắt buộc volatile

    public static TaxCalculator get() {
        TaxCalculator local = instance;                // đọc volatile một lần
        if (local == null) {
            synchronized (TaxCalculator.class) {
                local = instance;
                if (local == null) {
                    instance = local = new TaxCalculator();
                }
            }
        }
        return local;
    }
}
```

Biến `local` giúp chỉ đọc biến volatile một lần trên đường nhanh. Thực tế có hai cách gọn hơn, dựa vào bảo đảm của class initialization (JVM khởi tạo class đúng một lần, có khoá):

```java
public final class TaxCalculator {
    private TaxCalculator() {}
    private static class Holder {                       // chỉ được khởi tạo khi get() gọi lần đầu
        static final TaxCalculator INSTANCE = new TaxCalculator();
    }
    public static TaxCalculator get() { return Holder.INSTANCE; }
}

public enum TaxCalculatorSingleton { INSTANCE; }        // enum: an toàn cả với serialization
```

Trong ứng dụng Spring, bean singleton do container tạo và công bố an toàn; tự viết singleton hiếm khi cần.

### 4.6 Truyền dữ liệu giữa thread qua công cụ có sẵn happens-before

Job nhập đơn hàng đọc file ở một thread và xử lý ở bốn thread khác. Object `ImportedOrder` là class bình thường, không `final`, không `volatile`:

```java
class ImportedOrder {                 // field thường, có setter
    private String code;
    private long totalVnd;
    // getter/setter
}

BlockingQueue<ImportedOrder> queue = new ArrayBlockingQueue<>(1_000);

// Thread đọc file
ImportedOrder o = new ImportedOrder();
o.setCode(line[0]);
o.setTotalVnd(Long.parseLong(line[1]));
queue.put(o);                          // mọi ghi ở trên happens-before lần take() lấy ra o

// Thread xử lý
ImportedOrder o = queue.take();
process(o.getCode(), o.getTotalVnd()); // thấy đúng giá trị, không cần đồng bộ thêm
```

Điều kiện để an toàn: sau khi `put`, thread đọc file **không sửa** object đó nữa. Nếu nó tiếp tục sửa, các lần sửa sau `put` không có happens-before với thread xử lý, và lại thành data race. Quy tắc thực tế: object đi qua hàng đợi được coi như đã **chuyển quyền sở hữu** sang thread nhận.

Cùng nguyên tắc áp dụng cho `CompletableFuture`: object do `supplyAsync` tạo ra được thread gọi `join()` thấy đầy đủ; và cho `ExecutorService.submit`: dữ liệu chuẩn bị trước khi nộp task được task thấy đầy đủ.

### 4.7 Tái hiện đổi thứ tự bằng jcstress

Lập luận về JMM dễ sai; công cụ **jcstress** của OpenJDK chạy một đoạn code đồng thời hàng triệu lần với các cách xen kẽ khác nhau rồi thống kê mọi kết quả quan sát được. Test cho ví dụ store buffer ở mục 3.1:

```java
@JCStressTest
@Outcome(id = "0, 0", expect = Expect.ACCEPTABLE_INTERESTING, desc = "Hai lần ghi đều chưa hiện ra: store buffer")
@Outcome(id = {"0, 1", "1, 0", "1, 1"}, expect = Expect.ACCEPTABLE, desc = "Các thứ tự xen kẽ thông thường")
@State
public class StoreBufferTest {
    int x, y;

    @Actor public void thread1(II_Result r) { x = 1; r.r1 = y; }
    @Actor public void thread2(II_Result r) { y = 1; r.r2 = x; }
}
```

Chạy trên máy x86 bình thường, báo cáo cho thấy kết quả `0, 0` xuất hiện hàng nghìn lần. Đổi `x`, `y` thành `volatile` và đánh dấu `0, 0` là `FORBIDDEN`: test qua, vì volatile cấm đổi thứ tự ghi rồi đọc.

Cách dùng jcstress trong dự án:

1. Viết test jcstress cho **các lớp đồng bộ tự viết** (bộ đếm lock-free, cấu trúc công bố cấu hình), không cần cho code chỉ dùng `java.util.concurrent`.
2. Chạy trên **cả x86 và ARM** nếu production chạy ARM (mục 3.1, bảng kiến trúc): có lỗi chỉ lộ ra trên ARM.
3. Một lần chạy không thấy kết quả lạ **không chứng minh** code đúng; jcstress là công cụ tìm lỗi, không phải công cụ chứng minh.

### 4.8 Đo hiệu ứng false sharing

Job thống kê dùng tám thread, mỗi thread đếm số đơn của một vùng vào một phần tử riêng của mảng:

```java
long[] countsByRegion = new long[8];               // 8 phần tử long = 64 byte: chung một cache line

// thread i
for (Order o : partition(i)) countsByRegion[i]++;
```

Không có data race (mỗi thread ghi một phần tử riêng, kết quả đọc sau `join()`), nhưng chạy chậm hơn hẳn so với một thread. Cách sửa không cần thay đổi logic: mỗi thread đếm vào biến **cục bộ** và chỉ ghi vào mảng một lần ở cuối.

```java
// thread i
long local = 0;
for (Order o : partition(i)) local++;
countsByRegion[i] = local;                          // một lần ghi duy nhất
```

Kiểm chứng bằng JMH với hai phiên bản và cùng dữ liệu: phiên bản biến cục bộ thường nhanh hơn nhiều lần trên máy nhiều nhân (con số cụ thể phụ thuộc CPU). Kết quả này cũng giải thích vì sao `LongAdder` nhanh hơn `AtomicLong` khi nhiều thread cùng tăng.

## 5. Bẫy thường gặp và sự cố

Các bẫy này hiếm khi tái hiện được trong test, nên phải nhận ra chúng khi đọc code.

### 5.1 Tin rằng `volatile` thay được khoá

- **Triệu chứng:** bộ đếm thiếu, giới hạn bị vượt (bán quá số lượng).
- **Nguyên nhân:** `volatile` chỉ cho visibility; `x++`, `if (x > 0) x--` là thao tác ghép.
- **Cách phát hiện:** tìm biến `volatile` xuất hiện trong `++`, `--`, `+=` hoặc trong cặp kiểm tra rồi ghi.
- **Cách sửa:** `Atomic*` (một biến) hoặc khoá (nhiều biến).

### 5.2 Đồng bộ trên các khoá khác nhau

- **Triệu chứng:** đã có `synchronized` mà dữ liệu vẫn sai.
- **Nguyên nhân:** phương thức ghi `synchronized` trên `this`, phương thức đọc `synchronized` trên `SomeClass.class` (phương thức static), hoặc một bên không đồng bộ. Hai monitor khác nhau không tạo happens-before.
- **Cách phát hiện:** SpotBugs `IS2_INCONSISTENT_SYNC`; ghi chú `@GuardedBy("this")` để reviewer và Error Prone kiểm tra.
- **Cách sửa:** mỗi trạng thái chung có đúng **một** khoá bảo vệ, dùng cho cả đọc lẫn ghi.

### 5.3 Rò rỉ `this` trong constructor

- **Triệu chứng:** listener nhận sự kiện từ object có field `final` vẫn là `null`.
- **Nguyên nhân:** constructor đăng ký `this` vào event bus hoặc khởi động thread dùng `this` trước khi constructor kết thúc. Bảo đảm của field `final` không còn hiệu lực.
- **Cách sửa:** đăng ký trong phương thức khởi tạo riêng (`@PostConstruct`, factory method) sau khi constructor xong.

### 5.4 Khoá trên object dùng chung hoặc bị gán lại

- **Triệu chứng:** hai module không liên quan chặn nhau; hoặc khoá không có tác dụng.
- **Nguyên nhân:** `synchronized ("LOCK")` (literal nằm trong String pool, ai cũng dùng chung), `synchronized (Integer.valueOf(1))` (cache), hoặc khoá trên một field rồi gán field đó object mới.
- **Cách sửa:** khoá trên một `private final Object lock = new Object()`.

:::pitfall "Chạy trên máy tôi vẫn đúng"
x86 có mô hình bộ nhớ khá chặt, nên nhiều data race không lộ ra trên laptop. Chuyển sang server ARM hoặc JIT tối ưu khác đi sau khi warm-up, lỗi mới xuất hiện. Một chương trình có data race là **sai theo đặc tả**, bất kể nó chạy đúng bao nhiêu lần.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Bảng chọn công cụ theo hình dạng của dữ liệu chung:

| Hình dạng dữ liệu chung | Lựa chọn | Lý do |
|---|---|---|
| Cờ một chiều (bật/tắt, dừng) | `volatile boolean` / `AtomicBoolean` | Chỉ cần visibility |
| Một biến đếm, tranh chấp thấp | `AtomicLong` | Nguyên tử, không khoá |
| Biến đếm metric, tranh chấp rất cao, đọc ít | `LongAdder` | Phân tán tranh chấp |
| Một tham chiếu tới object bất biến | `volatile` / `AtomicReference` | Công bố an toàn, đọc không khoá |
| Nhiều biến phải nhất quán với nhau | `synchronized` / `ReentrantLock` | Cần loại trừ tương hỗ |
| Map/queue dùng chung | `ConcurrentHashMap`, `BlockingQueue` | Thư viện đã xử lý JMM |
| Trạng thái chung giữa nhiều instance | Database / Redis | JMM chỉ có tác dụng trong một JVM |

**Cây quyết định nhanh:**

```text
Dữ liệu có bị nhiều thread chạm vào không?
  không -> không cần gì
  có    -> Có thể làm nó bất biến không?
             có    -> object bất biến + công bố qua volatile/final
             không -> Chỉ một biến?
                        có    -> Atomic* (hoặc volatile nếu chỉ một thread ghi)
                        không -> khoá (synchronized / ReentrantLock)
```

Cách tốt nhất để không phải lý luận về JMM là **tránh chia sẻ trạng thái có thể thay đổi**: bất biến, giới hạn trong một thread, hoặc giao cho thư viện concurrent.

## 7. Vận hành production

Bug JMM gần như không thể debug bằng breakpoint (dừng thread là thay đổi thời điểm). Cách tiếp cận thực tế:

- **Review có checklist**: mọi field có thể thay đổi trong bean singleton phải trả lời được "khoá nào bảo vệ nó" hoặc "nó volatile/atomic vì sao đủ".
- **Static analysis**: SpotBugs (nhóm `MT_CORRECTNESS`), Error Prone với annotation `@GuardedBy`, `@ThreadSafe`.
- **Stress test**: **jcstress** (OpenJDK) chạy một đoạn code hàng triệu lần trên nhiều thread và thống kê các kết quả quan sát được, phát hiện được cả kết quả chỉ xuất hiện trên một số CPU.
- **Metric nghiệp vụ đối soát**: với bộ đếm quan trọng (tồn kho, doanh thu), so định kỳ với nguồn sự thật (database) và cảnh báo khi lệch.
- **Thread dump** khi treo: thread `RUNNABLE` mãi trong một vòng lặp đọc cờ là dấu hiệu thiếu `volatile`.

## 8. Góc phỏng vấn

JMM là chủ đề để phân biệt Middle và Senior. Người phỏng vấn muốn nghe bạn tách bạch **visibility, atomicity, ordering** và lý luận bằng happens-before.

:::interview "volatile, synchronized và Atomic khác nhau thế nào?"
Trả lời theo ba trục: `volatile` cho visibility và ordering, không cho atomicity với thao tác ghép; `Atomic*` cho atomicity của một biến bằng CAS, kèm visibility; `synchronized` cho loại trừ tương hỗ và visibility, dùng cho bất biến nhiều biến. Minh hoạ bằng `count++` trên biến `volatile` bị mất cập nhật. Điểm cộng: nhắc `LongAdder` cho tranh chấp cao và ABA. Bị trừ điểm: "volatile là synchronized nhẹ".
:::

:::interview "Happens-before là gì? Vì sao double-checked locking cần volatile?"
Định nghĩa: A hb B thì mọi hiệu ứng của A thấy được ở B; không phải thứ tự thời gian. Kể các quy tắc chính (program order, monitor, volatile, start/join, final, bắc cầu). DCL: `new` gồm cấp phát, constructor, gán tham chiếu; thiếu `volatile`, thread khác có thể thấy tham chiếu trước khi constructor xong vì lần đọc đầu không nằm trong khối `synchronized`. Kết thúc bằng phương án holder class hoặc enum.
:::

Câu nối tiếp hay gặp: "Data race là gì?", "Safe publication có những cách nào?" (qua `volatile`, `final`, khoá, cấu trúc concurrent, khởi tạo static), "Vì sao code đúng trên x86 lại sai trên ARM?".

## Key takeaways

- Không có happens-before thì không có bảo đảm thread khác thấy dữ liệu, bất kể thời gian trôi qua bao lâu.
- `volatile` cho visibility và thứ tự, không cho nguyên tử; `x++` trên biến volatile vẫn mất cập nhật.
- `Atomic*` dùng CAS cho một biến; nhiều biến phải nhất quán thì dùng `synchronized` hoặc `Lock`.
- Đọc và ghi phải đồng bộ trên cùng một khoá; khoá khác nhau không tạo quan hệ gì.
- Công bố object bất biến qua `volatile` là cách đơn giản nhất cho dữ liệu đọc nhiều, ghi hiếm.
- DCL cần `volatile`; holder class, enum hoặc Spring singleton là lựa chọn gọn hơn.
