package vn.edu.actvn.kstudy.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import vn.edu.actvn.kstudy.data.ai.AiService
import vn.edu.actvn.kstudy.data.ai.ApiAiService
import vn.edu.actvn.kstudy.data.repository.AttendanceDataSource
import vn.edu.actvn.kstudy.data.repository.AttendanceStatsRepository
import vn.edu.actvn.kstudy.data.repository.StudentImportRepository
import vn.edu.actvn.kstudy.data.repository.StudentImportStore

// Creates the ViewModels that take their dependencies through the constructor
object KstudyViewModelFactory : ViewModelProvider.Factory {

    // Test giao diện thay các hàm này bằng bản giả trong bộ nhớ để màn hình chạy được mà không cần backend
    var dataSourceProvider: () -> AttendanceDataSource = { AttendanceStatsRepository() }
    var aiServiceProvider: () -> AiService = { ApiAiService() }
    var importStoreProvider: () -> StudentImportStore = { StudentImportRepository() }

    fun useRealServices() {
        dataSourceProvider = { AttendanceStatsRepository() }
        aiServiceProvider = { ApiAiService() }
        importStoreProvider = { StudentImportRepository() }
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return when {
            modelClass.isAssignableFrom(StatsViewModel::class.java) ->
                StatsViewModel(dataSourceProvider(), aiServiceProvider()) as T
            modelClass.isAssignableFrom(AiChatViewModel::class.java) ->
                AiChatViewModel(dataSourceProvider(), aiServiceProvider()) as T
            modelClass.isAssignableFrom(TimetableViewModel::class.java) ->
                TimetableViewModel(dataSourceProvider()) as T
            modelClass.isAssignableFrom(ImportStudentsViewModel::class.java) ->
                ImportStudentsViewModel(importStoreProvider()) as T
            else -> throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
        }
    }
}
