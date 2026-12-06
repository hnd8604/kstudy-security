---
name: hoan-thanh
description: Tiếp tục công việc sau khi tạm dừng - đọc .claude/TIEN-DO.md, đối chiếu với trạng thái repo hiện tại, tóm tắt cho người dùng rồi làm tiếp bước kế tiếp.
disable-model-invocation: true
---

# Tiếp tục công việc

## 1. Đọc tiến độ
- Đọc `.claude/TIEN-DO.md`. Nếu không có file: báo người dùng là chưa có lần tạm dừng nào, hỏi họ muốn làm gì.
- Đọc thêm `CLAUDE.md` và `docs/huong-dan-agent-skill.md` nếu cần bối cảnh.

## 2. Đối chiếu với thực tế (chạy lệnh, không tin file mù quáng)
- `git branch --show-current`, `git status --short`, `git log --oneline -5`: so với mục "Trạng thái".
  Nếu khác (có commit mới, file bị sửa trong lúc nghỉ), nêu rõ khác ở đâu.
- Nếu file ghi test đang xanh nhưng code đã đổi: chạy lại `cd backend && ./gradlew test -q` để có mốc chuẩn.
- Các "Agent bị dừng" phải chạy lại từ đầu (agent cũ không còn).

## 3. Tóm tắt cho người dùng (ngắn, 5–10 dòng)
- Đang ở đâu, việc tiếp theo là gì, có gì khác so với lúc tạm dừng.
- Nếu mục "Chờ người dùng quyết định" có nội dung: hỏi những câu đó TRƯỚC, đừng tự quyết.

## 4. Làm tiếp
- Nếu không có gì chờ quyết định: bắt đầu bước 1 trong "Bước tiếp theo", dùng đúng agent ghi trong đó
  và theo vòng lặp trong docs/huong-dan-agent-skill.md (dev → test-engineer → security-auditor → commit).
- Thêm vào mục "Lịch sử" của `.claude/TIEN-DO.md`: `<ngày giờ> – Tiếp tục`.
- Mỗi khi xong một bước, cập nhật file (gạch bước đó khỏi "Bước tiếp theo", chuyển sang "Đã xong").
