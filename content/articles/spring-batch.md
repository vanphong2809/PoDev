---
id: art-spring-batch
slug: spring-batch
title: "Spring Batch: xử lý theo chunk, chạy lại job lỗi, skip/retry và partitioning"
summary: "Thiết kế job Spring Batch 5 trên Spring Boot 3 xử lý hàng triệu bản ghi: vòng lặp chunk và JobRepository, restart đúng chỗ dừng, skip/retry không sập hiệu năng, partitioning, test và vận hành production."
topic: spring
subtopic: "Spring Batch"
level: advanced
readTimeMin: 26
tags: [spring-batch, chunk, job-repository, restart, skip-retry, partitioning]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-43, q-spring-44]
relatedArticles: [spring-transactional, spring-data-jpa-performance, spring-boot-production, spring-application-context-internals]
---

Một job đối soát 10 triệu giao dịch chạy từ 1 giờ sáng bỗng chết ở bản ghi thứ 7.400.000 chỉ vì một dòng CSV lệch cột. Sáng ra, team vận hành rơi vào thế tiến thoái lưỡng nan: chạy lại từ đầu mất thêm 4 tiếng trễ báo cáo tài chính, hoặc sửa tay dữ liệu và cầu nguyện không có giao dịch nào bị ghi hai lần. Bài này phân tích cách **Spring Batch 5** trên Spring Boot 3 giải quyết triệt để bài toán xử lý lô lớn: commit theo chunk, lưu vết tiến độ vào `JobRepository` để restart chính xác, skip/retry có chốt an toàn và chia song song bằng partitioning.

*(Đã nắm mô hình Job/Step/Chunk cơ bản? Bạn có thể nhảy thẳng sang Mục 2.3 để xem cái giá của skip lúc ghi, Mục 3 cho cấu hình Spring Batch 5 + test restart, và Mục 6 cho vận hành CronJob production.)*

## 1. Tổng quan: bài toán và bản chất của Spring Batch

### 1.1 Vấn đề thực tế trên production

Mỗi đêm, cổng thanh toán gửi cho **ShopNow** một file CSV chứa khoảng 10 triệu giao dịch ngày hôm trước. Hệ thống cần đọc từng dòng, đối chiếu với bảng `payments`, ghi kết quả (`MATCHED`, `AMOUNT_MISMATCH`, `MISSING`) vào bảng `reconciliations` và xuất báo cáo cho đội tài chính trước 8 giờ sáng.

Phiên bản đầu viết bằng một hàm `@Scheduled` chạy vòng lặp `for` gọi JPA `save()` trong một transaction duy nhất đã gãy trên cả bốn mặt trận:
- **Transaction khổng lồ:** giữ lock hàng giờ, làm phình WAL của PostgreSQL; chỉ cần lỗi ở bản ghi cuối là rollback toàn bộ 10 triệu dòng.
- **Commit từng dòng thì quá chậm và mù tiến độ:** đổi sang commit từng bản ghi tốn 10 triệu lần round-trip commit; gặp sự cố giữa chừng không ai biết đã xử lý tới dòng nào.
- **Một dòng bẩn giết chết cả lô:** không có cơ chế bỏ qua có kiểm soát và lưu lại danh sách dòng hỏng để đối soát tay.
- **Pod restart làm mất dấu:** Kubernetes di chuyển hoặc OOM-kill pod lúc 3 giờ sáng khiến job biến mất không để lại trạng thái.

### 1.2 Spring Batch là gì và đứng ở đâu trong hệ thống

**Spring Batch** là framework chuyên biệt để xây dựng **batch job** — các chương trình xử lý khối lượng dữ liệu lớn không cần tương tác người dùng. Thay vì bắt bạn tự viết cơ chế chia lô và lưu checkpoint đầy lỗi góc cạnh, Spring Batch đóng gói sẵn ba năng lực cốt lõi:
- **Xử lý theo chunk:** đọc và xử lý từng bản ghi nhưng ghi và commit theo từng nhóm `N` bản ghi (ví dụ 1.000).
- **`JobRepository`:** bộ bảng metadata trong database lưu chính xác job nào đã chạy với tham số nào, tới step nào, đọc tới bản ghi thứ bao nhiêu — làm nền tảng cho khả năng **restart từ đúng chỗ dừng**.
- **Chịu lỗi có kiểm soát (`faultTolerant`):** cấu hình skip cho dữ liệu hỏng (có giới hạn trần `skipLimit`), retry cho lỗi tạm thời của hạ tầng, và `SkipListener` ghi vết bản ghi bị bỏ qua.

Vị trí của Spring Batch trong luồng đối soát hằng đêm của ShopNow:

```text
  Job: reconcilePaymentsJob (param: settlementDate=2026-11-21)
  ├─ Step 1: importGatewayFile  (chunk: CSV -> bảng staging)
  ├─ Step 2: reconcile          (chunk: staging + payments -> kết quả)
  └─ Step 3: exportReport       (tasklet: xuất báo cáo, gửi email)
        │
        └─> JobRepository (BATCH_JOB_INSTANCE, BATCH_JOB_EXECUTION,
                           BATCH_STEP_EXECUTION, ..._EXECUTION_CONTEXT)
```

Các bài toán điển hình phù hợp với Spring Batch: đối soát/quyết toán tài chính với ngân hàng, nạp/xuất dữ liệu lớn giữa hệ thống và data warehouse, migration/mã hoá lại hàng chục triệu dòng, và tính điểm thưởng/báo cáo định kỳ cuối ngày hoặc cuối tháng.

## 2. Kiến trúc và cơ chế hoạt động

