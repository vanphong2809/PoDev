---
id: art-java-annotations-reflection
slug: java-annotations-reflection
title: "Annotation và Reflection trong Java: framework đọc code của bạn thế nào"
summary: "Cách annotation và reflection vận hành dưới nắp Spring và Jackson: @Retention/@Target, meta-annotation, cache reflection trên đường nóng, cờ -parameters (Boot 3.2), giới hạn JPMS Java 17 và unit test."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 18
tags: [annotation, reflection, retention, meta-annotation, annotation-processor, parameters]
updatedAt: 2026-12-12
relatedQuestions: [q-java-42, q-java-43]
relatedArticles: [java-oop-fundamentals, java-platform-basics]
---

Code Spring Boot hàng ngày dày đặc `@RestController`, `@Transactional`, `@NotBlank` hay `@JsonProperty`, nhưng bản thân các nhãn đó không tự chạy được một dòng logic nào. Phía sau "phép màu" ấy là hai cơ chế của Java: **annotation** (gắn siêu dữ liệu vào code) và **reflection** (đọc và gọi code lúc chạy). Hiểu rõ chúng giúp bạn tự viết annotation có tác dụng thật, xử lý lỗi khởi động như thiếu cờ `-parameters` trên Spring Boot 3.2, và tránh kéo tụt CPU vì quét reflection lặp lại ở mỗi request.

*(Đã nắm cơ bản `@Retention`/`@Target`? Bạn có thể lướt nhanh Mục 1–2 rồi nhảy thẳng tới Mục 3–4 để xem cách cache reflection, custom validation, cờ `-parameters` và các bẫy thực chiến.)*

## 1. Tổng quan: bài toán và bản chất của annotation và reflection

### 1.1 Vấn đề thực tế

Đội backend **ShopNow** cần che dữ liệu nhạy cảm (số điện thoại, email, số thẻ) trước khi ghi log cho khoảng 40 class DTO. Cả ba lần thử đầu tiên đều gặp trục trặc quen thuộc:

- **Viết `toString()` thủ công cho từng DTO:** sau ba tháng, một PR thêm trường `email` vào `CustomerDto` nhưng quên cập nhật `toString()`, khiến email khách hàng lọt ra log suốt hai tuần.
- **Tự tạo annotation `@Sensitive` và `LogMasker`:** code biên dịch sạch, test không ném lỗi nào, nhưng **không một trường nào bị che** vì `LogMasker` đọc thấy `null` cho mọi field.
- **Sửa cho chạy được nhưng không cache:** một tuần sau lên production, profiler báo `LogMasker` ngốn khoảng 15% CPU (số liệu minh hoạ) vì mỗi lần ghi log lại gọi reflection quét toàn bộ field của DTO.

Bài toán đặt ra là làm sao áp dụng **một quy tắc chung** ("field có nhãn này thì che đi") cho hàng chục DTO chưa biết trước mà vẫn chính xác và không đốt CPU.

### 1.2 Annotation và reflection là gì, đứng ở đâu trong hệ thống

**Annotation** là một **nhãn siêu dữ liệu (metadata)** có cấu trúc, khai báo bằng `@interface` và gắn vào class, method, field hay tham số. Tự nó hoàn toàn thụ động — giống tem "Dễ vỡ" dán lên kiện hàng trong kho ShopNow: tem không tự bảo vệ hàng, phải có một **người đọc** quét tem và hành động theo quy tắc.

Có ba nhóm "người đọc" ở ba thời điểm khác nhau:

1. **Compiler (`javac`)** đọc lúc biên dịch: `@Override`, `@SuppressWarnings`.
2. **Annotation processor** chạy cùng `javac` để **sinh code mới** lúc biên dịch: Lombok, MapStruct, Hibernate metamodel.
3. **Code lúc chạy (runtime)** đọc bằng **reflection**: Spring, Jackson, Hibernate, JUnit.

**Reflection** là API cho phép chương trình **tự soi cấu trúc và thao tác chính nó lúc chạy** thông qua **`Class` object** (đại diện runtime của một class) cùng `Field`, `Method`, `Constructor`: hỏi class có field/annotation nào, tạo object từ tên class hoặc gọi method khi trong tay chỉ có biến kiểu `Object`.

Vị trí của hai cơ chế trong vòng đời từ mã nguồn tới JVM:

```text
 File .java          javac                File .class         JVM runtime
+-----------+   +--------------+      +---------------+   +---------------+
|@Sensitive |-->| compiler +   |----->| bytecode +    |-->| Class object  |
|String tel |   | annotation   |      | annotation    |   | getAnnotation |
+-----------+   | processor    |      | (nếu giữ lại) |   | Spring/Jackson|
                +--------------+      +---------------+   +---------------+
                 đọc lúc build                             đọc bằng reflect
```

Các ứng dụng phổ biến nhất trong hệ sinh thái Java backend:

