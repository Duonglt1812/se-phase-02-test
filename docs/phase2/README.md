# Cinema Booking API Phase 2

Kho mã nguồn `Duonglt1812/se-phase-02-test` phát triển từ mốc Phase 1 (`4d40ac3`) lên mốc đo cuối kỳ Phase 2 (`cbb42d9`, cập nhật báo cáo tại `07e51f8`). Phase 2 xử lý các điểm nghẽn hiệu năng, lỗ hổng bảo mật, lỗi biên của hợp đồng API và thiếu hụt quan sát đã ghi nhận trong [problem-register.md](problem-register.md).

## Thay đổi chính so với Phase 1

Mã nguồn hiện có 131 file Java chính, 80 class kiểm thử và 15 migration Flyway (`V1` đến `V15`). Bảng dưới tóm tắt năm nhóm thay đổi.

| Nhóm công việc | Mã hạng mục | Thay đổi kỹ thuật chính |
|---|---|---|
| Hiệu năng truy vấn, cache và đường nóng JVM | P1 đến P20 | Chỉ đọc `seat_id` được yêu cầu khi trả `409`. Thêm index `V12`. Cache layout phòng chiếu bất biến. Cài `Persistable<UUID>` và bật `reWriteBatchedInserts=true`. Cân bằng pool Hikari 40 và Tomcat 40. Thêm phân trang keyset. Bật GZIP và cache JSON kèm bản nén sẵn trong `ShowtimeBrowseCache`. Bỏ `ShallowEtagHeaderFilter` trên `/api/showtimes`. Chuyển giữ ghế và thanh toán sang `JdbcClient` CTE. Dùng `BoundedLruCache` chia shard cho `AccountService.get`, `FastBearerTokenResolver` và cache byte tại `/api/me`. Thêm `pre_check` thích ứng trong `UniqueClaim` và bỏ transaction dọn dự phòng khi bên thắng đã bỏ đơn. Bỏ parse JSON và đặt `MAX_PREALLOCATED_VUS = 256` trong `account.js` và `browse.js`. |
| Kiến trúc mô-đun và xử lý tranh chấp ghế | A1 đến A4, C1 đến C5 | Gom quản lý tồn kho ghế về `SeatInventory` trong tầng `business`. Giữ tầng `business` chỉ dùng JDK dưới kiểm soát của `ArchitectureTest`. Cài bốn chiến lược tranh ghế gồm `unique`, `showtime_lock`, `seat_rows` và `single_writer` theo [ADR 0010](../adr/0010-seat-contention-strategies-benchmark-comparison.vi.md). Thêm `AntiHoardingGuard` nguyên tử và guard epoch/TTL cho cache. Bổ sung test deadlock đa luồng. Giữ `expiresAt` thật trong `SeatOccupancy` và xử lý `ShowtimeGone` trong `SeatRowsClaim`. |
| Bảo mật và độ tin cậy thanh toán | S1 đến S7 | Thêm `RateLimitingFilter` và `TokenBucket` trong tầng `config` theo [ADR 0011](../adr/0011-token-bucket-rate-limiting.vi.md). Giảm hạn access JWT xuống `15m`, thêm refresh token xoay vòng `7d` (`V14`) và `TokenBlacklist`. Thêm bảng `payment_transaction` (`V13`) để thanh toán idempotent theo header `Idempotency-Key`. Thêm bảng `audit_log` chỉ nối thêm (`V15`) và hỗ trợ nhiều tài khoản Admin trong cơ sở dữ liệu. Chống giả mạo `X-Forwarded-For`, giới hạn kích thước cache JWT và tắt Swagger ở profile `prod`. Thêm HTTP security headers, kiểm tra giới hạn 72 byte của BCrypt và siết quyền `/actuator`. |
| Sửa lỗi biên và hợp đồng API | B1 đến B9, D1 | Chặn tràn số `basePrice`. Sửa điều kiện `REFUNDED` khi đọc ghế chiếm chỗ. Bắt đúng constraint trùng email. Đồng bộ thứ tự lỗi giữa bản in-memory và PostgreSQL. Tắt multipart resolver để chặn lỗi `500` với `multipart/form-data` thiếu boundary. Trả `application/problem+json` tại `/error`. Tắt ép kiểu scalar sang string trong Jackson. Chặn ký tự NUL (`\u0000`). Xử lý `DateTimeException`, trả `406` với `Accept` không hỗ trợ và đồng bộ đặc tả OpenAPI 3.1. |
| Quan sát, phụ thuộc và CI/CD | O1 đến O4, DEP1, DEP2, OPS1 | Thêm `BookingMetrics` đo riêng query, commit, lock wait, deadlock retry và phản hồi `409`. Xuất log JSON theo định dạng Logstash, dùng Brave cho tracing và hạ mức log `WARN` khi thua cuộc đua ghế. Nâng Spring Boot lên `4.1.2`, Tomcat lên `11.0.27`, Hibernate lên `7.4.13`. Ghim digest base image trong `Dockerfile`, chạy user không phải root và thêm `HEALTHCHECK`. Thống nhất tên image Phase 2 trên `docker-compose.yml` và CI. |

