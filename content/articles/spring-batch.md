---
id: art-spring-batch
slug: spring-batch
title: "Spring Batch: xử lý theo chunk, chạy lại job lỗi, skip/retry và partitioning"
summary: "Xử lý hàng triệu bản ghi bằng Spring Batch: job, step, chunk, JobRepository; chạy lại job lỗi từ đúng chỗ dừng; bỏ qua bản ghi hỏng bằng skip/retry; tăng tốc bằng partitioning và vận hành job trên production."
topic: spring
subtopic: "Spring Batch"
level: advanced
readTimeMin: 28
tags: [spring-batch, chunk, job-repository, restart, skip-retry, partitioning]
updatedAt: 2026-11-22
relatedQuestions: [q-spring-43, q-spring-44]
relatedArticles: [spring-transactional, spring-data-jpa-performance, spring-boot-production, spring-application-context-internals]
---

Job đối soát giao dịch chạy lúc 1 giờ sáng, xử lý tới bản ghi thứ 7.400.000 trong 10 triệu thì gặp một dòng CSV sai định dạng và dừng. Sáng ra, đội vận hành chỉ có hai lựa chọn tồi: chạy lại từ đầu mất 4 tiếng, hoặc sửa tay dữ liệu và hy vọng không có bản ghi nào bị ghi hai lần. Spring Batch tồn tại để giải đúng bài toán này: xử lý khối lượng lớn theo từng phần nhỏ, ghi nhớ đã làm tới đâu, bỏ qua bản ghi hỏng có kiểm soát và chạy tiếp từ chỗ dừng.

## 1. Tổng quan: Spring Batch là gì và tại sao cần

Mục này trả lời: xử lý lô (batch) khác xử lý request thế nào, Spring Batch giải quyết những vấn đề gì mà một vòng `for` không giải được, và khi nào không nên dùng nó.

### 1.1 Vấn đề cần giải quyết

Mỗi đêm, cổng thanh toán gửi cho **ShopNow** một file CSV khoảng 10 triệu giao dịch của ngày hôm trước. Job đối soát phải đọc từng dòng, so với bảng `payments` của ShopNow, ghi kết quả vào bảng `reconciliations` (khớp, lệch số tiền, thiếu bên ShopNow, thiếu bên cổng), rồi tạo báo cáo cho bộ phận tài chính trước 8 giờ sáng.

Phiên bản đầu là một method `@Scheduled` đọc file bằng vòng lặp, gọi `save()` cho từng dòng trong một transaction lớn. Nó gặp đủ loại sự cố:

- Transaction kéo dài hàng giờ, giữ khoá và làm phình WAL của PostgreSQL; lỗi ở dòng cuối làm rollback toàn bộ.
- Đổi sang commit từng dòng thì chậm (10 triệu lần commit) và khi lỗi giữa chừng không biết đã ghi tới đâu.
- Một dòng sai định dạng làm dừng cả job; không có cách "bỏ qua dòng này, ghi lại để xem sau".
- Pod bị Kubernetes khởi động lại lúc 3 giờ sáng, job biến mất không dấu vết.

### 1.2 Spring Batch là gì

**Spring Batch** là framework để viết các **job xử lý lô**: chương trình chạy không có người tương tác, xử lý một khối dữ liệu lớn rồi kết thúc. Nó cung cấp sẵn ba thứ khó tự làm cho đúng:

- **Xử lý theo chunk**: đọc và xử lý từng bản ghi, nhưng ghi và commit theo nhóm (ví dụ 1.000 bản ghi một lần).
- **JobRepository**: các bảng trong database ghi lại job nào đã chạy, với tham số nào, tới bước nào, đọc tới bản ghi thứ bao nhiêu. Nhờ đó job lỗi chạy lại được **từ chỗ dừng**.
- **Chịu lỗi có kiểm soát**: bỏ qua (skip) tối đa N bản ghi hỏng, thử lại (retry) khi lỗi tạm thời, kèm listener ghi lại bản ghi bị bỏ qua.

Hình dung một kho hàng chuyển 10.000 thùng sang kho mới. Không ai bê từng thùng rồi ký biên bản mỗi lần (quá chậm), cũng không ai chất hết lên một chuyến xe khổng lồ (lật xe là mất tất cả). Người ta xếp mỗi xe 100 thùng (chunk), mỗi xe tới nơi thì ký biên bản (commit) và ghi vào sổ "đã chuyển xong xe số 37" (JobRepository). Xe số 38 gặp sự cố thì hôm sau tiếp tục từ xe 38. Thùng nào móp méo thì để riêng, ghi vào danh sách (skip), không dừng cả kho.

```text
  Job: reconcilePaymentsJob (tham số: settlementDate=2026-11-21)
  ├─ Step 1: importGatewayFile   (chunk: CSV -> bảng staging)
  ├─ Step 2: reconcile           (chunk: staging + payments -> reconciliations)
  └─ Step 3: exportReport        (tasklet: sinh file báo cáo, gửi email)
        │
        └── JobRepository (BATCH_JOB_INSTANCE, BATCH_JOB_EXECUTION,
                           BATCH_STEP_EXECUTION, ..._EXECUTION_CONTEXT)
```

### 1.3 Dùng để làm gì

