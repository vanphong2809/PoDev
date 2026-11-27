---
id: art-spring-batch
slug: spring-batch
title: "Spring Batch: xử lý theo chunk, chạy lại job lỗi, skip/retry và partitioning"
summary: "Xử lý hàng triệu bản ghi bằng Spring Batch: job, step, chunk, JobRepository; chạy lại job lỗi từ đúng chỗ dừng; bỏ qua bản ghi hỏng bằng skip/retry; tăng tốc bằng partitioning và vận hành job trên production."
topic: spring
subtopic: "Spring Batch"
level: advanced
readTimeMin: 30
tags: [spring-batch, chunk, job-repository, restart, skip-retry, partitioning]
updatedAt: 2026-11-27
relatedQuestions: [q-spring-43, q-spring-44]
relatedArticles: [spring-transactional, spring-data-jpa-performance, spring-boot-production, spring-application-context-internals]
---

Job đối soát giao dịch chạy lúc 1 giờ sáng. Nó xử lý tới bản ghi thứ 7.400.000 trong số 10 triệu thì gặp một dòng CSV sai định dạng, và dừng hẳn. Sáng ra, đội vận hành chỉ còn hai lựa chọn tồi: chạy lại từ đầu mất 4 tiếng, hoặc sửa tay dữ liệu và hy vọng không bản ghi nào bị ghi hai lần.

Spring Batch tồn tại để giải đúng bài toán này. Nó xử lý khối lượng lớn theo từng phần nhỏ, ghi nhớ đã làm tới đâu, bỏ qua bản ghi hỏng một cách có kiểm soát, và chạy tiếp từ đúng chỗ dừng.

## 1. Tổng quan: Spring Batch là gì và tại sao cần

Mục này trả lời ba câu hỏi: xử lý lô (batch) khác xử lý request thế nào, Spring Batch giải quyết những vấn đề gì mà một vòng `for` không giải được, và khi nào không nên dùng nó.

### 1.1 Vấn đề cần giải quyết

Mỗi đêm, cổng thanh toán gửi cho **ShopNow** một file CSV chứa khoảng 10 triệu giao dịch của ngày hôm trước. Job đối soát phải làm ba việc:

1. đọc từng dòng, so với bảng `payments` của ShopNow;
2. ghi kết quả vào bảng `reconciliations`: khớp, lệch số tiền, thiếu bên ShopNow, hay thiếu bên cổng;
3. tạo báo cáo cho bộ phận tài chính trước 8 giờ sáng.

Phiên bản đầu là một method `@Scheduled`: đọc file bằng vòng lặp, gọi `save()` cho từng dòng, tất cả trong một transaction lớn. Nó gặp đủ loại sự cố:

- **Transaction quá dài.** Transaction kéo dài hàng giờ, giữ khoá và làm phình WAL của PostgreSQL. Lỗi ở dòng cuối cùng làm rollback toàn bộ.
- **Commit từng dòng thì chậm và mù.** Đổi sang commit từng dòng thì chậm (10 triệu lần commit), và khi lỗi giữa chừng thì không biết đã ghi tới đâu.
- **Một dòng hỏng dừng cả job.** Không có cách nào nói "bỏ qua dòng này, ghi lại để xem sau".
- **Mất dấu khi bị khởi động lại.** Pod bị Kubernetes khởi động lại lúc 3 giờ sáng, và job biến mất không để lại dấu vết.

### 1.2 Spring Batch là gì

**Spring Batch** là framework để viết các **job xử lý lô**: chương trình chạy không cần người tương tác, xử lý một khối dữ liệu lớn rồi kết thúc.

Nó cung cấp sẵn ba thứ rất khó tự làm cho đúng:

- **Xử lý theo chunk.** Đọc và xử lý từng bản ghi, nhưng ghi và commit theo nhóm, ví dụ 1.000 bản ghi một lần.
- **JobRepository.** Đây là các bảng trong database, ghi lại: job nào đã chạy, với tham số nào, tới bước nào, đọc tới bản ghi thứ bao nhiêu. Nhờ đó, job lỗi chạy lại được **từ đúng chỗ dừng**.
- **Chịu lỗi có kiểm soát.** Bỏ qua (skip) tối đa N bản ghi hỏng, thử lại (retry) khi gặp lỗi tạm thời, kèm listener ghi lại những bản ghi bị bỏ qua.