## API bổ sung và cập nhật ở Phase 2

Đặc tả [docs/openapi.json](../openapi.json) hiện có 34 operation, tăng 6 endpoint mới so với 28 endpoint của Phase 1.

| Endpoint mới | Quyền truy cập | Chức năng |
|---|---|---|
| `POST /api/auth/refresh` | Public | Đổi refresh token lấy cặp token mới và xoay vòng refresh token. |
| `POST /api/auth/logout` | Đã đăng nhập | Thu hồi access token hiện tại và family của refresh token. |
| `POST /api/me/password` | Đã đăng nhập | Đổi mật khẩu trực tuyến mà không cần khởi động lại service. |
| `POST /api/admin/accounts` | Admin | Tạo thêm tài khoản Admin và ghi nhận vào `audit_log`. |
| `GET /api/admin/accounts` | Admin | Liệt kê danh sách tài khoản theo trang. |
| `GET /api/admin/audit-logs` | Admin | Truy vấn nhật ký thao tác Admin theo trang và bộ lọc. |

Ba nhóm cập nhật áp dụng trên các endpoint đã có từ Phase 1.

- `POST /api/bookings/{id}/payment` hỗ trợ header `Idempotency-Key` tùy chọn dài 1 đến 128 ký tự để gọi lại an toàn và tránh tạo giao dịch trùng.
- Năm endpoint danh sách gồm `/api/movies`, `/api/cinemas`, `/api/bookings`, `/api/admin/accounts` và `/api/admin/audit-logs` trả kèm bốn header phân trang `X-Total-Count`, `X-Page`, `X-Page-Size` và `X-Total-Pages`.
- `GET /api/showtimes` trả `ETag` cùng `Cache-Control` và hỗ trợ `304 Not Modified`.

## Kết quả kiểm thử hiệu năng

Hai phiên đo độc lập trên Kaggle CPU notebook (`n = 2`, Run 1 và Run 2) chạy tại commit `cbb42d9` ngày 2026-12-20 với 31 step đo mỗi phiên. Bảng dưới đối chiếu step cao nhất còn giữ được giữa Phase 1 (`4d40ac3`) và Phase 2 (`cbb42d9`). Chi tiết từng step, telemetry, kế hoạch `EXPLAIN (ANALYZE, BUFFERS)` và bảng `pg_stat_wal` nằm trong [loadtest-phase2.md](loadtest-phase2.md).

![Tóm tắt kết quả kiểm thử Phase 2](loadtest-phase2/summary.png)

| Scenario | Phase 1 giữ được, it/s (R1 / R2) | Phase 2 giữ được, it/s (R1 / R2) | Thay đổi nổi bật ở Phase 2 |
|---|---:|---:|---|
| account | 1,200 / 1,200 | 1,200 / 800 | p95 tại 1,200 it/s giảm từ 177.36 / 96.61 ms xuống 3.89 / 5.01 ms. Run 2 rơi 3 iteration tại 1,200 it/s khi `vus_max` nhích từ 256 lên 257. |
| browse | 400 / 400 | 800 / 800 | Thông lượng tăng 2.00x (1,600 RPS). p95 tại 800 it/s giảm từ 2,060.38 / 1,920.25 ms xuống 8.84 / 6.93 ms. |
| book | 50 / none | 75 / 75 | Đạt 150 RPS ở cả hai phiên và 100.00% check trên cả 6 step. Giới hạn ở 100 it/s là độ trễ `wal_sync` trên đĩa Kaggle. |
| contention | 200 / 400 | 800 / 800 | Tăng 4.00x so với Run 1 và 2.00x so với Run 2. Cơ chế `pre_check` giảm hơn 99% số transaction rollback. |
| race | 200 / 300 | 800 / 800 | Tăng 4.00x so với Run 1 và 2.67x so với Run 2. Đạt 0 ghế trùng, 0 deadlock và 0 `busy 409` trên cả 28 step `contention` và `race`. |

Số liệu tổng ở bảng trên chịu tác động đồng thời từ mã nguồn Phase 2, PostgreSQL 16.16, Spring Boot 4.1.2, các cờ JVM, pool 40/40 và cấu hình k6 khi tắt bốn cờ bảo vệ mặc định trong lúc đo tải. Đối chiếu chi tiết với baseline nằm trong [loadtest-baseline.vi.md](../loadtest-baseline.vi.md).

## Cấu hình mới và cách chạy

Khởi động service và PostgreSQL 17 bằng Docker Compose. File `docker-compose.yml` dùng image mặc định `ghcr.io/duonglt1812/se-phase-02-test:latest` và tự chạy migration `V1` đến `V15` khi khởi động.

```bash
cp .env.example .env
docker compose up --build
```

Bảng dưới liệt kê các biến môi trường chính mới thêm hoặc đổi mặc định trong `src/main/resources/application.yml`.

