---
id: art-java-annotations-reflection
slug: java-annotations-reflection
title: "Annotation và Reflection trong Java: framework đọc code của bạn thế nào"
summary: "Annotation là gì, retention và target quyết định ai đọc được nó, reflection cho phép đọc và gọi code lúc chạy ra sao, Spring và Jackson dùng hai cơ chế này thế nào, và vì sao annotation tự viết hay 'không có tác dụng'."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 32
tags: [annotation, reflection, retention, meta-annotation, annotation-processor, parameters]
updatedAt: 2026-11-28
relatedQuestions: [q-java-42, q-java-43]
relatedArticles: [java-oop-fundamentals, java-platform-basics]
---

Code Spring Boot của bạn đầy annotation: `@RestController`, `@Transactional`, `@NotBlank`, `@JsonProperty`. Bạn chỉ "dán nhãn", và framework tự tạo object, mở transaction, kiểm tra dữ liệu, đổi JSON. Phía sau là hai cơ chế của Java: **annotation** để gắn thông tin vào code, và **reflection** để đọc thông tin đó lúc chạy. Hiểu hai cơ chế này giúp bạn tự viết annotation có tác dụng thật, đọc được lỗi khởi động của framework, và trả lời câu hỏi phỏng vấn "Spring biết class nào là bean bằng cách nào".

## 1. Tổng quan: annotation và reflection là gì và tại sao cần

Mục này trả lời: annotation là gì, reflection là gì, hai thứ liên quan với nhau thế nào, và vì sao gần như mọi framework Java đều dựa vào chúng.

### 1.1 Vấn đề cần giải quyết

Đội backend của **ShopNow** cần che thông tin nhạy cảm (số điện thoại, số thẻ, địa chỉ) khi ghi log request. Có khoảng 40 class DTO chứa các trường đó.

- **Cách đầu tiên:** viết method `toString()` thủ công cho từng class, tự che từng trường. Sau ba tháng, một bạn thêm trường `email` vào `CustomerDto` mà quên sửa `toString()`, email khách hàng nằm trong log suốt hai tuần.
- **Cách thứ hai:** một bạn viết annotation `@Sensitive` để đánh dấu trường cần che, và một class `LogMasker` đọc annotation đó. Code biên dịch, chạy không lỗi, nhưng **không trường nào bị che**: `LogMasker` không bao giờ thấy annotation.
- **Cách thứ ba** chạy được, nhưng một tuần sau service khởi động chậm hơn hẳn và log masker chiếm 15% CPU, vì mỗi lần ghi log lại quét toàn bộ field của object bằng reflection.

Bài toán thật: làm sao để **một quy tắc chung** ("trường có nhãn này thì che đi") tự áp dụng cho mọi class, không phải viết lại cho từng class, mà vẫn đúng và đủ nhanh.

### 1.2 Annotation và reflection là gì

**Annotation** là một **nhãn có cấu trúc** gắn vào code (class, method, field, tham số), bắt đầu bằng `@`. Bản thân annotation **không làm gì cả**: nó chỉ là dữ liệu đi kèm code, giống tờ giấy nhớ dán lên tài liệu. Phải có ai đó **đọc** nhãn và hành động theo nó.

Có ba "người đọc" annotation, ở ba thời điểm khác nhau:

1. **Compiler** đọc lúc biên dịch: `@Override` khiến compiler báo lỗi nếu method không thực sự override.
2. **Annotation processor** (chương trình chạy cùng compiler) đọc lúc biên dịch và **sinh code mới**: Lombok, MapStruct, Hibernate metamodel.
3. **Code lúc chạy** đọc bằng **reflection**: Spring, Jackson, Hibernate, JUnit.

**Reflection** là khả năng của chương trình **tự quan sát và thao tác chính nó lúc đang chạy**: hỏi "class này có những field nào, method nào, annotation gì", tạo object từ tên class, gọi method khi chỉ biết tên. Bình thường code gọi `order.getTotal()` vì lúc viết code đã biết có method đó; với reflection, code có thể tìm và gọi method đó khi chỉ có object kiểu `Object` trong tay.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới kho hàng của ShopNow. Mỗi kiện hàng được dán **nhãn** "Dễ vỡ", "Giữ lạnh", "Hàng giá trị cao" (annotation). Nhãn tự nó không bảo vệ gì cả. Nhân viên kho có một **máy quét** đọc được nhãn của bất kỳ kiện nào, kể cả loại hàng họ chưa từng thấy (reflection), và xử lý theo quy định chung: dễ vỡ thì xếp lên trên, giữ lạnh thì đưa vào kho lạnh.

Phép so sánh đúng ở chỗ "nhãn thụ động, người đọc chủ động". Nó thiếu một chi tiết quan trọng: có loại nhãn **bị bóc ra** trước khi hàng tới kho (annotation có retention `SOURCE` hoặc `CLASS`, mục 3.1). Máy quét sẽ không bao giờ thấy chúng, và đó chính là lỗi ở cách thứ hai của ShopNow.

**Vị trí trong hệ thống.**

```text
 File .java            javac                 File .class            JVM lúc chạy
 ┌──────────────┐   ┌──────────────┐      ┌───────────────┐      ┌──────────────────┐
 │ @Sensitive   │──▶│ compiler     │─────▶│ bytecode +    │─────▶│ Class object     │
 │ String phone │   │ + annotation │      │ annotation    │      │ getAnnotation()  │
 └──────────────┘   │   processor  │      │ (nếu giữ lại) │      │ ← Spring/Jackson │
                    └──────────────┘      └───────────────┘      └──────────────────┘
                    đọc lúc biên dịch                             đọc bằng reflection
```

### 1.3 Dùng để làm gì

