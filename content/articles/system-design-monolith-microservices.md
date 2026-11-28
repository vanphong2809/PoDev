---
id: art-system-design-monolith-microservices
slug: system-design-monolith-microservices
title: "Monolith, modular monolith hay microservices: chia hệ thống thế nào và khi nào tách"
summary: "Ba cách tổ chức một hệ thống backend khác nhau ở đâu, ranh giới module và quyền sở hữu dữ liệu, chi phí thật của microservices, dấu hiệu nên tách service và cách tách dần bằng strangler fig."
topic: system-design
subtopic: "Nền tảng"
level: basic
readTimeMin: 31
tags: [monolith, modular-monolith, microservices, bounded-context, strangler-fig, archunit]
updatedAt: 2026-11-28
relatedQuestions: [q-system-design-45, q-system-design-46]
relatedArticles: [system-design-fundamentals, system-design-communication, system-design-api-gateway]
---

"Chúng ta nên làm microservices" là một trong những câu nói đắt giá nhất trong ngành phần mềm, khi nó được nói quá sớm. Đội 6 người chia hệ thống thành 15 service sẽ dành phần lớn thời gian cho mạng, deploy và dữ liệu không nhất quán thay vì làm tính năng. Ngược lại, một monolith không có ranh giới bên trong sẽ thành "cục bùn lớn" mà không ai dám sửa. Bài này giải thích ba cách tổ chức hệ thống, cái giá thật của từng cách, và cách chọn, vì đây là câu hỏi mở đầu của gần như mọi buổi phỏng vấn system design.

## 1. Tổng quan: monolith và microservices là gì và tại sao phải chọn

Mục này trả lời: ba cách tổ chức một hệ thống backend khác nhau ở đâu, mỗi cách giải quyết vấn đề gì, và vì sao lựa chọn này khó đảo ngược.

### 1.1 Vấn đề cần giải quyết

**ShopNow** bắt đầu là một ứng dụng Spring Boot duy nhất do 4 người viết: sản phẩm, giỏ hàng, đơn hàng, thanh toán, khuyến mãi đều nằm chung một codebase, một database. Ba năm sau, đội có 40 người và gặp hai loại vấn đề ngược chiều nhau:

- **Trong codebase cũ**: class `OrderService` gọi thẳng repository của khuyến mãi, khuyến mãi đọc bảng `orders`, báo cáo `JOIN` 12 bảng của 5 nhóm khác nhau. Sửa cách tính khuyến mãi làm hỏng báo cáo doanh thu. Mỗi lần deploy là cả ứng dụng khởi động lại, mất 6 phút, và 5 nhóm phải xếp hàng chờ nhau.
- **Ở nhóm "thử nghiệm microservices"**: nhóm khuyến mãi tách thành 7 service nhỏ (quy tắc, mã giảm giá, chiến dịch, lịch sử...). Mỗi lần tính giá giỏ hàng gọi qua 5 service. Một service chậm làm cả trang giỏ hàng chậm; debug một lỗi phải đọc log của 7 nơi; thêm một trường vào mã giảm giá phải sửa và deploy 3 service theo đúng thứ tự.

Vấn đề thật không phải "monolith xấu, microservices tốt" mà là **ranh giới**: phần nào của hệ thống được phép biết gì về phần nào, và ai sở hữu dữ liệu nào.

### 1.2 Ba cách tổ chức là gì

- **Monolith** là hệ thống được **build và deploy thành một đơn vị** (một file jar, một tiến trình), thường dùng chung một database. Các phần gọi nhau bằng lời gọi method trong cùng tiến trình.
- **Modular monolith** vẫn là một đơn vị deploy, nhưng bên trong chia thành các **module có ranh giới rõ**: mỗi module có API công khai, giấu chi tiết bên trong, sở hữu dữ liệu của riêng nó, và các ranh giới được **kiểm tra tự động**.
- **Microservices** chia hệ thống thành nhiều **service deploy độc lập**, mỗi service là một tiến trình riêng, sở hữu database riêng, và nói chuyện với nhau **qua mạng** (HTTP, gRPC, message).

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới cách tổ chức một công ty:

- Monolith không ranh giới giống một văn phòng mở không có phòng ban: ai cũng lấy tài liệu trên bàn của nhau, nhanh lúc đầu, hỗn loạn khi có 40 người.
- Modular monolith giống một toà nhà có các phòng ban: mỗi phòng có cửa, có quầy tiếp nhận, giữ tủ hồ sơ riêng; muốn gì thì hỏi qua quầy. Vẫn chung một toà nhà, chung thang máy, đi lại nhanh.
- Microservices giống các công ty con ở các toà nhà khác nhau: tự chủ hoàn toàn, nhưng mọi trao đổi phải qua điện thoại, email, hợp đồng, và có lúc điện thoại không ai bắt máy.

Phép so sánh đúng ở chỗ "ranh giới quan trọng hơn khoảng cách". Nó thiếu một điểm: chuyển một phòng ban sang toà nhà khác (tách service) dễ hơn nhiều khi phòng đó vốn đã có cửa và quầy tiếp nhận (module rõ ràng). Đó là lý do modular monolith thường là bước đi trước microservices.

**Vị trí trong hệ thống.**

