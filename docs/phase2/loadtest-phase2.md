# Kết quả kiểm thử hiệu năng Phase 2 trên Kaggle

Notebook Kaggle CPU [duongtung1812/kiem-thu-performance-ktpm](https://www.kaggle.com/code/duongtung1812/kiem-thu-performance-ktpm) chạy hai phiên độc lập tại commit `cbb42d9` trên nhánh `main` của kho `Duonglt1812/se-phase-02-test` ngày 2026-12-20. Cả hai phiên (`n = 2`, Run 1 và Run 2) hoàn thành đủ năm scenario với 31 step đo mỗi phiên. Output thô nằm ngoài Git; kho mã nguồn chỉ lưu báo cáo này và sáu biểu đồ PNG vẽ chồng hai lần chạy trong `docs/phase2/loadtest-phase2/`. Báo cáo đối chiếu bộ kết quả Phase 2 với Phase 1 baseline tại commit `4d40ac3` (`n = 2`, Run 1 và Run 2) trong [loadtest-baseline.vi.md](../loadtest-baseline.vi.md).

## Tóm tắt

![Tóm tắt kết quả kiểm thử Phase 2: step cao nhất còn giữ được của hai lần chạy và năm scenario](loadtest-phase2/summary.png)

| Scenario | Phase 1 giữ được, it/s (R1 / R2) | Phase 2 giữ được, it/s (R1 / R2) | Tăng tuyệt đối (it/s và RPS) | Tăng % và hệ số gấp | Hỏng đầu tiên (P1 lên P2, it/s) | Nguyên nhân ở step hỏng đầu tiên của Phase 2 |
|---|---:|---:|---:|---:|---:|---|
| account | 1,200 / 1,200 | 1,200 / 800 | 0 / -400 it/s (0 / -400 RPS); giảm p95 tại 1,200 xuống 3.89 / 5.01 ms | 0.00% / -33.33% (1.00x / 0.67x); giảm p95 tại 1,200 đạt -94.81% đến -97.81% | 1,600 / 1,600 lên 1,600 / 1,200 | Run 1 rơi 380 iteration ở 1,600 it/s (p95 45.83 ms, Java CPU 67.56%, Tomcat đỉnh 3/40). Run 2 rơi 3 iteration ở 1,200 it/s khi `vus_max` nhích từ 256 lên 257 (p95 5.01 ms, Java CPU 52.51%, Tomcat đỉnh 3/40). |
| browse | 400 / 400 | 800 / 800 | +400 it/s (+800 RPS) | +100.00% (2.00x) | 600 / 600 lên 1,200 / 1,200 (+600 it/s, +100.00%) | Rơi 1,033 / 170 iteration ở 1,200 it/s với p95 90.20 / 51.06 ms, `vus_max` 319 / 270, Java CPU 128.65% / 117.70%, k6 CPU 75.87% / 71.95%, Tomcat đỉnh 4 / 2 trên 40. |
| book | 50 / none | 75 / 75 | +25 it/s (+50 RPS) so với R1; từ none lên 75 it/s so với R2 | +50.00% (1.50x) so với R1 | 75 / 50 lên 100 / 100 (+25 / +50 it/s, +33.33% / +100.00%) | Rơi 31 / 23 iteration do đồng bộ WAL trên đĩa ảo Kaggle (`iowait` 18.48% / 17.71%, commit trung bình 3.196 / 3.089 ms); p95 đạt 7.37 / 7.31 ms và 100.00% check đạt. |
| contention | 200 / 400 | 800 / 800 | +600 it/s so với R1; +400 it/s so với R2 | +300.00% (4.00x) so với R1; +100.00% (2.00x) so với R2 | 300 / 600 lên 1,200 / 1,200 (+900 / +600 it/s, 4.00x / 2.00x) | Vượt p95 ở 1,200 it/s (467.44 / 474.66 ms, `http_req_waiting` p95 453.32 / 462.94 ms, 0 / 0 dropped) dù p50 chỉ 1.47 / 1.30 ms, Java CPU 81.26% / 75.88%, PostgreSQL CPU 31.39% / 29.80%, Tomcat đỉnh 4 / 5 trên 40, rollback chỉ 140 / 124; k6 trên core 0 có các đợt 93% đến 98% khi khởi tạo 1,200 VU |
| race | 200 / 300 | 800 / 800 | +600 it/s so với R1; +500 it/s so với R2 | +300.00% (4.00x) so với R1; +166.67% (2.67x) so với R2 | 300 / 400 lên 1,200 / 1,200 (+900 / +800 it/s, 4.00x / 3.00x) | Vượt p95 và rơi iteration ở 1,200 it/s (609.56 / 736.20 ms, 196 / 93 dropped, 0 / 0 `busy 409`), trung bình 1.04 / 1.04 backend PostgreSQL chờ Lock, Tomcat 23 / 36 trên 40 và 22,469 / 21,632 rollback |

Bốn trên năm scenario giữ cùng một ngưỡng thông lượng bền vững ở cả hai lần chạy: `browse` 800 it/s (1,600.0 RPS, gấp 2.00x Phase 1), `book` 75 it/s (150.0 RPS, +50.00% so với Phase 1 Run 1 và đạt 100.00% check trên cả 6 step), `contention` 800 it/s (4.00x Run 1 và 2.00x Run 2) và `race` 800 it/s (4.00x Run 1 và 2.67x Run 2). Ở `account`, Run 1 giữ 1,200 it/s (p95 3.89 ms), còn Run 2 dừng ở 800 it/s vì rơi 3 iteration tại 1,200 it/s dù p95 chỉ 5.01 ms. Cả 28 step `contention` (14 step) và `race` (14 step) trên hai phiên đều qua kiểm tra SQL với 0 ghế trùng, 0 deadlock và 0 phản hồi `busy 409`. Trên toàn bộ 24 mức tốc độ chung với Phase 1 baseline, cả Run 1 và Run 2 của Phase 2 đều cho p95 thấp hơn mọi lần chạy Phase 1 ở 24/24 mức (giảm từ -3.38% đến -99.95%; tại `contention` 400 it/s nhanh hơn 26.8x đến 27.0x so với Phase 1 Run 2 và 2,036.3x đến 2,049.5x so với Phase 1 Run 1). Các con số thông lượng tổng ở đây là kết quả gộp giữa mã nguồn Phase 2, nâng cấp PostgreSQL 16.16, Spring Boot 4.1.2, cờ JVM, pool 40/40 và thay đổi cấu hình k6 dưới chế độ đo tắt bốn cờ bảo vệ mặc định (`RATE_LIMIT_ENABLED`, `ANTI_HOARDING_ENABLED`, `TRACING_SAMPLING_PROBABILITY`, `HTTP_ACCESS_LOG_LEVEL`); không nên xem là tác động tách riêng của mã ứng dụng hay năng lực dưới cấu hình sản phẩm mặc định.

## Output nhận được ở Phase 2

Hai lần chạy ghi hai bộ output độc lập vào thư mục `results/` của Kaggle, mỗi bộ gồm 31 step có đo (`account` 7, `browse` 7, `book` 3, `contention` 7, `race` 7), 5 thư mục `warmup` và 4 thư mục `login`.

| Thành phần trong `results/` | Quy mô trên hai lần chạy (Run 1 và Run 2) | Vai trò trong báo cáo |
|---|---|---|
| `env.txt` | 2 file (105 dòng mỗi file) ghi commit `cbb42d9`, CPU `Intel Xeon @ 2.20 GHz`, affinity CPU 0 và 1 đến 3, cờ JVM, tham số PostgreSQL 16.16 và cờ runtime | Xác minh phần cứng và cấu hình nhất quán giữa hai phiên |
| `phase2-evidence.txt` | 2 file (347 dòng mỗi file) gồm bảng `pg_stat_wal`, `cinema.booking.db.commit`, bảng phân tách truy vấn giữ ghế và xung đột theo step, metric Actuator O1 và 3 kế hoạch `EXPLAIN (ANALYZE, BUFFERS)` | Bằng chứng cho các tối ưu SQL, cache, pre-check, WAL và observability |
| `app.log` | 2 file, mỗi file gồm 48 dòng JSON thuần lúc khởi động (48 INFO, 0 WARN, 0 ERROR); không phát sinh cảnh báo JDBC hay lỗi ứng dụng qua 62 step | Xác nhận ứng dụng không ghi lỗi hay cảnh báo khi chạy tải |
| `<scenario>/<rate>/summary.json` | 62 file JSON (31 ở mỗi phiên) lưu phân vị độ trễ, throughput, check, dropped, `vus_max`, thời gian kết nối và bộ đếm `409` của k6 | Đầu vào cho `report.py` và `charts.py` |
| `<scenario>/<rate>/telemetry.csv` | 62 file CSV lấy mẫu mỗi giây CPU Java, PostgreSQL, k6, `iowait`, Hikari, Tomcat busy, GC pause và wait của PostgreSQL | Xác định tầng quá tải đầu tiên ở mỗi step |
| `<scenario>/<rate>/statements.csv` | 62 file CSV ghi tối đa 20 câu SQL có tổng thời gian cao nhất từ `pg_stat_statements` | Đo thay đổi chi phí SQL trên đường nóng |
| `<scenario>/<rate>/database.json` | 62 file JSON ghi hiệu số `deadlocks` và `rollbacks` của PostgreSQL | Kiểm chứng 0 deadlock và đếm rollback theo step |
| `<scenario>/<rate>/phase2_metrics.json` | 62 file JSON ghi hiệu số `cinema.booking.db.commit`, `pg_stat_wal`, bộ đếm `db_query_hold` và `http_conflicts` | Đo tác động của `pre_check`, nhóm commit và I/O ghi WAL |
| `<scenario>/<rate>/verification.txt` | 28 file (14 ở mỗi phiên) đối chiếu HTTP `201`, abandon và `409` với bảng `booked_seat` | Chứng minh không có ghế đặt trùng trên cả hai phiên |
| `charts/*.png` | 6 file PNG vẽ chồng `phase2-run1` và `phase2-run2` qua `loadtest/charts.py` trong `docs/phase2/loadtest-phase2/` | Hiển thị trực quan biên dao động giữa hai lần chạy Phase 2 |

## Môi trường và phương pháp đo

Giao thức đo giữ nguyên [ADR 0003](../adr/0003-load-test-on-kaggle-without-docker.vi.md) và [ADR 0007](../adr/0007-capacity-baseline-by-stepped-arrival-rate-runs.vi.md). Mỗi scenario chạy warm-up 50 it/s không đo, chạy các step 60 giây từ 50 đến tối đa 6,400 it/s theo bội số 2, rồi chạy thêm một step ở điểm giữa sau step hỏng đầu tiên. Một step bị tính `broke` khi p95 vượt 200 ms, lỗi ngoài dự kiến trên 1%, check dưới 99%, có dropped iteration hoặc tốc độ đạt dưới 95% mục tiêu.

| Hạng mục | Phase 1 baseline (`4d40ac3`, n = 2) | Phase 2 (`cbb42d9`, Run 1 và Run 2) |
|---|---|---|
| Commit mã nguồn | `4d40ac3add0fa3f8d26e8a2ac8cc4ef5fa138e45` | `cbb42d90877d225aa062147c185ab4f2e7b2effa` |
| CPU phần cứng | 4 CPU, Intel Xeon @ 2.20 GHz, 31 GiB RAM | 4 CPU, Intel Xeon @ 2.20 GHz, 31 GiB RAM (L3 55 MiB) trên cả hai phiên |
| CPU affinity | CPU 0 k6; CPU 1 đến 3 app và PostgreSQL | CPU 0 k6; CPU 1 đến 3 app và PostgreSQL |
| Runtime và stack | OpenJDK 21.0.12.1, không JVM flag, Spring Boot 4.0.x | OpenJDK 21.0.12.1, 4 JVM flag (`-Xms1g`, `-Xmx1g`, `+AlwaysPreTouch`, `MaxGCPauseMillis=20`), Spring Boot 4.1.2, Tomcat 11.0.27, Hibernate 7.4.13.Final |
| Cơ sở dữ liệu | PostgreSQL 14.24 mặc định | PostgreSQL 16.16 tinh chỉnh WAL và buffer, bật `reWriteBatchedInserts=true` |
| Pool và thread | Hikari 10, Tomcat 200 | Hikari 40, Tomcat 40 |
| Kịch bản k6 | Parse JSON ở 5 scenario; `preAllocatedVUs` tới 2,000 | Bỏ parse JSON ở `account.js` và `browse.js` (`responseType: 'none'`), giới hạn `MAX_PREALLOCATED_VUS = 256` ở `account.js` và `browse.js`, cập nhật `SLOT_OFFSET` theo `book_slot_span`; `contention.js` và `race.js` chưa đặt trần `preAllocatedVUs` |
| Chiến lược ghế và cờ runtime | Mặc định Phase 1, chưa có rate limit, anti-hoarding hay tracing | `SEAT_INVENTORY_STRATEGY=unique`, tắt rate limit và anti-hoarding, tracing `0.0`, log `WARN`, Hibernate JDBC error `ERROR` |

<details>
<summary>Metadata của hai phiên Phase 2 trong env.txt và app.log</summary>

| Mục | Phase 2 Run 1 | Phase 2 Run 2 |
|---|---|---|
| Kernel Kaggle | `duongtung1812/kiem-thu-performance-ktpm` | `duongtung1812/kiem-thu-performance-ktpm` |
| Thời điểm sẵn sàng của service | `2026-12-20 12:41:57 UTC` (khởi động sau `16.662 s`) | `2026-12-20 13:26:12 UTC` (khởi động sau `18.03 s`) |
| Thời điểm ghi `env.txt` | `2026-12-20 13:24:05 UTC` | `2026-12-20 14:08:08 UTC` |
| Tham số chạy | `GIT_REF=main`, `SCENARIO=all`, `START_RATE=50`, `MAX_RATE=6400`, `DURATION=60s` | Giống Run 1 |
| Cấu hình PostgreSQL | `max_connections=100`, `shared_buffers=1GB`, `effective_cache_size=4GB`, `work_mem=16MB`, `random_page_cost=1.1`, `wal_writer_delay=50ms`, `commit_delay=100`, `commit_siblings=3`, `checkpoint_completion_target=0.9`, `track_io_timing=on`, `track_wal_io_timing=on` | Giống Run 1 |
| Thống kê `app.log` | 48 dòng JSON (48 INFO, 0 WARN, 0 ERROR) | 48 dòng JSON (48 INFO, 0 WARN, 0 ERROR) |

</details>

## Kết quả chi tiết theo từng scenario

### Account

![Biểu đồ chồng của scenario account trên hai lần chạy Phase 2](loadtest-phase2/account.png)

| Run | Mục tiêu it/s | Đạt it/s | RPS | p50 ms | p95 ms | p99 ms | Lỗi | Checks | Dropped | Busy 409 | Kết quả |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| Run 1 | 50 | 50.0 | 50.0 | 1.14 | 1.66 | 3.23 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 100 | 100.0 | 100.0 | 0.92 | 1.38 | 2.48 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 200 | 200.0 | 200.0 | 0.82 | 1.22 | 2.56 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 400 | 400.0 | 400.0 | 0.70 | 1.13 | 3.00 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 800 | 800.0 | 800.0 | 0.57 | 1.53 | 5.37 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 1,200 | 1,200.0 | 1,200.0 | 0.62 | 3.89 | 13.17 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 1,600 | 1,593.7 | 1,593.7 | 0.63 | 45.83 | 92.69 | 0.00% | 100.00% | 380 | 0 | broke: dropped iterations |
| Run 2 | 50 | 50.0 | 50.0 | 1.12 | 1.57 | 2.84 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 100 | 100.0 | 100.0 | 0.93 | 1.36 | 2.56 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 200 | 200.0 | 200.0 | 0.83 | 1.25 | 2.46 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 400 | 400.0 | 400.0 | 0.66 | 1.10 | 3.04 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 800 | 800.0 | 800.0 | 0.56 | 1.78 | 7.54 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 1,200 | 1,200.0 | 1,200.0 | 0.61 | 5.01 | 64.02 | 0.00% | 100.00% | 3 | 0 | broke: dropped iterations |
| Run 2 | 1,600 | 1,595.6 | 1,595.6 | 0.59 | 45.24 | 112.20 | 0.00% | 100.00% | 264 | 0 | broke: dropped iterations |

| Đối chiếu Phase 1 và Phase 2 (account) | Phase 1 (R1 / R2) | Phase 2 (R1 / R2) | Thay đổi của Phase 2 so với Phase 1 |
|---|---:|---:|---|
| Max held (it/s) | 1,200 / 1,200 | 1,200 / 800 | 0 / -400 it/s (0.00% / -33.33%, 1.00x / 0.67x) |
| First broke (it/s) | 1,600 / 1,600 | 1,600 / 1,200 | 0 / -400 it/s (0.00% / -25.00%, 1.00x / 0.75x) |
| Peak achieved (it/s) | 1,593.2 / 1,596.2 | 1,593.7 / 1,595.6 | +0.5 đến +2.4 it/s so với R1; -2.5 đến -0.6 it/s so với R2 (1.00x) |
| p95 tại 1,200 it/s (ms) | 177.36 / 96.61 | 3.89 / 5.01 | Giảm 173.47 / 172.35 ms (-97.81% / -97.18%, 45.6x / 35.4x) so với R1; giảm 92.72 / 91.60 ms (-95.97% / -94.81%, 24.8x / 19.3x) so với R2 |
| p95 tại 1,600 it/s (ms) | 734.29 / 706.20 | 45.83 / 45.24 | Giảm 688.46 / 689.05 ms (-93.76% / -93.84%, 16.0x / 16.2x) so với R1; giảm 660.37 / 660.96 ms (-93.51% / -93.59%, 15.4x / 15.6x) so với R2 |
| Java CPU % tại 1,600 it/s | 129.97 / 135.06 | 67.56 / 66.70 | Giảm 62.41 / 63.27 đ% (-48.02% / -48.68%) so với R1; giảm 67.50 / 68.36 đ% (-49.98% / -50.62%) so với R2 |
| PostgreSQL CPU % tại 1,600 it/s | 41.35 / 36.83 | 0.69 / 0.61 | Giảm 40.66 / 40.74 đ% (-98.33% / -98.53%) so với R1; giảm 36.14 / 36.22 đ% (-98.12% / -98.35%) so với R2 |
| Truy vấn `account` tại 1,600 it/s | 95,591 / 95,774 lần (2,123 / 1,847 ms) | 2,000 / 1,938 lần (50 / 45 ms) | Giảm 97.91% đến 97.98% số lần gọi và giảm 97.29% đến 97.88% thời gian DB; xóa 100% `BEGIN READ ONLY` |

Cache đọc tài khoản trên `BoundedLruCache` chia shard (cache hit 97.99% ở Run 1 và 97.98% ở Run 2 tại 1,200 it/s, chỉ còn 1,445 và 1,455 truy vấn DB), cùng đường nóng JWT gọn nhẹ và cache phản hồi byte tại `AccountController.me`, giảm p95 tại 1,200 it/s từ 177.36 ms và 96.61 ms xuống 3.89 ms và 5.01 ms. Giới hạn `MAX_PREALLOCATED_VUS = 256` trong `account.js` giữ `vus_max` ở mức 256 / 257 (1,200 it/s) và 270 / 271 (1,600 it/s), nên kết nối TCP được tái sử dụng (`http_req_connecting` p99 là 0.00 ms ở cả hai mốc). Tuy nhiên, chính trần 256 VU làm xuất hiện dropped iteration khi có nhịp trễ ngắn lúc khởi động step: ở Run 2 tại 1,200 it/s, `t=0` ghi k6 CPU 83.2% và `vus_max` tăng lên 257, rơi đúng 3 iteration (0.004% lưu lượng) nên `report.py` đánh dấu `broke` dù p95 chỉ 5.01 ms, Java CPU 52.51% và Tomcat đỉnh chỉ 3 trên 40 thread. Tại 1,600 it/s, p95 chỉ 45.83 ms và 45.24 ms (thấp hơn Phase 1 từ 93.51% đến 93.84%), cache hit đạt 97.91% và 97.98%, Java CPU 67.56% và 66.70%, PostgreSQL CPU dưới 0.7%, Hikari pending 0 và Tomcat đỉnh 3, nhưng 380 và 264 iteration bị rơi khi k6 phải cấp thêm VU ngoài mức 256 (`connecting` đỉnh 197.83 / 107.47 ms).

| Telemetry tại 1,600 it/s | Run 1 | Run 2 |
|---|---:|---:|
| Java CPU % | 67.56 | 66.70 |
| PostgreSQL CPU % | 0.69 | 0.61 |
| k6 CPU % | 55.72 | 54.46 |
| iowait % | 0.03 | 0.03 |
| Hikari active / pending đỉnh / acquire ms | 0.00 / 0 / 0.04 | 0.00 / 0 / 0.03 |
| Thread Tomcat bận, đỉnh | 3 | 3 |
| Tổng GC pause ms | 51 | 64 |
| Wait của PostgreSQL (CPU / Lock / LWLock / IO / khác) | 0.00 / 0.00 / 0.00 / 0.00 / 0.00 | 0.00 / 0.00 / 0.00 / 0.00 / 0.00 |
| Deadlock / rollback | 0 / 0 | 0 / 0 |

<details>
<summary>Các câu SQL tốn nhất của account tại 1,600 it/s</summary>

| Run | Số lần gọi | Tổng ms | Trung bình ms | Đoạn truy vấn đã chuẩn hóa |
|---|---:|---:|---:|---|
| Run 1 | 2,000 | 50 | 0.025 | `select id, email, password_hash, full_name, role from account where id = $1` |
| Run 2 | 1,938 | 45 | 0.023 | `select id, email, password_hash, full_name, role from account where id = $1` |

</details>

### Browse

![Biểu đồ chồng của scenario browse trên hai lần chạy Phase 2](loadtest-phase2/browse.png)

| Run | Mục tiêu it/s | Đạt it/s | RPS | p50 ms | p95 ms | p99 ms | Lỗi | Checks | Dropped | Busy 409 | Kết quả |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| Run 1 | 50 | 50.0 | 100.0 | 1.22 | 1.69 | 2.96 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 100 | 100.0 | 200.0 | 1.13 | 1.55 | 2.87 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 200 | 200.0 | 400.0 | 1.07 | 1.59 | 3.45 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 400 | 400.0 | 800.0 | 0.95 | 2.10 | 4.85 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 800 | 800.0 | 1,600.0 | 0.92 | 8.84 | 51.36 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 1,200 | 1,182.8 | 2,365.5 | 1.24 | 90.20 | 156.77 | 0.00% | 100.00% | 1,033 | 0 | broke: dropped iterations |
| Run 1 | 1,600 | 1,477.9 | 2,955.8 | 21.22 | 171.53 | 275.92 | 0.00% | 100.00% | 7,329 | 0 | broke: dropped iterations, achieved < 95% of target |
| Run 2 | 50 | 50.0 | 100.0 | 1.17 | 1.58 | 2.95 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 100 | 100.0 | 200.0 | 1.12 | 1.48 | 2.97 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 200 | 200.0 | 400.0 | 1.01 | 1.43 | 3.07 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 400 | 400.0 | 800.0 | 0.92 | 2.15 | 4.29 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 800 | 800.0 | 1,600.0 | 0.89 | 6.93 | 47.20 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 1,200 | 1,197.2 | 2,394.4 | 0.92 | 51.06 | 84.97 | 0.00% | 100.00% | 170 | 0 | broke: dropped iterations |
| Run 2 | 1,600 | 1,505.2 | 3,010.4 | 18.00 | 156.08 | 236.04 | 0.00% | 100.00% | 5,696 | 0 | broke: dropped iterations, achieved < 95% of target |

| Đối chiếu Phase 1 và Phase 2 (browse) | Phase 1 (R1 / R2) | Phase 2 (R1 / R2) | Thay đổi của Phase 2 so với Phase 1 |
|---|---:|---:|---|
| Max held (it/s và RPS) | 400 / 400 (800.2 / 800.1 RPS) | 800 / 800 (1,600.0 / 1,600.0 RPS) | +400 it/s (+800 RPS), tăng +100.00% (2.00x) trên cả hai phiên |
| First broke (it/s) | 600 / 600 | 1,200 / 1,200 | +600 it/s (+100.00%, 2.00x) |
| Peak achieved (it/s) | 426.6 / 433.7 (853.2 / 867.3 RPS) | 1,477.9 / 1,505.2 (2,955.8 / 3,010.4 RPS) | +1,051.3 / +1,078.6 it/s (3.46x / 3.53x) so với R1; +1,044.2 / +1,071.5 it/s (3.41x / 3.47x) so với R2 |
| p50 tại 400 it/s (ms) | 48.88 / 38.50 | 0.95 / 0.92 | Giảm 47.93 / 47.96 ms (-98.06% / -98.12%, 51.5x / 53.1x) so với R1; giảm 37.55 / 37.58 ms (-97.53% / -97.61%) so với R2 |
| p95 tại 400 it/s (ms) | 131.54 / 128.44 | 2.10 / 2.15 | Giảm 129.44 / 129.39 ms (-98.40% / -98.37%) so với R1; giảm 126.34 / 126.29 ms (-98.36% / -98.33%) so với R2 |
| p95 tại 800 it/s (ms) | 2,060.38 / 1,920.25 | 8.84 / 6.93 | Giảm 2,051.54 / 2,053.45 ms (-99.57% / -99.66%, 233.1x / 297.3x) so với R1; giảm 1,911.41 / 1,913.32 ms (-99.54% / -99.64%, 217.2x / 277.1x) so với R2 |
| Tốc độ đạt tại 800 it/s | 426.6 / 433.7 it/s (22,350 / 21,823 dropped) | 800.0 / 800.0 it/s (0 / 0 dropped) | +373.4 / +366.3 it/s (+87.53% / +84.46%) và giảm 100.00% dropped |
| Truy vấn bảng `seat` và `showtime` | 16,186 / 15,715 ms tại 600 it/s (top 3 SQL) | 4 / 4 ms (`showtime`) tại 800 it/s; `seat` bằng 0 ms | Sau khi cache loại bỏ `seat` và giữ `showtime` ở mức nạp đầu step, truy vấn nóng còn lại duy nhất là `booked_seat` (519 / 499 ms tại 800 it/s), thấp hơn 96.79% / 96.82% so với top 3 SQL của Phase 1 ở 600 it/s |

Browse giữ chắc 800 it/s (1,600.0 RPS, p95 là 8.84 ms ở Run 1 và 6.93 ms ở Run 2), gấp 2.00x giới hạn 400 it/s của Phase 1. Tại 400 it/s, p95 giảm từ 131.54 ms và 128.44 ms xuống 2.10 ms và 2.15 ms (-98.33% đến -98.40%). Tầng cache của Phase 2 (cache layout phòng chiếu, danh sách suất chiếu kèm bản nén GZIP sẵn trong `ShowtimeBrowseCache`, `ETag`/`Cache-Control` và mẫu JSON byte cho sơ đồ ghế) loại bỏ toàn bộ truy vấn `seat` và giữ truy vấn `showtime` ở mức 120 đến 127 lần nạp đầu step (4 đến 7 ms). Ở 1,200 it/s, `booked_seat` chạy 70,967 và 71,832 lần trong 750 ms và 664 ms (0.011 / 0.009 ms mỗi lần), Java CPU 128.65% và 117.70%, Tomcat đỉnh 4 và 2 trên 40, và p95 giữ ở 90.20 ms và 51.06 ms (`http_req_connecting` p99 là 0.00 ms). Step hỏng vì k6 rơi 1,033 và 170 iteration khi vượt trần 256 VU (`vus_max` đạt 319 và 270) và k6 dùng 75.87% / 71.95% trên core đơn.

| Telemetry tại 1,200 it/s | Run 1 | Run 2 |
|---|---:|---:|
| Java CPU % | 128.65 | 117.70 |
| PostgreSQL CPU % | 25.27 | 23.32 |
| k6 CPU % | 75.87 | 71.95 |
| iowait % | 0.02 | 0.02 |
| Hikari active / pending đỉnh / acquire ms | 0.04 / 0 / 0.00 | 0.04 / 0 / 0.00 |
| Thread Tomcat bận, đỉnh | 4 | 2 |
| Tổng GC pause ms | 72 | 40 |
| Wait của PostgreSQL (CPU / Lock / LWLock / IO / khác) | 0.04 / 0.00 / 0.00 / 0.00 / 0.12 | 0.02 / 0.00 / 0.00 / 0.00 / 0.25 |
| Deadlock / rollback | 0 / 0 | 0 / 0 |

<details>
<summary>Các câu SQL tốn nhất của browse tại 1,200 it/s</summary>

| Run | Số lần gọi | Tổng ms | Trung bình ms | Đoạn truy vấn đã chuẩn hóa |
|---|---:|---:|---:|---|
| Run 1 | 70,967 | 750 | 0.011 | `select s.seat_id, b.status from booked_seat s join booking b on b.id = s.booking_id where s.showtime_id = $1 and (b.status in ('CONFIRMED', 'REFUNDED') or (b.status = 'PENDING' and b.expires_at > $2))` |
| Run 1 | 121 | 5 | 0.045 | `select id, movie_id, auditorium_id, starts_at, ends_at, base_price, status, cancellation_reason, cancellation_note from showtime where id = $1` |
| Run 2 | 71,832 | 664 | 0.009 | `select s.seat_id, b.status from booked_seat s join booking b on b.id = s.booking_id where s.showtime_id = $1 and (b.status in ('CONFIRMED', 'REFUNDED') or (b.status = 'PENDING' and b.expires_at > $2))` |
| Run 2 | 127 | 4 | 0.034 | `select id, movie_id, auditorium_id, starts_at, ends_at, base_price, status, cancellation_reason, cancellation_note from showtime where id = $1` |

</details>

### Book

![Biểu đồ chồng của scenario book trên hai lần chạy Phase 2](loadtest-phase2/book.png)

| Run | Mục tiêu it/s | Đạt it/s | RPS | p50 ms | p95 ms | p99 ms | Lỗi | Checks | Dropped | Busy 409 | Kết quả |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| Run 1 | 50 | 50.0 | 100.0 | 5.45 | 8.00 | 18.19 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 75 | 75.0 | 150.0 | 5.03 | 7.10 | 30.71 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 100 | 99.5 | 199.0 | 4.93 | 7.37 | 82.89 | 0.00% | 100.00% | 31 | 0 | broke: dropped iterations |
| Run 2 | 50 | 50.0 | 100.0 | 5.27 | 7.06 | 15.09 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 75 | 75.0 | 150.0 | 4.76 | 6.65 | 15.53 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 100 | 99.6 | 199.3 | 4.65 | 7.31 | 85.24 | 0.00% | 100.00% | 23 | 0 | broke: dropped iterations |

| Đối chiếu Phase 1 và Phase 2 (book) | Phase 1 (R1 / R2) | Phase 2 (R1 / R2) | Thay đổi của Phase 2 so với Phase 1 |
|---|---:|---:|---|
| Max held (it/s và RPS) | 50 / none (100.0 RPS / hỏng ở 50) | 75 / 75 (150.0 / 150.0 RPS) | +25 it/s (+50 RPS, +50.00%, 1.50x) so với R1; từ none lên 75 it/s ở R2 |
| First broke (it/s) | 75 / 50 | 100 / 100 | +25 it/s (+33.33%, 1.33x) so với R1; +50 it/s (+100.00%, 2.00x) so với R2 |
| Peak achieved (it/s) | 98.7 / 50.0 (197.3 / 99.9 RPS) | 99.5 / 99.6 (199.0 / 199.3 RPS) | +0.8 / +0.9 it/s (+0.81% / +0.95%) so với R1; +49.5 / +49.6 it/s (1.99x) so với R2 |
| p95 tại 50 it/s (ms) | 9.89 / 8.28 | 8.00 / 7.06 | Giảm 1.89 / 2.83 ms (-19.11% / -28.61%) so với R1; giảm 0.28 / 1.22 ms (-3.38% / -14.73%) so với R2 |
| p99 tại 50 it/s (ms) | 19.50 / 83.75 | 18.19 / 15.09 | Giảm 1.31 / 4.41 ms (-6.72% / -22.62%) so với R1; giảm 65.56 / 68.66 ms (-78.28% / -81.98%) so với R2 |
| p95 tại 75 it/s (ms) | 9.29 / không đo | 7.10 / 6.65 | Giảm 2.19 / 2.64 ms (-23.57% / -28.42%) và xóa 1 dropped (-100.00%) so với R1 |
| p95 tại 100 it/s (ms) | 9.83 / không đo | 7.37 / 7.31 | Giảm 2.46 / 2.52 ms (-25.03% / -25.64%) và giảm 49 / 57 dropped (-61.25% / -71.25%) so với R1 |
| Check đạt trên toàn bộ step | 99.98% đến 100.00% | 100.00% / 100.00% | Cập nhật `SLOT_OFFSET` theo `book_slot_span` loại bỏ lỗi trùng ghế ở đầu step |

Book giữ chắc 75 it/s (150.0 RPS, p95 là 7.10 ms và 6.65 ms, 0 dropped) ở cả hai phiên, cao hơn 50 it/s của Phase 1 Run 1 (+50.00%) và giải quyết tình trạng hỏng tại 50 it/s của Phase 1 Run 2 (p99 hạ từ 83.75 ms xuống 18.19 ms và 15.09 ms). Tỷ lệ check đạt 100.00% trên cả 6 step. Phase 2 gộp `FOR SHARE` và insert đặt chỗ vào một CTE giữ ghế, bỏ dọn `delete` lười khi không có xung đột và gộp thao tác thanh toán vào một CTE, giữ thời gian mỗi CTE trong khoảng 0.326 đến 0.374 ms tại 100 it/s. Tại 100 it/s, CPU Java và PostgreSQL đều dưới 28%, p95 chỉ 7.37 ms và 7.31 ms, nhưng thời gian đồng bộ WAL (`wal_sync_time` chiếm 79.0% và 77.1% tổng thời gian commit, `iowait` 18.48% và 17.71%, commit trung bình 3.196 và 3.089 ms) gây rơi 31 và 23 iteration.

| Telemetry tại 100 it/s | Run 1 | Run 2 |
|---|---:|---:|
| Java CPU % | 27.99 | 26.41 |
| PostgreSQL CPU % | 19.55 | 18.94 |
| k6 CPU % | 18.95 | 17.92 |
| iowait % | 18.48 | 17.71 |
| Hikari active / pending đỉnh / acquire ms | 0.87 / 0 / 0.01 | 0.69 / 0 / 0.01 |
| Thread Tomcat bận, đỉnh | 6 | 4 |
| Tổng GC pause ms | 8 | 6 |
| Wait của PostgreSQL (CPU / Lock / LWLock / IO / khác) | 0.07 / 0.00 / 0.05 / 0.62 / 0.00 | 0.13 / 0.00 / 0.00 / 0.60 / 0.04 |
| Deadlock / rollback | 0 / 0 | 0 / 0 |

<details>
<summary>Các câu SQL tốn nhất của book tại 100 it/s</summary>

| Run | Số lần gọi | Tổng ms | Trung bình ms | Đoạn truy vấn đã chuẩn hóa |
|---|---:|---:|---:|---|
| Run 1 | 5,970 | 1,960 | 0.328 | `with st as ( select status from showtime where id = $1 for share ), ins_booking as ( insert into booking (id, customer_id, showtime_id, status, created_at, expires_at) select $2, $3, $4, $5, $6, $7 from st where st.status <> 'CANCELLED' returning id ), ins_seats as ( insert into booked_seat (booking_id, showtime_id, seat_id, price) select b.id, $8, s.seat_id, s.price from ins_booking b cross join unnest(cast($9 as uuid[]), cast($10 as bigint[])) as s(seat_id, price) ) select status from st` |
| Run 1 | 5,970 | 1,947 | 0.326 | `WITH updated AS ( UPDATE booking SET status = 'CONFIRMED' WHERE id = $1 AND customer_id = $2 AND status = 'PENDING' AND expires_at > $3 RETURNING id, customer_id, showtime_id, created_at, expires_at ), seats AS ( SELECT seat_id, price FROM booked_seat WHERE booking_id = $4 ), ins_tx AS ( INSERT INTO payment_transaction (id, booking_id, customer_id, type, status, amount, idempotency_key, created_at, updated_at) SELECT $5, u.id, u.customer_id, 'PAYMENT', 'COMPLETED', coalesce((SELECT sum(price) FROM seats), 0), cast($6 as text), $7, $8 FROM updated u ) SELECT u.id, u.customer_id, u.showtime_id, u.created_at, u.expires_at, s.seat_id, s.price FROM updated u LEFT JOIN seats s ON true` |
| Run 1 | 11,940 | 19 | 0.002 | `BEGIN` |
| Run 2 | 5,978 | 2,238 | 0.374 | `WITH updated AS ( UPDATE booking SET status = 'CONFIRMED' WHERE id = $1 AND customer_id = $2 AND status = 'PENDING' AND expires_at > $3 RETURNING id, customer_id, showtime_id, created_at, expires_at ), seats AS ( SELECT seat_id, price FROM booked_seat WHERE booking_id = $4 ), ins_tx AS ( INSERT INTO payment_transaction (id, booking_id, customer_id, type, status, amount, idempotency_key, created_at, updated_at) SELECT $5, u.id, u.customer_id, 'PAYMENT', 'COMPLETED', coalesce((SELECT sum(price) FROM seats), 0), cast($6 as text), $7, $8 FROM updated u ) SELECT u.id, u.customer_id, u.showtime_id, u.created_at, u.expires_at, s.seat_id, s.price FROM updated u LEFT JOIN seats s ON true` |
| Run 2 | 5,978 | 2,118 | 0.354 | `with st as ( select status from showtime where id = $1 for share ), ins_booking as ( insert into booking (id, customer_id, showtime_id, status, created_at, expires_at) select $2, $3, $4, $5, $6, $7 from st where st.status <> 'CANCELLED' returning id ), ins_seats as ( insert into booked_seat (booking_id, showtime_id, seat_id, price) select b.id, $8, s.seat_id, s.price from ins_booking b cross join unnest(cast($9 as uuid[]), cast($10 as bigint[])) as s(seat_id, price) ) select status from st` |
| Run 2 | 11,956 | 16 | 0.001 | `BEGIN` |

</details>

### Contention

![Biểu đồ chồng của scenario contention trên hai lần chạy Phase 2](loadtest-phase2/contention.png)

| Run | Mục tiêu it/s | Đạt it/s | RPS | p50 ms | p95 ms | p99 ms | Lỗi | Checks | Dropped | Busy 409 | Kết quả |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| Run 1 | 50 | 50.0 | 50.0 | 1.89 | 2.42 | 4.49 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 100 | 100.0 | 100.0 | 1.70 | 2.24 | 4.19 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 200 | 200.0 | 200.0 | 1.62 | 2.36 | 4.68 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 400 | 400.0 | 400.0 | 1.47 | 3.10 | 6.93 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 800 | 800.0 | 800.0 | 1.36 | 14.42 | 158.57 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 1,200 | 1,199.8 | 1,199.8 | 1.47 | 467.44 | 561.87 | 0.00% | 100.00% | 0 | 0 | broke: p95 > 200 ms |
| Run 1 | 1,600 | 1,526.9 | 1,526.9 | 5.51 | 1,185.50 | 1,268.17 | 0.00% | 100.00% | 4,386 | 0 | broke: p95 > 200 ms, dropped iterations |
| Run 2 | 50 | 50.0 | 50.0 | 1.90 | 2.43 | 4.61 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 100 | 100.0 | 100.0 | 1.71 | 2.17 | 4.03 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 200 | 200.0 | 200.0 | 1.59 | 2.07 | 4.15 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 400 | 400.0 | 400.0 | 1.39 | 3.12 | 11.10 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 800 | 800.0 | 800.0 | 1.38 | 16.76 | 119.45 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 1,200 | 1,200.0 | 1,200.0 | 1.30 | 474.66 | 605.47 | 0.00% | 100.00% | 0 | 0 | broke: p95 > 200 ms |
| Run 2 | 1,600 | 1,518.0 | 1,518.0 | 11.36 | 1,245.60 | 1,405.94 | 0.00% | 100.00% | 4,967 | 0 | broke: p95 > 200 ms, dropped iterations, achieved < 95% of target |

| Đối chiếu Phase 1 và Phase 2 (contention) | Phase 1 (R1 / R2) | Phase 2 (R1 / R2) | Thay đổi của Phase 2 so với Phase 1 |
|---|---:|---:|---|
| Max held (it/s) | 200 / 400 | 800 / 800 | +600 it/s (+300.00%, 4.00x) so với R1; +400 it/s (+100.00%, 2.00x) so với R2 |
| First broke (it/s) | 300 / 600 | 1,200 / 1,200 | +900 it/s (+300.00%, 4.00x) so với R1; +600 it/s (+100.00%, 2.00x) so với R2 |
| Peak achieved (it/s) | 345.8 / 426.2 | 1,526.9 / 1,518.0 | +1,181.1 / +1,172.2 it/s (4.42x / 4.39x) so với R1; +1,100.7 / +1,091.8 it/s (3.58x / 3.56x) so với R2 |
| p95 tại 400 it/s (ms) | 6,353.35 / 83.67 | 3.10 / 3.12 | Giảm 6,350.25 / 6,350.23 ms (-99.95%, 2,049.5x / 2,036.3x) so với R1; giảm 80.57 / 80.55 ms (-96.29% / -96.27%, 27.0x / 26.8x) so với R2 |
| p95 tại 800 it/s (ms) | không đo / 5,620.68 | 14.42 / 16.76 | Giảm 5,606.26 / 5,603.92 ms (-99.74% / -99.70%, 389.8x / 335.4x) so với R2 |
| Phản hồi `409` tại 800 it/s | không đo / 25,565 (22,426 dropped) | 47,991 / 47,991 (0 / 0 dropped) | +22,426 phản hồi (+87.72%, 1.88x) và giảm 100.00% dropped so với R2 |
| Rollback ở step hỏng đầu tiên | 14,401 (300 it/s) / 24,225 (600 it/s) | 140 / 124 (1,200 it/s) | Giảm 99.03% / 99.14% so với R1; giảm 99.42% / 99.49% so với R2 |
| Truy vấn kiểm tra ghế (`pre_check` so với `findOccupiedSeats`) | 6.646 (300 it/s) / 2.825 ms/lần (600 it/s) | 0.050 / 0.050 ms/lần (800 it/s) | Giảm 99.25% (132.9x) so với R1; giảm 98.23% (56.5x) so với R2 |

Contention giữ chắc 800 it/s ở cả hai lần chạy với p95 14.42 ms và 16.76 ms, gấp 4.00x Phase 1 Run 1 và 2.00x Phase 1 Run 2. Cơ chế `pre_check` thích ứng trong `UniqueClaim` phát hiện suất chiếu nóng rồi kiểm tra bằng một câu `UNION ALL` đọc trên index V12 trước khi mở transaction ghi. Nhờ vậy, suốt 14 step `contention`, mỗi step chỉ phát sinh 10 transaction commit, 27 đến 190 transaction rollback (giảm trên 99% so với 14,401 và 24,225 rollback ở Phase 1) và 0 lần chạy `delete` lười. Ở 1,200 it/s, p50 chỉ 1.47 ms và 1.30 ms, Java CPU dùng 81.26% và 75.88%, PostgreSQL CPU chỉ 31.39% và 29.80%, Tomcat đỉnh chỉ 4 và 5 trên 40 thread, Hikari pending 0 và 0 dropped iteration. Tuy nhiên, `http_req_waiting` p95 đạt 453.32 ms và 462.94 ms (gần toàn bộ độ trễ p95 là 467.44 ms và 474.66 ms). `http_req_connecting` đỉnh đạt 641.71 ms ở Run 1 (`p99 = 234.77 ms`) và 343.57 ms ở Run 2 (`p99 = 0.61 ms`), `http_req_sending` đỉnh đạt 459.4 ms ở Run 1, còn k6 CPU trên core 0 xuất hiện các đợt 93% đến 98% ở giây `t=0..1` và lặp lại định kỳ. Do `contention.js` chưa đặt trần `preAllocatedVUs` nên dữ liệu hiện tại chưa tách riêng được phần trễ do nghẽn lập lịch k6 trên 1 core so với hàng đợi accept TCP phía OS/Tomcat. Cả 14 step đều qua kiểm tra SQL với đúng 10 dòng `booked_seat` và 0 ghế trùng.

| Telemetry tại 1,200 it/s | Run 1 | Run 2 |
|---|---:|---:|
| Java CPU % | 81.26 | 75.88 |
| PostgreSQL CPU % | 31.39 | 29.80 |
| k6 CPU % | 66.63 | 65.39 |
| iowait % | 0.10 | 0.10 |
| Hikari active / pending đỉnh / acquire ms | 0.09 / 0 / 0.00 | 0.04 / 0 / 0.00 |
| Thread Tomcat bận, đỉnh | 4 | 5 |
| Tổng GC pause ms | 54 | 53 |
| Wait của PostgreSQL (CPU / Lock / LWLock / IO / khác) | 0.07 / 0.00 / 0.00 / 0.00 / 0.11 | 0.02 / 0.00 / 0.00 / 0.00 / 0.22 |
| Deadlock / rollback | 0 / 140 | 0 / 124 |

<details>
<summary>Các câu SQL tốn nhất của contention tại 1,200 it/s</summary>

| Run | Số lần gọi | Tổng ms | Trung bình ms | Đoạn truy vấn đã chuẩn hóa |
|---|---:|---:|---:|---|
| Run 1 | 71,906 | 3,529 | 0.049 | `select 'SHOWTIME' as kind, cast(null as uuid) as ref_id, status as info from showtime where id = $1 union all select 'PENDING' as kind, id as ref_id, cast(null as varchar) as info from booking where customer_id = $2 and status = 'PENDING' and expires_at > $3 union all select 'SEAT' as kind, s.seat_id as ref_id, cast(null as varchar) as info from booked_seat s join booking b on b.id = s.booking_id where s.showtime_id = $4 and s.seat_id = any ($5) and (b.status in ('CONFIRMED', 'REFUNDED') or (b.status = 'PENDING' and b.expires_at > $6))` |
| Run 1 | 10 | 21 | 2.070 | `with st as ( select status from showtime where id = $1 for share ), ins_booking as ( insert into booking (id, customer_id, showtime_id, status, created_at, expires_at) select $2, $3, $4, $5, $6, $7 from st where st.status <> 'CANCELLED' returning id ), ins_seats as ( insert into booked_seat (booking_id, showtime_id, seat_id, price) select b.id, $8, s.seat_id, s.price from ins_booking b cross join unnest(cast($9 as uuid[]), cast($10 as bigint[])) as s(seat_id, price) ) select status from st` |
| Run 1 | 119 | 4 | 0.035 | `select s.seat_id, (b.status in ($4, $5) or (b.status = $6 and b.expires_at > $1)) as live from booked_seat s join booking b on b.id = s.booking_id where s.showtime_id = $2 and s.seat_id = any ($3)` |
| Run 2 | 71,906 | 3,268 | 0.045 | `select 'SHOWTIME' as kind, cast(null as uuid) as ref_id, status as info from showtime where id = $1 union all select 'PENDING' as kind, id as ref_id, cast(null as varchar) as info from booking where customer_id = $2 and status = 'PENDING' and expires_at > $3 union all select 'SEAT' as kind, s.seat_id as ref_id, cast(null as varchar) as info from booked_seat s join booking b on b.id = s.booking_id where s.showtime_id = $4 and s.seat_id = any ($5) and (b.status in ('CONFIRMED', 'REFUNDED') or (b.status = 'PENDING' and b.expires_at > $6))` |
| Run 2 | 10 | 17 | 1.658 | `with st as ( select status from showtime where id = $1 for share ), ins_booking as ( insert into booking (id, customer_id, showtime_id, status, created_at, expires_at) select $2, $3, $4, $5, $6, $7 from st where st.status <> $11 returning id ), ins_seats as ( insert into booked_seat (booking_id, showtime_id, seat_id, price) select b.id, $8, s.seat_id, s.price from ins_booking b cross join unnest(cast($9 as uuid[]), cast($10 as bigint[])) as s(seat_id, price) ) select status from st` |
| Run 2 | 92 | 3 | 0.038 | `select s.seat_id, (b.status in ($4, $5) or (b.status = $6 and b.expires_at > $1)) as live from booked_seat s join booking b on b.id = s.booking_id where s.showtime_id = $2 and s.seat_id = any ($3)` |

</details>

<details>
<summary>Kiểm tra SQL theo từng step của contention (14/14 PASS)</summary>

| Run | Mục tiêu | 201 đã tạo | Đã bỏ | Tổng 409 | Ghế đã có người lấy | Pending | Busy | Trống lại | Dòng đã đặt | Trùng | Kết quả |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| Run 1 | 50 | 10 | 0 | 2,991 | 1,845 | 1,146 | 0 | 0 | 10 | 0 | PASS |
| Run 1 | 100 | 10 | 0 | 5,991 | 4,245 | 1,746 | 0 | 0 | 10 | 0 | PASS |
| Run 1 | 200 | 10 | 0 | 11,991 | 9,644 | 2,347 | 0 | 0 | 10 | 0 | PASS |
| Run 1 | 400 | 10 | 0 | 23,991 | 21,045 | 2,946 | 0 | 0 | 10 | 0 | PASS |
| Run 1 | 800 | 10 | 0 | 47,991 | 44,387 | 3,604 | 0 | 0 | 10 | 0 | PASS |
| Run 1 | 1,200 | 10 | 0 | 71,980 | 67,193 | 4,787 | 0 | 0 | 10 | 0 | PASS |
| Run 1 | 1,600 | 10 | 0 | 91,605 | 87,719 | 3,886 | 0 | 0 | 10 | 0 | PASS |
| Run 2 | 50 | 10 | 0 | 2,991 | 1,845 | 1,146 | 0 | 0 | 10 | 0 | PASS |
| Run 2 | 100 | 10 | 0 | 5,991 | 4,245 | 1,746 | 0 | 0 | 10 | 0 | PASS |
| Run 2 | 200 | 10 | 0 | 11,991 | 9,644 | 2,347 | 0 | 0 | 10 | 0 | PASS |
| Run 2 | 400 | 10 | 0 | 23,991 | 21,044 | 2,947 | 0 | 0 | 10 | 0 | PASS |
| Run 2 | 800 | 10 | 0 | 47,991 | 44,439 | 3,552 | 0 | 0 | 10 | 0 | PASS |
| Run 2 | 1,200 | 10 | 0 | 71,991 | 67,186 | 4,805 | 0 | 0 | 10 | 0 | PASS |
| Run 2 | 1,600 | 10 | 0 | 91,072 | 87,224 | 3,848 | 0 | 0 | 10 | 0 | PASS |

</details>

### Race

![Biểu đồ chồng của scenario race trên hai lần chạy Phase 2](loadtest-phase2/race.png)

| Run | Mục tiêu it/s | Đạt it/s | RPS | p50 ms | p95 ms | p99 ms | Lỗi | Checks | Dropped | Busy 409 | Kết quả |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| Run 1 | 50 | 50.0 | 50.0 | 5.26 | 6.63 | 8.22 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 100 | 100.0 | 100.0 | 4.94 | 7.19 | 10.34 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 200 | 200.0 | 200.0 | 4.91 | 8.07 | 10.47 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 400 | 400.0 | 400.0 | 3.46 | 8.20 | 16.93 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 800 | 800.0 | 800.0 | 3.76 | 26.88 | 106.51 | 0.00% | 100.00% | 0 | 0 | held |
| Run 1 | 1,200 | 1,196.8 | 1,196.8 | 9.47 | 609.56 | 730.45 | 0.00% | 100.00% | 196 | 0 | broke: p95 > 200 ms, dropped iterations |
| Run 1 | 1,600 | 1,516.4 | 1,516.4 | 45.67 | 1,225.30 | 1,377.71 | 0.00% | 100.00% | 5,018 | 0 | broke: p95 > 200 ms, dropped iterations, achieved < 95% of target |
| Run 2 | 50 | 50.0 | 50.0 | 5.26 | 6.75 | 8.02 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 100 | 100.0 | 100.0 | 4.85 | 7.39 | 10.72 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 200 | 200.1 | 200.1 | 4.72 | 7.72 | 9.76 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 400 | 400.0 | 400.0 | 3.36 | 8.01 | 15.26 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 800 | 800.0 | 800.0 | 4.24 | 62.85 | 150.93 | 0.00% | 100.00% | 0 | 0 | held |
| Run 2 | 1,200 | 1,198.5 | 1,198.5 | 10.25 | 736.20 | 951.91 | 0.00% | 100.00% | 93 | 0 | broke: p95 > 200 ms, dropped iterations |
| Run 2 | 1,600 | 1,487.8 | 1,487.8 | 48.26 | 1,284.18 | 1,440.17 | 0.00% | 100.00% | 6,802 | 0 | broke: p95 > 200 ms, dropped iterations, achieved < 95% of target |

| Đối chiếu Phase 1 và Phase 2 (race) | Phase 1 (R1 / R2) | Phase 2 (R1 / R2) | Thay đổi của Phase 2 so với Phase 1 |
|---|---:|---:|---|
| Max held (it/s) | 200 / 300 | 800 / 800 | +600 it/s (+300.00%, 4.00x) so với R1; +500 it/s (+166.67%, 2.67x) so với R2 |
| First broke (it/s) | 300 / 400 | 1,200 / 1,200 | +900 it/s (+300.00%, 4.00x) so với R1; +800 it/s (+200.00%, 3.00x) so với R2 |
| Peak achieved (it/s) | 324.4 / 397.2 | 1,516.4 / 1,487.8 | +1,192.0 / +1,163.4 it/s (4.67x / 4.59x) so với R1; +1,119.2 / +1,090.6 it/s (3.82x / 3.75x) so với R2 |
| p95 tại 200 it/s (ms) | 15.52 / 10.90 | 8.07 / 7.72 | Giảm 7.45 / 7.80 ms (-48.00% / -50.26%) so với R1; giảm 2.83 / 3.18 ms (-25.96% / -29.17%) so với R2 |
| p95 tại 400 it/s (ms) | 8,009.27 / 1,522.60 | 8.20 / 8.01 | Giảm 8,001.07 / 8,001.26 ms (-99.90%, 976.7x / 999.9x) so với R1; giảm 1,514.40 / 1,514.59 ms (-99.46% / -99.47%, 185.7x / 190.1x) so với R2 |
| Dropped tại 400 it/s | 4,540 / 167 | 0 / 0 | Giảm 4,540 / 167 (-100.00%) |
| Goodput `201` tại 400 it/s | 206 / 873 đơn | 6,529 / 6,521 đơn | +6,323 / +6,315 đơn (31.69x / 31.66x) so với R1; +5,656 / +5,648 đơn (7.48x / 7.47x) so với R2 |
| Chi phí tra cứu ghế tại 400 it/s | không đo / 51,148 ms (2.228 ms/lần) | `pre_check` 918 / 880 ms + `conflict_lookup` 279 / 286 ms (0.050 / 0.048 ms và 0.029 ms/lần) | Tổng giảm 97.66% / 97.72% (42.7x / 43.9x) so với R2; `conflict_lookup` nhanh hơn 76.8x mỗi lần gọi |

Race giữ chắc 800 it/s trên cả hai phiên với p95 26.88 ms và 62.85 ms, 0 dropped và 0 `busy 409`, gấp 4.00x Phase 1 Run 1 và 2.67x Phase 1 Run 2. Tại 400 it/s, p95 giảm từ 8,009.27 ms và 1,522.60 ms xuống 8.20 ms và 8.01 ms (-99.46% đến -99.90%), đồng thời goodput `201` tăng lên 6,529 và 6,521 đơn (gấp 31.69x / 31.66x Phase 1 Run 1 và 7.48x / 7.47x Phase 1 Run 2). Nhờ `UniqueClaim` phân biệt xung đột sống với bản ghi đã hết hạn và trả `SeatsTaken(List.of())` trực tiếp khi bên thắng đã bỏ đơn thay vì mở transaction dọn dự phòng, `delete_lapsed_holds` không chạy lần nào qua toàn bộ 14 step `race` (so với 18,001 lần tốn 5,016 ms ở 300 it/s Run 1 và 23,834 lần tốn 7,308 ms ở 400 it/s Run 2 của Phase 1). Ở 1,200 it/s, khi 6,171 và 6,689 lượt đặt thành công cùng 6,171 và 6,689 lượt abandon ghi WAL liên tục (commit trung bình 4.850 và 5.067 ms), trung bình 1.04 backend PostgreSQL chờ Lock, Tomcat đỉnh đạt 23 và 36 trên 40, `vus_max` đạt 1,207 và 1,205 (`conn_max` 1,054.36 / 926.95 ms), kéo p95 lên 609.56 ms và 736.20 ms với 196 và 93 dropped iteration. Cả 14 step đều qua kiểm tra SQL với 0 ghế trùng, 0 deadlock và 0 `busy 409`.

| Telemetry tại 1,200 it/s | Run 1 | Run 2 |
|---|---:|---:|
| Java CPU % | 103.09 | 102.73 |
| PostgreSQL CPU % | 81.35 | 82.14 |
| k6 CPU % | 70.69 | 71.67 |
| iowait % | 6.14 | 5.92 |
| Hikari active / pending đỉnh / acquire ms | 2.76 / 0 / 0.00 | 4.28 / 0 / 0.00 |
| Thread Tomcat bận, đỉnh | 23 | 36 |
| Tổng GC pause ms | 58 | 70 |
| Wait của PostgreSQL (CPU / Lock / LWLock / IO / khác) | 0.54 / 1.04 / 0.31 / 0.43 / 0.30 | 0.44 / 1.04 / 0.41 / 0.43 / 0.20 |
| Deadlock / rollback | 0 / 22,469 | 0 / 21,632 |

<details>
<summary>Các câu SQL tốn nhất của race tại 1,200 it/s</summary>

| Run | Số lần gọi | Tổng ms | Trung bình ms | Đoạn truy vấn đã chuẩn hóa |
|---|---:|---:|---:|---|
| Run 1 | 6,171 | 8,292 | 1.344 | `with st as ( select status from showtime where id = $1 for share ), ins_booking as ( insert into booking (id, customer_id, showtime_id, status, created_at, expires_at) select $2, $3, $4, $5, $6, $7 from st where st.status <> 'CANCELLED' returning id ), ins_seats as ( insert into booked_seat (booking_id, showtime_id, seat_id, price) select b.id, $8, s.seat_id, s.price from ins_booking b cross join unnest(cast($9 as uuid[]), cast($10 as bigint[])) as s(seat_id, price) ) select status from st` |
| Run 1 | 61,140 | 3,244 | 0.053 | `select 'SHOWTIME' as kind, cast(null as uuid) as ref_id, status as info from showtime where id = $1 union all select 'PENDING' as kind, id as ref_id, cast(null as varchar) as info from booking where customer_id = $2 and status = 'PENDING' and expires_at > $3 union all select 'SEAT' as kind, s.seat_id as ref_id, cast(null as varchar) as info from booked_seat s join booking b on b.id = s.booking_id where s.showtime_id = $4 and s.seat_id = any ($5) and (b.status in ('CONFIRMED', 'REFUNDED') or (b.status = 'PENDING' and b.expires_at > $6))` |
| Run 1 | 6,171 | 857 | 0.139 | `delete from booking where id = $1 and customer_id = $2 and status = 'PENDING'` |
| Run 1 | 22,113 | 797 | 0.036 | `select s.seat_id, (b.status in ('CONFIRMED', 'REFUNDED') or (b.status = 'PENDING' and b.expires_at > $1)) as live from booked_seat s join booking b on b.id = s.booking_id where s.showtime_id = $2 and s.seat_id = any ($3)` |
| Run 2 | 6,689 | 9,281 | 1.387 | `with st as ( select status from showtime where id = $1 for share ), ins_booking as ( insert into booking (id, customer_id, showtime_id, status, created_at, expires_at) select $2, $3, $4, $5, $6, $7 from st where st.status <> 'CANCELLED' returning id ), ins_seats as ( insert into booked_seat (booking_id, showtime_id, seat_id, price) select b.id, $8, s.seat_id, s.price from ins_booking b cross join unnest(cast($9 as uuid[]), cast($10 as bigint[])) as s(seat_id, price) ) select status from st` |
| Run 2 | 60,571 | 3,250 | 0.054 | `select 'SHOWTIME' as kind, cast(null as uuid) as ref_id, status as info from showtime where id = $1 union all select 'PENDING' as kind, id as ref_id, cast(null as varchar) as info from booking where customer_id = $2 and status = 'PENDING' and expires_at > $3 union all select 'SEAT' as kind, s.seat_id as ref_id, cast(null as varchar) as info from booked_seat s join booking b on b.id = s.booking_id where s.showtime_id = $4 and s.seat_id = any ($5) and (b.status in ('CONFIRMED', 'REFUNDED') or (b.status = 'PENDING' and b.expires_at > $6))` |
| Run 2 | 6,689 | 917 | 0.137 | `delete from booking where id = $1 and customer_id = $2 and status = 'PENDING'` |
| Run 2 | 21,859 | 818 | 0.037 | `select s.seat_id, (b.status in ('CONFIRMED', 'REFUNDED') or (b.status = 'PENDING' and b.expires_at > $1)) as live from booked_seat s join booking b on b.id = s.booking_id where s.showtime_id = $2 and s.seat_id = any ($3)` |

</details>

<details>
<summary>Kiểm tra SQL theo từng step của race (14/14 PASS)</summary>

| Run | Mục tiêu | 201 đã tạo | Đã bỏ | Tổng 409 | Ghế đã có người lấy | Pending | Busy | Trống lại | Dòng đã đặt | Trùng | Kết quả |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| Run 1 | 50 | 2,992 | 2,992 | 9 | 9 | 0 | 0 | 0 | 0 | 0 | PASS |
| Run 1 | 100 | 5,906 | 5,906 | 95 | 95 | 0 | 0 | 0 | 0 | 0 | PASS |
| Run 1 | 200 | 6,371 | 6,371 | 5,630 | 5,629 | 0 | 0 | 1 | 0 | 0 | PASS |
| Run 1 | 400 | 6,529 | 6,529 | 17,472 | 17,462 | 0 | 0 | 10 | 0 | 0 | PASS |
| Run 1 | 800 | 6,110 | 6,110 | 41,891 | 41,756 | 0 | 0 | 135 | 0 | 0 | PASS |
| Run 1 | 1,200 | 6,171 | 6,171 | 65,636 | 65,180 | 0 | 0 | 456 | 0 | 0 | PASS |
| Run 1 | 1,600 | 4,808 | 4,808 | 86,175 | 84,485 | 0 | 0 | 1,690 | 0 | 0 | PASS |
| Run 2 | 50 | 2,996 | 2,996 | 5 | 5 | 0 | 0 | 0 | 0 | 0 | PASS |
| Run 2 | 100 | 5,891 | 5,891 | 110 | 110 | 0 | 0 | 0 | 0 | 0 | PASS |
| Run 2 | 200 | 6,619 | 6,619 | 5,384 | 5,381 | 0 | 0 | 3 | 0 | 0 | PASS |
| Run 2 | 400 | 6,521 | 6,521 | 17,480 | 17,473 | 0 | 0 | 7 | 0 | 0 | PASS |
| Run 2 | 800 | 5,486 | 5,486 | 42,515 | 42,442 | 0 | 0 | 73 | 0 | 0 | PASS |
| Run 2 | 1,200 | 6,689 | 6,689 | 65,219 | 64,769 | 0 | 0 | 450 | 0 | 0 | PASS |
| Run 2 | 1,600 | 4,509 | 4,509 | 84,759 | 83,089 | 0 | 0 | 1,670 | 0 | 0 | PASS |

</details>

## So sánh chi tiết số liệu Phase 1 (`4d40ac3`) và Phase 2 (`cbb42d9`)

### Thông lượng bền vững, ngưỡng hỏng và trần bão hòa

Bảng dưới tổng hợp mức tăng tuyệt đối (`+it/s`), tăng tương đối (`%`) và hệ số gấp (`x`) của hai lần chạy Phase 2 so với từng lần chạy Phase 1 baseline (`n = 2`).

| Scenario | Chỉ tiêu (it/s) | Phase 1 (R1 / R2) | Phase 2 (R1 / R2) | Hơn Phase 1 Run 1 (tuyệt đối, %, gấp) | Hơn Phase 1 Run 2 (tuyệt đối, %, gấp) |
|---|---|---:|---:|---|---|
| account | Max held | 1,200 / 1,200 | 1,200 / 800 | 0 / -400 (0.00% / -33.33%, 1.00x / 0.67x) | 0 / -400 (0.00% / -33.33%, 1.00x / 0.67x) |
| account | First broke | 1,600 / 1,600 | 1,600 / 1,200 | 0 / -400 (0.00% / -25.00%, 1.00x / 0.75x) | 0 / -400 (0.00% / -25.00%, 1.00x / 0.75x) |
| account | Peak achieved | 1,593.2 / 1,596.2 | 1,593.7 / 1,595.6 | +0.5 / +2.4 (+0.03% / +0.15%, 1.00x) | -2.5 / -0.6 (-0.16% / -0.04%, 1.00x) |
| browse | Max held | 400 / 400 | 800 / 800 | +400 / +400 (+100.00%, 2.00x) | +400 / +400 (+100.00%, 2.00x) |
| browse | First broke | 600 / 600 | 1,200 / 1,200 | +600 / +600 (+100.00%, 2.00x) | +600 / +600 (+100.00%, 2.00x) |
| browse | Peak achieved | 426.6 / 433.7 | 1,477.9 / 1,505.2 | +1,051.3 / +1,078.6 (+246.43% / +252.84%, 3.46x / 3.53x) | +1,044.2 / +1,071.5 (+240.76% / +247.06%, 3.41x / 3.47x) |
| book | Max held | 50 / none | 75 / 75 | +25 / +25 (+50.00%, 1.50x) | từ none lên 75 / 75 it/s (150.0 RPS) |
| book | First broke | 75 / 50 | 100 / 100 | +25 / +25 (+33.33%, 1.33x) | +50 / +50 (+100.00%, 2.00x) |
| book | Peak achieved | 98.7 / 50.0 | 99.5 / 99.6 | +0.8 / +0.9 (+0.81% / +0.95%, 1.01x) | +49.5 / +49.6 (+99.00% / +99.27%, 1.99x) |
| contention | Max held | 200 / 400 | 800 / 800 | +600 / +600 (+300.00%, 4.00x) | +400 / +400 (+100.00%, 2.00x) |
| contention | First broke | 300 / 600 | 1,200 / 1,200 | +900 / +900 (+300.00%, 4.00x) | +600 / +600 (+100.00%, 2.00x) |
| contention | Peak achieved | 345.8 / 426.2 | 1,526.9 / 1,518.0 | +1,181.1 / +1,172.2 (+341.56% / +338.99%, 4.42x / 4.39x) | +1,100.7 / +1,091.8 (+258.26% / +256.18%, 3.58x / 3.56x) |
| race | Max held | 200 / 300 | 800 / 800 | +600 / +600 (+300.00%, 4.00x) | +500 / +500 (+166.67%, 2.67x) |
| race | First broke | 300 / 400 | 1,200 / 1,200 | +900 / +900 (+300.00%, 4.00x) | +800 / +800 (+200.00%, 3.00x) |
| race | Peak achieved | 324.4 / 397.2 | 1,516.4 / 1,487.8 | +1,192.0 / +1,163.4 (+367.44% / +358.63%, 4.67x / 4.59x) | +1,119.2 / +1,090.6 (+281.77% / +274.57%, 3.82x / 3.75x) |

### Độ trễ p50, p95, p99 và dropped iteration tại 10 mốc tải quyết định

Tại mười mốc tốc độ nơi Phase 1 chạm ngưỡng hoặc bão hòa, Phase 2 hạ p95 từ 3.38% đến 99.95% ở cả hai lần chạy.

| Scenario và tốc độ | Chỉ số | Phase 1 (R1 / R2) | Phase 2 (R1 / R2) | Thay đổi so với P1 Run 1 | Thay đổi so với P1 Run 2 |
|---|---|---:|---:|---|---|
| account tại 1,200 it/s | p50 ms | 1.46 / 1.17 | 0.62 / 0.61 | -0.84 / -0.85 ms (-57.53% / -58.22%, 2.4x) | -0.55 / -0.56 ms (-47.01% / -47.86%, 1.9x) |
| account tại 1,200 it/s | p95 ms | 177.36 / 96.61 | 3.89 / 5.01 | -173.47 / -172.35 ms (-97.81% / -97.18%, 45.6x / 35.4x) | -92.72 / -91.60 ms (-95.97% / -94.81%, 24.8x / 19.3x) |
| account tại 1,200 it/s | p99 ms | 300.44 / 226.91 | 13.17 / 64.02 | -287.27 / -236.42 ms (-95.62% / -78.69%, 22.8x / 4.7x) | -213.74 / -162.89 ms (-94.20% / -71.79%, 17.2x / 3.5x) |
| account tại 1,200 it/s | dropped | 0 / 0 | 0 / 3 | 0 / +3 | 0 / +3 |
| account tại 1,600 it/s | p50 ms | 1.65 / 1.53 | 0.63 / 0.59 | -1.02 / -1.06 ms (-61.82% / -64.24%, 2.6x / 2.8x) | -0.90 / -0.94 ms (-58.82% / -61.44%, 2.4x / 2.6x) |
| account tại 1,600 it/s | p95 ms | 734.29 / 706.20 | 45.83 / 45.24 | -688.46 / -689.05 ms (-93.76% / -93.84%, 16.0x / 16.2x) | -660.37 / -660.96 ms (-93.51% / -93.59%, 15.4x / 15.6x) |
| account tại 1,600 it/s | p99 ms | 960.64 / 943.82 | 92.69 / 112.20 | -867.95 / -848.44 ms (-90.35% / -88.32%, 10.4x / 8.6x) | -851.13 / -831.62 ms (-90.18% / -88.11%, 10.2x / 8.4x) |
| account tại 1,600 it/s | dropped | 411 / 226 | 380 / 264 | -31 (-7.54%) / -147 (-35.77%) | +154 (+68.14%) / +38 (+16.81%) |
| browse tại 400 it/s | p50 ms | 48.88 / 38.50 | 0.95 / 0.92 | -47.93 / -47.96 ms (-98.06% / -98.12%, 51.5x / 53.1x) | -37.55 / -37.58 ms (-97.53% / -97.61%, 40.5x / 41.8x) |
| browse tại 400 it/s | p95 ms | 131.54 / 128.44 | 2.10 / 2.15 | -129.44 / -129.39 ms (-98.40% / -98.37%, 62.6x / 61.2x) | -126.34 / -126.29 ms (-98.36% / -98.33%, 61.2x / 59.7x) |
| browse tại 400 it/s | p99 ms | 179.77 / 186.93 | 4.85 / 4.29 | -174.92 / -175.48 ms (-97.30% / -97.61%, 37.1x / 41.9x) | -182.08 / -182.64 ms (-97.41% / -97.71%, 38.5x / 43.6x) |
| browse tại 400 it/s | dropped | 0 / 0 | 0 / 0 | 0 | 0 |
| browse tại 800 it/s | p50 ms | 1,273.35 / 1,167.05 | 0.92 / 0.89 | -1,272.43 / -1,272.46 ms (-99.93%, 1,384.1x / 1,430.7x) | -1,166.13 / -1,166.16 ms (-99.92%, 1,268.5x / 1,311.3x) |
| browse tại 800 it/s | p95 ms | 2,060.38 / 1,920.25 | 8.84 / 6.93 | -2,051.54 / -2,053.45 ms (-99.57% / -99.66%, 233.1x / 297.3x) | -1,911.41 / -1,913.32 ms (-99.54% / -99.64%, 217.2x / 277.1x) |
| browse tại 800 it/s | p99 ms | 2,215.26 / 2,098.56 | 51.36 / 47.20 | -2,163.90 / -2,168.06 ms (-97.68% / -97.87%, 43.1x / 46.9x) | -2,047.20 / -2,051.36 ms (-97.55% / -97.75%, 40.9x / 44.5x) |
| browse tại 800 it/s | dropped | 22,350 / 21,823 | 0 / 0 | -22,350 (-100.00%) | -21,823 (-100.00%) |
| book tại 50 it/s | p50 ms | 7.50 / 5.76 | 5.45 / 5.27 | -2.05 / -2.23 ms (-27.33% / -29.73%, 1.4x) | -0.31 / -0.49 ms (-5.38% / -8.51%, 1.1x) |
| book tại 50 it/s | p95 ms | 9.89 / 8.28 | 8.00 / 7.06 | -1.89 / -2.83 ms (-19.11% / -28.61%, 1.2x / 1.4x) | -0.28 / -1.22 ms (-3.38% / -14.73%, 1.0x / 1.2x) |
| book tại 50 it/s | p99 ms | 19.50 / 83.75 | 18.19 / 15.09 | -1.31 / -4.41 ms (-6.72% / -22.62%, 1.1x / 1.3x) | -65.56 / -68.66 ms (-78.28% / -81.98%, 4.6x / 5.6x) |
| book tại 50 it/s | dropped | 0 / 3 | 0 / 0 | 0 | -3 (-100.00%) |
| book tại 75 it/s | p50 ms | 6.92 / không đo | 5.03 / 4.76 | -1.89 / -2.16 ms (-27.31% / -31.21%, 1.4x / 1.5x) | không đo ở R2 |
| book tại 75 it/s | p95 ms | 9.29 / không đo | 7.10 / 6.65 | -2.19 / -2.64 ms (-23.57% / -28.42%, 1.3x / 1.4x) | không đo ở R2 |
| book tại 75 it/s | p99 ms | 73.71 / không đo | 30.71 / 15.53 | -43.00 / -58.18 ms (-58.34% / -78.93%, 2.4x / 4.7x) | không đo ở R2 |
| book tại 75 it/s | dropped | 1 / không đo | 0 / 0 | -1 (-100.00%) | không đo ở R2 |
| book tại 100 it/s | p50 ms | 6.83 / không đo | 4.93 / 4.65 | -1.90 / -2.18 ms (-27.82% / -31.92%, 1.4x / 1.5x) | không đo ở R2 |
| book tại 100 it/s | p95 ms | 9.83 / không đo | 7.37 / 7.31 | -2.46 / -2.52 ms (-25.03% / -25.64%, 1.3x) | không đo ở R2 |
| book tại 100 it/s | p99 ms | 146.84 / không đo | 82.89 / 85.24 | -63.95 / -61.60 ms (-43.55% / -41.95%, 1.8x / 1.7x) | không đo ở R2 |
| book tại 100 it/s | dropped | 80 / không đo | 31 / 23 | -49 / -57 (-61.25% / -71.25%) | không đo ở R2 |
| contention tại 400 it/s | p50 ms | 3,065.84 / 13.65 | 1.47 / 1.39 | -3,064.37 / -3,064.45 ms (-99.95%, 2,085.6x / 2,205.6x) | -12.18 / -12.26 ms (-89.23% / -89.82%, 9.3x / 9.8x) |
| contention tại 400 it/s | p95 ms | 6,353.35 / 83.67 | 3.10 / 3.12 | -6,350.25 / -6,350.23 ms (-99.95%, 2,049.5x / 2,036.3x) | -80.57 / -80.55 ms (-96.29% / -96.27%, 27.0x / 26.8x) |
| contention tại 400 it/s | p99 ms | 6,888.33 / 167.65 | 6.93 / 11.10 | -6,881.40 / -6,877.23 ms (-99.90% / -99.84%, 994.0x / 620.6x) | -160.72 / -156.55 ms (-95.87% / -93.38%, 24.2x / 15.1x) |
| contention tại 400 it/s | dropped | 3,251 / 0 | 0 / 0 | -3,251 (-100.00%) | 0 |
| contention tại 800 it/s | p50 ms | không đo / 4,854.08 | 1.36 / 1.38 | không đo ở R1 | -4,852.72 / -4,852.70 ms (-99.97%, 3,569.2x / 3,517.4x) |
| contention tại 800 it/s | p95 ms | không đo / 5,620.68 | 14.42 / 16.76 | không đo ở R1 | -5,606.26 / -5,603.92 ms (-99.74% / -99.70%, 389.8x / 335.4x) |
| contention tại 800 it/s | p99 ms | không đo / 5,961.10 | 158.57 / 119.45 | không đo ở R1 | -5,802.53 / -5,841.65 ms (-97.34% / -98.00%, 37.6x / 49.9x) |
| contention tại 800 it/s | dropped | không đo / 22,426 | 0 / 0 | không đo ở R1 | -22,426 (-100.00%) |
| race tại 400 it/s | p50 ms | 4,225.76 / 739.05 | 3.46 / 3.36 | -4,222.30 / -4,222.40 ms (-99.92%, 1,221.3x / 1,257.7x) | -735.59 / -735.69 ms (-99.53% / -99.55%, 213.6x / 220.0x) |
| race tại 400 it/s | p95 ms | 8,009.27 / 1,522.60 | 8.20 / 8.01 | -8,001.07 / -8,001.26 ms (-99.90%, 976.7x / 999.9x) | -1,514.40 / -1,514.59 ms (-99.46% / -99.47%, 185.7x / 190.1x) |
| race tại 400 it/s | p99 ms | 8,770.90 / 1,857.84 | 16.93 / 15.26 | -8,753.97 / -8,755.64 ms (-99.81% / -99.83%, 518.1x / 574.8x) | -1,840.91 / -1,842.58 ms (-99.09% / -99.18%, 109.7x / 121.7x) |
| race tại 400 it/s | dropped | 4,540 / 167 | 0 / 0 | -4,540 (-100.00%) | -167 (-100.00%) |

### Toàn bộ 24 điểm tốc độ chung (p95)

<details>
<summary>Bảng p95 trên toàn bộ 24 điểm tốc độ chung giữa Phase 1 và Phase 2 (kèm chênh lệch ms và %)</summary>

Chênh lệch tuyệt đối là `Phase 2 - Phase 1` (ms), phần trăm chênh lệch là `(Phase 2 - Phase 1) / Phase 1 * 100` tính trên số hai chữ số thập phân (ghi `P2 R1 / P2 R2`). Dấu `-` đứng một mình nghĩa là lần chạy đó không đo tốc độ tương ứng. Phase 2 không chạy step điểm giữa tại `contention 600` và `race 300` vì cả hai đều giữ được tới `800 it/s`.

| Scenario | Mục tiêu | Phase 1 (R1 / R2) ms | Phase 2 (R1 / R2) ms | So với Phase 1 Run 1 (P2 R1 / P2 R2) | So với Phase 1 Run 2 (P2 R1 / P2 R2) |
|---|---:|---:|---:|---:|---:|
| account | 50 | 3.18 / 2.77 | 1.66 / 1.57 | -1.52 / -1.61 ms (-47.80% / -50.63%) | -1.11 / -1.20 ms (-40.07% / -43.32%) |
| account | 100 | 2.40 / 1.97 | 1.38 / 1.36 | -1.02 / -1.04 ms (-42.50% / -43.33%) | -0.59 / -0.61 ms (-29.95% / -30.96%) |
| account | 200 | 2.03 / 1.68 | 1.22 / 1.25 | -0.81 / -0.78 ms (-39.90% / -38.42%) | -0.46 / -0.43 ms (-27.38% / -25.60%) |
| account | 400 | 2.23 / 1.95 | 1.13 / 1.10 | -1.10 / -1.13 ms (-49.33% / -50.67%) | -0.82 / -0.85 ms (-42.05% / -43.59%) |
| account | 800 | 3.56 / 3.70 | 1.53 / 1.78 | -2.03 / -1.78 ms (-57.02% / -50.00%) | -2.17 / -1.92 ms (-58.65% / -51.89%) |
| account | 1,200 | 177.36 / 96.61 | 3.89 / 5.01 | -173.47 / -172.35 ms (-97.81% / -97.18%) | -92.72 / -91.60 ms (-95.97% / -94.81%) |
| account | 1,600 | 734.29 / 706.20 | 45.83 / 45.24 | -688.46 / -689.05 ms (-93.76% / -93.84%) | -660.37 / -660.96 ms (-93.51% / -93.59%) |
| browse | 50 | 4.22 / 3.85 | 1.69 / 1.58 | -2.53 / -2.64 ms (-59.95% / -62.56%) | -2.16 / -2.27 ms (-56.10% / -58.96%) |
| browse | 100 | 4.93 / 4.62 | 1.55 / 1.48 | -3.38 / -3.45 ms (-68.56% / -69.98%) | -3.07 / -3.14 ms (-66.45% / -67.97%) |
| browse | 200 | 9.95 / 8.69 | 1.59 / 1.43 | -8.36 / -8.52 ms (-84.02% / -85.63%) | -7.10 / -7.26 ms (-81.70% / -83.54%) |
| browse | 400 | 131.54 / 128.44 | 2.10 / 2.15 | -129.44 / -129.39 ms (-98.40% / -98.37%) | -126.34 / -126.29 ms (-98.36% / -98.33%) |
| browse | 800 | 2,060.38 / 1,920.25 | 8.84 / 6.93 | -2,051.54 / -2,053.45 ms (-99.57% / -99.66%) | -1,911.41 / -1,913.32 ms (-99.54% / -99.64%) |
| book | 50 | 9.89 / 8.28 | 8.00 / 7.06 | -1.89 / -2.83 ms (-19.11% / -28.61%) | -0.28 / -1.22 ms (-3.38% / -14.73%) |
| book | 75 | 9.29 / - | 7.10 / 6.65 | -2.19 / -2.64 ms (-23.57% / -28.42%) | - |
| book | 100 | 9.83 / - | 7.37 / 7.31 | -2.46 / -2.52 ms (-25.03% / -25.64%) | - |
| contention | 50 | 13.02 / 8.19 | 2.42 / 2.43 | -10.60 / -10.59 ms (-81.41% / -81.34%) | -5.77 / -5.76 ms (-70.45% / -70.33%) |
| contention | 100 | 10.24 / 7.61 | 2.24 / 2.17 | -8.00 / -8.07 ms (-78.12% / -78.81%) | -5.37 / -5.44 ms (-70.57% / -71.48%) |
| contention | 200 | 16.63 / 9.14 | 2.36 / 2.07 | -14.27 / -14.56 ms (-85.81% / -87.55%) | -6.78 / -7.07 ms (-74.18% / -77.35%) |
| contention | 400 | 6,353.35 / 83.67 | 3.10 / 3.12 | -6,350.25 / -6,350.23 ms (-99.95% / -99.95%) | -80.57 / -80.55 ms (-96.29% / -96.27%) |
| contention | 800 | - / 5,620.68 | 14.42 / 16.76 | - | -5,606.26 / -5,603.92 ms (-99.74% / -99.70%) |
| race | 50 | 9.91 / 7.96 | 6.63 / 6.75 | -3.28 / -3.16 ms (-33.10% / -31.89%) | -1.33 / -1.21 ms (-16.71% / -15.20%) |
| race | 100 | 10.10 / 7.77 | 7.19 / 7.39 | -2.91 / -2.71 ms (-28.81% / -26.83%) | -0.58 / -0.38 ms (-7.46% / -4.89%) |
| race | 200 | 15.52 / 10.90 | 8.07 / 7.72 | -7.45 / -7.80 ms (-48.00% / -50.26%) | -2.83 / -3.18 ms (-25.96% / -29.17%) |
| race | 400 | 8,009.27 / 1,522.60 | 8.20 / 8.01 | -8,001.07 / -8,001.26 ms (-99.90% / -99.90%) | -1,514.40 / -1,514.59 ms (-99.46% / -99.47%) |

</details>

### Goodput đặt vé (201) và năng lực xử lý xung đột (409)

Bảng dưới đối chiếu số liệu SQL verification trên toàn bộ các mức tải chung của `contention` và `race`.

| Scenario và tốc độ | Chỉ tiêu | Phase 1 (R1 / R2) | Phase 2 (R1 / R2) | So với Phase 1 Run 1 | So với Phase 1 Run 2 |
|---|---|---:|---:|---|---|
| contention tại 400 it/s | Tổng `409` xử lý | 20,740 / 23,991 | 23,991 / 23,991 | +3,251 (+15.68%, 1.16x) | 0 (0.00%, 1.00x) |
| contention tại 800 it/s | Tổng `409` xử lý | không đo / 25,565 | 47,991 / 47,991 | không đo ở R1 | +22,426 (+87.72%, 1.88x) |
| race tại 50 it/s | Đơn `201` (abandoned) | 2,996 / 2,999 | 2,992 / 2,996 | -4 / 0 (-0.13% / 0.00%, 1.00x) | -7 / -3 (-0.23% / -0.10%, 1.00x) |
| race tại 100 it/s | Đơn `201` (abandoned) | 5,946 / 5,979 | 5,906 / 5,891 | -40 / -55 (-0.67% / -0.92%, 0.99x) | -73 / -88 (-1.22% / -1.47%, 0.99x) |
| race tại 200 it/s | Đơn `201` (abandoned) | 6,189 / 8,763 | 6,371 / 6,619 | +182 / +430 (+2.94% / +6.95%, 1.03x / 1.07x) | -2,392 / -2,144 (-27.30% / -24.47%, 0.73x / 0.76x) |
| race tại 400 it/s | Đơn `201` (abandoned) | 206 / 873 | 6,529 / 6,521 | +6,323 / +6,315 (+3,069.42% / +3,065.53%, 31.69x / 31.66x) | +5,656 / +5,648 (+647.88% / +646.96%, 7.48x / 7.47x) |

Ở `race` 200 it/s, Phase 2 hoàn tất 6,371 và 6,619 đơn `201`, cao hơn +2.94% và +6.95% so với Phase 1 Run 1 (6,189), nhưng thấp hơn -27.30% và -24.47% so với Phase 1 Run 2 (8,763). Do Phase 1 không ghi metric `wal_sync` và thời gian commit, dữ liệu hiện tại chưa đủ để quy kết duy nhất cho độ trễ đĩa ảo (tại `race` 50 it/s, `p50` của Phase 1 Run 2 là 6.41 ms, chậm hơn Phase 2 là 5.26 ms); khác biệt có thể đến từ dao động I/O, `commit_delay` hoặc nhịp giữ khóa 10 ghế giữa `pre_check`, `persist_booking` và `abandon`. Khi lên 400 it/s, nơi Phase 1 còn 206 và 873 đơn, Phase 2 giữ mức 6,529 và 6,521 đơn `201` (31.69x / 31.66x Run 1 và 7.48x / 7.47x Run 2). Tại 800 it/s (ngưỡng giữ được ở cả hai phiên), Phase 2 hoàn tất 6,110 và 5,486 đơn `201` bên cạnh 41,891 và 42,515 phản hồi `409` (87.27% và 88.57% lượt thử gặp xung đột). Lên tới 1,200 it/s, goodput `201` vẫn giữ ở 6,171 và 6,689 đơn với tỷ lệ `409` 91.41% và 90.70%.

### Tài nguyên hệ thống (CPU, Hikari, Tomcat, GC)

Trong hai bảng dưới đây, ký hiệu `đ%` là chênh lệch theo điểm phần trăm, còn `%` trong ngoặc là tỷ lệ thay đổi tương đối `(Phase 2 - Phase 1) / Phase 1 * 100`.

#### Bảng A. Đối chiếu ở cùng mức tải mục tiêu

| Scenario và tốc độ | Chỉ số tài nguyên | Phase 1 | Phase 2 (R1 / R2) | Chênh lệch tuyệt đối và % |
|---|---|---:|---:|---|
| account tại 1,600 it/s (vs P1 Run 1) | Java CPU % | 129.97 | 67.56 / 66.70 | -62.41 / -63.27 đ% (-48.02% / -48.68%) |
| account tại 1,600 it/s (vs P1 Run 1) | PostgreSQL CPU % | 41.35 | 0.69 / 0.61 | -40.66 / -40.74 đ% (-98.33% / -98.53%) |
| account tại 1,600 it/s (vs P1 Run 1) | Hikari pending đỉnh / acquire ms | 74 / 1.03 | 0 / 0.04 và 0 / 0.03 | -74 (-100.00%) / -0.99 đến -1.00 ms (-96.42% đến -97.52%) |
| account tại 1,600 it/s (vs P1 Run 1) | Tomcat đỉnh / GC pause ms | 70 / 393 | 3 / 51 và 3 / 64 | -67 (-95.71%) / -342 / -329 ms (-87.02% / -83.72%) |
| account tại 1,600 it/s (vs P1 Run 2) | Java CPU % | 135.06 | 67.56 / 66.70 | -67.50 / -68.36 đ% (-49.98% / -50.62%) |
| account tại 1,600 it/s (vs P1 Run 2) | PostgreSQL CPU % | 36.83 | 0.69 / 0.61 | -36.14 / -36.22 đ% (-98.12% / -98.35%) |
| account tại 1,600 it/s (vs P1 Run 2) | Hikari pending đỉnh / acquire ms | 187 / 3.52 | 0 / 0.04 và 0 / 0.03 | -187 (-100.00%) / -3.48 đến -3.49 ms (-98.95% đến -99.28%) |
| account tại 1,600 it/s (vs P1 Run 2) | Tomcat đỉnh / GC pause ms | 200 / 380 | 3 / 51 và 3 / 64 | -197 (-98.50%) / -329 / -316 ms (-86.58% / -83.16%) |
| book tại 50 it/s (vs P1 Run 2) | Java CPU % / PostgreSQL CPU % | 34.16 / 13.15 | 19.54 / 10.88 và 18.62 / 10.27 | Java -14.62 / -15.54 đ% (-42.80% / -45.48%); PG -2.27 / -2.88 đ% (-17.23% / -21.90%) |
| book tại 50 it/s (vs P1 Run 2) | iowait % / Acquire ms / GC pause ms | 6.20 / 0.16 / 29 | 11.02 / 0.01 / 8 và 10.42 / 0.01 / 8 | iowait +4.82 / +4.22 đ%; acquire -0.15 ms (-92.17% / -93.80%); GC -21 ms (-72.41%) |
| book tại 75 it/s (vs P1 Run 1) | Java CPU % / PostgreSQL CPU % | 39.26 / 23.28 | 23.24 / 14.33 và 21.84 / 13.56 | Java -16.02 / -17.42 đ% (-40.80% / -44.37%); PG -8.95 / -9.72 đ% (-38.43% / -41.77%) |
| book tại 75 it/s (vs P1 Run 1) | iowait % / Acquire ms / GC pause ms | 12.43 / 0.21 / 31 | 14.85 / 0.00 / 14 và 13.87 / 0.01 / 8 | iowait +2.42 / +1.44 đ%; acquire -0.21 / -0.20 ms (-98.04% / -97.09%); GC -17 / -23 ms (-54.84% / -74.19%) |
| race tại 400 it/s (vs P1 Run 2) | Java CPU % / PostgreSQL CPU % | 141.92 / 148.58 | 59.57 / 43.95 và 57.93 / 43.99 | Java -82.35 / -83.99 đ% (-58.03% / -59.18%); PG -104.63 / -104.59 đ% (-70.42% / -70.39%) |
| race tại 400 it/s (vs P1 Run 2) | Hikari pending đỉnh / acquire ms | 192 / 88.28 | 0 / 0.00 | -192 (-100.00%) / -88.28 ms (-100.00%) |
| race tại 400 it/s (vs P1 Run 2) | Tomcat đỉnh / GC pause ms | 200 / 326 | 5 / 22 và 8 / 20 | -195 / -192 (-97.50% / -96.00%) / -304 / -306 ms (-93.25% / -93.87%) |
| race tại 400 it/s (vs P1 Run 2) | Rollback / iowait % | 22,876 / 0.61 | 9,502 / 16.61 và 9,656 / 16.34 | Giảm 13,374 / 13,220 rollback (-58.46% / -57.79%); iowait +16.00 / +15.73 đ% do 6,529 / 6,521 đơn `201` ghi WAL thực |

#### Bảng B. Phase 2 chịu tải cao hơn vẫn tiêu thụ ít tài nguyên hơn

Vì Phase 1 hỏng ở `browse 600` và `contention 300 / 600` trong khi Phase 2 giữ ổn định tới `browse 800` và `contention 800`, bảng dưới so sánh step tải cao của Phase 2 với step hỏng của Phase 1.

| Mốc đối chiếu | Chỉ số tài nguyên | Phase 1 | Phase 2 (R1 / R2) | Chênh lệch của Phase 2 dù tải cao hơn |
|---|---|---:|---:|---|
| browse Phase 2 tại 800 it/s vs Phase 1 Run 1 / Run 2 tại 600 it/s | Tốc độ thực đạt (it/s) | 419.5 / 430.3 | 800.0 / 800.0 | +380.5 (+90.71%) so với R1; +369.7 (+85.92%) so với R2 |
| browse Phase 2 tại 800 it/s vs Phase 1 Run 1 / Run 2 tại 600 it/s | Java CPU % / PostgreSQL CPU % | 136.83 / 64.12 (R1); 135.07 / 63.41 (R2) | 92.50 / 17.95 và 89.47 / 17.17 | Java -44.33 / -47.36 đ% (vs R1) và -42.57 / -45.60 đ% (vs R2); PG giảm 71.70% đến 73.23% |
| browse Phase 2 tại 800 it/s vs Phase 1 Run 1 / Run 2 tại 600 it/s | k6 CPU % / Hikari pending / Tomcat đỉnh / GC ms | 92.37 / 31 / 43 / 345 (R1); 92.82 / 36 / 46 / 296 (R2) | 57.21 / 0 / 4 / 72 và 56.31 / 0 / 4 / 27 | k6 giảm 38.07% đến 39.33%; pending -100.00%; Tomcat -90.70% / -91.30%; GC giảm 75.68% đến 92.17% |
| contention Phase 2 tại 400 it/s vs Phase 1 Run 1 tại 300 it/s | Tốc độ thực đạt (it/s) | 300.0 | 400.0 / 400.0 | +100.0 (+33.34%) |
| contention Phase 2 tại 400 it/s vs Phase 1 Run 1 tại 300 it/s | Java CPU % / PostgreSQL CPU % | 105.63 / 142.53 | 39.95 / 12.34 và 38.17 / 11.31 | Java -65.68 / -67.46 đ% (-62.18% / -63.86%); PG -130.19 / -131.22 đ% (-91.34% / -92.07%) |
| contention Phase 2 tại 400 it/s vs Phase 1 Run 1 tại 300 it/s | Hikari pending / Tomcat đỉnh / GC ms | 189 / 200 / 174 | 0 / 3 / 26 và 0 / 3 / 24 | Pending -100.00%; Tomcat -197 (-98.50%); GC -148 / -150 ms (-85.06% / -86.21%) |
| contention Phase 2 tại 800 it/s vs Phase 1 Run 2 tại 600 it/s | Tốc độ thực đạt (it/s) | 425.4 | 800.0 / 800.0 | +374.6 (+88.06%) |
| contention Phase 2 tại 800 it/s vs Phase 1 Run 2 tại 600 it/s | Java CPU % / PostgreSQL CPU % | 140.87 / 126.72 | 60.65 / 21.14 và 60.57 / 20.33 | Java -80.22 / -80.30 đ% (-56.95% / -57.01%); PG -105.58 / -106.39 đ% (-83.32% / -83.96%) |
| contention Phase 2 tại 800 it/s vs Phase 1 Run 2 tại 600 it/s | Hikari pending / acquire ms / Tomcat đỉnh / GC ms | 189 / 97.07 / 200 / 414 | 0 / 0.00 / 3 / 48 và 0 / 0.00 / 11 / 56 | Pending và acquire -100.00%; Tomcat -98.50% / -94.50%; GC -88.41% / -86.47% |

### Chi phí truy vấn SQL trên đường nóng và chuyển dịch điểm nghẽn

| Scenario | Chi phí SQL chính ở Phase 1 (`4d40ac3`) | Chi phí SQL tương ứng ở Phase 2 (`cbb42d9`) | Thay đổi đo được và điểm nghẽn mới ở Phase 2 |
|---|---|---|---|
| account | Tại 1,600 it/s có 95,591 / 95,774 lần đọc `account` (2,123 / 1,847 ms) và 95,591 / 95,774 lần `BEGIN READ ONLY` (723 / 617 ms); 70 / 200 Tomcat thread và 74 / 187 Hikari pending | Tại 1,600 it/s còn 2,000 / 1,938 lần đọc `account` (50 / 45 ms); 0 lần `BEGIN READ ONLY`; Java CPU 67.56% / 66.70% và Tomcat đỉnh 3 / 3 | Giảm 97.91% đến 97.98% số lần đọc `account` và giảm 97.29% đến 97.88% thời gian DB; rơi iteration do trần `MAX_PREALLOCATED_VUS = 256` trong `account.js` khi gặp nhịp trễ ngắn lúc mở rộng VU |
| browse | Tại 600 it/s có 25,168 / 25,818 lần đọc `seat` (9,674 / 9,372 ms) và đọc `showtime` tốn 5,870 / 5,756 ms cộng 642 / 587 ms; k6 bão hòa 92.37% / 92.82% CPU | Truy vấn `seat` bằng 0 ms; `showtime` chỉ nạp đầu step (120 đến 127 lần, 4 đến 7 ms); tại 800 it/s chỉ còn đọc `booked_seat` 48,002 lần (519 / 499 ms, 0.011 / 0.010 ms/lần) | Loại bỏ truy vấn `seat` và giữ `showtime` ở mức nạp đầu step; nâng `max held` lên 800 / 800 it/s (1,600.0 RPS); tại 1,200 it/s rơi iteration khi vượt trần 256 VU trên k6 |
| book | Tại step hỏng (75 / 50 it/s), đọc `seat` 4,512 / 3,010 lần tốn 888 / 550 ms, kèm các lệnh `insert into booking` và `update booking` tách rời | Đọc `seat` bằng 0 ms; `delete` dư thừa trên đường nóng bằng 0; hai CTE giữ ghế và thanh toán tốn 0.326 đến 0.374 ms tại 100 it/s | Không còn đọc `seat` và lỗi `409` đầu step (check 100.00%); nâng `max held` lên 75 / 75 it/s; tại 100 it/s chạm trần I/O `wal_sync` trên đĩa ảo (~3.1 đến 3.2 ms/commit) |
| contention | Tại step hỏng (300 / 600 it/s), `findOccupiedSeats` tốn 95,431 ms (6.646 ms/lần) và 68,335 ms (2.825 ms/lần), đọc `seat` 5,888 / 11,598 ms, rollback 14,401 / 24,225 lần | Tại 800 it/s, `pre_check` tốn 2,418 / 2,404 ms (0.050 ms/lần), rollback chỉ 93 / 107; tại 1,200 it/s rollback 140 / 124 và không có `delete` lười | Thời gian trung bình kiểm tra ghế giảm 98.23% đến 99.25% và rollback giảm trên 99%; tại 1,200 it/s `http_req_waiting` p95 đạt 453.32 / 462.94 ms kèm các đợt k6 CPU 93% đến 98% khi khởi tạo 1,200 VU |
| race | Tại step hỏng (300 / 400 it/s), `findOccupiedSeats` tốn 149,275 ms (9.238 ms/lần) và 51,148 ms (2.228 ms/lần), dọn hold hết hạn 5,016 / 7,308 ms | Tại 400 it/s, `pre_check` tốn 918 / 880 ms và `conflict_lookup` tốn 279 / 286 ms (0.029 ms/lần); `delete_lapsed_holds` bằng 0 lần suốt 14 step | Tổng thời gian tra cứu ghế tại 400 it/s giảm 97.66% / 97.72% so với P1 R2; nâng `max held` lên 800 / 800 it/s; tại 1,200 it/s chờ Lock dòng `showtime` (1.04 backend) và 1,205 đến 1,207 VU |

## So sánh giữa hai lần chạy Phase 2 (`Run 1` và `Run 2`)

| Scenario | Run 1 cao nhất giữ được | Run 2 cao nhất giữ được | Chênh lệch | Diễn biến giữa hai lần chạy |
|---|---:|---:|---:|---|
| account | 1,200 | 800 | -33.33% | Run 1 giữ 1,200 it/s (p95 3.89 ms, 0 dropped). Run 2 đạt p95 5.01 ms tại 1,200 it/s nhưng rơi 3 iteration nên dừng ở 800 it/s. |
| browse | 800 | 800 | 0% | Cùng giữ 800 it/s (8.84 / 6.93 ms) và cùng rơi iteration ở 1,200 it/s (1,033 / 170 dropped). |
| book | 75 | 75 | 0% | Cùng giữ 75 it/s (7.10 / 6.65 ms) và cùng rơi iteration ở 100 it/s (31 / 23 dropped). |
| contention | 800 | 800 | 0% | Cùng giữ 800 it/s (14.42 / 16.76 ms) và cùng vượt p95 ở 1,200 it/s (467.44 / 474.66 ms). |
| race | 800 | 800 | 0% | Cùng giữ 800 it/s (26.88 / 62.85 ms) và cùng vượt p95 kèm dropped ở 1,200 it/s (609.56 / 736.20 ms). |

Hai phiên Phase 2 chạy trên cùng loại CPU `Intel Xeon @ 2.20 GHz` (L3 55 MiB) và PostgreSQL 16.16 với độ trễ commit tương đương (`3.089` đến `3.196 ms` ở `book` 100 it/s). Hai bộ dữ liệu có đủ 31 step tốc độ trùng nhau; trong đó 21 trên 31 step chênh p95 dưới 10%, và 10 step chênh trên 10% nằm chủ yếu ở vùng chuyển trạng thái quanh 800 đến 1,200 it/s (`browse 1,200` 43.39%, `race 800` 133.82% khi p95 dao động từ 26.88 ms lên 62.85 ms, vẫn thấp hơn nhiều ngưỡng 200 ms).

<details>
<summary>p95 trên toàn bộ 31 step chung giữa Phase 2 Run 1 và Run 2</summary>

Chênh lệch là `abs(Run 2 - Run 1) / Run 1 * 100`, tính trên giá trị p95 hai chữ số thập phân của mỗi lần chạy.

| Scenario | Mục tiêu chung | Run 1 p95 ms | Run 2 p95 ms | Chênh lệch | Trên 10% |
|---|---:|---:|---:|---:|---|
| account | 50 | 1.66 | 1.57 | 5.42% | không |
| account | 100 | 1.38 | 1.36 | 1.45% | không |
| account | 200 | 1.22 | 1.25 | 2.46% | không |
| account | 400 | 1.13 | 1.10 | 2.65% | không |
| account | 800 | 1.53 | 1.78 | 16.34% | có |
| account | 1,200 | 3.89 | 5.01 | 28.79% | có |
| account | 1,600 | 45.83 | 45.24 | 1.29% | không |
| browse | 50 | 1.69 | 1.58 | 6.51% | không |
| browse | 100 | 1.55 | 1.48 | 4.52% | không |
| browse | 200 | 1.59 | 1.43 | 10.06% | có |
| browse | 400 | 2.10 | 2.15 | 2.38% | không |
| browse | 800 | 8.84 | 6.93 | 21.61% | có |
| browse | 1,200 | 90.20 | 51.06 | 43.39% | có |
| browse | 1,600 | 171.53 | 156.08 | 9.01% | không |
| book | 50 | 8.00 | 7.06 | 11.75% | có |
| book | 75 | 7.10 | 6.65 | 6.34% | không |
| book | 100 | 7.37 | 7.31 | 0.81% | không |
| contention | 50 | 2.42 | 2.43 | 0.41% | không |
| contention | 100 | 2.24 | 2.17 | 3.13% | không |
| contention | 200 | 2.36 | 2.07 | 12.29% | có |
| contention | 400 | 3.10 | 3.12 | 0.65% | không |
| contention | 800 | 14.42 | 16.76 | 16.23% | có |
| contention | 1,200 | 467.44 | 474.66 | 1.54% | không |
| contention | 1,600 | 1,185.50 | 1,245.60 | 5.07% | không |
| race | 50 | 6.63 | 6.75 | 1.81% | không |
| race | 100 | 7.19 | 7.39 | 2.78% | không |
| race | 200 | 8.07 | 7.72 | 4.34% | không |
| race | 400 | 8.20 | 8.01 | 2.32% | không |
| race | 800 | 26.88 | 62.85 | 133.82% | có |
| race | 1,200 | 609.56 | 736.20 | 20.78% | có |
| race | 1,600 | 1,225.30 | 1,284.18 | 4.81% | không |

</details>

## Bằng chứng PostgreSQL và Observability

### Thống kê `pg_stat_wal` và `cinema.booking.db.commit` theo từng step

Bảng dưới ghi hiệu số của ba scenario có thao tác ghi từ `phase2-evidence.txt`. Hai scenario đọc (`account` và `browse`) có 0 commit booking và chỉ phát sinh 0 đến 4 lần `wal_sync` nền mỗi step.

| Scenario | Tốc độ it/s | Số commit (R1 / R2) | Trung bình commit ms (R1 / R2) | `wal_sync` (R1 / R2) | Tổng `wal_sync` ms (R1 / R2) | Dung lượng WAL MiB (R1 / R2) | Tỷ lệ `wal_sync` / commit (R1 / R2) |
|---|---:|---:|---:|---:|---:|---:|---:|
| book | 50 | 6,002 / 6,002 | 3.420 / 3.207 | 5,960 / 5,994 | 17,570.5 / 16,680.3 | 6.64 / 6.60 | 0.993 / 0.999 |
| book | 75 | 9,002 / 9,002 | 3.134 / 2.935 | 8,953 / 8,947 | 23,874.2 / 22,324.7 | 9.83 / 9.80 | 0.995 / 0.994 |
| book | 100 | 11,940 / 11,956 | 3.196 / 3.089 | 11,684 / 11,684 | 30,159.0 / 28,461.0 | 13.19 / 13.33 | 0.979 / 0.977 |
| contention | 50 | 10 / 10 | 4.360 / 10.114 | 63 / 69 | 206.2 / 206.6 | 0.49 / 0.87 | 6.300 / 6.900 |
| contention | 100 | 10 / 10 | 3.364 / 3.069 | 60 / 67 | 178.2 / 191.0 | 0.40 / 0.57 | 6.000 / 6.700 |
| contention | 200 | 10 / 10 | 3.308 / 3.252 | 60 / 64 | 173.9 / 189.3 | 0.35 / 0.45 | 6.000 / 6.400 |
| contention | 400 | 10 / 10 | 3.915 / 3.124 | 74 / 74 | 249.9 / 259.5 | 0.66 / 0.53 | 7.400 / 7.400 |
| contention | 800 | 10 / 10 | 4.086 / 5.984 | 88 / 86 | 274.1 / 291.3 | 2.02 / 1.66 | 8.800 / 8.600 |
| contention | 1,200 | 10 / 10 | 3.930 / 3.599 | 72 / 73 | 221.7 / 223.1 | 0.30 / 0.37 | 7.200 / 7.300 |
| contention | 1,600 | 10 / 10 | 6.857 / 5.480 | 93 / 81 | 298.7 / 284.9 | 1.18 / 0.85 | 9.300 / 8.100 |
| race | 50 | 5,984 / 5,992 | 3.051 / 3.049 | 6,047 / 6,045 | 16,000.6 / 16,043.3 | 3.76 / 5.49 | 1.011 / 1.009 |
| race | 100 | 11,812 / 11,782 | 2.989 / 2.919 | 11,761 / 11,789 | 30,695.0 / 30,047.2 | 8.15 / 8.20 | 0.996 / 1.001 |
| race | 200 | 12,742 / 13,238 | 2.878 / 2.693 | 13,131 / 13,573 | 32,364.4 / 31,771.9 | 11.82 / 12.26 | 1.031 / 1.025 |
| race | 400 | 13,058 / 13,042 | 2.890 / 2.807 | 13,576 / 13,654 | 33,328.2 / 32,767.9 | 17.35 / 17.55 | 1.040 / 1.047 |
| race | 800 | 12,220 / 10,972 | 3.167 / 3.563 | 12,965 / 11,691 | 32,872.3 / 33,091.9 | 30.93 / 29.70 | 1.061 / 1.066 |
| race | 1,200 | 12,342 / 13,378 | 4.850 / 5.067 | 11,480 / 11,101 | 33,220.6 / 32,333.0 | 29.44 / 29.12 | 0.930 / 0.830 |
| race | 1,600 | 9,616 / 9,018 | 7.956 / 8.824 | 6,807 / 6,320 | 23,527.8 / 23,533.1 | 26.92 / 26.73 | 0.708 / 0.701 |

**Đánh giá `commit_delay = 100` và `commit_siblings = 3`.** Trên `book`, độ trễ commit nằm trong khoảng `2.935` đến `3.420 ms` mỗi giao dịch. Tỷ lệ `wal_sync / commit` giảm nhẹ từ `0.993 / 0.999` (50 it/s) xuống `0.979 / 0.977` (100 it/s), chỉ gom được 2.1% đến 2.3% lượt flush vì số phiên chờ commit đồng thời ở 75 đến 100 it/s ít khi đạt 3 sibling. Thời gian `wal_sync_time` chiếm 85.6% / 86.7% tổng thời gian commit ở 50 it/s, 84.6% / 84.5% ở 75 it/s và 79.0% / 77.1% ở 100 it/s. Ở `contention`, tỷ lệ `wal_sync / commit` chỉ còn `6.000` đến `9.300` với dung lượng WAL 0.30 đến 2.02 MiB mỗi step nhờ `pre_check` chặn phần lớn xung đột trước khi mở transaction ghi. Ở `race` 1,200 và 1,600 it/s, nhiều giao dịch chờ đồng thời hơn nên tỷ lệ `wal_sync / commit` hạ xuống `0.930 / 0.830` và `0.708 / 0.701` (gom 7% đến 30% lượt flush).

### Phân tách truy vấn giữ ghế, xung đột `409` và rollback theo step

| Scenario | Tốc độ it/s | Rollback (R1 / R2) | Deadlock (R1 / R2) | `pre_check` (R1 / R2) | `persist_booking` (R1 / R2) | `conflict_lookup` (R1 / R2) | `delete_lapsed_holds` (R1 / R2) | `409 seats_taken` (R1 / R2) | `409 pending` (R1 / R2) | `409 busy` (R1 / R2) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| book | 50 | 0 / 0 | 0 / 0 | 0 / 0 | 3,001 / 3,001 | 0 / 0 | 0 / 0 | 0 / 0 | 0 / 0 | 0 / 0 |
| book | 75 | 0 / 0 | 0 / 0 | 0 / 0 | 4,501 / 4,501 | 0 / 0 | 0 / 0 | 0 / 0 | 0 / 0 | 0 / 0 |
| book | 100 | 0 / 0 | 0 / 0 | 0 / 0 | 5,970 / 5,978 | 0 / 0 | 0 / 0 | 0 / 0 | 0 / 0 | 0 / 0 |
| contention | 50 | 27 / 29 | 0 / 0 | 2,974 / 2,975 | 37 / 39 | 27 / 29 | 0 / 0 | 1,845 / 1,845 | 1,146 / 1,146 | 0 / 0 |
| contention | 100 | 27 / 27 | 0 / 0 | 5,974 / 5,974 | 37 / 37 | 27 / 27 | 0 / 0 | 4,245 / 4,245 | 1,746 / 1,746 | 0 / 0 |
| contention | 200 | 28 / 32 | 0 / 0 | 11,974 / 11,969 | 38 / 42 | 28 / 32 | 0 / 0 | 9,644 / 9,644 | 2,347 / 2,347 | 0 / 0 |
| contention | 400 | 56 / 61 | 0 / 0 | 23,954 / 23,950 | 66 / 71 | 56 / 61 | 0 / 0 | 21,045 / 21,044 | 2,946 / 2,947 | 0 / 0 |
| contention | 800 | 93 / 107 | 0 / 0 | 47,922 / 47,932 | 103 / 117 | 93 / 107 | 0 / 0 | 44,387 / 44,439 | 3,604 / 3,552 | 0 / 0 |
| contention | 1,200 | 140 / 124 | 0 / 0 | 71,906 / 71,906 | 152 / 136 | 142 / 126 | 0 / 0 | 67,193 / 67,186 | 4,787 / 4,805 | 0 / 0 |
| contention | 1,600 | 190 / 111 | 0 / 0 | 91,478 / 90,984 | 202 / 121 | 192 / 111 | 0 / 0 | 87,719 / 87,224 | 3,886 / 3,848 | 0 / 0 |
| race | 50 | 8 / 5 | 0 / 0 | 10 / 4 | 3,000 / 3,001 | 8 / 5 | 0 / 0 | 9 / 5 | 0 / 0 | 0 / 0 |
| race | 100 | 84 / 87 | 0 / 0 | 97 / 119 | 5,990 / 5,983 | 84 / 92 | 0 / 0 | 95 / 110 | 0 / 0 | 0 / 0 |
| race | 200 | 4,020 / 4,093 | 0 / 0 | 5,674 / 5,443 | 10,409 / 10,747 | 4,038 / 4,128 | 0 / 0 | 5,630 / 5,384 | 0 / 0 | 0 / 0 |
| race | 400 | 9,502 / 9,656 | 0 / 0 | 18,210 / 18,378 | 16,106 / 16,214 | 9,577 / 9,693 | 0 / 0 | 17,472 / 17,480 | 0 / 0 | 0 / 0 |
| race | 800 | 18,311 / 17,588 | 0 / 0 | 40,046 / 40,950 | 24,482 / 23,126 | 18,372 / 17,640 | 0 / 0 | 41,891 / 42,515 | 0 / 0 | 0 / 0 |
| race | 1,200 | 22,469 / 21,632 | 0 / 0 | 61,140 / 60,571 | 28,284 / 28,548 | 22,113 / 21,859 | 0 / 0 | 65,636 / 65,219 | 0 / 0 | 0 / 0 |
| race | 1,600 | 20,897 / 20,890 | 0 / 0 | 80,581 / 79,374 | 25,934 / 25,282 | 21,126 / 20,773 | 0 / 0 | 86,175 / 84,759 | 0 / 0 | 0 / 0 |

| Chỉ số tích lũy toàn phiên | Phase 2 Run 1 | Phase 2 Run 2 |
|---|---:|---:|
| `pg_stat_wal` (`wal_records` / `wal_fpi` / `wal_bytes`) | 2,153,334 / 5,766 / 218.74 MB (208.60 MiB) | 2,134,901 / 5,787 / 217.68 MB (207.59 MiB) |
| `pg_stat_wal` (`wal_buffers_full`) | 0 | 0 |
| `pg_stat_wal` (`wal_write` và `wal_write_time_ms`) | 130,261 (4,301.41 ms) | 128,673 (4,086.03 ms) |
| `pg_stat_wal` (`wal_sync` và `wal_sync_time_ms`) | 122,976 (339,527.41 ms) | 121,404 (332,842.15 ms) |
| `pg_stat_database` (commit / rollback / deadlock) | 950,481 / 75,907 / 0 | 949,416 / 74,482 / 0 |
| `pg_stat_database` (`blks_hit` / `blks_read` và hit ratio) | 14,428,517 / 34 (99.99976%) | 14,229,296 / 34 (99.99976%) |
| `cinema.booking.db.commit` tổng số lần (`TOTAL_TIME`, `MAX`) | 116,792 (428.85 s, max 92.78 ms) | 116,452 (433.70 s, max 99.94 ms) |
| `cinema.booking.db.commit` (`hold` / `abandon` / `pay`) | 58,436 (213.41 s) / 41,883 (162.56 s) / 16,473 (52.87 s) | 58,266 (215.98 s) / 41,705 (167.50 s) / 16,481 (50.22 s) |

### Kết quả `EXPLAIN (ANALYZE, BUFFERS)` cho các index V12

| Truy vấn | Index sử dụng | Thời gian thực thi (Run 1 / Run 2) | Số dòng (Run 1 / Run 2) | Buffer hit (Run 1 / Run 2) |
|---|---|---:|---:|---:|
| Q1 liệt kê suất chiếu theo ngày (`GET /api/showtimes?date=...`) | `ix_showtime_starts_at` (V4) kèm filter `status <> 'CANCELLED'` và `Incremental Sort` | 0.138 ms / 0.114 ms | 60 / 60 | 3 / 3 |
| Q2 quét và dọn Hold hết hạn (`showtime_id, status, expires_at`) | `ix_booking_showtime_status_expires` (V12) | 0.028 ms / 0.028 ms | 0 / 0 | 3 / 3 |
| Q3 phân trang lịch sử booking (`ORDER BY created_at DESC, id DESC LIMIT 20`) | `ix_booking_customer_created_desc` (V12) | 0.064 ms / 0.040 ms | 20 / 1 | 22 / 4 |

Cả hai lần chạy cho cùng kế hoạch `Index Scan`. Q2 và Q3 dùng trực tiếp hai index V12 không cần `Sort` (Run 2 chọn ngẫu nhiên một khách hàng có 1 booking nên Q3 đọc 1 dòng và 4 buffer hit; Run 1 đọc đủ trang 20 dòng với 22 buffer hit). Q1 chọn `ix_showtime_starts_at` vì dữ liệu seed có 0 suất chiếu bị hủy; trong kịch bản `browse`, kết quả Q1 được phục vụ từ cache `ShowtimeBrowseCache`.

<details>
<summary>Kế hoạch EXPLAIN (ANALYZE, BUFFERS) nguyên văn trên Run 1</summary>

```text
--- Q1: Browse showtimes by date (ix_showtime_scheduled_starts_at) ---
 Incremental Sort  (cost=0.36..6.46 rows=61 width=558) (actual time=0.058..0.106 rows=60 loops=1)
   Sort Key: starts_at, id
   Presorted Key: starts_at
   Full-sort Groups: 2  Sort Method: quicksort  Average Memory: 29kB  Peak Memory: 29kB
   Buffers: shared hit=3
   ->  Index Scan using ix_showtime_starts_at on showtime  (cost=0.29..3.86 rows=61 width=558) (actual time=0.010..0.030 rows=60 loops=1)
         Index Cond: ((starts_at >= '2026-12-20 17:00:00+00'::timestamp with time zone) AND (starts_at < ('2026-12-20 17:00:00+00'::timestamp with time zone + '1 day'::interval)))
         Filter: ((status)::text <> 'CANCELLED'::text)
         Buffers: shared hit=3
 Planning:
   Buffers: shared hit=58
 Planning Time: 0.330 ms
 Execution Time: 0.138 ms

--- Q2: Booking lookup/cleanup by showtime+status+expires (ix_booking_showtime_status_expires) ---
 Index Scan using ix_booking_showtime_status_expires on booking  (cost=0.41..2.64 rows=1 width=16) (actual time=0.015..0.016 rows=0 loops=1)
   Index Cond: ((showtime_id = 'c07dddfc-2d34-4a8a-9655-d534b4552fda'::uuid) AND ((status)::text = 'PENDING'::text) AND (expires_at <= now()))
   Buffers: shared hit=3
 Planning:
   Buffers: shared hit=70
 Planning Time: 0.444 ms
 Execution Time: 0.028 ms

--- Q3: Customer booking history keyset pagination (ix_booking_customer_created_desc) ---
 Limit  (cost=0.41..17.79 rows=20 width=73) (actual time=0.029..0.051 rows=20 loops=1)
   Buffers: shared hit=22
   ->  Index Scan using ix_booking_customer_created_desc on booking  (cost=0.41..208.09 rows=239 width=73) (actual time=0.028..0.049 rows=20 loops=1)
         Index Cond: (customer_id = '4469beda-fc0b-4ffe-a0c5-776f58a05244'::uuid)
         Buffers: shared hit=22
 Planning:
   Buffers: shared hit=15
 Planning Time: 0.126 ms
 Execution Time: 0.064 ms
```

</details>

### Các chỉ số O1 Micrometer khác

| Tên metric Actuator | Số lần ghi nhận (Run 1 / Run 2) | Tổng thời gian (Run 1 / Run 2) | Giá trị lớn nhất (`MAX`, Run 1 / Run 2) | Phân tách chính |
|---|---:|---:|---:|---|
| `cinema.booking.operation` | 593,236 / 590,940 | 1,642.65 s / 1,675.03 s | 128.84 ms / 116.69 ms | Toàn bộ thao tác `hold`, `abandon`, `pay` theo 5 outcome thực tế |
| `cinema.booking.db.query` | 989,257 / 987,618 | 1,251.34 s / 1,249.57 s | 107.96 ms / 104.65 ms | `pre_check` 464,918 / 463,510 (459.37 / 455.59 s), `persist_booking` 134,351 / 132,983 (440.77 / 459.28 s), `find_occupied_seats` 255,717 / 258,222 (161.54 / 137.90 s), `conflict_lookup` 75,915 / 74,717 (135.00 / 140.88 s), `delete_pending` 41,883 / 41,705 (39.04 / 40.43 s), `confirm_update` 16,473 / 16,481 (15.63 / 15.49 s) |
| `cinema.booking.lock.wait` | 134,351 / 132,983 | 440.77 s / 459.28 s | 107.96 ms / 104.65 ms | Thời gian chờ và giữ khóa `showtime_share` |
| `cinema.booking.deadlock.retries` | không khởi tạo | 0 s | 0 ms | Trả HTTP 404 vì có 0 deadlock trong cả hai phiên |
| `cinema.http.conflicts` | 476,444 / 474,488 | không áp dụng | không áp dụng | `seats_taken` 455,436 / 453,551, `customer_has_pending` 21,008 / 20,937, `busy` 0 / 0 |

## Những thay đổi và cải tiến của Phase 2 so với Phase 1

So với commit `4d40ac3` của Phase 1, mã nguồn `cbb42d9` triển khai năm nhóm hạng mục dưới đây.

| Nhóm công việc | Mã hạng mục | Cơ chế kỹ thuật đã triển khai | Tác động đo được và kiểm chứng (`n = 2`) |
|---|---|---|---|
| Hiệu năng truy vấn, cache và đường nóng JVM | P1 đến P20 | Chỉ đọc `seat_id` yêu cầu (P1); tinh chỉnh index V12 (P2); cache layout phòng chiếu bất biến (P3); cài `Persistable<UUID>` và bật `reWriteBatchedInserts=true` (P4, P8); bỏ `BEGIN READ ONLY` và cân bằng pool 40/40 (P5); phân trang keyset (P7); xóa N+1 và bật GZIP (P9); chuyển giữ ghế và thanh toán sang `JdbcClient` CTE kèm padding `IN` (P10, P12); cài `BoundedLruCache` chia shard và cache `AccountService.get` (P13); cache JSON/template và bản nén GZIP sẵn trong `ShowtimeBrowseCache`, bỏ `ShallowEtagHeaderFilter` trên `/api/showtimes` (P11, P14, P20); gộp `FOR SHARE` vào một CTE fast path (P15); giảm overhead chuỗi filter Security, `FastBearerTokenResolver`, cache byte ở `/api/me` (P16); bỏ parse JSON và giới hạn `MAX_PREALLOCATED_VUS = 256` ở `account.js` và `browse.js`, sửa `SLOT_OFFSET` theo `book_slot_span` (P6, P17, P18); thêm `pre_check` thích ứng, bỏ transaction dọn dự phòng khi bên thắng đã bỏ đơn và tránh tạo exception trên đường nóng `409` (P19, P20). | Nâng `max held` của `browse` lên 800 / 800 it/s (2.00x), `book` lên 75 / 75 it/s (1.50x so với Run 1, 100.00% check), `contention` lên 800 / 800 it/s (2.00x đến 4.00x), `race` lên 800 / 800 it/s (2.67x đến 4.00x); giảm rollback `contention` trên 99%; bỏ hoàn toàn `delete_lapsed_holds`; giữ `app.log` sạch 48 INFO, 0 WARN, 0 ERROR suốt 62 step. |
| Kiến trúc mô-đun và xử lý tranh chấp ghế | A1 đến A4, C1 đến C5 | Gom quản lý tồn kho ghế về `SeatInventory` trong `business` (A1 đến A3); giữ lớp `business` thuần JDK theo [ADR 0001](../adr/0001-framework-free-business-layer.vi.md) dưới kiểm soát ArchUnit (A4); triển khai 4 chiến lược tranh ghế ([ADR 0010](../adr/0010-seat-contention-strategies-benchmark-comparison.vi.md), C1); thêm `AntiHoardingGuard` nguyên tử và guard epoch/TTL cho cache (C2, C4); kiểm thử deadlock đa luồng (C3); giữ `expiresAt` thật trong `SeatOccupancy`, khóa theo `Lane` cho `SingleWriterSeatInventory` và xử lý `ShowtimeGone` trong `SeatRowsClaim` (C5). | Toàn bộ 28 step `contention` và `race` trên hai phiên qua kiểm tra SQL với 0 deadlock, 0 ghế trùng và 0 `busy 409`. |
| Bảo mật và độ tin cậy thanh toán | S1 đến S7 | Giới hạn tần suất token bucket Bucket4j ([ADR 0011](../adr/0011-token-bucket-rate-limiting.vi.md), S1); access token ngắn hạn, `refresh_token` xoay vòng (V14) và `TokenBlacklist` (S2); thanh toán idempotent theo `Idempotency-Key` trong `payment_transaction` (V13, S3); bảng `audit_log` chỉ nối thêm (V15, S4); chống giả mạo `X-Forwarded-For`, giới hạn cache JWT và cổng Swagger (S5); HTTP security headers (S6); củng cố `RateLimitingFilter`, kiểm tra độ dài 72 byte của BCrypt và quyền truy cập `/actuator` (S7). | Đóng các lỗ hổng High và Medium của Phase 1; vượt qua Gitleaks, Trivy, Newman và Schemathesis chế độ `not_a_server_error` trên CI (`Schemathesis, every check` vẫn là report-only do 6 lỗi `ST204` ở method `QUERY` và lỗi xác thực trong fuzzing harness). |
| Sửa lỗi biên và chuẩn hóa hợp đồng API | B1 đến B9, D1 | Chặn tràn số `basePrice` (B1); sửa điều kiện `REFUNDED` (B2); bắt đúng constraint trùng email (B3); đồng bộ thứ tự lỗi giữa fake in-memory và PostgreSQL (B4); tắt multipart resolver (B5); trả RFC 9457 `application/problem+json` tại `/error` (B6); tắt ép kiểu scalar sang String (B7); chặn ký tự NUL `\u0000` (B8); xử lý `DateTimeException`, trả `406` với `Accept` không hỗ trợ, khai báo `application/json` và nullable trên OpenAPI 3.1 (B9, D1). | Kiểm thử hồi quy API và hợp đồng OpenAPI pass trên CI. |
| Quan sát, hạ tầng và CI/CD | O1 đến O4, DEP1, DEP2, OPS1 | Bổ sung `BookingMetrics` đo riêng query, commit, lock wait, deadlock retry và `409` (O1); thiết kế kiến trúc đa instance và failover (O2); hạ log WARN khi mất cuộc đua ghế (O3); hạ sampling tracing, access log `WARN`, tái sử dụng meter (O4); vá CVE ở Tomcat, Jackson và nâng Spring Boot lên `4.1.2`, Dockerfile phân tầng ghim digest kèm `HEALTHCHECK` (DEP1, DEP2); thống nhất tên image Phase 2 trên compose/CI và yêu cầu healthcheck fail-fast (OPS1). | Đủ bằng chứng O1 và P19/P20 trong `phase2-evidence.txt`; pipeline build image một lần và kiểm tra Trivy, Newman, Locust smoke xanh trên CI. |

## Giới hạn phương pháp đo, yếu tố gây nhiễu và bước tiếp theo

1. **Kích thước mẫu `n = 2` và dao động ở ranh giới step.** Cả hai phiên chạy trên `Intel Xeon @ 2.20 GHz` (L3 55 MiB) nên 21 trên 31 step chung chênh p95 dưới 10%. Tại `account 1,200`, Run 2 chỉ rơi 3 trên 72,000 iteration trong nhịp đầu (`vus_max = 257`) nhưng bị tính `broke` theo tiêu chí cứng `dropped == 0`. Cần chạy `n >= 3` hoặc nới nhẹ `MAX_PREALLOCATED_VUS` nếu muốn loại bỏ nhiễu khởi tạo ở `account` và `browse`.
2. **Chưa đặt trần `preAllocatedVUs` trên `contention.js` và `race.js`.** Khác với `account.js` và `browse.js` (trần 256 VU), hai kịch bản tranh ghế vẫn mở 1,200 VU ngay từ `t=0` ở mức 1,200 it/s. k6 trên CPU 0 xuất hiện các đợt 93% đến 98%, `http_req_connecting` đỉnh đạt 343.57 đến 1,054.36 ms và `http_req_sending` đỉnh đạt 459.4 đến 672.3 ms, trong khi `http_req_waiting` p95 chiếm phần lớn độ trễ (`453.32 / 462.94 ms` ở `contention 1,200`). Chưa thể tách riêng hoàn toàn phần trễ do lập lịch k6 và hàng đợi accept TCP phía OS/Tomcat cho tới khi đặt trần `MAX_PREALLOCATED_VUS` hoặc cấp thêm CPU cho k6.
3. **Biến nhiễu hạ tầng, cờ runtime và thiếu ablation test.** Số liệu cấp SQL và cache (`account` hit 97.91% đến 97.99%, `browse` không đọc `seat`, `contention` giảm trên 99% rollback) phản ánh trực tiếp mã nguồn Phase 2. Thông lượng tổng còn chịu tác động gộp từ PostgreSQL 16.16, Spring Boot 4.1.2, bốn cờ JVM, pool 40/40, thay đổi kịch bản k6 và việc tắt bốn cờ mặc định (`RATE_LIMIT_ENABLED`, `ANTI_HOARDING_ENABLED`, `TRACING_SAMPLING_PROBABILITY`, `HTTP_ACCESS_LOG_LEVEL`). Chưa có phép đo tách lớp (ablation test) chạy mã Phase 1 trên PostgreSQL 16.16 và pool 40/40 để định lượng riêng từng yếu tố. Trên cấu hình sản phẩm mặc định, rate limit API sẽ chặn tải trước khi đạt các ngưỡng trong báo cáo này.
4. **Giới hạn vật lý `wal_sync` ở `book` và Lock ở `race`.** Trên `book`, `wal_sync_time` chiếm 77.1% đến 86.7% thời gian commit, nên vượt 75 đến 100 it/s trên một node đòi hỏi đĩa NVMe có độ trễ fsync thấp hơn hoặc thay đổi độ bền giao dịch ngoài phạm vi dữ liệu tài chính. Ở `race`, tại 1,200 it/s tỷ lệ `409` đạt 90.70% đến 91.41% và trung bình 1.04 backend chờ Lock dòng `showtime`.
5. **Kế hoạch Q1 và phạm vi một instance.** Truy vấn Q1 trên dữ liệu seed chọn `ix_showtime_starts_at` vì chưa có suất chiếu bị hủy. Toàn bộ số liệu Kaggle đại diện cho một API và một PostgreSQL trên 4 vCPU qua loopback, không có TLS, reverse proxy hay giới hạn container; kiểm thử đa instance và failover cần thực hiện trên staging theo [đề xuất kiến trúc đa instance và failover](../loadtest-v1.md#triển-khai-đa-instance-và-failover). Ngoài ra, benchmark mới bao phủ chiến lược mặc định `SEAT_INVENTORY_STRATEGY=unique`; chưa chạy đối chứng trên Kaggle cho `showtime_lock`, `seat_rows` và `single_writer`.
6. **Bộ dữ liệu nhỏ, tải đơn lẻ và thiếu soak test.** Toàn bộ bảng nằm gọn trong `1GB shared_buffers` (`blks_read = 34`, cache hit ratio 99.99976%) nên chưa kiểm tra độ trễ đọc đĩa thực tế. Mỗi step chỉ kéo dài 60 giây cho một endpoint riêng lẻ; cần thêm bài kiểm thử tải hỗn hợp (`browse` cùng `account` và `book`) và soak test nhiều giờ để kiểm chứng rò bộ nhớ, GC drift và checkpoint của PostgreSQL.

## Tái lập

Toàn bộ output thô của hai phiên (`env.txt`, `phase2-evidence.txt`, `app.log`, từng thư mục step và biểu đồ) nằm trong tab Output của notebook [duongtung1812/kiem-thu-performance-ktpm](https://www.kaggle.com/code/duongtung1812/kiem-thu-performance-ktpm). Báo cáo và sáu biểu đồ trong `docs/phase2/loadtest-phase2/` được dựng trực tiếp từ hai bộ kết quả đã tải về bằng lệnh dưới đây.

```bash
python3 loadtest/report.py <phase2-run1-results>
python3 loadtest/report.py <phase2-run2-results>
python3 loadtest/charts.py --out docs/phase2/loadtest-phase2 \
  phase2-run1=<phase2-run1-results> \
  phase2-run2=<phase2-run2-results>
```
