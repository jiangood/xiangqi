package com.happy.xiangqi.vision;

import java.util.List;
import java.util.Map;

/**
 * Supplies the piece templates to {@link BoardRecogniser}.
 *
 * <p>Kept separate so the recognition algorithm stays free of Android and can be run
 * against the real templates on a plain JVM.
 */
public interface TemplateSource {

    /** Piece code (e.g. {@code r_ju}) -> template file names, in manifest order. */
    Map<String, List<String>> manifest();

    /** Raw PNG bytes for one template file name. */
    byte[] read(String name);
}
