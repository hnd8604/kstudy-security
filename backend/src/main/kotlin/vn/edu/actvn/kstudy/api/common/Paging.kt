package vn.edu.actvn.kstudy.api.common

import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort

// Dựng PageRequest cho mọi endpoint phân trang. Chặn trần số trang: page * size mà vượt Integer.MAX_VALUE
// thì Spring Data ném lỗi (trước đây thành 500). Trần 10.000 trang là đủ cho mọi nhu cầu thật.
object Paging {
    const val MAX_PAGE = 10_000

    fun request(page: Int, size: Int, maxSize: Int, sort: Sort = Sort.unsorted()): PageRequest {
        if (page > MAX_PAGE) {
            throw ApiException.badRequest("INVALID_PAGE", "Số trang tối đa là $MAX_PAGE")
        }
        return PageRequest.of(page.coerceAtLeast(0), size.coerceIn(1, maxSize), sort)
    }
}
