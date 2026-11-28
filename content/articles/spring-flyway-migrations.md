---
id: art-spring-flyway-migrations
slug: spring-flyway-migrations
title: "Quản lý schema database bằng Flyway trong Spring Boot: migration, checksum và triển khai an toàn"
summary: "Flyway chạy migration có phiên bản thế nào, checksum chặn sửa file đã chạy ra sao, xử lý migration lỗi, nhiều pod cùng khởi động, và thay đổi schema không làm gãy phiên bản đang chạy."
topic: spring
subtopic: "Spring Boot"
level: basic
readTimeMin: 31
tags: [flyway, migration, schema, database, ddl-auto, deployment]
updatedAt: 2026-11-28
relatedQuestions: [q-spring-59, q-spring-60]
relatedArticles: [spring-boot-basics, spring-data-jpa-basics]
---

Code của bạn có Git để biết phiên bản nào chạy ở đâu; schema database cũng cần như vậy. Không có công cụ quản lý, mỗi môi trường dần lệch nhau: staging có cột `price_vnd`, production chưa có, máy của một bạn còn thừa một bảng thử nghiệm. Flyway giải quyết việc này bằng các script SQL đánh số, chạy tự động khi ứng dụng Spring Boot khởi động. Bài này giải thích Flyway hoạt động thế nào, vì sao nó đôi khi chặn ứng dụng khởi động, và cách thay đổi schema mà không làm gãy hệ thống đang chạy.

## 1. Tổng quan: Flyway là gì và tại sao cần

Mục này trả lời: quản lý schema bằng tay gây ra vấn đề gì, Flyway là gì và đứng ở đâu trong ứng dụng Spring Boot, và khi nào cách tiếp cận này không phù hợp.

### 1.1 Vấn đề cần giải quyết

Trước khi dùng Flyway, **ShopNow** quản lý schema theo hai cách, và cả hai đều gây sự cố:

- **`spring.jpa.hibernate.ddl-auto=update`** trên mọi môi trường. Hibernate tự thêm bảng, thêm cột theo entity. Một lần đổi tên field `price` thành `priceVnd`, Hibernate **thêm** cột mới `price_vnd` rỗng và để nguyên cột cũ; trang sản phẩm hiển thị giá 0 đồng cho mọi sản phẩm cũ. `update` không bao giờ đổi tên, không xoá, không chuyển dữ liệu.
- **Script SQL chạy tay** trước mỗi lần deploy. Một lần quên chạy script trên production, phiên bản mới khởi động, câu truy vấn đầu tiên lỗi `column "stock_qty" does not exist`, phải rollback giữa giờ cao điểm. Một lần khác, script chạy hai lần trên staging, lần thứ hai lỗi giữa chừng, không ai chắc schema đang ở trạng thái nào.

Câu hỏi mà cả đội không trả lời được: **"Database production đang ở phiên bản schema nào, và đã chạy những thay đổi nào?"**

### 1.2 Flyway là gì

**Flyway** là công cụ **migration** database: quản lý các thay đổi schema (và dữ liệu) dưới dạng các script có **số phiên bản**, nằm trong mã nguồn cùng với code. Mỗi script là một bước: `V1__create_products.sql`, `V2__add_price.sql`, `V3__add_stock.sql`.

Flyway ghi lại script nào đã chạy trong một bảng riêng của database (`flyway_schema_history`). Mỗi lần chạy, nó so danh sách script trong code với bảng đó và **chỉ chạy những script mới**, theo đúng thứ tự phiên bản. Spring Boot tích hợp sẵn: có Flyway trên classpath là migration tự chạy lúc khởi động, trước khi phần còn lại của ứng dụng dùng tới database.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới sổ nhật ký sửa chữa của một chiếc xe. Mỗi lần sửa được ghi một dòng có số thứ tự: "lần 1 thay lốp, lần 2 thay dầu". Thợ mới tiếp nhận xe chỉ cần mở sổ, thấy xe đã qua lần sửa thứ 2, và làm tiếp từ lần thứ 3 trong danh sách công việc. Không ai thay lốp hai lần, không ai bỏ sót bước nào.

Phép so sánh đúng ở chỗ "mỗi bước ghi một lần, làm tiếp từ chỗ dừng". Nó thiếu một điều quan trọng: Flyway còn ghi **dấu vân tay** (checksum) của từng bước. Nếu ai đó sửa lại nội dung "lần 2" sau khi đã làm, Flyway phát hiện sổ và thực tế không khớp, và dừng lại.

**Vị trí trong hệ thống.**

```text
 src/main/resources/db/migration/          Lúc ứng dụng khởi động
   V1__create_products.sql   ─┐
   V2__add_price.sql          ├──▶ Flyway ──▶ so với flyway_schema_history
   V3__add_stock.sql         ─┘       │       chạy V3 (mới), ghi lại
                                      ▼
                               PostgreSQL schema ở phiên bản 3
                                      │
                   sau đó mới tới ──▶ Hibernate (validate), JdbcClient, ứng dụng
```

### 1.3 Dùng để làm gì

- **Tạo và thay đổi schema có kiểm soát:** thêm bảng, thêm cột, thêm index, đổi kiểu dữ liệu.
- **Chuyển dữ liệu:** điền giá trị cho cột mới từ cột cũ, tách một cột thành hai.
- **Giữ mọi môi trường giống nhau:** máy dev, CI, staging, production chạy cùng một chuỗi script.
- **Dựng database cho test:** test tích hợp với Testcontainers chạy đúng các migration của production.
- **Ghi lại lịch sử:** biết chính xác thay đổi nào chạy lúc nào, bởi phiên bản nào.

