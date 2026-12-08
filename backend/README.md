# Kstudy API: backend điểm danh

Spring Boot 4 (Kotlin) + PostgreSQL. Spring Boot tự chạy HTTPS (Tomcat nhúng), không có Nginx/reverse proxy. Thay thế Firebase: app Android chỉ gọi REST API,
mọi kiểm tra bảo mật (mật khẩu, quyền, mã QR, vị trí, chữ ký thiết bị) đều thực hiện trên server.

## Chạy nhanh

Cần: Docker **chạy ở chế độ rootful** (daemon chạy bằng root, mặc định của gói Docker Engine; xem mục "Chứng chỉ và quyền đọc khóa riêng"), OpenSSL. Muốn chạy test hoặc `bootRun` thì cần thêm JDK 21.

```bash
cd backend
./scripts/gen-secrets.sh                 # tạo .env: mật khẩu 2 role DB + 4 khóa bí mật ngẫu nhiên (xem .env.example)
./scripts/gen-certs.sh 192.168.1.10      # IP LAN của máy chạy server; in ra pin cho SSL Pinning
docker compose up -d --build
docker compose ps                        # api phải ở trạng thái healthy
curl --cacert certs/ca.crt https://localhost:8443/api/me     # 401 là đúng (chưa có token): chứng tỏ TLS và API đang chạy
```

API ở `https://<IP-LAN>:8443` (cổng đổi bằng `KSTUDY_HTTPS_PORT` trong `.env`). Dùng đúng IP/tên đã đưa cho `gen-certs.sh` (chứng chỉ chỉ hợp lệ cho
các tên đó, `localhost` luôn có). **Không có cổng HTTP và không có chuyển hướng HTTP → HTTPS**: `http://...:8443` bị từ chối (400), client phải gọi `https://`.
Thiếu `certs/server.crt`/`server.key` thì `docker compose up` báo lỗi ngay (hoặc api thoát với thông báo `[KSTUDY-TLS]` tiếng Việt), không bao giờ lặng lẽ chạy HTTP.
Compose KHÔNG dùng `env_file` (U6): `.env` chỉ được dùng để nội suy các biến mà `docker-compose.yml` liệt kê rõ trong `environment:` (bí mật bắt buộc dùng `${VAR:?thông báo}`, thiếu thì `docker compose` dừng và in thông báo tiếng Việt). Thêm biến vào `.env` mà không liệt kê trong compose thì **không** vào container (nên `.env` không thể bật profile khác, tắt TLS hay mở cổng quản trị); muốn chỉnh thêm tham số ứng dụng, thêm dòng vào `environment:` của compose.
Dữ liệu mẫu (`admin`, `gv01`, `gv02`, `sv01`–`sv03`) **tắt mặc định**; bật bằng `APP_SEED_ENABLED=true` trong `.env` khi demo
(mật khẩu mẫu ngẫu nhiên, in ra khi chạy `gen-secrets.sh`).

### Hai role PostgreSQL

Ứng dụng KHÔNG chạy bằng superuser. `docker compose` tạo hai role:

| Role | Biến môi trường | Dùng để | Quyền |
|---|---|---|---|
| Chủ sở hữu (`kstudy`) | `DB_USER`, `DB_PASSWORD` | chạy migration Flyway | sở hữu bảng (là superuser của image postgres) |
| Ứng dụng (`kstudy_app`) | `DB_APP_USER`, `DB_APP_PASSWORD` | ứng dụng chạy lúc vận hành | đọc/ghi bảng nghiệp vụ; trên `audit_logs` chỉ `SELECT`, `INSERT` |

Role ứng dụng do `docker/db-init/01-app-role.sh` tạo khi database được khởi tạo lần đầu; migration `V3__app_role_grants.sql` cấp quyền.
**Nâng cấp từ database cũ** (volume đã có từ trước): script init không chạy lại và V3 sẽ dừng với thông báo thiếu role. Tạo role bằng tay
(`CREATE ROLE kstudy_app LOGIN PASSWORD '...' NOSUPERUSER;`) hoặc xóa volume (`docker compose down -v`, mất dữ liệu) rồi chạy lại.
Còn lại: mật khẩu chủ sở hữu vẫn nằm trong container `api` (Flyway chạy cùng tiến trình); muốn tách hẳn thì chạy migration bằng một container riêng.

