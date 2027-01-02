// Draws what ChartPane sends. A row is [time, open, high, low, close, volume, opens, closes, ...the numbers of each study],
// with null where there is none. Regular hours begin and end within the candle at opens and closes, each from 0 to 1. Times are New York time written as if it were UTC, because the library only shows UTC.
// The app has more rows than it sends: this page tells it what the user looks at, and gets the rows around that.
'use strict';

const L = LightweightCharts;
const UP = '#3fb950', DOWN = '#f85149';
const FAST = '#388bfd', SLOW = '#db6d28';
const GRID = 'rgba(139, 148, 158, 0.07)';
/** Around each pane, and around the strips in the page's style. */
const FRAME = '#57606a';
/** The height of a strip, and the least that a pane must have for one. */
const STRIP = 22, LEAST = 56;
const TIME = 0, OPEN = 1, HIGH = 2, LOW = 3, CLOSE = 4, VOLUME = 5, OPENS = 6, CLOSES = 7;
/** How thick the lines of the studies are, in pixels, unless the app says otherwise. */
const THICK = 2;
/** How many rows the live series begin with. */
const LIVE = 60;
/** Replacing this many rows, old and new ones together, is faster on a new chart. */
const MANY = 4000;
/** Pixels from one candle to the next: the least before the page knows how many there are, and what a new chart of the library begins with. */
const CLOSEST = 0.05, SPACING = 6;
/** The part of a section's height that stays free above what it shows, and below it. */
const ROOM = 0.04;
/** Half the width of the arrow for a fill, and its colors, which are those of the ladder's orders. */
const ARROW = 5, BOUGHT = '#176f2c', SOLD = '#a02020';
/** The size of all text that the library draws, and the height that this gives a price on the scale, in pixels. */
const TEXT = 11, LABEL = TEXT * 17 / 12;
/** Empty places after the newest candle. */
const AFTER = 6;

let chart = null;
/** As sent: kind, name, color, column (the place of the study's first number in a row), and width if its line is not as thick as the others. */
let studies = [];
/** Each thing that is drawn: its pane, what it shows for a row, and its two series. */
let parts = [];
let candles = null;
/** The lines of the studies: the pane, the column of each line, how thick they are, and the series that draw them. The page itself draws those without series. */
let curves = [];
/** The one under the mouse, which is thicker, or null. */
let over = null;
/** How close to a line the mouse must be, and how much thicker that makes it, in pixels. */
const BESIDE = 4, THICKER = 1.5;
/** The newest numbers of the studies on the price scales: the line that carries each, what it shows for a row, and its color. */
let labels = [];
let rows = [];
let places = new Map();
let digits = 2;
/** How many more rows the chart has before and after these. */
let before = 0, after = 0;
/** How wide the panes were at the last change of the view, whether all of the chart's time was in it, and whether it had its {@link usual} size. */
let fitted = {width: 0, whole: false, usual: true};
/** Where the user wants to go with the bar below the chart, counted in rows from the end of all, and how many are in view there. Or null. */
let wish = null;
/** True until the app has sent the rows for that. */
let waiting = false;
/** Where on the bar's thumb the mouse holds it, or null. */
let grip = null;
/** The row under the mouse, or null. */
let pointed = null;
/** Where the crosshair is: a point, and its pane. Or null. */
let cross = null;
/** True while the app takes the crosshair away for a moment. For everything else it is still there. */
let lifted = false;
let marks = [];
/** What the user bought and sold: time, price, shares, and whether it was bought. Oldest first. */
let fills = [];
/** The same by the place of their row, added up for each side: {bought, sold}, each with shares and the average price, or null. */
let filled = new Map();
/** No candle lasts longer than this, in seconds. */
let longest = 86400;
/**
 * The levels that the app found, the strongest first, as shapes that the user can take hold of like his own. An id is p and the price
 * where the app found it.
 */
let found = [];
let foundInk = '#c9d147';
/** Those that had a place on the scale at the last {@link refresh}. */
let tagged = [];
/** The highest and the lowest price of the candles in view, or nothing if they are not marked, and their color, or null. */
let edges = [], edgeInk = null;
/** A level that the app found has no line of its own this close to one of them, as a part of the price. */
let beside = 0;
/** The prices of levels that are not on the scale, because it has no room for them. */
let crowded = [];
/** Where the chart is gray, because it is outside regular hours: from one place to another, also in the middle of a candle. */
let outside = [];
let lines = [];
/** The view to go back to after a new setup, or null. */
let back = null;
/** True while the app has newer rows than these. */
let cut = false;
/** The timer that will tell the app about a new view, or null. */
let telling = null;
/** The volume's and the MACD's parts of the height, as the app knows them. */
let heights = {};
/** What the user drew: an id with a price, or with two ends, each a place among the rows and a price. And the levels that the app offers and that are not saved yet: those are offered. */
let drawn = [];
/** The color of all of it, as the user chose it, and one for text on it. */
let ink = '#bc8cff', onInk = '#0d1117';
/** What the next clicks draw, level or line, or null. */
let tool = null;
/** Whether the last click, or one just before it, drew something. Then it is no double click on the chart. */
let drew = false;
/** The shape that is being drawn, or null. */
let draft = null;
/** What the mouse is dragging: the shape, which part of it, and where that began. Or null. */
let drag = null;
/** The shape under the mouse, or null, and where the mouse came to it. */
let near = null;
let touched = {x: 0, y: 0};
/** The ids of the shapes that the user selected, with a click for one and Shift for several. */
let picked = new Set();
/** Where the mouse went down beside all shapes, or null. */
let pressed = null;
/** Within this many pixels of where the mouse went down it is a click, and nothing moves. */
const SLIP = 4;
/** True while the library gets a press that a shape had first. */
let passing = false;

/** The point of a candle that the mouse has caught, with its name, or null. */
let caught = null;
/** The points that can be caught, and how close the mouse must be, in pixels. */
const POINTS = [[HIGH, 'High'], [LOW, 'Low'], [CLOSE, 'Close'], [OPEN, 'Open']];
const CATCH = 9;

const get = id => document.getElementById(id);
const has = kind => studies.some(s => s.kind === kind);
const halts = () => studies.find(s => s.kind === 'HALT_BANDS');
/** The studies with a pane of their own below the candles, from top to bottom. */
const below = () => ['volume', 'macd'].filter(name => has(name.toUpperCase()));

/** What the user looks at: the row in the middle, and how far the view goes. Null if there is nothing to see. */
function look() {
    const range = chart && rows.length ? chart.timeScale().getVisibleLogicalRange() : null;
    if (!range) {
        return null;
    }
    const middle = Math.min(rows.length - 1, Math.max(0, Math.round((range.from + range.to) / 2)));
    return {
        middle, time: rows[middle][TIME], from: range.from, to: range.to, length: rows.length, newest: !cut && range.to >= rows.length - 1,
        // As far out as it goes: all fits, even if the app has not sent it all, or it is not in the middle of the view.
        fits: range.to - range.from + 1 >= total() + AFTER - 1,
        first: rows[0][TIME], whole: before === 0 && !cut && range.from < 0.5 && range.to >= rows.length - 1, cut,
    };
}

/** Tells the app, but not for every step of a drag. */
function tell() {
    if (telling === null) {
        telling = setTimeout(() => {
            telling = null;
            const view = waiting ? null : look();
            if (view) {
                const from = view.fits ? -before : view.from, to = view.fits && after > 0 ? rows.length - 1 + after : view.to;
                alert('view ' + from.toFixed(2) + ' ' + to.toFixed(2));
            }
        }, 80);
    }
}

/**
 * Starts over with these studies. The rows must follow, because their columns belong to the studies.
 * The heights are the parts of it that the volume and the MACD get, if they are there.
 */
