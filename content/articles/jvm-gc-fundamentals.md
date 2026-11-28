---
id: art-jvm-gc-fundamentals
slug: jvm-gc-fundamentals
title: "Garbage Collection cơ bản: GC root, thế hệ Young/Old và stop-the-world"
summary: "GC xác định object nào là rác ra sao, vì sao heap chia thành Young và Old, minor/major/full GC khác nhau thế nào, stop-the-world là gì và JVM có những bộ thu gom nào."
topic: java
subtopic: "JVM & GC"
level: intermediate
readTimeMin: 31
tags: [gc, gc-root, generational, young-gen, old-gen, stop-the-world, garbage-collector]
updatedAt: 2026-11-27
relatedQuestions: [q-java-33]
relatedArticles: [jvm-memory-and-classloading, jvm-gc-g1-vs-zgc, java-nested-classes]
---

Java không có lệnh `free()`: bạn chỉ tạo object, còn việc dọn dẹp do **garbage collector** (GC, bộ dọn rác) lo. Nhờ vậy cả một nhóm lỗi biến mất, như giải phóng hai lần hay dùng lại vùng nhớ đã giải phóng. Đổi lại xuất hiện những câu hỏi mới: GC biết object nào là rác bằng cách nào, vì sao ứng dụng thỉnh thoảng "đứng hình", và vì sao Java vẫn bị rò rỉ bộ nhớ. Bài này trả lời các câu đó, và là nền để đọc tiếp về G1, ZGC và tinh chỉnh GC.

## 1. Tổng quan: garbage collection là gì và tại sao cần hiểu

Mục này trả lời: GC giải quyết vấn đề gì, nó làm việc theo nguyên tắc nào, và vì sao lập trình viên backend vẫn phải hiểu nó.

### 1.1 Vấn đề cần giải quyết

Sau đợt kiểm thử tải đầu tiên của **ShopNow**, đội có một loạt câu hỏi:

- Heap tăng lên 3 GB trong lúc chạy tải rồi **không giảm** khi tải dừng. Có phải memory leak?
- Một lập trình viên rải `order = null;` khắp nơi và gọi `System.gc()` sau mỗi batch "để giải phóng bộ nhớ". Batch **chậm hơn** hẳn.
- Biểu đồ latency có những gai 300 ms. Log ghi "GC pause". GC dừng ứng dụng để làm gì?
- Một `static Map` dùng làm cache tăng mãi tới khi `OutOfMemoryError`. "Java có GC rồi sao vẫn hết bộ nhớ?"

Bốn câu hỏi trên đều xuất phát từ việc chưa hiểu hai điều: **GC dựa vào đâu** để quyết định thu hồi, và việc thu hồi **tốn cái giá gì**.

### 1.2 Garbage collection là gì

**Garbage collection** là cơ chế của JVM tự tìm những object **không còn được dùng** và thu hồi bộ nhớ của chúng.

"Không còn được dùng" ở đây có định nghĩa rất rõ: object **không thể đi tới được** (unreachable) từ bất kỳ **GC root** nào. GC root là các điểm xuất phát, gồm:

- biến cục bộ của những thread đang chạy;
- field `static`;
- một số tham chiếu đặc biệt bên trong JVM.

**Một hình ảnh để dễ nhớ:** người dọn kho sách của một thư viện. Người này không đi hỏi "cuốn này còn ai cần không". Họ bắt đầu từ các **phiếu mượn đang mở** (GC root), lần ra những cuốn được ghi trên phiếu, rồi những cuốn mà các cuốn đó nhắc tới. Cuốn nào không lần tới được thì bị dọn đi.

Phép so sánh này cho thấy một điều quan trọng: một cuốn sách chẳng ai đọc nhưng vẫn có tên trên phiếu mượn của ai đó (như một cache `static`) sẽ **không bao giờ** bị dọn. Điều phép so sánh chưa thể hiện: trong lúc lần theo, người dọn đôi khi phải yêu cầu tất cả **đứng yên** (gọi là stop-the-world).

```text
 GC root (stack, static)          Heap
   order ----------------> [Order] ---> [Customer]      còn sống
   CACHE (static) -------> [Map] ---> [Product] ...     còn sống (dù không ai dùng)
                           [Cart] ---> [CartLine]       không ai trỏ tới -> rác
                           [A] <---> [B]                vòng tham chiếu, không từ root -> rác
```

Java xét **khả năng đi tới được** (reachability), chứ không đếm số tham chiếu trỏ vào. Vì vậy hai object trỏ vòng vào nhau, mà không có đường nào từ root dẫn tới, vẫn bị thu hồi.

### 1.3 Dùng để làm gì

Hiểu GC giúp bạn làm được bốn việc:

- **Đọc biểu đồ heap đúng:** đường hình răng cưa là bình thường; đường **đáy** cứ tăng dần mới đáng lo.
- **Giải thích những đợt độ trễ tăng vọt** do stop-the-world.
- **Tìm rò rỉ bộ nhớ:** những object không còn dùng nhưng vẫn đi tới được từ root.
- **Viết code tạo ít rác** ở đoạn chạy nhiều, và chọn bộ thu gom phù hợp.

### 1.4 Vì sao Java dùng GC (và các cách quản lý bộ nhớ khác)

