---
name: tam-dung
description: Tạm dừng công việc trước khi tắt máy - lưu toàn bộ tiến độ, phát hiện, quyết định đang chờ và bước tiếp theo vào .claude/TIEN-DO.md để phiên sau tiếp tục bằng /hoan-thanh.
disable-model-invocation: true
---

# Tạm dừng công việc

Người dùng sắp tắt máy. Mục tiêu: một phiên Claude Code MỚI (không nhớ gì về hội thoại này) chỉ cần đọc
`.claude/TIEN-DO.md` là làm tiếp được. Không bắt đầu việc mới.

## 1. Dừng an toàn
- Nếu còn agent chạy nền: báo người dùng. Agent nền sẽ chết khi tắt Claude Code. Ghi vào mục
  "Agent bị dừng" (agent nào, đang làm gì, cần chạy lại với yêu cầu gì). Không chờ quá lâu.
- Không để file nào đang sửa dở mà không ghi lại.

## 2. Thu thập trạng thái thật (chạy lệnh, không đoán)
- `git branch --show-current`, `git status --short`, `git log --oneline -5`
- Nếu code backend thay đổi kể từ lần chạy test gần nhất: `cd backend && ./gradlew test -q` rồi đếm
  tests/failures/skipped từ `backend/build/test-results/test/*.xml`. Nếu không chạy được, ghi rõ lý do.

## 3. Ghi `.claude/TIEN-DO.md`
Ghi đè nội dung cũ, nhưng giữ mục "Lịch sử" (tối đa 10 dòng gần nhất). Dùng tiếng Việt, cụ thể đến
tên file. Cấu trúc:

```markdown
# Tiến độ dự án Kstudy
_Tạm dừng lúc: <ngày giờ>_

## Đang làm
<một đoạn: mục tiêu hiện tại và đang ở bước nào>

## Đã xong (đã kiểm chứng)
- ...

## Đang dở
- <file / tính năng> – <còn thiếu gì>

## Bước tiếp theo
1. <việc cụ thể, agent nào làm, đủ chi tiết để giao ngay>
2. ...

## Chờ người dùng quyết định
- ...

## Phát hiện bảo mật chưa xử lý
| Mức | Mã | Mô tả ngắn | Vị trí | Hướng sửa |

## Trạng thái
- Git: nhánh, các commit gần nhất, file chưa commit
- Test: <số đạt / trượt / bỏ qua, lúc nào>
- Agent bị dừng: <không có / danh sách>

## Lịch sử
- <ngày giờ> – Tạm dừng: <tóm tắt 1 dòng>
```

## 4. Kết thúc
- KHÔNG tự commit. Nếu có thay đổi chưa commit quan trọng, gợi ý người dùng chạy /git-commit trước khi tắt
  (hoặc cứ để nguyên, file vẫn còn trên đĩa).
- Báo người dùng ngắn gọn: đã lưu ở `.claude/TIEN-DO.md`, bước tiếp theo là gì, và cách quay lại:
  mở Claude Code ở thư mục repo rồi gõ `/hoan-thanh`
  (có thể chạy `claude --continue` để mở lại đúng hội thoại cũ trước khi gõ).
