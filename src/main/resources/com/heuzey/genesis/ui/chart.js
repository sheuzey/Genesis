// Draws what ChartPane sends. A row is [time, open, high, low, close, volume, ...the numbers of each study], with null
// where there is none. Times are New York time written as if it were UTC, because the library only shows UTC.
'use strict';

const L = LightweightCharts;
const UP = '#3fb950', DOWN = '#f85149';
const FAST = '#388bfd', SLOW = '#db6d28';
const TIME = 0, OPEN = 1, HIGH = 2, LOW = 3, CLOSE = 4, VOLUME = 5;
/** How many rows the live series begin with. */
const LIVE = 60;

let chart = null;
/** As sent: kind, name, color, and column, the place of the study's first number in a row. */
let studies = [];
/** Each thing that is drawn: its pane, what it shows for a row, and its two series. */
let parts = [];
let candles = null;
let rows = [];
let places = new Map();
let digits = 2;
/** The row under the mouse, or null. */
let pointed = null;
let marks = [];
let lines = [];
/** The view to go back to after a new setup, or null. */
let back = null;
/** The MACD's part of the height, as the app knows it. */
let lower = 0;

const get = id => document.getElementById(id);
const has = kind => studies.some(s => s.kind === kind);

/**
 * Starts over with these studies. The rows must follow, because their columns belong to the studies.
 * The last number is the part of the height that the MACD gets.
 */
function setup(chosen, macdShare) {
    const range = chart && rows.length ? chart.timeScale().getVisibleLogicalRange() : null;
    if (chart) {
        chart.remove();
    }
    studies = chosen;
    rows = [];
    lines = [];
    pointed = null;
    chart = L.createChart(get('chart'), {
        autoSize: true,
        layout: {
            background: {color: '#0d1117'}, textColor: '#8b949e', fontSize: 11, fontFamily: '-apple-system, sans-serif',
            panes: {separatorColor: '#30363d', separatorHoverColor: 'rgba(139, 148, 158, 0.2)'},
        },
        grid: {vertLines: {color: '#161b22'}, horzLines: {color: '#161b22'}},
        crosshair: {mode: L.CrosshairMode.Normal},
        rightPriceScale: {borderColor: '#21262d', minimumWidth: 64},
        timeScale: {borderColor: '#21262d', rightOffset: 6},
    });

    const quiet = {lastValueVisible: false, priceLineVisible: false};
    const line = color => ({...quiet, color, lineWidth: 2, crosshairMarkerVisible: false});
    const point = column => row => row[column] === null ? {time: row[TIME]} : {time: row[TIME], value: row[column]};
    // The library goes through a whole series for every change, which would hold up the ladder. So the older rows have a
    // series of their own that stays as it is, and only the short one with the newest rows changes.
    const part = (pane, kind, look, value) => ({
        pane, value, joined: kind === L.LineSeries,
        old: chart.addSeries(kind, {...look, ...quiet}, pane), live: chart.addSeries(kind, look, pane),
    });

    // From back to front.
    parts = [];
    if (has('VOLUME')) {
        const volume = part(0, L.HistogramSeries, {...quiet, priceScaleId: 'volume', priceFormat: {type: 'volume'}},
            r => ({time: r[TIME], value: r[VOLUME], color: r[CLOSE] >= r[OPEN] ? 'rgba(63, 185, 80, 0.35)' : 'rgba(248, 81, 73, 0.35)'}));
        volume.live.priceScale().applyOptions({scaleMargins: {top: 0.82, bottom: 0}});
        volume.whole = true;
        parts.push(volume);
    }
    const main = part(0, L.CandlestickSeries, {upColor: UP, downColor: DOWN, wickUpColor: UP, wickDownColor: DOWN, borderVisible: false},
        r => ({time: r[TIME], open: r[OPEN], high: r[HIGH], low: r[LOW], close: r[CLOSE]}));
    candles = main.live;
    candles.priceScale().applyOptions({scaleMargins: {top: 0.1, bottom: has('VOLUME') ? 0.2 : 0.06}});
    parts.push(main);
    for (const s of studies.filter(s => s.kind === 'EMA' || s.kind === 'VWAP')) {
        // They never change the price scale. One far away, such as the VWAP on a strong day, would flatten the candles.
        parts.push(part(0, L.LineSeries, {...line(s.color), autoscaleInfoProvider: () => null}, point(s.column)));
    }
    for (const s of studies.filter(s => s.kind === 'MACD')) {
        parts.push(part(1, L.HistogramSeries, quiet, (r, i) => {
            const value = histogram(r, s);
            if (value === null) {
                return {time: r[TIME]};
            }
            // Faint while it shrinks, so a turn is easy to see.
            const before = i > 0 ? histogram(rows[i - 1], s) : null;
            const grows = before === null || Math.abs(value) >= Math.abs(before);
            return {time: r[TIME], value, color: (value >= 0 ? 'rgba(63, 185, 80, ' : 'rgba(248, 81, 73, ') + (grows ? 0.75 : 0.35) + ')'};
        }));
        parts.push(part(1, L.LineSeries, line(SLOW), point(s.column + 1)), part(1, L.LineSeries, line(FAST), point(s.column)));
        chart.panes()[0].setStretchFactor(1 - macdShare);
        chart.panes()[1].setStretchFactor(macdShare);
        lower = macdShare;
    }

    chart.subscribeCrosshairMove(e => {
        const place = e.time === undefined ? undefined : places.get(e.time);
        pointed = place === undefined ? null : place;
        legend();
    });
    chart.timeScale().subscribeVisibleLogicalRangeChange(() => {
        get('latest').style.display = rows.length > 0 && chart.timeScale().scrollPosition() < -1 ? 'block' : 'none';
    });
    mark(marks);
    back = range;
}

