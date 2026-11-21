---
id: art-spring-application-context-internals
slug: spring-application-context-internals
title: "Bên trong ApplicationContext: BeanDefinition, post-processor, refresh() và phụ thuộc vòng"
summary: "Container Spring khởi động ra sao: BeanDefinition, các bước của refresh(), BeanFactoryPostProcessor và BeanPostProcessor, chỗ proxy được tạo, cache ba tầng cho phụ thuộc vòng và cách chẩn đoán lỗi khởi động."
topic: spring
subtopic: "IoC/DI"
level: advanced
readTimeMin: 26
tags: [application-context, bean-definition, bean-post-processor, bean-factory-post-processor, circular-dependency, spring-internals]
updatedAt: 2026-11-22
relatedQuestions: [q-spring-41, q-spring-42]
relatedArticles: [spring-ioc-di, spring-bean-scope-lifecycle, spring-aop-proxy, spring-boot-autoconfiguration, spring-batch, spring-boot-3-migration]
---

`@Transactional` không chạy trên một bean, `@Value` trả về nguyên chuỗi `${...}`, log khởi động báo "Bean is not eligible for getting processed by all BeanPostProcessors", ứng dụng không khởi động vì "The dependencies of some of the beans form a cycle". Bốn lỗi này trông không liên quan, nhưng đều có chung một gốc: thứ tự container Spring làm việc khi khởi động. Bài này mở hộp đen `ApplicationContext` để bạn đọc được những lỗi đó và tự viết phần mở rộng cho container một cách an toàn.

## 1. Tổng quan: bên trong ApplicationContext là gì và tại sao cần biết

Mục này trả lời: container làm những gì giữa lúc gọi `SpringApplication.run()` và lúc ứng dụng nhận request, và vì sao một Senior cần hiểu điều đó.

### 1.1 Vấn đề cần giải quyết

Đội nền tảng của **ShopNow** xây thư viện dùng chung cho 30 service. Thư viện có hai tính năng:

- Annotation `@AuditedAction` đặt trên method service để ghi audit log "ai làm gì lúc nào".
- Tự đăng ký một bean `PaymentGateway` cho mỗi cổng thanh toán khai báo trong cấu hình (`shopnow.payment.gateways.vnpay`, `.momo`...), số lượng thay đổi theo service.

Phiên bản đầu gặp lỗi liên tiếp: `@AuditedAction` không chạy trên một số bean; ở một service, `@Transactional` của `OrderRepositoryAdapter` cũng ngừng chạy sau khi thêm thư viện; một service khác không khởi động được với lỗi phụ thuộc vòng sau khi nâng Spring Boot 2.5 lên 2.6. Đội phải đọc mã nguồn Spring nhiều ngày mới hiểu: họ tạo bean sai thời điểm.

### 1.2 ApplicationContext là gì

**`ApplicationContext`** là container của Spring: nó đọc cấu hình, ghi nhận "công thức" của từng bean, tạo bean theo đúng thứ tự phụ thuộc, tiêm phụ thuộc, bọc proxy khi cần (transaction, AOP), phát sự kiện và quản lý vòng đời tới khi tắt ứng dụng. Phần lớn công việc diễn ra trong một method duy nhất: **`refresh()`**.

Hình dung một nhà máy lắp ráp ô tô. Đầu tiên, phòng kỹ thuật thu thập mọi **bản vẽ** (BeanDefinition) và có thể sửa bản vẽ trước khi sản xuất (BeanFactoryPostProcessor). Sau đó dây chuyền dựng các **trạm kiểm định** (BeanPostProcessor). Cuối cùng mới lắp từng chiếc xe (bean), mỗi chiếc đi qua mọi trạm kiểm định, trạm có thể dán thêm phụ kiện hoặc thay hẳn bằng một bản bọc ngoài (proxy). Phép so sánh đúng ở điểm then chốt: trạm kiểm định không thể kiểm tra chính những chiếc xe được lắp **trước khi** trạm được dựng.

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

- **Chẩn đoán lỗi khởi động**: thiếu bean, trùng bean, phụ thuộc vòng, khởi động chậm.
- **Giải thích vì sao annotation không có tác dụng**: proxy không được tạo, bean tạo quá sớm.
- **Viết phần mở rộng cho container**: đăng ký bean động theo cấu hình, xử lý annotation riêng, bọc bean bằng proxy.
- **Đọc hiểu auto-configuration và các thư viện**: Spring Boot, Spring Data, Spring Security đều được xây trên các điểm mở rộng này.