### Chứng chỉ và quyền đọc khóa riêng

`./scripts/gen-certs.sh <IP-LAN>` tạo `backend/certs/` (quyền 0700) gồm `server.crt`, `server.key` (0600) và `ca.crt`. **`ca.key` nằm ngoài dự án**
(`$HOME/.kstudy-ca`, đổi bằng `KSTUDY_CA_DIR`): ai có nó ký được chứng chỉ giả cho mọi server mà app đã tin. `docker-compose.yml` chỉ mount **đúng hai tệp**
`server.crt` và `server.key` (chỉ đọc) vào container; không mount cả thư mục.

Container chạy bằng UID 10001 (ghim trong Dockerfile) còn tệp thuộc user của bạn, nên `chmod 600` một mình khiến API không đọc được khóa. Script cấp **ACL** cho
riêng UID 10001 đọc (`setfacl -m u:10001:r`), tệp vẫn 0600 với mọi user khác. Nếu máy không có `setfacl`/ACL, script dừng và gợi ý `sudo chown 10001:10001 certs/server.key`.
**Đừng `chmod 644` để cho chạy**: khóa lộ cho mọi user trên máy.

Hai lưu ý đi kèm cách cấp quyền này (T7, T8):

- **UID 10001 là số cố định, không phải "không ai dùng".** Nếu máy chủ đã có một user thật mang UID 10001 (`getent passwd 10001`), user đó cũng đọc được `server.key`
  qua ACL. `gen-certs.sh` kiểm tra điều này và **cảnh báo** khi gặp; hãy đổi UID của user đó, hoặc đổi cả `adduser -u` trong `Dockerfile` lẫn `KSTUDY_API_UID` trong script.
- **Cần Docker rootful.** Với Docker rootless (hoặc Podman rootless) UID 10001 trong container bị ánh xạ sang một UID phụ (subuid) của user chạy Docker chứ không phải 10001
  trên máy chủ, nên ACL `u:10001` không trao quyền đọc cho đúng tiến trình trong container và API không đọc được khóa (container thoát ngay với thông báo của
  `TlsFailFastListener`). Chế độ rootless **không được hỗ trợ** ở cấu hình này; muốn dùng thì phải tự cấp quyền đọc `server.key` cho UID phụ tương ứng.

### HTTPS, cổng và địa chỉ IP client

- Cổng HTTPS 8443 (>1024 nên container không cần `NET_BIND_SERVICE`; `cap_drop: [ALL]`, không thêm capability nào). TLS 1.2 và 1.3, chỉ suite ECDHE + AEAD
  (`application-tls.yml`); HSTS bật trên HTTPS. Kiểm bằng OpenSSL trên docker compose thật: TLS 1.0/1.1 bị từ chối, suite CBC và RSA tĩnh bị từ chối.
- Cổng quản trị 8081 (chỉ `health`) nghe `127.0.0.1` **trong container**, không publish; chỉ dùng cho healthcheck của Docker. Bộ lọc rate limit **không** áp cho cổng này,
  nhưng nó không tới được từ ngoài (đã thử từ máy chủ và từ container khác: kết nối bị từ chối). Mọi endpoint actuator khác không bật (`/actuator/env` trả 401).
  Valve chặn đọc bỏ thân (`DisableSwallowOnUnreadBodyValve`) và trần extension/trailer có lẽ cũng **không** áp cho cổng này (customizer không sang context con của cổng quản trị, V4): chấp nhận vì cổng chỉ nghe `127.0.0.1` trong container.
- **Không tin header proxy** (`forward-headers-strategy: none`, không có `APP_TRUSTED_PROXIES`, không có `server.tomcat.remoteip.*`): IP client là IP của kết nối TCP, cho cả rate limit
  lẫn audit. Giả `X-Forwarded-For`/`Forwarded`/`X-Real-IP` không đổi gì (xem `ClientIpSpoofingTest`, và đã thử trên compose thật).
- Lưu ý khi chạy qua Docker: kết nối từ chính máy chủ qua `localhost` được docker-proxy chuyển và hiện ra là IP gateway của mạng Docker (vd 172.x.0.1), nên mọi kết nối từ
  máy đó dùng chung một bộ đếm rate limit; kết nối qua IP LAN thì giữ đúng IP nguồn. Cổng chỉ publish IPv4 (`0.0.0.0`) có chủ ý, vì mạng Docker không bật IPv6 và IPv6 sẽ bị gộp thành một IP (R9).
  Muốn chỉ nghe máy này: `KSTUDY_BIND_ADDRESS=127.0.0.1`.