function setup(chosen, newHeights) {
    back = look() || back;
    if (chart) {
        leave(chart);
    }
    studies = chosen;
    heights = newHeights;
    rows = [];
    lines = [];
    pointed = null;
    cross = null;
    curves = [];
    over = null;
    before = 0;
    after = 0;
    chart = L.createChart(get('chart'), {
        autoSize: true,
        // Otherwise the candles cover the lines of the studies while the mouse is on them.
        hoveredSeriesOnTop: false,
        layout: {
            background: {color: '#0d1117'}, textColor: '#8b949e', fontSize: TEXT, fontFamily: '-apple-system, sans-serif',
            panes: {separatorColor: FRAME, separatorHoverColor: 'rgba(139, 148, 158, 0.2)'},
        },
        // See-through, so that it also shows on the gray background.
        grid: {vertLines: {color: GRID}, horzLines: {color: GRID}},
        crosshair: {mode: L.CrosshairMode.Normal},
        rightPriceScale: {borderColor: FRAME, minimumWidth: 64},
        // The page does more on a double click, see reset.
        handleScale: {axisDoubleClickReset: false},
        // Zoomed far out, many candles share a pixel. The library then draws them as one from their highest to their lowest price,
        // which looks the same and takes much less time. The rows stay as they are.
        timeScale: {borderColor: FRAME, rightOffset: AFTER, barSpacing: SPACING, minBarSpacing: CLOSEST, enableConflation: true},
    });

    const quiet = {lastValueVisible: false, priceLineVisible: false};
    const line = (color, width) => ({...quiet, color, lineWidth: width, crosshairMarkerVisible: false});
    const point = column => row => row[column] === null ? {time: row[TIME]} : {time: row[TIME], value: row[column]};
    // The library goes through a whole series for every change, which would hold up the ladder. So the older rows have a
    // series of their own that stays as it is, and only the short one with the newest rows changes.
    const part = (pane, kind, look, value) => ({
        pane, value, joined: kind === L.LineSeries,
        old: chart.addSeries(kind, {...look, ...quiet}, pane), live: chart.addSeries(kind, look, pane),
    });

    // Adds a line of a study, with the number in this column.
    const curve = (pane, kind, column, color, width, more = {}) => {
        const p = part(pane, L.LineSeries, {...line(color, width), ...more}, point(column));
        parts.push(p);
        curves.push({pane, kind, columns: [column], width, series: [p.live, p.old]});
    };

    labels = [];
    const label = (series, value, color) => labels.push({series, value, color, shown: null,
        line: series.createPriceLine({price: 0, title: '', lineVisible: false, axisLabelVisible: false})});
    // From back to front.
    parts = [];
    const main = part(0, L.CandlestickSeries, {upColor: UP, downColor: DOWN, wickUpColor: UP, wickDownColor: DOWN, borderVisible: false, autoscaleInfoProvider: candleScale},
        r => ({time: r[TIME], open: r[OPEN], high: r[HIGH], low: r[LOW], close: r[CLOSE]}));
    candles = main.live;
    candles.priceScale().applyOptions({scaleMargins: {top: ROOM, bottom: ROOM}});
    parts.push(main);
    for (const s of studies.filter(s => s.kind === 'EMA' || s.kind === 'VWAP')) {
        // They count for the price scale too, see candleScale.
        curve(0, s.kind, s.column, s.color, s.width || THICK, {autoscaleInfoProvider: () => null});
        label(candles, r => r[s.column], () => s.color);
    }
    const halt = halts();
    if (halt) {
        curves.push({pane: 0, kind: halt.kind, columns: [halt.column, halt.column + 1], width: THICK, series: []});
        label(candles, r => r[halt.column], () => halt.color);
        label(candles, r => r[halt.column + 1], () => halt.color);
    }
    if (has('VOLUME')) {
        // Each bar has the color of its candle.
        // Of bars that share a pixel the library would only draw the last one, and not the highest.
        const volume = part(1, L.HistogramSeries, {...quiet, priceFormat: {type: 'volume'}, autoscaleInfoProvider: volumeScale, conflationThresholdFactor: 0},
            r => ({time: r[TIME], value: r[VOLUME], color: r[CLOSE] >= r[OPEN] ? UP : DOWN}));
        volume.whole = true;
        parts.push(volume);
        label(volume.live, r => r[VOLUME], r => r[CLOSE] >= r[OPEN] ? UP : DOWN);
    }
    const lowest = below().length;
    for (const s of studies.filter(s => s.kind === 'MACD')) {
        parts.push(part(lowest, L.HistogramSeries, quiet, (r, i) => {
            const value = histogram(r, s);
            if (value === null) {
                return {time: r[TIME]};
            }
            // Faint while it shrinks, so a turn is easy to see.
            const before = i > 0 ? histogram(rows[i - 1], s) : null;
            const grows = before === null || Math.abs(value) >= Math.abs(before);
            return {time: r[TIME], value, color: (value >= 0 ? 'rgba(63, 185, 80, ' : 'rgba(248, 81, 73, ') + (grows ? 0.75 : 0.35) + ')'};
        }));
        const bars = parts[parts.length - 1].live;
        curve(lowest, s.kind, s.column + 1, SLOW, THICK);
        curve(lowest, s.kind, s.column, FAST, THICK);
        label(bars, r => histogram(r, s), r => histogram(r, s) >= 0 ? UP : DOWN);
        label(bars, r => r[s.column + 1], () => SLOW);
        label(bars, r => r[s.column], () => FAST);
    }
    const lower = below().map(name => heights[name]);
    // The candles always keep some room.
    [Math.max(0.1, lower.reduce((left, height) => left - height, 1)), ...lower].forEach((height, i) => chart.panes()[i].setStretchFactor(height));

    chart.subscribeCrosshairMove(e => {
        if (lifted) {
            return;
        }
        const place = e.time === undefined ? undefined : places.get(e.time);
        pointed = place === undefined ? null : place;
        if (!e.point) {
            cross = null;
        } else if (e.sourceEvent) {
            // Otherwise it is not from the mouse, but the middle of the candle where the crosshair was put.
            cross = {...e.point, pane: e.paneIndex ?? 0};
        }
        // What the user draws comes first.
        hover(cross && !tool && !drag && !near ? curveAt(cross) : null);
        legend();
    });
    chart.timeScale().subscribeVisibleLogicalRangeChange(() => {
        get('latest').style.display = rows.length > 0 && (cut || chart.timeScale().scrollPosition() < -1) ? 'block' : 'none';
        if (cut) {
            legend();
        }
        remember();
        pointAt(near);
        bar();
        findEdges();
        tell();
    });
    // Also when the prices get longer. The library would move the first candles out of view.
    chart.timeScale().subscribeSizeChange(width => {
        const was = fitted;
        fitted = {...was, width};
        bounds();
        // A new chart tells its width too, and that is no change.
        if (rows.length && was.width !== width) {
            if (was.usual) {
                unzoom(chart.timeScale().getVisibleLogicalRange().to);
            } else if (was.whole) {
                fit();
            }
        }
        bar();
        tell();
    });
    tags = [];
    foundTags = [];
    edgeTags = [];
    candles.attachPrimitive(arrows);
    candles.attachPrimitive(sketch);
    chart.panes().forEach((pane, i) => pane.attachPrimitive({paneViews: () => i === 0 ? [shade, bands, foundLines] : [shade]}));
    mark(marks);
}

/** Changes the line of one kind of study, in pixels. */
function thickness(kind, width) {
    studies.filter(s => s.kind === kind).forEach(s => s.width = width);
    curves.filter(c => c.kind === kind).forEach(c => {
        c.width = width;
        stroke(c);
    });
}

const thick = curve => curve.width + (curve === over ? THICKER : 0);

function stroke(curve) {
    curve.series.forEach(s => s.applyOptions({lineWidth: thick(curve)}));
    if (curve.series.length === 0 && sketch.redraw) {
        sketch.redraw();
    }
}

/** Makes this line thicker, and the one before as it was. */
function hover(curve) {
    const before = over;
    over = curve;
    if (before !== curve) {
        [before, curve].filter(c => c !== null).forEach(stroke);
    }
}

/** The study's line at this point of a pane, or null. The library would say that it is a candle if the line goes through one. */
function curveAt({x, y, pane}) {
    const scale = chart.timeScale(), middle = scale.coordinateToLogical(x), around = Math.ceil(2 * BESIDE / scale.options().barSpacing) + 1;
    let found = null, least = BESIDE;
    for (const c of rows.length === 0 ? [] : curves.filter(c => c.pane === pane)) {
        const series = c.series[0] || candles;
        const at = (i, column) => [scale.logicalToCoordinate(i), series.priceToCoordinate(rows[i][column])];
        for (const column of c.columns) {
            for (let i = Math.max(1, middle - around); i <= Math.min(rows.length - 1, middle + around); i++) {
                if (goesOn(c, column, i)) {
                    const far = nearest([at(i - 1, column), at(i, column)], {x, y}).far - c.width / 2;
                    if (far < least) {
                        least = far;
                        found = c;
                    }
                }
            }
        }
    }
    return found;
}

/** Whether a line comes to this row from the one that is a step before. The halt bands end each day. */
function goesOn(curve, column, i, step = 1) {
    const day = i => Math.floor(rows[i][TIME] / 86400), from = i - step;
    return from >= 0 && rows[from][column] !== null && rows[i][column] !== null && (curve.kind !== 'HALT_BANDS' || day(from) === day(i));
}

/**
 * Puts the newest number of each study on its price scale, in the study's color. It stays while the user looks at older
 * candles, but not if these rows do not reach the newest one.
 */
function current() {
    const newest = cut ? undefined : rows[rows.length - 1];
    for (const l of labels) {
        const price = newest ? l.value(newest) : null, color = price === null ? null : l.color(newest), shown = price + ' ' + color;
        if (shown !== l.shown) {
            l.shown = shown;
            l.line.applyOptions(price === null ? {axisLabelVisible: false} : {price, color, axisLabelVisible: true});
        }
    }
}

const histogram = (row, macd) => row[macd.column + 1] === null ? null : row[macd.column] - row[macd.column + 1];

/**
 * Replaces all rows. Jumping shows them like a new chart, and otherwise the view stays where it is.
 *
 * @param earlier how many more rows there are before these
 * @param later   how many there are after them
 */