### 1.4 Vì sao dùng điểm mở rộng của container (và khi nào không)

| Cách mở rộng | Làm được gì | Rủi ro | Hợp khi |
|---|---|---|---|
| `@Bean`, `@Conditional` | Khai báo bean cố định, bật theo điều kiện | Thấp | Đa số nhu cầu |
| Aspect (`@Aspect`) | Chen logic quanh method | Trung bình (self-invocation) | Cross-cutting concern theo annotation |
| `BeanPostProcessor` | Xử lý, bọc mọi bean sau khi tạo | Cao: sai thời điểm làm hỏng proxy của bean khác | Thư viện cần xử lý annotation riêng |
| `BeanDefinitionRegistryPostProcessor` | Thêm, sửa bản vẽ trước khi tạo bean | Cao: dễ tạo bean sớm | Số bean phụ thuộc cấu hình lúc chạy |

**Khi nào không nên tự viết post-processor:**

- Logic chỉ áp dụng cho một vài bean: dùng `@Bean` hoặc decorator tường minh.
- Nhu cầu là "chạy code lúc khởi động": dùng `ApplicationRunner` hoặc lắng nghe `ApplicationReadyEvent`, không cần can thiệp vào quá trình tạo bean.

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

**Mô hình tư duy:** container làm việc theo hai pha tách bạch. **Pha bản vẽ**: thu thập và chỉnh sửa BeanDefinition, chưa có bean nghiệp vụ nào tồn tại. **Pha sản xuất**: tạo bean theo bản vẽ, mỗi bean đi qua dây chuyền BeanPostProcessor. Gần như mọi lỗi khó hiểu đều do một thứ đáng lẽ thuộc pha sau bị kéo lên pha trước.

## 3. Cơ chế hoạt động

Mục này đi theo trình tự khởi động: các bước của `refresh()`, vòng đời tạo một bean, chỗ proxy được gắn vào, và cách container giải phụ thuộc vòng.

### 3.1 Các bước của `refresh()`

`SpringApplication.run()` chuẩn bị môi trường (đọc `application.yml`, biến môi trường, profile), tạo đúng loại `ApplicationContext` (servlet hay reactive), rồi gọi `refresh()`. Các bước chính của `AbstractApplicationContext.refresh()`:

1. **`prepareRefresh()`**: đặt trạng thái, kiểm tra thuộc tính bắt buộc.
2. **`obtainFreshBeanFactory()`**: lấy `DefaultListableBeanFactory`. Lúc này mới chỉ có vài BeanDefinition được đăng ký sẵn: class chính của ứng dụng và các processor hạ tầng.
3. **`prepareBeanFactory()`**: đăng ký các bean của container như `Environment`, các BPP xử lý Aware interface.
4. **`invokeBeanFactoryPostProcessors()`**: bước quan trọng nhất của pha bản vẽ. `ConfigurationClassPostProcessor` đọc class `@SpringBootApplication`, chạy `@ComponentScan`, xử lý `@Import`, nạp các auto-configuration và đăng ký **toàn bộ** BeanDefinition. Sau đó các BFPP khác chạy, ví dụ thay placeholder `${...}`.
5. **`registerBeanPostProcessors()`**: tạo **instance** của mọi BPP và xếp thứ tự (`PriorityOrdered`, rồi `Ordered`, rồi phần còn lại).
6. `initMessageSource()`, `initApplicationEventMulticaster()`: hạ tầng i18n và sự kiện.
7. **`onRefresh()`**: Spring Boot tạo web server nhúng (Tomcat) ở đây, nhưng chưa nhận request.
8. `registerListeners()`: gắn các listener.
9. **`finishBeanFactoryInitialization()`**: tạo mọi singleton không lazy, mỗi bean đi qua vòng đời ở mục 3.2. Đây thường là bước tốn thời gian nhất.
10. **`finishRefresh()`**: gọi `start()` của các bean `SmartLifecycle` (Spring Boot bắt đầu nhận request ở đây), phát `ContextRefreshedEvent`. Sau đó Boot chạy các `ApplicationRunner`/`CommandLineRunner` và phát `ApplicationReadyEvent`.

Hệ quả thực tế: BeanDefinition của bạn có ở bước 4, BPP có ở bước 5, bean nghiệp vụ có ở bước 9. Bất cứ bean nào được tạo **trước bước 5** sẽ không được BPP xử lý, nghĩa là không có proxy transaction, không có `@Async`, không có `@AuditedAction`.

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

