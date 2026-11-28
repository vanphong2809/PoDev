---
id: art-java-nested-classes
slug: java-nested-classes
title: "Lớp lồng nhau trong Java: static nested, inner, local, anonymous và lambda"
summary: "Bốn loại lớp lồng nhau khác nhau ở đâu, vì sao inner class giữ tham chiếu tới object bên ngoài và có thể gây rò bộ nhớ, biến 'effectively final' là gì, và khi nào chọn static nested, anonymous class hay lambda."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 32
tags: [nested-class, inner-class, anonymous-class, lambda, effectively-final, memory-leak]
updatedAt: 2026-11-28
relatedQuestions: [q-java-44, q-java-45]
relatedArticles: [java-oop-fundamentals, jvm-gc-fundamentals]
---

Builder của một DTO, `Node` bên trong `HashMap`, một `Runnable` viết vội để gửi vào thread pool: code Java dùng lớp lồng nhau ở khắp nơi, thường mà không để ý mình đang dùng loại nào. Sự khác biệt giữa các loại không chỉ là cú pháp. Một inner class sai chỗ có thể giữ cả object lớn bên ngoài trong bộ nhớ suốt đời ứng dụng, và `this` trong anonymous class không trỏ tới chỗ bạn nghĩ. Bài này giải thích từng loại, cơ chế bên dưới và quy tắc chọn.

## 1. Tổng quan: lớp lồng nhau là gì và tại sao cần

Mục này trả lời: lớp lồng nhau là gì, Java có những loại nào, chúng giải quyết vấn đề gì, và vì sao chọn sai loại lại gây lỗi thật.

### 1.1 Vấn đề cần giải quyết

Service báo cáo của **ShopNow** tạo báo cáo doanh thu theo yêu cầu của admin. Mỗi lần tạo, một object `RevenueReportJob` nạp khoảng 50 MB dữ liệu đơn hàng vào bộ nhớ, tính toán, rồi lẽ ra được garbage collector thu hồi.

- Sau vài ngày, heap của service tăng dần rồi `OutOfMemoryError`. Heap dump cho thấy hàng trăm `RevenueReportJob` cũ vẫn còn sống, dù chúng đã chạy xong từ lâu.
- Nguyên nhân: mỗi job đăng ký một "listener" bằng **anonymous class** với một `EventBus` dùng chung toàn ứng dụng để nhận thông báo "dữ liệu thay đổi". Listener đọc một field của job, nên nó **ngầm giữ tham chiếu** tới cả job. `EventBus` sống suốt đời ứng dụng, giữ listener, listener giữ job, job giữ 50 MB.
- Cùng tuần đó, một bạn chuyển listener sang lambda để "code gọn hơn". Lambda in log `this` ra một chuỗi khác hẳn, và một dòng `this.equals(...)` trong code cũ bỗng cho kết quả sai.

Không lỗi nào báo ở lúc biên dịch. Cả hai đến từ việc không biết **lớp lồng nhau "nhìn thấy" và "giữ" những gì từ bên ngoài**.

### 1.2 Lớp lồng nhau là gì

**Lớp lồng nhau** (nested class) là class được khai báo **bên trong** một class khác (hoặc bên trong một method). Class bao quanh gọi là **outer class** (lớp ngoài).

Java có bốn loại, khác nhau ở hai câu hỏi: **khai báo ở đâu** và **có gắn với một object của lớp ngoài không**.

| Loại | Khai báo ở đâu | Gắn với object lớp ngoài? | Ví dụ quen thuộc |
|---|---|---|---|
| **Static nested class** | Trong thân class, có `static` | **Không** | `Map.Entry`, `HashMap.Node`, Builder |
| **Inner class** (member) | Trong thân class, không `static` | **Có** | Iterator của một collection tự viết |
| **Local class** | Trong thân method | Có, nếu method không `static` | Class phụ chỉ dùng trong một method |
| **Anonymous class** | Ngay trong biểu thức `new X() { ... }` | Có, nếu ở ngữ cảnh không `static` | Listener, `Runnable` một lần |

**Lambda** (Java 8) không phải class lồng nhau, nhưng thường thay thế anonymous class, nên bài này so sánh cả hai.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới một toà văn phòng (lớp ngoài) và các phòng bên trong:

- **Static nested class** giống một **công ty thuê văn phòng trong toà**. Nó dùng chung địa chỉ (tên `Outer.Nested`) và được vào khu vực nội bộ của toà, nhưng hoạt động độc lập, không thuộc về bất kỳ phòng ban nào.
- **Inner class** giống một **nhân viên của một phòng ban cụ thể**. Mỗi nhân viên luôn gắn với đúng một phòng ban (một object lớp ngoài) và dùng thoải mái tài nguyên của phòng ban đó. Nhân viên còn làm việc thì phòng ban còn tồn tại.
- **Local class** và **anonymous class** giống **cộng tác viên được thuê cho một dự án**: chỉ tồn tại trong phạm vi dự án đó, và nếu là người của một phòng ban thì cũng gắn với phòng ban đó.

Phép so sánh đúng ở điểm "gắn với ai". Nó chưa nói tới hệ quả quan trọng nhất: chừng nào nhân viên (inner object) còn được ai đó giữ lại, phòng ban (outer object) không thể bị giải thể, tức garbage collector không thu hồi được outer object.

**Vị trí trong code.**

```text
 class OrderService {                         ← outer class
     static class Summary { ... }             ← static nested: độc lập
     class CartIterator { ... }               ← inner: gắn với một OrderService
     void process() {
         class Step { ... }                   ← local: chỉ trong process()
         Runnable r = new Runnable() { ... }; ← anonymous: một biểu thức
         Runnable l = () -> { ... };          ← lambda: không phải class lồng nhau
     }
 }
```