Chạy `./gradlew bootRun` với HTTPS (tùy chọn): `SPRING_PROFILES_ACTIVE=tls KSTUDY_TLS_CERT=certs/server.crt KSTUDY_TLS_KEY=certs/server.key ./gradlew bootRun`.
Mặc định `bootRun` chạy HTTP thường trên cổng 8080 cho phát triển (profile `tls` không bật); image Docker luôn bật `tls` và `APP_TLS_REQUIRED=true`.

Khi phát triển (không build lại image): `docker compose up -d db` rồi `./gradlew bootRun`; API chạy tại `http://localhost:8080`.

### Lớp bảo vệ thay Nginx

| Trước đây (Nginx) | Bây giờ | Còn thiếu gì |
|---|---|---|
| Timeout đọc header/body (slowloris) | `server.tomcat.connection-timeout` **8s**, `keep-alive-timeout` 10s, `max-connections` 300, `accept-count` 50, `threads.max` 50, header tối đa 8 KB, chunk-extension/trailer tối đa 256 byte; **hạn TỔNG thời gian đọc thân** do `RequestBodyGuardFilter`: JSON 10s, multipart 90s (`app.limits.json-read-timeout`, `multipart-read-timeout`), quá hạn thì 408 + đóng kết nối (hạn được kiểm cả trước khi đọc, không chỉ sau mỗi lần đọc trả byte) | thời gian giữ luồng thực tế tối đa = hạn + một lần chờ byte (<= `connection-timeout` 8s) |
| `client_max_body_size` | **`RequestBodyGuardFilter` (chạy TRƯỚC Spring Security)**: thân không phải multipart tối đa 64 KB (`app.limits.max-body-bytes`): `Content-Length` lớn hơn thì **413** `BODY_TOO_LARGE` + `Connection: close` mà không đọc thân; request có `Transfer-Encoding` (chunked) bị **411** `LENGTH_REQUIRED` ngay (OkHttp luôn gửi `Content-Length`), nên không còn đường chunked lách hạn 10s/90s hay nhỏ giọt chunk-extension/trailer. Lớp thứ hai: Jackson `StreamReadConstraints` (chuỗi <= 16.000 ký tự, tài liệu <= 64 KB). Multipart: `spring.servlet.multipart.*` (5 MB/tệp, 17 MB/request, 413 theo `Content-Length` trước khi đọc) | |
| Chỉ route cần upload mới nhận multipart | chỉ nhận **`multipart/form-data`** và chỉ ở `POST /api/classes/{id}/leave-requests`; `multipart/mixed` và các loại `multipart/*` khác bị 415 ở mọi đường dẫn (trước đây `getParts()` của Tomcat đọc thẳng luồng gốc, lách hạn 90s: U3); mọi chỗ khác (kể cả `/api/auth/login`) trả **415** `MULTIPART_NOT_ALLOWED` ngay, không đọc thân (T3: kẻ chưa đăng nhập không giữ được luồng/chỗ upload) | |
| Đệm file upload ra đĩa của Nginx | multipart tạm nằm trong `/tmp` là tmpfs 48 MB (RAM, bản rõ không xuống đĩa); `RequestBodyGuardFilter` tự phân tích multipart bằng bộ phân tích của Tomcat qua luồng có hạn thời gian | |
| `limit_conn` số tải/gửi đồng thời | semaphore toàn hệ thống: tải tối đa 4 (giữ tới khi ghi xong), gửi đơn tối đa 2; **thêm trần theo người dùng**: 1 upload, 2 lượt tải mỗi người, sinh viên không chiếm hết chỗ tải (chừa `max(1, tổng/4)` chỗ cho giảng viên/admin khi tổng >= 2); hết chỗ trả 429 ngay, không xếp hàng | |
| `limit_conn` theo IP | **`ConcurrentRequestLimitFilter`**: tối đa 8 request ĐANG XỬ LÝ cùng lúc mỗi IP kết nối (`app.limits.max-concurrent-requests-per-ip`); request thứ 9 trả 429 ngay. Cổng quản trị 8081 không áp. Request tải tệp tính tới lúc bắt đầu ghi bất đồng bộ (phần ghi do trần tải và `download-timeout` kiểm soát) | NAT dùng chung IP (Wi-Fi trường): nhiều sinh viên sau một IP cùng chia 8 request đồng thời; khai dải NAT bằng `app.rate-limit.trusted-nat-cidrs` (biến `APP_RATE_LIMIT_TRUSTED_NAT_CIDRS` trong `.env`, compose đã truyền vào) (nhân trần lên `trusted-nat-multiplier` = 10 lần, nhưng trần đồng thời của IP trong dải bị kẹp ở `server.tomcat.threads.max / 2` = 25 và không thấp hơn trần gốc: nhân thẳng 8 x 10 = 80 lớn hơn cả 50 luồng thì một máy trong dải tin cậy chiếm hết luồng, V2) hoặc nới `app.limits.max-concurrent-requests-per-ip` |
| Request bị từ chối vẫn bị đọc bỏ thân | **`DisableSwallowOnUnreadBodyValve`** (valve đầu pipeline Tomcat, `config/TomcatBodyHardening.kt`): sau khi ứng dụng xử lý xong mà thân chưa đọc hết thì tắt việc đọc bỏ thân của Tomcat và đóng kết nối sau khi trả lời (`Connection: close`). Quan trọng vì `Http11Processor.endRequest()` đọc bỏ thân SAU khi filter đã nhả chỗ đồng thời theo IP: client khai `Content-Length` rồi im, hoặc gửi chunk-extension nhỏ giọt (không tính là byte dữ liệu), giữ được luồng sau khi bị 401/429. Thêm `server.tomcat.max-swallow-size: 0`, `max-extension-size`/`max-trailer-size` 256, `connection-timeout` 8s. Bộ lọc không còn đọc nốt phần dư (đã đo không có tác dụng, đã xóa) | client mở lại kết nối sau mỗi request bị từ chối khi chưa gửi hết thân |
| `limit_req` | hai tầng (U4): `RateLimitFilter` theo IP kết nối (đăng nhập 10/phút chặt; endpoint đã xác thực chỉ là lưới đỡ cao: điểm danh 300, chung 1200, tải 300; refresh/logout 60 tách riêng) + `UserRateLimitFilter` theo id trong token, chạy SAU Spring Security (auth 10, điểm danh 20, chung 120, tải 30 mỗi phút) + `LoginRateLimiter` theo tên đăng nhập. Thứ tự: IP -> đồng thời theo IP -> giới hạn thân -> Spring Security -> theo người dùng -> chỗ upload (`FilterOrderTest`) | NAT: khai `app.rate-limit.trusted-nat-cidrs` nếu nhiều người sau một IP dùng endpoint đã xác thực (điểm danh, chung, tải tệp) cùng lúc. Hệ số này KHÔNG áp cho đăng nhập/đăng ký (`auth-per-minute`) và refresh/logout (`refresh-per-minute`): hai nhóm chưa xác thực giữ trần gốc (10 và 60 mỗi phút mỗi IP) kể cả với IP trong dải tin cậy (V2). Nếu cả lớp sau một IP phải đăng nhập cùng lúc thì tăng thẳng `auth-per-minute`/`refresh-per-minute` (biết rằng mọi IP đều được nới) |
| Đọc chậm (slow-read) khi tải tệp | stream từng khối 64 KB, trần tổng thời gian ghi `app.storage.download-timeout` (30s) rồi cắt phản hồi và nhả chỗ (cả khi async bị hủy trước khi chạy: onCompletion/onTimeout/onError) | |

