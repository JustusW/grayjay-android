package com.futo.platformplayer

import com.futo.platformplayer.api.media.PlatformID
import com.futo.platformplayer.api.media.models.PlatformAuthorLink
import com.futo.platformplayer.api.media.models.Thumbnail
import com.futo.platformplayer.api.media.models.Thumbnails
import com.futo.platformplayer.api.media.models.contents.ContentType
import com.futo.platformplayer.api.media.models.video.SerializedPlatformVideo
import com.futo.platformplayer.fragment.mainactivity.main.SubscriptionsFeedFragment
import com.futo.platformplayer.models.Subscription
import com.futo.platformplayer.states.StateApp
import com.futo.platformplayer.stores.CastingDeviceInfoStorage
import com.futo.platformplayer.stores.FragmentedStorage
import com.futo.platformplayer.stores.FragmentedStorageFile
import com.futo.platformplayer.stores.QueuePositionStorage
import com.futo.platformplayer.stores.QueueSnapshotStorage
import com.futo.platformplayer.stores.QueueStorage
import com.futo.platformplayer.stores.SearchHistoryStorage
import com.futo.platformplayer.stores.StringArrayStorage
import com.futo.platformplayer.stores.StringDateMapStorage
import com.futo.platformplayer.stores.StringHashSetStorage
import com.futo.platformplayer.stores.StringStorage
import com.futo.platformplayer.stores.StringStringMapStorage
import com.futo.platformplayer.stores.StorageWriter
import com.futo.platformplayer.stores.SubscriptionStorage
import com.futo.platformplayer.queue.QueuePosition
import com.futo.platformplayer.api.media.models.channels.SerializedChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * The queue (418046) was not the only thing saved through FragmentedStorageFile.save(): settings, enabled sources,
 * Watch Later's order, hidden videos/creators, sync data, search history, ... all are. That save launched into the
 * coroutine scope StateApp had when the file was first loaded; when that was the subfeed worker's (StateApp.
 * startBackground) or an activity's that has ended since, every later save in that process was dropped. ManagedStore.
 * saveAsync (subscriptions' settings, Watch Later's videos, playlists) launched into whatever scope StateApp has at the
 * call, which is just as finished when no activity has replaced it.
 *
 * Each test loads a store the way the app does while StateApp's scope is a worker's (or an activity's), ends that
 * scope, changes the store and saves it the app's way, then reads the file back from disk.
 */
class StoreScopeTests {
    private lateinit var dir: File
    private var oldScope: Any? = null

    private val scopeField = StateApp::class.java.getDeclaredField("_scope").apply { isAccessible = true }
    private fun setAppScope(scope: CoroutineScope?) = scopeField.set(StateApp.instance, scope)

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("storescope").toFile()
        FragmentedStorage.initialize(dir)
        synchronized(FragmentedStorage._cachedFiles) { FragmentedStorage._cachedFiles.clear() }
        oldScope = scopeField.get(StateApp.instance)
    }

    @After
    fun tearDown() {
        scopeField.set(StateApp.instance, oldScope)
        synchronized(FragmentedStorage._cachedFiles) { FragmentedStorage._cachedFiles.clear() }
        dir.deleteRecursively()
    }

    /** [load] runs the way the subfeed worker loads the app's state: inside StateApp.startBackground's withContext. */
    private fun <T> loadInWorker(load: () -> T): T = runBlocking {
        withContext(Dispatchers.IO) {
            setAppScope(this)
            load()
        }
        //the worker is done: its scope is finished, StateApp keeps it (dispose() leaves _scope as it is)
    }

    /** [load] runs while an activity's lifecycleScope is StateApp's; the activity is destroyed afterwards. */
    private fun <T> loadInActivity(load: () -> T): T {
        val activityScope = CoroutineScope(Job() + Dispatchers.IO)
        setAppScope(activityScope)
        val result = load()
        activityScope.coroutineContext[Job]!!.cancel()
        return result
    }

    /** Waits for the background write (no flush): what the app relies on when it is killed later. */
    private fun waitForDisk(file: File, expect: (String) -> Boolean): String {
        val until = System.currentTimeMillis() + 3000
        while (System.currentTimeMillis() < until) {
            if (file.exists()) {
                val text = file.readText()
                if (expect(text))
                    return text
            }
            Thread.sleep(20)
        }
        return if (file.exists()) file.readText() else "<no file>"
    }

    private fun named(name: String) = File(dir, "$name.json")
    private inline fun <reified T> typed() = File(dir, "${T::class.java.name}.json")

    private inline fun <reified T : FragmentedStorageFile> reload(name: String): T = FragmentedStorage.load(name)
    private inline fun <reified T : FragmentedStorageFile> reloadTyped(): T = FragmentedStorage.load()

    private fun video(n: Int) = SerializedPlatformVideo(
        ContentType.MEDIA,
        PlatformID("YouTube", "vid$n", "plugin-yt"),
        "Video $n",
        Thumbnails(arrayOf(Thumbnail("https://i.ytimg.com/vi/vid$n/hq.jpg", 1))),
        PlatformAuthorLink(PlatformID("YouTube", "ch$n"), "Channel $n", "https://www.youtube.com/channel/ch$n", null, 10),
        OffsetDateTime.of(2026, 11, 30, 12, n, 0, 0, ZoneOffset.UTC),
        "https://www.youtube.com/watch?v=vid$n",
        "https://youtu.be/vid$n",
        3600L + n,
        1000L * n
    )

    //region FragmentedStorageFile, loaded by the worker
    @Test
    fun stringStorage_savedAfterTheWorkerEnded() {
        //e.g. watchLaterReorderTime, sub_exchange_key, defaultCommentSection, subtitleLanguage, orderings
        val store = loadInWorker { FragmentedStorage.get<StringStorage>("watchLaterReorderTime") }
        store.setAndSave("1765000000")
        waitForDisk(named("watchLaterReorderTime")) { it.contains("1765000000") }
        assertEquals("1765000000", reload<StringStorage>("watchLaterReorderTime").value)
    }

    @Test
    fun stringArrayStorage_savedAfterTheWorkerEnded() {
        //e.g. watchListOrder (Watch Later's order), enabledClients, platformOrder, home_toggles, authorized_devices
        val store = loadInWorker { FragmentedStorage.get<StringArrayStorage>("watchListOrder") }
        store.set("b", "a", "c")
        store.save()
        waitForDisk(named("watchListOrder")) { it.contains("\"b\",\"a\",\"c\"") }
        assertEquals(listOf("b", "a", "c"), reload<StringArrayStorage>("watchListOrder").getAllValues())
    }

    @Test
    fun stringDateMapStorage_savedAfterTheWorkerEnded() {
        //e.g. subscriptions_removed, watchLaterAdds/Removals, playlist_removed, group_removed, remoteHistoryDates
        val store = loadInWorker { FragmentedStorage.get<StringDateMapStorage>("subscriptions_removed") }
        val t = OffsetDateTime.of(2026, 12, 6, 12, 0, 0, 0, ZoneOffset.UTC)
        store.setAndSave("https://www.youtube.com/channel/ch1", t)
        waitForDisk(named("subscriptions_removed")) { it.contains("ch1") }
        assertEquals(t, reload<StringDateMapStorage>("subscriptions_removed").get("https://www.youtube.com/channel/ch1"))
    }

    @Test
    fun stringHashSetStorage_savedAfterTheWorkerEnded() {
        //hiddenVideos, hiddenCreators, announcementNever
        val store = loadInWorker { FragmentedStorage.get<StringHashSetStorage>("hiddenCreators") }
        store.add("https://www.youtube.com/channel/ch2")
        store.save()
        waitForDisk(named("hiddenCreators")) { it.contains("ch2") }
        assertTrue(reload<StringHashSetStorage>("hiddenCreators").contains("https://www.youtube.com/channel/ch2"))
    }

    @Test
    fun stringStringMapStorage_savedAfterTheWorkerEnded() {
        //sync_remembered_name_storage, sync_last_address_storage
        val store = loadInWorker { FragmentedStorage.get<StringStringMapStorage>("sync_remembered_name_storage") }
        store.setAndSave("key1", "Phone")
        waitForDisk(named("sync_remembered_name_storage")) { it.contains("Phone") }
        assertEquals("Phone", reload<StringStringMapStorage>("sync_remembered_name_storage").get("key1"))
    }

    @Test
    fun searchHistory_savedAfterTheWorkerEnded() {
        val store = loadInWorker { FragmentedStorage.get<SearchHistoryStorage>() }
        store.add("gate query")
        waitForDisk(typed<SearchHistoryStorage>()) { it.contains("gate query") }
        assertTrue(reloadTyped<SearchHistoryStorage>().lastQueries.contains("gate query"))
    }

    @Test
    fun castingDevices_savedAfterTheWorkerEnded() {
        val store = loadInWorker { FragmentedStorage.get<CastingDeviceInfoStorage>() }
        store.addDevice(com.futo.platformplayer.models.CastingDeviceInfo("TV", com.futo.platformplayer.casting.CastProtocolType.CHROMECAST, arrayOf("10.0.0.5"), 8009))
        waitForDisk(typed<CastingDeviceInfoStorage>()) { it.contains("10.0.0.5") }
        assertEquals(listOf("TV"), reloadTyped<CastingDeviceInfoStorage>().getDeviceNames())
    }

    @Test
    fun legacySubscriptions_savedAfterTheWorkerEnded() {
        val store = loadInWorker { FragmentedStorage.get<SubscriptionStorage>() }
        store.addSubscription(Subscription(SerializedChannel(PlatformID("YouTube", "ch3"), "Channel 3", null, null, 0, null, "https://www.youtube.com/channel/ch3", mapOf())))
        store.save()
        waitForDisk(typed<SubscriptionStorage>()) { it.contains("ch3") }
        assertTrue(reloadTyped<SubscriptionStorage>().isSubscribedTo("https://www.youtube.com/channel/ch3"))
    }

    @Test
    fun queueStorage_savedAfterTheWorkerEnded() {
        val store = loadInWorker { FragmentedStorage.get<QueueStorage>() }
        store.parkedIndex = 3
        store.save()
        waitForDisk(typed<QueueStorage>()) { it.contains("\"parkedIndex\":3") }
        assertEquals(3, reloadTyped<QueueStorage>().parkedIndex)
    }

    @Test
    fun stringFile_savedAfterTheWorkerEnded() {
        //FragmentedStorageFileString (the queue's own files; the queue writes them with saveBlocking since 418047)
        val store = loadInWorker { FragmentedStorage.get<QueuePositionStorage>() }
        store.position = QueuePosition("https://www.youtube.com/watch?v=vid1", 42_000L)
        store.save()
        waitForDisk(typed<QueuePositionStorage>()) { it.contains("vid1") }
        assertEquals(42_000L, reloadTyped<QueuePositionStorage>().position.positionMs)
    }

    @Test
    fun feedFilter_savedAfterTheWorkerEnded() {
        val store = loadInWorker { FragmentedStorage.get<SubscriptionsFeedFragment.SubscriptionsFeedView.FeedFilterSettings>("subFeedFilter") }
        store.allowContentTypes.clear()
        store.allowContentTypes.add(ContentType.MEDIA)
        store.save()
        waitForDisk(named("subFeedFilter")) { !it.contains("POST") }
        assertEquals(listOf(ContentType.MEDIA), reload<SubscriptionsFeedFragment.SubscriptionsFeedView.FeedFilterSettings>("subFeedFilter").allowContentTypes.toList())
    }

    @Test
    fun settings_savedAfterTheWorkerEnded() {
        //the subfeed worker reads Settings.instance first (SubfeedBridge.refreshConfig)
        val settings = loadInWorker { FragmentedStorage.get<Settings>() }
        settings.playback.backgroundPlay = 7
        settings.save()
        waitForDisk(typed<Settings>()) { reloadTyped<Settings>().playback.backgroundPlay == 7 }
        assertEquals(7, reloadTyped<Settings>().playback.backgroundPlay)
    }
    //endregion

    //region FragmentedStorageFile, loaded by an activity that has ended since (back out of the app, process kept)
    @Test
    fun settings_savedAfterTheLoadingActivityWasDestroyed() {
        val settings = loadInActivity { FragmentedStorage.get<Settings>() }
        settings.playback.backgroundPlay = 7
        settings.save()
        waitForDisk(typed<Settings>()) { reloadTyped<Settings>().playback.backgroundPlay == 7 }
        assertEquals(7, reloadTyped<Settings>().playback.backgroundPlay)
    }

    @Test
    fun stringArray_savedAfterTheLoadingActivityWasDestroyed() {
        val store = loadInActivity { FragmentedStorage.get<StringArrayStorage>("enabledClients") }
        store.set("plugin-a", "plugin-b")
        store.save()
        waitForDisk(named("enabledClients")) { it.contains("plugin-b") }
        assertEquals(listOf("plugin-a", "plugin-b"), reload<StringArrayStorage>("enabledClients").getAllValues())
    }
    //endregion

    //region ManagedStore.saveAsync (scope taken at the call)
    @Test
    fun managedStoreSaveAsync_savedWhenTheAppScopeIsAFinishedWorkers() {
        //Watch Later's videos, playlists, subscription settings: saveAsync launches into StateApp's scope at the call
        val store = loadInWorker { FragmentedStorage.storeJson<SerializedPlatformVideo>("watch_later").load() }
        store.saveAsync(video(1))
        val until = System.currentTimeMillis() + 3000
        while (System.currentTimeMillis() < until && (File(dir, "watch_later").listFiles()?.isEmpty() != false))
            Thread.sleep(20)
        val reloaded = FragmentedStorage.storeJson<SerializedPlatformVideo>("watch_later").load()
        assertEquals(listOf(video(1).url), reloaded.getItems().map { it.url })
    }

    @Test
    fun managedStoreSaveAllAsync_savedWhenTheAppScopeIsAnEndedActivitys() {
        val store = loadInActivity { FragmentedStorage.storeJson<SerializedPlatformVideo>("playlists_test").load() }
        store.saveAllAsync(listOf(video(1), video(2)))
        val until = System.currentTimeMillis() + 3000
        while (System.currentTimeMillis() < until && (File(dir, "playlists_test").listFiles()?.size ?: 0) < 2)
            Thread.sleep(20)
        val reloaded = FragmentedStorage.storeJson<SerializedPlatformVideo>("playlists_test").load()
        assertEquals(setOf(video(1).url, video(2).url), reloaded.getItems().map { it.url }.toSet())
    }
    //endregion

    //region StorageWriter: order and flush
    @Test
    fun manySavesOfAFile_theLastStateIsOnDisk() {
        val store = loadInWorker { FragmentedStorage.get<StringStorage>("order") }
        for (i in 1..500)
            store.setAndSave("v$i")
        StorageWriter.flush()
        assertEquals("v500", reload<StringStorage>("order").value)
        Thread.sleep(200)
        assertEquals("a later background write never brings back an older state", "v500", reload<StringStorage>("order").value)
    }

    @Test
    fun savesFromManyThreads_theLastStateIsOnDisk() {
        val store = loadInWorker { FragmentedStorage.get<StringArrayStorage>("threads") }
        val threads = (1..8).map { t ->
            Thread {
                for (i in 1..100) {
                    synchronized(store) { store.values.add("t$t-$i") }
                    store.save()
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        StorageWriter.flush()
        assertEquals(800, reload<StringArrayStorage>("threads").values.size)
    }

    @Test
    fun flush_writesPendingFilesOnTheCallersThreadAtOnce() {
        val store = loadInWorker { FragmentedStorage.get<StringStorage>("flushed") }
        val wrote = mutableListOf<Thread>()
        val file = object : com.futo.platformplayer.stores.FragmentedStorageFileJson() {
            override fun encode(): String {
                synchronized(wrote) { wrote.add(Thread.currentThread()) }
                return "{}"
            }
        }.withFile(File(dir, "custom.json"), null)
        store.value = "x"
        store.save()
        file.save()
        StorageWriter.flush()
        assertEquals("x", reload<StringStorage>("flushed").value)
        assertTrue(File(dir, "custom.json").exists())
        assertEquals(0, StorageWriter.pendingCount)
        assertEquals(1, synchronized(wrote) { wrote.size })
    }

    @Test
    fun aFailingWrite_laterSavesStillWork() {
        val broken = object : com.futo.platformplayer.stores.FragmentedStorageFileJson() {
            override fun encode(): String = throw IllegalStateException("boom")
        }.withFile(File(dir, "broken.json"), null)
        broken.save()
        StorageWriter.flush()
        val store = loadInWorker { FragmentedStorage.get<StringStorage>("afterBroken") }
        store.setAndSave("ok")
        waitForDisk(named("afterBroken")) { it.contains("ok") }
        assertEquals("ok", reload<StringStorage>("afterBroken").value)
    }
    //endregion
}
