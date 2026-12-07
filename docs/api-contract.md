# Hợp đồng API Kstudy

> Đổi API thì cập nhật file này trước, rồi mới sửa code. Hiện file chỉ có mục "Đơn xin nghỉ" cùng các quy ước chung (giới hạn tần suất, đường dẫn, ký tự điều khiển, phân quyền); các mục khác (auth, user, lớp học, điểm danh, thiết bị, audit) sẽ bổ sung sau.

## Quy ước chung

- Địa chỉ gốc: **`https://<máy chủ>:8443/api`** (docker compose; cổng đổi bằng `KSTUDY_HTTPS_PORT`). Spring Boot tự chạy HTTPS (TLS 1.2/1.3, suite ECDHE + AEAD), **không còn Nginx** và **không có cổng HTTP thường**: gọi `http://...:8443` bị từ chối (400, không có dữ liệu API), **không có chuyển hướng HTTP -> HTTPS**, client phải gọi thẳng `https://`. Mọi phản hồi HTTPS có `Strict-Transport-Security: max-age=31536000 ; includeSubDomains`. Chứng chỉ server do CA riêng ký (`scripts/gen-certs.sh`); app ghim chứng chỉ/khóa công khai của server.
- Gốc đường dẫn: `/api`. Xác thực bằng header `Authorization: Bearer <accessToken>`. JSON dùng camelCase, thời gian ISO-8601 UTC, ngày `yyyy-MM-dd`.
- Danh sách có phân trang trả về `{ "items": [...], "page": 0, "size": 20, "totalItems": 42 }`. Tham số `page` (từ 0, tối đa 10000; lớn hơn trả **400** `INVALID_PAGE`), `size` (1..100, mặc định 20).
- Lỗi: `{ "code": "MÃ_LỖI", "message": "thông báo tiếng Việt", "fields": { "tên trường": "lý do" } }` (`fields` chỉ có ở `VALIDATION_FAILED` và `IMPORT_CONFLICT` (bước 15); ở mọi lỗi khác thân **không có** khóa `fields`, không phải `"fields": null`).
- Quy tắc quyền: sai vai trò trả **403** `FORBIDDEN`; đúng vai trò nhưng không sở hữu/không thuộc lớp (hoặc id không tồn tại) trả **404** `NOT_FOUND`, hai trường hợp sau không phân biệt được. Không có/sai/hết hạn token trả **401** (do Spring Security, kèm header `WWW-Authenticate`, thân trả lời có thể rỗng). **Access token bị thu hồi (V7, bước 13)**: token còn hạn nhưng tài khoản đã bị admin vô hiệu hóa, admin đặt lại mật khẩu, đổi vai trò, hoặc chính người dùng đổi mật khẩu thì mọi access token cấp TRƯỚC đó trả **401** `TOKEN_REVOKED` (thân `{"code":"TOKEN_REVOKED","message":"..."}`, kèm `WWW-Authenticate: Bearer error="invalid_token"`) ở **mọi** endpoint, thay vì còn dùng được tới 15 phút. Server so claim `tv` trong token với `users.token_version` (V6) ở từng request; độ trễ tối đa giữa lúc admin bấm và lúc token cũ bị từ chối là `app.jwt.revocation-cache-ttl` (mặc định **5 giây**). Sửa hồ sơ (`PUT /api/me`) và đăng nhập thêm một máy **không** thu hồi token. Token cấp trước V7 (không có claim `tv`) bị từ chối. Refresh token của các luồng này đã bị thu hồi sẵn, nên khi nhận `TOKEN_REVOKED` app gọi refresh sẽ nhận `INVALID_REFRESH_TOKEN` (trừ luồng đổi mật khẩu: máy đổi mật khẩu đã nhận cặp token MỚI trong phản hồi `change-password`, các máy khác phải đăng nhập lại). Client coi `TOKEN_REVOKED` như 401 thường: thử refresh một lần, thất bại thì về màn đăng nhập. Token MỚI (vừa nhận từ `change-password` hoặc đăng nhập lại) dùng được **ngay**, không phải chờ hết độ trễ (M1). `login`, `refresh`, `logout`, `register` không kiểm thu hồi: lỡ gửi kèm token đã thu hồi vẫn chạy bình thường (nhưng app không nên gửi `Authorization` tới bốn endpoint này).
- Giới hạn tần suất (bước 10, U4): vượt ngưỡng trả **429** `RATE_LIMITED` kèm header `Retry-After` (giây). Có **hai tầng**:
  - **Theo IP của kết nối TCP** (các header `X-Forwarded-For`, `Forwarded`, `X-Real-IP` do client gửi **bị bỏ qua hoàn toàn**, cả cho giới hạn lẫn IP ghi trong audit). Với endpoint **chưa xác thực** trần này là trần thật: `/api/auth/login` và `/api/auth/register` **10 lần/phút/IP** (`app.rate-limit.auth-per-minute`). `POST /api/auth/login` còn bị giới hạn **10 lần/phút theo tên đăng nhập** (không phân biệt hoa thường, bỏ khoảng trắng hai đầu), đổi IP cũng không né được. `POST /api/auth/refresh` và `POST /api/auth/logout` có bộ đếm RIÊNG theo IP: **60 lần/phút** (`refresh-per-minute`), không còn dùng chung với đăng nhập. Với endpoint **đã xác thực**, trần theo IP chỉ là **lưới đỡ** cao để nhiều người sau cùng một IP (Wi-Fi trường, NAT) không chặn nhau: điểm danh **300**/phút/IP (`check-in-per-minute`), endpoint còn lại **1200**/phút/IP (`general-per-minute`), tải tệp minh chứng **300**/phút/IP (`download-per-minute`).
  - **Theo người dùng** (id trong token, bộ lọc chạy SAU bước xác thực, không phụ thuộc IP) là trần thật của endpoint đã xác thực: `/api/auth/*` đã xác thực (đổi mật khẩu...) **10 lần/phút/người**, điểm danh **20 lần/phút/người**, endpoint còn lại **120 lần/phút/người**, **tải tệp minh chứng thêm 30 lần/phút/người** (`app.rate-limit.user-auth-per-minute`, `user-check-in-per-minute`, `user-general-per-minute`, `user-download-per-minute`). Một lớp 60 sinh viên cùng điểm danh qua một IP không bị 429 vì IP; một tài khoản spam vẫn bị 429.
  - **NAT tin cậy** (tùy chọn): `app.rate-limit.trusted-nat-cidrs` (biến môi trường `APP_RATE_LIMIT_TRUSTED_NAT_CIDRS`, phân tách bằng dấu phẩy; mặc định rỗng) liệt kê dải CIDR (IPv4/IPv6) của mạng NAT; IP kết nối nằm trong dải được nhân các trần THEO IP lên `trusted-nat-multiplier` lần (mặc định 10), **trừ** hai nhóm chưa xác thực: đăng nhập/đăng ký (`auth-per-minute`) và refresh/logout (`refresh-per-minute`) **không bao giờ được nhân** (V2, bước 12). Trần số request ĐỒNG THỜI theo IP của IP trong dải cũng bị kẹp: `min(max-concurrent-requests-per-ip x hệ số, server.tomcat.threads.max / 2)` (và không thấp hơn trần gốc), để một máy trong dải tin cậy không chiếm hết luồng xử lý. Chỉ dùng IP của socket, không bao giờ đọc header.
  - **Bộ đếm 401 theo IP (V3, bước 13)**: mỗi IP chỉ được sinh tối đa **60 phản hồi 401/phút** (`app.rate-limit.unauthorized-per-minute`) từ các endpoint **đã xác thực** (token sai/hết hạn/bị thu hồi hoặc không token). Vượt thì mọi request kế tiếp từ IP đó tới endpoint cần xác thực nhận **429** `RATE_LIMITED` + `Retry-After` tới hết cửa sổ 1 phút, **trừ** request mang access token có chữ ký hợp lệ (M2: người dùng hợp lệ sau cùng IP NAT không bị một người gửi request rác chặn lây; các request này đã có trần theo người dùng). Ngoài ra `POST /api/auth/login`, `/register`, `/refresh`, `/logout` vẫn dùng được để app tự phục hồi (401 của đăng nhập sai KHÔNG tính vào bộ đếm này). IP trong `trusted-nat-cidrs` được nhân hệ số như nhóm chung (cả lớp sau NAT cùng hết hạn token một lúc). `/actuator/health` chỉ công khai trên cổng quản trị; trên cổng HTTPS chính (profile tls) nó trả 401 như đường dẫn lạ; khi chạy `bootRun` (cổng chính = cổng quản trị) nó công khai và được đếm vào nhóm chung như mọi request.
  - **Khuyến nghị cho app**: khi nhận 429 thì đọc `Retry-After`, chờ đúng chừng đó giây **cộng thêm độ trễ ngẫu nhiên (jitter) 0-2 giây** rồi mới thử lại, để cả lớp không cùng thử lại một lúc.
  - IPv6 được đếm theo **tiền tố /64** (cả một dải /64 dùng chung một bộ đếm); địa chỉ IPv4-mapped (`::ffff:a.b.c.d`) được đếm như IPv4 `a.b.c.d`.
  - Bộ đếm có **trần số khóa** (50.000 mỗi loại giới hạn trong một cửa sổ 1 phút): khi đã đủ, khóa mới **không bị chặn** (không từ chối người dùng thật chỉ vì kẻ khác làm đầy bộ đếm: fail-open) mà chỉ không được đếm trong cửa sổ đó; máy chủ ghi một cảnh báo mỗi cửa sổ (không kèm khóa). Khóa đang có vẫn đếm bình thường. Bộ đếm theo tên đăng nhập dùng khóa HMAC của tên đã chuẩn hóa và có trần riêng (20.000).
  - Số **lượt gửi đơn (multipart) xử lý đồng thời** toàn hệ thống bị giới hạn (`app.storage.max-concurrent-uploads`, mặc định 2) và **mỗi người dùng tối đa 1 lượt** (`app.storage.max-concurrent-uploads-per-user`, theo id trong token): hết chỗ thì trả ngay **429** `RATE_LIMITED` kèm `Retry-After: 3`, không xếp hàng. Client gửi đơn tuần tự, không mở 2 lượt gửi song song của cùng một tài khoản.
  - Số **request đang xử lý ĐỒNG THỜI theo IP kết nối** tối đa **8** (`app.limits.max-concurrent-requests-per-ip`, cổng quản trị 8081 không áp dụng): request thứ 9 cùng IP trả ngay **429** `RATE_LIMITED` (`Retry-After: 1`), không xếp hàng. Chỉ tính phần máy chủ còn giữ luồng xử lý: request tải tệp được tính tới lúc bắt đầu ghi response bất đồng bộ (phần ghi do giới hạn tải tệp và `app.storage.download-timeout` kiểm soát). Client nên mở ít kết nối song song (tối đa vài kết nối) tới máy chủ.
