---
id: art-spring-boot-testing
slug: spring-boot-testing
title: "Kiểm thử Spring Boot: unit test, slice test, @SpringBootTest và Testcontainers"
summary: "Chọn đúng loại test cho từng tầng: unit test không cần Spring, @WebMvcTest và @DataJpaTest cho từng lát, @SpringBootTest cho cả ứng dụng, @MockitoBean, cache context và Testcontainers thay H2."
topic: spring
subtopic: "Testing"
level: intermediate
readTimeMin: 19
tags: [spring-boot, testing, webmvctest, datajpatest, springboottest, testcontainers, mockito]
updatedAt: 2026-11-12
relatedQuestions: [q-spring-16, q-spring-17, q-spring-18]
relatedArticles: [spring-mvc-rest-basics, spring-data-jpa-basics]
---

Một bộ test tốt cho service Spring Boot phải vừa **bắt được lỗi thật** vừa **chạy đủ nhanh** để lập trình viên chịu chạy thường xuyên. Hai mục tiêu này kéo nhau theo hai hướng: test càng gần thực tế càng chậm. Spring Boot cung cấp nhiều kiểu test cho từng tầng; chọn sai kiểu là lý do phổ biến khiến bộ test mất 20 phút, hoặc xanh mọi lúc nhưng production vẫn lỗi.

## 1. Tổng quan: kiểm thử ứng dụng Spring Boot là gì và tại sao cần chọn đúng loại test

Mục này trả lời: có những loại test nào, mỗi loại kiểm tra điều gì, và vì sao không thể dùng một loại cho mọi thứ.

### 1.1 Vấn đề cần giải quyết

Bộ test của order service ở **ShopNow** gặp ba vấn đề:

- Mọi test đều dùng `@SpringBootTest`. 400 test chạy mất **18 phút**; lập trình viên bỏ qua test khi push.
- Test repository chạy trên **H2** trong bộ nhớ. Một câu query dùng cú pháp `jsonb` của PostgreSQL chạy tốt trong test nhưng **lỗi trên production**; một câu khác chạy được trên H2 nhưng sai kết quả trên PostgreSQL do khác cách so sánh chữ hoa thường.
- Gần như mỗi class test có một bộ `@MockBean` khác nhau. Log cho thấy Spring **khởi động context mới** cho gần như mọi class test.

### 1.2 Kiểm thử Spring Boot là gì

Kiểm thử một ứng dụng Spring Boot chia thành ba nhóm theo **lượng ứng dụng được khởi động**:

- **Unit test**: test một class bằng cách tự `new`, phụ thuộc là object giả (mock). Không khởi động Spring. Chạy trong mili giây.
- **Slice test**: khởi động **một lát** của ứng dụng, chỉ các bean liên quan tới một tầng: `@WebMvcTest` (controller, JSON, validation, xử lý lỗi), `@DataJpaTest` (repository, JPA, database).
- **Integration test**: `@SpringBootTest` khởi động **toàn bộ** ứng dụng, có thể kèm server thật và database thật (qua **Testcontainers**).

Hình dung việc kiểm tra một chiếc xe. Unit test là kiểm tra từng linh kiện trên bàn (bugi, phanh). Slice test là kiểm tra cả hệ thống phanh gắn trên khung thử. Integration test là chạy thử cả chiếc xe trên đường. Không ai chạy cả xe ra đường để kiểm tra một con bugi, nhưng cũng không ai giao xe khi chưa chạy thử lần nào. Phép so sánh dừng ở chỗ: Spring còn **tái sử dụng "khung thử"** (context cache) giữa các test có cùng cấu hình, nên cách bạn viết test quyết định tốc độ.

```text
        ít, chậm, sát thực tế
              /\
             /  \     @SpringBootTest + Testcontainers
            /----\
           /      \   @WebMvcTest, @DataJpaTest (slice)
          /--------\
         /          \  Unit test (không Spring)
        /------------\
        nhiều, nhanh
```

### 1.3 Dùng để làm gì