```text
 Monolith                    Modular monolith               Microservices
 ┌─────────────────┐         ┌──────────────────────┐       ┌────────┐  ┌────────┐
 │ order ↔ promo   │         │ [order]──API──[promo]│       │ order  │─▶│ promo  │
 │   ↕   ↘ ↙   ↕   │         │    │            │    │       │  svc   │  │  svc   │
 │ product  payment│         │ [product]   [payment]│       └───┬────┘  └───┬────┘
 └────────┬────────┘         └──────────┬───────────┘           │ HTTP/MQ   │
          ▼                             ▼                    ┌──▼───┐    ┌──▼───┐
   1 database, ai cũng         1 database, mỗi module         │ DB A │    │ DB B │
   đọc ghi mọi bảng            sở hữu bảng của mình           └──────┘    └──────┘
```

### 1.3 Dùng để làm gì

Mỗi cách hợp với một giai đoạn và một kiểu tổ chức:

- **Monolith đơn giản:** sản phẩm mới, đội nhỏ (dưới khoảng 10 người), chưa biết rõ nghiệp vụ sẽ đi về đâu.
- **Modular monolith:** đội vài chục người, nghiệp vụ đã rõ các vùng (sản phẩm, đơn hàng, thanh toán), muốn ranh giới chặt mà chưa muốn trả giá vận hành của hệ phân tán.
- **Microservices:** nhiều đội cần deploy độc lập mỗi ngày; một phần hệ thống có nhu cầu mở rộng hoặc công nghệ khác hẳn (dịch vụ tìm kiếm, xử lý ảnh); yêu cầu cô lập lỗi (thanh toán không được chết theo gợi ý sản phẩm).

Shopify được biết tới với việc giữ monolith Ruby on Rails rất lớn và chia nó thành module (họ gọi là "modular monolith") thay vì tách hàng loạt service; Amazon và Netflix là ví dụ quen thuộc của microservices ở quy mô hàng nghìn kỹ sư.

### 1.4 Vì sao chọn cách này (và khi nào không)

| Tiêu chí | Monolith | Modular monolith | Microservices |
|---|---|---|---|
| Deploy | Một lần cho tất cả | Một lần cho tất cả | Từng service độc lập |
| Gọi giữa các phần | Method, nhanh, không lỗi mạng | Method qua API module | Mạng: chậm hơn, có thể lỗi, timeout |
| Transaction | Một transaction cho mọi thứ | Một transaction, nhưng nên giữ trong module | Không có transaction chung; cần saga, outbox |
| Ranh giới | Không có, dễ rối | Có, kiểm tra tự động | Có, do mạng ép buộc |
| Vận hành | Đơn giản | Đơn giản | Phức tạp: nhiều pipeline, monitoring, tracing |
| Mở rộng | Cả khối | Cả khối | Từng phần theo nhu cầu |
| Hợp khi | Đội nhỏ, sản phẩm mới | Đội vừa, nghiệp vụ rõ | Nhiều đội, cần tự chủ và cô lập |

**Khi nào không nên dùng microservices:**

- **Đội nhỏ hoặc nghiệp vụ còn thay đổi liên tục.** Ranh giới chọn sai giữa hai service rất đắt để sửa (phải chuyển dữ liệu, đổi API, phối hợp deploy), trong khi ranh giới sai giữa hai module chỉ là refactor.
- **Lý do duy nhất là "để scale".** Một monolith chạy nhiều instance sau load balancer đã scale ngang được (bài [Scale dọc, scale ngang](system-design-scaling-basics)). Microservices chỉ cần khi các phần cần scale **khác nhau** hoặc cần cô lập.

**Khi nào không nên giữ monolith không ranh giới:** khi hơn hai nhóm sửa chung một codebase và các thay đổi bắt đầu làm hỏng phần của nhau. Lúc đó, ít nhất cần chuyển sang modular monolith.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [System design nhập môn](system-design-fundamentals) (một request đi qua những gì, độ trễ, availability).

- **Mục 2**: thuật ngữ (bounded context, quyền sở hữu dữ liệu, coupling) và mô hình tư duy "ranh giới trước, khoảng cách sau".
- **Mục 3**: lời gọi trong tiến trình và qua mạng khác nhau thế nào, chi phí thật của microservices, cách tìm ranh giới, vì sao chia sẻ database là sai.
- **Mục 4**: chia ShopNow thành module, kiểm tra ranh giới bằng ArchUnit, module giao tiếp bằng API và sự kiện, tách module khuyến mãi thành service bằng strangler fig.
- **Mục 5–6**: các bẫy hay gặp và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được vì sao "bắt đầu bằng modular monolith" thường là lựa chọn tốt, nhận ra dấu hiệu thật sự cần tách service, và biết tách thế nào mà không dừng hệ thống.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy để đánh giá một cách chia hệ thống.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Module** | Một phần của codebase có API công khai và phần nội bộ được giấu | Module `order`, `promotion` |
| **Bounded context** | Vùng nghiệp vụ mà trong đó mỗi khái niệm có một nghĩa thống nhất (khái niệm của DDD) | "Sản phẩm" trong catalog khác "sản phẩm" trong kho |
| **Coupling** (độ liên kết) | Mức mà thay đổi ở phần này buộc phần khác phải đổi theo | Đổi bảng `orders` làm hỏng báo cáo |
| **Cohesion** (độ gắn kết) | Mức mà những thứ trong một module thực sự thuộc về nhau | Mọi quy tắc khuyến mãi nằm chung một chỗ |
| **Data ownership** | Mỗi bảng chỉ có đúng một module/service được ghi và định nghĩa schema | Chỉ `order` được ghi bảng `orders` |
| **Distributed monolith** | Nhiều service nhưng phụ thuộc chặt đến mức phải deploy cùng nhau | Đổi một API phải deploy 5 service một lúc |
| **Strangler fig** | Cách tách dần: chuyển từng phần chức năng sang hệ thống mới, phần cũ teo dần | Gateway chuyển `/promotions/**` sang service mới |
| **Conway's law** | Kiến trúc hệ thống có xu hướng phản ánh cấu trúc giao tiếp của tổ chức | 3 đội thường tạo ra 3 khối |