- **Đối soát, quyết toán**: so giao dịch với ngân hàng, cổng thanh toán, tính tiền trả cho người bán.
- **Nhập, xuất dữ liệu lớn**: nạp file sản phẩm của nhà cung cấp, xuất dữ liệu cho kho dữ liệu phân tích.
- **Di chuyển, làm sạch dữ liệu**: chuyển dữ liệu sang schema mới, mã hoá lại cột nhạy cảm, xoá dữ liệu quá hạn lưu trữ.
- **Tính toán định kỳ**: điểm thưởng khách hàng cuối tháng, báo cáo tồn kho, gửi email hàng loạt.

### 1.4 Vì sao chọn Spring Batch (và khi nào không)

| Cách | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Vòng lặp trong `@Scheduled` | Đơn giản, không thêm gì | Không chạy lại từ chỗ dừng, không skip, khó theo dõi | Vài nghìn bản ghi, chạy lại từ đầu cũng được |
| Một câu SQL `INSERT ... SELECT` | Nhanh nhất, database tự làm | Khó xử lý logic phức tạp, lỗi một dòng là hỏng cả câu | Biến đổi đơn giản trong cùng database |
| **Spring Batch** | Chunk, restart, skip/retry, metadata, partitioning có sẵn | Thêm bảng metadata, khái niệm cần học | Hàng trăm nghìn tới hàng trăm triệu bản ghi, cần chạy lại an toàn |
| Spark, Flink | Phân tán trên cụm, dữ liệu cực lớn | Hạ tầng nặng, đội phải biết công cụ mới | Hàng tỉ bản ghi, phân tích dữ liệu |

**Khi nào không nên dùng Spring Batch:**

- Dữ liệu đến liên tục và cần xử lý trong vài giây (sự kiện đơn hàng): dùng xử lý luồng (stream) như Kafka consumer.
- Việc nhỏ chạy vài giây, chạy lại từ đầu không sao: `@Scheduled` với khoá phân tán là đủ.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [`@Transactional` từ A–Z](spring-transactional), [Hiệu năng Spring Data JPA](spring-data-jpa-performance). Bài dùng Spring Batch 5.x đi kèm Spring Boot 3.x.

- **Mục 2**: thuật ngữ: job, job instance, execution, step, chunk, ItemReader/Processor/Writer, ExecutionContext.
- **Mục 3**: vòng lặp chunk và transaction; restart dựa vào đâu; skip, retry hoạt động thế nào; partitioning.
- **Mục 4**: dựng job đối soát của ShopNow từ đầu tới cuối.
- **Mục 5–7**: các bẫy, trade-off, vận hành trên production.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn thiết kế được một job xử lý hàng triệu bản ghi có thể chạy lại an toàn, chịu được bản ghi hỏng và chia ra chạy song song.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới gom các thuật ngữ của Spring Batch dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Job** | Toàn bộ công việc lô, gồm một hoặc nhiều step | `reconcilePaymentsJob` |
| **JobParameters** | Tham số của một lần chạy; tham số **identifying** xác định job instance | `settlementDate=2026-11-21` |
| **JobInstance** | Một "lần chạy logic": job + tham số identifying | Đối soát ngày 21/11 |
| **JobExecution** | Một **lần thử** chạy một job instance; instance có thể có nhiều execution | Lần 1 FAILED, lần 2 COMPLETED |
| **Step** | Một giai đoạn của job: kiểu chunk hoặc tasklet | `importGatewayFile` |
| **Chunk** | Nhóm N bản ghi được ghi và commit cùng nhau | `chunk(1000)` |
| **ItemReader / ItemProcessor / ItemWriter** | Đọc một bản ghi / biến đổi, lọc / ghi một nhóm | `FlatFileItemReader`, `JdbcBatchItemWriter` |
| **Tasklet** | Step làm một việc đơn lẻ, không theo chunk | Gửi email báo cáo |
| **ExecutionContext** | Bản đồ key-value được lưu vào JobRepository sau mỗi chunk; dùng để chạy tiếp | `read.count=7400000` |
| **Skip / Retry** | Bỏ qua bản ghi gây lỗi / thử lại thao tác lỗi tạm thời | `skipLimit(100)`, `retryLimit(3)` |
| **Partitioning** | Chia dữ liệu thành nhiều phần, mỗi phần do một worker step xử lý song song | 8 partition theo khoảng id |

**Mô hình tư duy:** một job lô tốt có ba tính chất. **Chia nhỏ**: mỗi transaction chỉ ôm một chunk. **Nhớ được**: sau mỗi chunk, vị trí đọc được lưu cùng transaction với dữ liệu, nên dữ liệu và "sổ ghi chép" không bao giờ lệch nhau. **Làm lại được**: chạy lại một phần không tạo bản ghi trùng, tức thao tác ghi phải idempotent.

## 3. Cơ chế hoạt động

Mục này giải thích vòng lặp chunk, cách restart hoạt động, cơ chế skip và retry, và cách partitioning chia việc.

### 3.1 Vòng lặp chunk và transaction

Với step kiểu chunk, kích thước 1.000, Spring Batch lặp lại chu trình sau cho tới khi reader trả `null` (hết dữ liệu):

