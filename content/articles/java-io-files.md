---
id: art-java-io-files
slug: java-io-files
title: "I/O và file trong Java: stream byte, stream ký tự, charset và java.nio.file"
summary: "Phân biệt byte stream và character stream, xử lý lỗi charset tiếng Việt và BOM, đọc file CSV hàng GB không tràn heap bằng BufferedReader/Files, chống rò file handle và ghi file nguyên tử với ATOMIC_MOVE."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 24
tags: [io, nio, files, charset, utf-8, buffered-reader, csv]
updatedAt: 2026-12-12
relatedQuestions: [q-java-40, q-java-41]
relatedArticles: [java-exception-handling, java-types-and-values]
---

Đọc file CSV hàng triệu dòng người bán tải lên, xuất báo cáo Excel cho kế toán hay nhận ảnh upload là việc gặp hằng tuần ở mọi service Java backend. Nhưng ba lỗi kinh điển vẫn lặp đi lặp lại trên production: tiếng Việt thành dấu `�`, pod chết OOM khi đọc file lớn và lỗi `Too many open files` xuất hiện sau vài ngày chạy. Bài này đi thẳng vào mô hình I/O và `java.nio.file` (NIO.2) để bạn viết code đọc/ghi file an toàn bộ nhớ, chuẩn tiếng Việt và không bao giờ rò tài nguyên hệ điều hành.

*(Đã quen `InputStream` và `Reader`? Bạn có thể lướt nhanh Mục 1 rồi xuống thẳng Mục 2–4 để xem cơ chế buffer/charset, xử lý file CSV Excel có BOM, ghi file nguyên tử `ATOMIC_MOVE` và Checklist Review PR.)*

## 1. Bài toán thực tế và bản chất của Java I/O

### 1.1 Nỗi đau trong codebase thực tế

Tính năng nhập sản phẩm hàng loạt từ CSV của **ShopNow** gặp liền ba sự cố trong một tuần vận hành:

```java
// TRƯỚC KHI SỬA: 3 lỗi I/O kinh điển hội tụ trong một service
public int buggyImportCsv(Path csvPath, MultipartFile upload) throws IOException {
    // Lỗi 1: FileReader không truyền charset (trước Java 18 theo OS) + quên đóng khi lỗi!
    FileReader rawReader = new FileReader(csvPath.toFile());
    // ... nếu parse lỗi ở giữa mà không có try-with-resources -> rò file descriptor

    // Lỗi 2: Nạp toàn bộ file 2 GB (8 triệu dòng) vào heap 1 GB -> pod OOMKilled!
    List<String> allLines = Files.readAllLines(csvPath);

    // Lỗi 3: Nạp cả file upload vào byte[] + dùng nguyên tên file client gửi (path traversal!)
    byte[] bytes = upload.getBytes();
    Files.write(Path.of("/data/uploads/" + upload.getOriginalFilename()), bytes);
    return allLines.size();
}
```

Hậu quả thực tế rất rõ: file CSV xuất từ Excel Windows hiển thị `"Áo khoác"` thành `"�o kho�c"` (hoặc ném `MalformedInputException`), một người bán tải file 2 GB làm chết cả pod kéo theo các request khác, và sau một tuần service đột ngột báo `IOException: Too many open files` ở cả kết nối database lẫn HTTP socket.

### 1.2 Bản chất và mô hình tư duy: hai họ stream bọc kiểu củ hành

Ở tầng hệ điều hành, mọi dữ liệu vào/ra (file, socket, pipe) đều là **dãy byte**. Java mô hình hóa chúng bằng **stream** (luồng dữ liệu chảy tuần tự — chỉ trùng tên, hoàn toàn không liên quan tới Stream API của Java 8) chia làm hai họ:

- **Byte stream (`InputStream`, `OutputStream`):** Đọc/ghi byte thô cho dữ liệu nhị phân (ảnh, PDF, zip, file upload).
- **Character stream (`Reader`, `Writer`):** Đọc/ghi ký tự (`char`, đơn vị UTF-16) cho văn bản (CSV, JSON, log).
- **Cầu nối là Charset (`InputStreamReader`, `OutputStreamWriter`):** Bảng mã quy đổi giữa byte và ký tự. Chữ `"Á"` là 2 byte (`C3 81`) trong `UTF-8`, nhưng chỉ là 1 byte (`C1`) trong `windows-1258`. Đọc sai bảng mã là hỏng văn bản.