**Mô hình tư duy: ranh giới trước, khoảng cách sau.**

```text
 Câu hỏi 1: Ranh giới ở đâu?      (logic: module nào sở hữu dữ liệu và quy tắc nào)
 Câu hỏi 2: Khoảng cách bao xa?   (vật lý: chung tiến trình hay qua mạng)

                  Khoảng cách gần            Khoảng cách xa
 Ranh giới mờ     Monolith "cục bùn"          Distributed monolith  ← tệ nhất
 Ranh giới rõ     Modular monolith            Microservices
```

Tách service khi ranh giới còn mờ cho ra góc trên bên phải: **distributed monolith**, có mọi chi phí của hệ phân tán mà không có lợi ích nào. Luôn làm rõ ranh giới trước, rồi mới quyết định khoảng cách.

## 3. Cơ chế hoạt động

Mục này đi qua bốn cơ chế: lời gọi trong tiến trình khác lời gọi qua mạng thế nào, chi phí thật của microservices, cách tìm ranh giới tốt, và vì sao dùng chung database phá vỡ mọi ranh giới.

### 3.1 Lời gọi trong tiến trình và lời gọi qua mạng

Trong monolith, `pricingService.calculate(cart)` là một lời gọi method: tốn vài nano giây, không bao giờ "timeout", và nằm trong cùng transaction. Khi khuyến mãi tách thành service riêng, cùng thao tác đó đi qua nhiều bước. Sơ đồ dưới đây theo việc tính giá giỏ hàng của ShopNow sau khi tách.

```flow
title: Tính giá giỏ hàng khi khuyến mãi đã là service riêng
actors: CartService, Mạng + load balancer, PromotionService, Promotion DB
CartService -> CartService: serialize giỏ hàng thành JSON | Trong monolith bước này không tồn tại.
CartService -> Mạng + load balancer: HTTP POST /prices (timeout 300 ms) | Phải chọn timeout, retry, xử lý lỗi kết nối.
Mạng + load balancer -> PromotionService: chọn một instance còn sống | Thêm vài trăm micro giây tới vài mili giây.
PromotionService -> PromotionService: deserialize, kiểm tra xác thực service-to-service
PromotionService -> Promotion DB: đọc quy tắc khuyến mãi | DB riêng: không JOIN được với bảng giỏ hàng.
Promotion DB --> PromotionService: 12 quy tắc
PromotionService --> CartService: 200 OK {discountVnd: 50000} | Hoặc 503, hoặc timeout, hoặc kết nối bị đóng giữa chừng.
note: Nếu PromotionService chậm: CartService giữ thread chờ; cần circuit breaker, fallback
CartService -> CartService: lưu giỏ hàng (transaction riêng) | Không còn một transaction chung cho cả hai bước.
```

Sơ đồ cho thấy một dòng code trong monolith thành ít nhất năm mối lo: serialize, mạng, timeout, xác thực giữa service, và mất transaction chung. Mỗi mối lo không khó, nhưng chúng **cộng dồn** với mỗi lời gọi:

1. **Độ trễ cộng dồn.** Một lời gọi trong cùng datacenter tốn khoảng 0,5–1 ms (số liệu minh hoạ, xem bảng độ trễ trong bài nhập môn). Một request đi qua 5 service nối tiếp là 5 lần như vậy, chưa kể thời gian xử lý.
2. **Availability nhân với nhau.** Nếu mỗi service đạt 99,9%, một request cần cả 5 service cùng sống chỉ đạt khoảng 0,999⁵ ≈ 99,5%, tức thời gian lỗi tăng gấp 5.
3. **Lỗi từng phần.** Monolith thường "sống hết" hoặc "chết hết". Microservices có trạng thái thứ ba: một số phần sống, một số chết, một số chậm. Code phải xử lý cả ba.

**Hệ quả thực tế:** mỗi ranh giới mạng là một chi phí phải trả mãi mãi; chỉ đặt ranh giới mạng ở nơi lợi ích (deploy độc lập, scale riêng, cô lập lỗi) lớn hơn chi phí đó.

### 3.2 Chi phí thật của microservices

Ngoài lời gọi mạng, microservices đòi hỏi những thứ mà monolith có sẵn hoặc không cần:

| Năng lực | Monolith | Microservices |
|---|---|---|
| Transaction qua nhiều phần | Có sẵn | Saga, outbox, xử lý trùng lặp |
| Truy vấn qua nhiều phần | `JOIN` | Gọi nhiều API, sao chép dữ liệu, hoặc kho đọc riêng |
| Debug một request | Một log, một stack trace | Distributed tracing, correlation ID |
| Thay đổi API nội bộ | IDE refactor, compiler kiểm tra | Versioning, tương thích ngược, phối hợp deploy |
| Hạ tầng | Một pipeline, một bộ cấu hình | N pipeline, service discovery, gateway, mesh |
| Test tích hợp | Khởi động một ứng dụng | Môi trường nhiều service, contract test |

Các chi phí này tỉ lệ với **số ranh giới**, không phải số dòng code. 7 service khuyến mãi của ShopNow không có nhiều code hơn module khuyến mãi cũ, nhưng có 7 pipeline, 7 bộ dashboard, và hàng chục lời gọi mạng giữa chúng.

Đổi lại, microservices cho ba lợi ích mà monolith khó có:

1. **Deploy độc lập:** đội thanh toán deploy 10 lần mỗi ngày không cần hỏi ai. Đây thường là lý do chính đáng nhất.
2. **Scale và chọn công nghệ riêng:** dịch vụ xử lý ảnh cần nhiều CPU, dùng thư viện riêng; tìm kiếm dùng Elasticsearch; chúng không kéo theo cả hệ thống.
3. **Cô lập lỗi:** service gợi ý sản phẩm hết bộ nhớ không làm sập thanh toán (nếu các lời gọi có timeout và fallback).

**Hệ quả thực tế:** câu hỏi đúng không phải "có nên dùng microservices không" mà là "ranh giới cụ thể này có xứng đáng với chi phí của một ranh giới mạng không".

### 3.3 Tìm ranh giới tốt

Ranh giới tốt có **gắn kết cao bên trong, liên kết thấp bên ngoài**. Các bước thực tế để tìm ranh giới cho ShopNow:

1. **Liệt kê các khả năng nghiệp vụ** (business capability): quản lý catalog, giỏ hàng, đặt hàng, thanh toán, khuyến mãi, giao vận, đánh giá.
2. **Tìm chỗ thuật ngữ đổi nghĩa.** "Sản phẩm" trong catalog có mô tả, ảnh, thuộc tính; trong kho chỉ có SKU và số lượng; trong đơn hàng là bản chụp giá tại lúc mua. Ba nghĩa khác nhau là dấu hiệu của ba bounded context.
3. **Xem dữ liệu thay đổi cùng nhau thế nào.** Những dữ liệu luôn đổi trong cùng một transaction (đơn hàng và các dòng của nó) phải nằm cùng module. Dữ liệu chỉ cần nhất quán "sau vài giây" (điểm thưởng sau khi đặt hàng) có thể tách.
4. **Xem ai sửa gì.** Theo Conway's law, ranh giới nên khớp với đội: một module do một đội sở hữu.
5. **Kiểm tra bằng các lời gọi.** Vẽ ai gọi ai; nếu hai module gọi qua lại hàng chục lần cho mỗi thao tác, chúng có thể là một.

Dấu hiệu ranh giới **sai**:

- Hai module luôn phải sửa cùng nhau cho mỗi tính năng.
- Một thao tác nghiệp vụ cần transaction trải qua hai module.
- Một module chỉ là "lớp dữ liệu" (ví dụ `customer-data-service` mà mọi service khác đọc ghi qua): đó là database được bọc HTTP, không phải ranh giới nghiệp vụ.

**Hệ quả thực tế:** tìm ranh giới là công việc nghiệp vụ, không phải kỹ thuật; làm nó khi hệ thống còn là monolith (refactor rẻ), và chỉ tách service theo ranh giới đã chứng minh ổn định.

### 3.4 Vì sao dùng chung database phá ranh giới

Một cách "tách service" phổ biến là chia code thành nhiều service nhưng giữ **một database chung**: service đơn hàng và service khuyến mãi cùng đọc ghi bảng của nhau. Nó có vẻ an toàn, nhưng phá vỡ đúng thứ mà ranh giới cần bảo vệ:

1. **Schema là API ngầm.** Bảng `promotions` bị service đơn hàng đọc trực tiếp; đội khuyến mãi đổi tên một cột là đơn hàng hỏng, mà không có API nào được "versioning".
2. **Không deploy độc lập được.** Mọi thay đổi schema phải phối hợp giữa các đội, đúng như monolith, cộng thêm chi phí mạng.
3. **Tranh chấp tài nguyên.** Báo cáo nặng của một service chiếm hết connection hoặc khoá bảng của service khác; cô lập lỗi không còn.
4. **Không ai chịu trách nhiệm dữ liệu.** Khi dữ liệu sai, không biết service nào ghi.

Quy tắc **data ownership**: mỗi bảng có đúng một chủ. Module/service khác muốn dữ liệu phải hỏi qua API, hoặc giữ một **bản sao** được cập nhật qua sự kiện. Trong modular monolith, các module vẫn có thể ở chung một database vật lý, nhưng mỗi module có schema (hoặc tiền tố bảng) riêng và **không truy vấn bảng của module khác**.

**Hệ quả thực tế:** ranh giới dữ liệu quan trọng hơn ranh giới code. Một modular monolith giữ đúng quy tắc sở hữu dữ liệu tách thành service dễ dàng; một hệ microservices chia sẻ database thì không bao giờ thật sự độc lập.

