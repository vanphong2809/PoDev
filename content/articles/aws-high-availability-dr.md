---
id: art-aws-high-availability-dr
slug: aws-high-availability-dr
title: "High availability và DR trên AWS: multi-AZ, multi-Region, RTO và RPO"
summary: "Chịu lỗi từ AZ tới Region: ổn định tĩnh, RTO và RPO, bốn chiến lược DR, Aurora Global, DynamoDB global tables, S3 replication, Route 53 failover, phụ thuộc ẩn, diễn tập và case study mất Region."
topic: aws
subtopic: "Độ sẵn sàng"
level: expert
readTimeMin: 33
tags: [aws, high-availability, disaster-recovery, rto, rpo, multi-region, aurora-global, route53]
updatedAt: 2026-11-14
relatedQuestions: [q-aws-06, q-aws-33]
relatedArticles: [aws-rds-aurora, aws-dynamodb, aws-shopnow-architecture, aws-production-incidents, system-design-resilience, aws-vpc-microservices]
---

Hầu hết hệ thống trên AWS chịu được một máy chết, nhiều hệ thống chịu được một AZ gặp sự cố, rất ít hệ thống thật sự chịu được mất cả một Region. Khoảng cách giữa ba mức đó không chỉ là tiền: nó là dữ liệu được nhân bản thế nào, traffic được chuyển bằng cách nào, và những phụ thuộc mà không ai vẽ trên sơ đồ. Bài này đi từ multi-AZ tới multi-Region, giải thích RTO và RPO bằng con số cụ thể, so sánh bốn chiến lược DR, và kết thúc bằng một case study ShopNow mất Region chính.

## 1. Tổng quan: HA và DR là gì và tại sao cần

Mục này trình bày các mức sự cố ShopNow phải tính tới và hai khái niệm HA, DR.

### 1.1 Vấn đề cần giải quyết

Ban lãnh đạo ShopNow hỏi một câu đơn giản: "Nếu AWS ở Singapore gặp sự cố lớn, chúng ta mất bao lâu để bán hàng lại, và mất bao nhiêu đơn?". Đội không trả lời được. Hệ thống chạy multi-AZ ở `ap-southeast-1`, có sao lưu Aurora hằng ngày, nhưng:

- Bản sao lưu nằm cùng Region; nếu Region không truy cập được thì bản sao lưu cũng vậy.
- Không ai biết dựng lại toàn bộ hạ tầng ở Region khác mất bao lâu; Terraform chưa từng chạy ở Region khác.
- Pipeline CI/CD, ECR, Secrets Manager đều chỉ có ở Singapore.

Đã có những sự cố lớn của một Region AWS được công bố công khai (ví dụ các sự cố ở `us-east-1` năm 2021 và tháng 10/2025 làm nhiều dịch vụ phụ thuộc gián đoạn nhiều giờ). Chúng hiếm, nhưng với một sàn thương mại điện tử, vài giờ ngừng bán trong mùa sale là thiệt hại lớn.

### 1.2 HA và DR là gì

**High availability (HA)** là khả năng hệ thống **tiếp tục phục vụ** khi một thành phần hỏng, thường tự động và trong vài giây tới vài phút: một task chết, một máy chết, một AZ gặp sự cố. Trên AWS, HA chủ yếu là multi-AZ.

**Disaster recovery (DR)** là khả năng **khôi phục** sau sự cố lớn vượt quá thiết kế HA: mất một Region, dữ liệu bị xoá hoặc mã hoá bởi ransomware, lỗi vận hành phá huỷ hạ tầng. DR được đo bằng hai con số:

- **RTO** (Recovery Time Objective): thời gian tối đa từ lúc sự cố tới lúc hệ thống phục vụ lại.
- **RPO** (Recovery Point Objective): lượng dữ liệu tối đa có thể mất, tính bằng thời gian (dữ liệu của bao nhiêu phút cuối cùng).

Phép so sánh: HA là **lốp dự phòng gắn sẵn trên xe**: thủng một lốp, xe vẫn đi tiếp. DR là **bảo hiểm và một chiếc xe thuê dự phòng ở thành phố khác**: xe bị phá huỷ hoàn toàn, bạn vẫn đi tiếp được, sau một khoảng thời gian (RTO), và có thể mất những đồ đã để trong xe từ lần kiểm kê cuối (RPO).

### 1.3 Dùng để làm gì

- Giữ hệ thống chạy khi mất một AZ, không cần người can thiệp.
- Khôi phục trong khoảng thời gian cam kết khi mất một Region.
- Khôi phục dữ liệu khi bị xoá nhầm, bị tấn công, hoặc lỗi ứng dụng làm hỏng dữ liệu.
- Đáp ứng yêu cầu kiểm toán, hợp đồng (SLA với đối tác) về độ sẵn sàng.

### 1.4 Vì sao chọn mức nào (và khi nào không)

| Mức | Chịu được | RTO điển hình | Chi phí tương đối | Hợp khi |
|---|---|---|---|---|
| Một AZ | Task, máy chết | Phút tới giờ khi AZ lỗi | Thấp nhất | Không dùng cho production |
| Multi-AZ | Mất một AZ | Giây tới phút, tự động | Thêm khoảng 10–30% | Mọi production |
| Multi-Region, backup & restore | Mất Region (chậm) | Giờ tới ngày | Thêm ít | Hệ thống nội bộ, chấp nhận ngừng lâu |
| Multi-Region, pilot light / warm standby | Mất Region | Phút tới giờ | Thêm 20–60% | Hệ thống doanh thu |
| Multi-Region active-active | Mất Region gần như không gián đoạn | Gần 0 | Gần gấp đôi, phức tạp nhất | Rất ít hệ thống thật sự cần |