**Không thay được (giới hạn còn lại, nên nêu trong báo cáo):**
- **Dải NAT tin cậy (N3)**: trần đồng thời đã kẹp ở `threads.max/2` nhưng tính THEO TỪNG IP, không chung cho cả dải. Chỉ khai IP cổng NAT dạng `/32` (hoặc dải rất nhỏ) trong `APP_RATE_LIMIT_TRUSTED_NAT_CIDRS`, KHÔNG khai cả subnet LAN: một máy trong dải tự gán thêm IP phụ là nhân đôi được số luồng chiếm.
- Không còn giới hạn **số kết nối TCP theo từng IP** (chỉ còn giới hạn số request đang xử lý theo IP). Một IP vẫn mở được tới `max-connections` (300) kết nối rảnh (không gửi gì: bị `connection-timeout` 8s cắt); chúng không tốn luồng xử lý.
- Không có **tốc độ tối thiểu** thật sự: client gửi thân chậm nhưng vẫn trong hạn 10s (JSON) hoặc 90s (multipart) giữ được một luồng và một trong 8 chỗ của IP đó tới hết hạn. Một IP không chiếm được quá 8 luồng; nhiều IP (botnet) vẫn có thể chiếm cả 50 luồng. Muốn chống triệt để thì cần reverse proxy đệm thân hoặc tường lửa theo IP.
- Hạn thời gian đọc thân tính từ lần đọc đầu tiên của ứng dụng; client im lặng hoàn toàn (không gửi byte nào) bị `connection-timeout` cắt, không phải hạn này.
- Hết RAM/OOM thì JVM thoát (`-XX:+ExitOnOutOfMemoryError`) và `restart: unless-stopped` khởi động lại; nếu lỗi cấu hình lặp lại (vd khóa không đọc được) container sẽ **khởi động lại liên tục** thay vì dừng hẳn. Thân JSON không còn là đường làm hết heap (T1: 413 + giới hạn Jackson; đã thử trên compose thật với thân 80 MB: 413 nhanh, `RestartCount = 0`).
- Phần phân tích multipart dùng lớp của Tomcat (`org.apache.tomcat.util.http.fileupload`, `ApplicationPart`) trực tiếp để đọc qua luồng có hạn thời gian: nâng cấp Tomcat có thể đổi các lớp này (đã có test `RequestBodyLimitTomcatTest`, `SlowRequestBodyTest` phát hiện).
- **Hạn chế còn lại (U2): cạn kết nối ở pha header.** Chưa có luồng xử lý nào bị giữ, nhưng một IP (hoặc vài IP) mở đủ 300 kết nối rồi gửi header nhỏ giọt cách nhau dưới 8s thì chiếm hết `max-connections` và người dùng thật không kết nối được. Ứng dụng không sửa trọn được vì bộ lọc chỉ chạy sau khi header đã đọc xong. Cách giảm: (1) giới hạn kết nối TCP theo IP ở mức hệ điều hành, trong chain `DOCKER-USER` (chạy trước luật của Docker), ví dụ giữ tối đa 30 kết nối mới tới cổng 8443 mỗi IP nguồn: `sudo iptables -I DOCKER-USER -p tcp --dport 8443 -m connlimit --connlimit-above 30 --connlimit-mask 32 -j REJECT --reject-with tcp-reset` (dùng `-m conntrack --ctorigdstport 8443` thay cho `--dport` nếu Docker đã DNAT cổng; kiểm tra bằng `sudo iptables -L DOCKER-USER -n -v`; nhớ lưu luật để còn sau khi khởi động lại); (2) nếu có lúc cho máy chủ ra Internet thì đặt một reverse proxy đệm (đọc trọn header/thân trước khi chuyển tiếp) trước ứng dụng; (3) xem lại `server.tomcat.max-connections` và `connection-timeout` cùng nhau: hạ `connection-timeout` thì rút ngắn thời gian mỗi kết nối rảnh chiếm chỗ nhưng client di động chậm dễ bị cắt hơn. Đồ án chạy demo trong LAN nên chưa bật các biện pháp này.
- Muốn có lại các lớp còn thiếu thì cần một reverse proxy hoặc tường lửa/giới hạn kết nối ở mức hệ điều hành; đồ án này cố ý không dùng.