Một batch job đáng tin cậy trên production luôn đứng trên ba trụ cột: **chia nhỏ** (mỗi transaction chỉ ôm 1 chunk), **nhớ được** (vị trí đọc lưu vào `JobRepository` trong *cùng* transaction với dữ liệu), và **làm lại được** (thao tác ghi **idempotent** để chạy lại chunk dở dang không sinh trùng lặp).

| Khái niệm (Spring Batch 5) | Vai trò trong kiến trúc | Ví dụ tại ShopNow |
|---|---|---|
| **Job / Step** | Toàn bộ quy trình lô gồm một hoặc nhiều giai đoạn (chunk hoặc tasklet) | `reconcilePaymentsJob` → `reconcileStep` |
| **`JobParameters`** | Tham số truyền vào; cờ **identifying** quyết định định danh instance | `settlementDate=2026-11-21` (identifying) |
| **`JobInstance`** | Một lần chạy *logic* duy nhất = `jobName` + các tham số identifying | Đối soát ngày 21/11 |
| **`JobExecution`** | Một *lần thử* chạy cụ thể của một `JobInstance` (1 instance có nhiều execution) | Lần 1 `FAILED`, lần 2 `COMPLETED` |
| **`ItemReader` / `Processor` / `Writer`** | Đọc 1 bản ghi / lọc hoặc biến đổi / ghi cả nhóm `Chunk<T>` | `FlatFileItemReader`, `JdbcBatchItemWriter` |
| **`Tasklet`** | Step làm 1 tác vụ đơn lẻ không theo mô hình chunk | Gửi email báo cáo, dọn file tạm |
| **`ExecutionContext`** | Map key-value lưu checkpoint vào `JobRepository` sau mỗi chunk | `gatewayFileReader.read.count=7400000` |
| **Partitioning** | Manager chia dữ liệu thành `N` lát để `N` worker step chạy song song độc lập | 8 worker theo khoảng `id` |

### 2.1 Vòng lặp chunk và transaction nguyên tử

Với một step chunk kích thước 1.000, Spring Batch lặp lại chu trình dưới đây cho tới khi `ItemReader.read()` trả `null` (hết dữ liệu):

```flow
title: Một vòng chunk (chunkSize = 1000) với commit nguyên tử
actors: Step, Reader, Processor, Writer + JobRepo
Step -> Step: mở transaction (PlatformTransactionManager)
Step -> Reader: read() lặp tới đủ 1000 bản ghi | Dừng sớm nếu gặp null (hết nguồn).
Step -> Processor: process(item) cho từng bản ghi | Trả null = lọc bỏ, không tính là skip.
Step -> Writer + JobRepo: write(Chunk<T>) cả lô 1000 item | Thường dùng JDBC batch insert/upsert.
Step -> Writer + JobRepo: lưu ExecutionContext (read.count) và số đếm step | Ghi vào BATCH_STEP_EXECUTION_*.
Step -> Writer + JobRepo: COMMIT transaction | Dữ liệu nghiệp vụ và checkpoint commit CÙNG LÚC.
```

Lưu ý hai chi tiết phiên bản: từ **Spring Batch 5** (đi kèm Spring Boot 3), `ItemWriter.write(...)` nhận `Chunk<? extends T>` thay vì `List<? extends T>` ở bản 4. Khi `JobRepository` và bảng nghiệp vụ dùng chung `DataSource`, dữ liệu ghi ra và tiến độ `ExecutionContext` cùng sống hoặc cùng chết trong một transaction duy nhất. Nhờ đó 10 triệu bản ghi với chunk 1.000 trở thành 10.000 transaction ngắn gọn; lỗi ở chunk 7.401 chỉ rollback đúng 1.000 bản ghi đó, 7.400 chunk trước vẫn nằm an toàn trong database.

### 2.2 Cơ chế restart: `JobInstance`, `JobExecution` và điều kiện ổn định

Khi job chết giữa chừng và bạn kích hoạt lại, Spring Batch quyết định chạy mới hay chạy tiếp dựa trên cặp `(jobName, identifying JobParameters)`:

```text
Lần 1 (settlementDate=2026-11-21) -> JobInstance #15
  └─ JobExecution #31: import COMPLETED | reconcile FAILED (read=7.4M)
Lần 2 (CÙNG settlementDate=2026-11-21) -> vẫn JobInstance #15
  └─ JobExecution #32: bỏ qua import (đã COMPLETED)
                       reconcile đọc ExecutionContext -> nhảy tới 7.400.001
                       -> COMPLETED
Lần 3 (CÙNG settlementDate=2026-11-21)
  └─ JobInstanceAlreadyCompleteException (đã xong, chặn chạy trùng!)
```

Ba nguyên tắc cần thuộc lòng khi vận hành restart:
1. **Cùng tham số identifying** thì nối tiếp đúng `JobInstance` cũ; khác tham số sẽ tạo `JobInstance` mới hoàn toàn.
2. **Step đã `COMPLETED` tự động được bỏ qua** (trừ khi bạn cố ý bật `allowStartIfComplete(true)`). Step `FAILED` mở lại reader với `ExecutionContext` đã lưu để nhảy thẳng tới vị trí kế tiếp.
3. **Muốn chạy lại một `JobInstance` đã `COMPLETED`** (ví dụ cổng thanh toán gửi lại file đối soát đính chính), bạn phải tạo instance mới bằng cách truyền thêm một tham số identifying khác (như `run.id=2` hoặc `version=2`).

Để restart không bỏ sót hoặc xử lý trùng bản ghi, nguồn đọc phải có **thứ tự bất biến** giữa hai lần chạy: file CSV đầu vào không được sửa nội dung, và reader phân trang SQL bắt buộc sắp theo khoá duy nhất tăng dần (`ORDER BY id`), không sắp theo `created_at` (dễ trùng timestamp hoặc xê dịch trang khi bảng có dữ liệu ghi thêm).