Liquibase là công cụ cùng loại, phổ biến tương đương, cũng được Spring Boot hỗ trợ sẵn.

### 1.4 Vì sao chọn Flyway (và khi nào không)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| `ddl-auto=update` của Hibernate | Không phải viết SQL | Không đổi tên, không xoá, không chuyển dữ liệu; kết quả khó đoán; không có lịch sử | Chỉ cho thử nghiệm nhanh trên máy cá nhân |
| Script chạy tay | Toàn quyền kiểm soát | Dễ quên, dễ chạy trùng, không ai biết trạng thái | Không nên dùng |
| **Flyway** | SQL thuần dễ đọc, có thứ tự, có lịch sử và checksum, chạy tự động | Phải tự viết SQL cho từng database; bản miễn phí không có undo tự động | Mặc định cho hầu hết dự án Spring Boot |
| Liquibase | Định dạng XML/YAML độc lập database, có rollback khai báo được | Cấu hình dài hơn, khó đọc hơn SQL | Phải hỗ trợ nhiều loại database |

**Khi nào cách "migration chạy lúc ứng dụng khởi động" không phù hợp:**

- **Migration chạy rất lâu** (thêm index trên bảng 500 triệu dòng, chuyển dữ liệu hàng giờ): ứng dụng khởi động chậm, probe của Kubernetes giết pod giữa chừng. Tách các migration này ra chạy riêng (job, lệnh `flyway migrate` trong pipeline) trước khi deploy.
- **Đội DBA duyệt và chạy mọi thay đổi trên production**: vẫn dùng Flyway để quản lý script và lịch sử, nhưng tắt tự chạy (`spring.flyway.enabled=false` trên production) và để DBA chạy bằng công cụ dòng lệnh.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Spring Boot cơ bản](spring-boot-basics) (starter, cấu hình, profile). Bài [Spring Data JPA cơ bản](spring-data-jpa-basics) giúp hiểu phần `ddl-auto`, nhưng không bắt buộc.

- **Mục 2**: thuật ngữ và mô hình tư duy "chuỗi bước bất biến".
- **Mục 3**: Flyway quyết định chạy script nào ra sao, bảng lịch sử và checksum, migration lỗi ở PostgreSQL và MySQL khác nhau thế nào, nhiều pod cùng khởi động, Spring Boot đặt Flyway ở đâu trong quá trình khởi động.
- **Mục 4**: cấu hình Flyway cho ShopNow, viết migration thêm cột có dữ liệu, migration Java chuyển dữ liệu, index không khoá bảng, đưa Flyway vào database đang có sẵn, test.
- **Mục 5–6**: các bẫy hay gặp và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn biết chắc database đang ở phiên bản nào, viết được migration không làm gãy bản đang chạy, và xử lý được khi migration lỗi.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy cho chuỗi migration.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Migration** | Một bước thay đổi database, viết bằng SQL hoặc Java | `V3__add_stock.sql` |
| **Versioned migration** | Migration có phiên bản, chạy đúng một lần theo thứ tự | Tiền tố `V` |
| **Repeatable migration** | Migration không phiên bản, chạy lại mỗi khi nội dung đổi | `R__product_search_view.sql` |
| **`flyway_schema_history`** | Bảng Flyway tạo trong database để ghi migration đã chạy | Cột `version`, `checksum`, `success` |
| **Checksum** | Mã CRC32 tính từ nội dung script, ghi lúc chạy | Sửa script là checksum đổi |
| **Validate** | Bước so script trong code với bảng lịch sử trước khi chạy | Mặc định chạy trước mỗi lần migrate |
| **Baseline** | Đánh dấu "database hiện có tương đương phiên bản N" để bắt đầu dùng Flyway | `baseline-on-migrate` |
| **Repair** | Sửa bảng lịch sử: xoá dòng lỗi, cập nhật checksum | `flyway repair` |
| **Expand/contract** | Thay đổi schema theo hai pha để bản cũ và mới cùng chạy được | Thêm cột mới trước, xoá cột cũ sau |
| **`ddl-auto`** | Thuộc tính Hibernate tự sinh schema | `none`, `validate`, `update`, `create` |

**Quy tắc đặt tên file** (mặc định trong `classpath:db/migration`):

```text
 V3__add_stock_to_products.sql
 │ │ │                     └─ đuôi .sql
 │ │ └─ mô tả, dấu _ thành khoảng trắng trong lịch sử
 │ └─ HAI dấu gạch dưới ngăn cách phiên bản và mô tả
 └─ V = versioned (R = repeatable); phiên bản: 3, 3.1, 2026.11.28.1...
```

Thiếu một dấu gạch dưới (`V3_add_stock.sql`) thì Flyway không nhận ra file là migration và **bỏ qua nó mà không báo lỗi**. Đây là lỗi kinh điển của người mới. Bật `spring.flyway.validate-migration-naming=true` (mặc định `false`) để Flyway dừng khi gặp file nằm trong thư mục migration mà tên sai quy tắc.

**Mô hình tư duy: chuỗi bước chỉ thêm, không sửa.**

```text
 Code:      V1 ── V2 ── V3 ── V4 (mới)
 History:   V1 ── V2 ── V3              → chạy V4, ghi lại
            ✓     ✓     ✓
 Quy tắc:   - đã chạy ở bất kỳ môi trường nào thì KHÔNG sửa, KHÔNG xoá
            - muốn đổi ý: viết V5 sửa lại những gì V4 đã làm
            - thứ tự theo số phiên bản, không theo thời gian tạo file
```

