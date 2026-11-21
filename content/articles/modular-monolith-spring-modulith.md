---
id: art-modular-monolith-spring-modulith
slug: modular-monolith-spring-modulith
title: "Modular monolith với Spring Modulith: chia module theo nghiệp vụ"
summary: "Layered, Hexagonal, modular monolith và microservices khác nhau ở đâu; module theo nghiệp vụ, API công khai, dữ liệu riêng; gọi API hay phát sự kiện; Spring Modulith kiểm tra ranh giới, phát lại sự kiện."
topic: solid-clean
subtopic: "Kiến trúc"
level: advanced
readTimeMin: 28
tags: [modular-monolith, spring-modulith, architecture, events, microservices, bounded-context]
updatedAt: 2026-11-13
relatedQuestions: [q-solid-clean-23, q-solid-clean-24]
relatedArticles: [hexagonal-architecture-spring, layered-architecture-spring, ddd-strategic-design, ddd-aggregates-domain-events]
---

Khi một ứng dụng nghiệp vụ lớn dần, câu hỏi kiến trúc chuyển từ "chia tầng thế nào" sang "chia **nghiệp vụ** thế nào". Microservices là câu trả lời nổi tiếng nhưng đắt: mạng, triển khai, nhất quán dữ liệu phân tán. **Modular monolith** là một deployable duy nhất nhưng bên trong được chia thành các module theo nghiệp vụ, có ranh giới được kiểm tra như thể chúng là service riêng. Spring Modulith là bộ công cụ chính thức của Spring cho cách làm này. Phỏng vấn Senior hay hỏi "modular monolith là gì, so với microservices thế nào" và "module giao tiếp bằng gọi API hay sự kiện"; câu trả lời tốt nói được khi nào chọn cái nào và cái giá của từng lựa chọn.

## 1. Tổng quan: modular monolith là gì và tại sao cần

Mục này trả lời: vì sao monolith "nhiều tầng" trở nên khó sửa, và modular monolith khác nó ở đâu.

### 1.1 Vấn đề cần giải quyết

Ứng dụng **ShopNow** sau bốn năm là một monolith layered với package theo tầng: `controller` (140 class), `service` (210 class), `repository` (95 class). Bốn đội (đặt hàng, kho, thanh toán, chăm sóc khách hàng) cùng sửa một codebase:

- **Service gọi chéo nhau**: `OrderService` gọi `InventoryService`, `InventoryService` gọi `OrderService` để kiểm tra đơn đang chờ, `PaymentService` gọi cả hai. Spring báo lỗi vòng phụ thuộc, đội vá bằng `@Lazy`.
- **Không ai sở hữu dữ liệu**: module chăm sóc khách hàng viết thẳng `UPDATE orders SET status = ...` qua repository của đơn hàng, bỏ qua luật huỷ đơn.
- **Đổi một chỗ, test toàn bộ**: sửa luật tồn kho làm đỏ test của thanh toán vì chúng dùng chung entity `Product`.
- Ban lãnh đạo đề xuất "chuyển sang microservices". Đội ước tính 18 tháng, và thừa nhận chưa biết nên cắt service ở đâu.

### 1.2 Modular monolith là gì

**Modular monolith** là một ứng dụng triển khai như **một đơn vị** (một file jar, một tiến trình), nhưng mã nguồn được chia thành các **module theo nghiệp vụ** (đặt hàng, kho, thanh toán...). Mỗi module có:

1. **API công khai** nhỏ (interface, record, sự kiện) mà module khác được dùng.
2. **Phần nội bộ** (service, repository, entity) mà module khác **không** được chạm vào.
3. **Dữ liệu riêng**: bảng của module chỉ được module đó đọc ghi.
4. **Giao tiếp** với module khác qua API công khai hoặc sự kiện, không vòng.

Hình dung một toà văn phòng nhiều công ty: cùng một toà nhà (một deployable), nhưng mỗi công ty có tầng riêng, cửa riêng, quầy lễ tân riêng (API công khai). Muốn làm việc với công ty khác thì qua lễ tân, không tự vào văn phòng họ lục tủ hồ sơ. Phép so sánh dừng ở chỗ: trong code, "tự vào văn phòng" chỉ là một `import`, nên ranh giới phải được công cụ kiểm tra.

```text
 Layered monolith (cắt ngang)            Modular monolith (cắt dọc theo nghiệp vụ)
 controller/  Order  Inventory  Payment   order/       inventory/     payment/
 service/     Order  Inventory  Payment     api (công khai)  api          api
 repository/  Order  Inventory  Payment     internal/    internal/      internal/
 Mọi thứ cùng tầng gọi nhau tự do          Chỉ gọi qua api hoặc sự kiện, không vòng
```

### 1.3 Dùng để làm gì

- Chia một codebase lớn cho nhiều đội mà không phải trả giá vận hành của microservices.
- Tìm và thử ranh giới nghiệp vụ trước khi (nếu có) tách thành service: đổi ranh giới module rẻ hơn rất nhiều so với đổi ranh giới service.
- Giữ giao dịch cục bộ khi cần (một transaction database) trong khi vẫn có ranh giới rõ.