## 4. Sử dụng trong thực tế

Mục này đưa ShopNow từ "cục bùn lớn" sang modular monolith, giữ ranh giới bằng test tự động, rồi tách module khuyến mãi thành service khi có lý do. Code dùng Java 21, Spring Boot 3.x và ArchUnit 1.x.

### 4.1 Cấu trúc package theo module

Bối cảnh: code cũ chia theo **tầng kỹ thuật** (`controller`, `service`, `repository`), nên mọi thứ của mọi nghiệp vụ trộn lẫn trong ba thư mục khổng lồ. Ta chia lại theo **module nghiệp vụ**, mỗi module có phần công khai và phần nội bộ.

```text
com.shopnow
├── catalog/                     module catalog
│   ├── CatalogApi.java          ← API công khai (interface + DTO)
│   ├── ProductSummary.java      ← DTO công khai (record)
│   └── internal/                ← chỉ module catalog được dùng
│       ├── ProductEntity.java
│       ├── ProductRepository.java
│       └── CatalogService.java  (implements CatalogApi)
├── order/
│   ├── OrderApi.java
│   ├── OrderPlaced.java         ← sự kiện công khai
│   └── internal/ ...
├── promotion/
│   ├── PromotionApi.java
│   └── internal/ ...
└── ShopNowApplication.java
```

Quy ước đơn giản: **mọi thứ trong `internal` chỉ module đó được dùng**; module khác chỉ được dùng các type ở gốc package của module (interface API, record DTO, sự kiện).

API công khai của module khuyến mãi:

```java
package com.shopnow.promotion;

import java.util.List;

public interface PromotionApi {
    PriceQuote quote(QuoteRequest request);       // chỉ phương thức nghiệp vụ, không lộ entity

    record QuoteRequest(long customerId, List<Line> lines, String voucherCode) {
        public record Line(String sku, int quantity, long unitPriceVnd) {}
    }

    record PriceQuote(long subtotalVnd, long discountVnd, List<String> appliedRules) {}
}
```

Module đơn hàng dùng API này, không biết gì về bảng hay entity của khuyến mãi:

```java
package com.shopnow.order.internal;

import com.shopnow.promotion.PromotionApi;
import org.springframework.stereotype.Service;

@Service
class OrderPricing {
    private final PromotionApi promotions;        // tiêm interface, không tiêm PromotionService

    OrderPricing(PromotionApi promotions) { this.promotions = promotions; }

    long totalAfterDiscount(Cart cart) {
        var quote = promotions.quote(toQuoteRequest(cart));
        return quote.subtotalVnd() - quote.discountVnd();
    }
}
```

Hai quyết định quan trọng:

- **DTO là record bất biến**, không phải entity JPA. Module khuyến mãi đổi entity bao nhiêu cũng được, miễn giữ hợp đồng của `PriceQuote`.
- **Lời gọi có dạng giống một API qua mạng** (một request, một response, không truyền object có trạng thái). Khi tách service sau này, chỉ cần thay cài đặt của `PromotionApi` bằng một HTTP client.

### 4.2 Giữ ranh giới bằng test tự động

Bối cảnh: quy ước "không dùng `internal` của module khác" sẽ bị phá trong tuần đầu tiên nếu chỉ ghi trong tài liệu. Ta biến nó thành test chạy trong CI bằng ArchUnit.

```java
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "com.shopnow", importOptions = ImportOption.DoNotIncludeTests.class)
class ModuleBoundaryTest {

    @ArchTest
    static final ArchRule order_does_not_touch_promotion_internals =
            noClasses().that().resideInAPackage("com.shopnow.order..")
                    .should().dependOnClassesThat().resideInAPackage("com.shopnow.promotion.internal..");

    @ArchTest
    static final ArchRule promotion_does_not_touch_order_internals =
            noClasses().that().resideInAPackage("com.shopnow.promotion..")
                    .should().dependOnClassesThat().resideInAPackage("com.shopnow.order.internal..");
}
```

Viết từng cặp module như trên nhanh chóng trở nên dài. Một quy tắc tổng quát hơn: "class trong `X.internal` chỉ được dùng bởi class trong `X`". ArchUnit cho phép viết điều kiện tuỳ ý (`ArchCondition`), hoặc dùng sẵn kiểm tra theo "slice":

```java
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

@ArchTest
static final ArchRule modules_have_no_cycles =
        slices().matching("com.shopnow.(*)..").should().beFreeOfCycles();   // không module nào phụ thuộc vòng
```

Quy tắc "không phụ thuộc vòng" bắt một dấu hiệu ranh giới sai rất phổ biến: `order` gọi `promotion`, `promotion` lại gọi ngược `order`. Hai module phụ thuộc vòng không thể tách thành hai service deploy độc lập.

Spring Modulith (dự án của Spring) cung cấp sẵn kiểm tra tương tự (`ApplicationModules.of(ShopNowApplication.class).verify()`) theo cùng quy ước package, kèm sự kiện giữa module và tài liệu tự sinh; hợp với dự án muốn đi theo một chuẩn có sẵn.

**Cách kiểm chứng:** cố ý thêm một dòng `import com.shopnow.promotion.internal.PromotionRuleEntity;` vào module đơn hàng, chạy `mvn test`, khẳng định test thất bại với thông báo chỉ rõ class vi phạm.