Java lắp ghép các lớp I/O theo **mẫu Decorator (củ hành nhiều lớp)** — mỗi lớp chỉ làm đúng một việc, đóng lớp ngoài cùng sẽ tự đóng dần vào tới **file descriptor** (tay cầm file do hệ điều hành cấp):

```text
  BufferedReader          <- gom ký tự thành khối (8.192 char), cho readLine()
  +-------------------------------------------------------------------+
  | InputStreamReader     <- charset: giải mã byte <-> char           |
  | +---------------------------------------------------------------+ |
  | | FileInputStream     <- đọc byte thô qua syscall read()        | |
  | | +-----------------------------------------------------------+ | |
  | | | File descriptor của HĐH (giới hạn ulimit -n)              | | |
  | | +-----------------------------------------------------------+ | |
  | +---------------------------------------------------------------+ |
  +-------------------------------------------------------------------+
  Gọi close() lớp ngoài cùng -> tự đóng toàn bộ lớp bên trong
```

Gói **`java.nio.file`** (Java 7+, gọi là NIO.2) gồm `Path` (chỉ là địa chỉ đường dẫn, chưa mở gì) và `Files` (tiện ích dựng sẵn chuỗi decorator ở trên, báo lỗi bằng exception cụ thể thay vì trả `boolean false` mơ hồ như `java.io.File`).

## 2. Đọc file lớn theo luồng, Buffer và File Descriptor

Mục này giải thích vì sao `BufferedReader` giảm hàng nghìn lần system call, vì sao phải dùng `try-with-resources` cho cả `Files.lines` / `Files.list`, và cách đọc file hàng GB với bộ nhớ cố định.

### 2.1 Một lần `readLine()` chạy qua những lớp nào?

Nếu gọi `FileInputStream.read()` từng byte một trên file 100 MB, JVM phải thực hiện 100 triệu **system call** xuống nhân hệ điều hành. `BufferedReader` giữ sẵn mảng `char[8192]` để xin một khối lớn mỗi lần rỗng, sau đó phục vụ hàng chục lần `readLine()` trực tiếp từ RAM:

```flow
title: readLine() với BufferedReader khi buffer đang rỗng
actors: ImportService, BufferedReader, InputStreamReader, Hệ điều hành
ImportService -> BufferedReader: readLine() | Service chỉ cần lấy một dòng CSV.
BufferedReader -> BufferedReader: kiểm tra mảng char[8192] | Buffer đang rỗng.
BufferedReader -> InputStreamReader: read(char[], 0, 8192) | Xin cả khối lớn thay vì từng ký tự.
InputStreamReader -> Hệ điều hành: read(fd, byte[8192]) | Đúng 1 system call lấy tối đa 8 KB.
Hệ điều hành --> InputStreamReader: 8.192 byte
InputStreamReader -> InputStreamReader: giải mã UTF-8 | "Á" (2 byte) thành 1 char; emoji (4 byte) thành 2 char.
InputStreamReader --> BufferedReader: ~8.000 ký tự
BufferedReader -> BufferedReader: tìm ký tự xuống dòng \n | Lần readLine() kế lấy ngay trong RAM.
BufferedReader --> ImportService: "SKU-001,Áo khoác,199000"
```

Với dòng CSV trung bình 100 ký tự, một lần đổ đầy buffer phục vụ khoảng 80 lần `readLine()` — file 2 GB chỉ tốn khoảng 250.000 system call thay vì 2 tỉ (số liệu minh họa). Lưu ý: `Files.newBufferedReader` đã có sẵn lớp buffer, đừng bọc thêm `new BufferedReader(...)` một lần nữa.

**Vòng đời file descriptor:** Mỗi stream mở ra chiếm một số nguyên định danh của hệ điều hành (dùng chung hạn mức `ulimit -n` với socket và kết nối DB). Garbage Collector **không** đóng file kịp thời (`finalize` đã bị đánh dấu loại bỏ từ Java 18). Vì vậy mọi stream, reader, writer và đặc biệt các method trả `Stream` lười của NIO.2 (`Files.lines`, `Files.list`, `Files.walk`) **bắt buộc** nằm trong `try-with-resources` (xem thêm [Exception trong Java](java-exception-handling)).

### 2.2 Refactor nhập CSV hàng GB và chép file upload theo luồng

**1. Nhập CSV theo dòng + gom lô cố định:** Bộ nhớ chỉ gồm buffer 8.192 ký tự cộng một batch 1.000 `ProductRow`, hoàn toàn độc lập với việc file nặng 2 MB hay 5 GB:

```java
public ImportResult importProducts(Path csv, Charset charset) throws IOException {
    int ok = 0;
    int failed = 0;
    int lineNo = 0;
    List<ProductRow> batch = new ArrayList<>(1_000);

    try (BufferedReader reader = Files.newBufferedReader(csv, charset)) {
        reader.readLine(); // bỏ dòng tiêu đề
        lineNo++;
        String line;
        while ((line = reader.readLine()) != null) {
            lineNo++;
            try {
                batch.add(ProductRow.parse(line));
            } catch (IllegalArgumentException e) {
                failed++;
                errors.record(lineNo, e.getMessage()); // ghi nhận dòng lỗi, không dừng cả file
                continue;
            }
            if (batch.size() == 1_000) {
                ok += saveBatch(batch);
                batch.clear();
            }
        }
    }
    if (!batch.isEmpty()) {
        ok += saveBatch(batch);
    }
    return new ImportResult(ok, failed);
}
```

Với CSV thật từ người dùng (có ô chứa dấu phẩy trong ngoặc kép `"Áo, size L"` hoặc xuống dòng trong ô), hãy bọc `Apache Commons CSV` hoặc `Jackson CSV` quanh chính `BufferedReader` này thay vì `split(",")`. Khi chỉ cần xử lý từng dòng độc lập đơn giản, bạn có thể dùng `Files.lines`:

```java
try (Stream<String> lines = Files.lines(csv, StandardCharsets.UTF_8)) {
    long validRows = lines.skip(1).filter(l -> !l.isBlank()).count();
}
```

**2. Chép file upload nhị phân theo luồng & chống Path Traversal:** Đừng gọi `file.getBytes()` (50 request upload 20 MB đồng thời = 1 GB heap). Dùng `InputStream.transferTo` (Java 9+) và **tuyệt đối không dùng tên file client gửi lên** làm tên file trên đĩa:

```java
public Path storeUpload(MultipartFile file, Path uploadDir) throws IOException {
    Path target = uploadDir.resolve(UUID.randomUUID() + ".bin"); // tránh path traversal ../../
    try (InputStream in = file.getInputStream();
         OutputStream out = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
        in.transferTo(out); // Java 9+: chép từng khối nhỏ, bộ nhớ cố định
    }
    return target;
}
```

Nếu bắt buộc ghép một phần đường dẫn từ bên ngoài, luôn chuẩn hóa và xác minh: `Path resolved = uploadDir.resolve(userPart).normalize();` rồi kiểm tra `resolved.startsWith(uploadDir.normalize())`. Đồng thời nhớ giới hạn ở Spring Boot qua `spring.servlet.multipart.max-file-size` (mặc định 1 MB) và `max-request-size` (mặc định 10 MB).

## 3. Charset tiếng Việt, BOM và đọc tài nguyên trong JAR

Mục này giải thích vì sao cùng một file CSV từ Excel Windows mà một chỗ in `�` còn chỗ khác ném exception, và cách xử lý gọn gàng trên Java 21.

### 3.1 Chính sách `REPLACE` vs `REPORT` và lịch sử charset mặc định

Khi `CharsetDecoder` gặp dãy byte không hợp lệ (ví dụ byte `C1` của chữ `"Á"` trong `windows-1258` đem đọc bằng `UTF-8`), nó hành xử theo một trong hai chế độ:

| API sử dụng | Chế độ mặc định | Kết quả với `"Áo khoác"` (`windows-1258`) đọc bằng UTF-8 |
|---|---|---|
| `InputStreamReader`, `new String(bytes, UTF_8)` | **`REPLACE`** | Thay bằng ký tự `U+FFFD` → `"�o kho�c"` (đi tiếp âm thầm) |
| `Files.newBufferedReader`, `Files.readAllLines`, `Files.readString`, `Files.lines` | **`REPORT`** | Ném ngay **`MalformedInputException`** |

**Lưu ý theo phiên bản JDK:** Trước Java 18, các API không truyền charset (`new FileReader(file)`, `String.getBytes()`) dùng charset mặc định của hệ điều hành (Linux là UTF-8, Windows thường là `windows-1252`). Từ **Java 18 (JEP 400)**, charset mặc định toàn JVM luôn là **UTF-8** (charset gốc của OS chuyển sang thuộc tính `native.encoding`). Riêng các method của `Files` luôn mặc định UTF-8 từ khi ra đời. Dù vậy, **luôn truyền tường minh `StandardCharsets.UTF_8`** để ý định rõ ràng trên mọi môi trường.