- **Unit test**: logic nghiệp vụ trong service (tính giá, áp voucher, chuyển trạng thái đơn).
- **`@WebMvcTest`**: hợp đồng API: URL, mã HTTP, JSON, validation, định dạng lỗi.
- **`@DataJpaTest`**: query của repository, ánh xạ entity, ràng buộc database.
- **`@SpringBootTest`**: luồng xuyên tầng quan trọng (đặt hàng từ API tới database), cấu hình, bảo mật.

### 1.4 Vì sao cần nhiều loại test (và khi nào không cần)

| Loại | Tốc độ | Bắt được | Không bắt được |
|---|---|---|---|
| Unit test | Mili giây | Lỗi logic nghiệp vụ | Lỗi cấu hình Spring, SQL, JSON |
| `@WebMvcTest` | Vài trăm ms (sau khi context đã có) | Mapping, JSON, validation, lỗi HTTP | Logic thật của service, database |
| `@DataJpaTest` + database thật | Giây | Query, ánh xạ, ràng buộc | API, bảo mật |
| `@SpringBootTest` | Giây tới hàng chục giây | Lỗi khi ghép các tầng, cấu hình | Rẻ nhất để viết nhiều |

**Khi nào không cần test Spring:** class không phụ thuộc Spring (tính phí giao hàng, kiểm tra voucher) chỉ cần unit test thuần JUnit.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [REST API với Spring MVC](spring-mvc-rest-basics) và [Spring Data JPA cơ bản](spring-data-jpa-basics).

- **Mục 2**: thuật ngữ (slice, mock, context cache, Testcontainers...).
- **Mục 3**: mỗi loại test khởi động những gì; context cache hoạt động thế nào.
- **Mục 4**: viết bốn loại test cho luồng đặt hàng của ShopNow.
- **Mục 5–6**: các bẫy làm test chậm hoặc vô dụng; phân bổ test.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn chọn đúng loại test cho từng tầng, viết test repository trên PostgreSQL thật, và giữ bộ test chạy nhanh.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Mock** | Object giả lập hành vi, kiểm tra được đã gọi gì | `mock(PaymentClient.class)` |
| **Slice test** | Test chỉ khởi động các bean của một tầng | `@WebMvcTest(OrderController.class)` |
| **`MockMvc`** | Gửi request giả vào Spring MVC mà không mở cổng mạng | `mockMvc.perform(post("/orders"))` |
| **`@MockitoBean`** | Thay một bean trong context test bằng mock (Spring Framework 6.2+; thay cho `@MockBean` đã deprecated từ Boot 3.4) | `@MockitoBean OrderService orders` |
| **Context cache** | Spring giữ lại `ApplicationContext` đã tạo để dùng lại cho test cùng cấu hình | Nhiều class test dùng chung một context |
| **Testcontainers** | Thư viện chạy database/hệ thống thật trong Docker cho test | PostgreSQL 16 trong container |
| **`@ServiceConnection`** | Boot 3.1+: tự lấy thông tin kết nối từ container cho test | Không cần tự đặt `spring.datasource.url` |
| **Test fixture** | Dữ liệu chuẩn bị cho test | Một khách hàng, hai sản phẩm |

**Mô hình tư duy:** mỗi test trả lời **một câu hỏi**. "Logic tính giá đúng không?" là unit test. "API trả 400 khi số lượng âm không?" là `@WebMvcTest`. "Query lọc đơn theo trạng thái đúng trên PostgreSQL không?" là `@DataJpaTest`. Chọn loại test nhẹ nhất trả lời được câu hỏi đó.

## 3. Cơ chế hoạt động

Mục này giải thích mỗi annotation test khởi động những gì, và vì sao context cache quyết định tốc độ bộ test.

### 3.1 Mỗi loại test khởi động gì

| Annotation | Bean được tạo | Không tạo | Database |
|---|---|---|---|
| (không có) | Không gì cả | Mọi thứ | Không |
| `@WebMvcTest(OrderController.class)` | Controller chỉ định, `@ControllerAdvice`, converter JSON, filter, validation, `MockMvc` | `@Service`, `@Repository` | Không |
| `@DataJpaTest` | Repository, `EntityManager`, `DataSource`, JPA | Controller, service | Mặc định thay bằng database nhúng; mỗi test chạy trong transaction và rollback |
| `@SpringBootTest` | Toàn bộ ứng dụng | (không gì bị bỏ) | Theo cấu hình |

