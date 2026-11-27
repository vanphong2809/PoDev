---
id: art-spring-boot-testing
slug: spring-boot-testing
title: "Kiểm thử Spring Boot: unit test, slice test, @SpringBootTest và Testcontainers"
summary: "Chọn đúng loại test cho từng tầng: unit test không cần Spring, @WebMvcTest và @DataJpaTest cho từng lát, @SpringBootTest cho cả ứng dụng, @MockitoBean, cache context và Testcontainers thay H2."
topic: spring
subtopic: "Testing"
level: intermediate
readTimeMin: 22
tags: [spring-boot, testing, webmvctest, datajpatest, springboottest, testcontainers, mockito]
updatedAt: 2026-11-27
relatedQuestions: [q-spring-16, q-spring-17, q-spring-18]
relatedArticles: [spring-mvc-rest-basics, spring-data-jpa-basics]
---

Một bộ test tốt cho service Spring Boot phải đạt hai mục tiêu: **bắt được lỗi thật**, và **chạy đủ nhanh** để lập trình viên chịu chạy thường xuyên. Hai mục tiêu này kéo nhau theo hai hướng ngược nhau, vì test càng gần thực tế thì càng chậm.

Spring Boot cung cấp nhiều kiểu test, mỗi kiểu cho một tầng. Chọn sai kiểu là lý do phổ biến khiến bộ test mất 20 phút để chạy, hoặc lúc nào cũng xanh mà production vẫn lỗi.

## 1. Tổng quan: kiểm thử ứng dụng Spring Boot là gì và tại sao cần chọn đúng loại test

Mục này trả lời ba câu hỏi: có những loại test nào, mỗi loại kiểm tra điều gì, và vì sao không thể dùng một loại cho mọi thứ.

### 1.1 Vấn đề cần giải quyết

Bộ test của order service ở **ShopNow** gặp ba vấn đề:

- **Quá chậm.** Mọi test đều dùng `@SpringBootTest`. 400 test chạy mất **18 phút**, nên lập trình viên bỏ qua test khi push.
- **Xanh trong test, đỏ trên production.** Test repository chạy trên **H2**, một database trong bộ nhớ. Hai lỗi đã lọt qua:
  - một câu query dùng cú pháp `jsonb` của PostgreSQL chạy tốt trong test, nhưng **lỗi trên production**;
  - một câu khác chạy được trên H2, nhưng trả kết quả sai trên PostgreSQL, vì hai database so sánh chữ hoa, chữ thường khác nhau.
- **Spring khởi động lại liên tục.** Gần như mỗi class test có một bộ `@MockBean` khác nhau. Log cho thấy Spring **khởi động context mới** cho gần như mọi class test.

### 1.2 Kiểm thử Spring Boot là gì

Test cho một ứng dụng Spring Boot chia thành ba nhóm, theo **phần ứng dụng được khởi động**:

- **Unit test:** test một class bằng cách tự `new` nó, các phụ thuộc là object giả (mock). Không khởi động Spring. Chạy trong vài mili giây.
- **Slice test:** khởi động **một lát** của ứng dụng, tức chỉ các bean liên quan tới một tầng. Hai slice hay dùng nhất:
  - `@WebMvcTest`: controller, JSON, validation, xử lý lỗi;
  - `@DataJpaTest`: repository, JPA, database.
- **Integration test:** `@SpringBootTest` khởi động **toàn bộ** ứng dụng, có thể kèm server thật và database thật (chạy bằng **Testcontainers**).

**Một hình ảnh để dễ nhớ:** hãy nghĩ tới việc kiểm tra một chiếc xe.

- Unit test là kiểm tra từng linh kiện trên bàn: bugi, má phanh.
- Slice test là kiểm tra cả hệ thống phanh gắn trên một khung thử.
- Integration test là chạy thử cả chiếc xe trên đường.

Không ai chạy cả xe ra đường chỉ để kiểm tra một con bugi. Nhưng cũng không ai giao xe khi chưa chạy thử lần nào.

Phép so sánh còn thiếu một điểm: Spring **tái sử dụng "khung thử"** (gọi là context cache) giữa các test có cùng cấu hình. Vì vậy cách bạn viết test quyết định bộ test chạy nhanh hay chậm.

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

- **Unit test:** logic nghiệp vụ trong service, như tính giá, áp voucher, chuyển trạng thái đơn.
- **`@WebMvcTest`:** hợp đồng API, gồm URL, mã HTTP, JSON, validation, định dạng lỗi.
- **`@DataJpaTest`:** query của repository, ánh xạ entity, ràng buộc của database.
- **`@SpringBootTest`:** các luồng xuyên tầng quan trọng (đặt hàng từ API tới database), cấu hình, bảo mật.