### 4.3 Dữ liệu: mỗi module một schema

Bối cảnh: cả ứng dụng dùng chung database PostgreSQL. Ta không tách database ngay, nhưng làm rõ quyền sở hữu bằng schema riêng cho mỗi module.

```sql
CREATE SCHEMA catalog;
CREATE SCHEMA ordering;
CREATE SCHEMA promotion;

-- Mỗi module dùng một user database riêng, chỉ có quyền trên schema của mình
CREATE ROLE promotion_app LOGIN PASSWORD '...';
GRANT USAGE ON SCHEMA promotion TO promotion_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA promotion TO promotion_app;
```

Trong một modular monolith, cả ứng dụng thường dùng chung một `DataSource`, nên phân quyền theo user database chỉ áp dụng khi tách ra hoặc khi mỗi module có `DataSource` riêng. Mức tối thiểu là quy ước "entity của module X chỉ ánh xạ bảng trong schema X" kèm test ArchUnit kiểm tra repository của module X chỉ nằm trong `X.internal`.

Báo cáo doanh thu từng `JOIN` 12 bảng của 5 module là phần khó nhất. Có hai cách:

1. **Mỗi module cung cấp dữ liệu qua API**, báo cáo tự ghép: đúng ranh giới nhưng chậm với dữ liệu lớn.
2. **Một kho đọc riêng cho báo cáo** (read model): các module phát sự kiện, một module báo cáo nghe và ghi vào bảng riêng đã được làm phẳng. Đây là cách bền vững, và cũng là cách sẽ dùng khi đã tách service.

### 4.4 Module giao tiếp bằng sự kiện cho việc không cần đồng bộ

Bối cảnh: sau khi đặt hàng, module khuyến mãi cần ghi nhận "voucher đã dùng", module thành viên cần cộng điểm. Nếu module đơn hàng gọi trực tiếp cả hai, nó phụ thuộc vào mọi module "quan tâm tới đơn hàng".

Ta để module đơn hàng phát sự kiện công khai, các module khác tự nghe:

```java
package com.shopnow.order;

public record OrderPlaced(long orderId, long customerId, long totalVnd, String voucherCode) {}
```

```java
package com.shopnow.promotion.internal;

import com.shopnow.order.OrderPlaced;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
class VoucherUsageListener {
    private final VoucherRepository vouchers;

    VoucherUsageListener(VoucherRepository vouchers) { this.vouchers = vouchers; }

    @TransactionalEventListener                                // chỉ khi đơn đã commit
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void on(OrderPlaced e) {
        if (e.voucherCode() != null) vouchers.markUsed(e.voucherCode(), e.orderId());
    }
}
```

Hướng phụ thuộc giờ là `promotion → order` (khuyến mãi biết sự kiện của đơn hàng), còn đơn hàng không biết gì về khuyến mãi ở chiều này. Khi tách khuyến mãi thành service, sự kiện `OrderPlaced` trong bộ nhớ được thay bằng message Kafka phát qua outbox; listener gần như không đổi. Bài sự kiện trong Spring (chủ đề Spring) giải thích chi tiết `@TransactionalEventListener`.

**Quy tắc chọn:** module cần **kết quả** ngay (giá sau khuyến mãi) thì gọi API đồng bộ; module chỉ cần **biết** việc đã xảy ra (đơn đã đặt) thì nghe sự kiện.

### 4.5 Tách module khuyến mãi thành service bằng strangler fig

Bối cảnh: một năm sau, nhóm khuyến mãi cần deploy nhiều lần mỗi ngày trong mùa sale, và các chiến dịch lớn làm CPU tính giá tăng gấp 10 trong vài giờ. Đây là lý do chính đáng để tách: deploy độc lập và scale riêng. Vì module đã có ranh giới rõ, việc tách diễn ra từng bước, không có "ngày tách lớn".

```text
Bước 1  Service promotion mới chạy song song, đọc từ bản sao dữ liệu promotion
Bước 2  Gateway/monolith chuyển một phần nhỏ lưu lượng /prices sang service mới, so sánh kết quả
Bước 3  Tăng dần lưu lượng; chuyển quyền ghi dữ liệu promotion sang service mới
Bước 4  Xoá module promotion khỏi monolith
```

Ở bước 2, cài đặt `PromotionApi` trong monolith được thay bằng client gọi service mới, có công tắc theo phần trăm:

```java
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

@Primary
@Component
class RoutingPromotionApi implements PromotionApi {
    private final PromotionApi local;              // module cũ trong monolith
    private final PromotionApi remote;             // HTTP client tới service mới
    private final PromotionRolloutConfig rollout;  // phần trăm lưu lượng, đổi lúc chạy

    RoutingPromotionApi(LocalPromotionService local, RemotePromotionClient remote, PromotionRolloutConfig rollout) {
        this.local = local;
        this.remote = remote;
        this.rollout = rollout;
    }

    @Override
    public PriceQuote quote(QuoteRequest request) {
        if (ThreadLocalRandom.current().nextInt(100) < rollout.remotePercent()) {
            try {
                return remote.quote(request);
            } catch (RuntimeException e) {
                return local.quote(request);       // giai đoạn chuyển đổi: lỗi thì quay về bản cũ
            }
        }
        return local.quote(request);
    }
}
```

Các quyết định:

- **Chuyển theo phần trăm** (1%, 10%, 50%, 100%) để lỗi của service mới chỉ ảnh hưởng một phần nhỏ khách, và đo được độ trễ, tỉ lệ lỗi trước khi tăng.
- **Quay về bản cũ khi lỗi** chỉ trong giai đoạn chuyển đổi, khi cả hai bản đọc cùng dữ liệu. Sau khi chuyển quyền ghi sang service mới, bản cũ không còn đúng và phải xoá.
- **So sánh kết quả** (shadow): ở mức thận trọng hơn, gọi cả hai, trả kết quả bản cũ, log lại khi hai kết quả khác nhau; tăng lưu lượng khi tỉ lệ khác biệt bằng 0.

Nếu có API gateway phía trước (bài API gateway trong chủ đề này), việc chuyển lưu lượng cho các API công khai (`/promotions/**`) có thể làm ở gateway thay vì trong code. "Strangler fig" là tên một loài cây mọc bao quanh cây chủ rồi dần thay thế nó: hệ thống mới lớn dần quanh hệ thống cũ cho tới khi phần cũ có thể bỏ đi.

**Cách kiểm chứng:** dashboard so sánh p99 và tỉ lệ lỗi của hai nhánh theo phần trăm lưu lượng; log số lần kết quả hai bên khác nhau khi chạy shadow.

### 4.6 Dấu hiệu để quyết định tách tiếp hay dừng lại

Bối cảnh: sau khi tách khuyến mãi, một kỹ sư đề xuất tách tiếp "toàn bộ hệ thống thành 20 service". Đội dùng một bảng câu hỏi để quyết định cho từng module:

| Câu hỏi | Nếu "có" |
|---|---|
| Module có đội riêng, cần deploy nhiều hơn phần còn lại rõ rệt? | Ứng viên tách |
| Module cần scale khác hẳn (CPU, bộ nhớ, lưu lượng theo mùa)? | Ứng viên tách |
| Lỗi của module phải không ảnh hưởng tới luồng quan trọng (thanh toán)? | Ứng viên tách |
| Module cần công nghệ khác (ngôn ngữ, kho dữ liệu)? | Ứng viên tách |
| Module thường phải sửa cùng module khác cho mỗi tính năng? | **Chưa tách**: ranh giới chưa ổn |
| Thao tác chính cần transaction chung với module khác? | **Chưa tách**: sẽ cần saga |
| Đội chưa có tracing, metric theo service, pipeline tự động? | **Chưa tách**: làm nền tảng trước |

Với ShopNow, giỏ hàng và đơn hàng thường phải sửa cùng nhau và chia sẻ transaction lúc chốt đơn, nên giữ chung. Dịch vụ xử lý ảnh sản phẩm (CPU nặng, thư viện riêng, lỗi không được ảnh hưởng mua hàng) là ứng viên tách tiếp theo.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều bắt đầu bằng một quyết định có vẻ hợp lý và chỉ lộ hậu quả sau vài tháng.

### 5.1 Distributed monolith

- **Triệu chứng:** đổi một tính năng phải sửa và deploy nhiều service cùng lúc theo đúng thứ tự; một service chết kéo theo gần như mọi thứ.
- **Nguyên nhân:** tách service trước khi ranh giới ổn định; service gọi đồng bộ qua lại thành chuỗi dài; dùng chung thư viện chứa model nghiệp vụ.
- **Cách phát hiện:** thống kê pull request chạm nhiều repository cùng lúc; đồ thị phụ thuộc từ tracing có vòng hoặc chuỗi dài.
- **Cách sửa:** gộp lại các service luôn đổi cùng nhau; chuyển lời gọi đồng bộ không cần kết quả sang sự kiện; chỉ chia sẻ hợp đồng (API, schema sự kiện), không chia sẻ model.

### 5.2 Dùng chung database giữa các service

- **Triệu chứng:** một thay đổi schema làm hỏng service khác; báo cáo của service này làm chậm service kia; không ai biết dữ liệu sai do ai ghi.
- **Nguyên nhân:** tách code nhưng không tách quyền sở hữu dữ liệu (mục 3.4).
- **Cách phát hiện:** kiểm tra log truy vấn hoặc quyền của user database: nhiều service đọc ghi cùng một bảng.
- **Cách sửa:** mỗi bảng một chủ; service khác dùng API hoặc bản sao qua sự kiện; tách user database và quyền theo schema.

### 5.3 Chia quá nhỏ

- **Triệu chứng:** mỗi thao tác của người dùng đi qua 5–10 service; độ trễ p99 cao; chi phí hạ tầng và thời gian vận hành vượt xa thời gian làm tính năng.
- **Nguyên nhân:** chia theo thực thể (mỗi bảng một service) hoặc theo tầng kỹ thuật thay vì theo khả năng nghiệp vụ.
- **Cách phát hiện:** tracing cho thấy fan-out lớn cho các thao tác đơn giản; số service vượt xa số đội.
- **Cách sửa:** gộp các service nhỏ thuộc cùng một bounded context; quy tắc thô "mỗi đội sở hữu một vài service", không phải ngược lại.

### 5.4 Modular monolith chỉ trên giấy