Vì `@WebMvcTest` không tạo `OrderService`, test phải cung cấp nó bằng `@MockitoBean`. Vì `@DataJpaTest` mặc định thay `DataSource` bằng database nhúng (H2), muốn dùng PostgreSQL thật phải tắt việc thay thế.

**Một "test slice" được dựng thế nào** (lấy `@WebMvcTest` làm ví dụ, rút gọn):

1. **Tắt auto-configuration thông thường**, rồi chỉ nạp một danh sách auto-configuration liên quan tới MVC (Jackson, validation, `MockMvc`, Spring Security nếu có). Danh sách này nằm trong một file `.imports` riêng của từng slice.
2. **Lọc component scan**: vẫn quét từ class `@SpringBootApplication`, nhưng chỉ giữ các loại bean thuộc tầng web (`@Controller`, `@ControllerAdvice`, `Filter`, `WebMvcConfigurer`, `Converter`...). `@Service`, `@Repository`, `@Component` thường bị bỏ.
3. Tìm cấu hình bằng cách đi **ngược lên các package cha** của class test cho tới khi gặp class có `@SpringBootConfiguration`.

Hệ quả thực tế: mọi annotation đặt trên **class chính** của ứng dụng (`@EnableScheduling`, `@EnableJpaAuditing`, `@ComponentScan` tuỳ biến) đều được áp vào **mọi** slice. `@EnableJpaAuditing` trên class chính làm `@WebMvcTest` thất bại vì không có JPA. Cách tránh: đặt các `@EnableXxx` vào class `@Configuration` riêng, không đặt trên class chính.

`@DataJpaTest` còn được đánh dấu `@Transactional`: mỗi test tự rollback ở cuối (mục 3.4 nói về mặt trái của điều này).

### 3.2 Context cache

Khởi động một `ApplicationContext` đầy đủ tốn vài giây tới hàng chục giây. Spring TestContext giữ context đã tạo trong một cache (mặc định tối đa 32 context) theo **khoá cấu hình**:

1. Test class A chạy, cần context với cấu hình X. Chưa có: tạo mới (chậm), đưa vào cache.
2. Test class B có **cùng** cấu hình X: dùng lại context trong cache (nhanh).
3. Test class C khác cấu hình (thêm một `@MockitoBean` khác, một `@TestPropertySource` khác, một profile khác): khoá khác, tạo context mới.

```text
 Class A: @SpringBootTest                          -> context #1 (tạo mới, 12 s)
 Class B: @SpringBootTest                          -> context #1 (dùng lại, 0 s)
 Class C: @SpringBootTest + @MockitoBean PaymentClient -> context #2 (tạo mới, 12 s)
 Class D: @SpringBootTest + @MockitoBean InventoryClient -> context #3 (tạo mới, 12 s)
```

Mỗi tổ hợp mock khác nhau là một lần khởi động ứng dụng. Đây là vấn đề thứ ba ở mục 1.1.

Khoá của cache gồm mọi thứ có thể làm context khác nhau: các class cấu hình, profile đang bật, property đặt riêng cho test (`@TestPropertySource`, `properties = ...`), các `@MockitoBean`/`@MockitoSpyBean`, các `@DynamicPropertySource`, loại môi trường web. Khác **bất kỳ** thành phần nào là một context mới. Hai cơ chế khác ảnh hưởng tới cache:

- **`@DirtiesContext`** đánh dấu context đã "bẩn" sau test, buộc đóng và tạo lại cho test tiếp theo. Dùng nhầm trên nhiều class (thường để chữa dữ liệu dùng chung bị rò giữa các test) là nguồn phổ biến làm bộ test chậm gấp nhiều lần.
- **Giới hạn kích thước** (`spring.test.context.cache.maxSize`, mặc định 32): vượt thì context dùng ít nhất gần đây bị đóng. Mỗi context còn mở giữ nguyên các thứ nó đã khởi động: thread pool, kết nối database, cổng server; 32 context mở cùng lúc có thể làm hết connection của database test.

