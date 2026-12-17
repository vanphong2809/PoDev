---
id: art-spring-boot-testing
slug: spring-boot-testing
title: "Kiểm thử Spring Boot: unit test, slice test, @SpringBootTest và Testcontainers"
summary: "Cách xây bộ test Spring Boot 3 vừa nhanh vừa bắt được lỗi thật: chọn đúng unit test, @WebMvcTest, @DataJpaTest, tối ưu context caching với @MockitoBean, chạy PostgreSQL thật bằng Testcontainers @ServiceConnection và checklist review PR."
topic: spring
subtopic: "Testing"
level: intermediate
readTimeMin: 22
tags: [spring-boot, testing, webmvctest, datajpatest, springboottest, testcontainers, mockito]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-16, q-spring-17, q-spring-18]
relatedArticles: [spring-mvc-rest-basics, spring-data-jpa-basics]
---

Một bộ test tệ trên dự án Spring Boot luôn rơi vào một trong hai thái cực: chạy mất 20 phút khiến cả team lờ đi không chạy trước khi push, hoặc chạy vèo 30 giây toàn màu xanh trên H2 nhưng vừa lên production đã nổ lỗi SQL. Chọn sai loại test và vô tình phá vỡ **context cache** là hai nguyên nhân phổ biến nhất. Bài này cho bạn thấy cách kết hợp unit test, slice test, `@SpringBootTest` và Testcontainers `@ServiceConnection` để bộ test vừa nhanh vừa đáng tin.

*(Đã phân biệt được `@WebMvcTest` và `@DataJpaTest`? Bạn có thể nhảy thẳng sang Mục 2.3 để xem luồng Testcontainers `@ServiceConnection` và Mục 3 để tối ưu context cache và đo `missCount`.)*

## 1. Bài toán thực tế và bản chất của kiểm thử Spring Boot

### 1.1 Nỗi đau trong codebase thực tế

Bộ test của `order-service` ở **ShopNow** có 400 test case nhưng mất tới **18 phút** trên CI, trong khi lỗi SQL vẫn lọt ra production. Mở một class test điển hình trong repo là thấy ngay nguyên nhân:

```java
// TRƯỚC KHI TỐI ƯU: 3 lỗi làm bộ test vừa chậm vừa cho cảm giác an toàn giả
@SpringBootTest                             // Lỗi 1: dựng cả ứng dụng chỉ để test công thức trừ voucher!
@DirtiesContext                             // Lỗi 2: huỷ sạch ApplicationContext sau mỗi class test
class VoucherDiscountTest {
    @Autowired OrderService orderService;
    @MockitoBean OrderRepository orders;    // Lỗi 3: mỗi class 1 tổ hợp mock khác nhau -> phá context cache
    @MockitoBean VoucherService vouchers;
    @MockitoBean EmailClient emailClient;

    @Test
    void appliesVoucherDiscount() {
        when(vouchers.discountFor("SALE10", 500_000L)).thenReturn(50_000L);
        when(orders.save(any())).thenAnswer(inv -> inv.getArgument(0));
        Order order = orderService.placeOrder(requestWith(500_000L, "SALE10"));
        assertThat(order.totalVnd()).isEqualTo(450_000L);
    }
}
```

Cùng lúc đó, toàn bộ test repository lại chạy trên **H2** (database trong bộ nhớ): một câu query dùng kiểu `jsonb` của PostgreSQL qua mặt CI ngon lành rồi nổ lỗi cú pháp trên production; câu khác trả kết quả sai vì H2 và PostgreSQL so sánh chuỗi hoa/thường (collation) khác nhau. Log CI in ra dòng `Started OrderServiceApplication in 12.4 seconds` tới hơn 20 lần trong một lần build.

### 1.2 Bản chất và mô hình tư duy

Mọi test trong Spring Boot đều được phân loại theo **độ lớn của phần ứng dụng bị khởi động**:
- **Unit test:** tự `new` class cần test với phụ thuộc là **mock** (object giả lập hành vi), không khởi động Spring, chạy trong vài mili giây.
- **Slice test:** chỉ khởi động **một lát (slice)** gồm các bean của đúng một tầng, phổ biến nhất là `@WebMvcTest` (tầng HTTP/MVC) và `@DataJpaTest` (tầng JPA/repository).
- **Integration test (`@SpringBootTest`):** dựng toàn bộ `ApplicationContext`, có thể mở server thật và kết nối database thật trong Docker qua **Testcontainers**.

**Nguyên tắc cốt lõi:** mỗi bài test trả lời **đúng một câu hỏi** — hãy chọn loại test **nhẹ nhất** mà vẫn trả lời trung thực câu hỏi đó.

