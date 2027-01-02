package de.richmarkdown.features.tables;

import com.gluonhq.richtextarea.RichTextArea;
import com.gluonhq.richtextarea.RichTextAreaSkin;
import de.richmarkdown.ui.CommandIcons;
import de.richmarkdown.ui.FeatureUi;
import javafx.scene.control.Button;
import javafx.scene.input.MouseEvent;
import java.util.function.IntConsumer;

/** Create the table action before RichTextArea measures the paragraph. */
final class TableCalculationButtons {
    private static final double SIZE = 24;

    TableCalculationButtons(RichTextArea control, IntConsumer open) {
        control.setTableGraphicFactory(start -> {
            String label = FeatureUi.text("Tabelle in RichCalcArea öffnen", "Open table in RichCalcArea");
            Button button = FeatureUi.button("", label, () -> {
                if (control.getSkin() instanceof RichTextAreaSkin skin) {
                    open.accept(skin.getViewModel().getTextBuffer().getExportedPosition(start));
                }
            });
            button.setGraphic(CommandIcons.create("table.openCalculation", 16));
            button.getStyleClass().add("table-calculation-button");
            button.setFocusTraversable(false);
            button.setStyle("-fx-padding: 3;");
            button.setMinSize(SIZE, SIZE);
            button.setPrefSize(SIZE, SIZE);
            button.setMaxSize(SIZE, SIZE);
            button.addEventHandler(MouseEvent.ANY, MouseEvent::consume);
            return button;
        });
    }
}