Bật log `logging.level.org.springframework.test.context.cache=DEBUG` để thấy thống kê cache sau mỗi class test (mục 4.6).

### 3.3 Vì sao H2 không đủ

H2 có chế độ giả lập PostgreSQL, nhưng chỉ giả lập **cú pháp phổ biến**. Khác biệt về kiểu dữ liệu (`jsonb`, mảng), hàm, cách so sánh chuỗi, khoá, isolation level và hành vi của index không được giả lập. Test xanh trên H2 chỉ chứng minh code chạy được **trên H2**. **Testcontainers** giải quyết bằng cách chạy đúng phiên bản PostgreSQL production trong Docker cho mỗi lần chạy test.

Testcontainers làm gì khi test bắt đầu (rút gọn):

1. Kết nối tới Docker (Docker Desktop, Colima, hoặc Docker trên máy CI), kéo image nếu chưa có.
2. Khởi động container với cổng ngẫu nhiên trên máy chủ, tránh xung đột giữa các bộ test chạy song song.
3. **Chờ sẵn sàng** theo chiến lược của từng loại container; với PostgreSQL là chờ dòng log báo database đã nhận kết nối (xuất hiện hai lần do quá trình khởi tạo), không chỉ chờ cổng mở.
4. Với `@ServiceConnection` (Spring Boot 3.1+), Boot tạo bean mô tả thông tin kết nối từ container (URL, user, mật khẩu với cổng ngẫu nhiên thật), và bean này **thắng** các thuộc tính `spring.datasource.*` trong file cấu hình.
5. Một container phụ tên **Ryuk** theo dõi tiến trình test; khi tiến trình kết thúc (kể cả bị giết), Ryuk dọn mọi container đã tạo.

Field `@Container` **`static`** sống suốt class test; field không `static` khởi động lại container cho **mỗi** method test, rất chậm. Muốn dùng chung một container cho nhiều class, xem mục 4.5.

### 3.4 Transaction trong test: tiện nhưng có thể che lỗi

Test có `@Transactional` (hoặc dùng `@DataJpaTest`) chạy trong một transaction do framework test mở và **rollback** ở cuối. Dữ liệu không rò giữa các test, nhưng có ba mặt trái:

1. **Lazy loading "chạy được" trong test.** Transaction của test còn mở nên truy cập quan hệ lazy sau khi gọi service vẫn tải được; ở production, transaction của service đã đóng và cùng đoạn code ném `LazyInitializationException`.
2. **Không bao giờ commit**, nên các thứ chỉ xảy ra lúc commit không được kiểm tra: ràng buộc deferrable, listener `@TransactionalEventListener(phase = AFTER_COMMIT)`, flush cuối cùng của Hibernate (lỗi ràng buộc chỉ lộ khi flush). Gọi `entityManager.flush()` trong test, hoặc dùng test không có `@Transactional`.
3. **Không áp dụng cho code chạy ở thread khác.** Với `@SpringBootTest(webEnvironment = RANDOM_PORT)`, request đi qua server thật trên thread khác, nằm ngoài transaction của test: dữ liệu do request tạo **được commit thật** và không bị rollback. Test kiểu này phải tự dọn dữ liệu (xoá bảng trước mỗi test) thay vì dựa vào `@Transactional`.

## 4. Sử dụng trong thực tế

Các ví dụ dưới đây test luồng đặt hàng của ShopNow ở bốn tầng.

### 4.1 Unit test cho service

Đoạn code dưới đây test logic áp voucher mà không khởi động Spring: tự `new` service với mock.

```java
class OrderServiceTest {
    OrderRepository orders = mock(OrderRepository.class);
    VoucherService vouchers = mock(VoucherService.class);
    OrderService service = new OrderService(orders, vouchers);

    @Test
    void applies_voucher_discount() {
        when(vouchers.discountFor("SALE10", 500_000L)).thenReturn(50_000L);
        when(orders.save(any())).thenAnswer(inv -> inv.getArgument(0));

        Order order = service.placeOrder(requestWith(500_000L, "SALE10"));

        assertThat(order.totalVnd()).isEqualTo(450_000L);
    }
}
```