- **Kích thước thân request**: thân không phải multipart tối đa **64 KB** (`app.limits.max-body-bytes`, 65536 byte). Khai `Content-Length` lớn hơn thì trả ngay **413** `BODY_TOO_LARGE` kèm `Connection: close` (không đọc thân, trước cả bước xác thực nên request không có token cũng nhận 413 chứ không phải 401). Request có thân mà dùng `Transfer-Encoding` (chunked) bị từ chối ngay bằng **411** `LENGTH_REQUIRED` (xem dưới), nên mọi thân JSON phải khai `Content-Length`. Ngoài ra bộ đọc JSON từ chối chuỗi dài quá 16.000 ký tự và tài liệu dài quá 65.536 ký tự (cũng 400/413, không bao giờ làm hết bộ nhớ). Multipart (gửi đơn) có trần riêng: mỗi tệp 5 MB, cả request 17 MB (**413** `FILE_TOO_LARGE`).
- **Thời gian đọc thân request**: tổng thời gian client gửi hết thân bị giới hạn, tính từ lúc máy chủ bắt đầu đọc thân: JSON **10 giây** (`app.limits.json-read-timeout`), multipart **90 giây** (`app.limits.multipart-read-timeout`). Quá hạn (gửi nhỏ giọt) thì máy chủ trả **408** `REQUEST_TIMEOUT` kèm `Connection: close` rồi đóng kết nối; client phải gửi cả thân trong thời hạn này. Request bị từ chối trước khi đọc thân (401, 411, 413, 415, 429...) làm máy chủ **đóng kết nối** sau khi trả lời nếu thân chưa được gửi hết (Tomcat không đọc bỏ phần thân còn lại, kể cả khi client khai `Content-Length` rồi im lặng hoặc gửi chunk-extension nhỏ giọt): client mở kết nối mới cho request kế tiếp. Kết nối không gửi byte nào trong 8 giây (`server.tomcat.connection-timeout`) bị cắt.
- **`Transfer-Encoding` (chunked) bị từ chối: 411** `LENGTH_REQUIRED` cho mọi request có header `Transfer-Encoding`, kèm `Connection: close`, trước cả bước xác thực. Client phải gửi `Content-Length` (OkHttp luôn gửi cho thân JSON và `MultipartBody`; `RequestBody` tự viết không biết độ dài thì phải đệm vào bộ nhớ trước).
- **Multipart chỉ được nhận ở một chỗ**: `POST /api/classes/{classId}/leave-requests`. Chỉ nhận **`multipart/form-data`**: các loại `multipart/*` khác (`multipart/mixed`, `multipart/related`...) bị **415** `MULTIPART_NOT_ALLOWED` ở **mọi** đường dẫn, kể cả đường dẫn gửi đơn. Request `multipart/*` tới mọi đường dẫn/method khác (kể cả `POST /api/auth/login`) trả ngay **415** `MULTIPART_NOT_ALLOWED` kèm `Connection: close`, trước cả bước xác thực, không đọc thân.
- **Xung đột cập nhật tài khoản**: `POST /api/auth/change-password` và `PUT /api/me` (thao tác của CHÍNH người dùng) dùng khóa lạc quan theo phiên bản dòng người dùng. Nếu giữa lúc đọc và lúc ghi có thao tác khác (ví dụ admin vô hiệu hóa hoặc đặt lại mật khẩu trong lúc người dùng đang đổi mật khẩu) thì lượt ghi của người dùng **không được ghi đè** mà trả **409** `UPDATE_CONFLICT`; thao tác đã hoàn tất trước đó được giữ nguyên và không cấp token mới. Client tải lại dữ liệu rồi thử lại nếu cần. Đổi mật khẩu cho tài khoản đã bị vô hiệu hóa cũng trả 409. **Thao tác của ADMIN (`POST /api/admin/users/{id}/reset-password`, `PUT /api/admin/users/{id}/enabled`) KHÔNG bao giờ thua 409** (từ bước 10): chúng ghi trực tiếp, luôn thắng và tăng phiên bản dòng, nên chính người dùng mới nhận 409 nếu bị admin xen vào. Id không tồn tại trả 404. `GET /api/admin/users?role=&q=` chạy được với mọi tổ hợp tham số (`q` bỏ trống/chỉ khoảng trắng nghĩa là không lọc theo `q`); `q` là chuỗi con theo nghĩa đen, không phân biệt hoa thường: `%`, `_`, `\` trong `q` là ký tự thường, không phải ký tự đại diện (X5); danh sách chưa phân trang.
- **Đường dẫn có ký tự `%` bị từ chối: 400 `INVALID_PATH`** cho mọi request có `%` trong phần đường dẫn (không phải query string). API không có đường dẫn nào cần mã hóa phần trăm (id là số). Việc phân loại giới hạn tần suất dùng đường dẫn đã chuẩn hóa (bỏ `;tham-số`, gộp `//`, xử lý `.` và `..`), nên `/api//auth/login` hay `/api/auth/login;x=1` vẫn bị tính vào giới hạn đăng nhập.
- Ký tự điều khiển: các trường chuỗi do client gửi (tên đăng nhập, họ tên, tên lớp/phòng, tên thiết bị, token, mã QR, chữ ký, lý do, ghi chú) **không được chứa ký tự điều khiển** (Unicode `Cc`, gồm NUL) hay ký tự định dạng vô hình (`Cf`, ví dụ U+200B, U+202E): trả **400** `VALIDATION_FAILED`, `fields` ghi trường vi phạm. Lý do nghỉ, ghi chú và lý do sửa điểm danh (nhiều dòng) cho phép xuống dòng và tab, và **cho phép** ký tự định dạng thường gặp khi dán văn bản (U+00AD, U+200B, U+200D dùng trong emoji ghép), nhưng vẫn **chặn** ký tự điều khiển, ký tự đảo chiều chữ (U+202A-U+202E, U+2066-U+2069) và U+2028/U+2029. Từ bước 8, trường nhiều dòng còn chặn thêm surrogate lẻ, ký tự thẻ U+E0000-U+E007F ("ASCII smuggling") và U+200E, U+200F, U+061C (đánh dấu chiều chữ ẩn). Các trường một dòng chặn thêm ký tự "trống" nhìn như khoảng trắng: U+3164, U+115F, U+1160, U+FFA0 (Hangul filler), U+2800 (braille trống), U+034F, bộ chọn biến thể U+FE00-U+FE0F và U+E0100-U+E01EF. Chuỗi khác rỗng mà **không có ký tự nhìn thấy được nào** (chỉ gồm khoảng trắng Unicode như U+00A0, U+3000, U+2007, ký tự vô hình, dấu tổ hợp trơ trọi) bị từ chối **400** `VALIDATION_FAILED` ở cả hai loại trường (chuỗi rỗng hoặc chỉ khoảng trắng ASCII vẫn do `@NotBlank`/tính tùy chọn của từng trường quyết định như trước). Emoji ghép bằng ZWJ và tiếng Việt dựng sẵn/tổ hợp vẫn hợp lệ ở trường nhiều dòng. Các trường một dòng còn chặn surrogate lẻ và U+2028/U+2029; **email** (`PUT /api/me`, tạo người dùng) cũng áp luật một dòng. Với `POST /api/auth/login`, tên đăng nhập chứa ký tự điều khiển trả 400 (trước đây 409), **không** ghi audit `LOGIN_FAILED` (đó không phải lần đoán mật khẩu của một tài khoản). Tên đăng nhập **không tồn tại** vẫn trả đúng thông báo 401 như sai mật khẩu, và audit `LOGIN_FAILED` ghi nhãn `unknown:<16 ký tự hex của HMAC>` thay vì tên người gửi (không ghi nguyên văn dữ liệu client tự đặt). Dữ liệu có byte NUL lọt tới database ở chỗ khác (ví dụ tham số tìm kiếm) trả **400** `INVALID_INPUT` thay vì 409/500.
- Đăng nhập: bước băm mật khẩu (bcrypt) chạy **ngoài** transaction và khi thành công chỉ đặt lại bộ đếm sai/khóa (không ghi đè cả dòng người dùng): nếu giữa chừng admin đổi mật khẩu hoặc khóa tài khoản thì lần đăng nhập đó trả 401 (audit `LOGIN_FAILED` với `reason = CHANGED_DURING_LOGIN`) và thay đổi của admin được giữ nguyên.
- `POST /api/auth/refresh` xoay vòng nguyên tử: hai yêu cầu song song cùng một refresh token chỉ một yêu cầu thành công; yêu cầu còn lại trả **401** và bị coi là dùng lại (thu hồi mọi phiên của người dùng, audit `REFRESH_TOKEN_REUSED`). **Client PHẢI tuần tự hóa việc làm mới token** (chỉ một yêu cầu `refresh` tại một thời điểm, các yêu cầu khác chờ kết quả rồi dùng token mới; ví dụ `Mutex` trong app Android): hai `refresh` song song làm thu hồi cả họ token và người dùng bị đăng xuất. **Tuần tự hóa cả `logout` cùng với `refresh`** (U9): client không gửi `logout` trong lúc một `refresh` đang chạy; chờ `refresh` xong rồi logout bằng refresh token MỚI. `logout` bằng token cũ đúng lúc nó bị `refresh` xoay vòng chỉ thu hồi token cũ, còn token mới do `refresh` cấp vẫn sống (người dùng tưởng đã đăng xuất nhưng chưa). `POST /api/auth/logout` thu hồi nguyên tử (một câu `UPDATE ... WHERE revoked_at IS NULL`): logout chạy song song với refresh thì token mới do refresh cấp không còn đọc-rồi-ghi đè.
- **Mọi** điểm danh bị từ chối (mọi lỗi nghiệp vụ của `POST /api/attendance/check-in`: `CODE_REQUIRED`, `DEVICE_NOT_REGISTERED`, `STALE_REQUEST`, `BAD_SIGNATURE`, `COMPROMISED_DEVICE`, `DEVELOPER_OPTIONS`, `INVALID_QR`, `QR_EXPIRED`, `INVALID_PIN`, `SESSION_CLOSED`, `NOT_FOUND` (không thuộc lớp), `LOCATION_REQUIRED`, `MOCK_LOCATION`, `LOCATION_INACCURATE`, `OUT_OF_RANGE`, `ALREADY_CHECKED_IN`) để lại audit `CHECKIN_REJECTED` với `details.reason` = mã lỗi (X3, bước 12); không ghi tọa độ. Dòng audit được ghi sau khi transaction của yêu cầu đã kết thúc (không giữ hai connection database cùng lúc) và không làm đổi mã/thân phản hồi. Lỗi kiểm tra dữ liệu đầu vào (`VALIDATION_FAILED`) xảy ra trước nghiệp vụ nên không có dòng audit này.
- Hai yêu cầu điểm danh trùng (cùng sinh viên, cùng phiên) đến cùng lúc: lượt sau trả **409** `ALREADY_CHECKED_IN` như khi gửi tuần tự (trước đây là 409 `CONFLICT` chung chung) và cũng có audit `CHECKIN_REJECTED` (I2).
- **Cờ Developer Options** (bước 14): `POST /api/attendance/check-in` nhận thêm trường tùy chọn `developerOptions` (boolean, mặc định `false`), app đặt `true` khi máy bật Tùy chọn nhà phát triển hoặc gỡ lỗi USB (`Settings.Global.DEVELOPMENT_SETTINGS_ENABLED`, `ADB_ENABLED`). Mặc định server **không** chặn (nhiều sinh viên bật sẵn để cắm máy tính); bật `app.security.reject-developer-options` (biến môi trường `APP_REJECT_DEVELOPER_OPTIONS=true`) thì yêu cầu có cờ này trả **403** `DEVELOPER_OPTIONS` và có audit `CHECKIN_REJECTED` như mọi lần từ chối khác. Cờ không nằm trong chuỗi ký (giống `rooted`/`emulator`, xem mục dưới). Client cũ không gửi trường này vẫn chạy như trước.
- **Phạm vi chữ ký thiết bị** (W3, cho android-dev): chuỗi ký `KSTUDY-CHECKIN-V1\n<qr>\n<pin>\n<lat 7 số lẻ>\n<lng 7 số lẻ>\n<timestamp>` **không** bao các trường `accuracyMeters`, `mockLocation`, `rooted`, `emulator`, `developerOptions`, `integrityToken`. Các trường này do chính app trên máy sinh viên tự khai (TLS chống sửa trên đường truyền), nên ký thêm không tăng bảo vệ; khi làm Play Integrity sẽ ràng buộc bằng nonce.
- Tài khoản còn mật khẩu tạm (`mustChangePassword`): chỉ gọi được `POST /api/auth/change-password`, `POST /api/auth/logout` và **`GET /api/me`**; mọi request khác, kể cả `PUT /api/me`, trả **403** `PASSWORD_CHANGE_REQUIRED` (W4).
- `OUT_OF_RANGE` (403) **không còn** nêu khoảng cách bằng mét trong `message` (W2): nhiều lần thử từ các vị trí khác nhau sẽ tam giác hóa được tọa độ lớp học. `message` chỉ báo ở ngoài phạm vi lớp học.
- Thiết bị (W1, X6; bước 12): tài khoản **chưa từng có thiết bị nào** đăng ký máy đầu tiên thì thành `ACTIVE` ngay. Từ lần sau (kể cả khi máy cũ đã bị thu hồi `REVOKED`, tức tài khoản không còn máy `ACTIVE`) máy đăng ký mới luôn là `PENDING` và chỉ điểm danh được (`403` `DEVICE_NOT_REGISTERED` cho tới lúc đó) sau khi admin duyệt (`POST /api/admin/devices/{id}/approve`). `POST /api/admin/devices/{id}/revoke` với thiết bị đã `REVOKED` trả **409** `DEVICE_ALREADY_REVOKED` và không ghi audit lần nữa (thiết bị `ACTIVE`/`PENDING` thu hồi như cũ, audit `DEVICE_REVOKED`).
- **Một khóa thiết bị chỉ gắn với một tài khoản** (bước 14, chống điểm danh hộ bằng máy của mình): `POST /api/devices` với `publicKey` đang được một tài khoản KHÁC dùng (thiết bị `ACTIVE` hoặc `PENDING`) trả **409** `DEVICE_KEY_IN_USE`, không tạo thiết bị, và ghi audit `DEVICE_KEY_REJECTED` (chỉ ghi id thiết bị đang giữ khóa, không ghi khóa). App chính thức dùng một khóa Keystore cho mọi tài khoản đăng nhập trên cùng máy, nên đăng nhập tài khoản bạn trên máy mình rồi điểm danh hộ bị chặn ở bước này. Khóa của thiết bị đã `REVOKED` được dùng lại bình thường (đổi chủ máy: admin thu hồi máy của chủ cũ trước). Cùng tài khoản gửi lại đúng khóa của yêu cầu `PENDING` đang chờ thì nhận lại chính thiết bị đó (không tạo yêu cầu mới). Database có chỉ mục duy nhất một phần `uq_devices_key_in_use` (V7) làm lưới đỡ khi hai tài khoản đăng ký cùng khóa đồng thời (lượt sau cũng nhận 409 `DEVICE_KEY_IN_USE`). Giới hạn: app bị sửa có thể sinh khóa mới cho mỗi tài khoản; muốn chặn cả trường hợp này cần Key Attestation / Play Integrity.
- Đổi mật khẩu sai mật khẩu hiện tại (X2; bước 12): `POST /api/auth/change-password` đi cùng đường với đăng nhập sai: mỗi lượt sai (vẫn **400** `WRONG_PASSWORD`) cộng bộ đếm sai chung với đăng nhập, đủ `max-failed-logins` lượt thì khóa tài khoản như đăng nhập (audit `ACCOUNT_LOCKED`), các lượt sai còn lại ghi audit `PASSWORD_CHANGE_FAILED` (`details.reason` = `BAD_PASSWORD` kèm số lượt, hoặc `LOCKED`); không ghi mật khẩu. Khi tài khoản đang bị khóa, đổi mật khẩu trả **403** `ACCOUNT_LOCKED` (không kiểm tra mật khẩu, kể cả mật khẩu đúng) cho tới khi hết khóa.
- Đóng phiên đua với thao tác đang ghi bản ghi điểm danh (X1; bước 12): check-in giữ khóa chia sẻ trên dòng phiên, sửa tay (`PUT /api/sessions/{id}/records/{studentId}`) và duyệt đơn nghỉ giữ khóa độc quyền trên dòng phiên, tới hết transaction của chúng; đóng phiên (`POST /api/sessions/{id}/close`, tự đóng, mở phiên mới) chờ các thao tác đó xong rồi mới ghi `ABSENT` cho người chưa có bản ghi. Hệ quả cho client: đóng phiên không còn bị `409` `CONFLICT` vì đua với một check-in/sửa tay vừa gửi (bản ghi của check-in/sửa tay được giữ, không bị ghi đè thành `ABSENT`); check-in gửi đúng lúc phiên đóng nhận `400` `SESSION_CLOSED`.
- Phân quyền: mọi endpoint (trừ bốn endpoint đăng nhập công khai `login`, `refresh`, `logout`, `register`) có `@PreAuthorize`. `/api/classes`, `/api/classes/{id}`, `/api/me` và `POST /api/auth/change-password` dành cho mọi vai trò đã đăng nhập (STUDENT, TEACHER, ADMIN).