- **Lập trình khai báo:** `@Transactional`, `@Cacheable`, `@PreAuthorize` mô tả *cần gì*, framework lo phần bọc proxy và thực thi.
- **Ánh xạ dữ liệu:** `@Entity`, `@Column` (JPA/Hibernate); `@JsonProperty` (Jackson).
- **Kiểm tra dữ liệu:** `@NotBlank`, `@Email`, `@Valid` (Jakarta Bean Validation).
- **Sinh code lúc build:** Lombok, MapStruct tạo bytecode sạch không tốn reflection lúc chạy.
- **Quy tắc chung nội bộ:** che log nhạy cảm, kiểm tra quyền API, gắn audit log.

*(Nếu bạn chưa quen bytecode và class loading, nên xem qua [OOP trong Java](java-oop-fundamentals) và [JDK, JRE và JVM](java-platform-basics).)*

## 2. Kiến trúc và cơ chế hoạt động

Câu hỏi đầu tiên khi thiết kế bất kỳ annotation nào luôn là: **ai sẽ đọc nó, vào lúc nào?** Câu trả lời quyết định vòng đời tồn tại của nhãn trong file `.class` và bộ nhớ JVM.

### 2.1 `@Retention`, `@Target`, element và record

Annotation được cấu hình bằng các **meta-annotation** (annotation gắn lên chính khai báo annotation), quan trọng nhất là `@Retention` và `@Target`:

| `@Retention` | Có trong `.class`? | Reflection thấy? | Dùng cho |
|---|---|---|---|
| `SOURCE` | Không | Không | Compiler & processor: `@Override`, Lombok `@Getter` |
| `CLASS` (**mặc định**) | Có | **Không** | Công cụ phân tích bytecode |
| `RUNTIME` | Có | **Có** | Spring, Jackson, JPA, custom reflection |

Điểm khiến rất nhiều dev vấp ngã: **mặc định của `@Retention` là `CLASS`, không phải `RUNTIME`**. Nếu quên khai báo `@Retention(RetentionPolicy.RUNTIME)`, `javac` vẫn ghi nhãn vào attribute `RuntimeInvisibleAnnotations` trong file `.class`, nhưng JVM không nạp nó lên bộ nhớ nên `getAnnotation()` luôn trả `null`. Đó chính là lỗi thứ hai ở Mục 1.1.

- **`@Target`** giới hạn vị trí được phép gắn: `TYPE` (class, interface, enum, record), `FIELD`, `METHOD`, `PARAMETER`, `CONSTRUCTOR`, `RECORD_COMPONENT` (từ Java 16), `TYPE_USE` (từ Java 8, như `List<@NonNull String>`). Nếu không ghi `@Target`, nhãn gắn được hầu hết chỗ; nên luôn ghi rõ để compiler báo lỗi ngay khi gắn nhầm.
- **Element** (thuộc tính của annotation, khai báo như method không tham số, ví dụ `String mask() default "***";`) chỉ chấp nhận kiểu nguyên thuỷ, `String`, `Class<?>`, `enum`, annotation khác và mảng của chúng; giá trị truyền vào phải là **hằng số lúc biên dịch** (nên không viết được `@Cacheable(ttl = Duration.ofMinutes(5))`). Element tên `value` có thể bỏ tên khi viết: `@RequiresPermission("ORDER_REFUND")`.
- **Với Java `record` (Java 16+):** annotation gắn trên thành phần record (`record Customer(@Sensitive String phone)`) sẽ được compiler tự động **lan** sang field `private final`, method accessor `phone()`, tham số constructor và `RecordComponent`, tuỳ theo `@Target` của annotation cho phép vị trí nào.

### 2.2 Lưu trữ bytecode, kế thừa và composed annotation

Quá trình một annotation `@Retention(RUNTIME)` đi từ mã nguồn tới lúc code đọc được gồm 5 bước:

1. **Biên dịch:** `javac` lưu nhãn vào attribute `RuntimeVisibleAnnotations` trong file `.class` (bỏ qua các element đang mang giá trị `default`).
2. **Nạp class:** JVM giữ lại dữ liệu byte thô của attribute này, **chưa** cấp phát object annotation nào.
3. **Lần đọc đầu tiên:** khi bạn gọi `field.getAnnotation(Sensitive.class)`, JDK phân tích dữ liệu thô và tạo một **dynamic proxy** cài đặt interface `Sensitive`.
4. **Cache nội bộ:** kết quả phân tích được cache trên object `Field`/`Class`, nhưng lưu ý `getDeclaredFields()` **luôn trả về mảng bản sao mới** mỗi lần gọi nên gọi lặp lại vẫn mất phần lớn chi phí tra cứu.
5. **Bất biến lúc chạy:** không có API chuẩn nào cho phép sửa giá trị annotation sau khi class đã nạp.

Hai quy tắc hay gây hiểu nhầm khi đọc annotation:

- **Java không tự kế thừa annotation trên method, field hay interface:** meta-annotation `@Inherited` chỉ có tác dụng khi gắn lên **class** (class con thấy nhãn của class cha). Nếu bạn gắn `@Sensitive` trên method của interface, gọi `Impl.class.getMethod(...).getAnnotation(...)` sẽ trả về `null`.
- **Composed annotation là tính năng của Spring, không phải Java thuần:** `@RestController` mang meta-annotation `@Controller` và `@ResponseBody`, còn `@Controller` lại mang `@Component`. Với Java thuần, `OrderController.class.getAnnotation(Component.class)` trả về `null` vì `@Component` không gắn trực tiếp. Spring dùng `MergedAnnotations` / `AnnotatedElementUtils` (cùng `@AliasFor` để ánh xạ thuộc tính như `@GetMapping("/orders")` xuống `@RequestMapping`) để duyệt nhiều tầng và qua cả interface/class cha.

