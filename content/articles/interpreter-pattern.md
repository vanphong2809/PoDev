---
id: art-interpreter-pattern
slug: interpreter-pattern
title: "Interpreter pattern: một ngôn ngữ nhỏ cho điều kiện nghiệp vụ"
summary: "Xây DSL điều kiện khuyến mãi an toàn bằng Interpreter (Tokenizer, Recursive Descent Parser, AST Java 21): tách parse và evaluate, chặn RCE so với SpEL StandardEvaluationContext, cache Caffeine và giới hạn tài nguyên."
topic: design-pattern
subtopic: "Behavioral"
level: intermediate
readTimeMin: 22
tags: [interpreter, behavioral, dsl, parser, ast, composite, spel, security]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-60, q-design-pattern-61]
relatedArticles: [composite-pattern, visitor-pattern, extensible-design-patterns]
---

Đội marketing muốn tự gõ điều kiện khuyến mãi ngay trên trang quản trị — kiểu như `tier == 'VIP' and (total >= 500000 or category == 'electronics')` — thay vì chờ dev mở PR, review và deploy mất ba ngày. Cái bẫy chết người nhất của bài toán này là một ai đó tiện tay ném thẳng chuỗi người dùng nhập vào `SpelExpressionParser` với ngữ cảnh mặc định, mở toang lỗ hổng thực thi mã từ xa (RCE) ngay trên server production. **Interpreter pattern** cho bạn một lối đi an toàn hơn nhiều: định nghĩa một ngữ pháp nhỏ đúng thứ nghiệp vụ cần, parse thành cây cú pháp một lần lúc lưu và đánh giá siêu nhanh lúc chạy. Bài này đi thẳng vào cách xây DSL an toàn bằng Java 21, cách khoá chặt SpEL khi không muốn tự viết parser, và điểm dừng để chọn JSON Specification hoặc ANTLR.

*(Đã biết khái niệm AST và Tokenizer? Bạn có thể nhảy thẳng tới Mục 2 để xem code Recursive Descent Parser kiểm tra kiểu lúc parse, hoặc Mục 3 để so sánh với `SimpleEvaluationContext` của SpEL.)*

## 1. Bài toán thực tế và bản chất của Interpreter

### 1.1 Nỗi đau trong codebase: hardcode chậm chạp vs lỗ hổng RCE từ SpEL mặc định

Ở **ShopNow**, ban đầu mỗi chương trình khuyến mãi là một class Java riêng. Mỗi lần Marketing đổi điều kiện lại phải chờ một vòng phát hành. Để giải phóng đội dev, một bản đề xuất nhanh đã nhét thẳng biểu thức vào Spring Expression Language (SpEL) với cấu hình mặc định:

```java
// TRƯỚC KHI THIẾT KẾ AN TOÀN: CỰC KỲ NGUY HIỂM với chuỗi từ người dùng!
@Service
public class UnsafePromotionRuleEvaluator {
    private final ExpressionParser parser = new SpelExpressionParser();

    public boolean matches(String ruleText, Cart cart) {
        // Bẫy 1: parse lại chuỗi ở MỖI giỏ hàng -> tốn CPU
        Expression expr = parser.parseExpression(ruleText);
        // Bẫy 2: StandardEvaluationContext cho phép gọi T(...), constructor, method tuỳ ý!
        StandardEvaluationContext ctx = new StandardEvaluationContext(cart);
        return Boolean.TRUE.equals(expr.getValue(ctx, Boolean.class));
    }
}
```

Khi kiểm thử bảo mật, chỉ cần một tài khoản quản trị bị lộ và nhập chuỗi sau vào ô "Điều kiện khuyến mãi":

```text
T(java.lang.Runtime).getRuntime().exec('id')
```

`StandardEvaluationContext` lập tức gọi `Runtime.exec()` trực tiếp trên server JVM. Thêm vào đó, việc gọi `parseExpression()` lại cho từng giỏ hàng dưới tải cao làm CPU tăng vọt, còn khi marketing gõ thiếu một dấu ngoặc, lỗi SpEL trả về toàn thuật ngữ nội bộ khiến họ phải gọi dev sửa hộ.

### 1.2 Bản chất và mô hình tư duy: Parse một lần, Evaluate nhiều lần