| Cách quản lý bộ nhớ | Ưu điểm | Nhược điểm | Ví dụ |
|---|---|---|---|
| Thủ công (`malloc`/`free`) | Kiểm soát tuyệt đối, không pause | Rò rỉ, giải phóng hai lần, dùng vùng đã giải phóng | C |
| Đếm tham chiếu | Thu hồi ngay khi hết tham chiếu | Không thu hồi được vòng tham chiếu, tốn chi phí mỗi lần gán | Python (kèm bộ phát hiện vòng), Swift |
| Ownership lúc biên dịch | Không pause, ít rò rỉ | Học khó, code phức tạp hơn | Rust |
| **Tracing GC** | Lập trình viên không phải quản lý, xử lý được vòng | Tốn CPU, có thể có pause, cần dư bộ nhớ | Java, Go, C# |

**Khi nào cần đặc biệt để ý tới GC:**

- Service có SLO latency chặt (p99 dưới 100 ms): pause của GC có thể là thủ phạm.
- Heap rất lớn (hàng chục GB) hoặc tốc độ tạo object rất cao.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Bộ nhớ JVM và class loading](jvm-memory-and-classloading).

- **Mục 2**: thuật ngữ (GC root, Eden, Survivor, promotion, stop-the-world...).
- **Mục 3**: GC tìm object sống thế nào; ba thuật toán cơ bản; vì sao chia thế hệ; vòng đời một object.
- **Mục 4**: quan sát GC trên service của ShopNow, đọc log đơn giản.
- **Mục 5–6**: các hiểu lầm phổ biến; so sánh các bộ thu gom.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được vì sao một object bị hay không bị thu hồi, đọc được một dòng GC log, và biết khi nào chuyển sang bài G1 vs ZGC để đào sâu.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong bài này và bài G1 vs ZGC.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **GC root** | Điểm bắt đầu lần theo: biến cục bộ của thread đang chạy, field `static`, thread đang sống, tham chiếu JNI | `static Map CACHE` |
| **Reachable / live** | Đi tới được từ một GC root | `Order` đang xử lý |
| **Garbage** | Không đi tới được từ root nào | `Cart` của request đã xong |
| **Young generation** | Vùng chứa object mới tạo, gồm Eden và hai Survivor | DTO của request |
| **Eden** | Nơi object mới được cấp phát | `new OrderDto()` |
| **Survivor (S0, S1)** | Nơi chứa object còn sống sau vài lần GC Young | Session đang mở |
| **Old (Tenured) generation** | Vùng chứa object sống lâu | Cache sản phẩm |
| **Promotion** | Chuyển object từ Young sang Old | Sản phẩm vừa vào cache |
| **Minor GC** | Thu gom vùng Young | Xảy ra vài giây một lần |
| **Major / Full GC** | Thu gom Old / toàn bộ heap | Hiếm, thường lâu hơn |
| **Stop-the-world (STW)** | Pha GC dừng mọi thread ứng dụng | "GC pause 40 ms" |
| **TLAB** | Thread-Local Allocation Buffer: vùng Eden riêng mỗi thread để cấp phát không cần khoá | Cấp phát chỉ là tăng một con trỏ |

**Mô hình tư duy:** GC không đi "tìm rác". Nó **tìm những gì còn sống**, và mọi thứ còn lại mặc nhiên là rác.

Từ đó có một hệ quả quan trọng: với các thuật toán sao chép dùng cho vùng chứa object mới, chi phí phụ thuộc chủ yếu vào **lượng object còn sống**, không phải lượng rác. Ứng dụng tạo nhiều object chết sớm thì dọn rất rẻ; ứng dụng giữ nhiều object sống lâu thì GC tốn kém hơn.

## 3. Cơ chế hoạt động

Mục này đi từ nguyên tắc chung (đánh dấu object sống) tới cách JVM tổ chức heap để làm việc đó hiệu quả.

### 3.1 Đánh dấu object sống

Những bộ thu gom dựa trên việc lần theo tham chiếu (gọi là **tracing GC**) đều bắt đầu bằng pha **mark** (đánh dấu):

1. Lấy danh sách GC root: biến cục bộ trên stack của mọi thread, field `static` của các class đã nạp, và các tham chiếu đặc biệt của JVM.
2. Từ mỗi root, đi theo các tham chiếu và đánh dấu mọi object gặp được là "sống".
3. Object đã đánh dấu thì không đi vào lần nữa, nhờ vậy vòng tham chiếu không gây lặp vô hạn.
4. Khi không còn đường nào để đi, mọi object chưa được đánh dấu là rác.

Muốn bước 1 và 2 cho kết quả đúng, đồ thị các object không được thay đổi tuỳ tiện trong lúc đang lần theo. Cách đơn giản nhất là **dừng mọi thread ứng dụng**, gọi là **stop-the-world**. Thread được dừng tại các **safepoint**, tức những điểm mà JVM nắm được chính xác trạng thái của thread. Các bộ GC hiện đại làm phần lớn việc đánh dấu **song song với ứng dụng**, chỉ dừng ngắn ở một vài thời điểm.

#### Safepoint hoạt động thế nào

1. Lúc biên dịch, JIT chèn vào mã máy các điểm kiểm tra (**safepoint poll**), ví dụ ở chỗ kết thúc method và ở cuối mỗi vòng lặp.
2. Khi GC cần dừng ứng dụng, JVM bật một cờ.
3. Mỗi thread chạy tới điểm kiểm tra gần nhất, thấy cờ thì tự dừng.
4. Thread đang chạy code native hoặc đang chờ I/O được coi là đã an toàn.