Chạy trong vài mili giây. Đây là nơi viết phần lớn test cho nghiệp vụ, và là lý do constructor injection quan trọng.

### 4.2 `@WebMvcTest` cho hợp đồng API

Đoạn code dưới đây kiểm tra API trả 400 với danh sách lỗi khi số lượng âm, và trả 201 khi hợp lệ:

```java
@WebMvcTest(OrderController.class)
class OrderControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean OrderService orders;                       // controller cần service: dùng mock

    @Test
    void rejects_negative_quantity() throws Exception {
        mvc.perform(post("/orders").contentType(APPLICATION_JSON).content("""
                {"customerId": 1, "lines": [{"sku": "SKU-1", "quantity": -5}]}
                """))
           .andExpect(status().isBadRequest())
           .andExpect(jsonPath("$.errors[0].field").value("lines[0].quantity"));
        verifyNoInteractions(orders);                       // không gọi tới service
    }

    @Test
    void creates_order() throws Exception {
        when(orders.placeOrder(any())).thenReturn(sampleOrder("ORD-1"));
        mvc.perform(post("/orders").contentType(APPLICATION_JSON).content(validJson()))
           .andExpect(status().isCreated())
           .andExpect(header().string("Location", "/orders/ORD-1"));
    }
}
```

Test này kiểm tra đúng những gì controller chịu trách nhiệm: mapping, validation, mã HTTP, định dạng lỗi.

### 4.3 `@DataJpaTest` trên PostgreSQL thật

Đoạn code dưới đây chạy repository test trên PostgreSQL 16 trong Docker. Để ý dòng `replace = NONE` (không thay bằng H2) và `@ServiceConnection` (Boot 3.1+ tự cấu hình kết nối):

```java
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
class OrderRepositoryTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired OrderRepository orders;

    @Test
    void finds_paid_orders_of_customer() {
        orders.save(paidOrder(1L));
        orders.save(newOrder(1L));

        assertThat(orders.findByCustomerIdAndStatus(1L, OrderStatus.PAID)).hasSize(1);
    }
}
```

Container được khởi động một lần cho class test (field `static`); schema được tạo bằng Flyway/Liquibase giống production nếu project dùng chúng. Mỗi test chạy trong transaction và rollback, nên dữ liệu không rò sang test khác.

### 4.4 `@SpringBootTest` cho luồng xuyên tầng

Một số ít test chạy cả ứng dụng với server thật, để bắt lỗi khi ghép các tầng (bảo mật, transaction, serialization):

```java
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class PlaceOrderFlowIT {
    @Container @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired TestRestTemplate http;
    @MockitoBean PaymentClient payment;          // hệ thống ngoài duy nhất được giả lập

    @Test
    void places_order_end_to_end() {
        when(payment.charge(any(), anyLong())).thenReturn(PaymentResult.ok());
        var res = http.postForEntity("/orders", validRequest(), OrderResponse.class);
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }
}
```

Để các class integration test dùng chung một context, đặt cấu hình chung (container, mock của hệ thống ngoài) vào một **class cơ sở** hoặc một `@TestConfiguration` dùng chung, thay vì mỗi class một bộ mock khác nhau.

### 4.5 Một container PostgreSQL dùng chung cho mọi class test

Mỗi class test tự khai báo container thì mỗi class khởi động một PostgreSQL (vài giây mỗi lần), và cấu hình `@ServiceConnection` khác nhau còn tách context cache. Gom vào một cấu hình test dùng chung:

```java
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfig {

    @Bean
    @ServiceConnection
    PostgreSQLContainer<?> postgres() {
        return new PostgreSQLContainer<>("postgres:16-alpine");   // cùng phiên bản với production
    }
}

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfig.class)
class PlaceOrderFlowIT { ... }

@SpringBootTest
@Import(TestcontainersConfig.class)
class RefundFlowIT { ... }
```