### 1.4 Vì sao cần nhiều loại test (và khi nào không cần)

| Loại | Tốc độ | Bắt được | Không bắt được |
|---|---|---|---|
| Unit test | Mili giây | Lỗi logic nghiệp vụ | Lỗi cấu hình Spring, SQL, JSON |
| `@WebMvcTest` | Vài trăm ms (sau khi context đã có) | Mapping, JSON, validation, lỗi HTTP | Logic thật của service, database |
| `@DataJpaTest` + database thật | Giây | Query, ánh xạ, ràng buộc | API, bảo mật |
| `@SpringBootTest` | Giây tới hàng chục giây | Lỗi khi ghép các tầng, cấu hình | Rẻ nhất để viết nhiều |

**Khi nào không cần test có Spring:** class không phụ thuộc Spring, như class tính phí giao hàng hay kiểm tra voucher, chỉ cần unit test thuần JUnit.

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

**Mô hình tư duy:** mỗi test trả lời **một câu hỏi**. Loại câu hỏi quyết định loại test:

- "Logic tính giá có đúng không?": unit test.
- "API có trả 400 khi số lượng âm không?": `@WebMvcTest`.
- "Query lọc đơn theo trạng thái có đúng trên PostgreSQL không?": `@DataJpaTest`.

Nguyên tắc: chọn loại test **nhẹ nhất** mà vẫn trả lời được câu hỏi.

## 3. Cơ chế hoạt động

Mục này giải thích mỗi annotation test khởi động những gì, và vì sao context cache quyết định tốc độ bộ test.

### 3.1 Mỗi loại test khởi động gì

| Annotation | Bean được tạo | Không tạo | Database |
|---|---|---|---|
| (không có) | Không gì cả | Mọi thứ | Không |
| `@WebMvcTest(OrderController.class)` | Controller chỉ định, `@ControllerAdvice`, converter JSON, filter, validation, `MockMvc` | `@Service`, `@Repository` | Không |
| `@DataJpaTest` | Repository, `EntityManager`, `DataSource`, JPA | Controller, service | Mặc định thay bằng database nhúng; mỗi test chạy trong transaction và rollback |
| `@SpringBootTest` | Toàn bộ ứng dụng | (không gì bị bỏ) | Theo cấu hình |

Từ bảng này rút ra hai hệ quả trực tiếp:

- `@WebMvcTest` không tạo `OrderService`, nên test phải tự cung cấp nó, thường bằng `@MockitoBean`.
- `@DataJpaTest` mặc định thay `DataSource` bằng database nhúng (H2). Muốn dùng PostgreSQL thật, bạn phải tắt việc thay thế này (mục 4.3).

#### Một slice test được dựng thế nào

Lấy `@WebMvcTest` làm ví dụ. Rút gọn, Spring làm ba việc:

1. **Tắt auto-configuration thông thường**, rồi chỉ nạp các auto-configuration liên quan tới MVC: Jackson, validation, `MockMvc`, và Spring Security nếu có. Danh sách này nằm trong một file `.imports` riêng của từng slice.
2. **Lọc component scan.** Spring vẫn quét từ class `@SpringBootApplication`, nhưng chỉ giữ lại các loại bean thuộc tầng web: `@Controller`, `@ControllerAdvice`, `Filter`, `WebMvcConfigurer`, `Converter`... Các `@Service`, `@Repository`, `@Component` thường bị bỏ qua.
3. **Tìm cấu hình** bằng cách đi **ngược lên các package cha** của class test, cho tới khi gặp class có `@SpringBootConfiguration`.

**Hệ quả thực tế:** mọi annotation đặt trên **class chính** của ứng dụng (`@EnableScheduling`, `@EnableJpaAuditing`, `@ComponentScan` tuỳ biến) đều bị áp vào **mọi** slice.

Ví dụ, `@EnableJpaAuditing` đặt trên class chính làm `@WebMvcTest` thất bại, vì slice web không có JPA. Cách tránh: đặt các annotation `@EnableXxx` vào một class `@Configuration` riêng, không đặt trên class chính.

Ngoài ra, `@DataJpaTest` còn được đánh dấu `@Transactional`: mỗi test tự rollback ở cuối. Mục 3.4 nói về mặt trái của điều này.

