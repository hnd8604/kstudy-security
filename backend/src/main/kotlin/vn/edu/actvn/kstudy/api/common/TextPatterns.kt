package vn.edu.actvn.kstudy.api.common

// Biểu thức chính quy dùng chung cho @field:Pattern trên DTO. NUL làm Postgres từ chối tham số truy vấn (SQLState 22021); ký tự điều
// khiển còn dùng để chèn xuống dòng vào log/header; ký tự đảo chiều chữ (bidi) dùng để giả tên/nội dung giống hệt bản thật.
object TextPatterns {
    // Tập ký tự KHÔNG nhìn thấy được: khoảng trắng Unicode (Zs, Zl, Zp: NBSP U+00A0, U+3000, U+2007...), điều khiển (Cc), định dạng (Cf), surrogate lẻ (Cs),
    // dấu tổ hợp trơ trọi (Mn, Me: gồm U+034F, bộ chọn biến thể U+FE00-FE0F và U+E0100-E01EF) và các ký tự "trống" thuộc loại chữ/ký hiệu mà font vẽ ra
    // khoảng trắng: Hangul filler U+3164, U+115F, U+1160, U+FFA0 và braille trống U+2800 (T6).
    private const val INVISIBLE = "\\p{Z}\\p{Cc}\\p{Cf}\\p{Cs}\\p{Mn}\\p{Me}\\u3164\\u115F\\u1160\\uFFA0\\u2800"

    // Chuỗi PHẢI có ít nhất một ký tự nhìn thấy được. Chuỗi gồm toàn ký tự vô hình (ZWSP, NBSP, U+3000, braille trống...) trông như rỗng nhưng qua được @NotBlank
    // (isBlank của Java không coi chúng là trắng), nên dùng để tạo tên/lý do "trống" hay hai tên giống hệt nhau (T6). Phần lookahead chạy một lần, tuyến tính theo độ dài.
    private const val HAS_VISIBLE = "(?=[\\s\\S]*[^$INVISIBLE])"

    // Chuỗi một dòng: tên đăng nhập, họ tên, tên lớp, tên thiết bị, email, token...
    // Chặn: ký tự điều khiển (Cc, gồm NUL, \n, \r, \t), MỌI ký tự định dạng vô hình (Cf: U+200B, U+202E, U+2060, ký tự thẻ U+E0000-E007F...), surrogate lẻ
    // (Cs: nửa cặp UTF-16 hỏng, không mã hóa được thành UTF-8), U+2028/U+2029 (dấu ngắt dòng/đoạn của Unicode, không thuộc Cc/Cf nhưng nhiều bộ đọc dòng
    // coi là xuống dòng) và (T6) các ký tự trống nhìn như khoảng trắng: U+3164, U+115F, U+1160, U+FFA0, U+2800, U+034F, bộ chọn biến thể U+FE00-FE0F, U+E0100-E01EF.
    // Tên người không cần ZWJ/ZWNJ/bộ chọn biến thể nên chặn hết cho gọn. Ngoài khoảng trắng thường, chuỗi phải có ít nhất một ký tự nhìn thấy được (chuỗi rỗng hoặc
    // toàn dấu cách vẫn qua mẫu này: @NotBlank/@Size của từng trường quyết định như trước).
    // U7 (bước 10) chặn thêm: bộ chọn biến thể Mông Cổ U+180B-180F, nguyên âm Khmer vô hình U+17B4/17B5, ký tự dùng riêng (Co: U+E000-F8FF và hai mặt phẳng dùng riêng
    // 15-16) và ký tự không dùng (noncharacter: U+FDD0-FDEF, U+FFFE/FFFF và hai ký tự cuối mỗi mặt phẳng U+1FFFE... U+10FFFF).
    const val SINGLE_LINE =
        "(?: *|$HAS_VISIBLE[^\\p{Cc}\\p{Cf}\\p{Cs}\\p{Co}\\u2028\\u2029\\u3164\\u115F\\u1160\\uFFA0\\u2800\\u034F\\uFE00-\\uFE0F\\x{E0100}-\\x{E01EF}" +
            "\\u180B-\\u180F\\u17B4\\u17B5\\uFDD0-\\uFDEF\\uFFFE\\uFFFF\\x{1FFFE}-\\x{1FFFF}\\x{2FFFE}-\\x{2FFFF}\\x{3FFFE}-\\x{3FFFF}\\x{4FFFE}-\\x{4FFFF}\\x{5FFFE}-\\x{5FFFF}\\x{6FFFE}-\\x{6FFFF}\\x{7FFFE}-\\x{7FFFF}\\x{8FFFE}-\\x{8FFFF}\\x{9FFFE}-\\x{9FFFF}\\x{AFFFE}-\\x{AFFFF}\\x{BFFFE}-\\x{BFFFF}\\x{CFFFE}-\\x{CFFFF}\\x{DFFFE}-\\x{DFFFF}\\x{EFFFE}-\\x{EFFFF}\\x{FFFFE}-\\x{FFFFF}\\x{10FFFE}-\\x{10FFFF}]*)"

    // Văn bản nhiều dòng (lý do nghỉ, ghi chú): cho phép \n, \r, \t và KHÔNG chặn mọi Cf như SINGLE_LINE: người dùng dán từ Word/Zalo
    // hay mang theo U+00AD (soft hyphen), U+200B (ZWSP), và emoji ghép bằng ZWJ (👨‍👩‍👧) cần U+200D; chặn hết Cf là làm hỏng văn bản
    // hợp lệ (S8). Chỉ chặn: ký tự điều khiển Cc (trừ \n \r \t), surrogate lẻ (Cs), ký tự bidi (U+202A–202E, U+2066–2069, loại đảo chiều chữ để giả
    // nội dung), U+2028/U+2029 và (T6) dấu chiều chữ ẩn U+200E (LRM), U+200F (RLM), U+061C (ALM) cùng ký tự thẻ U+E0000–E007F ("ASCII smuggling": giấu chữ
    // vô hình trong nội dung). Cái giá: cờ emoji dùng chuỗi thẻ (cờ Anh/Scotland/Wales) bị từ chối; cờ quốc gia thường (🇻🇳) và emoji ZWJ vẫn qua.
    // Có ít nhất một ký tự nhìn thấy được, trừ chuỗi rỗng hoặc chỉ gồm khoảng trắng ASCII/xuống dòng/tab (để @NotBlank hoặc trường tùy chọn xử lý như trước).
    // U7 (bước 10) chặn thêm: toán tử toán học ẩn U+2061-2064, ký tự chú thích xen dòng U+FFF9-FFFB và BOM/ZWNBSP U+FEFF.
    const val MULTI_LINE =
        "(?:[ \\t\\r\\n]*|$HAS_VISIBLE[\\n\\r\\t[^\\p{Cc}\\p{Cs}\\u202A-\\u202E\\u2066-\\u2069\\u2028\\u2029\\u200E\\u200F\\u061C\\x{E0000}-\\x{E007F}" +
            "\\u2061-\\u2064\\uFFF9-\\uFFFB\\uFEFF]]*)"

    const val SINGLE_LINE_MESSAGE = "Không được chứa ký tự điều khiển hoặc ký tự vô hình"
    const val MULTI_LINE_MESSAGE = "Không được chứa ký tự điều khiển (chỉ cho phép xuống dòng và tab) hoặc ký tự đảo chiều chữ"
}