Ngân sách RAM (`mem_limit: 1g`): heap 45% = 460 MB, metaspace 128, code cache 64, direct 64, stack luồng ~75, GC ~46, bộ đệm TLS 300 kết nối x 70 KB ~21, tmpfs 48: tổng khoảng 906 MB, dư khoảng 118 MB (tính chi tiết ở `Dockerfile`).

Test: `./gradlew test`. Testcontainers tự bật PostgreSQL trong Docker.

## Cấu trúc: chia package theo tính năng

```
src/main/kotlin/vn/edu/actvn/kstudy/api/
├── config/       AppProperties, SecurityConfig (JWT, RBAC), WebConfig, ClockConfig
├── common/       ApiException, GlobalExceptionHandler, RateLimitFilter, PageResponse
├── security/     AuthUser, AccessGuard (chống IDOR), PasswordChangeRequiredFilter
├── crypto/       CryptoService (AES-256-GCM, blind index), converter mã hóa cột, Hashing
├── auth/         đăng nhập, khóa tài khoản, JWT + refresh token xoay vòng, đổi mật khẩu
├── user/         hồ sơ cá nhân; admin quản lý người dùng
├── device/       device binding (khóa EC trong Android Keystore), admin duyệt đổi máy
├── classroom/    lớp học, thành viên
├── attendance/   phiên điểm danh, QR/PIN ký HMAC, check-in, chỉnh sửa thủ công
├── audit/        audit log dạng hash chain
└── dev/          DataSeeder (chỉ bật khi demo)
src/main/resources/db/migration/   schema (Flyway): thêm file V2__..., không sửa V1
```

