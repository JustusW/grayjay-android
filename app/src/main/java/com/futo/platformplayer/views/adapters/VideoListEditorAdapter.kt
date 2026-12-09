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

        return holder;
    }

    override fun onBindViewHolder(viewHolder: VideoListEditorViewHolder, position: Int) {
        val videos = _videos ?: return;
        val v = videos[position];
        viewHolder.bind(v, canEdit, v.url == playingUrl, selectable, v.url in _selected);
    }

    override fun onBindViewHolder(viewHolder: VideoListEditorViewHolder, position: Int, payloads: MutableList<Any>) {
        //A selection change only touches the checkbox
        if (payloads.isNotEmpty() && payloads.all { it === PAYLOAD_SELECTION }) {
            val v = _videos?.getOrNull(position) ?: return;
            viewHolder.bindSelected(v.url in _selected);
            return;
        }
        onBindViewHolder(viewHolder, position);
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
