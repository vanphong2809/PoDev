---
id: art-interpreter-pattern
slug: interpreter-pattern
title: "Interpreter pattern: một ngôn ngữ nhỏ cho điều kiện nghiệp vụ"
summary: "Interpreter biến mỗi quy tắc ngữ pháp thành một class và đánh giá câu bằng cây cú pháp: viết DSL điều kiện khuyến mãi (tokenizer, parser đệ quy), an toàn với chuỗi từ người dùng, so với SpEL."
topic: design-pattern
subtopic: "Behavioral"
level: intermediate
readTimeMin: 20
tags: [interpreter, behavioral, dsl, parser, ast, composite, spel, security]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-60, q-design-pattern-61]
relatedArticles: [composite-pattern, visitor-pattern, extensible-design-patterns]
---

Đội marketing muốn tự nhập điều kiện khuyến mãi dạng chữ, ví dụ `tier == 'VIP' and (total >= 500000 or category == 'electronics')`, thay vì chờ lập trình viên phát hành bản mới mỗi lần đổi luật. Ngay khi một chuỗi do người dùng nhập được "chạy" trong hệ thống, bạn đang viết một ngôn ngữ, dù nhỏ. Interpreter là pattern biến mỗi quy tắc ngữ pháp thành một class và đánh giá câu bằng cách duyệt **cây cú pháp**. Đây là pattern ít gặp nhất trong nhóm GoF ở backend thông thường, nhưng khi cần, cái giá của việc làm sai (chạy mã tuỳ ý) rất lớn.

## 1. Tổng quan: Interpreter là gì và tại sao cần

Mục này trả lời: khi nào luật nghiệp vụ cần thành "ngôn ngữ", và Interpreter tổ chức việc đó ra sao.

### 1.1 Vấn đề cần giải quyết

Mỗi chiến dịch khuyến mãi của **ShopNow** có điều kiện riêng. Ban đầu mỗi điều kiện là một class Java; mỗi chiến dịch mới cần lập trình viên viết code, review, phát hành, mất ba ngày cho một thay đổi marketing muốn có trong ba giờ. Một lập trình viên đề xuất cho marketing nhập biểu thức rồi chạy bằng một thư viện đánh giá biểu thức tổng quát với cấu hình mặc định. Đánh giá bảo mật chỉ ra rằng cấu hình đó cho phép gọi method tuỳ ý của Java từ chuỗi nhập vào: một tài khoản quản trị bị lộ là đủ để chạy lệnh trên server.

Cần: một ngôn ngữ **đủ** để diễn đạt điều kiện, và **không hơn**.

### 1.2 Interpreter là gì

**Interpreter** là pattern định nghĩa ngữ pháp của một ngôn ngữ đơn giản bằng các class, mỗi quy tắc ngữ pháp một class, và đánh giá một câu bằng cách dựng **cây cú pháp trừu tượng** (AST) từ các object đó rồi gọi `evaluate()` trên gốc. Nút lá là các phần tử nguyên tố (so sánh `total >= 500000`), nút trong là các phép kết hợp (`and`, `or`); về cấu trúc, đó chính là một cây Composite.

Hình dung một trọng tài đọc luật thi đấu: luật được viết theo cấu trúc "nếu A và (B hoặc C) thì...", trọng tài tách câu thành từng mệnh đề, kiểm tra mệnh đề nhỏ nhất trước rồi ghép lại. Phép so sánh dừng ở chỗ: trọng tài hiểu ngữ cảnh và bỏ qua câu vô nghĩa; parser phải từ chối tường minh mọi thứ nằm ngoài ngữ pháp.

```text
 Chuỗi: tier == 'VIP' and (total >= 500000 or category == 'electronics')
            | tokenizer: cắt thành token
            | parser: dựng cây theo ngữ pháp
                         And
                       /     \
         Compare(tier==VIP)   Or
                            /    \
           Compare(total>=500000) Compare(category==electronics)
            | evaluate(cart): duyệt cây, trả true/false
```

### 1.3 Dùng để làm gì