**Một hình ảnh để dễ nhớ:** một kho hàng cần chuyển 10.000 thùng sang kho mới.

- Không ai bê từng thùng rồi ký biên bản mỗi lần: quá chậm.
- Cũng không ai chất hết lên một chuyến xe khổng lồ: lật xe là mất tất cả.
- Người ta xếp mỗi xe 100 thùng (**chunk**). Mỗi xe tới nơi thì ký biên bản (**commit**), và ghi vào sổ "đã chuyển xong xe số 37" (**JobRepository**).
- Xe số 38 gặp sự cố thì hôm sau tiếp tục từ xe 38.
- Thùng nào móp méo thì để riêng và ghi vào danh sách (**skip**), không dừng cả kho.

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

- **Đối soát, quyết toán:** so giao dịch với ngân hàng, cổng thanh toán; tính tiền trả cho người bán.
- **Nhập, xuất dữ liệu lớn:** nạp file sản phẩm của nhà cung cấp; xuất dữ liệu cho kho dữ liệu phân tích.
- **Di chuyển, làm sạch dữ liệu:** chuyển dữ liệu sang schema mới, mã hoá lại cột nhạy cảm, xoá dữ liệu quá hạn lưu trữ.
- **Tính toán định kỳ:** điểm thưởng khách hàng cuối tháng, báo cáo tồn kho, gửi email hàng loạt.

### 1.4 Vì sao chọn Spring Batch (và khi nào không)

| Cách | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Vòng lặp trong `@Scheduled` | Đơn giản, không thêm gì | Không chạy lại từ chỗ dừng, không skip, khó theo dõi | Vài nghìn bản ghi, chạy lại từ đầu cũng được |
| Một câu SQL `INSERT ... SELECT` | Nhanh nhất, database tự làm | Khó xử lý logic phức tạp, lỗi một dòng là hỏng cả câu | Biến đổi đơn giản trong cùng database |
| **Spring Batch** | Chunk, restart, skip/retry, metadata, partitioning có sẵn | Thêm bảng metadata, khái niệm cần học | Hàng trăm nghìn tới hàng trăm triệu bản ghi, cần chạy lại an toàn |
| Spark, Flink | Phân tán trên cụm, dữ liệu cực lớn | Hạ tầng nặng, đội phải biết công cụ mới | Hàng tỉ bản ghi, phân tích dữ liệu |

**Khi nào không nên dùng Spring Batch:**

- **Dữ liệu đến liên tục và cần xử lý trong vài giây**, như sự kiện đơn hàng: dùng xử lý luồng (stream), ví dụ Kafka consumer.
- **Việc nhỏ chạy vài giây**, chạy lại từ đầu cũng không sao: `@Scheduled` kèm khoá phân tán là đủ.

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

**Mô hình tư duy:** một job lô tốt có ba tính chất.

1. **Chia nhỏ:** mỗi transaction chỉ ôm một chunk.
2. **Nhớ được:** sau mỗi chunk, vị trí đọc được lưu trong cùng transaction với dữ liệu. Nhờ vậy dữ liệu và "sổ ghi chép" không bao giờ lệch nhau.
3. **Làm lại được:** chạy lại một phần không tạo ra bản ghi trùng. Nói cách khác, thao tác ghi phải idempotent.

## 3. Cơ chế hoạt động

Mục này giải thích bốn cơ chế: vòng lặp chunk, cách restart hoạt động, skip và retry, và cách partitioning chia việc.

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

1. **Mở transaction**, bằng `PlatformTransactionManager` bạn cấu hình cho step.
2. **Đọc** từng bản ghi cho tới khi đủ `chunkSize`. Reader tự nhớ vị trí hiện tại: dòng thứ mấy của file, hay trang thứ mấy của truy vấn.
3. **Xử lý** từng bản ghi. Processor trả về `null` nếu muốn lọc bỏ bản ghi, ví dụ giao dịch thử nghiệm.
4. **Ghi** cả nhóm một lần. Writer nhận `Chunk<T>` (từ Spring Batch 5; bản 4 nhận `List<T>`).
5. **Lưu trạng thái.** Reader ghi vị trí vào `ExecutionContext` của step. Spring Batch cập nhật bảng `BATCH_STEP_EXECUTION` (số bản ghi đã đọc, đã ghi, đã bỏ qua) và bảng `BATCH_STEP_EXECUTION_CONTEXT`.
6. **Commit.** Khi JobRepository và dữ liệu nghiệp vụ dùng chung database, bước 4 và bước 5 nằm trong cùng một transaction. Vì vậy hoặc cả hai cùng thành công, hoặc cả hai cùng rollback.