function show(all, isIntraday, decimals, jump, earlier, later, seconds) {
    const view = back || look();
    const under = pointed === null ? null : rows[pointed][TIME];
    // The library moves the crosshair with each series that gets new rows, which takes more time than all the rest.
    const held = cross;
    chart.clearCrosshairPosition();
    const unzoomed = fitted.usual;
    // The prices that the user has stretched, or null for a scale that follows the candles.
    const stretched = chart.panes().map((pane, i) => chart.priceScale('right', i)).map(scale => scale.options().autoScale ? null : scale.getVisibleRange());
    const renew = rows.length + all.length > MANY;
    if (renew) {
        // The library sorts all times again for each series that already has rows. The app sends none while the mouse drags the chart.
        setup(studies, heights);
    }
    const same = view !== null && all.length > 0 && view.whole && view.first === all[0][TIME];
    rows = all;
    longest = isIntraday ? 3600 : 86400;
    cut = later > 0;
    caught = null;
    places = new Map(rows.map((r, i) => [r[TIME], i]));
    pointed = under !== null && places.has(under) ? places.get(under) : null;
    findOutside();
    findFilled();
    if (draft && draft.ends && view && places.has(view.time)) {
        draft.ends.forEach(end => end[0] += places.get(view.time) - view.middle);
    }
    digits = decimals;
    const format = precision => ({priceFormat: {type: 'price', precision, minMove: 1 / 10 ** precision}});
    parts.filter(p => !p.whole).forEach(p => [p.old, p.live].forEach(s => s.applyOptions(format(p.pane === 0 ? digits : digits + 1))));
    chart.timeScale().applyOptions({timeVisible: isIntraday, secondsVisible: seconds === true});
    const split = Math.max(0, rows.length - LIVE);
    for (const p of parts) {
        const values = rows.map(p.value);
        // Both halves of a line have the row where they meet.
        p.old.setData(values.slice(0, split + (p.joined && split > 0 ? 1 : 0)));
        p.live.setData(values.slice(split));
    }
    current();
    // The last of these rows does not have the latest price.
    candles.applyOptions({lastValueVisible: !cut, priceLineVisible: !cut});
    before = earlier;
    after = later;
    // This must come before the view: it sets the distance between the candles again.
    bounds();
    const last = rows.length - 1;
    if (renew && !jump) {
        stretched.forEach((range, i) => range && chart.priceScale('right', i).setVisibleRange(range));
    }
    if (jump) {
        reset(Infinity);
    } else if (same && !cut && !wish) {
        stay(view);
    } else if (view && view.fits && !unzoomed && earlier === 0 && !cut && !wish) {
        fit();
    } else if (view && (view.newest && !cut || places.has(view.time))) {
        // Next to the newest candle the view follows it. Elsewhere it stays with the candle in the middle.
        let by = view.newest && !cut ? rows.length - view.length : places.get(view.time) - view.middle;
        if (view.cut && !cut) {
            // The user zoomed out past the rows that were there, and now these are the newest ones.
            by = Math.min(by, last + AFTER - view.to);
        }
        // The library only moves with its next frame, so this cannot ask it where the view is.
        if (unzoomed) {
            // There can be another number of candles in all now.
            unzoom(view.to + by);
        } else {
            chart.timeScale().setVisibleLogicalRange({from: view.from + by, to: view.to + by});
        }
    } else if (view) {
        // Only the zoom stays. These are rows for another place, and the view goes there next.
        chart.timeScale().setVisibleLogicalRange({from: last + AFTER - view.to + view.from, to: last + AFTER});
    }
    back = null;
    remember();
    go(true);
    putBack(held);
    if (jump) {
        // Those of another stock or timeframe.
        edges = [];
    }
    refresh();
    tell();
    legend();
    // Once more when the panes have their heights and the view has moved.
    requestAnimationFrame(() => {
        putBack(cross);
        findEdges();
        legend();
    });
}

/** How many rows the chart has in all, with those that only the app has. */
const total = () => before + rows.length + after;

/** From the app: how many more rows the chart has before and after these. */
function extent(earlier, later) {
    before = earlier;
    after = later;
    bounds();
    // For where the user wants to go there are no better rows, or they would have come with these numbers.
    go(false);
}

/** Goes on to where the user wants to go with the bar, once the app has answered. */
function go(isPossible) {
    if (waiting) {
        waiting = false;
        const next = wish;
        wish = null;
        if (next && isPossible) {
            scrollTo(next);
        }
    }
    bar();
}

/** The first row is the end on the left, and zooming out ends when all of them are in view. */
function bounds() {
    if (chart && rows.length) {
        const scale = chart.timeScale(), least = Math.min(SPACING, scale.width() / (total() + AFTER)), first = before === 0, now = scale.options();
        if (Math.abs(now.minBarSpacing - least) > 1e-9 || now.fixLeftEdge !== first) {
            chart.applyOptions({timeScale: {minBarSpacing: least, fixLeftEdge: first}});
        }
    }
}

const wide = () => chart.timeScale().width() || get('chart').clientWidth;

/** Brings all rows into view. */
function fit() {
    chart.timeScale().setVisibleLogicalRange({from: 0, to: rows.length + AFTER - 1});
}

/** How many candles a chart shows, with the empty places, until the user zooms: one for each pixel, or all if there are fewer. */
const usual = () => Math.min(Math.max(3, wide()), total() + AFTER);

/**
 * Zooms to that many. The app sends the rows that are missing.
 *
 * @param right where the right edge should be. It does not go past the newest candle
 */
function unzoom(right) {
    const count = usual(), to = Math.min(rows.length - 1 + after + AFTER, Math.max(right, count - 1 - before));
    chart.timeScale().setVisibleLogicalRange({from: to - count + 1, to});
}

/** Prices follow what is in view again, because the user may have stretched them. */
function rescale() {
    chart.panes().forEach((pane, i) => chart.priceScale('right', i).applyOptions({autoScale: true}));
}

/** What a double click in a section does, and how a chart begins. */
function reset(right) {
    wish = null;
    rescale();
    unzoom(right);
}

/** Not while the width changes, because the view is another one then before {@link unzoom}. */
function remember() {
    const width = wide(), view = look();
    if (view && (fitted.width === 0 || fitted.width === width)) {
        fitted = {width, whole: view.whole, usual: Math.abs(view.to - view.from + 1 - usual()) < 1};
    }
}

/**
 * After new candles, for a chart that had all of its time in view: it still has, as long as each candle has a pixel. If they
 * had less than that already, the user zoomed out to see all of it.
 */
function stay(view) {
    const last = rows.length - 1, to = Math.max(view.to, last + Math.min(AFTER, view.to - view.length + 1));
    if (chart.timeScale().width() / (to - view.from + 1) >= 1 || chart.timeScale().options().barSpacing < 0.99) {
        chart.timeScale().setVisibleLogicalRange({from: view.from, to});
    } else {
        const by = rows.length - view.length;
        chart.timeScale().setVisibleLogicalRange({from: view.from + by, to: view.to + by});
    }
}

// The bar below the chart

/** Which part of all rows is in view, all of it counted in rows: where it begins, how much it is, and of how many. Null if that is everything. */
function shown() {
    const range = chart && rows.length ? chart.timeScale().getVisibleLogicalRange() : null;
    if (!range || before === 0 && after === 0 && range.from < 0.5 && range.to > rows.length - 1.5) {
        return null;
    }
    const count = range.to - range.from + 1, from = wish ? total() - wish.fromEnd : before + range.from;
    return {from: Math.max(0, from), count, all: Math.max(total() + AFTER, from + count)};
}

/** How long the thumb is, and how far it can go, in pixels. */
function sizes({count, all}) {
    const width = chart.timeScale().width(), long = Math.min(width, Math.max(28, width * count / all));
    return {long, room: width - long};
}

function bar() {
    if (!chart) {
        return;
    }
    const part = shown(), thumb = get('thumb');
    get('scroll').style.width = chart.timeScale().width() + 'px';
    thumb.style.display = part ? 'block' : 'none';
    if (part) {
        const {long, room} = sizes(part);
        thumb.style.width = long + 'px';
        thumb.style.left = room * Math.min(1, part.from / Math.max(1, part.all - part.count)) + 'px';
    }
}

/** Goes to this place, as soon as its rows are here. */
function scrollTo(next) {
    const from = total() - next.fromEnd - before, to = from + next.count - 1;
    if ((from >= 0 || before === 0) && (to <= rows.length - 1 || after === 0)) {
        wish = null;
        chart.timeScale().scrollToPosition(to - rows.length + 1, false);
        return;
    }
    wish = next;
    if (!waiting) {
        waiting = true;
        // Later, because the app may just be sending rows.
        setTimeout(() => {
            if (wish) {
                const from = total() - wish.fromEnd - before;
                alert('scroll ' + from.toFixed(2) + ' ' + (from + wish.count - 1).toFixed(2));
            }
        });
    }
}

get('scroll').addEventListener('mousedown', e => {
    const part = shown();
    if (!part || e.button !== 0) {
        return;
    }
    const box = get('thumb').getBoundingClientRect(), inside = e.clientX >= box.left && e.clientX <= box.right;
    grip = inside ? e.clientX - box.left : box.width / 2;
    get('thumb').classList.add('held');
    slide(e);
});

