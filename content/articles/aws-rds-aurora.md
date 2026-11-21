---
id: art-aws-rds-aurora
slug: aws-rds-aurora
title: "RDS và Aurora PostgreSQL: Multi-AZ, read replica, failover và kết nối từ Java"
summary: "RDS và Aurora: Multi-AZ, read replica, lưu trữ Aurora, endpoint writer và reader, failover nhìn từ Java (DNS cache, HikariCP, JDBC Wrapper), PITR, RDS Proxy và các sự cố hay gặp."
topic: aws
subtopic: "Database"
level: intermediate
readTimeMin: 25
tags: [aws, rds, aurora, postgresql, multi-az, failover, rds-proxy, hikaricp]
updatedAt: 2026-11-14
relatedQuestions: [q-aws-16, q-aws-17]
relatedArticles: [aws-vpc-microservices, aws-kms-secrets, aws-high-availability-dr, database-replication, database-connections-and-pooling, aws-shopnow-architecture, aws-dynamodb]
---

Database là thành phần khó vận hành nhất của hầu hết hệ thống, và cũng là lý do lớn nhất để dùng dịch vụ được quản lý. RDS và Aurora lo sao lưu, vá lỗi, failover cho bạn, nhưng không lo việc ứng dụng Java của bạn có kết nối lại kịp sau failover hay không, có đọc phải dữ liệu cũ từ replica hay không, hay có làm cạn kết nối khi scale hay không. Bài này giải thích RDS và Aurora hoạt động thế nào và cách để ứng dụng Spring Boot làm việc đúng với chúng.

## 1. Tổng quan: RDS và Aurora là gì và tại sao cần

Mục này trình bày việc vận hành PostgreSQL của ShopNow trước và sau khi dùng dịch vụ quản lý.

### 1.1 Vấn đề cần giải quyết

ShopNow từng chạy PostgreSQL trên một máy EC2: tự cài, tự cấu hình streaming replication sang một replica, tự viết script sao lưu bằng `pg_basebackup` đẩy lên S3, tự vá phiên bản nhỏ. Một đêm, ổ EBS của primary gặp sự cố; kỹ sư trực mất 50 phút để nâng replica, sửa cấu hình ứng dụng trỏ sang địa chỉ mới, và phát hiện script sao lưu đã lỗi im lặng hai tuần.

Sau khi chuyển sang Aurora, failover tự động dưới một phút. Nhưng lần failover thử nghiệm đầu tiên, ứng dụng Spring Boot vẫn lỗi hơn 3 phút: pool kết nối giữ các kết nối tới writer cũ, và JVM vẫn phân giải endpoint ra địa chỉ cũ.

### 1.2 RDS và Aurora là gì

**Amazon RDS** là dịch vụ database quan hệ được quản lý cho PostgreSQL, MySQL, MariaDB, Oracle, SQL Server, Db2: AWS lo cài đặt, sao lưu tự động, vá lỗi, Multi-AZ, giám sát; bạn lo schema, truy vấn, cấu hình tham số, kết nối.

**Amazon Aurora** là database tương thích PostgreSQL và MySQL do AWS xây lại phần lưu trữ: dữ liệu nằm trên một **tầng lưu trữ phân tán** dùng chung cho mọi instance của cluster, tự nhân bản 6 bản trên 3 AZ. Instance (writer và reader) chỉ là phần tính toán đọc ghi tầng lưu trữ đó.

Phép so sánh: RDS là **thuê căn hộ có quản lý toà nhà**: vẫn là căn hộ như bạn quen (PostgreSQL chuẩn trên ổ đĩa), có người sửa chữa, có căn dự phòng giống hệt ở toà bên cạnh. Aurora là **thuê văn phòng trong toà nhà có kho lưu trữ chung**: hồ sơ nằm ở kho chung được sao ra nhiều nơi, các phòng làm việc (instance) chỉ là chỗ ngồi đọc ghi hồ sơ, đổi phòng rất nhanh vì không phải chuyển hồ sơ.

### 1.3 Dùng để làm gì

- Database quan hệ cho dữ liệu nghiệp vụ: đơn hàng, sản phẩm, người dùng.
- Chịu lỗi AZ không cần tự dựng replication và failover.
- Mở rộng đọc bằng replica (báo cáo, trang danh sách).
- Khôi phục về bất kỳ thời điểm nào trong khoảng giữ backup (PITR) khi có lỗi dữ liệu.

### 1.4 Vì sao chọn RDS hay Aurora (và khi nào không)

