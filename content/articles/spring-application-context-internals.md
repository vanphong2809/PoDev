---
id: art-spring-application-context-internals
slug: spring-application-context-internals
title: "Bên trong ApplicationContext: BeanDefinition, post-processor, refresh() và phụ thuộc vòng"
summary: "Container Spring khởi động ra sao: BeanDefinition, các bước của refresh(), BeanFactoryPostProcessor và BeanPostProcessor, chỗ proxy được tạo, cache ba tầng cho phụ thuộc vòng và cách chẩn đoán lỗi khởi động."
topic: spring
subtopic: "IoC/DI"
level: advanced
readTimeMin: 28
tags: [application-context, bean-definition, bean-post-processor, bean-factory-post-processor, circular-dependency, spring-internals]
updatedAt: 2026-11-27
relatedQuestions: [q-spring-41, q-spring-42]
relatedArticles: [spring-ioc-di, spring-bean-scope-lifecycle, spring-aop-proxy, spring-boot-autoconfiguration, spring-batch, spring-boot-3-migration]
---

Bốn lỗi sau trông như không liên quan gì tới nhau:

- `@Transactional` không chạy trên một bean;
- `@Value` trả về nguyên chuỗi `${...}`;
- log khởi động báo "Bean is not eligible for getting processed by all BeanPostProcessors";
- ứng dụng không khởi động vì "The dependencies of some of the beans form a cycle".

Thực ra cả bốn có chung một gốc: **thứ tự** mà container Spring làm việc khi khởi động. Bài này mở "hộp đen" `ApplicationContext`, để bạn đọc hiểu được những lỗi đó, và tự viết phần mở rộng cho container một cách an toàn.

## 1. Tổng quan: bên trong ApplicationContext là gì và tại sao cần biết

Mục này trả lời hai câu hỏi: container làm những gì trong khoảng từ lúc gọi `SpringApplication.run()` tới lúc ứng dụng nhận request, và vì sao một Senior cần hiểu điều đó.

### 1.1 Vấn đề cần giải quyết

Đội nền tảng của **ShopNow** xây thư viện dùng chung cho 30 service. Thư viện có hai tính năng:

- **Annotation `@AuditedAction`**, đặt trên method service để ghi audit log "ai làm gì, lúc nào".
- **Tự đăng ký bean `PaymentGateway`**, mỗi bean cho một cổng thanh toán khai báo trong cấu hình (`shopnow.payment.gateways.vnpay`, `.momo`...). Số cổng khác nhau tuỳ service.

Phiên bản đầu của thư viện gặp lỗi liên tiếp:

- `@AuditedAction` không chạy trên một số bean.
- Ở một service, sau khi thêm thư viện, `@Transactional` của `OrderRepositoryAdapter` cũng ngừng hoạt động.
- Một service khác không khởi động được, với lỗi phụ thuộc vòng, sau khi nâng Spring Boot từ 2.5 lên 2.6.

Đội mất nhiều ngày đọc mã nguồn Spring mới hiểu ra nguyên nhân chung: họ đã tạo bean sai thời điểm.

### 1.2 ApplicationContext là gì

**`ApplicationContext`** là container của Spring. Nó làm các việc sau:

- đọc cấu hình;
- ghi nhận "công thức" tạo từng bean;
- tạo bean theo đúng thứ tự phụ thuộc, và tiêm phụ thuộc;
- bọc proxy khi cần (transaction, AOP);
- phát sự kiện, và quản lý vòng đời bean cho tới khi ứng dụng tắt.

Phần lớn công việc này diễn ra trong một method duy nhất: **`refresh()`**.

**Một hình ảnh để dễ nhớ:** hãy nghĩ tới một nhà máy lắp ráp ô tô, làm việc theo ba giai đoạn.

1. **Thu thập bản vẽ.** Phòng kỹ thuật thu thập mọi **bản vẽ** (BeanDefinition), và có thể sửa bản vẽ trước khi sản xuất (BeanFactoryPostProcessor).
2. **Dựng trạm kiểm định.** Dây chuyền dựng các **trạm kiểm định** (BeanPostProcessor).
3. **Lắp xe.** Từng chiếc xe (bean) được lắp, rồi đi qua mọi trạm kiểm định. Mỗi trạm có thể gắn thêm phụ kiện, hoặc thay hẳn chiếc xe bằng một bản bọc ngoài (proxy).

Phép so sánh đúng ở điểm then chốt nhất: trạm kiểm định không thể kiểm tra những chiếc xe đã được lắp **trước khi** trạm được dựng.

```text
  Nguồn cấu hình            ApplicationContext
  @Configuration  ──┐   ┌──────────────────────────────────────┐
  @ComponentScan  ──┼──>│ 1. BeanDefinition (bản vẽ)            │
  AutoConfiguration ┘   │ 2. BeanFactoryPostProcessor sửa bản vẽ│
                        │ 3. BeanPostProcessor (trạm kiểm định) │
                        │ 4. Tạo singleton, qua mọi trạm        │──> bean / proxy
                        │ 5. Khởi động web server, sự kiện      │
                        └──────────────────────────────────────┘
```

### 1.3 Dùng để làm gì

Hiểu container giúp bạn:

- **Chẩn đoán lỗi khởi động:** thiếu bean, trùng bean, phụ thuộc vòng, khởi động chậm.
- **Giải thích vì sao annotation không có tác dụng:** proxy không được tạo, hoặc bean bị tạo quá sớm.
- **Viết phần mở rộng cho container:** đăng ký bean động theo cấu hình, xử lý annotation riêng, bọc bean bằng proxy.
- **Đọc hiểu auto-configuration và các thư viện:** Spring Boot, Spring Data, Spring Security đều được xây trên chính các điểm mở rộng này.

### 1.4 Vì sao dùng điểm mở rộng của container (và khi nào không)

| Cách mở rộng | Làm được gì | Rủi ro | Hợp khi |
|---|---|---|---|
| `@Bean`, `@Conditional` | Khai báo bean cố định, bật theo điều kiện | Thấp | Đa số nhu cầu |
| Aspect (`@Aspect`) | Chen logic quanh method | Trung bình (self-invocation) | Cross-cutting concern theo annotation |
| `BeanPostProcessor` | Xử lý, bọc mọi bean sau khi tạo | Cao: sai thời điểm làm hỏng proxy của bean khác | Thư viện cần xử lý annotation riêng |
| `BeanDefinitionRegistryPostProcessor` | Thêm, sửa bản vẽ trước khi tạo bean | Cao: dễ tạo bean sớm | Số bean phụ thuộc cấu hình lúc chạy |

**Khi nào không nên tự viết post-processor:**

- **Logic chỉ áp dụng cho vài bean:** dùng `@Bean` hoặc một decorator viết tường minh.
- **Nhu cầu chỉ là "chạy code lúc khởi động":** dùng `ApplicationRunner`, hoặc lắng nghe `ApplicationReadyEvent`. Không cần can thiệp vào quá trình tạo bean.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [IoC và Dependency Injection](spring-ioc-di), [Bean scope và vòng đời bean](spring-bean-scope-lifecycle), [Spring AOP và proxy](spring-aop-proxy). Nên biết [auto-configuration](spring-boot-autoconfiguration) ở mức khái niệm.

- **Mục 2**: thuật ngữ: BeanDefinition, BeanFactory, các loại post-processor, early reference.
- **Mục 3**: các bước của `refresh()`, vòng đời tạo một bean, chỗ proxy được tạo, cache ba tầng cho phụ thuộc vòng.
- **Mục 4**: viết `BeanPostProcessor` cho `@AuditedAction`, đăng ký bean động cho cổng thanh toán, xử lý phụ thuộc vòng.
- **Mục 5–7**: các bẫy, trade-off, chẩn đoán khởi động trên production.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được thứ tự container làm việc và tự viết phần mở rộng không làm hỏng các bean khác.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới gom các thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **BeanDefinition** | Bản mô tả một bean: class, scope, phụ thuộc, factory method, lazy hay không | Định nghĩa của `orderService` |
| **BeanDefinitionRegistry** | Nơi lưu các BeanDefinition theo tên | `DefaultListableBeanFactory` |
| **BeanFactory** | Phần lõi tạo và giữ bean; `ApplicationContext` bọc nó và thêm sự kiện, i18n, môi trường | `getBean("orderService")` |
| **BeanFactoryPostProcessor** (BFPP) | Chạy **sau khi** có BeanDefinition, **trước khi** tạo bean thường; sửa bản vẽ | `PropertySourcesPlaceholderConfigurer` thay `${...}` |
| **BeanDefinitionRegistryPostProcessor** | Loại BFPP được **thêm** BeanDefinition mới | `ConfigurationClassPostProcessor` xử lý `@Configuration` |
| **BeanPostProcessor** (BPP) | Chạy với **từng bean** sau khi tạo; có thể trả về object khác (proxy) | Tạo proxy cho `@Transactional` |
| **Aware interface** | Callback để bean nhận đối tượng của container | `ApplicationContextAware`, `BeanNameAware` |
| **Early reference** | Tham chiếu tới bean đang tạo dở, dùng để giải phụ thuộc vòng | `getEarlyBeanReference` |
| **Cache ba tầng** | Ba map lưu singleton hoàn chỉnh, singleton sớm, và factory sinh tham chiếu sớm | `singletonObjects`, `earlySingletonObjects`, `singletonFactories` |
| **`proxyBeanMethods`** | Thuộc tính của `@Configuration`: có bọc class cấu hình bằng CGLIB để `@Bean` gọi nhau trả cùng instance | `@Configuration(proxyBeanMethods = false)` |

**Mô hình tư duy:** container làm việc theo hai pha tách bạch.

1. **Pha bản vẽ:** thu thập và chỉnh sửa BeanDefinition. Lúc này chưa có bean nghiệp vụ nào tồn tại.
2. **Pha sản xuất:** tạo bean theo bản vẽ; mỗi bean đi qua dây chuyền BeanPostProcessor.

Gần như mọi lỗi khó hiểu đều có cùng một dạng: một thứ đáng lẽ thuộc pha sau lại bị kéo lên làm ở pha trước.

## 3. Cơ chế hoạt động

Mục này đi theo trình tự khởi động: các bước của `refresh()`, vòng đời tạo một bean, chỗ proxy được gắn vào, và cách container giải phụ thuộc vòng.

### 3.1 Các bước của `refresh()`

`SpringApplication.run()` làm ba việc trước: chuẩn bị môi trường (đọc `application.yml`, biến môi trường, profile), tạo đúng loại `ApplicationContext` (servlet hay reactive), rồi gọi `refresh()`.

Các bước chính của `AbstractApplicationContext.refresh()`:

1. **`prepareRefresh()`:** đặt trạng thái, kiểm tra các thuộc tính bắt buộc.
2. **`obtainFreshBeanFactory()`:** lấy `DefaultListableBeanFactory`. Lúc này mới chỉ có vài BeanDefinition được đăng ký sẵn: class chính của ứng dụng và các processor hạ tầng.
3. **`prepareBeanFactory()`:** đăng ký các bean của chính container, như `Environment`, và các BPP xử lý Aware interface.
4. **`invokeBeanFactoryPostProcessors()`:** bước quan trọng nhất của pha bản vẽ.
   - `ConfigurationClassPostProcessor` đọc class `@SpringBootApplication`, chạy `@ComponentScan`, xử lý `@Import`, nạp các auto-configuration, và đăng ký **toàn bộ** BeanDefinition.
   - Sau đó các BFPP khác chạy, ví dụ BFPP thay placeholder `${...}` bằng giá trị thật.
5. **`registerBeanPostProcessors()`:** tạo **instance** của mọi BPP, rồi xếp thứ tự: `PriorityOrdered` trước, rồi `Ordered`, rồi phần còn lại.
6. **`initMessageSource()`, `initApplicationEventMulticaster()`:** dựng hạ tầng i18n và sự kiện.
7. **`onRefresh()`:** Spring Boot tạo web server nhúng (Tomcat) ở bước này, nhưng chưa nhận request.
8. **`registerListeners()`:** gắn các listener.
9. **`finishBeanFactoryInitialization()`:** tạo mọi singleton không lazy; mỗi bean đi qua vòng đời ở mục 3.2. Đây thường là bước tốn thời gian nhất.
10. **`finishRefresh()`:** gọi `start()` của các bean `SmartLifecycle` (Spring Boot bắt đầu nhận request ở đây), rồi phát `ContextRefreshedEvent`. Sau đó Boot chạy các `ApplicationRunner`/`CommandLineRunner` và phát `ApplicationReadyEvent`.

**Hệ quả thực tế:** BeanDefinition của bạn có ở bước 4, BPP có ở bước 5, bean nghiệp vụ có ở bước 9.

Bean nào bị tạo **trước bước 5** sẽ không được các BPP xử lý. Nghĩa là nó không có proxy transaction, không có `@Async`, không có `@AuditedAction`.

### 3.2 Vòng đời tạo một bean

Khi container cần bean `orderService`, `AbstractAutowireCapableBeanFactory.doCreateBean()` thực hiện:

```text
 1. Khởi tạo instance (constructor, có thể tiêm phụ thuộc qua constructor)
 2. [singleton] đăng ký factory sinh early reference vào cache tầng 3
 3. populateBean: tiêm field/setter (@Autowired, @Value)
 4. initializeBean:
    4a. Aware callback: BeanNameAware, BeanFactoryAware...
    4b. BPP.postProcessBeforeInitialization  (ví dụ: @PostConstruct chạy ở đây)
    4c. InitializingBean.afterPropertiesSet(), init-method
    4d. BPP.postProcessAfterInitialization   (proxy AOP được tạo ở đây)
 5. Đưa object CUỐI CÙNG (có thể là proxy) vào cache tầng 1
```

Hai chi tiết quan trọng từ sơ đồ:

- **`@PostConstruct` chạy ở bước 4b, trước khi proxy được tạo ở 4d.** Vì vậy gọi method `@Transactional` của chính bean bên trong `@PostConstruct` sẽ không có transaction (xem [bean scope và vòng đời](spring-bean-scope-lifecycle)).
- **Thứ được tiêm vào bean khác là kết quả của bước 4d.** Nếu một BPP trả về proxy, mọi nơi đều nhận proxy, không nhận object gốc.

### 3.3 Proxy được tạo ở đâu

Các tính năng `@Transactional`, `@Async`, `@Cacheable`, `@Validated` và aspect tự viết đều được thực hiện bởi BPP.

Với AOP, BPP đó là một lớp con của `AbstractAutoProxyCreator`; Spring Boot đăng ký `AnnotationAwareAspectJAutoProxyCreator`. Trong `postProcessAfterInitialization`, nó hỏi mọi advisor: "bean này có method nào cần chặn không?". Nếu có, nó bọc bean bằng JDK dynamic proxy hoặc CGLIB.

Sơ đồ dưới cho thấy một bean đi qua chuỗi BPP:

```text
 OrderService (object gốc)
   -> AsyncAnnotationBeanPostProcessor     : không có @Async, trả nguyên
   -> AnnotationAwareAspectJAutoProxyCreator: có @Transactional -> trả PROXY
   -> AuditedActionPostProcessor (của bạn) : nhận PROXY, không phải object gốc
```

Hệ quả: BPP do bạn viết có thể nhận vào một **proxy**, không phải object gốc.

Nếu đọc annotation bằng `bean.getClass().getMethods()` trên một proxy JDK, bạn sẽ không thấy annotation của class gốc. Phải dùng `AopUtils.getTargetClass(bean)` hoặc `AopProxyUtils.ultimateTargetClass(bean)` để lấy class thật.

### 3.4 Vì sao bean bị tạo quá sớm

Ở bước 5, để có instance của một BPP, container phải tạo nó, và tạo luôn **mọi phụ thuộc** của nó.

Giả sử `AuditedActionPostProcessor` tiêm `AuditRepository`. Khi đó `AuditRepository` cùng toàn bộ cây phụ thuộc của nó (DataSource, EntityManagerFactory...) bị tạo ngay ở bước 5. Lúc ấy phần lớn BPP khác **chưa được đăng ký**, nên những bean này vĩnh viễn thiếu proxy.