Coi mỗi migration đã chạy như một commit đã push lên nhánh chính: không viết lại lịch sử, chỉ thêm bước mới.

## 3. Cơ chế hoạt động

Mục này đi qua năm cơ chế: Flyway quyết định chạy những script nào, bảng lịch sử và checksum dùng để làm gì, migration lỗi được xử lý ra sao ở các database khác nhau, nhiều instance cùng khởi động thì sao, và Spring Boot chạy Flyway ở thời điểm nào.

### 3.1 Flyway quyết định chạy những script nào

Khi lệnh `migrate` chạy (Spring Boot gọi nó lúc khởi động), các bước diễn ra như sau:

1. **Quét migration:** tìm mọi file khớp quy tắc đặt tên ở các vị trí cấu hình (mặc định `classpath:db/migration`) và mọi class Java migration. Hai file cùng phiên bản là lỗi.
2. **Đọc lịch sử:** đọc bảng `flyway_schema_history`. Chưa có bảng thì tạo (database rỗng) hoặc báo lỗi nếu schema đã có bảng khác mà chưa baseline (mục 4.5).
3. **Validate** (mặc định bật, `spring.flyway.validate-on-migrate=true`): với mỗi migration đã chạy, so checksum trong lịch sử với checksum của file hiện tại; kiểm tra không có migration nào bị lỗi lần trước; kiểm tra không có migration đã chạy nào bị mất khỏi code.
4. **Xác định migration chờ chạy:** các phiên bản lớn hơn phiên bản cao nhất đã chạy. Phiên bản **nhỏ hơn** mà chưa chạy (ví dụ một nhánh khác vừa merge `V3_1` trong khi database đã ở V4) bị coi là lỗi, trừ khi bật `out-of-order`.
5. **Chạy lần lượt** từng migration chờ, mỗi cái thường trong một transaction riêng (mục 3.3).
6. **Ghi lịch sử** sau mỗi migration: phiên bản, mô tả, tên file, checksum, người chạy, thời điểm, thời gian thực thi, thành công hay không.
7. **Repeatable migration** (`R__`) chạy sau tất cả versioned migration, mỗi khi checksum của nó khác lần chạy trước. Hợp với view, function, stored procedure: viết lại toàn bộ định nghĩa mỗi lần đổi.

Đã chạy thử với Spring Boot 3.4 và Flyway 10 trên H2: database rỗng, hai file `V1`, `V2`; log ghi "Successfully validated 2 migrations", "Creating Schema History table", "Migrating schema to version 1", rồi "2", và bảng lịch sử có một dòng đánh dấu tạo bảng cùng hai dòng cho V1 và V2.

**Hệ quả thực tế:** chỉ cần thêm một file `V4__...sql` vào code; lần deploy tiếp theo ở **mọi** môi trường tự chạy đúng bước đó, đúng một lần.

### 3.2 Bảng lịch sử và checksum

Bảng `flyway_schema_history` sau khi chạy V1, V2 (đã chạy thử, rút gọn):

| installed_rank | version | description | script | checksum | success |
|---|---|---|---|---|---|
| 1 | 1 | create products | `V1__create_products.sql` | 1191703965 | true |
| 2 | 2 | add price | `V2__add_price.sql` | -973648096 | true |

**Checksum** là CRC32 tính trên nội dung file (Flyway chuẩn hoá ký tự xuống dòng để Windows và Linux cho cùng kết quả). Nó trả lời câu hỏi: "file đang nằm trong code có giống hệt file đã chạy trên database này không?"

Khi bạn **sửa** một migration đã chạy, dù chỉ thêm một dòng comment, checksum đổi. Ở lần khởi động tiếp theo, bước validate phát hiện lệch và **dừng**. Đã chạy thử: thêm dòng `-- comment` vào `V1` đã chạy, ứng dụng không khởi động với lỗi `Validate failed: Migrations have failed validation. Migration checksum mismatch for migration version 1`.

Hành vi này nghe có vẻ khắt khe, nhưng là có chủ đích: nếu bạn sửa V1 để thêm một cột, database mới (CI, máy dev mới) sẽ có cột đó, còn production (đã chạy V1 cũ) thì không. Hai môi trường lệch nhau và không ai biết. Flyway thà dừng ứng dụng còn hơn để chuyện đó xảy ra.

**Hệ quả thực tế:** migration đã chạy ở bất kỳ môi trường dùng chung nào (CI, staging, production) là bất biến. Muốn sửa, viết migration mới. Chỉ khi migration mới nằm trên máy của bạn và chưa đi đâu, mới được sửa thoải mái (xoá database local và chạy lại).

### 3.3 Migration lỗi giữa chừng

Mỗi migration mặc định chạy trong một transaction. Điều gì xảy ra khi câu lệnh thứ hai trong migration lỗi phụ thuộc vào **database có hỗ trợ DDL trong transaction hay không**:

| Database | DDL trong transaction | Khi migration lỗi |
|---|---|---|
| **PostgreSQL** | Có | Cả migration rollback, kể cả `ALTER TABLE` đã chạy; lịch sử không ghi dòng lỗi; sửa script rồi deploy lại là chạy tiếp |
| **MySQL, MariaDB** | Không (mỗi DDL tự commit) | Các câu lệnh trước câu lỗi **đã có hiệu lực**; lịch sử ghi một dòng `success = false`; lần sau Flyway từ chối chạy |
| **H2** | Không với nhiều lệnh DDL | Giống MySQL (đã chạy thử) |