### 2.3 Reflection API, chi phí và cách Spring dùng reflection

Cửa vào của reflection là `Class<?>` (`Order.class`, `obj.getClass()`, hoặc `Class.forName(...)`). Phân biệt nhanh hai nhóm method hay dùng nhầm:

| Method | Phạm vi trả về |
|---|---|
| `getDeclaredFields()` / `getDeclaredMethods()` | Mọi thành viên khai báo **trực tiếp trong class này** (gồm `private`), không gồm class cha |
| `getFields()` / `getMethods()` | Chỉ thành viên `public`, **bao gồm** cả phần kế thừa từ class cha / interface |
| `getDeclaredConstructor(Class<?>...)` | Constructor cụ thể theo danh sách kiểu tham số |
| `getRecordComponents()` | Thành phần của `record` (Java 16+) theo đúng thứ tự khai báo |

Khi framework khởi tạo object và gọi method bằng reflection, luồng đi gồm: tìm constructor → gọi **`setAccessible(true)`** nếu không phải `public` (bỏ qua kiểm tra quyền truy cập ở tầng Java) → `constructor.newInstance(deps)` → tìm `Method` → `method.invoke(target, args)`. Nếu method bên trong ném bất kỳ exception nào, `invoke()` sẽ **bọc** nó trong `InvocationTargetException`; lỗi gốc nằm ở `e.getCause()`.

Ba khoản chi phí của reflection cần phân biệt rõ:

1. **Tra cứu cấu trúc** (`getDeclaredFields`, `getDeclaredMethod`, `Class.forName`): đắt nhất vì phải tìm kiếm metadata và tạo bản sao object `Field`/`Method` mới. Cách xử lý duy nhất đúng là **tra một lần, cache theo `Class`**.
2. **Kiểm tra quyền truy cập** ở mỗi lần `invoke`/`get`, trừ khi đã gọi `setAccessible(true)` một lần lúc khởi tạo.
3. **Gọi gián tiếp & boxing tham số:** khó cho JIT inline hơn gọi trực tiếp. Từ **JDK 18 (JEP 416)**, phần lõi reflection đã chuyển sang cài đặt bằng `MethodHandle`, giúp các lời gọi lặp lại trên `Method`/`Field` đã cache nhanh hơn đáng kể, nhưng tra cứu không cache vẫn đắt như cũ.

**Đọc kiểu generic lúc chạy:** dù **type erasure** xoá tham số kiểu trên instance (`List<OrderItem>` và `List<String>` chung một `Class` là `ArrayList.class`), khai báo generic trên field, tham số và kiểu trả về vẫn nằm trong chữ ký bytecode. Gọi `field.getGenericType()` trả về `ParameterizedType`, giúp Jackson và Spring biết phải deserialize JSON thành `List<OrderItem>` thay vì `List<Object>`.

Sơ đồ dưới đây mô tả cách Spring Boot xử lý `OrderController` — tách bạch rõ việc nặng làm **một lần lúc startup** và đường nóng khi có request:

```flow
title: Spring dùng ASM, annotation và reflection cho OrderController
actors: Spring container, ASM (đọc .class), Reflection API, OrderController
Spring container -> ASM (đọc .class): quét package com.shopnow | Component scan đọc bytecode trực tiếp, chưa nạp class vào JVM.
ASM (đọc .class) --> Spring container: OrderController có @RestController | Mang meta-annotation @Component nên được chọn làm bean.
Spring container -> Reflection API: Class.forName + getDeclaredConstructors() | Chỉ lúc này mới nạp class và soi constructor để inject.
Reflection API -> OrderController: constructor.newInstance(orderService) | Khởi tạo bean bằng reflection.
Spring container -> Reflection API: getMethods() + đọc @PostMapping | Dựng sẵn bảng ánh xạ "URL + HTTP method -> Method" một lần lúc startup.
note: Ứng dụng sẵn sàng. Request POST /orders tới.
Spring container -> Spring container: tra bảng ánh xạ, lấy Method placeOrder | Không quét lại annotation trên đường nóng.
Spring container -> OrderController: method.invoke(controller, request) | Jackson đã parse JSON theo field/generic type; @Valid đã chạy.
OrderController --> Spring container: OrderResponse | Jackson serialize kết quả thành JSON qua serializer đã cache.
```

Nhìn sơ đồ này bạn thấy ngay nguyên tắc vàng: Spring không quét annotation trên mỗi request, và Spring dùng **ASM** đọc thẳng file `.class` khi component scan để tránh nạp hàng nghìn class không phải bean vào bộ nhớ JVM.

### 2.4 Annotation processor và giới hạn module từ Java 9–17

