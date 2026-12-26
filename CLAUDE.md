# Genesis

JavaFX desktop app for trading US stocks through Schwab: charts, news, a price ladder and Time & Sales in one window.

**Read `PLAN.md` in full before starting any milestone.** It is the spec. If this file and `PLAN.md` disagree, `PLAN.md` wins; point out the difference.

## Ground rules (PLAN.md section 2)

- **Never send a live order.** All development and tests use the simulated gateway. Only Steve switches the app to LIVE, by hand, in the running app.
- Never print, log or commit API keys, secrets, tokens or account numbers.
- Work one milestone at a time. Stop at each "Done when" and wait for Steve.
- Milestone 1's gate was lifted by Steve on 2026-12-22, so ladder work may go ahead. The live measurements are still to be taken.
- Anything marked **VERIFY** comes from open-source clients, not Schwab's own docs. Check it against the developer portal or live data and update `PLAN.md`.
- Use `BigDecimal` or integer ticks for prices. Never `double`.

## Stack

- Java 25 LTS, set as the Gradle toolchain. Gradle downloads it if it is missing.
- JavaFX 27 for the UI, with the AtlantaFX 3 `PrimerDark` theme. AtlantaFX 3 needs Java 25 and brings JavaFX 27 with it, so the version in `build.gradle` cannot be older.
- Gradle 9.9.4 through the wrapper, JUnit 6 for tests.
- ZGC, with its settings and the reasons for them in `build.gradle`. Changing `SoftMaxHeapSize` needs a run of several busy replay windows past 4 minutes: too small a target multiplies the CPU use.
- Do not add JFoenix (unmaintained, crashes on current JavaFX).

## Commands

