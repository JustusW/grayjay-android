package com.futo.platformplayer.views.adapters

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.futo.platformplayer.R
import com.futo.platformplayer.api.media.models.video.IPlatformVideo
import com.futo.platformplayer.constructs.Event1

class VideoListEditorAdapter : RecyclerView.Adapter<VideoListEditorViewHolder> {
    private var _videos: ArrayList<IPlatformVideo>? = null;
    private val _touchHelper: ItemTouchHelper;

    val onClick = Event1<IPlatformVideo>();
    val onRemove = Event1<IPlatformVideo>();
    val onOptions = Event1<IPlatformVideo>();
    var canEdit = false
        private set;
    /** Url of the video to mark as playing, if any. */
    var playingUrl: String? = null
        private set;

    //fork: queue-select - checkboxes and first / next / last buttons on each row (the queue panel turns them on)
    var selectable = false
        private set;
    /** The selected videos' urls, kept across list updates (pruned to what is still listed). */
    private val _selected = LinkedHashSet<String>();
    val selectedUrls: Set<String> get() = _selected;
    val onSelectionChanged = Event1<Int>();
    val onQueueFirst = Event1<IPlatformVideo>();
    val onQueueNext = Event1<IPlatformVideo>();
    val onQueueLast = Event1<IPlatformVideo>();
    //fork: queue-select-2 - one place up / down; a group drag marks its dragged row and dims the others moving with it
    val onQueueUp = Event1<IPlatformVideo>();
    val onQueueDown = Event1<IPlatformVideo>();
    /** Url of the selected row being dragged with the rest of the selection, while a group drag lasts. */
    var groupDragUrl: String? = null
        private set;
    //fork: queue-select end

    constructor(touchHelper: ItemTouchHelper) : super() {
        _touchHelper = touchHelper;
    }

    override fun getItemCount() = _videos?.size ?: 0;

    override fun onCreateViewHolder(viewGroup: ViewGroup, viewType: Int): VideoListEditorViewHolder {
        val view = LayoutInflater.from(viewGroup.context).inflate(R.layout.list_playlist, viewGroup, false);
        val holder = VideoListEditorViewHolder(view, _touchHelper);

        holder.onRemove.subscribe { v -> onRemove.emit(v); };
        holder.onOptions.subscribe { v -> onOptions.emit(v); };
        holder.onClick.subscribe { v -> onClick.emit(v); };
        holder.onSelectChanged.subscribe { v, checked ->
            val changed = if (checked) _selected.add(v.url) else _selected.remove(v.url);
            if (changed)
                onSelectionChanged.emit(_selected.size);
        };
        holder.onQueueFirst.subscribe(onQueueFirst::emit);
        holder.onQueueNext.subscribe(onQueueNext::emit);
        holder.onQueueLast.subscribe(onQueueLast::emit);
        holder.onQueueUp.subscribe(onQueueUp::emit);
        holder.onQueueDown.subscribe(onQueueDown::emit);

        return holder;
    }

    override fun onBindViewHolder(viewHolder: VideoListEditorViewHolder, position: Int) {
        val videos = _videos ?: return;
        val v = videos[position];
        viewHolder.bind(v, canEdit, v.url == playingUrl, selectable, v.url in _selected);
        bindState(viewHolder, position);
    }

    override fun onBindViewHolder(viewHolder: VideoListEditorViewHolder, position: Int, payloads: MutableList<Any>) {
        //A selection, group drag or position change only touches the checkbox, the badge and the buttons
        if (payloads.isNotEmpty() && payloads.all { it === PAYLOAD_SELECTION }) {
            bindState(viewHolder, position);
            return;
        }
        onBindViewHolder(viewHolder, position);
    }

    private fun bindState(viewHolder: VideoListEditorViewHolder, position: Int) {
        val videos = _videos ?: return;
        val v = videos.getOrNull(position) ?: return;
        val selected = v.url in _selected;
        val group = groupDragUrl;
        viewHolder.bindState(selected, position == 0, position == videos.size - 1,
            groupCount = if (group != null && v.url == group) _selected.size else 0,
            movingWithDrag = group != null && selected && v.url != group);
    }

    /** Starts (url of the dragged selected row) or ends (null) a group drag's marks. */
    fun setGroupDrag(url: String?) {
        if (groupDragUrl == url)
            return;
        groupDragUrl = url;
        refreshState();
    }

    /** Rebinds what depends on the position or the selection (after rows moved without a new list). */
    fun refreshState() {
        _videos?.let { notifyItemRangeChanged(0, it.size, PAYLOAD_SELECTION); };
    }

    //fork: queue-select
    fun setSelectable(selectable: Boolean) {
        if (this.selectable == selectable)
            return;
        this.selectable = selectable;
        if (!selectable)
            _selected.clear();
        _videos?.let { notifyItemRangeChanged(0, it.size); };
    }

    /** Selects every video, or none. */
    fun selectAll(all: Boolean) {
        val videos = _videos ?: return;
        _selected.clear();
        if (all)
            videos.mapTo(_selected) { it.url };
        notifyItemRangeChanged(0, videos.size, PAYLOAD_SELECTION);
        onSelectionChanged.emit(_selected.size);
    }

    /** Drops selected urls that are no longer listed (after the list changed). */
    private fun pruneSelection() {
        if (_selected.isEmpty())
            return;
        val listed = _videos?.map { it.url }?.toHashSet() ?: hashSetOf();
        if (_selected.retainAll(listed))
            onSelectionChanged.emit(_selected.size);
    }
    //fork: queue-select end

    fun setCanEdit(canEdit: Boolean, notify: Boolean = false) {
        this.canEdit = canEdit;
        if (notify) {
            _videos?.let { notifyItemRangeChanged(0, it.size); };
        }
    }

    /** A video left the list without a new list (the trash button). */
    fun notifyVideoRemoved(index: Int) {
        notifyItemRemoved(index);
        pruneSelection();
        refreshState();
    }

    fun setPlayingUrl(url: String?) {
        if (playingUrl == url)
            return;
        playingUrl = url;
        _videos?.let { notifyItemRangeChanged(0, it.size); };
    }

    fun setVideos(videos: ArrayList<IPlatformVideo>, canEdit: Boolean) {
        _videos = videos;
        setCanEdit(canEdit, false);
        notifyDataSetChanged();
        pruneSelection();
    }

    companion object {
        private val PAYLOAD_SELECTION = Any();
    }
}