Khi muốn **loại bỏ hoàn toàn reflection lúc chạy**, hệ sinh thái Java dùng **annotation processor** (`javax.annotation.processing.Processor`, đăng ký qua `META-INF/services/javax.annotation.processing.Processor` hoặc cấu hình compiler):

1. `javac` phân tích mã nguồn thành cây cú pháp (AST) và tìm các annotation liên quan.
2. `javac` gọi `process()` của processor; processor sinh ra file `.java` mới (ví dụ MapStruct sinh `OrderMapperImpl.java`).
3. `javac` biên dịch tiếp file mới sinh (có thể lặp nhiều vòng) cho tới khi không còn file mới.
4. Bytecode đầu ra chạy nhanh như code viết tay, không tốn thời gian quét lúc khởi động (rất phù hợp với GraalVM Native Image, Micronaut, Quarkus; Spring Boot 3 cũng bổ sung bước AOT lúc build). Lỗi cấu hình (như MapStruct thiếu field ánh xạ) bị chặn ngay lúc build.

Riêng **Lombok** là trường hợp đặc biệt: nó can thiệp trực tiếp vào AST nội bộ của `javac` thay vì sinh file mới, nên thường cần nâng phiên bản theo mỗi bản JDK mới.

**Giới hạn reflection sâu từ Java 9 (JPMS):** trước đây `setAccessible(true)` mở được cả field `private` bên trong JDK (như `String.value`). Hệ thống module của Java siết dần quyền này:

| Phiên bản JDK | Reflection sâu vào nội bộ JDK (`java.*`) |
|---|---|
| Java 8 | Cho phép hoàn toàn |
| Java 9–15 | Cho phép kèm cảnh báo (`--illegal-access=permit`) |
| Java 16 (JEP 396) | Chặn mặc định |
| Java 17+ (JEP 403) | Chặn hẳn, bỏ `--illegal-access`; ném `InaccessibleObjectException`, chỉ mở tạm bằng `--add-opens` |

Code ứng dụng nằm trên classpath (unnamed module) vẫn reflection lẫn nhau bình thường; lỗi `InaccessibleObjectException` khi nâng lên Java 17/21 chủ yếu đến từ thư viện cũ chọc vào nội bộ JDK — hướng đúng là nâng thư viện, chỉ dùng `--add-opens` làm biện pháp tạm thời.

## 3. Triển khai thực tế và kiểm thử

Mục này giải quyết trọn vẹn bài toán che log của ShopNow bằng Java 21 và Spring Boot 3.x, kèm custom interceptor, Bean Validation, xử lý lỗi cờ `-parameters` và unit test canh gác.

### 3.1 Khai báo `@Sensitive` và `LogMasker` cache theo `Class`

Để sửa dứt điểm lỗi thứ hai ở Mục 1.1, `@Sensitive` bắt buộc có `@Retention(RetentionPolicy.RUNTIME)` và khai báo `@Target` cho cả `FIELD` lẫn `RECORD_COMPONENT` để dùng mượt trên Java 21 `record`:

```java
@Documented
@Retention(RetentionPolicy.RUNTIME) // bắt buộc để reflection đọc được lúc chạy
@Target({ElementType.FIELD, ElementType.RECORD_COMPONENT})
public @interface Sensitive {

    MaskStyle style() default MaskStyle.FULL;

    enum MaskStyle { FULL, KEEP_LAST_4 }
}

public record CustomerDto(
        long id,
        String name,
        @Sensitive(style = Sensitive.MaskStyle.KEEP_LAST_4) String phone,
        @Sensitive String email,
        String city) {}
```

Vì `RECORD_COMPONENT` và `FIELD` cùng nằm trong `@Target`, `javac` lan annotation xuống field `private final` của record nên một logic đọc `Field` xử lý được cả `record` lẫn class thường.

Để sửa lỗi đốt 15% CPU ở Mục 1.1, `LogMasker` tách thành hai pha: **phân tích class một lần** và lưu kế hoạch (`FieldPlan`) vào `ConcurrentHashMap<Class<?>, List<FieldPlan>>`:

```java
public final class LogMasker {
    private record FieldPlan(Field field, Sensitive sensitive) {}

    private static final ConcurrentHashMap<Class<?>, List<FieldPlan>> PLANS =
            new ConcurrentHashMap<>();

    public static String toMaskedString(Object obj) {
        if (obj == null) return "null";
        List<FieldPlan> plan = PLANS.computeIfAbsent(obj.getClass(), LogMasker::analyze);
        StringBuilder sb = new StringBuilder(obj.getClass().getSimpleName()).append('[');
        for (int i = 0; i < plan.size(); i++) {
            FieldPlan p = plan.get(i);
            Object val = read(p.field(), obj);
            sb.append(p.field().getName()).append('=')
              .append(p.sensitive() == null ? val : mask(val, p.sensitive().style()));
            if (i < plan.size() - 1) sb.append(", ");
        }
        return sb.append(']').toString();
    }

    private static List<FieldPlan> analyze(Class<?> type) {
        List<FieldPlan> list = new ArrayList<>();
        for (Field f : type.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue; // bỏ hằng số, logger
            f.setAccessible(true);                             // mở quyền 1 lần duy nhất
            list.add(new FieldPlan(f, f.getAnnotation(Sensitive.class)));
        }
        return List.copyOf(list);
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

Ba chi tiết quyết định hiệu năng và độ chính xác của đoạn code trên:

- **`ConcurrentHashMap.computeIfAbsent` theo `Class<?>`:** mỗi DTO chỉ chạy `getDeclaredFields()` và `setAccessible(true)` đúng một lần suốt vòng đời ứng dụng.
- **Thứ tự field:** đặc tả JVM không cam kết thứ tự của `getDeclaredFields()` (dù HotSpot thường giữ thứ tự khai báo). Nếu làm việc thuần với `record` và cần thứ tự ổn định tuyệt đối, hãy dùng `type.getRecordComponents()`.
- **Biến thể cho log JSON:** nếu dự án serialize log qua Jackson, cách sạch hơn là viết custom `JsonSerializer` gắn qua `AnnotationIntrospector` vì Jackson đã cache serializer theo kiểu dữ liệu.

Sơ đồ dưới đây cho thấy sự khác biệt giữa lần gọi đầu (cold) và các request tiếp theo (hot) của `LogMasker`:

```flow
title: LogMasker: phân tích reflection 1 lần, dùng lại cho mọi request
actors: Request thread, PLANS (Cache), Reflection API, CustomerDto
Request thread -> PLANS (Cache): computeIfAbsent(CustomerDto.class) | Lần đầu gặp CustomerDto (cache miss).
PLANS (Cache) -> Reflection API: getDeclaredFields() + setAccessible(true) | Quét annotation @Sensitive 1 lần duy nhất.
Reflection API --> PLANS (Cache): List<FieldPlan> bất biến
PLANS (Cache) --> Request thread: trả về plan
Request thread -> CustomerDto: field.get(dto) + mask phone/email | Kết quả: phone=***4567, email=***.
note: Request thứ 2..N tới (cache hit trên đường nóng)
Request thread -> PLANS (Cache): computeIfAbsent(CustomerDto.class) | Lấy ngay List<FieldPlan> có sẵn, không gọi getDeclaredFields.
Request thread -> CustomerDto: field.get(dto) + mask | Không còn điểm nghẽn CPU khi chạy profiler.
```

Viết thêm một cặp JUnit test ngắn — test hành vi che dữ liệu và **test canh gác** để chặn sớm trường hợp quên `@Retention(RUNTIME)` hoặc thêm field nhạy cảm mới mà quên gắn nhãn:

```java
@Test
void masksSensitiveFieldsAndGuardsRetention() throws Exception {
    var dto = new CustomerDto(42, "An", "0901234567", "an@shopnow.vn", "Huế");
    String masked = LogMasker.toMaskedString(dto);

    assertThat(masked).contains("phone=***4567", "email=***")
                      .doesNotContain("0901234567", "an@shopnow.vn");

    // Bắt lỗi quên @Sensitive trên mọi field tên nhạy cảm của CustomerDto
    for (Field f : CustomerDto.class.getDeclaredFields()) {
        if (f.getName().matches(".*(phone|email|card).*")) {
            assertThat(f.getAnnotation(Sensitive.class)).isNotNull();
        }
    }
}
```

### 3.2 Annotation kiểm tra quyền API và custom Bean Validation

Trong Spring MVC, bạn không cần tự quét controller bằng reflection: `HandlerMethod` đã được Spring dựng sẵn lúc startup và tự hỗ trợ composed annotation:

```java
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface RequiresPermission {
    String value(); // ví dụ "ORDER_REFUND"
}

public class PermissionInterceptor implements HandlerInterceptor {
    private final PermissionChecker checker;

    public PermissionInterceptor(PermissionChecker checker) {
        this.checker = checker;
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
        if (!(handler instanceof HandlerMethod hm)) return true;
        RequiresPermission rp = hm.getMethodAnnotation(RequiresPermission.class);
        if (rp == null || checker.currentUserHas(rp.value())) return true;
        res.setStatus(HttpServletResponse.SC_FORBIDDEN);
        return false;
    }
}
```

Đăng ký interceptor qua `WebMvcConfigurer.addInterceptors(...)`. Nếu dự án đã có Spring Security, ưu tiên `@PreAuthorize("hasAuthority('ORDER_REFUND')")` với `@EnableMethodSecurity` vì áp dụng được cho cả lớp `@Service` chứ không chỉ controller.

Tương tự, với quy tắc kiểm tra dữ liệu lặp lại (như mã SKU dạng `ABC-12345`), hãy khai báo ràng buộc **Jakarta Bean Validation** bằng meta-annotation `@Constraint`:

```java
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Constraint(validatedBy = SkuValidator.class) // nối nhãn với người đọc
public @interface ValidSku {
    String message() default "Mã SKU phải có dạng ABC-12345";
    Class<?>[] groups() default {};
    Class<? extends Payload>[] payload() default {};
}

class SkuValidator implements ConstraintValidator<ValidSku, String> {
    private static final Pattern SKU = Pattern.compile("^[A-Z]{3}-\\d{5}$");

