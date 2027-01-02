package de.richmarkdown.markdown;

import com.gluonhq.richtextarea.model.TableDecoration;
import javafx.scene.text.TextAlignment;
import java.util.Objects;

/** Keeps the workbook attached to its paragraph through document snapshots and undo. */
public final class CalculationDecoration extends TableDecoration {
    private static final String PREFIX = "<!-- richcalcarea:v1 ";
    private static final String SUFFIX = " -->";
    private final String data;

    public CalculationDecoration(TextAlignment[][] alignment, String data) {
        super(alignment.length, alignment[0].length, alignment);
        this.data = Objects.requireNonNull(data);
    }

    public String data() { return data; }

    static String comment(String data) { return PREFIX + data + SUFFIX; }

    static String readComment(String line) {
        if (!line.startsWith(PREFIX) || !line.endsWith(SUFFIX)) return null;
        String data = line.substring(PREFIX.length(), line.length() - SUFFIX.length());
        return data.length() <= 16_777_216 && data.matches("[A-Za-z0-9+/=]+") ? data : null;
    }

    @Override public boolean equals(Object other) {
        return super.equals(other) && data.equals(((CalculationDecoration) other).data);
    }

    @Override public int hashCode() { return Objects.hash(super.hashCode(), data); }
}
