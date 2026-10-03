package com.happy.xiangqi.engine

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.security.MessageDigest

/** One engine recommendation. */
data class MoveAdvice(
    val move: Int,
    val uci: String,
    val chinese: String,
    val scoreCp: Int?,
    val mateIn: Int?,
    val pv: List<String>,
    val ponderUci: String? = null
) {
    /** Score from the side-to-move's point of view, in centipawns. */
    fun scoreText(): String = when {
        mateIn != null && mateIn > 0 -> "绝杀 $mateIn 步"
        mateIn != null && mateIn < 0 -> "被杀 $(-mateIn) 步"
        scoreCp != null -> String.format("%+.1f", scoreCp / 100.0)
        else -> "—"
    }
}

data class Analysis(
    val fen: String,
    val best: MoveAdvice?,
    val alternatives: List<MoveAdvice>,
    val depth: Int,
    val nodes: Long,
    val engineName: String,
    val elapsedMs: Long
)

/**
 * Runs the bundled Pikafish binary (UCI) as a child process.
 *
 * The executable lives in jniLibs and therefore in `nativeLibraryDir`. Android 10+
 * refuses to execute files from the app's writable data directory (SELinux denies
 * execute_no_trans on app_data_file), so the binary must *not* be copied to filesDir.
 * The NNUE network is plain data and is extracted from assets on first use.
 */
class PikafishEngine(private val context: Context) {

    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null
    @Volatile private var ready = false
    @Volatile private var engineId = "Pikafish"

    val isReady: Boolean get() = ready

    // ------------------------------------------------------------------ setup
    suspend fun start(threads: Int = defaultThreads(), hashMb: Int = 64) =
        withContext(Dispatchers.IO) {
            val binary = File(context.applicationInfo.nativeLibraryDir, BINARY_NAME)
            check(binary.exists()) {
                "引擎文件缺失（安装包的引擎库只带 arm64-v8a）: ${binary.absolutePath}"
            }
            check(binary.canExecute()) { "引擎文件不可执行: ${binary.absolutePath}" }

            val net = ensureNet()
            // Keep the network in the working directory so EvalFile resolves relatively.
            val workDir = net.parentFile
            setEvalFileEnv(workDir)

            val pb = ProcessBuilder(binary.absolutePath)
            pb.directory(workDir)
            pb.redirectErrorStream(true)
            process = pb.start()
            writer = BufferedWriter(OutputStreamWriter(process!!.outputStream))
            reader = BufferedReader(InputStreamReader(process!!.inputStream))

            command("uci")
            var line: String?
            var sawUciok = false
            while (true) {
                line = reader?.readLine() ?: break
                Log.d(TAG, "< $line")
                if (line.startsWith("id name ")) engineId = line.removePrefix("id name ").trim()
                if (line == "uciok") { sawUciok = true; break }
            }
            check(sawUciok) { "引擎未响应 uciok" }

            command("setoption name Threads value $threads")
            command("setoption name Hash value $hashMb")
            command("setoption name MultiPV value $MULTI_PV")
            command("isready")
            while (true) {
                line = reader?.readLine() ?: break
                if (line == "readyok") break
            }
            ready = true
            Log.i(TAG, "Pikafish ready: $engineId")
        }