### 3.2 Nhận diện file Excel Windows, bỏ BOM và đọc tài nguyên JAR

**1. Thử UTF-8 nghiêm ngặt trước, dự phòng `windows-1258` và bỏ BOM:** Do UTF-8 có cấu trúc bit rất chặt (`C0`, `C1` không bao giờ hợp lệ), file `windows-1258` chứa tiếng Việt gần như chắc chắn trượt bước decode `REPORT`:

```java
static Charset detectCharset(byte[] sample) {
    // Cắt bớt tối đa 3 byte cuối nếu mẫu vô tình bị cắt giữa ký tự UTF-8 nhiều byte
    int safeLen = Math.max(0, sample.length - 3);
    try {
        StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(sample, 0, safeLen));
        return StandardCharsets.UTF_8;
    } catch (CharacterCodingException e) {
        return Charset.forName("windows-1258"); // lưới an toàn cho CSV Excel cũ
    }
}

static String stripBom(String firstLine) {
    // Decoder UTF-8 của Java KHÔNG tự bỏ BOM (U+FEFF / EF BB BF)
    return firstLine != null && firstLine.startsWith("\uFEFF")
            ? firstLine.substring(1)
            : firstLine;
}
```

Nếu không gọi `stripBom`, cột đầu tiên của CSV UTF-8 có BOM sẽ là `"\uFEFFsku"`, làm hỏng mọi phép so sánh `"sku".equals(header)`.

**2. Đọc file trong `src/main/resources` khi chạy `java -jar`:** Dùng `Path.of("src/main/resources/...")` chỉ chạy được trong IDE rồi ném `NoSuchFileException` khi đóng gói thành JAR vì tài nguyên nằm *bên trong* file nén. Luôn đọc qua class loader (hoặc `ClassPathResource` / `@Value("classpath:...")` trong Spring):

```java
static String loadEmailTemplate(String name) {
    String resourcePath = "templates/" + name;
    try (InputStream in = EmailTemplates.class.getClassLoader()
            .getResourceAsStream(resourcePath)) {
        if (in == null) {
            throw new IllegalStateException("Không tìm thấy tài nguyên: " + resourcePath);
        }
        return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
        throw new UncheckedIOException(e);
    }
}
```

## 4. Ghi file nguyên tử (`ATOMIC_MOVE`), xuất Excel và dọn file tạm

### 4.1 Vì sao ghi đè trực tiếp tạo ra file dở dang?

`BufferedWriter` gom ký tự trong RAM và chỉ đẩy xuống hệ điều hành khi đầy buffer, gọi `flush()` hoặc `close()` (quên đóng sẽ mất phần cuối file!). Ngoài ra, `Files.newBufferedWriter` mặc định mở với `CREATE`, `TRUNCATE_EXISTING`, `WRITE` (xóa sạch file cũ ngay lúc mở; dùng `StandardOpenOption.APPEND` để ghi nối). Nếu một job khác đọc file đúng lúc đang ghi 500 MB, nó sẽ nhận file cụt hoặc rỗng.

Sơ đồ dưới đây cho thấy cơ chế **ghi file tạm cùng thư mục + `ATOMIC_MOVE`** loại bỏ hoàn toàn tình huống đọc phải file dở dang:

```flow
title: Ghi file nguyên tử với file tạm cùng thư mục và ATOMIC_MOVE
actors: ExportJob, Hệ thống file (OS), AccountingSyncJob
ExportJob -> Hệ thống file (OS): mở orders-2026-11-28.csv.tmp cùng thư mục | File đích cũ vẫn còn nguyên vẹn.
AccountingSyncJob -> Hệ thống file (OS): đọc orders-2026-11-28.csv | Nếu đọc lúc này vẫn thấy trọn vẹn bản cũ.
ExportJob -> Hệ thống file (OS): ghi BOM + toàn bộ dòng + close() | close() đẩy sạch buffer xuống OS.
ExportJob -> Hệ thống file (OS): Files.move(tmp, target, ATOMIC_MOVE, REPLACE_EXISTING) | Đổi tên nguyên tử trên cùng filesystem.
Hệ thống file (OS) --> ExportJob: hoàn tất
AccountingSyncJob -> Hệ thống file (OS): đọc orders-2026-11-28.csv | Thấy trọn vẹn bản mới, không bao giờ cụt dòng.
note: File tạm PHẢI ở cùng thư mục (cùng mount); đặt ở /tmp khác phân vùng sẽ ném AtomicMoveNotSupportedException.
```