| Biến môi trường | Mặc định | Mục đích |
|---|---|---|
| `SEAT_INVENTORY_STRATEGY` | `unique` | Chọn chiến lược tranh ghế gồm `unique`, `showtime_lock`, `seat_rows` hoặc `single_writer`. |
| `JWT_ACCESS_TOKEN_TTL` | `15m` | Thời hạn của access JWT. |
| `JWT_REFRESH_TOKEN_TTL` | `7d` | Thời hạn của refresh token xoay vòng. |
| `RATE_LIMIT_ENABLED` | `true` | Bật hoặc tắt `RateLimitingFilter`. |
| `ANTI_HOARDING_ENABLED` | `true` | Bật hoặc tắt `AntiHoardingGuard`. |
| `SWAGGER_ENABLED` | `true` | Bật hoặc tắt Swagger UI và `/v3/api-docs`. Profile `prod` đặt mặc định `false`. |
| `HIKARI_MAX_POOL_SIZE` | `40` | Số kết nối tối đa của HikariCP (`HIKARI_MIN_IDLE` cũng mặc định `40`). |
| `TOMCAT_MAX_THREADS` | `40` | Số thread tối đa của Tomcat (`TOMCAT_MIN_SPARE_THREADS` cũng mặc định `40`). |
| `TRACING_SAMPLING_PROBABILITY` | `0.1` | Tỷ lệ lấy mẫu trace mới của Brave. |
| `HTTP_ACCESS_LOG_LEVEL` | `WARN` | Mức log truy cập HTTP trong `TraceResponseHeaderFilter`. |

## Kiểm thử và CI/CD

Chạy toàn bộ bộ kiểm thử local bằng Maven Wrapper (cần Docker cho Testcontainers).

```bash
./mvnw verify
```

Bộ test gồm 80 class kiểm thử: unit test cho tầng `business`, integration test trên PostgreSQL thật qua Testcontainers, `ArchitectureTest` bằng ArchUnit, `OpenApiContractTest` kiểm tra khớp với `docs/openapi.json` và nhóm test E2E cho concurrency lẫn vòng đời đặt vé.

Kho có hai workflow GitHub Actions.

- [ci.yml](../../.github/workflows/ci.yml) chạy `python3 loadtest/test_loadtest.py`, chạy `./mvnw -B verify` và build rồi push Docker image lên GHCR khi push vào `main`.
- [phase2-checks.yml](../../.github/workflows/phase2-checks.yml) chạy thêm Gitleaks trên toàn bộ lịch sử Git, Trivy quét filesystem và Docker image ở mức `CRITICAL,HIGH`, Newman kiểm tra luồng nghiệp vụ, Nuclei DAST, Schemathesis và Locust smoke test cho cả năm scenario (kèm kiểm tra SQL 0 ghế đặt trùng). Trong workflow này, `Schemathesis --checks not_a_server_error` là gate bắt buộc. Hai bước `Newman, known bugs (report only)` và `Schemathesis, every check (report only)` hiện đặt `continue-on-error: true`.

## Giới hạn hiện tại

- Phép đo Kaggle mới có kích thước mẫu `n = 2`. Kho chưa có ablation test chạy riêng mã Phase 1 trên PostgreSQL 16.16 và pool 40/40 để tách phần cải thiện do mã ứng dụng khỏi phần do hạ tầng và cờ runtime.
- Báo cáo Kaggle mới chạy cho chiến lược mặc định `SEAT_INVENTORY_STRATEGY=unique`. Ba chiến lược `showtime_lock`, `seat_rows` và `single_writer` chưa được đo đối chứng trên Kaggle.
- Hai kịch bản `loadtest/k6/contention.js` và `loadtest/k6/race.js` chưa đặt trần `MAX_PREALLOCATED_VUS` như `account.js` và `browse.js`.
- Chưa triển khai đa instance kèm failover trên môi trường staging (mục `O2`), chưa có soak test nhiều giờ và chưa đo tải hỗn hợp giữa nhiều workflow.

## Tài liệu liên quan

| Tài liệu | Nội dung |
|---|---|
| [loadtest-phase2.md](loadtest-phase2.md) | Báo cáo kiểm thử hiệu năng Phase 2 trên Kaggle (`n = 2`), bằng chứng SQL/WAL và đối chiếu Phase 1. |
| [problem-register.md](problem-register.md) | Danh sách vấn đề, bằng chứng gốc và mức độ ưu tiên của Phase 2. |
| [docs/openapi.json](../openapi.json) | Đặc tả OpenAPI 3.1 của toàn bộ 34 operation. |
| [docs/adr/](../adr/) | 11 quyết định kiến trúc dạng song ngữ Anh và Việt. |
| [docs/loadtest-baseline.vi.md](../loadtest-baseline.vi.md) | Kết quả đo baseline của Phase 1 tại commit `4d40ac3`. |
| [loadtest/README.vi.md](../../loadtest/README.vi.md) | Hướng dẫn kịch bản k6, dữ liệu seed và chạy lại trên máy hoặc Kaggle. |
