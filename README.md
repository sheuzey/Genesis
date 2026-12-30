# Genesis

A desktop app for trading US stocks through Charles Schwab. Each window shows charts, news, a price ladder with click-to-trade orders, and a live Time & Sales tape, all for the same symbol. Open one window for each stock you follow.

![A chart, news, the ladder and Time & Sales on the built-in simulated market](docs/genesis.png)

> **Not yet tested with real money.** Orders are simulated at every launch. Real orders through Schwab are written, but have only been tested against a fake Schwab server so far.

## Status

| Milestone | State |
|---|---|
| 1. Schwab login and feed measurements | Built; live measurements still to be taken |
| 2. Time & Sales | Done |
| 3. View-only ladder | Built; not yet compared with thinkorswim |
| 4. Simulated trading | Done |
| 5. Live orders through Schwab | In use with small real orders; not everything on the [list of first orders](docs/first-live-orders.md) is tried yet |
| 6. Login screen | Done; not yet tried with a real Schwab login |
| Charts | In use with live Schwab data; the older prices from Alpaca are not yet tried |
| Databento for live prices | Built, as an option; not yet tried with a real account |
| Halts on the ladder | Done on the simulated market; not yet seen with a real halt |
| News | In use with live Schwab data. Alpaca's archive and live stream, MarketNewsAPI and the SEC filings are not yet tried with real accounts |
| Blotter | Done on the simulated market; not yet compared with a real day at Schwab |
| Later | Hotkeys |

## What it does