### 3.2 Context cache

Khởi động một `ApplicationContext` đầy đủ tốn từ vài giây tới hàng chục giây. Để không phải làm lại việc này, Spring TestContext giữ các context đã tạo trong một cache, mặc định tối đa 32 context. Mỗi context được lưu theo một **khoá**, tính từ cấu hình của nó:

1. Class test A chạy, cần context với cấu hình X. Cache chưa có, nên Spring tạo mới (chậm) và đưa vào cache.
2. Class test B có **cùng** cấu hình X. Spring dùng lại context trong cache (nhanh).
3. Class test C có cấu hình khác: thêm một `@MockitoBean` khác, một `@TestPropertySource` khác, hoặc một profile khác. Khoá khác, nên Spring tạo context mới.

```text
 Class A: @SpringBootTest                          -> context #1 (tạo mới, 12 s)
 Class B: @SpringBootTest                          -> context #1 (dùng lại, 0 s)
 Class C: @SpringBootTest + @MockitoBean PaymentClient -> context #2 (tạo mới, 12 s)
 Class D: @SpringBootTest + @MockitoBean InventoryClient -> context #3 (tạo mới, 12 s)
```

Như sơ đồ cho thấy, mỗi tổ hợp mock khác nhau tốn thêm một lần khởi động ứng dụng. Đây chính là vấn đề thứ ba ở mục 1.1.

**Khoá của cache gồm những gì?** Mọi thứ có thể làm hai context khác nhau:

- các class cấu hình;
- profile đang bật;
- property đặt riêng cho test (`@TestPropertySource`, `properties = ...`);
- các `@MockitoBean` và `@MockitoSpyBean`;
- các `@DynamicPropertySource`;
- loại môi trường web.

Chỉ cần khác **bất kỳ** thành phần nào, Spring tạo một context mới.

**Hai cơ chế khác cũng ảnh hưởng tới cache.**

`@DirtiesContext` đánh dấu context đã "bẩn" sau một test, buộc Spring đóng nó và tạo lại cho test tiếp theo. Annotation này hay bị dùng nhầm trên nhiều class, thường để chữa lỗi dữ liệu dùng chung bị rò giữa các test. Đó là một nguồn phổ biến khiến bộ test chậm gấp nhiều lần.

**Giới hạn kích thước** của cache là `spring.test.context.cache.maxSize`, mặc định 32. Vượt giới hạn, context ít được dùng nhất gần đây bị đóng. Lưu ý mỗi context đang mở vẫn giữ mọi thứ nó đã khởi động: thread pool, kết nối database, cổng server. 32 context mở cùng lúc có thể dùng hết số connection của database test.

Bật log `logging.level.org.springframework.test.context.cache=DEBUG` để xem thống kê cache sau mỗi class test (cách đọc ở mục 4.6).

### 3.3 Vì sao H2 không đủ

H2 có chế độ giả lập PostgreSQL, nhưng chỉ giả lập **phần cú pháp phổ biến**. Rất nhiều thứ không được giả lập:

- kiểu dữ liệu riêng như `jsonb`, mảng;
- các hàm của PostgreSQL;
- cách so sánh chuỗi;
- cơ chế khoá và isolation level;
- hành vi của index.

Vì vậy, test xanh trên H2 chỉ chứng minh một điều: code chạy được **trên H2**.

**Testcontainers** giải quyết vấn đề này bằng cách chạy đúng phiên bản PostgreSQL của production, trong Docker, cho mỗi lần chạy test.

#### Testcontainers làm gì khi test bắt đầu

Rút gọn, có năm bước:

1. **Kết nối tới Docker** (Docker Desktop, Colima, hoặc Docker trên máy CI), và kéo image về nếu chưa có.
2. **Khởi động container** với một cổng ngẫu nhiên trên máy, để các bộ test chạy song song không giẫm lên nhau.
3. **Chờ container sẵn sàng**, theo chiến lược riêng của từng loại. Với PostgreSQL, nó không chỉ chờ cổng mở, mà chờ dòng log báo database đã nhận kết nối. Dòng log này xuất hiện hai lần do quá trình khởi tạo của PostgreSQL.
4. **Cung cấp thông tin kết nối.** Với `@ServiceConnection` (Spring Boot 3.1+), Boot tạo một bean mô tả kết nối tới container: URL, user, mật khẩu, kèm cổng ngẫu nhiên thật. Bean này **thắng** các thuộc tính `spring.datasource.*` trong file cấu hình.
5. **Dọn dẹp.** Một container phụ tên **Ryuk** theo dõi tiến trình test. Khi tiến trình kết thúc, kể cả khi bị giết đột ngột, Ryuk dọn mọi container đã tạo.