### 2.3 Fault tolerance: Skip, Retry và cái giá của "scan" khi lỗi ghi

Khi bật `faultTolerant()`, Spring Batch xử lý lỗi rất khác nhau ở ba pha:
- **Pha Read** (ví dụ `FlatFileParseException` do dòng CSV thiếu cột): nếu nằm trong danh sách skip và chưa vượt `skipLimit`, bản ghi bị bỏ qua, gọi `SkipListener.onSkipInRead`, step đọc tiếp.
- **Pha Process:** nếu gặp exception cấu hình retry, processor thử lại tối đa `retryLimit` lần; hết lượt hoặc gặp exception skip thì bỏ bản ghi và gọi `onSkipInProcess`.
- **Pha Write (điểm dễ sập hiệu năng nhất):** vì `write(Chunk)` gửi cả lô 1.000 dòng trong một batch, Spring Batch **không biết dòng nào trong 1.000 dòng gây lỗi**. Nó buộc phải rollback cả chunk rồi chuyển sang chế độ **scan** — chạy lại từng bản ghi một với **1.000 transaction riêng lẻ** để khoanh vùng đúng dòng hỏng:

```flow
title: Cái giá của skip khi ghi: rollback chunk và scan từng bản ghi
actors: Step, TxManager, Writer, SkipListener
Step -> TxManager: begin TX cho chunk 1000 item
Step -> Writer: write(1000 item)
Writer -x Step: DataIntegrityViolationException (skippable) | Không biết dòng nào trong 1000 dòng lỗi!
Step -> TxManager: ROLLBACK cả chunk 1000 item
note: Step chuyển sang chế độ scan (chunk size tạm thời = 1)
Step -> Writer: TX #1: write([item 1]) -> COMMIT | Tốn 1 transaction riêng cho từng item.
Step -> Writer: ... lặp lại tới item 537
Writer -x Step: TX #537: item 537 lỗi! -> ROLLBACK
Step -> SkipListener: onSkipInWrite(item 537, ex) | Ghi vết dòng hỏng và tăng bộ đếm skip.
Step -> Writer: TX #538..#1000 -> COMMIT từng cái | Cả chunk chậm gấp hàng chục lần bình thường!
```

Chính vì cơ chế scan đắt đỏ này, bạn luôn nên **validate dữ liệu ngay ở Processor** (ném exception skip trước khi chạm Writer). Đồng thời giữ **`skipLimit` như một cầu chì an toàn**: bỏ qua 5–50 dòng bẩn là hợp lý, nhưng nếu vượt 500–1.000 dòng thì file đầu vào đang sai cấu trúc toàn cục — job cần `FAILED` ngay để con người kiểm tra thay vì âm thầm bỏ qua hết.

### 2.4 Song song hoá: Multi-threaded step vs Partitioning

Khi một luồng đọc/ghi không kịp khung giờ SLA, có hai cách chạy song song trong cùng JVM:

| Tiêu chí | Multi-threaded step | Partitioning (cục bộ hoặc remote) |
|---|---|---|
| Cách hoạt động | 1 step, nhiều thread cùng gọi 1 reader | Manager step chia dữ liệu thành `N` lát; mỗi lát là 1 worker step + reader riêng |
| Khả năng restart | **Thường mất độ chính xác** (thứ tự thread ngẫu nhiên) | **Giữ nguyên 100%**: mỗi partition có `StepExecution` và `ExecutionContext` riêng |
| Yêu cầu thiết kế | Reader phải thread-safe (tắt `saveState`) | Cần khoá chia dữ liệu rõ (khoảng `id`, ngày, shard) |

```text
           ┌─ worker:partition0 (id 1..1.250.000)         ─┐
manager ───┼─ worker:partition1 (id 1.250.001..2.500.000) ─┼─> StepExecution
(grid=8)   │  ...                                          │   & restart riêng
           └─ worker:partition7 (id 8.750.001..10.000.000) ┘   cho từng lát
```

Nếu một máy vẫn không đủ, Spring Batch Integration hỗ trợ **Remote Partitioning** đẩy các partition qua Kafka/RabbitMQ cho nhiều pod worker cùng xử lý. Tuy nhiên, nhớ kiểm tra năng lực database trước: 8 worker đồng nghĩa 8 kết nối cùng ghi song song; nếu PostgreSQL đang chạm trần I/O thì tăng `gridSize` chỉ làm mọi worker cùng chậm lại.

## 3. Triển khai thực tế và kiểm thử

Mục này xây dựng hoàn chỉnh job đối soát `reconcilePaymentsJob` của ShopNow trên **Java 21 + Spring Boot 3.x (Spring Batch 5)**, gồm reader, processor, writer idempotent, step chịu lỗi, partitioning và bài test kiểm chứng restart.

### 3.1 Reader `@StepScope`, Processor và Writer JDBC Batch idempotent

Đầu tiên là `FlatFileItemReader` đọc file CSV. Đặt `@StepScope` để bean được khởi tạo khi step chạy và đọc được `jobParameters['inputFile']`, còn `.name("gatewayFileReader")` là tiền tố khoá lưu `read.count` vào `ExecutionContext`:

```java
public record GatewayTxn(String gatewayTxnId, String orderCode, BigDecimal amount, String status) {}

@Bean
@StepScope
FlatFileItemReader<GatewayTxn> gatewayFileReader(
        @Value("#{jobParameters['inputFile']}") String inputFile) {
    return new FlatFileItemReaderBuilder<GatewayTxn>()
            .name("gatewayFileReader")             // khoá lưu vị trí dòng để restart
            .resource(new FileSystemResource(inputFile))
            .linesToSkip(1)                        // bỏ dòng tiêu đề CSV
            .delimited()
            .names("gatewayTxnId", "orderCode", "amount", "status")
            .targetType(GatewayTxn.class)          // Spring Batch 5 hỗ trợ trực tiếp Java record
            .build();
}
```

Trước khi chạy job, luôn sao chép file CSV nguồn vào thư mục lưu trữ cố định theo ngày để file không bị ghi đè giữa hai lần restart.

Tiếp theo là `ItemProcessor`: trả về `null` để lọc giao dịch thử nghiệm (không tính vào `skipCount`), và kiểm tra tính hợp lệ sớm trước khi dữ liệu đi tới Writer:

```java
@Component
class ReconcileProcessor implements ItemProcessor<GatewayTxn, Reconciliation> {
    private final PaymentLookup payments;

    ReconcileProcessor(PaymentLookup payments) {
        this.payments = payments;
    }

    @Override
    public Reconciliation process(GatewayTxn txn) {
        if (txn.gatewayTxnId().startsWith("TEST-")) {
            return null; // lọc bỏ bình thường, không tăng skip count
        }
        if (txn.amount() == null || txn.amount().signum() < 0) {
            throw new InvalidGatewayRecordException(txn.gatewayTxnId()); // sẽ được skip sớm
        }
        return payments.findByOrderCode(txn.orderCode())
                .map(p -> p.amount().compareTo(txn.amount()) == 0
                        ? Reconciliation.matched(txn, p)
                        : Reconciliation.amountMismatch(txn, p))
                .orElseGet(() -> Reconciliation.missingInShopNow(txn));
    }
}
```

*(Lưu ý hiệu năng cho 10 triệu dòng: gọi `findByOrderCode` từng bản ghi tương đương 10 triệu câu SELECT. Ở quy mô lớn, hãy nạp CSV vào bảng `gateway_staging` ở Step 1 rồi đối soát bằng `JOIN` theo từng lô, hoặc tra cứu theo lô `WHERE order_code IN (...)` trong Writer.)*

Tầng ghi dùng `JdbcBatchItemWriter` thay vì JPA `saveAll()` để bỏ chi phí persistence context, kết hợp `ON CONFLICT ... DO UPDATE` để đảm bảo chạy lại chunk dở dang không bao giờ tạo dữ liệu trùng:

```java
@Bean
JdbcBatchItemWriter<Reconciliation> reconciliationWriter(DataSource dataSource) {
    return new JdbcBatchItemWriterBuilder<Reconciliation>()
            .dataSource(dataSource)
            .sql("""
                 INSERT INTO reconciliations
                   (settlement_date, gateway_txn_id, order_code, result, gateway_amount, shopnow_amount)
                 VALUES (:date, :txnId, :orderCode, :result, :gatewayAmount, :shopnowAmount)
                 ON CONFLICT (settlement_date, gateway_txn_id) DO UPDATE
                   SET result = EXCLUDED.result, shopnow_amount = EXCLUDED.shopnow_amount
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

### 3.2 Step chịu lỗi, `SkipListener` và cấu hình Job trên Spring Boot 3

Ghép Reader, Processor, Writer thành `reconcileStep` với `chunk(1000, tx)`, bật `faultTolerant()` cho phép skip tối đa 500 bản ghi hỏng, retry 3 lần lỗi DB tạm thời (`TransientDataAccessException`) và ghi vết dòng lỗi vào bảng `reconciliation_skips`:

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
            .skip(FlatFileParseException.class)
            .skip(InvalidGatewayRecordException.class)
            .skipLimit(500)                              // cầu chì an toàn: quá 500 dòng lỗi -> FAIL
            .retry(TransientDataAccessException.class)   // deadlock hoặc rớt mạng tạm thời
            .retryLimit(3)
            .listener(skipListener)
            .build();
}

@Component
class SkippedRecordListener implements SkipListener<GatewayTxn, Reconciliation> {
    private final JdbcClient jdbc;
    SkippedRecordListener(JdbcClient jdbc) { this.jdbc = jdbc; }

    @Override public void onSkipInRead(Throwable t) { save("READ", null, t); }
    @Override public void onSkipInProcess(GatewayTxn item, Throwable t) { save("PROCESS", item.gatewayTxnId(), t); }
    @Override public void onSkipInWrite(Reconciliation item, Throwable t) { save("WRITE", item.gatewayTxnId(), t); }

    private void save(String phase, String txnId, Throwable t) {
        jdbc.sql("INSERT INTO reconciliation_skips(phase, gateway_txn_id, reason) VALUES (?, ?, ?)")
            .params(phase, txnId, String.valueOf(t.getMessage()))
            .update();
    }
}
```

Khởi tạo Job và truyền `JobParameters` (`settlementDate` là identifying; `inputFile` đặt `identifying = false` để không tạo instance mới nếu đổi đường dẫn lưu trữ):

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

// Kích hoạt (chạy lại với CÙNG settlementDate sẽ tự resume từ đúng chunk bị lỗi)
JobParameters params = new JobParametersBuilder()
        .addLocalDate("settlementDate", LocalDate.of(2026, 11, 21))
        .addString("inputFile", "/data/settlement/2026-11-21.csv", false)
        .toJobParameters();