**Interpreter** biểu diễn mỗi quy tắc ngữ pháp của một ngôn ngữ nhỏ thành một class, chuyển chuỗi văn bản thành **cây cú pháp trừu tượng (AST — Abstract Syntax Tree)** rồi đánh giá bằng cách gọi `evaluate(context)` trên nút gốc. Về mặt cấu trúc, AST chính là một cây [Composite](composite-pattern):

- **Terminal expression (nút lá):** phép so sánh nguyên tố không chứa biểu thức con (`total >= 500000`).
- **Non-terminal expression (nút kết hợp):** gom các biểu thức con lại (`And`, `Or`).

```text
  Chuỗi: tier == 'VIP' and (total >= 500000 or category == 'phone')
                 |
                 v  1. Tokenizer (cắt token, từ chối ký tự lạ)
                 |  2. Parser    (dựng AST, kiểm tra whitelist)
                 v
                              And
                            /     \
              Compare(tier==VIP)   Or
                                 /    \
              Compare(total>=500000)  Compare(category=='phone')
                 |
                 v  3. Evaluate(ctx): duyệt cây bất biến -> true/false
```

**Mô hình tư duy quan trọng nhất của Interpreter trên backend là tách cứng hai pha:**

1. **Pha Parse (chạy 1 lần lúc lưu luật):** cắt **token** (đơn vị từ vựng nhỏ nhất như `tier`, `>=`, `'VIP'`), dựng AST theo **ngữ pháp (grammar)**, kiểm tra **whitelist** biến/phép toán/kiểu dữ liệu, kiểm soát độ dài và độ sâu ngoặc, trả về lỗi **kèm vị trí ký tự** để người vận hành tự sửa.
2. **Pha Evaluate (chạy hàng nghìn lần mỗi giây trên giỏ hàng):** không bao giờ parse lại; chỉ duyệt AST bất biến lấy từ cache và đọc giá trị biến đã tính sẵn từ `EvalContext` (tuyệt đối không có khái niệm reflection hay gọi method).

## 2. Tự xây DSL điều kiện khuyến mãi an toàn với Java 21

### 2.1 Ngữ pháp EBNF tối thiểu và luồng Parse → Evaluate

Ngôn ngữ khuyến mãi của ShopNow chỉ cần đúng những thứ nghiệp vụ đòi hỏi, mô tả bằng **EBNF** (ký hiệu viết ngữ pháp chuẩn):

```text
expression  := orExpr
orExpr      := andExpr ( "or" andExpr )*
andExpr     := term ( "and" term )*
term        := "(" orExpr ")" | FIELD OP LITERAL
OP          := "==" | "!=" | ">=" | "<=" | ">" | "<"
LITERAL     := NUMBER | STRING
```

Để ý không hề có dấu chấm `.`, ngoặc vuông `[]` hay dấu gọi hàm `()`: những gì ngữ pháp không biểu diễn được thì kẻ tấn công không thể diễn đạt được. Đồng thời, viết dạng lặp `("or" andExpr)*` thay vì đệ quy trái (`orExpr := orExpr "or" andExpr`) để bộ phân tích đệ quy (**recursive descent parser**) không rơi vào vòng lặp vô hạn, và đặt `andExpr` nằm sâu hơn `orExpr` để tự động ưu tiên `and` chặt hơn `or`.

Luồng lúc marketing bấm "Lưu luật":

```flow
title: Pha Parse: kiểm tra ngữ pháp, kiểu và whitelist lúc lưu luật
actors: AdminUI, Tokenizer, RuleParser, RuleStore
AdminUI -> Tokenizer: "tier == 'VIP' and (total >= 500000 or ...)"
Tokenizer --> RuleParser: danh sách Token kèm vị trí ký tự | Từ chối ngay ký tự lạ như dấu chấm, ngoặc vuông.
RuleParser -> RuleParser: parseOr -> parseAnd -> parseTerm | Kiểm tra whitelist biến, kiểu giá trị, độ sâu <= 10.
RuleParser --> AdminUI: AST hợp lệ (hoặc lỗi "ký tự 34: thiếu )") | Người nhập tự sửa được ngay.
AdminUI -> RuleStore: lưu chuỗi gốc + tăng version
```

Luồng khi khách vào checkout và engine đánh giá cây đã biên dịch:

```flow
title: Pha Evaluate: duyệt AST bất biến từ cache, không parse lại
actors: PromotionEngine, AndNode, CompareNode, OrNode
PromotionEngine -> AndNode: evaluate(ctx: VIP, 420.000, electronics)
AndNode -> CompareNode: tier == 'VIP'?
CompareNode --> AndNode: true
AndNode -> OrNode: evaluate(ctx) | Đánh giá nhánh phải do nhánh trái true.
OrNode -> CompareNode: total >= 500000? (false) rồi category == 'electronics'? (true)
OrNode --> AndNode: true
AndNode --> PromotionEngine: true (áp dụng khuyến mãi)
```

### 2.2 Triển khai AST, Tokenizer, Parser kiểm tra kiểu và Cache Caffeine

Dùng `sealed interface` và `record` trong Java 21 giúp toàn bộ cây AST bất biến, gọn gàng và an toàn tuyệt đối khi chia sẻ giữa nhiều thread:

```java
// AST bất biến: chỉ đọc dữ liệu qua EvalContext đã định kiểu, không gọi method tuỳ ý
public sealed interface Expr permits And, Or, Compare {
    boolean evaluate(EvalContext ctx);
}

public record And(Expr left, Expr right) implements Expr {
    @Override
    public boolean evaluate(EvalContext ctx) {
        return left.evaluate(ctx) && right.evaluate(ctx);
    }
}

public record Or(Expr left, Expr right) implements Expr {
    @Override
    public boolean evaluate(EvalContext ctx) {
        return left.evaluate(ctx) || right.evaluate(ctx);
    }
}

public record Compare(String field, String op, Object literal) implements Expr {
    @Override
    public boolean evaluate(EvalContext ctx) {
        Object actual = ctx.value(field);
        return switch (op) {
            case "==" -> actual.equals(literal);
            case "!=" -> !actual.equals(literal);
            case ">=" -> ((Long) actual) >= (Long) literal;
            case "<=" -> ((Long) actual) <= (Long) literal;
            case ">"  -> ((Long) actual) > (Long) literal;
            case "<"  -> ((Long) actual) < (Long) literal;
            default   -> throw new IllegalStateException("Toán tử không hỗ trợ: " + op);
        };
    }
}
```

**Tokenizer** cắt chuỗi kèm vị trí ký tự (`pos`) để trả thông báo lỗi chính xác, đồng thời chặn ngay chuỗi vượt quá 500 ký tự và chuỗi literal vượt quá 100 ký tự:

```java
public record Token(String text, int pos) {}

public final class Tokenizer {
    private static final int MAX_LENGTH = 500;
    private static final Pattern TOKEN = Pattern.compile(
        "\\s*(?:(\\d+)|'([^']{0,100})'|(==|!=|>=|<=|>|<|\\(|\\))|([a-zA-Z_][a-zA-Z0-9_]*))");

    public static List<Token> tokenize(String src) {
        if (src == null || src.length() > MAX_LENGTH) {
            throw new RuleSyntaxException("Biểu thức rỗng hoặc vượt quá " + MAX_LENGTH + " ký tự", 0);
        }
        List<Token> tokens = new ArrayList<>();
        Matcher m = TOKEN.matcher(src);
        int pos = 0;
        while (pos < src.length()) {
            if (src.substring(pos).isBlank()) {
                break;
            }
            if (!m.find(pos) || m.start() != pos) {
                throw new RuleSyntaxException("Ký tự không hợp lệ", pos);
            }
            String text = m.group(2) != null ? "'" + m.group(2) + "'" : m.group().strip();
            tokens.add(new Token(text, m.start()));
            pos = m.end();
        }
        return tokens;
    }
}
```

**RuleParser** áp dụng **whitelist biến + kiểm tra kiểu dữ liệu ngay lúc parse** (từ chối `total == 'VIP'` ngay khi bấm Lưu thay vì để luật âm thầm trả `false` hoặc ném `ClassCastException` lúc khách thanh toán), kèm giới hạn `MAX_DEPTH = 10` và `MAX_NODES = 64`:

```java
public final class RuleParser {
    private static final Map<String, Class<?>> FIELD_TYPES = Map.of(
        "tier", String.class, "category", String.class,
        "total", Long.class, "itemCount", Long.class);
    private static final Set<String> ALL_OPS = Set.of("==", "!=", ">=", "<=", ">", "<");
    private static final int MAX_DEPTH = 10;
    private static final int MAX_NODES = 64;

    private final List<Token> tokens;
    private int index = 0;
    private int depth = 0;
    private int nodes = 0;

    private RuleParser(List<Token> tokens) { this.tokens = tokens; }

    public static Expr parse(String src) {
        RuleParser p = new RuleParser(Tokenizer.tokenize(src));
        Expr expr = p.parseOr();
        if (p.index != p.tokens.size()) {
            throw new RuleSyntaxException("Thừa ký tự sau biểu thức", p.tokens.get(p.index).pos());
        }
        return expr;
    }

    private Expr parseOr() {
        Expr left = parseAnd();
        while (accept("or")) left = countNode(new Or(left, parseAnd()));
        return left;
    }

    private Expr parseAnd() {
        Expr left = parseTerm();
        while (accept("and")) left = countNode(new And(left, parseTerm()));
        return left;
    }
}
```

Phương thức `parseTerm()` kiểm tra độ sâu lồng ngoặc, đối chiếu whitelist biến, xác thực kiểu dữ liệu của literal và đếm số nút `MAX_NODES`:

```java
private Expr parseTerm() {
    if (accept("(")) {
        if (++depth > MAX_DEPTH) {
            throw new RuleSyntaxException("Lồng quá " + MAX_DEPTH + " tầng", pos());
        }
        Expr inner = parseOr();
        expect(")");
        depth--;
        return inner;
    }
    Token field = next();
    Class<?> expectedType = FIELD_TYPES.get(field.text());
    if (expectedType == null) {
        throw new RuleSyntaxException("Biến không được phép: " + field.text(), field.pos());
    }
    Token op = next();
    if (!ALL_OPS.contains(op.text())) {
        throw new RuleSyntaxException("Phép so sánh lạ: " + op.text(), op.pos());
    }
    Object value = parseTypedLiteral(next(), expectedType, op);
    return countNode(new Compare(field.text(), op.text(), value));
}
```

Trong Spring Boot, ta không bao giờ parse lại mỗi request: cache AST bất biến bằng **Caffeine** theo khoá `RuleKey(long id, int version)`. Khi luật được sửa, `version` tăng lên nên khoá mới tự động được biên dịch mà không cần cơ chế xoá cache thủ công:

```java
@Service
public class PromotionRuleCache {
    private final RuleRepository rules;
    private final Cache<RuleKey, Expr> compiled = Caffeine.newBuilder()
        .maximumSize(10_000)
        .build();

    public PromotionRuleCache(RuleRepository rules) {
        this.rules = rules;
    }

    public boolean matches(long ruleId, EvalContext ctx) {
        Rule rule = rules.findActive(ruleId);
        Expr expr = compiled.get(new RuleKey(rule.id(), rule.version()),
            key -> RuleParser.parse(rule.expressionText()));
        return expr.evaluate(ctx);
    }

    record RuleKey(long id, int version) {}
}
```

### 2.3 Unit test nghiệp vụ, kiểm tra kiểu và kiểm thử bảo mật bắt buộc

Mọi DSL tiếp nhận chuỗi từ bên ngoài phải đi kèm bộ test từ chối payload tấn công và input gây cạn tài nguyên:

```java
class RuleParserTest {
    @Test
    void evaluatesValidExpressionWithPrecedence() {
        Expr expr = RuleParser.parse("tier == 'VIP' and (total >= 500000 or category == 'electronics')");
        EvalContext ctx = EvalContext.of(Map.of("tier", "VIP", "total", 420_000L, "category", "electronics"));

        assertThat(expr.evaluate(ctx)).isTrue();
    }

    @Test
    void rejectsTypeMismatchAndRceAndDeepNestingAtParseTime() {
        assertThatThrownBy(() -> RuleParser.parse("total == 'VIP'"))
            .isInstanceOf(RuleSyntaxException.class);
        assertThatThrownBy(() -> RuleParser.parse("T(java.lang.Runtime).getRuntime().exec('id')"))
            .isInstanceOf(RuleSyntaxException.class);
        String deep = "(".repeat(20) + "total >= 1" + ")".repeat(20);
        assertThatThrownBy(() -> RuleParser.parse(deep))
            .isInstanceOf(RuleSyntaxException.class);
    }
}
```

## 3. Khi nào không tự viết parser: SpEL an toàn, JSON Specification và ANTLR

Tự viết Interpreter chỉ đáng khi ngữ pháp nhỏ (vài toán tử, vài biến) và người dùng thích gõ chữ. Trong hệ sinh thái Java/Spring, bạn có ba lựa chọn thay thế thực tế hơn ở nhiều bối cảnh:

- **SpEL khoá chặt bằng `SimpleEvaluationContext`:** phù hợp khi biểu thức do lập trình viên viết trong cấu hình (`@Value("#{...}")`, `@PreAuthorize`), hoặc buộc phải dùng SpEL cho đầu vào hạn chế. Thay vì `StandardEvaluationContext`, luôn dùng `SimpleEvaluationContext.forReadOnlyDataBinding()` kết hợp một `record PromotionFacts` chỉ chứa đúng vài thuộc tính được phép (tuyệt đối không truyền JPA Entity có quan hệ lazy và method nghiệp vụ):

```java
public record PromotionFacts(String tier, long total, String category, long itemCount) {}

@Component
public class SafeSpelEvaluator {
    private static final ExpressionParser PARSER = new SpelExpressionParser();

    public boolean matches(Expression compiledExpr, PromotionFacts facts) {
        // Chỉ đọc thuộc tính: CHẶN T(...), constructor new, bean reference @..., gọi method
        EvaluationContext ctx = SimpleEvaluationContext.forReadOnlyDataBinding().build();
        return Boolean.TRUE.equals(compiledExpr.getValue(ctx, facts, Boolean.class));
    }
}
```

- **Cây JSON (Specification + Composite):** nếu trang quản trị đã có giao diện kéo thả điều kiện (chọn dropdown Biến → Toán tử → Giá trị và gom nhóm AND/OR), hãy lưu thẳng cây điều kiện dưới dạng JSON ánh xạ 1-1 vào `sealed interface Spec` (xem [Thiết kế mở rộng được](extensible-design-patterns)). Bạn loại bỏ hoàn toàn bước viết Tokenizer, Parser và xử lý lỗi cú pháp.
- **Công cụ sinh parser (ANTLR) hoặc ngôn ngữ biểu thức sandbox (Google CEL) / Rules Engine (Drools):** khi ngữ pháp bắt đầu cần hàm tính toán, vòng lặp, danh sách hoặc hàng trăm luật phức tạp liên kết nhau. Đừng cố vá dần parser tự viết thành một ngôn ngữ lập trình nửa vời.

## 4. Bẫy thường gặp và sự cố bảo mật

### 4.1 Đánh giá chuỗi người dùng bằng ngữ cảnh biểu thức đầy quyền

- **Triệu chứng:** Chuỗi điều kiện nhập từ giao diện quản trị có thể đọc biến môi trường, gọi bean Spring hoặc thực thi lệnh hệ điều hành trên server.
- **Nguyên nhân:** Dùng `StandardEvaluationContext` của SpEL (hoặc ScriptEngine như Groovy/Nashorn) cho đầu vào không tin cậy.

```flow
title: SpEL mặc định dẫn tới RCE so với DSL whitelist từ chối lúc parse
actors: Attacker, Evaluator, JVM
Attacker -> Evaluator: "T(java.lang.Runtime).getRuntime().exec('id')"
Evaluator -> JVM: StandardEvaluationContext gọi method static | Cho phép tham chiếu kiểu và gọi method tuỳ ý.
JVM --> Evaluator: thực thi lệnh hệ thống
note: Với DSL whitelist ở Mục 2, cùng chuỗi này bị chặn ngay lúc lưu
Attacker -> Evaluator: cùng chuỗi tấn công gửi vào RuleParser
Evaluator -x Attacker: RuleSyntaxException tại ký tự 1 | Ngữ pháp không có khái niệm gọi method hay dấu chấm.
```

- **Cách phát hiện:** Quét codebase (SAST / code review) tìm mọi chỗ dùng `SpelExpressionParser` kết hợp `StandardEvaluationContext` với chuỗi đọc từ DB hoặc HTTP request.
- **Cách sửa:** Chuyển sang DSL whitelist tối giản hoặc khoá bằng `SimpleEvaluationContext.forReadOnlyDataBinding()` + DTO `record` nhỏ + giới hạn độ dài chuỗi.

### 4.2 Không giới hạn độ dài, độ sâu ngoặc và số nút (DoS / `StackOverflowError`)

