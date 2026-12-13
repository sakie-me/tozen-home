package app.sakixi

/**
 * The visible part of an entry list. An entry whose app is not installed is hidden but kept
 * (in entrees.txt too) and comes back in place if the app returns.
 * Index-based reads and writes act on the backing list, at the right spot, without touching hidden entries.
 * A folder is visible if it holds at least one visible entry.
 */
class VisibleEntries(val backing: MutableList<Entry>, private val isVisible: (Entry) -> Boolean) : AbstractMutableList<Entry>() {
    private fun visibleIndices(): List<Int> = backing.indices.filter { isVisible(backing[it]) }
    override val size get() = backing.count(isVisible)
    override fun get(index: Int): Entry = backing[visibleIndices()[index]]
    override fun set(index: Int, element: Entry): Entry = backing.set(visibleIndices()[index], element)
    override fun removeAt(index: Int): Entry = backing.removeAt(visibleIndices()[index])
    override fun add(index: Int, element: Entry) {
        val v = visibleIndices()
        // Before the visible entry at that position; at the end: right after the last visible one.
        val i = if (index < v.size) v[index] else if (v.isEmpty()) backing.size else v.last() + 1
        backing.add(i, element)
    }
}
