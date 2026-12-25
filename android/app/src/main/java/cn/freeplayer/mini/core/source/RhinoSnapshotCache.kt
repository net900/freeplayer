package cn.freeplayer.mini.core.source

import org.mozilla.javascript.Context
import org.mozilla.javascript.Script
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InvalidClassException
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.io.ObjectStreamClass
import java.lang.reflect.Method
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Disk cache of Rhino's interpreted bytecode (InterpreterData) keyed by the
 * validated source SHA-256. A new process loads the bytecode and executes the
 * top-level definitions in a fresh safe scope with working standard builtins,
 * skipping JS parsing/IR/bytecode generation. The source stays cloud-updatable:
 * a new SHA is a new cache entry; corruption or a Rhino mismatch falls back to
 * compiling the local JS source. The file is app-private, versioned, gzipped,
 * and read through a restrictive ObjectInputStream class allow-list.
 */
internal object RhinoSnapshotCache {
    private const val MAGIC = "FPJSBC1\n"
    private const val FORMAT_VERSION = 1
    private const val MAX_FILE_BYTES = 16L * 1024 * 1024
    private const val MAX_STREAM_BYTES = 48L * 1024 * 1024
    private const val MAX_FILES = 4
    private val KEY = Regex("[0-9a-f]{16,128}")
    private val ioLock = Any()

    @Volatile
    private var directory: File? = null

    private val idataField: java.lang.reflect.Field? by lazy {
        runCatching {
            Class.forName("org.mozilla.javascript.InterpretedFunction")
                .getDeclaredField("idata").apply { isAccessible = true }
        }.getOrNull()
    }

    private val createScriptMethod: Method? by lazy {
        runCatching {
            val functionClass = Class.forName("org.mozilla.javascript.InterpretedFunction")
            val dataClass = Class.forName("org.mozilla.javascript.InterpreterData")
            functionClass.getDeclaredMethod("createScript", dataClass, Any::class.java)
                .apply { isAccessible = true }
        }.getOrNull()
    }

    fun configure(dir: File) {
        directory = dir
    }

    internal fun configureForTests(dir: File) {
        directory = dir
    }

    internal fun clearConfigurationForTests() {
        directory = null
    }

    private fun keyOf(key: String): String? = key.lowercase().takeIf { it.matches(KEY) }

    private fun fileFor(dir: File, key: String) = File(dir, "v${FORMAT_VERSION}_$key.snap")

    /**
     * Returns the compiled script and whether it came from the disk cache.
     * With a blank key this is a plain Context.compileString.
     */
    fun compileOrLoad(cx: Context, source: String, sourceName: String, cacheKey: String): Pair<Script, Boolean> {
        val dir = directory
        val safeKey = keyOf(cacheKey)
        if (dir != null && safeKey != null) {
            load(dir, safeKey)?.let { return it to true }
        }
        val script = cx.compileString(source, sourceName, 1, null)
        if (dir != null && safeKey != null) save(dir, safeKey, script)
        return script to false
    }

    private fun save(dir: File, key: String, script: Script) {
        val field = idataField ?: return
        val data = runCatching { field.get(script) }.getOrNull() ?: return
        synchronized(ioLock) {
            runCatching {
                if (!dir.exists() && !dir.mkdirs()) return
                val target = fileFor(dir, key)
                val temp = File.createTempFile("snap-", ".tmp", dir)
                try {
                    FileOutputStream(temp).use { fos ->
                        fos.write(MAGIC.toByteArray(Charsets.US_ASCII))
                        GZIPOutputStream(BufferedOutputStream(fos)).use { gz ->
                            ObjectOutputStream(gz).use { out -> out.writeObject(data) }
                        }
                    }
                    if (temp.length() > MAX_FILE_BYTES) return
                    if (target.exists()) target.delete()
                    if (!temp.renameTo(target)) return
                    prune(dir)
                } finally {
                    if (temp.exists()) temp.delete()
                }
            }
        }
    }

    private fun load(dir: File, key: String): Script? {
        val method = createScriptMethod ?: return null
        synchronized(ioLock) {
            val file = fileFor(dir, key)
            if (!file.isFile || file.length() > MAX_FILE_BYTES) {
                if (file.exists()) runCatching { file.delete() }
                return null
            }
            return runCatching {
                FileInputStream(file).use { fis ->
                    val header = ByteArray(MAGIC.length)
                    var offset = 0
                    while (offset < header.size) {
                        val read = fis.read(header, offset, header.size - offset)
                        if (read <= 0) throw IOException("truncated bytecode header")
                        offset += read
                    }
                    if (!header.contentEquals(MAGIC.toByteArray(Charsets.US_ASCII))) {
                        throw IOException("bad bytecode header")
                    }
                    GZIPInputStream(CountedInputStream(fis, MAX_STREAM_BYTES)).use { gz ->
                        val input = FilteredObjectInputStream(BufferedInputStream(gz))
                        val data = input.readObject()
                        method.invoke(null, data, null) as? Script
                    }
                }
            }.onFailure {
                runCatching { file.delete() }
            }.getOrNull()
        }
    }

    private fun prune(dir: File) {
        val files = dir.listFiles { f -> f.isFile && f.name.startsWith("v${FORMAT_VERSION}_") && f.name.endsWith(".snap") }
            ?: return
        if (files.size <= MAX_FILES) return
        files.sortedBy { it.lastModified() }.take(files.size - MAX_FILES).forEach { runCatching { it.delete() } }
    }

    private class CountedInputStream(input: InputStream, private val limit: Long) : FilterInputStream(input) {
        private var total = 0L

        override fun read(): Int {
            val value = super.read()
            if (value >= 0) count(1)
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val read = super.read(b, off, len)
            if (read > 0) count(read.toLong())
            return read
        }

        private fun count(n: Long) {
            total += n
            if (total > limit) throw IOException("bytecode snapshot exceeds stream limit")
        }
    }

    private class FilteredObjectInputStream(input: InputStream) : ObjectInputStream(input) {
        override fun resolveClass(desc: ObjectStreamClass): Class<*> {
            val name = desc.name
            if (!allowed(name)) throw InvalidClassException("snapshot class not allowed: $name")
            return super.resolveClass(desc)
        }

        override fun resolveProxyClass(interfaces: Array<String>): Class<*> {
            throw InvalidClassException("snapshot proxies not allowed")
        }

        private fun allowed(name: String): Boolean = name in ALLOWED_CLASSES

        private val ALLOWED_CLASSES = setOf(
            // Rhino's serialized interpreter data and compiled regexp literals.
            "org.mozilla.javascript.InterpreterData",
            "org.mozilla.javascript.regexp.RECompiled",
            "org.mozilla.javascript.UintMap",
            // Scalar values referenced by InterpreterData tables.
            "java.lang.String", "java.lang.Boolean", "java.lang.Byte", "java.lang.Short",
            "java.lang.Integer", "java.lang.Long", "java.lang.Float", "java.lang.Double",
            "java.lang.Character", "java.lang.Number", "java.math.BigInteger",
            // Exact array descriptors used by Rhino snapshots.
            "[B", "[C", "[I", "[J", "[S", "[F", "[D", "[Z",
            "[Ljava.lang.String;", "[Ljava.lang.Object;",
            "[Lorg.mozilla.javascript.InterpreterData;",
            "[Lorg.mozilla.javascript.regexp.RECompiled;",
            "[Ljava.math.BigInteger;",
        )
    }
}