```text
          ít, chậm, sát production
                    /\
                   /  \     @SpringBootTest + Testcontainers
                  /----\    (luồng xuyên tầng, bảo mật, transaction)
                 /      \   @WebMvcTest, @DataJpaTest (slice test)
                /--------\  (hợp đồng HTTP / query PostgreSQL thật)
               /          \ Unit test thuần JUnit (không Spring)
              /------------\(logic nghiệp vụ, tính giá, trạng thái)
          nhiều, chạy mili giây
```

Bảng tóm tắt phạm vi khởi động của 4 mức test trong Spring Boot 3.4+:

| Loại test | Bean được Spring tạo | Không được tạo | Database |
|---|---|---|---|
| **Unit test** (không annotation Spring) | Không có (không dựng context) | Mọi thứ | Không |
| **`@WebMvcTest(OrderController.class)`** | Controller chỉ định, `@ControllerAdvice`, Jackson, filter, validation, `MockMvc` | `@Service`, `@Repository`, `@Component` thường | Không |
| **`@DataJpaTest`** | Repository, `EntityManager`, `DataSource`, JPA | Controller, `@Service` | Mặc định bị thay bằng H2; mỗi test chạy trong `@Transactional` và rollback |
| **`@SpringBootTest`** | Toàn bộ ứng dụng | Không bỏ gì | Theo cấu hình (ưu tiên Testcontainers) |

## 2. Unit test và Slice test: cắt gọn phạm vi khởi động

Mục này đi qua cách tách phần lớn test ra khỏi `@SpringBootTest`, giải thích cơ chế dựng slice bên trong Spring và cách thay H2 bằng PostgreSQL thật với `@ServiceConnection`.

### 2.1 Cơ chế dựng Slice test và bẫy đặt `@EnableXxx` trên class main

Khi bạn gắn `@WebMvcTest(OrderController.class)`, Spring TestContext thực hiện ba bước:
1. **Tắt auto-configuration chung**, chỉ nạp danh sách auto-configuration thuộc tầng web (Jackson, Bean Validation, `MockMvc`, Spring Security nếu có trên classpath) từ file `.imports` riêng của slice.
2. **Lọc component scan:** quét từ class `@SpringBootApplication`, nhưng chỉ giữ `@Controller`, `@ControllerAdvice`, `Filter`, `WebMvcConfigurer`, `Converter` — bỏ qua `@Service` và `@Repository`.
3. **Tìm cấu hình gốc:** đi ngược lên các package cha của class test cho tới khi gặp class gắn `@SpringBootConfiguration`.

Bởi bước 3 luôn nạp class main của ứng dụng, mọi annotation bạn đặt trực tiếp trên class `@SpringBootApplication` (như `@EnableJpaAuditing`, `@EnableScheduling`) đều bị kéo vào **mọi** slice test. Ví dụ: đặt `@EnableJpaAuditing` lên class main sẽ làm `@WebMvcTest` chết ngay lúc khởi động vì slice web không có JPA bean. Cách tránh rất đơn giản: luôn tách các `@EnableXxx` sang một class `@Configuration` riêng (`JpaAuditingConfig`).

### 2.2 Refactor Unit test và `@WebMvcTest`

Đoạn `VoucherDiscountTest` ở Mục 1.1 chỉ hỏi đúng một câu: *"Logic áp mã giảm giá của `OrderService` có tính ra 450.000 đ không?"* — không hề cần Spring. Nhờ `OrderService` dùng constructor injection, bạn tạo thẳng bằng `new` và test chạy dưới 5 ms:

```java
// SAU KHI SỬA: Unit test thuần JUnit + Mockito, 0 giây khởi động Spring
class OrderServiceTest {
    private final OrderRepository orders = mock(OrderRepository.class);
    private final VoucherService vouchers = mock(VoucherService.class);
    private final OrderService service = new OrderService(orders, vouchers);

    @Test
    void appliesVoucherDiscount() {
        when(vouchers.discountFor("SALE10", 500_000L)).thenReturn(50_000L);
        when(orders.save(any())).thenAnswer(inv -> inv.getArgument(0));

        Order order = service.placeOrder(requestWith(500_000L, "SALE10"));

        assertThat(order.totalVnd()).isEqualTo(450_000L);
    }
}
```

Còn câu hỏi *"API có trả 400 đúng format lỗi khi số lượng âm, và trả 201 + header `Location` khi hợp lệ không?"* thuộc về `@WebMvcTest` kết hợp **`MockMvc`** (gửi request HTTP giả trực tiếp qua `DispatcherServlet` mà không mở cổng mạng) và **`@MockitoBean`** (Spring Framework 6.2+ / Spring Boot 3.4+, thay thế cho `@MockBean` đã bị deprecated):