(Nếu file cần sống sót qua mất điện đột ngột của server, mở qua `FileChannel` và gọi `force(true)` trước khi đổi tên.)

### 4.2 Xuất CSV mở đẹp bằng Excel, dọn file tạm và Unit Test

Excel trên Windows cần 3 byte BOM (`EF BB BF`, tức ký tự `'\uFEFF'`) ở đầu để nhận diện UTF-8 không lỗi font tiếng Việt. Lưu ý thêm hai chi tiết khi xuất CSV: escape dấu phẩy/ngoặc kép, và đề phòng **CSV injection** (ô bắt đầu bằng `=`, `+`, `-`, `@` có thể bị Excel thực thi như công thức — cân nhắc thêm dấu `'` ở đầu nếu dữ liệu do người dùng nhập).

```java
public Path exportOrdersForExcel(Path dir, LocalDate day, Iterable<OrderRow> rows)
        throws IOException {
    Path target = dir.resolve("orders-" + day + ".csv");
    Path tmp = dir.resolve("orders-" + day + ".csv.tmp"); // cùng thư mục với target

    try (BufferedWriter w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
        w.write('\uFEFF'); // BOM cho Excel Windows (bỏ nếu file dành cho máy/job đọc)
        w.write("Mã đơn,Khách hàng,Tổng tiền (VND)");
        w.newLine();
        for (OrderRow r : rows) {
            w.write(r.orderId() + "," + csvEscape(r.customerName()) + "," + r.totalVnd());
            w.newLine();
        }
    }
    return Files.move(tmp, target,
            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
}

static String csvEscape(String value) {
    boolean needQuote = value.contains(",") || value.contains("\"") || value.contains("\n");
    return needQuote ? "\"" + value.replace("\"", "\"\"") + "\"" : value;
}
```

Với job định kỳ dọn file `.tmp` cũ hơn 24 giờ, nhớ đặt `Files.list(dir)` trong `try-with-resources` và tách thao tác ném checked `IOException` ra helper (xem [Exception trong Java](java-exception-handling)):

```java
void cleanStaleTempFiles(Path dir, Instant now) throws IOException {
    Instant cutoff = now.minus(Duration.ofHours(24));
    try (Stream<Path> files = Files.list(dir)) { // giữ handle thư mục: bắt buộc đóng
        files.filter(p -> p.getFileName().toString().endsWith(".tmp"))
                .filter(p -> lastModifiedOrMax(p).isBefore(cutoff))
                .forEach(this::deleteQuietly);
    }
}

private Instant lastModifiedOrMax(Path p) {
    try { return Files.getLastModifiedTime(p).toInstant(); }
    catch (IOException e) { return Instant.MAX; } // lỗi đọc -> coi như mới để không xóa nhầm
}
```

**Unit test bằng `@TempDir` của JUnit 5** kiểm chứng BOM, không sót file `.tmp` và `stripBom`:

```java
@Test
void exportOrdersWritesUtf8BomAtomically(@TempDir Path tempDir) throws IOException {
    var rows = List.of(new OrderRow("ORD-1", "Nguyễn, Ánh", 250_000));

    Path file = exportOrdersForExcel(tempDir, LocalDate.of(2026, 11, 28), rows);
    byte[] raw = Files.readAllBytes(file);

    assertThat(raw[0]).isEqualTo((byte) 0xEF);
    assertThat(raw[1]).isEqualTo((byte) 0xBB);
    assertThat(raw[2]).isEqualTo((byte) 0xBF);
    assertThat(tempDir.resolve("orders-2026-11-28.csv.tmp")).doesNotExist();
    assertThat(stripBom(Files.readAllLines(file, StandardCharsets.UTF_8).getFirst()))
            .startsWith("Mã đơn");
}
```

## 5. Bẫy thường gặp và over-engineering

Phần lớn sự cố I/O trên production xuất phát từ bốn sai sót dưới đây.

### 5.1 Quên đóng stream / `Files.lines` / `Files.list`

