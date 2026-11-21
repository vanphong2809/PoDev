---
id: art-system-design-news-feed
slug: system-design-news-feed
title: "Case study news feed: fan-out khi ghi hay khi đọc, tài khoản nổi tiếng và xếp hạng"
summary: "Thiết kế feed cho mạng xã hội trăm triệu người dùng: fan-out on write và on read, mô hình lai cho tài khoản nhiều follower, cache timeline giới hạn, phân trang ổn định, xếp hạng, xoá bài và chặn."
topic: system-design
subtopic: "Nâng cao"
level: advanced
readTimeMin: 18
tags: [news-feed, timeline, fan-out, celebrity-problem, redis, ranking, cursor-pagination, case-study]
updatedAt: 2026-11-22
relatedQuestions: [q-system-design-41]
relatedArticles: [system-design-probabilistic-structures, system-design-caching, system-design-message-queues, system-design-event-sourcing-cqrs]
---

Feed là bài system design kinh điển vì nó ép bạn đối mặt với một câu hỏi không có đáp án chung: làm việc nặng **lúc ghi** để đọc nhanh, hay làm **lúc đọc** để ghi rẻ? Một người bình thường đăng bài cho 200 follower thì cách nào cũng ổn; một ca sĩ có 50 triệu follower đăng một bài thì cách "ghi trước" tạo ra 50 triệu lượt ghi, còn cách "đọc lúc cần" làm mỗi lần mở app phải gom bài từ hàng nghìn nguồn. Bài này đi qua thiết kế feed cho một mạng xã hội cỡ lớn theo trình tự phỏng vấn, tập trung vào những đánh đổi có số liệu.

## 1. Tổng quan: bài toán feed

Phần này chốt yêu cầu và cho thấy bằng số vì sao cách làm ngây thơ không chạy được.

### 1.1 Bối cảnh và yêu cầu

**ShopNow Social** là tính năng cộng đồng của ShopNow: người dùng theo dõi (*follow*) nhau và theo dõi cửa hàng, đăng bài review có ảnh, và mở **home feed** để xem bài mới của những người mình theo dõi.

Yêu cầu chức năng:

- Đăng bài; follow và unfollow; xem home feed của mình, cuộn vô hạn.
- Feed ưu tiên bài mới và bài liên quan (có xếp hạng, không thuần thời gian).
- Xoá bài, chặn người dùng, bài riêng tư phải biến mất khỏi feed của người không được xem.

Yêu cầu phi chức năng:

- Mở feed nhanh: p99 dưới 300 ms cho trang đầu.
- Bài mới xuất hiện trong feed của follower trong vài giây tới vài chục giây (không cần tức thì).
- Đọc nhiều hơn ghi rất nhiều; chịu được tài khoản có hàng chục triệu follower.

### 1.2 Ước lượng

Số liệu minh hoạ:

- 100 triệu người dùng hoạt động mỗi ngày (DAU), mỗi người mở feed 10 lần/ngày: 10^9 lượt đọc feed/ngày ≈ **11.600 lượt/giây**, đỉnh khoảng 35.000 lượt/giây.
- 10% người dùng đăng 1 bài/ngày: 10 triệu bài/ngày ≈ **115 bài/giây**.
- Trung bình mỗi người có 200 follower; phân bố rất lệch: vài nghìn tài khoản có trên 1 triệu follower.

Tỉ lệ đọc/ghi khoảng **100 lần**. Trung bình mỗi bài cần tới 200 feed: 10 triệu × 200 = **2 tỉ lượt chèn vào feed mỗi ngày** ≈ 23.000 lượt/giây nếu làm lúc ghi. Con số này quyết định mọi thứ phía sau.

### 1.3 Cách ngây thơ

Feed của người dùng U chính là một câu truy vấn:

```sql
SELECT p.* FROM posts p
JOIN follows f ON f.followee_id = p.author_id
WHERE f.follower_id = :u
ORDER BY p.created_at DESC
LIMIT 20;
```

Với người theo dõi 500 tài khoản, câu này phải tìm bài mới nhất của 500 tác giả rồi trộn lại. Ở 35.000 lượt/giây, và bảng `posts` đã chia shard theo tác giả, mỗi lượt mở feed thành hàng trăm truy vấn tới nhiều shard. Đây chính là **fan-out on read** ở dạng thô nhất; mục 3 sẽ cho thấy nó vẫn có chỗ dùng, nhưng không thể là cách duy nhất.

