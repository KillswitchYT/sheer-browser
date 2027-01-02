package com.killswitch.sheer

import com.frostwire.jlibtorrent.AlertListener
import com.frostwire.jlibtorrent.SessionManager
import com.frostwire.jlibtorrent.SessionParams
import com.frostwire.jlibtorrent.SettingsPack
import com.frostwire.jlibtorrent.TorrentFlags
import com.frostwire.jlibtorrent.TorrentHandle
import com.frostwire.jlibtorrent.TorrentInfo
import com.frostwire.jlibtorrent.TorrentStatus
import com.frostwire.jlibtorrent.Vectors
import com.frostwire.jlibtorrent.alerts.Alert
import com.frostwire.jlibtorrent.alerts.AlertType
import com.frostwire.jlibtorrent.alerts.SaveResumeDataAlert
import com.frostwire.jlibtorrent.alerts.TorrentAlert
import com.frostwire.jlibtorrent.swig.error_code
import com.frostwire.jlibtorrent.swig.libtorrent
import com.frostwire.jlibtorrent.swig.settings_pack
import com.frostwire.jlibtorrent.swig.torrent_handle
import java.io.File
import java.io.IOException

/** How torrents behave. Speeds are in KB/s, 0 for no limit. */
class TorrentOptions(
    val downKBs: Int = 0, val upKBs: Int = 0, val connections: Int = 500, val activeDownloads: Int = 2,
    /** 0 picks a random port. */
    val port: Int = 0,
    val dht: Boolean = true, val lsd: Boolean = true, val pex: Boolean = true, val utp: Boolean = false,
    val upnp: Boolean = true, val natpmp: Boolean = true,
    val sequential: Boolean = false, val seed: Boolean = false,
    /** 0 allows plain connections, 1 insists on encryption, 2 turns it off. */
    val encryption: Int = 0,
    val allTrackers: Boolean = true, val checkTrackerCertificates: Boolean = false,
    val clientName: String = "",
    val extraTrackers: List<String> = emptyList(),
)

class TorrentRow(
    val id: String, val name: String, val state: String, val done: Long, val wanted: Long,
    val downRate: Long, val upRate: Long, val peers: Int, val seeds: Int,
    val paused: Boolean, val finished: Boolean, val error: String?,
)

/**
 * libtorrent, through jlibtorrent. Keeps one state file per torrent in [state] so the list survives a restart. No Android types, so
 * the same code runs in a test on a computer.
 */
class TorrentEngine(private val state: File) {
    private val session = SessionManager()
    @Volatile private var options = TorrentOptions()

    private val listener = object : AlertListener {
        override fun types(): IntArray = intArrayOf(
            AlertType.SAVE_RESUME_DATA.swig(), AlertType.TORRENT_FINISHED.swig(), AlertType.METADATA_RECEIVED.swig(), AlertType.ADD_TORRENT.swig(),
        )

        override fun alert(alert: Alert<*>) {
            // libtorrent calls this on its own thread: nothing may escape it.
            try {
                if (alert is SaveResumeDataAlert) {
                    val id = alert.handle().infoHash().toHex()
                    if (File(state, "$id.removed").exists()) return
                    val bytes = Vectors.byte_vector2bytes(libtorrent.write_resume_data_buf_ex(alert.params().swig()))
                    state.mkdirs()
                    val tmp = File(state, "$id.tmp")
                    tmp.writeBytes(bytes)
                    tmp.renameTo(File(state, "$id.resume"))
                    File(state, "$id.magnet").delete()
                } else if (alert is TorrentAlert<*>) {
                    val h = alert.handle()
                    if (!h.isValid) return
                    if (alert.type() == AlertType.TORRENT_FINISHED && !options.seed) stop(h)
                    save(h)
                }
            } catch (e: Throwable) {
                // Losing one save of the state is not worth a crash.
            }
        }
    }

    val running: Boolean get() = session.isRunning

