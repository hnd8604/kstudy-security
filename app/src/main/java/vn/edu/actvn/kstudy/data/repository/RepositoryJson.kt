package vn.edu.actvn.kstudy.data.repository

import org.json.JSONArray
import org.json.JSONObject
import vn.edu.actvn.kstudy.data.model.PersonalInfo
import vn.edu.actvn.kstudy.data.remote.Api
import vn.edu.actvn.kstudy.data.remote.ApiPage
import vn.edu.actvn.kstudy.data.remote.mapObjects
import vn.edu.actvn.kstudy.util.ApiDates

// Phần dùng chung của các repository gọi API: dựng JSON gửi lên và đọc danh sách phân trang

// org.json: put(tên, null) xóa khóa; JSON null thật phải dùng JSONObject.NULL (server hiểu là "không có giá trị")
internal fun JSONObject.putNullable(name: String, value: String?): JSONObject =
    put(name, value?.trim()?.takeIf { it.isNotEmpty() } ?: JSONObject.NULL)

// Các trường hồ sơ cá nhân theo hợp đồng: email, phone, gender (MALE/FEMALE/OTHER), dateOfBirth (ISO), address
internal fun JSONObject.putPersonal(phone: String, personal: PersonalInfo): JSONObject =
    putNullable("email", personal.email)
        .putNullable("phone", phone)
        .putNullable("gender", ApiDates.genderToApi(personal.gender))
        .putNullable("dateOfBirth", ApiDates.appDateToIso(personal.dateOfBirth))
        .putNullable("address", personal.address)

internal fun <T> parsePage(json: String, transform: (JSONObject) -> T): ApiPage<T> {
    val o = JSONObject(json)
    return ApiPage(
        o.optJSONArray("items")?.mapObjects(transform).orEmpty(),
        o.optInt("page"), o.optInt("size"), o.optLong("totalItems"),
    )
}

// Đọc hết các trang của một danh sách phân trang (size 100). Chặn ở MAX_PAGES để một máy chủ lỗi không làm app lặp vô hạn.
internal suspend fun <T> fetchAllPages(path: String, transform: (JSONObject) -> T): List<T> {
    val all = ArrayList<T>()
    val separator = if ('?' in path) '&' else '?'
    for (page in 0 until MAX_PAGES) {
        val result = parsePage(Api.client().get("$path${separator}page=$page&size=$PAGE_SIZE"), transform)
        all += result.items
        if (result.items.isEmpty() || all.size >= result.totalItems) break
    }
    return all
}

internal fun JSONArray.objects(): List<JSONObject> = mapObjects { it }

private const val PAGE_SIZE = 100
private const val MAX_PAGES = 50