### 1.4 Bài viết đi qua những gì

Mục 2: thuật ngữ và mô hình dữ liệu. Mục 3: hai cách fan-out và mô hình lai. Mục 4: lưu trữ timeline, phân trang, xếp hạng. Mục 5: xoá, chặn, unfollow, người dùng không hoạt động. Mục 6: code. Mục 7–8: sự cố và vận hành. Đọc xong bạn trình bày được thiết kế feed có số liệu và giải thích được ngưỡng chuyển giữa push và pull.

## 2. Thuật ngữ và mô hình dữ liệu

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| **Timeline / home feed** | Danh sách bài hiển thị cho một người, gom từ những người họ follow | Feed của U |
| **Fan-out on write (push)** | Khi có bài mới, chèn id bài vào timeline của mọi follower ngay lúc đó | 1 bài → 200 lượt chèn |
| **Fan-out on read (pull)** | Khi mở feed, lấy bài mới của những người mình follow rồi trộn | 1 lượt mở → đọc 500 nguồn |
| **Celebrity / hot user** | Tài khoản có số follower cực lớn | Ca sĩ 50 triệu follower |
| **Write amplification** | Một thao tác ghi logic sinh ra nhiều thao tác ghi vật lý | 1 bài → 50 triệu lượt chèn |
| **Hydration** | Bổ sung nội dung đầy đủ (tác giả, ảnh, số like) cho danh sách id | id bài → thẻ bài hiển thị |
| **Candidate generation** | Bước gom tập bài ứng viên trước khi xếp hạng | 500 bài gần nhất |

Mô hình dữ liệu tách ba phần có tính chất truy cập rất khác nhau:

```text
 posts (nguồn sự thật)           follows (đồ thị)                timeline cache
 post_id, author_id,            follower_id, followee_id,       user_id -> [post_id...]
 created_at, content,           created_at                      (chỉ id, giới hạn N mục)
 visibility                     shard theo follower_id           (Redis, có thể dựng lại)
 shard theo author_id           + bảng ngược theo followee_id
```

Bảng `follows` cần **hai chiều tra cứu**: "U follow những ai" (cho pull) và "ai follow tác giả A" (cho push). Hai chiều có khoá phân vùng khác nhau nên thường lưu hai bản, mỗi bản shard theo một khoá. Timeline cache chỉ chứa **id**; nội dung bài được hydrate khi đọc, nhờ đó sửa bài hay đổi ảnh đại diện không phải cập nhật hàng triệu timeline.

## 3. Fan-out: push, pull và lai

Phần này là trái tim của bài: hai chiến lược, cái giá bằng số, và cách kết hợp.

### 3.1 Fan-out on write

Khi tác giả đăng bài:

1. Lưu bài vào `posts`, phát sự kiện `PostCreated` lên hàng đợi.
2. **Fan-out worker** đọc danh sách follower của tác giả theo từng lô (ví dụ 5.000 người một lô).
3. Với mỗi follower, chèn `post_id` vào đầu timeline của họ trong Redis và cắt bớt phần cuối để giữ tối đa N mục.

```flow
title: Fan-out on write cho tác giả bình thường
actors: PostService, Queue, FanoutWorker, TimelineCache
PostService -> PostService: lưu bài p-901 vào posts
PostService -> Queue: PostCreated(p-901, author A) | Trả lời tác giả ngay, không chờ fan-out.
Queue -> FanoutWorker: PostCreated(p-901)
FanoutWorker -> FanoutWorker: đọc 200 follower của A (theo lô)
FanoutWorker -> TimelineCache: ZADD timeline:{f} score=t p-901, cho từng follower | Pipeline nhiều lệnh một lượt.
FanoutWorker -> TimelineCache: ZREMRANGEBYRANK giữ 800 mục mới nhất
note: Khi follower mở app, feed chỉ là đọc 20 id đầu từ timeline của họ rồi hydrate
```

**Đọc cực rẻ**: mở feed là một lệnh đọc trên một key. **Ghi đắt và không đều**: chi phí tỉ lệ với số follower. Với tác giả 50 triệu follower, một bài là 50 triệu lượt chèn; ở 100.000 lượt chèn/giây cho một nhóm worker, mất 500 giây để bài tới hết follower, trong lúc đó các bài khác xếp hàng phía sau.

