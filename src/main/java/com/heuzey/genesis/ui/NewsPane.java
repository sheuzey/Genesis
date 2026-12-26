package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.chart.NewsSetup;
import com.heuzey.genesis.chart.PaneSetup;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.feed.Headline.Kind;
import com.heuzey.genesis.feed.NewsFeed;
import com.heuzey.genesis.feed.NewsList;
import javafx.geometry.Insets;
import javafx.scene.Cursor;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.CustomMenuItem;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuButton;
import javafx.scene.control.TextArea;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.net.URI;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** The news of the window's stock, newest first. A click on a headline opens its story here. */
final class NewsPane extends DockedPane {

    /** The first headlines come all at once. */
    private static final long DRAW_EVERY = 250_000_000L;
    private static final double TIME_WIDTH = 46;

    /** How to write a time, in New York like on the tape: with the day if it was before today, and the year if before this one. */
    private enum Age {
        TODAY("HH:mm", "", "HH:mm"),
        THIS_YEAR("MMM d", "HH:mm  ", "MMM d HH:mm"),
        OLDER("MMM d", "yyyy  HH:mm  ", "MMM d, yyyy HH:mm");

        /** Before the headline. */
        private final DateTimeFormatter first;
        /** Whatever that leaves out, below the headline. */
        private final DateTimeFormatter rest;
        private final DateTimeFormatter whole;

        Age(String first, String rest, String whole) {
            this.first = DateTimeFormatter.ofPattern(first, Locale.US);
            this.rest = DateTimeFormatter.ofPattern(rest, Locale.US);
            this.whole = DateTimeFormatter.ofPattern(whole, Locale.US);
        }

        static Age of(ZonedDateTime t) {
            LocalDate today = LocalDate.now(FeedInfo.MARKET);
            return t.toLocalDate().equals(today) ? TODAY : t.getYear() == today.getYear() ? THIS_YEAR : OLDER;
        }
    }

    /** One headline with its time and source. */
    private final class Row extends ListCell<Headline> {
        private final Label time = new Label();
        private final Label title = new Label();
        private final Label source = new Label();
        private final Label more = new Label("›");
        private final HBox line = new HBox(10, time, new VBox(2, title, source), more);