| Lựa chọn | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| PostgreSQL tự vận hành trên EC2 | Toàn quyền cấu hình, extension, phiên bản | Tự lo sao lưu, failover, vá lỗi | Yêu cầu rất đặc thù |
| RDS PostgreSQL | PostgreSQL chuẩn, rẻ hơn Aurora ở quy mô nhỏ, Multi-AZ | Failover chậm hơn Aurora, replica dùng replication thông thường | Hệ thống vừa và nhỏ |
| Aurora PostgreSQL | Failover nhanh, replica độ trễ thấp, lưu trữ tự mở rộng, Global Database | Đắt hơn ở quy mô nhỏ, tính tiền I/O (trừ cấu hình I/O-Optimized), khác PostgreSQL ở tầng lưu trữ | Production cần sẵn sàng cao, đọc nhiều |
| Aurora Serverless v2 | Tự co giãn năng lực theo tải | Đắt hơn khi tải cao liên tục | Tải dao động lớn, môi trường dev |
| DynamoDB | Gần như không giới hạn quy mô, không quản lý kết nối | Phải mô hình hoá theo truy cập, không có JOIN | Truy cập theo khoá đơn giản ở quy mô lớn (bài 2.4) |

Khi nào **không** cần Aurora: database nhỏ, tải thấp, chấp nhận failover 1–2 phút: RDS Multi-AZ rẻ hơn và là PostgreSQL thuần. Khi nào cả hai đều không hợp: cần extension hoặc cấu hình không được hỗ trợ trên dịch vụ quản lý.

### 1.5 Bài viết này đi qua những gì

- Cơ chế: RDS Multi-AZ, read replica, kiến trúc Aurora, endpoint, failover từ phía ứng dụng, backup và PITR, RDS Proxy.
- Thực hành: tạo cluster Aurora, cấu hình Spring Boot và HikariCP chịu failover, tách đọc ghi, diễn tập failover, giám sát.
- Năm sự cố hay gặp.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| DB instance | Một máy database (RDS) hoặc một node tính toán (Aurora) | `db.r7g.large` |
| Multi-AZ (RDS) | Standby đồng bộ ở AZ khác, tự failover | Standby không phục vụ đọc |
| Read replica | Bản sao bất đồng bộ phục vụ đọc | Báo cáo đọc từ replica |
| Aurora cluster | Tầng lưu trữ chung + một writer + tới 15 reader | `shopnow-prod` |
| Cluster endpoint | Tên DNS luôn trỏ tới writer hiện tại | `...cluster-xxxx...rds.amazonaws.com` |
| Reader endpoint | Tên DNS phân tải đọc qua các reader | `...cluster-ro-xxxx...` |
| Failover | Chuyển vai trò writer sang instance khác | Writer AZ a chết, reader AZ b lên |
| Parameter group | Tập tham số cấu hình database | `max_connections`, `work_mem` |
| PITR | Khôi phục tới một thời điểm bất kỳ trong khoảng giữ backup | Về 14:02 trước lệnh xoá nhầm |
| RDS Proxy | Proxy pool kết nối do AWS quản lý đứng trước database | Cho Lambda dùng chung kết nối |
| Replica lag | Độ trễ giữa writer và replica | `AuroraReplicaLag` vài ms |

Mô hình tư duy: **ứng dụng không nói chuyện với "database" mà với một tên DNS**. Mọi cơ chế chịu lỗi của RDS và Aurora kết thúc bằng việc đổi tên DNS trỏ sang máy khác; ứng dụng chỉ phục hồi khi nó phân giải lại tên đó và bỏ các kết nối tới máy cũ.

## 3. Cơ chế hoạt động

Mục này đi qua cách RDS và Aurora giữ dữ liệu, failover, và điều ứng dụng nhìn thấy trong lúc đó.

### 3.1 RDS Multi-AZ: standby đồng bộ

Với RDS Multi-AZ (dạng một standby):

1. Mỗi lần ghi, dữ liệu được ghi **đồng bộ** sang standby ở AZ khác trước khi commit trả về; không mất giao dịch đã commit khi failover.
2. Standby **không** phục vụ đọc; nó chỉ chờ để thay thế.
3. Khi primary lỗi (máy, AZ, hoặc khi bạn reboot có failover, hay khi vá lỗi), RDS nâng standby lên, đổi bản ghi DNS của endpoint sang standby. Thời gian thường khoảng 1–2 phút.
4. RDS tạo standby mới ở AZ còn lại.

RDS còn có dạng **Multi-AZ DB cluster** (một writer và hai standby đọc được ở ba AZ), failover nhanh hơn (thường dưới 35 giây theo tài liệu AWS) và standby phục vụ đọc được.