```flow
title: Một vòng chunk (chunk size = 1000)
actors: Step, Reader, Processor, Writer
Step -> Step: mở transaction
Step -> Reader: read() x 1000 | Đọc từng bản ghi, dừng khi đủ 1000 hoặc hết dữ liệu
Step -> Processor: process(item) x 1000 | Trả null nghĩa là lọc bỏ bản ghi
Step -> Writer: write(chunk 1000 item) | Ghi cả nhóm, thường bằng JDBC batch
Step -> Step: cập nhật ExecutionContext (read.count...) vào JobRepository
Step -> Step: commit | Dữ liệu và vị trí đọc commit cùng nhau
```

Các bước chi tiết:

1. **Mở transaction** bằng `PlatformTransactionManager` bạn cấu hình cho step.
2. **Đọc** từng bản ghi cho tới đủ `chunkSize`. Reader giữ vị trí hiện tại (dòng thứ mấy của file, trang thứ mấy của truy vấn).
3. **Xử lý** từng bản ghi. Processor trả `null` để lọc bỏ (ví dụ giao dịch thử nghiệm).
4. **Ghi** cả nhóm một lần. Writer nhận `Chunk<T>` (từ Spring Batch 5; bản 4 là `List<T>`).
5. **Lưu trạng thái**: reader ghi vị trí vào `ExecutionContext` của step, Spring Batch cập nhật bảng `BATCH_STEP_EXECUTION` (số bản ghi đã đọc, ghi, bỏ qua) và `BATCH_STEP_EXECUTION_CONTEXT`.
6. **Commit**. Vì bước 4 và 5 nằm trong cùng transaction (khi JobRepository và dữ liệu nghiệp vụ dùng chung database), hoặc cả hai cùng thành công, hoặc cả hai cùng rollback.

Hệ quả: 10 triệu bản ghi với chunk 1.000 là 10.000 transaction ngắn. Lỗi ở chunk thứ 7.401 chỉ làm rollback 1.000 bản ghi của chunk đó; 7.400 chunk trước đã an toàn trong database, và JobRepository biết chính xác điều đó.

### 3.2 Restart dựa vào đâu

Spring Batch phân biệt **JobInstance** (lần chạy logic) và **JobExecution** (lần thử):

```text
 Chạy job với settlementDate=2026-11-21
   -> JobInstance #15 (reconcilePaymentsJob, 2026-11-21)
      JobExecution #31: importGatewayFile COMPLETED, reconcile FAILED ở read.count=7.400.000
 Chạy lại với ĐÚNG tham số đó
   -> vẫn JobInstance #15
      JobExecution #32: importGatewayFile bỏ qua (đã COMPLETED)
                        reconcile mở lại reader, nhảy tới bản ghi 7.400.001
                        -> COMPLETED
 Chạy lần nữa với cùng tham số
   -> JobInstanceAlreadyCompleteException: instance đã hoàn tất
```

Ba quy tắc then chốt:

1. Chạy lại với **cùng tham số identifying** thì tiếp tục instance cũ; tham số khác là instance mới.
2. Step đã `COMPLETED` không chạy lại (trừ khi đặt `allowStartIfComplete(true)`); step `FAILED` mở reader với `ExecutionContext` đã lưu và đọc tiếp từ vị trí đó.
3. Instance đã `COMPLETED` không chạy lại được với cùng tham số. Muốn chạy lại có chủ đích, thêm một tham số khác (ví dụ `run.id`), tức tạo instance mới.

Restart chỉ đúng khi reader **lưu được vị trí** và vị trí đó **còn ý nghĩa** ở lần chạy sau. File CSV không đổi thì "dòng thứ 7.400.001" vẫn là dòng đó. Nhưng truy vấn `SELECT ... ORDER BY created_at` trên bảng đang bị ghi thêm có thể trả thứ tự khác; reader phân trang phải sắp theo khoá duy nhất, ổn định (thường là id) để restart không bỏ sót hay lặp bản ghi.

### 3.3 Skip và retry hoạt động thế nào

Khi bật `faultTolerant()`, step xử lý lỗi theo từng giai đoạn:

- **Lỗi khi đọc** (dòng CSV sai định dạng): nếu exception thuộc loại được skip và chưa vượt `skipLimit`, bản ghi bị bỏ qua, listener `onSkipInRead` được gọi, đọc tiếp.
- **Lỗi khi xử lý**: với lỗi được retry, processor được gọi lại tới `retryLimit` lần; hết lượt hoặc lỗi được skip thì bản ghi bị bỏ qua.
- **Lỗi khi ghi**: phức tạp hơn vì writer ghi cả nhóm, Spring Batch không biết bản ghi nào gây lỗi. Nó rollback chunk, rồi **xử lý lại từng bản ghi một** (mỗi bản ghi một transaction, gọi là scan) để tìm ra bản ghi hỏng, skip nó và ghi các bản ghi còn lại.

```text
 write(1000 item) -> lỗi DataIntegrityViolation (skippable)
   rollback chunk
   scan: write([item1]) commit, write([item2]) commit, ... write([item537]) lỗi -> skip
         ... write([item1000]) commit
   (chunk này chậm hơn rất nhiều so với bình thường)
```

Hệ quả thực tế: skip khi ghi rất tốn kém; nếu bản ghi lỗi xuất hiện thường xuyên, job chậm hẳn đi. Kiểm tra dữ liệu trong processor (trả về `null` hoặc ném exception được skip **trước** khi tới writer) rẻ hơn nhiều so với để database phát hiện lỗi. Vượt `skipLimit` thì step `FAILED`, đây là chốt an toàn: 5 dòng hỏng là chuyện bình thường, 50.000 dòng hỏng nghĩa là file sai định dạng và không nên "bỏ qua cho xong".