Khi nào **không** cần multi-Region: chi phí ngừng hoạt động vài giờ (hiếm khi xảy ra) nhỏ hơn chi phí vận hành DR quanh năm, cộng độ phức tạp có thể **gây ra** sự cố. Nhưng sao lưu ở Region khác (và account khác) thì gần như luôn đáng, vì nó bảo vệ cả khỏi xoá nhầm và ransomware.

### 1.5 Bài viết này đi qua những gì

- Multi-AZ và ổn định tĩnh; RTO, RPO và bốn chiến lược DR.
- Nhân bản dữ liệu giữa Region: Aurora, DynamoDB, S3, và những thứ hay bị quên.
- Chuyển traffic bằng Route 53, phụ thuộc ẩn vào control plane và Region chính.
- Thực hành: đặt RTO/RPO theo năng lực nghiệp vụ, Aurora Global Database, Route 53 failover, môi trường warm standby, sao lưu chéo account, diễn tập bằng Fault Injection Service.
- Vận hành production, năm sự cố và case study mất Region.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| RTO | Thời gian tối đa để phục vụ lại | 1 giờ |
| RPO | Lượng dữ liệu tối đa có thể mất | 1 phút |
| Static stability | Chịu lỗi mà không cần tạo tài nguyên mới hay gọi control plane | Chạy sẵn đủ task ở các AZ còn lại |
| Pilot light | Region DR chỉ chạy dữ liệu nhân bản, compute tắt | Aurora secondary, ECS 0 task |
| Warm standby | Region DR chạy bản thu nhỏ đầy đủ chức năng | 10% số task |
| Active-active | Nhiều Region cùng phục vụ | Người dùng theo Region gần nhất |
| Failover / failback | Chuyển sang dự phòng / chuyển về chính | Singapore → Sydney → Singapore |
| Aurora Global Database | Nhân bản Aurora sang Region khác ở tầng lưu trữ | Lag thường dưới 1 giây |
| DynamoDB global tables | Bảng nhiều Region, ghi được ở mọi Region | Nhân bản bất đồng bộ |
| Route 53 health check | Kiểm tra sức khoẻ endpoint, điều khiển DNS failover | Kiểm tra `/health` mỗi 10 giây |
| ARC | Application Recovery Controller: điều khiển chuyển traffic sẵn sàng cao | Routing control bật/tắt Region |

Mô hình tư duy: **HA giữ dịch vụ chạy, DR khôi phục dịch vụ; RTO là thời gian, RPO là dữ liệu**. Mọi lựa chọn trong bài là đánh đổi giữa hai con số đó với chi phí và độ phức tạp, và mọi con số chỉ đáng tin khi đã được diễn tập.

## 3. Cơ chế hoạt động

Mục này đi từ chịu lỗi AZ tới các cơ chế nhân bản và chuyển traffic giữa Region.

### 3.1 Multi-AZ và ổn định tĩnh

Multi-AZ đúng nghĩa không chỉ là "có tài nguyên ở ba AZ". Khi một AZ mất, hệ thống phải:

1. Ngừng gửi traffic vào AZ đó (ALB health check, bài 3.3).
2. Có **đủ năng lực** ở các AZ còn lại để gánh toàn bộ tải.
3. Không phụ thuộc vào việc **tạo tài nguyên mới** ngay lúc đó, vì trong sự cố lớn, control plane (API khởi chạy task, tạo instance) có thể chậm hoặc bị nghẽn do mọi khách hàng cùng gọi.

Điểm 2 và 3 gọi là **ổn định tĩnh** (static stability): thiết kế sao cho phản ứng với sự cố chỉ dùng data plane. Ví dụ: chạy 3 AZ, mỗi AZ đủ năng lực cho 50% tải đỉnh (tổng 150%); mất một AZ, hai AZ còn lại vẫn đủ 100% mà không cần auto scaling. Đổi lại, trả tiền cho 50% năng lực dư thường trực.

**Hệ quả thực tế:** `min_capacity` và số reader của database tính theo kịch bản mất một AZ; auto scaling là để chịu tăng trưởng tải, không phải để chịu mất AZ.

### 3.2 RTO, RPO và bốn chiến lược DR

| Chiến lược | Ở Region DR có gì | RPO | RTO | Chi phí thường trực |
|---|---|---|---|---|
| Backup & restore | Bản sao lưu (snapshot, export) | Giờ (theo tần suất sao lưu) | Nhiều giờ (dựng hạ tầng, khôi phục dữ liệu) | Thấp |
| Pilot light | Dữ liệu nhân bản liên tục, hạ tầng định nghĩa sẵn, compute tắt | Giây tới phút | Chục phút tới giờ (bật compute, scale) | Thấp tới trung bình |
| Warm standby | Bản thu nhỏ chạy đầy đủ, nhận traffic kiểm tra | Giây | Phút (scale lên, chuyển DNS) | Trung bình |
| Active-active | Bản đầy đủ phục vụ thật | Gần 0 tới giây (tuỳ dữ liệu) | Gần 0 | Cao, phức tạp |

RPO được quyết định bởi **cách nhân bản dữ liệu**; RTO được quyết định bởi **lượng việc phải làm** khi sự cố (dựng, scale, kiểm tra, chuyển traffic) và **người phải quyết định** (thường mất nhiều phút chỉ để quyết định có failover hay không).

**Hệ quả thực tế:** không cần một chiến lược cho cả hệ thống; năng lực nghiệp vụ khác nhau có RTO/RPO khác nhau (đặt hàng khác báo cáo nội bộ), mục 4.1.

### 3.3 Nhân bản dữ liệu giữa Region

**Aurora Global Database:**