**Hệ quả thực tế:** Multi-AZ là bảo vệ chịu lỗi, không phải mở rộng đọc; muốn đọc từ bản sao thì cần read replica (hoặc Multi-AZ DB cluster, hoặc Aurora).

### 3.2 Read replica: bản sao bất đồng bộ

Read replica của RDS dùng replication gốc của engine (streaming replication với PostgreSQL), **bất đồng bộ**: writer không chờ replica. Replica phục vụ đọc, có thể ở Region khác, và có thể được nâng lên thành database độc lập (thủ công). Độ trễ replica (lag) thường nhỏ nhưng tăng khi writer ghi nhiều hoặc replica bị truy vấn nặng chiếm tài nguyên.

**Hệ quả thực tế:** đọc từ replica nghĩa là có thể đọc dữ liệu cũ hơn vừa ghi; luồng "ghi rồi đọc lại ngay" (thêm vào giỏ, xem giỏ) phải đọc writer.

### 3.3 Aurora: lưu trữ chung, instance là tính toán

Aurora tách tính toán khỏi lưu trữ:

1. Tầng lưu trữ chia dữ liệu thành các phân đoạn nhỏ, mỗi phân đoạn có **6 bản trên 3 AZ**. Một lần ghi thành công khi **4/6** bản xác nhận; đọc cần 3/6. Mất cả một AZ (2 bản) vẫn ghi được.
2. Writer gửi bản ghi log (redo) xuống tầng lưu trữ, không ghi cả trang dữ liệu; tầng lưu trữ tự dựng trang.
3. Reader đọc **cùng** tầng lưu trữ; writer chỉ cần báo cho reader cập nhật cache trang của chúng. Vì vậy replica lag thường chỉ vài mili giây tới vài chục mili giây.
4. Failover: một reader được nâng lên làm writer (theo **failover priority tier** bạn đặt); không có dữ liệu nào phải sao chép, chỉ cần reader đó chuyển vai trò. Thường hoàn tất trong khoảng 30 giây.
5. Không có reader thì Aurora phải tạo instance writer mới, lâu hơn nhiều; production luôn có ít nhất một reader ở AZ khác.

Aurora cung cấp nhiều endpoint: **cluster endpoint** (luôn trỏ writer), **reader endpoint** (phân tải qua các reader bằng DNS), **custom endpoint** (nhóm reader cho mục đích riêng như báo cáo), và **instance endpoint** (một instance cụ thể).

```flow
title: Aurora: ghi vào writer, đọc từ reader endpoint, replica lag rất nhỏ
actors: Service order, Writer (AZ a), Tầng lưu trữ 6 bản 3 AZ, Reader (AZ b)
Service order -> Writer (AZ a): INSERT đơn hàng qua cluster endpoint
Writer (AZ a) -> Tầng lưu trữ 6 bản 3 AZ: gửi bản ghi redo | Commit khi 4 trên 6 bản xác nhận.
Tầng lưu trữ 6 bản 3 AZ --> Writer (AZ a): đủ quorum
Writer (AZ a) --> Service order: COMMIT OK
Writer (AZ a) -> Reader (AZ b): báo trang thay đổi để cập nhật cache | Không phải sao chép dữ liệu.
Service order -> Reader (AZ b): SELECT danh sách đơn qua reader endpoint
Reader (AZ b) -> Tầng lưu trữ 6 bản 3 AZ: đọc trang chưa có trong cache
Reader (AZ b) --> Service order: kết quả, có thể trễ vài mili giây so với writer
```

**Hệ quả thực tế:** Aurora failover nhanh và replica gần như theo kịp writer, nhưng vẫn là bất đồng bộ ở tầng cache: đọc ngay sau ghi vẫn nên đi writer. Chi phí I/O của Aurora (tính theo số I/O ở cấu hình Standard) có thể lớn với tải ghi nặng; cấu hình I/O-Optimized bỏ phí I/O đổi lấy giá instance và lưu trữ cao hơn.

### 3.4 Failover nhìn từ ứng dụng Java

Database failover xong không có nghĩa ứng dụng đã hồi phục. Các bước phía ứng dụng:

1. Kết nối đang mở tới writer cũ bị đứt (hoặc tệ hơn, treo cho tới khi TCP timeout nếu máy cũ biến mất không đóng kết nối).
2. HikariCP phát hiện kết nối hỏng khi lấy ra dùng (validation) hoặc khi lệnh lỗi; loại bỏ và tạo kết nối mới.
3. Kết nối mới cần phân giải lại tên cluster endpoint. Endpoint của RDS có TTL DNS rất ngắn, nhưng **JVM có cache DNS riêng** (`networkaddress.cache.ttl`, mặc định 30 giây khi không có security manager; một số cấu hình đặt vĩnh viễn). Trong khoảng đó, kết nối mới vẫn đi tới địa chỉ cũ.
4. Nếu địa chỉ cũ giờ là một reader (writer cũ khởi động lại thành reader), kết nối thành công nhưng mọi lệnh ghi báo lỗi `cannot execute ... in a read-only transaction`.

```flow
title: Aurora failover: database xong sau 30 giây, ứng dụng hồi phục phụ thuộc DNS cache và pool
actors: HikariCP (service order), JVM DNS cache, Writer cũ (AZ a), Writer mới (AZ b)
HikariCP (service order) -> Writer cũ (AZ a): INSERT qua kết nối có sẵn
Writer cũ (AZ a) -x HikariCP (service order): kết nối đứt khi failover bắt đầu
HikariCP (service order) -> JVM DNS cache: phân giải cluster endpoint để tạo kết nối mới
JVM DNS cache --> HikariCP (service order): địa chỉ cũ (còn trong cache 30 giây) | DNS thật đã trỏ sang writer mới.
HikariCP (service order) -> Writer cũ (AZ a): kết nối tới máy cũ, giờ là reader
Writer cũ (AZ a) -x HikariCP (service order): lỗi read-only khi INSERT
JVM DNS cache --> HikariCP (service order): hết hạn cache: địa chỉ writer mới
HikariCP (service order) -> Writer mới (AZ b): kết nối mới, INSERT thành công | AWS JDBC Wrapper rút ngắn bằng cách biết topology cluster.
```

Ba cách rút ngắn: đặt `networkaddress.cache.ttl` vài giây; cấu hình pool loại bỏ kết nối hỏng nhanh (timeout ngắn, `maxLifetime` hợp lý); dùng **AWS Advanced JDBC Wrapper** với plugin failover, driver biết danh sách instance của cluster và kết nối thẳng tới writer mới mà không phụ thuộc DNS. RDS Proxy cũng giúp: ứng dụng giữ kết nối tới proxy, proxy lo kết nối lại phía sau.

**Hệ quả thực tế:** đo thời gian phục hồi **của ứng dụng**, không phải của database; cấu hình mặc định có thể biến 30 giây failover thành vài phút lỗi.

### 3.5 Backup, PITR và snapshot

- **Backup tự động:** snapshot hằng ngày cộng log giao dịch liên tục; giữ 1–35 ngày; cho phép **PITR** khôi phục tới gần như bất kỳ thời điểm nào trong khoảng đó (thường trễ vài phút so với hiện tại).
- **Snapshot thủ công:** giữ tới khi bạn xoá, chép được sang Region hoặc account khác.
- Khôi phục luôn tạo **cluster/instance mới** với endpoint mới; không ghi đè database đang chạy. Ứng dụng phải trỏ sang endpoint mới, hoặc bạn đổi tên.

**Hệ quả thực tế:** PITR cứu được lỗi dữ liệu (xoá nhầm, migration hỏng), không phải chỉ lỗi phần cứng; nhưng khôi phục cần thời gian và quy trình, phải diễn tập.

### 3.6 RDS Proxy

RDS Proxy đứng giữa ứng dụng và database: giữ một pool kết nối tới database, cho nhiều kết nối phía client **dùng chung** (multiplexing) giữa các giao dịch. Lợi ích: Lambda scale lên hàng trăm môi trường không mở hàng trăm kết nối thật; failover nhanh hơn vì proxy giữ kết nối phía client và tự chuyển sang writer mới; hỗ trợ xác thực IAM và lấy mật khẩu từ Secrets Manager. Giới hạn: một số thao tác làm kết nối bị **ghim** (pinning) vào một kết nối thật (đặt tham số session, prepared statement ở một số trường hợp, advisory lock), giảm hiệu quả dùng chung; thêm một chặng mạng nhỏ và chi phí theo vCPU của database.

**Hệ quả thực tế:** RDS Proxy gần như bắt buộc cho Lambda truy cập database quan hệ; với service trên ECS đã có HikariCP và số task ổn định, nó là lựa chọn để rút ngắn failover hơn là để pool.

## 4. Sử dụng trong thực tế

Mục này dựng cluster Aurora cho ShopNow và cấu hình service order chịu failover.

### 4.1 Cluster Aurora PostgreSQL