- **Triệu chứng:** Service chạy bình thường vài ngày rồi đột ngột ném `IOException: Too many open files` ở cả kết nối DB lẫn HTTP client; restart lại hết rồi tái diễn.
- **Nguyên nhân:** Stream, reader hoặc `Stream<Path>` từ `Files.lines`/`Files.list`/`Files.walk` không đặt trong `try-with-resources`, hoặc gọi `.close()` ở cuối khối `try` thường nên bị bỏ qua khi có exception.
- **Cách phát hiện:** Theo dõi metric `process.files.open` của Spring Boot Actuator (Micrometer) hoặc đếm trực tiếp trên Linux bằng `ls /proc/<pid>/fd | wc -l` và `lsof -p <pid>`.
- **Cách sửa:** Bọc mọi tài nguyên `AutoCloseable` trong `try-with-resources`; bật cảnh báo *resource leak* trong IDE và static analyzer trên CI.

### 5.2 Đọc cả file không giới hạn vào bộ nhớ

- **Triệu chứng:** `OutOfMemoryError: Java heap space` hoặc container bị Kubernetes OOMKilled đúng lúc người dùng tải file lớn.
- **Nguyên nhân:** Gọi `Files.readAllLines`, `Files.readAllBytes`, `Files.readString`, `MultipartFile.getBytes()` trên file từ người dùng hoặc file log/CSV lớn (nhớ chuỗi UTF-16 có dấu tiếng Việt tốn 2 byte/ký tự + overhead object nên file 2 GB phình vượt xa 2 GB heap).
- **Cách phát hiện:** Phân tích heap dump thấy `byte[]` hoặc `ArrayList<String>` chiếm đa số heap; rà các lời gọi đọc toàn khối trong controller/import service.
- **Cách sửa:** Đọc theo dòng bằng `Files.newBufferedReader` + gom batch cố định; chép file nhị phân bằng `InputStream.transferTo`; cấu hình giới hạn kích thước upload ở tầng web.

### 5.3 Phụ thuộc charset mặc định của hệ điều hành

- **Triệu chứng:** Tiếng Việt hiển thị đẹp trên máy dev nhưng thành `�` hoặc lỗi font khi chạy trên server khác OS (hoặc tự nhiên biến mất khi nâng JDK 17 lên 21).
- **Nguyên nhân:** Dùng `new FileReader(file)`, `String.getBytes()`, `new String(bytes)` không truyền `Charset` (trước Java 18 lấy theo OS).
- **Cách phát hiện:** Grep các lời gọi constructor/method không có tham số `Charset`; dùng SpotBugs bắt quy tắc *reliance on default encoding*.
- **Cách sửa:** Luôn truyền tường minh `StandardCharsets.UTF_8` (hoặc charset đã xác định).

### 5.4 Ghi đè trực tiếp file đang có tiến trình khác đọc (hoặc lưu file bền vững lên đĩa pod)

- **Triệu chứng:** Job đối soát nhận được file CSV thiếu dòng cuối hoặc rỗng; hoặc ảnh người bán upload lên pod này không tồn tại khi request sau rơi vào pod khác.
- **Nguyên nhân:** Ghi thẳng vào file đích với `TRUNCATE_EXISTING` thay vì file tạm + `ATOMIC_MOVE`; hoặc dùng đĩa cục bộ container để lưu dữ liệu lâu dài trong kiến trúc nhiều replica.
- **Cách phát hiện:** Đối chiếu timestamp chỉnh sửa file với thời điểm job đọc chạy; kiểm tra cấu hình volume/storage trong Kubernetes deployment.
- **Cách sửa:** Luôn ghi file tạm cùng thư mục rồi `Files.move(..., ATOMIC_MOVE, REPLACE_EXISTING)` (kèm file cờ `.done` nếu bên đọc là hệ thống ngoài); dữ liệu cần chia sẻ giữa nhiều instance đưa lên Object Storage (như S3), đĩa cục bộ chỉ giữ file tạm.

:::pitfall Nuốt `IOException` bằng khối `catch` rỗng
`try { Files.delete(p); } catch (IOException e) {}` sẽ che giấu cả lỗi thiếu quyền (`AccessDeniedException`), đầy đĩa lẫn file đang bị khóa. Hãy dùng `Files.deleteIfExists(p)` nếu chỉ muốn bỏ qua trường hợp không tồn tại, và luôn log cảnh báo kèm đường dẫn cho các `IOException` khác.
:::

## 6. Trade-off và khi nào không dùng

Bảng chọn API nhanh theo loại dữ liệu và kích thước (ưu tiên `Path` + `Files` của NIO.2 thay cho `java.io.File`, chỉ đổi sang `path.toFile()` khi gọi thư viện cũ):