- **Triệu chứng:** có thư mục theo module nhưng module này vẫn gọi repository của module kia; ranh giới mờ dần sau vài tháng.
- **Nguyên nhân:** quy ước không được kiểm tra tự động; DTO công khai là entity JPA.
- **Cách phát hiện:** chạy ArchUnit hoặc công cụ phân tích phụ thuộc; đếm số import vào gói `internal` của module khác.
- **Cách sửa:** test ranh giới trong CI (mục 4.2), DTO là record, mỗi module một schema dữ liệu.

:::pitfall Tách service vì "để scale"
Một monolith stateless chạy 10 instance sau load balancer scale ngang tốt như 10 service. Tách service chỉ giúp scale khi các phần cần tài nguyên **khác nhau**. Trước khi tách vì lý do hiệu năng, đo xem nút cổ chai thật nằm ở đâu: rất thường là database, và tách service không làm database nhanh hơn.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại cách chọn và cách đi giữa ba kiểu tổ chức hệ thống.

**So sánh theo nhu cầu:**

| Nhu cầu | Monolith | Modular monolith | Microservices |
|---|---|---|---|
| Tốc độ làm tính năng giai đoạn đầu | Tốt nhất | Tốt | Chậm (nhiều hạ tầng) |
| Nhiều đội cùng làm | Kém | Khá (cần kỷ luật) | Tốt |
| Deploy độc lập | Không | Không | Có |
| Nhất quán dữ liệu | Transaction | Transaction | Nhất quán sau (eventual), saga |
| Cô lập lỗi | Kém | Kém (cùng tiến trình) | Tốt nếu có timeout, fallback |
| Chi phí vận hành | Thấp | Thấp | Cao |

**Lộ trình thường gặp:**

```text
 Monolith ──(đội lớn dần, code rối)──▶ Modular monolith ──(module cần deploy/scale/cô lập riêng)──▶ Tách từng service
     ▲                                                                                            │
     └────────────── gộp lại khi service chia quá nhỏ (vẫn là lựa chọn hợp lệ) ◀─────────────────┘
```

**Cây quyết định nhanh:**

```text
Bắt đầu hệ thống mới?
├─ Đội nhỏ, nghiệp vụ chưa rõ             → monolith, chia package theo nghiệp vụ ngay từ đầu
└─ Đội vừa/lớn hoặc nghiệp vụ đã rõ        → modular monolith + test ranh giới + schema theo module
Có một module cần...
├─ deploy độc lập thường xuyên, scale khác, cô lập lỗi, công nghệ khác?
│   ├─ Ranh giới ổn định, không chung transaction → tách bằng strangler fig
│   └─ Chưa                                        → làm rõ ranh giới trong monolith trước
└─ không cần gì ở trên                     → giữ trong monolith
```

## 7. Góc phỏng vấn

Câu hỏi này thường mở đầu bài system design hoặc xuất hiện khi bạn đề xuất kiến trúc. Người phỏng vấn muốn thấy bạn cân nhắc chi phí, không mặc định microservices.

:::interview "Bạn chọn monolith hay microservices cho hệ thống này? Vì sao?"
**Cấu trúc câu trả lời:**

1. Hỏi lại bối cảnh: quy mô đội, tốc độ thay đổi nghiệp vụ, yêu cầu deploy độc lập, cô lập lỗi.
2. Với đội nhỏ hoặc sản phẩm mới: modular monolith; chia module theo khả năng nghiệp vụ, mỗi module sở hữu dữ liệu của mình, kiểm tra ranh giới tự động.
3. Nêu chi phí của microservices: lời gọi mạng (độ trễ, lỗi từng phần, availability nhân với nhau), mất transaction chung (saga, outbox), debug phân tán, vận hành nhiều pipeline.
4. Chỉ tách service khi có lý do cụ thể: deploy độc lập, scale khác, cô lập lỗi, công nghệ khác; tách dần bằng strangler fig.

**Điểm cộng:** nhắc "distributed monolith" là kết quả xấu nhất; quy tắc mỗi bảng một chủ; Conway's law.

**Câu trả lời bị trừ điểm:** "microservices vì nó hiện đại và scale tốt hơn".
:::

:::interview "Hai service dùng chung một database có vấn đề gì?"
**Trả lời:** schema trở thành API ngầm không có versioning, nên không deploy độc lập được; tranh chấp connection và khoá làm mất cô lập lỗi; không rõ ai chịu trách nhiệm dữ liệu. Cách sửa: mỗi bảng chỉ một service ghi và định nghĩa; service khác lấy qua API hoặc giữ bản sao cập nhật bằng sự kiện; tách user database theo schema.

**Câu trả lời bị trừ điểm:** "không sao, miễn là dùng cùng ORM".
:::

## Key takeaways

- Ranh giới quan trọng hơn khoảng cách: làm rõ module và quyền sở hữu dữ liệu trước khi nghĩ tới tách service.
- Mỗi ranh giới mạng thêm độ trễ, lỗi từng phần, mất transaction chung và chi phí vận hành mãi mãi.
- Modular monolith: module có API công khai, DTO là record, mỗi module một schema, ranh giới kiểm tra bằng ArchUnit.
- Tách service vì deploy độc lập, scale khác, cô lập lỗi hoặc công nghệ khác, không chỉ vì "để scale".
- Tách dần bằng strangler fig với chuyển lưu lượng theo phần trăm; dùng chung database là distributed monolith.