```hcl
resource "aws_rds_cluster" "shopnow" {
  cluster_identifier          = "shopnow-prod"
  engine                      = "aurora-postgresql"
  engine_version              = "16.4"
  database_name               = "shopnow"
  master_username             = "shopnow_admin"
  manage_master_user_password = true          # mật khẩu do Secrets Manager quản lý và xoay vòng
  db_subnet_group_name        = aws_db_subnet_group.data.name   # ba subnet isolated
  vpc_security_group_ids      = [aws_security_group.aurora.id]
  storage_encrypted           = true
  backup_retention_period     = 14
  preferred_backup_window     = "18:00-19:00"  # UTC, tức 1–2 giờ sáng Việt Nam
  deletion_protection         = true
  copy_tags_to_snapshot       = true
  db_cluster_parameter_group_name = aws_rds_cluster_parameter_group.pg16.name
}

resource "aws_rds_cluster_instance" "node" {
  count                        = 2                # writer + một reader ở AZ khác
  identifier                   = "shopnow-prod-${count.index}"
  cluster_identifier           = aws_rds_cluster.shopnow.id
  instance_class               = "db.r7g.large"
  engine                       = aws_rds_cluster.shopnow.engine
  promotion_tier               = 0                # ưu tiên khi chọn writer mới
  performance_insights_enabled = true
}
```

Các quyết định: hai instance tối thiểu để failover chỉ là đổi vai trò; `deletion_protection` chặn xoá nhầm cluster bằng Terraform hay Console; mật khẩu chủ do Secrets Manager quản lý (bài 3.2), ứng dụng dùng user riêng với quyền tối thiểu, không dùng user chủ; mã hoá lưu trữ bật từ đầu (không bật sau được trên cluster đang chạy, phải khôi phục từ snapshot sang cluster mới). Phiên bản engine cụ thể, nâng cấp có kế hoạch.

### 4.2 Spring Boot và HikariCP chịu failover

```yaml
spring:
  datasource:
    url: jdbc:aws-wrapper:postgresql://shopnow-prod.cluster-xxxx.ap-southeast-1.rds.amazonaws.com:5432/shopnow?wrapperPlugins=failover2,efm2
    driver-class-name: software.amazon.jdbc.Driver
    username: order_service
    hikari:
      maximum-pool-size: 20
      connection-timeout: 3000      # ms chờ lấy kết nối từ pool
      validation-timeout: 1000
      max-lifetime: 600000          # 10 phút: kết nối được thay định kỳ
      keepalive-time: 60000
```

Và khi khởi động JVM:

```bash
java -Dnetworkaddress.cache.ttl=5 -Dnetworkaddress.cache.negative.ttl=1 -jar order.jar
```

Giải thích: AWS Advanced JDBC Wrapper bọc driver PostgreSQL; plugin `failover2` theo dõi topology cluster và khi writer đổi, chuyển kết nối sang writer mới trực tiếp; plugin `efm2` (enhanced failure monitoring) phát hiện instance không phản hồi nhanh hơn chờ timeout TCP. Không dùng wrapper thì ít nhất đặt TTL DNS của JVM vài giây. `maximum-pool-size` 20 nhân với số task (12) là 240 kết nối: phải nhỏ hơn `max_connections` của instance trừ phần dự phòng cho vận hành; khi autoscaling lên 30 task là 600, phải tính trước (sự cố 5.2). Ứng dụng cần xử lý lỗi failover (wrapper ném exception báo kết nối đã chuyển, giao dịch dở bị rollback): retry giao dịch idempotent một lần ở tầng service.

### 4.3 Tách đọc và ghi

Trang lịch sử đơn hàng và báo cáo đọc nhiều, không cần dữ liệu tức thời: đưa sang reader endpoint. ShopNow dùng hai `DataSource` và định tuyến theo `@Transactional(readOnly = true)`:

```java
public class ReadWriteRoutingDataSource extends AbstractRoutingDataSource {
    @Override
    protected Object determineCurrentLookupKey() {
        return TransactionSynchronizationManager.isCurrentTransactionReadOnly() ? "reader" : "writer";
    }
}

@Bean
@Primary
DataSource dataSource(DataSource writerDataSource, DataSource readerDataSource) {
    var routing = new ReadWriteRoutingDataSource();
    routing.setTargetDataSources(Map.of("writer", writerDataSource, "reader", readerDataSource));
    routing.setDefaultTargetDataSource(writerDataSource);
    routing.afterPropertiesSet();
    return new LazyConnectionDataSourceProxy(routing);    // chọn nguồn khi thật sự cần kết nối
}
```