- **Khai báo thay vì lập trình:** `@Transactional`, `@Cacheable`, `@PreAuthorize` nói "cần gì", framework lo "làm thế nào".
- **Ánh xạ dữ liệu:** `@Entity`, `@Column` cho Hibernate; `@JsonProperty` cho Jackson.
- **Kiểm tra dữ liệu:** `@NotBlank`, `@Email`, `@Min` của Jakarta Bean Validation.
- **Sinh code lúc biên dịch:** Lombok sinh getter/setter, MapStruct sinh code chuyển đổi DTO.
- **Quy tắc chung tự viết:** che dữ liệu nhạy cảm, ghi audit log, đánh dấu API cần quyền đặc biệt.

### 1.4 Vì sao dùng annotation + reflection (và khi nào không)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Viết tay cho từng class | Rõ ràng, nhanh nhất, compiler kiểm tra | Lặp lại, dễ quên khi thêm trường | Vài class, logic khác nhau từng class |
| Interface chung (mỗi class tự cài `maskedCopy()`) | Có kiểu, không reflection | Vẫn phải viết tay mỗi class | Logic thật sự khác nhau, số class vừa phải |
| **Annotation + reflection** | Một quy tắc áp cho mọi class, thêm trường chỉ cần thêm nhãn | Lỗi chỉ lộ lúc chạy, chậm hơn gọi trực tiếp, khó lần theo | Quy tắc chung áp dụng cho nhiều class |
| Annotation + annotation processor | Code sinh ra nhanh như viết tay, lỗi lộ lúc biên dịch | Viết processor khó hơn nhiều | Thư viện dùng rộng rãi, cần hiệu năng |

**Khi nào không nên dùng reflection:**

- **Trên đường nóng mà không cache.** Tra cứu field, method bằng reflection ở mỗi request (đúng lỗi thứ ba của ShopNow) tốn CPU đáng kể. Tra một lần, lưu kết quả lại.
- **Để "lách" quyền truy cập** vào field `private` của thư viện khác. Code dễ vỡ khi thư viện nâng phiên bản, và từ Java 17 bị chặn mặc định với các class bên trong JDK.
- **Khi một interface hoặc lambda làm được việc đó.** Reflection mất kiểm tra kiểu của compiler; chỉ dùng khi thật sự cần làm việc với các class chưa biết trước.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [OOP trong Java](java-oop-fundamentals) (class, interface, kế thừa), [JDK, JRE và JVM](java-platform-basics) (file `.class`, class loading).

- **Mục 2**: thuật ngữ và mô hình tư duy "nhãn và người đọc".
- **Mục 3**: retention và target, annotation được lưu và đọc thế nào, reflection làm việc ra sao, meta-annotation, annotation processor, giới hạn truy cập từ Java 9.
- **Mục 4**: viết `@Sensitive` và `LogMasker` đúng và nhanh, annotation kiểm tra quyền cho API, đọc tên tham số, tự viết một quy tắc validation.
- **Mục 5–6**: các bẫy kinh điển và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn tự viết được annotation có tác dụng, giải thích được framework tìm và gọi code của bạn thế nào, và biết khi nào reflection là lựa chọn sai.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ sẽ dùng trong bài và một mô hình tư duy để phân biệt "gắn nhãn" với "đọc nhãn".

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Annotation type** | Khai báo một loại nhãn, dùng từ khoá `@interface` | `public @interface Sensitive {}` |
| **Element** | "Thuộc tính" của annotation, khai báo như method không tham số | `String mask() default "***";` |
| **`@Retention`** | Nhãn được giữ tới đâu: mã nguồn, file `.class`, hay lúc chạy | `RetentionPolicy.RUNTIME` |
| **`@Target`** | Nhãn được gắn vào loại phần tử nào | `ElementType.FIELD`, `METHOD` |
| **Meta-annotation** | Annotation gắn lên annotation khác | `@Retention`, `@Target`, `@Inherited` |
| **Composed annotation** | Annotation gộp nhiều annotation khác (khái niệm của Spring) | `@RestController` = `@Controller` + `@ResponseBody` |
| **`Class` object** | Đại diện lúc chạy của một class, cửa vào của reflection | `Order.class`, `obj.getClass()` |
| **`Field`, `Method`, `Constructor`** | Đại diện lúc chạy của field, method, constructor | `Order.class.getDeclaredField("total")` |
| **Annotation processor** | Chương trình chạy trong `javac`, đọc annotation và sinh file mới | Lombok, MapStruct |
| **`setAccessible(true)`** | Tắt kiểm tra quyền truy cập Java (`private`) cho một phần tử | Framework đọc field `private` |

**Element của annotation chỉ được có các kiểu sau:** kiểu nguyên thuỷ, `String`, `Class`, enum, annotation khác, và mảng của các kiểu đó. Giá trị phải là **hằng số lúc biên dịch**. Vì vậy không thể viết `@Cacheable(ttl = Duration.ofMinutes(5))`; Spring phải dùng chuỗi hoặc số kèm đơn vị.

Nếu annotation có element tên là `value`, khi dùng có thể bỏ tên: `@RequestMapping("/orders")` là cách viết ngắn của `@RequestMapping(value = "/orders")`.

**Mô hình tư duy: nhãn, nơi lưu, người đọc.**

```text
  Gắn nhãn (bạn)        Nơi lưu (do @Retention)        Người đọc
  ─────────────────     ───────────────────────────     ─────────────────────────
  @Override        ──▶  SOURCE: chỉ trong .java    ──▶  compiler (rồi bỏ đi)
  @Sensitive (thiếu)──▶ CLASS: trong .class         ──▶  công cụ đọc bytecode
                        (mặc định nếu không ghi)          (reflection KHÔNG thấy)
  @Sensitive       ──▶  RUNTIME: .class + bộ nhớ   ──▶  reflection lúc chạy
  + RUNTIME              JVM                              (Spring, Jackson, bạn)
```

Câu hỏi đầu tiên khi viết một annotation: **ai sẽ đọc nó, vào lúc nào?** Câu trả lời quyết định `@Retention`.

## 3. Cơ chế hoạt động

Mục này đi qua sáu cơ chế: retention và target, annotation được lưu và đọc lại thế nào, reflection tìm và gọi code ra sao, meta-annotation và vì sao Java thuần không thấy chúng, annotation processor sinh code thế nào, và giới hạn truy cập từ Java 9.