### 1.4 Vì sao chọn modular monolith (và khi nào không)

| | Layered monolith | **Modular monolith** | Microservices |
|---|---|---|---|
| Đơn vị triển khai | Một | Một | Nhiều |
| Ranh giới nghiệp vụ | Không rõ | Module, được kiểm tra | Service, qua mạng |
| Giao tiếp | Gọi method tự do | Gọi API module hoặc sự kiện trong process | HTTP, gRPC, broker |
| Nhất quán dữ liệu | Transaction cục bộ | Transaction cục bộ hoặc nhất quán cuối cùng qua sự kiện | Nhất quán cuối cùng, saga |
| Mở rộng tải độc lập | Không | Không | Có |
| Chi phí vận hành | Thấp | Thấp | Cao |

**Khi nào không nên:**

- Ứng dụng nhỏ, một đội: layered theo tính năng là đủ.
- Một phần hệ thống cần mở rộng tải, triển khai hoặc công nghệ **khác hẳn** phần còn lại (dịch vụ tìm kiếm, xử lý ảnh): tách phần đó thành service riêng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Hexagonal Architecture](hexagonal-architecture-spring), [Kiến trúc nhiều tầng](layered-architecture-spring).

- **Mục 2**: thuật ngữ.
- **Mục 3**: module là gì, API công khai, dữ liệu thuộc module, gọi API hay sự kiện, Spring Modulith phát hiện và kiểm tra module thế nào, event publication registry (có sơ đồ động), quan hệ với microservices.
- **Mục 4**: cấu trúc module của ShopNow, kiểm tra bằng `verify()`, sự kiện giữa module, test từng module, tài liệu tự sinh, chuyển dần từ layered.
- **Mục 5–6**: bẫy và cách chọn.
- **Mục 7**: vận hành production.
- **Mục 8**: trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Module** | Đơn vị mã nguồn theo một khả năng nghiệp vụ, có API và phần nội bộ | `order`, `inventory`, `payment` |
| **API công khai** | Kiểu mà module khác được dùng | `InventoryApi`, sự kiện `OrderPlaced` |
| **Phần nội bộ** | Mọi thứ khác của module, không được truy cập từ ngoài | `StockRepository`, `StockEntity` |
| **Named interface** | Gói con được công bố thêm thành API (Spring Modulith) | `order.events` |
| **Event publication registry** | Bảng lưu các sự kiện đã phát và listener chưa xử lý xong (Spring Modulith) | Bảng `event_publication` |
| **Nhất quán cuối cùng** | Dữ liệu của các module khớp nhau sau một khoảng thời gian, không tức thì | Tồn kho cập nhật vài trăm mili-giây sau khi đơn commit |
| **Bounded context** | Ranh giới mà trong đó một mô hình và ngôn ngữ nghiệp vụ nhất quán (DDD) | "Sản phẩm" của kho khác "sản phẩm" của catalog |

**Mô hình tư duy:** đối xử với mỗi module **như thể** nó là một service riêng (API hẹp, dữ liệu riêng, không vòng phụ thuộc), nhưng vẫn hưởng sự đơn giản của một tiến trình (gọi method, một database, transaction cục bộ khi thật cần).

## 3. Cơ chế hoạt động

Mục này đi qua các quy tắc làm một module "thật", cách module giao tiếp, và cách Spring Modulith kiểm tra và hỗ trợ các quy tắc đó.

### 3.1 Module theo nghiệp vụ: ba quy tắc

Một module chỉ có giá trị khi ranh giới của nó được giữ. Ba quy tắc cốt lõi:

1. **Chỉ truy cập API công khai.** Module `order` được dùng `InventoryApi` và các `record` trong package API của `inventory`; không được import `StockRepository` hay `StockEntity`.
2. **Không vòng phụ thuộc.** Nếu `order` phụ thuộc `inventory`, thì `inventory` không được phụ thuộc `order`, kể cả gián tiếp qua module thứ ba. Khi `inventory` cần biết về đơn hàng, nó **nghe sự kiện** của `order` thay vì gọi ngược.
3. **Dữ liệu thuộc module.** Bảng `stock` chỉ được module `inventory` đọc ghi. Module khác cần dữ liệu tồn kho thì gọi API hoặc giữ bản sao của riêng mình (cập nhật qua sự kiện).

Cách chọn ranh giới module: theo **khả năng nghiệp vụ** (đặt hàng, kho, thanh toán, vận chuyển, khách hàng), không theo thực thể (`Product` module) hay theo tầng. Một dấu hiệu ranh giới tốt: phần lớn thay đổi của một yêu cầu nghiệp vụ nằm gọn trong một module. Khái niệm này trùng với **bounded context** của DDD, được bàn sâu ở bài [DDD strategic design](ddd-strategic-design).

**Hệ quả thực tế:** quy tắc 2 buộc phải chọn **hướng phụ thuộc** cho mỗi cặp module. Thường module "thượng nguồn" (đặt hàng) không biết module "hạ nguồn" (thông báo, điểm thưởng); hạ nguồn nghe sự kiện của thượng nguồn.