`LazyConnectionDataSourceProxy` cần thiết vì Spring lấy kết nối ở đầu transaction, trước khi cờ read-only được đặt; proxy trì hoãn việc lấy kết nối tới câu lệnh đầu tiên. Quy tắc nghiệp vụ: màn hình hiển thị ngay sau thao tác của chính người dùng (giỏ hàng, đơn vừa đặt) không dùng `readOnly = true` để luôn đọc writer. AWS JDBC Wrapper cũng có plugin tách đọc ghi riêng (`readWriteSplitting`) nếu muốn làm ở tầng driver.

### 4.4 Diễn tập failover

```bash
# Failover có chủ đích: nâng reader lên writer
aws rds failover-db-cluster --db-cluster-identifier shopnow-staging

# Theo dõi sự kiện
aws rds describe-events --source-type db-cluster --source-identifier shopnow-staging --duration 30
```

Trong lúc diễn tập, chạy load test ghi liên tục (tạo đơn hàng giả) và đo: thời gian từ lỗi đầu tiên tới lần ghi thành công đầu tiên của **ứng dụng**, số request lỗi, có lỗi read-only không. Kết quả ở ShopNow (số liệu minh hoạ): cấu hình mặc định khoảng 3 phút lỗi; với TTL DNS 5 giây khoảng 40 giây; với AWS JDBC Wrapper khoảng 10–15 giây. Diễn tập mỗi quý trên staging, mỗi năm trên production giờ thấp điểm.

### 4.5 Giám sát

Metric CloudWatch và công cụ cần dùng:

| Metric hoặc công cụ | Cảnh báo khi | Ý nghĩa |
|---|---|---|
| `CPUUtilization` | > 80% kéo dài | Truy vấn nặng hoặc thiếu index |
| `DatabaseConnections` | > 80% `max_connections` | Sắp cạn kết nối |
| `FreeableMemory` | Thấp kéo dài | Instance quá nhỏ, cache kém |
| `AuroraReplicaLag` | > 1 giây | Reader không theo kịp |
| `FreeStorageSpace` (RDS) | < 15% | Sắp đầy đĩa |
| `Deadlocks` | Tăng | Thứ tự khoá trong giao dịch có vấn đề |
| Performance Insights | Database load vượt số vCPU | Xem truy vấn và wait event chiếm tải |

Performance Insights trả lời câu "database chậm vì truy vấn nào, chờ cái gì" (CPU, I/O, lock); đó là công cụ đầu tiên khi có cảnh báo CPU. Bật thêm log truy vấn chậm (`log_min_duration_statement` trong parameter group) đẩy sang CloudWatch Logs.

### 4.6 Khôi phục dữ liệu bằng PITR

Một migration xoá nhầm cột `discount` lúc 14:05. Quy trình:

```bash
aws rds restore-db-cluster-to-point-in-time \
  --source-db-cluster-identifier shopnow-prod \
  --db-cluster-identifier shopnow-restore-1404 \
  --restore-to-time 2026-11-14T07:04:00Z \
  --db-subnet-group-name shopnow-data --vpc-security-group-ids sg-aurora
aws rds create-db-instance --db-instance-identifier shopnow-restore-1404-0 \
  --db-cluster-identifier shopnow-restore-1404 --engine aurora-postgresql --db-instance-class db.r7g.large
```

Cluster mới chứa dữ liệu lúc 14:04 (giờ Việt Nam); đội trích dữ liệu cột bị mất và ghi bù vào production, thay vì chuyển cả ứng dụng sang cluster khôi phục (sẽ mất mọi đơn hàng sau 14:04). Xoá cluster khôi phục khi xong. Aurora còn có **Backtrack** (chỉ cho Aurora MySQL) để tua lùi tại chỗ; Aurora PostgreSQL dùng PITR.

### 4.7 Nâng cấp phiên bản lớn với Blue/Green Deployments

Nâng PostgreSQL 15 lên 16 tại chỗ cần downtime đáng kể. **RDS Blue/Green Deployments** (hỗ trợ RDS và Aurora PostgreSQL, MySQL) tạo một môi trường "green" là bản sao của production, đồng bộ bằng replication logic, nơi bạn nâng phiên bản và thử nghiệm; khi sẵn sàng, **switchover** chuyển endpoint sang green, thường trong khoảng một phút:

```bash
aws rds create-blue-green-deployment --blue-green-deployment-name shopnow-pg16 \
  --source arn:aws:rds:ap-southeast-1:111122223333:cluster:shopnow-prod \
  --target-engine-version 16.4 --target-db-cluster-parameter-group-name shopnow-pg16
# ... chạy test trên endpoint green, kiểm tra replica lag về 0 ...
aws rds switchover-blue-green-deployment --blue-green-deployment-identifier bgd-xxxx \
  --switchover-timeout 300
```