Vì vậy một lần dừng gồm **hai phần thời gian**:

| Phần | Là gì |
|---|---|
| **Time to safepoint** | Chờ cho tới khi mọi thread đã dừng |
| Thời gian GC làm việc | GC thực hiện công việc của nó |

Ở các JVM cũ, một vòng lặp đếm rất dài có thể không có điểm kiểm tra nào bên trong, làm mọi thread khác phải chờ nó chạy xong. Từ JDK 10, trình biên dịch C2 có thể chia nhỏ những vòng lặp như vậy để chèn điểm kiểm tra.

Khi thời gian dừng đo được dài mà log GC lại cho thấy GC làm việc rất nhanh, hãy bật `-Xlog:safepoint` để xem riêng thời gian chờ tới safepoint.

#### Đánh dấu song song với ứng dụng: ba màu

Để mô tả việc đánh dấu trong khi ứng dụng vẫn chạy, người ta dùng ba màu:

| Màu | Nghĩa là |
|---|---|
| **Trắng** | GC chưa gặp object này |
| **Xám** | Đã gặp, nhưng chưa xét hết các tham chiếu bên trong nó |
| **Đen** | Đã gặp và đã xét xong |

Chạy song song sinh ra một mối nguy:

1. Ứng dụng gán một object **trắng** vào field của một object **đen**.
2. Rồi xoá đường tham chiếu cũ, vốn là đường duy nhất để GC tìm ra object trắng đó.
3. GC không xét lại object đen, nên không bao giờ thấy object trắng. Một object **đang được dùng** sẽ bị thu hồi nhầm.

Để ngăn điều này, JVM chèn **barrier** (một đoạn code nhỏ chạy kèm) vào những lần ghi hoặc đọc tham chiếu:

- **G1** ghi lại giá trị **cũ** trước khi nó bị ghi đè trong lúc đang đánh dấu (kỹ thuật snapshot-at-the-beginning).
- **ZGC** kiểm tra tham chiếu ở **mỗi lần đọc** (gọi là load barrier).

Barrier là cái giá ứng dụng phải trả thường xuyên, để đổi lấy thời gian dừng ngắn.

### 3.2 Ba cách thu hồi

Đã biết object nào còn sống, câu hỏi tiếp theo là lấy lại bộ nhớ bằng cách nào. Có ba cách cơ bản:

| Thuật toán | Cách làm | Ưu điểm | Nhược điểm |
|---|---|---|---|
| **Mark-sweep** | Ghi nhận chỗ của object chết là chỗ trống | Không phải di chuyển object | **Phân mảnh:** còn lại nhiều khoảng trống nhỏ rời rạc |
| **Mark-compact** | Dồn các object sống về một phía | Hết phân mảnh | Phải di chuyển object và cập nhật mọi tham chiếu tới chúng |
| **Copying** | Chép object sống sang một vùng trống, rồi coi cả vùng cũ là trống | Rất nhanh khi còn ít object sống, không phân mảnh | Cần sẵn thêm một vùng trống |

Sơ đồ dưới minh hoạ cùng một vùng nhớ qua từng cách:

```text
 Trước:      [A][x][B][x][x][C][x]     x = rác
 Sweep:      [A][ ][B][ ][ ][C][ ]     trống rời rạc
 Compact:    [A][B][C][ ][ ][ ][ ]     dồn lại
 Copy:       vùng 1 [A][x][B][x][C]  ->  vùng 2 [A][B][C]   (vùng 1 bỏ trống hoàn toàn)
```

Không thuật toán nào tốt trong mọi trường hợp, nên JVM dùng **thuật toán khác nhau cho những vùng khác nhau** của heap.

### 3.3 Vì sao chia thế hệ

Quan sát ở phần lớn ứng dụng cho thấy: **đa số object chết rất sớm**. Điều này được gọi là **weak generational hypothesis**. Ví dụ, một request đặt hàng tạo hàng trăm object (DTO, chuỗi, list tạm), và gần như tất cả thành rác ngay khi request xong. Chỉ một số ít sống lâu, như cache, cấu hình, connection pool.

JVM tận dụng điều đó bằng cách chia heap thành các **thế hệ** (generation):

```text
 +-------------------------- Heap --------------------------+
 |  Young generation                 |  Old generation       |
 |  +--------+------+------+         |                       |
 |  |  Eden  |  S0  |  S1  |         |  object sống lâu      |
 |  +--------+------+------+         |                       |
 +----------------------------------------------------------+
   thu gom thường xuyên bằng copying    thu gom hiếm, tốn hơn
```

Mỗi vùng được xử lý theo đặc điểm của nó:

| Vùng | Chứa chủ yếu | Cách thu gom | Tần suất |
|---|---|---|---|
| **Young** (gồm Eden và hai vùng Survivor S0, S1) | Rác | **Copying:** chỉ chép số ít object còn sống, bỏ phần còn lại. Rất rẻ | Thường xuyên |
| **Old** | Object còn sống | Chủ yếu dựa vào đánh dấu rồi dọn hoặc dồn lại; chép toàn bộ sẽ tốn | Hiếm hơn |

