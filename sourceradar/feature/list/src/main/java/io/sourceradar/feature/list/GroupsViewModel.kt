package io.sourceradar.feature.list

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.sourceradar.core.data.RepoCatalogRepository
import io.sourceradar.core.model.Repo
import io.sourceradar.core.model.RepoGroup
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class GroupsUiState(
    val groups: List<RepoGroup> = emptyList(),
    val members: Map<Long, List<Long>> = emptyMap(),
    /** 订阅仓库（收藏 + 自定义），打标签的对象。 */
    val repos: List<Repo> = emptyList(),
    val nameInput: String = "",
    val colorInput: Long = RepoGroup.DEFAULT_COLOR,
    val message: String? = null,
    val isError: Boolean = false,
)

/** 分组管理：建组（带颜色）、按组静音、给订阅仓库打标签。 */
class GroupsViewModel(app: Application) : AndroidViewModel(app) {
    private val catalog = RepoCatalogRepository.get(app)

    private val _nameInput = MutableStateFlow("")
    private val _colorInput = MutableStateFlow(RepoGroup.DEFAULT_COLOR)
    private val _message = MutableStateFlow<Pair<String, Boolean>?>(null)

    private data class CatalogGroups(
        val groups: List<RepoGroup>,
        val members: Map<Long, List<Long>>,
        val repos: List<Repo>,
    )

    private data class GroupForm(
        val name: String,
        val color: Long,
        val message: Pair<String, Boolean>?,
    )

    private val catalogState = combine(
        catalog.groups,
        catalog.groupMembers,
        catalog.subscriptionRepos,
    ) { groups, members, repos -> CatalogGroups(groups, members, repos) }

    private val formState = combine(_nameInput, _colorInput, _message) { name, color, msg ->
        GroupForm(name, color, msg)
    }

    val uiState: StateFlow<GroupsUiState> = combine(catalogState, formState) { c, f ->
        GroupsUiState(
            groups = c.groups,
            members = c.members,
            repos = c.repos,
            nameInput = f.name,
            colorInput = f.color,
            message = f.message?.first,
            isError = f.message?.second == true,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GroupsUiState())

    fun onNameChange(value: String) { _nameInput.value = value }
    fun onColorChange(value: Long) { _colorInput.value = value }
    fun clearMessage() { _message.value = null }

    fun addGroup() {
        val name = _nameInput.value.trim()
        if (name.isBlank()) {
            _message.value = "请输入分组名称" to true
            return
        }
        viewModelScope.launch {
            runCatching { catalog.addGroup(name, _colorInput.value) }
                .onSuccess { group ->
                    _nameInput.value = ""
                    _message.value = "已创建分组「${group.name}」" to false
                }
                .onFailure { t ->
                    _message.value = (t.message ?: "创建失败") to true
                }
        }
    }

    /** 静音只影响系统通知，事件仍写入更新列表，UI 文案要说清。 */
    fun setGroupMuted(groupId: Long, muted: Boolean) {
        viewModelScope.launch { catalog.setGroupMuted(groupId, muted) }
    }

    fun deleteGroup(group: RepoGroup) {
        viewModelScope.launch {
            catalog.deleteGroup(group.id)
            _message.value = "已删除分组「${group.name}」" to false
        }
    }

    fun toggleRepoGroup(repoId: Long, groupId: Long) {
        viewModelScope.launch { catalog.toggleRepoGroup(repoId, groupId) }
    }
}
