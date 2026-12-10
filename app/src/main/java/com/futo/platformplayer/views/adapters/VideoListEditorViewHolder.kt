package com.futo.platformplayer.views.adapters

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView.ViewHolder
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy
import com.futo.platformplayer.R
import com.futo.platformplayer.api.media.models.video.IPlatformVideo
import com.futo.platformplayer.constructs.Event1
import com.futo.platformplayer.constructs.Event2
import com.futo.platformplayer.dp
import com.futo.platformplayer.images.GlideHelper.Companion.crossfade
import com.futo.platformplayer.states.StateDownloads
import com.futo.platformplayer.states.StateHistory
import com.futo.platformplayer.toHumanNowDiffString
import com.futo.platformplayer.toHumanNumber
import com.futo.platformplayer.toHumanTime
import com.futo.platformplayer.views.others.Checkbox
import com.futo.platformplayer.views.others.ProgressBar
import com.futo.platformplayer.views.platform.PlatformIndicator
import com.futo.platformplayer.withMaxSizePx

class VideoListEditorViewHolder : ViewHolder {
    private val _root: ConstraintLayout;
    private val _imageThumbnail: ImageView;
    private val _textName: TextView;
    private val _textAuthor: TextView;
    private val _textMetadata: TextView;
    private val _textVideoDuration: TextView;
    private val _containerDuration: LinearLayout;
    private val _containerLive: LinearLayout;
    private val _imageRemove: ImageButton;
    private val _imageOptions: ImageButton;
    private val _imageDragDrop: ImageButton;
    private val _platformIndicator: PlatformIndicator;
    private val _layoutDownloaded: FrameLayout;
    private val _timeBar: ProgressBar
    private val _textNowPlaying: TextView
    //fork: queue-select - checkbox and first / next / last buttons (queue panel only)
    private val _checkboxSelect: Checkbox
    private val _layoutQueueActions: View
    private val _buttonQueueFirst: View
    private val _buttonQueueNext: View
    private val _buttonQueueLast: View
    //fork: queue-select-2
    private val _buttonQueueUp: View
    private val _buttonQueueDown: View
    private val _textGroupCount: TextView
    private var _selectable = false

    var video: IPlatformVideo? = null
        private set;

    val onClick = Event1<IPlatformVideo>();
    val onRemove = Event1<IPlatformVideo>();
    val onOptions = Event1<IPlatformVideo>();
    //fork: queue-select
    val onSelectChanged = Event2<IPlatformVideo, Boolean>();
    val onQueueFirst = Event1<IPlatformVideo>();
    val onQueueNext = Event1<IPlatformVideo>();
    val onQueueLast = Event1<IPlatformVideo>();
    val onQueueUp = Event1<IPlatformVideo>();
    val onQueueDown = Event1<IPlatformVideo>();

    @SuppressLint("ClickableViewAccessibility")
    constructor(view: View, touchHelper: ItemTouchHelper? = null) : super(view) {
        _root = view.findViewById(R.id.root);
        _textNowPlaying = view.findViewById(R.id.text_now_playing);
        _imageThumbnail = view.findViewById(R.id.image_video_thumbnail);
        _textName = view.findViewById(R.id.text_video_name);
        _textAuthor = view.findViewById(R.id.text_author);
        _textMetadata = view.findViewById(R.id.text_video_metadata);
        _textVideoDuration = view.findViewById(R.id.thumbnail_duration);
        _containerDuration = view.findViewById(R.id.thumbnail_duration_container);
        _containerLive = view.findViewById(R.id.thumbnail_live_container);
        _imageRemove = view.findViewById(R.id.image_trash);
        _imageOptions = view.findViewById(R.id.image_settings);
        _imageDragDrop = view.findViewById<ImageButton>(R.id.image_drag_drop);
        _platformIndicator = view.findViewById(R.id.thumbnail_platform);
        _timeBar = view.findViewById(R.id.time_bar);
        _layoutDownloaded = view.findViewById(R.id.layout_downloaded);
        _checkboxSelect = view.findViewById(R.id.checkbox_select);
        _layoutQueueActions = view.findViewById(R.id.layout_queue_actions);
        _buttonQueueFirst = view.findViewById(R.id.button_queue_first);
        _buttonQueueNext = view.findViewById(R.id.button_queue_next);
        _buttonQueueLast = view.findViewById(R.id.button_queue_last);
        _buttonQueueUp = view.findViewById(R.id.button_queue_up);
        _buttonQueueDown = view.findViewById(R.id.button_queue_down);
        _textGroupCount = view.findViewById(R.id.text_group_count);

        _checkboxSelect.onValueChanged.subscribe { checked -> video?.let { onSelectChanged.emit(it, checked) } };
        _buttonQueueFirst.setOnClickListener { video?.let { onQueueFirst.emit(it) } };
        _buttonQueueNext.setOnClickListener { video?.let { onQueueNext.emit(it) } };
        _buttonQueueLast.setOnClickListener { video?.let { onQueueLast.emit(it) } };
        _buttonQueueUp.setOnClickListener { video?.let { onQueueUp.emit(it) } };
        _buttonQueueDown.setOnClickListener { video?.let { onQueueDown.emit(it) } };

        _imageDragDrop.setOnTouchListener { _, event ->
            if (touchHelper != null && event.action == MotionEvent.ACTION_DOWN) {
                touchHelper.startDrag(this);
            }
            false
        };

        _root.setOnClickListener {
            val v = video ?: return@setOnClickListener;
            onClick.emit(v);
        };

        _imageRemove?.setOnClickListener {
            val v = video ?: return@setOnClickListener;
            onRemove.emit(v);
        };
        _imageOptions?.setOnClickListener {
            val v = video ?: return@setOnClickListener;
            onOptions.emit(v);
        }
    }