### 3.2 Dữ liệu thuộc module

Một database dùng chung không có nghĩa là dữ liệu dùng chung. Các mức tách dữ liệu, từ nhẹ tới chặt:

| Mức | Cách làm | Bảo vệ |
|---|---|---|
| Quy ước | Bảng có tiền tố theo module (`inv_stock`), review | Yếu |
| Kiểm tra mã nguồn | Entity và repository là nội bộ của module, test kiến trúc chặn truy cập | Trung bình |
| Schema riêng | Mỗi module một schema PostgreSQL (`inventory.stock`) | Khá |
| Quyền database | Mỗi module dùng một user database chỉ có quyền trên schema của mình (cần nhiều `DataSource`) | Mạnh |

Hệ quả của dữ liệu thuộc module: **không join giữa bảng của hai module** trong truy vấn. Màn hình cần dữ liệu của nhiều module thì gọi API từng module và ghép ở tầng trên, hoặc dựng một read model riêng được cập nhật qua sự kiện. Khoá ngoại giữa bảng của hai module cũng nên bỏ (giữ id dạng giá trị), vì khoá ngoại là một dạng phụ thuộc cứng.

**Hệ quả thực tế:** việc tách schema sớm (dù chung một database) làm cho việc tách service sau này, nếu cần, chủ yếu là chuyển schema sang database khác, thay vì gỡ hàng trăm câu join.

### 3.3 Gọi API hay phát sự kiện

Hai cách giao tiếp giữa module, mỗi cách hợp một loại tương tác:

| | Gọi API module (đồng bộ) | Phát sự kiện (bất đồng bộ hoặc sau commit) |
|---|---|---|
| Khi nào | Cần **kết quả ngay** để quyết định: còn hàng không, giá bao nhiêu | Thông báo **điều đã xảy ra**, bên phát không cần kết quả |
| Hướng phụ thuộc | Bên gọi phụ thuộc bên được gọi | Bên nghe phụ thuộc bên phát (kiểu sự kiện) |
| Nhất quán | Có thể trong cùng transaction | Nhất quán cuối cùng |
| Lỗi | Lỗi lan về bên gọi ngay | Bên phát không bị ảnh hưởng; bên nghe cần thử lại |
| Ví dụ | `order` gọi `inventory.reserve(...)` | `order` phát `OrderPlaced`; `notification`, `loyalty` nghe |

Một quy tắc thực dụng: dùng **gọi API theo hướng phụ thuộc đã chọn** cho các câu hỏi cần trả lời ngay; dùng **sự kiện** cho mọi thứ đi ngược hướng đó và cho các phản ứng phụ. Nếu bạn thấy mình cần gọi API theo cả hai chiều giữa hai module, ranh giới có thể sai, hoặc hai module đó thực chất là một.

**Hệ quả thực tế:** phần lớn tương tác giữa module trong một hệ thương mại điện tử là sự kiện (đơn đã đặt, đã thanh toán, đã giao); chỉ vài điểm cần gọi đồng bộ (giữ hàng, báo giá).

### 3.4 Spring Modulith phát hiện và kiểm tra module thế nào

Spring Modulith (dự án chính thức của Spring, phiên bản 1.x cho Spring Boot 3) dựa trên **quy ước package**:

1. Mỗi **package con trực tiếp** của package chứa class `@SpringBootApplication` là một module: `vn.shopnow.order`, `vn.shopnow.inventory`...
2. Các kiểu nằm **ngay trong** package gốc của module (không trong package con) là **API công khai**; package con (`order.internal`, `order.persistence`) là **nội bộ**.
3. Package con có thể được công bố thêm thành API bằng `@NamedInterface` (ví dụ `order.events` chứa các sự kiện).

`ApplicationModules.of(ShopNowApplication.class).verify()` phân tích bytecode (dùng ArchUnit bên dưới) và báo lỗi nếu:

- có **vòng phụ thuộc** giữa các module;
- một module truy cập kiểu **nội bộ** của module khác;
- một module phụ thuộc module không nằm trong danh sách được phép (nếu khai báo `allowedDependencies` trong `@ApplicationModule`).

Chạy `verify()` trong một test thường biến các quy tắc ở mục 3.1 thành kiểm tra tự động trong mỗi build.

**Hệ quả thực tế:** chỉ cần sắp xếp package theo quy ước là có kiểm tra ranh giới; không phải viết từng luật ArchUnit như khi làm thủ công.

### 3.5 Event publication registry: sự kiện không mất khi listener lỗi

Sự kiện trong process của Spring (`ApplicationEventPublisher`) mặc định nằm trong bộ nhớ: nếu listener lỗi, hoặc ứng dụng tắt sau khi commit nhưng trước khi listener chạy xong, sự kiện mất. Spring Modulith thêm **event publication registry**: lưu mỗi lần phát sự kiện vào bảng, **trong cùng transaction** với thay đổi nghiệp vụ, và chỉ đánh dấu hoàn tất khi listener xử lý xong.

