# Genesis

A desktop app for trading US stocks through Charles Schwab. Each window shows charts, news, a price ladder with click-to-trade orders, and a live Time & Sales tape, all for the same symbol. Open one window for each stock you follow.

![A chart, news, the ladder and Time & Sales on the built-in simulated market](docs/genesis.png)

> **Not yet tested with real money.** Orders are simulated at every launch. Real orders through Schwab are written, but have only been tested against a fake Schwab server so far.

## Status

| Milestone | State |
|---|---|
| 1. Schwab login | Done |
| 2. Time & Sales | Done |
| 3. View-only ladder | Built; not yet compared with thinkorswim |
| 4. Simulated trading | Done |
| 5. Live orders through Schwab | In use with small real orders; not everything on the [list of first orders](docs/first-live-orders.md) is tried yet |
| 6. Login screen | Done; not yet tried with a real Schwab login |
| Charts | In use with live Schwab data; the older prices from Alpaca are not yet tried |
| Halts on the ladder | Done on the simulated market; not yet seen with a real halt |
| News | In use with live Schwab data. Alpaca's archive and live stream, MarketNewsAPI and the SEC filings are not yet tried with real accounts |
| Blotter | Done on the simulated market; not yet compared with a real day at Schwab |
| Scanner, halt list and stock facts | Movers, halts and splits checked with real data on one evening, not yet in pre-market. Running stocks tried on the real trades of two days, not yet live in an open market. The float, the short interest and the signs of dilution are not yet tried with real accounts |
| Later | Hotkeys, selling a part of the position, position sizes |

## What it does