```java
@WebMvcTest(OrderController.class)
class OrderControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean OrderService orders; // slice web không tạo @Service nên phải mock

    @Test
    void rejectsNegativeQuantity() throws Exception {
        mvc.perform(post("/orders")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"customerId": 1, "lines": [{"sku": "SKU-1", "quantity": -5}]}
                    """))
           .andExpect(status().isBadRequest())
           .andExpect(jsonPath("$.errors[0].field").value("lines[0].quantity"));

        verifyNoInteractions(orders); // validation chặn từ tầng web, không chạm service
    }

    @Test
    void createsOrderAndReturnsLocationHeader() throws Exception {
        when(orders.placeOrder(any())).thenReturn(sampleOrder("ORD-1"));

        mvc.perform(post("/orders").contentType(APPLICATION_JSON).content(validJson()))
           .andExpect(status().isCreated())
           .andExpect(header().string("Location", "/orders/ORD-1"));
    }
}
```

### 2.3 `@DataJpaTest` trên PostgreSQL thật với Testcontainers `@ServiceConnection`

H2 có chế độ giả lập PostgreSQL (`MODE=PostgreSQL`), nhưng chỉ mô phỏng cú pháp cơ bản. Nó không giả lập được kiểu `jsonb`, mảng, `ON CONFLICT`, window function nâng cao, collation so sánh chuỗi, cách xử lý `NULL` trong unique index, migration Flyway/Liquibase viết cho PostgreSQL, cũng như hành vi khoá dòng và isolation level. Test xanh trên H2 chỉ chứng minh code chạy được trên H2.

**Testcontainers** chạy đúng image Docker PostgreSQL của production cho mỗi lần test. Từ Spring Boot 3.1, **`@ServiceConnection`** tự động đọc JDBC URL, cổng ngẫu nhiên, username và password từ container rồi ghi đè `spring.datasource.*` — thay thế hoàn toàn đoạn `@DynamicPropertySource` rườm rà trước đây.

Sơ đồ dưới đây minh hoạ vòng đời khởi động và dọn dẹp một bài test repository dùng Testcontainers `@ServiceConnection`:

```flow
title: Vòng đời @DataJpaTest + Testcontainers @ServiceConnection
actors: JUnit 5, Spring Boot Test, Docker / Postgres, Ryuk
JUnit 5 -> Docker / Postgres: khởi tạo field static @Container | Chạy 1 lần cho cả class, cấp cổng host ngẫu nhiên.
JUnit 5 -> Ryuk: khởi động container giám sát dọn dẹp | Đảm bảo dọn container kể cả khi JVM bị kill đột ngột.
Docker / Postgres --> JUnit 5: log báo sẵn sàng nhận kết nối | Postgres khởi tạo xong (đợi log ready lần thứ 2).
JUnit 5 -> Spring Boot Test: dựng slice @DataJpaTest | replace=NONE giữ nguyên DataSource thật.
Spring Boot Test -> Docker / Postgres: @ServiceConnection tự tiêm URL/port thật | Thắng cấu hình spring.datasource.*.
Spring Boot Test -> Docker / Postgres: chạy migration Flyway + từng @Test trong TX | Mỗi @Test rollback ở cuối.
JUnit 5 -> Ryuk: kết thúc bộ test
Ryuk -> Docker / Postgres: dừng và xoá container
```

Code `@DataJpaTest` hoàn chỉnh trên PostgreSQL 16 (nhớ hai điểm bắt buộc: `replace = NONE` để chặn Boot tự thay bằng H2, và từ khoá **`static`** trên field `@Container` để container không bị khởi động lại sau mỗi method test):

```java
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
class OrderRepositoryTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired OrderRepository orders;
    @Autowired TestEntityManager em;

    @Test
    void findsPaidOrdersOfCustomer() {
        orders.save(paidOrder(1L));
        orders.save(newOrder(1L));
        em.flush(); // ép Hibernate ghi SQL xuống Postgres ngay để bắt lỗi constraint
        em.clear(); // xoá cache cấp 1 để query đọc thật từ DB

        assertThat(orders.findByCustomerIdAndStatus(1L, OrderStatus.PAID)).hasSize(1);
    }
}
```

**Lưu ý quan trọng về `@Transactional` trong `@DataJpaTest`:** mỗi method test chạy bên trong một transaction và tự **rollback** ở cuối nên dữ liệu không rò giữa các test. Tuy nhiên chính sự tiện lợi này che đi ba loại lỗi:
1. **Lazy loading xanh giả:** transaction test vẫn mở sau khi gọi service, nên truy cập collection lazy chạy ngon trong test nhưng lên production lại văng `LazyInitializationException`.
2. **Không bao giờ commit:** lỗi vi phạm ràng buộc `DEFERRABLE`, listener `@TransactionalEventListener(phase = AFTER_COMMIT)` hay lần flush cuối cùng của Hibernate không hề chạy. Luôn gọi `em.flush()` + `em.clear()` trong `@DataJpaTest`, và test luồng `AFTER_COMMIT` trên test không gắn `@Transactional`.
3. **Không rollback được cho thread khác:** với `@SpringBootTest(webEnvironment = RANDOM_PORT)`, request đi qua Tomcat chạy trên thread riêng ngoài transaction test nên dữ liệu được commit thật vào DB.