### 1.3 Dùng để làm gì

- **Gom class phụ trợ vào đúng chỗ:** `Builder` của `SearchQuery`, record DTO chỉ dùng trong một controller, `Node` của một cấu trúc dữ liệu.
- **Truy cập trạng thái của object lớp ngoài:** iterator duyệt giỏ hàng cần đọc mảng sản phẩm của chính giỏ hàng đó.
- **Cài đặt interface một lần, tại chỗ:** listener, callback, comparator phức tạp có trạng thái.
- **Ẩn chi tiết cài đặt:** class `private` lồng bên trong không lộ ra API công khai của package.
- **Đặt tên theo ngữ cảnh:** `Order.Status`, `Order.Line` đọc rõ hơn `OrderStatus`, `OrderLine` nằm rời rạc.

### 1.4 Vì sao chọn loại nào (và khi nào không lồng)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Class riêng (file riêng) | Dùng lại ở nhiều nơi, dễ tìm, dễ test | Thêm file, lộ ra package | Class có ý nghĩa độc lập |
| **Static nested** | Gom đúng chỗ, không giữ tham chiếu ngầm | Tên dài hơn (`Outer.Nested`) | Mặc định cho class lồng |
| Inner | Đọc thẳng field của object lớp ngoài | Giữ tham chiếu tới object lớp ngoài, có thể rò bộ nhớ | Thật sự cần trạng thái của **một** object lớp ngoài |
| Anonymous | Cài đặt tại chỗ, có field, cài được abstract class | Dài dòng, `this` trỏ tới chính nó | Interface nhiều method hoặc cần trạng thái riêng |
| **Lambda** | Ngắn nhất, chỉ giữ thứ thật sự dùng | Chỉ cho functional interface, không có trạng thái riêng | Mặc định cho callback một method |

**Khi nào không nên lồng class:**

- **Class được dùng ở nhiều nơi không liên quan.** `OrderService.Summary` mà cả module báo cáo và module thông báo cùng dùng thì nên tách ra file riêng.
- **Lồng quá hai tầng.** `A.B.C.D` khó đọc và khó tìm; tách ra package riêng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [OOP trong Java](java-oop-fundamentals) (class, object, interface). Bài [Garbage Collection cơ bản](jvm-gc-fundamentals) giúp hiểu sâu hơn mục 3.3 về rò bộ nhớ, nhưng không bắt buộc.

- **Mục 2**: thuật ngữ và mô hình tư duy "ai giữ ai".
- **Mục 3**: compiler biến từng loại thành gì, inner class giữ object lớp ngoài thế nào, biến được "bắt" (capture) ra sao, `this` trong anonymous class và lambda khác nhau thế nào, quyền truy cập `private`.
- **Mục 4**: Builder bằng static nested class, iterator bằng inner class, sửa lỗi rò bộ nhớ của ShopNow, chọn giữa anonymous class và lambda.
- **Mục 5–6**: các bẫy kinh điển và bảng chọn loại.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn chọn đúng loại lớp lồng nhau, nhìn ra chuỗi tham chiếu gây rò bộ nhớ, và giải thích được vì sao biến dùng trong lambda phải là effectively final.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ sẽ dùng và mô hình tư duy để nhìn mọi lớp lồng nhau qua câu hỏi "ai đang giữ tham chiếu tới ai".

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Outer class** | Class bao quanh một lớp lồng nhau | `OrderService` |
| **Enclosing instance** | Object lớp ngoài mà một inner object gắn vào | `service` trong `service.new CartIterator()` |
| **`this$0`** | Field ẩn do compiler sinh, giữ tham chiếu tới enclosing instance | Thấy được bằng `javap -p` |
| **Capture** (bắt biến) | Local/anonymous class hoặc lambda dùng biến cục bộ của method bao quanh | Dùng `orderId` trong lambda |
| **Effectively final** | Biến không bị gán lại sau khi khởi tạo, dù không ghi `final` (Java 8+) | `long orderId = 42;` rồi không gán lại |
| **Functional interface** | Interface có đúng một method trừu tượng | `Runnable`, `Comparator`, `Function` |
| **Nestmates** | Cơ chế Java 11 (JEP 181) cho các class lồng nhau truy cập `private` của nhau trực tiếp | Builder đọc field `private` của `SearchQuery` |
| **`Outer.this`** | Cú pháp tham chiếu tới enclosing instance từ bên trong inner class | `OrderService.this.repository` |

**Mô hình tư duy: mũi tên tham chiếu.** Garbage collector giữ lại mọi object còn **đi tới được** từ các gốc (biến static, thread đang chạy...). Vẽ mũi tên "ai giữ ai" là biết được object nào còn sống:

```text
 Static nested:   [Builder] ─────────────────────────────▶ (không giữ ai)

 Inner:           [CartIterator] ── this$0 ─────────────▶ [Cart] ──▶ items[]

 Anonymous/Local: [Listener$1] ── this$0 (nếu dùng) ─────▶ [ReportJob] ──▶ 50 MB
                               ── val$x (biến bắt được) ─▶ giá trị/biến cục bộ

 Lambda:          [lambda] ── chỉ những gì thân lambda dùng (this nếu đọc field)
```

Câu hỏi cần hỏi mỗi khi tạo một lớp lồng nhau: **object này sẽ sống bao lâu, và nó kéo theo những gì?** Một inner object sống ngắn thì vô hại; sống lâu (lưu vào cache, đăng ký listener, gửi vào scheduler) thì nó giữ luôn object lớp ngoài.