    fun bind(v: IPlatformVideo, canEdit: Boolean, isPlaying: Boolean = false, selectable: Boolean = false, selected: Boolean = false) {
        _textNowPlaying.visibility = if (isPlaying) View.VISIBLE else View.GONE;
        //fork: queue-select - the queue's rows are a little lower, to make room for the buttons under them
        if (_selectable != selectable) {
            _selectable = selectable;
            _checkboxSelect.visibility = if (selectable) View.VISIBLE else View.GONE;
            _layoutQueueActions.visibility = if (selectable) View.VISIBLE else View.GONE;
            val thumbnailLayout = itemView.findViewById<View>(R.id.layout_video_thumbnail);
            thumbnailLayout.layoutParams = thumbnailLayout.layoutParams.apply { height = (if (selectable) 80 else 100).dp(itemView.resources) };
        }
        if (selectable) {
            bindSelected(selected);
            //The playing video is already "next": Play next does nothing for it
            setEnabled(_buttonQueueNext, !isPlaying);
        }
        Glide.with(_imageThumbnail)
            .load(v.thumbnails.getHQThumbnail())
            .withMaxSizePx()
            .placeholder(R.drawable.placeholder_video_thumbnail)
            .crossfade()
            .into(_imageThumbnail);
        _textName.text = v.name;
        _textAuthor.text = v.author.name;

        if(v.duration > 0) {
            _textVideoDuration.text = v.duration.toHumanTime(false);
            _textVideoDuration.visibility = View.VISIBLE;
        }
        else
            _textVideoDuration.visibility = View.GONE;

        val historyPosition = StateHistory.instance.getHistoryPosition(v.url)
        _timeBar.progress = historyPosition.toFloat() / v.duration.toFloat();

        if(v.isLive) {
            _containerDuration.visibility = View.GONE;
            _containerLive.visibility = View.VISIBLE;
        }
        else {
            _containerLive.visibility = View.GONE;
            _containerDuration.visibility = View.VISIBLE;
        }

        if (canEdit) {
            _imageRemove.visibility = View.VISIBLE;
            _imageDragDrop.visibility = View.VISIBLE;
        } else {
            _imageRemove.visibility = View.GONE;
            _imageDragDrop.visibility = View.GONE;
        }

        var metadata = "";
        if (v.viewCount > 0)
            metadata += "${v.viewCount.toHumanNumber()} ${itemView.context.getString(R.string.views)} • ";
        metadata += v.datetime?.toHumanNowDiffString() ?: "";

        _platformIndicator.setPlatformFromClientID(v.id.pluginId);

        _textMetadata.text = metadata;

        _layoutDownloaded.visibility = if (StateDownloads.instance.isDownloaded(v.id)) View.VISIBLE else View.GONE;
        video = v;
    }

    //fork: queue-select - only the checkbox, so a selection change doesn't reload the thumbnail
    fun bindSelected(selected: Boolean) {
        if (_checkboxSelect.value != selected)
            _checkboxSelect.value = selected;
    }

    //fork: queue-select-2
    /**
     * What depends on the row's place and the selection, without reloading the thumbnail: the checkbox, the buttons
     * that can't move the row any further at the ends, and a group drag's marks ([groupCount] > 0 on the dragged row:
     * "N videos"; [movingWithDrag] on the other selected rows, dimmed while they move along with it).
     */
    fun bindState(selected: Boolean, isFirst: Boolean, isLast: Boolean, groupCount: Int = 0, movingWithDrag: Boolean = false) {
        bindSelected(selected);
        if (!_selectable)
            return;
        setEnabled(_buttonQueueFirst, !isFirst);
        setEnabled(_buttonQueueUp, !isFirst);
        setEnabled(_buttonQueueDown, !isLast);
        setEnabled(_buttonQueueLast, !isLast);
        if (groupCount > 0) {
            _textGroupCount.text = itemView.context.getString(R.string.queue_group_count, groupCount);
            _textGroupCount.visibility = View.VISIBLE;
        } else
            _textGroupCount.visibility = View.GONE;
        itemView.alpha = if (movingWithDrag) 0.3f else 1.0f;
        //The dragged row floats over the others: opaque, so their text doesn't show through
        if (groupCount > 0)
            itemView.setBackgroundColor(0xFF1C1C1C.toInt());
        else
            itemView.background = null;
    }

    private fun setEnabled(button: View, enabled: Boolean) {
        button.isEnabled = enabled;
        button.alpha = if (enabled) 1.0f else 0.35f;
    }
}