Twitter mô tả cách tiếp cận này trong bài nói *Timelines at Scale* (QCon 2013): home timeline của mỗi người được giữ trong một cụm Redis dưới dạng danh sách id, giới hạn khoảng 800 mục, fan-out khi có tweet mới, và tài khoản có lượng follower rất lớn được xử lý riêng.

### 3.2 Fan-out on read

Khi người dùng mở feed: lấy danh sách những người họ follow, lấy vài bài mới nhất của mỗi người (từ cache "bài gần đây của tác giả"), trộn theo thời gian hoặc điểm xếp hạng.

**Ghi cực rẻ**: đăng bài chỉ là một lượt ghi. **Đọc đắt**: tỉ lệ với số người mình follow. Bài của tác giả nổi tiếng chỉ nằm ở **một** chỗ (cache bài gần đây của họ), được hàng triệu người đọc: đây là bài toán **hot key** đọc, giải bằng nhân bản cache và cache cục bộ ở từng instance (xem bài [Caching](system-design-caching)).

### 3.3 Mô hình lai

Hai cách có điểm yếu ngược nhau, nên hệ thống thực tế kết hợp:

- Tác giả có số follower **dưới ngưỡng** (ví dụ 100.000): fan-out on write.
- Tác giả **trên ngưỡng**: không fan-out; bài của họ được **kéo** lúc đọc.
- Khi mở feed: đọc timeline đã dựng sẵn (phần push) + lấy bài gần đây của những tài khoản nổi tiếng mà người này follow (phần pull, thường chỉ vài chục tài khoản) → trộn.

```text
 Mở feed của U
   |-- timeline:{U} trong Redis  (id bài từ tác giả thường, đã push sẵn)
   |-- U follow 12 tài khoản nổi tiếng -> recent:{celeb} x 12 (cache, nhân bản)
   +-- trộn theo score -> xếp hạng -> lấy 20 -> hydrate -> trả về
```

Ngưỡng không cần chính xác; nó cân bằng giữa chi phí ghi (follower × số bài) và chi phí đọc (số người nổi tiếng mỗi người follow). Một số hệ thống còn dùng tiêu chí khác ngoài số follower: tần suất đăng (tài khoản đăng 200 bài/ngày tốn fan-out hơn tài khoản 2 triệu follower đăng 1 bài/tuần).

### 3.4 Bỏ qua người dùng không hoạt động

Trong 200 follower trung bình, nhiều người đã lâu không mở app. Fan-out vào timeline của họ là lãng phí bộ nhớ và công ghi. Cách làm phổ biến: **chỉ fan-out cho người hoạt động gần đây** (ví dụ mở app trong 30 ngày); timeline của người không hoạt động bị xoá khỏi cache, và khi họ quay lại thì **dựng lại** bằng fan-out on read một lần rồi lưu vào cache. Nếu 40% follower không hoạt động, kỹ thuật này cắt 40% lượt chèn.

| | Push | Pull | Lai |
|---|---|---|---|
| Chi phí đăng bài | Theo số follower | Hằng số | Theo số follower, có trần |
| Chi phí mở feed | Một lần đọc | Theo số người follow | Một lần đọc + vài nguồn |
| Độ trễ bài tới follower | Vài giây (tác giả thường) | Tức thì | Tức thì cho bài kéo |
| Bộ nhớ | Lớn (N id × số người hoạt động) | Nhỏ | Lớn |
| Điểm yếu | Celebrity | Người follow nhiều | Phức tạp hơn, hai đường đọc |

## 4. Lưu timeline, phân trang và xếp hạng

Phần này đi vào các quyết định quanh timeline cache: cấu trúc, kích thước, cách phân trang khi dữ liệu liên tục thay đổi, và nơi đặt bước xếp hạng.

### 4.1 Cấu trúc và kích thước

Dùng Redis **sorted set**: member là `post_id`, score là thời gian tạo (hoặc một id sắp theo thời gian, xem bài [Sinh ID](system-design-id-generation)). Giữ tối đa N = 800 mục mỗi người. Ước lượng bộ nhớ: 60 triệu người hoạt động × 800 mục × khoảng 30 byte/mục (id 8 byte cộng chi phí cấu trúc) ≈ **1,4 TB** (số liệu minh hoạ), chia trên một cụm Redis vài chục node, nhân bản thêm một bản. Lớn nhưng khả thi, và quan trọng là **dựng lại được**: timeline là dữ liệu dẫn xuất, nguồn sự thật nằm ở `posts` và `follows`.

