package verify;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.File;
import java.util.List;

/**
 * Scratch: dump the reading for a single named capture, to eyeball a misread.
 *
 * <p>{@code -Pshot=} accepts a path relative to the repository root, a name under
 * {@code app/src/test/resources/val}, or a bare filename.
 */
public class SingleShotTest {

    private File resolve(String name) {
        List<File> candidates = java.util.Arrays.asList(
                new File(Fixtures.root(), name),
                new File(Fixtures.valDir(), name),
                new File(Fixtures.imagesDir(), name)
        );
        for (File candidate : candidates) {
            if (candidate.isFile()) {
                return candidate;
            }
        }
        return Fixtures.findByName(Fixtures.root(), name);
    }

    private void printReading(File file) {
        System.out.println("=== " + file.getName() + "  (" + file.length() + " bytes) ===");
        for (boolean flipped : new boolean[]{false, true}) {
            Fixtures.Reference ref = Fixtures.readCapture(file, Fixtures.recogniser(), flipped);
            String label = flipped ? "red-at-top" : "red-at-bottom";
            System.out.println(label + "  " + ref.width + "x" + ref.height);
            System.out.println(String.format(
                    "  geometry originX=%.1f originY=%.1f stepX=%.2f stepY=%.2f",
                    ref.reading.geometry.originX, ref.reading.geometry.originY,
                    ref.reading.geometry.stepX, ref.reading.geometry.stepY));
            System.out.println("  score " + String.format("%.3f", ref.reading.confidence)
                    + "  ambiguous " + ref.reading.ambiguous.size()
                    + "  confinement " + Fixtures.homeRanksValid(ref.reading.toFen()));
            System.out.println("  " + ref.reading.toFen().split(" ")[0]);
            System.out.print(Fixtures.grid(ref.reading));
            com.happy.xiangqi.vision.CellReading narrow = null;
            for (com.happy.xiangqi.vision.CellReading c : ref.reading.cells) {
                if (c.code != null && (narrow == null || c.margin < narrow.margin)) {
                    narrow = c;
                }
            }
            if (narrow != null) {
                System.out.println("  narrowest: " + narrow.code + " file " + narrow.file
                        + " rank " + narrow.rank
                        + String.format(" score=%.3f margin=%.3f", narrow.score, narrow.margin));
            }
            List<String> problems = Fixtures.problems(ref.reading);
            if (!problems.isEmpty()) {
                System.out.println("  problems: " + problems);
            }
        }
        System.out.println();
    }

    @Test
    public void dumpsTheRequestedCapture() {
        String name = System.getProperty("shot", "");
        if (name != null && !name.isEmpty()) {
            File file = resolve(name);
            if (file == null) {
                System.out.println("no such capture: " + name + " (looked in " + Fixtures.root()
                        + ", " + Fixtures.valDir() + ")");
                return;
            }
            printReading(file);
            return;
        }
        List<Fixtures.Reference> refs = Fixtures.references();
        System.out.println("no -Pshot given; dumping " + refs.size() + " reference capture(s) in "
                + Fixtures.valDir());
        for (Fixtures.Reference ref : refs) {
            printReading(ref.file);
        }
    }

    @BeforeClass
    public static void loadNativeLibrary() {
        Fixtures.loadNativeLibrary();
    }
}