Spring có báo điều này, nhưng chỉ bằng một dòng log mức INFO:

```text
Bean 'auditRepository' of type [...] is not eligible for getting processed by all
BeanPostProcessors (for example: not eligible for auto-proxying)
```

Với BFPP, tình huống còn nặng hơn. BFPP chạy ở bước 4, khi cả placeholder `${...}` có thể chưa được thay.

Đó là lý do method `@Bean` trả về một BFPP phải là `static`. Với method `static`, container gọi được nó mà không cần tạo instance của class `@Configuration` chứa nó, nên cũng không kéo theo các `@Value` của class đó.

### 3.5 Cache ba tầng và phụ thuộc vòng

**Phụ thuộc vòng** (circular dependency) xảy ra khi A cần B, và B lại cần A.

Với bean singleton dùng **field hoặc setter injection**, container có thể giải được vòng này nhờ cache ba tầng của `DefaultSingletonBeanRegistry`:

| Tầng | Map | Chứa gì |
|---|---|---|
| 1 | `singletonObjects` | Bean đã hoàn chỉnh (sau bước 4d) |
| 2 | `earlySingletonObjects` | Tham chiếu sớm đã sinh ra cho bean đang tạo dở |
| 3 | `singletonFactories` | Factory có thể sinh tham chiếu sớm, gọi qua `getEarlyBeanReference` |

```flow
title: Giải vòng A -> B -> A với field injection
actors: Container, BeanA, BeanB
Container -> BeanA: new A() | Bước 1, chưa tiêm field
Container -> Container: tầng 3 += factory sinh early reference của A
Container -> BeanA: populateBean: cần B
Container -> BeanB: new B(), populateBean: cần A
Container -> Container: tìm A: tầng 1 không có, gọi factory ở tầng 3 | Có thể trả proxy sớm nếu A cần AOP
Container --> BeanB: tiêm early reference của A, đưa vào tầng 2
Container -> BeanB: initializeBean, B hoàn chỉnh -> tầng 1
Container --> BeanA: tiêm B, initializeBean, A hoàn chỉnh -> tầng 1
```

**Vì sao cần tầng 3**, thay vì đưa thẳng object thô vào cache?

Nếu A cần proxy (ví dụ có `@Transactional`), thì B phải nhận **proxy** của A, không phải object thô. Factory ở tầng 3 gọi `getEarlyBeanReference` của các BPP có khả năng tạo proxy sớm, để B nhận đúng proxy.

Nhưng nếu có một BPP khác bọc A thêm một lần nữa ở bước 4d (và BPP đó không hỗ trợ tham chiếu sớm), thì A cuối cùng sẽ khác với thứ B đã nhận. Khi đó Spring báo lỗi `BeanCurrentlyInCreationException`, kèm thông báo "has been injected into other beans in its raw version".

**Hai giới hạn của cơ chế này:**

- **Constructor injection không giải được vòng.** Để gọi `new A(b)`, cần B đã hoàn chỉnh; mà B lại cần A. Lúc đó chưa có instance nào để làm tham chiếu sớm.
- **Prototype không giải được vòng**, vì không có cache cho bean prototype.

Từ **Spring Boot 2.6**, phụ thuộc vòng bị **cấm mặc định** (`spring.main.allow-circular-references=false`), kể cả khi container giải được. Lý do: vòng phụ thuộc thường là dấu hiệu thiết kế sai. Đây chính là lỗi đội ShopNow gặp khi nâng cấp.

## 4. Sử dụng trong thực tế

Mục này cài đặt hai tính năng của thư viện ShopNow cho đúng, xử lý một phụ thuộc vòng, rồi chỉ cách xem container đã làm gì lúc khởi động.

### 4.1 `BeanPostProcessor` cho `@AuditedAction`, phiên bản sai

Đoạn code dưới đây là phiên bản đầu tiên của đội. Để ý field `AuditRepository` được tiêm qua constructor của BPP.

```java
// SAI: kéo AuditRepository và cả cây JPA lên tạo ở bước registerBeanPostProcessors
@Component
public class AuditedActionPostProcessor implements BeanPostProcessor {
    private final AuditRepository auditRepository;

    public AuditedActionPostProcessor(AuditRepository auditRepository) {
        this.auditRepository = auditRepository;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String name) {
        if (hasAuditedMethod(bean.getClass())) {           // sai thêm: proxy JDK che annotation
            return wrapWithAuditProxy(bean, auditRepository);
        }
        return bean;
    }
}
```

Đoạn code có hai lỗi:

1. **Tạo bean quá sớm.** `AuditRepository`, `EntityManagerFactory`, `DataSource`, và mọi bean chúng phụ thuộc, bị tạo trước khi BPP của transaction được đăng ký. Ở service có `OrderRepositoryAdapter` nằm trong cây phụ thuộc đó, `@Transactional` mất tác dụng. Đây đúng là lỗi thứ hai ở mục 1.1.
2. **Đọc annotation trên proxy.** `bean.getClass()` có thể là một proxy JDK, nên không thấy annotation của class gốc (mục 3.3).

### 4.2 `BeanPostProcessor` cho `@AuditedAction`, phiên bản đúng

Phiên bản dưới đây sửa ba điểm:

- lấy phụ thuộc một cách **lười** qua `ObjectProvider`;
- khai báo BPP bằng method `@Bean static`;
- đọc annotation trên class gốc, không phải trên proxy.

```java
public class AuditedActionPostProcessor implements BeanPostProcessor {
    private final ObjectProvider<AuditWriter> auditWriter;   // chưa tạo AuditWriter lúc này

    public AuditedActionPostProcessor(ObjectProvider<AuditWriter> auditWriter) {
        this.auditWriter = auditWriter;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        Class<?> target = AopUtils.getTargetClass(bean);     // class gốc, kể cả khi bean là proxy
        boolean audited = Arrays.stream(target.getMethods())
                .anyMatch(m -> AnnotatedElementUtils.hasAnnotation(m, AuditedAction.class));
        if (!audited) return bean;

        ProxyFactory pf = new ProxyFactory(bean);
        pf.addAdvice((MethodInterceptor) inv -> {
            Object result = inv.proceed();
            Method m = AopUtils.getMostSpecificMethod(inv.getMethod(), target);
            AuditedAction a = AnnotatedElementUtils.findMergedAnnotation(m, AuditedAction.class);
            if (a != null) auditWriter.getObject().write(a.value(), beanName);  // lấy lúc chạy
            return result;
        });
        return pf.getProxy();
    }
}

@AutoConfiguration
class AuditAutoConfiguration {
    @Bean
    static AuditedActionPostProcessor auditedActionPostProcessor(ObjectProvider<AuditWriter> w) {
        return new AuditedActionPostProcessor(w);
    }
}
```

Vì sao cách này đúng:

- **`ObjectProvider` chỉ là một "lời hứa".** `AuditWriter` chỉ được tạo lần đầu khi một method có `@AuditedAction` thật sự chạy. Lúc đó mọi BPP đều đã sẵn sàng.
- **Method `static`** giúp container tạo BPP mà không phải tạo instance của `AuditAutoConfiguration`.

Trong thực tế, còn một cách gọn hơn: khai báo một `Advisor` (gồm pointcut theo annotation và advice) dưới dạng bean, rồi để `AnnotationAwareAspectJAutoProxyCreator` có sẵn lo phần tạo proxy. Cách này tránh việc bọc proxy hai lần. Ví dụ trên được viết tường minh để bạn thấy rõ cơ chế.

### 4.3 Đăng ký bean động theo cấu hình

Mỗi service khai báo số cổng thanh toán khác nhau, nên không thể viết sẵn từng `@Bean`. Đoạn code dưới đây dùng `BeanDefinitionRegistryPostProcessor` để thêm một BeanDefinition cho mỗi cổng.

Để ý cách đọc cấu hình bằng `Binder` thay vì `@Value`. Ở pha bản vẽ, `@Value` chưa hoạt động (mục 3.4).

```java
public class PaymentGatewayRegistrar implements BeanDefinitionRegistryPostProcessor,
                                                 EnvironmentAware {
    private Environment environment;

    @Override
    public void setEnvironment(Environment environment) { this.environment = environment; }

    @Override
    public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
        Map<String, GatewayProps> gateways = Binder.get(environment)
                .bind("shopnow.payment.gateways", Bindable.mapOf(String.class, GatewayProps.class))
                .orElse(Map.of());
        gateways.forEach((name, props) -> {
            var def = BeanDefinitionBuilder
                    .genericBeanDefinition(PaymentGateway.class, () -> new PaymentGateway(name, props))
                    .getBeanDefinition();
            registry.registerBeanDefinition(name + "PaymentGateway", def);
        });
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory bf) { }
}
```

Kết quả: với cấu hình có `vnpay` và `momo`, container có thêm hai bean `vnpayPaymentGateway` và `momoPaymentGateway`. Nơi nào tiêm `List<PaymentGateway>` hoặc `Map<String, PaymentGateway>` sẽ nhận đủ cả hai.

Ba lưu ý:

- Registrar chỉ thao tác trên **bản vẽ**, không tạo bean nào, nên không gây hiệu ứng "tạo quá sớm".
- Đăng ký registrar bằng method `@Bean static` trong auto-configuration, giống mục 4.2.
- Với nhu cầu đơn giản hơn, như chọn một trong vài cài đặt cố định, `@ConditionalOnProperty` là đủ.

### 4.4 Gỡ phụ thuộc vòng sau khi nâng cấp lên Boot 2.6+

Lỗi ở service thanh toán khi nâng cấp:

```text
The dependencies of some of the beans in the application context form a cycle:
┌─────┐
|  orderService defined in file [.../OrderService.class]
↑     ↓
|  paymentService defined in file [.../PaymentService.class]
└─────┘
```

Nguồn gốc vòng: `OrderService` gọi `PaymentService.charge()`, còn `PaymentService` gọi ngược lại `OrderService.markPaid()` khi thanh toán xong.

Có ba cách sửa, theo thứ tự ưu tiên:

1. **Sửa thiết kế.** `PaymentService` phát sự kiện `PaymentCompleted`, còn `OrderService` lắng nghe sự kiện đó. Không còn phụ thuộc ngược.
2. **Tách phần dùng chung** ra một bean thứ ba (ví dụ `OrderStatusUpdater`), mà cả hai cùng phụ thuộc vào.
3. **Phá vòng tạm thời** bằng `@Lazy` ở một điểm tiêm. Container tiêm một proxy lười; bean thật chỉ được lấy ở lần gọi đầu tiên.