## 3. Cơ chế hoạt động

Mục này đi qua năm cơ chế: compiler biến lớp lồng nhau thành gì, inner class gắn với object lớp ngoài ra sao, biến cục bộ được bắt thế nào, `this` trong anonymous class và lambda khác nhau ra sao, và class lồng nhau truy cập `private` của nhau thế nào.

### 3.1 Với JVM, không có "lớp lồng nhau"

JVM chỉ biết các class độc lập, mỗi class một file `.class`. Lồng nhau là khái niệm của **ngôn ngữ Java**; compiler "trải phẳng" chúng ra:

| Khai báo | File `.class` sinh ra |
|---|---|
| `class OrderService` | `OrderService.class` |
| `static class Summary` bên trong | `OrderService$Summary.class` |
| `class CartIterator` bên trong | `OrderService$CartIterator.class` |
| Anonymous class thứ nhất | `OrderService$1.class` |
| Local class `Step` trong method | `OrderService$1Step.class` |
| Lambda | **Không có file** riêng; thân lambda thành một method `private` của `OrderService`, class thật được tạo lúc chạy |

Các bước compiler làm với một inner class:

1. Đổi tên class thành `Outer$Inner`.
2. Thêm một **tham số ẩn** kiểu `Outer` vào đầu mọi constructor của inner class.
3. Nếu thân inner class có dùng tới object lớp ngoài (đọc field, gọi method của nó), thêm field ẩn **`final Outer this$0`** và gán tham số ẩn vào đó.
4. Đổi mọi chỗ dùng `secret` (field của lớp ngoài) thành `this$0.secret`.
5. Ở chỗ tạo inner object, truyền object lớp ngoài vào tham số ẩn: `this.new CartIterator()` thành `new OrderService$CartIterator(this)`.

Chi tiết theo phiên bản: đến JDK 17, `javac` **luôn** sinh `this$0` cho inner và anonymous class. Từ JDK 18, `javac` bỏ field này nếu thân class không dùng tới object lớp ngoài (class serializable vẫn giữ). Đã chạy thử với `javac` 21 và `javap -p`: inner class đọc field lớp ngoài có `final Outer this$0`; inner class không đọc gì và anonymous `Runnable` chỉ in một chuỗi thì không có. Constructor của cả hai **vẫn nhận** tham số `Outer`, tức vẫn phải có một object lớp ngoài mới tạo được.

**Hệ quả thực tế:** đừng dựa vào tối ưu của compiler để tránh giữ tham chiếu. Code chạy trên nhiều phiên bản JDK, và chỉ cần thêm một dòng đọc field lớp ngoài là `this$0` quay lại. Muốn chắc chắn không giữ, dùng `static`.

### 3.2 Inner class gắn với object lớp ngoài thế nào

Vì constructor của inner class cần một object lớp ngoài, cú pháp tạo inner object cũng khác:

- Từ bên trong lớp ngoài (method không `static`): `new CartIterator()`, compiler tự truyền `this`.
- Từ bên ngoài: `cart.new CartIterator()`. Cú pháp lạ này nói rõ "iterator này thuộc về `cart`".
- Từ method `static` của lớp ngoài: **không tạo được** nếu không có object lớp ngoài, vì không có `this` để truyền. Compiler báo "non-static variable this cannot be referenced from a static context".

Bên trong inner class, tên field được tìm theo thứ tự: biến cục bộ, field của inner class, rồi field của lớp ngoài. Khi trùng tên, `Outer.this.field` chỉ rõ field của lớp ngoài.

Trước Java 16, inner class không được khai báo thành phần `static` (trừ hằng số). Từ Java 16 (JEP 395, cùng đợt với record), inner class được phép có field, method `static` và cả record lồng bên trong.

**Rò bộ nhớ: theo chuỗi tham chiếu.** Sơ đồ dưới đây theo lỗi của ShopNow ở mục 1.1, từ lúc job đăng ký listener tới lúc garbage collector không thu hồi được job.

```flow
title: Anonymous listener giữ RevenueReportJob trong bộ nhớ
actors: AdminController, RevenueReportJob, EventBus (static), Garbage collector
AdminController -> RevenueReportJob: new RevenueReportJob(range) | Job nạp khoảng 50 MB đơn hàng vào list.
RevenueReportJob -> RevenueReportJob: new DataChangedListener() { ... } | Anonymous class đọc field cacheStale của job, nên compiler sinh this$0 trỏ về job.
RevenueReportJob -> EventBus (static): register(listener) | EventBus là singleton, sống suốt đời ứng dụng.
RevenueReportJob --> AdminController: báo cáo xong
AdminController -> AdminController: request kết thúc, bỏ tham chiếu tới job | Lập trình viên nghĩ job đã thành rác.
Garbage collector -> EventBus (static): đi từ GC root (biến static) | GC lần theo mọi tham chiếu từ các gốc.
EventBus (static) -> Garbage collector: listeners -> Listener$1 -> this$0 -> RevenueReportJob | Job vẫn đi tới được, nên vẫn là object sống.
note Garbage collector: không thu hồi 50 MB; lặp lại mỗi lần tạo báo cáo
Garbage collector -x AdminController: OutOfMemoryError sau vài trăm lần | Không có exception nào ở chỗ gây ra lỗi.
```