- Điều kiện khuyến mãi, luật phân loại đơn, luật định tuyến do người vận hành cấu hình.
- Bộ lọc tìm kiếm dạng chữ cho trang quản trị (`status:PAID amount>1000000`).
- Ví dụ quen thuộc: `java.util.regex.Pattern` biên dịch biểu thức chính quy thành cây nút rồi đánh giá; Spring Expression Language (SpEL); cú pháp cron.

### 1.4 Vì sao chọn Interpreter (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Mỗi điều kiện một class Java | An toàn, type-safe | Đổi luật phải phát hành | Luật ít đổi |
| Cây điều kiện lưu dạng JSON (Specification) | An toàn, không cần parser | Người dùng cần giao diện kéo thả | Có giao diện quản trị |
| **DSL nhỏ tự viết (Interpreter)** | Gõ được, đọc được, chỉ cho phép đúng thứ cần | Phải viết parser, thông báo lỗi | Người dùng muốn gõ luật, ngữ pháp nhỏ |
| Thư viện biểu thức (SpEL, ...) | Không phải viết parser | Mạnh hơn mức cần; phải khoá chặt cấu hình | Biểu thức do lập trình viên viết |
| Rules engine (Drools, ...) | Rất mạnh | Nặng, khó debug, học thêm | Hàng trăm luật, chuyên viên nghiệp vụ |

**Khi nào không nên dùng:** ngữ pháp lớn và phức tạp (khi đó dùng công cụ sinh parser như ANTLR); hoặc chỉ cần vài tổ hợp cố định (giao diện chọn sẵn là đủ).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Composite pattern](composite-pattern), [Visitor pattern](visitor-pattern).

- **Mục 2**: thuật ngữ (token, AST, ngữ pháp, parser đệ quy).
- **Mục 3**: từ chuỗi tới cây, đánh giá cây trên giỏ hàng (có sơ đồ động).
- **Mục 4**: cây biểu thức, tokenizer, parser đệ quy có giới hạn.
- **Mục 5**: an toàn khi nhận chuỗi từ người dùng (có sơ đồ động); bẫy hiệu năng.
- **Mục 6–7**: so sánh với SpEL, rules engine và trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Ngữ pháp (grammar)** | Tập quy tắc mô tả câu hợp lệ | `or := and ('or' and)*` |
| **Token** | Đơn vị nhỏ nhất sau khi cắt chuỗi | `tier`, `==`, `'VIP'`, `and` |
| **Tokenizer (lexer)** | Cắt chuỗi thành danh sách token | `"total >= 500000"` → 3 token |
| **Parser** | Dựng cây theo ngữ pháp từ danh sách token | Recursive descent parser |
| **AST** | Cây cú pháp trừu tượng: mỗi nút một phép toán | `And(Compare, Or(...))` |
| **Terminal / non-terminal expression** | Nút lá (so sánh) / nút kết hợp (`and`, `or`) | `Compare` / `And` |
| **Context** | Dữ liệu dùng khi đánh giá | Giỏ hàng và khách hàng |
| **Whitelist** | Chỉ cho phép danh sách cố định (biến, phép toán) | Biến: `tier`, `total`, `category` |

**Mô hình tư duy:** tách hai giai đoạn. **Parse** (một lần, lúc lưu luật): chuỗi thành cây, mọi lỗi cú pháp và mọi thứ ngoài whitelist bị từ chối ở đây. **Evaluate** (mỗi giỏ hàng): duyệt cây đã có, không bao giờ parse lại.

## 3. Cơ chế hoạt động

### 3.1 Từ chuỗi tới cây