/** The thumb follows the mouse. */
function slide(e) {
    const part = shown();
    if (part) {
        const {room} = sizes(part), at = room > 0 ? Math.min(1, Math.max(0, (e.clientX - grip) / room)) : 0;
        scrollTo({fromEnd: total() - at * (part.all - part.count), count: part.count});
        bar();
    }
}

document.addEventListener('mousemove', e => {
    if (grip !== null) {
        slide(e);
    }
});
document.addEventListener('mouseup', () => {
    grip = null;
    get('thumb').classList.remove('held');
});

/** Takes away a chart that has a successor. It stays in front until that one has drawn, or the page would flicker. */
function leave(old) {
    Object.assign(old.chartElement().style, {position: 'absolute', top: 0, left: 0, zIndex: 1, pointerEvents: 'none'});
    requestAnimationFrame(() => requestAnimationFrame(() => old.remove()));
}

/** What the library needs to put the crosshair at a point: the price, the time and the series. Null beside the candles. */
function aimAt(point) {
    const row = rows[chart.timeScale().coordinateToLogical(point.x)];
    const series = point.pane === 0 ? candles : parts.find(p => p.pane === point.pane).live;
    const price = series.coordinateToPrice(point.y);
    return row && price !== null ? [price, row[TIME], series] : null;
}

/** Puts the crosshair back to where the mouse is. The library only tells about moves of the mouse, so the rest must follow here. */
function putBack(point) {
    const aim = point && aimAt(point);
    if (aim) {
        chart.setCrosshairPosition(...aim);
        cross = point;
        pointed = places.get(aim[1]);
    }
}

/** Changes the newest rows, or adds some. */
function update(changed) {
    const count = rows.length, view = look();
    // As in show: with the crosshair this takes ten times as long. Beside the candles it could not be put back, so there it stays.
    const held = cross && aimAt(cross) ? cross : null;
    if (held) {
        lifted = true;
        chart.clearCrosshairPosition();
    }
    // While candles share a pixel, the library only takes changes to the newest one.
    const late = rows.length > 0 && changed[0][TIME] < rows[rows.length - 1][TIME];
    if (late) {
        chart.timeScale().applyOptions({enableConflation: false});
    }
    for (const row of changed) {
        const newest = rows.length === 0 || row[TIME] >= rows[rows.length - 1][TIME];
        let i = places.get(row[TIME]);
        if (i === undefined) {
            i = rows.length;
            places.set(row[TIME], i);
        }
        rows[i] = row;
        parts.forEach(p => p.live.update(p.value(row, i), !newest));
    }
    if (late) {
        chart.timeScale().applyOptions({enableConflation: true});
    }
    if (rows.length !== count) {
        findOutside();
        findFilled();
        bounds();
        if (view && view.whole && !cut && grip === null) {
            stay(view);
        }
        bar();
    }
    current();
    if (held) {
        putBack(held);
        lifted = false;
        if (rows.length !== count) {
            // The candles only move with the next frame, and then another one can be under the mouse.
            requestAnimationFrame(() => {
                putBack(cross);
                legend();
            });
        }
    }
    pointAt(near);
    findEdges();
    legend();
}

/** The places of the first and the last candle in view, also if only a part of it is. */
function inView() {
    const range = chart.timeScale().getVisibleLogicalRange();
    return range ? [Math.max(0, Math.floor(range.from)), Math.min(rows.length - 1, Math.ceil(range.to))] : [0, -1];
}

/**
 * From the lowest to the highest price in view, of the candles and of the studies' lines on them. The halt bands only count as
 * long as the candles keep half of the height. For most stocks they are far away, but close to the candles of one that moves fast.
 */
function candleScale() {
    const [first, last] = inView(), halt = halts();
    const columns = curves.filter(c => c.pane === 0 && c.kind !== 'HALT_BANDS').flatMap(c => c.columns);
    let low = Infinity, high = -Infinity, from = Infinity, to = -Infinity, down = Infinity, up = -Infinity;
    for (let i = first; i <= last; i++) {
        const r = rows[i];
        low = Math.min(low, r[LOW]);
        high = Math.max(high, r[HIGH]);
        for (const column of columns) {
            if (r[column] !== null) {
                from = Math.min(from, r[column]);
                to = Math.max(to, r[column]);
            }
        }
        if (halt && r[halt.column] !== null) {
            up = Math.max(up, r[halt.column]);
            down = Math.min(down, r[halt.column + 1]);
        }
    }
    if (low > high) {
        return null;
    }
    from = Math.min(from, low);
    to = Math.max(to, high);
    [from, to] = [[Math.min(from, down), Math.max(to, up)], [from, Math.max(to, up)], [Math.min(from, down), to]]
        .find(([a, b]) => b - a <= 2 * (high - low)) || [from, to];
    // A single price gets 5% on both sides.
    const more = from === to ? 0.05 * to : 0;
    return {priceRange: {minValue: from - more, maxValue: to + more}};
}

/** From zero to the largest volume in view. */
function volumeScale() {
    const [first, last] = inView();
    let most = 0;
    for (let i = first; i <= last; i++) {
        most = Math.max(most, rows[i][VOLUME]);
    }
    return most > 0 ? {priceRange: {minValue: 0, maxValue: most}} : null;
}

function findOutside() {
    outside = [];
    rows.forEach((row, i) => {
        // A candle has the room from half a place before its own to half a place after it.
        const left = i - 0.5;
        for (const [from, to] of [[left, left + row[OPENS]], [left + row[CLOSES], left + 1]]) {
            const last = outside[outside.length - 1];
            if (last && last[1] === from) {
                last[1] = to;
            } else if (from < to) {
                outside.push([from, to]);
            }
        }
    });
    const last = outside[outside.length - 1];
    if (last && !cut && last[1] === rows.length - 0.5) {
        // The empty part after the newest candle looks like the session that is on now.
        last[1] = Infinity;
    }
}

/** Behind everything else, in each pane. */
const shade = {
    zOrder: () => 'bottom',
    renderer: () => ({draw: target => target.useBitmapCoordinateSpace(({context, bitmapSize, horizontalPixelRatio}) => {
        if (outside.length === 0) {
            return;
        }
        // Zoomed far out, days get so narrow that this would only be stripes.
        const day = chart.timeScale().options().barSpacing * rows.length / outside.length;
        context.fillStyle = `rgba(139, 148, 158, ${0.12 * Math.min(1, Math.max(0, (day - 8) / 16))})`;
        for (const [from, to] of outside) {
            const left = Math.max(0, Math.round(across(from) * horizontalPixelRatio));
            const right = to === Infinity ? bitmapSize.width : Math.min(bitmapSize.width, Math.round(across(to) * horizontalPixelRatio));
            if (left < right) {
                context.fillRect(left, 0, right - left, bitmapSize.height);
            }
        }
    })}),
};

/**
 * The halt bands: one line above the candles and one below. They end each day, and the lines of the library have no gaps.
 */
const bands = {
    zOrder: () => 'bottom',
    renderer: () => ({draw: target => target.useMediaCoordinateSpace(({context}) => {
        const s = halts(), curve = curves.find(c => c.kind === 'HALT_BANDS'), range = chart.timeScale().getVisibleLogicalRange();
        if (!s || !range || rows.length === 0) {
            return;
        }
        const last = Math.min(rows.length - 1, Math.ceil(range.to) + 1);
        context.strokeStyle = s.color;
        context.lineWidth = thick(curve);
        context.lineJoin = 'round';
        // One point for each pixel is enough.
        const step = Math.max(1, Math.floor(1 / chart.timeScale().options().barSpacing));
        for (const column of curve.columns) {
            context.beginPath();
            for (let i = Math.max(0, Math.floor(range.from) - 1); i <= last; i += step) {
                if (rows[i][column] !== null) {
                    context[goesOn(curve, column, i, step) ? 'lineTo' : 'moveTo'](chart.timeScale().logicalToCoordinate(i), candles.priceToCoordinate(rows[i][column]));
                }
            }
            context.stroke();
        }
    })}),
};

/** Prices to mark: [price, color, title, and true for a key level]. */
function mark(prices) {
    lines.forEach(l => candles.removePriceLine(l));
    marks = prices;
    lines = prices.map(([price, color, title, faint]) =>
        candles.createPriceLine({price, color, title, lineWidth: 1, lineStyle: faint ? L.LineStyle.SparseDotted : L.LineStyle.Dashed, axisLabelVisible: true}));
    refresh();
}

function fill(all) {
    fills = all;
    findFilled();
    refresh();
    legend();
}

/** The place of the first row that begins after this time, or the end. */
function later(time) {
    let from = 0, to = rows.length;
    while (from < to) {
        const middle = (from + to) >> 1;
        if (rows[middle][TIME] <= time) {
            from = middle + 1;
        } else {
            to = middle;
        }
    }
    return from;
}

