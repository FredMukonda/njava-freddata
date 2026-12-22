package njava.freddata;

import njava.Out;
import njava.Plot;
import org.knowm.xchart.XYChart;
import org.knowm.xchart.style.Styler;
import tech.tablesaw.api.DateColumn;
import tech.tablesaw.api.DoubleColumn;
import tech.tablesaw.api.StringColumn;
import tech.tablesaw.api.Table;

import java.awt.Color;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.function.Function;

/**
 * FRED, the economic database of the Federal Reserve Bank of St. Louis (800,000+ US and international series),
 * and ALFRED, its archive of past vintages, read straight into Tablesaw tables. Java port of the Scilab "fred"
 * toolbox (itself a port of Robert Kirkby's MATLAB getFredData.m / getOECDFredData.m), with the same options.
 * <pre>
 *   Table r = FRED.get("FEDFUNDS", "1980-01-01", "2006-12-31", "", "q");       // quarterly average
 *   Table g = FRED.get("GDPC1", "1990-01-01", "today", "pc1");                // real GDP, % change on a year ago
 *   Table m = FRED.multi("ffr=FEDFUNDS gdp=GDPC1 pot=GDPPOT", "1980-01-01", "today", "", "q");
 *   FredSeries d = FRED.series("UNRATE", "2000-01-01", "today");              // data + title, units, notes
 *   FRED.search("10-year treasury");                                          // find ids (API key needed)
 *   FRED.plot(m, "ffr");   FRED.writeCsv(m, "output/fred.csv");
 * </pre>
 * <b>API key (optional, free).</b> Without a key the data come from the keyless download
 * (fred.stlouisfed.org/graph/fredgraph.csv): data, units, frequency, aggregation and ondate vintages all work.
 * With a key (fredaccount.stlouisfed.org/apikeys) the official FRED API is used, which adds the title, units,
 * notes and release, ALFRED vintage ranges and {@link #search}. Set it with {@link #setKey(String, boolean)}
 * or the environment variable FRED_API_KEY.
 * <p>
 * <b>Options</b> (FRED API codes; "" = FRED's default):
 * units lin (levels), chg, ch1, pch, pc1, pca, cch, cca, log;
 * frequency (only to go lower than the native one) d, w, bw, m, q, sa, a, wef, weth, wew, wetu, wem, wesu, wesa, bwew, bwem;
 * aggregation avg (default), sum, eop.
 * Dates can be "2018-01-31", "1-Jan-2018", "31-01-2018", "2018" (1 January), "today" or "".
 * <p>
 * Answers are kept for a day in ~/.njava/fred, so repeating a call is instant and works offline
 * ({@link #refresh()} empties it). This product uses the FRED(R) API but is not endorsed or certified by the
 * Federal Reserve Bank of St. Louis.
 */
public final class FRED {
    private FRED() {}

    private static final String API = "https://api.stlouisfed.org/fred/", GRAPH = "https://fred.stlouisfed.org/graph/fredgraph.csv";
    private static final Duration AGE = Duration.ofDays(1);
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36";
    private static final String[] FQ_CODES = {"d", "w", "bw", "m", "q", "sa", "a", "wef", "weth", "wew", "wetu", "wem", "wesu", "wesa", "bwew", "bwem"};
    private static final String[] FQ_NAMES = {"Daily", "Weekly", "Biweekly", "Monthly", "Quarterly", "Semiannual", "Annual",
            "Weekly, Ending Friday", "Weekly, Ending Thursday", "Weekly, Ending Wednesday", "Weekly, Ending Tuesday",
            "Weekly, Ending Monday", "Weekly, Ending Sunday", "Weekly, Ending Saturday", "Biweekly, Ending Wednesday", "Biweekly, Ending Monday"};
    private static final Set<String> UNITS = Set.of("lin", "chg", "ch1", "pch", "pc1", "pca", "cch", "cca", "log");
    private static final Set<String> AGG = Set.of("avg", "sum", "eop");
    /** OECD country codes used by {@link #oecd}: the 2-letter codes FRED puts in the middle of an OECD MEI id. */
    public static final List<String> OECD_CODES = List.of("AT", "AU", "BE", "CA", "CZ", "DK", "EE", "FI", "FR", "DE", "GR", "HU", "IS", "IE",
            "IL", "IT", "JP", "KR", "LU", "MX", "NL", "NZ", "NO", "PL", "PT", "SK", "SI", "ES", "SE", "CH", "TR", "GB", "US", "EZ", "EU", "O1", "G7");

    private static String key = null;
    private static boolean quiet = false, verbose = false, lastFromNet = false, lastStale = false;
    private static HttpClient http;
    private static Function<String, String> downloader = null;
    private static final Map<String, FredSeries> META = new HashMap<>();   // column name -> series (for plot titles)

    // ------------------------------------------------------------------ settings

    /** Turns the report printed by get / multi / oecd off (true) or back on (false, the default). */
    public static void quiet(boolean q) { quiet = q; }

    /** true prints every URL that is downloaded (the API key masked). */
    public static void verbose(boolean v) { verbose = v; }

    /** The folder where downloaded answers are kept. */
    public static Path cacheDir() { return Path.of(System.getProperty("user.home"), ".njava", "fred"); }

