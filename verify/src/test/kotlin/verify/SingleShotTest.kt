package verify

import org.junit.BeforeClass
import org.junit.Test
import java.io.File

/**
 * Scratch: dump the reading for a single named capture, to eyeball a misread.
 *
 * `-Pshot=` accepts a path relative to the repository root (`images/1/000123.jpg`), a name under
 * `references/`, or a bare filename: `-Pshot=残局.jpg`.
 *
 * With no `-Pshot`, every capture under `references/` is dumped at both orientations, which is
 * the quickest way to see why one of them stopped reading.
 */
class SingleShotTest {

    private fun resolve(name: String): File? {
        val candidates = listOf(
            File(Fixtures.root, name),
            File(Fixtures.referencesDir, name),
            File(Fixtures.imagesDir, name)
        )
        return candidates.firstOrNull { it.isFile }
            ?: Fixtures.root.walkTopDown().firstOrNull { it.isFile && it.name == name }
    }

    private fun dump(file: File) {
        println("=== ${file.name}  (${file.length()} bytes) ===")
        for (flipped in listOf(false, true)) {
            val ref = Fixtures.readCapture(file, flipped = flipped)
            val r = ref.reading
            val label = if (flipped) "red-at-top" else "red-at-bottom"
            println("$label  ${ref.width}x${ref.height}")
            println("  geometry originX=%.1f originY=%.1f stepX=%.2f stepY=%.2f".format(
                r.geometry.originX, r.geometry.originY, r.geometry.stepX, r.geometry.stepY
            ))
            println("  score %.3f  ambiguous ${r.ambiguous.size}  confinement ${Fixtures.homeRanksValid(r.toFen())}")
            println("  " + r.toFen().substringBefore(' '))
            print(Fixtures.grid(r))
            val narrow = r.cells.filter { it.code != null }.minByOrNull { it.margin }
            if (narrow != null) {
                println("  narrowest: ${narrow.code} file ${narrow.file} rank ${narrow.rank}" +
                    " score=%.3f margin=%.3f".format(narrow.score, narrow.margin))
            }
            val problems = Fixtures.problems(r)
            if (problems.isNotEmpty()) println("  problems: ${problems.joinToString("; ")}")
        }
        println()
    }

    @Test
    fun dump() {
        val name = System.getProperty("shot").orEmpty()
        if (name.isNotEmpty()) {
            val file = resolve(name)
            if (file == null) {
                println("no such capture: $name (looked in ${Fixtures.root}, ${Fixtures.referencesDir})")
                return
            }
            dump(file)
            return
        }
        val refs = Fixtures.references
        println("no -Pshot given; dumping ${refs.size} reference capture(s) in ${Fixtures.referencesDir}")
        refs.forEach { dump(it.file) }
    }

    companion object {
        @JvmStatic
        @BeforeClass
        fun loadNativeLibrary() = Fixtures.loadNativeLibrary()
    }
}