Đoạn code dưới đây là cách 1. Đây thường cũng là cách đúng về mặt nghiệp vụ.

```java
@Service
class PaymentService {
    private final PaymentGateway gateway;
    private final ApplicationEventPublisher events;

    PaymentService(PaymentGateway gateway, ApplicationEventPublisher events) {
        this.gateway = gateway; this.events = events;
    }

    @Transactional
    public void charge(String orderId, BigDecimal amount) {
        gateway.charge(orderId, amount);
        events.publishEvent(new PaymentCompleted(orderId));   // không cần biết OrderService
    }
}

@Service
class OrderService {
    @EventListener
    void on(PaymentCompleted e) { markPaid(e.orderId()); }
    // ...
}
```

Đừng bật lại `spring.main.allow-circular-references=true` như một cách sửa lâu dài. Vòng phụ thuộc vẫn còn đó, chỉ bị che đi, và sẽ hỏng ngay khi ai đó chuyển sang constructor injection.

### 4.5 Xem container đã làm gì lúc khởi động

Spring Boot ghi lại từng bước khởi động nếu bạn cung cấp một `BufferingApplicationStartup`. Đoạn code dưới đây bật tính năng này, rồi đọc kết quả qua endpoint `startup` của Actuator.

```java
public static void main(String[] args) {
    SpringApplication app = new SpringApplication(OrderServiceApplication.class);
    app.setApplicationStartup(new BufferingApplicationStartup(4096));   // giữ tối đa 4096 bước
    app.run(args);
}
```

```bash
# management.endpoints.web.exposure.include=startup
curl -s -X POST localhost:8081/actuator/startup \
  | jq '[.timeline.events[] | select(.startupStep.name=="spring.beans.instantiate")
        | {bean: (.startupStep.tags[] | select(.key=="beanName").value), ms: (.duration)}]
        | sort_by(.ms) | reverse | .[:10]'
```

Kết quả là danh sách 10 bean tạo lâu nhất. Danh sách này thường chỉ ra thủ phạm ngay, ví dụ một bean gọi API ngoài trong constructor, hay một cache nạp toàn bộ bảng khi khởi động.

Lưu ý: `duration` có dạng ISO-8601 (như `PT0.512S`). Script trên chỉ minh hoạ cách lọc; bạn có thể cần chuyển đổi giá trị này trước khi sắp xếp.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây hay gặp ở thư viện dùng chung và ở service lớn có nhiều cấu hình.

### 5.1 BPP kéo bean khác lên tạo sớm

- **Triệu chứng:** sau khi thêm thư viện, `@Transactional`, `@Async`, `@Cacheable` ngừng chạy trên một số bean; log INFO có dòng "is not eligible for getting processed by all BeanPostProcessors".
- **Nguyên nhân:** BPP (hoặc một bean mà BPP phụ thuộc) tiêm trực tiếp bean nghiệp vụ. Cả cây phụ thuộc vì thế bị tạo ở bước `registerBeanPostProcessors`.
- **Cách phát hiện:** tìm dòng log "not eligible" lúc khởi động, xem tên bean, rồi lần ngược chuỗi phụ thuộc; trong test, kiểm tra `AopUtils.isAopProxy(bean)`.
- **Cách sửa:** BPP chỉ phụ thuộc qua `ObjectProvider` hoặc lấy bean lười; khai báo BPP bằng `@Bean static`; tách BPP ra một class cấu hình riêng không có phụ thuộc.

:::pitfall Coi dòng log INFO "not eligible" là vô hại
Đây là log mức INFO, nên thường bị bỏ qua. Nhưng ý nghĩa của nó rất nghiêm trọng: bean đó **không bao giờ** được bọc proxy.

Nếu bean đó có `@Transactional`, mọi thao tác ghi của nó đều chạy mà không có transaction.
:::

### 5.2 `@Value` trả về nguyên chuỗi `${...}` hoặc `null`

- **Triệu chứng:** field `@Value("${shopnow.audit.enabled}")` trong class cấu hình có giá trị `null` hoặc chuỗi chưa thay thế.
- **Nguyên nhân:** class `@Configuration` đó khai báo một BFPP bằng method `@Bean` **không static**. Để gọi method này, container phải tạo instance của class cấu hình ngay ở bước 4, trước khi các BPP xử lý `@Value`/`@Autowired` sẵn sàng. Spring có cảnh báo: "@Bean method ... is non-static and returns an object assignable to Spring's BeanFactoryPostProcessor interface".
- **Cách phát hiện:** cảnh báo trên trong log khởi động; giá trị sai chỉ ở class đó.
- **Cách sửa:** đổi method trả về BFPP thành `static`; bên trong BFPP, đọc cấu hình bằng `Environment` hoặc `Binder`.

### 5.3 Phụ thuộc vòng bị che bởi field injection

- **Triệu chứng:** sau khi chuyển sang constructor injection hoặc nâng lên Boot 2.6+, ứng dụng không khởi động vì vòng phụ thuộc mà trước đó "vẫn chạy".
- **Nguyên nhân:** field injection cho phép container giải vòng bằng tham chiếu sớm, nên vòng đã tồn tại từ lâu mà không ai biết.
- **Cách phát hiện:** thông báo lỗi khởi động vẽ sẵn vòng phụ thuộc; các công cụ kiểm tra kiến trúc (ArchUnit, Spring Modulith) phát hiện được phụ thuộc vòng giữa các package.
- **Cách sửa:** sửa thiết kế bằng sự kiện hoặc tách bean như mục 4.4; `@Lazy` chỉ là giải pháp tạm.

