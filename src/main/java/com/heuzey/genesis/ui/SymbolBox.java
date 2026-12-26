package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.feed.SymbolContext;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;

/** Where the user types the symbol of a window. */
final class SymbolBox extends TextField {

    SymbolBox(SymbolContext context) {
        setPromptText("Symbol");
        setPrefColumnCount(8);
        setOnAction(e -> pseudoClassStateChanged(Styles.STATE_DANGER, !context.load(getText())));
        // Tab loads like Return, then moves on to the quantity. It does not reload a symbol that is already there.
        addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            boolean changed = !getText().strip().equalsIgnoreCase(context.symbol().orElse(""));
            if (e.getCode() == KeyCode.TAB && !e.isShiftDown() && changed && !context.load(getText())) {
                pseudoClassStateChanged(Styles.STATE_DANGER, true);
                e.consume();
            }
        });
        // An empty box must never stand next to a ladder that still trades the old symbol.
        textProperty().addListener((o, before, now) -> {
            pseudoClassStateChanged(Styles.STATE_DANGER, false);
            if (now.isBlank()) {
                context.load("");
            }
        });
        context.onChange(s -> {
            if (s != null) {
                setText(s);
                selectAll();
            }
        });
    }
}