### 3.1 Retention và target: nhãn sống tới đâu, gắn vào đâu

**`@Retention`** có ba giá trị:

| Giá trị | Có trong file `.class`? | Reflection đọc được? | Dùng cho |
|---|---|---|---|
| `SOURCE` | Không | Không | Chỉ compiler và annotation processor: `@Override`, `@SuppressWarnings`, Lombok `@Getter` |
| `CLASS` (**mặc định**) | Có | **Không** | Công cụ xử lý bytecode |
| `RUNTIME` | Có | Có | Mọi thứ framework đọc lúc chạy: `@Transactional`, `@Entity`, `@JsonProperty` |

Điểm mấu chốt: **mặc định là `CLASS`, không phải `RUNTIME`**. Annotation tự viết mà quên `@Retention(RetentionPolicy.RUNTIME)` vẫn biên dịch, vẫn được ghi vào file `.class`, nhưng JVM không nạp nó vào bộ nhớ khi nạp class. `getAnnotation` trả `null` (đã chạy thử trên JDK 21). Đó chính là cách thứ hai thất bại của ShopNow.

**`@Target`** giới hạn chỗ gắn: `TYPE` (class, interface, enum, record), `FIELD`, `METHOD`, `PARAMETER`, `CONSTRUCTOR`, `RECORD_COMPONENT` (Java 16), `TYPE_USE` (Java 8, gắn vào mọi chỗ có kiểu, ví dụ `List<@NonNull String>`)... Không ghi `@Target` thì annotation gắn được vào hầu hết khai báo. Gắn sai chỗ là **lỗi biên dịch**, nên ghi `@Target` giúp người dùng annotation không gắn nhầm.

**Với record**, một annotation gắn lên thành phần (`record Customer(@Sensitive String phone)`) được compiler **lan** sang các phần tử sinh ra: field `private final`, method accessor `phone()`, tham số constructor, và chính thành phần record, tuỳ theo `@Target` cho phép những chỗ nào. Không ghi `@Target`, đã chạy thử: đọc được annotation trên cả field, accessor và record component.

**Hệ quả thực tế:** annotation để framework hoặc code của bạn đọc lúc chạy **luôn** phải có `@Retention(RUNTIME)`. Luôn ghi `@Target` để compiler bắt việc gắn sai chỗ.

### 3.2 Annotation được lưu và đọc lại thế nào

Theo một annotation `@Sensitive(mask = "***")` gắn trên field `phone`, từ lúc biên dịch tới lúc code đọc nó:

1. **Biên dịch.** `javac` ghi annotation vào file `.class` dưới dạng một **attribute** của field (`RuntimeVisibleAnnotations` nếu `RUNTIME`, `RuntimeInvisibleAnnotations` nếu `CLASS`), gồm tên kiểu annotation và giá trị các element. Giá trị bằng mặc định thì không ghi.
2. **Nạp class.** Khi JVM nạp class, nó giữ lại dữ liệu thô của các attribute "visible", **chưa** tạo object annotation nào.
3. **Lần đầu đọc.** Khi code gọi `field.getAnnotation(Sensitive.class)`, Java phân tích dữ liệu thô và tạo object annotation. Object này là một **dynamic proxy** (class sinh lúc chạy) implement interface `Sensitive`; gọi `mask()` trên nó trả giá trị đã lưu, hoặc giá trị `default` nếu không được ghi.
4. **Cache.** Kết quả phân tích được lưu trong object `Field`/`Class`, các lần đọc sau trên **cùng** object `Field` rẻ hơn. Nhưng `getDeclaredFields()` mỗi lần gọi trả về **bản sao mới** của các object `Field`, nên code gọi lại `getDeclaredFields()` mỗi lần không hưởng lợi đầy đủ từ cache này.
5. **Không đổi lúc chạy.** Annotation là bất biến; không có API chuẩn nào sửa annotation của một class đã nạp.

**Annotation không tự kế thừa.** `@Inherited` chỉ có tác dụng với annotation trên **class**: class con "thấy" annotation của class cha khi gọi `getAnnotation`. Annotation trên **interface**, trên **method** hay **field** không bao giờ được kế thừa theo cơ chế của Java. Ví dụ đã chạy thử: interface `Api` có method `phone()` gắn `@Sensitive`; class `Impl` implement `Api`, `Impl.class.getMethod("phone").getAnnotation(Sensitive.class)` trả `null`. Spring có tiện ích riêng (`AnnotatedElementUtils`, `MergedAnnotations`) để tìm annotation qua interface và class cha, vì Java thuần không làm.

**Hệ quả thực tế:** khi annotation "không có tác dụng", kiểm tra theo thứ tự: retention có `RUNTIME` chưa, annotation có thật sự nằm trên phần tử đang đọc không (hay trên interface, class cha), và code đọc có dùng tiện ích tìm kiếm qua kế thừa không.

### 3.3 Reflection tìm và gọi code thế nào

Cửa vào của reflection là object `Class`. Mỗi class đã nạp có đúng một object `Class` (cho mỗi class loader), lấy bằng `Order.class`, `order.getClass()` hoặc `Class.forName("com.shopnow.Order")`.

Từ `Class`, bạn hỏi được cấu trúc của class:

| Method | Trả về |
|---|---|
| `getDeclaredFields()` | Mọi field **khai báo trong class này** (kể cả `private`), không gồm class cha |
| `getFields()` | Field `public`, gồm cả field `public` thừa kế |
| `getDeclaredMethods()` / `getMethods()` | Tương tự cho method |
| `getDeclaredConstructor(Class...)` | Một constructor theo kiểu tham số |
| `getRecordComponents()` | Các thành phần của record (Java 16+), theo đúng thứ tự khai báo |
| `getAnnotation(X.class)` | Annotation kiểu `X` trên class, hoặc `null` |

Các bước khi framework **tạo object và gọi method** bằng reflection (ví dụ Spring tạo bean rồi gọi handler):