Đã chạy thử trên H2: `V3` gồm hai câu, câu đầu thêm cột `stock_qty` thành công, câu sau lỗi vì sai tên bảng. Ứng dụng không khởi động ("Migration V3__add_stock.sql failed"). Sửa script cho đúng rồi khởi động lại vẫn không được: "Detected failed migration to version 3 (add stock). Please remove any half-completed changes then run repair to fix the schema history."

Quy trình xử lý với database không có DDL trong transaction:

1. Xem lịch sử và schema thực tế để biết câu nào đã có hiệu lực.
2. Gỡ các thay đổi dở dang bằng tay (hoặc viết script làm cho phần còn lại chạy được khi đã có cột).
3. Chạy `flyway repair` để xoá dòng `success = false` khỏi lịch sử.
4. Sửa script, deploy lại.

**Ngoại lệ với PostgreSQL:** một số lệnh không được chạy trong transaction, ví dụ `CREATE INDEX CONCURRENTLY`. Migration chứa lệnh này phải đánh dấu chạy ngoài transaction (mục 4.4), và khi đó nó mất khả năng rollback tự động như MySQL.

**Hệ quả thực tế:** với MySQL, mỗi migration nên chỉ chứa **một** câu DDL để "lỗi giữa chừng" không thể xảy ra; với PostgreSQL, tận dụng DDL trong transaction nhưng nhớ ngoại lệ `CONCURRENTLY`.

### 3.4 Nhiều pod cùng khởi động

ShopNow chạy 6 pod. Khi rolling deploy, nhiều pod của phiên bản mới có thể khởi động gần như cùng lúc, và mỗi pod đều gọi Flyway. Sơ đồ dưới đây cho thấy chuyện gì xảy ra với hai pod.

```flow
title: Hai pod cùng khởi động với migration V4 mới
actors: Pod A, Pod B, PostgreSQL, flyway_schema_history
Pod A -> PostgreSQL: lấy khoá (advisory lock) | Flyway khoá trước khi đọc lịch sử.
Pod B -> PostgreSQL: lấy khoá | Pod B phải chờ vì Pod A đang giữ khoá.
Pod A -> flyway_schema_history: đọc: đã chạy tới V3
Pod A -> PostgreSQL: chạy V4__add_stock.sql trong transaction | Thêm cột stock_qty.
Pod A -> flyway_schema_history: ghi V4 success = true
Pod A -> PostgreSQL: nhả khoá
Pod A -> Pod A: khởi động tiếp Hibernate, web server
PostgreSQL --> Pod B: được khoá
Pod B -> flyway_schema_history: đọc: đã chạy tới V4 | Không còn gì để chạy.
Pod B -> PostgreSQL: nhả khoá, khởi động tiếp | Không chạy V4 lần nữa.
```

Flyway dùng khoá của chính database: với PostgreSQL là **advisory lock**, với MySQL là `GET_LOCK`, với các database khác là khoá bảng lịch sử. Nhờ vậy, dù nhiều instance cùng chạy, mỗi migration chỉ chạy một lần.

Hệ quả cần nhớ: pod B **chờ** trong suốt thời gian pod A chạy migration. Migration mất 3 phút thì pod B khởi động chậm 3 phút; nếu probe của Kubernetes có `initialDelaySeconds` + `failureThreshold` ngắn hơn, pod B bị khởi động lại giữa lúc chờ, và pod A cũng có thể bị giết giữa lúc đang chạy migration.

**Hệ quả thực tế:** migration chạy lúc khởi động phải **ngắn** (vài giây). Dùng startup probe đủ dài cho bước migration; migration dài tách ra chạy trước deploy bằng job riêng.

### 3.5 Spring Boot chạy Flyway ở thời điểm nào

Có `flyway-core` trên classpath và một `DataSource`, Spring Boot tạo bean `Flyway` từ các thuộc tính `spring.flyway.*`, và một bean `FlywayMigrationInitializer` gọi `flyway.migrate()` ngay khi nó được khởi tạo.

Thứ tự quan trọng: Spring Boot khai báo để mọi bean dùng database (`EntityManagerFactory` của JPA, `JdbcTemplate`, `JdbcClient`) **phụ thuộc vào** bean Flyway. Nhờ vậy migration chạy xong trước khi Hibernate khởi tạo và kiểm tra schema. Nếu migration lỗi, bean Flyway lỗi, ứng dụng dừng khởi động (đã chạy thử: lỗi nằm ở bean `flywayInitializer`), và không có request nào được phục vụ bởi một phiên bản code chạy trên schema sai.

**Flyway 10 (Spring Boot 3.2+) tách hỗ trợ database thành module riêng.** Với PostgreSQL phải thêm `org.flywaydb:flyway-database-postgresql`, với MySQL là `flyway-mysql`. Thiếu module này, ứng dụng không khởi động với lỗi "Unsupported Database". Đây là lỗi hay gặp khi nâng Spring Boot từ 3.1 lên 3.2+.

**Hibernate nên làm gì với schema.** Khi đã dùng Flyway, Flyway là nguồn sự thật duy nhất của schema:

| `ddl-auto` | Hành vi | Dùng khi có Flyway |
|---|---|---|
| `none` | Hibernate không đụng tới schema | Production |
| `validate` | Kiểm tra entity khớp schema, lệch thì dừng khởi động | Production, CI (khuyến nghị) |
| `update`, `create`, `create-drop` | Hibernate tự sửa schema | **Không dùng**: tranh quyền với Flyway |