1. Cluster chính ở `ap-southeast-1`, cluster phụ ở `ap-southeast-2`; nhân bản ở **tầng lưu trữ** qua hạ tầng riêng, không dùng tài nguyên của writer; độ trễ thường dưới một giây.
2. Cluster phụ chỉ đọc (có thể bật write forwarding để chuyển tiếp ghi về chính).
3. **Switchover** (có kế hoạch, ví dụ diễn tập hay bảo trì): đồng bộ hết rồi đổi vai trò, **không mất dữ liệu**.
4. **Failover** khi Region chính không khả dụng: nâng cluster phụ lên chính, chấp nhận mất phần chưa kịp nhân bản (RPO bằng độ trễ nhân bản lúc sự cố, thường vài giây).

**DynamoDB global tables:** mọi Region đều ghi được (multi-active); thay đổi nhân bản bất đồng bộ sang Region khác, thường trong khoảng một giây; xung đột khi cùng item bị ghi ở hai Region được giải quyết theo **ghi sau thắng** (last writer wins). Từ 2025 có chế độ nhất quán mạnh đa Region với các ràng buộc riêng (số Region, độ trễ ghi cao hơn).

**S3 Cross-Region Replication:** nhân bản object mới (và tuỳ chọn object cũ qua batch replication) sang bucket ở Region khác, bất đồng bộ; **Replication Time Control** cam kết phần lớn object được nhân bản trong 15 phút.

**Những thứ hay bị quên:** image ECR (bật replication), secret (Secrets Manager hỗ trợ replica secret ở Region khác), khoá KMS (multi-Region key để dữ liệu mã hoá ở Region chính giải mã được ở Region DR), parameter cấu hình, chứng chỉ ACM (tạo riêng mỗi Region), ElastiCache (Global Datastore hoặc chấp nhận cache nguội), hàng đợi SQS (không nhân bản; message đang chờ ở Region chính coi như mất hoặc chờ Region hồi phục).

**Hệ quả thực tế:** RPO của cả hệ thống bằng RPO của thành phần **kém nhất** mà nghiệp vụ cần; lập danh sách mọi kho dữ liệu và cách mỗi cái được nhân bản.

### 3.4 Chuyển traffic: Route 53 và ARC

**Route 53 failover routing:** bản ghi chính trỏ Region chính, bản ghi phụ trỏ Region DR, gắn health check:

1. Health checker của Route 53 từ nhiều nơi trên thế giới gọi endpoint kiểm tra (ví dụ `https://sg.api.shopnow.vn/health/deep`) mỗi 10 hoặc 30 giây.
2. Đủ số lần thất bại liên tiếp, health check chuyển sang không khoẻ.
3. Route 53 trả bản ghi phụ cho truy vấn DNS mới.
4. Client chuyển sang Region DR khi cache DNS của họ hết hạn (TTL của bản ghi, cộng cache của resolver, của JVM, của trình duyệt).

Health check và việc trả lời DNS của Route 53 là **data plane** sẵn sàng rất cao; còn **sửa bản ghi** bằng API là control plane. Thiết kế failover dựa vào health check (hoặc **ARC routing control**: các công tắc bật tắt traffic có data plane phân tán qua nhiều Region) thay vì dựa vào việc ai đó sửa bản ghi DNS lúc sự cố.

```flow
title: Route 53 failover: Region chính không khoẻ, DNS trả về Region dự phòng
actors: Client, Route 53, Region chính (Singapore), Region DR (Sydney)
Route 53 -> Region chính (Singapore): health check /health/deep mỗi 10 giây | Kiểm tra cả database, không chỉ ALB.
Region chính (Singapore) -x Route 53: 3 lần thất bại liên tiếp | Health check: không khoẻ.
Client -> Route 53: truy vấn api.shopnow.vn (cache cũ đã hết hạn)
Route 53 --> Client: trả bản ghi failover phụ: ALB Sydney | TTL 60 giây.
Client -> Region DR (Sydney): request API
Region DR (Sydney) -> Region DR (Sydney): phải sẵn sàng ghi: Aurora phụ đã được nâng lên chính | Nếu chưa: chỉ phục vụ đọc.
Region DR (Sydney) --> Client: phục vụ
note: Chuyển DNS chỉ là một phần: database ở Region DR phải được nâng lên, ứng dụng phải chạy đủ năng lực
```

**Hệ quả thực tế:** health check nên kiểm tra **khả năng phục vụ thật** (deep health check gồm database), nhưng cẩn thận để một phụ thuộc phụ lỗi không làm failover cả Region; và TTL ngắn (60 giây) cho bản ghi có thể chuyển, chấp nhận nhiều truy vấn DNS hơn.

### 3.5 Phụ thuộc ẩn

Một Region DR "đầy đủ" vẫn có thể không hoạt động vì những phụ thuộc không ai vẽ:

1. **Dịch vụ toàn cầu có control plane ở `us-east-1`:** thay đổi IAM, cấu hình CloudFront, chứng chỉ ACM cho CloudFront, sửa bản ghi Route 53 dựa vào control plane đặt ở `us-east-1`. Sự cố ở đó có thể chặn **thay đổi** dù không chặn **phục vụ**. Thiết kế failover không cần tạo IAM role hay sửa CloudFront lúc sự cố.
2. **STS:** dùng endpoint STS theo Region thay vì endpoint toàn cục (SDK v2 mặc định dùng endpoint theo Region).
3. **CI/CD và ECR chỉ ở Region chính:** không deploy được sửa lỗi lên Region DR.
4. **Quota ở Region DR:** quota vCPU Fargate, số kết nối, concurrency Lambda của Region DR mặc định thấp; scale lên gấp 10 lần lúc failover sẽ chạm trần.
5. **Bên thứ ba:** cổng thanh toán whitelist IP của NAT ở Singapore; nhà cung cấp SMS chỉ có endpoint một nơi.
6. **Cấu hình cứng:** endpoint Region chính viết trong code hoặc biến môi trường.