    @Override
    public boolean isValid(String value, ConstraintValidatorContext ctx) {
        return value == null || SKU.matcher(value).matches(); // để @NotNull lo null
    }
}
```

Ba element `message`, `groups`, `payload` là bắt buộc theo đặc tả Bean Validation (thiếu sẽ lỗi ngay lúc startup). Quy ước chuẩn là trả `true` khi `value == null` để tách trách nhiệm rõ ràng với `@NotNull`. Kiểm chứng nhanh bằng `Validation.buildDefaultValidatorFactory().getValidator().validate(new CreateProductRequest("abc-123", "Áo"))`.

### 3.3 Lỗi mất tên tham số trên Spring Boot 3.2+ và cờ `-parameters`

Khi nâng lên **Spring Framework 6.1 / Spring Boot 3.2**, rất nhiều dự án gặp lỗi runtime trên endpoint viết `@PathVariable long id` (không ghi tường minh `@PathVariable("id")`):

```text
Name for argument of type [long] not specified, and parameter name
information not available via reflection. Ensure that the compiler
uses the '-parameters' flag.
```

Mặc định `javac` không ghi tên tham số vào `.class`, nên `Parameter.getName()` chỉ trả về `arg0`, `arg1`. Spring Boot 3.1 trở về trước đọc dự phòng từ bảng debug local variable, nhưng từ Boot 3.2 cơ chế này bị loại bỏ.

Nếu dùng `spring-boot-starter-parent`, cờ này đã bật sẵn; nếu tự quản lý POM hoặc dùng Gradle, bật tường minh:

```xml
<plugin>
  <groupId>org.apache.maven.plugins</groupId>
  <artifactId>maven-compiler-plugin</artifactId>
  <configuration>
    <parameters>true</parameters>
  </configuration>