    @Synchronized
    fun start(o: TorrentOptions) {
        options = o
        if (session.isRunning) {
            apply(o)
            return
        }
        state.mkdirs()
        session.addListener(listener)
        session.start(SessionParams(pack(o)))
        state.listFiles()?.forEach { f ->
            try {
                if (f.name.endsWith(".resume")) addResume(f) else if (f.name.endsWith(".magnet")) {
                    val lines = f.readLines()
                    if (lines.size >= 2) session.download(lines[0], File(lines[1]), flags(o))
                }
            } catch (e: Exception) {
                // One broken file must not hide the others.
            }
        }
    }

    fun apply(o: TorrentOptions) {
        options = o
        if (session.isRunning) session.applySettings(pack(o))
    }

    private fun pack(o: TorrentOptions): SettingsPack {
        val p = SettingsPack()
        p.downloadRateLimit(o.downKBs * 1024)
        p.uploadRateLimit(o.upKBs * 1024)
        p.connectionsLimit(o.connections)
        p.activeDownloads(if (o.activeDownloads <= 0) -1 else o.activeDownloads)
        p.activeLimit(500)
        p.setEnableDht(o.dht)
        p.setEnableLsd(o.lsd)
        val b = { key: settings_pack.bool_types, on: Boolean -> p.setBoolean(key.swigValue(), on) }
        b(settings_pack.bool_types.enable_upnp, o.upnp)
        b(settings_pack.bool_types.enable_natpmp, o.natpmp)
        b(settings_pack.bool_types.enable_incoming_utp, o.utp)
        b(settings_pack.bool_types.enable_outgoing_utp, o.utp)
        b(settings_pack.bool_types.announce_to_all_trackers, o.allTrackers)
        b(settings_pack.bool_types.announce_to_all_tiers, o.allTrackers)
        b(settings_pack.bool_types.validate_https_trackers, o.checkTrackerCertificates)
        val policy = when (o.encryption) {
            1 -> settings_pack.enc_policy.pe_forced
            2 -> settings_pack.enc_policy.pe_disabled
            else -> settings_pack.enc_policy.pe_enabled
        }
        p.setInteger(settings_pack.int_types.out_enc_policy.swigValue(), policy.swigValue())
        p.setInteger(settings_pack.int_types.in_enc_policy.swigValue(), policy.swigValue())
        val port = if (o.port in 1..65535) o.port else (20000..60000).random()
        p.listenInterfaces("0.0.0.0:$port,[::]:$port")
        if (o.clientName.isNotBlank()) {
            p.setString(settings_pack.string_types.user_agent.swigValue(), o.clientName)
            p.setString(settings_pack.string_types.handshake_client_version.swigValue(), o.clientName)
        }
        return p
    }

    private fun flags(o: TorrentOptions): com.frostwire.jlibtorrent.swig.torrent_flags_t {
        var f = TorrentFlags.AUTO_MANAGED
        if (o.sequential) f = f.or_(TorrentFlags.SEQUENTIAL_DOWNLOAD)
        if (!o.pex) f = f.or_(TorrentFlags.DISABLE_PEX)
        return f
    }

    /** A magnet link. Returns the torrent's id. */
    fun addMagnet(uri: String, saveDir: File): String {
        val ec = error_code()
        val params = libtorrent.parse_magnet_uri(uri, ec)
        if (ec.value() != 0) throw IOException("That magnet link is not valid")
        val id = com.frostwire.jlibtorrent.Sha1Hash(params.info_hashes.get_best()).toHex()
        File(state, "$id.removed").delete()
        if (find(id) != null) return id
        state.mkdirs()
        File(state, "$id.magnet").writeText(uri + "\n" + saveDir.absolutePath + "\n")
        saveDir.mkdirs()
        session.download(uri, saveDir, flags(options))
        addTrackers(id)
        return id
    }

    /** The contents of a .torrent file. */
    fun addFile(bytes: ByteArray, saveDir: File): String {
        val info = try {
            TorrentInfo.bdecode(bytes)
        } catch (e: Exception) {
            throw IOException("That is not a torrent file")
        }
        val id = com.frostwire.jlibtorrent.Sha1Hash(info.infoHashType().get_best()).toHex()
        File(state, "$id.removed").delete()
        if (find(id) != null) return id
        state.mkdirs()
        saveDir.mkdirs()
        session.download(info, saveDir, null, null, null, flags(options))
        addTrackers(id)
        waitFor(id)?.let { save(it) }
        return id
    }