**Lưu ý về `static`:** field `@Container` khai báo **`static`** sống suốt cả class test. Nếu không `static`, container được khởi động lại cho **mỗi** method test, rất chậm. Muốn dùng chung một container cho nhiều class, xem mục 4.5.

### 3.4 Transaction trong test: tiện nhưng có thể che lỗi

Test có `@Transactional` (hoặc dùng `@DataJpaTest`) chạy bên trong một transaction do framework test mở, và transaction này bị **rollback** ở cuối test. Nhờ vậy dữ liệu không rò từ test này sang test khác.

Tiện là vậy, nhưng có ba mặt trái.

**1. Lazy loading "chạy được" trong test, nhưng lỗi trên production.** Transaction của test vẫn đang mở, nên sau khi gọi service, bạn vẫn truy cập được các quan hệ lazy. Trên production, transaction của service đã đóng, và chính đoạn code đó ném `LazyInitializationException`.

**2. Không bao giờ commit.** Vì vậy những thứ chỉ xảy ra lúc commit không được kiểm tra:

- ràng buộc deferrable của database;
- listener `@TransactionalEventListener(phase = AFTER_COMMIT)`;
- lần flush cuối cùng của Hibernate. Nhiều lỗi vi phạm ràng buộc chỉ lộ ra khi flush.

Cách khắc phục: gọi `entityManager.flush()` trong test, hoặc viết test không có `@Transactional`.

**3. Không áp dụng cho code chạy ở thread khác.** Với `@SpringBootTest(webEnvironment = RANDOM_PORT)`, request đi qua một server thật, chạy trên thread khác, nằm ngoài transaction của test. Dữ liệu do request tạo ra **được commit thật**, và không bị rollback.

Test kiểu này phải tự dọn dữ liệu, ví dụ xoá bảng trước mỗi test, thay vì dựa vào `@Transactional`.

## 4. Sử dụng trong thực tế

Các ví dụ dưới đây test luồng đặt hàng của ShopNow ở bốn tầng.

### 4.1 Unit test cho service

Đoạn code dưới đây test logic áp voucher mà không khởi động Spring. Service được tạo bằng `new`, với các phụ thuộc là mock.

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

Test này chạy trong vài mili giây. Đây là nơi bạn nên viết phần lớn test cho nghiệp vụ.

Để ý dòng tạo service: nó chỉ làm được vì `OrderService` dùng constructor injection. Đây là một lý do nữa khiến constructor injection quan trọng.

### 4.2 `@WebMvcTest` cho hợp đồng API

Đoạn code dưới đây kiểm tra hai hành vi của API: trả 400 kèm danh sách lỗi khi số lượng âm, và trả 201 khi dữ liệu hợp lệ.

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

Test này kiểm tra đúng những gì controller chịu trách nhiệm: mapping URL, validation, mã HTTP, định dạng lỗi. Logic đặt hàng thật không được kiểm tra ở đây; đó là việc của unit test ở mục 4.1.

### 4.3 `@DataJpaTest` trên PostgreSQL thật

Đoạn code dưới đây chạy test repository trên PostgreSQL 16 trong Docker. Để ý hai dòng:

- `replace = NONE`: bảo Spring đừng thay database bằng H2.
- `@ServiceConnection`: Boot 3.1+ tự cấu hình kết nối tới container.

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

Ba điều xảy ra khi chạy class test này:

- Container được khởi động một lần cho cả class, vì field là `static`.
- Nếu project dùng Flyway hoặc Liquibase, schema được tạo bằng chính các migration đó, giống hệt production.
- Mỗi test chạy trong transaction và rollback ở cuối, nên dữ liệu không rò sang test khác.

### 4.4 `@SpringBootTest` cho luồng xuyên tầng

Một số ít test nên chạy cả ứng dụng với server thật. Mục đích là bắt những lỗi chỉ lộ ra khi ghép các tầng lại: bảo mật, transaction, serialization.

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

Để ý chỉ có `PaymentClient` bị mock, vì đó là hệ thống bên ngoài. Mọi thứ còn lại, kể cả database, đều chạy thật.

Để các class integration test dùng chung một context, hãy đặt cấu hình chung (container, mock của hệ thống ngoài) vào một **class cơ sở** hoặc một `@TestConfiguration` dùng chung. Đừng để mỗi class có một bộ mock khác nhau.