Với bộ thu gom G1, các vùng này không phải những khối liền nhau như hình vẽ, mà gồm nhiều **region** nhỏ; ý tưởng chia thế hệ vẫn giữ nguyên (xem bài G1 vs ZGC).

### 3.4 Vòng đời của một object

Hãy theo dõi hai object trong ShopNow: một `CartLine` chỉ dùng trong một request, và một `Product` nằm trong cache.

1. **Cấp phát.** `new CartLine(...)` thường được cấp trong Eden, qua **TLAB** (phần Eden dành riêng cho thread). Việc cấp phát chỉ là tăng một con trỏ, không cần khoá, nên rất nhanh.
2. **Eden đầy thì có minor GC.** JVM dừng ứng dụng (thường vài ms tới vài chục ms), chép những object còn sống từ Eden và vùng Survivor đang dùng sang vùng Survivor còn lại, và tăng **tuổi** của chúng thêm 1. Sau đó toàn bộ Eden được coi là trống.
3. **`CartLine` biến mất.** Request đã xong, không còn gì trỏ tới nó, nên nó **không được chép**. GC gần như không tốn công gì cho nó.
4. **`Product` được đưa lên Old.** Nó nằm trong cache nên sống qua nhiều lần minor GC. Khi tuổi đạt ngưỡng (tối đa 15, chỉnh bằng `-XX:MaxTenuringThreshold`), hoặc Survivor hết chỗ, nó được **promote** (chuyển) lên Old.
5. **Old đầy dần.** Tới lúc cần, JVM thu gom vùng Old. Việc này tốn hơn nhiều vì Old chứa nhiều object còn sống. G1 và ZGC làm phần lớn việc này song song với ứng dụng.

#### Tham chiếu từ Old sang Young

Giả sử một object trong Old trỏ tới một object trong Young. Minor GC phải biết điều này, nếu không sẽ thu hồi nhầm object Young. Quét toàn bộ Old để tìm thì quá tốn. Vì vậy mỗi khi code gán tham chiếu, một **write barrier** ghi nhận những vùng có tham chiếu như vậy vào cấu trúc gọi là **card table**. Minor GC chỉ cần xét những vùng đã được ghi nhận.

#### Ba chi tiết giải thích các hiện tượng trong log GC

**TLAB** (Thread-Local Allocation Buffer). Mỗi thread được cấp một mảnh Eden riêng, và cấp phát bằng cách tăng con trỏ trong mảnh đó. Hết mảnh thì xin mảnh mới (bước này cần đồng bộ, nhưng hiếm xảy ra). Object quá lớn so với TLAB được cấp thẳng ngoài TLAB. Riêng với G1, object có kích thước từ **nửa region** trở lên, gọi là **humongous object**, được cấp thẳng vào các region liền nhau, không đi qua Eden. Vì vậy chúng không được hưởng lợi thế "chết sớm thì dọn rẻ" theo cách thông thường.

**Promote sớm** (premature promotion). Nếu sau một lần minor GC, Survivor không đủ chỗ cho các object còn sống, phần tràn ra được đưa thẳng lên Old dù còn rất "trẻ". Ví dụ, một đợt xuất báo cáo lớn tạo nhiều object tạm; chúng lọt lên Old và chỉ được dọn ở lần thu gom Old, làm Old đầy nhanh hơn dự kiến. JVM cũng tự điều chỉnh ngưỡng tuổi theo mức đầy của Survivor, nên trong log hay thấy ngưỡng thật nhỏ hơn 15.

**Chi phí minor GC phụ thuộc chủ yếu vào số object còn sống**, không tỉ lệ thuận với kích thước Eden. Tăng Eden làm minor GC thưa hơn, trong khi mỗi lần không tốn thêm nhiều, miễn là tỉ lệ object sống vẫn thấp. Đó là lý do ứng dụng tạo nhiều rác nhưng ít object sống lâu thường chạy tốt khi Young lớn.

### 3.5 Các bộ thu gom trong OpenJDK

| Bộ thu gom | Đặc điểm chính | Mặc định khi |
|---|---|---|
| **Serial** | Một thread, dừng toàn bộ | Máy nhỏ (dưới 2 CPU hoặc dưới khoảng 1,8 GB) |
| **Parallel** | Nhiều thread, dừng toàn bộ, tối ưu throughput | Không (trước JDK 9 là mặc định) |
| **G1** | Chia heap thành region, nhắm mục tiêu pause | Mặc định từ JDK 9 |
| **ZGC** | Gần như mọi việc chạy song song, pause dưới 1 ms | Bật bằng `-XX:+UseZGC` |
| **Shenandoah** | Pause thấp, song song (Red Hat phát triển) | Tuỳ bản phân phối JDK |

Hai cột cần phân biệt khi đọc bảng: "dừng toàn bộ" nghĩa là ứng dụng phải đứng yên trong suốt lúc GC làm việc, còn "song song" nghĩa là phần lớn việc được làm trong khi ứng dụng vẫn chạy. Cách hoạt động của G1, ZGC, cách đọc log và tinh chỉnh được trình bày trong bài G1 vs ZGC.

### 3.6 Bốn loại tham chiếu

GC chỉ thu hồi thứ không còn đi tới được. Tuy nhiên, Java cho phép đánh dấu một số đường tham chiếu là **yếu hơn bình thường**, và GC được phép bỏ qua chúng:

| Loại | Khi object chỉ còn được trỏ tới bằng loại này | Dùng cho |
|---|---|---|
| **Strong** (mặc định) | Không bị thu hồi | Mọi biến và field thông thường |
| `SoftReference` | Có thể bị thu hồi khi heap **cần chỗ**; bảo đảm được xử lý trước khi JVM ném `OutOfMemoryError` | Cache nhạy với bộ nhớ (ít dùng) |
| `WeakReference` | Bị thu hồi khi **GC xét tới** nó | Gắn thông tin phụ vào object mà không giữ object sống (`WeakHashMap`) |
| `PhantomReference` | Không lấy lại được object; chỉ dùng để **được báo** khi object đã bị GC xử lý | Dọn tài nguyên native (`java.lang.ref.Cleaner`) |

Ba hệ quả trong thực tế:

**1. Cache bằng `SoftReference` rất khó đoán.** Thời điểm bị thu hồi phụ thuộc vào mức căng của heap và tham số `-XX:SoftRefLRUPolicyMSPerMB`. Khi heap gần đầy, GC có thể xoá rất nhiều mục cache cùng lúc, khiến tải dồn xuống database đúng lúc hệ thống đang khó khăn. Cache có giới hạn kích thước rõ ràng (Caffeine) dễ kiểm soát hơn.

**2. `WeakHashMap` chỉ yếu ở key, không yếu ở value.** Nếu value trỏ ngược lại key của nó, key sẽ bị giữ sống mãi, và entry không bao giờ được dọn.

**3. Đừng dùng `finalize()`.** Đây là cách cũ để dọn tài nguyên. Từ JDK 18 (JEP 421), nó bị đánh dấu sẽ loại bỏ. Nó làm object sống thêm ít nhất một chu kỳ GC, chạy không đúng lúc bạn mong, và có thể không bao giờ chạy. Hãy dùng try-with-resources; `Cleaner` chỉ là phương án dự phòng.

## 4. Sử dụng trong thực tế

Phần này quan sát GC trên order service của ShopNow và trả lời các câu hỏi ở mục 1.1.

### 4.1 Biết JVM đang dùng GC nào

Trước khi phân tích, cần biết JVM đang dùng bộ thu gom nào, vì JVM tự chọn theo tài nguyên máy. Các lệnh dưới đây in ra những cờ JVM đã chọn, gồm cả loại GC và kích thước heap:

```bash
java -XX:+PrintCommandLineFlags -version
# -XX:InitialHeapSize=... -XX:MaxHeapSize=... -XX:+UseG1GC ...

jcmd <pid> VM.flags | tr ' ' '\n' | grep -E 'Use.*GC|MaxHeapSize'   # với JVM đang chạy
```

Trong container nhỏ, kết quả có thể là `UseSerialGC`: lý do một số service bị pause dài bất ngờ trên môi trường test.

### 4.2 Bật và đọc GC log đơn giản

Bật log GC (JDK 9+):

```bash
java -Xlog:gc:file=/logs/gc.log:time,uptime -jar order-service.jar
```

Một vài dòng thực tế (G1):

```text
[2026-11-12T10:15:02.114+0700][35.120s] GC(12) Pause Young (Normal) (G1 Evacuation Pause) 412M->96M(1024M) 8.731ms
[2026-11-12T10:15:09.870+0700][42.876s] GC(13) Pause Young (Normal) (G1 Evacuation Pause) 420M->101M(1024M) 9.102ms
```

Tách dòng đầu tiên thành từng phần:

| Phần trong log | Ý nghĩa |
|---|---|
| `GC(12)` | Lần GC có số thứ tự 12 |
| `Pause Young (Normal)` | Thu gom vùng Young, có dừng ứng dụng |
| `412M->96M` | Heap dùng 412 MB trước GC, còn 96 MB sau GC |
| `(1024M)` | Kích thước heap hiện tại |
| `8.731ms` | Ứng dụng dừng khoảng 8,7 ms |

Hai con số cần theo dõi:

- **Mức heap sau GC** (96 MB, 101 MB). Đường đáy này ổn định là bình thường. Nếu nó **tăng dần qua nhiều giờ** thì có thể đang rò rỉ. Lưu ý: sau một lần thu gom Young, con số này còn gồm cả rác đang nằm trong Old chưa được dọn, nên xu hướng đáng tin nhất là mức heap sau các lần dọn Old.
- **Thời gian dừng:** so với mức độ trễ tối đa mà API được phép.

Với Spring Boot Actuator, các metric tương ứng là `jvm.gc.pause`, `jvm.memory.used` và `jvm.gc.live.data.size`.

### 4.3 Trả lời các câu hỏi của ShopNow

#### Câu 1: Heap không giảm sau khi hết tải, có phải rò rỉ?

Chưa chắc. JVM thường **giữ lại** phần heap đã xin của hệ điều hành để dùng tiếp, thay vì trả lại ngay. Hãy nhìn mức heap **đang dùng sau GC**, không nhìn mức heap đã được cấp. (Từ JDK 12, G1 có thể trả bớt bộ nhớ khi ứng dụng rảnh nếu bạn cấu hình `G1PeriodicGCInterval`.)

#### Câu 2: Gán `null` và gọi `System.gc()` có giúp không?