```flow
title: Sự kiện giữa module với event publication registry
actors: Module order, Registry (bảng event_publication), Module inventory (listener), Database
Module order -> Database: INSERT orders (trong transaction) | Thay đổi nghiệp vụ của module order.
Module order -> Registry (bảng event_publication): publishEvent(OrderPlaced): lưu bản ghi cho mỗi listener | Cùng transaction: commit cả hai hoặc không gì cả.
Module order -> Database: COMMIT
Registry (bảng event_publication) -> Module inventory (listener): gọi listener sau commit, trên thread khác | @ApplicationModuleListener: bất đồng bộ, transaction riêng.
Module inventory (listener) -x Registry (bảng event_publication): lỗi: database kho tạm quá tải | Bản ghi vẫn ở trạng thái chưa hoàn tất.
Registry (bảng event_publication) -> Module inventory (listener): phát lại các sự kiện chưa hoàn tất (theo lịch hoặc khi khởi động lại) | Qua IncompleteEventPublications.
Module inventory (listener) --> Registry (bảng event_publication): xử lý xong: đánh dấu hoàn tất | Listener cần idempotent vì có thể chạy nhiều lần.
```

Các thành phần liên quan:

- **`@ApplicationModuleListener`**: annotation gộp `@TransactionalEventListener` (chạy sau commit), `@Async` (thread khác), và `@Transactional(propagation = REQUIRES_NEW)` (transaction riêng). Đây là cách khuyến nghị để module nghe sự kiện của module khác.
- **Kho lưu registry**: chọn bằng starter (`spring-modulith-starter-jpa`, `spring-modulith-starter-jdbc`, hoặc MongoDB); bảng được tạo với schema của Spring Modulith.
- **Phát lại**: interface `IncompleteEventPublications` cho phép phát lại các sự kiện chưa hoàn tất (ví dụ cũ hơn 5 phút) từ một job; Spring Modulith cũng có tuỳ chọn cấu hình phát lại khi ứng dụng khởi động lại (tên thuộc tính xem tài liệu của phiên bản bạn dùng).

Đây chính là mẫu **transactional outbox** áp cho sự kiện trong process: bảo đảm "ít nhất một lần", nên listener phải **idempotent**.

**Hệ quả thực tế:** với registry, module hạ nguồn có thể lỗi, chậm, hoặc ứng dụng có thể khởi động lại giữa chừng mà không mất sự kiện; đổi lại phải giám sát số sự kiện chưa hoàn tất (mục 7).

### 3.6 Từ modular monolith tới microservices (nếu cần)

Modular monolith không phải điểm dừng bắt buộc, cũng không phải bước đệm bắt buộc. Nếu một module cần tách thành service (mở rộng tải riêng, đội riêng, chu kỳ phát hành riêng), các quy tắc ở mục 3.1 làm việc tách rẻ hơn nhiều:

1. **API công khai** của module trở thành API qua mạng (REST, gRPC); các module gọi nó đổi sang client HTTP cài đặt cùng interface.
2. **Sự kiện** đổi từ trong process sang message broker; Spring Modulith hỗ trợ "externalize" sự kiện (annotation `@Externalized`) để gửi sang Kafka, AMQP và các broker khác.
3. **Schema riêng** của module chuyển sang database riêng.

Phần khó nhất của microservices (tìm ranh giới đúng) đã được thử và chỉnh trong monolith, nơi sửa ranh giới chỉ là di chuyển code.

**Hệ quả thực tế:** câu "chuyển sang microservices" ở mục 1.1 trở thành câu hỏi cụ thể hơn: module **nào** cần tách, và vì lý do vận hành nào.

### 3.7 Module dùng chung (shared): giữ thật nhỏ

Hầu hết hệ thống có vài kiểu mà mọi module cần: `Money`, `CustomerId`, `Sku`, kiểu lỗi chung. Đặt chúng vào một module `shared` là hợp lý, với điều kiện:

1. Chỉ chứa **kiểu giá trị ổn định**, không chứa logic nghiệp vụ của module nào (không có `PricingService` trong `shared`).
2. `shared` **không phụ thuộc** module nghiệp vụ nào; mọi module được phụ thuộc vào nó.
3. Thay đổi trong `shared` được review kỹ vì ảnh hưởng mọi module (afferent coupling cao, xem bài [Coupling và cohesion](design-principles-coupling-cohesion)).

Trong Spring Modulith, module `shared` có thể đánh dấu là module dùng chung (`@ApplicationModule(type = Type.OPEN)` cho phép truy cập cả package con, hoặc chỉ để kiểu ở package gốc). Dấu hiệu `shared` đang hỏng: nó lớn dần, chứa entity, chứa service, và mọi yêu cầu đều sửa nó; đó là layered monolith quay lại qua cửa sau.

**Hệ quả thực tế:** đặt câu hỏi cho mỗi kiểu định đưa vào `shared`: "kiểu này có cùng nghĩa ở mọi module không?". `Money` thì có; `Product` thì gần như chắc chắn không.

## 4. Sử dụng trong thực tế

