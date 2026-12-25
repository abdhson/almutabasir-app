package io.github.nanomuse.ui.models

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openminis.app.MinisApp
import com.openminis.app.R
import com.openminis.app.ui.settings.SettingsChoiceRow
import com.openminis.app.ui.settings.SettingsRow
import com.openminis.app.ui.settings.SettingsScaffold
import com.openminis.app.ui.settings.SettingsSection
import io.github.nanomuse.cloud.Capabilities
import io.github.nanomuse.media.MediaModels
import io.github.nanomuse.models.ModelFavorites
import io.github.nanomuse.models.ModelPickerFilter
import io.github.nanomuse.models.ModelPickerSupport
import io.github.nanomuse.models.ModelSlots
import io.github.nanomuse.models.ModelSlots.Slot
import io.github.nanomuse.ui.home.MuseTones

/**
 * The picker behind each row of Settings → Models. Designed for 60+ models in the
 * compact navy-and-gold theme:
 * - Pinned favorites section at the top with one-tap star toggle per model.
 * - Live search bar matching both display name and model ID with a result counter.
 * - Quick filter chips (All, Favorites, Vision, Audio, Free) plus provider filter chips.
 * - Collapsible provider groups with model count badges; collapsed by default except
 *   the group holding the active model (auto-expanded when searching or filtering).
 */