1. **Tìm constructor:** `Class.getDeclaredConstructor(OrderRepository.class)`.
2. **Mở quyền nếu cần:** constructor không `public` thì gọi `setAccessible(true)` (mục 3.6 nói giới hạn).
3. **Tạo object:** `constructor.newInstance(repository)`. Bên trong vẫn chạy constructor bình thường.
4. **Tìm method:** `clazz.getMethod("placeOrder", PlaceOrderRequest.class)`.
5. **Gọi:** `method.invoke(target, request)`. Tham số và kết quả đi dưới dạng `Object` (kiểu nguyên thuỷ được box).
6. **Xử lý lỗi:** nếu method bên trong ném exception, `invoke` **bọc** nó trong `InvocationTargetException`; exception thật nằm ở `getCause()` (đã chạy thử). Framework thường "bóc" lớp bọc này trước khi báo lỗi cho bạn.

**Chi phí.** So với gọi trực tiếp, reflection có ba khoản chi phí:

- **Tra cứu** (`getDeclaredMethod`, `getDeclaredFields`): tìm theo tên trong cấu trúc của class và tạo bản sao object `Method`/`Field`. Đây là khoản lớn nhất, và là nguyên nhân của lỗi thứ ba của ShopNow. Cách chữa là **tra một lần, cache lại**.
- **Kiểm tra quyền** mỗi lần gọi `invoke`, trừ khi đã `setAccessible(true)`.
- **Gọi gián tiếp**: box/unbox tham số, khó cho JIT tối ưu. Từ JDK 18 (JEP 416), reflection core được cài đặt lại bằng method handle, nên lời gọi `invoke` đã được cache và gọi lặp lại nhanh hơn trước; nhưng tra cứu không cache vẫn đắt như cũ.

**Kiểu generic lúc chạy.** Do type erasure, `List<String>` và `List<Integer>` cùng một `Class`. Nhưng **khai báo** generic của field, tham số, kiểu trả về vẫn được lưu: `field.getGenericType()` trả về `ParameterizedType` mô tả `List<String>`. Jackson và Spring dùng điều này để biết phải đổi JSON thành `List<OrderItem>` chứ không phải `List<Object>`. Bài [Generics trong Java](java-generics) giải thích erasure chi tiết.

**Hệ quả thực tế:** reflection mạnh nhưng không có kiểm tra của compiler: gõ sai tên method là lỗi lúc chạy (`NoSuchMethodException`). Gói nó trong một chỗ, tra cứu một lần lúc khởi động, và kiểm tra bằng test.

### 3.4 Spring đọc annotation của bạn thế nào

Sơ đồ dưới đây theo vòng đời của `OrderController` trong ShopNow: từ lúc Spring khởi động tới lúc một request được xử lý. Mỗi bước đều là "đọc nhãn" hoặc "dùng reflection".

```flow
title: Spring dùng annotation và reflection với OrderController
actors: Spring container, ASM (đọc .class), Reflection API, OrderController
Spring container -> ASM (đọc .class): quét package com.shopnow | Component scan đọc file .class bằng thư viện ASM, chưa nạp class vào JVM.
ASM (đọc .class) --> Spring container: OrderController có @RestController | @RestController mang meta-annotation @Component nên được nhận là bean.
Spring container -> Reflection API: Class.forName + getDeclaredConstructors() | Giờ mới nạp class và xem constructor nào để tiêm phụ thuộc.
Reflection API -> OrderController: constructor.newInstance(orderService) | Constructor injection: tạo object bằng reflection.
Spring container -> Reflection API: getMethods() + đọc @PostMapping | Lập bảng "URL + HTTP method -> Method" một lần lúc khởi động.
note: Ứng dụng sẵn sàng. Request POST /orders tới.
Spring container -> Spring container: tra bảng ánh xạ, lấy Method placeOrder | Không quét lại annotation ở mỗi request.
Spring container -> OrderController: method.invoke(controller, request) | Tham số đã được Jackson đổi từ JSON; @Valid đã được kiểm tra.
OrderController --> Spring container: OrderResponse | Kết quả được Jackson đổi thành JSON bằng reflection trên các field/accessor.
```

Ba điểm rút ra từ sơ đồ:

1. **Quét không nạp class.** Spring đọc annotation trong file `.class` bằng thư viện ASM (đọc bytecode trực tiếp), nên quét hàng nghìn class mà không nạp các class không phải bean. Chỉ class được chọn mới được nạp.
2. **Mọi việc đắt làm một lần lúc khởi động.** Bảng ánh xạ URL, danh sách điểm tiêm phụ thuộc, metadata của entity đều được dựng sẵn. Đây đúng là bài học ShopNow cần cho `LogMasker`.
3. **Annotation thật sự "có tác dụng" chỉ vì có người đọc.** `@Transactional` hoạt động vì Spring đọc nó và tạo proxy bọc bean; trên một object bạn tự `new`, nó không làm gì cả. Bài về Spring AOP trong chủ đề Spring giải thích proxy chi tiết.

### 3.5 Meta-annotation và composed annotation

Spring cho phép tạo annotation mới bằng cách gộp các annotation có sẵn. Ví dụ `@RestController` được khai báo (rút gọn) như sau:

```java
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Controller          // meta-annotation: "@RestController cũng là @Controller"
@ResponseBody
public @interface RestController { }
```

Spring hiểu chuỗi "class có `@RestController`, mà `@RestController` có `@Controller`, mà `@Controller` có `@Component`", nên coi class đó là bean.

**Java thuần không hiểu chuỗi này.** `OrderController.class.getAnnotation(Component.class)` trả `null`, vì `@Component` không gắn **trực tiếp** lên `OrderController`. Đã chạy thử với annotation tự viết: class gắn `@Composed`, `@Composed` có `@Marker`, `getAnnotation(Marker.class)` trên class trả `null`. Muốn tìm qua nhiều tầng, phải tự duyệt `annotation.annotationType().getAnnotations()` (cẩn thận vòng lặp, vì `@Retention` lại có `@Retention`), hoặc dùng `MergedAnnotations` của Spring.