    private fun waitFor(id: String): TorrentHandle? {
        for (i in 0 until 100) {
            find(id)?.let { return it }
            Thread.sleep(50)
        }
        return null
    }

    private fun addTrackers(id: String) {
        if (options.extraTrackers.isEmpty()) return
        val h = waitFor(id) ?: return
        for (t in options.extraTrackers) h.addTracker(com.frostwire.jlibtorrent.AnnounceEntry(t))
    }

    private fun addResume(f: File) {
        val ec = error_code()
        val params = libtorrent.read_resume_data_ex(Vectors.bytes2byte_vector(f.readBytes()), ec)
        if (ec.value() == 0) session.swig().async_add_torrent(params)
    }

    private fun handles(): List<TorrentHandle> = if (session.isRunning) session.torrentHandles.filter { it.isValid } else emptyList()

    fun find(id: String): TorrentHandle? = handles().firstOrNull { it.infoHash().toHex() == id }

    fun rows(): List<TorrentRow> = handles().map { h ->
        val s = h.status()
        val id = h.infoHash().toHex()
        val paused = s.flags().and_(TorrentFlags.PAUSED).non_zero() && !s.flags().and_(TorrentFlags.AUTO_MANAGED).non_zero()
        val queued = s.flags().and_(TorrentFlags.PAUSED).non_zero() && !paused
        val word = when {
            paused -> if (s.isFinished) "Done" else "Paused"
            queued -> "Queued"
            s.state() == TorrentStatus.State.DOWNLOADING_METADATA -> "Getting details"
            s.state() == TorrentStatus.State.CHECKING_FILES || s.state() == TorrentStatus.State.CHECKING_RESUME_DATA -> "Checking files"
            s.state() == TorrentStatus.State.SEEDING -> "Seeding"
            s.state() == TorrentStatus.State.FINISHED -> "Done"
            else -> "Downloading"
        }
        val error = s.errorCode().let { if (it.value() != 0) it.message() else null }
        TorrentRow(
            id, h.name().ifBlank { "Torrent ${id.take(8)}" }, word, s.totalWantedDone(), s.totalWanted(),
            s.downloadRate().toLong(), s.uploadRate().toLong(), s.numPeers(), s.numSeeds(), paused, s.isFinished, error,
        )
    }

    private fun stop(h: TorrentHandle) {
        h.unsetFlags(TorrentFlags.AUTO_MANAGED)
        h.pause()
    }

    fun pause(id: String) {
        find(id)?.let {
            stop(it)
            save(it)
        }
    }

    fun resume(id: String) {
        find(id)?.let {
            it.setFlags(TorrentFlags.AUTO_MANAGED)
            it.resume()
            save(it)
        }
    }

    fun remove(id: String, files: Boolean) {
        state.mkdirs()
        File(state, "$id.removed").writeText("")
        File(state, "$id.resume").delete()
        File(state, "$id.magnet").delete()
        val h = find(id) ?: return
        if (files) session.swig().remove_torrent(h.swig(), com.frostwire.jlibtorrent.swig.session_handle.delete_files) else session.swig().remove_torrent(h.swig())
    }

    private fun save(h: TorrentHandle) {
        if (h.isValid) h.swig().save_resume_data(torrent_handle.save_info_dict)
    }

    /** Holds everything still, for "Wi-Fi only" and a low battery. */
    fun hold(on: Boolean) {
        if (!session.isRunning) return
        if (on && !session.isPaused) session.pause() else if (!on && session.isPaused) session.resume()
    }

    fun saveAll() = handles().forEach { save(it) }

    @Synchronized
    fun shutDown() {
        if (!session.isRunning) return
        saveAll()
        Thread.sleep(300)
        session.removeListener(listener)
        session.stop()
    }
}