Trong mỗi package: **Controller** (nhận request, `@Valid`, `@PreAuthorize`) → **Service** (nghiệp vụ,
kiểm tra quyền sở hữu, `@Transactional`, ghi audit) → **Repository** (Spring Data JPA). Không trả entity
ra API, luôn dùng DTO.

## Cơ chế bảo mật nằm ở đâu

| Yêu cầu | Vị trí | Test chứng minh |
|---|---|---|
| bcrypt + salt (cost 12), chính sách mật khẩu | `auth/AuthService`, `auth/PasswordPolicy` | `mat khau yeu bi tu choi` |
| Khóa tài khoản sau 5 lần sai, không lộ tài khoản tồn tại | `auth/AuthService.login` | `sai mat khau 5 lan...`, `thong bao loi giong nhau...` |
| Rate limiting (theo IP kết nối, đăng nhập còn theo tên đăng nhập, tải tệp có giới hạn riêng; đầy bộ đếm thì fail-open + cảnh báo) | `common/RateLimitFilter`, `auth/LoginRateLimiter` | `RateLimitSpoofingTest`, `LoginUsernameRateLimitTest`, `LeaveDownloadRateLimitTest`, `RateLimitKeyCapTest`, `RateLimitOverflowWarningTest` |
| Giới hạn thân request (64 KB JSON → 413, hạn tổng thời gian đọc → 408, multipart chỉ ở một chỗ → 415) và số request đồng thời theo IP (8 → 429) | `common/RequestBodyGuardFilter`, `common/ConcurrencyLimits` (`ConcurrentRequestLimitFilter`), `config/JacksonLimitsConfig`, `server.tomcat.max-swallow-size: 0` | `RequestBodyLimitTest`, `ConcurrentRequestLimitTest`, `SlowRequestBodyTest`, `RejectedRequestSwallowTest`, `UploadAbuseTest` |
| Giới hạn tải/gửi đồng thời toàn hệ thống và theo người dùng (429 ngay, giữ chỗ tới khi ghi xong) | `leave/LeaveRequestService.download`, `common/UploadConcurrencyFilter` | `LeaveDownloadSlowReaderTest`, `UploadConcurrencyFilterTest` |
| IP client không bị giả bằng `X-Forwarded-For` | `forward-headers-strategy: none` (không tin proxy), `AuditService` | `ClientIpSpoofingTest`, `AuditIpTest` |
| Role DB không phải superuser, audit_logs chỉ thêm | `V3__app_role_grants.sql`, `docker/db-init/` | `AppRolePrivilegesTest`, `AppRoleRuntimeTest` |
| JWT 15 phút, refresh token băm + xoay vòng + phát hiện dùng lại | `auth/TokenService` | `refresh token bi dung lai...` |
| RBAC | `config/SecurityConfig`, `@PreAuthorize` | `phan quyen theo vai tro` |
| Chỉ truy cập dữ liệu lớp của mình (IDOR) | `security/AccessGuard` | `giang vien khac khong xem duoc ma...` |
| Mass assignment | DTO không có trường `role` | `tu dang ky khong the tu chon vai tro ADMIN` |
| Bắt buộc đổi mật khẩu tạm | `security/PasswordChangeRequiredFilter` | `tai khoan mat khau tam...` |
| QR động ký HMAC, hạn ~30 giây, chống sửa | `attendance/QrCodeService` | `QR chup lai...het han`, `QR bi sua sessionId...` |
| Mỗi sinh viên điểm danh 1 lần mỗi phiên | `UNIQUE(session_id, student_id)` | `...khong the diem danh lan hai` |
| Device binding (chữ ký ECDSA) | `device/`, `attendance/CheckInService` | `yeu cau ky bang khoa cua may khac...`, `doi may phai cho admin duyet...` |
| Chống gửi lại yêu cầu (replay) | `timestamp` trong nội dung được ký | `gui lai yeu cau cu (replay)...` |
| GPS geofence, chặn vị trí giả | `CheckInService.checkLocation` | `ngoai pham vi lop hoc hoac gia lap vi tri...` |
| Chặn root / emulator | `attendance/IntegrityPolicy` (chỗ để tích hợp Play Integrity) | `thiet bi root bi tu choi` |
| Chống SQL Injection | Spring Data JPA (truy vấn tham số hóa), `@Valid` | |
| AES-256-GCM cho email, SĐT, vị trí | `crypto/CryptoService`, `@Convert` trên entity | `email va so dien thoai duoc ma hoa...` |
| Audit log không sửa được + phát hiện can thiệp | `audit/AuditService`, trigger trong `V1__init.sql` | `audit log khong sua duoc...` |
| HTTPS/TLS 1.2+ (ECDHE + AEAD), HSTS, không có cổng HTTP, thiếu chứng chỉ thì không khởi động | `application-tls.yml`, `config/TlsFailFastListener`, `config/SecurityConfig`, `docker-compose.yml` | `TlsServerTest`, `TlsFailFastListenerTest`, `TlsManagementRateLimitTest` |
| Container: không capability, hệ thống file chỉ đọc, khóa riêng chỉ mount đọc | `docker-compose.yml`, `Dockerfile`, `scripts/gen-certs.sh` | (kiểm bằng `docker compose` thật, không có test tự động) |
| Đổi mật khẩu/cập nhật hồ sơ/admin không ghi đè lẫn nhau (`@DynamicUpdate` + `@Version`, V5; xung đột → 409 `UPDATE_CONFLICT`); bcrypt đổi mật khẩu ngoài transaction | `auth/AuthService.changePassword`, `user/User`, `UserRepository.changePasswordIfUnchanged`, `V5__user_version.sql` | `AccountUpdateRaceTest`, `ChangePasswordPoolTest` |
| Đăng nhập không ghi đè dòng người dùng; xoay vòng refresh token nguyên tử | `auth/AuthService.login`, `UserRepository.resetLoginStateIfUnchanged`, `RefreshTokenRepository.revokeIfActive` | `LoginOverwriteRaceTest`, `RefreshRotationRaceTest`, `LoginUnknownUserAuditTest` |