### 3.4 Song song hoá: multi-threaded step và partitioning

Khi một luồng không đủ nhanh, có hai cách phổ biến trong cùng một tiến trình:

| Cách | Cách làm | Restart | Ghi chú |
|---|---|---|---|
| **Multi-threaded step** | Một step, nhiều thread cùng đọc từ một reader | Thường mất khả năng restart chính xác | Reader phải thread-safe; thứ tự xử lý không xác định |
| **Partitioning** | Manager step chia dữ liệu thành N phần, mỗi phần là một worker step riêng có reader riêng | Giữ được, mỗi partition có ExecutionContext riêng | Cần chia dữ liệu theo khoá (khoảng id, ngày, tỉnh) |

```text
            ┌─ worker:partition0 (id 1..1.250.000)        ─┐
 manager ───┼─ worker:partition1 (id 1.250.001..2.500.000)─┼─> mỗi partition
 (Partitioner│  ...                                        │   là một StepExecution
  gridSize=8)└─ worker:partition7 (id 8.750.001..10.000.000)┘   riêng, restart riêng
```

Partitioning còn chạy được trên nhiều tiến trình (remote partitioning qua message broker với Spring Batch Integration), nhưng bản cục bộ dùng thread pool đã đủ cho phần lớn nhu cầu. Giới hạn thực tế thường là database chứ không phải CPU: 8 partition là 8 kết nối cùng ghi, và chỉ nhanh hơn khi database còn dư năng lực.

## 4. Sử dụng trong thực tế

Mục này dựng job đối soát của ShopNow theo từng phần: reader, processor, writer, step chịu lỗi, job, chạy lại và partitioning.

### 4.1 Reader đọc file CSV của cổng thanh toán

Đoạn code dưới đây khai báo reader cho file CSV. Để ý `@StepScope` cho phép lấy đường dẫn file từ tham số job, và `name(...)` là khoá để lưu vị trí đọc vào ExecutionContext.

```java
public record GatewayTxn(String gatewayTxnId, String orderCode, BigDecimal amount, String status) {}

@Bean
@StepScope   // bean được tạo khi step chạy, đọc được jobParameters
FlatFileItemReader<GatewayTxn> gatewayFileReader(
        @Value("#{jobParameters['inputFile']}") String inputFile) {
    return new FlatFileItemReaderBuilder<GatewayTxn>()
            .name("gatewayFileReader")             // khoá lưu read.count để restart
            .resource(new FileSystemResource(inputFile))
            .linesToSkip(1)                        // bỏ dòng tiêu đề
            .delimited()
            .names("gatewayTxnId", "orderCode", "amount", "status")
            .targetType(GatewayTxn.class)          // hỗ trợ record
            .build();
}
```

`FlatFileItemReader` mặc định lưu số dòng đã đọc sau mỗi chunk. Khi restart, nó mở lại file và bỏ qua đúng số dòng đó. Vì vậy file đầu vào **không được thay đổi** giữa hai lần chạy; job nên chép file vào thư mục lưu trữ riêng với tên cố định theo ngày trước khi xử lý.

### 4.2 Processor kiểm tra và biến đổi

Processor dưới đây lọc giao dịch thử nghiệm và kiểm tra dữ liệu trước khi tới writer. Để ý cách trả về `null` để lọc và ném exception nghiệp vụ để skip.

```java
@Component
class ReconcileProcessor implements ItemProcessor<GatewayTxn, Reconciliation> {
    private final PaymentLookup payments;   // tra bảng payments theo orderCode

    ReconcileProcessor(PaymentLookup payments) { this.payments = payments; }

    @Override
    public Reconciliation process(GatewayTxn txn) {
        if (txn.gatewayTxnId().startsWith("TEST-")) return null;   // lọc, không tính là skip
        if (txn.amount() == null || txn.amount().signum() < 0) {
            throw new InvalidGatewayRecordException(txn.gatewayTxnId());  // sẽ được skip
        }
        return payments.findByOrderCode(txn.orderCode())
                .map(p -> p.amount().compareTo(txn.amount()) == 0
                        ? Reconciliation.matched(txn, p)
                        : Reconciliation.amountMismatch(txn, p))
                .orElseGet(() -> Reconciliation.missingInShopNow(txn));
    }
}
```

Tra cứu từng bản ghi một (`findByOrderCode`) là 10 triệu câu truy vấn. Với khối lượng lớn, có hai cách nhanh hơn: nạp file vào bảng staging ở step trước rồi đối soát bằng một truy vấn `JOIN` theo lô, hoặc trong writer tra cứu cả chunk một lần (`WHERE order_code IN (...)`). Ví dụ giữ dạng đơn giản để thấy vai trò của processor.

### 4.3 Writer ghi theo lô và idempotent

Writer dưới đây dùng JDBC batch thay vì JPA, và dùng `ON CONFLICT` để ghi lại cùng một bản ghi không tạo dòng trùng. Đây là điều kiện để restart an toàn.