Spring Boot mặc định `ddl-auto=create-drop` chỉ khi dùng database nhúng (H2, HSQLDB) **và** không có Flyway/Liquibase; có Flyway thì mặc định là `none`.

**Hệ quả thực tế:** đặt `ddl-auto=validate` để Hibernate bắt được khi entity và migration lệch nhau (quên viết migration cho field mới), ngay lúc khởi động trên CI.

## 4. Sử dụng trong thực tế

Mục này đưa ShopNow từ `ddl-auto=update` sang Flyway và đi qua các tình huống migration hay gặp. Code dùng Spring Boot 3.4, Flyway 10, PostgreSQL 16; hành vi cơ bản đã chạy thử trên H2.

### 4.1 Cấu hình Flyway cho ShopNow

Bối cảnh: thêm Flyway, tắt Hibernate tự sửa schema.

```xml
<dependency>
  <groupId>org.flywaydb</groupId>
  <artifactId>flyway-core</artifactId>
</dependency>
<dependency>
  <groupId>org.flywaydb</groupId>
  <artifactId>flyway-database-postgresql</artifactId>   <!-- bắt buộc từ Flyway 10 -->
</dependency>
```

```yaml
spring:
  jpa:
    hibernate:
      ddl-auto: validate               # Hibernate chỉ kiểm tra, không sửa schema
  flyway:
    locations: classpath:db/migration
    validate-on-migrate: true           # mặc định, ghi rõ để không ai tắt nhầm
    clean-disabled: true                # mặc định; không bao giờ cho phép xoá sạch schema
    baseline-on-migrate: false          # chỉ bật một lần khi đưa Flyway vào DB có sẵn (mục 4.5)
    validate-migration-naming: true     # tên file sai quy tắc thì dừng, không lặng lẽ bỏ qua
```

Phiên bản của hai dependency do Spring Boot quản lý, không cần ghi. `clean-disabled: true` (mặc định từ Flyway 9) chặn lệnh `clean`, lệnh xoá **mọi** object trong schema. Đừng bật `spring.flyway.clean-on-validation-error` (đã deprecated từ Spring Boot 3.4 / Flyway 10.18): nó cho phép Flyway xoá sạch schema khi validate thất bại, tức là một lỗi checksum có thể biến thành mất toàn bộ dữ liệu.

Cấu trúc thư mục:

```text
src/main/resources/db/migration/
  V1__create_products.sql
  V2__create_orders.sql
  V3__add_price_vnd_to_products.sql
  R__product_search_view.sql
```

**Cách kiểm chứng:** khởi động ứng dụng trên database rỗng (Testcontainers hoặc Docker local), xem log "Successfully applied N migrations"; truy vấn `select version, description, success from flyway_schema_history order by installed_rank`.

### 4.2 Thêm cột bắt buộc vào bảng đã có dữ liệu

Bối cảnh: thêm cột `stock_qty` (không được `NULL`) vào bảng `products` đã có 2 triệu dòng, khi phiên bản cũ của ứng dụng vẫn đang chạy trong lúc rolling deploy.

**Phiên bản sai:** một câu `ALTER TABLE products ADD COLUMN stock_qty int NOT NULL;` lỗi ngay vì các dòng cũ không có giá trị. Thêm `DEFAULT 0` thì chạy được, nhưng phải cân nhắc phiên bản cũ của code.

**Phiên bản đúng:**

```sql
-- V4__add_stock_qty_to_products.sql
ALTER TABLE products ADD COLUMN stock_qty integer NOT NULL DEFAULT 0;
ALTER TABLE products ADD CONSTRAINT chk_products_stock_non_negative CHECK (stock_qty >= 0);
```

Ba điểm:

- **`DEFAULT 0`** cho các dòng cũ một giá trị hợp lệ. Từ PostgreSQL 11, thêm cột có `DEFAULT` là hằng số chỉ sửa metadata, không ghi lại toàn bộ bảng, nên chạy gần như tức thì kể cả với 2 triệu dòng. Với PostgreSQL cũ hơn hoặc `DEFAULT` không phải hằng số (ví dụ `now()` cũng là hằng số trong trường hợp này, còn `random()` thì không), câu lệnh ghi lại cả bảng và khoá bảng trong suốt thời gian đó.
- **Phiên bản cũ của code vẫn chạy được**: code cũ không biết cột `stock_qty`, câu `INSERT` của nó không ghi cột này và database tự điền `0`. Đây là điều kiện để rolling deploy không lỗi: schema mới phải tương thích với code cũ.
- **`CHECK` nằm ở database**: lớp phòng thủ cuối cho quy tắc "tồn kho không âm", bổ sung cho câu `UPDATE` có điều kiện ở ứng dụng.

`ADD CONSTRAINT ... CHECK` kiểm tra mọi dòng hiện có và khoá bảng trong lúc kiểm tra. Với bảng rất lớn, thêm `NOT VALID` rồi `VALIDATE CONSTRAINT` ở một migration sau để giảm thời gian khoá; bài về migration không downtime trong chủ đề Database đi chi tiết các kỹ thuật này.

### 4.3 Đổi tên cột theo hai pha

Bối cảnh: sửa lỗi ở mục 1.1 theo cách đúng, đổi `price` thành `price_vnd` mà không làm gãy phiên bản đang chạy.