**Hệ quả thực tế:** lập "bản đồ phụ thuộc" cho mỗi luồng nghiệp vụ và kiểm tra từng mục ở Region DR; diễn tập là cách duy nhất để thấy những thứ không có trong bản đồ.

### 3.6 Trình tự failover và dữ liệu mất

Sơ đồ dưới là dòng thời gian một lần failover có kế hoạch dở dang, nơi RPO thành hiện thực:

```flow
title: Failover Region: dòng thời gian và phần dữ liệu có thể mất
actors: Region chính (Singapore), Nhân bản Aurora, Đội trực, Region DR (Sydney)
Region chính (Singapore) -> Nhân bản Aurora: ghi đơn hàng liên tục, lag khoảng 0,8 giây
Region chính (Singapore) -x Nhân bản Aurora: 14:02:10 Region chính không truy cập được | Khoảng 0,8 giây ghi cuối chưa sang Sydney.
Đội trực -> Đội trực: 14:02–14:12 xác nhận sự cố, đánh giá, quyết định failover | Thường là bước tốn thời gian nhất.
Đội trực -> Region DR (Sydney): 14:12 failover Aurora Global: nâng cluster Sydney | Chấp nhận mất phần chưa nhân bản (RPO).
Đội trực -> Region DR (Sydney): 14:15 scale ECS từ 10% lên 100% (quota đã xin trước)
Đội trực -> Region DR (Sydney): 14:20 bật routing control: traffic sang Sydney
Region DR (Sydney) --> Đội trực: 14:25 đặt hàng hoạt động lại | RTO khoảng 23 phút.
note: Sau sự cố: đối soát đơn hàng 14:02:09–14:02:10 với cổng thanh toán để xử lý các đơn bị mất
```

**Hệ quả thực tế:** RTO thực tế chủ yếu là thời gian **quyết định** và **thực hiện runbook**; tự động hoá các bước và đặt tiêu chí failover rõ ràng (ví dụ "Region chính lỗi quá 15 phút và AWS Health xác nhận") rút ngắn nó nhiều hơn mọi tối ưu kỹ thuật.

### 3.7 Failback

Sau khi Region chính hồi phục, quay về cũng là một sự kiện rủi ro: dữ liệu ở Region chính cũ đã lỗi thời, cluster cũ phải được dựng lại làm cluster phụ của Region DR, đồng bộ xong mới switchover ngược (không mất dữ liệu vì có kế hoạch). Không vội failback; chạy ổn ở Region DR vài ngày nếu cần, và failback vào giờ thấp điểm theo runbook riêng.

**Hệ quả thực tế:** runbook DR phải có cả chiều đi và chiều về; nhiều đội chỉ viết chiều đi.

### 3.8 Region "nhà" của người dùng

Khi có hai Region có thể nhận ghi (warm standby đã được nâng, hoặc active-active), cùng một người dùng ghi ở cả hai nơi trong cùng lúc là nguồn của xung đột dữ liệu. Cách giảm: mỗi người dùng có một **Region nhà** tại một thời điểm, quyết định bởi một nơi duy nhất (cấu hình định tuyến, hoặc cookie gắn Region sau lần đăng nhập), và mọi lần ghi của họ đi về Region đó. Khi failover, Region nhà của mọi người đổi cùng lúc theo một công tắc, không phụ thuộc vào cache DNS của từng client.

**Hệ quả thực tế:** active-active an toàn cần phân vùng người dùng theo Region, không chỉ "hai Region cùng nhận traffic"; với warm standby, công tắc chuyển phải là một quyết định duy nhất, rõ ràng.

## 4. Sử dụng trong thực tế

Mục này hiện thực chiến lược DR cho ShopNow: warm standby ở `ap-southeast-2` cho luồng đặt hàng, backup & restore cho phần còn lại.

### 4.1 RTO và RPO theo năng lực nghiệp vụ

| Năng lực | RTO | RPO | Chiến lược | Lý do |
|---|---|---|---|---|
| Duyệt sản phẩm, tìm kiếm | 30 phút | 1 giờ (dữ liệu đọc) | Warm standby | Doanh thu bắt đầu từ đây |
| Giỏ hàng, đặt hàng, thanh toán | 30 phút | 1 phút | Warm standby, Aurora Global, DynamoDB global tables | Mất đơn là mất tiền và uy tín |
| Email, điểm thưởng | 4 giờ | 15 phút | Pilot light | Có thể chạy bù sau |
| Báo cáo, phân tích | 24 giờ | 24 giờ | Backup & restore | Nội bộ, chạy lại được |
| Trang quản trị người bán | 4 giờ | 1 phút (dùng chung database đơn hàng) | Pilot light | Ít người dùng, chờ được |

Bảng này được ban lãnh đạo duyệt, vì nó là đánh đổi kinh doanh: RTO 30 phút cho đặt hàng tốn khoảng 25% chi phí hạ tầng thêm (số liệu minh hoạ). Mọi con số trong bảng có diễn tập chứng minh (mục 4.6).

### 4.2 Aurora Global Database