Sơ đồ cho thấy chỗ sai không nằm ở dòng nào "có vẻ nguy hiểm". Từng dòng đều hợp lý; chỉ có chuỗi `static → listener → this$0 → job` là vấn đề. Bài [Garbage Collection cơ bản](jvm-gc-fundamentals) giải thích GC root và cách đọc chuỗi này trong heap dump.

**Hệ quả thực tế:** một object lồng nhau được trao cho thứ gì sống lâu hơn object lớp ngoài (singleton, cache, scheduler, thread pool) phải không giữ object lớp ngoài: dùng static nested class, hoặc lambda không đụng tới `this`, và luôn có cách huỷ đăng ký.

### 3.3 Bắt biến cục bộ và quy tắc effectively final

Local class, anonymous class và lambda được dùng các biến cục bộ của method bao quanh, với một điều kiện: biến đó phải **final** hoặc **effectively final** (không bị gán lại sau khi khởi tạo). Trước Java 8, bắt buộc phải ghi `final`.

Lý do nằm ở cách compiler cài đặt việc "bắt biến":

1. Biến cục bộ nằm trên **stack** của lần gọi method; khi method kết thúc, vùng stack đó biến mất.
2. Object được tạo (listener, `Runnable`) có thể sống lâu hơn method rất nhiều, ví dụ chạy trên một thread khác 5 phút sau.
3. Vì vậy compiler **chép giá trị** của biến vào object lúc tạo: với anonymous/local class là field ẩn `val$orderId`; với lambda là tham số của "nhà máy" tạo lambda lúc chạy.
4. Nếu Java cho phép gán lại biến sau đó, sẽ có **hai bản**: một trên stack (đã đổi) và một trong object (giá trị cũ). Người đọc code sẽ tưởng chúng là một. Quy tắc effectively final loại bỏ hẳn sự mơ hồ này: vì biến không bao giờ đổi, một bản sao là đủ.

Quy tắc chỉ áp cho **biến cục bộ**. Field của object (`this.counter`) thì đọc ghi thoải mái, vì thứ được bắt là tham chiếu `this`, còn field nằm trên heap cùng object. Tương tự, biến cục bộ trỏ tới một object mutable (`List<String> errors = new ArrayList<>()`) vẫn effectively final dù bạn gọi `errors.add(...)`: tham chiếu không đổi, chỉ nội dung object đổi.

**Hệ quả thực tế:**

- Muốn "đếm" bên trong lambda (`count++` với biến cục bộ) là lỗi biên dịch, và đó là điều tốt: lambda có thể chạy trên thread khác, `count++` trên biến dùng chung sẽ là race condition. Dùng `AtomicInteger`, `LongAdder`, hoặc tốt hơn là `stream().count()` / `reduce`.
- Mẹo "bọc trong mảng một phần tử" (`int[] count = {0}; ... count[0]++`) qua được compiler nhưng chỉ chuyển race condition đi chỗ khác. Đừng dùng trong code chạy đa luồng.

### 3.4 `this` trong anonymous class và trong lambda

Đây là khác biệt ngữ nghĩa lớn nhất giữa hai cách viết callback, và là nguyên nhân của lỗi thứ hai ở mục 1.1.

| Câu hỏi | Anonymous class | Lambda |
|---|---|---|
| `this` là gì | Chính object anonymous class | Object của **lớp bao quanh** |
| `toString()`, `equals()` gọi không tiền tố | Của anonymous object (thường là của `Object`) | Của lớp bao quanh |
| Khai báo được field, nhiều method | Có | Không |
| Cài đặt được abstract class | Có | Không, chỉ functional interface |
| Tạo object mới mỗi lần chạy biểu thức | Luôn luôn | Lambda không bắt gì thường được dùng lại một instance (tuỳ JVM) |
| Giữ tham chiếu tới object bao quanh | Có, nếu dùng tới (luôn có đến JDK 17) | Chỉ khi thân lambda dùng `this`, field hoặc method của instance |

Cơ chế của lambda (rút gọn):

1. Compiler chuyển thân lambda thành một method `private` trong class bao quanh: `static` nếu thân không dùng `this`; method instance nếu có dùng.
2. Tại chỗ viết lambda, compiler sinh lệnh `invokedynamic`. Lần đầu chạy tới, JVM gọi `LambdaMetafactory` để **tạo class cài đặt functional interface** lúc chạy, có các field cho những giá trị bị bắt.
3. Lambda không bắt gì: JVM HotSpot hiện tại dùng lại một instance duy nhất cho mọi lần chạy biểu thức đó. Lambda có bắt giá trị: mỗi lần chạy tạo một instance mới chứa các giá trị đó.

Đã chạy thử với `javap -p`: lambda chỉ in chuỗi thành method `private static void lambda$lambda$0()`; lambda đọc field `secret` thành method instance `private void lambda$lambdaThis$1()`, tức nó bắt `this`.

**Hệ quả thực tế:** chuyển anonymous class sang lambda là an toàn khi thân không dùng `this`, `toString()`, `equals()` hay `hashCode()` một cách ngầm định. Nếu có, đọc kỹ từng chỗ: sau khi chuyển, chúng trỏ sang object của lớp bao quanh.

### 3.5 Class lồng nhau truy cập `private` của nhau

Java cho phép lớp ngoài và mọi lớp lồng bên trong đọc thành phần `private` của nhau. Nhưng với JVM, `OrderService$Summary` và `OrderService` là hai class riêng, và `private` nghĩa là "chỉ class này".