```flow
title: Parse một lần lúc lưu luật: chuỗi thành cây biểu thức
actors: Trang quản trị, Tokenizer, Parser, Kho luật
Trang quản trị -> Tokenizer: "tier == 'VIP' and (total >= 500000 or category == 'electronics')"
Tokenizer --> Parser: [tier, ==, 'VIP', and, (, total, >=, 500000, or, ...] | Cắt chuỗi thành token; ký tự lạ bị từ chối ngay.
Parser -> Parser: parseOr() -> parseAnd() -> parseComparison() | Mỗi quy tắc ngữ pháp là một method đệ quy.
Parser -> Parser: kiểm tra biến thuộc whitelist, độ sâu <= 10 | Mọi thứ ngoài ngữ pháp bị từ chối lúc lưu, không phải lúc chạy.
Parser --> Trang quản trị: And(Compare(tier==VIP), Or(...)) | Hoặc lỗi có vị trí: "ký tự 34: thiếu dấu )".
Trang quản trị -> Kho luật: lưu chuỗi gốc và đánh dấu hợp lệ
```

### 3.2 Đánh giá cây trên một giỏ hàng

```flow
title: Evaluate: duyệt cây đã parse, không parse lại
actors: PromotionEngine, And, Compare tier, Or, Compare total
PromotionEngine -> And: evaluate(context: VIP, total 420.000, electronics)
And -> Compare tier: evaluate
Compare tier --> And: true
And -> Or: evaluate
Or -> Compare total: total >= 500000?
Compare total --> Or: false | Or thử tiếp nhánh category (gộp cho gọn sơ đồ).
Or -> Or: category == 'electronics': true
Or --> And: true
And --> PromotionEngine: true: áp khuyến mãi
```

Cây ở đây là Composite: `And`, `Or` gộp kết quả các con; `Compare` tự trả lời. Interpreter = **ngữ pháp + parser + cây Composite có `evaluate()`**.

### 3.3 Ngữ pháp quyết định hình dạng của parser

Ngôn ngữ luật khuyến mãi của ShopNow được mô tả bằng ngữ pháp dạng EBNF:

```text
expression  := orExpr
orExpr      := andExpr ( "or" andExpr )*
andExpr     := comparison ( "and" comparison )*
comparison  := "(" orExpr ")" | IDENT OP literal
OP          := "==" | "!=" | ">=" | "<=" | ">" | "<"
literal     := NUMBER | STRING
```

Mỗi quy tắc thành một method của parser (*recursive descent*): `parseOr()` gọi `parseAnd()`, `parseAnd()` gọi `parseComparison()`, và `parseComparison()` gọi ngược lại `parseOr()` khi gặp dấu ngoặc. Các hệ quả trực tiếp:

1. **Thứ tự ưu tiên nằm trong cấu trúc ngữ pháp**: `and` nằm "sâu" hơn `or`, nên `a or b and c` được hiểu là `a or (b and c)` mà không cần bảng ưu tiên riêng.
2. **Không viết được quy tắc đệ quy trái** (`orExpr := orExpr "or" andExpr`) với recursive descent: method `parseOr()` sẽ gọi chính nó vô hạn trước khi đọc token nào. Dạng lặp `( "or" andExpr )*` thay thế nó.
3. **GoF gọi các node lá (`Compare`, hằng số) là *terminal expression*** và các node gộp (`And`, `Or`) là *nonterminal expression*; mỗi quy tắc ngữ pháp thường tương ứng một class node.
4. **Kiểm tra kiểu lúc parse**: biết `total` là số và `tier` là chuỗi, parser từ chối `total == 'VIP'` ngay lúc lưu luật, thay vì để luật luôn trả `false` một cách khó hiểu lúc chạy.

### 3.4 Chi phí, an toàn, và khi nào không tự viết

Interpreter chạy bằng cách duyệt cây ở mỗi lần đánh giá: chi phí tỉ lệ với số node, thường vài chục node cho một luật, tức vài micro giây. Hai điều làm nó chậm: **parse lại ở mỗi lần đánh giá** (đắt hơn đánh giá nhiều lần, nên parse một lần và lưu cây, mục 4.4) và luật có biến cần **truy vấn** (biến `lifetimeSpend` của khách phải tính từ database); nên tính các biến đó một lần cho mỗi giỏ hàng rồi đưa vào ngữ cảnh.

Ngôn ngữ do người dùng nhập là một **bề mặt tấn công**:

- **Thực thi tuỳ ý**: các engine biểu thức đa năng như SpEL có thể gọi method Java bất kỳ (`T(java.lang.Runtime).getRuntime().exec(...)`) nếu cấu hình mặc định; luật khuyến mãi do nhân viên kinh doanh nhập không được phép có khả năng đó.
- **Từ chối dịch vụ**: biểu thức lồng 10.000 tầng ngoặc làm parser đệ quy tràn stack; chuỗi rất dài làm parse chậm. Giới hạn độ sâu và độ dài lúc parse.
- **Biến ngoài whitelist**: chỉ cho phép các biến đã khai báo (`tier`, `total`, `category`), không cho truy cập thuộc tính tuỳ ý của object.

Tự viết interpreter hợp khi ngôn ngữ **nhỏ và đặc thù** (vài toán tử, vài biến) và cần kiểm soát hoàn toàn thông báo lỗi. Khi cần nhiều hơn (hàm, phép toán số học, danh sách), dùng engine có sẵn được cấu hình an toàn (SpEL với `SimpleEvaluationContext`, mục 4.5, hoặc CEL của Google, thiết kế riêng cho biểu thức không có tác dụng phụ), thay vì phát triển dần interpreter tự viết thành một ngôn ngữ lập trình nửa vời.

## 4. Sử dụng trong thực tế

### 4.1 Cây biểu thức

Mỗi quy tắc ngữ pháp một `record`. Để ý `Compare` chỉ đọc biến qua `context.value(field)`, không có cách nào gọi method tuỳ ý.

```java
public sealed interface Expr permits And, Or, Compare {
    boolean evaluate(EvalContext ctx);
}
public record And(Expr left, Expr right) implements Expr {
    public boolean evaluate(EvalContext c) { return left.evaluate(c) && right.evaluate(c); }
}
public record Or(Expr left, Expr right) implements Expr {
    public boolean evaluate(EvalContext c) { return left.evaluate(c) || right.evaluate(c); }
}
public record Compare(String field, String op, Object literal) implements Expr {
    public boolean evaluate(EvalContext c) {
        Object actual = c.value(field);                  // chỉ biến trong whitelist
        return switch (op) {
            case "==" -> actual.equals(literal);
            case "!=" -> !actual.equals(literal);
            case ">=" -> ((Long) actual) >= (Long) literal;
            case "<=" -> ((Long) actual) <= (Long) literal;
            case ">"  -> ((Long) actual) > (Long) literal;
            case "<"  -> ((Long) actual) < (Long) literal;
            default -> throw new IllegalStateException(op);
        };
    }
}
```

### 4.2 Tokenizer

```java
public final class Tokenizer {
    private static final Pattern TOKEN = Pattern.compile(
        "\\s*(?:(\\d+)|'([^']{0,100})'|(==|!=|>=|<=|>|<|\\(|\\))|([a-zA-Z_][a-zA-Z0-9_]*))");

    public static List<String> tokenize(String src) {
        if (src.length() > 500) throw new RuleSyntaxException("Biểu thức quá dài", 0);
        List<String> tokens = new ArrayList<>();
        Matcher m = TOKEN.matcher(src);
        int pos = 0;
        while (pos < src.length()) {
            if (src.substring(pos).isBlank()) break;
            if (!m.find(pos) || m.start() != pos) throw new RuleSyntaxException("Ký tự không hợp lệ", pos);
            tokens.add(m.group(2) != null ? "'" + m.group(2) + "'" : m.group().strip());
            pos = m.end();
        }
        return tokens;
    }
}
```

Giới hạn độ dài chuỗi và độ dài chuỗi ký tự trong dấu nháy ngay từ bước đầu. Ký tự nằm ngoài ngữ pháp (dấu chấm, ngoặc vuông, dấu chấm phẩy) bị từ chối kèm vị trí.

### 4.3 Parser đệ quy

Mỗi quy tắc ngữ pháp là một method; `and` gắn chặt hơn `or` vì `parseOr` gọi `parseAnd`.