`ALTER TABLE products RENAME COLUMN price TO price_vnd` chạy nhanh nhưng làm **phiên bản cũ** (vẫn đang phục vụ trong lúc rolling deploy) lỗi ngay lập tức vì cột `price` không còn. Cách an toàn là **expand/contract** qua nhiều lần deploy:

```text
 Deploy 1 (expand):   V5 thêm cột price_vnd, chép dữ liệu từ price
                      Code mới: GHI cả hai cột, ĐỌC price_vnd
                      Code cũ vẫn đọc/ghi price: không lỗi
 Deploy 2:            mọi pod đã chạy code mới; V6 chép lại phần lệch (nếu có)
                      Code: chỉ đọc/ghi price_vnd
 Deploy 3 (contract): V7 xoá cột price
```

```sql
-- V5__add_price_vnd.sql (deploy 1)
ALTER TABLE products ADD COLUMN price_vnd bigint;
UPDATE products SET price_vnd = price WHERE price_vnd IS NULL;
```

```sql
-- V7__drop_price.sql (deploy 3, sau khi chắc chắn không còn code đọc cột cũ)
ALTER TABLE products ALTER COLUMN price_vnd SET NOT NULL;
ALTER TABLE products DROP COLUMN price;
```

Câu `UPDATE` cả bảng trong V5 chạy được với bảng vừa phải; với hàng chục triệu dòng, nó giữ khoá dòng và tạo nhiều WAL, nên chia lô (mục 4.4). Chỉ chạy V7 khi **mọi** phiên bản đọc cột cũ đã ngừng, kể cả các job, báo cáo, service khác dùng chung database.

### 4.4 Index không khoá bảng và migration bằng Java

Bối cảnh: thêm index cho truy vấn tìm theo danh mục và giá trên bảng `products` lớn, trong giờ có tải.

`CREATE INDEX` thường khoá **ghi** trên bảng trong suốt thời gian tạo index. `CREATE INDEX CONCURRENTLY` của PostgreSQL không chặn ghi, nhưng không được chạy trong transaction. Flyway cho phép đánh dấu riêng một migration chạy ngoài transaction bằng file cấu hình cùng tên:

```sql
-- V8__idx_products_category_price.sql
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_products_category_price
    ON products (category_id, price_vnd);
```

```properties
# V8__idx_products_category_price.sql.conf
executeInTransaction=false
```

`IF NOT EXISTS` giúp chạy lại được nếu lần trước dừng giữa chừng. Nhưng `CONCURRENTLY` thất bại có thể để lại một index ở trạng thái `INVALID`; khi đó phải `DROP INDEX` index hỏng rồi chạy lại, vì `IF NOT EXISTS` sẽ thấy tên đã tồn tại và bỏ qua. Kiểm tra bằng `select indexrelid::regclass from pg_index where not indisvalid`.

Lưu ý với Flyway trên PostgreSQL: Flyway giữ advisory lock trong một transaction riêng trong lúc migrate; một số phiên bản cần `spring.flyway.postgresql.transactional-lock=false` để `CONCURRENTLY` không bị chặn bởi chính khoá đó. Thử migration này trên staging với cùng phiên bản Flyway trước khi lên production.

**Chuyển dữ liệu phức tạp bằng Java.** Khi logic không viết gọn được bằng SQL (ví dụ chuẩn hoá số điện thoại cũ về dạng `+84...`), dùng Java migration, đặt trong package `db.migration`:

```java
package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

public class V9__normalize_customer_phone extends BaseJavaMigration {
    @Override
    public void migrate(Context context) {
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(context.getConnection(), true));
        long lastId = 0;
        while (true) {
            var rows = jdbc.queryForList(
                "select id, phone from customers where id > ? order by id limit 1000", lastId);
            if (rows.isEmpty()) break;
            for (var r : rows) {
                jdbc.update("update customers set phone = ? where id = ?",
                        PhoneNormalizer.toE164((String) r.get("phone")), r.get("id"));
            }
            lastId = ((Number) rows.get(rows.size() - 1).get("id")).longValue();   // phân trang theo khoá
        }
    }
}
```

Java migration dùng **connection của Flyway** (`context.getConnection()`), nên nằm trong cùng transaction và cùng khoá. Không tiêm bean Spring vào migration: bean có thể chưa được tạo (Flyway chạy trước) và code nghiệp vụ thay đổi theo thời gian, trong khi migration phải chạy ra cùng kết quả mãi mãi. Phân trang theo `id > lastId` thay vì `OFFSET` để không chậm dần. Toàn bộ migration vẫn là **một** transaction; với hàng chục triệu dòng, chuyển sang job riêng có commit theo lô.

### 4.5 Đưa Flyway vào database đang chạy

Bối cảnh: production của ShopNow đã có schema do `ddl-auto=update` tạo ra qua hai năm. Chạy Flyway lần đầu trên schema không rỗng mà chưa có bảng lịch sử, Flyway báo lỗi "Found non-empty schema(s) without schema history table".

Các bước:

1. **Xuất schema hiện tại của production** (`pg_dump --schema-only`), dọn lại cho sạch, lưu thành `V1__baseline.sql`. File này dùng để dựng database mới (CI, dev) giống production.
2. **Baseline production một lần**: đánh dấu "production đã ở phiên bản 1" mà không chạy V1.

```yaml
# Chỉ trong lần deploy đầu tiên có Flyway, chỉ cho production và staging cũ
spring:
  flyway:
    baseline-on-migrate: true
    baseline-version: 1
```