## API

| Method | Đường dẫn | Vai trò |
|---|---|---|
| POST | `/api/auth/login`, `/api/auth/refresh`, `/api/auth/logout` | công khai |
| POST | `/api/auth/register` (tắt mặc định, `APP_ALLOW_SELF_REGISTER`) | công khai |
| POST | `/api/auth/change-password` | đã đăng nhập |
| GET, PUT | `/api/me` | đã đăng nhập |
| GET | `/api/classes`, `/api/classes/{id}` | theo vai trò |
| GET | `/api/classes/{id}/students` | GV của lớp, admin |
| POST, GET | `/api/classes/{id}/sessions` | GV của lớp, admin |
| GET | `/api/sessions/{id}/code` (QR + PIN hiện tại) | GV của lớp, admin |
| GET | `/api/sessions/{id}/records` | GV của lớp, admin |
| PUT | `/api/sessions/{id}/records/{studentId}` (sửa thủ công, bắt buộc lý do) | GV của lớp, admin |
| POST | `/api/sessions/{id}/close` | GV của lớp, admin |
| POST | `/api/devices`, GET `/api/devices/me` | sinh viên |
| POST | `/api/attendance/check-in`, GET `/api/attendance/me` | sinh viên |
| GET, POST, PUT | `/api/admin/users`, `/api/admin/users/{id}/reset-password`, `/api/admin/users/{id}/enabled` | admin |
| POST, DELETE | `/api/admin/classes`, `/api/admin/classes/{id}/members[/{studentId}]` | admin |
| GET, POST | `/api/admin/devices/pending`, `/api/admin/devices/{id}/approve`, `/{id}/revoke` | admin |
| GET | `/api/admin/audit-logs`, `/api/admin/audit-logs/verify` | admin |