### 4.5 Một container PostgreSQL dùng chung cho mọi class test

Nếu mỗi class test tự khai báo container, có hai vấn đề:

- mỗi class khởi động một PostgreSQL riêng, tốn vài giây mỗi lần;
- mỗi class có cấu hình `@ServiceConnection` riêng, nên không dùng chung được context trong cache.

Cách tốt hơn là gom container vào một cấu hình test dùng chung:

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

1. **Container là một bean.** Spring khởi động nó cùng với context, và dừng nó khi context đóng. Mọi class cùng dùng `@Import(TestcontainersConfig.class)` (và giống nhau ở các cấu hình khác) chia sẻ **một** context trong cache, nên chia sẻ luôn container.
2. **Thống nhất cấu hình mock cho mọi integration test.** Đặt `@MockitoBean PaymentClient` vào một class cơ sở trừu tượng mà các class integration test kế thừa. Đừng để mỗi class mock một thứ khác nhau (lý do ở mục 3.2).
3. **Dùng lại khi chạy ứng dụng trên máy dev.** Một class `main` trong thư mục test có thể chạy ứng dụng thật với PostgreSQL trong container, không cần cài database:

```java
public class TestOrderServiceApplication {
    public static void main(String[] args) {
        SpringApplication.from(OrderServiceApplication::main)
                         .with(TestcontainersConfig.class)
                         .run(args);
    }
}
```

4. **Cẩn thận với dữ liệu dùng chung.** Vì các class dùng chung container và schema, mỗi test phải tự tạo dữ liệu riêng (ví dụ khách hàng với id ngẫu nhiên), hoặc dọn bảng trong `@BeforeEach`. Đừng giả định database lúc nào cũng trống.

### 4.6 Đo số context mà bộ test tạo ra

Bộ test của ShopNow mất 9 phút. Trước khi tối ưu từng test, hãy đếm xem bộ test tạo ra bao nhiêu context. Bật log của context cache:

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

Cách đọc dòng thống kê:

- `hitCount = 211`: 211 lần Spring dùng lại được context có sẵn.
- `missCount = 14`: 14 lần phải tạo context mới, tức ứng dụng đã khởi động 14 lần. Mỗi lần khoảng 12 giây, vậy gần 3 phút chỉ để khởi động.

Bước tiếp theo là tìm những class gây ra từng context mới. Log DEBUG ghi kèm cấu hình của mỗi context khi tạo. Sau đó gom lại theo bốn hướng:

1. Gộp các `@MockitoBean` rải rác vào một class cơ sở chung (mục 4.5, điểm 2).
2. Bỏ những `@DirtiesContext` không cần thiết; thay bằng việc dọn dữ liệu bằng SQL trong `@BeforeEach`.
3. Chuyển các test chỉ kiểm tra controller sang `@WebMvcTest`, và các test chỉ kiểm tra repository sang `@DataJpaTest`. Các slice nhỏ khởi động nhanh hơn nhiều.
4. Chuyển logic nghiệp vụ thuần sang unit test không có Spring (mục 4.1).

Sau khi gom, `missCount` còn 4, và bộ test còn khoảng 3 phút (số liệu minh hoạ).

Để bộ test không chậm dần trở lại, hãy thêm một bước kiểm tra trong CI, cảnh báo khi số context vượt ngưỡng mà đội đã thống nhất.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây làm bộ test chậm hoặc cho cảm giác an toàn giả.

### 5.1 `@SpringBootTest` cho mọi thứ

- **Triệu chứng:** bộ test chạy mất hàng chục phút.
- **Nguyên nhân:** khởi động cả ứng dụng chỉ để test logic thuần, hoặc chỉ để test một controller.
- **Cách phát hiện:** đếm số class có `@SpringBootTest` và so với tổng số class test; xem thời gian chạy của từng class trong báo cáo test.
- **Cách sửa:** chuyển phần lớn sang unit test và slice test; chỉ giữ `@SpringBootTest` cho vài luồng quan trọng.

### 5.2 Quá nhiều tổ hợp mock

- **Triệu chứng:** log test có nhiều dòng khởi động Spring; bộ test chậm dần mỗi khi thêm class.
- **Nguyên nhân:** mỗi tổ hợp `@MockitoBean` khác nhau tạo ra một context mới.
- **Cách phát hiện:** đếm số lần banner Spring hoặc dòng "Started ... in" xuất hiện trong log test; hoặc xem `missCount` như mục 4.6.
- **Cách sửa:** chuẩn hoá cấu hình test vào một class cơ sở dùng chung; chỉ mock hệ thống bên ngoài.