Mục này dựng lại ShopNow thành các module, kiểm tra ranh giới, nối module bằng sự kiện, test từng module, và chuyển dần từ layered.

### 4.1 Cấu trúc module

```text
vn.shopnow
├── ShopNowApplication.java
├── order/                         module: đặt hàng
│   ├── OrderApi.java              API công khai (interface)
│   ├── OrderPlaced.java           sự kiện công khai (record)
│   ├── PlaceOrderCommand.java
│   └── internal/                  nội bộ: service, entity, repository, controller
├── inventory/                     module: kho
│   ├── InventoryApi.java, Reservation.java
│   └── internal/
├── payment/
│   ├── PaymentApi.java, PaymentCompleted.java
│   └── internal/
├── notification/                  chỉ nghe sự kiện, không có API
│   └── internal/
└── shared/                        kiểu dùng chung ổn định: Money, CustomerId
```

API công khai của kho, đúng những gì module khác cần:

```java
package vn.shopnow.inventory;

public interface InventoryApi {
    Reservation reserve(OrderRef order, List<ReservationLine> lines);   // ném OutOfStockException
    void release(ReservationId id);
    int available(Sku sku);
}

public record ReservationLine(Sku sku, int quantity) {}
public record Reservation(ReservationId id, Instant expiresAt) {}
```

`order` dùng `InventoryApi` để giữ hàng (cần kết quả ngay); `inventory` không biết gì về `order` ngoài kiểu giá trị `OrderRef`.

### 4.2 Kiểm tra ranh giới bằng `verify()`

```java
class ModularityTest {
    static final ApplicationModules modules = ApplicationModules.of(ShopNowApplication.class);

    @Test
    void verifiesModularStructure() {
        modules.verify();          // vòng phụ thuộc, truy cập nội bộ: build đỏ
    }

    @Test
    void writesDocumentation() {
        new Documenter(modules).writeDocumentation();   // sinh sơ đồ module (PlantUML) vào target/spring-modulith-docs
    }
}
```

Khi ai đó import `vn.shopnow.inventory.internal.StockRepository` từ module `order`, test thất bại với thông báo chỉ rõ module, kiểu, và đường phụ thuộc vi phạm. Có thể hạn chế thêm module được phép phụ thuộc:

```java
@ApplicationModule(allowedDependencies = {"inventory", "payment", "shared"})
package vn.shopnow.order;
```

(Đặt trong file `package-info.java` của module.) Từ đây, `order` phụ thuộc thêm module nào khác cũng làm build đỏ, nên mọi phụ thuộc mới giữa module là một quyết định có chủ đích trong review.

Cách kiểm chứng: thêm tạm một phụ thuộc ngược (`inventory` import `vn.shopnow.order.OrderApi`) và chạy test; lỗi phải báo vòng `order → inventory → order`.

### 4.3 Sự kiện giữa module với registry

Thêm starter (Maven; phiên bản quản lý qua BOM `spring-modulith-bom` tương ứng với Spring Boot):

```xml
<dependency>
  <groupId>org.springframework.modulith</groupId>
  <artifactId>spring-modulith-starter-jpa</artifactId>
</dependency>
```

Module `order` phát sự kiện trong transaction của use case:

```java
@Service
class PlaceOrderService implements OrderApi {
    private final ApplicationEventPublisher events;
    private final InventoryApi inventory;
    // ...

    @Transactional
    public OrderId place(PlaceOrderCommand command) {
        Reservation reservation = inventory.reserve(OrderRef.of(command.id()), command.reservationLines());
        Order order = Order.place(command, reservation.id());
        orders.save(order);
        events.publishEvent(new OrderPlaced(order.id(), order.customerId(), order.total(), order.lines()));
        return order.id();
    }
}
```

Module `notification` và `loyalty` nghe mà `order` không biết tới chúng:

```java
@Component
class OrderConfirmationListener {
    private final MailClient mail; private final SentMailLog sentLog;

    @ApplicationModuleListener
    void on(OrderPlaced event) {
        if (sentLog.alreadySent(event.orderId(), "ORDER_CONFIRMATION")) return;   // idempotent
        mail.sendOrderConfirmation(event);
        sentLog.record(event.orderId(), "ORDER_CONFIRMATION");
    }
}
```

Ba điểm quyết định:

- **Giữ hàng là lời gọi đồng bộ** vì đặt hàng cần biết ngay còn hàng hay không; email là sự kiện vì đặt hàng không cần chờ email.
- **Sự kiện mang đủ dữ liệu** listener cần (push), để `notification` không phải gọi ngược API của `order` (sẽ tạo vòng phụ thuộc).
- **Listener idempotent** bằng bảng ghi nhận đã gửi, vì registry bảo đảm ít nhất một lần.

### 4.4 Phát lại sự kiện chưa hoàn tất

Một job định kỳ phát lại các sự kiện có listener chưa hoàn tất quá 5 phút:

```java
@Component
class OutstandingEventsResubmitter {
    private final IncompleteEventPublications incomplete;
    OutstandingEventsResubmitter(IncompleteEventPublications incomplete) { this.incomplete = incomplete; }

    @Scheduled(fixedDelay = 60_000)
    void resubmit() {
        incomplete.resubmitIncompletePublicationsOlderThan(Duration.ofMinutes(5));
    }
}
```

Ngưỡng 5 phút để không chạy lại các sự kiện đang được xử lý bình thường. Cách kiểm chứng: test tích hợp cho listener ném lỗi ở lần đầu; khẳng định bản ghi chưa hoàn tất tồn tại, gọi `resubmit()`, khẳng định listener chạy lại và bản ghi được đánh dấu hoàn tất.

### 4.5 Test từng module

`@ApplicationModuleTest` khởi động **chỉ** module đang test (cùng các phụ thuộc cần thiết, có thể giả lập), nhanh hơn khởi động toàn ứng dụng:

```java
@ApplicationModuleTest
class OrderModuleTests {
    @MockitoBean InventoryApi inventory;          // module khác: giả lập qua API công khai

    @Test
    void placingOrderPublishesOrderPlaced(Scenario scenario) {
        when(inventory.reserve(any(), any())).thenReturn(new Reservation(ReservationId.random(), Instant.now().plusSeconds(900)));

        scenario.stimulate(() -> orderApi.place(aCommand()))
                .andWaitForEventOfType(OrderPlaced.class)
                .toArriveAndVerify(event -> assertThat(event.total()).isEqualTo(Money.vnd(450_000)));
    }
}
```

API `Scenario` của Spring Modulith cho phép kích hoạt một hành động và chờ một sự kiện, kể cả khi listener chạy bất đồng bộ. Test này kiểm tra hợp đồng của module `order` (nhận command, phát sự kiện) mà không cần module `notification` hay `payment` thật.

### 4.6 Chuyển dần từ layered sang module

ShopNow không viết lại; họ di chuyển code theo từng module, mỗi bước deploy được:

1. **Vẽ phụ thuộc hiện tại**: dùng `ApplicationModules` hoặc công cụ ma trận phụ thuộc để thấy các vòng và các điểm truy cập dữ liệu chéo.
2. **Chọn module ít phụ thuộc vào nhất** (thường là `notification`): chuyển các class của nó vào `vn.shopnow.notification.internal`, đổi lời gọi trực tiếp từ `OrderService` thành sự kiện.
3. **Định nghĩa API công khai** cho module tiếp theo (`inventory`), chuyển phần còn lại vào `internal`, đổi mọi nơi dùng repository của kho sang `InventoryApi`.
4. **Bật `verify()`** sớm; ban đầu nhiều vi phạm, đội ghi lại danh sách và giảm dần (test có thể tạm bỏ qua các module chưa chuyển).
5. **Tách schema** sau khi ranh giới mã nguồn đã ổn định: bảng của mỗi module chuyển sang schema riêng bằng migration.

Trong ba tháng, vòng phụ thuộc giữa `order` và `inventory` biến mất (kho nghe `OrderCancelled` thay vì gọi ngược), và chăm sóc khách hàng huỷ đơn qua `OrderApi.cancel()` thay vì `UPDATE` trực tiếp.

### 4.7 Vi phạm ranh giới bị chặn trong CI

Kiểm tra chỉ có giá trị khi nó chặn được thay đổi sai trước khi vào nhánh chính. Sơ đồ dưới đây là một lần như vậy ở ShopNow:

```flow
title: Một pull request truy cập nội bộ module khác bị chặn trong CI
actors: Lập trình viên, CI, ModularityTest, Reviewer
Lập trình viên -> CI: mở pull request: báo cáo huỷ đơn đọc thẳng StockRepository | Muốn lấy nhanh số tồn kho để hiển thị.
CI -> ModularityTest: chạy ApplicationModules.verify()
ModularityTest -x CI: lỗi: order phụ thuộc inventory.internal.StockRepository | Kiểu nội bộ của module khác.
CI --> Lập trình viên: build đỏ, kèm đường phụ thuộc vi phạm
Lập trình viên -> Lập trình viên: đổi sang InventoryApi.available(sku) | Dùng API công khai.
Lập trình viên -> CI: cập nhật pull request
CI -> ModularityTest: chạy lại verify()
ModularityTest --> CI: xanh
CI --> Reviewer: sẵn sàng review | Reviewer chỉ cần xem nghiệp vụ, ranh giới đã được máy kiểm tra.
```

Thông báo lỗi của `verify()` nêu tên module, kiểu bị truy cập, và chuỗi phụ thuộc, nên người viết code tự sửa được mà không cần hỏi người giữ kiến trúc. Khi một module thật sự cần thêm khả năng của module khác, cách đúng là **mở rộng API công khai** của module kia (qua pull request do đội sở hữu module đó review), không phải đi tắt vào phần nội bộ.

### 4.8 Tách schema theo module

Sau khi ranh giới mã nguồn ổn định, ShopNow tách dữ liệu ở mức database. Migration cho module kho (Flyway, PostgreSQL):