```java
public final class RuleParser {
    private static final Set<String> FIELDS = Set.of("tier", "total", "category", "itemCount");
    private static final int MAX_DEPTH = 10;
    private final List<String> t; private int i = 0; private int depth = 0;

    private RuleParser(List<String> tokens) { this.t = tokens; }

    public static Expr parse(String src) {
        RuleParser p = new RuleParser(Tokenizer.tokenize(src));
        Expr e = p.parseOr();
        if (p.i != p.t.size()) throw new RuleSyntaxException("Thừa ký tự sau biểu thức", p.i);
        return e;
    }

    private Expr parseOr()  { Expr e = parseAnd();  while (accept("or"))  e = new Or(e, parseAnd());  return e; }
    private Expr parseAnd() { Expr e = parseTerm(); while (accept("and")) e = new And(e, parseTerm()); return e; }

    private Expr parseTerm() {
        if (accept("(")) {
            if (++depth > MAX_DEPTH) throw new RuleSyntaxException("Lồng quá " + MAX_DEPTH + " tầng", i);
            Expr inner = parseOr();
            expect(")");
            depth--;
            return inner;
        }
        String field = next();
        if (!FIELDS.contains(field)) throw new RuleSyntaxException("Biến không được phép: " + field, i);
        String op = next();
        if (!Set.of("==", "!=", ">=", "<=", ">", "<").contains(op)) throw new RuleSyntaxException("Phép so sánh lạ: " + op, i);
        String lit = next();
        Object value = lit.startsWith("'") ? lit.substring(1, lit.length() - 1) : Long.parseLong(lit);
        return new Compare(field, op, value);
    }
    // accept(), expect(), next(): đọc token và báo lỗi có vị trí (lược bớt)
}
```

Luật được parse **lúc lưu**; lỗi trả về cho người nhập ngay trên trang quản trị. Khi chạy, engine giữ cây đã parse (cache theo id và phiên bản luật) và chỉ gọi `evaluate()`.

### 4.4 Parse một lần, dùng nhiều lần

Luật được parse lúc lưu (sơ đồ 3.1), nhưng mỗi pod khi khởi động hay khi luật đổi vẫn phải parse lại từ chuỗi lưu trong database. Giữ cây đã parse trong cache theo **id và phiên bản** của luật:

```java
@Service
public class RuleCache {
    private final RuleRepository rules;
    private final Cache<RuleKey, Expr> compiled = Caffeine.newBuilder().maximumSize(10_000).build();

    public RuleCache(RuleRepository rules) { this.rules = rules; }

    public boolean matches(long ruleId, EvalContext ctx) {
        Rule rule = rules.findActive(ruleId);                                 // có version, tăng mỗi lần sửa
        Expr expr = compiled.get(new RuleKey(rule.id(), rule.version()),
                                 k -> new Parser(new Tokenizer(rule.text()).tokens()).parse());
        return expr.evaluate(ctx);
    }
}

record RuleKey(long id, int version) {}
```

Các điểm quyết định:

1. **Khoá gồm phiên bản**: sửa luật làm `version` tăng, khoá mới được parse; bản cũ tự bị đẩy ra khi cache đầy. Không cần cơ chế xoá cache khi sửa luật.
2. **Cây bất biến** nên dùng chung an toàn giữa mọi thread đánh giá cùng lúc.
3. **Lỗi parse ở đây là lỗi hệ thống**, không phải lỗi người dùng: luật đã được kiểm tra lúc lưu, nên một luật trong database không parse được nghĩa là parser đã đổi theo hướng không tương thích. Ghi log và bỏ qua luật đó thay vì làm hỏng cả giỏ hàng.

### 4.5 Lựa chọn khác: SpEL cấu hình an toàn

Nếu không muốn tự viết parser, Spring Expression Language đánh giá được cùng luật, với điều kiện giới hạn quyền của nó:

```java
private static final ExpressionParser SPEL = new SpelExpressionParser();

boolean matches(String ruleText, PromotionFacts facts) {
    Expression expr = SPEL.parseExpression(ruleText);                       // nên cache như mục 4.4
    EvaluationContext ctx = SimpleEvaluationContext.forReadOnlyDataBinding().build();
    return Boolean.TRUE.equals(expr.getValue(ctx, facts, Boolean.class));   // facts: record chỉ chứa tier, total, category
}

// Luật dạng SpEL: "tier == 'VIP' and (total >= 500000 or category == 'electronics')"
```