Hai chi tiết quan trọng:

- `@PostConstruct` chạy ở bước 4b, **trước** khi proxy được tạo ở 4d. Vì vậy gọi method `@Transactional` của chính bean trong `@PostConstruct` không có transaction (xem [bean scope và vòng đời](spring-bean-scope-lifecycle)).
- Object được tiêm vào bean khác là kết quả của bước 4d. Nếu một BPP trả về proxy, mọi nơi nhận proxy chứ không phải object gốc.

### 3.3 Proxy được tạo ở đâu

Các tính năng `@Transactional`, `@Async`, `@Cacheable`, `@Validated`, aspect tự viết đều được thực hiện bởi BPP. Với AOP, đó là một lớp con của `AbstractAutoProxyCreator` (Spring Boot đăng ký `AnnotationAwareAspectJAutoProxyCreator`). Ở `postProcessAfterInitialization`, nó hỏi mọi advisor "bean này có method nào cần chặn không"; có thì bọc bean bằng JDK dynamic proxy hoặc CGLIB.

```text
 OrderService (object gốc)
   -> AsyncAnnotationBeanPostProcessor     : không có @Async, trả nguyên
   -> AnnotationAwareAspectJAutoProxyCreator: có @Transactional -> trả PROXY
   -> AuditedActionPostProcessor (của bạn) : nhận PROXY, không phải object gốc
```

Hệ quả: BPP của bạn có thể nhận vào một proxy. Đọc annotation bằng `bean.getClass().getMethods()` trên proxy JDK sẽ không thấy annotation của class gốc; phải dùng `AopUtils.getTargetClass(bean)` hoặc `AopProxyUtils.ultimateTargetClass(bean)`.

### 3.4 Vì sao bean bị tạo quá sớm

Ở bước 5, để có instance của một BPP, container phải tạo nó, và tạo luôn **mọi phụ thuộc** của nó. Nếu `AuditedActionPostProcessor` tiêm `AuditRepository`, thì `AuditRepository` và toàn bộ cây phụ thuộc của nó (DataSource, EntityManagerFactory...) được tạo ở bước 5, khi phần lớn BPP khác **chưa được đăng ký**. Những bean đó vĩnh viễn thiếu proxy. Spring in ra log mức INFO:

```text
Bean 'auditRepository' of type [...] is not eligible for getting processed by all
BeanPostProcessors (for example: not eligible for auto-proxying)
```

Tình huống tương tự với BFPP còn nặng hơn: BFPP chạy ở bước 4, khi cả placeholder `${...}` có thể chưa được thay. Đó là lý do method `@Bean` trả về BFPP phải là `static`: để container gọi nó mà không cần tạo instance của class `@Configuration` (và không kéo theo các `@Value` của class đó).

### 3.5 Cache ba tầng và phụ thuộc vòng

**Phụ thuộc vòng** (circular dependency) xảy ra khi A cần B và B cần A. Với **field hoặc setter injection** của bean singleton, container có thể giải được nhờ cache ba tầng của `DefaultSingletonBeanRegistry`:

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

Vì sao cần tầng 3 thay vì đưa thẳng object thô vào cache? Nếu A cần proxy (có `@Transactional`), B phải nhận **proxy** chứ không phải object thô. Factory ở tầng 3 gọi `getEarlyBeanReference` của các BPP có khả năng tạo proxy sớm, để B nhận đúng proxy. Nếu có BPP khác bọc A thêm một lần nữa ở bước 4d (không hỗ trợ tham chiếu sớm), A cuối cùng khác với thứ B đã nhận, và Spring báo lỗi `BeanCurrentlyInCreationException` với thông báo "has been injected into other beans in its raw version".

Hai giới hạn:

- **Constructor injection không giải được vòng**: để gọi `new A(b)` cần B hoàn chỉnh, mà B lại cần A, chưa có instance nào để làm tham chiếu sớm.
- **Prototype không giải được vòng**: không có cache cho bean prototype.

Từ **Spring Boot 2.6**, phụ thuộc vòng bị **cấm mặc định** (`spring.main.allow-circular-references=false`) kể cả khi container giải được, vì vòng phụ thuộc thường là dấu hiệu thiết kế sai. Đây là lỗi mà đội ShopNow gặp khi nâng cấp.

## 4. Sử dụng trong thực tế

Mục này cài đặt hai tính năng của thư viện ShopNow đúng cách, rồi xử lý một phụ thuộc vòng.

