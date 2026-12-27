# First live orders

A checklist for trying real orders by hand, with 1 share. Keep thinkorswim open beside Genesis and compare after every step: order type, price, session, status and fills must match. Stop at the first difference and cancel in thinkorswim.

## Before the first order

- [ ] Schwab and Alpaca are both green in the top bar
- [ ] The Mac's sound is on: every fill should ring, with the same price as in thinkorswim
- [ ] `./measure check` passes
- [ ] `./gradlew run --args='--view-only'` shows the same position and orders as thinkorswim
- [ ] Open a second window (Cmd+N) with another stock: both ladders and both tapes keep updating
- [ ] `./measure preview SYMBOL PRICE` with a price below the market. Nothing is ordered. The buys should say `OK`. Sells and covers may be refused without a matching position.
- [ ] Run it again between 7:00 and 8:00 AM ET. It shows whether Schwab takes `EXT` orders that early.

## Regular hours

Start with `./gradlew run`, load a liquid stock priced over $1, set the quantity to 1, and click **Go live**, which switches at once. Leave Auto Send off.

- [ ] Buy limit far below the market: it appears in thinkorswim
- [ ] Drag it one level: the price changes in thinkorswim, and there is still only one order
- [ ] Cancel it with the ×
- [ ] Buy limit far below the market with Auto Send on, and Cancel all right after: nothing stays open in thinkorswim. Then turn Auto Send off again
- [ ] Buy stop above the market, then cancel it
- [ ] Buy Ask: it fills, and the position and average price match
- [ ] Join Ask, then Flatten: the order is cancelled and the position closed
- [ ] Place an order in thinkorswim: it appears on the ladder within a few seconds
- [ ] Drag a good-till-cancelled order from thinkorswim: Genesis refuses

## Blotter

Open **Blotter** in the top bar after a few trades, on **Schwab**.

- [ ] Every order of the day is there, also those from thinkorswim, with the right group, time and average price
- [ ] **Cancel** at the end of an active order cancels it, also one placed in thinkorswim, and with every ladder on simulated
- [ ] The profit or loss of each stock matches thinkorswim, apart from fees
- [ ] Compare **Per Schwab** with **Day P/L** for a position that you closed in part, and for one that you closed completely

## A halt

If a stock you have open is halted (often in the first half hour, in small stocks that move fast):

- [ ] The bar above the ladder appears within a second or two, with the same reason as in thinkorswim
- [ ] It opens again inside the range that the ladder showed, unless the pause was extended

## Extended hours

- [ ] Buy limit far below the market with `EXT`, drag it, cancel it
- [ ] Buy Ask, then Flatten: a limit order closes the position
- [ ] Buy MKT and Sell MKT are off

## Short selling

Use an easy-to-borrow stock, in regular hours, while flat.

- [ ] Sell Bid: thinkorswim shows a short sale
- [ ] The position shows as short
- [ ] Buy Ask: it is sent as a cover, and the position is flat
- [ ] Short again, then Flatten

## If something goes wrong

- **"No answer about the last order"**: Genesis is looking for it and will not send it again. If it asks you to check, look in thinkorswim before pressing "It does not exist".
- **Genesis closes or loses its connection**: orders stay at Schwab. Manage them in thinkorswim.
- Every request and answer is in `~/Library/Logs/Genesis/live-<date>.log`, without account numbers.