Gradle itself needs an installed JDK 17 or later to start. If `JAVA_HOME` points to a missing JDK, `gradlew` stops with an error, so set it first:

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
./gradlew build    # compile, test and package
./gradlew run      # launch the app on Alpaca's IEX feed
./gradlew run --args='--feed=replay --debug'   # made-up market, 5,000 trades in one second every 10 s
./gradlew run --args='--feed=replay --time=08:30'  # the same, starting in pre-market
./gradlew run --args='--view-only'             # real Schwab position and orders, no order entry
./gradlew run --args='--feed=test'             # Alpaca's test stream, needs Alpaca keys
./gradlew test     # run the tests
./measure news SYMBOL                          # lists the news from Alpaca and Schwab; Steve runs this
./measure preview SYMBOL PRICE                 # real Schwab checks orders without placing them; Steve runs this
./gradlew jlink    # standalone app in build/image; start it with build/image/bin/Genesis
./gradlew jpackageImage  # the Mac app, in build/jpackage
./gradlew installApp     # the same, copied to the Applications folder by packaging/install
```

`./measure` is the milestone 1 console tool. Run it on its own to see its commands. `preview`, `news` and `run` ask for a missing symbol or price. The IntelliJ run configurations in `.run` start them. It needs a real terminal for `keys` and `login`.

## Code layout

- `net`: JSON mapper and a WebSocket that stamps arrival times
- `secrets`: `SecretStore` and `KeychainSecretStore`, for both providers. The Keychain service and item names must stay as they are, or stored keys are lost.
- `schwab`: login, GET-only REST client, stream, depth feed, news, account feed, and `SchwabGateway`, the only class that can send real orders
- `alpaca`: trade and quote stream, and `AlpacaRest` for its archive of older minute candles (`AlpacaPrices`) and news (`AlpacaNews`)
- `feed`: the `TradeFeed`, `DepthFeed`, `NewsFeed` and `AccountFeed` interfaces, the newest market and account state, reconnecting, whole-number prices (`Px`), feed hours, the active symbol, the replay feed
- `tape`: Time & Sales data with no UI code. `TapeModel` keeps the last 4 minutes of trades (`HISTORY` in `TapePane`).
- `ladder`: ladder state with no UI code: which price each row shows, depth added up across books, profit
- `chart`: the data of the charts, with no UI code. `Candles` (one per window, shared by its charts) joins the price history, live quotes and finished minutes from the feed. `Indicators` works out the studies, `Dock` is the layout, `Drawings` holds the user's price levels and lines by stock and saves each change to `drawings.json` (the ladder shows the levels too, in the same color: `Look.DRAWN` and `DRAWN` in `chart.js`), `Timeline` turns a time into a place among the candles and back. Averages may be `double` here, because they are only drawn. Where the history comes from is behind `PriceHistory` in `feed`.
- `orders`: sessions, order rules, the simulated broker and `OrderManager`, with no UI code. Every order goes through `OrderRules`, then `OrderManager.transmit`, the only place that sends new ones. Each window has its own `OrderManager`; what they must share (request limit, orders on their way or without an answer) is in one `OrderDesk` per broker. A cancel is never skipped: an order the broker has not answered about yet is cancelled on arrival (`OrderDesk.cancelOnArrival`), except the closing order of Flatten.
- `ui`: views. `LadderWindows` holds every open `LadderWindow`, and its one `AnimationTimer` drives all drawing; feed threads never touch the UI. `SavedWindows` stores the set in `~/Library/Application Support/Genesis/windows.json`. `LadderPane` holds the ladder and its mouse handling; the parts around it are `TitleBar`, `OrderBar`, `QuickBar`, `MessageBar` and `PositionStrip`. `OrderTicket` (no drawing) decides whether a click asks first or sends, and is the only place in a window that knows which broker it trades with. `ChartArea` holds the charts and the news of a window and their docking (one can fill the window: it then lies over the other views, which keep running but do not draw). Every view in it is a `DockedPane`: `ChartPane` is one chart, `StudyMenu` its studies, `NewsPane` the news. What is saved of each is a `PaneSetup` in `chart`. Shared colors, badges and small buttons are in `Look`; the ladder and tape drawings share `RowCanvas`.
- `connections`: `Connections`, one for all windows: which keys and login are there, how both connections are doing, and reconnecting after a change. No UI code. `ConnectionsButton` and `ConnectionsWindow` in `ui` show it. The login itself is `SchwabLogin`. Never show or log a key, a token, the authorize address or a pasted address.
- `measure`: the console tool. Results go to `docs/feed-measurements.md`; raw messages go to `local/captures/`, which git ignores.

The charts are TradingView's Lightweight Charts in a web view (`chart.html`, `chart.js` and the unchanged library in `src/main/resources`). They load nothing from the internet, and the logo must stay. JavaFX runs a web view on its only UI thread, so while a chart draws, the ladder waits. Keep that short: work out candles and studies on another thread (`ChartPane.prepare`), draw one chart per frame, and never change a long series. The library goes through a whole series on every change, so in `chart.js` older rows are in series that stay as they are and only the last 60 rows change.

The page never gets all candles, because 10,000 of them already hold up the ladder for 70 ms. The app keeps everything, and `Slice` picks the part around the view: the page tells where the user looks, and `ChartPane` sends the next part before the user gets to the edge. It must not do that while the mouse is down, or the chart jumps during a drag. Daily candles come from Schwab in one request. Minute candles begin with a few days or months from Schwab, and older ones come from Alpaca, 10,000 at a time, once the user scrolls near the first one (`Candles.wantOlder`).

Windows share one connection per provider and one account reader, because Schwab allows one stream per user. Never open a second one.

News is `JoinedNews` of two sources, and `NewsList` lists an article that both have once. `AlpacaNews` has the archive and asks for new articles every 10 seconds with plain requests, not over a second Alpaca stream. `SchwabNews` uses the Schwab stream above and only has about one recent headline and each new one. Schwab does not document the service, so the ladder must not depend on it: it is asked for after the ladder's symbols and only while a window shows news, a refusal or a missing answer never costs the connection, and the wait for an answer is short.

Orders are simulated at every launch and in every new window, and `windows.json` never stores which windows were live or had Auto Send on. It does not restore full screen either: `Stage.setFullScreen` blocks the UI thread until macOS is done, and with a locked screen that froze the launch. Real ones start only when Steve clicks Go live in the window (`ModeSwitch`), on the iex and sip feeds. One click is enough and it asks nothing further, as he wants it. Never add another way to switch, never do it from a script or test, and never point a test at the real Schwab address: use `FakeSchwab`. Requests are logged in `~/Library/Logs/Genesis`. There are deliberately no limits on order size, position, value or distance from the market; do not add any. On the replay feed the symbols `HARD`, `NOSHORT` and `SSR` act out the short selling rules.

No bracket orders: Steve does not use them. Hotkeys wait until he asks.

A fill rings `Chime` once and says what filled. `OrderDesk.tellFills` finds new fills in the account snapshots, once for all windows. The sound is computed: never add a copy of the thinkorswim sound. Tests must not play it.

Cmd+D toggles the timing box, on the replay and test feeds only.

Tests use fake servers and never contact Schwab or Alpaca. Keep it that way. Shared helpers (fake servers, a settable clock, waiting) are in the `testing` package.

## Git

`PLAN.md` is local only and ignored by git. Never commit or push it.