**Hệ quả:** 10 triệu bản ghi với chunk 1.000 là 10.000 transaction ngắn. Lỗi ở chunk thứ 7.401 chỉ làm rollback 1.000 bản ghi của chunk đó. 7.400 chunk trước đã nằm an toàn trong database, và JobRepository biết chính xác điều đó.

### 3.2 Restart dựa vào đâu

Spring Batch phân biệt hai khái niệm: **JobInstance** (một lần chạy logic, ví dụ "đối soát ngày 21/11") và **JobExecution** (một lần thử chạy instance đó). Sơ đồ dưới cho thấy chúng quan hệ thế nào khi chạy lại:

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

1. **Cùng tham số identifying thì tiếp tục instance cũ.** Tham số khác nghĩa là một instance mới.
2. **Step đã `COMPLETED` không chạy lại**, trừ khi đặt `allowStartIfComplete(true)`. Step `FAILED` thì mở reader với `ExecutionContext` đã lưu, và đọc tiếp từ vị trí đó.
3. **Instance đã `COMPLETED` không chạy lại được** với cùng tham số. Muốn chạy lại có chủ đích, hãy thêm một tham số khác (ví dụ `run.id`), tức là tạo một instance mới.

**Điều kiện để restart đúng:** reader phải **lưu được vị trí**, và vị trí đó phải **còn ý nghĩa** ở lần chạy sau.

- Với file CSV không đổi, "dòng thứ 7.400.001" vẫn là đúng dòng đó.
- Nhưng với truy vấn `SELECT ... ORDER BY created_at` trên một bảng đang bị ghi thêm, thứ tự có thể khác đi giữa hai lần chạy. Reader phân trang phải sắp theo một khoá duy nhất và ổn định (thường là id), để restart không bỏ sót hay lặp bản ghi.

### 3.3 Skip và retry hoạt động thế nào

Khi bật `faultTolerant()`, step xử lý lỗi khác nhau tuỳ giai đoạn.

**Lỗi khi đọc** (ví dụ dòng CSV sai định dạng). Nếu exception thuộc loại được skip và chưa vượt `skipLimit`, bản ghi bị bỏ qua, listener `onSkipInRead` được gọi, và step đọc tiếp.

**Lỗi khi xử lý.** Với lỗi được khai báo retry, processor được gọi lại, tối đa `retryLimit` lần. Hết lượt thử, hoặc gặp lỗi thuộc loại skip, thì bản ghi bị bỏ qua.

**Lỗi khi ghi.** Trường hợp này phức tạp hơn. Writer ghi cả nhóm một lần, nên Spring Batch không biết bản ghi nào gây lỗi. Nó làm như sau:

1. rollback cả chunk;
2. **xử lý lại từng bản ghi một**, mỗi bản ghi một transaction riêng (gọi là scan);
3. tìm ra bản ghi hỏng, skip nó, và ghi các bản ghi còn lại.

```text
 write(1000 item) -> lỗi DataIntegrityViolation (skippable)
   rollback chunk
   scan: write([item1]) commit, write([item2]) commit, ... write([item537]) lỗi -> skip
         ... write([item1000]) commit
   (chunk này chậm hơn rất nhiều so với bình thường)
```

Hai hệ quả thực tế:

- **Skip khi ghi rất tốn kém.** Nếu bản ghi lỗi xuất hiện thường xuyên, job chậm hẳn đi. Kiểm tra dữ liệu ngay trong processor (trả về `null`, hoặc ném exception được skip **trước** khi tới writer) rẻ hơn nhiều so với để database phát hiện lỗi.
- **`skipLimit` là chốt an toàn.** Vượt `skipLimit` thì step chuyển sang `FAILED`. 5 dòng hỏng là chuyện bình thường; 50.000 dòng hỏng nghĩa là file sai định dạng, và không nên "bỏ qua cho xong".

### 3.4 Song song hoá: multi-threaded step và partitioning

Khi một luồng xử lý không đủ nhanh, có hai cách phổ biến để chạy song song trong cùng một tiến trình:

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