    /** Empties the cache, so the next calls fetch fresh data. */
    public static void refresh() {
        try (var s = Files.list(cacheDir())) {
            s.forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) { } });
        } catch (IOException ignored) { }
        if (!quiet) System.out.println("FRED cache emptied: " + cacheDir());
    }

    /**
     * Replaces the downloader (URL to text) by your own function, e.g. to test with saved FRED answers offline;
     * null goes back to the internet. While set, the cache is not used.
     */
    public static void downloader(Function<String, String> f) { downloader = f; }

    /** Uses this API key for this session ("" forgets it: back to keyless mode). */
    public static void setKey(String k) { setKey(k, false); }

    /**
     * Uses this API key; with persist = true it is also saved to ~/.njava/fred_api_key.txt so that it is found
     * next time (setKey("", true) deletes the file). Free key: https://fredaccount.stlouisfed.org/apikeys
     */
    public static void setKey(String k, boolean persist) {
        key = k == null ? "" : k.strip();
        Path f = keyFile();
        if (!persist) return;
        try {
            if (key.isEmpty()) Files.deleteIfExists(f);
            else { Files.createDirectories(f.getParent()); Files.writeString(f, key + System.lineSeparator()); System.out.println("FRED key saved to " + f); }
        } catch (IOException e) { throw new IllegalStateException("Could not write " + f + ": " + e.getMessage()); }
    }

    /** The API key in use ("" when none): setKey, then the FRED_API_KEY environment variable, then ~/.njava/fred_api_key.txt. */
    public static String getKey() {
        if (key != null && !key.isEmpty()) return key;
        String e = System.getenv("FRED_API_KEY");
        if (e != null && !e.isBlank()) return e.strip();
        try {
            Path f = keyFile();
            if (Files.exists(f)) { String t = Files.readString(f).strip(); int nl = t.indexOf('\n'); return (nl < 0 ? t : t.substring(0, nl)).strip(); }
        } catch (IOException ignored) { }
        return "";
    }

    /** true when an API key is available (metadata and search work). */
    public static boolean hasKey() { return !getKey().isEmpty(); }

    /** The key with all but its last 4 characters hidden, e.g. "****************************cdef". */
    public static String hiddenKey() { String k = getKey(); return k.length() <= 4 ? "****" : "*".repeat(k.length() - 4) + k.substring(k.length() - 4); }

    private static Path keyFile() { return Path.of(System.getProperty("user.home"), ".njava", "fred_api_key.txt"); }

    // ------------------------------------------------------------------ one series

    /** The whole history of one series as a table: date, time (decimal year), and a column named by the id. */
    public static Table get(String id) { return get(id, "", ""); }

    /** One series between two dates (either may be ""), e.g. FRED.get("UNRATE", "1990-01-01", "today"). */
    public static Table get(String id, String start, String end) { return get(id, start, end, "", "", ""); }

    /** With units, e.g. FRED.get("GDPC1", "1990-01-01", "", "pc1") for real GDP growth on a year ago. */
    public static Table get(String id, String start, String end, String units) { return get(id, start, end, units, "", ""); }

    /** With units and a lower frequency, e.g. FRED.get("FEDFUNDS", "1980", "2006", "", "q") (quarterly average). */
    public static Table get(String id, String start, String end, String units, String frequency) { return get(id, start, end, units, frequency, ""); }

    /** With units, frequency and aggregation ("avg", "sum" or "eop"). */
    public static Table get(String id, String start, String end, String units, String frequency, String aggregation) {
        FredSeries d = series(id, start, end, units, frequency, aggregation, "", "");
        return d.table();
    }

    /**
     * One series with its description (title, units, notes... with an API key) and the data, all options.
     * ondate gives the data as known on that date (ALFRED vintage); with realtimeEnd too (API key needed),
     * every vintage between the two dates (rows repeat, see realtimeStart / realtimeEnd).
     */
    public static FredSeries series(String id, String start, String end, String units, String frequency, String aggregation,
                                    String ondate, String realtimeEnd) {
        FredSeries d = download(id, start, end, units, frequency, aggregation, ondate, realtimeEnd);
        META.put(d.id, d);
        if (!quiet) Out.print(seriesReport(d));
        return d;
    }

    /** One series with its description, between two dates. */
    public static FredSeries series(String id, String start, String end) { return series(id, start, end, "", "", "", "", ""); }

    /** One series with its description, with units, frequency and aggregation. */
    public static FredSeries series(String id, String start, String end, String units, String frequency, String aggregation) {
        return series(id, start, end, units, frequency, aggregation, "", "");
    }

    /** Same arguments as getFredData.m (MATLAB) and getFredData (Scilab fred toolbox); leave unwanted ones "". */
    public static FredSeries getFredData(String id, String start, String end, String units, String frequency, String aggregation,
                                         String ondate, String realtimeEnd) {
        return series(id, start, end, units, frequency, aggregation, ondate, realtimeEnd);
    }
    /** getFredData with fewer arguments. */
    public static FredSeries getFredData(String id) { return series(id, "", ""); }
    /** getFredData with fewer arguments. */
    public static FredSeries getFredData(String id, String start, String end) { return series(id, start, end); }
    /** getFredData with fewer arguments. */
    public static FredSeries getFredData(String id, String start, String end, String units, String frequency) {
        return series(id, start, end, units, frequency, "");
    }

    /** Prints a series' description (API key needed for the text fields). */
    public static void info(String id) {
        boolean q = quiet; quiet = true;
        FredSeries d;
        try { d = series(id, "", ""); } finally { quiet = q; }
        StringBuilder o = new StringBuilder(Out.title("FRED " + d.id)).append('\n');
        if (!d.title.isEmpty()) o.append(Out.kv("title", d.title)).append('\n');
        if (!d.units.isEmpty()) o.append(Out.kv("units", d.units)).append('\n');
        if (!d.frequency.isEmpty()) o.append(Out.kv("frequency", d.frequency + (d.seasonalAdjustment.isEmpty() ? "" : ", " + d.seasonalAdjustment))).append('\n');
        o.append(Out.kv("observations", d.size() + (d.dateRange.isEmpty() ? "" : ", " + d.dateRange))).append('\n');
        if (!d.lastUpdated.isEmpty()) o.append(Out.kv("last updated", d.lastUpdated)).append('\n');
        if (!d.release.isEmpty()) o.append(Out.kv("release", d.release)).append('\n');
        if (!d.source.isEmpty()) o.append(Out.kv("source", d.source)).append('\n');
        if (!d.notes.isBlank()) o.append(Out.section("Notes")).append('\n').append(wrap(d.notes)).append('\n');
        if (!hasKey()) o.append(Out.reading("No API key, so FRED's title, units and notes are not available. FRED.setKey(\"key\", true) adds them.")).append('\n');
        o.append(Out.end());
        Out.print(o);
    }

    // ------------------------------------------------------------------ several series

    /** Several series side by side on the union of their dates (NaN where a series has no value). */
    public static Table multi(String ids, String start, String end) { return multi(ids, start, end, "", "", "", "union"); }

    /** Several series with one frequency, e.g. FRED.multi("DGS3MO DGS2 DGS10", "2000-01-01", "", "", "m"). */
    public static Table multi(String ids, String start, String end, String units, String frequency) {
        return multi(ids, start, end, units, frequency, "", "union");
    }

    /**
     * Several series side by side: columns date, time, then one per series. ids is a list separated by spaces or
     * commas, each optionally named: "ffr=FEDFUNDS gdp=GDPC1". units, frequency and aggregation are one code for
     * every series or one per series separated by spaces ("pc1 lin lin"; "-" = default). how = "union" (every
     * date of any series, NaN where a series has no value) or "common" (only dates where every series has a value).
     * Series that cannot be downloaded are reported and left as NaN columns.
     */
    public static Table multi(String ids, String start, String end, String units, String frequency, String aggregation, String how) {
        String[][] spec = specs(ids);
        int n = spec.length;
        String[] u = perSeries(units, n, "units"), f = perSeries(frequency, n, "frequency"), a = perSeries(aggregation, n, "aggregation");
        List<FredSeries> got = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        boolean q = quiet; quiet = true;
        try {
            for (int i = 0; i < n; i++) {
                try {
                    FredSeries d = series(spec[i][1], start, end, u[i], f[i], a[i], "", "");
                    META.put(spec[i][0], d);
                    got.add(d);
                } catch (RuntimeException e) {
                    if (e instanceof IllegalStateException && e.getMessage() != null && e.getMessage().startsWith("Could not reach")) throw e;
                    failed.add(spec[i][1] + " (" + e.getMessage() + ")");
                    got.add(null);
                }
                if (i < n - 1 && lastFromNet && downloader == null) sleep(150);       // FRED allows 120 requests a minute
            }
        } finally { quiet = q; }
        Table t = align(spec, got, how);
        if (!quiet) Out.print(multiReport(t, spec, got, failed, how));
        return t;
    }

    /**
     * One series for every OECD country: the FRED id is code1 + country code + code2, e.g. harmonised unemployment
     * "LRHUTTTT" + "US" + "Q156S". justCountries 0: all codes incl. EZ, EU, O1 (OECD total), G7; 1: countries only
     * (also drops Luxembourg); 2: as 1 and drops Switzerland. Returns date, time and one column per country code,
     * on the dates of the US series (as getOECDFredData.m does).
     */
    public static Table oecd(String code1, String code2, int justCountries, String start, String end, String units, String frequency, String aggregation) {
        List<String> cc = new ArrayList<>(OECD_CODES);
        if (justCountries >= 1) cc.removeAll(List.of("LU", "EZ", "EU", "O1", "G7"));
        if (justCountries >= 2) cc.remove("CH");
        boolean q = quiet; quiet = true;
        FredSeries us;
        List<FredSeries> got = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        try {
            us = series(code1 + "US" + code2, start, end, units, frequency, aggregation, "", "");
            for (String c : cc) {
                if (c.equals("US")) { got.add(us); continue; }
                try {
                    got.add(series(code1 + c + code2, start, end, units, frequency, aggregation, "", ""));
                } catch (RuntimeException e) {
                    if (e instanceof IllegalStateException && e.getMessage() != null && e.getMessage().startsWith("Could not reach")) throw e;
                    got.add(null); failed.add(c);
                }
                if (lastFromNet && downloader == null) sleep(150);
            }
        } finally { quiet = q; }
        DateColumn dc = DateColumn.create("date");
        DoubleColumn tc = DoubleColumn.create("time");
        for (LocalDate d : us.dates) { dc.append(d); tc.append(decYear(d)); }
        Table t = Table.create(code1 + "xx" + code2, dc, tc);
        Map<LocalDate, Integer> row = new HashMap<>();
        for (int i = 0; i < us.dates.length; i++) row.put(us.dates[i], i);
        int ok = 0;
        for (int k = 0; k < cc.size(); k++) {
            double[] v = new double[us.dates.length];
            Arrays.fill(v, Double.NaN);
            FredSeries s = got.get(k);
            if (s != null) { ok++; for (int i = 0; i < s.dates.length; i++) { Integer r = row.get(s.dates[i]); if (r != null) v[r] = s.data[i]; } }
            t.addColumns(DoubleColumn.create(cc.get(k), v));
        }
        if (!quiet) {
            StringBuilder o = new StringBuilder(Out.title("FRED OECD series " + code1 + "xx" + code2)).append('\n');
            o.append(Out.kv("countries", ok + " of " + cc.size() + " downloaded", "rows", String.valueOf(t.rowCount()))).append('\n');
            if (us.dates.length > 0) o.append(Out.kv("dates", us.dates[0] + " to " + us.dates[us.dates.length - 1])).append('\n');
            if (!us.title.isEmpty()) o.append(Out.kv("US series", cut(us.title, 60))).append('\n');
            if (!failed.isEmpty()) o.append(Out.reading("Not on FRED (column left NaN): " + String.join(", ", failed) + ".")).append('\n');
            o.append(Out.reading("Columns: date, time, then one per country code (FRED.OECD_CODES).")).append('\n');
            o.append(Out.end());
            Out.print(o);
        }
        return t;
    }

    /** oecd with the defaults for units, frequency and aggregation. */
    public static Table oecd(String code1, String code2, int justCountries, String start, String end) {
        return oecd(code1, code2, justCountries, start, end, "", "", "");
    }

    /** Same arguments as getOECDFredData.m (MATLAB) and the Scilab toolbox; see {@link #oecd}. */
    public static Table getOECDFredData(String code1, String code2, int justCountries, String start, String end, String units, String frequency, String aggregation) {
        return oecd(code1, code2, justCountries, start, end, units, frequency, aggregation);
    }

    // ------------------------------------------------------------------ search

    /** Prints the 15 most popular series matching some words (API key needed), e.g. FRED.search("federal funds rate"). */
    public static void search(String text) { search(text, 15); }

    /** Prints the most popular series matching some words, at most limit of them (API key needed). */
    public static void search(String text, int limit) {
        Table t = searchTable(text, limit);
        StringBuilder o = new StringBuilder(Out.title("FRED series matching \"" + text.trim() + "\"")).append('\n');
        if (t.rowCount() == 0) o.append(Out.reading("Nothing found. Try fewer or other words.")).append('\n');
        else {
            String[][] r = new String[t.rowCount()][];
            for (int i = 0; i < r.length; i++) r[i] = new String[]{t.stringColumn("id").get(i), t.stringColumn("freq").get(i),
                    cut(t.stringColumn("units").get(i), 14), t.stringColumn("start").get(i).substring(0, Math.min(4, t.stringColumn("start").get(i).length()))
                    + "-" + t.stringColumn("end").get(i).substring(0, Math.min(4, t.stringColumn("end").get(i).length())), cut(t.stringColumn("title").get(i), 44)};
            o.append(Out.block(new String[]{"id", "freq", "units", "years", "title"}, r, new boolean[5], 1));
            o.append(Out.reading("Most used first. FRED.get(id, ...) downloads one; FRED.info(id) describes it.")).append('\n');
        }
        o.append(Out.end());
        Out.print(o);
    }

    /** Search results as a table: id, title, freq, units, sa, start, end, popularity (API key needed). */
    public static Table searchTable(String text, int limit) {
        String js = api("series/search", "&search_text=" + enc(text.trim()) + "&limit=" + limit + "&order_by=popularity&sort_order=desc");
        StringColumn[] c = {StringColumn.create("id"), StringColumn.create("title"), StringColumn.create("freq"), StringColumn.create("units"),
                StringColumn.create("sa"), StringColumn.create("start"), StringColumn.create("end")};
        String[] keys = {"id", "title", "frequency_short", "units_short", "seasonal_adjustment_short", "observation_start", "observation_end"};
        DoubleColumn pop = DoubleColumn.create("popularity");
        for (Map<String, Object> m : objects(js, "seriess")) {
            for (int j = 0; j < keys.length; j++) c[j].append(str(m.get(keys[j])));
            pop.append(m.get("popularity") instanceof Double p ? p.doubleValue() : Double.NaN);
        }
        Table t = Table.create("FRED search", c);
        t.addColumns(pop);
        return t;
    }

    // ------------------------------------------------------------------ output helpers

    /** Saves a table (from get, multi or oecd) as CSV; missing values are left empty. */
    public static void writeCsv(Table t, String file) {
        try {
            Path p = Path.of(file).toAbsolutePath();
            if (p.getParent() != null) Files.createDirectories(p.getParent());
            StringBuilder b = new StringBuilder();
            for (int j = 0; j < t.columnCount(); j++) b.append(j == 0 ? "" : ",").append(t.column(j).name());
            b.append('\n');
            for (int i = 0; i < t.rowCount(); i++) {
                for (int j = 0; j < t.columnCount(); j++) {
                    if (j > 0) b.append(',');
                    var col = t.column(j);
                    if (col instanceof DoubleColumn d) { double v = d.getDouble(i); if (!Double.isNaN(v)) b.append(v == Math.rint(v) && Math.abs(v) < 1e15 ? String.valueOf((long) v) : String.valueOf(v)); }
                    else b.append(col.getString(i));
                }
                b.append('\n');
            }
            Files.writeString(p, b.toString());
            if (!quiet) System.out.println("saved " + t.rowCount() + " rows to " + p);
        } catch (IOException e) { throw new IllegalStateException("Could not write " + file + ": " + e.getMessage()); }
    }

    /** Lines over time (the "time" column) for some columns of a FRED table (all value columns when none are named). */
    public static XYChart plot(Table t, String... columns) {
        List<String> cols = new ArrayList<>(Arrays.asList(columns));
        if (cols.isEmpty()) for (String n : t.columnNames()) if (!n.equals("date") && !n.equals("time") && t.column(n) instanceof DoubleColumn) cols.add(n);
        String title;
        if (cols.size() == 1) { FredSeries m = META.get(cols.get(0)); title = m != null && !m.title.isEmpty() ? cut(m.title, 70) : cols.get(0); }
        else title = String.join(", ", cols);
        FredSeries m0 = cols.size() == 1 ? META.get(cols.get(0)) : null;
        XYChart c = Plot.small(title, "", m0 != null && !m0.units.isEmpty() ? cut(m0.units, 30) : "");
        c.getStyler().setXAxisDecimalPattern("0");
        Color[] pal = {Plot.BLUE, Plot.ORANGE, new Color(40, 150, 70), new Color(200, 50, 50), new Color(120, 80, 170),
                new Color(0, 150, 160), new Color(140, 140, 140), new Color(170, 110, 40)};
        double[] tm = t.doubleColumn("time").asDoubleArray();
        int k = 0;
        for (String cn : cols) {
            double[] v = t.doubleColumn(cn).asDoubleArray();
            int n = 0;
            for (double x : v) if (!Double.isNaN(x)) n++;
            if (n == 0) continue;
            double[] xs = new double[n], ys = new double[n];
            int j = 0;
            for (int i = 0; i < v.length; i++) if (!Double.isNaN(v[i])) { xs[j] = tm[i]; ys[j++] = v[i]; }
            Plot.ser(c, cn, xs, ys, pal[k++ % pal.length], false).setLineWidth(2f);
        }
        if (k > 1) Plot.compactLegend(c, Styler.LegendPosition.OutsideE);
        else c.getStyler().setLegendVisible(false);
        Plot.show(c);
        return c;
    }

    /** The values of a FRED table column between two dates (inclusive; "" = open end), e.g. for a regression sample. */
    public static Table between(Table t, String from, String to) {
        String a = toDate(from), b = toDate(to);
        Table out = t;
        if (!a.isEmpty()) out = out.where(out.dateColumn("date").isOnOrAfter(LocalDate.parse(a)));
        if (!b.isEmpty()) out = out.where(out.dateColumn("date").isOnOrBefore(LocalDate.parse(b)));
        return out;
    }

    /** Only the rows where every value column has a value. */
    public static Table complete(Table t) {
        Table out = t;
        for (String n : t.columnNames()) if (t.column(n) instanceof DoubleColumn) out = out.where(out.doubleColumn(n).isNotMissing());
        return out;
    }

    // ------------------------------------------------------------------ dates

    /**
     * A date in FRED's "yyyy-mm-dd" form: accepts "", "today"/"now", "2018-01-31", "1-Jan-2018", "31-01-2018",
     * "2018/01/31", "2018-01" (first of the month), "2018" (1 January), "2018Q3" (first day of the quarter).
     */
    public static String toDate(String s) {
        if (s == null) return "";
        String t = s.strip();
        if (t.isEmpty()) return "";
        if (t.equalsIgnoreCase("today") || t.equalsIgnoreCase("now")) return LocalDate.now().toString();
        if (t.matches("\\d{4}")) return t + "-01-01";
        if (t.matches("(?i)\\d{4}\\s*Q[1-4]")) { int y = Integer.parseInt(t.substring(0, 4)), q = t.charAt(t.length() - 1) - '0'; return LocalDate.of(y, 3 * q - 2, 1).toString(); }
        if (t.matches("\\d{4}[-/.]\\d{1,2}")) { String[] p = t.split("[-/.]"); return LocalDate.of(Integer.parseInt(p[0]), Integer.parseInt(p[1]), 1).toString(); }
        String[] p = t.split("[-/. ]+");
        if (p.length != 3) throw new IllegalArgumentException("Unrecognised date \"" + s + "\". Use \"yyyy-mm-dd\", e.g. \"1990-01-01\".");
        String[] months = {"jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"};
        int y, m, d;
        try {
            int mk = p[1].length() >= 3 ? Arrays.asList(months).indexOf(p[1].substring(0, 3).toLowerCase(Locale.ROOT)) : -1;
            if (mk >= 0) { d = Integer.parseInt(p[0]); m = mk + 1; y = Integer.parseInt(p[2]); }
            else if (p[0].length() == 4) { y = Integer.parseInt(p[0]); m = Integer.parseInt(p[1]); d = Integer.parseInt(p[2]); }
            else { d = Integer.parseInt(p[0]); m = Integer.parseInt(p[1]); y = Integer.parseInt(p[2]); }
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Unrecognised date \"" + s + "\". Use \"yyyy-mm-dd\", e.g. \"1990-01-01\".");
        }
        if (y < 100) y += y < 50 ? 2000 : 1900;
        return LocalDate.of(y, m, d).toString();
    }

    /** A date as a decimal year by months: 1990-01-01 = 1990.0, 1990-04-01 = 1990.25, 1990-07-16 = 1990.54..., etc. */
    public static double decYear(LocalDate d) {
        if (d == null) return Double.NaN;
        return d.getYear() + (d.getMonthValue() - 1) / 12.0 + (d.getDayOfMonth() - 1) / (12.0 * d.lengthOfMonth());
    }

    /** Decimal years of several dates. */
    public static double[] decYear(LocalDate[] d) {
        double[] out = new double[d.length];
        for (int i = 0; i < d.length; i++) out[i] = decYear(d[i]);
        return out;
    }

    // ------------------------------------------------------------------ parsing (public for tests)

    /**
     * Parses a fredgraph.csv answer: returns a table date, time and one column per series of the header (both the
     * new "observation_date" and the old "DATE" header; "." and empty cells are NaN).
     */
    public static Table parseCsv(String text) {
        List<String> lines = new ArrayList<>();
        for (String l : text.replace("\r", "").split("\n")) if (!l.isBlank()) lines.add(l);
        if (lines.isEmpty()) throw new IllegalArgumentException("Empty answer from FRED.");
        String[] h = lines.get(0).replace("\uFEFF", "").split(",", -1);
        String h0 = h[0].strip().toLowerCase(Locale.ROOT);
        if (!h0.equals("date") && !h0.equals("observation_date"))
            throw new IllegalArgumentException("FRED did not return CSV data (unknown series id?).");
        DateColumn dc = DateColumn.create("date");
        DoubleColumn tc = DoubleColumn.create("time");
        DoubleColumn[] v = new DoubleColumn[h.length - 1];
        for (int j = 1; j < h.length; j++) v[j - 1] = DoubleColumn.create(h[j].strip());
        for (int i = 1; i < lines.size(); i++) {
            String[] f = lines.get(i).split(",", -1);
            LocalDate d = LocalDate.parse(f[0].strip());
            dc.append(d); tc.append(decYear(d));
            for (int j = 1; j < h.length; j++) v[j - 1].append(j < f.length ? val(f[j]) : Double.NaN);
        }
        Table t = Table.create("fredgraph", dc, tc);
        t.addColumns(v);
        return t;
    }

    /** Parses a FRED API series/observations JSON answer into a FredSeries (dates, data, vintages). */
    public static FredSeries parseObservations(String id, String json) {
        Object root = Json.parse(json);
        Map<String, Object> m = root instanceof Map ? cast(root) : Map.of();
        if (m.get("error_message") != null) throw new IllegalArgumentException("FRED: " + str(m.get("error_message")));
        if (!(m.get("observations") instanceof List<?> obs)) throw new IllegalArgumentException("No observations in FRED's answer for " + id + ".");
        FredSeries d = new FredSeries(id);
        int n = obs.size();
        d.dates = new LocalDate[n]; d.data = new double[n]; d.realtimeStart = new LocalDate[n]; d.realtimeEnd = new LocalDate[n];
        for (int i = 0; i < n; i++) {
            Map<String, Object> o = cast(obs.get(i));
            d.dates[i] = LocalDate.parse(str(o.get("date")));
            d.data[i] = val(str(o.get("value")));
            d.realtimeStart[i] = date(str(o.get("realtime_start")));
            d.realtimeEnd[i] = date(str(o.get("realtime_end")));
        }
        return d;
    }

    // ------------------------------------------------------------------ download

    private static FredSeries download(String id0, String start, String end, String units, String frequency, String aggregation,
                                       String ondate, String realtimeEnd) {
        if (id0 == null || id0.isBlank()) throw new IllegalArgumentException("A series id is needed, e.g. FRED.get(\"UNRATE\").");
        String id = id0.strip().toUpperCase(Locale.ROOT);
        String s0 = toDate(start), s1 = toDate(end), od = toDate(ondate), re = toDate(realtimeEnd);
        String u = opt(units), f = opt(frequency), a = opt(aggregation);
        if (!u.isEmpty() && !UNITS.contains(u)) throw new IllegalArgumentException("Unknown units \"" + units + "\". Use one of lin, chg, ch1, pch, pc1, pca, cch, cca, log.");
        if (!f.isEmpty() && !Arrays.asList(FQ_CODES).contains(f)) throw new IllegalArgumentException("Unknown frequency \"" + frequency + "\". Use d, w, bw, m, q, sa or a (or wef, weth, ...).");
        if (!a.isEmpty() && !AGG.contains(a)) throw new IllegalArgumentException("Unknown aggregation \"" + aggregation + "\". Use avg, sum or eop.");
        FredSeries d;
        boolean net = false, stale = false;
        if (hasKey()) {
            StringBuilder opt = new StringBuilder();
            if (!s0.isEmpty()) opt.append("&observation_start=").append(s0);
            if (!s1.isEmpty()) opt.append("&observation_end=").append(s1);
            if (!u.isEmpty()) opt.append("&units=").append(u);
            if (!f.isEmpty()) opt.append("&frequency=").append(f);
            if (!a.isEmpty()) opt.append("&aggregation_method=").append(a);
            String rt = "";
            if (!od.isEmpty()) rt = "&realtime_start=" + od + "&realtime_end=" + (re.isEmpty() ? od : re);
            String sid = "&series_id=" + enc(id);
            String obs = api("series/observations", sid + opt + rt);
            net |= lastFromNet; stale |= lastStale;
            d = parseObservations(id, obs);
            d.mode = "api";
            try {
                List<Map<String, Object>> ss = objects(api("series", sid + rt), "seriess");
                net |= lastFromNet;
                if (!ss.isEmpty()) {
                    Map<String, Object> o = ss.get(ss.size() - 1);
                    d.title = str(o.get("title")); d.seasonalAdjustment = str(o.get("seasonal_adjustment"));
                    d.frequency = str(o.get("frequency")); d.units = str(o.get("units"));
                    d.lastUpdated = str(o.get("last_updated")); d.notes = str(o.get("notes"));
                }
                List<Map<String, Object>> rl = objects(api("series/release", sid + rt), "releases");
                net |= lastFromNet;
                if (!rl.isEmpty()) { d.release = str(rl.get(0).get("name")); d.source = str(rl.get(0).get("link")); }
            } catch (RuntimeException e) {
                if (verbose) System.out.println("FRED: no description for " + id + ": " + e.getMessage());
            }
            if (!f.isEmpty()) d.frequency = FQ_NAMES[Arrays.asList(FQ_CODES).indexOf(f)];
            if (!u.isEmpty() && !u.equals("lin")) d.units = unitsText(u, d.units);
        } else {
            if (!re.isEmpty() && !re.equals(od))
                throw new IllegalArgumentException("A range of vintages (realtimeEnd) needs a FRED API key: FRED.setKey(\"key\", true).");
            StringBuilder url = new StringBuilder(GRAPH).append("?id=").append(enc(id));
            if (!s0.isEmpty()) url.append("&cosd=").append(s0);
            if (!s1.isEmpty()) url.append("&coed=").append(s1);
            if (!u.isEmpty()) url.append("&transformation=").append(u);
            if (!f.isEmpty()) url.append("&fq=").append(enc(FQ_NAMES[Arrays.asList(FQ_CODES).indexOf(f)]));
            if (!a.isEmpty()) url.append("&fam=").append(a);
            if (!od.isEmpty()) url.append("&vintage_date=").append(od).append("&revision_date=").append(od);
            String txt = fetch(url.toString());
            net = lastFromNet; stale = lastStale;
            Table t;
            try { t = parseCsv(txt); }
            catch (RuntimeException e) { throw new IllegalArgumentException("FRED has no series called \"" + id + "\" (or not with these options). Check the id on fred.stlouisfed.org or with FRED.search."); }
            d = new FredSeries(id);
            d.mode = "fredgraph";
            List<LocalDate> ds = new ArrayList<>();
            List<Double> vs = new ArrayList<>();
            LocalDate a0 = s0.isEmpty() ? null : LocalDate.parse(s0), a1 = s1.isEmpty() ? null : LocalDate.parse(s1);
            DoubleColumn vc = t.doubleColumn(2);
            for (int i = 0; i < t.rowCount(); i++) {                     // fredgraph ignores cosd/coed for some option mixes
                LocalDate x = t.dateColumn("date").get(i);
                if ((a0 != null && x.isBefore(a0)) || (a1 != null && x.isAfter(a1))) continue;
                ds.add(x); vs.add(vc.getDouble(i));
            }
            d.dates = ds.toArray(new LocalDate[0]);
            d.data = vs.stream().mapToDouble(Double::doubleValue).toArray();
            if (!f.isEmpty()) d.frequency = FQ_NAMES[Arrays.asList(FQ_CODES).indexOf(f)];
            if (!u.isEmpty() && !u.equals("lin")) d.units = unitsText(u, "");
        }
        if (d.dates.length > 0) d.dateRange = d.dates[0] + " to " + d.dates[d.dates.length - 1];
        lastFromNet = net; lastStale = stale;
        d.stale = stale;
        return d;
    }

    private static String unitsText(String u, String base) {
        String t = switch (u) {
            case "chg" -> "Change"; case "ch1" -> "Change from a year ago"; case "pch" -> "Percent change";
            case "pc1" -> "Percent change from a year ago"; case "pca" -> "Compounded annual rate of change";
            case "cch" -> "Continuously compounded rate of change"; case "cca" -> "Continuously compounded annual rate of change";
            case "log" -> "Natural log"; default -> "";
        };
        return base.isEmpty() || t.isEmpty() ? t : t + " (" + base + ")";
    }

    private static String api(String endpoint, String params) {
        String k = getKey();
        if (k.isEmpty()) throw new IllegalStateException("This needs a FRED API key (free, one minute: https://fredaccount.stlouisfed.org/apikeys). "
                + "Then FRED.setKey(\"yourkey\", true) once.");
        String js = fetch(API + endpoint + "?file_type=json" + params + "&api_key=" + k);
        try {
            Object root = Json.parse(js);
            if (root instanceof Map<?, ?> m && m.get("error_message") != null) throw new IllegalArgumentException("FRED: " + m.get("error_message"));
        } catch (IllegalArgumentException e) {
            if (e.getMessage() != null && e.getMessage().startsWith("FRED:")) throw e;
            throw new IllegalStateException("FRED's answer could not be read: " + e.getMessage());
        }
        return js;
    }

    private static String fetch(String url) {
        String shown = url.replaceAll("api_key=[^&]*", "api_key=" + (hasKey() ? hiddenKey() : ""));
        if (verbose) System.out.println("FRED: " + shown);
        lastFromNet = false; lastStale = false;
        if (downloader != null) {
            String s = downloader.apply(url);
            if (s == null) throw new IllegalStateException("Could not reach FRED: the test downloader gave nothing for " + shown);
            return s;
        }
        String cacheKey = url.replaceAll("&api_key=[^&]*", "");
        Path file = cacheDir().resolve(Integer.toHexString(cacheKey.hashCode()) + "_" + cacheKey.length() + (url.contains("file_type=json") ? ".json" : ".csv"));
        try {
            if (Files.exists(file) && Files.getLastModifiedTime(file).toInstant().isAfter(Instant.now().minus(AGE))) return Files.readString(file);
        } catch (IOException ignored) { }
        Exception last = null;
        String what = url.contains("fredgraph") ? url.replaceAll(".*[?&]id=([^&]*).*", "$1") : url.replaceAll(".*/fred/([^?]*).*[?&]series_id=([^&]*).*", "$2 ($1)");
        if (!url.contains("series_id=") && !url.contains("fredgraph")) what = url.replaceAll(".*/fred/([^?]*).*", "$1");
        System.out.println("FRED: downloading " + what + " ...");
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                if (http == null) http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)          // FRED resets HTTP/2 streams
                        .connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NORMAL).build();
                HttpRequest rq = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30))     // never hang: 30 s per try
                        .header("User-Agent", UA).header("Accept", "text/csv,application/json,text/plain,*/*")
                        .header("Accept-Language", "en-US,en;q=0.9").build();
                HttpResponse<String> rs = http.send(rq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                String body = rs.body();
                if (body.startsWith("\uFEFF")) body = body.substring(1);
                if (rs.statusCode() == 429 || rs.statusCode() >= 500) { last = new IOException("FRED answered " + rs.statusCode()); sleep(2000L * attempt); continue; }
                lastFromNet = true;
                boolean good = rs.statusCode() == 200 && !body.isBlank() && !body.stripLeading().startsWith("<");
                if (good) try { Files.createDirectories(cacheDir()); Files.writeString(file, body); } catch (IOException ignored) { }
                return body;                                             // errors come with a body too (JSON error_message)
            } catch (IOException e) {
                last = e; sleep(1500L * attempt);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); break;
            }
        }
        String viaCurl = curl(url);                                     // as the Scilab toolbox does: curl.exe ships with Windows 10/11
        if (viaCurl != null) {
            lastFromNet = true;
            if (!viaCurl.isBlank() && !viaCurl.stripLeading().startsWith("<"))
                try { Files.createDirectories(cacheDir()); Files.writeString(file, viaCurl); } catch (IOException ignored) { }
            return viaCurl;
        }
        try {
            if (Files.exists(file)) { lastStale = true; return Files.readString(file); }
        } catch (IOException ignored) { }
        String host = URI.create(url).getHost();
        throw new IllegalStateException("Could not reach FRED (" + host + "): "
                + (last == null ? "interrupted" : last.getMessage() != null ? last.getMessage() : last.getClass().getSimpleName())
                + (hasKey() ? ". Check the internet connection and try again."
                   : ". The keyless download (fred.stlouisfed.org) can be slow or blocked; a free API key uses api.stlouisfed.org instead:"
                     + " get one at https://fredaccount.stlouisfed.org/apikeys and run FRED.setKey(\"yourkey\", true) once."));
    }

    /** Downloads with the curl command (FRED_CURL overrides it); null when curl is missing or fails. */
    private static String curl(String url) {
        String exe = System.getenv("FRED_CURL");
        if (exe == null || exe.isBlank()) exe = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win") ? "curl.exe" : "curl";
        try {
            Path tmp = Files.createTempFile("njava-fred", ".txt");
            Process p = new ProcessBuilder(exe, "-s", "-L", "--compressed", "--connect-timeout", "15", "--max-time", "45", "-A",
                    UA, "-o", tmp.toString(), url)
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            boolean done = p.waitFor(60, java.util.concurrent.TimeUnit.SECONDS);
            if (!done) { p.destroyForcibly(); Files.deleteIfExists(tmp); return null; }
            String body = p.exitValue() == 0 && Files.exists(tmp) ? Files.readString(tmp, StandardCharsets.UTF_8) : null;
            Files.deleteIfExists(tmp);
            if (body != null && body.startsWith("\uFEFF")) body = body.substring(1);
            return body == null || body.isBlank() ? null : body;
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); return null;
        }
    }

    // ------------------------------------------------------------------ alignment and reports

    private static Table align(String[][] spec, List<FredSeries> got, String how) {
        TreeSet<LocalDate> all = new TreeSet<>();
        for (FredSeries s : got) if (s != null) all.addAll(Arrays.asList(s.dates));
        List<LocalDate> dates = new ArrayList<>(all);
        Map<LocalDate, Integer> row = new HashMap<>();
        for (int i = 0; i < dates.size(); i++) row.put(dates.get(i), i);
        double[][] v = new double[spec.length][dates.size()];
        for (int k = 0; k < spec.length; k++) {
            Arrays.fill(v[k], Double.NaN);
            FredSeries s = got.get(k);
            if (s != null) for (int i = 0; i < s.dates.length; i++) v[k][row.get(s.dates[i])] = s.data[i];
        }
        boolean common = how != null && how.trim().equalsIgnoreCase("common");
        if (how != null && !how.isBlank() && !common && !how.trim().equalsIgnoreCase("union"))
            throw new IllegalArgumentException("how must be \"union\" or \"common\".");
        DateColumn dc = DateColumn.create("date");
        DoubleColumn tc = DoubleColumn.create("time");
        DoubleColumn[] vc = new DoubleColumn[spec.length];
        for (int k = 0; k < spec.length; k++) vc[k] = DoubleColumn.create(spec[k][0]);
        for (int i = 0; i < dates.size(); i++) {
            if (common) { boolean ok = true; for (double[] x : v) ok &= !Double.isNaN(x[i]); if (!ok) continue; }
            dc.append(dates.get(i)); tc.append(decYear(dates.get(i)));
            for (int k = 0; k < spec.length; k++) vc[k].append(v[k][i]);
        }
        Table t = Table.create("FRED", dc, tc);
        t.addColumns(vc);
        return t;
    }

    static String seriesReport(FredSeries d) {
        StringBuilder o = new StringBuilder(Out.title("FRED " + d.id)).append('\n');
        if (!d.title.isEmpty()) o.append(Out.kv("title", cut(d.title, 60))).append('\n');
        if (!d.units.isEmpty()) o.append(Out.kv("units", cut(d.units, 60))).append('\n');
        if (!d.frequency.isEmpty()) o.append(Out.kv("frequency", d.frequency + (d.seasonalAdjustment.isEmpty() ? "" : ", " + d.seasonalAdjustment))).append('\n');
        int miss = 0;
        for (double v : d.data) if (Double.isNaN(v)) miss++;
        o.append(Out.kv("observations", String.valueOf(d.size()), "missing", String.valueOf(miss))).append('\n');
        if (!d.dateRange.isEmpty()) o.append(Out.kv("dates", d.dateRange)).append('\n');
        if (d.size() > 0) {
            double mn = Double.POSITIVE_INFINITY, mx = Double.NEGATIVE_INFINITY, s = 0; int n = 0;
            for (double v : d.data) if (!Double.isNaN(v)) { mn = Math.min(mn, v); mx = Math.max(mx, v); s += v; n++; }
            if (n > 0) o.append(Out.kv("mean", Out.f(s / n, 3), "min / max", Out.f(mn, 3) + " / " + Out.f(mx, 3))).append('\n');
        }
        if (!d.lastUpdated.isEmpty()) o.append(Out.kv("last updated", d.lastUpdated)).append('\n');
        if (!d.release.isEmpty()) o.append(Out.kv("release", cut(d.release, 60))).append('\n');
        o.append(Out.kv("source", d.mode.equals("api") ? "FRED API (St. Louis Fed)" : "fred.stlouisfed.org (keyless download)")).append('\n');
        if (d.stale) o.append(Out.reading("No connection to FRED, so this comes from the cached copy in " + cacheDir() + ".")).append('\n');
        o.append(Out.end());
        return o.toString();
    }

    private static String multiReport(Table t, String[][] spec, List<FredSeries> got, List<String> failed, String how) {
        StringBuilder o = new StringBuilder(Out.title("FRED")).append('\n');
        o.append(Out.kv("series", String.valueOf(spec.length), "rows", String.valueOf(t.rowCount()))).append('\n');
        if (t.rowCount() > 0) o.append(Out.kv("dates", t.dateColumn("date").get(0) + " to " + t.dateColumn("date").get(t.rowCount() - 1)
                + ("common".equalsIgnoreCase(how == null ? "" : how.trim()) ? " (common dates only)" : ""))).append('\n');
        boolean stale = false;
        String[][] r = new String[spec.length][];
        boolean anyTitle = false;
        for (int k = 0; k < spec.length; k++) {
            FredSeries s = got.get(k);
            int n = 0;
            DoubleColumn c = t.doubleColumn(spec[k][0]);
            for (int i = 0; i < c.size(); i++) if (!Double.isNaN(c.getDouble(i))) n++;
            stale |= s != null && s.stale;
            String desc = s == null ? "(not downloaded)" : !s.title.isEmpty() ? s.title : s.frequency.isEmpty() ? "" : s.frequency;
            if (s != null && !s.units.isEmpty() && s.title.isEmpty()) desc = (desc.isEmpty() ? "" : desc + ", ") + s.units;
            anyTitle |= !desc.isEmpty();
            String range = s == null || s.dates.length == 0 ? "-" : s.dates[0] + " to " + s.dates[s.dates.length - 1];
            r[k] = new String[]{spec[k][0], spec[k][0].equals(spec[k][1]) ? "" : spec[k][1], String.valueOf(n), range, cut(desc, 34)};
        }
        o.append(Out.section("Series")).append('\n');
        boolean named = Arrays.stream(spec).anyMatch(s -> !s[0].equals(s[1]));
        List<Integer> keep = new ArrayList<>(List.of(0));
        if (named) keep.add(1);
        keep.add(2); keep.add(3);
        if (anyTitle) keep.add(4);
        String[] head0 = {"column", "id", "obs", "dates", "description"};
        boolean[] right0 = {false, false, true, false, false};
        String[] head = new String[keep.size()];
        boolean[] right = new boolean[keep.size()];
        String[][] rr = new String[r.length][keep.size()];
        for (int j = 0; j < keep.size(); j++) { head[j] = head0[keep.get(j)]; right[j] = right0[keep.get(j)]; for (int i = 0; i < r.length; i++) rr[i][j] = r[i][keep.get(j)]; }
        o.append(Out.block(head, rr, right, 1));
        if (!failed.isEmpty()) o.append(Out.reading("Could not download: " + String.join("; ", failed))).append('\n');
        int gaps = 0;
        for (int i = 0; i < t.rowCount(); i++) for (String[] s : spec) if (Double.isNaN(t.doubleColumn(s[0]).getDouble(i))) { gaps++; break; }
        if (gaps > 0) o.append(Out.reading(gaps + (gaps == 1 ? " row has" : " rows have") + " a missing value (NaN). FRED.complete(t) keeps only complete rows.")).append('\n');
        if (stale) o.append(Out.reading("No connection to FRED, so some series come from the cached copy in " + cacheDir() + ".")).append('\n');
        if (!hasKey()) o.append(Out.reading("Keyless mode (data only). FRED.setKey(\"key\", true) adds titles and units.")).append('\n');
        o.append(Out.end());
        return o.toString();
    }

    // ------------------------------------------------------------------ small helpers

    private static String[][] specs(String ids) {
        if (ids == null || ids.isBlank()) throw new IllegalArgumentException("Name at least one series id, e.g. \"FEDFUNDS GDPC1\".");
        List<String[]> out = new ArrayList<>();
        for (String p : ids.trim().split("[\\s,;]+")) {
            if (p.isEmpty()) continue;
            int eq = p.indexOf('=');
            String id = (eq < 0 ? p : p.substring(eq + 1)).trim().toUpperCase(Locale.ROOT);
            out.add(new String[]{eq < 0 ? id : p.substring(0, eq).trim(), id});
        }
        return out.toArray(new String[0][]);
    }

    private static String[] perSeries(String opt, int n, String what) {
        String[] p = opt == null || opt.isBlank() ? new String[0] : opt.trim().split("[\\s,;]+");
        String[] out = new String[n];
        if (p.length <= 1) { Arrays.fill(out, p.length == 0 ? "" : p[0]); }
        else if (p.length == n) out = p;
        else throw new IllegalArgumentException(what + " must have 1 or " + n + " entries (one per series; \"-\" = default).");
        for (int i = 0; i < n; i++) if (out[i].equals("-")) out[i] = "";
        return out;
    }

    private static String opt(String s) { return s == null ? "" : s.strip().toLowerCase(Locale.ROOT); }

    private static double val(String s) {
        String t = s == null ? "" : s.strip();
        if (t.isEmpty() || t.equals(".") || t.equalsIgnoreCase("NA") || t.equalsIgnoreCase("#N/A")) return Double.NaN;
        try { return Double.parseDouble(t); } catch (NumberFormatException e) { return Double.NaN; }
    }

    private static LocalDate date(String s) {
        if (s == null || s.isBlank()) return null;
        try { return LocalDate.parse(s.strip()); } catch (Exception e) { return null; }      // 9999-12-31 parses fine
    }

    private static List<Map<String, Object>> objects(String json, String field) {
        Object root = Json.parse(json);
        List<Map<String, Object>> out = new ArrayList<>();
        if (root instanceof Map<?, ?> m && m.get(field) instanceof List<?> l) for (Object o : l) if (o instanceof Map) out.add(cast(o));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Object o) { return (Map<String, Object>) o; }

    private static String str(Object o) { return o == null ? "" : o instanceof Double d && d == Math.rint(d) ? String.valueOf(d.longValue()) : String.valueOf(o); }

    private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20"); }

    private static String cut(String s, int n) { return s.length() <= n ? s : s.substring(0, n - 3) + "..."; }

    private static String wrap(String text) {
        int w = Out.reportWidth() - 2;
        StringBuilder out = new StringBuilder();
        for (String para : text.split("\\s*\n\\s*")) {
            StringBuilder line = new StringBuilder();
            for (String word : para.split("\\s+")) {
                if (line.length() + word.length() + 1 > w && line.length() > 0) { out.append(line.toString().stripTrailing()).append('\n'); line = new StringBuilder(); }
                line.append(word).append(' ');
            }
            if (line.length() > 0) out.append(line.toString().stripTrailing()).append('\n');
        }
        return out.toString().stripTrailing();
    }

    private static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
}