</plugin>
```

Với Gradle: `tasks.withType(JavaCompile).configureEach { options.compilerArgs.add("-parameters") }`. Kiểm chứng file `.class` sau khi build bằng lệnh `javap -v target/classes/.../OrderController.class` — phải xuất hiện attribute `MethodParameters`. Bật cờ này còn giúp Jackson (deserialize constructor) và Spring Data (tham số `@Query`) hoạt động mượt không cần lặp tên biến.

## 4. Bẫy thường gặp và sự cố

Mọi bẫy dưới đây đều biên dịch qua bình thường và chỉ lộ ra khi chạy test hoặc lên production.

### 4.1 Quên `@Retention(RetentionPolicy.RUNTIME)`

- **Triệu chứng:** Annotation tự viết hoàn toàn "vô hình": không ném exception, không log lỗi, nhưng logic che dữ liệu hay kiểm tra quyền bị bỏ qua âm thầm.
- **Nguyên nhân:** `@Retention` mặc định là `RetentionPolicy.CLASS`; `javac` ghi vào `.class` nhưng JVM không nạp lên bộ nhớ cho reflection.
- **Cách phát hiện:** Chạy unit test gọi `getAnnotation(...)` kiểm tra khác `null`, hoặc chạy `javap -v` thấy `RuntimeInvisibleAnnotations` thay vì `RuntimeVisibleAnnotations`.
- **Cách sửa:** Bổ sung `@Retention(RetentionPolicy.RUNTIME)` và kiểm tra bắt buộc trong mọi PR tạo annotation mới.

### 4.2 Annotation trên interface hoặc class cha bị "mất tích"

- **Triệu chứng:** Gắn `@RequiresPermission` hoặc `@Sensitive` lên method của interface hay class cha, nhưng code reflection đọc trên `Method` của class cài đặt luôn nhận `null`.
- **Nguyên nhân:** Java thuần không kế thừa annotation trên method, field hay interface; `@Inherited` chỉ hoạt động cho annotation gắn trên `class`.
- **Cách phát hiện:** Debug kiểm tra `method.getDeclaringClass()` so với class/interface thực sự mang annotation.
- **Cách sửa:** Gắn nhãn trực tiếp lên class/method được đọc, hoặc dùng `AnnotatedElementUtils.findMergedAnnotation(...)` / `MergedAnnotations` của Spring để duyệt qua toàn bộ cây kế thừa và meta-annotation.

### 4.3 Tra cứu reflection không cache trên đường nóng

- **Triệu chứng:** CPU tăng tuyến tính theo RPS; flame graph từ async-profiler hoặc JFR hiển thị `Class.getDeclaredFields`, `Class.getDeclaredMethod` hoặc `Class.forName` nằm top đầu.
- **Nguyên nhân:** Mỗi request lại gọi tra cứu metadata và tạo mới mảng bản sao `Field`/`Method` (tốn allocation và lookup).
- **Cách phát hiện:** Chạy async-profiler / JFR 30 giây dưới tải hoặc grep các lời gọi `getDeclaredFields`/`getDeclaredMethod` trong package `service`, `controller`, `filter`.
- **Cách sửa:** Phân tích một lần và cache kết quả theo `Class<?>` trong `ConcurrentHashMap` (như `LogMasker` ở Mục 3.1) hoặc dựng sẵn bảng ánh xạ lúc startup.

### 4.4 `InvocationTargetException` che mất lỗi gốc

- **Triệu chứng:** Log production chỉ ghi vỏn vẹn `java.lang.reflect.InvocationTargetException: null`, không ai biết nghiệp vụ bên trong đã ném lỗi gì.
- **Nguyên nhân:** `Method.invoke()` và `Constructor.newInstance()` luôn bọc mọi exception bên trong thành `InvocationTargetException` có message `null`.
- **Cách phát hiện:** Mở rộng phần `Caused by:` trong stack trace hoặc kiểm tra các khối `catch (ReflectiveOperationException e)` chỉ log `e.getMessage()`.
- **Cách sửa:** Bắt riêng `InvocationTargetException`, lấy `e.getCause()` để log đầy đủ stack trace hoặc bọc lại bằng unchecked exception giữ nguyên `cause`.

:::pitfall Gọi `@Transactional`, `@Async` hay `@Cacheable` trên object tự `new`
Annotation của Spring chỉ hoạt động trên bean do Spring container quản lý, vì container đọc nhãn lúc khởi tạo và bọc bean bằng proxy AOP. Gọi `new OrderService().placeOrder()` (hoặc gọi nội bộ `this.otherMethod()` trong cùng class) sẽ đi thẳng vào object thật, bỏ qua hoàn toàn proxy — transaction và cache không chạy dù nhãn vẫn nằm đó.
:::

## 5. Trade-off, so sánh và khi nào không dùng

| Cách tiếp cận | Lỗi lộ ra khi | Hiệu năng lúc chạy | Thời gian startup | Linh hoạt | Phù hợp khi |
|---|---|---|---|---|---|
| **Viết tay / Interface + đa hình** | Biên dịch | Nhanh nhất | Không ảnh hưởng | Thấp (phải sửa từng class) | Số class ít, logic từng class khác nhau |
| **Annotation + Reflection (có cache)** | Startup / Runtime | Tốt sau khi cache, vẫn tốn gọi gián tiếp | Tăng theo số class quét | Cao (hỗ trợ plugin, nạp động) | Quy tắc chung cho nhiều class (Spring, Jackson, LogMasker) |
| **Annotation + Processor (compile-time)** | Biên dịch | Như code viết tay | Rất thấp (hợp Native Image) | Chỉ xử lý class có lúc build | Sinh code lặp (MapStruct, Lombok, Dagger, Micronaut) |

**Khi nào KHÔNG nên dùng reflection:**

- **Interface, đa hình hoặc lambda giải quyết được bài toán:** dùng reflection gọi method theo tên làm mất hoàn toàn kiểm tra kiểu của compiler và khiến IDE không tìm được nơi gọi khi refactor.
- **Chọc vào field `private` của JDK hoặc thư viện bên ngoài:** code rất mong manh khi nâng cấp thư viện và bị chặn cứng bởi JPMS trên Java 17+.
- **Hệ thống cần khởi động tức thời (serverless, GraalVM Native Image):** reflection động buộc phải khai báo metadata thủ công cho native build; hãy ưu tiên annotation processor hoặc cơ chế AOT của Spring Boot 3.

Cây quyết định nhanh khi thiết kế quy tắc chung trong dự án Java:

```text
Có cần đọc cấu trúc nhiều class chưa biết trước lúc chạy?
├─ Không (interface / lambda / generic đủ) -> KHÔNG dùng reflection
└─ Có (quy tắc chung cho hàng chục class)
   ├─ Cần hiệu năng tối đa / lỗi lộ lúc build -> Annotation processor
   └─ Chấp nhận đọc lúc chạy / startup
      ├─ Bắt buộc @Retention(RUNTIME) + @Target rõ ràng
      └─ Phân tích 1 lần, cache theo Class, kèm unit test canh gác
