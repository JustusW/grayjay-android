package com.futo.platformplayer.views.lists

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.futo.platformplayer.Settings
import com.futo.platformplayer.UIDialogs
import com.futo.platformplayer.UISlideOverlays
import com.futo.platformplayer.api.media.models.video.IPlatformVideo
import com.futo.platformplayer.constructs.Event1
import com.futo.platformplayer.constructs.Event2
import com.futo.platformplayer.constructs.Event3
import com.futo.platformplayer.views.adapters.VideoListEditorViewHolder
import com.futo.platformplayer.views.adapters.ItemMoveCallback
import com.futo.platformplayer.views.adapters.VideoListEditorAdapter
import java.util.*

class VideoListEditorView : FrameLayout {
    private val _videos : ArrayList<IPlatformVideo> = ArrayList();

    private var _adapterVideos: VideoListEditorAdapter? = null;
    private val _recycler: RecyclerView;

    val onVideoOrderChanged = Event1<List<IPlatformVideo>>()
    val onVideoRemoved = Event1<IPlatformVideo>();
    val onVideoOptions = Event1<IPlatformVideo>();
    val onVideoClicked = Event1<IPlatformVideo>();
    //fork: queue-select - the queue panel's checkboxes and per-row first / next / last
    val onSelectionChanged = Event1<Int>();
    val onVideoQueueFirst = Event1<IPlatformVideo>();
    val onVideoQueueNext = Event1<IPlatformVideo>();
    val onVideoQueueLast = Event1<IPlatformVideo>();
    /** The selected videos, in list order. */
    val selectedVideos: List<IPlatformVideo> get() {
        val urls = _adapterVideos?.selectedUrls ?: return listOf();
        return synchronized(_videos) { _videos.filter { it.url in urls } };
    }
    fun setSelectable(selectable: Boolean) { _adapterVideos?.setSelectable(selectable); }
    fun selectAll(all: Boolean) { _adapterVideos?.selectAll(all); }
    //fork: queue-select-2
    val onVideoQueueUp = Event1<IPlatformVideo>();
    val onVideoQueueDown = Event1<IPlatformVideo>();
    /**
     * A selected row was dragged while more were selected and dropped: (the selection in list order before the drag,
     * the list as left after the drag, the dragged video). The rows moved only on screen; the owner moves the block.
     */
    val onGroupDropped = Event3<List<IPlatformVideo>, List<IPlatformVideo>, IPlatformVideo>();
    private var _groupDrag: Pair<IPlatformVideo, List<IPlatformVideo>>? = null;
    /** A group drag is under way: the list on screen differs from the queue on purpose until the drop. */
    val isGroupDragging: Boolean get() = _groupDrag != null;
    //fork: queue-select end
    val isEmpty get() = _videos.isEmpty();
    /** The videos as currently shown, in order. */
    val videos: List<IPlatformVideo> get() = synchronized(_videos) { _videos.toList() };
    val itemMoveCallback: ItemMoveCallback