        Row() {
            rows.add(this);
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
                ZonedDateTime at = h.time().atZone(FeedInfo.MARKET);
                Age age = Age.of(at);
                time.setText(at.format(age.first));
                title.setText(h.title());
                source.setText(at.format(age.rest) + sourceOf(h));
                more.setVisible(opens);
            }
        }
    }

    private final NewsFeed feed;
    private NewsSetup setup;
    private final Label status = new Label();
    private final Label message = new Label();
    private final ListView<Headline> list = new ListView<>();
    /** All that the list has made. It uses each again and again, so there are only as many as fit on the screen. */
    private final List<Row> rows = new ArrayList<>();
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

    NewsPane(NewsSetup setup, NewsFeed feed, Consumer<DockedPane> expand, Consumer<DockedPane> close, Consumer<URI> browser) {
        super("the news", expand, close);
        this.setup = setup;
        this.feed = feed;
        Label name = new Label("News");
        name.setStyle("-fx-font-weight: bold;" + Look.textFill(Look.TEXT));
        status.setStyle("-fx-font-size: 11;" + Look.textFill(Look.MUTED));
        header(name, menu(), status);

        // Typing belongs to the symbol and quantity boxes.
        list.setFocusTraversable(false);
        list.setCellFactory(l -> new Row());
        list.setStyle("-fx-background-color: transparent; -fx-border-width: 0; -fx-background-insets: 0; -fx-padding: 0;");
        message.setWrapText(true);
        message.setMouseTransparent(true);
        message.setStyle(Look.textFill(Look.MUTED));
        message.setPadding(new Insets(12));
        list.setMinSize(0, 0);
        list.setPrefSize(100, 100);
        story = story(browser);
        setCenter(new StackPane(list, message, story));
        showList();
    }

    private VBox story(Consumer<URI> browser) {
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
        storyText.setMinSize(0, 0);
        storyText.setPrefSize(100, 100);
        VBox story = new VBox(8, back, storyTitle, storySource, page, storyText);
        story.setPadding(new Insets(4, 12, 8, 12));
        // The story is above the list, and hides it.
        story.setStyle("-fx-background-color: " + Look.BACKGROUND + ";");
        return story;
    }

    @Override
    PaneSetup setup() {
        return setup;
    }

    /** Which kinds to list. It stays open for the next click. */
    private MenuButton menu() {
        MenuButton menu = new MenuButton("Show");
        Look.menu(menu);
        Map<Kind, String> names = new EnumMap<>(Map.of(Kind.ARTICLE, "Articles", Kind.RELEASE, "Press releases",
                Kind.FILING, "SEC filings", Kind.MINOR, "Insider trades and routine filings"));
        names.forEach((kind, text) -> {
            CheckBox box = new CheckBox(text);
            box.setSelected(setup.kinds().contains(kind));
            box.setOnAction(e -> {
                Set<Kind> kinds = new HashSet<>(setup.kinds());
                if (!kinds.remove(kind)) {
                    kinds.add(kind);
                }
                setup = new NewsSetup(Set.copyOf(kinds));
                drawn = -1;
                nextDraw = 0;
                list.scrollTo(0);
            });
            menu.getItems().add(new CustomMenuItem(box, false));
        });
        return menu;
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
        ZonedDateTime at = h.time().atZone(FeedInfo.MARKET);
        storySource.setText(at.format(Age.of(at).whole) + " ET   " + sourceOf(h)
                + (h.symbols().size() < 2 ? "" : "   " + String.join(", ", h.symbols())));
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
        // Read the version first: a headline that lands during this is then drawn the next time.
        long version = news == null ? 0 : news.version();
        LocalDate today = LocalDate.now(FeedInfo.MARKET);
        boolean nothingNew = version == drawn && today.equals(day);
        // As long as the end is near, because the next ones can all be of other kinds.
        if (news != null && nothingNew && isNearEnd()) {
            Set<Kind> ending = news.ending(setup.kinds());
            if (!ending.isEmpty()) {
                feed.more(symbol, ending);
            }
        }
        if (nothingNew) {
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
            list.getItems().setAll(news.newestFirst(setup.kinds()));
        }
        describe(news == null ? null : news.state());
    }

    /** Whether the user has come close to the oldest headline. */
    private boolean isNearEnd() {
        int size = list.getItems().size();
        return size == 0 || rows.stream().anyMatch(r -> r.isVisible() && !r.isEmpty() && r.getIndex() >= size - 10);
    }

    /** In the middle while there is nothing else to see, and otherwise beside the name. */
    private void describe(FeedEvent.State state) {
        boolean empty = list.getItems().isEmpty();
        message.setText(whyEmpty(state));
        message.setVisible(empty);
        status.setText(empty || state == null || state.status() == FeedEvent.Status.LIVE ? ""
                : state.status() == FeedEvent.Status.FAILED ? "some are missing: " + state.detail() : "reconnecting");
    }

    private String whyEmpty(FeedEvent.State state) {
        if (symbol == null) {
            return Look.NO_SYMBOL;
        }
        if (setup.kinds().isEmpty()) {
            return "Choose what to list under Show";
        }
        return switch (state == null ? FeedEvent.Status.CONNECTING : state.status()) {
            case CONNECTING -> "Connecting to the news";
            case LIVE -> (setup.kinds().equals(Kind.ALL) ? "No news for " : "Nothing of the chosen kinds for ") + symbol
                    + (state.detail().isEmpty() ? "" : ". " + state.detail());
            case FAILED -> "No news: " + state.detail();
            default -> "No news yet, trying again: " + state.detail();
        };
    }

    private static String sourceOf(Headline h) {
        return h.source() + (h.kind() == Kind.RELEASE ? "  Press release" : "");
    }
}