Lỗi luôn có dạng `{"code": "...", "message": "..."}`. App xử lý theo `code`, hiển thị `message` cho người dùng.

## Phía app Android cần làm

1. **Device binding:** sau khi đăng nhập, tạo khóa trong Keystore rồi gửi `publicKey` lên `POST /api/devices`.
   ```kotlin
   val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
   kpg.initialize(KeyGenParameterSpec.Builder("kstudy_device", KeyProperties.PURPOSE_SIGN)
       .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
       .setDigests(KeyProperties.DIGEST_SHA256).build())
   val publicKey = Base64.encodeToString(kpg.generateKeyPair().public.encoded, Base64.NO_WRAP)
   ```
2. **Điểm danh:** ký đúng chuỗi sau bằng `Signature.getInstance("SHA256withECDSA")` (xem `CheckInRequest`):
   ```
   KSTUDY-CHECKIN-V1\n<qrToken|rỗng>\n<PIN viết hoa|rỗng>\n<lat %.7f|rỗng>\n<lng %.7f|rỗng>\n<timestamp ms>
   ```
   Định dạng số bằng `Locale.ROOT` để luôn dùng dấu chấm thập phân.
3. **SSL Pinning:** đưa `certs/ca.crt` vào `res/raw/`, khai báo trong `network_security_config.xml`
   (`<trust-anchors>` + `<pin-set>` với hai pin do `gen-certs.sh` in ra: pin của chứng chỉ server và của CA).
4. **Lưu token:** lưu refresh token đã mã hóa bằng khóa trong Android Keystore, không lưu dạng rõ trong SharedPreferences.

## Giới hạn hiện tại (nên nêu trong báo cáo)

- Thu hồi access token (V7): khi admin khóa tài khoản/đặt lại mật khẩu/đổi vai trò hoặc người dùng đổi mật khẩu, mọi access token cũ bị 401 `TOKEN_REVOKED` (so claim `tv` với `users.token_version`, migration V6), trễ tối đa `app.jwt.revocation-cache-ttl` (mặc định 5 giây, đệm trong RAM theo id người dùng; 0 = kiểm DB mỗi request). Mỗi request đã xác thực tốn thêm một truy vấn theo khóa chính khi hết đệm. Token cấp trước V7 bị từ chối (đăng nhập lại). Sửa hồ sơ và đăng nhập thêm máy không thu hồi token.
- Bộ đếm 401 theo IP (V3): mỗi IP tối đa 60 phản hồi 401/phút (`app.rate-limit.unauthorized-per-minute`) từ endpoint đã xác thực, vượt thì 429 cho request kế tiếp tới endpoint cần xác thực (đăng nhập/refresh/logout vẫn dùng được); dải NAT tin cậy được nhân hệ số như nhóm chung. Đây là bộ đếm trong RAM như các bộ đếm khác. `/actuator/health` chỉ công khai trên cổng quản trị (profile tls); khi `bootRun` nó công khai và tính vào nhóm chung.
- Rate limit đếm trong RAM, chỉ đúng khi chạy một instance API.
- Cờ `rooted`/`emulator`/`mockLocation` do app tự báo nên có thể bị Frida vượt qua; cần tích hợp Play Integrity (`IntegrityPolicy`).
- Tệp minh chứng vẫn được mã hóa/giải mã **trọn tệp trong RAM** (mã hóa theo luồng chưa làm); chỉ phần GHI phản hồi là stream từng khối 64 KB. Mỗi lượt tải tốn khoảng vài chục MB; chặn bằng rate limit tải, semaphore tải/gửi đồng thời, `mem_limit` và `-XX:MaxRAMPercentage`.
- Chưa làm trong vòng này: mã hóa tệp theo luồng, R10, L2, L6, R12.
- AES-GCM của tệp/cột chưa gắn AAD (đổi chỗ hai tệp trên đĩa nếu có quyền ghi vào thư mục lưu trữ); hash chain audit dùng SHA-256 thường, chưa dùng HMAC.
- Tệp mồ côi trên đĩa khi xóa lớp (CASCADE) chưa có job dọn.
- Chưa làm: quên mật khẩu qua email, thống kê/xuất Excel, thông báo.