**Ladder**
- Market depth added up at each price, from the NYSE and Nasdaq books. Schwab sends it about once a second. An exchange that is in both books counts once.
- The best bid, best ask and last price live from Alpaca's feed of all exchanges, or from Schwab when that is newer. The order buttons use the same prices.
- In a fast market, Alpaca's live quote wins over depth from Schwab that is out of date. Prices that the market went through disappear, and stay away if it comes back, until Schwab sends newer depth or 3 seconds have passed. After each change of the best bid or ask, its row shows only Alpaca's shares, which are those of one exchange, until Schwab catches up about a second later. While the price stands, it shows the combined shares from Schwab's books. This needs Alpaca's feed of all exchanges.
- If Schwab's depth stops, it disappears and the top of the ladder says `NO DEPTH: SCHWAB IS SILENT`, because old depth looks just like live depth. That is the case when the best bid or ask changed and Schwab sent nothing about the stock for 3 seconds, or when its server does not answer for 5 seconds. Alpaca's best bid and ask stay. The depth comes back with Schwab's next message, and after 10 seconds without an answer Genesis connects again.
- Row steps from $0.01 to $100
- Recenters every 4 seconds, except while the mouse is over it. The Center button also returns to one-cent rows.
- Your average price highlighted in yellow, and your profit or loss at every price
- The price levels you mark on the charts, highlighted in the color they have there
- A preview of each order before you send it, with the profit or loss if it fills
- Your position with its open profit, and what the stock made today, also when you are flat again. That is worked out like in the blotter, before fees.
- [Halts](#halts), with the reason and the prices at which the stock can reopen
- [Facts about the stock](#facts-about-the-stock) above the order buttons, such as its float
- **Volume** at the top adds a column with the shares that traded today at each price, pre-market included. It is off at first, and needs Alpaca's feed of all exchanges. For a busy stock it can take some seconds to fill.
- **Key levels**: the high and low of pre-market, the high of today, and the close of the day before, each with its name on its row. They are on the charts too, with the high and low of what you see there. **Key levels** in the Studies menu of any chart switches them off or on everywhere.
- **Pivot levels**: the yellow levels on the charts of the window have their name on the ladder too, with the timeframe, such as **PIVOT 5m**. Where two charts have one in the same area, the ladder has it once, at the price of the longer timeframe (**PIVOT 1D, 5m**). Switching them off for a chart also takes them off the ladder.

#### Facts about the stock

| | |
|---|---|
| FLOAT | The shares that anyone can trade, from Massive. The number can be weeks old, so after an offering there can be many more. A `?` means that it is from before a split. |
| CHANGE | Since the closing price of the day before |
| REL VOL | Today's shares so far, compared with a whole usual day: the average of the last 20 |
| SHORT | The shares sold short as a part of the float, from Massive. Exchanges publish it twice a month, about ten days late. If only one of the two numbers is from before a reverse split, it shows the shares instead, with a `?` if those are the old ones. |
| REV SPLIT | The last reverse split, or one that is announced |
| HALTS AT | The two prices at which the stock pauses, from the exchanges. Highlighted when it is within 1% of one. Only in regular hours, because there are no such pauses outside them. |
| DILUTION | Signs in the company's SEC filings that it sells new shares or soon will. Click it for the list, with a link to each filing. |

Dilution in red is an offering of the last 30 days (`OFFERING`) or one that is registered (`SALE PLANNED`). The others are weaker: shares it can sell at any time (`OPEN SHELF`), holders who may sell (`RESALE`), a private sale, a notice from the exchange, and cash for less than 6 months (`LOW CASH`). Genesis goes by the kind of filing and does not read its text. So if a company withdrew a registration, the earlier ones stay in the list and say that it may have been this one. **No sign does not mean that there is no dilution.**

The float and the short interest need a free key from Massive, and dilution needs an email address for the SEC: see [Live data](#live-data). Without them those fields say what is missing.

#### Halts

![The ladder of a paused stock, with the time it can reopen and the range of prices for that](docs/halt.png)

A bar above the ladder says that the stock is halted, why and since when. The prices below it stay where they were.

- After a volatility pause it counts down to the earliest reopening, and shows the range in which the stock can reopen: `REOPEN HIGH` and `REOPEN LOW` on the ladder, with a line beside the prices in between. An arrow points to the ones out of sight. `REFERENCE` is the price that the exchange works out the range from: the limit that caused the pause, which is usually close to the last trade. It is not where the stock is expected to open.
- If the exchange finds no price in the range, the pause takes 5 minutes more and the range gets wider on one side. The bar says so, but the new price on that side is not known. After a second time the stock can reopen at any moment.
- Other halts, such as for news, show the reason, without a countdown or a range. Nasdaq has a range for those too, but Alpaca does not send it.
- The reason, the range and the reference price come from Alpaca, and Genesis works out the range by the exchanges' rules. They come with its paid plan for all exchanges. Without them the ladder only shows that the stock is halted, which comes from Schwab.
- Neither service has the expected opening price or the number of shares on each side (the imbalance). The exchanges sell those as separate feeds.
- Genesis does not hold orders back during a halt: real ones go to Schwab as always. Simulated orders wait and fill after the reopening.

**Orders** (simulated, or real after clicking **Go live**)
- Click the ladder to place limits and stops, drag an order to move it, click its × to cancel it
- One-click buttons for the bid, the ask and market orders
- Flatten and Reverse
- A bell and a green message with the price whenever an order fills, simulated or real. Orders placed in thinkorswim count too.
- Long and short positions. Genesis does not check whether a stock can be sold short: a short sale goes out like any other order, and if Schwab refuses it, the ladder shows its reason.
- A badge at the top of the ladder says whether the stock is easy to borrow (green), hard to borrow (amber, with the rate for a year) or not available to borrow (red). `SSR` means that the short sale restriction is on: the exchanges then only take short sales with a limit above the bid. The badges are only for your information.
- Simulated orders fill at the prices on the ladder: at Alpaca's live quotes with its feed of all exchanges, otherwise at Schwab's. Each quote fills at most 300 shares of an order, so larger orders fill in parts.
- Pre-market, regular and after-hours sessions

**Scanner**

![The scanner: stocks that run right now, the movers of the day and the halted stocks](docs/scanner.png)

- **Scanner** in the top bar opens it in a window of its own. Click a stock to load it in the ladder you used last.
- It works by itself while its window is open, also behind other windows. There is nothing to refresh.
- **Running now** lists a stock the moment it starts to run: up at least 5% from its lowest price within the last 2 minutes, and trading at least 5 times as fast as usual. You set the percentage and the minutes. Genesis listens to every single trade of all stocks at your prices for that, so there is no delay beyond Alpaca's own. A sound goes with it if the stock did not run in the last 10 minutes, and **Sound** switches it off.
- On the trades of two days in December 2026 that gave about 250 sounds a day with the numbers it starts with, a third of them before 10 AM. **A run is no advice to buy**: 10 minutes later half of those stocks were lower than when they were listed.
- **Movers of the day** are the stocks that are up a lot since yesterday's close on unusual volume, pre-market included. It looks at all US stocks every 3 seconds. You set the change, the volume, and whether there must be news since the last close.
- The price and the largest float at the top count for both lists. An empty box means that it does not matter. A stock that has just come into a list has its symbol in another color for a minute.
- The movers start with $1 to $20, up at least 10%, at least 5 times the usual volume and a float of up to 20 million. **Usual** returns to that. Those are common numbers to begin with. Nothing shows that they work better than others.
- The volume is compared with a whole usual day, so early in the morning only few stocks reach 5 times. Lower the number for pre-market.
- A stock whose float is not known stays in the list. That is the case without a Massive key, and on the day of a split.
- **Halts** lists every stock that is halted in the US, with the reason and when it can reopen. It comes from Alpaca and from Nasdaq's public list, which also has the halts from before Genesis was started. Stocks that trade again stay for 5 minutes.
- **Halt alarm** plays a sound when the stock of one of your ladders gets within 1% of the price at which it pauses, also while the scanner is closed.
- It only looks for stocks while it is open. Both lists of moving stocks need Alpaca's feed of all exchanges.

**Blotter**

![The blotter, with the day's orders above and the profit or loss of each stock below](docs/blotter.png)

- **Blotter** in the top bar opens it in a window of its own. There is one for all ladders.
- The day's orders in the whole account, newest first, in three groups: active orders, filled orders (your trades), and cancelled or rejected ones. Click a group to fold it. Orders from earlier days are there too while they are open.
- The red **Cancel** button at the end of an active order cancels it at once, on any stock, whether it came from a ladder or from thinkorswim. On **Schwab** that is a real order, also while every ladder is simulated. If orders move up or down just as you click, it cancels the one that was under the mouse before. The blotter never sends new orders.
- Below that is today's profit or loss: each stock you traded, what you realized, what is still open, and the total at the bottom. Open positions follow the live price.
- **Simulated** and **Schwab** pick the account. It opens with your Schwab account, also while every ladder is simulated, and returns to it when a ladder goes live. Simulated orders and positions start again at every launch.
- For the Schwab account, orders and fills come from Schwab every 3 seconds, also those placed in thinkorswim. Nothing is kept on your Mac. After a restart the whole day is there again, usually within a few seconds.
- Schwab gives a profit for the day only for positions, not for each stock you traded. So Genesis works it out from Schwab's fills, before fees. Shares you held overnight count from yesterday's close, and the rest at average cost. **Per Schwab** shows Schwab's own number where it has one, to compare.
- Stocks and funds only, no options.
- **Export…** saves your real trades to a CSV file that my trading journal Chronicles imports: today's, or those of as many trading days as you pick, up to 250. The file has every fill with its time in New York, whether it opened or closed a position, and the fees that Schwab charged. A year can take half a minute to read. Chronicles leaves out the fills it already has, so the days of two files may overlap. For each day use either Genesis or an account statement from thinkorswim, because it is not yet checked that both write every fill the same way. The button is only there while **Schwab** is picked: simulated trades cannot be exported.

**Charts**
- As many as you like to the left of the ladder, always on the window's symbol. **Add chart** adds one, × closes it.
- Drag a chart by its top bar to dock it: at any side of another chart, along a whole edge, or on the middle of another chart to swap the two. Drag the lines between them to resize.
- The arrows at the top right of a chart make it fill the window, and put it back. The ladder and tape keep running behind it.
- 10 seconds, 1, 5, 15 and 30 minutes, 1 hour and 1 day, for each chart on its own. Candles of 10 seconds are made from the trades of today, so they only go back to the start of the day and need Alpaca's feed of all exchanges.
- The menu next to them sets **how far back the chart goes**: 1 to 30 days with 1-minute candles, up to 90 days with 5 minutes, 180 days with 15 and 30 minutes, 360 days with 1 hour, and 3 months to all of the history with daily ones. Each timeframe keeps its own choice. A chart begins with 5 days for 1 minute, 10 for 5 minutes, 20 for 15 minutes, 30 for 30 minutes, 90 for 1 hour and 1 year for daily candles. These are trading days, and today is one of them once the stock has traded.
- The **scroll bar** below the chart shows which part of that time you see. Drag it, or click anywhere on it. The chart ends at the first candle of that time: it neither scrolls nor zooms out any further. With everything in view there is nothing to scroll, and the bar is empty. **Latest** returns to the newest candle.
- **Studies** adds and removes volume, VWAP, MACD (12, 26, 9), EMAs of any length from 2 to 500, pivot levels and halt bands, also for each chart on its own. The box beside VWAP sets how thick its line is, from 1 to 9 pixels. A new chart has volume, VWAP, MACD, the 9 and 20 EMA and pivot levels. The line of a study gets thicker while the mouse is on it.
- Volume and MACD have their own sections below the candles, volume first. Each volume bar is green or red like its candle. The scale goes up to the highest bar in view. The closing auction at 4 PM is often so large that the other bars look small next to it; scroll or zoom past it to see them better. Each section has a strip on top with its numbers. Drag the top edge of a strip to resize the section.
- The top left of a chart shows the open, high, low, close and range (high minus low) of the candle under the mouse, or of the newest one. The volume and the MACD show theirs in the strips above their sections.
- The scale on the right shows where each study is now, in the color of its line. That stays the newest number while you look at older candles.
- **Pivot levels** are the prices where the stock stopped or turned. Genesis finds them for every chart, in any timeframe. They go back to the first day of the stock, however far back the chart goes: all of its daily candles count, and on a chart with smaller candles also the newest days of those, to 5 days of 1 minute or 10 days of 5 minutes for example. Each is the high or the low of a candle, with its wick. Where many turns are close together there is one line for the whole area, at the one whose candle has the most volume. If several have about as much, it is at the one with the largest move, or the highest. Volume also helps to decide which areas get a line: a turn with many shares counts more than one with few, and so does a price where the stock turned many times. The lines go across the whole chart. Close to the price there are more of them than far away from it, because those come from the last year and the others from the large turns of 5 years and of all years. Where lines would be on top of each other on the screen, only the strongest is there, and the others come as you zoom in. They change with each finished candle. A turn right next to a level of your own, or to a key level that is shown, gets no line. **Pivot levels** in the **Studies** menu switches them off or on for that chart. Drag one up or down to another price and it becomes a price level of your own there. Point at one for the **×** that removes it and the **✓** that makes it your own where it is. One that you moved or removed stays away on all charts of the stock and on the ladder, also at the next launch. **Bring back** beside **Pivot levels** in the Studies menu shows them again.
- **Generate levels** on any chart offers the same pivot levels as dashed lines, for you to keep, also those that you removed. Meanwhile the yellow ones are away on that chart. Drag one to move it. Point at one for the **×** that removes it and the **✓** that saves only this one. **Save** keeps all that are left, also those above and below what you see, and **Discard** puts them away. Saved ones are price levels of your own: they are on every chart of the stock and on the ladder, also at the next launch. Dashed ones stay while you look at another timeframe, but not with another stock. Pressing the button again later only offers levels where you have none yet.
- **Halt bands** are the highest and the lowest price at which the stock can trade at the moment, as two gray lines around the candles from 9:30 AM to 4 PM. A stock that gets stuck at one of them pauses. They come from the exchanges, through Alpaca's feed of all exchanges, for any stock as soon as Genesis runs. Alpaca only sends changes, and nothing from before Genesis was started. Candles without them get an estimate by the exchanges' rules, with ≈ in front of the numbers at the top left. It was within about 1% of the real bands for 9 out of 10 stocks. For large companies above $3 and for funds with leverage it takes the wrong percentage until the first real band comes, which then corrects the whole day. The scale makes room for the bands when they are close. Otherwise only the numbers at the top left tell where they are.
- Your average price and open orders as lines, and the [key levels](#what-it-does)
- **VIEW HIGH** and **VIEW LOW** are the highest and the lowest price of the candles that you see, wicks included. With 5 days in view they are those of the 5 days. They change as you scroll and zoom, and each chart has its own, so the ladder does not show them. They belong to **Key levels** in the **Studies** menu. If one is also the high of today, for example, one line has both names. Where the scale on the right has no room for all prices, some levels only show their line, so that these two stay in sight.
- **Your trades of today as arrows**: green and up where you bought, red and down where you sold. They come from the ladder's account, so orders from thinkorswim count too. Point at a candle to see the shares and prices at the top left. **Your trades** in the Studies menu switches them off or on, on all charts.
- Pre-market and after hours have a light gray background, so regular hours stand out. That also goes for nights, weekends and holidays, and for the afternoon of days when the market closes at 1 PM. It fades away as you zoom out so far that days are only a few pixels wide.
- **Price levels and lines** of your own: click the level or the line button next to **Studies**, then the chart. A level takes one click, a line two, and both go on across the whole chart. Close to the open, high, low or close of a candle they snap to it, also when you move a whole line; hold Option to place them freely. Drag them to move them, and point at one for the × that removes it. Each change is saved at once. They belong to the stock: every chart of it shows them, in every timeframe and window, and the ladder shows the levels, and they are there again at the next launch. The color box beside the two buttons sets one color for all of them, on every chart and the ladder.
- **Select several lines** with Shift and a click on each: price levels, lines, pivot levels and dashed ones, all at once if you like. A click without Shift selects only that one. The **Delete** key or the **Delete** button at the bottom of the chart removes all that are selected. Shift and a click on a selected one takes it out again. Escape, **Deselect**, or a click beside all lines or anywhere outside the chart ends the selection; moving and zooming the chart does not. There is no undo.
- Dragging a level **sideways** moves the chart, as it does beside the lines. A line moves once the mouse is 4 pixels from where you pressed, so a click never does.
- Scroll the mouse wheel on the chart to **zoom**, all the way out to the first candle of its time. While the newest candle is in view it stays at the right; further back the chart zooms around the mouse. The candles keep the size you picked. Prices rescale to what is in view, with the VWAP and the EMAs, so one that is far away makes the candles smaller. Drag the scale on the right to stretch or squeeze them yourself.
- A chart opens with one candle for each pixel of its width, so a wider chart shows more of the time you picked, or all of it if it fits. It stays like that when you resize the window, until you zoom.
- **Double-click the candles, the volume or the MACD to reset the chart** to that zoom, with prices that rescale by themselves again. On the scale at the right a double click resets only the prices, and on the time scale only the zoom. The right edge stays where you are; **Latest** goes to the newest candle.
- With **All**, daily candles go back as far as Schwab has prices, for older companies to the 1980s.
- Prices come from Schwab. Minute candles that it no longer has come from Alpaca, whose free plan is enough. **Trades reported at an average price make no wicks**: with a feed of all exchanges, minute candles leave out prices that only Schwab has. With such a feed the newest candle follows each trade; otherwise it follows Schwab's quotes, about once a second. Minute charts include pre-market and after hours, and so do their studies. VWAP starts over each day with the first pre-market trade.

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
- Trades at or above the ask in green, at or below the bid in red. Both come from Alpaca, and each trade counts against the bid and ask at the moment it happened, also if newer ones are here already or the trade is reported some seconds late. Alpaca does not send the side of a trade itself. A trade stays white if it is between the two, or if it is reported so late that its quote is not known any more (over about 15 seconds).
- A bar on top with the **speed of the tape**: trades per second over the last 10 seconds, and the shares bought and sold in the last 30. The size filter does not change it.
- Minimum size filter
- Keeps the last 4 minutes. Scroll down to pause, press Home to return to the newest trade.
- Says "No answer, trades may be missing" when Alpaca's server does not answer for 5 seconds. After 10 seconds Genesis connects again.

**Windows**
- **New window** (Cmd+N) opens another ladder, with its own symbol and its own choice between simulated and real orders
- The windows that were open when you quit (Cmd+Q) come back at the next launch, with their positions, sizes, symbols, charts and news, and also the order quantity, price step, tape columns and minimum trade size. They always start with simulated orders and Auto Send off, and not in full screen. A window you close on its own (Cmd+W) does not come back, unless it was the last one. The blotter and the scanner also return if they were open.
- Two windows on the same stock show the same orders, if both are simulated or both real. Flatten in one also cancels orders sent from the other.
- The top bar shows whether Schwab and Alpaca are connected. Click it to log in or change keys.
- The chip icon at the top right shows how much processor time and memory Genesis uses, all windows together. 100% is one full core, as in Activity Monitor. Click it to [choose how much memory](#memory-and-other-java-options) Genesis may take.

## Try it

You need macOS and an installed JDK 17 or later to start Gradle. Gradle downloads Java 25 for the app itself.

The simulated market needs no accounts or keys:

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 17+)
./gradlew run --args='--feed=replay'
```

Type a symbol and press Return or Tab. For a share class, `BRK.B` and `BRK/B` both work. Emptying the box clears the ladder and tape. Any symbol works on the simulated market. `HALT` acts out halts, faster than real ones, and three others act out the short selling rules: `HARD` (hard to borrow), `NOSHORT` (cannot be shorted) and `SSR` (short sale restriction).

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
| `Genesis (view only)` | Your real Schwab position and orders, without order entry |
| `Check 1: connections` | Tests the Schwab login, account access and market hours, and shows how far back prices go |
| `Check 2: preview orders` | Asks for a symbol and price, and has Schwab check 1-share orders without placing them |
| `Check 3: news` | Asks for a symbol and lists the news that each source has for it. Quit Genesis first. |
| `Package (DMG)` | Builds the DMG, in `build/packages` |

### Options

Pass these through `--args='...'`:

| Option | Effect |
|---|---|
| `--feed=sip` | Live trades from all US exchanges, with Schwab depth. This is the default, and needs a paid Alpaca plan. |
| `--feed=iex` | The same with only the trades on IEX, from Alpaca's free plan |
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
- **Auto Send** is off at every launch, so each order asks first. Escape dismisses the question. With it on, every order goes out with one click, also a short sale.
- **REG** orders work in regular hours only. **EXT** orders also work pre-market and after hours.
- Outside regular hours, Flatten and Reverse use a limit 0.5% through the bid or ask, because market orders are not accepted then. It may not fill completely.
- **There are no limits on order size, position size or distance from the market.**

## Live data

You need a Schwab developer app with Trader API access (callback `https://127.0.0.1:8182`) and an Alpaca account. Trades of all exchanges need a paid Alpaca plan. With a free one, start Genesis with `--feed=iex`.

1. Start Genesis with `./gradlew run` and click **Schwab / Alpaca** in the top bar.
2. Paste the keys from Schwab and Alpaca and save them.
3. Click **Log in to Schwab**. Your browser opens Schwab's own page, so Genesis never sees your password. After you approve, the browser warns about the certificate of 127.0.0.1. That is Genesis on your own Mac: continue anyway. If that page does not load, copy its address and paste it in Genesis.
4. For press releases, start the trial at [marketnewsapi.com](https://marketnewsapi.com), create a key and save it under **MarketNewsAPI**. This is optional.
5. For the float and the short interest, create a free account at [massive.com](https://massive.com) (formerly Polygon), copy its key and save it under **Massive**. This is optional.
6. For SEC filings and signs of dilution, enter an email address under **SEC**. The service has no keys, but the SEC asks every program for an address to write to if it causes trouble. Genesis sends it to the SEC with each request, and to nobody else. Without it, there are no filings and no signs of dilution, and the rest works as usual.

Open ladders then connect by themselves. A Schwab login lasts about 7 days. The top bar turns orange a day before it ends, and logging in again at any time renews it.

Keys, logins and the email address are kept only in the macOS Keychain, never in this repository. The paid feed runs from 4:00 AM to 8:00 PM ET. The free one, IEX, covers a small share of all trades and runs from 8:00 AM to 5:00 PM ET.

The keys, the login and the checks from the terminal:

```bash
./measure keys     # store the keys
./measure login    # log in to Schwab
./measure check    # test the connections
./measure news SYMBOL    # list the news from each source
./measure preview SYMBOL PRICE    # have Schwab check 1-share orders without placing them
```

### Real orders

Click **Go live** at the top right. There is no further question: that window turns red, its Auto Send goes off, and its orders now go to Schwab with real money. Other windows stay as they are. This is only offered on the live feeds, and every launch and every new window starts simulated. Work through [the checklist](docs/first-live-orders.md) with 1 share first.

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
| `scanner` | The movers and the halted stocks, without UI code |
| `facts` | Float, short interest, splits and signs of dilution, without UI code |
| `schwab`, `alpaca`, `marketnews`, `sec`, `massive` | Connections to the five services. Only `SchwabGateway` can send real orders. |
| `net` | JSON, file and WebSocket helpers |
| `connections` | What is connected, and what is missing. No UI code |
| `secrets` | Keys and logins in the macOS Keychain |
| `measure` | The `./measure` tool |

Order requests are logged in `~/Library/Logs/Genesis`, in separate files for simulated and live orders. The open windows are saved in `~/Library/Application Support/Genesis/windows.json`; delete it to start with one window. Your price levels and lines are next to it, in `drawings.json`.

The charts are drawn by [Lightweight Charts](https://www.tradingview.com/lightweight-charts/) from TradingView, which is included under the Apache License 2.0. Its [license](src/main/resources/com/heuzey/genesis/ui/lightweight-charts.LICENSE.txt) is next to it.