Các điểm quyết định:

1. **`SimpleEvaluationContext.forReadOnlyDataBinding()`** chỉ cho đọc thuộc tính của object gốc; không gọi được constructor, method static, không tham chiếu kiểu (`T(...)`), không gán giá trị. `StandardEvaluationContext` mặc định thì cho phép tất cả, không bao giờ dùng với biểu thức do người dùng nhập.
2. **Object gốc là một record chỉ chứa dữ liệu được phép** (`PromotionFacts`), không phải entity `Customer` có hàng chục thuộc tính và quan hệ lazy.
3. Đánh đổi so với interpreter tự viết: thông báo lỗi của SpEL hướng tới lập trình viên, không thân thiện với nhân viên kinh doanh; và ngôn ngữ rộng hơn nhu cầu, khó giải thích "được viết gì, không được viết gì".

Test an toàn bắt buộc cho cả hai cách: các chuỗi tấn công như `T(java.lang.Runtime).getRuntime().exec('id')`, `new java.io.File('/etc/passwd')`, và một biểu thức lồng 5.000 tầng ngoặc phải bị **từ chối** với lỗi rõ ràng, không được thực thi hay làm sập tiến trình.

## 5. Bẫy thường gặp và sự cố

### 5.1 Chạy biểu thức của người dùng bằng thư viện tổng quát

- **Triệu chứng:** biểu thức nhập vào gọi được method, tạo object, đọc biến môi trường.
- **Nguyên nhân:** thư viện biểu thức mạnh (ví dụ SpEL với `StandardEvaluationContext`) cho phép tham chiếu kiểu, gọi constructor, gọi method tuỳ ý.

```flow
title: Vì sao không đánh giá chuỗi người dùng bằng ngữ cảnh đầy quyền
actors: Tài khoản quản trị bị lộ, Trình đánh giá đầy quyền, JVM
Tài khoản quản trị bị lộ -> Trình đánh giá đầy quyền: điều kiện chứa tham chiếu tới class hệ thống | Kẻ tấn công chèn biểu thức gọi method tuỳ ý.
Trình đánh giá đầy quyền -> JVM: gọi method theo biểu thức | Ngữ cảnh mặc định cho phép tham chiếu kiểu và gọi method.
JVM --> Trình đánh giá đầy quyền: thực thi
note: Một chuỗi "điều kiện khuyến mãi" thành đường chạy mã tuỳ ý trên server
Tài khoản quản trị bị lộ -> Trình đánh giá đầy quyền: với DSL whitelist: cùng chuỗi đó
Trình đánh giá đầy quyền -x Tài khoản quản trị bị lộ: từ chối lúc parse: ký tự không hợp lệ | Ngữ pháp không có khái niệm "gọi method".
```

- **Cách sửa:** DSL nhỏ với whitelist biến và phép toán; nếu bắt buộc dùng SpEL cho dữ liệu người dùng, dùng `SimpleEvaluationContext` (chỉ truy cập thuộc tính, không tham chiếu kiểu, không gọi constructor hay bean) và vẫn giới hạn độ dài.

### 5.2 Biểu thức gây tốn tài nguyên

- **Triệu chứng:** một luật lồng 500 tầng ngoặc làm parser `StackOverflowError`; một luật rất dài làm chậm mọi giỏ hàng.
- **Nguyên nhân:** không giới hạn độ dài, độ sâu.
- **Cách sửa:** giới hạn độ dài chuỗi, độ sâu lồng, số nút của cây lúc parse.

### 5.3 Parse lại ở mỗi lần đánh giá

- **Triệu chứng:** CPU tăng theo số luật × số giỏ hàng; profiler cho thấy thời gian nằm ở tokenizer.
- **Nguyên nhân:** lưu chuỗi và parse lại ở mỗi lần kiểm tra.
- **Cách sửa:** parse một lần, cache cây theo id và phiên bản luật; cây bất biến nên dùng chung giữa các thread an toàn.