### 5.4 Gọi method `@Bean` trong `@Configuration(proxyBeanMethods = false)`

- **Triệu chứng:** có hai instance của cùng một bean (ví dụ hai pool kết nối), hoặc bean "singleton" không giống nhau giữa các nơi dùng.
- **Nguyên nhân:** với `proxyBeanMethods = false` (mặc định trong auto-configuration của Boot, và khi dùng `@Component`), class cấu hình không được bọc CGLIB. Gọi trực tiếp `dataSource()` từ một method `@Bean` khác chỉ là một lời gọi hàm Java thường, nên tạo ra object mới.
- **Cách phát hiện:** heap dump hoặc log thấy hai instance; metric pool kết nối có hai pool.
- **Cách sửa:** nhận phụ thuộc qua tham số của method `@Bean` (`@Bean JdbcTemplate jdbc(DataSource ds)`) thay vì gọi method khác; cách này đúng với cả hai chế độ.

### 5.5 Logic nặng trong constructor hoặc `@PostConstruct`

- **Triệu chứng:** khởi động mất hàng phút; Kubernetes giết pod vì startup probe hết giờ; khởi động thất bại khi một API ngoài đang lỗi.
- **Nguyên nhân:** ngay trong pha tạo bean (bước 9), một bean gọi API ngoài, nạp toàn bộ bảng vào cache, hoặc chờ kết nối tới hệ thống khác. Việc đó chặn toàn bộ quá trình khởi động.
- **Cách phát hiện:** dùng `/actuator/startup`, hoặc log thời gian khởi tạo của từng bean.
- **Cách sửa:** chuyển việc nạp dữ liệu sang `ApplicationReadyEvent` hoặc chạy nền; dùng lazy loading; khi có thể, đừng để việc khởi động phụ thuộc vào hệ thống bên ngoài.

## 6. Trade-off, so sánh và khi nào không dùng

Mục này so sánh các điểm mở rộng của container để bạn chọn cái ít rủi ro nhất cho nhu cầu.

| Nhu cầu | Điểm mở rộng phù hợp | Tránh |
|---|---|---|
| Bean cố định, bật theo điều kiện | `@Bean` + `@Conditional...` | BFPP |
| Số bean phụ thuộc cấu hình | `BeanDefinitionRegistryPostProcessor` (static) hoặc `ImportBeanDefinitionRegistrar` | Tạo bean thủ công trong `@PostConstruct` |
| Chen logic quanh method theo annotation | Advisor/`@Aspect` dùng auto-proxy sẵn có | BPP tự tạo proxy (dễ bọc hai lần) |
| Sửa, kiểm tra bean sau khi tạo | `BeanPostProcessor` không phụ thuộc bean khác | BPP tiêm repository, service |
| Chạy code sau khi ứng dụng sẵn sàng | `ApplicationRunner`, `ApplicationReadyEvent` | Code nặng trong `@PostConstruct` |
| Tuỳ biến bean của Boot | `...Customizer` (ví dụ `RestClientCustomizer`) | Thay hẳn bean của Boot |

**BeanFactoryPostProcessor hay BeanPostProcessor?**

| Tiêu chí | BeanFactoryPostProcessor | BeanPostProcessor |
|---|---|---|
| Chạy lúc nào | Bước 4, trước khi tạo bean thường | Bước 9, với từng bean khi tạo |
| Làm việc với | BeanDefinition (bản vẽ) | Instance bean |
| Ví dụ trong Spring | `ConfigurationClassPostProcessor`, thay `${...}` | Tạo proxy AOP, `@Autowired`, `@PostConstruct` |
| Rủi ro chính | Gọi `getBean()` bên trong làm bean tạo quá sớm | Phụ thuộc bean khác làm chúng mất proxy |

Phần lớn ứng dụng nghiệp vụ không bao giờ cần viết post-processor. Chúng dành cho đội nền tảng khi xây thư viện dùng chung.

Nếu bạn thấy mình đang viết post-processor trong một service nghiệp vụ, hãy dừng lại và kiểm tra xem `@Bean`, `@Conditional` hay một aspect có đủ không.

## 7. Vận hành production

Mục này tập trung vào những gì bạn theo dõi và làm khi container khởi động chậm hoặc thất bại trên môi trường thật.

**Chẩn đoán lỗi khởi động:**

| Dấu hiệu | Công cụ | Ý nghĩa |
|---|---|---|
| Ứng dụng không khởi động, lỗi dài | Đọc phần `APPLICATION FAILED TO START` của `FailureAnalyzer` | Boot tóm tắt nguyên nhân và gợi ý cách sửa |
| Không rõ vì sao bean có hoặc không có | `--debug` hoặc `/actuator/conditions` | Báo cáo điều kiện của auto-configuration |
| Không rõ bean nào tồn tại, phụ thuộc gì | `/actuator/beans` | Danh sách bean, scope, phụ thuộc |
| Khởi động chậm | `/actuator/startup` với `BufferingApplicationStartup` | Thời gian từng bước, từng bean |
| Khởi động chậm, cần so sánh nhiều lần | Metric `application.started.time`, `application.ready.time` | Theo dõi xu hướng qua các bản phát hành |

**Cấu hình đáng biết:**

