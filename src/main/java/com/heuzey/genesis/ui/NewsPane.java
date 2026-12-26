package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.chart.NewsSetup;
import com.heuzey.genesis.chart.PaneSetup;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.feed.NewsFeed;
import com.heuzey.genesis.feed.NewsList;
import javafx.geometry.Insets;
import javafx.scene.Cursor;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.function.Consumer;

/** The news of the window's stock, newest first. A click on a headline opens its story here. */
final class NewsPane extends DockedPane {

    /** The first headlines come all at once. */
    private static final long DRAW_EVERY = 250_000_000L;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.US);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MMM d", Locale.US);
    private static final DateTimeFormatter YEAR = DateTimeFormatter.ofPattern("yyyy", Locale.US);
    private static final double TIME_WIDTH = 46;

    /** One headline with its time and source. */
    private final class Row extends ListCell<Headline> {
        private final Label time = new Label();
        private final Label title = new Label();
        private final Label source = new Label();
        private final Label more = new Label("›");
        private final HBox line = new HBox(10, time, new VBox(2, title, source), more);

        Row() {
            time.setStyle("-fx-font-family: Menlo; -fx-font-size: 12;" + Look.textFill(Look.MUTED));
            time.setPadding(new Insets(1, 0, 0, 0));
            time.setMinWidth(TIME_WIDTH);
            title.setWrapText(true);
            title.setMinHeight(Region.USE_PREF_SIZE);
            title.setStyle(Look.textFill(Look.TEXT));
            source.setStyle("-fx-font-size: 11;" + Look.textFill(Look.MUTED));
            more.setStyle("-fx-font-size: 16;" + Look.textFill(Look.MUTED));
            more.setMinWidth(Region.USE_PREF_SIZE);
            HBox.setHgrow(line.getChildren().get(1), Priority.ALWAYS);
            // Otherwise the longest headline decides the width, and none of them wraps.
            setPrefWidth(0);
            setPadding(new Insets(7, 10, 7, 12));
            setOnMouseClicked(e -> {
                if (e.getButton() == MouseButton.PRIMARY && !isEmpty() && getItem().hasMore()) {
                    open(getItem());
                }
            });
        }

        /** The usual sum forgets the padding when it works out how a headline wraps, so long ones got a line too few. */
        @Override
        protected double computePrefHeight(double width) {
            double available = (width < 0 ? getWidth() : width) - snappedLeftInset() - snappedRightInset();
            return isEmpty() || available <= 0 ? super.computePrefHeight(width)
                    : snappedTopInset() + snapSizeY(line.prefHeight(available)) + snappedBottomInset();
        }

        @Override
        protected void updateItem(Headline h, boolean empty) {
            super.updateItem(h, empty);
            boolean opens = !empty && h.hasMore();
            setCursor(opens ? Cursor.HAND : Cursor.DEFAULT);
            // Stripes and the selection of a normal list would only distract here.
            setStyle("-fx-background-color: transparent;" + (empty ? "" : "-fx-border-color: transparent transparent " + Look.LINE + " transparent;"));
            setGraphic(empty ? null : line);
            if (!empty) {
                boolean today = isToday(h.time());
                time.setText(at(h.time(), today ? TIME : DAY));
                title.setText(h.title());
                source.setText((today ? "" : (isThisYear(h.time()) ? "" : at(h.time(), YEAR) + "  ") + at(h.time(), TIME) + "  ") + h.source());
                more.setVisible(opens);
                nearEnd |= getIndex() >= getListView().getItems().size() - 10;
            }
        }
    }

    private final NewsFeed feed;
    private final Label status = new Label();
    private final Label message = new Label();
    private final ListView<Headline> list = new ListView<>();
    private final Label storyTitle = new Label();
    private final Label storySource = new Label();
    private final TextArea storyText = new TextArea();
    private final Hyperlink page = new Hyperlink("Open in browser");
    private final VBox story;

    private String symbol;
    /** Null without a symbol. */
    private NewsList news;
    private long drawn = -1;
    /** Headlines from before today show their day. */
    private LocalDate day;
    private long nextDraw;
    /** Whether the user has come close to the oldest headline. */
    private boolean nearEnd;

    NewsPane(NewsFeed feed, Consumer<DockedPane> expand, Consumer<DockedPane> close, Consumer<URI> browser) {
        super("the news", expand, close);
        this.feed = feed;
        Label name = new Label("News");
        name.setStyle("-fx-font-weight: bold;" + Look.textFill(Look.TEXT));
        status.setStyle("-fx-font-size: 11;" + Look.textFill(Look.MUTED));
        header(name, status);

        // Typing belongs to the symbol and quantity boxes.
        list.setFocusTraversable(false);
        list.setCellFactory(l -> new Row());
        list.setStyle("-fx-background-color: transparent; -fx-border-width: 0; -fx-background-insets: 0; -fx-padding: 0;");
        message.setWrapText(true);
        message.setMouseTransparent(true);
        message.setStyle(Look.textFill(Look.MUTED));
        message.setPadding(new Insets(12));

        Button back = new Button("‹ All news");
        Look.small(back);
        back.setOnAction(e -> showList());
        storyTitle.setWrapText(true);
        storyTitle.setMinHeight(Region.USE_PREF_SIZE);
        storyTitle.getStyleClass().add(Styles.TITLE_4);
        storySource.setWrapText(true);
        storySource.setStyle("-fx-font-size: 11;" + Look.textFill(Look.MUTED));
        storyText.setEditable(false);
        storyText.setWrapText(true);
        storyText.setFocusTraversable(false);
        storyText.setStyle("-fx-background-color: transparent; -fx-border-width: 0; -fx-background-insets: 0; -fx-padding: 0;" + Look.textFill(Look.TEXT));
        VBox.setVgrow(storyText, Priority.ALWAYS);
        // It keeps a gap around its text, which would otherwise start further right than the title.
        VBox.setMargin(storyText, new Insets(0, -12, 0, -12));
        page.setFocusTraversable(false);
        page.setPadding(Insets.EMPTY);
        page.setMinHeight(Region.USE_PREF_SIZE);
        page.managedProperty().bind(page.visibleProperty());
        page.setOnAction(e -> {
            page.setVisited(false);
            browser.accept((URI) page.getUserData());
        });
        story = new VBox(8, back, storyTitle, storySource, page, storyText);
        story.setPadding(new Insets(4, 12, 8, 12));
        // The story is above the list, and hides it.
        story.setStyle("-fx-background-color: " + Look.BACKGROUND + ";");
        list.setMinSize(0, 0);
        list.setPrefSize(100, 100);
        storyText.setMinSize(0, 0);
        storyText.setPrefSize(100, 100);
        setCenter(new StackPane(list, message, story));
        showList();
    }

    @Override
    PaneSetup setup() {
        return new NewsSetup();
    }

    /** @param newSymbol null to show nothing */
    void show(String newSymbol) {
        NewsList old = news;
        symbol = newSymbol;
        news = null;
        if (symbol != null) {
            news = new NewsList();
            feed.subscribe(symbol, news);
        }
        if (old != null) {
            feed.unsubscribe(old);
        }
        showList();
        list.scrollTo(0);
        drawn = -1;
        nextDraw = 0;
    }

    @Override
    void close() {
        show(null);
    }

    private void open(Headline h) {
        storyTitle.setText(h.title());
        storySource.setText((isToday(h.time()) ? "" : at(h.time(), DAY) + (isThisYear(h.time()) ? " " : ", " + at(h.time(), YEAR) + " ")) + at(h.time(), TIME) + " ET   " + h.source() + (h.symbols().size() < 2 ? "" : "   " + String.join(", ", h.symbols())));
        page.setUserData(h.link());
        page.setVisible(h.link() != null);
        storyText.setText(h.story());
        storyText.setScrollTop(0);
        story.setVisible(true);
        list.setVisible(false);
    }

    private void showList() {
        story.setVisible(false);
        list.setVisible(true);
    }

    /** Runs once per screen refresh. Draws only what is new. */
    void frame(long now) {
        if (now < nextDraw) {
            return;
        }
        nextDraw = now + DRAW_EVERY;
        if (nearEnd && news != null) {
            feed.more(symbol);
        }
        nearEnd = false;
        // Read the version first: a headline that lands during this is then drawn the next time.
        long version = news == null ? 0 : news.version();
        LocalDate today = LocalDate.now(FeedInfo.MARKET);
        if (version == drawn && today.equals(day)) {
            return;
        }
        drawn = version;
        if (!today.equals(day)) {
            day = today;
            list.refresh();
        }
        if (news == null) {
            list.getItems().clear();
        } else {
            list.getItems().setAll(news.newestFirst());
        }
        describe(news == null ? null : news.state());
    }

    /** In the middle while there is nothing else to see, and otherwise beside the name. */
    private void describe(FeedEvent.State state) {
        boolean live = state != null && state.status() == FeedEvent.Status.LIVE;
        String text = symbol == null ? Look.NO_SYMBOL : live ? "No news for " + symbol
                : state == null || state.status() == FeedEvent.Status.CONNECTING ? "Connecting to the news"
                : (state.status() == FeedEvent.Status.FAILED ? "No news: " : "No news yet, trying again: ") + state.detail();
        boolean empty = list.getItems().isEmpty();
        message.setText(text);
        message.setVisible(empty);
        status.setText(empty || live ? "" : state != null && state.status() == FeedEvent.Status.FAILED ? "some are missing: " + state.detail() : "reconnecting");
    }

    private static boolean isToday(Instant t) {
        return t.atZone(FeedInfo.MARKET).toLocalDate().equals(LocalDate.now(FeedInfo.MARKET));
    }

    private static boolean isThisYear(Instant t) {
        return t.atZone(FeedInfo.MARKET).getYear() == LocalDate.now(FeedInfo.MARKET).getYear();
    }

    /** New York time, like the tape. */
    private static String at(Instant t, DateTimeFormatter format) {
        return t.atZone(FeedInfo.MARKET).format(format);
    }
}
