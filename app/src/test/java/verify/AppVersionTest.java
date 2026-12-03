package verify;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.happy.xiangqi.core.AppVersion;

import org.junit.Test;

/**
 * The update dialog only appears when the release tag really is ahead of the installed
 * {@code versionName}. A bad comparison either nags on every launch or hides a real update, so
 * the edge cases (v prefix, extra zero segments, suffixes, junk) are pinned here.
 */
public class AppVersionTest {

    @Test
    public void aLaterReleaseIsNewer() {
        assertTrue(AppVersion.isNewer("v1.0.36", "1.0.35"));
        assertTrue(AppVersion.isNewer("1.0.36", "1.0.35"));
        assertTrue(AppVersion.isNewer("v1.1", "1.0.99"));
        assertTrue(AppVersion.isNewer("2.0.0", "1.99.99"));
    }

    @Test
    public void theSameReleaseIsNotNewer() {
        assertFalse(AppVersion.isNewer("v1.0.35", "1.0.35"));
        assertFalse(AppVersion.isNewer("1.0.35", "v1.0.35"));
        assertFalse(AppVersion.isNewer("1.0", "1.0.0"));
        assertFalse(AppVersion.isNewer("1.0.35.0", "1.0.35"));
    }

    @Test
    public void anOlderReleaseIsNotNewer() {
        assertFalse(AppVersion.isNewer("v1.0.34", "1.0.35"));
        assertFalse(AppVersion.isNewer("1.0.9", "1.0.35"));
    }

    @Test
    public void aSuffixDoesNotChangeTheNumericOrder() {
        assertTrue(AppVersion.isNewer("1.0.36-beta.1", "1.0.35"));
        assertFalse(AppVersion.isNewer("1.0.35-beta.1", "1.0.35"));
    }

    @Test
    public void junkNeverLooksNewer() {
        assertFalse(AppVersion.isNewer(null, "1.0.35"));
        assertFalse(AppVersion.isNewer("", "1.0.35"));
        assertFalse(AppVersion.isNewer("latest", "1.0.35"));
    }

    @Test
    public void normalizeDropsTheTagPrefix() {
        assertEquals("1.0.35", AppVersion.normalize(" v1.0.35 "));
        assertEquals("1.0.35", AppVersion.normalize("V1.0.35"));
        assertEquals("", AppVersion.normalize(null));
    }
}