### 4.1 `BeanPostProcessor` cho `@AuditedAction`, phiên bản sai

Đoạn code dưới đây là phiên bản đầu của đội. Để ý field `AuditRepository` được tiêm qua constructor của BPP.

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

Hậu quả: `AuditRepository`, `EntityManagerFactory`, `DataSource` và mọi bean chúng phụ thuộc được tạo trước khi BPP của transaction được đăng ký. Ở service có `OrderRepositoryAdapter` nằm trong cây phụ thuộc đó, `@Transactional` mất tác dụng, đúng lỗi thứ hai ở mục 1.1.

### 4.2 `BeanPostProcessor` cho `@AuditedAction`, phiên bản đúng

Phiên bản dưới đây sửa ba điểm: lấy phụ thuộc **lười** qua `ObjectProvider`, khai báo BPP bằng method `@Bean static`, và đọc annotation trên class gốc.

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

`ObjectProvider` chỉ là một "lời hứa"; `AuditWriter` được tạo lần đầu khi một method có `@AuditedAction` thực sự chạy, lúc mọi BPP đã sẵn sàng. Method `static` giúp container tạo BPP mà không phải tạo instance của `AuditAutoConfiguration`. Trong thực tế, cách gọn hơn là khai báo một `Advisor` (pointcut theo annotation + advice) dưới dạng bean và để `AnnotationAwareAspectJAutoProxyCreator` sẵn có lo phần tạo proxy, tránh bọc proxy hai lần; ví dụ trên viết tường minh để thấy cơ chế.

### 4.3 Đăng ký bean động theo cấu hình

Mỗi service khai báo số cổng thanh toán khác nhau, nên không thể viết sẵn từng `@Bean`. Đoạn code dưới đây dùng `BeanDefinitionRegistryPostProcessor` để thêm một BeanDefinition cho mỗi cổng. Để ý cách đọc cấu hình bằng `Binder` thay vì `@Value`.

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

Kết quả: với cấu hình có `vnpay` và `momo`, container có thêm hai bean `vnpayPaymentGateway`, `momoPaymentGateway`, và nơi nào tiêm `List<PaymentGateway>` hoặc `Map<String, PaymentGateway>` sẽ nhận đủ. Registrar chỉ thao tác trên **bản vẽ**, không tạo bean nào, nên không gây hiệu ứng "tạo quá sớm". Đăng ký nó bằng method `@Bean static` trong auto-configuration giống mục 4.2. Với nhu cầu đơn giản hơn (chọn một trong vài cài đặt cố định), `@ConditionalOnProperty` là đủ.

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

`OrderService` gọi `PaymentService.charge()`, còn `PaymentService` gọi lại `OrderService.markPaid()` khi thanh toán xong. Có ba cách, theo thứ tự ưu tiên:

1. **Sửa thiết kế**: `PaymentService` phát sự kiện `PaymentCompleted`, `OrderService` lắng nghe. Không còn phụ thuộc ngược.
2. **Tách phần dùng chung** ra bean thứ ba (ví dụ `OrderStatusUpdater`) mà cả hai cùng phụ thuộc.
3. **Phá vòng tạm thời** bằng `@Lazy` ở một điểm tiêm: container tiêm một proxy lười, bean thật được lấy ở lần gọi đầu.

Đoạn code dưới đây là cách 1, thường cũng là cách đúng về nghiệp vụ.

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

Không nên bật lại `spring.main.allow-circular-references=true` như cách sửa lâu dài: vòng phụ thuộc vẫn còn, chỉ là bị che đi, và sẽ hỏng khi ai đó chuyển sang constructor injection.

### 4.5 Xem container đã làm gì lúc khởi động

Spring Boot ghi lại từng bước khởi động nếu bạn cung cấp `BufferingApplicationStartup`. Đoạn code dưới đây bật tính năng này; Actuator mở endpoint `startup` để đọc kết quả.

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

Kết quả là danh sách bean tạo lâu nhất, thường chỉ ra ngay thủ phạm: một bean gọi API ngoài trong constructor, một cache nạp toàn bộ bảng khi khởi động. `duration` có dạng ISO-8601 (`PT0.512S`); script trên chỉ minh hoạ cách lọc, bạn có thể cần chuyển đổi khi sắp xếp.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây hay gặp ở thư viện dùng chung và ở service lớn có nhiều cấu hình.

### 5.1 BPP kéo bean khác lên tạo sớm