```sql
-- V42__inventory_schema.sql
CREATE SCHEMA IF NOT EXISTS inventory;
ALTER TABLE public.stock        SET SCHEMA inventory;
ALTER TABLE public.reservation  SET SCHEMA inventory;
ALTER TABLE inventory.reservation DROP CONSTRAINT IF EXISTS reservation_order_id_fkey;  -- bỏ khoá ngoại chéo module
```

Entity của module khai báo schema:

```java
@Entity
@Table(schema = "inventory", name = "stock")
class StockEntity { /* nội bộ của module inventory */ }
```

Ba điểm quyết định:

- **`ALTER TABLE ... SET SCHEMA`** trong PostgreSQL chỉ đổi metadata, không sao chép dữ liệu, nên chạy nhanh cả với bảng lớn; nó cần khoá ngắn trên bảng, nên chạy ngoài giờ cao điểm.
- **Bỏ khoá ngoại chéo module**: `reservation.order_id` giữ id dạng giá trị. Toàn vẹn giữa hai module được đảm bảo bởi luồng nghiệp vụ (kho nghe `OrderCancelled` để nhả hàng), không bởi database.
- **Mức bảo vệ tiếp theo** (tuỳ chọn): mỗi module một user database chỉ có quyền trên schema của mình, nghĩa là cấu hình nhiều `DataSource`. ShopNow dừng ở mức schema riêng cộng kiểm tra mã nguồn, vì nhiều `DataSource` làm transaction trong một use case phức tạp hơn.

Cách kiểm chứng: một truy vấn trên `information_schema` liệt kê các khoá ngoại có bảng nguồn và bảng đích ở hai schema khác nhau; kết quả mong đợi là rỗng. Với các truy vấn SQL viết tay, tìm chuỗi tên schema của module khác trong mã nguồn của mỗi module như một bước kiểm tra trong CI.

**Biến thể khi điều kiện khác đi:** nếu dự định tách một module thành service trong vòng một năm, đi thẳng tới user database riêng cho module đó để mọi truy cập chéo lộ ra ngay; nếu không có kế hoạch tách, schema riêng là đủ.

### 4.9 Đưa một sự kiện ra ngoài ứng dụng

Hệ thống kế toán (một ứng dụng khác, đội khác) cần biết khi đơn được thanh toán. Thay vì thêm một module gọi API kế toán, ShopNow "externalize" sự kiện có sẵn sang Kafka bằng hỗ trợ của Spring Modulith (cần thêm artifact `spring-modulith-events-kafka`):

```java
@Externalized("accounting.payment-completed::#{#this.orderId()}")   // topic::khoá phân vùng (biểu thức SpEL)
public record PaymentCompleted(OrderId orderId, Money amount, Instant paidAt) {}
```

Sự kiện vẫn đi qua registry như mọi sự kiện khác, nên việc gửi sang Kafka được thử lại khi broker tạm lỗi và không mất khi ứng dụng khởi động lại. Khoá phân vùng là `orderId` để mọi sự kiện của cùng một đơn đến kế toán theo đúng thứ tự. Đây cũng là bước đầu tiên nếu sau này module thanh toán tách thành service: các module khác đã quen nhận sự kiện của nó, chỉ đổi nguồn từ trong process sang broker.

## 5. Bẫy thường gặp và sự cố

### 5.1 Module theo thực thể thay vì theo khả năng

- **Triệu chứng:** module `product` được mọi module khác phụ thuộc; mọi thay đổi về sản phẩm (giá, tồn kho, mô tả, khuyến mãi) đều sửa module này.
- **Nguyên nhân:** chia theo danh từ của database.
- **Cách sửa:** chia theo khả năng (catalog, pricing, inventory); mỗi module có mô hình "sản phẩm" của riêng nó với đúng các thuộc tính nó cần.

### 5.2 API công khai quá rộng

- **Triệu chứng:** API của module trả về entity nội bộ, hoặc có 40 method; module khác phụ thuộc vào mọi chi tiết.
- **Nguyên nhân:** công bố mọi thứ "cho tiện".
- **Cách sửa:** API theo nhu cầu của module dùng; trả `record` công khai, không trả entity.

### 5.3 Listener không idempotent

- **Triệu chứng:** khách nhận hai email, điểm thưởng cộng hai lần sau khi phát lại sự kiện.
- **Nguyên nhân:** registry bảo đảm ít nhất một lần, listener giả định đúng một lần.
- **Cách sửa:** ghi nhận đã xử lý theo id sự kiện, hoặc thao tác theo giá trị đích thay vì cộng dồn.

:::pitfall Join chéo module "chỉ để báo cáo"
Một câu SQL báo cáo join `orders` với `inventory.stock` là phụ thuộc ẩn mà `verify()` không thấy (nó chỉ phân tích mã Java). Khi module kho đổi cấu trúc bảng, báo cáo hỏng. Đặt báo cáo đọc từ read model riêng, hoặc ít nhất đặt các truy vấn đó trong một module báo cáo có danh sách phụ thuộc rõ ràng.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Gọi API module | Sự kiện trong process (có registry) | Message broker |
|---|---|---|---|
| Độ trễ | Ngay | Sau commit, mili-giây | Mili-giây tới giây |
| Bền | Theo transaction | Có (bảng registry) | Có |
| Giữa các tiến trình | Không | Không | Có |
| Vận hành | Không thêm gì | Bảng registry, giám sát | Hạ tầng broker |

