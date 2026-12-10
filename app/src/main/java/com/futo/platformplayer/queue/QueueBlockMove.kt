package com.futo.platformplayer.queue

//fork: queue-select - moving several queued videos at once (checkboxes in the queue panel)

/**
 * Where a block of selected queue items goes: the same places as the single-item first / next / last, and one step
 * up or down (fork: queue-select-2).
 */
enum class BlockTarget { FIRST, NEXT, LAST, UP, DOWN }

/**
 * One single-item move of a block move: the item [key] to [index] of the list with that item taken out. The same
 * meaning as PlayQueue.moveTo and the subfeed "move" command (ListEdit.move), so a block move is a sequence of the
 * moves the queue already knows, one per item, never a clear-and-set.
 */
data class BlockStep(val key: String, val index: Int)

object QueueBlockMove {
    /**
     * The single-item moves that bring the selected items of [keys] (the queue in play order) together at [target],
     * in the order they have in the queue. Items that are not selected keep their order.
     *
     *  - FIRST: the block starts the queue. The playing item moves with it when selected (it keeps playing).
     *  - LAST: the block ends the queue, likewise.
     *  - NEXT: the block goes directly after the playing item, as "Play next" does. The playing item itself never
     *    moves: when it is selected it stays where it is and the rest of the block follows it directly (selected
     *    items before it included, in their queue order).
     *  - UP: the block starts one position above where its topmost item is now; DOWN: it ends one position below where
     *    its bottom-most item is now. A selection with gaps closes up in the same step, around that topmost (bottom-most)
     *    item, so every press moves the block's leading edge by exactly one. At the start (end) of the queue a block
     *    with gaps only closes up; a whole block there doesn't move. One item: exactly one position up or down.
     *
     * [playing] is the playing item's key when it is listed; [nextSlot] is the index in [keys] where "next" goes
     * (after the playing item; for a playing item that was removed from the list, where it was; 0 with nothing playing).
     * Returns no steps when nothing has to move, unless [keepUnchanged]: then every item of the block gets its step (a
     * queue whose playing item was removed from the list needs them: there "before the item that followed it" is not the
     * same place as "at that index").
     */
    fun steps(keys: List<String>, selected: Set<String>, target: BlockTarget, playing: String?, nextSlot: Int, keepUnchanged: Boolean = false): List<BlockStep> {
        val block = keys.filter { it in selected && !(target == BlockTarget.NEXT && it == playing) }
        if (block.isEmpty())
            return listOf()
        val blockSet = block.toHashSet()
        val others = keys.filter { it !in blockSet }
        //How many of the items that stay put come before the block
        val before = when (target) {
            BlockTarget.FIRST -> 0
            BlockTarget.LAST -> others.size
            BlockTarget.NEXT -> keys.take(nextSlot.coerceIn(0, keys.size)).count { it !in blockSet }
            BlockTarget.UP -> (keys.indexOf(block.first()) - 1).coerceAtLeast(0)
            BlockTarget.DOWN -> (keys.indexOf(block.last()) + 2 - block.size).coerceAtMost(others.size)
        }
        return stepsAfter(keys, block, others.getOrNull(before - 1), keepUnchanged)
    }

    /**
     * Group drag and drop (fork: queue-select-2): [dragged] is the list as the user left it after dragging [draggedKey]
     * (the other selected items still where they were). The block (the selected items, in their queue order) goes after
     * the nearest item above the drop position that is not selected, or first when there is none: dropped between two
     * selected items, the block gathers there. A drag that ended where it started moves nothing.
     */
    fun dropSteps(keys: List<String>, selected: Set<String>, dragged: List<String>, draggedKey: String): List<BlockStep> {
        if (dragged == keys || draggedKey !in selected)
            return listOf()
        val block = keys.filter { it in selected }
        return stepsAfter(keys, block, dropPredecessor(dragged, selected, draggedKey), false)
    }

    /** The item the dropped block goes after: the nearest unselected one above [draggedKey] in [dragged], or null. */
    fun dropPredecessor(dragged: List<String>, selected: Set<String>, draggedKey: String): String? =
        dragged.take(dragged.indexOf(draggedKey).coerceAtLeast(0)).lastOrNull { it !in selected }

    /**
     * Each item of [block] goes directly after the one before it; the first after [predecessor] (null: at the start).
     * Items that stay put never change their order, so the block ends up whole, in queue order, in its place.
     */
    private fun stepsAfter(keys: List<String>, block: List<String>, predecessor: String?, keepUnchanged: Boolean): List<BlockStep> {
        val work = keys.toMutableList()
        val steps = mutableListOf<BlockStep>()
        var previous: String? = predecessor
        for (key in block) {
            val from = work.indexOf(key)
            work.removeAt(from)
            val to = if (previous == null) 0 else work.indexOf(previous) + 1
            work.add(to, key)
            if (to != from || keepUnchanged)
                steps.add(BlockStep(key, to))
            previous = key
        }
        return steps
    }

    /** [keys] after [steps], each applied as a single "move" (take the item out, put it at the index). */
    fun apply(keys: List<String>, steps: List<BlockStep>): List<String> {
        val list = keys.toMutableList()
        for (step in steps) {
            val from = list.indexOf(step.key)
            if (from < 0)
                continue
            list.removeAt(from)
            list.add(step.index.coerceIn(0, list.size), step.key)
        }
        return list
    }
}