## Đơn xin nghỉ (leave requests)

Sinh viên gửi đơn cho một lớp mình học, gắn với **đúng một** trong hai: một phiên điểm danh (`sessionId`) hoặc một ngày (`leaveDate`), kèm lý do và tối đa 3 tệp minh chứng. Giảng viên của lớp duyệt hoặc từ chối.

Trạng thái đơn: `PENDING` (đang chờ) → `APPROVED` hoặc `REJECTED`. Chỉ đơn `PENDING` mới duyệt/từ chối được; trạng thái cuối không đổi nữa.

### Bảng endpoint

| Method | Đường dẫn | Vai trò | Mô tả |
|---|---|---|---|
| POST | `/api/classes/{classId}/leave-requests` | STUDENT (thuộc lớp) | Gửi đơn, `multipart/form-data`. 201 + `Location: /api/leave-requests/{id}` |
| GET | `/api/leave-requests/me?status=&page=&size=` | STUDENT | Đơn của chính mình, mới nhất trước |
| GET | `/api/classes/{classId}/leave-requests?status=&page=&size=` | TEACHER của lớp, ADMIN | Đơn của lớp, lọc theo `status` (tùy chọn). Mỗi lần gọi thành công được ghi audit `LEAVE_LISTED` |
| GET | `/api/leave-requests/{id}` | STUDENT chủ đơn, TEACHER của lớp, ADMIN | Chi tiết một đơn. Người xem không phải chủ đơn được ghi audit `LEAVE_VIEWED` |
| POST | `/api/leave-requests/{id}/approve` | TEACHER của lớp | Duyệt. Body JSON tùy chọn `{ "note": "..." }` |
| POST | `/api/leave-requests/{id}/reject` | TEACHER của lớp | Từ chối. Body JSON bắt buộc `{ "note": "..." }` (ghi chú không được trống) |
| GET | `/api/leave-requests/{id}/attachments/{attachmentId}` | STUDENT chủ đơn, TEACHER của lớp, ADMIN | Tải tệp minh chứng. Mọi lần tải đều được ghi audit `LEAVE_ATTACHMENT_DOWNLOADED` |