Các điểm quyết định:

1. **Container là bean**: Spring khởi động nó cùng context và dừng nó khi context đóng. Mọi class dùng cùng `@Import(TestcontainersConfig.class)` (và cùng các cấu hình khác) chia sẻ **một** context trong cache, nên chia sẻ luôn container.
2. **Cùng cấu hình mock cho mọi integration test**: đặt `@MockitoBean PaymentClient` vào một class cơ sở trừu tượng mà các class IT kế thừa, thay vì mỗi class mock một thứ khác (mục 3.2).
3. **Dùng lại khi chạy ứng dụng ở máy dev**: một class `main` trong thư mục test chạy ứng dụng thật với PostgreSQL trong container, không cần cài database:

```java
public class TestOrderServiceApplication {
    public static void main(String[] args) {
        SpringApplication.from(OrderServiceApplication::main)
                         .with(TestcontainersConfig.class)
                         .run(args);
    }
}
```

4. **Dữ liệu dùng chung giữa các class**: vì container và schema dùng chung, test phải tự tạo dữ liệu riêng (khách hàng với id ngẫu nhiên) hoặc dọn bảng trong `@BeforeEach`, không giả định database trống.

### 4.6 Đo số context mà bộ test tạo ra

Bộ test của ShopNow mất 9 phút. Trước khi tối ưu từng test, đếm số context được tạo:

```yaml
# src/test/resources/application.yml (hoặc logback-test.xml tương đương)
logging:
  level:
    org.springframework.test.context.cache: DEBUG
```

Cuối mỗi class test, log in thống kê dạng:

```text
Spring test ApplicationContext cache statistics: [DefaultContextCache@6f2e1024 size = 14, maxSize = 32,
  parentContextCount = 0, hitCount = 211, missCount = 14]
```

`missCount = 14` nghĩa là ứng dụng đã khởi động 14 lần; với mỗi lần khoảng 12 giây, gần 3 phút chỉ để khởi động. Tìm các class gây ra từng context mới (log DEBUG ghi kèm cấu hình của context khi tạo), rồi gom lại:

1. Gộp các `@MockitoBean` rải rác vào một class cơ sở chung (mục 4.5, điểm 2).
2. Bỏ `@DirtiesContext` không cần thiết; dọn dữ liệu bằng SQL trong `@BeforeEach` thay thế.
3. Chuyển các test chỉ kiểm tra controller sang `@WebMvcTest`, chỉ kiểm tra repository sang `@DataJpaTest`: các slice nhỏ khởi động nhanh hơn nhiều.
4. Chuyển logic nghiệp vụ thuần sang unit test không có Spring (mục 4.1).

Sau khi gom, `missCount` còn 4 và bộ test còn khoảng 3 phút (số liệu minh hoạ). Đặt một kiểm tra trong CI cảnh báo khi số context vượt ngưỡng đã thống nhất, để bộ test không chậm dần trở lại.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây làm bộ test chậm hoặc cho cảm giác an toàn giả.

### 5.1 `@SpringBootTest` cho mọi thứ

- **Triệu chứng:** bộ test chạy hàng chục phút.
- **Nguyên nhân:** khởi động cả ứng dụng để test logic thuần hoặc một controller.
- **Cách sửa:** chuyển phần lớn sang unit test và slice test; giữ `@SpringBootTest` cho vài luồng quan trọng.

### 5.2 Quá nhiều tổ hợp mock

- **Triệu chứng:** log test có nhiều dòng khởi động Spring; bộ test chậm dần khi thêm class.
- **Nguyên nhân:** mỗi tổ hợp `@MockitoBean` khác nhau tạo một context mới.
- **Cách phát hiện:** đếm số lần banner Spring hoặc dòng "Started ... in" xuất hiện trong log test.
- **Cách sửa:** chuẩn hoá cấu hình test vào class cơ sở dùng chung; chỉ mock hệ thống ngoài.

### 5.3 Test repository trên H2