## 3. Context Caching và `@SpringBootTest`: làm chủ tốc độ toàn bộ bộ test

Dù đã đẩy phần lớn test về unit và slice test, một hệ thống thật vẫn cần vài chục `@SpringBootTest` để kiểm tra luồng xuyên tầng (Security filter → Controller → Service → Transaction → PostgreSQL). Mục này giải thích vì sao các bài test này hay khiến CI chậm lên hàng chục phút và cách giữ bộ test chạy dưới vài phút.

### 3.1 Cơ chế Context Cache: vì sao mỗi tổ hợp `@MockitoBean` đốt thêm 12 giây

Khởi động một `ApplicationContext` đầy đủ tốn từ 5 đến 15 giây. Để không phải khởi động lại cho mỗi class test, **Spring TestContext Framework** giữ các context đã dựng trong một **Context Cache** (mặc định `spring.test.context.cache.maxSize = 32`).

Khoá (key) tra cứu cache được tính từ **toàn bộ cấu hình ảnh hưởng đến context**:
- Các class cấu hình (`@ContextConfiguration`, `@Import`, `@SpringBootTest(classes = ...)`)
- Active profiles (`@ActiveProfiles`)
- Thuộc tính ghi đè (`@TestPropertySource`, `properties = ...`, `@DynamicPropertySource`)
- Danh sách **`@MockitoBean`** và **`@MockitoSpyBean`**
- Kiểu `webEnvironment` (`MOCK`, `RANDOM_PORT`...)

Chỉ cần **một** thành phần khác nhau, Spring coi là cache miss và dựng hẳn một context mới. Tệ hơn, **`@DirtiesContext`** ép đóng và xoá sạch context khỏi cache ngay sau khi class chạy xong. Sơ đồ dưới đây cho thấy vì sao 4 class test của ShopNow lại tốn tới 3 lần khởi động Spring:

```flow
title: Context Cache: Hit (0s) vs Miss (12s) khi khác @MockitoBean hoặc dùng @DirtiesContext
actors: JUnit Runner, ContextCache (max 32), Spring Boot, Postgres Container
JUnit Runner -> ContextCache (max 32): chạy OrderFlowIT (key = Base + MockPayment)
ContextCache (max 32) --> Spring Boot: MISS -> khởi động Context #1 (12 giây) | Tạo mới và lưu vào cache.
JUnit Runner -> ContextCache (max 32): chạy RefundFlowIT (cùng key = Base + MockPayment)
ContextCache (max 32) --> JUnit Runner: HIT Context #1 (0 giây) | Tái sử dụng tức thì!
JUnit Runner -> ContextCache (max 32): chạy InventoryIT (thêm @MockitoBean EmailClient)
ContextCache (max 32) --> Spring Boot: MISS -> khác tập mock, dựng Context #2 (12 giây) | Phá cache!
JUnit Runner -> ContextCache (max 32): chạy PromoIT (gắn @DirtiesContext)
ContextCache (max 32) -> Spring Boot: đóng và huỷ Context #1 | Buộc các class sau phải dựng lại từ đầu.
note: Giữ 32 context mở cùng lúc cũng giữ luôn 32 HikariCP pool -> dễ làm cạn connection Postgres test!
```

### 3.2 Chuẩn hoá Base Integration Test, dùng chung 1 container và đo `missCount`

Nếu mỗi class integration test tự khai báo `@Container static PostgreSQLContainer<?>` riêng và tự thêm `@MockitoBean` riêng, bạn chịu thiệt hại kép: vừa tốn thời gian khởi động container nhiều lần, vừa sinh hàng chục `ApplicationContext` khác nhau.

Giải pháp chuẩn trên Spring Boot 3.1+ là gom container vào một `@TestConfiguration` dùng chung và gom các mock ranh giới hệ thống ngoài vào một class cơ sở duy nhất:

```java
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfig {

    @Bean
    @ServiceConnection
    PostgreSQLContainer<?> postgres() {
        // Dùng đúng phiên bản PostgreSQL của production
        return new PostgreSQLContainer<>("postgres:16-alpine");
    }
}

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfig.class)
public abstract class AbstractIntegrationTest {
    @Autowired protected TestRestTemplate http;
    @Autowired protected JdbcClient jdbc;
    @MockitoBean protected PaymentClient paymentClient; // chỉ mock hệ thống bên ngoài!

    @BeforeEach
    void resetDatabase() {
        // RANDOM_PORT chạy trên thread Tomcat -> không tự rollback -> chủ động dọn bảng
        jdbc.sql("TRUNCATE TABLE order_lines, orders RESTART IDENTITY CASCADE").update();
    }
}
```

Mọi class integration test kế thừa `AbstractIntegrationTest` (`PlaceOrderFlowIT`, `RefundFlowIT`, `CancelOrderFlowIT`...) đều có **cùng khoá context** → chia sẻ đúng **1 `ApplicationContext`** và **1 container PostgreSQL** cho toàn bộ bộ test:

```java
class PlaceOrderFlowIT extends AbstractIntegrationTest {
    @Test
    void placesOrderEndToEnd() {
        when(paymentClient.charge(any(), anyLong())).thenReturn(PaymentResult.ok());

        var res = http.postForEntity("/orders", validRequest(), OrderResponse.class);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }
}
```

Một điểm cộng rất tiện của `TestcontainersConfig` ở Boot 3.1+: bạn có thể tái sử dụng đúng cấu hình container này để chạy ứng dụng trên máy dev mà không cần cài PostgreSQL cục bộ:

```java
public class TestOrderServiceApplication {
    public static void main(String[] args) {
        SpringApplication.from(OrderServiceApplication::main)
                .with(TestcontainersConfig.class)
                .run(args);
    }
}
```

**Đo xem bộ test đang tạo bao nhiêu context** trước khi tối ưu mò — bật mức `DEBUG` cho package context cache trong `src/test/resources/application.yml`:

```yaml
logging:
  level:
    org.springframework.test.context.cache: DEBUG
```

Sau mỗi class test, log in thống kê rõ ràng:

```text
DefaultContextCache size = 14, maxSize = 32,
  hitCount = 211, missCount = 14
```

Đọc nhanh: `missCount = 14` nghĩa là Spring đã phải khởi động lại toàn bộ ứng dụng 14 lần (14 × 12 s ≈ gần 3 phút chỉ để boot!). Sau khi gom mock về `AbstractIntegrationTest`, gỡ `@DirtiesContext` và chuyển test controller/repo về slice, `missCount` ở ShopNow giảm từ 14 xuống 4 và thời gian chạy bộ test tụt từ 9 phút còn 3 phút (số liệu minh hoạ). Nên gắn luôn bước kiểm tra log trên CI để cảnh báo ngay nếu có PR mới làm tăng `missCount`.

:::tip Mẹo tăng tốc khi code local với Testcontainers
Bật `testcontainers.reuse.enable=true` trong `~/.testcontainers.properties` kết hợp `.withReuse(true)` ở môi trường dev giúp container PostgreSQL được giữ sống giữa các lần bấm Run trên IDE, giảm thời gian chạy 1 test đơn từ ~4 giây xuống dưới 1 giây. Không bật reuse trên CI để đảm bảo môi trường sạch tuyệt đối.
:::

## 4. Bẫy thường gặp và over-engineering

Các lỗi dưới đây không làm test bị đỏ ngay lúc mới viết, nhưng sẽ âm thầm giết chết tốc độ CI hoặc che giấu bug cho tới lúc lên production.

### 4.1 Gắn `@SpringBootTest` cho mọi class test

- **Triệu chứng:** bộ test 300–400 case chạy mất 15–20 phút; dev lười chạy test local, chỉ đẩy lên CI chờ kết quả.
- **Nguyên nhân:** dùng `@SpringBootTest` cả cho logic tính toán thuần hay test validation controller chỉ vì "tiện autowire".
- **Cách phát hiện:** thống kê số class gắn `@SpringBootTest` so với tổng số class test và xếp hạng thời gian chạy trong báo cáo Surefire/Gradle.
- **Cách sửa:** chuyển logic nghiệp vụ sang unit test thuần JUnit (dùng constructor injection), chuyển test HTTP sang `@WebMvcTest`, test query sang `@DataJpaTest`; chỉ giữ `@SpringBootTest` cho các luồng xuyên tầng chính.

### 4.2 Mỗi class một bộ `@MockitoBean` hoặc lạm dụng `@DirtiesContext`

- **Triệu chứng:** log CI xuất hiện hàng chục dòng `Started ...Application in X seconds`; thời gian build tăng tuyến tính mỗi khi thêm tính năng mới, đôi lúc còn nổ lỗi `too many connections` trên Postgres test.
- **Nguyên nhân:** mỗi tổ hợp `@MockitoBean`, `@TestPropertySource` hay profile khác nhau tạo một cache key mới (mỗi context giữ riêng HikariCP pool); `@DirtiesContext` huỷ context sau mỗi class.
- **Cách phát hiện:** bật `logging.level.org.springframework.test.context.cache: DEBUG` xem `missCount`, hoặc grep `@DirtiesContext` và `@MockitoBean` trong thư mục `src/test`.
- **Cách sửa:** gom toàn bộ cấu hình chung và mock hệ thống ngoài vào 1 `AbstractIntegrationTest` duy nhất; thay `@DirtiesContext` bằng dọn bảng SQL (`TRUNCATE`) hoặc sinh ID dữ liệu ngẫu nhiên trong `@BeforeEach`.

### 4.3 Test repository trên H2 hoặc quên `replace = NONE`