- **Triệu chứng:** `@Transactional`, `@Async`, `@Cacheable` ngừng chạy trên một số bean sau khi thêm thư viện; log INFO "is not eligible for getting processed by all BeanPostProcessors".
- **Nguyên nhân:** BPP (hoặc bean mà BPP phụ thuộc) tiêm trực tiếp bean nghiệp vụ, khiến cả cây phụ thuộc được tạo ở bước `registerBeanPostProcessors`.
- **Cách phát hiện:** tìm dòng log "not eligible" lúc khởi động, xem tên bean và lần ngược phụ thuộc; kiểm tra `AopUtils.isAopProxy(bean)` trong test.
- **Cách sửa:** BPP chỉ phụ thuộc qua `ObjectProvider` hoặc lấy bean lười; khai báo bằng `@Bean static`; tách BPP ra class cấu hình riêng không có phụ thuộc.

:::pitfall Coi dòng log INFO "not eligible" là vô hại
Đây là log mức INFO nên thường bị bỏ qua, nhưng nó có nghĩa là bean đó **không bao giờ** được bọc proxy. Nếu bean đó có `@Transactional`, mọi thao tác ghi của nó chạy không có transaction.
:::

### 5.2 `@Value` trả về nguyên chuỗi `${...}` hoặc `null`

- **Triệu chứng:** field `@Value("${shopnow.audit.enabled}")` trong class cấu hình có giá trị `null` hoặc chuỗi chưa thay thế.
- **Nguyên nhân:** class `@Configuration` đó khai báo một BFPP bằng method `@Bean` **không static**. Để gọi method, container phải tạo instance của class cấu hình ở bước 4, trước khi các BPP xử lý `@Value`/`@Autowired` sẵn sàng. Spring cảnh báo "@Bean method ... is non-static and returns an object assignable to Spring's BeanFactoryPostProcessor interface".
- **Cách phát hiện:** cảnh báo trên trong log khởi động; giá trị sai chỉ ở class đó.
- **Cách sửa:** đổi method trả BFPP thành `static`; đọc cấu hình trong BFPP bằng `Environment`/`Binder`.

### 5.3 Phụ thuộc vòng bị che bởi field injection

- **Triệu chứng:** sau khi chuyển sang constructor injection hoặc nâng lên Boot 2.6+, ứng dụng không khởi động vì vòng phụ thuộc mà trước đó "vẫn chạy".
- **Nguyên nhân:** field injection cho phép container giải vòng bằng tham chiếu sớm, nên vòng tồn tại từ lâu mà không ai biết.
- **Cách phát hiện:** thông báo lỗi khởi động vẽ sẵn vòng; công cụ kiểm tra kiến trúc (ArchUnit, Spring Modulith) phát hiện phụ thuộc vòng giữa package.
- **Cách sửa:** sửa thiết kế bằng sự kiện hoặc tách bean như mục 4.4; `@Lazy` chỉ là giải pháp tạm.

### 5.4 Gọi method `@Bean` trong `@Configuration(proxyBeanMethods = false)`

- **Triệu chứng:** có hai instance của cùng một bean (ví dụ hai pool kết nối), hoặc bean "singleton" không giống nhau giữa các nơi dùng.
- **Nguyên nhân:** với `proxyBeanMethods = false` (mặc định trong auto-configuration của Boot, và khi dùng `@Component`), class cấu hình không được bọc CGLIB; gọi trực tiếp `dataSource()` từ một method `@Bean` khác chỉ là gọi hàm Java, tạo object mới.
- **Cách phát hiện:** heap dump hoặc log thấy hai instance; metric pool kết nối có hai pool.
- **Cách sửa:** nhận phụ thuộc qua tham số của method `@Bean` (`@Bean JdbcTemplate jdbc(DataSource ds)`) thay vì gọi method khác; cách này đúng với cả hai chế độ.

### 5.5 Logic nặng trong constructor hoặc `@PostConstruct`

- **Triệu chứng:** khởi động mất hàng phút; Kubernetes giết pod vì startup probe hết giờ; khởi động thất bại khi một API ngoài đang lỗi.
- **Nguyên nhân:** bean gọi API ngoài, nạp toàn bộ bảng vào cache, hoặc chờ kết nối tới hệ thống khác ngay trong pha tạo bean (bước 9), chặn toàn bộ quá trình.
- **Cách phát hiện:** `/actuator/startup` hoặc log thời gian khởi tạo của từng bean.
- **Cách sửa:** chuyển việc nạp dữ liệu sang `ApplicationReadyEvent` hoặc chạy nền; dùng lazy loading; không để khởi động phụ thuộc vào hệ thống ngoài khi có thể.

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