```java
@Bean
JdbcBatchItemWriter<Reconciliation> reconciliationWriter(DataSource dataSource) {
    return new JdbcBatchItemWriterBuilder<Reconciliation>()
            .dataSource(dataSource)
            .sql("""
                 insert into reconciliations
                   (settlement_date, gateway_txn_id, order_code, result, gateway_amount, shopnow_amount)
                 values (:date, :txnId, :orderCode, :result, :gatewayAmount, :shopnowAmount)
                 on conflict (settlement_date, gateway_txn_id) do update
                   set result = excluded.result, shopnow_amount = excluded.shopnow_amount
                 """)
            .itemSqlParameterSourceProvider(r -> new MapSqlParameterSource()
                    .addValue("date", r.settlementDate())
                    .addValue("txnId", r.gatewayTxnId())
                    .addValue("orderCode", r.orderCode())
                    .addValue("result", r.result().name())
                    .addValue("gatewayAmount", r.gatewayAmount())
                    .addValue("shopnowAmount", r.shopnowAmount()))
            .build();
}
```

`JdbcBatchItemWriter` gửi 1.000 câu `INSERT` trong một lần gọi JDBC batch, nhanh hơn nhiều so với `saveAll()` của JPA (JPA còn đưa từng entity vào persistence context). Ràng buộc duy nhất `(settlement_date, gateway_txn_id)` cùng `on conflict` khiến việc ghi lại một chunk (khi restart hay khi scan sau lỗi) không sinh dữ liệu trùng.

### 4.4 Step chịu lỗi và listener ghi lại bản ghi bị bỏ qua

Đoạn code dưới đây ghép reader, processor, writer thành step chunk 1.000, bật skip cho dữ liệu hỏng và retry cho lỗi tạm thời của database.

```java
@Bean
Step reconcileStep(JobRepository jobRepository, PlatformTransactionManager tx,
                   FlatFileItemReader<GatewayTxn> reader, ReconcileProcessor processor,
                   JdbcBatchItemWriter<Reconciliation> writer, SkippedRecordListener skipListener) {
    return new StepBuilder("reconcile", jobRepository)
            .<GatewayTxn, Reconciliation>chunk(1000, tx)
            .reader(reader)
            .processor(processor)
            .writer(writer)
            .faultTolerant()
            .skip(FlatFileParseException.class)          // dòng CSV sai định dạng
            .skip(InvalidGatewayRecordException.class)   // dữ liệu không hợp lệ
            .skipLimit(500)                              // quá 500 thì dừng: file có vấn đề
            .retry(TransientDataAccessException.class)   // deadlock, mất kết nối tạm thời
            .retryLimit(3)
            .listener(skipListener)
            .build();
}
```

Listener dưới đây ghi các bản ghi bị bỏ qua vào một bảng riêng để bộ phận tài chính xử lý tay. Để ý ba điểm skip tương ứng ba giai đoạn.

```java
@Component
class SkippedRecordListener implements SkipListener<GatewayTxn, Reconciliation> {
    private final JdbcClient jdbc;
    SkippedRecordListener(JdbcClient jdbc) { this.jdbc = jdbc; }

    @Override public void onSkipInRead(Throwable t) { save("READ", null, t); }
    @Override public void onSkipInProcess(GatewayTxn item, Throwable t) { save("PROCESS", item.gatewayTxnId(), t); }
    @Override public void onSkipInWrite(Reconciliation item, Throwable t) { save("WRITE", item.gatewayTxnId(), t); }

    private void save(String phase, String txnId, Throwable t) {
        jdbc.sql("insert into reconciliation_skips(phase, gateway_txn_id, reason) values (?, ?, ?)")
            .params(phase, txnId, String.valueOf(t.getMessage()))
            .update();
    }
}
```

Kết quả: một dòng CSV hỏng không còn dừng cả job; nó được ghi vào `reconciliation_skips` và job chạy tiếp. Nếu số dòng hỏng vượt 500, step dừng ở trạng thái `FAILED`, đội vận hành kiểm tra file, và có thể chạy lại sau khi cổng thanh toán gửi file đúng.

### 4.5 Job, tham số và cách chạy

Job ghép các step theo thứ tự. Tham số `settlementDate` là identifying, nên mỗi ngày là một job instance riêng.

```java
@Bean
Job reconcilePaymentsJob(JobRepository jobRepository, Step importStep,
                         Step reconcileStep, Step exportReportStep) {
    return new JobBuilder("reconcilePaymentsJob", jobRepository)
            .start(importStep)
            .next(reconcileStep)
            .next(exportReportStep)
            .build();
}

// Chạy từ code (ví dụ endpoint quản trị hoặc scheduler)
JobParameters params = new JobParametersBuilder()
        .addLocalDate("settlementDate", LocalDate.of(2026, 11, 21))          // identifying
        .addString("inputFile", "/data/settlement/2026-11-21.csv", false)    // không identifying
        .toJobParameters();
jobLauncher.run(reconcilePaymentsJob, params);
```

Với Spring Boot 3, **không** đặt `@EnableBatchProcessing`: Boot tự cấu hình `JobRepository`, `JobLauncher` và tạo bảng metadata (`spring.batch.jdbc.initialize-schema`), còn `@EnableBatchProcessing` sẽ tắt phần tự cấu hình đó. Boot mặc định chạy job lúc khởi động (`spring.batch.job.enabled=true`); có nhiều job thì phải chọn bằng `spring.batch.job.name`. Cách phổ biến trên Kubernetes là chạy mỗi lần đối soát bằng một `CronJob`: container khởi động, chạy job với tham số ngày, rồi thoát với mã lỗi phản ánh kết quả.