ADMIN chỉ xem và tải minh chứng, **không** duyệt/từ chối (403; ngoài `@PreAuthorize`, service cũng kiểm tra lại vai trò TEACHER). Id sinh viên luôn lấy từ token, không nhận từ body.

### Gửi đơn: `POST /api/classes/{classId}/leave-requests`

`Content-Type: multipart/form-data` gồm các phần:

| Phần | Kiểu | Bắt buộc | Mô tả |
|---|---|---|---|
| `data` | `application/json` | có | `{ "reason": string, "sessionId": number?, "leaveDate": "yyyy-MM-dd"? }` |
| `files` | tệp (lặp lại nhiều lần) | không | Tối đa 3 tệp, mỗi tệp tối đa 5 MB (cấu hình `app.storage.max-file-bytes`) |

Ràng buộc `data`:
- `reason`: bắt buộc, không rỗng, tối đa 1000 ký tự.
- Phải có đúng một trong `sessionId` hoặc `leaveDate`. Phiên phải thuộc lớp `{classId}`. `leaveDate` trong khoảng 30 ngày trước đến **60 ngày** tới (giờ Việt Nam). Đơn gắn phiên: phiên không được mở quá 30 ngày trước (`INVALID_DATE`).
- Trường lạ (ví dụ `studentId`, `status`) bị bỏ qua.

Ràng buộc tệp:
- Chỉ JPEG, PNG, PDF. Loại tệp được xác định bằng **magic bytes** của nội dung; `Content-Type` và đuôi tên tệp do client gửi không được tin.
- Tên tệp trả về đã được làm sạch và đuôi đã chuẩn hóa theo loại thật (`jpg`, `png`, `pdf`).
- Mỗi sinh viên tối đa **1 đơn `PENDING`** cho cùng một phiên (hoặc cùng một ngày trong cùng lớp). Đơn cũ bị từ chối thì gửi lại được.
- Hạn mức chống làm đầy đĩa (kiểm tra trước khi đọc nội dung tệp, và có khóa theo sinh viên nên gửi đồng thời không vượt được):
  - Tối đa **5 đơn `PENDING`** của một sinh viên trong một lớp (`app.leave.max-pending-per-class`). Đơn được duyệt/từ chối thì không còn chiếm chỗ.
  - Tổng dung lượng tệp một sinh viên tải lên trong **30 ngày** (mọi lớp, kể cả đơn đã bị từ chối) tối đa **50 MB** (`app.storage.max-bytes-per-student-in-window`).

Phản hồi 201 (`LeaveRequestResponse`):

```json
{
  "id": 12,
  "classId": 1,
  "className": "AT18A",
  "studentId": 4,
  "studentName": "Nguyễn Văn A",
  "studentCode": "AT180101",
  "sessionId": 7,
  "leaveDate": null,
  "reason": "Em bị sốt, có giấy khám",
  "status": "PENDING",
  "reviewNote": null,
  "reviewedBy": null,
  "reviewedAt": null,
  "createdAt": "2026-12-04T02:00:00Z",
  "attachments": [
    { "id": 30, "fileName": "giay-kham.png", "contentType": "image/png", "sizeBytes": 183422 }
  ]
}
```

Mọi endpoint trả đơn (xem, duyệt, từ chối, danh sách) dùng cùng cấu trúc `LeaveRequestResponse` này.

### Duyệt / từ chối

- `approve`: đơn → `APPROVED`. Nếu đơn gắn với `sessionId`, bản ghi điểm danh của sinh viên ở phiên đó chuyển thành `EXCUSED` (có phép; tạo bản ghi mới với `method = MANUAL` nếu chưa có), trong **cùng một transaction** với việc đổi trạng thái đơn. Đơn gắn với `leaveDate` không đổi điểm danh.
- `reject`: đơn → `REJECTED`, bắt buộc kèm `note`. Không đổi điểm danh.
- Ghi audit: `LEAVE_REQUESTED`, `LEAVE_APPROVED`, `LEAVE_REJECTED`; khi duyệt làm đổi điểm danh còn có `ATTENDANCE_EDITED` kèm giá trị cũ (`from`) và mới (`to`). Audit không chứa lý do nghỉ hay nội dung ghi chú.
- Duyệt đơn khóa dòng điểm danh liên quan (cùng với sửa tay `PUT /api/sessions/{id}/records/{studentId}`): hai thao tác đồng thời chạy lần lượt, `from` trong audit luôn là trạng thái ngay trước đó.

### Danh sách đơn của lớp và audit `LEAVE_LISTED`