- **Triệu chứng:** Một biểu thức lồng 5.000 dấu ngoặc `(((...)))` làm sập thread với `StackOverflowError`; biểu thức dài 50 KB làm chậm toàn bộ luồng tính giá.
- **Nguyên nhân:** Recursive descent parser dùng trực tiếp call stack của JVM và không đặt trần tài nguyên lúc parse.
- **Cách phát hiện:** Chạy fuzz test / security test với chuỗi dài và lồng nhiều ngoặc.
- **Cách sửa:** Kiểm tra `MAX_LENGTH` ngay ở Tokenizer, đếm `depth <= MAX_DEPTH` và `nodes <= MAX_NODES` trong Parser.

### 4.3 Parse lại chuỗi ở mỗi lần đánh giá giỏ hàng

- **Triệu chứng:** CPU tăng tuyến tính theo `số luật × số giỏ hàng/giây`; flame graph cho thấy phần lớn thời gian nằm trong regex của `Tokenizer` hoặc `SpelExpressionParser.parseExpression()`.
- **Nguyên nhân:** Chỉ lưu chuỗi trong DB và gọi `RuleParser.parse()` mỗi lần checkout.
- **Cách phát hiện:** Profiling CPU dưới tải hoặc review code thấy `parse(...)` nằm trong đường nóng checkout.
- **Cách sửa:** Parse một lần và cache AST bất biến theo `(ruleId, version)` trong Caffeine; đồng thời tính sẵn các biến cần truy vấn DB (như `lifetimeSpend`) một lần mỗi giỏ hàng rồi đưa vào `EvalContext`.

### 4.4 Kiểm tra kiểu muộn lúc chạy và thông báo lỗi không có vị trí

- **Triệu chứng:** Marketing lưu được luật `total == 'VIP'` nhưng khuyến mãi không bao giờ chạy hoặc ném `ClassCastException` lúc khách đặt hàng; khi gõ sai cú pháp màn hình chỉ báo "Biểu thức không hợp lệ".
- **Nguyên nhân:** Không kiểm tra kiểu dữ liệu lúc parse và không giữ offset vị trí ký tự trên từng `Token`.
- **Cách phát hiện:** Thử lưu luật sai kiểu hoặc thiếu dấu `)` trên giao diện quản trị.
- **Cách sửa:** Ánh xạ từng biến whitelist sang kiểu dữ liệu bắt buộc và kiểm tra ngay lúc parse; trả về lỗi rõ vị trí ("ký tự 34: thiếu dấu `)`").

:::pitfall Thiếu lưới an toàn vận hành khi trao quyền sửa luật cho người dùng
Một luật hợp lệ về cú pháp vẫn có thể gây thiệt hại tài chính nếu gõ nhầm `total >= 50000` thay vì `500000`. Trước khi bật luật mới, hệ thống cần **dry run** trên vài nghìn giỏ hàng lịch sử (hiện tỉ lệ khớp và chi phí giảm giá ước tính), lưu `(ruleId, ruleVersion)` vào đơn hàng, có audit log lịch sử sửa và một **kill switch** để tắt ngay lập tức.
:::

## 5. Trade-off và khi nào không dùng

| Phương án | Ai viết luật | Bề mặt tấn công | Công bảo trì | Hợp khi |
|---|---|---|---|---|
| **Code Java thuần** | Lập trình viên | Nhỏ nhất | Thấp | Luật ít đổi, không cần chỉnh nóng |
| **Cây JSON (Specification)** | Người vận hành qua UI kéo thả | Nhỏ | Công dựng UI | Đã có trang quản trị trực quan |
| **DSL tự viết (Interpreter)** | Người vận hành gõ chữ | Nhỏ nhất (whitelist) | Viết parser, kiểm tra kiểu, báo lỗi | Ngữ pháp nhỏ, người dùng quen gõ biểu thức |
| **SpEL (`SimpleEvaluationContext`)** | Dev hoặc vận hành có kiểm soát | Nhỏ nếu khoá đúng | Rất thấp | Biểu thức cấu hình đơn giản, không cần thông báo lỗi thân thiện |
| **Rules Engine (Drools) / ANTLR** | Chuyên viên nghiệp vụ / Dev | Trung bình – lớn | Cao (debug, học công cụ) | Hàng trăm luật phức tạp hoặc ngữ pháp lớn |

Cây quyết định nhanh trước khi quyết định viết Interpreter:

```text
Luật chỉ đổi vài lần mỗi quý?
  -> Viết code Java bình thường (Strategy / Specification)

Marketing đổi luật hằng tuần:
  - Đã có giao diện kéo thả?
      -> Lưu cây JSON (Specification + Composite), bỏ qua parser
  - Muốn gõ chuỗi văn bản, ngữ pháp nhỏ (so sánh + and/or)?
      -> Tự viết Interpreter (whitelist + AST bất biến + cache)
  - Ngữ pháp lớn (hàm, vòng lặp, phép tính phức tạp)?
      -> Dùng ANTLR, Google CEL hoặc Rules Engine (Drools)

Biểu thức nằm trong YAML/annotation do chính dev viết?
  -> Dùng SpEL sẵn có của Spring
```

## 6. Checklist khi Review PR

Khi review PR liên quan tới đánh giá biểu thức, DSL hoặc SpEL trong dự án Java/Spring:

- **Có chỗ nào truyền chuỗi từ DB/request vào `StandardEvaluationContext` không?** Nếu có, đánh dấu lỗi bảo mật nghiêm trọng (Critical) ngay lập tức — bắt buộc chuyển sang `SimpleEvaluationContext.forReadOnlyDataBinding()` hoặc DSL whitelist.
- **Việc parse và evaluate đã tách riêng chưa?** Đảm bảo `parse()` không nằm trên đường nóng tính giá mỗi request mà đã được cache theo `(id, version)`.
- **Parser có chặn DoS bằng giới hạn độ dài chuỗi, độ sâu ngoặc và số nút không?** Kiểm tra có unit test gửi 1.000 dấu ngoặc và payload `T(java.lang.Runtime)...` bị từ chối chưa.
- **Kiểm tra kiểu dữ liệu được đặt ở lúc parse hay lúc chạy?** Phải kiểm tra lúc parse để lỗi không nổ lúc khách checkout.
- **Thông báo lỗi cú pháp có kèm vị trí ký tự không?** Tránh các thông báo chung chung như `"Invalid syntax"`.

## 7. Góc phỏng vấn

Interpreter ít khi bị hỏi thuộc lòng sơ đồ GoF, nhưng trong phỏng vấn Senior hay xuất hiện dưới dạng bài toán thiết kế **DSL điều kiện nghiệp vụ** và **bảo mật SpEL**.

:::interview "Interpreter pattern là gì? Khi nào nên viết một DSL nhỏ, khi nào dùng SpEL hay JSON Specification?"
**Trả lời mẫu:**
Interpreter biểu diễn mỗi quy tắc ngữ pháp thành một class; chuỗi đầu vào được tokenizer và parser chuyển thành cây cú pháp (AST — cấu trúc Composite gồm nút lá so sánh và nút kết hợp `And`/`Or`) rồi đánh giá bằng `evaluate(context)`. Trong JDK, `java.util.regex.Pattern` là ví dụ quen thuộc.

Chọn công cụ theo người viết luật và độ lớn ngữ pháp:
- **DSL tự viết (Interpreter):** khi người vận hành muốn gõ chữ, ngữ pháp rất nhỏ (`and`, `or`, ngoặc, phép so sánh) và cần bề mặt tấn công tối thiểu cùng thông báo lỗi thân thiện có vị trí.
- **SpEL:** khi biểu thức nằm trong cấu hình do lập trình viên viết (`@Value`, `@PreAuthorize`). Nếu bất đắc dĩ đánh giá chuỗi từ người dùng, bắt buộc dùng `SimpleEvaluationContext.forReadOnlyDataBinding()` kèm DTO chỉ chứa dữ liệu được phép.
- **Cây JSON (Specification):** khi đã có giao diện kéo thả — bỏ hoàn toàn chi phí viết parser.
- **ANTLR / Rules Engine (Drools):** khi ngữ pháp lớn hoặc có hàng trăm luật phụ thuộc chéo do chuyên viên nghiệp vụ quản lý.

**Follow-up hay gặp:**
- *"Tách pha parse và pha evaluate mang lại lợi ích gì?"* → Hai lợi ích lớn: (1) bảo mật và phản hồi nhanh — mọi lỗi cú pháp, biến ngoài whitelist, sai kiểu bị chặn ngay lúc lưu luật; (2) hiệu năng — AST bất biến được cache theo `(id, version)` và dùng chung giữa mọi thread, lúc chạy chỉ duyệt cây mất vài micro giây thay vì tokenize/parse lại.
- *"`SimpleEvaluationContext` chặn những gì so với `StandardEvaluationContext`?"* → `SimpleEvaluationContext` (đặc biệt chế độ `forReadOnlyDataBinding`) chỉ cho phép đọc thuộc tính data-binding; nó chặn hoàn toàn tham chiếu kiểu `T(...)`, gọi constructor `new`, truy cập Spring bean `@...` và gọi method Java tuỳ ý.