| Bài toán | API nên dùng | Tránh dùng |
|---|---|---|
| Cấu hình, template nhỏ (vài KB–vài MB) | `Files.readString(path, UTF_8)` | Tự lắp `FileReader` không charset |
| File văn bản lớn (CSV, log) | `Files.newBufferedReader` / `Files.lines` | `Files.readAllLines` |
| Tài nguyên nằm trong JAR | `getResourceAsStream` / `ClassPathResource` | `Path.of("src/main/resources/...")` |
| Chép file nhị phân / upload | `InputStream.transferTo`, `Files.copy` | `MultipartFile.getBytes()` |
| Ghi file cho tiến trình khác đọc | File tạm cùng thư mục + `ATOMIC_MOVE` | Ghi đè trực tiếp (`TRUNCATE_EXISTING`) |
| CSV thật do người dùng tải lên | Commons CSV / Jackson CSV bọc `Reader` | `line.split(",")` |

**Khi nào không nên dùng file cục bộ:** Khi ứng dụng chạy nhiều pod/container (dùng S3 / Object Storage), hoặc khi dữ liệu cần truy vấn và cập nhật đồng thời (dùng Database).

Cây quyết định nhanh khi xử lý I/O:

```text
Dữ liệu vào/ra là gì?
├─ Nhị phân (ảnh, PDF, zip)        -> InputStream/OutputStream + transferTo
└─ Văn bản (CSV, JSON, log)
   ├─ Nhỏ, kích thước biết chắc    -> Files.readString / writeString (UTF_8)
   └─ Lớn hoặc từ người dùng       -> newBufferedReader/lines + try-with-resources
        └─ Nghi từ Excel Windows?  -> detectCharset (UTF-8 strict) + stripBom
File có tiến trình khác cùng đọc?  -> ghi file .tmp cùng thư mục + ATOMIC_MOVE
Nhiều pod cần dùng chung file?     -> Object Storage (S3), không dùng đĩa cục bộ
```

## 7. Checklist khi Review PR

Năm câu hỏi kiểm tra nhanh khi thấy code I/O hoặc thao tác file trong PR:

- **Mọi `InputStream`, `Reader`, `Writer`, `Files.lines`, `Files.list`, `Files.walk` đã nằm trong `try-with-resources` chưa?** Thiếu bất kỳ chỗ nào đều là nguồn rò file descriptor.
- **Có dùng `readAllLines`, `readAllBytes`, `readString` hay `MultipartFile.getBytes()` trên file không giới hạn kích thước từ người dùng không?** Yêu cầu chuyển sang đọc/chép theo luồng.
- **Mọi phép chuyển byte ↔ chuỗi đã ghi tường minh `StandardCharsets.UTF_8` (hoặc charset cụ thể) và xử lý BOM chưa?**
- **Đường dẫn file có ghép trực tiếp `getOriginalFilename()` hay input từ client không?** Bắt buộc sinh UUID hoặc kiểm tra `normalize().startsWith(baseDir)` để chặn path traversal.
- **Code đọc resource có dùng `Path.of("src/main/resources/...")`, hoặc code xuất file có ghi đè trực tiếp lên file đích đang được job khác đọc không?**

## 8. Góc phỏng vấn

Phỏng vấn Java Core thường bắt đầu từ phân biệt byte/character stream rồi nhanh chóng chuyển sang xử lý file lớn, rò file descriptor và ghi file an toàn.

:::interview "Byte stream và character stream khác nhau thế nào? Charset liên quan gì và vì sao tiếng Việt hay bị lỗi?"
**Trả lời thực chiến:**
- `InputStream`/`OutputStream` đọc/ghi **byte thô** (dùng cho nhị phân: ảnh, PDF, zip); `Reader`/`Writer` đọc/ghi **ký tự** (dùng cho văn bản: CSV, JSON, log).
- Cầu nối giữa hai họ là `InputStreamReader`/`OutputStreamWriter` gắn với một **charset**. Cùng một dãy byte (ví dụ `"Á"` là `C3 81` trong UTF-8 nhưng là `C1` trong `windows-1258`), giải mã sai bảng mã sẽ hỏng tiếng Việt.
- Luôn truyền tường minh `StandardCharsets.UTF_8`: trước Java 18 charset mặc định phụ thuộc hệ điều hành, từ Java 18 (JEP 400) mặc định là UTF-8, còn `Files` luôn dùng UTF-8.