Điều kiện cần kiểm tra trước: replication logic có giới hạn (bảng không có khoá chính, một số thao tác DDL không được sao chép trong lúc chờ), nên ShopNow đóng băng thay đổi schema trong thời gian có môi trường green. Trong lúc switchover, ghi bị chặn ngắn; ứng dụng cần cùng cấu hình chịu failover ở mục 4.2. Sau switchover, giữ môi trường blue cũ vài ngày làm đường lui rồi xoá.

### 4.8 Mỗi service một user database

Các service không dùng chung user chủ. Mỗi service có user riêng với quyền tối thiểu trên schema của mình, tạo bằng migration chạy với quyền quản trị:

```sql
CREATE ROLE order_service LOGIN;
GRANT CONNECT ON DATABASE shopnow TO order_service;
GRANT USAGE ON SCHEMA orders TO order_service;
GRANT SELECT, INSERT, UPDATE ON ALL TABLES IN SCHEMA orders TO order_service;
GRANT rds_iam TO order_service;          -- cho phép xác thực bằng IAM thay cho mật khẩu
```

Với **IAM authentication**, service lấy token đăng nhập ngắn hạn (hiệu lực 15 phút) bằng chính task role, không cần lưu mật khẩu; AWS JDBC Wrapper có plugin `iam` làm việc này tự động. Đánh đổi: tạo token tốn thêm một lời gọi khi mở kết nối mới, và AWS khuyến nghị không dùng cho tải tạo kết nối rất cao; với pool kết nối ổn định, chi phí này không đáng kể. Cách khác là mật khẩu trong Secrets Manager có rotation (bài 3.2). Lợi ích của user riêng: CloudTrail và log PostgreSQL cho biết service nào chạy truy vấn nào, và một service bị lộ thông tin đăng nhập không đọc được bảng của service khác.

## 5. Bẫy thường gặp và sự cố

### 5.1 Failover 30 giây, ứng dụng lỗi vài phút

- **Triệu chứng:** sự kiện RDS báo failover hoàn tất, nhưng service order báo lỗi kết nối và lỗi read-only thêm vài phút.
- **Nguyên nhân:** JVM cache DNS cũ, pool giữ kết nối tới writer cũ, kết nối tới máy biến mất chờ timeout TCP.
- **Phát hiện:** log ứng dụng lỗi `read-only transaction` hoặc timeout sau thời điểm failover; diễn tập.
- **Khắc phục:** khởi động lại service (giải pháp tạm).
- **Phòng ngừa:** AWS JDBC Wrapper hoặc TTL DNS ngắn, validation và timeout hợp lý, diễn tập định kỳ (mục 4.2, 4.4).

### 5.2 Bão kết nối làm cạn `max_connections`

- **Triệu chứng:** đợt sale, autoscaling tăng service lên 40 task; database báo `too many connections`, mọi service cùng lỗi.
- **Nguyên nhân:** mỗi task giữ pool 20 kết nối; 40 task cộng service khác vượt `max_connections`. Hoặc Lambda scale lên hàng trăm môi trường, mỗi môi trường mở kết nối riêng.
- **Phát hiện:** metric `DatabaseConnections` sát giới hạn; log PostgreSQL.
- **Khắc phục:** giảm pool mỗi task, giới hạn số task tối đa.
- **Phòng ngừa:** tính tổng kết nối tối đa khi thiết kế autoscaling; RDS Proxy cho Lambda; pool nhỏ (thường 10–20 là đủ, `database-connections-and-pooling`).

### 5.3 Đọc từ replica thấy dữ liệu cũ

- **Triệu chứng:** khách vừa đặt hàng, mở "đơn hàng của tôi" không thấy đơn; tải lại vài giây sau thì thấy.
- **Nguyên nhân:** trang danh sách đọc reader endpoint ngay sau khi ghi vào writer.
- **Phát hiện:** so sánh thời điểm ghi và đọc trong log; `AuroraReplicaLag` (với RDS read replica lag có thể lớn hơn nhiều).
- **Khắc phục:** luồng ngay sau thao tác của người dùng đọc writer.
- **Phòng ngừa:** quy tắc rõ ràng dữ liệu nào được đọc từ replica; test với replica có độ trễ giả lập.

### 5.4 RDS đầy đĩa lúc nửa đêm