Chạy lại sau khi `reconcile` thất bại chỉ cần gọi lại với cùng `settlementDate`: step `importGatewayFile` đã `COMPLETED` được bỏ qua, `reconcile` đọc tiếp từ dòng sau chunk cuối cùng đã commit.

### 4.6 Partitioning theo khoảng id

Khi đối soát chuyển sang đọc từ bảng staging (đã nạp ở step 1), có thể chia theo khoảng id cho 8 worker chạy song song. Đoạn code dưới đây là `Partitioner` và manager step.

```java
@Component
class IdRangePartitioner implements Partitioner {
    private final JdbcClient jdbc;
    IdRangePartitioner(JdbcClient jdbc) { this.jdbc = jdbc; }

    @Override
    public Map<String, ExecutionContext> partition(int gridSize) {
        long min = jdbc.sql("select min(id) from gateway_staging").query(Long.class).single();
        long max = jdbc.sql("select max(id) from gateway_staging").query(Long.class).single();
        long size = (max - min) / gridSize + 1;
        Map<String, ExecutionContext> result = new HashMap<>();
        for (int i = 0; i < gridSize; i++) {
            ExecutionContext ctx = new ExecutionContext();
            ctx.putLong("minId", min + i * size);
            ctx.putLong("maxId", Math.min(min + (i + 1) * size - 1, max));
            result.put("partition" + i, ctx);
        }
        return result;
    }
}

@Bean
Step reconcileManagerStep(JobRepository repo, IdRangePartitioner partitioner, Step reconcileWorkerStep) {
    return new StepBuilder("reconcileManager", repo)
            .partitioner("reconcileWorker", partitioner)
            .step(reconcileWorkerStep)
            .gridSize(8)
            .taskExecutor(new SimpleAsyncTaskExecutor("reconcile-"))
            .build();
}
```

Reader của worker là bean `@StepScope` đọc `#{stepExecutionContext['minId']}` và `['maxId']`, dùng `JdbcPagingItemReader` sắp theo `id`. Mỗi partition có `StepExecution` và `ExecutionContext` riêng, nên khi một partition lỗi, chạy lại chỉ chạy tiếp partition đó. Trên thực tế nên dùng thread pool có giới hạn thay cho `SimpleAsyncTaskExecutor`, và đảm bảo pool kết nối database có ít nhất `gridSize` kết nối cộng phần dư cho JobRepository.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây gặp rất thường xuyên khi job đi từ môi trường thử nghiệm với 10.000 bản ghi lên production với 10 triệu bản ghi.

### 5.1 Writer không idempotent, chạy lại sinh dữ liệu trùng

- **Triệu chứng:** sau khi restart job, báo cáo tài chính có giao dịch bị đếm hai lần.
- **Nguyên nhân:** writer dùng `INSERT` thuần; chunk đang ghi dở lúc lỗi, hoặc một hệ thống ngoài (gửi email, gọi API) không nằm trong transaction của chunk, bị thực hiện lại khi chạy lại.
- **Cách phát hiện:** đếm bản ghi trùng theo khoá nghiệp vụ sau mỗi lần restart; test restart trong môi trường thử nghiệm bằng cách cố ý làm lỗi giữa chừng.
- **Cách sửa:** ràng buộc duy nhất theo khoá nghiệp vụ cùng `ON CONFLICT`/upsert; hành động ra bên ngoài phải kèm idempotency key hoặc tách sang step riêng có đánh dấu đã gửi.

:::pitfall Restart chỉ an toàn khi mọi thao tác ghi đều idempotent
Spring Batch đảm bảo không mất tiến độ, nhưng chunk đang dở lúc sự cố sẽ được xử lý lại. Nếu writer không chịu được việc ghi lại, chạy lại job là nhân đôi dữ liệu.
:::

### 5.2 Job "STARTED" mãi sau khi pod bị kill

- **Triệu chứng:** chạy lại job báo `JobExecutionAlreadyRunningException` dù không có tiến trình nào đang chạy.
- **Nguyên nhân:** tiến trình bị giết đột ngột (`kill -9`, OOM, node chết), không kịp cập nhật trạng thái; `BATCH_JOB_EXECUTION` vẫn ghi `STARTED` và không có `END_TIME`.
- **Cách phát hiện:** truy vấn bảng `BATCH_JOB_EXECUTION` tìm execution `STARTED` có `LAST_UPDATED` cũ hơn nhiều so với thời gian một chunk.
- **Cách sửa:** quy trình vận hành đánh dấu execution đó (và step đang chạy) là `FAILED`, đặt `END_TIME`, rồi restart; nên có công cụ quản trị hoặc script đã kiểm thử thay vì sửa tay trong lúc sự cố. Cho pod thời gian tắt êm đủ dài để chunk đang chạy kết thúc.

### 5.3 Reader phân trang sắp xếp không ổn định

- **Triệu chứng:** sau khi restart (hoặc khi chạy partitioning), một số bản ghi bị bỏ sót, số khác bị xử lý hai lần.
- **Nguyên nhân:** `JdbcPagingItemReader` sắp theo cột không duy nhất (`created_at`), hoặc dữ liệu nguồn bị sửa trong lúc job chạy làm các trang dịch chuyển.
- **Cách phát hiện:** so tổng số bản ghi đọc với số bản ghi nguồn; kiểm tra khoá sắp xếp của reader.
- **Cách sửa:** sắp theo khoá duy nhất, tăng dần (id); đọc từ bảng staging hoặc snapshot không thay đổi trong lúc chạy; Spring Batch phân trang theo kiểu keyset (`WHERE id > ?`) khi khoá sắp xếp đúng.

