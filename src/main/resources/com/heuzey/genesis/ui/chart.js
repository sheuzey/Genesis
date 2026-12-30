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
/** Pixels from one candle to the next: at first, and how close they can get while larger ones are on their way. */
const SPACING = 6, CLOSEST = 0.05;
/** Empty places after the newest candle: at first, and at least. */
const AFTER = 6, ROOM = 2;
/** The closing auction prints within this many seconds. */
const AUCTION = 600;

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
/** What the rows are if they are not the candles that the user picked, such as "Weekly candles", or empty. */
let note = '';
/** How many rows there are in all if these are all of them, or 0. */
let whole = 0;
/** The row under the mouse, or null. */
let pointed = null;
/** Where the crosshair is: a point, and its pane. Or null. */
let cross = null;
let marks = [];
/** Where the chart is gray, because it is outside regular hours: from one place to another, also in the middle of a candle. */
let outside = [];
/** The places of the candles that can have the closing auction. */
let auctions = new Set();
let lines = [];
/** The view to go back to after a new setup, or null. */
let back = null;
/** True while the app has newer rows than these. */
let cut = false;
/** The timer that will tell the app about a new view, or null. */
let telling = null;
/** The volume's and the MACD's parts of the height, as the app knows them. */
let heights = {};
/** What the user drew: an id with a price, or with two ends, each a place among the rows and a price. */
let drawn = [];
/** The color of all of it, as the user chose it, and one for text on it. */
let ink = '#bc8cff', onInk = '#0d1117';
/** What the next clicks draw, level or line, or null. */
let tool = null;
/** The shape that is being drawn, or null. */
let draft = null;
/** What the mouse is dragging: the shape, which part of it, and where that began. Or null. */
let drag = null;
/** The shape under the mouse, or null, and where the mouse came to it. */
let near = null;
let touched = {x: 0, y: 0};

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

/** The time at a place among the rows, which can be before the first or after the last one. */
function timeAt(place) {
    const last = rows.length - 1, usual = last > 0 ? (rows[last][TIME] - rows[0][TIME]) / last : 60;
    const i = Math.min(last, Math.max(0, Math.floor(place)));
    return rows[i][TIME] + (place - i) * (place >= 0 && i < last ? rows[i + 1][TIME] - rows[i][TIME] : usual);
}

/** The other way around. */
function placeAt(time) {
    const last = rows.length - 1, usual = last > 0 ? (rows[last][TIME] - rows[0][TIME]) / last : 60;
    if (time < rows[0][TIME]) {
        return (time - rows[0][TIME]) / usual;
    }
    let from = 0, to = last;
    while (from < to) {
        const i = Math.ceil((from + to) / 2);
        if (rows[i][TIME] <= time) {
            from = i;
        } else {
            to = i - 1;
        }
    }
    return from + (time - rows[from][TIME]) / (from < last ? rows[from + 1][TIME] - rows[from][TIME] : usual);
}

/** What the user looks at: the row in the middle, and how far the view goes. Null if there is nothing to see. */
function look() {
    const range = chart && rows.length ? chart.timeScale().getVisibleLogicalRange() : null;
    if (!range) {
        return null;
    }
    const middle = Math.min(rows.length - 1, Math.max(0, Math.round((range.from + range.to) / 2)));
    return {
        middle, time: rows[middle][TIME], from: range.from, to: range.to, length: rows.length, newest: !cut && range.to >= rows.length - 1,
        note, cut, began: timeAt(range.from), ended: timeAt(range.to),
    };
}