### 5.3 Test repository trên H2

- **Triệu chứng:** test xanh, nhưng production lỗi SQL hoặc cho kết quả khác.
- **Nguyên nhân:** H2 khác PostgreSQL ở kiểu dữ liệu, hàm, cách so sánh chuỗi.
- **Cách phát hiện:** tìm dependency `h2` ở scope test, hoặc `@DataJpaTest` không có `replace = NONE`.
- **Cách sửa:** dùng Testcontainers với đúng phiên bản database của production.

### 5.4 Test phụ thuộc thứ tự hoặc dữ liệu còn sót

- **Triệu chứng:** test chạy riêng thì xanh, chạy cả bộ thì đỏ, hoặc ngược lại.
- **Nguyên nhân:** `@SpringBootTest` không tự rollback như `@DataJpaTest`, nên dữ liệu của test trước vẫn còn trong database.
- **Cách phát hiện:** chạy bộ test với thứ tự ngẫu nhiên (JUnit 5 hỗ trợ `MethodOrderer.Random`); test nào đổi kết quả là test phụ thuộc thứ tự.
- **Cách sửa:** mỗi test tự tạo và tự dọn dữ liệu của mình; dùng id ngẫu nhiên; không dựa vào thứ tự chạy.

:::pitfall Mock quá nhiều làm test vô nghĩa
Mock cả repository, mapper và service phụ trong một test service khiến test chỉ còn kiểm tra "method A có gọi method B không". Test vẫn xanh kể cả khi logic sai.

Chỉ mock ở ranh giới với hệ thống bên ngoài, như cổng thanh toán hay API đối tác. Những gì chạy thật được (mapper, logic thuần, database qua Testcontainers) thì để chạy thật.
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

**Phân bổ gợi ý** cho một service nghiệp vụ:

- đa số là unit test;
- một lớp slice test cho mỗi controller và mỗi repository;
- vài chục integration test cho các luồng chính.

Tỉ lệ chính xác không quan trọng bằng nguyên tắc: một test chậm phải đáng giá với loại lỗi mà nó bắt được.

## 7. Góc phỏng vấn

Câu hỏi về testing cho người phỏng vấn biết bạn đã từng duy trì một bộ test lớn hay chưa.

:::interview "@SpringBootTest khác @WebMvcTest, @DataJpaTest thế nào?"
- **`@SpringBootTest`** khởi động toàn bộ ứng dụng, có thể kèm server thật.
- **`@WebMvcTest`** chỉ khởi động tầng MVC: controller, advice, converter, validation, `MockMvc`. Service phải mock.
- **`@DataJpaTest`** chỉ khởi động tầng JPA; mặc định dùng database nhúng và rollback sau mỗi test.

Nguyên tắc chọn: loại nhẹ nhất mà trả lời được câu hỏi của test. Logic nghiệp vụ thì dùng unit test, không cần Spring.

Điểm cộng: nhắc `replace = NONE` khi muốn dùng database thật.
:::

:::interview "Vì sao bộ test Spring chạy chậm và làm sao tăng tốc?"
- **Nguyên nhân:** mỗi cấu hình context khác nhau (tổ hợp `@MockitoBean`, property, profile) buộc Spring khởi động một context mới. Cache chỉ dùng lại context khi cấu hình giống hệt nhau.
- **Cách tăng tốc:**
  - chuyển logic nghiệp vụ sang unit test;
  - dùng slice test cho controller và repository;
  - chuẩn hoá cấu hình integration test vào một class cơ sở;
  - chỉ mock hệ thống bên ngoài;
  - dùng chung một container Testcontainers.

Điểm cộng: giải thích được vì sao Testcontainers tốt hơn H2.
:::

## Key takeaways

- Chọn loại test nhẹ nhất trả lời được câu hỏi: unit test, rồi slice test, cuối cùng mới `@SpringBootTest`.
- `@WebMvcTest` kiểm tra hợp đồng API; `@DataJpaTest` kiểm tra query và ánh xạ.
- Mỗi tổ hợp `@MockitoBean` khác nhau là một context mới; chuẩn hoá cấu hình để dùng chung context.
- Test repository trên database thật bằng Testcontainers, không dùng H2 thay PostgreSQL.
- Chỉ mock ranh giới với hệ thống ngoài; mock quá nhiều làm test vô nghĩa.