### 5.4 Chunk quá lớn hoặc quá nhỏ

- **Triệu chứng:** chunk 50.000 làm transaction dài, bộ nhớ cao, mỗi lần skip khi ghi rất chậm; chunk 10 làm job chậm vì quá nhiều commit và cập nhật metadata.
- **Nguyên nhân:** chọn kích thước chunk theo cảm tính.
- **Cách phát hiện:** metric thời gian mỗi chunk và thông lượng bản ghi/giây; thời gian commit trên database.
- **Cách sửa:** bắt đầu khoảng 500–2.000, đo và điều chỉnh; giữ mỗi transaction trong vài giây; khi có nhiều lỗi khi ghi, giảm chunk hoặc chuyển kiểm tra lên processor.

### 5.5 Dùng JPA và persistence context phình to

- **Triệu chứng:** job chậm dần theo thời gian, GC hoạt động liên tục, cuối cùng `OutOfMemoryError`.
- **Nguyên nhân:** reader hoặc writer JPA tích luỹ entity trong persistence context; processor tải entity bằng repository mà không dọn.
- **Cách phát hiện:** heap dump có hàng triệu entity; thời gian mỗi chunk tăng dần.
- **Cách sửa:** ưu tiên reader/writer JDBC cho khối lượng lớn; nếu dùng JPA, dùng `JpaPagingItemReader`/`JpaItemWriter` (chúng flush và clear theo chunk) và tránh truy vấn entity ngoài luồng chunk.

## 6. Trade-off, so sánh và khi nào không dùng

Mục này giúp bạn chọn kiểu step, cách song song và nơi đặt logic.

| Quyết định | Lựa chọn | Khi nào |
|---|---|---|
| Kiểu step | Chunk | Xử lý từng bản ghi trong khối lớn |
| | Tasklet | Một việc đơn lẻ: gọi stored procedure, dọn file, gửi email |
| Reader nguồn database | `JdbcPagingItemReader` | Restart an toàn, thread-safe, dùng được với partitioning |
| | `JdbcCursorItemReader` | Một luồng, nhanh, nhưng giữ một kết nối và cursor suốt step |
| Song song | Một luồng | Đủ nhanh, đơn giản nhất |
| | Partitioning cục bộ | Cần nhanh hơn, dữ liệu chia được theo khoá |
| | Remote partitioning | Một máy không đủ, chấp nhận thêm message broker |
| Logic nặng | Trong processor từng bản ghi | Logic phức tạp, khối lượng vừa |
| | Đẩy xuống SQL theo lô | Khối lượng lớn, logic diễn đạt được bằng SQL |

**Spring Batch hay công cụ khác?**

```text
Dữ liệu đến liên tục, cần xử lý trong vài giây? -> stream (Kafka consumer)
Biến đổi đơn giản trong cùng database?          -> INSERT ... SELECT, stored procedure
Vài nghìn bản ghi, chạy lại từ đầu cũng được?    -> @Scheduled + khoá phân tán
Hàng triệu bản ghi, cần restart, skip, báo cáo?  -> Spring Batch
Hàng tỉ bản ghi, phân tích trên cụm?             -> Spark, Flink
```

Chi phí của Spring Batch là thêm khái niệm và bảng metadata; đổi lại bạn có khả năng chạy lại chính xác và một lịch sử đầy đủ của mọi lần chạy, điều rất khó tự làm cho đúng.

## 7. Vận hành production

Mục này tập trung vào cách chạy, theo dõi và xử lý sự cố job trên môi trường thật.

**Lên lịch và chạy:**

- Chạy job bằng Kubernetes `CronJob` (hoặc công cụ điều phối như Airflow) thay vì `@Scheduled` trong service nhiều replica, để tránh chạy trùng và để tài nguyên của job không ảnh hưởng service phục vụ người dùng.
- Đặt `concurrencyPolicy: Forbid` cho `CronJob`; JobRepository cũng chặn hai execution đồng thời của cùng một instance, nhưng không chặn hai instance khác tham số.
- Ứng dụng thoát với mã lỗi khác 0 khi job `FAILED` (`System.exit(SpringApplication.exit(context))`), để hệ thống điều phối biết và cảnh báo.

**Metric cần theo dõi** (Spring Batch 5 ghi qua Micrometer):

| Metric | Ý nghĩa | Cảnh báo khi |
|---|---|---|
| `spring.batch.job` (thời gian, theo trạng thái) | Thời gian mỗi lần chạy job | Vượt khung giờ cho phép (phải xong trước 8 giờ) |
| `spring.batch.step` | Thời gian từng step | Một step chậm bất thường so với lịch sử |
| `spring.batch.item.read`, `spring.batch.chunk.write` | Thời gian đọc, ghi | Ghi chậm dần (database, khoá) |
| Số bản ghi skip (từ `BATCH_STEP_EXECUTION`) | Chất lượng dữ liệu đầu vào | Tăng đột biến so với ngày thường |
| Execution `STARTED` có `LAST_UPDATED` cũ | Job chết không cập nhật trạng thái | Quá vài lần thời gian một chunk |