Phần lớn ứng dụng nghiệp vụ không bao giờ cần viết post-processor. Chúng dành cho đội nền tảng xây thư viện dùng chung; nếu bạn thấy mình viết post-processor trong một service nghiệp vụ, hãy kiểm tra lại xem `@Bean`, `@Conditional` hoặc một aspect có đủ không.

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

**Case study (kịch bản minh hoạ):** sau khi nâng thư viện audit, tỉ lệ đơn hàng có dữ liệu không nhất quán tăng nhẹ ở một service. Truy vết cho thấy `OrderRepositoryAdapter` không còn là proxy: BPP mới của thư viện tiêm `AuditRepository`, kéo theo `EntityManagerFactory` và adapter được tạo sớm. Mỗi lời gọi repository chạy trong transaction riêng thay vì transaction chung của service, nên lỗi giữa chừng để lại dữ liệu nửa vời. Cách sửa là đổi phụ thuộc sang `ObjectProvider`, thêm test `isAopProxy` và quy tắc CI chặn log "not eligible".

## 8. Góc phỏng vấn

Câu hỏi về container là nơi phân biệt người dùng Spring theo thói quen với người hiểu Spring.

:::interview "`ApplicationContext.refresh()` làm những bước gì? BeanFactoryPostProcessor khác BeanPostProcessor ra sao?"
**Câu trả lời tốt:** `refresh()` có hai pha. Pha bản vẽ: `ConfigurationClassPostProcessor` (một BeanDefinitionRegistryPostProcessor) quét component, xử lý `@Configuration`, `@Import`, auto-configuration để đăng ký BeanDefinition; các BFPP khác sửa bản vẽ, ví dụ thay `${...}`. Sau đó container tạo và xếp thứ tự các BeanPostProcessor. Pha sản xuất: tạo singleton không lazy; mỗi bean qua constructor, tiêm phụ thuộc, Aware, BPP before (có `@PostConstruct`), init, BPP after (tạo proxy AOP). Cuối cùng khởi động lifecycle, Boot mở cổng nhận request và phát sự kiện. BFPP làm việc với bản vẽ trước khi có bean; BPP làm việc với từng instance và có thể trả về proxy. Bean tạo trước khi BPP được đăng ký sẽ không có proxy.

**Câu trả lời bị trừ điểm:** "Spring đọc annotation rồi tạo object", không phân biệt được hai loại post-processor.
:::

:::interview "Spring giải phụ thuộc vòng thế nào? Vì sao Boot 2.6+ cấm mặc định?"
**Câu trả lời tốt:** Với singleton dùng field hoặc setter injection, container tạo A, đặt vào cache tầng 3 một factory sinh tham chiếu sớm, rồi tiêm phụ thuộc. Khi B cần A, container lấy tham chiếu sớm qua `getEarlyBeanReference` (để B nhận đúng proxy nếu A cần AOP) và đưa vào tầng 2; khi A hoàn chỉnh thì vào tầng 1. Constructor injection và prototype không giải được vì không có instance để tham chiếu sớm. Boot 2.6 cấm mặc định vì vòng phụ thuộc thường là dấu hiệu thiết kế sai và dễ gây lỗi proxy khó hiểu. Tôi sửa bằng sự kiện hoặc tách bean thứ ba; `@Lazy` chỉ là tạm thời.

**Câu trả lời bị trừ điểm:** "Bật `allow-circular-references=true`", hoặc "đổi sang field injection để chạy được".
:::

## Key takeaways

- `refresh()` có pha bản vẽ (BeanDefinition, BFPP) và pha sản xuất (tạo bean qua chuỗi BPP); proxy AOP tạo ở BPP after-initialization.
- Bean tạo trước khi BPP được đăng ký không bao giờ có proxy; log "not eligible for getting processed" là dấu hiệu nguy hiểm.
- BPP và BFPP khai báo bằng `@Bean static` và lấy phụ thuộc qua `ObjectProvider`, không tiêm bean nghiệp vụ trực tiếp.
- `@PostConstruct` chạy trước khi proxy được tạo; BPP có thể nhận proxy nên đọc annotation trên class gốc.
- Cache ba tầng giải vòng cho singleton dùng field injection; constructor injection không giải được; Boot 2.6+ cấm mặc định.
- Chẩn đoán khởi động bằng FailureAnalyzer, `/actuator/conditions`, `/actuator/beans`, `/actuator/startup`.