Không. Gán `null` cho biến cục bộ gần như không có tác dụng: JVM tự biết biến nào không còn được dùng. Còn `System.gc()` mặc định yêu cầu một lần **Full GC**, làm ứng dụng dừng lâu hơn nhiều so với việc để JVM tự quyết định. Đoạn code dưới đây là ví dụ nên xoá:

```java
for (List<Order> batch : batches) {
    process(batch);
    batch = null;          // vô ích: batch là biến cục bộ, vòng lặp sau tự bỏ tham chiếu
    System.gc();           // có hại: buộc Full GC sau mỗi batch
}
```

Gán `null` chỉ có ý nghĩa với tham chiếu **sống lâu** mà bạn không còn cần, ví dụ field của một object sống lâu, hay một ô trong cấu trúc dữ liệu bạn tự quản lý.

#### Câu 3: Gai độ trễ 300 ms do đâu?

Đó là thời gian ứng dụng bị dừng để GC làm việc (mục 3.1). Mở log GC ở đúng thời điểm đó để biết lần dừng thuộc loại nào và mất bao lâu; mục 4.5 chỉ cách đọc chi tiết.

#### Câu 4: Có GC rồi sao cache `static` vẫn gây `OutOfMemoryError`?

Vì field `static` là một GC root. Mọi thứ cache đang giữ đều luôn **đi tới được**, nên GC không được phép thu hồi, kể cả khi chẳng ai dùng tới. GC biết thứ gì không đi tới được, nhưng không biết thứ gì bạn "không còn cần". Cách sửa là giới hạn cả kích thước lẫn thời gian sống của cache:

```java
// Sai: lớn mãi
private static final Map<Sku, Product> CACHE = new ConcurrentHashMap<>();

// Đúng: có giới hạn và hết hạn (Caffeine)
private final Cache<Sku, Product> cache = Caffeine.newBuilder()
        .maximumSize(100_000)
        .expireAfterWrite(Duration.ofMinutes(30))
        .build();
```

### 4.4 Tìm thứ đang chiếm heap bằng heap dump

Khi mức heap sau GC tăng dần (mục 4.2), hoặc service bị `OutOfMemoryError`, cần trả lời hai câu hỏi: **object nào** đang chiếm chỗ, và **cái gì** đang giữ chúng. **Heap dump** là bản chụp toàn bộ heap, giúp trả lời cả hai. Nên cấu hình sẵn để JVM tự ghi heap dump khi hết bộ nhớ:

```bash
java -XX:+HeapDumpOnOutOfMemoryError \
     -XX:HeapDumpPath=/dumps/order-service.hprof \
     -jar order-service.jar
```

Với service còn đang chạy (leak đang tích tụ), lấy dump chủ động:

```bash
jcmd <pid> GC.heap_dump /dumps/order-service-$(date +%H%M).hprof   # mặc định chỉ lấy object còn sống
```

Đọc dump bằng Eclipse MAT (Memory Analyzer) theo ba bước:

1. **Leak Suspects report**: MAT tự chỉ ra nhóm object chiếm tỉ lệ lớn bất thường, ví dụ "một instance `ConcurrentHashMap` được giữ bởi `ProductService.CACHE` chiếm 71% heap".
2. **Dominator tree**: sắp các object theo **retained size**, tức lượng bộ nhớ sẽ được giải phóng nếu object đó bị thu hồi. Khác với **shallow size** (kích thước của riêng object): một `HashMap` có shallow size vài chục byte nhưng retained size hàng GB.
3. **Path to GC roots** của object nghi vấn (bỏ qua tham chiếu yếu): cho thấy chuỗi tham chiếu từ root (field `static`, thread đang chạy) tới object, tức câu trả lời cho "vì sao nó không được thu hồi".

Các lưu ý vận hành:

- Ghi heap dump **dừng ứng dụng** trong lúc ghi, có thể hàng chục giây với heap vài GB; đưa pod ra khỏi load balancer trước khi lấy dump chủ động.
- File dump có kích thước xấp xỉ heap đang dùng, và **chứa dữ liệu thật** (email, số điện thoại, token): lưu ở nơi có kiểm soát truy cập, xoá sau khi phân tích.
- Trong Kubernetes, `HeapDumpPath` phải trỏ tới volume còn tồn tại sau khi container bị khởi động lại, nếu không dump mất cùng container.

### 4.5 GC log đầy đủ cho production

Cấu hình ở mục 4.2 đủ để xem nhanh. Trên production nên ghi chi tiết hơn, và **xoay vòng file** (ghi sang file mới, xoá file cũ) để log không làm đầy ổ đĩa:

```bash
java -Xlog:gc*,safepoint:file=/logs/gc.log:time,uptime,level,tags:filecount=10,filesize=20m \
     -jar order-service.jar
```

`gc*` gồm mọi thẻ con của GC (heap, phases, ergonomics...), `safepoint` thêm thời gian dừng ứng dụng thật. Chi phí ghi log này rất nhỏ so với giá trị khi điều tra sự cố. Một lần minor GC của G1 với cấu hình này hiện ra kèm phân rã theo vùng:

```text
[35.120s][info][gc,start    ] GC(12) Pause Young (Normal) (G1 Evacuation Pause)
[35.121s][info][gc,heap     ] GC(12) Eden regions: 79->0(80)
[35.121s][info][gc,heap     ] GC(12) Survivor regions: 4->5(10)
[35.121s][info][gc,heap     ] GC(12) Old regions: 18->19
[35.121s][info][gc,heap     ] GC(12) Humongous regions: 2->2
[35.129s][info][gc          ] GC(12) Pause Young (Normal) (G1 Evacuation Pause) 412M->96M(1024M) 8.731ms
[35.129s][info][safepoint   ] Safepoint "G1CollectForAllocation", Time since last: 7745120931 ns, Reaching safepoint: 121405 ns, At safepoint: 8892310 ns, Total: 9013715 ns
```

Cách đọc:

1. **Eden 79 → 0**: toàn bộ Eden được dọn sạch như mục 3.4 mô tả; số trong ngoặc (80) là kích thước Eden G1 chọn cho chu kỳ tới.
2. **Old 18 → 19**: một region được promote lên Old trong lần này. Old tăng đều sau mỗi minor GC mà không bao giờ giảm qua các chu kỳ thu gom Old là dấu hiệu leak hoặc cache quá lớn.
3. **Humongous 2 → 2**: có object rất lớn (mục 3.4); con số tăng liên tục cho thấy code tạo mảng hoặc chuỗi khổng lồ thường xuyên (ví dụ đọc cả file CSV vào một `String`).
4. **Reaching safepoint 0,12 ms**, thời gian tại safepoint 8,9 ms: thời gian dừng gần như toàn bộ là việc của GC; nếu "Reaching safepoint" lớn, vấn đề nằm ở code ứng dụng chậm tới điểm dừng.

Công cụ như GCeasy hoặc GCViewer đọc file log này và vẽ biểu đồ heap sau GC, phân bố thời gian pause, tốc độ cấp phát, giúp nhìn xu hướng qua nhiều giờ thay vì đọc từng dòng.

### 4.6 Giảm lượng rác trên đường đi nóng

GC rẻ với object chết trẻ, nhưng không miễn phí: tốc độ cấp phát cao làm minor GC dày hơn. Trước khi đổi cấu hình GC, đo xem code cấp phát bao nhiêu. JFR (bài Chẩn đoán JVM production) ghi lại sự kiện cấp phát kèm stack trace; một bản ghi 60 giây của order service cho thấy 40% lượng cấp phát đến từ một chỗ:

```java
// Mỗi request tạo một ObjectMapper mới: đắt cả khi tạo lẫn rác sinh ra
String toJson(Order order) throws JsonProcessingException {
    return new ObjectMapper().writeValueAsString(order);
}
```

`ObjectMapper` an toàn khi nhiều thread cùng dùng (sau khi đã cấu hình xong), và được thiết kế để **dùng chung**. Tạo mới mỗi lần vừa tốn CPU vừa sinh thêm nhiều object. Chỉ cần dùng bean `ObjectMapper` mà Spring Boot cấu hình sẵn, đưa vào qua constructor.

Các nguồn rác hay gặp khác ở đoạn code chạy nhiều:

- ghép chuỗi để ghi log ở một mức đang tắt (hãy dùng tham số `{}` của SLF4J);
- boxing trong vòng lặp lớn (xem bài Kiểu dữ liệu);
- `String.format` trong đoạn code được gọi hàng triệu lần.

**Kiểm chứng sau khi sửa:** ở cùng một mức tải, so sánh metric `jvm.gc.memory.allocated` (lượng bộ nhớ được cấp phát) và tần suất `jvm.gc.pause` trước và sau.

## 5. Bẫy thường gặp và sự cố

Các hiểu lầm dưới đây rất phổ biến, kể cả với người đã làm Java vài năm.

### 5.1 Gọi `System.gc()` trong code

- **Triệu chứng:** định kỳ có những lần dừng dài, thông lượng giảm.
- **Nguyên nhân:** mặc định, mỗi lời gọi yêu cầu JVM chạy Full GC.
- **Cách phát hiện:** log GC ghi nguyên nhân là `System.gc()`.
- **Cách sửa:** xoá lời gọi và để JVM tự chọn thời điểm. Nếu lời gọi nằm trong thư viện bạn không sửa được, có hai cờ để cân nhắc: `-XX:+ExplicitGCInvokesConcurrent` (với G1, chuyển thành một chu kỳ chạy song song), hoặc `-XX:+DisableExplicitGC` (bỏ qua lời gọi). Dùng cờ thứ hai cần cẩn thận, vì cơ chế giải phóng direct memory của JDK có lúc dựa vào `System.gc()`.

### 5.2 Dựa vào `finalize()`

- **Triệu chứng:** tài nguyên như file, kết nối không được đóng kịp thời; object sống lâu hơn dự kiến.
- **Nguyên nhân:** không biết `finalize()` chạy lúc nào, thậm chí có thể không chạy, và nó làm object phải qua thêm một chu kỳ GC. Nó bị deprecated từ Java 9, và từ Java 18 (JEP 421) được đánh dấu sẽ gỡ bỏ.
- **Cách phát hiện:** tìm các method override `finalize()` trong code, để ý cảnh báo của compiler.
- **Cách sửa:** đóng tài nguyên bằng try-with-resources; chỉ dùng `Cleaner` cho trường hợp đặc biệt.

### 5.3 Nhầm "heap dùng nhiều" với "leak"

