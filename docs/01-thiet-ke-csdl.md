# Thiết kế cơ sở dữ liệu

Schema tạo bằng Flyway; Hibernate chỉ `validate`, không tự sửa schema ở bất kỳ profile nào.

- **Đã có** (issue #3, `src/main/resources/db/migration/V1__init_schema.sql`): `users`, `posts`, `social_metrics`. Đây là 3 entity mà giai đoạn "Khởi tạo project" của đề yêu cầu.
- **Dự kiến** (mục [Lộ trình schema](#lộ-trình-schema-dự-kiến)): các bảng mà những giai đoạn sau cần (lưu token đăng nhập, lịch sử chạy job, lịch sử import, thống kê tổng hợp). Mỗi bảng được thêm bằng một migration mới trong đúng issue dùng nó; không sửa file migration đã chạy.

## Sơ đồ hiện tại (V1)

```mermaid
erDiagram
    users {
        BIGINT id PK
        VARCHAR provider "FACEBOOK | TWITTER"
        VARCHAR provider_user_id
        VARCHAR email "nullable, không unique"
        VARCHAR display_name
        VARCHAR avatar_url
        VARCHAR role "ADMIN | USER"
        DATETIME created_at
        DATETIME updated_at
    }
    posts {
        BIGINT id PK
        VARCHAR platform "FACEBOOK | TWITTER"
        VARCHAR external_id
        VARCHAR account_name
        VARCHAR url
        VARCHAR content
        DATETIME published_at
        DATETIME created_at
        DATETIME updated_at
    }
    social_metrics {
        BIGINT id PK
        BIGINT post_id FK
        BIGINT likes
        BIGINT shares
        BIGINT comments
        BIGINT followers
        DATETIME captured_at
        DATETIME created_at
        DATETIME updated_at
    }
    posts ||--o{ social_metrics : "có nhiều snapshot"
```

## Bảng hiện có (V1)

### `users`

Người đăng nhập bằng Facebook/Twitter (OAuth2, làm ở #9).

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `provider` | VARCHAR(20) | NOT NULL, CHECK `FACEBOOK`/`TWITTER`, collation `utf8mb4_0900_bin` | enum `SocialPlatform` |
| `provider_user_id` | VARCHAR(100) | NOT NULL | id tài khoản phía provider |
| `email` | VARCHAR(255) | NULL | không unique, xem quyết định bên dưới |
| `display_name` | VARCHAR(100) | NOT NULL | |
| `avatar_url` | VARCHAR(1000) | NULL | |
| `role` | VARCHAR(20) | NOT NULL, mặc định `USER`, CHECK `ADMIN`/`USER`, collation `utf8mb4_0900_bin` | enum `UserRole` |

- UNIQUE `uk_users_provider_user (provider, provider_user_id)`: một tài khoản mạng xã hội chỉ ứng với một user; login lần sau tìm theo cặp này.
- Access token của provider để #9 thêm bằng migration mới (V2), không làm ở đây.

### `posts`

Bài viết cần theo dõi, nhập tay qua API (#4) hoặc import Excel (#6).

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `platform` | VARCHAR(20) | NOT NULL, CHECK `FACEBOOK`/`TWITTER`, collation `utf8mb4_0900_bin` | enum `SocialPlatform` |
| `external_id` | VARCHAR(100) | NOT NULL | id bài viết trên nền tảng |
| `account_name` | VARCHAR(100) | NOT NULL | page/handle đăng bài; job #10 gom bài theo tài khoản |
| `url` | VARCHAR(1000) | NULL | |
| `content` | VARCHAR(5000) | NULL | DTO ở #4 giới hạn `@Size(max = 5000)` tương ứng |
| `published_at` | DATETIME(6) | NULL | |

- UNIQUE `uk_posts_platform_external_id (platform, external_id)`: khóa nghiệp vụ, dùng để nhận ra bài trùng khi import.
- INDEX `idx_posts_platform_account (platform, account_name)`: job cập nhật metrics lấy bài theo tài khoản.

### `social_metrics`

Snapshot số tương tác của một bài tại thời điểm `captured_at`. Mỗi lần job chạy (mỗi giờ) thêm một dòng, nhờ đó vẽ được biểu đồ theo thời gian (#13, #14).

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `post_id` | BIGINT | NOT NULL, FK → `posts.id` `ON DELETE CASCADE` | |
| `likes`, `shares`, `comments`, `followers` | BIGINT | NOT NULL, mặc định 0, CHECK `>= 0` | |
| `captured_at` | DATETIME(6) | NOT NULL | thời điểm đo |

- UNIQUE `uk_social_metrics_post_captured (post_id, captured_at)`: không có hai snapshot cùng lúc cho một bài; index này cũng phục vụ FK và truy vấn "snapshot mới nhất của bài".
- INDEX `idx_social_metrics_captured_at (captured_at)`: lọc theo khoảng thời gian cho `/chart-data` và báo cáo.

Mọi bảng có `id` (BIGINT AUTO_INCREMENT), `created_at`, `updated_at` (DATETIME(6), NOT NULL).

## Quyết định thiết kế (V1)

1. **Giá trị cố định dùng enum, lưu theo tên (VARCHAR + CHECK) thay vì kiểu `ENUM` của MySQL.** Entity dùng `@Enumerated(STRING)` kèm `@JdbcTypeCode(SqlTypes.VARCHAR)` để khai báo rõ kiểu cột khớp với migration, không phụ thuộc vào kiểu mặc định Hibernate chọn cho enum trên MySQL. Thêm giá trị mới chỉ cần sửa CHECK bằng migration, không phải `ALTER` kiểu cột. Các cột này dùng collation nhị phân `utf8mb4_0900_bin`: với collation mặc định của bảng, `CHECK (platform IN ('FACEBOOK', 'TWITTER'))` cho qua cả `'facebook'`, trong khi Hibernate đọc enum bằng `Enum.valueOf` có phân biệt hoa thường nên sẽ lỗi khi đọc dòng đó. Collation nhị phân giúp CHECK chặn đúng những giá trị Hibernate không đọc được.
2. **`followers` nằm trong `social_metrics`.** Đề chỉ yêu cầu 3 entity `User`, `Post`, `SocialMetric` và nêu followers cùng nhóm với likes/shares. Mỗi snapshot lưu số follower của tài khoản đăng bài tại thời điểm đo, nên các bài cùng tài khoản đo cùng lúc sẽ lặp lại cùng một số. Khi tổng hợp followers theo tài khoản phải lấy một giá trị cho mỗi `(platform, account_name, captured_at)` (ví dụ `MAX`), không được cộng dồn theo bài. Nếu sau này cần lịch sử follower độc lập với bài viết thì tách bảng `social_accounts` bằng migration mới.
3. **`Post` không map `@OneToMany` tới metrics.** Một bài có thể tích lũy hàng nghìn snapshot (mỗi giờ một dòng); đọc qua `SocialMetricRepository` theo khoảng thời gian/phân trang. Không có `orphanRemoval`/`cascade` phía JPA nên thay đổi trên `Post` không thể vô tình xóa snapshot. Xóa bài thì DB tự xóa snapshot (`ON DELETE CASCADE`), vì snapshot không có ý nghĩa khi không còn bài.
4. **`email` không unique.** Twitter có thể không trả email, và một người có thể đăng nhập bằng cả Facebook lẫn Twitter với cùng email; mỗi tài khoản là một user riêng. Gộp tài khoản nằm ngoài phạm vi đề.
5. **Thời gian lưu UTC, "hôm nay" theo `Asia/Ho_Chi_Minh`.** JDBC ghi/đọc theo UTC (`hibernate.jdbc.time_zone=UTC`, `serverTimezone=UTC`). Bean `Clock` dùng múi giờ `app.time-zone` (mặc định `Asia/Ho_Chi_Minh`); code cần ngày hiện tại dùng `LocalDate.now(clock)`, không dùng múi giờ của JVM (UTC trong container). `created_at`/`updated_at` do Spring Data auditing điền từ cùng `Clock`, nên test cố định được thời gian.
6. **Seed dữ liệu chỉ ở profile `dev`.** `DataSeeder` (`@Profile("dev")`) thêm 4 bài mẫu và 7 ngày snapshot, bỏ qua nếu bảng `posts` đã có dữ liệu.

## Lưu ý cho các issue sau

- **Vi phạm UNIQUE, FK hay CHECK đều thành `DataIntegrityViolationException`** (Hibernate 7, test trong `PostRepositoryTests`/`SocialMetricRepositoryTests`). Handler ở #4 map lỗi này về 409, nhưng 409 chỉ đúng cho trường hợp trùng dữ liệu; số âm hay platform không hợp lệ là lỗi input, nên DTO ở #4/#6 phải chặn trước: số âm bằng `@PositiveOrZero` (422), platform lạ bị chặn ngay khi đọc JSON vì DTO dùng kiểu enum (400). CHECK chỉ là lớp bảo vệ cuối. Bảng mã lỗi đầy đủ ở `docs/02-thiet-ke-api.md`.
- **Collation `utf8mb4_0900_ai_ci`** (trừ các cột enum ở trên) không phân biệt hoa/thường và dấu: so sánh `account_name` hay tìm kiếm `content` sẽ coi `Thai` và `Thái` là bằng nhau.

## Lộ trình schema (dự kiến)

Phần này ban đầu là **thiết kế**; số version đặt khi làm. Đã có migration: `import_batches` (`V2`, #6), `metric_update_runs` và `shedlock` (`V3`, #10), `daily_platform_stats` (`V4`, #12), `EVENT_PUBLICATION` (`V4_1`, #12). Các bảng còn lại (#9) vẫn là dự kiến. Câu hỏi còn mở về các bảng này nằm ở [cau-hoi-lam-ro.md](cau-hoi-lam-ro.md) (Q…), phần nào phụ thuộc câu trả lời thì ghi rõ.

| Bảng | Issue thêm | Giai đoạn của đề cần nó | Vì sao cần bảng riêng |
|---|---|---|---|
| `oauth2_authorized_client` | #9 | Bảo mật & Social Login: "Lưu token truy cập và thông tin user" | Thông tin user đã ở `users`; token truy cập lưu theo schema chuẩn của Spring Security thay vì tự thêm cột vào `users` |
| `SPRING_SESSION`, `SPRING_SESSION_ATTRIBUTES` | #9 | Bảo mật & Social Login: OAuth2 Login, lưu session | Session đăng nhập (kể cả `state` của lượt chuyển sang Facebook/X) lưu trên MySQL bằng Spring Session JDBC: restart/deploy không đăng xuất mọi người, nhiều instance dùng chung session |
| `import_batches` | #6 | Unit Test + Import/Export Excel; JMS: "import Excel → publish `IMPORT_COMPLETED`" | Mỗi lần import có một id để message JMS tham chiếu, và lưu lại ai import, kết quả ra sao |
| `metric_update_runs` | #10 | Background Job: "Thêm màn hình Last updated time" | Lưu thời điểm và trạng thái từng lần chạy job (kể cả lần lỗi); `MAX(captured_at)` không cho biết lần chạy gần nhất có lỗi hay không |
| `shedlock` | #10 | Background Job: "Job chạy mỗi 1 giờ" | Khóa chống chạy chồng job dùng chung giữa các instance (ShedLock); cờ trong bộ nhớ chỉ chặn trong một instance |
| `daily_platform_stats` | #12 | JMS: "Listener nhận message → cập nhật thống kê tổng hợp"; WebSocket: "`/chart-data` trả dữ liệu tổng hợp" | Đề yêu cầu cập nhật thống kê tổng hợp bất đồng bộ, nên cần nơi lưu kết quả tổng hợp; biểu đồ đọc bảng nhỏ này thay vì quét toàn bộ snapshot |
| `EVENT_PUBLICATION` | #12 | JMS: message `IMPORT_COMPLETED` (và hai message tính lại khác, Q5) không được mất khi broker hỏng | Bảng của Spring Modulith (chép `schema-mysql.sql` của `spring-modulith-events-jdbc` 2.1.3): event lưu cùng transaction với thay đổi, xóa khi đã gửi, còn lại thì job gửi lại. Version `4_1` để không đụng `V5`, `V6` của #9, #15 |
| cột `posts.ad_cost` | #15 | Spring WebService: tỷ giá dùng để quy đổi chi phí quảng cáo (Q7) | Không phải bảng mới: DECIMAL(15,2) USD, NULL, CHECK `>= 0`; quy ra VND lúc hiển thị/xuất, không lưu số đã quy đổi |

Không thêm bảng cho: tài khoản mạng xã hội được theo dõi (`social_accounts`, xem quyết định 2 ở trên: chỉ tách khi cần lịch sử follower độc lập với bài viết), tỷ giá SOAP (gọi khi cần, cache trong bộ nhớ).

### Sơ đồ sau khi đủ các bảng

Bảng có dấu `*` là dự kiến. `oauth2_authorized_client` không có FK tới `users` vì do Spring Security quản lý; hai bảng nối với nhau bằng `(client_registration_id, principal_name)` = `(provider, provider_user_id)` (viết thường/hoa khác nhau, xem bên dưới).

```mermaid
erDiagram
    users ||--o{ import_batches : "import (uploaded_by)"
    users ||--o{ metric_update_runs : "chạy tay (triggered_by)"
    users ||..o| oauth2_authorized_client : "provider + provider_user_id"
    posts ||--o{ social_metrics : "có nhiều snapshot"
    oauth2_authorized_client {
        VARCHAR client_registration_id PK "*"
        VARCHAR principal_name PK "*"
        BLOB access_token_value
        TIMESTAMP access_token_expires_at
    }
    import_batches {
        BIGINT id PK "*"
        BIGINT uploaded_by FK
        INT total_rows
        DATETIME captured_at "nullable"
        DATETIME stats_refreshed_at "nullable"
    }
    metric_update_runs {
        BIGINT id PK "*"
        VARCHAR trigger_type "SCHEDULED | MANUAL"
        VARCHAR status "RUNNING | SUCCEEDED | PARTIAL | FAILED"
        DATETIME started_at
        DATETIME finished_at "nullable"
    }
    daily_platform_stats {
        DATE stat_date PK "*"
        VARCHAR platform PK "*"
        INT posts_tracked
        INT posts_measured
        BIGINT likes
        BIGINT followers
    }
```

`daily_platform_stats` không có FK: nó là dữ liệu dẫn xuất, tính lại được hoàn toàn từ `posts` + `social_metrics`. `shedlock` và hai bảng session không nối với bảng của app nên không vẽ trong sơ đồ.

### `oauth2_authorized_client` (#9)

Đề xuất dùng `JdbcOAuth2AuthorizedClientService` của Spring Security, nên bảng theo đúng schema chuẩn đi kèm Spring Security (`oauth2-client-schema.sql`), viết lại cho MySQL. Danh sách cột dưới đây theo schema đó; **kiểm tra lại với bản Spring Security đang dùng khi làm #9**, vì service đọc/ghi đúng tên cột.

| Cột | Kiểu (MySQL) | Ghi chú |
|---|---|---|
| `client_registration_id` | VARCHAR(100), PK | `facebook` / `twitter` (id đăng ký client trong cấu hình) |
| `principal_name` | VARCHAR(200), PK | tên principal sau khi login: id tài khoản phía provider (`SocialUser.getName()`, #9) |
| `access_token_type` | VARCHAR(100) | `Bearer` |
| `access_token_value` | BLOB | token truy cập |
| `access_token_issued_at`, `access_token_expires_at` | TIMESTAMP | |
| `access_token_scopes` | VARCHAR(1000), NULL | |
| `refresh_token_value` | BLOB, NULL | Facebook không cấp refresh token theo luồng thường; X chỉ cấp khi xin scope `offline.access`, mà #9 không xin (chỉ cần đăng nhập), nên hiện luôn NULL |
| `refresh_token_issued_at` | TIMESTAMP, NULL | |
| `created_at` | TIMESTAMP, mặc định thời điểm insert | |

- **Đề yêu cầu** lưu token truy cập. **Đề xuất**: token không bao giờ được log, không trả ra API, không đưa vào export.
- Token được mã hóa AES-GCM trước khi ghi vào `access_token_value` / `refresh_token_value` (đã chốt, Q8), khóa đọc từ `APP_TOKEN_ENCRYPTION_KEY`. Cột vẫn là BLOB nên schema không đổi.
- Liên kết với `users`: `principal_name` = `users.provider_user_id`, `client_registration_id` = `users.provider` viết thường. Không đặt FK vì Spring Security tự insert/xóa bảng này.
- Cột `TIMESTAMP` ở bảng này là theo schema chuẩn (giới hạn năm 2038 của MySQL `TIMESTAMP` không ảnh hưởng vì token sống ngắn); các bảng của app vẫn dùng `DATETIME(6)` UTC.

### `import_batches` (#6, dùng ở #12)

Một dòng cho mỗi lần import **thành công**. Import theo kiểu tất cả hoặc không có gì (đã chốt, Q4): file có dòng lỗi thì trả 422 kèm danh sách lỗi, không ghi gì, nên không có dòng "import lỗi" ở đây.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `file_name` | VARCHAR(255) | NOT NULL | tên file gốc, chỉ để hiển thị (không dùng làm đường dẫn) |
| `uploaded_by` | BIGINT | NULL, FK → `users.id` `ON DELETE SET NULL` | |
| `total_rows` | INT | NOT NULL, CHECK `>= 0` | số dòng dữ liệu |
| `created_posts`, `updated_posts` | INT | NOT NULL, CHECK `>= 0` | bài mới / bài đã có và có dữ liệu thay đổi (Q4: trùng thì cập nhật; dòng giống hệt dữ liệu đang lưu không tính) |
| `snapshots_created` | INT | NOT NULL, CHECK `>= 0` | > 0 khi file có cột số liệu (Q3) |
| `captured_at` | DATETIME(6) | NULL | thời điểm gán cho snapshot của lần import này (một giá trị cho cả file) |
| `stats_refreshed_at` | DATETIME(6) | NULL | listener JMS điền khi đã tính lại thống kê; NULL lâu nghĩa là message chưa được xử lý hoặc đã vào DLQ |

- Ghi `import_batches` cùng transaction với các `posts`/`social_metrics` của file; message `IMPORT_COMPLETED` mang `batchId` và chỉ gửi **sau khi commit** (#12).
- INDEX `(created_at)` cho danh sách import gần đây.

### `metric_update_runs` (#10, hiển thị ở #11)

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `trigger_type` | VARCHAR(20) | NOT NULL, CHECK `SCHEDULED`/`MANUAL`, collation `utf8mb4_0900_bin` | enum `RunTrigger` |
| `triggered_by` | BIGINT | NULL, FK → `users.id` `ON DELETE SET NULL` | chỉ có khi chạy tay |
| `status` | VARCHAR(20) | NOT NULL, CHECK `RUNNING`/`SUCCEEDED`/`PARTIAL`/`FAILED`, collation `utf8mb4_0900_bin` | enum `RunStatus`; `PARTIAL`: một số tài khoản lỗi |
| `started_at` | DATETIME(6) | NOT NULL | cũng là `captured_at` của mọi snapshot tạo ra trong lần chạy |
| `finished_at` | DATETIME(6) | NULL, CHECK `finished_at >= started_at` | NULL khi đang chạy |
| `accounts_total`, `accounts_failed`, `snapshots_created` | INT | NOT NULL, mặc định 0, CHECK `>= 0` | |
| `error_message` | VARCHAR(1000) | NULL | tóm tắt lỗi, không chứa token |

- INDEX `(started_at)`: lấy lần chạy gần nhất.
- "Last updated time" (#11) = `finished_at` của lần chạy `SUCCEEDED`/`PARTIAL` gần nhất; trang hiển thị thêm trạng thái của lần chạy gần nhất (kể cả `FAILED`).
- Mọi snapshot của một lần chạy dùng chung `captured_at = started_at`. Hai lần chạy (định kỳ và chạy tay) có `started_at` khác nhau đến micro giây, nên không đụng `UNIQUE (post_id, captured_at)`. Followers của cùng tài khoản trong một lần chạy có chung `captured_at`, đúng với cách tổng hợp ở quyết định 2.
- App chết khi đang chạy job thì dòng `RUNNING` bị bỏ dở. Lần chạy sau, **ngay sau khi lấy được khóa `shedlock`** và trước khi tạo run mới, đánh dấu các dòng đó `FAILED` ("bị ngắt"), để màn hình không báo "đang chạy" mãi. Không dọn lúc khởi động app: khi chạy nhiều instance, lúc đó instance khác có thể đang chạy job và dòng `RUNNING` của nó bị đánh nhầm; còn lúc đang giữ khóa thì chắc chắn không ai khác đang chạy.

### `SPRING_SESSION`, `SPRING_SESSION_ATTRIBUTES` (#9)

Bảng của Spring Session JDBC (`spring-boot-starter-session-jdbc`). Migration chép nguyên `org/springframework/session/jdbc/schema-mysql.sql` trong jar `spring-session-jdbc` đang dùng (4.1.2 với Boot 4.1.3), không tự viết lại, vì `JdbcIndexedSessionRepository` đọc/ghi đúng tên bảng và cột. Tắt việc Spring Session tự tạo bảng (`spring.session.jdbc.initialize-schema=never`) để Flyway là nơi duy nhất đổi schema.

| Bảng | Cột chính | Ghi chú |
|---|---|---|
| `SPRING_SESSION` | `PRIMARY_ID` CHAR(36) PK, `SESSION_ID` CHAR(36) UNIQUE, `CREATION_TIME`, `LAST_ACCESS_TIME`, `EXPIRY_TIME` (BIGINT, epoch millis), `MAX_INACTIVE_INTERVAL`, `PRINCIPAL_NAME` | INDEX `EXPIRY_TIME` để dọn session hết hạn |
| `SPRING_SESSION_ATTRIBUTES` | `(SESSION_PRIMARY_ID, ATTRIBUTE_NAME)` PK, `ATTRIBUTE_BYTES` BLOB | FK tới `SPRING_SESSION` `ON DELETE CASCADE`; thuộc tính session (SecurityContext, yêu cầu OAuth2 đang chờ) được serialize |

- Tên bảng viết hoa như schema gốc; MySQL trên Linux phân biệt hoa thường ở tên bảng, nên giữ đúng như vậy.
- Spring Session tự xóa session hết hạn theo lịch (`spring.session.jdbc.cleanup-cron`, mặc định mỗi phút).

### `shedlock` (#10)

Bảng của thư viện ShedLock (`JdbcTemplateLockProvider`), theo schema MySQL trong README của ShedLock (đã đối chiếu khi làm #10, ShedLock 7.11.0).

| Cột | Kiểu | Ghi chú |
|---|---|---|
| `name` | VARCHAR(64), PK | tên khóa, ở đây chỉ có `metrics-job` |
| `lock_until` | TIMESTAMP(3) | khóa hết hạn lúc này (`lockAtMostFor`), kể cả khi instance giữ khóa đã chết |
| `locked_at` | TIMESTAMP(3) | |
| `locked_by` | VARCHAR(255) | hostname của instance giữ khóa, để biết ai đang chạy |

- Thời gian lấy theo đồng hồ của MySQL (`usingDbTime()`), không theo đồng hồ từng instance.

### `daily_platform_stats` (#12, đọc ở #13)

Một dòng cho mỗi **ngày theo giờ Việt Nam** và mỗi nền tảng. Số của ngày `D` là trạng thái **tính đến hết ngày `D`**: mỗi bài lấy snapshot mới nhất có `captured_at` trước 00:00 ngày `D+1`, kể cả khi snapshot đó thuộc ngày trước (Q12). likes, shares, comments, followers là số tích lũy, nên ngày không đo được bài nào đó vẫn giữ số gần nhất của bài đó thay vì tụt về 0.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `stat_date` | DATE | PK | ngày theo `Asia/Ho_Chi_Minh` |
| `platform` | VARCHAR(20) | PK, CHECK `FACEBOOK`/`TWITTER`, collation `utf8mb4_0900_bin` | |
| `posts_tracked` | INT | NOT NULL, CHECK `>= 0` | số bài có ít nhất một snapshot tính đến hết ngày |
| `posts_measured` | INT | NOT NULL, CHECK `>= 0` và `<= posts_tracked` | số bài có snapshot **trong chính ngày đó**; nhỏ hơn `posts_tracked` nghĩa là ngày đó đo thiếu (job lỗi một phần) |
| `likes`, `shares`, `comments` | BIGINT | NOT NULL, CHECK `>= 0` | tổng theo bài, mỗi bài lấy snapshot **mới nhất tính đến hết ngày** |
| `followers` | BIGINT | NOT NULL, CHECK `>= 0` | tổng theo **tài khoản** `(platform, account_name)`, mỗi tài khoản lấy giá trị mới nhất tính đến hết ngày (từ snapshot của bất kỳ bài nào của tài khoản đó); không cộng theo bài (quyết định 2) |
| `refreshed_at` | DATETIME(6) | NOT NULL | lần tính gần nhất |

- **Tính lại từ dữ liệu gốc, không cộng dồn**: listener nhận ngày bắt đầu `fromDate`, với mỗi ngày từ `fromDate` tới hôm nay xóa dòng của ngày đó rồi `INSERT … SELECT` lại từ `posts` + `social_metrics`, tất cả trong một transaction. Nhận trùng message thì kết quả vẫn như cũ (idempotent), và listener chạy một luồng (concurrency 1) nên các lần tính không chen nhau.
  - Snapshot mới nhất của mỗi bài trước ranh giới cuối ngày: `max(captured_at)` theo từng bài (MySQL lấy thẳng từ index `UNIQUE (post_id, captured_at)`) rồi đọc đúng dòng đó. Đo trên 1,44 triệu snapshot (2.000 bài × 30 ngày × mỗi giờ): 2,4–2,9 giây mỗi ngày và không tăng theo độ dài lịch sử. Cách ban đầu (`ROW_NUMBER()` trên mọi snapshot trước ranh giới) mất 3,3–10,3 giây và tăng dần; `LATERAL … LIMIT 1` còn chậm hơn (9–10 giây) vì MySQL dựng lại bảng con cho từng bài.
  - Transaction ở READ COMMITTED: ở REPEATABLE READ, `INSERT … SELECT` của MySQL khóa chia sẻ mọi dòng nguồn nó đọc, làm các request ghi `posts` / `social_metrics` cùng lúc bị chặn hoặc deadlock (đã gặp khi chạy test).
- **Ranh giới ngày tính trong Java**: ngày `D` theo giờ Việt Nam là khoảng `[D 00:00, D+1 00:00)` đổi sang UTC từ bean `Clock`, truyền vào câu SQL dạng tham số. Không dùng `CONVERT_TZ(..., 'Asia/Ho_Chi_Minh')` vì cần bảng múi giờ của MySQL, mà image Docker/Testcontainers không chắc đã nạp.
- **Ngày không có dòng** (app tắt cả ngày nên không ai tính lại): không có snapshot mới trong ngày đó, nên số đúng bằng dòng gần nhất trước đó của cùng nền tảng, với `posts_measured` = 0. `/chart-data` (#13) điền theo cách này; trước dòng đầu tiên của nền tảng thì là 0 (chưa có bài nào được đo).
- **"Các ngày bị ảnh hưởng"** (Q5): đổi snapshot ngày `D` làm đổi mọi ngày từ `D` tới hôm nay, nên message chỉ mang `fromDate`:
  - import → ngày của `captured_at` (lúc import, tức hôm nay);
  - job → ngày của `started_at` (hôm nay);
  - sửa/xóa snapshot qua `/metrics` → ngày sớm nhất trong `captured_at` cũ và mới;
  - sửa bài qua `/posts` (đổi `account_name` làm đổi followers theo tài khoản) hoặc xóa bài → ngày của snapshot sớm nhất của bài, đọc trước khi xóa trong cùng transaction.
- Import và job luôn ghi snapshot "bây giờ", nên thường chỉ tính lại một ngày. Chỉ sửa/xóa dữ liệu cũ qua API mới phải tính nhiều ngày (tối đa từ snapshot sớm nhất tới hôm nay, mỗi ngày một câu `INSERT … SELECT`).
