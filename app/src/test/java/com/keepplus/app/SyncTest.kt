package com.keepplus.app

import android.content.Context
import android.content.pm.ProviderInfo
import android.net.Uri
import android.provider.DocumentsContract
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.keepplus.app.data.AppDatabase
import com.keepplus.app.data.AttachmentStore
import com.keepplus.app.data.Folder
import com.keepplus.app.data.FullNote
import com.keepplus.app.data.MIGRATION_1_2
import com.keepplus.app.data.MediaKind
import com.keepplus.app.data.NoteRepository
import com.keepplus.app.data.NoteText
import com.keepplus.app.data.Repeat
import com.keepplus.app.sync.Backup
import com.keepplus.app.sync.PickedDir
import com.keepplus.app.sync.SyncEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/** Two devices, A and B, each with its own database, syncing through real files. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SyncTest {
    @get:Rule val temp = TemporaryFolder()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private var clock = 1_750_000_000_000L
    private val devices = mutableListOf<Device>()

    private inner class Device(val name: String) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val repo = NoteRepository(db, scope, AttachmentStore(temp.newFolder("files-$name")), now = { clock })
        val engine = SyncEngine(repo, { if (it.uri.startsWith("content:")) PickedDir(context.contentResolver, Uri.parse(it.uri)) else FileDir(File(it.uri)) }, { clock })
        val dao = repo.dao

        init { devices += this }

        fun connect(dir: File, shared: Boolean = false) = runBlocking { repo.saveFolder(Folder(0, dir.name, dir.path, shared)) }
        fun folder(dir: File) = runBlocking { dao.folders() }.first { it.uri == dir.path }
        fun sync() = runBlocking { dao.folders().sortedByDescending { it.shared }.forEach { engine.sync(it) } }
        fun notes() = runBlocking { repo.locked { dao.fullNotes() } }
        fun live() = notes().filter { it.note.trashedAt == null }
        fun find(title: String): FullNote? = notes().firstOrNull { it.note.title == title }
        fun add(title: String, body: String, list: Boolean = false): Long {
            val id = runBlocking { repo.create(title, list) }
            edit(id, title, body, list)
            return id
        }
        fun edit(id: Long, title: String, body: String, list: Boolean = false) {
            clock += 5_000
            repo.saveText(id, NoteText(title, body, list))
        }
    }

    private fun touch(file: File, text: String) {
        clock += 5_000
        file.writeText(text)
        file.setLastModified(clock)
    }

    private val main by lazy { temp.newFolder("main") }
    private fun files(dir: File = main) = dir.listFiles()!!.filter { it.name.endsWith(".md") }.map { it.name }.sorted()

    /** A and B already sharing [main], with everything settled. */
    private fun pair(): Pair<Device, Device> = Device("a").also { it.connect(main) } to Device("b").also { it.connect(main) }
    private fun settle(vararg d: Device) = repeat(3) { d.forEach { it.sync() } }

    @After fun close() = devices.forEach { it.scope.cancel(); it.db.close() }

    @Test fun notesTravelWithEverythingOnThem() {
        val (a, b) = pair()
        val id = a.add("Trip", "[ ] Pack\n[x] Book [[Hotel]]", list = true)
        a.repo.addLabel("Travel", id)
        a.repo.setPinned(listOf(id), true)
        a.repo.setReminder(id, clock + 1_000_000, Repeat.Weekly)
        runBlocking { assertTrue(a.repo.attach(id, MediaKind.Image, "jpg") { ByteArrayInputStream(byteArrayOf(1, 2, 3)) }) }
        a.sync(); b.sync()
        val there = b.find("Trip")!!
        val here = a.find("Trip")!!
        assertEquals(here.note.body, there.note.body)
        assertEquals(here.note.uid, there.note.uid)
        assertEquals(listOf("Travel"), there.labels.map { it.name })
        assertTrue(there.note.pinned && there.note.isChecklist)
        assertEquals(here.note.reminderAt!! / 1000, there.note.reminderAt!! / 1000)
        assertEquals(Repeat.Weekly, there.note.reminderRepeat)
        assertEquals(listOf<Byte>(1, 2, 3), b.repo.attachments.file(there.attachments.single().file).readBytes().toList())
        assertTrue(File(main, "Trip.md").readText().contains("- [x] Book [[Hotel]]"))
    }

    @Test fun nothingIsRewrittenWhenNothingChanged() {
        val (a, b) = pair()
        a.add("One", "x"); a.add("One", "same title"); a.add("What: now?", "y"); a.add("", "no title")
        settle(a, b)
        assertEquals(4, b.live().size)
        assertEquals(setOf("One", "What: now?", ""), b.live().map { it.note.title }.toSet())
        val before = main.walk().filter { it.isFile }.map { it.name to it.lastModified() }.toSet()
        settle(a, b)
        assertEquals(before, main.walk().filter { it.isFile }.map { it.name to it.lastModified() }.toSet())
    }

    @Test fun editsRenamesAndLinkUpdatesFollow() {
        val (a, b) = pair()
        val id = a.add("Old", "x")
        a.add("Other", "see [[Old]]")
        settle(a, b)
        a.edit(id, "New", "x2")
        a.repo.renameLinks(id, "Old", "New")
        a.sync(); b.sync()
        assertEquals(listOf("New.md", "Other.md"), files())
        assertEquals("x2", b.find("New")!!.note.body)
        assertEquals("see [[New]]", b.find("Other")!!.note.body)
        assertEquals(2, b.notes().size)
        // A title freed by the rename can be used again.
        a.add("Old", "fresh")
        settle(a, b)
        assertEquals("fresh", b.find("Old")!!.note.body)
        assertEquals("x2", b.find("New")!!.note.body)
    }

    @Test fun editsOnBothSidesKeepBothTexts() {
        val (a, b) = pair()
        val id = a.add("Plan", "base")
        settle(a, b)
        a.edit(id, "Plan", "from a")
        b.edit(b.find("Plan")!!.note.id, "Plan", "from b, later")
        settle(a, b)
        for (d in listOf(a, b)) assertEquals(setOf("from a", "from b, later"), d.live().map { it.note.body }.toSet())
        assertEquals(a.find("Plan")!!.note.body, b.find("Plan")!!.note.body)
        settle(a, b)
        assertEquals(2, a.notes().size)
    }

    @Test fun deletingMovesToTrashElsewhereButAnEditWins() {
        val (a, b) = pair()
        val gone = a.add("Gone", "x")
        val kept = a.add("Kept", "x")
        settle(a, b)
        a.repo.deleteForever(listOf(gone, kept))
        b.edit(b.find("Kept")!!.note.id, "Kept", "edited")
        b.sync(); a.sync(); b.sync()
        assertNotNull(b.find("Gone")!!.note.trashedAt)
        assertEquals("edited", a.find("Kept")!!.note.body)
        assertNull(a.find("Gone"))
        settle(a, b)
        assertEquals(listOf("Kept.md"), files())
        // Restoring brings the note back everywhere.
        b.repo.restore(listOf(b.find("Gone")!!.note.id))
        settle(b, a)
        assertNull(a.find("Gone")!!.note.trashedAt)
    }

    @Test fun trashAndRestoreSync() {
        val (a, b) = pair()
        val id = a.add("T", "x")
        settle(a, b)
        a.repo.trash(listOf(id)); settle(a, b)
        assertNotNull(b.find("T")!!.note.trashedAt)
        a.repo.restore(listOf(id)); settle(a, b)
        assertNull(b.find("T")!!.note.trashedAt)
    }

    @Test fun anEmptiedFolderDeletesNothing() {
        val (a, _) = pair()
        a.add("Safe", "x"); a.sync()
        main.listFiles()!!.forEach { it.deleteRecursively() }
        try {
            a.sync()
            throw AssertionError("should have failed")
        } catch (expected: IOException) {
        }
        assertNull(a.find("Safe")!!.note.trashedAt)
        // Choosing the folder again writes everything back.
        val f = a.folder(main)
        runBlocking { a.repo.saveFolder(f) }
        a.sync()
        assertEquals(listOf("Safe.md"), files())
    }

    @Test fun adoptsAnExistingVaultWithoutTouchingIt() {
        val vault = "---\naliases: [x]\n---\nHello [[There]]\n"
        touch(File(main, "Hi.md"), vault)
        val (a, b) = pair()
        settle(a, b)
        assertEquals(vault, File(main, "Hi.md").readText())
        assertEquals("Hello [[There]]", b.find("Hi")!!.note.body)
        a.edit(a.find("Hi")!!.note.id, "Hi", "Changed")
        settle(a, b)
        assertEquals(listOf("Changed"), b.notes().map { it.note.body })
        assertTrue(File(main, "Hi.md").readText().contains("aliases: [x]"))
        touch(File(main, "Hi.md"), File(main, "Hi.md").readText().replace("Changed", "By Obsidian"))
        settle(a, b)
        assertEquals(listOf("By Obsidian"), a.notes().map { it.note.body })
    }

    @Test fun aCopyOfAFileBecomesItsOwnNote() {
        val (a, b) = pair()
        a.add("Doc", "one"); settle(a, b)
        touch(File(main, "Doc.sync-conflict-1.md"), File(main, "Doc.md").readText().replace("one", "two"))
        settle(a, b)
        for (d in listOf(a, b)) {
            assertEquals(setOf("one", "two"), d.live().map { it.note.body }.toSet())
            assertEquals("one", d.find("Doc")!!.note.body)
        }
    }

    @Test fun aNoteBeingTypedIsLeftAlone() {
        val (a, b) = pair()
        val id = a.add("N", "x"); settle(a, b)
        b.edit(b.find("N")!!.note.id, "N", "from b"); b.sync()
        a.repo.busyNotes += id
        a.sync()
        assertEquals("x", a.find("N")!!.note.body)
        a.repo.busyNotes -= id
        a.sync()
        assertEquals("from b", a.find("N")!!.note.body)
    }

    @Test fun editingADrawingReplacesItsFile() {
        val (a, b) = pair()
        val id = a.add("D", "")
        a.repo.saveDrawing(id, "<svg>1</svg>", null); settle(a, b)
        a.repo.saveDrawing(id, "<svg>2</svg>", a.find("D")!!.attachments.single()); settle(a, b)
        assertEquals("<svg>2</svg>", b.repo.attachments.file(b.find("D")!!.attachments.single().file).readText())
        assertEquals(1, File(main, "attachments").list()!!.size)
    }

    /** B reaches the same folder through Android's folder picker. */
    @Test fun syncsThroughAPickedFolder() {
        TestProvider.root = main
        Robolectric.buildContentProvider(TestProvider::class.java).create(ProviderInfo().apply {
            authority = "test.docs"; exported = true; grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"; writePermission = readPermission
        })
        val a = Device("a").also { it.connect(main) }
        val b = Device("b")
        runBlocking { b.repo.saveFolder(Folder(0, "p", DocumentsContract.buildTreeDocumentUri("test.docs", "root").toString(), false)) }
        a.add("From a", "x")
        settle(a, b)
        val id = b.add("From b", "a much longer text")
        runBlocking { b.repo.attach(id, MediaKind.Image, "png") { ByteArrayInputStream(byteArrayOf(4, 2)) } }
        settle(b, a)
        assertEquals("a much longer text", a.find("From b")!!.note.body)
        assertEquals(listOf<Byte>(4, 2), a.repo.attachments.file(a.find("From b")!!.attachments.single().file).readBytes().toList())
        b.edit(id, "Renamed", "short")
        b.repo.deleteForever(listOf(b.find("From a")!!.note.id))
        settle(b, a)
        assertEquals(listOf("Renamed.md"), files())
        assertEquals("short", a.find("Renamed")!!.note.body)
        assertNotNull(a.find("From a")!!.note.trashedAt)
    }

    /** A and B are one person's devices. C is someone else, with only the shared folder. */
    @Test fun sharingOneNoteLeavesTheRestPrivate() {
        val family = temp.newFolder("family")
        val (a, b) = pair()
        val c = Device("c")
        listOf(a, b, c).forEach { it.connect(family, shared = true) }
        val id = a.add("Groceries", "milk")
        a.add("Diary", "secret")
        a.repo.setPinned(listOf(id), true)
        runBlocking { a.repo.attach(id, MediaKind.Audio, "m4a") { ByteArrayInputStream(byteArrayOf(9)) } }
        settle(a, b, c)
        assertEquals(0, c.notes().size)

        a.repo.setFolder(id, a.folder(family).id)
        settle(a, b, c)
        assertEquals(listOf("Diary.md"), files())
        assertEquals(listOf("Groceries.md"), files(family))
        assertEquals(listOf("milk"), c.notes().map { it.note.body })
        assertFalse(c.find("Groceries")!!.note.pinned)
        assertTrue(c.repo.attachments.file(c.find("Groceries")!!.attachments.single().file).exists())
        assertEquals(b.folder(family).id, b.find("Groceries")!!.note.folderId)
        assertEquals(2, b.live().size)

        c.edit(c.find("Groceries")!!.note.id, "Groceries", "milk, eggs")
        settle(c, a, b)
        assertEquals("milk, eggs", b.find("Groceries")!!.note.body)
        assertTrue(a.find("Groceries")!!.note.pinned)

        // Taking it back: it goes to C's trash and leaves nothing in the shared folder.
        a.repo.setFolder(id, null)
        val stale = File(family, "Groceries.md").readText()
        settle(a, b, c)
        assertEquals(emptyList<String>(), files(family))
        assertEquals(0, File(family, "attachments").list()!!.size)
        assertNotNull(c.find("Groceries")!!.note.trashedAt)
        assertNull(b.find("Groceries")!!.note.folderId)
        assertNull(b.find("Groceries")!!.note.trashedAt)

        // An old copy reappearing in the shared folder must not pull private edits back in.
        a.edit(id, "Groceries", "private now")
        settle(a, b)
        touch(File(family, "Groceries.md"), stale)
        settle(a, b, a)
        assertEquals("private now", a.find("Groceries")!!.note.body)
        assertNull(a.find("Groceries")!!.note.folderId)
        assertFalse(family.walk().filter { it.isFile }.any { "private now" in it.readText() })
    }

    @Test fun backupRestoresAndNeverOverwrites() = runBlocking {
        val a = Device("a")
        val b = Device("b")
        val id = a.add("Trip", "go [[Home]]")
        a.repo.addLabel("L", id)
        a.repo.attach(id, MediaKind.Image, "png") { ByteArrayInputStream(byteArrayOf(7)) }
        a.add("Bin", "x").let { a.repo.trash(listOf(it)) }
        val zip = ByteArrayOutputStream()
        assertEquals(1, Backup(a.repo, temp.newFolder()).export(zip))
        suspend fun restore(d: Device) = Backup(d.repo, temp.newFolder()).import(listOf("backup.zip" to { ByteArrayInputStream(zip.toByteArray()) }))

        assertEquals(1, restore(b).added)
        val got = b.notes().single()
        assertEquals("go [[Home]]", got.note.body)
        assertEquals(listOf<Byte>(7), b.repo.attachments.file(got.attachments.single().file).readBytes().toList())
        assertEquals(0 to 1, restore(b).let { it.added to it.alreadyHere })
        b.edit(got.note.id, "Trip", "changed since")
        assertEquals(1, restore(b).added)
        assertEquals("changed since", b.find("Trip")!!.note.body)
        assertEquals("go [[Home]]", b.find("Trip (imported)")!!.note.body)

        val md = Backup(b.repo, temp.newFolder()).import(listOf("Loose.md" to { "- [ ] a\n".byteInputStream() }, "x.zip" to { null }))
        assertEquals(1 to 1, md.added to md.failed)
        assertTrue(b.find("Loose")!!.note.isChecklist)
    }

    @Test fun notesFromTheFirstVersionSurviveTheUpgrade() {
        val name = "upgrade.db"
        val schema = org.json.JSONObject(File("schemas/com.keepplus.app.data.AppDatabase/1.json").readText()).getJSONObject("database")
        val callback = object : SupportSQLiteOpenHelper.Callback(1) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                val entities = schema.getJSONArray("entities")
                for (i in 0 until entities.length()) {
                    val e = entities.getJSONObject(i)
                    val table = e.getString("tableName")
                    db.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", table))
                    val indices = e.optJSONArray("indices") ?: continue
                    for (j in 0 until indices.length()) db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
                db.execSQL("INSERT INTO notes (title, body, isChecklist, color, pinned, archived, createdAt, updatedAt) VALUES ('Hi', 'there', 0, 'Mint', 1, 0, 1, 2), ('Two', '', 0, 'Default', 0, 0, 1, 2)")
            }
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(callback).build())
            .use { it.writableDatabase }
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name).addMigrations(MIGRATION_1_2).build()
        val notes = runBlocking { db.notes().fullNotes() }
        db.close()
        assertEquals("there", notes.first { it.note.title == "Hi" }.note.body)
        assertEquals(2, notes.map { it.note.uid }.filter { it.length == 32 }.toSet().size)
    }
}