**Bị trừ điểm:** đề xuất dùng `SpelExpressionParser` mặc định (`StandardEvaluationContext`) hoặc `ScriptEngine` cho chuỗi marketing nhập; không nhắc tới giới hạn ngữ pháp và bảo mật.
:::

:::interview "Thiết kế hệ thống cho phép marketing tự nhập điều kiện khuyến mãi dạng chuỗi: bạn đảm bảo an toàn và vận hành ra sao?"
**Trả lời mẫu:**
Thiết kế theo 4 lớp bảo vệ từ lúc nhập tới lúc chạy production:
1. **Ngữ pháp tối thiểu:** chỉ cho phép `or`, `and`, ngoặc đơn và `FIELD OP LITERAL`; không có dấu chấm, ngoặc vuông hay gọi hàm nên không thể diễn đạt hành vi gọi method.
2. **An toàn lúc parse (chạy 1 lần khi lưu):** giới hạn độ dài chuỗi (500 ký tự), độ dài literal (100 ký tự), độ sâu ngoặc (`MAX_DEPTH`), số nút (`MAX_NODES`); kiểm tra whitelist biến (`tier`, `total`, `category`) và kiểm tra kiểu dữ liệu ngay lúc parse; trả lỗi có vị trí ký tự.
3. **An toàn lúc evaluate:** cache AST bất biến trong Caffeine theo `(ruleId, version)`; `EvalContext` truyền sẵn giá trị đã tính từ giỏ hàng, tuyệt đối không reflection lên entity.
4. **Vận hành production:** chạy thử (dry run) luật mới trên vài nghìn giỏ hàng lịch sử để xem tỉ lệ khớp và chi phí ước tính trước khi bật; lưu `(ruleId, version)` vào đơn hàng; có audit log chỉnh sửa và kill switch tắt nhanh.

**Follow-up hay gặp:**
- *"Nên đặt kiểm tra kiểu (ví dụ `total == 'VIP'`) ở bước parse hay bước evaluate?"* → Bắt buộc đặt ở **bước parse lúc lưu**. Nếu để tới lúc evaluate mới phát hiện thì lỗi nổ ra ngay lúc khách đang thanh toán hoặc luật âm thầm trả `false` gây thất thoát/khiếu nại mà người nhập không hay biết.
- *"Nếu một biến trong điều kiện cần truy vấn DB (như tổng chi tiêu cả năm `lifetimeSpend`) thì xử lý hiệu năng thế nào?"* → Không truy vấn DB lồng bên trong `Compare.evaluate()`; chỉ tính sẵn những biến mà tập luật đang kích hoạt thực sự dùng (hoặc nạp lazy có cache theo từng giỏ hàng) rồi đưa vào `EvalContext`.

**Bị trừ điểm:** parse lại chuỗi mỗi lần tính giá; báo lỗi chung chung không có vị trí; quên bước dry run và kill switch khi trao quyền đổi luật tính tiền cho người vận hành.
:::

## Key takeaways

- Interpreter biến mỗi quy tắc ngữ pháp thành một class; chuỗi được parse thành cây AST (Composite) và đánh giá qua `evaluate(context)`.
- Tách cứng Parse (1 lần lúc lưu: whitelist, kiểm tra kiểu, trần độ sâu/số nút, báo lỗi có vị trí) và Evaluate (duyệt AST bất biến từ cache).
- Tuyệt đối không dùng SpEL `StandardEvaluationContext` cho input người dùng; nếu dùng SpEL, phải khoá bằng `SimpleEvaluationContext` + DTO `record`.
- Cache AST theo cặp `(ruleId, version)` giúp tự động cập nhật khi luật thay đổi mà không cần logic xoá cache phức tạp.
- Nếu đã có giao diện kéo thả, lưu cây JSON Specification gọn hơn tự viết parser; ngữ pháp lớn thì chuyển sang ANTLR hoặc CEL.
- Luật do người vận hành nhập cần dry run trên đơn lịch sử, lưu phiên bản luật vào đơn hàng và có kill switch để tắt ngay khi cấu hình nhầm.