```text
Một đội, ứng dụng vừa?                                 -> layered theo tính năng
Nhiều đội, nhiều miền nghiệp vụ, chung một deploy?      -> modular monolith
Một phần cần mở rộng tải hoặc phát hành riêng?          -> tách riêng phần đó thành service
Cần kết quả ngay từ module khác?                        -> gọi API theo hướng phụ thuộc đã chọn
Thông báo điều đã xảy ra, đi ngược hướng phụ thuộc?     -> sự kiện, listener idempotent
```

## 7. Vận hành production

- **Giám sát sự kiện chưa hoàn tất**: số bản ghi chưa hoàn tất trong bảng registry và tuổi của bản ghi cũ nhất là hai chỉ số quan trọng nhất. Tăng dần nghĩa là một listener đang lỗi liên tục; đặt cảnh báo theo ngưỡng (ví dụ bản ghi cũ nhất quá 15 phút).
- **Dọn bảng registry**: bản ghi đã hoàn tất tích luỹ theo thời gian; Spring Modulith có các chế độ hoàn tất (giữ, xoá, lưu trữ) tuỳ phiên bản; nếu giữ lại, cần job dọn định kỳ để bảng không phình to.
- **Quan sát theo module**: module `spring-modulith-observability` thêm span cho lời gọi giữa module, nên trace cho thấy request đi qua module nào, mất bao lâu ở mỗi module. Metric theo module (`module="inventory"`) giúp biết module nào là điểm nghẽn.
- **Thứ tự sự kiện**: listener bất đồng bộ không bảo đảm thứ tự giữa các sự kiện; nếu `OrderCancelled` có thể đến trước `OrderPlaced` ở listener, listener phải xử lý được (kiểm tra trạng thái, bỏ qua sự kiện cũ theo version).
- **Kiểm tra kiến trúc liên tục**: `verify()` chạy mỗi build; tài liệu sinh bởi `Documenter` được xuất bản cùng mỗi lần phát hành để cả đội thấy sơ đồ module hiện tại.
- **Tín hiệu cần tách service**: một module chiếm phần lớn CPU hoặc bộ nhớ với kiểu tải khác hẳn phần còn lại, hoặc chu kỳ phát hành của một đội bị chặn bởi các đội khác. Khi đó, API và sự kiện của module là điểm bắt đầu cho việc tách (mục 3.6).

## 8. Góc phỏng vấn

:::interview "Modular monolith là gì? So với layered monolith và microservices; Spring Modulith kiểm tra ranh giới module ra sao?"
Modular monolith: một deployable, bên trong chia module theo khả năng nghiệp vụ, mỗi module có API công khai nhỏ, phần nội bộ, dữ liệu riêng, không vòng phụ thuộc. So với layered: cắt dọc theo nghiệp vụ thay vì cắt ngang theo tầng; so với microservices: không có chi phí mạng, triển khai, nhất quán phân tán, nhưng không mở rộng tải riêng được. Spring Modulith coi package con trực tiếp của package gốc là module, kiểu ở package gốc của module là API, package con là nội bộ; `ApplicationModules.verify()` báo lỗi khi có vòng hoặc truy cập nội bộ. Bị trừ điểm: coi modular monolith là "monolith chưa kịp tách".
:::

:::interview "Các module giao tiếp với nhau bằng lời gọi API hay sự kiện? Event publication registry giải quyết gì?"
Gọi API khi cần kết quả ngay và theo hướng phụ thuộc đã chọn (giữ hàng); sự kiện khi thông báo điều đã xảy ra, cho phản ứng phụ và mọi tương tác đi ngược hướng phụ thuộc (gửi email, cộng điểm, kho nghe huỷ đơn). Sự kiện trong bộ nhớ mất khi listener lỗi hoặc ứng dụng tắt; registry của Spring Modulith lưu mỗi lần phát vào bảng trong cùng transaction, đánh dấu hoàn tất khi listener xong, cho phép phát lại sự kiện chưa hoàn tất: một dạng outbox trong process, nên listener phải idempotent.
:::

## Key takeaways

- Modular monolith là một deployable chia thành module theo khả năng nghiệp vụ, mỗi module có API công khai, phần nội bộ và dữ liệu riêng.
- Ba quy tắc: chỉ dùng API công khai, không vòng phụ thuộc, dữ liệu thuộc module (không join chéo).
- Gọi API khi cần kết quả ngay theo hướng phụ thuộc; dùng sự kiện cho điều đã xảy ra và cho chiều ngược lại.
- Spring Modulith kiểm tra ranh giới bằng verify(), lưu và phát lại sự kiện bằng event publication registry; listener phải idempotent.
- Ranh giới module được thử trong monolith là điểm bắt đầu rẻ nhất nếu sau này cần tách service.