Partitioning còn chạy được trên nhiều tiến trình (remote partitioning, qua message broker với Spring Batch Integration). Nhưng bản cục bộ dùng thread pool đã đủ cho phần lớn nhu cầu.

Lưu ý: giới hạn thực tế thường nằm ở database, không phải CPU. 8 partition là 8 kết nối cùng ghi, và chỉ nhanh hơn khi database còn dư năng lực.

## 4. Sử dụng trong thực tế

Mục này dựng job đối soát của ShopNow theo từng phần: reader, processor, writer, step chịu lỗi, job và cách chạy lại, rồi partitioning.

### 4.1 Reader đọc file CSV của cổng thanh toán

Đoạn code dưới đây khai báo reader cho file CSV. Để ý hai chỗ:

- `@StepScope` cho phép lấy đường dẫn file từ tham số của job;
- `name(...)` là khoá dùng để lưu vị trí đọc vào ExecutionContext.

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

`FlatFileItemReader` mặc định lưu số dòng đã đọc sau mỗi chunk. Khi restart, nó mở lại file và bỏ qua đúng số dòng đó.

Vì vậy file đầu vào **không được thay đổi** giữa hai lần chạy. Trước khi xử lý, job nên chép file vào một thư mục lưu trữ riêng, với tên cố định theo ngày.

### 4.2 Processor kiểm tra và biến đổi

Processor dưới đây lọc bỏ giao dịch thử nghiệm và kiểm tra dữ liệu trước khi tới writer. Để ý hai cách xử lý khác nhau: trả về `null` để **lọc**, và ném exception nghiệp vụ để **skip**.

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

Lưu ý về hiệu năng: tra cứu từng bản ghi một (`findByOrderCode`) nghĩa là 10 triệu câu truy vấn. Với khối lượng lớn, có hai cách nhanh hơn:

- nạp file vào một bảng staging ở step trước, rồi đối soát bằng truy vấn `JOIN` theo lô;
- hoặc trong writer, tra cứu cả chunk một lần (`WHERE order_code IN (...)`).

Ví dụ trên được giữ đơn giản để thấy rõ vai trò của processor.

### 4.3 Writer ghi theo lô và idempotent

Writer dưới đây có hai đặc điểm: dùng JDBC batch thay vì JPA, và dùng `ON CONFLICT` để việc ghi lại cùng một bản ghi không tạo ra dòng trùng. Đặc điểm thứ hai là điều kiện để restart an toàn.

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

Vì sao cách viết này tốt:

- **Nhanh:** `JdbcBatchItemWriter` gửi 1.000 câu `INSERT` trong một lần gọi JDBC batch. Cách này nhanh hơn nhiều so với `saveAll()` của JPA, vốn còn phải đưa từng entity vào persistence context.
- **Idempotent:** ràng buộc duy nhất `(settlement_date, gateway_txn_id)` cùng `on conflict` khiến việc ghi lại một chunk (khi restart, hay khi scan sau lỗi) không sinh ra dữ liệu trùng.

### 4.4 Step chịu lỗi và listener ghi lại bản ghi bị bỏ qua

Đoạn code dưới đây ghép reader, processor, writer thành một step chunk 1.000. Nó bật skip cho dữ liệu hỏng, và retry cho lỗi tạm thời của database.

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

Listener dưới đây ghi các bản ghi bị bỏ qua vào một bảng riêng, để bộ phận tài chính xử lý tay. Để ý ba method, ứng với ba giai đoạn có thể skip.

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

Kết quả:

- Một dòng CSV hỏng không còn dừng cả job. Nó được ghi vào `reconciliation_skips`, và job chạy tiếp.
- Nếu số dòng hỏng vượt 500, step dừng ở trạng thái `FAILED`. Đội vận hành kiểm tra file, và chạy lại sau khi cổng thanh toán gửi file đúng.

### 4.5 Job, tham số và cách chạy

Job ghép các step theo thứ tự. Tham số `settlementDate` là identifying, nên mỗi ngày đối soát là một job instance riêng.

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

Ba điều cần biết khi chạy job với Spring Boot 3:

- **Không đặt `@EnableBatchProcessing`.** Boot tự cấu hình `JobRepository`, `JobLauncher`, và tạo bảng metadata (`spring.batch.jdbc.initialize-schema`). Đặt `@EnableBatchProcessing` sẽ tắt phần tự cấu hình này.
- **Boot mặc định chạy job lúc khởi động** (`spring.batch.job.enabled=true`). Nếu có nhiều job, phải chọn job cần chạy bằng `spring.batch.job.name`.
- **Trên Kubernetes**, cách phổ biến là chạy mỗi lần đối soát bằng một `CronJob`: container khởi động, chạy job với tham số ngày, rồi thoát với mã lỗi phản ánh kết quả.

**Chạy lại sau khi `reconcile` thất bại** chỉ cần gọi lại với cùng `settlementDate`. Step `importGatewayFile` đã `COMPLETED` sẽ được bỏ qua, còn `reconcile` đọc tiếp từ dòng ngay sau chunk cuối cùng đã commit.

### 4.6 Partitioning theo khoảng id

Khi đối soát chuyển sang đọc từ bảng staging (đã nạp ở step 1), có thể chia dữ liệu theo khoảng id cho 8 worker chạy song song. Đoạn code dưới đây gồm `Partitioner` (chia khoảng) và manager step (điều phối).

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

Cách các phần phối hợp:

- **Reader của worker** là một bean `@StepScope`, đọc `#{stepExecutionContext['minId']}` và `['maxId']` để biết khoảng id của mình. Nó dùng `JdbcPagingItemReader` sắp theo `id`.
- **Mỗi partition có `StepExecution` và `ExecutionContext` riêng.** Khi một partition lỗi, lần chạy lại chỉ chạy tiếp đúng partition đó.

Hai lưu ý khi dùng thật:

- Nên dùng thread pool có giới hạn, thay cho `SimpleAsyncTaskExecutor`.
- Connection pool của database phải có ít nhất `gridSize` kết nối, cộng thêm phần dư cho JobRepository.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây rất hay gặp khi job đi từ môi trường thử nghiệm với 10.000 bản ghi lên production với 10 triệu bản ghi.

### 5.1 Writer không idempotent, chạy lại sinh dữ liệu trùng

- **Triệu chứng:** sau khi restart job, báo cáo tài chính có giao dịch bị đếm hai lần.
- **Nguyên nhân:** writer dùng `INSERT` thuần. Khi chạy lại, có hai thứ bị làm lại:
  - chunk đang ghi dở lúc xảy ra lỗi;
  - các hành động với hệ thống ngoài (gửi email, gọi API) vốn không nằm trong transaction của chunk.
- **Cách phát hiện:** sau mỗi lần restart, đếm bản ghi trùng theo khoá nghiệp vụ; ở môi trường thử nghiệm, test restart bằng cách cố ý làm lỗi giữa chừng.
- **Cách sửa:** đặt ràng buộc duy nhất theo khoá nghiệp vụ, kết hợp `ON CONFLICT` hoặc upsert. Hành động ra bên ngoài phải kèm idempotency key, hoặc tách sang một step riêng có đánh dấu "đã gửi".

:::pitfall Restart chỉ an toàn khi mọi thao tác ghi đều idempotent
Spring Batch bảo đảm không mất tiến độ, nhưng chunk đang dở lúc sự cố sẽ được xử lý lại.

Nếu writer không chịu được việc ghi lại, chạy lại job đồng nghĩa với nhân đôi dữ liệu.
:::

### 5.2 Job "STARTED" mãi sau khi pod bị kill

- **Triệu chứng:** chạy lại job báo `JobExecutionAlreadyRunningException` dù không có tiến trình nào đang chạy.
- **Nguyên nhân:** tiến trình bị giết đột ngột (`kill -9`, OOM, node chết), không kịp cập nhật trạng thái. Bảng `BATCH_JOB_EXECUTION` vẫn ghi `STARTED` và không có `END_TIME`.
- **Cách phát hiện:** truy vấn bảng `BATCH_JOB_EXECUTION`, tìm execution `STARTED` có `LAST_UPDATED` cũ hơn nhiều so với thời gian chạy một chunk.
- **Cách sửa:**
  - đánh dấu execution đó (và step đang chạy) là `FAILED`, đặt `END_TIME`, rồi restart;
  - nên có công cụ quản trị hoặc script đã kiểm thử sẵn, thay vì sửa tay trong lúc sự cố;
  - cho pod đủ thời gian tắt êm, để chunk đang chạy kịp kết thúc.

