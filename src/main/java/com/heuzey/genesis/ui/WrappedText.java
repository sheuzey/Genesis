package com.heuzey.genesis.ui;

import javafx.geometry.VPos;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.Text;
import javafx.scene.text.TextAlignment;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToDoubleFunction;

/** Messages in the middle of a canvas, split over as many lines as the width needs. */
final class WrappedText {

    private static final Font FONT = Font.font("System", 14);
    private static final double LINE = 20;

    private WrappedText() {
    }

    /** @param shade painted behind the text, across the whole width */
    static void draw(GraphicsContext g, String message, Color color, Color shade, double width, double height) {
        Text ruler = new Text();
        ruler.setFont(FONT);
        List<String> lines = split(message, width - 28, s -> {
            ruler.setText(s);
            return ruler.getLayoutBounds().getWidth();
        });
        double tall = lines.size() * LINE + 28;
        g.setFill(shade);
        g.fillRect(0, (height - tall) / 2, width, tall);
        g.setFont(FONT);
        g.setFill(color);
        g.setTextAlign(TextAlignment.CENTER);
        g.setTextBaseline(VPos.CENTER);
        for (int i = 0; i < lines.size(); i++) {
            g.fillText(lines.get(i), width / 2, height / 2 + (i - (lines.size() - 1) / 2.0) * LINE, width - 28);
        }
    }

    static List<String> split(String message, double most, ToDoubleFunction<String> width) {
        List<String> lines = new ArrayList<>();
        String line = "";
        for (String word : message.split(" ")) {
            String longer = line.isEmpty() ? word : line + " " + word;
            if (!line.isEmpty() && width.applyAsDouble(longer) > most) {
                lines.add(line);
                line = word;
            } else {
                line = longer;
            }
        }
        lines.add(line);
        return lines;
    }
}