`GET /api/classes/{classId}/leave-requests` trả lý do nghỉ (dữ liệu sức khỏe) của nhiều sinh viên một lần, nên mỗi lần TEACHER/ADMIN gọi thành công đều ghi audit `LEAVE_LISTED` (`targetType = CLASS`, `targetId = classId`, `details` = `classId`, `page`, `size`, `status` nếu có lọc, `leaveRequestIds` = ID các đơn trả về). **Không** ghi lý do nghỉ hay tên tệp. Gọi vào lớp không phải của mình (404), sai vai trò (403) hay `page` quá lớn (400) thì không ghi. Cấu trúc trả lời không đổi. Sinh viên xem `GET /api/leave-requests/me` (đơn của chính mình) không ghi audit.

### Gửi đơn đồng thời

Hai yêu cầu gửi đơn đồng thời của **cùng một sinh viên** không chạy song song: yêu cầu đến sau bị từ chối ngay (không chờ). Thông thường là **429** `RATE_LIMITED` từ trần "1 lượt upload đồng thời mỗi người" (chặn ở bộ lọc, trước khi đọc thân); nếu lọt qua bộ lọc nhưng vẫn gặp khóa theo sinh viên trong service thì là **409** `LEAVE_SUBMIT_IN_PROGRESS`. Client xử lý cả hai như nhau: thử lại sau vài giây. Kết quả: số đơn/dung lượng tạo được không bao giờ vượt hạn mức, nhưng một loạt yêu cầu đồng thời có thể tạo được ít đơn hơn hạn mức.

### Tải tệp minh chứng

`GET /api/leave-requests/{id}/attachments/{attachmentId}` ghi audit `LEAVE_ATTACHMENT_DOWNLOADED` (ID tệp, ID đơn, ID lớp; **không** ghi tên tệp) rồi trả nội dung tệp với:
- `Content-Type`: loại đã kiểm tra lúc tải lên (`image/jpeg`, `image/png` hoặc `application/pdf`).
- `Content-Disposition: attachment; filename*=UTF-8''...` (luôn tải xuống, không mở trong trình duyệt).
- `X-Content-Type-Options: nosniff`, `Cache-Control: no-store`.

Nội dung được **stream từng khối 64 KB** (không giữ cả phản hồi trong bộ đệm của máy chủ). Số lượt tải **đang xử lý hoặc đang ghi phản hồi** đồng thời toàn hệ thống bị giới hạn (`app.storage.max-concurrent-downloads`, mặc định 4, vì mỗi lượt giữ vài bản sao của cả tệp trong RAM); chỗ chỉ được nhả khi phản hồi đã ghi xong, client ngắt kết nối, hoặc quá **thời gian ghi tối đa** (`app.storage.download-timeout`, mặc định 30 giây; client đọc chậm quá hạn này bị cắt phản hồi giữa chừng). Hết chỗ thì trả ngay **429** `RATE_LIMITED` kèm `Retry-After: 2`, không xếp hàng, **không** ghi audit `LEAVE_ATTACHMENT_DOWNLOADED` (chưa tải được gì); client thử lại sau. Ngoài ra mỗi người dùng chỉ được **2** lượt tải đồng thời (`app.storage.max-concurrent-downloads-per-user`) và sinh viên chỉ được dùng `tổng - max(1, tổng/4)` chỗ khi tổng >= 2 (mặc định 3/4; tổng 2 hoặc 3 vẫn chừa 1 chỗ cho giảng viên/admin). Khi quá hạn ghi, chỗ chỉ được nhả sau khi luồng ghi dừng (không nhả sớm khi luồng ghi còn giữ tệp); vượt thì cũng 429 như trên. Mỗi IP còn bị giới hạn **8 request đang xử lý đồng thời** (xem mục giới hạn request).

### Mã lỗi

| HTTP | `code` | Khi nào |
|---|---|---|
| 400 | `VALIDATION_FAILED` | `reason` trống, quá 1000 ký tự hoặc chứa ký tự điều khiển; `note` quá 500 ký tự hoặc chứa ký tự điều khiển |
| 400 | `INVALID_PATH` | Đường dẫn có ký tự `%` (mọi endpoint) |
| 400 | `INVALID_INPUT` | Dữ liệu chứa byte NUL lọt tới database |
| 400 | `MALFORMED_REQUEST` | JSON hỏng, `status` không phải `PENDING/APPROVED/REJECTED` |
| 400 | `INVALID_TARGET` | Không có hoặc có cả `sessionId` lẫn `leaveDate` |
| 400 | `INVALID_DATE` | `leaveDate` ngoài khoảng cho phép, hoặc phiên điểm danh đã quá 30 ngày |
| 400 | `INVALID_PAGE` | `page` lớn hơn 10000 (mọi endpoint phân trang) |
| 400 | `TOO_MANY_FILES` | Quá 3 tệp |
| 400 | `EMPTY_FILE` | Tệp rỗng |
| 400 | `NOTE_REQUIRED` | Từ chối mà không có ghi chú |
| 401 | (không có thân JSON) | Chưa đăng nhập hoặc token sai/hết hạn |
| 401 | `TOKEN_REVOKED` | Access token còn hạn nhưng đã bị thu hồi (tài khoản bị vô hiệu hóa, đặt lại/đổi mật khẩu, đổi vai trò) hoặc cấp trước V7 (không có claim `tv`) |
| 403 | `FORBIDDEN` | Sai vai trò (ví dụ sinh viên gọi `approve`, admin gọi `approve`) |
| 404 | `NOT_FOUND` | Không có lớp/phiên/đơn/tệp, hoặc không có quyền với chúng |
| 409 | `LEAVE_ALREADY_PENDING` | Đã có đơn `PENDING` cho cùng phiên/ngày |
| 409 | `LEAVE_PENDING_LIMIT` | Đã có đủ 5 đơn `PENDING` trong lớp này |
| 409 | `LEAVE_STORAGE_QUOTA` | Tổng dung lượng tệp tải lên trong 30 ngày sẽ vượt 50 MB |
| 409 | `LEAVE_SUBMIT_IN_PROGRESS` | Yêu cầu gửi đơn trước của chính sinh viên này đang được xử lý: thử lại sau vài giây |
| 408 | `REQUEST_TIMEOUT` | Client gửi thân request quá chậm: tổng thời gian đọc thân vượt 10 giây (JSON) hoặc 90 giây (multipart); kèm `Connection: close` (mọi endpoint có thân) |
| 409 | `LEAVE_NOT_PENDING` | Duyệt/từ chối đơn đã được xử lý |
| 409 | `UPDATE_CONFLICT` | Tài khoản vừa bị thay đổi bởi thao tác khác trong lúc yêu cầu này đang chạy (người dùng đổi mật khẩu hoặc cập nhật hồ sơ trong lúc admin đặt lại mật khẩu/vô hiệu hóa xen vào): tải lại rồi thử lại. Chỉ phía người dùng nhận mã này; thao tác của admin không bao giờ trả 409 vì xung đột này |
| 409 | `STUDENT_NOT_IN_CLASS` | Duyệt đơn gắn phiên nhưng sinh viên đã bị xóa khỏi lớp |
| 413 | `FILE_TOO_LARGE` | Tệp vượt giới hạn kích thước |
| 413 | `BODY_TOO_LARGE` | Thân không phải multipart lớn hơn 64 KB (theo `Content-Length`), kèm `Connection: close` (mọi endpoint có thân JSON) |
| 415 | `UNSUPPORTED_FILE_TYPE` | Nội dung không phải JPEG/PNG/PDF |
| 411 | `LENGTH_REQUIRED` | Request có header `Transfer-Encoding` (chunked); phải gửi `Content-Length`, kèm `Connection: close` |
| 415 | `MULTIPART_NOT_ALLOWED` | Gửi `multipart/*` tới đường dẫn không nhận multipart (chỉ `POST /api/classes/{classId}/leave-requests` nhận), hoặc gửi loại `multipart/*` không phải `form-data` (vd `multipart/mixed`) tới bất kỳ đường dẫn nào, kèm `Connection: close` |
| 429 | `RATE_LIMITED` | Quá số yêu cầu cho phép (theo IP, theo người dùng, tải tệp, đăng nhập theo tên đăng nhập), hết chỗ tải tệp đồng thời (`Retry-After: 2`, kể cả khi chính tài khoản này đang tải 2 tệp; sinh viên không chiếm hết chỗ: luôn chừa 1 chỗ cho giảng viên/admin) hoặc hết chỗ gửi đơn/tải lên đồng thời (`Retry-After: 3`, kể cả khi chính tài khoản này đang có một lượt gửi đơn chạy), hoặc quá 8 request đồng thời từ cùng một IP (`Retry-After: 1`) |
| 500 | `INTERNAL_ERROR` | Lỗi máy chủ, ví dụ không ghi được tệp lên đĩa: đơn **không** được tạo, có thể gửi lại |

### Lưu trữ và cấu hình