/** Finds the candle of each fill. One from before the first row has none, and neither has one whose candle is not there yet, such as today's on a daily chart before the opening. */
function findFilled() {
    filled = new Map();
    if (fills.length === 0 || rows.length === 0) {
        return;
    }
    // No two candles are closer than one is long.
    const recent = rows.slice(-LIVE);
    const long = recent.slice(1).reduce((least, r, i) => Math.min(least, r[TIME] - recent[i][TIME]), longest);
    for (const [time, price, shares, isBought] of fills) {
        const i = later(time) - 1;
        if (i < 0 || i === rows.length - 1 && (cut || time >= rows[i][TIME] + long)) {
            continue;
        }
        const here = filled.get(i) || {bought: null, sold: null};
        filled.set(i, here);
        const side = isBought ? 'bought' : 'sold', old = here[side] || {shares: 0, price: 0};
        const sum = old.shares + shares;
        here[side] = {shares: sum, price: (old.price * old.shares + price * shares) / sum};
    }
}

/** Arrows at the prices where the user bought, from below, and sold, from above. */
const arrows = {
    attached(to) {
        this.redraw = to.requestUpdate;
    },
    paneViews: () => [{
        zOrder: () => 'top',
        renderer: () => ({
            draw: target => target.useMediaCoordinateSpace(({context, mediaSize}) => {
                for (const [place, here] of filled) {
                    const x = across(place);
                    if (x === null || x < -ARROW || x > mediaSize.width + ARROW) {
                        continue;
                    }
                    for (const [side, down, color] of [['bought', 1, BOUGHT], ['sold', -1, SOLD]]) {
                        const y = here[side] && candles.priceToCoordinate(here[side].price);
                        if (!here[side] || y === null) {
                            continue;
                        }
                        context.beginPath();
                        context.moveTo(x, y);
                        context.lineTo(x - ARROW, y + down * 2 * ARROW);
                        context.lineTo(x + ARROW, y + down * 2 * ARROW);
                        context.closePath();
                        context.fillStyle = color;
                        context.fill();
                        // So that it stands out from a candle of the same color.
                        context.strokeStyle = '#ffffff';
                        context.lineWidth = 1;
                        context.stroke();
                    }
                }
            }),
        }),
    }],
};

/**
 * From the app: the prices of the levels that it found, the strongest first, in this color.
 * Then the color for the highest and the lowest price in view, or null without them, and how far the levels stay away from those.
 */
function levels(all, color, edgeColor = null, apart = 0) {
    // The one that the mouse holds stays as the mouse has it.
    found = all.filter(price => !drag || drag.shape.id !== 'p' + price).map(price => ({id: 'p' + price, price, found: true}));
    if (drag && drag.shape.found) {
        found.push(drag.shape);
    }
    if (near && near.found) {
        pointAt(found.find(s => s.id === near.id) || null);
    }
    foundInk = color;
    edgeInk = edgeColor;
    beside = apart;
    findEdges();
    keepPicked();
    refresh();
}

/** Looks for the highest and the lowest price in view again, after the view or a candle in it has changed. */
function findEdges() {
    const [first, last] = edgeInk ? inView() : [0, -1];
    let high = -Infinity, low = Infinity;
    for (let i = first; i <= last; i++) {
        high = Math.max(high, rows[i][HIGH]);
        low = Math.min(low, rows[i][LOW]);
    }
    const now = high < low ? [] : [high, low];
    if (now.join() !== edges.join()) {
        edges = now;
        refresh();
    }
}

/** Prices have at most 4 digits. */
const isSame = (a, b) => Math.abs(a - b) < 0.00005;

/**
 * Those of the found levels that have a line. They are from all years of the stock, so from far away many are in the same place.
 * Then only the strongest has one, and the others come as the user zooms in. Those that the user has selected or holds always have one.
 */
function foundHere() {
    const y = price => candles.priceToCoordinate(price), here = [], taken = edges.map(y);
    const always = s => picked.has(s.id) || s === moving();
    for (const s of [...found.filter(always), ...found.filter(s => !always(s))]) {
        const at = y(s.price);
        if (!always(s) && (edges.some(e => Math.abs(e - s.price) <= beside * Math.max(e, s.price)) || taken.some(t => Math.abs(t - at) < LABEL))) {
            continue;
        }
        here.push(s);
        // Lines do not make room for one that only passes.
        if (s !== moving()) {
            taken.push(at);
        }
    }
    return here;
}

/** Their prices, except that of the one that the user moves. It has a label of its own, see {@link hang}. */
const prices = shapes => shapes.filter(s => s !== moving()).map(s => s.price);

/** How far the library pushes prices at these heights beyond the ends of the scale, in pixels. It keeps them apart in this way, upward and downward from a price that it starts at. */
function pushedOut(places, start, height) {
    const half = Math.floor(LABEL / 2), clamp = y => y > -half && y < half ? half : y > height - half && y < height + half ? height - half : y;
    const all = places.map(y => ({y, at: clamp(y)}));
    const up = all.filter(l => l.y <= start).sort((a, b) => b.y - a.y), down = all.filter(l => l.y > start);
    if (up.length && down.length) {
        down.push(up[0]);
    }
    down.sort((a, b) => a.y - b.y);
    for (const [list, by] of [[up, -1], [down, 1]]) {
        // The free room before the group that is being stacked. Only as much of it can be used.
        let first = 0, free = list.length ? Math.max(0, by * (list[0].at - height / 2) - LABEL / 2 * by) : 0;
        for (let i = 1; i < list.length; i++) {
            const gap = by * (list[i].at - list[i - 1].at) - LABEL;
            if (gap >= 0) {
                first = i;
                free = gap;
                continue;
            }
            list[i].at = list[i - 1].at + by * LABEL;
            const end = list[i].at + by * LABEL / 2, out = Math.min(free, by > 0 ? end - height : -1 - end);
            if (out > 0) {
                list.slice(first).forEach(l => l.at -= by * out);
                free -= out;
            }
        }
    }
    return all.filter(l => l.y >= 0 && l.y <= height).reduce((sum, l) => sum + Math.max(0, half - l.at, l.at + half - height), 0);
}

/**
 * With too many prices on the scale, the outermost ones are out of sight, and those are the high and the low. So where there is
 * no room, levels only have their line: first those that the app found, and those that are far from the latest price.
 */
function makeRoom(height) {
    const y = price => candles.priceToCoordinate(price), latest = y(rows[rows.length - 1][CLOSE]);
    const start = parts[0].old.lastValueData(false), from = start.noData ? 0 : y(start.price);
    const others = [...labels.filter(l => l.series === candles).map(l => l.line), ...edgeTags, ...lines].map(l => l.options());
    const taken = others.filter(o => o.axisLabelVisible).map(o => y(o.price)).concat(cut ? [] : latest);
    const byDistance = prices => prices.sort((a, b) => Math.abs(y(a) - latest) - Math.abs(y(b) - latest));
    const now = [];
    let out = pushedOut(taken, from, height);
    for (const price of [...byDistance(prices(visible().filter(s => !s.ends))), ...byDistance(prices(foundHere()))]) {
        const more = pushedOut([...taken, y(price)], from, height);
        if (more > out) {
            now.push(price);
        } else {
            taken.push(y(price));
            out = more;
        }
    }
    if (now.join() !== crowded.join() || prices(foundHere()).join() !== tagged.join()) {
        crowded = now;
        requestAnimationFrame(refresh);
    }
}

/**
 * A line for each of them behind the candles, from one edge of the chart to the other, like the user's own. Those that the user
 * points at, moves or has selected are in front as well, see {@link sketch}.
 */
const foundLines = {
    zOrder: () => 'bottom',
    renderer: () => ({draw: target => target.useMediaCoordinateSpace(({context, mediaSize}) => {
        if (rows.length > 0) {
            makeRoom(mediaSize.height);
        }
        context.strokeStyle = foundInk;
        context.lineWidth = 1;
        for (const s of rows.length > 0 ? foundHere().filter(s => s !== moving()) : []) {
            const y = candles.priceToCoordinate(s.price);
            if (y !== null) {
                context.beginPath();
                context.moveTo(0, Math.round(y) + 0.5);
                context.lineTo(mediaSize.width, Math.round(y) + 0.5);
                context.stroke();
            }
        }
    })}),
};

// What the user drew. The app keeps it, so each change goes there, and comes back with all shapes.

/** The price of each level on the scale, of those that the app found, and of the highest and the lowest price in view. */
let tags = [], foundTags = [], edgeTags = [];

/** The shape that follows the mouse, or null. */
const moving = () => drag ? drag.shape : draft;

/** Puts the price of the level that follows the mouse on the scale. */
function hang() {
    const s = moving(), y = s && !s.ends && rows.length ? candles.priceToCoordinate(s.price) : null, style = get('moving').style;
    style.display = y === null ? 'none' : 'block';
    if (y !== null) {
        get('moving').textContent = candles.priceFormatter().format(s.price);
        style.width = chart.priceScale('right').width() + 'px';
        style.top = Math.round(y) - 8 + 'px';
        style.background = s.found ? '#21262d' : ink;
        style.color = s.found ? foundInk : onInk;
    }
}

