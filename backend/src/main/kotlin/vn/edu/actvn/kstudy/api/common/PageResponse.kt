package vn.edu.actvn.kstudy.api.common

import org.springframework.data.domain.Page

data class PageResponse<T : Any>(
    val items: List<T>,
    val page: Int,
    val size: Int,
    val totalItems: Long,
) {
    companion object {
        fun <E : Any, T : Any> of(page: Page<E>, map: (E) -> T) =
            PageResponse(page.content.map(map), page.number, page.size, page.totalElements)
    }
}