```hcl
resource "aws_rds_global_cluster" "shopnow" {
  global_cluster_identifier = "shopnow-global"
  engine                    = "aurora-postgresql"
  engine_version            = "16.4"
  storage_encrypted         = true
}

resource "aws_rds_cluster" "primary" {
  provider                  = aws.singapore
  cluster_identifier        = "shopnow-prod"
  global_cluster_identifier = aws_rds_global_cluster.shopnow.id
  engine                    = aws_rds_global_cluster.shopnow.engine
  engine_version            = aws_rds_global_cluster.shopnow.engine_version
  # ... các thuộc tính như bài 2.3
}

resource "aws_rds_cluster" "secondary" {
  provider                  = aws.sydney
  cluster_identifier        = "shopnow-dr"
  global_cluster_identifier = aws_rds_global_cluster.shopnow.id
  engine                    = aws_rds_global_cluster.shopnow.engine
  engine_version            = aws_rds_global_cluster.shopnow.engine_version
  kms_key_id                = aws_kms_key.sydney_data.arn   # khoá ở Region DR
  db_subnet_group_name      = aws_db_subnet_group.sydney_data.name
}
```

Khi sự cố, failover có chấp nhận mất dữ liệu:

```bash
aws rds failover-global-cluster --region ap-southeast-2 \
  --global-cluster-identifier shopnow-global \
  --target-db-cluster-identifier arn:aws:rds:ap-southeast-2:222233334444:cluster:shopnow-dr \
  --allow-data-loss
```

Diễn tập dùng switchover (không mất dữ liệu) thay cho `--allow-data-loss`. Theo dõi metric `AuroraGlobalDBReplicationLag` và cảnh báo khi lag vượt RPO mục tiêu kéo dài. Ứng dụng ở Sydney trỏ tới endpoint của cluster Sydney qua Parameter Store của Region đó; dùng AWS JDBC Wrapper (bài 2.3) để kết nối lại nhanh khi cluster đổi vai trò.

### 4.3 Route 53 failover và health check sâu

```hcl
resource "aws_route53_health_check" "sg_api" {
  fqdn              = "sg.api.shopnow.vn"
  type              = "HTTPS"
  resource_path     = "/health/deep"
  request_interval  = 10
  failure_threshold = 3
  regions           = ["ap-southeast-1", "ap-northeast-1", "us-west-2"]   # nơi đặt health checker
}

resource "aws_route53_record" "api_primary" {
  zone_id         = aws_route53_zone.public.zone_id
  name            = "api.shopnow.vn"
  type            = "A"
  set_identifier  = "primary-sg"
  health_check_id = aws_route53_health_check.sg_api.id
  failover_routing_policy { type = "PRIMARY" }
  alias {
    name                   = aws_lb.sg_public.dns_name
    zone_id                = aws_lb.sg_public.zone_id
    evaluate_target_health = true
  }
}
# bản ghi SECONDARY trỏ ALB Sydney, tương tự, không cần health check bắt buộc
```

`/health/deep` của ShopNow kiểm tra: ứng dụng chạy, kết nối được Aurora writer **trong Region**, ghi và đọc được một bản ghi kiểm tra trong DynamoDB. Không kiểm tra phụ thuộc phụ (email, analytics) để một dịch vụ phụ lỗi không làm failover cả Region. Endpoint được bảo vệ khỏi truy cập công khai lạm dụng (giới hạn tốc độ, chỉ trả trạng thái). Với warm standby, failover DNS tự động có rủi ro "chuyển khi chưa sẵn sàng" (database Sydney chưa được nâng lên); ShopNow dùng **ARC routing control** do người trực bật theo runbook, còn health check dùng để cảnh báo.

### 4.4 Warm standby ở Region DR

Region DR dùng cùng module Terraform (bài 3.5), tham số thu nhỏ:

```hcl
module "order_service_dr" {
  source        = "../../modules/ecs-service"
  providers     = { aws = aws.sydney }
  name          = "order"
  desired_count = 2               # khoảng 10% production, đủ phục vụ traffic kiểm tra
  min_capacity  = 2
  max_capacity  = 60              # cùng mức production: quota Sydney đã được xin tăng
  image         = var.order_image # cùng digest, ECR replication sang Sydney
}
```

Những thứ đã chuẩn bị sẵn ở Sydney: VPC và subnet (dải không chồng lấn với Singapore), ECR replication, replica secret của Secrets Manager, multi-Region KMS key, DynamoDB global tables cho giỏ hàng và idempotency, S3 replication cho ảnh sản phẩm, chứng chỉ ACM, Parameter Store với endpoint Sydney, quota Fargate và Aurora đã xin tăng, IP NAT của Sydney đã được cổng thanh toán whitelist. Warm standby nhận 1% traffic thật (bản ghi Route 53 có trọng số) hằng ngày để chứng minh nó luôn hoạt động; không có traffic thì không ai biết nó hỏng từ khi nào.

### 4.5 Sao lưu chéo Region và chéo account

DR cho Region không bảo vệ khỏi xoá nhầm hay ransomware: lệnh xoá cũng được nhân bản. ShopNow dùng **AWS Backup** với:

- Kế hoạch sao lưu Aurora, DynamoDB, EFS, S3 hằng ngày, giữ 35 ngày, bản hằng tháng giữ 1 năm.
- **Sao chép sang account `backup`** riêng (chỉ đội bảo mật có quyền) và sang Region DR.
- **Vault Lock** chế độ compliance trên vault ở account backup: không ai, kể cả root của account đó, xoá được bản sao lưu trước hạn.
- Kiểm tra khôi phục tự động hằng tháng (AWS Backup restore testing): khôi phục một bản Aurora vào môi trường cô lập, chạy truy vấn kiểm tra, xoá.

Kẻ tấn công chiếm được account production có thể xoá database và cả bản sao lưu trong account đó, nhưng không chạm được vault bị khoá ở account khác.

### 4.6 Runbook failover và diễn tập

Runbook "Failover luồng đặt hàng sang Sydney" (rút gọn):