- Tệp lưu trong thư mục `app.storage.dir` (biến môi trường `APP_STORAGE_DIR`, mặc định `./data/uploads`), ngoài webroot, tên là UUID ngẫu nhiên, nội dung mã hóa AES-256-GCM (thẻ xác thực GCM bảo đảm toàn vẹn). DB lưu tên gốc đã làm sạch (mã hóa), loại, kích thước.
- Lý do nghỉ và ghi chú của giảng viên được mã hóa AES-256-GCM trong DB.
- Giới hạn: `app.storage.max-file-bytes` (mặc định 5 MB, biến `APP_UPLOAD_MAX_FILE_BYTES`), `app.storage.max-files-per-request` (mặc định 3), `app.storage.max-bytes-per-student-in-window` (50 MB) và `app.storage.quota-window-days` (30), `app.leave.max-pending-per-class` (5), `app.leave.max-future-days` (60), `app.leave.max-past-days` (30), `app.leave.max-session-age-days` (30), `app.rate-limit.download-per-minute` (30), `app.rate-limit.login-per-username-per-minute` (10), `app.storage.max-concurrent-downloads` (4, biến `APP_STORAGE_MAX_CONCURRENT_DOWNLOADS`), `app.storage.max-concurrent-uploads` (2, biến `APP_STORAGE_MAX_CONCURRENT_UPLOADS`), `app.storage.max-concurrent-uploads-per-user` (1), `app.storage.max-concurrent-downloads-per-user` (2), `app.limits.max-body-bytes` (65536), `app.limits.max-concurrent-requests-per-ip` (8), `app.limits.json-read-timeout` (10s), `app.limits.multipart-read-timeout` (90s), `app.storage.download-timeout` (30s), `app.rate-limit.max-keys` (50000), `app.rate-limit.login-username-max-keys` (20000).
- Máy chủ: HTTPS cổng 8443 (`KSTUDY_HTTPS_PORT`); cổng quản trị 8081 (chỉ `health`) nghe loopback trong container, không publish, chỉ dùng cho healthcheck của Docker. Trên cổng HTTPS chính `/actuator/health` không công khai (401 nếu không token).

## Bước 15: các màn còn lại (lớp, người dùng, thống kê, thông báo, trợ lý AI)

Mục tiêu: app không còn gọi Firestore/Firebase AI. Mọi quy ước chung ở đầu tài liệu (lỗi JSON, giới hạn thân, ký tự điều khiển, `@PreAuthorize`, AccessGuard trả 404, audit) áp dụng cho mọi endpoint dưới đây. Ngày dạng ISO `yyyy-MM-dd`, thời điểm dạng ISO-8601 UTC. Chuỗi một dòng dùng luật `TextPatterns.SINGLE_LINE`.

### Schema (V8)

- `classes`: thêm `schedule VARCHAR(100)` (văn bản tự do, ví dụ `Thứ 2, Thứ 5 (07:30-09:00)`), `start_date DATE`, `end_date DATE` (cả hai rỗng hoặc `start_date <= end_date`), `absence_penalty NUMERIC(4,2) NOT NULL DEFAULT 1.0` (0–10), `archived_at TIMESTAMPTZ` (lớp đã xóa mềm: không còn hiện ở mọi danh sách, mọi truy cập theo id trả 404, dữ liệu điểm danh cũ giữ lại cho audit).
- `users`: thêm `gender VARCHAR(10)` (`MALE`/`FEMALE`/`OTHER`), `date_of_birth_enc TEXT`, `address_enc TEXT` (AES-256-GCM qua converter trong `crypto/`), `major`, `class_name`, `department`, `degree`, `subject` (`VARCHAR(100)`, không mã hóa).
- `notifications`: `id`, `user_id` (FK `users`, `ON DELETE CASCADE`), `type VARCHAR(30)` (`SESSION_OPENED`, `ABSENCE`, `LEAVE_SUBMITTED`, `LEAVE_DECIDED`), `title VARCHAR(150)`, `body VARCHAR(500)`, `dedup_key VARCHAR(100)` (duy nhất theo `(user_id, dedup_key)`: tạo lại cùng sự kiện không nhân đôi), `created_at`, `read_at`. Chỉ mục `(user_id, id DESC)`.

### Lớp học

| Method | Path | Vai trò | Ghi chú |
|---|---|---|---|
| GET | `/api/classes`, `/api/classes/{classId}` | mọi vai trò (như cũ) | `ClassResponse` thêm `schedule`, `startDate`, `endDate`, `absencePenalty` |
| POST | `/api/admin/classes` | ADMIN | Body thêm `schedule` (bắt buộc, ≤100, một dòng), `startDate`, `endDate` (tùy chọn, cùng có hoặc cùng không), `room` (≤50). Sai thứ tự ngày (hoặc chỉ có một trong hai ngày): 400 `VALIDATION_FAILED`, `fields.endDate`. Thiếu hẳn `schedule` (null/không gửi): 400 `MALFORMED_REQUEST` như mọi trường bắt buộc khác; rỗng/toàn khoảng trắng: `VALIDATION_FAILED` |
| PUT | `/api/admin/classes/{classId}` | ADMIN | Cùng body với POST (gồm `teacherId`: tài khoản TEACHER đang bật, nếu không 400 `INVALID_TEACHER`; ở PUT chỉ kiểm khi `teacherId` ĐỔI, giữ nguyên giảng viên cũ thì không kiểm; `PUT` không đổi `absencePenalty`). Audit `CLASS_UPDATED` (ghi trường đổi, `oldTeacherId`/`newTeacherId` khi đổi giảng viên) |
| DELETE | `/api/admin/classes/{classId}` | ADMIN | Xóa mềm (`archived_at`). 409 `SESSION_OPEN` nếu lớp còn phiên chưa đóng (kể cả phiên đã hết hạn nhưng chưa được tự đóng, tối đa ~1 phút: đóng phiên trước). 204. Audit `CLASS_ARCHIVED` |
| PUT | `/api/classes/{classId}/absence-penalty` | TEACHER của lớp, ADMIN | `{ "absencePenalty": 1.5 }` (0–10, tối đa 2 chữ số thập phân). Audit `CLASS_PENALTY_CHANGED` (cũ/mới) |
| GET | `/api/classes/{classId}/attendance` | TEACHER của lớp, ADMIN, STUDENT thuộc lớp | Dữ liệu để app tự tính thống kê/xuất Excel: `{ "class": ClassResponse, "students": [StudentSummary], "sessions": [SessionResponse], "records": [{ "sessionId", "studentId", "status", "method", "checkedInAt" }] }`. Sinh viên chỉ nhận `students` = chính mình và `records` của chính mình. Không trả tọa độ, khoảng cách, thiết bị. Lớp khác: 404 |

`POST /api/admin/classes/{classId}/members` và `DELETE .../members/{studentId}` giữ nguyên (lớp đã xóa mềm: 404).

### Người dùng

- `UserResponse` thêm `gender`, `dateOfBirth`, `address`, `major`, `className`, `department`, `degree`, `subject` (null khi chưa có).
- `PUT /api/me`: nhận thêm `gender`, `dateOfBirth` (quá khứ, sau 1900-01-01), `address` (≤200, một dòng). Là PUT thay thế toàn bộ: `gender`/`dateOfBirth`/`address`/`email`/`phone` bỏ trống hoặc `null` = XÓA giá trị (app luôn gửi đủ các trường). `PUT /api/admin/users/{id}` cũng thay thế toàn bộ các trường hồ sơ của nó; không có thay đổi nào thì không ghi audit. Các trường học vụ (`major`, `className`, `department`, `degree`, `subject`, `studentCode`) chỉ admin sửa.
- `PUT /api/admin/users/{id}` (ADMIN): sửa hồ sơ người khác: `fullName`, `studentCode` (chỉ STUDENT; trùng: 409 `DUPLICATE_STUDENT_CODE`), `email` (trùng: 409 `DUPLICATE_EMAIL`), `phone`, `gender`, `dateOfBirth`, `address`, `major`, `className`, `department`, `degree`, `subject`. Không đổi `username`, `role`, mật khẩu. Audit `USER_UPDATED` (chỉ ghi tên trường đã đổi, không ghi giá trị cá nhân).
- `POST /api/admin/users` nhận thêm các trường hồ sơ trên. Mật khẩu vẫn do server sinh (mật khẩu tạm, bắt đổi khi đăng nhập); app không gửi mật khẩu.
- "Xóa" giảng viên/sinh viên trên app = `PUT /api/admin/users/{id}/enabled` `{ "enabled": false }` (giữ lịch sử điểm danh và audit). `GET /api/admin/users` trả cả tài khoản đã khóa (`enabled = false`).
- `POST /api/admin/users/import` (ADMIN): `{ "students": [ { "username", "fullName", "studentCode", "email?", "phone?", "gender?", "dateOfBirth?", "address?", "major?", "className?" } ], "classId": 12 }` (`classId` tùy chọn: thêm luôn vào lớp). Tối đa **200** dòng mỗi lần (400 `IMPORT_TOO_LARGE`; thân vẫn bị trần chung **64 KB**, dòng có đủ địa chỉ dài thì 200 dòng có thể vượt trần này và nhận 413: chia nhỏ lần gửi). Dòng sai định dạng: 400 `VALIDATION_FAILED` với `fields` cũng dạng `students[3].username`. Tất cả hoặc không: một dòng trùng `username`/`studentCode`/`email` (với DB hoặc trong chính file) thì 409 `IMPORT_CONFLICT` kèm `fields` dạng `students[3].username`, không tạo tài khoản nào. Thành công 201: `{ "created": [ { "user": UserResponse, "temporaryPassword": "..." } ] }`. Audit `USERS_IMPORTED` (số lượng, `classId`), không ghi mật khẩu. Có giới hạn tần suất riêng (bcrypt tốn CPU): 3 lần/phút/admin. Toàn máy chủ chỉ chạy **một** lượt import tại một thời điểm (băm mật khẩu trên executor riêng, tối đa 4 luồng): lượt tới lúc đang có lượt khác nhận 503 `IMPORT_BUSY` kèm `Retry-After` (giây), app nên chờ rồi gửi lại.
- `GET /api/admin/stats` (ADMIN): `{ "students", "teachers", "classes", "activeSessions": [ { "sessionId", "classId", "className", "openedAt" } ] }` (chỉ đếm tài khoản đang bật, lớp chưa xóa).