- **Trước Java 11:** compiler sinh các method trung gian ẩn có quyền package (tên dạng `access$000`) để lớp lồng gọi vào. Hệ quả: thêm method trong bytecode, stack trace có những dòng `access$000` khó hiểu, và reflection trên field `private` từ lớp lồng nhau vẫn bị từ chối.
- **Từ Java 11 (JEP 181, nestmates):** file `.class` ghi lại "class này cùng tổ với những class nào" (attribute `NestHost` và `NestMembers`). JVM cho phép các class cùng tổ truy cập `private` trực tiếp, không cần method trung gian.

**Hệ quả thực tế:** Builder lồng bên trong đọc và gán field `private` của object nó đang dựng là cách làm bình thường, không tốn gì thêm. Đây là một lý do để đặt Builder là static nested class thay vì class riêng cùng package.

## 4. Sử dụng trong thực tế

Mục này đi qua các cách dùng đúng của từng loại trong code ShopNow, sửa lỗi rò bộ nhớ ở mục 1.1 và chuyển đổi giữa anonymous class và lambda. Code dùng Java 21.

### 4.1 Builder bằng static nested class

Bối cảnh: `ProductSearchQuery` có 9 tham số tuỳ chọn (từ khoá, danh mục, khoảng giá, sắp xếp, trang...). Constructor 9 tham số dễ truyền nhầm vị trí, nên dùng Builder.

```java
import java.util.Objects;

public final class ProductSearchQuery {
    private final String keyword;
    private final Long categoryId;
    private final long minPriceVnd;
    private final long maxPriceVnd;
    private final int page;

    private ProductSearchQuery(Builder b) {       // chỉ Builder tạo được
        this.keyword = b.keyword;
        this.categoryId = b.categoryId;
        this.minPriceVnd = b.minPriceVnd;
        this.maxPriceVnd = b.maxPriceVnd;
        this.page = b.page;
    }

    public static Builder builder() { return new Builder(); }

    public static final class Builder {           // static: không cần, không giữ ProductSearchQuery nào
        private String keyword;
        private Long categoryId;
        private long minPriceVnd = 0;
        private long maxPriceVnd = Long.MAX_VALUE;
        private int page = 0;

        private Builder() {}

        public Builder keyword(String v) { this.keyword = v; return this; }
        public Builder category(long id) { this.categoryId = id; return this; }
        public Builder priceBetween(long min, long max) { this.minPriceVnd = min; this.maxPriceVnd = max; return this; }
        public Builder page(int v) { this.page = v; return this; }

        public ProductSearchQuery build() {
            if (minPriceVnd > maxPriceVnd) throw new IllegalArgumentException("Khoảng giá không hợp lệ");
            Objects.checkIndex(page, 1_000);         // giới hạn trang (số liệu minh hoạ)
            return new ProductSearchQuery(this);
        }
    }
}
```

Dùng: `ProductSearchQuery.builder().keyword("áo khoác").priceBetween(100_000, 500_000).build()`.

Vì sao Builder phải là `static`: nó tồn tại **trước** khi có `ProductSearchQuery` nào, nên không có object lớp ngoài để gắn vào. Viết thiếu `static`, `ProductSearchQuery.builder()` (method `static`) sẽ không biên dịch được vì không có `this` để truyền (mục 3.2). Constructor `private` của `ProductSearchQuery` gọi được từ Builder nhờ cơ chế nestmates (mục 3.5).

**Biến thể:** nếu dự án dùng Lombok, `@Builder` sinh đúng cấu trúc này lúc biên dịch. Với record ít trường, constructor của record cộng method `with...` thường đã đủ, không cần Builder.

### 4.2 Iterator bằng inner class: khi thật sự cần object lớp ngoài

Bối cảnh: `Cart` của ShopNow tự quản lý mảng các dòng sản phẩm để kiểm soát số lượng tối đa. Muốn dùng `for (CartLine line : cart)`, `Cart` phải implement `Iterable` và trả một `Iterator`. Iterator cần đọc mảng `lines` và `size` của **đúng giỏ hàng** đang được duyệt: đây là trường hợp inner class hợp lý.

```java
import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.NoSuchElementException;

public final class Cart implements Iterable<CartLine> {
    private final CartLine[] lines = new CartLine[50];
    private int size;
    private int modCount;                         // tăng mỗi khi giỏ thay đổi

    public void add(CartLine line) {
        if (size == lines.length) throw new IllegalStateException("Giỏ hàng tối đa 50 dòng");
        lines[size++] = line;
        modCount++;
    }

    @Override
    public Iterator<CartLine> iterator() { return new LineIterator(); }   // gắn với this

    private final class LineIterator implements Iterator<CartLine> {      // inner: đọc lines, size của Cart
        private int cursor;
        private final int expectedModCount = modCount;                    // modCount của Cart bao quanh

        @Override public boolean hasNext() { return cursor < size; }

        @Override public CartLine next() {
            if (modCount != expectedModCount) throw new ConcurrentModificationException();
            if (cursor >= size) throw new NoSuchElementException();
            return lines[cursor++];
        }
    }
}
```

Iterator đọc `lines`, `size`, `modCount` không cần tiền tố, vì chúng được tìm qua `this$0`. Thay đổi giỏ trong lúc duyệt làm `modCount` lệch và iterator ném `ConcurrentModificationException`, cùng cách các collection của JDK làm (fail-fast).

Ở đây việc giữ tham chiếu tới `Cart` là **đúng ý**: iterator vô nghĩa nếu không có giỏ hàng, và iterator sống ngắn (chỉ trong vòng `for`). Class được để `private` để không ai ngoài `Cart` tạo được nó.

**Cách viết tương đương bằng static nested** (truyền `Cart` vào constructor) cũng được, nhưng dài hơn mà không lợi gì, vì tham chiếu tới `Cart` vẫn phải có. Quy tắc: chọn inner class khi object lồng nhau **về bản chất** là một phần của object lớp ngoài và không sống lâu hơn nó.