### 5.3 Reader phân trang sắp xếp không ổn định

- **Triệu chứng:** sau khi restart (hoặc khi chạy partitioning), một số bản ghi bị bỏ sót, số khác bị xử lý hai lần.
- **Nguyên nhân:** `JdbcPagingItemReader` sắp theo một cột không duy nhất (`created_at`); hoặc dữ liệu nguồn bị sửa trong lúc job chạy, làm các trang bị dịch chuyển.
- **Cách phát hiện:** so tổng số bản ghi đã đọc với số bản ghi nguồn; kiểm tra khoá sắp xếp của reader.
- **Cách sửa:** sắp theo một khoá duy nhất, tăng dần (id); đọc từ bảng staging hoặc một snapshot không thay đổi trong lúc chạy. Khi khoá sắp xếp đúng, Spring Batch phân trang theo kiểu keyset (`WHERE id > ?`).

### 5.4 Chunk quá lớn hoặc quá nhỏ

- **Triệu chứng:** có hai thái cực:
  - chunk 50.000: transaction dài, tốn bộ nhớ, mỗi lần skip khi ghi rất chậm;
  - chunk 10: job chậm vì quá nhiều lần commit và cập nhật metadata.
- **Nguyên nhân:** chọn kích thước chunk theo cảm tính.
- **Cách phát hiện:** metric thời gian mỗi chunk và thông lượng (bản ghi/giây); thời gian commit trên database.
- **Cách sửa:** bắt đầu trong khoảng 500–2.000, rồi đo và điều chỉnh; giữ mỗi transaction trong vài giây. Khi có nhiều lỗi lúc ghi, giảm chunk, hoặc chuyển việc kiểm tra lên processor.

### 5.5 Dùng JPA và persistence context phình to

- **Triệu chứng:** job chậm dần theo thời gian, GC hoạt động liên tục, cuối cùng `OutOfMemoryError`.
- **Nguyên nhân:** reader hoặc writer JPA tích luỹ entity trong persistence context; hoặc processor tải entity bằng repository mà không dọn.
- **Cách phát hiện:** heap dump có hàng triệu entity; thời gian mỗi chunk tăng dần theo thời gian.
- **Cách sửa:** với khối lượng lớn, ưu tiên reader/writer JDBC. Nếu dùng JPA, hãy dùng `JpaPagingItemReader`/`JpaItemWriter` (chúng tự flush và clear theo chunk), và tránh truy vấn entity ở ngoài luồng chunk.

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

Chi phí của Spring Batch là thêm khái niệm cần học và thêm bảng metadata. Đổi lại, bạn có khả năng chạy lại chính xác, và một lịch sử đầy đủ của mọi lần chạy; đây là những thứ rất khó tự làm cho đúng.

## 7. Vận hành production

Mục này tập trung vào cách chạy, theo dõi và xử lý sự cố job trên môi trường thật.

**Lên lịch và chạy:**

- **Chạy job bằng Kubernetes `CronJob`** (hoặc công cụ điều phối như Airflow), thay vì `@Scheduled` trong một service có nhiều replica. Cách này tránh chạy trùng, và giữ tài nguyên của job tách khỏi service đang phục vụ người dùng.
- **Đặt `concurrencyPolicy: Forbid` cho `CronJob`.** JobRepository có chặn hai execution đồng thời của cùng một instance, nhưng không chặn hai instance có tham số khác nhau.
- **Thoát với mã lỗi khác 0 khi job `FAILED`** (`System.exit(SpringApplication.exit(context))`), để hệ thống điều phối biết và cảnh báo.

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

Kết quả cho biết: lần chạy nào lỗi, lỗi ở step nào, đã đọc bao nhiêu, bỏ qua bao nhiêu, và rollback bao nhiêu lần.

Lưu ý: bảng metadata tăng dần theo thời gian. Cần một job dọn các execution cũ, ví dụ chỉ giữ 90 ngày gần nhất.

**Checklist trước khi đưa job lên production:**