3. Flyway tạo bảng lịch sử với dòng `BASELINE` ở phiên bản 1, rồi chạy từ V2 trở đi.
4. **Tắt `baseline-on-migrate`** ngay sau lần deploy đó. Để nó bật lâu dài, một database rỗng nhầm (sai URL, sai schema) sẽ bị baseline thay vì báo lỗi, và các bảng không bao giờ được tạo.

**Cách kiểm chứng:** so `pg_dump --schema-only` của production với schema dựng từ V1 trên database rỗng (công cụ so schema như `migra`), khác biệt phải bằng 0 trước khi baseline.

### 4.6 Test migration bằng database thật

Bối cảnh: migration chỉ đúng khi chạy được trên đúng loại và phiên bản database của production.

```java
import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@Testcontainers
class MigrationTest {
    @Container @ServiceConnection
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16");   // đúng phiên bản production

    @Autowired JdbcClient jdbc;

    @Test
    void all_migrations_apply_and_entities_validate() {
        // Ứng dụng khởi động được nghĩa là: mọi migration chạy thành công
        // và Hibernate ddl-auto=validate thấy entity khớp schema.
        Long failed = jdbc.sql("select count(*) from flyway_schema_history where not success")
                .query(Long.class).single();
        assertThat(failed).isZero();
    }
}
```

Test này rẻ nhưng bắt được phần lớn lỗi: SQL sai cú pháp với PostgreSQL, thiếu module `flyway-database-postgresql`, quên viết migration cho field mới (Hibernate `validate` dừng khởi động), đặt tên file sai (cột mới không có, `validate` lỗi). Chạy nó trong CI cho mọi pull request có thay đổi trong `db/migration` hoặc entity.

Với migration chuyển dữ liệu (V5, V9), thêm test riêng: chạy Flyway tới phiên bản trước đó (`Flyway.configure().target("4")`), chèn dữ liệu mẫu kiểu cũ, chạy tiếp, khẳng định dữ liệu sau chuyển đổi đúng.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều từng làm dừng deploy hoặc làm lệch dữ liệu giữa các môi trường.

### 5.1 Sửa migration đã chạy

- **Triệu chứng:** ứng dụng không khởi động trên staging/production với `Migration checksum mismatch for migration version N`; trên máy dev mới thì chạy bình thường.
- **Nguyên nhân:** nội dung file migration đã đổi sau khi chạy ở môi trường đó (mục 3.2, đã chạy thử); kể cả chỉ đổi comment hay khoảng trắng đầu dòng.
- **Cách phát hiện:** log khởi động; `git log -p` trên file migration để thấy ai sửa gì.
- **Cách sửa:** hoàn nguyên file về đúng nội dung đã chạy, viết migration mới cho thay đổi mong muốn. Chỉ dùng `flyway repair` (cập nhật checksum) khi chắc chắn thay đổi không ảnh hưởng schema (ví dụ sửa comment) và đã thống nhất với đội. Thêm quy tắc review: không duyệt pull request sửa file migration đã có trên nhánh chính.

### 5.2 Migration lỗi để lại trạng thái dở dang

- **Triệu chứng:** sau một lần deploy lỗi, các lần deploy sau đều thất bại với "Detected failed migration to version N", kể cả khi đã sửa script.
- **Nguyên nhân:** trên MySQL/H2 (DDL tự commit), các câu trước câu lỗi đã có hiệu lực và lịch sử ghi dòng `success = false` (mục 3.3, đã chạy thử).
- **Cách phát hiện:** `select * from flyway_schema_history where not success`; so schema thực tế với nội dung script.
- **Cách sửa:** gỡ phần dở dang bằng tay, chạy `flyway repair`, deploy lại. Phòng ngừa: mỗi migration một câu DDL trên MySQL; test migration trên đúng database của production trước khi merge.

### 5.3 Migration làm gãy phiên bản đang chạy

- **Triệu chứng:** trong lúc rolling deploy, các pod phiên bản cũ ném lỗi `column ... does not exist` hoặc vi phạm `NOT NULL`; lỗi tự hết khi mọi pod đã lên bản mới.
- **Nguyên nhân:** migration đổi tên/xoá cột, thêm cột `NOT NULL` không có default, trong khi code cũ vẫn đang chạy trên schema mới.
- **Cách phát hiện:** tỉ lệ lỗi 5xx tăng đúng trong khoảng thời gian rolling deploy; review migration với câu hỏi "code phiên bản trước có chạy được trên schema này không?".
- **Cách sửa:** expand/contract qua nhiều lần deploy (mục 4.3); mọi migration phải tương thích ngược với phiên bản code liền trước.

### 5.4 Migration dài làm pod bị khởi động lại

- **Triệu chứng:** deploy treo, pod liên tục bị restart; log thấy migration bắt đầu chạy rồi bị cắt ngang; các pod khác chờ khoá rất lâu.
- **Nguyên nhân:** migration chạy nhiều phút trong lúc khởi động, vượt thời gian startup/liveness probe (mục 3.4).
- **Cách phát hiện:** cột `execution_time` trong bảng lịch sử ở staging với dữ liệu cỡ production; sự kiện của Kubernetes (`kubectl describe pod`) cho thấy probe thất bại.
- **Cách sửa:** đo thời gian migration trên bản sao dữ liệu production; migration dài chạy bằng job riêng trước khi deploy; startup probe đủ dài cho migration ngắn.