**Cách kiểm chứng:** test duyệt giỏ 3 dòng; test thêm dòng trong lúc duyệt và khẳng định `ConcurrentModificationException`.

### 4.3 Sửa lỗi rò bộ nhớ của ShopNow

Bối cảnh: lỗi ở mục 1.1 và sơ đồ ở mục 3.2. Code cũ:

```java
// SAI: anonymous listener đăng ký vào EventBus dùng chung và không bao giờ huỷ
public class RevenueReportJob {
    private final List<OrderRow> rows;              // ~50 MB
    private volatile boolean cacheStale;

    public RevenueReportJob(DateRange range, EventBus bus) {
        this.rows = loadRows(range);
        bus.register(new DataChangedListener() {
            @Override public void onChange(DataChangedEvent e) { cacheStale = true; }   // dùng field của job
        });
    }
}
```

Có hai vấn đề chồng lên nhau: listener giữ job (vì đọc `cacheStale` qua `this$0`), và listener không bao giờ được huỷ đăng ký.

**Cách sửa:** gắn vòng đời listener với vòng đời job. Job implement `AutoCloseable`, đăng ký khi bắt đầu, huỷ khi kết thúc.

```java
public final class RevenueReportJob implements AutoCloseable {
    private final List<OrderRow> rows;
    private final EventBus bus;
    private final DataChangedListener listener;
    private volatile boolean cacheStale;

    public RevenueReportJob(DateRange range, EventBus bus) {
        this.bus = bus;
        this.rows = loadRows(range);
        this.listener = e -> cacheStale = true;     // lambda vẫn bắt this, nhưng được huỷ đăng ký
        bus.register(listener);
    }

    @Override
    public void close() {
        bus.unregister(listener);                   // cắt mũi tên EventBus -> listener -> job
    }
}
```

```java
try (RevenueReportJob job = new RevenueReportJob(range, eventBus)) {
    return job.build();
}                                                   // close() luôn chạy, kể cả khi build() lỗi
```

Lưu ý: lambda ở đây **vẫn bắt `this`** (nó gán field `cacheStale`), nên chuyển sang lambda tự nó không sửa được lỗi. Thứ sửa lỗi là `unregister` trong `close()`, đặt trong try-with-resources. Chuyển sang lambda chỉ làm code gọn hơn.

**Khi không kiểm soát được việc huỷ đăng ký** (thư viện bên thứ ba không có `unregister`, hoặc listener cần sống lâu), tách phần trạng thái listener cần ra một object nhỏ dùng chung, và để listener là static nested class chỉ giữ object nhỏ đó:

```java
private static final class StaleFlagListener implements DataChangedListener {
    private final AtomicBoolean stale;              // chỉ giữ cờ, không giữ 50 MB dữ liệu
    StaleFlagListener(AtomicBoolean stale) { this.stale = stale; }
    @Override public void onChange(DataChangedEvent e) { stale.set(true); }
}
```

Listener vẫn bị rò nếu không huỷ, nhưng mỗi cái chỉ tốn vài chục byte thay vì 50 MB. Đây là giải pháp giảm thiệt hại; huỷ đăng ký vẫn là cách đúng.

**Cách kiểm chứng:**

- Test đơn vị: sau `close()`, `eventBus.listenerCount()` trở về như trước khi tạo job.
- Kiểm tra bộ nhớ: tạo 200 báo cáo liên tiếp trong môi trường staging, lấy heap dump (`jcmd <pid> GC.heap_dump /tmp/h.hprof`), mở bằng Eclipse MAT, khẳng định số instance `RevenueReportJob` bằng 0 hoặc rất nhỏ. Nếu còn, dùng chức năng "Path to GC Roots" để thấy chuỗi tham chiếu như sơ đồ ở mục 3.2.

### 4.4 Từ anonymous class sang lambda

Bối cảnh: ShopNow có nhiều đoạn code cũ (viết trước Java 8) dùng anonymous class cho `Runnable`, `Comparator`, `Callable`. Đội muốn chuyển sang lambda cho gọn, và cần biết chỗ nào chuyển an toàn.

**Trường hợp an toàn**, thân không dùng `this` theo nghĩa của anonymous object:

```java
// Trước
executor.submit(new Runnable() {
    @Override public void run() { notificationService.sendOrderConfirmed(orderId); }
});

// Sau: cùng ý nghĩa
executor.submit(() -> notificationService.sendOrderConfirmed(orderId));
```

`notificationService` là field của lớp bao quanh; cả hai phiên bản đều đọc nó qua tham chiếu tới object bao quanh. `orderId` là biến cục bộ effectively final, cả hai đều chép giá trị.

**Trường hợp phải đọc kỹ**, thân dùng `this`, `toString()` hoặc có trạng thái riêng:

```java
// Anonymous class có trạng thái riêng: đếm số lần thử
Runnable retrying = new Runnable() {
    private int attempts = 0;                      // field của chính anonymous object
    @Override public void run() {
        attempts++;
        log.info("{} lần thử thứ {}", this, attempts);   // this = anonymous object
        if (!paymentGateway.tryCapture(paymentId) && attempts < 3) {
            scheduler.schedule(this, 2, TimeUnit.SECONDS);  // tự lên lịch lại chính nó
        }
    }
};
```

