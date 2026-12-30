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
./gradlew run      # launch the app on Alpaca's paid feed of all exchanges
./gradlew run --args='--feed=iex'              # the same on Alpaca's free feed
./gradlew run --args='--feed=databento'        # live depth, trades and halts from Databento, simulated orders only
./gradlew run --args='--feed=replay --debug'   # made-up market, 5,000 trades in one second every 10 s
./gradlew run --args='--feed=replay --time=08:30'  # the same, starting in pre-market
./gradlew run --args='--view-only'             # real Schwab position and orders, no order entry
./gradlew run --args='--feed=test'             # Alpaca's test stream, needs Alpaca keys
./gradlew test     # run the tests
./measure news SYMBOL                          # lists the news from each source; Steve runs this
./measure speed                                # how late new press releases and articles arrive; Steve runs this
./measure halts                                # which messages about halts the Alpaca plan has; Steve runs this
./measure databento SYMBOL [2026-12-28T13:47]  # one past minute from Databento, costs credit and asks first; Steve runs this
./measure preview SYMBOL PRICE                 # real Schwab checks orders without placing them; Steve runs this
./gradlew jpackageImage  # the Mac app, in build/jpackage
./gradlew dmg            # the same, and a DMG to install it from, in build/packages
./gradlew installApp     # the same, copied to the Applications folder by packaging/install
```

Packaging is in `build.gradle` and `packaging`. The DMG is made with `hdiutil`, because jpackage has Finder arrange the window, which took 2 minutes and left out the link to Applications. The `Package` workflow on GitHub builds it, installs it with `packaging/check` and starts it without any other Java. It only starts by hand: `gh workflow run package.yml --ref <branch>`. Raise `appVersion` in `build.gradle` for a new release.

`./measure` is the console tool. Run it on its own to see its commands. `preview`, `news`, `databento` and `run` ask for a missing symbol or price. The IntelliJ run configurations in `.run` start them. It needs a real terminal for `keys` and `login`.

## Code layout

- `net`: JSON helpers, the files the app keeps its own data in (`JsonFile`), and a WebSocket that stamps arrival times. Each provider's stream is a `LiveStream`, and all but Databento's a `SocketStream`. What a service refuses is a `ServiceException`, which says whether trying again can help; the reconnecting and the news go by that.
- `secrets`: `SecretStore` and `KeychainSecretStore`, for all providers. Each look in the Keychain starts a program, so what is needed often is a `KeptSecret`, and `retry` after a new key reads it again. The Keychain service and item names must stay as they are, or stored keys are lost.
- `schwab`: login, GET-only REST client, stream, depth feed, news, account feed, and `SchwabGateway`, the only class that can send real orders
- `alpaca`: `AlpacaStream` for trades and quotes or for news, and `AlpacaRest` for its archive of older minute candles (`AlpacaPrices`) and news (`AlpacaNews`)
- `databento`: `DatabentoFeed` for trades, the quotes of the market and of each exchange, and halts, with one `DatabentoStream` per stock. `DbnReader` and `DbnRecord` read its binary records, `Decoder` turns them into feed events, `Conditions` knows which trades and quotes count, and `HistoryCheck` tries all of it on a past minute from `DatabentoRest`
- `marketnews`: press releases and articles (`MarketNews`) from MarketNewsAPI's stream (`MarketNewsStream`) and archive (`MarketNewsRest`)
- `sec`: company filings as news (`SecNews`), from the SEC's free service (`SecRest`)
- `feed`: the `TradeFeed`, `DepthFeed`, `NewsFeed` and `AccountFeed` interfaces, the newest market and account state, reconnecting, whole-number prices (`Px`), feed hours, the active symbol, the replay feed with its news (`MadeUpNews`) and halts (`MadeUpHalt`), what is known about a halt (`Halt`, put together by `HaltTracker`), and who follows a symbol of a trade feed (`Followers`)
- `tape`: Time & Sales data with no UI code. `TapeModel` keeps the last 4 minutes of trades (`HISTORY` in `TapePane`).
- `ladder`: ladder state with no UI code: which price each row shows, depth added up across books, profit
- `chart`: the data of the charts, with no UI code. `Candles` (one per window, shared by its charts) joins the price history, live quotes and finished minutes from the feed. `Indicators` works out the studies (the halt bands in `HaltBands`), `Zoom` picks larger candles while a chart is zoomed out, `Dock` is the layout, `Drawings` holds the user's price levels and lines by stock and saves each change to `drawings.json` (the ladder shows the levels too; all of it has one color, which is in that file as well), `Timeline` turns a time into a place among the candles and back. Averages may be `double` here, because they are only drawn. Where the history comes from is behind `PriceHistory` in `feed`.
- `orders`: sessions, order rules, the simulated broker and `OrderManager`, with no UI code. Every order goes through `OrderRules`, then `OrderManager.transmit`, the only place that sends new ones. The offset in cents of the four buttons at the bid or ask is part of `Intent.AtQuote`, so all rules, the preview and the question look at the final price. Each window has its own `OrderManager`; what they must share (request limit, orders on their way or without an answer) is in one `OrderDesk` per broker. A cancel is never skipped: an order the broker has not answered about yet is cancelled on arrival (`OrderDesk.cancelOnArrival`), except the closing order of Flatten.
- `blotter`: the day's orders and results of one account, with no UI code. An `AccountFeed` gives an `AccountDay` to whoever calls `followDay`; Schwab's comes from the same one reader as the ladder's position. `DayResult` works out a stock's profit from the broker's fills, with shares from the day before at yesterday's close, and `Openings` how many those were. `DayResults` does that for a whole account, for the blotter and for the ladder's DAY P/L: Schwab does not list a stock that was sold again, so it has no number for it. Nothing is stored. `Blotter` adds live prices and can cancel orders, through the same `OrderDesk` as the ladders (`Book.desk`). For real orders that works without Go live, because it only ends what is already at Schwab; the blotter must never send a new one. Its rows move by themselves, so a click soon after that means the order that was there before (`REACTION` in `TableCanvas`). The view is `BlotterWindow`, one for the app: it follows the ladders between simulated and real, and `windows.json` keeps its place but not its account.
- `ui`: views. `LadderWindows` holds every open `LadderWindow`, and its one `AnimationTimer` drives all drawing; feed threads never touch the UI. `SavedWindows` stores the set in `~/Library/Application Support/Genesis/windows.json`. `LadderPane` holds the ladder and its mouse handling; the parts around it are `TitleBar`, `OrderBar`, `QuickBar`, `MessageBar` and `PositionStrip`. `OrderTicket` (no drawing) decides whether a click asks first or sends, and is the only place in a window that knows which broker it trades with. `ChartArea` holds the charts and the news of a window and their docking (one can fill the window: it then lies over the other views, which keep running but do not draw). Every view in it is a `DockedPane`: `ChartPane` is one chart, `StudyMenu` its studies, `NewsPane` the news. What is saved of each is a `PaneSetup` in `chart`. Shared colors, badges and small buttons are in `Look`; the ladder and the tables share `RowCanvas`, and the tape and the blotter also `ColumnCanvas`, whose columns can be resized. Buys, sells, gains and losses have a colored background on the ladder and tape, and colored text in the blotter, as Steve wants it.
- `launch`: the Java options that the user chose (`JavaSettings`), such as memory. They are in `java.options` in `~/Library/Application Support/Genesis`, which the `run` task reads. The Mac app's launcher reads `Genesis.cfg` there instead of its own, so `JavaSettings` writes that as a copy of the app's own with the options added, and again at every launch in case an update changed the app's own. The launcher only looks there because of `packaging/app/.package`. Nothing is saved before another Java has started with it (`JavaCheck`): with a wrong option Genesis would not open any more. The usual sizes are in `build.gradle` and `JavaOptions.USUAL`, and a test compares them. If the main class or module ever changes, an old `Genesis.cfg` keeps the new version from starting.
- `connections`: `Connections`, one for all windows: which keys and login are there, how each connection is doing, and reconnecting after a change. No UI code. `ConnectionsButton` and `ConnectionsWindow` in `ui` show it. The login itself is `SchwabLogin`. Never show or log a key, a token, the authorize address or a pasted address.
- `measure`: the console tool. `MeasureCli` has the commands, `NewsCheck` the news and its speed, `FeedRun` the measuring. Results go to `docs/feed-measurements.md`; raw messages go to `local/captures/`, which git ignores.

Schwab sends depth and quotes in one batch about once a second. `MarketState` therefore takes the bid, ask and last price from whichever feed is newer by the exchange's own time, and `Depth` leaves out the prices that the newer quote shows are gone. Orders use the same `MarketState.top()`. Only a feed of all exchanges counts (`FeedInfo.hasEveryExchange`), never IEX alone. Without Schwab there is no quote at all, so nothing can be ordered on Alpaca's prices only.

The charts are TradingView's Lightweight Charts in a web view (`chart.html`, `chart.js` and the unchanged library in `src/main/resources`). They load nothing from the internet, and the logo must stay. JavaFX runs a web view on its only UI thread, so while a chart draws, the ladder waits. Keep that short: work out candles and studies on another thread (`ChartPane.prepare`), draw one chart per frame, and never change a long series. The library goes through a whole series on every change, so in `chart.js` older rows are in series that stay as they are and only the last 60 rows change.

The page never gets all candles, because 10,000 of them already hold up the ladder for 70 ms. The app keeps everything, and `Slice` picks the part around the view: the page tells where the user looks, and `ChartPane` sends the next part before the user gets to the edge. It must not do that while the mouse is down, or the chart jumps during a drag. Daily candles come from Schwab in one request. Minute candles begin with a few days or months from Schwab, and older ones come from Alpaca, 10,000 at a time, once the user scrolls near the first one (`Candles.wantOlder`).

Volume and MACD each have a pane below the candles, volume first (`below` in `chart.js`), and their heights are saved in `ChartSetup`. The strip with the numbers above each lies over the top of its pane, because the library has no room between panes; `strips` in `chart.js` keeps the drawing below it. The scale of the volume does not follow the closing auction (`volumeScale`), which flattened all other bars on real data.

The VWAP's line is thicker than the others, and the user sets how thick in the Studies menu (`ChartSetup.vwapWidth`, for each chart on its own). That only changes the line on the page (`thickness` in `chart.js`), so nothing is worked out or drawn again.

The newest number of each study is on the price scale, in the study's color (`labels` and `current` in `chart.js`). Those are price lines of the library without a line, because it keeps their labels apart, which it does not do for drawings of our own. A new study needs one too.

The halt bands (`Study.HALT_BANDS`) are the exchanges' own price limits wherever those are known (`FeedEvent.Limits`, `Candles.limits`), and worked out by the rule of the exchanges' plan for all other candles, which the page marks with ≈. Alpaca only sends changes: on 2026-12-30 nothing came for three busy stocks in 10 seconds after asking, and 134 changes for all stocks in a minute. So `AlpacaTradeFeed` follows the limits of all stocks from the start and keeps the newest of each. After a break in the connection they are forgotten, because they may have changed. The percentage follows from the closing price of the day before. No free list says which companies have 5% instead of 10%, or which funds have leverage, so the first real limits of the day correct it (`HaltBands.learn`). The bands are drawn by the page itself, because the library's lines have no gaps, and `candleScale` makes room for them only as long as the candles keep half of the height.

The gray background outside regular hours is drawn by the page, behind everything else. Each row says where regular hours begin and end within its candle (`Timeframe.regular`), because 9:30 is in the middle of a 1-hour candle. Weekends, holidays and days that end at 1 PM come from the calendar (`MarketHours`), because Schwab has candles from nights and closed days too. That calendar is only for showing prices: orders go by the hours that Schwab sends.

Zooming out has no end before the first candle of the stock. With less than a pixel for each candle, `Zoom.pick` goes on to larger ones, so the page never gets more than a few thousand. What the user picked is `ChartSetup.timeframe`; what the page shows is `ChartPane.size`. `H4`, `WEEK` and `MONTH` only exist for this and have no button (`Timeframe.CHOICES`); they are put together from hours and days. The page keeps the time in view when the size changes, and `limit` stops the zoom when all of the history fits. Smaller candles need more room to come back than to go, or a chart at the limit would flip. Far back they are not read at all (`MOST_TO_READ`).

Windows share one connection per provider and one account reader, because Schwab allows one stream per user. Never open a second one. Databento is the exception: one connection per stock, shared by all windows on it, and ten at most.

Databento (`EQUS.SIP`) is not the default yet, and has no Go live: Steve decides that once its live prices were compared. Its connection is plain TCP without encryption, but the key is never sent, only a hash with it. What happened before can only be asked for when a connection begins (`start=`), so each stock has its own, and a refusal ends it. The past comes back mixed with live data. `Decoder` therefore tells nothing but trades and the market's quote before all four replays are done, and then only what counts now; quotes from before 20:55 ET of the day before do not count, because the exchanges start over then. The quotes of each second (`bbo-1s`) stay on, since Databento skips live quotes for a slow reader. Trades also stand among the quotes, with the quote from before them: those records are skipped. While `MarketState` has quotes of the exchanges (`FeedEvent.VenueQuote`), they are the depth and Schwab's books do not count. The best bid and ask, the volume and short selling still come through Schwab's `Top`, so nothing can be ordered without Schwab. Only status messages from the two official feeds (publishers 134 and 135) are halts, because a single exchange can stop alone. Its history costs money for each download, so only `HistoryCheck` asks for it, after the user agreed. The charts' history stays with Schwab and Alpaca's free plan: it goes back further and is adjusted for splits.

With a feed of all exchanges `Candles` listens to the trades too: they set the prices of the newest candle, and Schwab's quotes only add the shares.

News is `JoinedNews` of four sources, and `NewsList` lists an article that two have once. All but Schwab's are `WebNews`: requests for the archive, and new ones from a stream, by asking again and again, or both. Each says with `onReach` how far back its headlines go, and the list ends where the first of them has more to load, so that nothing seems to be missing in between. `AlpacaNews` has a stream and also asks every 10 seconds, so nothing is missing if the account does not have the stream; trouble with it is therefore not shown. That stream only connects while the trades are connected, so that it can never take their place. `MarketNews` relies on its stream and asks only when a symbol is loaded, when the user scrolls down and after the stream was gone: the trial allows 250 requests a day. Its key goes in a message and never in the address. Its terms allow the full text of press releases, but only the summary and a link for articles. A source that the user has not set up (no key, no email) is no trouble: it only gives a hint when the list is empty. `SchwabNews` uses the Schwab stream above and only has about one recent headline and each new one. Schwab does not document the service, so the ladder must not depend on it: it is asked for after the ladder's symbols and only while a window shows news, a refusal or a missing answer never costs the connection, and the wait for an answer is short.

Halts come from two sides. Alpaca sends the status with its reason, the price limits, and an "imbalance" that is only one price: the reference price of the reopening auction. `HaltTracker` works out the range for the reopening from these, and only if that price is one of the two limits; never show a range that is not certain. Databento has the range as the exchange sent it (`HaltTracker.collar`, `Halt.exact`), which also counts after the pause got longer. There is no expected opening price or share count in it, so do not call anything that. `AlpacaTradeFeed` keeps the halts and price limits of all stocks, because only changes are sent. Schwab's field 32 only says whether a stock is halted, and wins if the two disagree. Whether an account gets Alpaca's messages is not documented: they are asked for after the trades, and a refusal or a missing answer must never cost the trades. `HaltBar` is exactly two ladder rows high and takes the place of the first two, so that all other prices stay where they are on the screen.

The SEC wants each program to send a contact email with its requests, and refuses those without. The user enters it in the Connections window, and it is kept in the Keychain (`SecRest.CONTACT`). Without it `SecRest` asks nothing. Never put a real address in the code, a test or a script, never send the SEC a made-up one, and never send the user's address to anyone else. It allows 10 requests a second and blocks who asks too often, so all go one after the other, a refusal pauses them for 10 minutes, and large answers are asked for less often.

Orders are simulated at every launch and in every new window, and `windows.json` never stores which windows were live or had Auto Send on. It does not restore full screen either: `Stage.setFullScreen` blocks the UI thread until macOS is done, and with a locked screen that froze the launch. Real ones start only when Steve clicks Go live in the window (`ModeSwitch`), on the iex and sip feeds, not on databento. One click is enough and it asks nothing further, as he wants it. Never add another way to switch, never do it from a script or test, and never point a test at the real Schwab address: use `FakeSchwab`. Requests are logged in `~/Library/Logs/Genesis`. There are deliberately no limits on order size, position, value or distance from the market; do not add any. On the replay feed the symbols `HARD`, `NOSHORT` and `SSR` act out the short selling rules, and `HALT` acts out halts.

No bracket orders: Steve does not use them. Hotkeys wait until he asks.

A fill rings `Chime` once and says what filled, and it must do that soon. `OrderDesk.tellFills` finds new fills in the order list, once for all windows, and hears of them before the position is read (`AccountFeed.Listener.onFills`). `SchwabAccountFeed` only asks for orders that can still matter: 60 days the first time, and then from today on, or from the oldest order that was not over when the day began (`SchwabMessages.since`). Asking for 60 days each time took 1.0 to 1.6 seconds with many orders, and only today's take 0.3. Schwab's stream can be sooner still: a fill in it is told at once if the number of its order is known (`OrderDesk.onActivity`), and never again when the list has it. VERIFY: what is inside those messages comes from Schwabdev's documentation. The `STREAM` lines in the live log show when they come; without a fill in them the list still brings it. The sound is computed: never add a copy of the thinkorswim sound. Tests must not play it.

Cmd+D toggles the timing box, on the replay and test feeds only.

Tests use fake servers and never contact Schwab, Alpaca, Databento, MarketNewsAPI or the SEC. Keep it that way. Tests of a view run on JavaFX's headless platform, set in `build.gradle`, so no window opens. Shared helpers (fake servers, a settable clock, waiting, starting JavaFX) are in the `testing` package.

## Git

`PLAN.md` is local only and ignored by git. Never commit or push it.