1. **Tiêu chí:** Region chính lỗi ảnh hưởng đặt hàng quá 15 phút, AWS Health Dashboard xác nhận sự cố Region, người chỉ huy sự cố quyết định.
2. Thông báo nội bộ, bật trang thông báo cho khách.
3. Failover Aurora Global (mục 4.2), ghi lại thời điểm và lag cuối cùng quan sát được.
4. Scale các service ở Sydney lên mức production (`aws application-autoscaling register-scalable-target` với `min_capacity` mới).
5. Kiểm tra khói ở Sydney bằng tài khoản thử: duyệt, thêm giỏ, thanh toán thử.
6. Bật routing control chuyển traffic sang Sydney; theo dõi dashboard Sydney.
7. Đối soát đơn hàng trong khoảng RPO với cổng thanh toán.

Diễn tập mỗi quý trên staging (cấu trúc giống production ở hai Region) và mỗi năm trên production vào giờ thấp điểm bằng switchover có kế hoạch. Mỗi lần ghi lại RTO và RPO thực tế; lần đầu ở ShopNow mất 1 giờ 50 phút (số liệu minh hoạ) vì quota Sydney chưa được xin và ba service cấu hình cứng endpoint Singapore.

### 4.7 Diễn tập mất AZ bằng Fault Injection Service

Multi-AZ cũng phải được chứng minh. **AWS Fault Injection Service** có kịch bản dựng sẵn mô phỏng mất điện một AZ: dừng task và instance, chặn mạng của subnet trong AZ, failover database có writer ở AZ đó. ShopNow chạy nó trên staging dưới tải giả lập mỗi tháng, với điều kiện dừng (stop condition) là alarm tỉ lệ lỗi vượt 5%, và đo: tỉ lệ lỗi trong lúc chuyển, thời gian hồi phục, có service nào chạm `max_capacity` hay quota không. Lần chạy đầu phát hiện interface endpoint của ECR chỉ đặt ở một AZ (bài 2.1), nên task thay thế ở AZ khác không kéo được image.

### 4.8 Ứng dụng không gắn cứng Region

Cùng một image chạy ở cả hai Region, nên mọi thứ phụ thuộc Region phải đến từ môi trường:

```java
@Configuration
public class RegionAwareConfig {
    @Bean
    Region awsRegion() {
        // ECS cung cấp AWS_REGION cho task; không có thì dùng chuỗi tìm Region mặc định của SDK
        return new DefaultAwsRegionProviderChain().getRegion();
    }

    @Bean
    SqsAsyncClient sqs(Region region) {
        return SqsAsyncClient.builder().region(region).build();
    }
}
```

Tên hàng đợi, bucket, endpoint database lấy từ Parameter Store của Region đang chạy (`/shopnow/prod/order-service/...` có ở cả hai Region với giá trị khác nhau), không từ `application.yml` đóng trong image. Tên bucket S3 là duy nhất toàn cầu, nên bucket ở Sydney có tên khác (`shopnow-media-prod-syd`); code dùng tên từ cấu hình. Test tự động quét mã nguồn tìm chuỗi `ap-southeast-1` cứng và ARN có Region; mọi kết quả phải được chuyển sang cấu hình. Kiểm chứng thật bằng 1% traffic hằng ngày ở Sydney: lỗi cấu hình cứng hiện ra ngay ở đó thay vì trong ngày sự cố.

### 4.9 Giữ chi phí warm standby ở mức hợp lý

Chi phí thường trực ở Sydney của ShopNow (số liệu minh hoạ) khoảng 25% chi phí production, chia như sau: Aurora secondary (một instance nhỏ hơn writer chính, đủ để nhận nhân bản và phục vụ 1% traffic; khi failover thì thêm reader và nâng cấp kích thước), ECS khoảng 10% số task, DynamoDB global tables (phí ghi nhân bản tương ứng lượng ghi), S3 replication (lưu trữ thêm một bản và phí nhân bản), NAT và endpoint (một NAT thay vì ba trong lúc chờ). Những thứ không chạy thường trực: worker phụ (email, phân tích) ở mức 0 task, ElastiCache không có (chấp nhận cache nguội khi failover, có warm-up). Mỗi năm, khi xem lại bảng RTO/RPO, đội cân nhắc lại: năng lực nghiệp vụ nào có thể hạ xuống pilot light để giảm chi phí, năng lực nào cần nâng lên.

### 4.10 Bản đồ phụ thuộc cho mỗi luồng nghiệp vụ

Với luồng đặt hàng, ShopNow giữ một bảng liệt kê mọi phụ thuộc và trạng thái ở Region DR, được rà soát mỗi quý:

| Phụ thuộc | Có ở Sydney? | Cách | Kiểm tra lần cuối |
|---|---|---|---|
| Aurora đơn hàng | Có | Global Database | Diễn tập quý 3 |
| DynamoDB giỏ hàng | Có | Global tables | Traffic 1% hằng ngày |
| Image ECR | Có | Replication | Mỗi deploy |
| Secret thanh toán | Có | Replica secret | Diễn tập quý 3 |
| Cổng thanh toán | Có | IP NAT Sydney đã whitelist | Gọi thử hằng tuần |
| Nhà cung cấp SMS | Một phần | Endpoint chung, phụ thuộc Internet | Chưa diễn tập |
| Pipeline CI/CD | Có | Runner và role deploy ở Sydney | Diễn tập quý 3 |