/**
 * After the mouse has moved a shape. The library draws its top layer with each move of the mouse over the candles, and the shape is
 * in that. So this asks for nothing more there: drawing all of the chart each time held up the ladder.
 */
function follow(e) {
    hang();
    if (!mouse(e) || !get('chart').contains(e.target)) {
        refresh();
    }
}

/** Draws all shapes in front of the candles. */
const sketch = {
    attached(to) {
        this.redraw = to.requestUpdate;
    },
    detached() {
        this.redraw = null;
    },
    paneViews: () => [{zOrder: () => 'top', renderer: () => ({draw: target => target.useMediaCoordinateSpace(({context}) => {
        for (const s of [...visible(), ...(rows.length > 0 ? foundHere().filter(s => isActive(s) || picked.has(s.id)) : [])]) {
            paint(context, s);
        }
        if (caught && rows.length) {
            paintCaught(context);
        }
        // The scale may have moved below the mouse.
        hang();
    })})}],
};

/** Whether these options of a price on the scale are as they should be. Changing one makes the library draw the whole chart. */
const isLike = (now, wanted) => Object.entries(wanted).every(([name, value]) => now[name] === value);

/** Puts prices on the scale. The library keeps these clear of the latest price and the orders, which it does not do for labels of our own. */
function tag(on, all) {
    while (on.length > all.length) {
        candles.removePriceLine(on.pop());
    }
    all.forEach((options, i) => {
        if (i === on.length) {
            on.push(candles.createPriceLine({lineVisible: false, axisLabelVisible: true, ...options}));
        } else if (!isLike(on[i].options(), options)) {
            on[i].applyOptions(options);
        }
    });
}

function refresh() {
    tag(tags, prices(visible().filter(s => !s.ends)).map(price => ({price, color: ink, axisLabelTextColor: onInk, title: '', axisLabelVisible: !crowded.includes(price)})));
    tagged = rows.length === 0 ? [] : prices(foundHere());
    tag(foundTags, tagged.map(price => ({
        price, title: '', color: foundInk, axisLabelColor: '#21262d', axisLabelTextColor: foundInk, axisLabelVisible: !crowded.includes(price),
    })));
    // The highest price in view is often that of today, too. Then one line has both names, as on the ladder.
    tag(edgeTags, rows.length === 0 ? [] : edges.map((price, i) => ({
        price, title: [i === 0 ? 'VIEW HIGH' : 'VIEW LOW', ...marks.filter(m => m[3] && isSame(m[0], price)).map(m => m[2])].join(', '),
        color: edgeInk, lineVisible: true, lineWidth: 1, lineStyle: L.LineStyle.SparseDotted,
    })));
    marks.forEach(([price, , , isKey], i) => {
        const own = !(isKey && edgeTags.length > 0 && edges.some(e => isSame(e, price)));
        if (lines[i].options().lineVisible !== own) {
            lines[i].applyOptions({lineVisible: own, axisLabelVisible: own});
        }
    });
    hang();
    if (sketch.redraw) {
        sketch.redraw();
    }
}

const visible = () => rows.length === 0 ? [] : draft ? [...drawn, draft] : drawn;
/** The library only knows whole places. */
const across = place => {
    const whole = Math.floor(place), x = chart.timeScale().logicalToCoordinate(whole);
    return x + (place - whole) * (chart.timeScale().logicalToCoordinate(whole + 1) - x);
};
const spot = ([place, price]) => [across(place), candles.priceToCoordinate(price)];

/**
 * The part of a shape that is in view, from one edge of the chart to another, or null. A level and a line go on to both
 * sides without end. Only a line whose ends are on the same candle has no direction to go on in.
 */
function reach(s) {
    const width = chart.timeScale().width(), height = chart.panes()[0].getHeight();
    if (!s.ends) {
        const y = candles.priceToCoordinate(s.price);
        return y === null || y < 0 || y > height ? null : [[0, y], [width, y]];
    }
    const [[x1, y1], [x2, y2]] = s.ends.map(spot);
    if (y1 === null || y2 === null) {
        return null;
    }
    const dx = x2 - x1, dy = y2 - y1, endless = Math.abs(dx) > 1e-6;
    // Counted from the first end, which is at 0, with the other one at 1.
    let from = endless ? -Infinity : 0, to = endless ? Infinity : 1;
    for (const [at, step, most] of [[x1, dx, width], [y1, dy, height]]) {
        if (Math.abs(step) <= 1e-6) {
            if (at < 0 || at > most) {
                return null;
            }
            continue;
        }
        const [a, b] = [-at / step, (most - at) / step];
        from = Math.max(from, Math.min(a, b));
        to = Math.min(to, Math.max(a, b));
    }
    return from >= to ? null : [[x1 + from * dx, y1 + from * dy], [x1 + to * dx, y1 + to * dy]];
}

/** The point of a shape in view that is nearest to another point, and how far that is. */
function nearest([[x1, y1], [x2, y2]], {x, y}) {
    const length = (x2 - x1) ** 2 + (y2 - y1) ** 2;
    const along = length === 0 ? 0 : Math.min(1, Math.max(0, ((x - x1) * (x2 - x1) + (y - y1) * (y2 - y1)) / length));
    const at = {x: x1 + along * (x2 - x1), y: y1 + along * (y2 - y1)};
    return {...at, far: Math.hypot(x - at.x, y - at.y)};
}

/** Whether the mouse is on this shape, or draws or drags it. */
const isActive = s => s === near || s === draft || drag !== null && s === drag.shape;

function paint(context, s) {
    const span = reach(s);
    if (!span) {
        return;
    }
    const active = isActive(s);
    context.strokeStyle = s.found ? foundInk : ink;
    if (picked.has(s.id)) {
        context.globalAlpha = 0.35;
        context.lineWidth = 8;
        context.beginPath();
        context.moveTo(...span[0]);
        context.lineTo(...span[1]);
        context.stroke();
        context.globalAlpha = 1;
    }
    context.lineWidth = active ? 2.5 : 1.5;
    context.setLineDash(s.offered ? [7, 4] : []);
    context.beginPath();
    context.moveTo(...span[0]);
    context.lineTo(...span[1]);
    context.stroke();
    context.setLineDash([]);
    if (active && s.ends) {
        context.fillStyle = '#0d1117';
        for (const [x, y] of s.ends.map(spot)) {
            context.beginPath();
            context.arc(x, y, 4, 0, 2 * Math.PI);
            context.fill();
            context.stroke();
        }
    }
}

function paintCaught(context) {
    const [x, y] = spot(caught.end), text = caught.name + ' ' + caught.end[1].toFixed(digits);
    context.fillStyle = '#ffffff';
    context.strokeStyle = ink;
    context.lineWidth = 2;
    context.beginPath();
    context.arc(x, y, 4.5, 0, 2 * Math.PI);
    context.fill();
    context.stroke();
    context.font = '11px -apple-system, sans-serif';
    const wide = context.measureText(text).width + 10;
    const left = x + 10 + wide > chart.timeScale().width() ? x - 10 - wide : x + 10, top = y < 28 ? y + 8 : y - 26;
    context.fillStyle = '#21262d';
    context.fillRect(left, top, wide, 18);
    context.fillStyle = '#e6edf3';
    context.textBaseline = 'middle';
    context.fillText(text, left + 5, top + 9);
}

/** From the app: replaces all shapes, and their color. */
function shapes(all, color) {
    ink = color;
    const [red, green, blue] = [1, 3, 5].map(i => parseInt(color.slice(i, i + 2), 16));
    onInk = 0.299 * red + 0.587 * green + 0.114 * blue > 120 ? '#0d1117' : '#ffffff';
    // The one that the mouse holds stays as the mouse has it.
    drawn = all.map(s => drag && s.id === drag.shape.id ? drag.shape : s);
    pointAt(near && (near.found ? near : drawn.find(s => s.id === near.id)) || null);
    keepPicked();
    refresh();
}

// Selecting lines

/** Forgets those that are gone. */
function keepPicked() {
    if (picked.size > 0) {
        const all = new Set([...drawn, ...found].map(s => s.id));
        pick([...picked].filter(id => all.has(id)));
    }
}

/** Selects these, and tells the app, which sends the Delete key here as long as there are any. */
function pick(ids) {
    const count = picked.size;
    picked = new Set(ids);
    get('picked').style.display = picked.size > 0 ? 'block' : 'none';
    get('count').textContent = picked.size + ' selected';
    if (picked.size !== count) {
        alert('picked ' + picked.size);
    }
    refresh();
}

/** Adds one to the selection, or takes it out. */
const pickAlso = s => pick(picked.has(s.id) ? [...picked].filter(id => id !== s.id) : [...picked, s.id]);

function unpick() {
    if (picked.size > 0) {
        pick([]);
    }
}

/** Removes all that are selected, as one change. */
function removePicked() {
    const gone = [...picked];
    if (gone.length > 0) {
        forget(gone);
        alert('drawing remove ' + gone.join(' '));
    }
}