jobLauncher.run(reconcilePaymentsJob, params);
```

**Lưu ý đặc thù Spring Boot 3 / Batch 5:** tuyệt đối **không gắn `@EnableBatchProcessing`** nếu bạn muốn dùng auto-configuration của Spring Boot (tự tạo `JobRepository`, `JobLauncher` và tự chạy schema `spring.batch.jdbc.initialize-schema`). Trong Boot 3, gắn `@EnableBatchProcessing` sẽ tắt bỏ hoàn toàn phần auto-configuration mặc định này.

### 3.3 Partitioning theo khoảng `id` và kiểm thử restart

Khi Step 2 chuyển sang đọc từ bảng `gateway_staging`, bạn chia dải `id` thành 8 partition chạy song song trên một thread pool có giới hạn (không dùng `SimpleAsyncTaskExecutor` không giới hạn trên production):

```java
@Component
class IdRangePartitioner implements Partitioner {
    private final JdbcClient jdbc;
    IdRangePartitioner(JdbcClient jdbc) { this.jdbc = jdbc; }

    @Override
    public Map<String, ExecutionContext> partition(int gridSize) {
        long min = jdbc.sql("SELECT MIN(id) FROM gateway_staging").query(Long.class).single();
        long max = jdbc.sql("SELECT MAX(id) FROM gateway_staging").query(Long.class).single();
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
Step reconcileManagerStep(JobRepository repo, IdRangePartitioner partitioner,
                          Step reconcileWorkerStep, TaskExecutor batchTaskExecutor) {
    return new StepBuilder("reconcileManager", repo)
            .partitioner("reconcileWorker", partitioner)
            .step(reconcileWorkerStep)
            .gridSize(8)
            .taskExecutor(batchTaskExecutor) // ThreadPoolTaskExecutor core=8, max=8
            .build();
}
```

Worker reader là một bean `@StepScope` `JdbcPagingItemReader` đọc `#{stepExecutionContext['minId']}` và `#{stepExecutionContext['maxId']}`, sắp theo `id` (tự sinh truy vấn keyset `WHERE id > ?`), và nhớ cấu hình HikariCP tối thiểu ≥ `gridSize` + phần dư cho `JobRepository`.

Đừng chờ lên production mới thử restart — viết ngay một integration test với `@SpringBatchTest` cố ý làm hỏng file (hoặc vượt `skipLimit`) ở lần chạy 1 rồi chạy lại cùng tham số ở lần chạy 2:

```java
@SpringBatchTest
@SpringBootTest
class ReconcileJobRestartIT {
    @Autowired JobLauncherTestUtils jobLauncherTestUtils;

    @Test
    void skipsCorruptRowsAndCompletesWithoutDuplicatesOnRestart() throws Exception {
        JobParameters params = new JobParametersBuilder()
                .addLocalDate("settlementDate", LocalDate.of(2026, 11, 21))
                .addString("inputFile", "src/test/resources/sample-with-2-bad-rows.csv", false)
                .toJobParameters();

        JobExecution exec = jobLauncherTestUtils.launchJob(params);

        assertThat(exec.getExitStatus()).isEqualTo(ExitStatus.COMPLETED);
        StepExecution step = exec.getStepExecutions().iterator().next();
        assertThat(step.getSkipCount()).isEqualTo(2);
    }
}
```

## 4. Bẫy thường gặp và sự cố

### 4.1 Writer không idempotent gây nhân đôi dữ liệu khi restart

- **Triệu chứng:** sau khi restart một job bị lỗi giữa chừng, báo cáo tài chính ghi nhận giao dịch bị đếm trùng 2 lần, hoặc gửi email thanh toán 2 lần cho cùng một người bán.
- **Nguyên nhân:** writer dùng câu `INSERT` thuần không có ràng buộc duy nhất, hoặc thực hiện side-effect ra hệ thống ngoài (gửi email/API) ngay trong chunk. Khi restart, chunk đang chạy dở ở thời điểm crash sẽ được xử lý lại.
- **Cách phát hiện:** truy vấn đếm bản ghi trùng theo khoá nghiệp vụ sau mỗi lần restart; viết test cố ý ném lỗi ở chunk thứ 2 rồi chạy lại.
- **Cách sửa:** luôn tạo unique constraint theo khoá nghiệp vụ kết hợp `ON CONFLICT ... DO UPDATE` (upsert). Mọi lời gọi hệ thống ngoài phải kèm idempotency key hoặc tách thành step riêng có bảng đánh dấu đã gửi.

:::pitfall Restart của Spring Batch chỉ an toàn khi Writer idempotent
Spring Batch đảm bảo không mất tiến độ và không chạy lại các chunk đã commit, nhưng chunk đang chạy dở lúc pod crash chắc chắn sẽ chạy lại. Nếu writer không chịu được việc ghi lặp, restart đồng nghĩa với nhân đôi dữ liệu.
:::

### 4.2 Job kẹt trạng thái `STARTED` mãi sau khi pod bị kill

- **Triệu chứng:** bấm chạy lại job lập tức văng `JobExecutionAlreadyRunningException`, dù kiểm tra cluster không còn pod nào đang chạy.
- **Nguyên nhân:** pod bị giết đột ngột (`SIGKILL`, OOM-kill, node chết) trước khi Spring Batch kịp cập nhật trạng thái; bảng `BATCH_JOB_EXECUTION` vẫn lưu `STATUS = 'STARTED'` và `END_TIME IS NULL`.
- **Cách phát hiện:** truy vấn `BATCH_JOB_EXECUTION` tìm dòng có `status = 'STARTED'` nhưng `last_updated` đã đứng yên lâu hơn nhiều lần thời gian chạy một chunk.
- **Cách sửa:** chuẩn bị sẵn script/endpoint quản trị đã kiểm thử để cập nhật execution và step bị kẹt sang `FAILED` + gán `END_TIME`, sau đó mới chạy lại. Đồng thời cấp `terminationGracePeriodSeconds` đủ lớn để chunk đang dở kịp commit khi tắt êm.

### 4.3 Reader phân trang sắp xếp theo cột không duy nhất

- **Triệu chứng:** sau khi restart hoặc bật partitioning, tổng số bản ghi xử lý bị thiếu một vài dòng và trùng một vài dòng so với nguồn.
- **Nguyên nhân:** `JdbcPagingItemReader` cấu hình `sortKeys` bằng cột có thể trùng giá trị (`created_at`) hoặc dữ liệu bảng nguồn tiếp tục thay đổi trong lúc job đang chạy, làm biên các trang bị trượt.
- **Cách phát hiện:** so sánh `read_count` với tổng số dòng nguồn; kiểm tra `sortKeys` trong cấu hình paging reader.
- **Cách sửa:** luôn sắp theo khoá duy nhất tăng dần (`id`) để Spring Batch sinh keyset pagination ổn định, và đọc từ bảng staging hoặc snapshot bất biến trong suốt thời gian job chạy.

### 4.4 Chọn `chunkSize` quá lớn hoặc quá nhỏ

- **Triệu chứng:** đặt `chunkSize = 50000` khiến transaction kéo dài nhiều phút, ngốn RAM và mỗi lần skip ở Writer phải scan lại 50.000 transaction đơn; đặt `chunkSize = 10` khiến job chậm rì do chi phí commit và ghi metadata liên tục.
- **Nguyên nhân:** chọn kích thước chunk theo cảm tính mà không đo.
- **Cách phát hiện:** theo dõi metric thời gian mỗi chunk (`spring.batch.chunk.write`), số bản ghi/giây và độ trễ commit phía PostgreSQL.
- **Cách sửa:** bắt đầu ở ngưỡng 500–2.000 sao cho mỗi transaction kết thúc trong vài giây, rồi đo thực tế và tinh chỉnh; kết hợp validate sớm ở processor để tránh write-skip.

### 4.5 Dùng JPA reader/writer làm phình persistence context gây OOM

- **Triệu chứng:** 20 phút đầu job chạy nhanh, sau đó mỗi chunk chậm dần đều, GC hoạt động 100% rồi pod chết `OutOfMemoryError`.
- **Nguyên nhân:** processor gọi Spring Data JPA repository tải hàng triệu entity vào persistence context nhưng không gọi `clear()`, hoặc tự viết reader/writer JPA không dọn bộ nhớ theo chunk.
- **Cách phát hiện:** biểu đồ thời gian xử lý từng chunk tăng tuyến tính theo thời gian; heap dump chứa hàng triệu Hibernate entity và snapshot dirty checking.
- **Cách sửa:** với quy mô hàng triệu bản ghi, ưu tiên `JdbcPagingItemReader` và `JdbcBatchItemWriter`. Nếu bắt buộc dùng JPA, phải dùng `JpaPagingItemReader` + `JpaItemWriter` (tự `flush`/`clear` theo chunk) và không gọi query entity ngoài luồng chunk.

## 5. Trade-off, so sánh và khi nào không dùng

Không phải tác vụ chạy nền nào cũng cần đến Spring Batch cùng bộ bảng metadata của nó:

| Giải pháp | Ưu điểm | Đánh đổi / Giới hạn | Phù hợp khi |
|---|---|---|---|
| Vòng lặp trong `@Scheduled` | Nhẹ, không thêm dependency hay bảng metadata | Không restart đúng chỗ, không skip/retry chuẩn | Vài nghìn bản ghi, lỗi chạy lại từ đầu vẫn ổn |
| SQL `INSERT ... SELECT` / Stored Proc | Nhanh nhất do chạy thẳng trong engine DB | Khó diễn đạt nghiệp vụ phức tạp, 1 dòng lỗi hỏng cả lệnh | Biến đổi dữ liệu thuần trong cùng 1 DB |
| **Spring Batch** | Có sẵn chunk, restart, skip/retry, metadata, partitioning | Thêm khái niệm & 6 bảng metadata cần bảo trì | Hàng trăm nghìn – hàng trăm triệu bản ghi cần kiểm soát lỗi & audit |
| Apache Spark / Flink | Phân tán đa node cho dữ liệu khổng lồ | Chi phí hạ tầng và vận hành cụm riêng rất lớn | Hàng tỉ bản ghi, phân tích dữ liệu lớn |

Lựa chọn kỹ thuật bên trong Spring Batch:

| Quyết định | Phương án | Khi nào chọn |
|---|---|---|
| Kiểu Step | **Chunk** / **Tasklet** | Chunk cho dữ liệu lặp lớn; Tasklet cho 1 việc đơn lẻ (nén file, gửi mail) |
| JDBC Reader | **`JdbcPagingItemReader`** / **`JdbcCursorItemReader`** | Paging: restart chuẩn, thread-safe, dùng với partitioning. Cursor: nhanh cho 1 luồng nhưng giữ 1 connection + cursor suốt cả step |
| Tối ưu tốc độ | **JDBC batch & SQL theo lô** trước → **Partitioning** sau | Luôn dẹp query N+1 trong processor trước khi chia nhiều thread |

**Khi nào KHÔNG nên dùng Spring Batch:**
- **Dữ liệu đến liên tục cần xử lý trong vài giây** (sự kiện đặt hàng, cập nhật tồn kho real-time): hãy dùng stream processing như Kafka consumer thay vì đợi gom lô.
- **Tác vụ nhỏ chạy vài giây** (xoá token hết hạn, gửi 200 email): dùng `@Scheduled` kèm khoá phân tán (ShedLock) gọn hơn nhiều.

Cây quyết định nhanh:

```text
Dữ liệu đến liên tục, cần xử lý trong vài giây? -> Kafka consumer (stream)
Biến đổi đơn giản gói gọn trong 1 database?     -> INSERT ... SELECT
Vài nghìn dòng, chạy lại từ đầu không sao?      -> @Scheduled + ShedLock
Hàng trăm nghìn - trăm triệu dòng, cần restart? -> Spring Batch 5
Hàng tỉ dòng, tính toán phân tán đa cụm?        -> Spark / Flink
```

## 6. Vận hành production

### 6.1 Cách chạy trên Kubernetes và thoát đúng exit code

- **Dùng Kubernetes `CronJob` (hoặc Airflow)** thay vì nhét `@Scheduled` vào pod web đang chạy nhiều replica: tách hoàn toàn CPU/RAM/connection pool của batch khỏi luồng phục vụ khách hàng.
- **Đặt `concurrencyPolicy: Forbid`** trên `CronJob`: `JobRepository` chỉ chặn hai execution đồng thời của *cùng* `JobInstance`, không chặn hai instance khác tham số chạy đè lên nhau.
- **Tắt chạy ngầm khi web app boot** nếu cùng codebase (`spring.batch.job.enabled=false` ở web, bật ở CronJob kèm `spring.batch.job.name=reconcilePaymentsJob`), và thoát tiến trình bằng `System.exit(SpringApplication.exit(context))` để Kubernetes nhận đúng exit code khác 0 khi job `FAILED`.

### 6.2 Metric Micrometer, truy vấn `JobRepository` và bảo trì metadata

Spring Batch 5 tích hợp sẵn Micrometer Observation:

| Metric / Nguồn | Ý nghĩa | Ngưỡng cảnh báo gợi ý |
|---|---|---|
| `spring.batch.job` (theo `status`) | Tổng thời lượng và kết quả chạy job | Trạng thái `FAILED` hoặc vượt khung SLA (trước 8h sáng) |
| `spring.batch.step` | Thời lượng từng step | Tăng đột biến so với đường nền lịch sử |
| `spring.batch.item.read` / `spring.batch.chunk.write` | Tốc độ đọc / ghi từng chunk | `chunk.write` tăng dần (dấu hiệu khoá DB hoặc write-skip) |
| `BATCH_STEP_EXECUTION.*_skip_count` | Số dòng bị bỏ qua | Tăng vọt so với ngày thường (file đối tác đổi format) |
| Execution `STARTED` có `LAST_UPDATED` quá cũ | Job chết đột ngột chưa đổi trạng thái | Đứng yên quá 3–5 lần thời gian 1 chunk |

Câu SQL chẩn đoán nhanh trạng thái các lần chạy gần nhất trong `JobRepository`:

```sql
SELECT je.job_execution_id, ji.job_name, je.status, je.start_time, je.end_time,
       se.step_name, se.read_count, se.write_count,
       se.read_skip_count, se.process_skip_count, se.write_skip_count, se.rollback_count
FROM batch_job_execution je
JOIN batch_job_instance ji ON ji.job_instance_id = je.job_instance_id
JOIN batch_step_execution se ON se.job_execution_id = je.job_execution_id
WHERE ji.job_name = 'reconcilePaymentsJob'
ORDER BY je.job_execution_id DESC, se.step_execution_id
LIMIT 20;
```

Đừng quên lên lịch dọn định kỳ các bảng `BATCH_*` (chỉ giữ 90 ngày gần nhất) để metadata không phình to theo năm tháng.

**Case study tối ưu (kịch bản minh hoạ):** ngày sale cao điểm lượng giao dịch vọt lên 25 triệu dòng khiến job đối soát chạy quá 8 giờ sáng (hơn 6 tiếng). Đo metric `spring.batch.step` cho thấy step `reconcile` chiếm 90% thời gian do 25 triệu câu SELECT đơn lẻ từ processor. Đội đổi sang nạp file vào `gateway_staging`, đối soát bằng truy vấn `JOIN` theo lô ngay trong writer và chia 8 partition theo `id` → tổng thời gian giảm xuống dưới 1 giờ, đồng thời lỗi ở 1 partition chỉ phải chạy lại đúng 1/8 dữ liệu.

## 7. Checklist áp dụng và Review PR

- **Có gắn thừa `@EnableBatchProcessing` trên Spring Boot 3 không?** Bỏ ngay nếu đang dùng auto-configuration của Boot.
- **Writer đã idempotent chưa?** Kiểm tra unique constraint + `ON CONFLICT` (hoặc upsert) và bài test chạy lại sau khi lỗi giữa chừng.
- **Reader có sắp theo khoá duy nhất ổn định và dữ liệu nguồn có bất biến không?** Cấm phân trang theo `created_at` trên bảng đang bị ghi.
- **Đã validate dữ liệu bẩn ở Processor và đặt `skipLimit` + `SkipListener` chưa?** Tránh để dữ liệu hỏng lọt xuống Writer gây scan chậm cả chunk.
- **Processor có bị N+1 query không?** Với hàng triệu dòng, cấm gọi `findBy...` từng bản ghi một; dùng staging + `JOIN` hoặc truy vấn lô `IN (...)`.
- **Nếu dùng Partitioning, thread pool đã có giới hạn và HikariCP đã đủ connection cho `gridSize` + `JobRepository` chưa?**

## 8. Góc phỏng vấn

Phỏng vấn Senior về Spring Batch hiếm khi hỏi thuộc tên class; interviewer sẽ xoáy vào **restart chính xác**, **idempotency**, **cái giá của skip** và **cách đo trước khi tối ưu**.

:::interview "Spring Batch xử lý theo chunk thế nào? Khi job lỗi ở bản ghi 7,4 triệu thì chạy lại từ đâu và dựa vào đâu?"
- **Vòng chunk:** Step mở transaction, đọc và xử lý từng bản ghi cho tới đủ `chunkSize` (trả `null` ở processor để lọc), ghi cả nhóm `Chunk<T>` qua writer, lưu vị trí đọc vào `ExecutionContext` trong `JobRepository`, rồi commit tất cả trong **cùng một transaction**. Nhờ đó dữ liệu và checkpoint luôn đồng bộ, lỗi chỉ rollback đúng chunk hiện tại.
- **Restart:** `JobInstance` định danh bằng `jobName` + tham số **identifying**. Chạy lại với cùng tham số sẽ tạo một `JobExecution` mới cho đúng instance đó: step đã `COMPLETED` được bỏ qua, step `FAILED` mở lại reader từ vị trí đã lưu trong `ExecutionContext`.
- **Điều kiện để restart đúng:** nguồn đọc ổn định (file bất biến, paging reader sắp theo khoá duy nhất `id`) và **writer bắt buộc idempotent** (upsert + unique constraint) vì chunk đang chạy dở lúc crash sẽ chạy lại.

**Follow-up hay gặp:**
- *"Muốn chạy lại một job đã `COMPLETED` thì làm thế nào?"* → Không thể chạy lại cùng `JobInstance` (Spring Batch sẽ ném `JobInstanceAlreadyCompleteException`). Phải truyền thêm một tham số identifying khác (như `run.id=2` hoặc `rerunReason`) để tạo `JobInstance` mới, kết hợp writer idempotent để cập nhật lại dữ liệu an toàn.
- *"Vì sao paging reader sắp theo `created_at` có thể làm restart bị sót hoặc lặp bản ghi?"* → Vì nhiều bản ghi có thể trùng `created_at` (thứ tự trong trang không xác định) và dữ liệu mới chèn thêm làm dịch chuyển trang; phải sắp theo khoá duy nhất tăng dần như `id` trên bảng staging/snapshot cố định.

**Bị trừ điểm:** trả lời "chạy lại từ đầu", hoặc giải thích được `JobRepository` nhưng quên điều kiện writer phải idempotent.
:::

:::interview "Job 10 triệu bản ghi vừa chạy chậm vừa hay dừng vì vài dòng CSV lỗi. Bạn xử lý thế nào?"
- **Chống dừng đột ngột vì dữ liệu bẩn:** bật `faultTolerant()`, cấu hình skip cho các exception dữ liệu hỏng (`FlatFileParseException`, lỗi validate) kèm `skipLimit` làm cầu chì an toàn, retry cho lỗi DB tạm thời (`TransientDataAccessException`), và gắn `SkipListener` lưu các bản ghi bị bỏ qua vào bảng riêng để đối soát tay. Luôn validate sớm ở Processor.
- **Tăng tốc theo thứ tự đo trước sửa sau:** xem metric `spring.batch.step`, `item.read`, `chunk.write` để định vị nút thắt (thường là N+1 query trong processor hoặc dùng JPA `saveAll()` làm phình persistence context). Chuyển sang `JdbcBatchItemWriter`, nạp bảng staging và đối soát theo lô (`JOIN` / `IN`), chỉnh `chunkSize` (500–2.000), rồi cuối cùng mới chia song song bằng **Partitioning** theo khoảng `id` (đồng thời nâng connection pool và kiểm tra tải DB).

**Follow-up hay gặp:**
- *"Vì sao skip khi ghi (Write) tốn kém hơn rất nhiều so với skip khi xử lý (Process)?"* → Vì Writer ghi cả chunk 1.000 dòng cùng lúc nên Spring Batch không biết dòng nào lỗi; nó phải rollback cả chunk rồi **scan** lại từng bản ghi một trong 1.000 transaction riêng biệt để tìm đúng dòng hỏng. Skip ở Processor chỉ loại ngay đúng bản ghi đó mà không phải rollback chunk.
- *"Partitioning khác multi-threaded step ở điểm nào khi cần restart?"* → Multi-threaded step dùng nhiều thread đọc chung một reader (thứ tự không xác định, thường phải tắt `saveState` nên mất khả năng restart chính xác). Partitioning tách thành các worker step độc lập, mỗi partition có `StepExecution` và `ExecutionContext` riêng nên khi 1 partition lỗi chỉ cần restart đúng phần đó.

**Bị trừ điểm:** đề xuất tăng số thread ngay khi chưa đo nút thắt, hoặc `try-catch (Exception)` nuốt lỗi không giới hạn.
:::

## Key takeaways

- Step chunk commit dữ liệu nghiệp vụ và vị trí đọc (`ExecutionContext`) trong cùng một transaction; lỗi chỉ rollback đúng chunk hiện tại.
- `JobInstance` định danh bởi tên job + tham số identifying; chạy lại đúng tham số sẽ bỏ qua step `COMPLETED` và nối tiếp step `FAILED`.
- Restart chỉ an toàn khi nguồn đọc bất biến (sắp theo khoá duy nhất `id`) và writer idempotent (`ON CONFLICT` / unique constraint).
- Validate sớm ở Processor kèm `skipLimit` và `SkipListener`; tránh write-skip vì cơ chế rollback + scan từng bản ghi làm sập tốc độ chunk.
- Đo metric `spring.batch.*` để bỏ N+1 query và chuyển sang JDBC batch trước khi bật Partitioning (giữ restart độc lập theo từng lát).
- Trên Spring Boot 3 không gắn `@EnableBatchProcessing`; chạy job bằng K8s `CronJob` (`concurrencyPolicy: Forbid`) và theo dõi execution kẹt `STARTED`.