Dòng "chưa diễn tập" là việc phải làm tiếp theo. Bảng này biến câu hỏi "chúng ta có thật sự failover được không" thành một danh sách kiểm tra cụ thể. Mỗi khi thêm một phụ thuộc mới vào luồng đặt hàng (một API đối tác, một dịch vụ AWS mới), review kiến trúc bắt buộc thêm một dòng vào bảng với câu trả lời cho cột "Có ở Sydney?"; phụ thuộc không có câu trả lời thì chưa được lên production. Nhờ vậy bản đồ không bị cũ đi theo thời gian như phần lớn tài liệu DR.

## 5. Bẫy thường gặp và sự cố

### 5.1 Multi-AZ nhưng không đủ năng lực khi mất một AZ

- **Triệu chứng:** một AZ gặp sự cố, hệ thống không sập nhưng độ trễ tăng gấp năm và lỗi 10% trong 20 phút.
- **Nguyên nhân:** chạy vừa đủ năng lực cho tải hiện tại ở ba AZ; mất một AZ là mất một phần ba năng lực, phải chờ auto scaling, mà control plane đang nghẽn vì sự cố chung.
- **Phát hiện:** diễn tập FIS; tính toán năng lực theo kịch bản N-1 AZ.
- **Khắc phục:** tăng tay số task ở các AZ còn lại.
- **Phòng ngừa:** ổn định tĩnh: năng lực thường trực đủ khi mất một AZ.

### 5.2 Quota ở Region DR chặn failover

- **Triệu chứng:** failover sang Sydney, ECS chỉ chạy được 20 task thay vì 60; Lambda bị throttle.
- **Nguyên nhân:** quota mặc định ở Region DR thấp hơn nhiều so với Region chính đã được xin tăng qua nhiều năm.
- **Phát hiện:** sự kiện ECS không đặt được task; Service Quotas.
- **Khắc phục:** xin tăng quota khẩn cấp (có thể mất thời gian).
- **Phòng ngừa:** quota ở Region DR khớp Region chính, kiểm tra tự động hằng tháng.

### 5.3 Failover phụ thuộc vào Region chính

- **Triệu chứng:** trong diễn tập, không deploy được bản sửa lỗi lên Sydney vì pipeline và ECR chỉ ở Singapore; một service không khởi động vì secret chỉ có ở Singapore.
- **Nguyên nhân:** phụ thuộc ẩn (mục 3.5).
- **Phát hiện:** diễn tập với Region chính bị "cắt" hoàn toàn (chặn quyền truy cập bằng SCP tạm thời trên staging).
- **Khắc phục:** replica secret, ECR replication, pipeline chạy được ở Region DR.
- **Phòng ngừa:** bản đồ phụ thuộc; diễn tập cắt hẳn Region chính.

### 5.4 Ghi xung đột với DynamoDB global tables

- **Triệu chứng:** sau một lần chuyển traffic, một số giỏ hàng mất sản phẩm vừa thêm.
- **Nguyên nhân:** trong lúc chuyển, cùng một người dùng ghi giỏ ở cả hai Region (client cache DNS khác nhau); ghi sau thắng, ghi kia bị đè.
- **Phát hiện:** so sánh log ghi theo Region cho cùng item.
- **Khắc phục:** chấp nhận với giỏ hàng (khách thêm lại), không chấp nhận với dữ liệu tiền.
- **Phòng ngừa:** định tuyến mỗi người dùng về một Region "nhà" tại một thời điểm; dữ liệu tiền không ghi đa Region bất đồng bộ; thiết kế item để xung đột ít hại (mỗi sản phẩm một item, bài 2.4).

### 5.5 TTL DNS dài làm failover chậm

- **Triệu chứng:** đã chuyển traffic sang Sydney, nhưng 40% người dùng vẫn gọi Singapore trong hàng giờ.
- **Nguyên nhân:** bản ghi có TTL 1 ngày; ứng dụng di động và JVM ở client cache DNS lâu.
- **Phát hiện:** log truy cập ở Singapore vẫn có traffic sau khi chuyển.
- **Khắc phục:** chờ cache hết hạn; ở phía ứng dụng di động, logic thử endpoint dự phòng.
- **Phòng ngừa:** TTL 60 giây cho bản ghi có thể chuyển; ứng dụng di động có danh sách endpoint và tự chuyển khi lỗi liên tục.

## 6. Trade-off, so sánh và khi nào không dùng

| Quyết định | Lựa chọn | Đánh đổi |
|---|---|---|
| Chiến lược DR | Theo năng lực nghiệp vụ | Nhiều chiến lược trong một hệ thống phức tạp hơn |
| Failover tự động hay thủ công | Thủ công có công tắc sẵn sàng cao (ARC) cho Region; tự động cho AZ | Thủ công chậm hơn, tự động có thể chuyển nhầm |
| Active-active | Chỉ khi RTO gần 0 là bắt buộc | Xung đột dữ liệu, chi phí gần gấp đôi |
| Năng lực dư cho AZ | Ổn định tĩnh | Trả tiền cho năng lực không dùng thường ngày |
| Sao lưu | Chéo Region và chéo account, có khoá | Thêm chi phí lưu trữ |
| Health check sâu | Kiểm tra phụ thuộc cốt lõi | Phụ thuộc phụ không được làm failover |

## 7. Vận hành production

**Metric và kiểm tra định kỳ:** `AuroraGlobalDBReplicationLag`; độ trễ nhân bản DynamoDB global tables (`ReplicationLatency`); S3 replication (`ReplicationLatency`, object chưa nhân bản); trạng thái health check Route 53; traffic thật tới Region DR (1%) có tỉ lệ lỗi bình thường; quota Region DR so với Region chính; ngày diễn tập gần nhất và RTO/RPO đo được; bản sao lưu gần nhất ở account backup và lần khôi phục thử gần nhất.

**Case study: mất `ap-southeast-1` trong 5 giờ (tình huống minh hoạ).**