```

## 6. Checklist khi Review PR

- **Annotation tự viết để đọc lúc chạy đã có `@Retention(RetentionPolicy.RUNTIME)` và `@Target` chưa?** Nếu dùng với Java `record`, kiểm tra có đủ `RECORD_COMPONENT` / `FIELD` như kỳ vọng không.
- **Mọi lời gọi `getDeclaredFields()`, `getDeclaredMethod()`, `Class.forName()` đã được cache theo `Class<?>` chưa?** Cấm gọi trực tiếp trong vòng lặp hoặc luồng xử lý request.
- **Code đọc annotation có cần hỗ trợ composed annotation hoặc interface không?** Nếu có, dùng `MergedAnnotations` / `AnnotatedElementUtils` của Spring thay vì `getAnnotation()` thuần.
- **Có khối `catch (InvocationTargetException)` nào làm mất `e.getCause()` không?** Luôn bóc nguyên nhân gốc khi log hoặc ném tiếp.
- **Dự án Spring Boot 3.2+ đã bật cờ `-parameters` trong Maven/Gradle chưa?** Đảm bảo không lỗi mất tên `@PathVariable` / `@RequestParam` sau khi build.

## 7. Góc phỏng vấn

:::interview "Annotation là gì? `@Retention` có những giá trị nào và vì sao annotation tự viết hay 'không có tác dụng'?"
**Annotation** là siêu dữ liệu (metadata) thụ động gắn vào code; tự nó không chạy logic nào mà phải có người đọc ở một trong ba thời điểm: **compiler** (`@Override`), **annotation processor** lúc biên dịch (Lombok, MapStruct) hoặc **reflection** lúc chạy (Spring, Jackson, JPA).

**`@Retention`** quyết định vòng đời của nhãn: `SOURCE` (chỉ có trong mã nguồn), `CLASS` (**mặc định** — có trong `.class` nhưng reflection không thấy), và `RUNTIME` (nạp vào bộ nhớ JVM cho reflection đọc). **`@Target`** giới hạn vị trí gắn (`TYPE`, `FIELD`, `METHOD`, `RECORD_COMPONENT`...). Annotation tự viết hay "vô tác dụng" nhất là do quên `@Retention(RUNTIME)`, hoặc gắn lên method của interface/class cha trong khi Java thuần không kế thừa annotation ở các vị trí này (`@Inherited` chỉ áp dụng cho class).

**Follow-up hay gặp:**
- *"Annotation processor khác reflection lúc chạy ở điểm nào?"* → Annotation processor chạy trong `javac` để sinh mã nguồn/bytecode mới (MapStruct, Micronaut), nên lỗi lộ lúc build, chạy nhanh như viết tay và startup nhẹ; reflection đọc lúc chạy nên linh hoạt hơn nhưng dễ lộ lỗi muộn và tăng thời gian khởi động.
- *"Vì sao `@Transactional` không có tác dụng khi bạn tự gọi `new OrderService().placeOrder()`?"* → Vì annotation chỉ là nhãn; Spring đọc nhãn lúc khởi tạo bean và bọc bean trong một proxy AOP. Object tự `new` không đi qua container nên không có proxy mở/commit transaction.

**Bị trừ điểm:** nói annotation "tự động mở transaction" mà không nêu ai đọc nó; không biết mặc định của `@Retention` là `CLASS`.
:::

:::interview "Reflection là gì? Spring dùng reflection thế nào để vẫn giữ hiệu năng cao, và có giới hạn gì ở Java 17+?"
**Reflection** là khả năng đọc cấu trúc class (`Class`, `Field`, `Method`, `Constructor`, generic type qua `getGenericType()`) và tạo object / gọi method lúc chạy.

Spring tối ưu hiệu năng theo hai bước: khi **component scan**, Spring dùng **ASM** đọc trực tiếp bytecode `.class` mà chưa nạp class vào JVM; sau đó chỉ nạp các class là bean, khởi tạo qua `Constructor.newInstance`, và dựng sẵn bảng ánh xạ URL → `Method` **một lần lúc khởi động** (cùng cache metadata của Jackson/Hibernate) để đường nóng request chỉ gọi `invoke()` mà không quét lại annotation.

**Giới hạn:** mất kiểm tra kiểu lúc biên dịch; tra cứu lặp lại rất đắt nếu không cache; lỗi bên trong bị bọc trong `InvocationTargetException`; và từ **Java 16/17 (JEP 396/403)**, hệ thống module JPMS chặn reflection sâu (`setAccessible(true)`) vào nội bộ JDK bằng `InaccessibleObjectException` (chỉ mở tạm bằng `--add-opens`).

**Follow-up hay gặp:**
- *"Vì sao Quarkus, Micronaut hay GraalVM Native Image hạn chế reflection lúc chạy?"* → Vì native image biên dịch trước (AOT) theo phân tích tĩnh (closed-world assumption); các class/method chỉ được gọi động qua reflection không dễ phát hiện lúc build và làm tăng kích thước ảnh cũng như thời gian startup.
- *"Nâng Spring Boot 3.2 gặp lỗi thiếu tên tham số `@PathVariable` thì sửa thế nào?"* → Spring Framework 6.1 bỏ cơ chế đọc tên từ debug table và yêu cầu bật cờ `-parameters` cho `javac` (trong `maven-compiler-plugin` hoặc `JavaCompile` của Gradle), kiểm chứng bằng `javap -v` thấy `MethodParameters`.

**Bị trừ điểm:** phán chung chung "reflection quá chậm không nên dùng" mà không tách bạch chi phí tra cứu (cache được) với chi phí gọi; hoặc quên xử lý `e.getCause()` của `InvocationTargetException`.
:::

## Key takeaways

- Annotation là nhãn thụ động; nó chỉ có tác dụng khi compiler, annotation processor hoặc reflection lúc chạy đọc và xử lý nó.
- `@Retention` mặc định là `CLASS`: mọi annotation tự viết cho reflection bắt buộc phải khai báo `@Retention(RetentionPolicy.RUNTIME)` và `@Target` rõ ràng.
- Java thuần không kế thừa annotation trên method, field, interface và không đọc meta-annotation; hãy dùng `MergedAnnotations` của Spring khi cần.
- Chi phí lớn nhất của reflection nằm ở tra cứu (`getDeclaredFields`/`getDeclaredMethod`); luôn phân tích một lần lúc khởi động và cache theo `Class<?>`.
- Bật cờ `-parameters` cho `javac` trên Spring Boot 3.2+ và nhớ rằng Java 17+ chặn mặc định reflection sâu vào nội bộ JDK (`InaccessibleObjectException`).