/** Tells the app, but not for every step of a drag. */
function tell() {
    if (telling === null) {
        telling = setTimeout(() => {
            telling = null;
            const view = look();
            if (view) {
                alert('view ' + view.from.toFixed(2) + ' ' + view.to.toFixed(2) + ' ' + Math.round(chart.timeScale().width()));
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
        chart.remove();
    }
    studies = chosen;
    heights = newHeights;
    rows = [];
    lines = [];
    pointed = null;
    cross = null;
    curves = [];
    over = null;
    whole = 0;
    chart = L.createChart(get('chart'), {
        autoSize: true,
        // Otherwise the candles cover the lines of the studies while the mouse is on them.
        hoveredSeriesOnTop: false,
        layout: {
            background: {color: '#0d1117'}, textColor: '#8b949e', fontSize: 11, fontFamily: '-apple-system, sans-serif',
            panes: {separatorColor: FRAME, separatorHoverColor: 'rgba(139, 148, 158, 0.2)'},
        },
        // See-through, so that it also shows on the gray background.
        grid: {vertLines: {color: GRID}, horzLines: {color: GRID}},
        crosshair: {mode: L.CrosshairMode.Normal},
        rightPriceScale: {borderColor: FRAME, minimumWidth: 64},
        timeScale: {borderColor: FRAME, rightOffset: AFTER, barSpacing: SPACING, minBarSpacing: CLOSEST},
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
    const label = (series, value, color) => labels.push({value, color, shown: null,
        line: series.createPriceLine({price: 0, title: '', lineVisible: false, axisLabelVisible: false})});
    // From back to front.
    parts = [];
    const main = part(0, L.CandlestickSeries, {upColor: UP, downColor: DOWN, wickUpColor: UP, wickDownColor: DOWN, borderVisible: false, autoscaleInfoProvider: candleScale},
        r => ({time: r[TIME], open: r[OPEN], high: r[HIGH], low: r[LOW], close: r[CLOSE]}));
    candles = main.live;
    candles.priceScale().applyOptions({scaleMargins: {top: 0.1, bottom: 0.06}});
    parts.push(main);
    for (const s of studies.filter(s => s.kind === 'EMA' || s.kind === 'VWAP')) {
        // They never change the price scale. One far away, such as the VWAP on a strong day, would flatten the candles.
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
        const volume = part(1, L.HistogramSeries, {...quiet, priceFormat: {type: 'volume'}, autoscaleInfoProvider: volumeScale},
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
        const place = e.time === undefined ? undefined : places.get(e.time);
        pointed = place === undefined ? null : place;
        cross = e.point ? {...e.point, pane: e.paneIndex ?? 0} : null;
        // What the user draws comes first.
        hover(cross && !tool && !drag && !near ? curveAt(cross) : null);
        legend();
    });
    chart.timeScale().subscribeVisibleLogicalRangeChange(() => {
        get('latest').style.display = rows.length > 0 && (cut || chart.timeScale().scrollPosition() < -1) ? 'block' : 'none';
        if (cut) {
            legend();
        }
        pointAt(near);
        tell();
    });
    mark(marks);
    tags = [];
    candles.attachPrimitive(sketch);
    chart.panes().forEach((pane, i) => pane.attachPrimitive({paneViews: () => i === 0 ? [shade, bands] : [shade]}));
}

/** Changes the line of one kind of study, in pixels. */
function thickness(kind, width) {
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

/** Whether a line comes to this row from the one before. The halt bands end each day. */
function goesOn(curve, column, i) {
    const day = i => Math.floor(rows[i][TIME] / 86400);
    return i > 0 && rows[i - 1][column] !== null && rows[i][column] !== null && (curve.kind !== 'HALT_BANDS' || day(i - 1) === day(i));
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
 * Replaces all rows. Jumping goes to the newest ones, and otherwise the view stays where it is. That is also so if the rows
 * are candles of another size, which then has another note: they show the same time.
 */
function show(all, newNote, isIntraday, decimals, jump, hasNewer) {
    const view = back || look();
    const under = pointed === null ? null : rows[pointed][TIME];
    const other = view !== null && view.note !== newNote;
    // The library moves the crosshair with each series that gets new rows, which takes more time than all the rest.
    const held = cross;
    chart.clearCrosshairPosition();
    const ends = draft && draft.ends && view && other && rows.length ? draft.ends.map(end => timeAt(end[0])) : null;
    if (jump || other || rows.length === 0) {
        limit(0);
    }
    rows = all;
    note = newNote;
    cut = hasNewer;
    caught = null;
    places = new Map(rows.map((r, i) => [r[TIME], i]));
    pointed = under !== null && places.has(under) ? places.get(under) : null;
    findOutside();
    if (ends && rows.length) {
        ends.forEach((time, i) => draft.ends[i][0] = placeAt(time));
    } else if (draft && draft.ends && view && places.has(view.time)) {
        draft.ends.forEach(end => end[0] += places.get(view.time) - view.middle);
    }
    digits = decimals;
    const format = precision => ({priceFormat: {type: 'price', precision, minMove: 1 / 10 ** precision}});
    parts.filter(p => !p.whole).forEach(p => [p.old, p.live].forEach(s => s.applyOptions(format(p.pane === 0 ? digits : digits + 1))));
    chart.timeScale().applyOptions({timeVisible: isIntraday, secondsVisible: false});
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
    const last = rows.length - 1;
    if (jump || other) {
        // Prices of another time fit into another scale.
        chart.panes().forEach((pane, i) => chart.priceScale('right', i).applyOptions({autoScale: true}));
    }
    if (jump) {
        chart.timeScale().setVisibleLogicalRange({from: rows.length - get('chart').clientWidth / SPACING, to: last + AFTER});
    } else if (other && rows.length) {
        const from = Math.min(placeAt(view.began), last - 10);
        let to = placeAt(view.ended);
        if (view.newest && !cut) {
            // The empty part after the newest candle stays as wide as it was.
            const empty = Math.min(0.9, (view.to - view.length + 1) / (view.to - view.from));
            to = last + Math.max(ROOM, (last - from) * empty / (1 - empty));
        } else if (!cut) {
            to = Math.min(to, last + AFTER);
        }
        chart.timeScale().setVisibleLogicalRange({from, to: Math.max(from + 10, to)});
    } else if (view && (view.newest && !cut || places.has(view.time))) {
        // Next to the newest candle the view follows it. Elsewhere it stays with the candle in the middle.
        let by = view.newest && !cut ? rows.length - view.length : places.get(view.time) - view.middle;
        if (view.cut && !cut) {
            // The user zoomed out past the rows that were there, and now these are the newest ones.
            by = Math.min(by, last + AFTER - view.to);
        }
        chart.timeScale().setVisibleLogicalRange({from: view.from + by, to: view.to + by});
    }
    back = null;
    if (held) {
        const row = rows[chart.timeScale().coordinateToLogical(held.x)];
        const series = held.pane === 0 ? candles : parts.find(p => p.pane === held.pane).live;
        const price = series.coordinateToPrice(held.y);
        if (row && price !== null) {
            chart.setCrosshairPosition(price, row[TIME], series);
        }
    }
    refresh();
    tell();
    legend();
    // Once more when the panes have their heights.
    requestAnimationFrame(legend);
}

/**
 * Zooming out ends when the first and the newest candle are both in view. Until then the app sends larger candles.
 *
 * @param all how many rows there are in all, if these are all of them, or 0
 */
function limit(all) {
    whole = all;
    if (chart) {
        const least = whole ? Math.min(SPACING, chart.timeScale().width() / (whole + AFTER + 2)) : CLOSEST;
        if (Math.abs(chart.timeScale().options().minBarSpacing - least) > 1e-9) {
            chart.applyOptions({timeScale: {minBarSpacing: least}});
        }
    }
}

/** Changes the newest rows, or adds some. */
function update(changed) {
    const before = rows.length;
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
    if (rows.length !== before) {
        findOutside();
    }
    current();
    pointAt(near);
    legend();
}

/**
 * Makes room for the halt bands as long as the candles keep half of the height. For most stocks they are far away, but close
 * to the candles of one that moves fast.
 */
function candleScale(original) {
    const s = halts(), range = chart.timeScale().getVisibleLogicalRange(), usual = original();
    if (!s || !range) {
        return usual;
    }
    let low = Infinity, high = -Infinity, down = Infinity, up = -Infinity;
    for (let i = Math.max(0, Math.ceil(range.from)); i <= Math.min(rows.length - 1, range.to); i++) {
        const r = rows[i];
        low = Math.min(low, r[LOW]);
        high = Math.max(high, r[HIGH]);
        up = Math.max(up, r[s.column] ?? -Infinity);
        down = Math.min(down, r[s.column + 1] ?? Infinity);
    }
    if (up === -Infinity) {
        return usual;
    }
    const fit = [[Math.min(low, down), Math.max(high, up)], [low, Math.max(high, up)], [Math.min(low, down), high]]
        .find(([from, to]) => to - from <= 2 * (high - low));
    return fit ? {...usual, priceRange: {minValue: fit[0], maxValue: fit[1]}} : usual;
}

/**
 * Up to the largest volume in view. The closing auction can have a hundred times the shares of any other minute, which
 * would leave nothing to see of the others. So its bar is only a little higher than they are, and cut off at the top.
 */
function volumeScale() {
    const range = chart.timeScale().getVisibleLogicalRange();
    let most = 0, auction = 0;
    for (let i = Math.max(0, Math.ceil(range?.from ?? 0)); i <= Math.min(rows.length - 1, range?.to ?? -1); i++) {
        if (auctions.has(i)) {
            auction = Math.max(auction, rows[i][VOLUME]);
        } else {
            most = Math.max(most, rows[i][VOLUME]);
        }
    }
    const top = Math.max(most, most > 0 ? Math.min(auction, 1.2 * most) : auction);
    return top > 0 ? {priceRange: {minValue: 0, maxValue: top}} : null;
}

function findOutside() {
    outside = [];
    auctions = new Set();
    let open = false, closed = -Infinity;
    rows.forEach((row, i) => {
        if (open && row[CLOSES] < 1) {
            closed = row[TIME];
        }
        open = row[OPENS] < 1 && row[CLOSES] === 1;
        if (row[TIME] - closed < AUCTION) {
            auctions.add(i);
        }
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
        for (const column of curve.columns) {
            context.beginPath();
            for (let i = Math.max(0, Math.floor(range.from) - 1); i <= last; i++) {
                if (rows[i][column] !== null) {
                    context[goesOn(curve, column, i) ? 'lineTo' : 'moveTo'](across(i), candles.priceToCoordinate(rows[i][column]));
                }
            }
            context.stroke();
        }
    })}),
};

/** Prices to mark: [price, color, title]. */
function mark(prices) {
    lines.forEach(l => candles.removePriceLine(l));
    marks = prices;
    lines = prices.map(([price, color, title]) =>
        candles.createPriceLine({price, color, title, lineWidth: 1, lineStyle: L.LineStyle.Dashed, axisLabelVisible: true}));
}

// What the user drew. The app keeps it, so each change goes there, and comes back with all shapes.

/** The price of each level on the scale. */
let tags = [];

/** Draws all shapes in front of the candles. */
const sketch = {
    attached(to) {
        this.redraw = to.requestUpdate;
    },
    detached() {
        this.redraw = null;
    },
    paneViews: () => [{zOrder: () => 'top', renderer: () => ({draw: target => target.useMediaCoordinateSpace(({context}) => {
        for (const s of visible()) {
            paint(context, s);
        }
        if (caught && rows.length) {
            paintCaught(context);
        }
    })})}],
};

function refresh() {
    // The library keeps these clear of the latest price and the orders, which it does not do for labels of our own.
    const levels = visible().filter(s => !s.ends);
    while (tags.length > levels.length) {
        candles.removePriceLine(tags.pop());
    }
    levels.forEach(({price}, i) => {
        if (i === tags.length) {
            tags.push(candles.createPriceLine({price, color: ink, axisLabelTextColor: onInk, lineVisible: false, axisLabelVisible: true, title: ''}));
        } else {
            tags[i].applyOptions({price, color: ink, axisLabelTextColor: onInk});
        }
    });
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

function paint(context, s) {
    const span = reach(s);
    if (!span) {
        return;
    }
    const active = s === near || s === draft || drag && s === drag.shape;
    context.strokeStyle = ink;
    context.lineWidth = active ? 2.5 : 1.5;
    context.beginPath();
    context.moveTo(...span[0]);
    context.lineTo(...span[1]);
    context.stroke();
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
    get('remove').style.background = ink;
    get('remove').style.color = onInk;
    // The one that the mouse holds stays as the mouse has it.
    drawn = all.map(s => drag && s.id === drag.shape.id ? drag.shape : s);
    pointAt(near && drawn.find(s => s.id === near.id) || null);
    refresh();
}

/** From the app: which tool to use. */
function draw(kind) {
    tool = kind;
    draft = null;
    caught = null;
    pointAt(null);
    get('chart').classList.toggle('drawing', tool !== null);
    refresh();
}

/** Marks this shape, and shows the button that removes it next to where the mouse came to it. */
function pointAt(s, mouseAt) {
    near = s;
    touched = mouseAt || touched;
    const span = s && !drag && rows.length ? reach(s) : null;
    const button = get('remove');
    button.style.display = span ? 'block' : 'none';
    if (span) {
        const [[x1, y1], [x2, y2]] = span, at = nearest(span, touched);
        // Beside the line and not on it, where the user takes hold of it to move it. Above it if there is room.
        const length = Math.hypot(x2 - x1, y2 - y1) || 1, side = x2 >= x1 ? 1 : -1;
        const right = (y2 - y1) / length * side, up = (x2 - x1) / length * side;
        const place = by => [at.x + by * right, at.y - by * up];
        const fits = ([x, y]) => x > 8 && y > 8 && x < chart.timeScale().width() - 8;
        const [x, y] = fits(place(18)) ? place(18) : place(-18);
        button.style.left = x - 8 + 'px';
        button.style.top = y - 8 + 'px';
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
    for (const s of [...drawn].reverse()) {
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

document.addEventListener('mousedown', e => {
    const at = chart && e.target !== get('remove') ? mouse(e) : null;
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
    const found = find(at);
    if (found) {
        hold(e);
        drag = {...found, at, before: JSON.stringify(found.shape)};
        pointAt(found.shape, at);
    }
}, true);

document.addEventListener('mousemove', e => {
    if (!chart || e.target === get('remove')) {
        return;
    }
    const at = mouse(e, drag || draft);
    if (rows.length === 0) {
        return;
    }
    if (drag) {
        const s = drag.shape, was = JSON.parse(drag.before);
        if (drag.part === 'level') {
            s.price = aim(e, at)[1];
        } else if (drag.part === 'both') {
            s.ends = moved(was.ends, e, at);
        } else {
            s.ends[drag.part === 'from' ? 0 : 1] = aim(e, at);
        }
        refresh();
    } else if (tool === 'level') {
        caught = null;
        draft = at && {price: aim(e, at)[1]};
        refresh();
    } else if (draft) {
        draft.ends[1] = aim(e, at);
        refresh();
    } else if (tool) {
        // Shows where the line would begin.
        caught = null;
        if (at) {
            aim(e, at);
        }
        refresh();
    } else if (e.buttons === 0) {
        const found = at && find(at);
        const box = get('remove').getBoundingClientRect();
        const away = Math.hypot(e.clientX - box.left - 8, e.clientY - box.top - 8);
        if (!found && near && away < 22) {
            // On the way to the button.
            return;
        }
        // The button comes along when the mouse follows a line.
        if ((found ? found.shape : null) !== near || found && away > 45) {
            pointAt(found ? found.shape : null, at);
            refresh();
        }
        get('chart').classList.toggle('grab', !!found);
    }
}, true);

document.addEventListener('mouseup', e => {
    if (drag) {
        const {shape, part, before} = drag;
        drag = null;
        caught = null;
        if (JSON.stringify(shape) !== before) {
            const end = shape.ends && shape.ends[part === 'from' ? 0 : 1];
            alert('drawing ' + part + ' ' + shape.id + ' ' + (part === 'level' ? shape.price.toFixed(4) : words(part === 'both' ? shape.ends : [end])));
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
    }
}, true);

get('chart').addEventListener('mouseleave', e => {
    if (e.relatedTarget !== get('remove') && !drag) {
        pointAt(null);
        caught = null;
        if (tool === 'level') {
            draft = null;
        }
        refresh();
    }
});

get('remove').addEventListener('click', () => {
    const gone = near;
    pointAt(null);
    drawn = drawn.filter(s => s !== gone);
    refresh();
    if (gone) {
        alert('drawing remove ' + gone.id);
    }
});

// The numbers at the top left: of the candle under the mouse, or else the newest one, or the last in view where these
// rows do not reach the newest one.

const text = (value, decimals) => value === null ? '–' : value.toFixed(decimals);
const plain = (name, value) => `<span>${name} <b>${value}</b></span>`;
const cell = (value, color = '#c9d1d9', name = '') => `<span>${name}<b style="color:${color}">${value}</b></span>`;
const entry = (color, name, value) => `<span><i style="background:${color}"></i>${name} <b>${value}</b></span>`;

function legend() {
    const last = cut ? Math.min(rows.length - 1, Math.max(0, Math.floor(chart.timeScale().getVisibleLogicalRange()?.to ?? 0))) : rows.length - 1;
    const r = rows[pointed === null ? last : pointed];
    // In a small chart only the studies, or the text would cover the candles.
    const small = get('chart').clientWidth < 420 || get('chart').clientHeight < 240;
    get('prices').innerHTML = !r ? '' : (note ? `<span class="note">${note}</span>` : '') + (small ? '' : plain('O', text(r[OPEN], digits)) + plain('H', text(r[HIGH], digits)) + plain('L', text(r[LOW], digits))
        + plain('C', text(r[CLOSE], digits)) + plain('Range', text(r[HIGH] - r[LOW], digits)) + '<br>')
        + studies.filter(s => s.kind === 'EMA' || s.kind === 'VWAP' && r[s.column] !== null)
            .map(s => entry(s.color, s.name, text(r[s.column], digits))).join('');
    const halt = halts();
    if (r && halt && r[halt.column] !== null) {
        // Not from the exchanges, but worked out from the candles.
        const about = r[halt.column + 2] > 0 ? '≈ ' : '';
        get('prices').innerHTML += entry(halt.color, 'Halt up', about + text(r[halt.column], digits)) + plain('Halt down', about + text(r[halt.column + 1], digits));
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
            const scale = chart.priceScale('right', i), free = Math.min(0.5, ((fits ? STRIP : 2) + 4) / Math.max(1, height));
            if (Math.abs(scale.options().scaleMargins.top - free) > 0.001) {
                scale.applyOptions({scaleMargins: {top: free, bottom: name === 'volume' ? 0 : 0.08}});
            }
        }
    });
}

get('latest').addEventListener('click', () => cut ? alert('latest') : chart.timeScale().scrollToRealTime());
new ResizeObserver(() => {
    if (chart) {
        requestAnimationFrame(legend);
        limit(whole);
        tell();
    }
}).observe(get('chart'));

// Zooming out keeps the newest candle at the right edge, if it is in view, so that the older ones fill the chart. Otherwise
// the candle under the mouse stays where it is.
document.addEventListener('wheel', e => {
    if (chart && rows.length) {
        const scale = chart.timeScale(), stay = e.deltaY > 0 && !cut && scale.scrollPosition() > -0.5;
        if (scale.options().rightBarStaysOnScroll !== stay) {
            chart.applyOptions({timeScale: {rightBarStaysOnScroll: stay}});
        }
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

// The TradingView logo is a link. A page can only ask the app to open it.
document.addEventListener('click', e => {
    if (e.target.closest('a')) {
        e.preventDefault();
        alert('tradingview');
    }
}, true);