:::pitfall Thông báo lỗi không có vị trí
"Biểu thức không hợp lệ" không giúp người nhập sửa gì. Parser nên trả về vị trí và lý do ("ký tự 34: thiếu dấu )"); đây là khác biệt giữa một DSL người dùng tự sửa được và một DSL đổ mọi lỗi về đội lập trình.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | DSL tự viết | SpEL (`SimpleEvaluationContext`) | Cây JSON (Specification) | Rules engine |
|---|---|---|---|---|
| Ai viết luật | Người vận hành, gõ chữ | Lập trình viên, hoặc người vận hành có kiểm soát | Người vận hành, qua giao diện | Chuyên viên nghiệp vụ |
| Bề mặt tấn công | Nhỏ nhất (whitelist) | Nhỏ nếu cấu hình đúng | Nhỏ | Lớn |
| Công viết | Parser, thông báo lỗi | Ít | Giao diện kéo thả | Tích hợp, học |
| Hợp khi | Ngữ pháp nhỏ, người dùng muốn gõ | Biểu thức đơn giản trong cấu hình | Đã có trang quản trị | Rất nhiều luật phức tạp |

```text
Luật ít đổi                                   -> code Java
Người vận hành đổi luật hằng tuần:
  - Có giao diện kéo thả                      -> cây JSON (Specification + Composite)
  - Muốn gõ chữ, ngữ pháp nhỏ                 -> DSL tự viết (Interpreter) với whitelist
Ngữ pháp lớn, nhiều cấu trúc                  -> công cụ sinh parser (ANTLR)
Biểu thức do lập trình viên viết trong cấu hình -> SpEL
```

## 7. Góc phỏng vấn

:::interview "Interpreter pattern là gì? Khi nào nên viết một DSL nhỏ, khi nào dùng thư viện biểu thức?"
Interpreter biểu diễn mỗi quy tắc ngữ pháp bằng một class; câu được parse thành cây (thường là Composite) và đánh giá bằng `evaluate()` trên gốc; `java.util.regex` là ví dụ. Viết DSL nhỏ khi người vận hành cần gõ luật, ngữ pháp nhỏ, và bạn muốn bề mặt tấn công tối thiểu (whitelist biến và phép toán, thông báo lỗi có vị trí). Dùng thư viện biểu thức như SpEL khi biểu thức do lập trình viên viết, hoặc khoá chặt bằng `SimpleEvaluationContext`. Ngữ pháp lớn thì dùng ANTLR. Bị trừ điểm: đề xuất `eval` chuỗi người dùng bằng ngữ cảnh đầy quyền.
:::

:::interview "Cho marketing nhập điều kiện dạng chuỗi: thiết kế parser và interpreter an toàn thế nào?"
Tách parse và evaluate. Parse một lần lúc lưu: tokenizer chỉ chấp nhận các token của ngữ pháp, parser đệ quy với whitelist biến và phép toán, giới hạn độ dài, độ sâu, số nút; lỗi trả về có vị trí. Lưu chuỗi gốc kèm phiên bản; cache cây đã parse. Evaluate chỉ duyệt cây, đọc biến qua một context có kiểu, không có khái niệm gọi method. Thêm: chạy thử luật trên đơn lịch sử trước khi bật, ghi lại phiên bản luật đã áp vào đơn.
:::

## Key takeaways

- Interpreter biểu diễn mỗi quy tắc ngữ pháp bằng một class; câu thành cây Composite và được đánh giá bằng evaluate().
- Tách parse (một lần, lúc lưu, từ chối mọi thứ ngoài ngữ pháp) và evaluate (mỗi lần dùng, chỉ duyệt cây).
- Whitelist biến và phép toán, giới hạn độ dài và độ sâu; thông báo lỗi phải có vị trí.
- Không đánh giá chuỗi người dùng bằng ngữ cảnh đầy quyền; với SpEL dùng SimpleEvaluationContext.
- Ngữ pháp nhỏ thì tự viết parser đệ quy; ngữ pháp lớn thì dùng công cụ như ANTLR.