### Thông báo

Server tự tạo thông báo; client **không** tạo được thông báo cho người khác.

| Sự kiện | Người nhận | `type` | `dedup_key` |
|---|---|---|---|
| Mở phiên | mọi sinh viên của lớp | `SESSION_OPENED` | `opened:<sessionId>` |
| Đóng phiên (tay hoặc tự đóng) | sinh viên có bản ghi `ABSENT` của phiên | `ABSENCE` | `absence:<sessionId>` |
| Gửi đơn nghỉ | giảng viên của lớp | `LEAVE_SUBMITTED` | `leave:<leaveId>` |
| Duyệt / từ chối đơn | sinh viên chủ đơn | `LEAVE_DECIDED` | `leave-decided:<leaveId>` |

Thông báo ghi trong cùng transaction với sự kiện (sự kiện rollback thì không có thông báo). Nội dung chỉ gồm tên lớp, ngày, trạng thái; không chứa lý do nghỉ hay ghi chú duyệt (dữ liệu đã mã hóa).

| Method | Path | Vai trò | Ghi chú |
|---|---|---|---|
| GET | `/api/notifications?afterId=&limit=` | mọi vai trò | Của chính mình. Không có `afterId`: `limit` (mặc định 50; nhỏ hơn 1 hoặc lớn hơn 100 bị kẹp vào 1..100) cái mới nhất, mới trước. Có `afterId`: các thông báo có `id > afterId`, cũ trước (để app chạy nền hỏi định kỳ). Trả `{ "items": [ { "id", "type", "title", "body", "createdAt", "read" } ], "unread": 3 }` |
| POST | `/api/notifications/read` | mọi vai trò | `{ "ids": [1, 2] }` (≤200) hoặc `{ "all": true }`. Id không phải của mình bị bỏ qua lặng lẽ. Không có `all=true` mà `ids` rỗng/thiếu: 400 `VALIDATION_FAILED`. 204 |
| DELETE | `/api/notifications` | mọi vai trò | Xóa mọi thông báo của chính mình. 204 |
| DELETE | `/api/notifications/{id}` | mọi vai trò | Xóa một cái của chính mình; của người khác hoặc không có: 404. 204 |

Server xóa thông báo cũ hơn 90 ngày (job `@Scheduled` mỗi ngày). App hỏi `GET /api/notifications?afterId=` bằng WorkManager mỗi 15 phút và khi màn thông báo đang mở; nhắc lịch học vẫn đặt báo thức trên máy (không cần server).

### Trợ lý AI (proxy Gemini)

`POST /api/ai/chat` (STUDENT, TEACHER, ADMIN). Khóa Gemini nằm trong `backend/.env` (`APP_GEMINI_API_KEY`), không có trong APK. Model `APP_GEMINI_MODEL` (mặc định `gemini-3.5-flash`; để trống cũng dùng mặc định). Máy chủ gọi `POST {base-url}/v1beta/models/{model}:generateContent` với khóa trong header `x-goog-api-key` (không bao giờ trong URL).

```json
{ "context": "Dữ liệu điểm danh app đã có (văn bản)", "history": [ { "question": "...", "answer": "..." } ], "message": "Câu hỏi" }
```

- Giới hạn: `message` 1–1000 ký tự; `context` ≤ **16000** (hợp đồng cũ ghi 20000, nhưng bộ đọc JSON của server từ chối mọi chuỗi > 16000 ký tự bằng 413 `BODY_TOO_LARGE`; app cắt bớt `context` về 16000 ký tự); toàn thân vẫn bị trần chung 64 KB; `history` ≤ 10 lượt, mỗi `question`/`answer` ≤ 2000. Ký tự điều khiển: 400 như mọi endpoint (cho phép xuống dòng trong `context`/`answer`).
- System instruction do **server** cố định theo vai trò (trợ lý điểm danh Kstudy, trả lời tiếng Việt, chỉ dựa vào `context`, không bịa số liệu); `context` được đặt trong khối phân cách và coi là dữ liệu, không phải chỉ dẫn.
- Trả `{ "answer": "..." }`. Server bỏ phần "suy nghĩ" của mô hình; nếu mô hình chạm trần token đầu ra (`app.ai.max-output-tokens`, mặc định 8192) mà đã có chữ thì trả phần chữ đó (có thể cụt), chỉ khi không có chữ nào mới 503 `AI_BUSY`. Phản hồi của Gemini đọc với trần riêng (`app.ai.max-response-bytes`, mặc định 2 MB), tách khỏi trần JSON của request client.
- Lỗi: 503 `AI_DISABLED` (chưa cấu hình khóa), 503 `AI_BUSY` (Gemini 429/5xx/lỗi khác/hết thời gian chờ 20 s, hoặc máy chủ đang có quá nhiều lượt gọi Gemini đồng thời: `app.ai.max-concurrent`, mặc định 16, không xếp hàng), 422 `AI_BLOCKED` (bộ lọc an toàn chặn), 429 `RATE_LIMITED` (10 lần/phút và 100 lần/ngày mỗi tài khoản).
- Không log `context`, `message`, `answer` hay khóa API; không ghi audit nội dung.
- Giới hạn đã biết: `context` do app gửi nên người dùng có thể dùng proxy hỏi chuyện khác trong phạm vi hạn mức; dữ liệu trong `context` chỉ là dữ liệu người đó vốn được xem.

### Mã lỗi mới

| HTTP | `code` | Khi nào |
|---|---|---|
| 400 | `INVALID_TEACHER` | `teacherId` không phải giảng viên đang bật |
| 400 | `IMPORT_TOO_LARGE` | Import quá 200 dòng |
| 409 | `SESSION_OPEN` | Xóa lớp đang có phiên mở |
| 409 | `IMPORT_CONFLICT` | Import có dòng trùng (xem `fields`) |
| 409 | `DUPLICATE_STUDENT_CODE`, `DUPLICATE_EMAIL` | Sửa hồ sơ trùng mã SV/email |
| 422 | `AI_BLOCKED` | Bộ lọc an toàn của Gemini chặn |
| 503 | `AI_DISABLED`, `AI_BUSY` | Trợ lý AI chưa cấu hình / tạm thời không phản hồi |
| 503 | `IMPORT_BUSY` | Đang có một lượt import khác chạy (kèm `Retry-After`) |

## Bước 16: hạn mật khẩu tạm, duyệt thiết bị, mã sinh viên, tổng hợp điểm danh

### Mật khẩu tạm có hạn dùng (V9)