Spring còn hỗ trợ **ghi đè element** qua `@AliasFor`: `@GetMapping("/orders")` truyền giá trị xuống `@RequestMapping(path = "/orders", method = GET)` mà nó mang theo.

**Hệ quả thực tế:** trong ứng dụng Spring, tạo composed annotation cho các tổ hợp lặp lại (ví dụ `@ShopNowApi` gộp `@RestController`, `@RequestMapping("/api")`, `@Validated`). Khi tự viết code đọc annotation và muốn hỗ trợ composed annotation, dùng tiện ích của Spring thay vì `getAnnotation` thuần.

### 3.6 Annotation processor: đọc lúc biên dịch, sinh code mới

Annotation processor là một class implement `javax.annotation.processing.Processor`, được `javac` nạp và chạy **trong lúc biên dịch**. Các bước:

1. `javac` phân tích mã nguồn thành cây cú pháp và tìm các annotation.
2. Với mỗi processor đăng ký (qua file `META-INF/services/javax.annotation.processing.Processor` trong jar của thư viện, hoặc cấu hình build), `javac` gọi `process()` kèm các phần tử có annotation mà processor quan tâm.
3. Processor đọc thông tin phần tử (tên, kiểu, field...) qua API của compiler, rồi **sinh file mã nguồn mới** (ví dụ `OrderMapperImpl.java` của MapStruct).
4. `javac` biên dịch file mới sinh, và lặp lại (nhiều "vòng") tới khi không còn file mới.
5. Kết quả: bytecode bình thường, **không có reflection lúc chạy**, nhanh như code viết tay. Sai cấu hình (ví dụ MapStruct không tìm thấy trường tương ứng) là **lỗi biên dịch**.

Lombok là trường hợp đặc biệt: thay vì sinh file mới, nó sửa thẳng cây cú pháp của class đang biên dịch (dùng API nội bộ của `javac`). Đó là lý do Lombok cần cập nhật theo mỗi phiên bản JDK mới.

**Hệ quả thực tế:** annotation processor đổi "linh hoạt lúc chạy" lấy "an toàn và nhanh lúc chạy". Thư viện chọn cách này (MapStruct, Dagger, Micronaut) có thời gian khởi động thấp và hợp với native image; Spring truyền thống dùng reflection lúc chạy, và Spring Boot 3 bổ sung bước xử lý AOT khi build native image.

### 3.7 Giới hạn truy cập từ Java 9

`setAccessible(true)` từng mở được mọi field `private`, kể cả bên trong JDK. Từ Java 9, **hệ thống module** (JPMS) thêm một lớp kiểm tra: package của một module chỉ cho reflection sâu (đọc phần tử không `public`) nếu module đó **mở** (`opens`) package cho bên ngoài.

Diễn biến qua các phiên bản:

| Phiên bản | Reflection sâu vào nội bộ JDK |
|---|---|
| Java 8 | Được phép |
| Java 9–15 | Được phép kèm cảnh báo "illegal reflective access" (mặc định `--illegal-access=permit`) |
| Java 16 (JEP 396) | Chặn mặc định |
| Java 17 (JEP 403) | Chặn hẳn, bỏ tuỳ chọn `--illegal-access`; chỉ mở được bằng `--add-opens` |

Đã chạy thử trên JDK 21: `String.class.getDeclaredField("value").setAccessible(true)` ném `InaccessibleObjectException`. Code của chính ứng dụng (nằm trong classpath, "unnamed module") vẫn reflection lẫn nhau bình thường; giới hạn này chủ yếu ảnh hưởng thư viện cũ đào vào nội bộ JDK.

**Hệ quả thực tế:** khi nâng Java lên 17+, lỗi `InaccessibleObjectException` từ thư viện cũ là dấu hiệu cần nâng thư viện; `--add-opens` chỉ là giải pháp tạm thời.

## 4. Sử dụng trong thực tế

Mục này giải bài toán che dữ liệu nhạy cảm của ShopNow cho đúng và nhanh, rồi thêm các tình huống thường gặp với annotation và reflection. Code dùng Java 21 và Spring Boot 3.x.

### 4.1 Khai báo `@Sensitive` đúng cách

Bối cảnh: sửa cách thứ hai ở mục 1.1. Annotation cần được đọc lúc chạy, chỉ gắn lên field và thành phần record, và cho phép chọn kiểu che.

```java
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Documented
@Retention(RetentionPolicy.RUNTIME)                                 // bắt buộc để reflection thấy
@Target({ElementType.FIELD, ElementType.RECORD_COMPONENT})         // gắn sai chỗ là lỗi biên dịch
public @interface Sensitive {

    MaskStyle style() default MaskStyle.FULL;

    enum MaskStyle { FULL, KEEP_LAST_4 }
}
```

Hai quyết định chính:

- **`RUNTIME`**: không có dòng này thì `LogMasker` không bao giờ thấy annotation (mục 3.1).
- **`@Target`** có `RECORD_COMPONENT` và `FIELD`: gắn lên thành phần record thì compiler lan xuống field `private` của record, nên code đọc field xử lý được cả record lẫn class thường. Accessor không nằm trong `@Target`, nên annotation không lan sang method `phone()`; ta không cần nó ở đó.

Dùng annotation trong DTO:

```java
public record CustomerDto(
        long id,
        String name,
        @Sensitive(style = Sensitive.MaskStyle.KEEP_LAST_4) String phone,
        @Sensitive String email,
        String city) {}
```

Thêm trường mới chứa dữ liệu nhạy cảm giờ chỉ cần thêm nhãn, không cần sửa method nào.

### 4.2 `LogMasker`: tra cứu một lần, dùng mãi

Bối cảnh: sửa cách thứ ba ở mục 1.1. Lỗi CPU đến từ việc gọi `getDeclaredFields()` và `getAnnotation()` ở mỗi lần ghi log. Ta tách thành hai giai đoạn: **phân tích class một lần** (lưu danh sách field và cách che), rồi **áp dụng nhiều lần**.

