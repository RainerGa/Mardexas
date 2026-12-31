package de.richmarkdown.ui.dialogs;

import de.richmarkdown.FxTestUtil;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.TextArea;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CodeAssistantDialogTest {
    @BeforeAll static void fx() throws Exception { FxTestUtil.startToolkit(); }
    @Test void dialogEmitsStandardCodeFenceAndCancelReturnsNothing() {
        FxTestUtil.runAndWait(() -> {
            Stage owner = new Stage(); owner.setScene(new Scene(new StackPane()));
            var dialog = new CodeAssistantDialog(owner, "return 1;");
            var language = (ComboBox<?>) dialog.getDialogPane().lookup("#code-language");
            language.getEditor().setText("java");
            assertEquals("```java\nreturn 1;\n```", dialog.getResultConverter().call(ButtonType.OK));
            assertNull(dialog.getResultConverter().call(ButtonType.CANCEL));
            assertEquals("return 1;", ((TextArea) dialog.getDialogPane().lookup("#code-content")).getText());
            for (var type : dialog.getDialogPane().getButtonTypes()) assertNotNull(((Button) dialog.getDialogPane().lookupButton(type)).getTooltip());
        });
    }

    @Test void codeActionsPreserveTextAndRejectInvalidLanguageBeforeClosing() {
        FxTestUtil.runAndWait(() -> {
            var owner = new Stage();
            owner.setScene(new Scene(new StackPane()));
            var dialog = new CodeAssistantDialog(owner, null);
            var pane = dialog.getDialogPane();
            var code = (TextArea) pane.lookup("#code-content");
            assertEquals("", code.getText());
            code.setText("return 1;");
            var body = (javafx.scene.layout.VBox) pane.getContent();
            var actions = (javafx.scene.layout.HBox) body.getChildren().get(1);
            ((Button) actions.getChildren().get(0)).fire();
            assertEquals("    return 1;", code.getText());
            ((Button) actions.getChildren().get(3)).fire();
            assertEquals("\treturn 1;", code.getText());
            ((Button) actions.getChildren().get(2)).fire();
            assertEquals("    return 1;", code.getText());
            ((Button) actions.getChildren().get(1)).fire();
            assertEquals("return 1;", code.getText());
            var language = (ComboBox<?>) pane.lookup("#code-language");
            language.getEditor().setText("java");
            var highlight = (Button) actions.getChildren().get(4);
            var preview = (javafx.scene.text.TextFlow) ((javafx.scene.control.ScrollPane) body.getChildren().get(3)).getContent();
            code.setText("return 1; // comment\nString s = \"text\";");
            highlight.fire();
            assertTrue(preview.getChildren().size() > 1);
            assertEquals(code.getText(), String.join("", preview.getChildren().stream()
                    .map(node -> ((javafx.scene.text.Text) node).getText()).toList()));
            code.setText("a".repeat(32_769));
            highlight.fire();
            assertEquals(1, preview.getChildren().size());
            language.getEditor().setText("x".repeat(121));
            ((Button) pane.lookupButton(ButtonType.OK)).fire();
            assertTrue(((javafx.scene.control.Label) body.getChildren().get(4)).getText().contains("Codesprache"));
        });
    }
}