**Follow-up hay gặp:**
- *"Vì sao cùng một file CSV lỗi bảng mã mà `Files.readAllLines` ném `MalformedInputException` còn `InputStreamReader` lại in ra ký tự `�`?"* → Do chính sách mặc định của `CharsetDecoder`: `Files.*` dùng `REPORT` (ném lỗi ngay khi gặp byte không hợp lệ), còn `InputStreamReader` và `new String(bytes, charset)` dùng `REPLACE` (thay bằng `U+FFFD` là `�` và đi tiếp).
- *"Bạn xử lý file CSV tiếng Việt người dùng xuất từ Excel Windows thế nào?"* → Đọc mẫu vài chục KB đầu, chạy decoder UTF-8 ở chế độ `REPORT` (trừ tối đa 3 byte cuối phòng cắt giữa ký tự đa byte); nếu báo `CharacterCodingException` thì fallback sang `windows-1258`, và luôn bỏ BOM (`\uFEFF`) ở đầu dòng tiêu đề vì decoder UTF-8 của Java không tự cắt BOM.

**Bị trừ điểm:** Nói "`Reader` nhanh hơn `InputStream`" mà không giải thích bản chất byte vs ký tự và vai trò của charset.
:::

:::interview "Đọc một file CSV 5 GB thế nào để không hết bộ nhớ? Vì sao service chạy lâu lại báo `Too many open files`?"
**Trả lời thực chiến:**
- **Đọc file 5 GB:** Tuyệt đối không dùng `Files.readAllLines` (nạp toàn bộ vào heap). Dùng `Files.newBufferedReader(path, StandardCharsets.UTF_8)` (buffer mặc định 8.192 ký tự giảm hàng nghìn lần system call), xử lý từng dòng, gom thành batch cố định (ví dụ 1.000 dòng) rồi `saveBatch` và `batch.clear()`. Ghi nhận dòng lỗi kèm số dòng thay vì dừng cả file.
- **Lỗi `Too many open files`:** Mỗi file, socket hay kết nối DB mở ra đều tiêu thụ một **file descriptor** của hệ điều hành (giới hạn theo `ulimit -n`). Quên đóng stream (kể cả `Files.lines` / `Files.list`) sẽ rò dần file descriptor (GC không đóng kịp) cho tới khi chạm trần và làm lỗi cả kết nối DB. Cách phòng là luôn dùng `try-with-resources` và giám sát metric `process.files.open` của Actuator hoặc `ls /proc/<pid>/fd | wc -l`.

**Follow-up hay gặp:**
- *"`Files.lines` trả về `Stream<String>` lười (lazy), vì sao vẫn bắt buộc đặt trong `try-with-resources`?"* → Vì stream đó giữ một kênh đọc file mở ở tầng hệ điều hành trong suốt quá trình duyệt; nếu không gọi `close()` (hoặc nếu giữa chừng có exception), file descriptor sẽ không được trả lại OS.
- *"Làm sao ghi file báo cáo 500 MB mà job khác không bao giờ đọc phải file ghi dở?"* → Ghi vào file `.tmp` trong **cùng thư mục** (cùng filesystem), đóng `BufferedWriter` để flush sạch buffer, sau đó gọi `Files.move(tmp, target, ATOMIC_MOVE, REPLACE_EXISTING)`.

**Bị trừ điểm:** Trả lời "tăng `-Xmx` lên 8 GB" hoặc đóng stream bằng `.close()` ở cuối khối `try` thường thay vì `try-with-resources`.
:::

## Key takeaways

- Byte stream (`InputStream`/`OutputStream`) dành cho nhị phân, character stream (`Reader`/`Writer`) dành cho văn bản; luôn truyền tường minh `StandardCharsets.UTF_8`.
- Mọi stream, reader, writer và `Files.lines`/`Files.list`/`Files.walk` bắt buộc đặt trong `try-with-resources` để tránh rò file descriptor (`Too many open files`).
- Chỉ dùng `readAllLines`/`readAllBytes` cho file nhỏ biết chắc kích thước; file lớn đọc theo dòng với `BufferedReader` + batch cố định và chép upload bằng `transferTo`.
- `Files.*` dùng decoder `REPORT` (ném `MalformedInputException`) còn `InputStreamReader` dùng `REPLACE` (`�`); nhớ bỏ BOM `\uFEFF` khi đọc và thêm BOM khi xuất cho Excel.
- Ghi file có tiến trình khác cùng đọc bằng file `.tmp` cùng thư mục rồi `Files.move(..., ATOMIC_MOVE, REPLACE_EXISTING)`; tài nguyên trong JAR đọc qua `getResourceAsStream`.
