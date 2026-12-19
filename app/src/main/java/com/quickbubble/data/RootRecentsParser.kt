package com.quickbubble.data

import com.quickbubble.common.BubbleProtocol
import com.quickbubble.common.RecentAppItem

/**
 * Pure parser for `dumpsys activity recents` output (Android 13–18).
 * Preserves the exact `Recent #0, #1, ...` multitasking order.
 */
object RootRecentsParser {

    private const val FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS = 0x00800000

    private val RECENT_HEADER_REGEX = Regex("""^\s*\*\s+Recent\s+#(\d+):\s+Task\{(.+)\}""")
    private val TASK_ID_REGEX = Regex("""#(\d+)""")
    private val TYPE_REGEX = Regex("""\btype=(\w+)""")
    private val USER_ID_REGEX = Regex("""\buserId=(\d+)""")
    private val HEADER_USER_REGEX = Regex("""\bU=(\d+)""")
    private val REAL_ACTIVITY_REGEX = Regex("""\brealActivity=([A-Za-z0-9._$]+/[A-Za-z0-9._$]+)""")
    private val ORIG_ACTIVITY_REGEX = Regex("""\borigActivity=([A-Za-z0-9._$]+/[A-Za-z0-9._$]+)""")
    private val BASE_INTENT_CMP_REGEX = Regex("""baseIntent=Intent\s*\{[^}]*\bcmp=([A-Za-z0-9._$]+/[A-Za-z0-9._$]+)""")
    private val BASE_INTENT_PKG_REGEX = Regex("""baseIntent=Intent\s*\{[^}]*\bpkg=([A-Za-z0-9._$]+)""")
    private val BASE_INTENT_FLG_REGEX = Regex("""baseIntent=Intent\s*\{[^}]*\bflg=0x([0-9a-fA-F]+)""")
    private val AFFINITY_PKG_REGEX = Regex("""\bA=(?:\d+:)?([a-zA-Z][a-zA-Z0-9_]*(?:\.[a-zA-Z0-9_]+)+)""")

    fun parse(
        dumpsysOutput: String,
        homePackages: Set<String> = emptySet(),
        maxItems: Int = 20,
        skipCurrent: Boolean = false
    ): List<RecentAppItem> {
        if (dumpsysOutput.isBlank()) return emptyList()

        val blocks = splitIntoRecentBlocks(dumpsysOutput)
        val seen = LinkedHashSet<String>()
        val results = mutableListOf<RecentAppItem>()

        for (block in blocks) {
            val header = block.firstOrNull() ?: continue
            val headerMatch = RECENT_HEADER_REGEX.find(header) ?: continue
            val taskDescriptor = headerMatch.groupValues[2]

            // Skip home / launcher tasks immediately
            val taskType = TYPE_REGEX.find(taskDescriptor)?.groupValues?.get(1)
            if (taskType == "home" || taskType == "recents") continue

            val blockText = block.joinToString("\n")

            if (blockText.contains("inRecents=false")) continue

            val flagsHex = BASE_INTENT_FLG_REGEX.find(blockText)?.groupValues?.get(1)
            if (flagsHex != null) {
                val flags = flagsHex.toLongOrNull(16) ?: 0L
                if ((flags and FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS.toLong()) != 0L) continue
            }

            val component = REAL_ACTIVITY_REGEX.find(blockText)?.groupValues?.get(1)
                ?: BASE_INTENT_CMP_REGEX.find(blockText)?.groupValues?.get(1)
                ?: ORIG_ACTIVITY_REGEX.find(blockText)?.groupValues?.get(1)

            val packageName = component?.substringBefore('/')
                ?: BASE_INTENT_PKG_REGEX.find(blockText)?.groupValues?.get(1)
                ?: AFFINITY_PKG_REGEX.find(taskDescriptor)?.groupValues?.get(1)
                ?: continue

            if (packageName == BubbleProtocol.MODULE_PACKAGE ||
                packageName == BubbleProtocol.SYSTEMUI_PACKAGE ||
                packageName in homePackages
            ) {
                continue
            }

            val taskId = TASK_ID_REGEX.find(taskDescriptor)?.groupValues?.get(1)?.toIntOrNull() ?: -1
            val userId = USER_ID_REGEX.find(blockText)?.groupValues?.get(1)?.toIntOrNull()
                ?: HEADER_USER_REGEX.find(taskDescriptor)?.groupValues?.get(1)?.toIntOrNull()
                ?: 0

            val dedupeKey = "$packageName#$userId"
            if (!seen.add(dedupeKey)) continue

            results.add(
                RecentAppItem(
                    packageName = packageName,
                    componentName = component,
                    label = packageName,
                    taskId = taskId,
                    userId = userId
                )
            )
            if (results.size >= maxItems + if (skipCurrent) 1 else 0) break
        }

        return if (skipCurrent && results.isNotEmpty()) {
            results.drop(1).take(maxItems)
        } else {
            results.take(maxItems)
        }
    }

    private fun splitIntoRecentBlocks(output: String): List<List<String>> {
        val blocks = mutableListOf<MutableList<String>>()
        var current: MutableList<String>? = null
        var inVisibleSection = false

        for (line in output.lineSequence()) {
            if (line.trimStart().startsWith("Visible recent tasks")) {
                inVisibleSection = true
                current = null
                continue
            }
            if (inVisibleSection) continue

            if (RECENT_HEADER_REGEX.containsMatchIn(line)) {
                current = mutableListOf(line)
                blocks.add(current)
            } else if (current != null) {
                // Stop block if a new top-level section begins
                if (line.isNotEmpty() && !line[0].isWhitespace()) {
                    current = null
                } else {
                    current.add(line)
                }
            }
        }
        return blocks
    }
}
