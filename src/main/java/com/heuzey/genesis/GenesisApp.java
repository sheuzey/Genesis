package com.heuzey.genesis;

import atlantafx.base.theme.PrimerDark;
import atlantafx.base.theme.Styles;
import javafx.application.Application;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

/** Entry point. An empty window until the milestones in PLAN.md fill it. */
public class GenesisApp extends Application {

    @Override
    public void start(Stage stage) {
        Application.setUserAgentStylesheet(new PrimerDark().getUserAgentStylesheet());

        Label title = new Label("Genesis");
        title.getStyleClass().add(Styles.TITLE_1);
        Label status = new Label("Not connected");
        status.getStyleClass().add(Styles.TEXT_MUTED);

        VBox root = new VBox(8, title, status);
        root.setAlignment(Pos.CENTER);

        stage.setTitle("Genesis");
        stage.setScene(new Scene(root, 900, 700));
        stage.show();
    }

    public static void main(String[] args) {
        launch(args);
    }
}
