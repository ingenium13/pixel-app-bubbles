package com.quickbubble.data

import org.junit.Assert.assertEquals
import org.junit.Test

class RootRecentsParserTest {

    private val sampleDumpsys = """
        ACTIVITY MANAGER RECENT TASKS (dumpsys activity recents)
        mRecentsUid=10200 mRecentsComponent=ComponentInfo{com.google.android.apps.nexuslauncher/.NexusLauncherActivity}
          Recent tasks:
          * Recent #0: Task{1a2b3c #512 type=standard A=10245:com.spotify.music U=0 visible=true}
            userId=0 effectiveUid=u0a245
            realActivity=com.spotify.music/.MainActivity
            baseIntent=Intent { act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] flg=0x10200000 cmp=com.spotify.music/.MainActivity }
            inRecents=true
          * Recent #1: Task{4d5e6f #509 type=home A=10200:com.google.android.apps.nexuslauncher U=0}
            userId=0
            realActivity=com.google.android.apps.nexuslauncher/.NexusLauncherActivity
            baseIntent=Intent { act=android.intent.action.MAIN cat=[android.intent.category.HOME] flg=0x10000100 cmp=com.google.android.apps.nexuslauncher/.NexusLauncherActivity }
            inRecents=true
          * Recent #2: Task{7a8b9c #505 type=standard A=10212:com.android.chrome U=0}
            userId=0
            realActivity=com.android.chrome/com.google.android.apps.chrome.Main
            baseIntent=Intent { act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] flg=0x10200000 cmp=com.android.chrome/com.google.android.apps.chrome.Main }
            inRecents=true
          * Recent #3: Task{111222 #504 type=standard A=10299:com.quickbubble U=0}
            userId=0
            realActivity=com.quickbubble/.ui.PickerActivity
            baseIntent=Intent { act=android.intent.action.MAIN flg=0x10800000 cmp=com.quickbubble/.ui.PickerActivity }
            inRecents=true
          * Recent #4: Task{333444 #501 type=standard A=10250:com.example.hidden U=0}
            userId=0
            realActivity=com.example.hidden/.Trampoline
            baseIntent=Intent { act=android.intent.action.VIEW flg=0x10800000 cmp=com.example.hidden/.Trampoline }
            inRecents=true
          * Recent #5: Task{555666 #499 type=standard A=1010212:com.slack U=10}
            userId=10
            realActivity=com.slack/.ui.HomeActivity
            baseIntent=Intent { act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] flg=0x10200000 cmp=com.slack/.ui.HomeActivity }
            inRecents=true
          * Recent #6: Task{777888 #495 type=standard A=10245:com.spotify.music U=0}
            userId=0
            realActivity=com.spotify.music/.OtherActivity
            baseIntent=Intent { flg=0x10000000 cmp=com.spotify.music/.OtherActivity }
            inRecents=true
          * Recent #7: Task{999000 #490 type=standard A=10260:com.google.android.gm U=0}
            userId=0
            realActivity=com.google.android.gm/.ConversationListActivityGmail
            baseIntent=Intent { flg=0x10200000 cmp=com.google.android.gm/.ConversationListActivityGmail }
            inRecents=false
          Visible recent tasks (most recent first):
          * RecentTaskInfo #0: id=512
    """.trimIndent()

    @Test
    fun parsesExactOrderAndFiltersSystemAndExcludedTasks() {
        val items = RootRecentsParser.parse(
            dumpsysOutput = sampleDumpsys,
            homePackages = setOf("com.google.android.apps.nexuslauncher")
        )

        assertEquals(3, items.size)

        assertEquals("com.spotify.music", items[0].packageName)
        assertEquals(512, items[0].taskId)
        assertEquals(0, items[0].userId)
        assertEquals("com.spotify.music/.MainActivity", items[0].componentName)

        assertEquals("com.android.chrome", items[1].packageName)
        assertEquals(505, items[1].taskId)
        assertEquals(0, items[1].userId)

        assertEquals("com.slack", items[2].packageName)
        assertEquals(499, items[2].taskId)
        assertEquals(10, items[2].userId)
    }

    @Test
    fun respectsSkipCurrentAndMaxItems() {
        val items = RootRecentsParser.parse(
            dumpsysOutput = sampleDumpsys,
            homePackages = setOf("com.google.android.apps.nexuslauncher"),
            maxItems = 1,
            skipCurrent = true
        )

        assertEquals(1, items.size)
        assertEquals("com.android.chrome", items[0].packageName)
    }
}