Người dùng cuộn quá 800 mục (hiếm) thì chuyển sang fan-out on read cho phần cũ hơn.

### 4.2 Phân trang ổn định

Phân trang kiểu offset (`ZREVRANGE 20 39`) hỏng ngay khi có bài mới chèn vào đầu trong lúc người dùng đang cuộn: trang 2 lặp lại bài đã thấy. Dùng **cursor** là cặp `(score, post_id)` của mục cuối trang trước, đọc tiếp những mục có score nhỏ hơn (`ZRANGE ... BYSCORE REV` với cận trên loại trừ). Bài mới chèn vào đầu không ảnh hưởng các trang phía sau; nút "Có bài mới" ở đầu feed tải chúng riêng. Cursor nên mã hoá thành chuỗi mờ, như đã bàn trong bài [Thiết kế API](system-design-api-design).

### 4.3 Xếp hạng

Feed thuần thời gian dễ hiểu nhưng ít hấp dẫn; feed xếp hạng là ba bước:

1. **Candidate generation**: gom vài trăm tới vài nghìn bài ứng viên: từ timeline push, bài kéo của tài khoản nổi tiếng, có thể thêm bài gợi ý ngoài mạng lưới follow.
2. **Scoring**: tính điểm cho từng ứng viên dựa trên đặc trưng như độ mới, mức tương tác của người xem với tác giả, số like và bình luận, loại nội dung. Có thể là công thức tay hoặc mô hình học máy.
3. **Re-ranking và lọc**: đa dạng hoá (không để 5 bài liên tiếp của cùng một cửa hàng), loại bài đã xem (một Bloom filter theo người dùng, xem bài [Cấu trúc dữ liệu xác suất](system-design-probabilistic-structures)), áp dụng chặn và quyền riêng tư.

Xếp hạng làm phân trang khó hơn: điểm thay đổi theo thời gian nên cursor theo điểm không ổn định. Cách thường dùng là xếp hạng **một lô** (ví dụ 200 bài) khi người dùng mở feed, lưu kết quả đã xếp tạm thời theo phiên, và phân trang trên lô đó.

### 4.4 Bộ đếm like và bình luận

Mỗi thẻ bài hiển thị số like. Một bài của tài khoản nổi tiếng nhận hàng nghìn like mỗi giây; `UPDATE posts SET likes = likes + 1` trên một dòng là điểm nghẽn khoá. Hai kỹ thuật: **chia nhỏ bộ đếm** (*sharded counter*, 16 bộ đếm con, cộng lại khi đọc) và **gộp ghi** (cộng dồn trong bộ nhớ vài giây rồi ghi một lần). Số like hiển thị chấp nhận trễ vài giây; danh sách "ai đã like" là dữ liệu riêng, lưu đầy đủ.

## 5. Những trường hợp làm feed sai

Phần này xử lý các thao tác "ngược chiều" mà thiết kế fan-out dễ bỏ quên, vì chúng có hậu quả về quyền riêng tư chứ không chỉ hiệu năng.

- **Xoá bài**: không cần đi xoá id khỏi 200 hay 50 triệu timeline. Đánh dấu bài đã xoá trong `posts`; bước hydrate bỏ qua bài đã xoá. Timeline có thể bị thiếu vài bài trong trang (trả 18 thay vì 20), nên đọc dư một chút để bù.
- **Chặn và quyền riêng tư**: tương tự, **lọc lúc đọc** dựa trên trạng thái hiện tại (danh sách chặn của người xem, visibility của bài). Không bao giờ tin rằng timeline đã dựng sẵn phản ánh đúng quyền hiện tại; quyền có thể đổi sau khi bài đã được fan-out.
- **Unfollow**: lọc lúc đọc theo danh sách follow hiện tại, hoặc chạy một job dọn nền xoá bài của tác giả đó khỏi timeline. Lọc lúc đọc đảm bảo đúng ngay; dọn nền giữ timeline gọn.
- **Follow mới**: người dùng follow một tài khoản và muốn thấy bài của họ ngay. Chèn vài bài gần nhất của tác giả vào timeline lúc follow (một fan-out nhỏ theo chiều ngược).
- **Tác giả vượt ngưỡng celebrity**: khi một tài khoản tăng từ 90.000 lên 110.000 follower, bài mới chuyển sang chế độ kéo; bài cũ đã push vẫn nằm trong timeline. Đường đọc phải loại trùng khi trộn hai nguồn.

