package com.futo.platformplayer.views.overlays

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.view.View
import com.futo.platformplayer.Settings
import com.futo.platformplayer.UIDialogs
import com.futo.platformplayer.queue.BlockTarget
import com.futo.platformplayer.states.StatePlayer
import com.futo.platformplayer.R
import com.futo.platformplayer.UISlideOverlays
import com.futo.platformplayer.dp
import com.futo.platformplayer.api.media.models.video.IPlatformVideo
import com.futo.platformplayer.constructs.Event0
import com.futo.platformplayer.constructs.Event1
import com.futo.platformplayer.views.lists.VideoListEditorView
import com.futo.platformplayer.views.overlays.slideup.SlideUpMenuItem
import com.futo.platformplayer.views.overlays.slideup.SlideUpMenuOverlay
import com.futo.platformplayer.views.overlays.slideup.SlideUpMenuTextInput

class QueueEditorOverlay : LinearLayout {

    private val _topbar : OverlayTopbar;
    private val _editor : VideoListEditorView;
    private val _btnSettings: ImageView;

    private val _overlayContainer: FrameLayout;
    //fork: queue-select
    private val _layoutSelection: View;
    private val _textSelected: TextView;


    val onOptions = Event1<IPlatformVideo>();
    val onClose = Event0();

    constructor(context: Context, attrs: AttributeSet? = null) : super(context, attrs) {
        inflate(context, R.layout.overlay_queue, this)
        _topbar = findViewById(R.id.topbar);
        _editor = findViewById(R.id.editor);
        _btnSettings = findViewById(R.id.button_settings);
        _overlayContainer = findViewById(R.id.overlay_container_queue);
        _layoutSelection = findViewById(R.id.layout_queue_selection);
        _textSelected = findViewById(R.id.text_queue_selected);


        _topbar.onClose.subscribe(this, onClose::emit);
        _editor.onVideoOrderChanged.subscribe { StatePlayer.instance.setQueueWithExisting(it) }
        _editor.onVideoOptions.subscribe { v ->
            onOptions?.emit(v);
        }
        _editor.onVideoRemoved.subscribe { v ->
            StatePlayer.instance.removeFromQueue(v);
            _topbar.setInfo(context.getString(R.string.queue), "${StatePlayer.instance.queueSize} " + context.getString(R.string.videos));
        }
        _editor.onVideoClicked.subscribe { v -> StatePlayer.instance.setQueuePosition(v) }

        //fork: queue-select - each row's first / next / last do exactly what the video's menu does (UISlideOverlays)
        _editor.setSelectable(true);
        _editor.onVideoQueueFirst.subscribe { v -> StatePlayer.instance.moveToFirstInQueue(v) }
        _editor.onVideoQueueNext.subscribe { v -> StatePlayer.instance.addNextToQueue(v) }
        _editor.onVideoQueueLast.subscribe { v -> StatePlayer.instance.moveToLastInQueue(v) }
        //fork: queue-select-2 - one place up / down: a block of one (the same single "move" as any block step)
        _editor.onVideoQueueUp.subscribe { v -> StatePlayer.instance.moveBlockInQueue(listOf(v), BlockTarget.UP) }
        _editor.onVideoQueueDown.subscribe { v -> StatePlayer.instance.moveBlockInQueue(listOf(v), BlockTarget.DOWN) }
        //A dragged selected row takes the selection along: the block goes where it was dropped
        _editor.onGroupDropped.subscribe { selection, dragged, draggedVideo ->
            StatePlayer.instance.dropBlockInQueue(selection, dragged, draggedVideo);
            //The rows only moved on screen during the drag; show the queue as it is now
            updateQueue();
        }
        //The selected videos as a block, in their queue order
        _editor.onSelectionChanged.subscribe { count -> updateSelection(count) }
        findViewById<View>(R.id.button_selected_first).setOnClickListener { moveSelected(BlockTarget.FIRST) }
        findViewById<View>(R.id.button_selected_next).setOnClickListener { moveSelected(BlockTarget.NEXT) }
        findViewById<View>(R.id.button_selected_last).setOnClickListener { moveSelected(BlockTarget.LAST) }
        findViewById<View>(R.id.button_selected_up).setOnClickListener { moveSelected(BlockTarget.UP) }
        findViewById<View>(R.id.button_selected_down).setOnClickListener { moveSelected(BlockTarget.DOWN) }
        findViewById<View>(R.id.button_selected_remove).setOnClickListener { removeSelected() }
        findViewById<View>(R.id.button_select_all).setOnClickListener { _editor.selectAll(true) }
        findViewById<View>(R.id.button_clear_selection).setOnClickListener { _editor.selectAll(false) }
        //fork: queue-select end

        _btnSettings.setOnClickListener {
            handleSettings();
        }

        _topbar.setInfo(context.getString(R.string.queue), "");
        //The floating settings button would otherwise cover the last video's own buttons
        _editor.setBottomInset(60.dp(resources));
    }

    /** Brings the panel in line with the queue; cheap enough to call on every queue or video change. */
    fun updateQueue() {
        val queue = StatePlayer.instance.getQueue();
        //Only rebuild the list when it differs, so a drag in progress isn't interrupted by the change it caused itself.
        //Compared by identity, not url: a link opened from outside is queued as a placeholder and later swapped for
        //the loaded video under the same url, which has to show up here too.
        //fork: queue-select-2 - a group drag shows its own order until the drop (which updates the queue, then this)
        if (_editor.isGroupDragging)
            return;
        val shown = _editor.videos;
        if (shown.size != queue.size || shown.indices.any { shown[it] !== queue[it] })
            _editor.setVideos(queue, true);
        _editor.setPlayingVideo(StatePlayer.instance.currentVideo);
        _topbar.setInfo(context.getString(R.string.queue), "${queue.size} " + context.getString(R.string.videos));
    }

    //fork: queue-select
    private fun updateSelection(count: Int) {
        _layoutSelection.visibility = if (count > 0) View.VISIBLE else View.GONE;
        _textSelected.text = context.getString(R.string.queue_selected_count, count);
    }

    /** The selection stays selected after a move, so it can be moved on (Clear ends it). */
    private fun moveSelected(target: BlockTarget) {
        val selected = _editor.selectedVideos;
        if (selected.isEmpty())
            return;
        if (StatePlayer.instance.moveBlockInQueue(selected, target).isEmpty())
            return;
        //Show where the block went (the list keeps its scroll position otherwise)
        updateQueue();
        _editor.selectedVideos.firstOrNull()?.let { _editor.scrollToVideo(it.url) };
    }

    /** Removes the selected videos, asking first like the trash button does (same setting). */
    private fun removeSelected() {
        val selected = _editor.selectedVideos;
        if (selected.isEmpty())
            return;
        val remove = {
            StatePlayer.instance.removeBlockFromQueue(selected);
            updateQueue();
        };
        if (Settings.instance.other.playlistDeleteConfirmation) {
            UIDialogs.showConfirmationDialog(context, context.getString(R.string.queue_remove_selected_confirm, selected.size), action = {
                remove()
            }, cancelAction = {}, dismissAction = {}, doNotAskAgainAction = {
                Settings.instance.other.playlistDeleteConfirmation = false
                Settings.instance.save()
            })
        } else {
            remove()
        }
    }
    //fork: queue-select end

    fun cleanup() {
        _topbar.onClose.remove(this);
    }

    fun handleSettings() {
        UISlideOverlays.showQueueOptionsOverlay(context, _overlayContainer);
    }
}