```java
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

public final class LogMasker {

    private record FieldPlan(Field field, Sensitive sensitive) {}            // sensitive == null: không che

    private static final ConcurrentHashMap<Class<?>, List<FieldPlan>> PLANS = new ConcurrentHashMap<>();

    public static String toMaskedString(Object obj) {
        if (obj == null) return "null";
        List<FieldPlan> plan = PLANS.computeIfAbsent(obj.getClass(), LogMasker::analyze);  // reflection chỉ một lần/class
        StringBuilder sb = new StringBuilder(obj.getClass().getSimpleName()).append('[');
        for (int i = 0; i < plan.size(); i++) {
            FieldPlan p = plan.get(i);
            Object value = read(p.field(), obj);
            sb.append(p.field().getName()).append('=')
              .append(p.sensitive() == null ? value : mask(value, p.sensitive().style()));
            if (i < plan.size() - 1) sb.append(", ");
        }
        return sb.append(']').toString();
    }

    private static List<FieldPlan> analyze(Class<?> type) {
        List<FieldPlan> plans = new ArrayList<>();
        for (Field f : type.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;               // bỏ hằng số, logger...
            f.setAccessible(true);                                           // field private của DTO
            plans.add(new FieldPlan(f, f.getAnnotation(Sensitive.class)));
        }
        return List.copyOf(plans);
    }

    private static Object read(Field f, Object obj) {
        try { return f.get(obj); }
        catch (IllegalAccessException e) { throw new IllegalStateException(e); }
    }

    private static String mask(Object value, Sensitive.MaskStyle style) {
        if (value == null) return "null";
        String s = value.toString();
        return switch (style) {
            case FULL -> "***";
            case KEEP_LAST_4 -> s.length() <= 4 ? "***" : "***" + s.substring(s.length() - 4);
        };
    }
}
```

Các điểm quyết định:

- **`ConcurrentHashMap.computeIfAbsent`** theo `Class`: mỗi class chỉ được phân tích một lần, an toàn khi nhiều thread ghi log cùng lúc. Số class DTO là hữu hạn, nên cache không phình vô hạn.
- **`setAccessible(true)` lúc phân tích**, không phải lúc đọc: sau đó `f.get(obj)` không phải kiểm tra quyền mỗi lần.
- **Bỏ field `static`**: không phải dữ liệu của object.
- **Thứ tự field**: `getDeclaredFields()` **không cam kết thứ tự** theo đặc tả, dù thực tế HotSpot thường trả theo thứ tự khai báo. Với record, nếu cần thứ tự chắc chắn, dùng `getRecordComponents()` (luôn theo thứ tự khai báo).

Kết quả: `LogMasker.toMaskedString(new CustomerDto(42, "An", "0901234567", "an@x.vn", "Huế"))` cho `CustomerDto[id=42, name=An, phone=***4567, email=***, city=Huế]`.

**Cách kiểm chứng:**

- Test khẳng định chuỗi kết quả không chứa số điện thoại đầy đủ và email gốc.
- Một test "canh gác": duyệt mọi DTO trong package `com.shopnow.api.dto`, khẳng định mọi field có tên chứa `phone`, `email`, `card` đều có `@Sensitive`. Test này bắt đúng lỗi "thêm trường mà quên" ở mục 1.1.
- Đo trước và sau bằng profiler (async-profiler, JFR): `Class.getDeclaredFields` không còn xuất hiện trong top CPU.

**Biến thể:** nếu log dạng JSON qua Jackson, cách gọn hơn là viết một `JsonSerializer` cho trường có annotation, để Jackson tự áp dụng; nguyên tắc "phân tích một lần" vẫn giữ nguyên vì Jackson đã cache serializer theo kiểu.

### 4.3 Annotation kiểm tra quyền cho API

Bối cảnh: một số API quản trị của ShopNow chỉ dành cho nhân viên có quyền cụ thể. Ta đánh dấu bằng annotation và kiểm tra tập trung trong một `HandlerInterceptor`, thay vì viết `if` trong từng method.

```java
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface RequiresPermission {
    String value();            // mã quyền, ví dụ "ORDER_REFUND"
}
```

```java
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

public class PermissionInterceptor implements HandlerInterceptor {
    private final PermissionChecker checker;

    public PermissionInterceptor(PermissionChecker checker) { this.checker = checker; }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
        if (!(handler instanceof HandlerMethod hm)) return true;                 // tài nguyên tĩnh...
        RequiresPermission rp = hm.getMethodAnnotation(RequiresPermission.class); // Spring đã cache Method
        if (rp == null || checker.currentUserHas(rp.value())) return true;
        res.setStatus(HttpServletResponse.SC_FORBIDDEN);
        return false;
    }
}
```

```java
@PostMapping("/admin/orders/{id}/refund")
@RequiresPermission("ORDER_REFUND")
public RefundResponse refund(@PathVariable long id) { ... }
```

`HandlerMethod` là thông tin Spring đã dựng sẵn lúc khởi động (mục 3.4), nên `getMethodAnnotation` ở đây không quét lại class. `getMethodAnnotation` cũng tìm được annotation dạng composed, vì nó dùng tiện ích của Spring.

Đăng ký interceptor bằng một `WebMvcConfigurer` (`registry.addInterceptor(...)`). Trong dự án dùng Spring Security, cách chuẩn hơn là `@PreAuthorize("hasAuthority('ORDER_REFUND')")` với `@EnableMethodSecurity`: cùng ý tưởng annotation, nhưng do framework bảo mật đọc và áp dụng cho cả method không phải controller.

**Cách kiểm chứng:** test `MockMvc` gọi API với người dùng không có quyền, khẳng định 403; và một test duyệt mọi handler có đường dẫn bắt đầu bằng `/admin`, khẳng định đều có `@RequiresPermission`, để không ai thêm API quản trị mà quên gắn quyền.

### 4.4 Tên tham số và cờ `-parameters`