Nguyên tắc chung: **timeline cache là gợi ý về "bài nào có thể liên quan", còn "bài nào được phép hiển thị" luôn quyết định lúc đọc từ nguồn sự thật**.

## 6. Code minh hoạ

Phần này cho hai đoạn: worker fan-out theo lô và đường đọc feed trộn hai nguồn.

Worker dưới đây nhận sự kiện bài mới, bỏ qua tác giả trên ngưỡng, và chèn vào timeline của follower hoạt động theo lô bằng pipeline. Để ý `ZREMRANGEBYRANK` giữ kích thước timeline có trần.

```java
@Component
class FanoutWorker {
    private static final long CELEBRITY_THRESHOLD = 100_000;
    private static final int TIMELINE_SIZE = 800, BATCH = 5_000;
    private final StringRedisTemplate redis;
    private final FollowGraph graph;

    // ... constructor

    @KafkaListener(topics = "post-created", concurrency = "16")
    void onPostCreated(PostCreated evt) {
        if (graph.followerCount(evt.authorId()) >= CELEBRITY_THRESHOLD) return;   // kéo lúc đọc
        double score = evt.createdAt().toEpochMilli();
        String member = evt.postId();
        for (List<String> batch : graph.activeFollowers(evt.authorId(), BATCH)) {  // chỉ người hoạt động 30 ngày
            redis.executePipelined((RedisCallback<Object>) conn -> {
                for (String followerId : batch) {
                    byte[] key = ("timeline:" + followerId).getBytes(StandardCharsets.UTF_8);
                    conn.zSetCommands().zAdd(key, score, member.getBytes(StandardCharsets.UTF_8));
                    conn.zSetCommands().zRemRange(key, 0, -(TIMELINE_SIZE + 1));   // giữ 800 mục mới nhất
                }
                return null;
            });
        }
    }
}
```

`ZADD` idempotent theo member: sự kiện bị giao lại thì chèn lại cùng id với cùng score, không tạo trùng. Đây là lý do nên lưu id bài chứ không phải bản sao nội dung.

Đường đọc trộn timeline đã push với bài gần đây của tài khoản nổi tiếng, rồi lọc theo trạng thái hiện tại:

```java
List<FeedItem> homeFeed(String userId, FeedCursor cursor, int size) {
    List<ScoredPost> pushed = timelineCache.readBefore(userId, cursor, size * 2);       // đọc dư để bù bài bị lọc
    List<ScoredPost> pulled = graph.celebritiesFollowedBy(userId).stream()
            .flatMap(c -> recentPostsCache.readBefore(c, cursor, size).stream())       // cache nhân bản, đọc nóng
            .toList();

    Set<String> blocked = privacy.blockedBy(userId);
    return Stream.concat(pushed.stream(), pulled.stream())
            .distinct()                                                               // bài có thể nằm ở cả hai nguồn
            .sorted(Comparator.comparing(ScoredPost::score).reversed())
            .map(postStore::hydrate)                                                  // batch get trong thực tế
            .filter(p -> !p.deleted() && !blocked.contains(p.authorId()) && privacy.canView(userId, p))
            .limit(size)
            .map(FeedItem::from)
            .toList();
}
```

Trong code thật, `hydrate` là một lượt **batch get** cho cả danh sách thay vì từng bài, và bước xếp hạng ở mục 4.3 chen vào giữa `distinct` và `limit`.

## 7. Bẫy và sự cố

### 7.1 Tài khoản nổi tiếng làm nghẽn fan-out

- **Triệu chứng:** bài của người dùng thường tới feed follower chậm hàng phút vào đúng lúc một nghệ sĩ đăng bài.
- **Nguyên nhân:** tài khoản vừa vượt ngưỡng nhưng số follower trong cache chưa cập nhật; hoặc ngưỡng đặt quá cao; fan-out của một bài 5 triệu follower chiếm hết worker.
- **Cách phát hiện:** metric độ trễ fan-out (từ lúc đăng tới lúc chèn xong) theo phân vị, lag của topic fan-out.
- **Cách sửa:** mô hình lai; tách hàng đợi fan-out theo kích thước tác giả để bài của tài khoản lớn không chặn bài của tài khoản nhỏ; chia bài lớn thành nhiều lô song song.