**Ladder**
- Market depth added up at each price, from the NYSE and Nasdaq books. Schwab sends it about once a second. With [Databento](#databento-instead-of-alpacas-paid-plan) it is the best quote of every exchange, live.
- The best bid, best ask and last price live from Alpaca's feed of all exchanges, or from Schwab when that is newer. The order buttons use the same prices.
- Row steps from $0.01 to $100
- Recenters every 4 seconds, except while the mouse is over it. The Center button also returns to one-cent rows.
- Your average price highlighted in yellow, and your profit or loss at every price
- The price levels you mark on the charts, highlighted in the color they have there
- A preview of each order before you send it, with the profit or loss if it fills
- Your position with its open profit, and what the stock made today, also when you are flat again. That is worked out like in the blotter, before fees.
- [Halts](#halts), with the reason and the prices at which the stock can reopen

#### Halts

![The ladder of a paused stock, with the time it can reopen and the range of prices for that](docs/halt.png)

A bar above the ladder says that the stock is halted, why and since when. The prices below it stay where they were.

- After a volatility pause it counts down to the earliest reopening, and shows the range in which the stock can reopen: `REOPEN HIGH` and `REOPEN LOW` on the ladder, with a line beside the prices in between. An arrow points to the ones out of sight. `REFERENCE` is the price that the exchange works out the range from: the limit that caused the pause, which is usually close to the last trade. It is not where the stock is expected to open.
- If the exchange finds no price in the range, the pause takes 5 minutes more and the range gets wider on one side. The bar says so, but the new price on that side is not known. After a second time the stock can reopen at any moment.
- Other halts, such as for news, show the reason, without a countdown or a range. Nasdaq has a range for those too, but Alpaca does not send it. Databento does.
- The reason, the range and the reference price come from Alpaca, and Genesis works out the range by the exchanges' rules. Alpaca does not say which of its plans include these messages; `./measure halts` finds out. Without them the ladder only shows that the stock is halted, which comes from Schwab.
- With Databento the range is the one that the exchange itself sends, also after the pause got longer.
- None of these services has the expected opening price or the number of shares on each side (the imbalance). The exchanges sell those as separate feeds.
- Genesis does not hold orders back during a halt: real ones go to Schwab as always. Simulated orders wait and fill after the reopening.

**Orders** (simulated, or real after clicking **Go live**)
- Click the ladder to place limits and stops, drag an order to move it, click its × to cancel it
- One-click buttons for the bid, the ask and market orders
- Flatten and Reverse
- A bell and a green message with the price whenever an order fills, simulated or real. Orders placed in thinkorswim count too.
- Long and short positions, with checks for borrow status and the short sale restriction
- Pre-market, regular and after-hours sessions

**Blotter**

![The blotter, with the day's orders above and the profit or loss of each stock below](docs/blotter.png)

- **Blotter** in the top bar opens it in a window of its own. There is one for all ladders.
- The day's orders in the whole account, newest first, in three groups: active orders, filled orders (your trades), and cancelled or rejected ones. Click a group to fold it. Orders from earlier days are there too while they are open.
- The red **Cancel** button at the end of an active order cancels it at once, on any stock, whether it came from a ladder or from thinkorswim. On **Schwab** that is a real order, also while every ladder is simulated. If orders move up or down just as you click, it cancels the one that was under the mouse before. The blotter never sends new orders.
- Below that is today's profit or loss: each stock you traded, what you realized, what is still open, and the total at the bottom. Open positions follow the live price.
- **Simulated** and **Schwab** pick the account. It starts with simulated orders, and changes by itself when a ladder goes live or back.
- For the Schwab account, orders and fills come from Schwab every 3 seconds, also those placed in thinkorswim. Nothing is kept on your Mac.
- Schwab gives a profit for the day only for positions, not for each stock you traded. So Genesis works it out from Schwab's fills, before fees. Shares you held overnight count from yesterday's close, and the rest at average cost. **Per Schwab** shows Schwab's own number where it has one, to compare.
- Stocks and funds only, no options.

**Charts**
- As many as you like to the left of the ladder, always on the window's symbol. **Add chart** adds one, × closes it.
- Drag a chart by its top bar to dock it: at any side of another chart, along a whole edge, or on the middle of another chart to swap the two. Drag the lines between them to resize.
- The arrows at the top right of a chart make it fill the window, and put it back. The ladder and tape keep running behind it.
- 1, 5, 15 and 30 minutes, 1 hour and 1 day, for each chart on its own
- **Studies** adds and removes volume, VWAP, MACD (12, 26, 9), EMAs of any length from 2 to 500 and halt bands, also for each chart on its own. The box beside VWAP sets how thick its line is, from 1 to 9 pixels. A new chart has volume, VWAP, MACD and the 9 and 20 EMA.
- Volume and MACD have their own sections below the candles, volume first. Each volume bar is green or red like its candle. The closing auction at 4 PM is so large that its bar is cut off at the top, or the other bars would shrink to nothing; point at it for its number. Each section has a strip on top with its numbers. Drag the top edge of a strip to resize the section.
- The top left of a chart shows the open, high, low, close and range (high minus low) of the candle under the mouse, or of the newest one. The volume and the MACD show theirs in the strips above their sections.
- The scale on the right shows where each study is now, in the color of its line. That stays the newest number while you look at older candles.
- **Halt bands** are the highest and the lowest price at which the stock can trade at the moment, as two gray lines around the candles from 9:30 AM to 4 PM. A stock that gets stuck at one of them pauses. They come from the exchanges, through Alpaca's feed of all exchanges, for any stock as soon as Genesis runs. Alpaca only sends changes, and nothing from before Genesis was started. Candles without them get an estimate by the exchanges' rules, with ≈ in front of the numbers at the top left. It was within about 1% of the real bands for 9 out of 10 stocks. For large companies above $3 and for funds with leverage it takes the wrong percentage until the first real band comes, which then corrects the whole day. The scale makes room for the bands when they are close. Otherwise only the numbers at the top left tell where they are.
- Your average price and open orders as lines
- Pre-market and after hours have a light gray background, so regular hours stand out. That also goes for nights, weekends and holidays, and for the afternoon of days when the market closes at 1 PM. It fades away as you zoom out so far that days are only a few pixels wide.
- **Price levels and lines** of your own: click the level or the line button next to **Studies**, then the chart. A level takes one click, a line two, and both go on across the whole chart. Close to the open, high, low or close of a candle they snap to it, also when you move a whole line; hold Option to place them freely. Drag them to move them, and point at one for the × that removes it. They belong to the stock: every chart of it shows them, in every timeframe and window, and the ladder shows the levels, and they are there again at the next launch. The color box beside the two buttons sets one color for all of them, on every chart and the ladder.
- **Zoom out as far as the history goes**, on every timeframe: scroll down on the chart. When the candles no longer fit, larger ones take over, from 5 minutes up to a month, and the top left says which ("Weekly candles"). The studies are then worked out from those. Zoom in and the smaller ones come back. Prices rescale to what is in view.
- Daily, weekly and monthly candles go back as far as Schwab has prices, for older companies to the 1980s. Smaller ones go back to 2016 and load as you scroll to the left or zoom in. Years back, a 1-minute chart stops at larger candles, because millions of small ones would have to load first. **Latest** returns to the newest candle.
- Prices come from Schwab, and for the older minute candles from Alpaca, whose free plan is enough. With a feed of all exchanges the newest candle follows each trade; otherwise it follows Schwab's quotes, about once a second. Minute charts include pre-market and after hours, and so do their studies. VWAP starts over each day with the first pre-market trade.

**News**
- The **News** button in the top bar shows or hides the headlines for the window's symbol, newest first, with new ones as they come in and older ones as you scroll down. Click a headline to read its story or open the article in the browser, if the source has them.
- The panel sits to the left of the ladder with the charts. Dock it, resize it or make it fill the window in the same way.
- **Show** picks what to list: articles, press releases, SEC filings, and insider trades with other routine filings. The last group is off at first, because there are many of them. Each window remembers its choice.
- Articles come from Alpaca: older ones, which go back to April 2026 and are all from fiscal.ai, and new ones over its live stream. If your Alpaca plan does not have the stream, Genesis finds new ones by asking every 10 seconds. Schwab's live feed adds its newest headlines. Schwab's own documentation does not mention that feed, so it could change or stop.
- Press releases from Business Wire, PR Newswire, GlobeNewswire and other wires come from [MarketNewsAPI](https://marketnewsapi.com), as do articles from many publishers, back to 2000. It is optional and costs $15 a month after a 7-day trial. New ones arrive over its live stream. Press releases have their full text, and articles have a summary and a link. Notices from law firms that look for plaintiffs are left out.
- News that several sources have is listed once.
- Filings come from the SEC's free service, often back to the 1990s. Genesis looks for new ones every 30 seconds, and for large banks every few minutes, because their lists are long. Each says what it is about, such as "Results; Investor information (8-K)", and links to the document. The many notes that banks sell are left out.
- If one of the sources fails, the panel says so and the others carry on.

**Time & Sales**
- Trades at or above the ask in green, at or below the bid in red
- Minimum size filter
- Keeps the last 4 minutes. Scroll down to pause, press Home to return to the newest trade.

**Windows**
- **New window** (Cmd+N) opens another ladder, with its own symbol and its own choice between simulated and real orders
- The windows that were open when you quit (Cmd+Q) come back at the next launch, with their positions, sizes, symbols, charts and news, and also the order quantity, price step, tape columns and minimum trade size. They always start with simulated orders and Auto Send off, and not in full screen. A window you close on its own (Cmd+W) does not come back, unless it was the last one. The blotter also returns if it was open.
- Two windows on the same stock show the same orders, if both are simulated or both real. Flatten in one also cancels orders sent from the other.
- The top bar shows whether Schwab and Alpaca, or Databento, are connected. Click it to log in or change keys.
- The chip icon at the top right shows how much processor time and memory Genesis uses, all windows together. 100% is one full core, as in Activity Monitor. Click it to [choose how much memory](#memory-and-other-java-options) Genesis may take.

## Try it

You need macOS and an installed JDK 17 or later to start Gradle. Gradle downloads Java 25 for the app itself.

The simulated market needs no accounts or keys:

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 17+)
./gradlew run --args='--feed=replay'
```

Type a symbol and press Return or Tab. Emptying the box clears the ladder and tape. Any symbol works on the simulated market. `HALT` acts out halts, faster than real ones, and three others act out the short selling rules: `HARD` (hard to borrow), `NOSHORT` (cannot be shorted) and `SSR` (short sale restriction).

### Install it as a Mac app

```bash
./gradlew dmg
```

This builds `build/packages/Genesis-1.0.0.dmg`. Open it and drag Genesis to Applications. Then start it from there, Spotlight or the Dock, like any other app. It has its own Java inside, and it uses the same keys, login and saved windows as `./gradlew run`.

- To update the app, get the newest code, quit Genesis, do the same again and replace the old one. Your settings, drawings and keys are not in the app, so they stay.
- `./gradlew installApp` does it in one step, without a DMG: it builds the app and puts it in Applications.
- It opens on the live feed. To pass one of the options below, use the Terminal: `open -a Genesis --args --feed=replay`
- `./gradlew installApp -Pto="$HOME/Applications"` picks another folder.
- The app is not signed with an Apple developer certificate. That is fine on the Mac that built it, but another Mac would block it at first.
- On GitHub, the `Package` workflow builds the DMG on a Mac there, installs it and checks that it runs. Start it by hand under **Actions**.

### Memory and other Java options

Click the chip icon at the top right, or press Cmd+comma.

| Setting | Default | |
|---|---|---|
| Minimum | 32 MB | What Java takes at the start and keeps (`-Xms`) |
| Target | 256 MB | Genesis cleans up to stay below it (`SoftMaxHeapSize`). Too little costs processor time. |
| Maximum | 2 GB | Java never goes past it (`-Xmx`) |

Other options go in the box below, with spaces between them. Everything counts from the next launch on, in the installed app and with `./gradlew run`. Genesis only saves options that Java starts with, so a typing error cannot keep it from opening. They are in `~/Library/Application Support/Genesis/java.options`. If Genesis ever does not open because of them, delete that file and `Genesis.cfg` beside it.

### Run it from IntelliJ

Pick a run configuration:

| Run configuration | What it does |
|---|---|
| `Genesis (replay)` | The simulated market |
| `Genesis (live)` | Live data, starting with simulated orders |
| `Genesis (Databento)` | Live data from Databento instead of Alpaca, with simulated orders only |
| `Genesis (view only)` | Your real Schwab position and orders, without order entry |
| `Check 1: connections` | Tests the Schwab login, account access and market hours, and shows how far back prices go |
| `Check 2: preview orders` | Asks for a symbol and price, and has Schwab check 1-share orders without placing them |
| `Check 3: news` | Asks for a symbol and lists the news that each source has for it. Quit Genesis first. |
| `Check 4: news speed` | Listens for 5 minutes to all new press releases from MarketNewsAPI and all new articles from Alpaca, and shows how long after publication they arrive and who is first. Quit Genesis first. |
| `Check 5: halts` | Listens for 10 minutes to the halts of all stocks, and shows which of the messages about them your Alpaca plan has. Best on a trading day right after 9:30 AM ET, when most pauses happen. Quit Genesis first. |
| `Check 6: Databento history` | Asks for a symbol, says what it takes from your Databento credit, and checks one past minute. See [below](#databento-instead-of-alpacas-paid-plan). |
| `Measure feeds` | Asks for a symbol and measures each feed for 10 minutes. Quit Genesis first. |
| `Package (DMG)` | Builds the DMG, in `build/packages` |

### Options

Pass these through `--args='...'`:

| Option | Effect |
|---|---|
| `--feed=sip` | Live trades from all US exchanges, with Schwab depth. This is the default, and needs a paid Alpaca plan. |
| `--feed=iex` | The same with only the trades on IEX, from Alpaca's free plan |
| `--feed=databento` | Live trades, the quotes of every exchange and halts from [Databento](#databento-instead-of-alpacas-paid-plan). Real orders are not offered on it yet. |
| `--feed=test` | Alpaca's test stream |
| `--feed=replay` | The simulated market |
| `--time=08:30` | Starting time of the simulated market, in New York |
| `--view-only` | Your real Schwab position and orders, without order entry |
| `--debug` | Drawing times, on the replay and test feeds only. Cmd+D toggles them. |

## Placing orders

The column you click picks the side, and the price decides the type:

| Click | Below the market | At the market | Above the market |
|---|---|---|---|
| Bid Size | Buy limit | Buy limit | Buy stop |
| Ask Size | Sell stop | Sell limit | Sell limit |

Hold **Control** while clicking to always send a limit at that price, even through the market.

| Button | Order |
|---|---|
| Join Bid / Join Ask | Buy limit at the bid / sell limit at the ask |
| Buy Ask / Sell Bid | Buy limit at the ask / sell limit at the bid |
| Buy MKT / Sell MKT | Market order. Only in regular hours with `REG` selected. |
| Cancel buys / Cancel all / Cancel sells | Cancels those orders. One the broker has not confirmed yet is cancelled as soon as it is, or never sent if it was still waiting its turn. |
| Flatten | Cancels all orders in the symbol, then closes the position |
| Reverse | Flattens, then opens the same size on the other side |

- **Offset ¢** adds cents to the price of a buy, or takes them off a sell, for Join Bid, Buy Ask, Sell Bid and Join Ask. With 3, Buy Ask sends a limit 3¢ above the ask, so it still fills if the price moves away a little. The limit is only the worst price you accept: an order fills at the market's price if that is better. The buttons show the offset, it stays when you load another stock, and each window remembers its own. The other buttons and clicks on the ladder do not use it.
- **Auto Send** is off at every launch, so each order asks first. Escape dismisses the question.
- **REG** orders work in regular hours only. **EXT** orders also work pre-market and after hours.
- Outside regular hours, Flatten and Reverse use a limit 0.5% through the bid or ask, because market orders are not accepted then. It may not fill completely.
- **There are no limits on order size, position size or distance from the market.**

## Live data

You need a Schwab developer app with Trader API access (callback `https://127.0.0.1:8182`) and an Alpaca account. Trades of all exchanges need a paid Alpaca plan. With a free one, start Genesis with `--feed=iex`.

1. Start Genesis with `./gradlew run` and click **Schwab / Alpaca** in the top bar.
2. Paste the keys from Schwab and Alpaca and save them.
3. Click **Log in to Schwab**. Your browser opens Schwab's own page, so Genesis never sees your password. After you approve, the browser warns about the certificate of 127.0.0.1. That is Genesis on your own Mac: continue anyway. If that page does not load, copy its address and paste it in Genesis.
4. For press releases, start the trial at [marketnewsapi.com](https://marketnewsapi.com), create a key and save it under **MarketNewsAPI**. This is optional.
5. For SEC filings, enter an email address under **SEC**. The service has no keys, but the SEC asks every program for an address to write to if it causes trouble. Genesis sends it to the SEC with each request, and to nobody else. Without it, there are no filings and the rest works as usual.

Open ladders then connect by themselves. A Schwab login lasts about 7 days. The top bar turns orange a day before it ends, and logging in again at any time renews it.

Keys, logins and the email address are kept only in the macOS Keychain, never in this repository. The paid feed runs from 4:00 AM to 8:00 PM ET. The free one, IEX, covers a small share of all trades and runs from 8:00 AM to 5:00 PM ET.

The same from the terminal, plus six checks:

```bash
./measure keys     # store the keys
./measure login    # log in to Schwab
./measure check    # test the connections
./measure news SYMBOL    # list the news from each source
./measure speed    # compare how fast new press releases and articles arrive
./measure halts    # check which messages about halts Alpaca sends
./measure preview SYMBOL PRICE    # have Schwab check 1-share orders without placing them
./measure databento SYMBOL    # check one past minute from Databento
```

`./measure run SYMBOL` records how fast each feed delivers and adds the result to [docs/feed-measurements.md](docs/feed-measurements.md).

### Databento instead of Alpaca's paid plan

Schwab sends the depth only once a second, and Alpaca only has the best quote of the whole market. [Databento](https://databento.com) has the quote of every exchange live, together with all trades and halts. `--feed=databento` uses it for the ladder, Time & Sales, halts and the newest candle. Schwab still supplies your account, borrow status and the history of the charts, and its depth takes over whenever Databento is not connected. Alpaca's free plan is then enough, for older minute candles and news.

1. Create an account at databento.com and an API key. A new account has $125 of credit for past data.
2. Store the key with `./measure keys`.
3. Run `Check 6: Databento history`, or `./measure databento SPY 2026-12-28T13:47` for a minute of your choice, in New York time. It says what the minute costs and asks before it downloads anything. The best of the exchanges' quotes should agree with the official best quote nearly all the time. Databento sells past data by its size, also without a monthly plan, if it is more than a day old. Whether the credit covers this dataset before you have passed the questionnaire is not certain.
4. Live data needs the Standard plan, $199 a month in December 2026, and a short questionnaire about private use. Then start `Genesis (Databento)`.

- Apart from that check, Genesis never downloads Databento's past data, which is billed by usage. The live connection sends up to the last day of quotes and halts of a stock when you load it; look at **Data usage** in your Databento account after the first day to see that this costs nothing extra.
- It only offers simulated orders for now, until its prices have been compared with thinkorswim.
- Each stock takes one of the ten connections that the plan allows.
- Databento leaves out corrections and cancellations of trades, and trades of less than one share.
- The depth is each exchange's best price, not all orders behind it. Schwab's books have the same.

### Real orders

Click **Go live** at the top right. There is no further question: that window turns red, its Auto Send goes off, and its orders now go to Schwab with real money. Other windows stay as they are. This is only offered on Alpaca's live feeds, and every launch and every new window starts simulated. Work through [the checklist](docs/first-live-orders.md) with 1 share first.

- An order that gets no clear answer is never sent again. Genesis looks for it, and blocks new orders in that symbol until it is found or you confirm that it does not exist.
- Orders placed in thinkorswim appear on the ladder too. Good-till-cancelled and linked orders can be cancelled but not dragged, because Genesis would turn them into plain day orders.
- Orders stay at Schwab when Genesis closes or goes back to simulated.

## Development

```bash
./gradlew build    # compile, test and package
./gradlew test     # tests only; they never contact a real service
./gradlew dmg      # the Mac app and its DMG, in build/packages
```

Built with Java 25, JavaFX 27 and AtlantaFX. It runs on the ZGC garbage collector, so memory cleanup never holds up the ladder; the settings are in `build.gradle`. The code is in `src/main/java/com/heuzey/genesis`:

| Package | Contents |
|---|---|
| `ui` | The windows, with their chart, news, ladder and tape views |
| `chart` | Candles, studies, drawings and the layout of the charts and news, without UI code |
| `ladder`, `tape` | What the views show, without UI code |
| `orders` | Order rules, sessions, the simulated broker |
| `blotter` | The day's orders and the profit or loss of each stock, without UI code |
| `feed` | Feed interfaces, the newest market and account state, news, reconnecting, the simulated market |
| `schwab`, `alpaca`, `databento`, `marketnews`, `sec` | Connections to the five services. Only `SchwabGateway` can send real orders. |
| `net` | JSON, file and WebSocket helpers |
| `connections` | What is connected, and what is missing. No UI code |
| `secrets` | Keys and logins in the macOS Keychain |
| `measure` | The `./measure` tool |

Order requests are logged in `~/Library/Logs/Genesis`, in separate files for simulated and live orders. The open windows are saved in `~/Library/Application Support/Genesis/windows.json`; delete it to start with one window. Your price levels and lines are next to it, in `drawings.json`.

The charts are drawn by [Lightweight Charts](https://www.tradingview.com/lightweight-charts/) from TradingView, which is included under the Apache License 2.0. Its [license](src/main/resources/com/heuzey/genesis/ui/lightweight-charts.LICENSE.txt) is next to it.