**Truy vấn nhanh JobRepository:**

```sql
select je.job_execution_id, ji.job_name, je.status, je.start_time, je.end_time,
       se.step_name, se.read_count, se.write_count, se.read_skip_count,
       se.process_skip_count, se.write_skip_count, se.rollback_count
from batch_job_execution je
join batch_job_instance ji on ji.job_instance_id = je.job_instance_id
join batch_step_execution se on se.job_execution_id = je.job_execution_id
where ji.job_name = 'reconcilePaymentsJob'
order by je.job_execution_id desc, se.step_execution_id
limit 20;
```

Kết quả cho biết lần chạy nào lỗi, ở step nào, đã đọc bao nhiêu, bỏ qua bao nhiêu và rollback bao nhiêu lần. Bảng metadata tăng dần theo thời gian; cần job dọn các execution cũ (ví dụ giữ 90 ngày).

**Checklist trước khi đưa job lên production:**

- Writer idempotent; đã test restart bằng cách cố ý làm lỗi ở giữa.
- Reader sắp theo khoá duy nhất; dữ liệu nguồn không thay đổi trong lúc chạy (staging, snapshot, file lưu trữ).
- `skipLimit` có giá trị hợp lý và listener ghi lại bản ghi bị bỏ qua.
- Pool kết nối đủ cho số partition cộng JobRepository; job không chạy chung tài nguyên với service phục vụ người dùng.
- Có quy trình đã kiểm thử để đánh dấu execution `STARTED` bị kẹt thành `FAILED`.
- Cảnh báo khi job chạy quá khung giờ hoặc số skip tăng bất thường.

**Case study (kịch bản minh hoạ):** đối soát ngày cao điểm có 25 triệu giao dịch, job chạy quá 8 giờ sáng. Metric cho thấy step `reconcile` chiếm 90% thời gian, và trong đó phần lớn là 25 triệu câu tra cứu `payments` từ processor. Đội chuyển sang nạp file vào staging, đối soát bằng truy vấn `JOIN` theo từng khoảng id trong writer, rồi chia 8 partition. Thời gian giảm từ hơn 6 giờ xuống dưới 1 giờ (số liệu minh hoạ), và nhờ partition, một lần lỗi giữa chừng chỉ phải chạy lại phần còn dở.

## 8. Góc phỏng vấn

Câu hỏi về batch thường kiểm tra bạn có hiểu restart và idempotent hay chỉ biết khai báo reader, writer.

:::interview "Spring Batch xử lý theo chunk thế nào? Job lỗi giữa chừng thì chạy lại từ đâu?"
**Câu trả lời tốt:** Step chunk mở transaction, đọc và xử lý từng bản ghi tới đủ N, ghi cả nhóm, lưu vị trí đọc vào ExecutionContext trong JobRepository, rồi commit; dữ liệu và vị trí đọc commit cùng nhau. Job instance xác định bởi tên job và tham số identifying; chạy lại với cùng tham số tạo execution mới cho instance đó, bỏ qua step đã hoàn tất và mở reader từ vị trí đã lưu của step lỗi. Điều kiện để đúng: reader có vị trí ổn định (file không đổi, sắp theo khoá duy nhất) và writer idempotent, vì chunk đang dở lúc lỗi sẽ được xử lý lại.

**Câu trả lời bị trừ điểm:** "Chạy lại từ đầu", hoặc không nhắc tới idempotent.
:::

:::interview "Job 10 triệu bản ghi vừa chậm vừa hay dừng vì vài bản ghi lỗi. Bạn xử lý thế nào?"
**Câu trả lời tốt:** Về lỗi: bật `faultTolerant`, skip các exception dữ liệu hỏng với `skipLimit` hợp lý làm chốt an toàn, retry lỗi tạm thời của database, ghi bản ghi bị bỏ qua qua `SkipListener`. Kiểm tra dữ liệu trong processor để tránh skip khi ghi, vì skip khi ghi buộc Spring Batch xử lý lại cả chunk từng bản ghi. Về tốc độ: đo trước xem thời gian ở đâu; thường là tra cứu từng bản ghi hoặc writer JPA, nên chuyển sang JDBC batch và truy vấn theo lô; sau đó mới partition theo khoảng id, nhớ tăng pool kết nối và kiểm tra database còn dư năng lực.

**Câu trả lời bị trừ điểm:** "Tăng số thread lên" mà không đo, hoặc "bắt Exception rồi bỏ qua".
:::

## Key takeaways

- Step chunk commit theo nhóm N bản ghi; dữ liệu và vị trí đọc trong JobRepository commit cùng một transaction.
- Job instance = tên job + tham số identifying; chạy lại cùng tham số sẽ tiếp tục từ step và vị trí đã lưu.
- Restart chỉ an toàn khi reader có thứ tự ổn định và writer idempotent (upsert, ràng buộc duy nhất).
- Skip có `skipLimit` làm chốt an toàn; skip khi ghi rất tốn vì phải xử lý lại từng bản ghi, nên kiểm tra sớm ở processor.
- Partitioning giữ được restart theo từng partition; giới hạn thường là database, không phải CPU.
- Trên Boot 3 không dùng `@EnableBatchProcessing`; chạy job bằng CronJob, theo dõi thời gian, số skip và execution bị kẹt.