/** Takes them off the page. The app sends what is left, but not before its next frame. */
function forget(ids) {
    pointAt(null);
    drawn = drawn.filter(s => !ids.includes(s.id));
    found = found.filter(s => !ids.includes(s.id));
    keepPicked();
    refresh();
}

get('bulk').addEventListener('click', removePicked);
get('unpick').addEventListener('click', unpick);

/** From the app: which tool to use. */
function draw(kind) {
    tool = kind;
    draft = null;
    caught = null;
    pointAt(null);
    unpick();
    get('chart').classList.toggle('drawing', tool !== null);
    refresh();
}

/** They come beside a shape: one removes it, and the other saves a level that the app found. */
const BUTTONS = [get('remove'), get('keep')];
const isButton = target => BUTTONS.includes(target) || get('picked').contains(target);

/** How far the mouse is from the nearest of them that is in sight. */
const toButton = e => Math.min(...BUTTONS.filter(b => b.style.display === 'block').map(b => b.getBoundingClientRect())
    .map(box => Math.hypot(e.clientX - box.left - 8, e.clientY - box.top - 8)));

/** Marks this shape, and shows its buttons next to where the mouse came to it. */
function pointAt(s, mouseAt) {
    near = s;
    touched = mouseAt || touched;
    const span = s && !drag && rows.length ? reach(s) : null;
    const [remove, keep] = BUTTONS;
    remove.style.display = span ? 'block' : 'none';
    keep.style.display = span && (s.offered || s.found) ? 'block' : 'none';
    if (span) {
        for (const button of BUTTONS) {
            button.style.background = s.found ? foundInk : ink;
            button.style.color = s.found ? '#0d1117' : onInk;
        }
        const [[x1, y1], [x2, y2]] = span, at = nearest(span, touched);
        // Beside the line and not on it, where the user takes hold of it to move it. Above it if there is room.
        const length = Math.hypot(x2 - x1, y2 - y1) || 1, side = x2 >= x1 ? 1 : -1;
        const right = (y2 - y1) / length * side, up = (x2 - x1) / length * side;
        const place = by => [at.x + by * right, at.y - by * up];
        const fits = ([x, y]) => x > 8 && y > 8 && x < chart.timeScale().width() - 8;
        const [x, y] = fits(place(18)) ? place(18) : place(-18);
        remove.style.left = x - 8 + 'px';
        keep.style.left = x - 8 + (x + 32 < chart.timeScale().width() ? 22 : -22) + 'px';
        remove.style.top = keep.style.top = y - 8 + 'px';
    }
}

/** Where the mouse is, or null outside the candles: the place of the candle, the price, and the point in the chart. */
function mouse(e, anywhere) {
    const box = get('chart').getBoundingClientRect();
    const width = chart.timeScale().width(), height = chart.panes()[0].getHeight();
    let x = e.clientX - box.left, y = e.clientY - box.top;
    if (!anywhere && (x < 0 || y < 0 || x > width || y > height) || rows.length === 0) {
        return null;
    }
    x = Math.min(width, Math.max(0, x));
    y = Math.min(height - 1, Math.max(0, y));
    return {place: Math.max(0, Math.round(chart.timeScale().coordinateToLogical(x))), price: candles.coordinateToPrice(y), x, y};
}

// To a whole cent, or a hundredth of one below a dollar, like the ladder.
const tidy = price => Math.max(0.0001, Number(price.toFixed(price < 1 ? 4 : 2)));

/**
 * What the mouse points at, as a place and a price. Close to the open, high, low or close of a candle it is exactly that,
 * unless the user holds Option.
 */
function aim(e, at) {
    caught = null;
    if (!e.altKey) {
        const scale = chart.timeScale(), half = scale.options().barSpacing / 2;
        const middle = scale.coordinateToLogical(at.x), around = Math.ceil(CATCH / half / 2);
        let best = CATCH;
        for (let i = Math.max(0, middle - around); i <= Math.min(rows.length - 1, middle + around); i++) {
            // Anywhere in the candle's own column counts as right above or below its points.
            const aside = Math.max(0, Math.abs(at.x - scale.logicalToCoordinate(i)) - half);
            for (const [column, name] of POINTS) {
                const far = Math.hypot(aside, at.y - candles.priceToCoordinate(rows[i][column]));
                if (far < best) {
                    best = far;
                    // Not to a whole cent: older prices can have more digits, after a split for example.
                    caught = {end: [i, rows[i][column]], name};
                }
            }
        }
    }
    return caught ? [...caught.end] : [at.place, tidy(at.price)];
}

/** The shape at this point and which part of it: from, to, both or level. Or null. */
function find(at) {
    // The user's own are in front.
    for (const s of [...drawn].reverse().concat(foundHere())) {
        const [from, to] = (s.ends || []).map(spot).map(([x, y]) => y !== null && Math.hypot(at.x - x, at.y - y) < 8);
        if (from || to) {
            return {shape: s, part: from ? 'from' : 'to'};
        }
        const span = reach(s);
        if (span && nearest(span, at).far < 5) {
            return {shape: s, part: s.ends ? 'both' : 'level'};
        }
    }
    return null;
}

/** Where a line's ends are while the mouse drags all of it. The part that the mouse holds goes to what it points at. */
function moved(ends, e, at) {
    const [place, price] = aim(e, at), [[p1, y1], [p2, y2]] = ends;
    // Not further to the left than the candles go.
    const left = Math.min(...ends.map(end => end[0]).filter(p => p >= 0), Infinity);
    const by = Number.isFinite(left) ? Math.max((p1 === p2 && caught ? place : at.place) - drag.at.place, -left) : 0;
    if (!caught) {
        return ends.map(([p, y]) => [p + by, tidy(y + at.price - drag.at.price)]);
    }
    // Up or down until the line goes through that point of the candle. A line with both ends on one candle has only its length.
    const now = p1 === p2 ? drag.at.price : y1 + (y2 - y1) * (place - by - p1) / (p2 - p1);
    return ends.map(([p, y]) => [p + by, Math.max(0.0001, Number((y + price - now).toFixed(4)))]);
}

const words = ends => ends.map(([place, price]) => place + ' ' + price.toFixed(4)).join(' ');

function finish() {
    const done = draft;
    draw(null);
    alert('drawn');
    alert('drawing add ' + (done.ends ? words(done.ends) : done.price.toFixed(4)));
}

/** Keeps the library from scrolling while the mouse draws or drags a shape. */
const hold = e => {
    e.preventDefault();
    e.stopPropagation();
};

/** The user drags a level sideways, where it cannot go: that moves the chart, as it does beside the lines. */
function pass() {
    const {target, clientX, clientY, screenX, screenY} = drag.press;
    drag = null;
    pointAt(null);
    refresh();
    get('chart').classList.remove('grab');
    passing = true;
    target.dispatchEvent(new MouseEvent('mousedown', {bubbles: true, cancelable: true, view: window, detail: 1, buttons: 1, clientX, clientY, screenX, screenY}));
    passing = false;
}

document.addEventListener('mousedown', e => {
    if (passing) {
        return;
    }
    drew = tool !== null || e.detail > 1 && drew;
    const at = chart && !isButton(e.target) ? mouse(e) : null;
    if (!at || e.button !== 0) {
        if (tool && e.button === 2) {
            draw(null);
            alert('drawn');
        }
        return;
    }
    if (tool) {
        hold(e);
        if (tool === 'level') {
            draft = {price: aim(e, at)[1]};
        } else if (!draft) {
            draft = {ends: [aim(e, at), aim(e, at)], began: at};
        }
        refresh();
        return;
    }
    const hit = find(at);
    pressed = hit ? null : at;
    if (hit && e.shiftKey) {
        hold(e);
        // Two quick clicks are no double click on the chart.
        drew = true;
        pickAlso(hit.shape);
    } else if (hit) {
        hold(e);
        drag = {...hit, at, press: e, moves: false, before: JSON.stringify(hit.shape)};
        pointAt(hit.shape, at);
        // Takes it out of what stays as it is during the drag.
        refresh();
    }
}, true);

document.addEventListener('mousemove', e => {
    if (!chart || !drag && isButton(e.target)) {
        return;
    }
    const at = mouse(e, drag || draft);
    if (rows.length === 0) {
        return;
    }
    if (drag) {
        const s = drag.shape, was = JSON.parse(drag.before), right = Math.abs(at.x - drag.at.x), up = Math.abs(at.y - drag.at.y);
        if (!drag.moves) {
            if (Math.hypot(right, up) < SLIP) {
                return;
            }
            if (drag.part === 'level' && right > up) {
                pass();
                return;
            }
            drag.moves = true;
        }
        if (drag.part === 'level') {
            s.price = aim(e, at)[1];
        } else if (drag.part === 'both') {
            s.ends = moved(was.ends, e, at);
        } else {
            s.ends[drag.part === 'from' ? 0 : 1] = aim(e, at);
        }
        follow(e);
    } else if (tool === 'level') {
        caught = null;
        draft = at && {price: aim(e, at)[1]};
        follow(e);
    } else if (draft) {
        draft.ends[1] = aim(e, at);
        follow(e);
    } else if (tool) {
        // Shows where the line would begin.
        caught = null;
        if (at) {
            aim(e, at);
        }
        follow(e);
    } else if (e.buttons === 0) {
        const hit = at && find(at);
        const away = toButton(e);
        if (!hit && near && away < 22) {
            // On the way to the button.
            return;
        }
        // The buttons come along when the mouse follows a line.
        if ((hit ? hit.shape : null) !== near || hit && away > 45) {
            pointAt(hit ? hit.shape : null, at);
            follow(e);
        }
        get('chart').classList.toggle('grab', !!hit);
    }
}, true);