*Bối cảnh:* 19:40 ngày 11/11, giữa đợt sale lớn nhất năm. Một sự cố hạ tầng mạng của Region Singapore làm nhiều dịch vụ AWS (ECS, RDS, DynamoDB) ở Region đó lỗi hoặc rất chậm. ShopNow có warm standby ở Sydney theo mục 4.

*Dòng thời gian:*

- 19:40: tỉ lệ lỗi đặt hàng tăng lên 60%. Alarm bắn; người trực xác nhận lỗi rải khắp service, không phải do deploy.
- 19:48: AWS Health Dashboard xác nhận sự cố ảnh hưởng nhiều dịch vụ ở `ap-southeast-1`. Người chỉ huy mở runbook.
- 19:55: tiêu chí 15 phút đạt; quyết định failover. Lag Aurora Global quan sát được trước khi mất kết nối: khoảng 1 giây.
- 19:58: `failover-global-cluster` ở Sydney hoàn tất; cluster Sydney nhận ghi.
- 20:01: scale các service Sydney lên mức production; quota đã xin trước, task khởi động trong 3 phút.
- 20:06: kiểm tra khói thành công; 20:08 bật routing control, traffic chuyển sang Sydney. Ứng dụng di động có endpoint dự phòng chuyển sau vài lỗi liên tiếp; trình duyệt chuyển theo TTL 60 giây.
- 20:15: đặt hàng ổn định ở Sydney, độ trễ cao hơn khoảng 80 ms với người dùng Việt Nam (xa hơn), chấp nhận được.
- 00:45: Region Singapore hồi phục. Đội **không** failback ngay; dựng lại cluster Singapore làm phụ của Sydney, chờ đồng bộ.
- Hai ngày sau, 03:00: switchover có kế hoạch về Singapore, không mất dữ liệu.

*Tác động:* 28 phút đặt hàng lỗi một phần (RTO thực tế khoảng 28 phút, trong mục tiêu 30 phút). Khoảng 40 đơn trong giây cuối trước sự cố không có ở Sydney; đối soát với cổng thanh toán tìm ra 37 đơn đã trừ tiền, được tạo lại thủ công và gửi email xin lỗi.

*Điều làm tốt:* runbook rõ, quota và whitelist IP đã chuẩn bị, 1% traffic hằng ngày chứng minh Sydney hoạt động, không vội failback.

*Điều chưa tốt và hành động:* 15 phút đầu tốn cho việc xác nhận và quyết định: thêm alarm tổng hợp "lỗi rải nhiều service cùng Region" và trao quyền quyết định cho người chỉ huy trực không cần chờ lãnh đạo. Email và điểm thưởng (pilot light) khởi động chậm vì không ai chịu trách nhiệm trong runbook: bổ sung. Message trong các hàng đợi SQS ở Singapore lúc sự cố được xử lý sau khi Region hồi phục, một số email xác nhận gửi trễ 5 giờ: chấp nhận, nhưng thêm thông báo trong ứng dụng thay cho email khi đang failover.

## 8. Góc phỏng vấn

:::interview "Thiết kế chịu lỗi: multi-AZ và multi-Region, RTO và RPO, các chiến lược DR."
Multi-AZ cho HA, tự động, là mức tối thiểu của production; làm đúng nghĩa là ổn định tĩnh: đủ năng lực khi mất một AZ mà không cần tạo tài nguyên mới. Multi-Region cho DR, đo bằng RTO (thời gian phục vụ lại) và RPO (dữ liệu mất tối đa). Bốn chiến lược: backup & restore (RPO, RTO tính bằng giờ, rẻ), pilot light (dữ liệu nhân bản, compute tắt), warm standby (bản thu nhỏ chạy sẵn, RTO phút), active-active (gần 0, đắt và phức tạp). Chọn theo từng năng lực nghiệp vụ; RPO do cách nhân bản dữ liệu quyết định (Aurora Global, DynamoDB global tables, S3 replication), RTO do lượng việc và thời gian ra quyết định. Sao lưu chéo account có khoá chống xoá. Mọi con số phải được diễn tập.
:::

:::interview "Một Region gặp sự cố kéo dài: các bước chuyển sang Region dự phòng, dữ liệu và phụ thuộc ẩn cần lưu ý?"
Tiêu chí failover rõ ràng và người có quyền quyết định; failover database (Aurora Global với chấp nhận mất phần lag, ghi lại lag cuối), scale compute ở Region dự phòng (quota đã xin trước), kiểm tra khói, chuyển traffic bằng cơ chế data plane (Route 53 health check, ARC routing control) thay vì sửa DNS lúc sự cố, TTL ngắn. Dữ liệu: đối soát giao dịch trong khoảng RPO với bên thứ ba. Phụ thuộc ẩn: control plane của dịch vụ toàn cầu, CI/CD và ECR, secret và KMS, chứng chỉ, quota, whitelist IP của đối tác, endpoint cấu hình cứng. Failback có kế hoạch, không vội.
:::

## Key takeaways

- HA giữ dịch vụ chạy, DR khôi phục dịch vụ; RTO là thời gian, RPO là dữ liệu, cả hai phải được diễn tập.
- Multi-AZ đúng nghĩa là ổn định tĩnh: đủ năng lực khi mất một AZ mà không cần control plane.
- Chọn chiến lược DR theo năng lực nghiệp vụ; RPO cả hệ thống bằng thành phần dữ liệu kém nhất.
- Chuyển traffic bằng data plane; chuẩn bị trước quota, secret, KMS, ECR, whitelist ở Region dự phòng.
- Sao lưu chéo account có Vault Lock chống xoá; failback là một sự kiện có kế hoạch riêng.