    /**
     * Copy the NNUE network out of assets once; it is ~50 MB so it is not kept in memory.
     *
     * The cached copy is identified by [NET_SHA256], not by its length. The 1.0.6 network was a
     * corrupt zstd stream that happened to be *exactly* the same size as the current one, so a
     * length-only test kept serving the corrupt file after an in-place upgrade and the engine
     * still answered 引擎没有给出走法. The stamp is written only once the freshly copied bytes
     * have been verified, so a stale or truncated cache is always replaced.
     */
    private fun ensureNet(): File {
        val target = File(context.filesDir, NET_NAME)
        val stamp = File(context.filesDir, "$NET_NAME.sha256")
        if (target.length() == EXPECTED_NET_BYTES &&
            runCatching { stamp.readText().trim() }.getOrNull() == NET_SHA256
        ) {
            return target
        }

        val tmp = File(context.cacheDir, "$NET_NAME.part")
        context.assets.open(ASSET_NET).use { input ->
            tmp.outputStream().use { output -> input.copyTo(output, 1 shl 16) }
        }
        val digest = sha256(tmp)
        if (digest != NET_SHA256) {
            tmp.delete()
            stamp.delete()
            error("神经网络文件校验失败（sha256=$digest）")
        }
        target.parentFile?.mkdirs()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        stamp.writeText(NET_SHA256)
        return target
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun setEvalFileEnv(dir: File) {
        // Some builds read the network from a fixed relative path.
        try {
            val prefs = context.getSharedPreferences("pikafish", Context.MODE_PRIVATE)
            prefs.edit().putString("evalFile", File(dir, NET_NAME).absolutePath).apply()
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------- analyse
    /**
     * Search [fen]. If [moves] is non-empty only those root moves are considered
     * (used to rule out a repetition of the game just played).
     */
    suspend fun analyse(
        fen: String,
        timeMs: Long,
        maxDepth: Int = 24,
        moves: List<String> = emptyList()
    ): Analysis = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        if (!ready) error("引擎未就绪")
        command("stop")
        drain()
        command("position fen $fen")
        val go = buildString {
            append("go movetime ").append(timeMs.coerceAtLeast(200))
            append(" depth ").append(maxDepth)
            if (moves.isNotEmpty()) {
                append(" searchmoves ")
                moves.forEach { append(it).append(' ') }
            }
        }
        command(go)

        val byPv = LinkedHashMap<Int, MoveAdvice>()
        var bestMove: String? = null
        var ponder: String? = null
        var depth = 0
        var nodes = 0L
        var bestDepth = 0

        while (true) {
            val line = reader?.readLine() ?: break
            if (line.startsWith("info ")) {
                val d = parseInt(line, "depth") ?: 0
                if (d > 0) { depth = maxOf(depth, d); bestDepth = maxOf(bestDepth, d) }
                parseLong(line, "nodes")?.let { nodes = it }
                val multipv = parseInt(line, "multipv") ?: 1
                val score = parseScore(line)
                val pv = parsePv(line)
                if (pv.isNotEmpty()) {
                    byPv[multipv] = MoveAdvice(
                        move = 0,
                        uci = pv[0],
                        chinese = "",
                        scoreCp = score?.first,
                        mateIn = score?.second,
                        pv = pv
                    )
                }
            } else if (line.startsWith("bestmove")) {
                val parts = line.split(" ")
                bestMove = parts.getOrNull(1)
                ponder = parts.getOrNull(3)
                break
            }
        }

        val pos = Position()
        pos.setFen(fen)
        val list = ArrayList<MoveAdvice>()
        byPv.entries.sortedBy { it.key }.forEach { e ->
            val mv = uciToMove(e.value.uci, pos) ?: return@forEach
            list.add(
                e.value.copy(
                    move = mv,
                    chinese = Notation.toChinese(pos, mv),
                    ponderUci = null
                )
            )
        }
        if (bestMove != null && list.none { it.uci == bestMove }) {
            uciToMove(bestMove, pos)?.let { mv ->
                list.add(
                    0,
                    MoveAdvice(mv, bestMove, Notation.toChinese(pos, mv), null, null, listOf(bestMove), ponder)
                )
            }
        }
        val best = list.firstOrNull()
        val bestWithPonder = best?.let {
            it.copy(ponderUci = ponder?.takeIf { p -> p.isNotBlank() && p != "(none)" })
        }
        Analysis(
            fen = fen,
            best = bestWithPonder,
            alternatives = list.drop(1),
            depth = bestDepth,
            nodes = nodes,
            engineName = engineId,
            elapsedMs = System.currentTimeMillis() - t0
        )
    }

    /** Read and discard pending output so the next command starts from a clean state. */
    private fun drain() {
        val proc = process ?: return
        if (!proc.isAlive) return
        command("isready")
        while (true) {
            val l = reader?.readLine() ?: break
            if (l == "readyok") break
        }
    }

    fun stop() {
        runCatching { writer?.write("stop\n")?.also { writer?.flush() } }
    }

    fun close() {
        runCatching { writer?.write("quit\n")?.also { writer?.flush() } }
        runCatching { process?.destroy() }
        process = null; writer = null; reader = null; ready = false
    }

    // ------------------------------------------------------------------- I/O
    private fun command(cmd: String) {
        Log.d(TAG, "> $cmd")
        writer?.write(cmd)
        writer?.write("\n")
        writer?.flush()
    }

    private fun parseInt(line: String, key: String): Int? {
        val p = line.indexOf(" $key ")
        if (p < 0) return null
        return line.substring(p + key.length + 2).split(" ").firstOrNull()?.toIntOrNull()
    }

    private fun parseLong(line: String, key: String): Long? {
        val p = line.indexOf(" $key ")
        if (p < 0) return null
        return line.substring(p + key.length + 2).split(" ").firstOrNull()?.toLongOrNull()
    }

    /** Returns (centipawns, mateInMoves); exactly one is non-null. */
    private fun parseScore(line: String): Pair<Int, Int>? {
        val p = line.indexOf(" score ")
        if (p < 0) return null
        val parts = line.substring(p + 7).split(" ")
        val kind = parts.getOrNull(0) ?: return null
        val v = parts.getOrNull(1)?.toIntOrNull() ?: return null
        return when (kind) {
            "cp" -> v to 0
            "mate" -> 0 to v
            else -> null
        }
    }

    private fun parsePv(line: String): List<String> {
        val p = line.indexOf(" pv ")
        if (p < 0) return emptyList()
        return line.substring(p + 4).split(" ").filter { it.matches(RE_UCI) }
    }

    private fun uciToMove(uci: String, pos: Position): Int? {
        if (uci.length < 4) return null
        val ff = uci[0] - 'a'
        val fr = 9 - (uci[1] - '0')
        val tf = uci[2] - 'a'
        val tr = 9 - (uci[3] - '0')
        if (ff !in 0..8 || tf !in 0..8 || fr !in 0..9 || tr !in 0..9) return null
        val from = Board.sq(ff, fr)
        val to = Board.sq(tf, tr)
        if (pos.board[from] == Piece.EMPTY) return null
        val m = Move.make(from, to)
        return if (pos.isLegal(m)) m else null
    }

    companion object {
        private const val TAG = "PikafishEngine"
        const val BINARY_NAME = "libpikafish.so"
        const val NET_NAME = "pikafish.nnue"
        const val ASSET_NET = "engine/$NET_NAME"
        const val EXPECTED_NET_BYTES = 50_706_378L

        /**
         * SHA-256 of `assets/engine/pikafish.nnue`, the identity the on-device cache is keyed
         * on. Update it whenever the asset is replaced; a wrong value simply forces one
         * re-extraction, it never feeds a bad network to the engine.
         */
        const val NET_SHA256 = "7d13d73569a9b571ba0eb20cf1596247bc2a42738967e61afef6482b231e900e"
        const val MULTI_PV = 4

        private val RE_UCI = Regex("^[a-i][0-9][a-i][0-9]$")

        fun defaultThreads(): Int {
            val n = Runtime.getRuntime().availableProcessors()
            return when {
                n <= 2 -> 1
                n <= 4 -> 2
                else -> (n - 1).coerceAtMost(4)
            }
        }
    }
}