Bối cảnh: sau khi nâng lên Spring Boot 3.2, một số API báo lỗi lúc chạy: "Name for argument of type [long] not specified, and parameter name information not available via reflection. Ensure that the compiler uses the '-parameters' flag."

**Nguyên nhân:** `@PathVariable long id` không ghi tên, nên Spring cần đọc **tên tham số** `id` bằng reflection. Mặc định `javac` không lưu tên tham số vào file `.class`; `Parameter.getName()` trả `arg0`, `arg1` (đã chạy thử). Trước đây Spring đọc tên từ bảng biến cục bộ dành cho debug; Spring Framework 6.1 (Spring Boot 3.2) bỏ cách đó và chỉ dựa vào cờ `-parameters`.

**Cách sửa:** bật cờ cho compiler. Dự án dùng `spring-boot-starter-parent` đã có sẵn cấu hình này; dự án tự cấu hình Maven thì thêm:

```xml
<plugin>
  <groupId>org.apache.maven.plugins</groupId>
  <artifactId>maven-compiler-plugin</artifactId>
  <configuration>
    <parameters>true</parameters>
  </configuration>
</plugin>
```

Với Gradle: `tasks.withType(JavaCompile).configureEach { options.compilerArgs.add("-parameters") }`. Cách khác là ghi tên tường minh: `@PathVariable("id") long id`. Bật cờ vẫn tốt hơn, vì Jackson (deserialize vào constructor) và Spring Data (tham số query) cũng dùng tên tham số.

**Cách kiểm chứng:** sau khi build, `javap -v` trên file `.class` phải thấy attribute `MethodParameters`.

### 4.5 Tự viết một ràng buộc validation

Bối cảnh: mã SKU của ShopNow có dạng `ABC-12345`. Thay vì kiểm tra bằng `if` trong service, ta tạo ràng buộc Bean Validation riêng, dùng như `@NotBlank`.

```java
import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import java.lang.annotation.*;
import java.util.regex.Pattern;

@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Constraint(validatedBy = SkuValidator.class)          // meta-annotation: "ai đọc nhãn này"
public @interface ValidSku {
    String message() default "Mã SKU phải có dạng ABC-12345";
    Class<?>[] groups() default {};
    Class<? extends Payload>[] payload() default {};
}

class SkuValidator implements ConstraintValidator<ValidSku, String> {
    private static final Pattern SKU = Pattern.compile("^[A-Z]{3}-\\d{5}$");   // biên dịch regex một lần

    @Override
    public boolean isValid(String value, ConstraintValidatorContext ctx) {
        return value == null || SKU.matcher(value).matches();   // null để @NotNull lo, đúng quy ước
    }
}
```

Dùng: `public record CreateProductRequest(@NotNull @ValidSku String sku, @NotBlank String name) {}` và `@Valid` ở tham số controller.

Đây là ví dụ rõ nhất của "nhãn và người đọc": `@ValidSku` không có logic nào; meta-annotation `@Constraint(validatedBy = ...)` cho Hibernate Validator biết phải gọi class nào. Ba element `message`, `groups`, `payload` là bắt buộc theo đặc tả Bean Validation; thiếu chúng, validator báo lỗi lúc khởi động. Trả `true` khi `null` là quy ước của Bean Validation: mỗi ràng buộc kiểm tra một việc, `@NotNull` lo chuyện bắt buộc.

**Cách kiểm chứng:** unit test tạo `Validator` bằng `Validation.buildDefaultValidatorFactory().getValidator()`, kiểm tra `"ABC-12345"` hợp lệ, `"abc-12345"` và `"ABC-123"` không hợp lệ.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều qua được compiler; phần lớn chỉ lộ ra lúc chạy, thậm chí chỉ ở production.

### 5.1 Quên `@Retention(RUNTIME)`

- **Triệu chứng:** annotation tự viết "không có tác dụng"; không exception, không log, code đọc annotation đi vào nhánh "không có nhãn".
- **Nguyên nhân:** retention mặc định là `CLASS`; reflection không thấy annotation (mục 3.1).
- **Cách phát hiện:** test đơn giản `assertThat(CustomerDto.class.getDeclaredField("phone").getAnnotation(Sensitive.class)).isNotNull()`; `javap -v` thấy `RuntimeInvisibleAnnotations` thay vì `RuntimeVisibleAnnotations`.
- **Cách sửa:** thêm `@Retention(RetentionPolicy.RUNTIME)`; coi đây là mục bắt buộc trong review mọi annotation mới.

### 5.2 Annotation trên interface hoặc class cha "biến mất"

- **Triệu chứng:** gắn annotation lên method của interface, code đọc trên method của class cài đặt không thấy; hoặc annotation trên class cha không được nhận ở class con.
- **Nguyên nhân:** Java không kế thừa annotation trên method, field, interface; `@Inherited` chỉ áp cho class, và chỉ khi annotation có `@Inherited` (mục 3.2).
- **Cách phát hiện:** debug `method.getDeclaringClass()` của `Method` đang đọc; so với nơi annotation thật sự nằm.
- **Cách sửa:** gắn annotation lên chính class/method được đọc; hoặc dùng `AnnotatedElementUtils.findMergedAnnotation` của Spring để tìm qua interface và class cha.

### 5.3 Reflection không cache trên đường nóng

- **Triệu chứng:** CPU tăng tỉ lệ với lưu lượng; profiler cho thấy `Class.getDeclaredFields`, `getDeclaredMethod`, `Class.forName` trong top.
- **Nguyên nhân:** tra cứu cấu trúc class ở mỗi lần gọi; mỗi lần tạo bản sao `Field`/`Method` mới (mục 3.3).
- **Cách phát hiện:** profiler (async-profiler, JFR); đếm số lần gọi bằng log debug tạm thời.
- **Cách sửa:** phân tích một lần, cache theo `Class` trong `ConcurrentHashMap` (mục 4.2), hoặc dựng sẵn lúc khởi động.

### 5.4 `InvocationTargetException` che mất lỗi thật

