package lab.fixed

data class Stats(val totalLines: Long, val filesByExtension: Map<String, Int>)

class Indexer {
    private val lock = Any()
    private var totalLines = 0L
    private val filesByExtension = mutableMapOf<String, Int>()

    fun record(path: String, lines: Int) {
        val extension = path.substringAfterLast('.')
        synchronized(lock) {
            totalLines += lines
            filesByExtension[extension] = filesByExtension.getOrDefault(extension, 0) + 1
        }
    }

    fun snapshot(): Stats = synchronized(lock) {
        Stats(totalLines, filesByExtension.toMap())
    }
}