- **Triệu chứng:** test xanh, production lỗi SQL hoặc cho kết quả khác.
- **Nguyên nhân:** H2 không giống PostgreSQL ở kiểu dữ liệu, hàm, so sánh chuỗi.
- **Cách sửa:** Testcontainers với đúng phiên bản database production.

### 5.4 Test phụ thuộc thứ tự hoặc dữ liệu còn sót

- **Triệu chứng:** test chạy riêng thì xanh, chạy cả bộ thì đỏ (hoặc ngược lại).
- **Nguyên nhân:** `@SpringBootTest` không tự rollback như `@DataJpaTest`; dữ liệu test trước còn lại.
- **Cách sửa:** mỗi test tự tạo và dọn dữ liệu của mình; dùng id ngẫu nhiên; không dựa vào thứ tự.

:::pitfall Mock quá nhiều làm test vô nghĩa
Mock cả repository, mapper và service phụ trong một test service khiến test chỉ còn kiểm tra "method A gọi method B", và vẫn xanh khi logic sai. Chỉ mock ranh giới với hệ thống ngoài (cổng thanh toán, API đối tác); những gì chạy được thật (mapper, logic thuần, database qua Testcontainers) thì để chạy thật.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Chọn loại test theo câu hỏi cần trả lời:**

| Câu hỏi | Loại test |
|---|---|
| Logic nghiệp vụ có đúng không? | Unit test |
| API có đúng URL, mã HTTP, JSON, validation không? | `@WebMvcTest` |
| Query và ánh xạ entity có đúng trên database thật không? | `@DataJpaTest` + Testcontainers |
| Các tầng ghép với nhau có chạy không (bảo mật, transaction, cấu hình)? | `@SpringBootTest` (ít) |
| Gọi API đối tác có đúng hợp đồng không? | WireMock hoặc contract test |

**Phân bổ gợi ý** cho một service nghiệp vụ: đa số là unit test, một lớp slice test cho mỗi controller và repository, và vài chục integration test cho các luồng chính. Tỉ lệ chính xác không quan trọng bằng nguyên tắc: test chậm phải đáng giá với lỗi mà nó bắt được.

## 7. Góc phỏng vấn

Câu hỏi testing cho biết bạn có kinh nghiệm duy trì một bộ test lớn hay không.

:::interview "@SpringBootTest khác @WebMvcTest, @DataJpaTest thế nào?"
`@SpringBootTest` khởi động toàn bộ ứng dụng (có thể kèm server thật); `@WebMvcTest` chỉ khởi động tầng MVC (controller, advice, converter, validation, `MockMvc`), service phải mock; `@DataJpaTest` chỉ tầng JPA, mặc định database nhúng và rollback sau mỗi test. Chọn loại nhẹ nhất trả lời được câu hỏi của test; logic nghiệp vụ dùng unit test không Spring. Điểm cộng: nhắc `replace = NONE` khi dùng database thật.
:::

:::interview "Vì sao bộ test Spring chạy chậm và làm sao tăng tốc?"
Mỗi cấu hình context khác nhau (tổ hợp `@MockitoBean`, property, profile) làm Spring khởi động context mới; cache chỉ dùng lại khi cấu hình giống hệt. Tăng tốc: chuyển logic sang unit test, dùng slice test, chuẩn hoá cấu hình integration test vào class cơ sở, chỉ mock hệ thống ngoài, dùng chung container Testcontainers. Điểm cộng: giải thích vì sao Testcontainers tốt hơn H2.
:::

## Key takeaways

- Chọn loại test nhẹ nhất trả lời được câu hỏi: unit test, rồi slice test, cuối cùng mới `@SpringBootTest`.
- `@WebMvcTest` kiểm tra hợp đồng API; `@DataJpaTest` kiểm tra query và ánh xạ.
- Mỗi tổ hợp `@MockitoBean` khác nhau là một context mới; chuẩn hoá cấu hình để dùng chung context.
- Test repository trên database thật bằng Testcontainers, không dùng H2 thay PostgreSQL.
- Chỉ mock ranh giới với hệ thống ngoài; mock quá nhiều làm test vô nghĩa.