- **Triệu chứng:** log chỉ có `java.lang.reflect.InvocationTargetException` với message `null`; không ai biết lỗi gì.
- **Nguyên nhân:** `Method.invoke` bọc exception thật của method được gọi (mục 3.3); code chỉ log exception ngoài cùng.
- **Cách phát hiện:** xem phần `Caused by:` trong stack trace đầy đủ.
- **Cách sửa:** bắt `InvocationTargetException` và ném lại `e.getCause()` (bọc trong unchecked exception nếu là checked); luôn log kèm cause.

:::pitfall Gọi `@Transactional`, `@Async` trên object tự `new`
Annotation của Spring chỉ có tác dụng trên bean do container tạo, vì Spring đọc annotation lúc tạo bean và bọc bean bằng proxy. `new OrderService().placeOrder()` không có transaction, dù method có `@Transactional`. Hãy lấy bean từ container (tiêm qua constructor).
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này so sánh các cách đưa "quy tắc chung" vào code và chỉ ra khi nào nên tránh reflection.

**Đọc annotation lúc nào:**

| Tiêu chí | Lúc chạy (reflection) | Lúc biên dịch (annotation processor) |
|---|---|---|
| Lỗi cấu hình lộ ra khi | Chạy tới đoạn code đó, hoặc lúc khởi động | Build |
| Hiệu năng lúc chạy | Tốn tra cứu (cache được) và gọi gián tiếp | Như code viết tay |
| Thời gian khởi động | Tăng theo số class phải phân tích | Không ảnh hưởng |
| Linh hoạt | Xử lý được class nạp động, plugin | Chỉ class có lúc biên dịch |
| Ví dụ | Spring, Jackson, Hibernate | Lombok, MapStruct, Dagger, Micronaut |

**Reflection hay cách khác:**

| Nhu cầu | Nên dùng | Thay vì |
|---|---|---|
| Gọi nhiều cài đặt của một hành vi | Interface + đa hình | Gọi method theo tên bằng reflection |
| Truyền hành vi vào hàm | Lambda, `Function` | `Method.invoke` |
| Áp quy tắc chung cho nhiều class chưa biết trước | Annotation + reflection có cache | Viết tay từng class |
| Sinh code lặp (mapper, builder) | Annotation processor | Reflection mỗi lần gọi |
| Đọc field `private` của thư viện | Nâng thư viện, dùng API công khai | `setAccessible` + `--add-opens` |

**Cây quyết định nhanh:**

```text
Có cần biết cấu trúc class lúc chạy không?
├─ Không: interface, lambda, generic là đủ        → không dùng reflection
└─ Có (quy tắc chung cho nhiều class)
   ├─ Lỗi phải lộ lúc build, cần hiệu năng tối đa → annotation processor
   └─ Chấp nhận kiểm tra lúc khởi động
       ├─ Annotation: @Retention(RUNTIME) + @Target
       └─ Reflection: phân tích một lần, cache theo Class, có test canh gác
```

## 7. Góc phỏng vấn

Câu hỏi về annotation và reflection thường dùng để kiểm tra bạn có hiểu "phép màu" của framework hay chỉ biết dùng.

:::interview "Annotation là gì? @Retention có những giá trị nào và chọn thế nào?"
**Ý chính:**

1. Annotation là metadata gắn vào code, tự nó không làm gì; phải có người đọc: compiler, annotation processor, hoặc code lúc chạy qua reflection.
2. `@Retention`: `SOURCE` (chỉ compiler, ví dụ `@Override`), `CLASS` (mặc định, có trong `.class` nhưng reflection không thấy), `RUNTIME` (đọc được lúc chạy, dùng cho Spring, JPA, Jackson).
3. `@Target` giới hạn chỗ gắn; element chỉ nhận hằng số kiểu nguyên thuỷ, `String`, `Class`, enum, annotation, mảng.

**Điểm cộng:** nêu lỗi kinh điển quên `RUNTIME` nên `getAnnotation` trả `null`; annotation trên interface/method không được kế thừa; `@Inherited` chỉ cho class.

**Câu trả lời bị trừ điểm:** "annotation giúp code chạy nhanh hơn" hoặc "`@Transactional` tự mở transaction" mà không nói ai đọc nó.
:::

:::interview "Reflection là gì? Framework như Spring dùng nó thế nào, và có nhược điểm gì?"
**Trả lời theo cơ chế:**

- Reflection cho phép đọc cấu trúc class (field, method, constructor, annotation) và tạo object, gọi method lúc chạy qua `Class`, `Field`, `Method`, `Constructor`.
- Spring quét annotation (bằng ASM, không nạp class), tạo bean bằng `Constructor.newInstance`, dựng sẵn bảng ánh xạ URL tới `Method` lúc khởi động, rồi `invoke` khi có request. Jackson đọc field/accessor và generic type để đổi JSON.

**Nhược điểm:** mất kiểm tra kiểu của compiler, chậm nếu không cache tra cứu, exception bị bọc trong `InvocationTargetException`, bị giới hạn bởi module từ Java 9 (chặn hẳn với nội bộ JDK từ Java 17).

**Câu trả lời bị trừ điểm:** "reflection rất chậm nên không bao giờ dùng", không phân biệt chi phí tra cứu (cache được) với chi phí gọi.
:::

## Key takeaways

- Annotation là nhãn thụ động; chỉ có tác dụng khi compiler, annotation processor hoặc code lúc chạy đọc nó.
- Retention mặc định là `CLASS`: annotation tự viết để đọc bằng reflection phải có `@Retention(RUNTIME)` và nên có `@Target`.
- Annotation trên method, field, interface không được kế thừa; meta-annotation chỉ Spring hiểu, Java thuần không thấy.
- Reflection tra cứu đắt: phân tích mỗi class một lần, cache theo `Class`, làm việc đắt lúc khởi động như Spring.
- Bật `-parameters` để framework đọc được tên tham số; từ Java 17, reflection sâu vào nội bộ JDK bị chặn.