Đoạn này **không chuyển được** sang lambda một cách máy móc: lambda không có field `attempts`, và `this` trong lambda là object bao quanh, nên `scheduler.schedule(this, ...)` sẽ không biên dịch (object bao quanh không phải `Runnable`) hoặc tệ hơn, lên lịch nhầm object nếu lớp bao quanh tình cờ cũng implement `Runnable`. Giữ anonymous class, hoặc tốt hơn là tách thành một class có tên (`CaptureRetryTask`) để đọc và test dễ hơn.

**Quy tắc chuyển đổi nhanh:**

| Thân anonymous class có... | Chuyển sang lambda? |
|---|---|
| Chỉ gọi method/field của lớp bao quanh, dùng biến cục bộ | Được |
| Dùng `this`, `toString()`, `equals()`, `hashCode()` không tiền tố | Đọc kỹ: ý nghĩa đổi sang lớp bao quanh |
| Có field riêng hoặc nhiều method | Không; giữ anonymous hoặc tách class có tên |
| Cài đặt abstract class (không phải interface) | Không |

### 4.5 Record và enum lồng nhau cho DTO

Bối cảnh: controller quản trị đơn hàng có request và response chỉ dùng ở đây. Đặt chúng lồng trong controller giữ code gọn mà không tạo thêm file.

```java
@RestController
@RequestMapping("/admin/orders")
public class AdminOrderController {

    public record RefundRequest(long amountVnd, Reason reason, String note) {
        public enum Reason { DAMAGED, WRONG_ITEM, LATE }
    }

    public record RefundResponse(long refundId, String status) {}

    private final RefundService refundService;

    public AdminOrderController(RefundService refundService) { this.refundService = refundService; }

    @PostMapping("/{id}/refund")
    public RefundResponse refund(@PathVariable long id, @RequestBody RefundRequest req) {
        return refundService.refund(id, req.amountVnd(), req.reason(), req.note());
    }
}
```

Record, enum và interface lồng nhau **luôn ngầm định là `static`**, dù không ghi. Chúng không bao giờ giữ object lớp ngoài, nên Jackson tạo được chúng mà không cần một `AdminOrderController`. Ngược lại, một **class thường** lồng nhau làm DTO mà quên `static` sẽ khiến Jackson báo lỗi kiểu "can only instantiate non-static inner class by using default, no-argument constructor", vì nó không biết lấy object lớp ngoài ở đâu.

Từ Java 16, record, enum và interface cũng khai báo được **cục bộ trong method** (local record), ví dụ record `Keyed` gói tạm dữ liệu trong một pipeline Stream. Chúng cũng ngầm định `static`, nên **không** dùng được biến cục bộ hay `this` của method bao quanh.

**Khi nào tách ra file riêng:** khi `RefundService` (ở tầng khác) cũng nhận `RefundRequest.Reason`, enum đó đã thành một khái niệm của domain, nên chuyển nó ra package domain. Lồng nhau chỉ hợp với thứ thật sự thuộc về lớp ngoài.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều qua được compiler; bẫy đầu tiên thường chỉ lộ ra sau nhiều ngày chạy production.

### 5.1 Inner hoặc anonymous object sống lâu hơn object lớp ngoài

- **Triệu chứng:** heap tăng dần theo số lần thực hiện một chức năng; heap dump có nhiều instance của một class lẽ ra đã chết.
- **Nguyên nhân:** listener, callback, task dạng inner/anonymous class được trao cho thứ sống lâu (singleton, cache, scheduler, thread `static`) và giữ object lớp ngoài qua `this$0` (mục 3.2).
- **Cách phát hiện:** heap dump + "Path to GC Roots" trong Eclipse MAT hoặc IntelliJ; tìm field `this$0` trên đường đi. Biểu đồ heap sau GC tăng dần theo thời gian.
- **Cách sửa:** huỷ đăng ký theo vòng đời (try-with-resources, `@PreDestroy`); dùng static nested class chỉ giữ dữ liệu cần thiết; với cache, dùng thư viện có giới hạn kích thước và thời gian sống.

### 5.2 Class lồng nhau dùng làm DTO thiếu `static`

- **Triệu chứng:** Jackson báo lỗi không tạo được object khi đọc JSON; Hibernate báo không khởi tạo được entity; serialization của Java kéo theo cả object lớp ngoài.
- **Nguyên nhân:** inner class cần object lớp ngoài trong constructor (mục 3.1); thư viện tạo object bằng reflection không có object đó để truyền.
- **Cách phát hiện:** đọc message lỗi có "non-static inner class"; xem constructor bằng `javap -p` có tham số kiểu lớp ngoài.
- **Cách sửa:** thêm `static`, hoặc dùng record (luôn ngầm định `static`).

### 5.3 `this` đổi nghĩa sau khi chuyển anonymous class sang lambda

- **Triệu chứng:** log in ra tên của class bao quanh thay vì tên task; so sánh `equals` hay lên lịch lại `this` cho kết quả sai hoặc không biên dịch.
- **Nguyên nhân:** trong lambda, `this` là object của lớp bao quanh; trong anonymous class là chính anonymous object (mục 3.4).
- **Cách phát hiện:** khi review một thay đổi chuyển anonymous class sang lambda, tìm `this`, `toString()`, `equals(`, `hashCode()` trong thân.
- **Cách sửa:** giữ anonymous class hoặc tách class có tên khi cần trạng thái/định danh riêng.

### 5.4 Thay đổi biến cục bộ "lách" quy tắc effectively final