:::pitfall Tên file sai một dấu gạch dưới
`V4_add_stock.sql` (một dấu `_`) không khớp quy tắc đặt tên, Flyway bỏ qua file mà không chạy. Ứng dụng vẫn khởi động, cột mới không có, và lỗi chỉ lộ ra ở câu truy vấn đầu tiên dùng cột đó. `ddl-auto=validate` cùng test migration ở mục 4.6 bắt được lỗi này ngay trên CI.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn về công cụ và thời điểm chạy migration.

**Chạy migration ở đâu:**

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Lúc ứng dụng khởi động (mặc định Spring Boot) | Không cần bước deploy riêng, không thể quên | Khởi động chậm theo migration, mọi pod tham gia tranh khoá, ứng dụng cần quyền DDL | Migration ngắn, đội nhỏ |
| Job/bước riêng trong pipeline trước deploy | Tách quyền (ứng dụng không cần quyền DDL), kiểm soát thời gian, chạy được migration dài | Thêm bước, phải bảo đảm job chạy xong trước khi pod mới lên | Production lớn, quy định bảo mật chặt |
| DBA chạy tay bằng Flyway CLI | Kiểm soát tối đa, phù hợp quy trình duyệt | Chậm, phụ thuộc người | Tổ chức có DBA duyệt mọi thay đổi |

**Thay đổi schema an toàn với rolling deploy:**

| Thay đổi | Một bước được không | Cách an toàn |
|---|---|---|
| Thêm bảng, thêm cột cho phép `NULL` | Được | Một migration |
| Thêm cột `NOT NULL` | Được nếu có `DEFAULT` | `DEFAULT` hằng số (PostgreSQL 11+ chạy tức thì) |
| Thêm index trên bảng lớn | Cẩn thận | `CREATE INDEX CONCURRENTLY` ngoài transaction |
| Đổi tên cột, đổi kiểu | Không | Expand/contract qua 2–3 lần deploy |
| Xoá cột, xoá bảng | Không | Ngừng dùng ở code trước, xoá ở lần deploy sau |

**Cây quyết định nhanh:**

```text
Cần thay đổi schema?
├─ Viết file V<n>__mo_ta.sql mới (không bao giờ sửa file đã chạy)
├─ Code phiên bản trước có chạy được trên schema mới không?
│   ├─ Có   → một migration
│   └─ Không → expand/contract qua nhiều lần deploy
├─ Migration chạy lâu hơn vài giây trên dữ liệu thật?
│   ├─ Không → chạy lúc khởi động
│   └─ Có    → job riêng trước deploy, chia lô, CONCURRENTLY nếu là index
└─ Kiểm tra: test với Testcontainers đúng phiên bản DB, ddl-auto=validate
```

## 7. Góc phỏng vấn

Câu hỏi về migration thường kiểm tra bạn có từng deploy thay đổi schema trên hệ thống thật chưa, đặc biệt là với rolling deploy.

:::interview "Flyway hoạt động thế nào? Vì sao không được sửa migration đã chạy?"
**Ý chính:**

1. Migration là các script có phiên bản (`V1__...sql`) trong code. Flyway ghi migration đã chạy vào bảng `flyway_schema_history` (phiên bản, checksum, thành công hay không), và mỗi lần chạy chỉ thực thi các phiên bản mới, theo thứ tự.
2. Trước khi chạy, Flyway validate: so checksum của file với checksum đã ghi. Sửa một migration đã chạy làm checksum lệch, Flyway dừng và ứng dụng Spring Boot không khởi động.
3. Lý do: nếu cho sửa, database mới và database cũ sẽ có schema khác nhau mà không ai biết. Muốn thay đổi, viết migration mới.

**Điểm cộng:** Spring Boot chạy Flyway trước khi JPA khởi tạo; dùng `ddl-auto=validate` thay vì `update`; Flyway khoá database nên nhiều pod không chạy trùng; Flyway 10 cần module riêng cho PostgreSQL.

**Câu trả lời bị trừ điểm:** "lỗi checksum thì chạy `repair` là xong" mà không nói tới nguy cơ lệch schema.
:::

:::interview "Đổi tên một cột trên bảng đang có dữ liệu mà không có downtime thế nào?"
**Trả lời theo expand/contract:**

- Deploy 1: migration thêm cột mới và chép dữ liệu; code mới ghi cả hai cột, đọc cột mới. Code cũ vẫn chạy được vì cột cũ còn nguyên.
- Deploy 2: khi mọi pod đã ở code mới, đồng bộ lại phần lệch, chỉ đọc/ghi cột mới.
- Deploy 3: migration xoá cột cũ.

**Lý do:** trong rolling deploy, code cũ và mới cùng chạy trên một schema; mỗi migration phải tương thích với phiên bản code liền trước.

**Câu trả lời bị trừ điểm:** "chạy `RENAME COLUMN` lúc ít người dùng".
:::

## Key takeaways

- Flyway chạy các script có phiên bản đúng một lần, theo thứ tự, và ghi lại trong `flyway_schema_history`.
- Migration đã chạy ở môi trường dùng chung là bất biến; sửa nó làm lệch checksum và ứng dụng không khởi động.
- Spring Boot chạy Flyway trước JPA; dùng `ddl-auto=validate`, không dùng `update` cùng Flyway.
- PostgreSQL rollback cả migration lỗi; MySQL để lại thay đổi dở dang và cần `repair`.
- Mọi migration phải tương thích với code phiên bản trước; đổi tên, xoá cột dùng expand/contract.
- Migration lúc khởi động phải ngắn; migration dài chạy bằng job riêng, test bằng đúng phiên bản database.