    constructor(context: Context, attrs: AttributeSet? = null) : super(context, attrs) {
        val recyclerPlaylist = RecyclerView(context, attrs);
        recyclerPlaylist.isSaveEnabled = false;
        _recycler = recyclerPlaylist;

        recyclerPlaylist.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
        addView(recyclerPlaylist);

        itemMoveCallback = ItemMoveCallback();
        val touchHelper = ItemTouchHelper(itemMoveCallback);
        val adapterVideos = VideoListEditorAdapter(touchHelper);
        recyclerPlaylist.adapter = adapterVideos;
        recyclerPlaylist.layoutManager = LinearLayoutManager(context);
        touchHelper.attachToRecyclerView(recyclerPlaylist);

        itemMoveCallback.onRowMoved.subscribe { fromPosition, toPosition ->
            synchronized(_videos) {
                if (fromPosition < toPosition) {
                    for (i in fromPosition until toPosition)
                        Collections.swap(_videos, i, i + 1)
                }
                else {
                    for (i in fromPosition downTo toPosition + 1)
                        Collections.swap(_videos, i, i - 1)
                }
                adapterVideos.notifyItemMoved(fromPosition, toPosition);
                //fork: queue-select-2 - a group drag changes the queue once, at the drop
                if (_groupDrag == null)
                    onVideoOrderChanged.emit(_videos.toList());
            }
        };

        //fork: queue-select-2 - dragging a selected row (with more selected) drags the whole selection
        itemMoveCallback.onRowSelected.subscribe { holder ->
            val v = (holder as? VideoListEditorViewHolder)?.video ?: return@subscribe;
            val urls = adapterVideos.selectedUrls;
            if (!adapterVideos.selectable || urls.size < 2 || v.url !in urls)
                return@subscribe;
            _groupDrag = Pair(v, selectedVideos);
            adapterVideos.setGroupDrag(v.url);
        };
        itemMoveCallback.onRowClear.subscribe { _ ->
            val drag = _groupDrag;
            _groupDrag = null;
            adapterVideos.setGroupDrag(null);
            //The buttons at the ends depend on the row's place
            adapterVideos.refreshState();
            if (drag != null)
                onGroupDropped.emit(drag.second, videos, drag.first);
        };
        //fork: queue-select-2 end

        adapterVideos.onOptions.subscribe { v ->
            onVideoOptions?.emit(v);
        }
        adapterVideos.onRemove.subscribe { v ->
            val executeDelete = {
                synchronized(_videos) {
                    val index = _videos.indexOf(v);
                    if(index >= 0) {
                        _videos.removeAt(index);
                        adapterVideos.notifyVideoRemoved(index);
                        onVideoRemoved.emit(v);
                    }
                }
            }

            if (Settings.instance.other.playlistDeleteConfirmation) {
                UIDialogs.showConfirmationDialog(context, "Please confirm to delete", action = {
                    executeDelete()
                }, cancelAction = {

                }, dismissAction = {}, doNotAskAgainAction = {
                    Settings.instance.other.playlistDeleteConfirmation = false
                    Settings.instance.save()
                })
            } else {
                executeDelete()
            }

        };
        adapterVideos.onClick.subscribe(onVideoClicked::emit);
        adapterVideos.onSelectionChanged.subscribe(onSelectionChanged::emit);
        adapterVideos.onQueueFirst.subscribe(onVideoQueueFirst::emit);
        adapterVideos.onQueueNext.subscribe(onVideoQueueNext::emit);
        adapterVideos.onQueueLast.subscribe(onVideoQueueLast::emit);
        adapterVideos.onQueueUp.subscribe(onVideoQueueUp::emit);
        adapterVideos.onQueueDown.subscribe(onVideoQueueDown::emit);

        _adapterVideos = adapterVideos;
    }

    fun setVideos(videos: List<IPlatformVideo>?, canEdit: Boolean) {
        synchronized(_videos) {
            _videos.clear();
            _videos.addAll(videos ?: listOf());
            itemMoveCallback.canEdit = canEdit
            _adapterVideos?.setVideos(_videos, canEdit);
        }
    }

    /** Lets the last item scroll clear of controls floating over the bottom of the list. */
    //fork: queue-select
    /** Scrolls so the row of [url] is at the top, with one row above it for context (moved videos stay in sight). */
    fun scrollToVideo(url: String) {
        val index = synchronized(_videos) { _videos.indexOfFirst { it.url == url } };
        if (index < 0)
            return;
        (_recycler.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset((index - 1).coerceAtLeast(0), 0);
    }

    fun setBottomInset(px: Int) {
        _recycler.setPadding(_recycler.paddingLeft, _recycler.paddingTop, _recycler.paddingRight, px);
        _recycler.clipToPadding = false;
    }

    fun setPlayingVideo(video: IPlatformVideo?) {
        _adapterVideos?.setPlayingUrl(video?.url);
    }

    fun addVideos(videos: List<IPlatformVideo>) {
        synchronized(_videos) {
            val index = _videos.size;
            _videos.addAll(videos);
            _adapterVideos?.notifyItemRangeInserted(index, videos.size);
        }
    }
}