const histogram = (row, macd) => row[macd.column + 1] === null ? null : row[macd.column] - row[macd.column + 1];

/** Replaces all rows. Jumping goes to the newest ones, and otherwise the view stays where it is. */
function show(all, isIntraday, decimals, jump) {
    rows = all;
    places = new Map(rows.map((r, i) => [r[TIME], i]));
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
    if (jump) {
        chart.panes().forEach((pane, i) => chart.priceScale('right', i).applyOptions({autoScale: true}));
        chart.timeScale().setVisibleLogicalRange({from: rows.length - get('chart').clientWidth / 6, to: rows.length + 5});
    } else if (back) {
        chart.timeScale().setVisibleLogicalRange(back);
    }
    back = null;
    legend();
}

/** Changes the newest rows, or adds some. */
function update(changed) {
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
    legend();
}

/** Prices to mark: [price, color, title]. */
function mark(prices) {
    lines.forEach(l => candles.removePriceLine(l));
    marks = prices;
    lines = prices.map(([price, color, title]) =>
        candles.createPriceLine({price, color, title, lineWidth: 1, lineStyle: L.LineStyle.Dashed, axisLabelVisible: true}));
}

// The numbers at the top left: of the candle under the mouse, or else the newest one.

const text = (value, decimals) => value === null ? '–' : value.toFixed(decimals);
const plain = (name, value) => `<span>${name} <b>${value}</b></span>`;
const entry = (color, name, value) => `<span><i style="background:${color}"></i>${name} <b>${value}</b></span>`;
const short = v => v >= 1e6 ? (v / 1e6).toFixed(2) + 'M' : v >= 1e3 ? (v / 1e3).toFixed(1) + 'K' : String(v);

function legend() {
    const r = rows[pointed === null ? rows.length - 1 : pointed];
    // In a small chart only the studies, or the text would cover the candles.
    const small = get('chart').clientWidth < 420 || get('chart').clientHeight < 240;
    get('prices').innerHTML = !r ? '' : (small ? '' : plain('O', text(r[OPEN], digits)) + plain('H', text(r[HIGH], digits)) + plain('L', text(r[LOW], digits))
        + plain('C', text(r[CLOSE], digits)) + (has('VOLUME') ? plain('Vol', short(r[VOLUME])) : '') + '<br>')
        + studies.filter(s => s.kind === 'EMA' || s.kind === 'VWAP' && r[s.column] !== null)
            .map(s => entry(s.color, s.name, text(r[s.column], digits))).join('');
    const macd = studies.find(s => s.kind === 'MACD');
    get('macd').innerHTML = !r || !macd || small ? '' : entry(FAST, 'MACD', text(r[macd.column], digits + 1))
        + entry(SLOW, 'Signal', text(r[macd.column + 1], digits + 1)) + plain('Histogram', text(histogram(r, macd), digits + 1));
    if (macd) {
        get('macd').style.top = chart.panes()[0].getHeight() + 6 + 'px';
    }
}

get('latest').addEventListener('click', () => chart.timeScale().scrollToRealTime());
new ResizeObserver(() => chart && legend()).observe(get('chart'));

// The user can drag the line above the MACD. The app keeps where it ends up.
document.addEventListener('mouseup', () => setTimeout(() => {
    const [upper, macd] = chart ? chart.panes().map(p => p.getStretchFactor()) : [];
    const share = macd / (upper + macd);
    if (Math.abs(share - lower) > 0.002) {
        lower = share;
        alert('macd ' + share.toFixed(3));
    }
}), true);

// The TradingView logo is a link. A page can only ask the app to open it.
document.addEventListener('click', e => {
    if (e.target.closest('a')) {
        e.preventDefault();
        alert('tradingview');
    }
}, true);