| Thuộc tính | Mặc định | Ý nghĩa |
|---|---|---|
| `spring.main.allow-circular-references` | `false` (Boot 2.6+) | Cho phép phụ thuộc vòng; chỉ bật tạm khi nâng cấp |
| `spring.main.lazy-initialization` | `false` | Tạo bean khi dùng lần đầu: khởi động nhanh hơn nhưng lỗi cấu hình lộ ra muộn, request đầu chậm |
| `spring.main.allow-bean-definition-overriding` | `false` (Boot 2.1+) | Cho phép hai BeanDefinition cùng tên ghi đè nhau |

**Checklist cho thư viện dùng chung có post-processor:**

- BPP và BFPP khai báo bằng `@Bean static`, không có phụ thuộc trực tiếp vào bean nghiệp vụ.
- Có test bằng `ApplicationContextRunner` kiểm tra bean nghiệp vụ vẫn là proxy (`AopUtils.isAopProxy`) khi thư viện được bật.
- Có test khởi động với Boot phiên bản thấp nhất và cao nhất được hỗ trợ.
- Không có dòng log "not eligible for getting processed by all BeanPostProcessors" trong log khởi động của service mẫu; nên biến nó thành bước kiểm tra tự động trong CI.

**Case study (kịch bản minh hoạ):**

- **Hiện tượng:** sau khi nâng phiên bản thư viện audit, tỉ lệ đơn hàng có dữ liệu không nhất quán tăng nhẹ ở một service.
- **Truy vết:** `OrderRepositoryAdapter` không còn là proxy. BPP mới của thư viện tiêm `AuditRepository`, kéo theo `EntityManagerFactory` và adapter bị tạo sớm.
- **Hậu quả:** mỗi lời gọi repository chạy trong transaction riêng, thay vì transaction chung của service. Lỗi xảy ra giữa chừng để lại dữ liệu nửa vời.
- **Cách sửa:** đổi phụ thuộc của BPP sang `ObjectProvider`; thêm test `isAopProxy`; thêm quy tắc CI chặn log "not eligible".

## 8. Góc phỏng vấn

Câu hỏi về container là nơi phân biệt người dùng Spring theo thói quen với người hiểu Spring.

:::interview "`ApplicationContext.refresh()` làm những bước gì? BeanFactoryPostProcessor khác BeanPostProcessor ra sao?"
**Câu trả lời tốt:** `refresh()` có hai pha.

1. **Pha bản vẽ.** `ConfigurationClassPostProcessor` (một BeanDefinitionRegistryPostProcessor) quét component, xử lý `@Configuration`, `@Import` và auto-configuration để đăng ký BeanDefinition. Các BFPP khác sửa bản vẽ, ví dụ thay `${...}`. Sau đó container tạo và xếp thứ tự các BeanPostProcessor.
2. **Pha sản xuất.** Container tạo các singleton không lazy. Mỗi bean đi qua: constructor, tiêm phụ thuộc, Aware, BPP before (có `@PostConstruct`), init, BPP after (tạo proxy AOP).

Cuối cùng, container khởi động lifecycle; Boot mở cổng nhận request và phát sự kiện.

So sánh: BFPP làm việc với bản vẽ, trước khi có bean; BPP làm việc với từng instance, và có thể trả về proxy. Bean tạo trước khi BPP được đăng ký sẽ không có proxy.

**Câu trả lời bị trừ điểm:** "Spring đọc annotation rồi tạo object", không phân biệt được hai loại post-processor.
:::

:::interview "Spring giải phụ thuộc vòng thế nào? Vì sao Boot 2.6+ cấm mặc định?"
**Câu trả lời tốt:**

- **Cơ chế:** với singleton dùng field hoặc setter injection, container tạo A, đặt vào cache tầng 3 một factory sinh tham chiếu sớm, rồi mới tiêm phụ thuộc. Khi B cần A, container lấy tham chiếu sớm qua `getEarlyBeanReference` (để B nhận đúng proxy nếu A cần AOP) và đưa vào tầng 2. Khi A hoàn chỉnh, nó vào tầng 1.
- **Giới hạn:** constructor injection và prototype không giải được, vì không có instance nào để làm tham chiếu sớm.
- **Vì sao Boot 2.6 cấm mặc định:** vòng phụ thuộc thường là dấu hiệu thiết kế sai, và dễ gây ra lỗi proxy khó hiểu.
- **Cách sửa:** dùng sự kiện, hoặc tách ra một bean thứ ba; `@Lazy` chỉ là giải pháp tạm.

**Câu trả lời bị trừ điểm:** "Bật `allow-circular-references=true`", hoặc "đổi sang field injection để chạy được".
:::

## Key takeaways

- `refresh()` có pha bản vẽ (BeanDefinition, BFPP) và pha sản xuất (tạo bean qua chuỗi BPP); proxy AOP tạo ở BPP after-initialization.
- Bean tạo trước khi BPP được đăng ký không bao giờ có proxy; log "not eligible for getting processed" là dấu hiệu nguy hiểm.
- BPP và BFPP khai báo bằng `@Bean static` và lấy phụ thuộc qua `ObjectProvider`, không tiêm bean nghiệp vụ trực tiếp.
- `@PostConstruct` chạy trước khi proxy được tạo; BPP có thể nhận proxy nên đọc annotation trên class gốc.
- Cache ba tầng giải vòng cho singleton dùng field injection; constructor injection không giải được; Boot 2.6+ cấm mặc định.
- Chẩn đoán khởi động bằng FailureAnalyzer, `/actuator/conditions`, `/actuator/beans`, `/actuator/startup`.