- **Triệu chứng:** RDS PostgreSQL chuyển trạng thái `storage-full`, mọi lệnh ghi thất bại.
- **Nguyên nhân:** bảng log tăng nhanh, WAL giữ lại vì một replication slot không được dùng (ví dụ Debezium đã dừng), không bật storage autoscaling.
- **Phát hiện:** cảnh báo `FreeStorageSpace`; truy vấn `pg_replication_slots` thấy slot không hoạt động giữ lượng WAL lớn.
- **Khắc phục:** tăng dung lượng (có thể mất thời gian tối ưu hoá lưu trữ), xoá slot không dùng.
- **Phòng ngừa:** storage autoscaling với giới hạn tối đa, cảnh báo dung lượng và replication slot (Aurora tự mở rộng lưu trữ nhưng slot không dùng vẫn giữ WAL và tốn tiền).

### 5.5 Thay đổi tham số cần reboot ngoài dự kiến

- **Triệu chứng:** đổi `shared_buffers` trong parameter group, không có tác dụng; tuần sau database tự reboot trong cửa sổ bảo trì, gây gián đoạn bất ngờ.
- **Nguyên nhân:** tham số tĩnh chỉ áp dụng sau reboot; trạng thái "pending-reboot" bị bỏ qua.
- **Phát hiện:** `describe-db-instances` thấy `ParameterApplyStatus: pending-reboot`.
- **Khắc phục:** reboot có kế hoạch (failover trước với Aurora để giảm gián đoạn).
- **Phòng ngừa:** quy trình thay đổi tham số ghi rõ tĩnh hay động; theo dõi trạng thái pending.

## 6. Trade-off, so sánh và khi nào không dùng

| Nhu cầu | Lựa chọn | Đánh đổi |
|---|---|---|
| Chịu lỗi AZ, chi phí thấp | RDS Multi-AZ | Failover 1–2 phút, standby không đọc được |
| Failover nhanh, đọc nhiều | Aurora với reader ở AZ khác | Đắt hơn, phí I/O ở cấu hình Standard |
| Tải dao động lớn | Aurora Serverless v2 | Đắt hơn khi tải cao liên tục |
| Lambda truy cập database | RDS Proxy | Thêm chi phí, pinning |
| Rút ngắn phục hồi phía ứng dụng | AWS JDBC Wrapper | Thêm một thư viện, cần hiểu cấu hình |

## 7. Góc phỏng vấn

:::interview "RDS và Aurora khác nhau thế nào? Multi-AZ khác read replica ra sao?"
RDS chạy engine chuẩn trên ổ đĩa của instance; Aurora tách tính toán khỏi tầng lưu trữ phân tán dùng chung, 6 bản trên 3 AZ, ghi theo quorum 4/6, reader đọc cùng lưu trữ nên lag rất nhỏ, failover chỉ là nâng reader (thường khoảng 30 giây). Multi-AZ (RDS) là standby đồng bộ để failover, không phục vụ đọc; read replica là bản sao bất đồng bộ để đọc, có lag, nâng lên thủ công. Aurora gộp hai vai trò: reader vừa đọc được vừa là ứng viên failover. Điểm cộng: nói được ứng dụng phải xử lý DNS cache và pool khi failover.
:::

:::interview "Sau failover RDS, ứng dụng Java mất kết nối nhiều phút: vì sao và xử lý thế nào?"
Failover đổi DNS của endpoint; JVM cache DNS (mặc định khoảng 30 giây, có cấu hình vĩnh viễn) nên kết nối mới vẫn tới máy cũ, có thể giờ là reader và lỗi read-only; pool giữ kết nối hỏng; máy biến mất làm kết nối treo tới timeout TCP. Xử lý: `networkaddress.cache.ttl` vài giây, timeout và validation của HikariCP hợp lý, AWS Advanced JDBC Wrapper với plugin failover biết topology cluster, hoặc RDS Proxy; retry giao dịch idempotent; diễn tập failover và đo thời gian phục hồi của ứng dụng.
:::

## Key takeaways

- RDS Multi-AZ là standby đồng bộ để failover; read replica là bản sao bất đồng bộ để đọc.
- Aurora tách lưu trữ 6 bản 3 AZ khỏi instance; failover là nâng reader, cần ít nhất một reader ở AZ khác.
- Ứng dụng hồi phục chậm hơn database: xử lý DNS cache của JVM, pool, dùng AWS JDBC Wrapper hoặc RDS Proxy.
- Tính tổng kết nối khi autoscaling; đọc ngay sau ghi phải đi writer.
- PITR tạo cluster mới để trích dữ liệu; bật deletion protection, mã hoá, storage autoscaling từ đầu.