- **Triệu chứng:** hệ thống báo động "rò rỉ" chỉ vì heap lên tới 80%.
- **Nguyên nhân:** giữa hai lần GC, heap dùng nhiều là chuyện bình thường, nên biểu đồ có hình răng cưa.
- **Cách phát hiện:** vẽ mức heap **sau GC** theo thời gian, nhất là sau các lần dọn Old.
- **Cách sửa:** đặt cảnh báo theo đường đó. Chỉ khi đường đáy cứ tăng dần mới là dấu hiệu rò rỉ.

### 5.4 Tạo object lớn và sống trung bình

- **Triệu chứng:** minor GC ngày càng lâu, Old đầy nhanh.
- **Nguyên nhân:** có những object sống đủ lâu để qua vài lần minor GC (bị chép qua chép lại), rồi chuyển lên Old và chết ở đó, phải đợi lần thu gom Old mới được dọn. Ví dụ: nạp 1 triệu dòng vào một `List` rồi xử lý trong vài phút.
- **Cách phát hiện:** log GC cho thấy Old tăng nhanh trong lúc job chạy; đối chiếu với thời điểm của các job xử lý dữ liệu lớn.
- **Cách sửa:** xử lý theo lô nhỏ hoặc theo dòng (stream), để object chết ngay trong Young.

:::pitfall GC không cứu được tham chiếu bị quên
GC chỉ thu hồi những object không còn đi tới được. Những thứ sau đều giữ object sống mãi: listener quên huỷ đăng ký, `ThreadLocal` không được `remove()` trên thread của pool, collection `static` chỉ thêm vào mà không bao giờ xoá.

Rò rỉ bộ nhớ trong Java thường là câu chuyện về "một tham chiếu mà không ai nhớ là mình còn giữ".
:::

## 6. Trade-off, so sánh và khi nào không dùng

Bộ thu gom nào cũng phải đánh đổi giữa ba mục tiêu:

| Mục tiêu | Ý nghĩa | Ai quan tâm nhất |
|---|---|---|
| **Throughput** | Tỉ lệ thời gian CPU dành cho code ứng dụng thay vì cho GC | Batch job, ETL |
| **Latency** | Mỗi lần dừng dài bao lâu, có ổn định không | API, giao dịch cần phản hồi nhanh |
| **Footprint** | Bộ nhớ GC cần thêm | Container bị giới hạn RAM |

Cải thiện mục tiêu này thường phải trả giá ở mục tiêu khác. Gợi ý lựa chọn ban đầu:

| Nhu cầu | Bắt đầu với |
|---|---|
| Service REST thông thường | G1 (mặc định) |
| Yêu cầu độ trễ rất chặt, heap lớn | ZGC (xem bài G1 vs ZGC) |
| Batch chỉ cần xong nhanh nhất | Parallel |
| Container rất nhỏ, ứng dụng nhỏ | Serial (thường JVM tự chọn) |

Trước khi đổi bộ thu gom, hãy thử hai việc: **giảm lượng rác** từ code (bỏ bớt object trung gian không cần ở đoạn chạy nhiều), và đặt kích thước heap hợp lý. Hai việc này thường hiệu quả hơn đổi bộ GC.

## 7. Góc phỏng vấn

Câu hỏi GC cơ bản kiểm tra bạn hiểu nguyên lý reachability và mô hình thế hệ, trước khi đi tới G1/ZGC.

:::interview "GC xác định object nào là rác thế nào?"
**Cách GC làm:**

1. Bắt đầu từ các GC root: biến cục bộ trên stack của thread, field `static`, thread đang sống, tham chiếu JNI.
2. Lần theo tham chiếu, đánh dấu mọi object đi tới được là còn sống.
3. Phần còn lại là rác.

**Nói thêm:** Java không đếm tham chiếu, nên vòng tham chiếu vẫn được thu hồi. Ngược lại, object không còn dùng nhưng vẫn được trỏ tới từ root (như trong cache `static`) sẽ không bao giờ bị thu hồi, và đó là rò rỉ bộ nhớ.

**Câu trả lời bị trừ điểm:** nói "object hết tham chiếu là bị xoá ngay".
:::

:::interview "Vì sao heap chia Young và Old? Minor GC và Full GC khác nhau thế nào?"
**Lý do chia:** đa số object chết sớm (weak generational hypothesis).

- Young được thu gom thường xuyên bằng cách sao chép; chỉ chép số ít object còn sống nên rẻ.
- Object sống đủ lâu được chuyển lên Old.

**So sánh:** minor GC chỉ dọn Young và dừng ngắn; major hoặc full GC xử lý Old hoặc cả heap, tốn hơn nhiều.

**Điểm cộng:** nhắc TLAB, card table, và việc G1, ZGC làm phần lớn công việc với Old song song với ứng dụng.
:::

## Key takeaways

- GC tìm object còn sống bằng cách lần theo tham chiếu từ GC root; phần không đi tới được là rác, kể cả vòng tham chiếu.
- Chi phí GC tỉ lệ với lượng object còn sống, không phải lượng rác.
- Đa số object chết trẻ nên heap chia Young (copying, thu gom thường xuyên) và Old (thu gom hiếm, tốn hơn).
- Stop-the-world dừng mọi thread ứng dụng; GC hiện đại làm phần lớn việc song song và chỉ dừng ngắn.
- Không gọi `System.gc()`, không dựa vào `finalize()`; theo dõi heap sau GC để phát hiện leak.
- Memory leak trong Java là tham chiếu bị quên từ GC root, như cache `static` không giới hạn.