### 7.2 Redis timeline mất dữ liệu

- **Triệu chứng:** sau khi một node Redis chết, một phần người dùng thấy feed trống hoặc rất cũ.
- **Nguyên nhân:** timeline chỉ có trong cache, không có đường dựng lại; hoặc dựng lại đồng loạt cho hàng triệu người gây quá tải database.
- **Cách sửa:** đường dựng lại bằng fan-out on read khi timeline thiếu, có giới hạn đồng thời; trả trước một feed "tạm" (bài phổ biến) trong lúc dựng.

### 7.3 Bài đã chặn vẫn hiện

- **Triệu chứng:** người dùng chặn ai đó nhưng vẫn thấy bài của họ.
- **Nguyên nhân:** chỉ lọc lúc fan-out, không lọc lúc đọc.
- **Cách sửa:** lọc quyền và chặn ở đường đọc theo trạng thái hiện tại, luôn luôn.

## 8. Vận hành production

| Chỉ số | Ý nghĩa |
|---|---|
| Độ trễ fan-out p50/p99, tách theo kích thước tác giả | Bài tới follower nhanh tới đâu |
| Lag topic fan-out | Worker có theo kịp tốc độ đăng bài |
| Latency mở feed p99, tách bước (đọc timeline, pull, xếp hạng, hydrate) | Biết bước nào chậm |
| Tỉ lệ timeline miss (phải dựng lại) | Cache có đủ lớn, có đang bị xoá quá nhiều |
| Bộ nhớ Redis và số mục trung bình mỗi timeline | Lập kế hoạch dung lượng |
| Tỉ lệ bài bị lọc ở bước đọc | Tăng đột biến có thể là lỗi quyền hoặc xoá hàng loạt |

Khi cần giảm tải khẩn cấp (sự kiện lớn, lưu lượng gấp nhiều lần), có thể **hạ cấp có kiểm soát**: tạm tắt xếp hạng (dùng thứ tự thời gian), giảm số nguồn kéo, tăng ngưỡng celebrity tạm thời để giảm fan-out.

## 9. Góc phỏng vấn

:::interview "Thiết kế news feed cho một mạng xã hội 100 triệu người dùng hoạt động mỗi ngày"
**Trả lời tốt:** Chốt yêu cầu (feed có xếp hạng hay thuần thời gian, độ trễ chấp nhận được). Ước lượng tỉ lệ đọc/ghi và số lượt chèn nếu push (2 tỉ/ngày). Trình bày push và pull với chi phí của từng cách, chỉ ra celebrity là điểm gãy của push, đề xuất mô hình lai với ngưỡng và bỏ qua người không hoạt động. Timeline là sorted set id bài, giới hạn 800 mục, dựng lại được; phân trang bằng cursor. Xoá, chặn, quyền riêng tư lọc lúc đọc. Nhắc xếp hạng ba bước và bộ đếm like chia nhỏ.

**Bị trừ điểm:** một câu JOIN cho mọi lượt mở feed; push cho mọi tác giả không nhắc celebrity; lưu nội dung bài trong timeline; chỉ lọc chặn lúc fan-out; phân trang offset trên feed thay đổi liên tục.
:::

## Key takeaways

- Feed là đánh đổi giữa làm việc lúc ghi (push) và lúc đọc (pull); tỉ lệ đọc/ghi và phân bố follower quyết định lựa chọn.
- Push gãy với tài khoản nhiều follower; mô hình lai push cho tác giả thường, pull cho celebrity là cách làm phổ biến.
- Timeline chỉ chứa id, có trần kích thước, là dữ liệu dẫn xuất dựng lại được; bỏ fan-out cho người không hoạt động.
- Quyền riêng tư, chặn, xoá bài luôn lọc lúc đọc theo trạng thái hiện tại; timeline chỉ là gợi ý ứng viên.
- Phân trang bằng cursor; xếp hạng theo lô mỗi phiên; bộ đếm like chia nhỏ hoặc gộp ghi để tránh dòng nóng.