- Writer idempotent; đã test restart bằng cách cố ý làm lỗi ở giữa.
- Reader sắp theo khoá duy nhất; dữ liệu nguồn không thay đổi trong lúc chạy (staging, snapshot, file lưu trữ).
- `skipLimit` có giá trị hợp lý và listener ghi lại bản ghi bị bỏ qua.
- Pool kết nối đủ cho số partition cộng JobRepository; job không chạy chung tài nguyên với service phục vụ người dùng.
- Có quy trình đã kiểm thử để đánh dấu execution `STARTED` bị kẹt thành `FAILED`.
- Cảnh báo khi job chạy quá khung giờ hoặc số skip tăng bất thường.

**Case study (kịch bản minh hoạ):**

- **Hiện tượng:** ngày cao điểm có 25 triệu giao dịch, job đối soát chạy quá 8 giờ sáng.
- **Đo đạc:** metric cho thấy step `reconcile` chiếm 90% thời gian, và phần lớn trong đó là 25 triệu câu tra cứu `payments` từ processor.
- **Cách sửa:** nạp file vào bảng staging; đối soát bằng truy vấn `JOIN` theo từng khoảng id ngay trong writer; rồi chia 8 partition.
- **Kết quả:** thời gian giảm từ hơn 6 giờ xuống dưới 1 giờ (số liệu minh hoạ). Nhờ partition, một lần lỗi giữa chừng chỉ phải chạy lại phần còn dở.

## 8. Góc phỏng vấn

Câu hỏi về batch thường kiểm tra xem bạn có hiểu restart và idempotent, hay chỉ biết khai báo reader, writer.

:::interview "Spring Batch xử lý theo chunk thế nào? Job lỗi giữa chừng thì chạy lại từ đâu?"
**Câu trả lời tốt:**

- **Chunk:** step mở transaction, đọc và xử lý từng bản ghi cho tới đủ N, ghi cả nhóm, lưu vị trí đọc vào ExecutionContext trong JobRepository, rồi commit. Dữ liệu và vị trí đọc được commit cùng nhau.
- **Restart:** job instance được xác định bởi tên job và tham số identifying. Chạy lại với cùng tham số tạo một execution mới cho instance đó: bỏ qua các step đã hoàn tất, và mở reader của step lỗi từ vị trí đã lưu.
- **Điều kiện để đúng:** reader có vị trí ổn định (file không đổi, sắp theo khoá duy nhất), và writer idempotent, vì chunk đang dở lúc lỗi sẽ được xử lý lại.

**Câu trả lời bị trừ điểm:** "Chạy lại từ đầu", hoặc không nhắc tới idempotent.
:::

:::interview "Job 10 triệu bản ghi vừa chậm vừa hay dừng vì vài bản ghi lỗi. Bạn xử lý thế nào?"
**Câu trả lời tốt:**

- **Về lỗi:**
  - bật `faultTolerant`; skip các exception dữ liệu hỏng, với `skipLimit` hợp lý làm chốt an toàn;
  - retry các lỗi tạm thời của database;
  - ghi lại bản ghi bị bỏ qua qua `SkipListener`;
  - kiểm tra dữ liệu ngay trong processor để tránh skip khi ghi, vì skip khi ghi buộc Spring Batch xử lý lại cả chunk từng bản ghi một.
- **Về tốc độ:**
  - đo trước xem thời gian nằm ở đâu; thường là tra cứu từng bản ghi, hoặc writer JPA;
  - chuyển sang JDBC batch và truy vấn theo lô;
  - sau đó mới partition theo khoảng id, nhớ tăng connection pool và kiểm tra database còn dư năng lực.

**Câu trả lời bị trừ điểm:** "Tăng số thread lên" mà không đo, hoặc "bắt Exception rồi bỏ qua".
:::

## Key takeaways

- Step chunk commit theo nhóm N bản ghi; dữ liệu và vị trí đọc trong JobRepository commit cùng một transaction.
- Job instance = tên job + tham số identifying; chạy lại cùng tham số sẽ tiếp tục từ step và vị trí đã lưu.
- Restart chỉ an toàn khi reader có thứ tự ổn định và writer idempotent (upsert, ràng buộc duy nhất).
- Skip có `skipLimit` làm chốt an toàn; skip khi ghi rất tốn vì phải xử lý lại từng bản ghi, nên kiểm tra sớm ở processor.
- Partitioning giữ được restart theo từng partition; giới hạn thường là database, không phải CPU.
- Trên Boot 3 không dùng `@EnableBatchProcessing`; chạy job bằng CronJob, theo dõi thời gian, số skip và execution bị kẹt.