- **Triệu chứng:** CI xanh 100%, nhưng deploy production nổ lỗi cú pháp SQL (`jsonb`, `ON CONFLICT`), lỗi migration Flyway hoặc query lọc sai kết quả.
- **Nguyên nhân:** H2 chỉ giả lập một phần nhỏ cú pháp PostgreSQL; hoặc có cài Testcontainers nhưng quên `@AutoConfigureTestDatabase(replace = Replace.NONE)` khiến `@DataJpaTest` vẫn âm thầm thay `DataSource` bằng H2.
- **Cách phát hiện:** tìm dependency `com.h2database:h2` trong `pom.xml`/`build.gradle` và kiểm tra log khởi động test xem Hibernate dialect có đang là `H2Dialect` thay vì `PostgreSQLDialect` không.
- **Cách sửa:** gỡ H2 khỏi dependency test, dùng Testcontainers với đúng phiên bản image Postgres của production kèm `@ServiceConnection` và `replace = Replace.NONE`.

### 4.4 Test phụ thuộc thứ tự chạy hoặc bị `@Transactional` che lỗi

- **Triệu chứng:** chạy riêng từng test thì xanh, chạy cả bộ thì đỏ chập chờn (flaky); hoặc test xanh nhưng production dính `LazyInitializationException` hay listener `@TransactionalEventListener(AFTER_COMMIT)` không chạy.
- **Nguyên nhân:** `@SpringBootTest(webEnvironment = RANDOM_PORT)` chạy request trên thread server nên không tự rollback (dữ liệu test trước rò sang test sau); ngược lại, `@Transactional` trên test giữ session mở suốt hàm test và luôn rollback nên không bao giờ kiểm chứng pha commit/flush.
- **Cách phát hiện:** chạy bộ test với `@TestMethodOrder(MethodOrderer.Random.class)` để lộ test dính dữ liệu cũ; kiểm tra các test có gọi `em.flush()`/`em.clear()` trước khi assert không.
- **Cách sửa:** với `RANDOM_PORT`, chủ động `TRUNCATE` trong `@BeforeEach` hoặc cô lập dữ liệu theo ID ngẫu nhiên; với `@DataJpaTest`, luôn `flush()` + `clear()`; với luồng `AFTER_COMMIT`, viết integration test không gắn `@Transactional`.

:::pitfall Mock quá nhiều làm bài test mất hoàn toàn giá trị
Nếu một `@SpringBootTest` hay unit test mock sạch cả `OrderRepository`, `OrderMapper` lẫn 3 service phụ nội bộ, bài test đó chỉ còn kiểm tra *"method A có gọi method B đúng thứ tự mock không"*. Khi refactor tên method thì test đỏ hàng loạt, còn khi logic SQL hay mapping sai thì test vẫn xanh. Chỉ mock ở **ranh giới hệ thống bên ngoài** (cổng thanh toán, API đối tác, email); mọi thành phần nội bộ và database chạy thật được thì cứ để chạy thật.
:::

## 5. Trade-off và khi nào không dùng

Mỗi tầng test là một sự đánh đổi giữa **tốc độ phản hồi** và **độ trung thực với production**:

| Mục tiêu kiểm tra | Loại test phù hợp | Tốc độ | Đánh đổi / Lưu ý |
|---|---|---|---|
| Logic nghiệp vụ (tính giá, voucher, state) | **Unit test** (JUnit + Mockito) | Mili giây | Không bắt được lỗi annotation Spring, JSON, SQL |
| Hợp đồng HTTP (URL, status, JSON, `@Valid`, lỗi) | **`@WebMvcTest`** + `MockMvc` | Vài trăm ms | Phải mock `@Service`; không kiểm tra DB |
| Query JPA/native SQL, mapping entity, migration | **`@DataJpaTest`** + Testcontainers | Vài giây | Không kiểm tra tầng web/security; nhớ `replace = NONE` |
| Luồng xuyên tầng (Security, TX, serialization) | **`@SpringBootTest`** + Testcontainers | 5–15 giây (context đầu) | Chậm nhất; phải giữ ít và dùng chung 1 context |
| Hợp đồng gọi API đối tác bên ngoài | **WireMock** / Contract test | Vài trăm ms | Cần cập nhật stub khi đối tác đổi schema |

**Khi nào KHÔNG nên dựng Spring context hay Testcontainers:**
- **Logic nghiệp vụ thuần không phụ thuộc Spring** (tính phí ship, kiểm tra điều kiện voucher, domain model): viết unit test JUnit thuần, tuyệt đối không gắn `@SpringBootTest`.
- **Môi trường CI bị khoá không có Docker daemon:** Testcontainers yêu cầu Docker trên runner (hoặc Testcontainers Cloud / remote Docker host). Cần chuẩn bị hạ tầng CI có Docker trước khi chuyển toàn bộ repo khỏi H2.

Cây quyết định nhanh chọn loại test cho PR của bạn:

```text
Câu hỏi bài test cần trả lời là gì?
├─ Công thức, nhánh nghiệp vụ, state machine?     -> Unit test (new + mock)
├─ URL, status 400/201, JSON, @Valid, Advice?     -> @WebMvcTest + MockMvc
├─ Query JPA/SQL, index, constraint, Flyway?      -> @DataJpaTest + Testcontainers
├─ Gọi HTTP đối tác (timeout, 5xx, parse JSON)?   -> WireMock
└─ Ghép đủ Security + Controller + TX + Postgres? -> @SpringBootTest (kế thừa Base)
```

## 6. Checklist khi Review PR

Rà nhanh 6 điểm sau mỗi khi review PR có thêm test trong dự án Spring Boot:

- **Có class nào dùng `@SpringBootTest` chỉ để test logic thuần hoặc test 1 controller không?** Nếu có, yêu cầu hạ xuống unit test hoặc `@WebMvcTest`.
- **PR có thêm `@MockitoBean` hay `@TestPropertySource` riêng lẻ trên class `@SpringBootTest` không?** Mỗi tổ hợp mới sẽ làm tăng `missCount` thêm 1 lần boot context — hãy dùng chung `AbstractIntegrationTest`.
- **PR có thêm `@DirtiesContext` không?** Gần như luôn là dấu hiệu né tránh dọn dữ liệu đúng cách; yêu cầu thay bằng `TRUNCATE` / random ID.
- **Test repository có chạy trên H2 hay quên `@AutoConfigureTestDatabase(replace = NONE)` không?** Mọi query PostgreSQL phải chạy trên Testcontainers đúng phiên bản production.
- **Field `@Container` đã có từ khoá `static` (hoặc khai báo `@Bean @ServiceConnection` trong `@TestConfiguration`) chưa?** Thiếu `static` khiến Docker khởi động lại container cho từng `@Test` method.
- **Có bị bẫy `@Transactional` che lỗi không?** Kiểm tra `em.flush()` + `em.clear()` trong `@DataJpaTest`, và đảm bảo không kỳ vọng `@Transactional` tự rollback khi dùng `RANDOM_PORT`.

## 7. Góc phỏng vấn

Phỏng vấn Spring Boot Testing ở mức Middle–Senior tập trung vào việc bạn đã từng vận hành và tối ưu một bộ test thực tế lớn hay chưa, chứ không chỉ hỏi cú pháp annotation.

:::interview "`@SpringBootTest` khác `@WebMvcTest` và `@DataJpaTest` thế nào? Bạn phân bổ các loại test trong dự án ra sao?"
- **`@SpringBootTest`** khởi động toàn bộ `ApplicationContext` (có thể mở server thật qua `RANDOM_PORT`), dùng cho số ít luồng xuyên tầng quan trọng (Security + Controller + Transaction + DB).
- **`@WebMvcTest`** là slice test chỉ dựng tầng MVC (controller chỉ định, `@ControllerAdvice`, Jackson, validation, `MockMvc`); không tạo `@Service`/`@Repository` nên phải mock service bằng `@MockitoBean`.
- **`@DataJpaTest`** là slice test chỉ dựng tầng JPA/repository; mặc định thay `DataSource` bằng H2 và bọc mỗi test trong `@Transactional` rồi rollback ở cuối.
- **Phân bổ thực tế:** chọn loại nhẹ nhất trả lời được câu hỏi — đa số là unit test thuần JUnit cho nghiệp vụ, mỗi controller/repository có slice test tương ứng, và vài chục `@SpringBootTest` cho các luồng xương sống.

**Follow-up hay gặp:**
- *"`@DataJpaTest` mặc định dùng database nào? Đổi sang PostgreSQL thật thế nào?"* → Mặc định thay `DataSource` bằng database nhúng (H2). Để chạy PostgreSQL thật, thêm `@AutoConfigureTestDatabase(replace = Replace.NONE)` kết hợp Testcontainers `@ServiceConnection` (Spring Boot 3.1+).
- *"Slice test giúp bộ test nhanh hơn như thế nào?"* → Nó tắt phần lớn auto-configuration và lọc component scan chỉ giữ bean của đúng 1 tầng, nên context gọn nhẹ hơn nhiều, khởi động nhanh hơn và vẫn được Spring lưu vào context cache. Lưu ý tránh đặt `@EnableJpaAuditing` trên class main vì sẽ làm vỡ `@WebMvcTest`.

**Bị trừ điểm:** dùng `@SpringBootTest` cho cả logic thuần, hoặc không biết `@DataJpaTest` mặc định thay database bằng H2.
:::

:::interview "Vì sao bộ test Spring Boot chạy ngày càng chậm và bạn tối ưu bằng cách nào? Vai trò của `@MockitoBean` trong việc này là gì?"
`@MockitoBean` (Spring Framework 6.2+, thay `@MockBean` đã deprecated từ Boot 3.4) thay một bean thật trong `ApplicationContext` bằng mock Mockito. Spring lưu các context đã tạo trong **Context Cache** (mặc định tối đa 32 context) theo một khoá cấu hình; chỉ cần hai class test có **tổ hợp `@MockitoBean` khác nhau**, Spring buộc phải khởi động hẳn một context mới (tốn 5–15 giây mỗi lần).

