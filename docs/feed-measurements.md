# Feed measurements

Milestone 1 results. `./measure run` adds a section to the end of this file for each run.

## Runs needed

Use one busy and one quiet stock, 10 minutes each, on a normal trading day.

| Session (ET) | Busy stock | Quiet stock |
|---|---|---|
| Pre-market, 8:00 to 9:25 AM | | |
| Regular hours, 9:30 AM to 4:00 PM | | |
| After-hours, 4:05 to 5:00 PM | | |

Alpaca's free IEX feed only runs from 8:00 AM to 5:00 PM ET, so these windows cover every feed at once.

## Reading the numbers

- **Gap** is the time between two updates. A gap p50 near 1000 ms means about one update a second.
- **Delay** is arrival time minus the sender's own timestamp. It includes any clock error, which each run notes.
- **Level-one rows:** "all" counts every message. The two rows under it count only messages that changed the bid or ask, or the last trade.
- **Snapshots:** the first message from each Schwab service can hold old data, so it is left out of the rate and delay.
- **Same venue in both books:** a frequent match with an identical size shows that merging the books would count that venue twice. The ladder therefore counts a venue once per price (`SharedVenues`), if it has the same name in both books.
- **Sizes:** if every size is a multiple of 100, the feed may be rounding to round lots. If sizes look 100 times too small, they are in lots. Compare with thinkorswim to be sure.

## Decision

Not made yet. The options are in section 3 of the plan.

## Results