- **Triệu chứng:** tổng tính bên trong `forEach` hoặc trong callback chạy song song thỉnh thoảng sai, không tái hiện được.
- **Nguyên nhân:** dùng mảng một phần tử (`long[] total = {0}`) hoặc object mutable để cộng dồn từ nhiều thread mà không đồng bộ (mục 3.3).
- **Cách phát hiện:** tìm mẫu `new int[]{0}`, `final long[]` dùng trong lambda; chạy test với `parallelStream` hoặc thread pool nhiều lần.
- **Cách sửa:** dùng `reduce`, `sum`, `Collectors`, hoặc `LongAdder`/`AtomicLong` khi thật sự cần cộng dồn từ nhiều thread.

:::tip Mặc định là `static`
Khi khai báo một class lồng nhau, viết `static` trước, chỉ bỏ đi khi bạn chỉ ra được field nào của object lớp ngoài mà class đó thật sự cần. Quy tắc này (Effective Java, mục 24) loại bỏ gần hết rủi ro rò bộ nhớ và lỗi serialization liên quan tới lớp lồng nhau.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại cách chọn giữa các loại lớp lồng nhau và lambda.

**So sánh bốn loại và lambda:**

| Tiêu chí | Static nested | Inner | Local | Anonymous | Lambda |
|---|---|---|---|---|---|
| Có tên | Có | Có | Có (trong method) | Không | Không |
| Giữ object lớp ngoài | Không | Có (nếu dùng) | Có (nếu dùng, ngữ cảnh không static) | Có (nếu dùng) | Chỉ khi dùng `this` |
| Dùng biến cục bộ | Không | Không | Có (effectively final) | Có (effectively final) | Có (effectively final) |
| Nhiều method, field riêng | Có | Có | Có | Có | Không |
| Tạo từ method `static` | Được | Cần object lớp ngoài | Được (khi đó không giữ gì) | Được (khi đó không giữ gì) | Được |
| Chọn khi | Mặc định | Là một phần của object lớp ngoài, sống ngắn | Class phụ dùng nhiều lần trong một method | Cài đặt tại chỗ có trạng thái | Callback một method |

**Cây quyết định nhanh:**

```text
Cần một class phụ trợ?
├─ Dùng ở nhiều nơi, có ý nghĩa độc lập       → class riêng (file riêng)
└─ Chỉ thuộc về một class
   ├─ Là DTO, enum, Builder, Node             → static nested (record/enum: tự static)
   ├─ Cần trạng thái của MỘT object lớp ngoài
   │   và không sống lâu hơn nó               → inner class (private)
   └─ Cài đặt một interface tại chỗ
       ├─ Functional interface, không trạng thái riêng → lambda
       └─ Nhiều method, có field, abstract class       → anonymous (hoặc class có tên)
Object sẽ được trao cho thứ sống lâu hơn lớp ngoài?
   → không giữ lớp ngoài, và có cách huỷ đăng ký
```

## 7. Góc phỏng vấn

Câu hỏi về lớp lồng nhau thường bắt đầu bằng định nghĩa rồi đi vào rò bộ nhớ và effectively final, để xem bạn hiểu cơ chế hay chỉ thuộc cú pháp.

:::interview "Static nested class khác inner class thế nào? Khi nào dùng loại nào?"
**Ý chính:**

1. Static nested class không gắn với object nào của lớp ngoài; tạo bằng `new Outer.Nested()`, không đọc được field instance của lớp ngoài.
2. Inner class gắn với một object lớp ngoài; compiler truyền object đó vào constructor và (khi cần) lưu trong field ẩn `this$0`; tạo bằng `outer.new Inner()`.
3. Mặc định dùng static nested (Builder, Node, DTO). Chỉ dùng inner khi object lồng nhau là một phần của object lớp ngoài và sống ngắn, ví dụ iterator.

**Điểm cộng:** nêu rủi ro rò bộ nhớ khi inner/anonymous object được giữ bởi thứ sống lâu (listener, cache, scheduler); record, enum, interface lồng nhau luôn ngầm định `static`.

**Câu trả lời bị trừ điểm:** "static nested class chỉ có method static" (sai: nó có thể có field và method instance bình thường).
:::

:::interview "Vì sao biến cục bộ dùng trong lambda phải effectively final? this trong lambda khác anonymous class thế nào?"
**Trả lời theo cơ chế:**

- Biến cục bộ nằm trên stack và mất khi method kết thúc; lambda có thể chạy sau đó, trên thread khác. Compiler **chép giá trị** vào lambda. Nếu cho gán lại, sẽ có hai bản khác nhau gây nhầm lẫn và race condition, nên Java yêu cầu biến không đổi.
- Field của object thì đọc ghi được, vì lambda giữ tham chiếu `this`, không chép field.
- `this` trong lambda là object của lớp bao quanh; trong anonymous class là chính anonymous object. Lambda không có field riêng và chỉ cài đặt được functional interface.

**Câu trả lời bị trừ điểm:** "vì lambda chạy nhanh hơn" hoặc "để compiler tối ưu", không nói tới việc chép giá trị và vòng đời của stack.
:::

## Key takeaways

- Bốn loại lớp lồng nhau: static nested, inner, local, anonymous; chỉ static nested không gắn với object lớp ngoài.
- Inner/anonymous class dùng object lớp ngoài sẽ giữ nó qua `this$0`; trao chúng cho thứ sống lâu là rò bộ nhớ.
- Mặc định viết `static`; record, enum, interface lồng nhau luôn ngầm định `static`.
- Biến cục bộ được bắt phải effectively final vì compiler chép giá trị; cộng dồn đa luồng dùng `reduce` hoặc `LongAdder`.
- `this` trong lambda là object bao quanh, trong anonymous class là chính nó; đọc kỹ trước khi chuyển đổi.
