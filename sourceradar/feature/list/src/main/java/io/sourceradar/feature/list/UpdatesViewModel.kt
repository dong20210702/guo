package io.sourceradar.feature.list

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.sourceradar.core.data.RepoCatalogRepository
import io.sourceradar.core.data.db.UpdateEventEntity
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 更新列表页：通知点击进这里，看到所有变化（而不是某一个详情页）。 */
class UpdatesViewModel(app: Application) : AndroidViewModel(app) {
    private val catalog = RepoCatalogRepository.get(app)

    val events: StateFlow<List<UpdateEventEntity>> = catalog.dao.observeEvents()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch { catalog.dao.markAllEventsRead() }
    }

    fun repoExists(databaseId: Long): Boolean = catalog.findById(databaseId) != null
}