document.addEventListener('mouseup', e => {
    if (drag) {
        const {shape, part, before, moves} = drag;
        drag = null;
        caught = null;
        if (JSON.stringify(shape) !== before) {
            const end = shape.ends && shape.ends[part === 'from' ? 0 : 1];
            alert('drawing ' + part + ' ' + shape.id + ' ' + (part === 'level' ? shape.price.toFixed(4) : words(part === 'both' ? shape.ends : [end])));
        } else if (!moves) {
            pick([shape.id]);
        }
        pointAt(shape, mouse(e, true));
        refresh();
    } else if (draft && tool === 'level') {
        finish();
    } else if (draft && draft.began) {
        const at = mouse(e, true);
        // Both ways work: a click for each end, or one drag from end to end.
        if (at && Math.hypot(at.x - draft.began.x, at.y - draft.began.y) > 5) {
            draft.ends[1] = aim(e, at);
            finish();
        }
    } else if (pressed && !e.shiftKey) {
        const at = mouse(e, true);
        // A click beside all lines. After a drag the user only looks at another part of the chart, to select more there.
        if (at && Math.hypot(at.x - pressed.x, at.y - pressed.y) < SLIP) {
            unpick();
        }
    }
    pressed = null;
}, true);

get('chart').addEventListener('mouseleave', e => {
    if (!isButton(e.relatedTarget) && !drag) {
        pointAt(null);
        caught = null;
        if (tool === 'level') {
            draft = null;
        }
        refresh();
    }
});

// The app sends a level that it saved again, as one of the user's.
for (const button of BUTTONS) {
    button.addEventListener('click', () => {
        const gone = near;
        if (gone) {
            forget([gone.id]);
            alert('drawing ' + button.id + ' ' + gone.id);
        }
    });
}

// The numbers at the top left: of the candle under the mouse, or else the newest one, or the last in view where these
// rows do not reach the newest one.

const text = (value, decimals) => value === null ? '–' : value.toFixed(decimals);
const plain = (name, value) => `<span>${name} <b>${value}</b></span>`;
const cell = (value, color = '#c9d1d9', name = '') => `<span>${name}<b style="color:${color}">${value}</b></span>`;
const entry = (color, name, value) => `<span><i style="background:${color}"></i>${name} <b>${value}</b></span>`;

function legend() {
    const last = cut ? Math.min(rows.length - 1, Math.max(0, Math.floor(chart.timeScale().getVisibleLogicalRange()?.to ?? 0))) : rows.length - 1;
    const place = pointed === null ? last : pointed, r = rows[place];
    // In a small chart only the studies, or the text would cover the candles.
    const small = get('chart').clientWidth < 420 || get('chart').clientHeight < 240;
    get('prices').innerHTML = !r ? '' : (small ? '' : plain('O', text(r[OPEN], digits)) + plain('H', text(r[HIGH], digits)) + plain('L', text(r[LOW], digits))
        + plain('C', text(r[CLOSE], digits)) + plain('Range', text(r[HIGH] - r[LOW], digits)) + '<br>')
        + studies.filter(s => s.kind === 'EMA' || s.kind === 'VWAP' && r[s.column] !== null)
            .map(s => entry(s.color, s.name, text(r[s.column], digits))).join('');
    const halt = halts();
    if (r && halt && r[halt.column] !== null) {
        // Not from the exchanges, but worked out from the candles.
        const about = r[halt.column + 2] > 0 ? '≈ ' : '';
        get('prices').innerHTML += entry(halt.color, 'Halt up', about + text(r[halt.column], digits)) + plain('Halt down', about + text(r[halt.column + 1], digits));
    }
    const own = filled.get(place);
    for (const [side, name, color] of [['bought', 'Bought', BOUGHT], ['sold', 'Sold', SOLD]]) {
        if (own && own[side]) {
            get('prices').innerHTML += entry(color, name, own[side].shares.toLocaleString('en-US') + ' at ' + text(own[side].price, digits));
        }
    }
    const macd = studies.find(s => s.kind === 'MACD');
    strips({
        volume: cell('Volume') + (r ? cell(r[VOLUME].toLocaleString('en-US'), r[CLOSE] >= r[OPEN] ? UP : DOWN) : ''),
        macd: cell('MACD') + (r && macd ? cell(text(r[macd.column], digits + 1), FAST) + cell(text(r[macd.column + 1], digits + 1), SLOW, 'Signal ')
            + cell(text(histogram(r, macd), digits + 1), histogram(r, macd) >= 0 ? UP : DOWN, 'Histogram ') : ''),
    });
}

/** Puts each strip on top of its pane, and keeps what the pane draws below it. The library has no room between panes. */
function strips(cells) {
    const shown = below();
    let top = 0;
    Object.keys(cells).forEach(name => {
        const strip = get(name), i = shown.indexOf(name) + 1;
        strip.style.display = i > 0 ? 'flex' : 'none';
        if (i > 0) {
            top += chart.panes()[i - 1].getHeight();
            const height = chart.panes()[i].getHeight(), fits = height >= LEAST;
            strip.innerHTML = fits ? cells[name] : '';
            strip.style.top = top + 'px';
            strip.style.width = chart.timeScale().width() + 'px';
            // There is a line of one pixel between two panes, under the strip.
            top += 1;
            const scale = chart.priceScale('right', i), covered = Math.min(0.5, (fits ? STRIP : 2) / Math.max(1, height)),
                room = ROOM * (1 - covered), free = covered + room;
            if (Math.abs(scale.options().scaleMargins.top - free) > 0.001) {
                scale.applyOptions({scaleMargins: {top: free, bottom: name === 'volume' ? 0 : room}});
            }
        }
    });
}

// In a section it resets the time and the prices, on the scale of the prices only those, and on the scale of the time only that.
document.addEventListener('dblclick', e => {
    if (!chart || rows.length === 0 || drew || !get('chart').contains(e.target)) {
        return;
    }
    const right = chart.timeScale().getVisibleLogicalRange().to;
    if (e.clientX >= wide()) {
        rescale();
    } else if (e.clientY >= get('chart').clientHeight - chart.timeScale().height()) {
        wish = null;
        unzoom(right);
    } else {
        reset(right);
    }
});

get('latest').addEventListener('click', () => {
    const view = look();
    if (cut) {
        // The bar can ask the app for those rows.
        scrollTo({fromEnd: view.to - view.from + 1 - AFTER, count: view.to - view.from + 1});
    } else {
        chart.timeScale().scrollToRealTime();
    }
});
new ResizeObserver(() => {
    if (chart) {
        requestAnimationFrame(legend);
        bounds();
        bar();
        tell();
    }
}).observe(get('chart'));

// Zooming keeps the newest candle at the right edge if it is in view, or a double click after it would not bring that
// candle back. Otherwise the chart zooms around the mouse.
document.addEventListener('wheel', e => {
    if (chart && rows.length) {
        const scale = chart.timeScale(), stay = !cut && scale.scrollPosition() > -0.5;
        if (scale.options().rightBarStaysOnScroll !== stay) {
            chart.applyOptions({timeScale: {rightBarStaysOnScroll: stay}});
        }
        // At the end of zooming out all of it is in view, wherever the mouse is. Nothing is left to be dragged into view.
        requestAnimationFrame(() => {
            const view = look();
            if (view && view.fits && !view.whole && before === 0 && !cut && wide() / (rows.length + AFTER) < SPACING) {
                fit();
            }
        });
    }
}, {capture: true, passive: true});

// The user can drag the lines above the volume and the MACD. The strips move along, and the app keeps where they end up.
window.addEventListener('mousemove', e => {
    if (chart && e.buttons) {
        requestAnimationFrame(legend);
    }
});
document.addEventListener('mouseup', () => setTimeout(() => {
    const [upper, ...lower] = chart ? chart.panes().map(p => p.getStretchFactor()) : [];
    const all = lower.reduce((sum, height) => sum + height, upper);
    below().forEach((name, i) => {
        const height = lower[i] / all;
        if (Math.abs(height - heights[name]) > 0.002) {
            heights[name] = height;
            alert(name + ' ' + height.toFixed(3));
            legend();
        }
    });
}), true);

// A link that is dropped on a page opens there, in place of the chart. The logo is one, and the user can begin to drag the chart on it.
['dragstart', 'dragover', 'drop'].forEach(kind => document.addEventListener(kind, e => e.preventDefault()));

// The TradingView logo is a link. A page can only ask the app to open it.
document.addEventListener('click', e => {
    if (e.target.closest('a')) {
        e.preventDefault();
        alert('tradingview');
    }
}, true);