**Cách điều tra và tăng tốc:**
1. Bật `logging.level.org.springframework.test.context.cache: DEBUG` để đo `missCount`.
2. Đẩy toàn bộ logic thuần sang unit test không Spring và tách test controller/repo về `@WebMvcTest`/`@DataJpaTest`.
3. Gom cấu hình `@SpringBootTest`, container Testcontainers (`@TestConfiguration`) và chỉ các `@MockitoBean` của **hệ thống ngoài** vào một `AbstractIntegrationTest` duy nhất để chia sẻ 1 context.
4. Gỡ bỏ `@DirtiesContext` và thay bằng dọn dữ liệu tường minh (`TRUNCATE`) trong `@BeforeEach`.

**Follow-up hay gặp:**
- *"Khoá của context cache gồm những thành phần nào?"* → Các class cấu hình (`@Import`, `classes`), `@ActiveProfiles`, property ghi đè (`@TestPropertySource`, `@DynamicPropertySource`), danh sách `@MockitoBean`/`@MockitoSpyBean`, và loại `webEnvironment`.
- *"Vì sao nên tránh `@DirtiesContext`?"* → Nó buộc đóng và xoá context khỏi cache sau khi chạy, triệt tiêu hoàn toàn lợi ích của context caching; phần lớn trường hợp dùng nó chỉ để che giấu lỗi dữ liệu bẩn chưa được dọn sạch giữa các test.

**Bị trừ điểm:** mỗi class test khai báo một bộ `@MockitoBean` riêng lẻ, hoặc mock luôn cả repository và mapper trong integration test làm test vô nghĩa.
:::

:::interview "Testcontainers là gì? Vì sao test repository với PostgreSQL thật tốt hơn dùng H2?"
**Testcontainers** khởi chạy đúng hệ thống thật (PostgreSQL, Kafka, Redis) trong Docker container cho mỗi lần chạy test và tự dọn dẹp bằng container phụ Ryuk khi kết thúc.

H2 dù có chế độ tương thích vẫn khác PostgreSQL ở nhiều điểm chí mạng: kiểu dữ liệu riêng (`jsonb`, mảng), cú pháp `ON CONFLICT`, window function nâng cao, collation so sánh chuỗi, cách xử lý `NULL` trong unique index, cơ chế khoá/isolation và các file migration Flyway/Liquibase viết cho PostgreSQL. Test xanh trên H2 vẫn hoàn toàn có thể lỗi trên production.

**Follow-up hay gặp:**
- *"`@ServiceConnection` (Spring Boot 3.1+) thay thế cách cấu hình nào trước đây?"* → Thay thế `@DynamicPropertySource` nơi bạn phải tự viết boilerplate đăng ký `spring.datasource.url`, `username`, `password` từ cổng ngẫu nhiên của container.
- *"Làm sao để nhiều class test dùng chung một container PostgreSQL?"* → Khai báo container như một `@Bean @ServiceConnection` bên trong `@TestConfiguration(proxyBeanMethods = false)` rồi `@Import` vào class cơ sở `AbstractIntegrationTest`; mọi class kế thừa sẽ chia sẻ cùng một context và cùng một container duy nhất.

**Bị trừ điểm:** tin rằng chế độ `MODE=PostgreSQL` của H2 là đủ cho production, hoặc quên từ khoá `static` trên `@Container` khiến container khởi động lại sau từng method test.
:::

## Key takeaways

- Chọn loại test nhẹ nhất trả lời được câu hỏi: unit test cho nghiệp vụ, `@WebMvcTest`/`@DataJpaTest` cho từng tầng, số ít `@SpringBootTest` cho luồng xuyên tầng.
- Tách `@EnableJpaAuditing`, `@EnableScheduling` ra class `@Configuration` riêng thay vì đặt trên class main để không làm vỡ `@WebMvcTest`.
- Mỗi tổ hợp `@MockitoBean` (Boot 3.4+), profile hay property khác nhau tạo một context mới; chuẩn hoá vào `AbstractIntegrationTest` và tránh `@DirtiesContext`.
- Bật `logging.level.org.springframework.test.context.cache: DEBUG` để đo `missCount` và phát hiện các class đang phá vỡ context cache.
- Thay H2 bằng Testcontainers đúng phiên bản PostgreSQL production kèm `@ServiceConnection` (Boot 3.1+) và `replace = NONE` cho `@DataJpaTest`.
- Nhớ `em.flush()` + `em.clear()` trong `@DataJpaTest` và chủ động `TRUNCATE` bảng khi chạy `@SpringBootTest(RANDOM_PORT)` vì request không tự rollback.