@Composable
fun SlotPickerScreen(slot: Slot, onBack: () -> Unit, onAddProvider: () -> Unit) {
    val context = LocalContext.current
    val repo = (context.applicationContext as? MinisApp)?.providerRepositoryOrNull
    val config = repo?.config?.collectAsState()?.value
    var tick by remember { mutableIntStateOf(0) }
    val groups = remember(config, tick) { ModelSlots.groups(context, slot) }
    val current = remember(config, tick) { ModelSlots.current(context, slot) }
    val videoOff = remember(tick) { slot == Slot.VIDEO && ModelSlots.videoOff(context) }
    val chosen = remember(config, tick) { ModelSlots.isChosen(context, slot) }
    val automatic = remember(config, tick) { if (slot == Slot.CHAT) null else ModelSlots.automatic(context, slot) }
    var checking by remember { mutableStateOf(false) }

    var favorites by remember { mutableStateOf(ModelFavorites.load(context)) }
    var query by rememberSaveable { mutableStateOf("") }
    var activeFilter by rememberSaveable { mutableStateOf(ModelPickerFilter.ALL) }
    var selectedProviderId by rememberSaveable { mutableStateOf<String?>(null) }
    val activeProviderId = if (chosen && !videoOff) current?.instance?.id else null
    var expandedGroups by rememberSaveable(activeProviderId) {
        mutableStateOf(ModelPickerSupport.defaultExpandedProviders(activeProviderId))
    }

    // Model Studio does not list video models: the known ones are probed once a day per key.
    if (slot == Slot.VIDEO) {
        LaunchedEffect(groups.size) {
            val stale = groups.map { it.instance }.filter { MediaModels.availableVideoModels(context, it) == null || !MediaModels.videoCheckIsFresh(context, it) }
            if (stale.isEmpty()) return@LaunchedEffect
            checking = true
            stale.forEach { runCatching { MediaModels.checkVideoModels(context, it) } }
            checking = false
            tick++
        }
    }

    val allOptions = remember(groups) { groups.flatMap { it.options } }
    val totalModels = allOptions.size
    val isSearching = query.isNotBlank()
    val hasActiveFilter = isSearching || activeFilter != ModelPickerFilter.ALL || selectedProviderId != null

    val favoriteOptions = remember(allOptions, favorites, query, activeFilter, selectedProviderId) {
        allOptions.filter { option ->
            val isFav = ModelFavorites.key(option.instance.id, option.modelId) in favorites
            isFav &&
                (selectedProviderId == null || option.instance.id == selectedProviderId) &&
                ModelPickerSupport.matchesSearch(query, option.modelId, option.displayName) &&
                (activeFilter == ModelPickerFilter.FAVORITES ||
                    ModelPickerSupport.matchesFilter(activeFilter, isFavorite = true, option.supportsVision, option.supportsAudio, option.isFree))
        }
    }

    val filteredGroups = remember(groups, favorites, query, activeFilter, selectedProviderId) {
        groups.mapNotNull { group ->
            if (selectedProviderId != null && group.instance.id != selectedProviderId) return@mapNotNull null
            val kept = group.options.filter { option ->
                val isFav = ModelFavorites.key(option.instance.id, option.modelId) in favorites
                ModelPickerSupport.matchesSearch(query, option.modelId, option.displayName) &&
                    ModelPickerSupport.matchesFilter(activeFilter, isFav, option.supportsVision, option.supportsAudio, option.isFree)
            }
            if (kept.isEmpty()) null else group.copy(options = kept)
        }
    }
    val matchedCount = filteredGroups.sumOf { it.options.size }

    fun toggleFavorite(option: ModelSlots.Option) {
        favorites = ModelFavorites.toggle(context, option.instance.id, option.modelId)
    }

    fun isSelected(option: ModelSlots.Option): Boolean =
        chosen && !videoOff && current != null &&
            current.instance.id == option.instance.id &&
            current.modelId == option.modelId

    SettingsScaffold(title = stringResource(slotTitle(slot)), onBack = onBack) {
        Text(
            text = stringResource(slotSubtitle(slot)),
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp).padding(top = 10.dp),
        )
        if (slot != Slot.CHAT && groups.isNotEmpty()) {
            SettingsSection {
                AutomaticRow(
                    subtitle = automatic?.let { stringResource(R.string.nm_models_auto_currently, it.label(context)) }
                        ?: Capabilities.unavailableLine(context, slot.capability),
                    selected = !chosen,
                    onSelect = {
                        ModelSlots.clear(context, slot)
                        onBack()
                    },
                    showDivider = slot == Slot.VIDEO,
                )
                if (slot == Slot.VIDEO) {
                    SettingsChoiceRow(
                        title = stringResource(R.string.nm_media_video_off_option),
                        selected = videoOff,
                        onSelect = {
                            MediaModels.saveVideo(context, null, current?.modelId ?: MediaModels.DEFAULT_VIDEO_MODEL)
                            ModelSlots.lastChanged.value = Slot.VIDEO
                            onBack()
                        },
                        showDivider = false,
                    )
                }
            }
        }

        if (groups.isNotEmpty()) {
            // Search bar (always shown when models exist so finding any model is instant)
            SearchField(query = query, onChange = { query = it })

            // Match count indicator
            Text(
                text = if (hasActiveFilter) {
                    stringResource(R.string.nm_models_results_count, matchedCount, totalModels)
                } else {
                    stringResource(R.string.nm_models_total_count, totalModels)
                },
                fontSize = 12.sp,
                color = if (hasActiveFilter) MuseTones.action else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )

            // Quick filter chips (All, Favorites, Vision, Audio, Free)
            FilterChipRow(
                activeFilter = activeFilter,
                onSelectFilter = { activeFilter = it },
                favoritesCount = allOptions.count { ModelFavorites.key(it.instance.id, it.modelId) in favorites },
            )

            // Provider filter chips when multiple providers exist
            if (groups.size > 1) {
                ProviderFilterRow(
                    groups = groups,
                    selectedProviderId = selectedProviderId,
                    providerLabel = { ModelSlots.providerLabel(context, it.instance) },
                    onSelectProvider = { id ->
                        selectedProviderId = if (selectedProviderId == id) null else id
                    },
                )
            }

            // Pinned & Favorites section always at the top
            if (favoriteOptions.isNotEmpty() || activeFilter == ModelPickerFilter.FAVORITES) {
                Spacer(Modifier.height(10.dp))
                PinnedFavoritesCard(
                    options = favoriteOptions,
                    providerLabel = { ModelSlots.providerLabel(context, it.instance) },
                    isSelected = ::isSelected,
                    onSelect = { option ->
                        ModelSlots.choose(context, slot, option)
                        onBack()
                    },
                    onToggleFavorite = ::toggleFavorite,
                )
            }

            // Empty state when search or filter matches nothing
            if (matchedCount == 0 && activeFilter != ModelPickerFilter.FAVORITES) {
                Text(
                    text = stringResource(R.string.nm_models_no_match),
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
                )
            }

            // Collapsible provider groups
            if (activeFilter != ModelPickerFilter.FAVORITES) {
                filteredGroups.forEach { group ->
                    val providerId = group.instance.id
                    val containsActive = activeProviderId == providerId
                    val isExpanded = hasActiveFilter || providerId in expandedGroups
                    Spacer(Modifier.height(10.dp))
                    CollapsibleProviderCard(
                        title = ModelSlots.providerLabel(context, group.instance),
                        count = group.options.size,
                        containsActive = containsActive,
                        expanded = isExpanded,
                        onToggleExpand = {
                            expandedGroups = if (providerId in expandedGroups) {
                                expandedGroups - providerId
                            } else {
                                expandedGroups + providerId
                            }
                        },
                        options = group.options,
                        isFavorite = { ModelFavorites.key(it.instance.id, it.modelId) in favorites },
                        isSelected = ::isSelected,
                        onSelect = { option ->
                            ModelSlots.choose(context, slot, option)
                            onBack()
                        },
                        onToggleFavorite = ::toggleFavorite,
                    )
                }
            }
        }

        if (checking) {
            SettingsRow(
                title = stringResource(R.string.nm_media_checking),
                titleColor = MaterialTheme.colorScheme.onSurfaceVariant,
                showDivider = false,
                trailing = { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MuseTones.action) },
            )
        }
        SettingsSection(
            footer = if (groups.isEmpty()) Capabilities.unavailableLine(context, slot.capability)
            else if (slot == Slot.CHAT) stringResource(R.string.nm_models_chat_applies) else null,
        ) {
            SettingsRow(
                title = stringResource(R.string.nm_media_add_provider),
                titleColor = MuseTones.action,
                onClick = onAddProvider,
                showChevron = false,
                showDivider = false,
            )
        }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 14.dp)
            .height(42.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MuseTones.fill)
            .border(
                width = 1.dp,
                color = if (query.isNotEmpty()) MuseTones.action.copy(alpha = 0.7f) else MuseTones.hairline,
                shape = RoundedCornerShape(12.dp),
            )
            .padding(start = 12.dp, end = 4.dp),
    ) {
        Icon(
            Icons.Outlined.Search,
            contentDescription = null,
            tint = if (query.isNotEmpty()) MuseTones.action else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text(
                    stringResource(R.string.nm_models_search),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onChange,
                singleLine = true,
                textStyle = LocalTextStyle.current.copy(color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp),
                cursorBrush = SolidColor(MuseTones.action),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            IconButton(onClick = { onChange("") }, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = stringResource(R.string.nm_models_search_clear),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun FilterChipRow(
    activeFilter: ModelPickerFilter,
    onSelectFilter: (ModelPickerFilter) -> Unit,
    favoritesCount: Int,
) {
    val chips = listOf(
        ModelPickerFilter.ALL to stringResource(R.string.nm_models_filter_all),
        ModelPickerFilter.FAVORITES to if (favoritesCount > 0) {
            "${stringResource(R.string.nm_models_filter_favorites)} ($favoritesCount)"
        } else {
            stringResource(R.string.nm_models_filter_favorites)
        },
        ModelPickerFilter.VISION to stringResource(R.string.nm_models_filter_vision),
        ModelPickerFilter.AUDIO to stringResource(R.string.nm_models_filter_audio),
        ModelPickerFilter.FREE to stringResource(R.string.nm_models_filter_free),
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        chips.forEach { (filter, label) ->
            CompactGoldChip(
                label = label,
                selected = activeFilter == filter,
                onClick = { onSelectFilter(filter) },
            )
        }
    }
}

@Composable
private fun ProviderFilterRow(
    groups: List<ModelSlots.Group>,
    selectedProviderId: String?,
    providerLabel: (ModelSlots.Group) -> String,
    onSelectProvider: (String?) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        CompactGoldChip(
            label = stringResource(R.string.nm_models_filter_all_providers),
            selected = selectedProviderId == null,
            onClick = { onSelectProvider(null) },
        )
        groups.forEach { group ->
            CompactGoldChip(
                label = "${providerLabel(group)} (${group.options.size})",
                selected = selectedProviderId == group.instance.id,
                onClick = { onSelectProvider(group.instance.id) },
            )
        }
    }
}

@Composable
private fun CompactGoldChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val bg = if (selected) MuseTones.action else MuseTones.fill
    val border = if (selected) MuseTones.action else MuseTones.hairline
    val ink = if (selected) {
        if (MuseTones.isDark) Color(0xFF0B1220) else Color.White
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Surface(
        shape = CircleShape,
        color = bg,
        border = BorderStroke(1.dp, border),
        modifier = Modifier.clip(CircleShape).clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = ink,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun PinnedFavoritesCard(
    options: List<ModelSlots.Option>,
    providerLabel: (ModelSlots.Option) -> String,
    isSelected: (ModelSlots.Option) -> Boolean,
    onSelect: (ModelSlots.Option) -> Unit,
    onToggleFavorite: (ModelSlots.Option) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MuseTones.surface,
        border = BorderStroke(1.dp, MuseTones.action.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    ) {
        Column {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MuseTones.action.copy(alpha = if (MuseTones.isDark) 0.14f else 0.08f))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Icon(
                    Icons.Filled.Star,
                    contentDescription = null,
                    tint = MuseTones.action,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.nm_models_favorites_section),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MuseTones.action,
                    modifier = Modifier.weight(1f),
                )
                CountBadge(options.size, accent = true)
            }
            if (options.isEmpty()) {
                Text(
                    text = stringResource(R.string.nm_models_favorites_empty),
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                )
            } else {
                options.forEachIndexed { index, option ->
                    if (index > 0) RowHairline()
                    ModelPickerRow(
                        option = option,
                        subtitleOverride = providerLabel(option),
                        isFavorite = true,
                        selected = isSelected(option),
                        onSelect = { onSelect(option) },
                        onToggleFavorite = { onToggleFavorite(option) },
                    )
                }
            }
        }
    }
}

@Composable
private fun CollapsibleProviderCard(
    title: String,
    count: Int,
    containsActive: Boolean,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    options: List<ModelSlots.Option>,
    isFavorite: (ModelSlots.Option) -> Boolean,
    isSelected: (ModelSlots.Option) -> Boolean,
    onSelect: (ModelSlots.Option) -> Unit,
    onToggleFavorite: (ModelSlots.Option) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MuseTones.surface,
        border = BorderStroke(
            width = 1.dp,
            color = if (containsActive) MuseTones.action.copy(alpha = 0.6f) else MuseTones.hairline,
        ),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    ) {
        Column {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand)
                    .padding(horizontal = 14.dp, vertical = 11.dp),
            ) {
                if (containsActive) {
                    Box(
                        Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(MuseTones.action),
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    text = title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                CountBadge(count, accent = containsActive)
                Spacer(Modifier.width(6.dp))
                Icon(
                    imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column {
                    RowHairline()
                    options.forEachIndexed { index, option ->
                        if (index > 0) RowHairline()
                        ModelPickerRow(
                            option = option,
                            subtitleOverride = null,
                            isFavorite = isFavorite(option),
                            selected = isSelected(option),
                            onSelect = { onSelect(option) },
                            onToggleFavorite = { onToggleFavorite(option) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelPickerRow(
    option: ModelSlots.Option,
    subtitleOverride: String?,
    isFavorite: Boolean,
    selected: Boolean,
    onSelect: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    val hasDistinctName = !option.displayName.isNullOrBlank() && option.displayName != option.modelId
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .background(if (selected) MuseTones.action.copy(alpha = if (MuseTones.isDark) 0.12f else 0.08f) else Color.Transparent)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(start = 4.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
    ) {
        IconButton(
            onClick = onToggleFavorite,
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                imageVector = if (isFavorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                contentDescription = stringResource(
                    if (isFavorite) R.string.nm_models_unpin else R.string.nm_models_pin,
                ),
                tint = if (isFavorite) MuseTones.action else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size(19.dp),
            )
        }
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (option.recommended) RecommendedMark()
                Text(
                    text = if (hasDistinctName) option.displayName!! else option.modelId,
                    fontSize = 13.5.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(top = 1.dp),
            ) {
                val sub = when {
                    subtitleOverride != null -> "$subtitleOverride · ${option.modelId}"
                    hasDistinctName -> option.modelId
                    else -> null
                }
                if (sub != null) {
                    Text(
                        text = sub,
                        fontSize = 11.sp,
                        fontFamily = if (subtitleOverride == null) FontFamily.Monospace else FontFamily.Default,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                if (option.supportsVision) {
                    Icon(
                        Icons.Outlined.Visibility,
                        contentDescription = stringResource(R.string.nm_models_filter_vision),
                        tint = MuseTones.action.copy(alpha = 0.9f),
                        modifier = Modifier.size(13.dp),
                    )
                }
                if (option.supportsAudio) {
                    Icon(
                        Icons.Outlined.GraphicEq,
                        contentDescription = stringResource(R.string.nm_models_filter_audio),
                        tint = MuseTones.action.copy(alpha = 0.9f),
                        modifier = Modifier.size(13.dp),
                    )
                }
                if (option.isFree) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = MuseTones.action.copy(alpha = if (MuseTones.isDark) 0.18f else 0.12f),
                    ) {
                        Text(
                            text = stringResource(R.string.nm_models_badge_free),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MuseTones.action,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                    }
                }
            }
        }
        Box(
            modifier = Modifier
                .size(20.dp)
                .then(
                    if (selected) Modifier.background(MuseTones.action, CircleShape)
                    else Modifier.border(1.5.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = null,
                    tint = if (MuseTones.isDark) Color(0xFF0B1220) else Color.White,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
    }
}

@Composable
private fun CountBadge(count: Int, accent: Boolean) {
    Surface(
        shape = CircleShape,
        color = if (accent) MuseTones.action.copy(alpha = if (MuseTones.isDark) 0.22f else 0.14f) else MuseTones.fill,
    ) {
        Text(
            text = count.toString(),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (accent) MuseTones.action else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun RowHairline() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .height(0.5.dp)
            .background(MuseTones.hairline.copy(alpha = 0.6f)),
    )
}

@Composable
private fun AutomaticRow(subtitle: String?, selected: Boolean, onSelect: () -> Unit, showDivider: Boolean) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 54.dp)
                .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.nm_models_auto), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                if (subtitle != null) {
                    Text(subtitle, fontSize = 12.5.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .then(
                        if (selected) Modifier.background(MuseTones.action, CircleShape)
                        else Modifier.border(1.5.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Icon(
                        Icons.Default.Check,
                        contentDescription = null,
                        tint = if (MuseTones.isDark) Color(0xFF0B1220) else Color.White,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
        }
        if (showDivider) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 14.dp)
                    .height(0.5.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            )
        }
    }
}