- `users.temp_password_expires_at TIMESTAMPTZ`: đặt = now + `app.security.temp-password-ttl` (mặc định `72h`, env `APP_TEMP_PASSWORD_TTL`) mỗi khi server sinh mật khẩu tạm (tạo tài khoản, đặt lại mật khẩu, import); xóa về NULL khi người dùng đổi mật khẩu. Migration V9: tài khoản đang `must_change_password = true` nhận hạn now + **72h cố định** (migration KHÔNG đọc `APP_TEMP_PASSWORD_TTL`; muốn hạn khác thì admin đặt lại mật khẩu sau khi nâng cấp).
- `POST /api/auth/login`: mật khẩu **đúng** nhưng là mật khẩu tạm đã hết hạn → **401** `TEMP_PASSWORD_EXPIRED` ("Mật khẩu tạm đã hết hạn, hãy liên hệ quản trị viên để được cấp lại"); không cấp token, không cộng bộ đếm sai, audit `LOGIN_FAILED` với `reason = TEMP_PASSWORD_EXPIRED`. Mật khẩu sai vẫn trả 401 như cũ (không lộ trạng thái hết hạn cho người không biết mật khẩu).
- `POST /api/auth/refresh` của tài khoản còn `must_change_password` mà mật khẩu tạm đã hết hạn → 401 `INVALID_REFRESH_TOKEN` (thu hồi refresh token đó, audit `REFRESH_DENIED` với `reason = TEMP_PASSWORD_EXPIRED`; app đăng nhập lại và sẽ nhận `TEMP_PASSWORD_EXPIRED` nếu mật khẩu tạm còn đúng). `POST /api/auth/change-password` khi đã hết hạn → 401 `TEMP_PASSWORD_EXPIRED` (kiểm sau khi mật khẩu hiện tại đúng; mật khẩu hiện tại sai vẫn 400 `WRONG_PASSWORD` và tính bộ đếm sai, không lộ hạn). Hạn "hết" tính khi `now >= temp_password_expires_at`. Hạn NULL nghĩa là không có hạn: chỉ gặp ở mật khẩu do chính người dùng đặt hoặc tài khoản tạo ngoài các đường sinh mật khẩu tạm của server (dữ liệu mẫu/seed); mọi mật khẩu tạm do server sinh luôn có hạn.
- `UserResponse` (chỉ ở `/api/admin/users*`) thêm `temporaryPasswordExpiresAt` (null nếu không có) để admin biết cần cấp lại. Cùng một DTO nên `/api/me` và phản hồi đăng nhập vẫn có khóa này nhưng luôn là `null`.

### Duyệt thiết bị (màn admin)

- `GET /api/admin/devices/pending` và mọi phản hồi của `/api/admin/devices/*` trả `AdminDeviceResponse` = `DeviceResponse` + `username`, `fullName`, `studentCode`, `approvedAt`. Không có khóa công khai của thiết bị.
- `GET /api/admin/users/{id}/devices` (ADMIN): mọi thiết bị của tài khoản đó (mới nhất trước, gồm `REVOKED`), dạng `AdminDeviceResponse`. Tài khoản không có: 404.
- Duyệt máy mới khi tài khoản đã có máy `ACTIVE` (hành vi sẵn có, giữ nguyên): `POST /api/admin/devices/{id}/approve` tự thu hồi máy cũ rồi kích hoạt máy mới, audit `DEVICE_APPROVED` ghi `revokedDeviceId`. App phải hỏi xác nhận trước khi duyệt nếu tài khoản còn máy `ACTIVE`.

### Mã sinh viên không phân biệt hoa/thường

- Server chuẩn hóa `studentCode` về **chữ hoa** khi tạo, sửa, import. V9: đưa dữ liệu cũ về chữ hoa và thêm chỉ mục duy nhất trên `upper(student_code)`; nếu dữ liệu cũ trùng khi bỏ hoa/thường thì bản `id` nhỏ nhất giữ mã, các bản còn lại bị đặt `student_code = NULL`. Các mã bị gỡ được lưu trong bảng `student_code_conflicts(user_id, old_code, migrated_at)` (không cấp quyền cho role ứng dụng: chỉ DBA đọc bằng quyền chủ sở hữu) để admin biết nhập lại mã nào cho tài khoản nào.
- Trùng mã khác hoa/thường: 409 như trùng mã hiện tại (`DUPLICATE_STUDENT_CODE` / `STUDENT_CODE_TAKEN` / `IMPORT_CONFLICT`), kể cả khi hai yêu cầu đua nhau và chỉ vấp chỉ mục duy nhất lúc ghi (không rơi về `CONFLICT` chung).

### Tổng hợp điểm danh nhiều lớp

- `GET /api/attendance/overview?page=&size=` (STUDENT, TEACHER, ADMIN): phân trang (`size` mặc định 20; tối đa 50 với STUDENT, tối đa **10** với TEACHER/ADMIN vì mỗi lớp kèm toàn bộ phiên và bản ghi; vượt thì bị kẹp, phân trang tính theo `size` đã kẹp; có hạn mức riêng 30 lần/phút/người dùng) danh sách các lớp người gọi được xem (admin: mọi lớp chưa xóa; giảng viên: lớp mình dạy; sinh viên: lớp mình học), sắp theo tên lớp rồi id; `size` vượt trần theo vai trò bị kẹp về trần đó (nhỏ hơn 1 về 1, `page` âm về 0, `page` > 10000: 400 `INVALID_PAGE`); mỗi phần tử cùng dạng với `GET /api/classes/{classId}/attendance` (sinh viên chỉ có bản ghi của mình). Trả `PageResponse` như các endpoint phân trang khác. App dùng thay cho việc gọi từng lớp (thống kê hệ thống, thống kê sinh viên, ngữ cảnh trợ lý AI).

### Mã lỗi mới

| HTTP | `code` | Khi nào |
|---|---|---|
| 401 | `TEMP_PASSWORD_EXPIRED` | Đăng nhập/đổi mật khẩu bằng mật khẩu tạm đã hết hạn |

### Phía app (không đổi API)

- Trợ lý AI: `context` thay họ tên và mã sinh viên bằng bí danh (`SV01`, `SV02`, …) trước khi gửi; app thay bí danh trở lại trong câu trả lời hiển thị. Dữ liệu trong `context` không chứa họ tên/mã sinh viên. Câu hỏi người dùng tự gõ được thay ở mức cố gắng: app gán bí danh cho mọi sinh viên có trong dữ liệu, khớp cả họ tên đầy đủ, bản bỏ dấu, mã sinh viên và tên riêng khi tên đó chỉ thuộc một sinh viên; cách gõ khác (biệt danh, gõ sai) vẫn có thể lọt. Tên giảng viên và tên lớp vẫn nằm trong `context`.
- Đơn nghỉ: chọn tối đa 3 tệp JPEG/PNG/PDF ≤ 5 MB bằng trình chọn tệp hệ thống (không xin quyền bộ nhớ); giảng viên xem minh chứng qua `GET /api/leave-requests/{id}/attachments/{attachmentId}`, tệp tải về để trong `cacheDir/attachments/` và bị xóa khi đóng màn xem / đăng xuất.

## Mở phiên điểm danh: kiểm tra giờ học ở backend

### `POST /api/classes/{classId}/sessions` (TEACHER của lớp, ADMIN)

Body như cũ (`durationMinutes`, `lateAfterMinutes`, `requireLocation`, `latitude`, `longitude`, `radiusMeters`); thành công trả **201** `SessionResponse`. Từ nay backend **tự kiểm tra giờ học** của lớp trước khi tạo phiên (kiểm tra ở app chỉ để bật/tắt nút, không phải biện pháp bảo mật). Thứ tự kiểm: quyền/lớp (404) → giờ học (409 `OUTSIDE_SCHEDULE`) → phiên đang mở (409 `SESSION_ALREADY_OPEN`) → vị trí (400 `LOCATION_REQUIRED`).

Quy tắc: chỉ mở được khi **cả ba** điều kiện đúng, tính theo giờ Việt Nam (`Asia/Ho_Chi_Minh`) và đồng hồ của máy chủ:
1. Hôm nay là một trong các ngày của lịch (`schedule`).
2. Giờ hiện tại (tính đến phút) nằm trong khung giờ `[bắt đầu, kết thúc]`, **gồm cả hai đầu** (như app: lịch `13:30-15:30` mở được từ 13:30 đến hết 15:30).
3. Nếu lớp có `startDate`/`endDate` thì ngày hôm nay nằm trong `[startDate, endDate]` (gồm hai đầu); thiếu một đầu nghĩa là không giới hạn phía đó.

Định dạng `schedule` do app tạo: `<ngày>[, <ngày>...] (<HH:mm>-<HH:mm>)`, ví dụ `Thứ 2, Thứ 5 (13:30-15:30)`. Tên ngày: `Thứ 2` … `Thứ 7`, `Chủ Nhật` (không phân biệt hoa/thường); khung giờ là bất kỳ `HH:mm-HH:mm` hợp lệ với bắt đầu < kết thúc (không giới hạn trong bốn khung cố định của app). `schedule` rỗng, quá 100 ký tự (bằng giới hạn của cột `schedule`), hoặc không phân tích được (tên ngày lạ, khung giờ sai/đảo ngược, thiếu ngoặc) thì **bị từ chối** như ngoài giờ (giống app: nút mở phiên bị tắt).

| HTTP | `code` | Khi nào |
|---|---|---|
| 409 | `OUTSIDE_SCHEDULE` | "Chỉ được mở phiên điểm danh trong giờ học của lớp": ngoài ngày/giờ của lịch, ngoài `[startDate, endDate]`, hoặc lịch rỗng/không phân tích được |

Thông báo lỗi không kèm lịch của lớp. Không có thuộc tính cấu hình để tắt kiểm tra này trong triển khai thật.
